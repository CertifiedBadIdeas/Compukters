/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.drone

import ru.lazyhat.compukters.api.addon.ProgramAddonCompletion
import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.device.runtime.program.ProcessDevice
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostOperationSchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.capability.HostValueType
import ru.lazyhat.compukters.lang.runtime.vm.CapabilityIdentity
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
import ru.lazyhat.compukters.lang.runtime.vm.VmValue

enum class ArmStatus {
    SUCCESS,
    UNAVAILABLE,
    UNLOADED,
    OUT_OF_WORLD,
    DENIED,
    NO_TARGET,
    NO_ACTION,
    BUSY,
    EMPTY,
    INVALID_POLICY,
    INTERRUPTED,
    UNBREAKABLE,
}

interface MiningWork {
    /** Null while the server is still breaking the block. */
    fun advance(): ArmStatus?

    fun cancel()
}

class MiningOrder(
    val filter: DropFilter,
) {
    var work: MiningWork? = null
}

class PickupOrder(
    val filter: DropFilter,
) {
    var count = 0
}

data class ArmClick(
    val attack: Boolean,
    val side: Int,
    val face: Int,
    val slot: Int,
    val sneaking: Boolean,
    val mining: MiningOrder? = null,
    val pickup: PickupOrder? = null,
)

class ManipulatorHost(
    private val execute: (ArmClick?) -> ArmStatus,
) : ProcessDevice {
    private var policies = DropPolicies()
    private var pending: Pair<ProgramAddonRequest, MiningWork>? = null
    override var owner: Long? = null
    override val schema =
        HostCapabilitySchema(
            CapabilityIdentity("compukters", "manipulator", 1, 0),
            listOf(
                HostOperationSchema(emptyList(), HostValueType.I32, true),
                HostOperationSchema(List(5) { HostValueType.I32 }, HostValueType.I32, true),
                HostOperationSchema(emptyList(), HostValueType.I32, true),
                HostOperationSchema(listOf(HostValueType.STRING), HostValueType.I32, true),
                HostOperationSchema(listOf(HostValueType.I32), HostValueType.I32, true),
                HostOperationSchema(List(3) { HostValueType.I32 }, HostValueType.I32, true),
                HostOperationSchema(List(2) { HostValueType.I32 }, HostValueType.I32, true),
            ),
        )

    override fun poll(): ProgramAddonCompletion? {
        val (request, work) = pending ?: return null
        val status =
            try {
                work.advance() ?: return null
            } catch (_: Exception) {
                ArmStatus.INTERRUPTED
            }
        cancel()
        return ProgramAddonCompletion(request.identity, HostResponse.IntSuccess(status.ordinal))
    }

    private fun cancel() {
        val work = pending?.second
        pending = null
        work?.cancel()
    }

    override fun stopped(programId: Long) {
        if (pending?.first?.programId == programId) cancel()
        policies.stopped(programId)
    }

    override fun reset() {
        cancel()
        owner = null
        policies = DropPolicies()
    }

    override fun saveResources() = policies.save()

    override fun restoreResources(
        bytes: ByteArray,
        saved: Set<Long>,
        live: List<Long>,
    ) {
        policies = DropPolicies.restore(bytes, saved, live)
    }

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch {
        fun invalid() = ProgramAddonDispatch.Completed(HostResponse.Failure(HostFailureKind.OTHER, "Invalid manipulator request"))
        if (request.capability != schema.identity) return invalid()
        val args = request.arguments
        if (request.operation == 0 && args.isEmpty()) return ProgramAddonDispatch.Completed(HostResponse.IntSuccess(execute(null).ordinal))

        fun result(status: ArmStatus) = ProgramAddonDispatch.Completed(HostResponse.IntSuccess(status.ordinal))
        if (request.operation == 3) {
            val encoded = (args.singleOrNull() as? VmValue.StringValue)?.value ?: return invalid()
            return ProgramAddonDispatch.Completed(HostResponse.IntSuccess(policies.register(request.programId, encoded)))
        }
        if (request.operation == 4) {
            val key = (args.singleOrNull() as? VmValue.I32)?.value ?: return invalid()
            policies.close(request.programId, key)
            return result(ArmStatus.SUCCESS)
        }
        if (request.operation == 6) {
            fun failure(status: ArmStatus) = ProgramAddonDispatch.Completed(HostResponse.IntSuccess(-status.ordinal))
            if (args.size != 2) return invalid()
            val (side, key) = args.map { (it as? VmValue.I32)?.value ?: return invalid() }
            if (side !in -1..5) return invalid()
            if (pending != null || (owner != null && owner != request.programId)) return failure(ArmStatus.BUSY)
            val filter = policies.lookup(request.programId, key) ?: return failure(ArmStatus.INVALID_POLICY)
            val pickup = PickupOrder(filter)
            val status = execute(ArmClick(false, side, -1, 0, false, pickup = pickup))
            if (status != ArmStatus.SUCCESS) return failure(status)
            owner = request.programId
            return ProgramAddonDispatch.Completed(HostResponse.IntSuccess(pickup.count))
        }
        if (pending != null) return result(ArmStatus.BUSY)
        if (request.operation == 5 && args.size == 3) {
            val (side, slot, key) = args.map { (it as? VmValue.I32)?.value ?: return invalid() }
            if (side !in 0..5 || slot !in 0..CargoHost.SIZE) return invalid()
            if (owner != null && owner != request.programId) return result(ArmStatus.BUSY)
            val filter = policies.lookup(request.programId, key) ?: return result(ArmStatus.INVALID_POLICY)
            val order = MiningOrder(filter)
            val status = execute(ArmClick(true, side, -1, slot, false, order))
            if (status != ArmStatus.SUCCESS) return result(status)
            owner = request.programId
            val work = order.work ?: return result(status)
            pending = request to work
            return ProgramAddonDispatch.Pending
        }
        if (request.operation == 2 && args.isEmpty()) {
            if (owner != null && owner != request.programId) return result(ArmStatus.BUSY)
            owner = null
            return result(ArmStatus.SUCCESS)
        }
        if (request.operation != 1 || args.size != 5) return invalid()
        val (action, side, face, slot, sneak) = args.map { (it as? VmValue.I32)?.value ?: return invalid() }
        if (action !in 1..2 || side !in 0..5 || face !in -1..5 || slot !in 0..CargoHost.SIZE || sneak !in 0..1) return invalid()
        if (action == 1 && (face != -1 || sneak != 0)) return invalid()
        val click = ArmClick(action == 1, side, face, slot, sneak == 1)
        if (owner != null && owner != request.programId) return result(ArmStatus.BUSY)
        val status = execute(click)
        if (status == ArmStatus.SUCCESS) owner = request.programId
        return result(status)
    }
}
