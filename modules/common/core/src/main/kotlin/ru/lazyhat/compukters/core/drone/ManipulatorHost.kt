/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.drone

import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.device.runtime.program.BuiltInDevice
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostOperationSchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.capability.HostValueType
import ru.lazyhat.compukters.lang.runtime.vm.CapabilityIdentity
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
import ru.lazyhat.compukters.lang.runtime.vm.VmValue

enum class ArmStatus { SUCCESS, UNAVAILABLE, UNLOADED, OUT_OF_WORLD, DENIED, NO_TARGET, NO_ACTION, BUSY, EMPTY }

data class ArmClick(
    val attack: Boolean,
    val side: Int,
    val face: Int,
    val slot: Int,
    val sneaking: Boolean,
)

class ManipulatorHost(
    private val execute: (ArmClick?) -> ArmStatus,
) : BuiltInDevice {
    override val schema =
        HostCapabilitySchema(
            CapabilityIdentity("compukters", "manipulator", 1, 0),
            listOf(
                HostOperationSchema(emptyList(), HostValueType.I32, true),
                HostOperationSchema(List(5) { HostValueType.I32 }, HostValueType.I32, true),
            ),
        )

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch.Completed {
        fun invalid() = ProgramAddonDispatch.Completed(HostResponse.Failure(HostFailureKind.OTHER, "Invalid manipulator request"))
        if (request.capability != schema.identity) return invalid()
        val args = request.arguments
        if (request.operation == 0 && args.isEmpty()) return ProgramAddonDispatch.Completed(HostResponse.IntSuccess(execute(null).ordinal))
        if (request.operation != 1 || args.size != 5) return invalid()
        val (action, side, face, slot, sneak) = args.map { (it as? VmValue.I32)?.value ?: return invalid() }
        if (action !in 1..2 || side !in 0..5 || face !in -1..5 || slot !in 0..CargoHost.SIZE || sneak !in 0..1) return invalid()
        if (action == 1 && (face != -1 || sneak != 0)) return invalid()
        val click = ArmClick(action == 1, side, face, slot, sneak == 1)
        return ProgramAddonDispatch.Completed(HostResponse.IntSuccess(execute(click).ordinal))
    }
}
