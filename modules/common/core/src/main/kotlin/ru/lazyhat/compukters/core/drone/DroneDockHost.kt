/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.drone

import ru.lazyhat.compukters.api.addon.ProgramAddonCompletion
import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.api.addon.ResourceCheckpointReader
import ru.lazyhat.compukters.api.addon.ResourceCheckpointWriter
import ru.lazyhat.compukters.core.device.runtime.peripheral.PeripheralFailure
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostOperationSchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.capability.HostValueType
import ru.lazyhat.compukters.lang.runtime.vm.CapabilityIdentity
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import java.util.UUID

enum class DockOutcome(
    val code: Int,
) {
    SUCCESS(0),
    EMPTY(1),
    FULL(2),
    BLOCKED(3),
    NO_DRONE(4),
    WRONG_DRONE(5),
    ATTACHED(6),
    BUSY(7),
    UNAVAILABLE(8),
    EXISTS(9),
    NOT_READY(10),
    NO_PROGRAM(11),
    START_FAILED(12),
}

interface DroneDockEndpoint {
    fun status(): String

    fun launch(
        expected: UUID,
        slot: Int? = null,
    ): DockOutcome

    fun recover(expected: UUID): DockOutcome
}

interface DockDeployment : AutoCloseable {
    fun poll(): DockOutcome?
}

class DroneDockHost(
    private val resolve: (Int) -> DroneDockEndpoint,
    private val release: (Int) -> Unit,
    private val deploy: (DroneDockEndpoint, UUID, String, String) -> DockDeployment? = { _, _, _, _ -> null },
) : ProgramAddonHost {
    override val capabilitySchemas = listOf(SCHEMA)

    private class Pending(
        val identity: VmHostRequestIdentity,
        val handle: Int,
        val dock: DroneDockEndpoint?,
        val operation: DockDeployment?,
    )

    private var pending: Pending? = null

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch {
        fun invalid() = ProgramAddonDispatch.Completed(HostResponse.Failure(HostFailureKind.OTHER, "Invalid drone dock request"))
        if (request.capability != SCHEMA.identity || request.operation !in 0..5) return invalid()
        val args = request.arguments
        val handle = (args.firstOrNull() as? VmValue.I32)?.value ?: return invalid()
        if (handle <= 0 || args.size != SCHEMA.operations[request.operation].arguments.size) return invalid()
        val response =
            try {
                when (request.operation) {
                    0 -> {
                        HostResponse.StringSuccess(resolve(handle).status())
                    }

                    3 -> {
                        release(handle)
                        HostResponse.UnitSuccess
                    }

                    else -> {
                        val id = (args[1] as? VmValue.StringValue)?.value ?: return invalid()
                        if (id.length != 36) return invalid()
                        val expected = runCatching { UUID.fromString(id) }.getOrNull() ?: return invalid()
                        if (!expected.toString().equals(id, ignoreCase = true)) return invalid()
                        if (request.operation == 4) {
                            val program = (args[2] as? VmValue.StringValue)?.value ?: return invalid()
                            val arguments = (args[3] as? VmValue.StringValue)?.value ?: return invalid()
                            if (program.length > 63 || !NAME.matches(program) || arguments.length > 384 ||
                                !WORDS.matches(arguments)
                            ) {
                                return invalid()
                            }
                            if (pending != null) return ProgramAddonDispatch.Completed(HostResponse.IntSuccess(DockOutcome.BUSY.code))
                            val dock = resolve(handle)
                            val operation =
                                deploy(dock, expected, program, arguments)
                                    ?: return ProgramAddonDispatch.Completed(HostResponse.IntSuccess(DockOutcome.WRONG_DRONE.code))
                            pending = Pending(request.identity, handle, dock, operation)
                            return ProgramAddonDispatch.Pending
                        }
                        val result =
                            when (request.operation) {
                                1 -> {
                                    resolve(handle).launch(expected)
                                }

                                5 -> {
                                    val slot = (args[2] as? VmValue.I32)?.value ?: return invalid()
                                    if (slot !in 1..18) return invalid()
                                    resolve(handle).launch(expected, slot - 1)
                                }

                                else -> {
                                    resolve(handle).recover(expected)
                                }
                            }
                        HostResponse.IntSuccess(result.code)
                    }
                }
            } catch (failure: PeripheralFailure) {
                HostResponse.Failure(failure.kind, failure.message)
            }
        return ProgramAddonDispatch.Completed(response)
    }

    override fun poll(maximumCompletions: Int): List<ProgramAddonCompletion> {
        require(maximumCompletions > 0)
        val active = pending ?: return emptyList()
        val result =
            try {
                val current = active.operation
                if (current == null || resolve(active.handle) !== active.dock) {
                    DockOutcome.UNAVAILABLE
                } else {
                    current.poll() ?: return emptyList()
                }
            } catch (_: PeripheralFailure) {
                DockOutcome.UNAVAILABLE
            }
        reset()
        return listOf(ProgramAddonCompletion(active.identity, HostResponse.IntSuccess(result.code)))
    }

    override fun reset() {
        pending?.operation?.close()
        pending = null
    }

    // An interrupted install may have committed. Complete the old call without replaying it.
    override fun checkpoint(): ByteArray {
        val id = pending?.identity ?: return ByteArray(0)
        return ResourceCheckpointWriter()
            .apply {
                int(id.taskId)
                long(id.requestId)
            }.finish()
    }

    override fun restoreCheckpoint(state: ByteArray) {
        reset()
        if (state.isEmpty()) return
        val reader = ResourceCheckpointReader(state)
        val identity = VmHostRequestIdentity(reader.int(), reader.long())
        reader.finish()
        pending = Pending(identity, 0, null, null)
    }

    companion object {
        private val NAME = Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,62}")
        private val WORDS = Regex("[A-Za-z0-9_ .:-]*")
        private val change = HostOperationSchema(listOf(HostValueType.I32, HostValueType.STRING), HostValueType.I32, true)
        val SCHEMA =
            HostCapabilitySchema(
                CapabilityIdentity("compukters", "drone-dock", 1, 0),
                listOf(
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.STRING, true),
                    change,
                    change,
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.UNIT, true),
                    HostOperationSchema(
                        listOf(HostValueType.I32, HostValueType.STRING, HostValueType.STRING, HostValueType.STRING),
                        HostValueType.I32,
                        true,
                    ),
                    HostOperationSchema(listOf(HostValueType.I32, HostValueType.STRING, HostValueType.I32), HostValueType.I32, true),
                ),
            )
    }
}
