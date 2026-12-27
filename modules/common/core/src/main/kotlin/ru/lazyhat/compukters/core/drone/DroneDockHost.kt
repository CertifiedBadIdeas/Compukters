/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.drone

import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.device.runtime.peripheral.PeripheralFailure
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostOperationSchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.capability.HostValueType
import ru.lazyhat.compukters.lang.runtime.vm.CapabilityIdentity
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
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
}

interface DroneDockEndpoint {
    fun status(): String

    fun launch(expected: UUID): DockOutcome

    fun recover(expected: UUID): DockOutcome
}

class DroneDockHost(
    private val resolve: (Int) -> DroneDockEndpoint,
    private val release: (Int) -> Unit,
) : ProgramAddonHost {
    override val capabilitySchemas = listOf(SCHEMA)

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch.Completed {
        fun invalid() = ProgramAddonDispatch.Completed(HostResponse.Failure(HostFailureKind.OTHER, "Invalid drone dock request"))
        if (request.capability != SCHEMA.identity || request.operation !in 0..3) return invalid()
        val args = request.arguments
        val handle = (args.firstOrNull() as? VmValue.I32)?.value ?: return invalid()
        if (handle <= 0 || args.size != (if (request.operation in 1..2) 2 else 1)) return invalid()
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
                        val dock = resolve(handle)
                        val result = if (request.operation == 1) dock.launch(expected) else dock.recover(expected)
                        HostResponse.IntSuccess(result.code)
                    }
                }
            } catch (failure: PeripheralFailure) {
                HostResponse.Failure(failure.kind, failure.message)
            }
        return ProgramAddonDispatch.Completed(response)
    }

    override fun reset() = Unit

    override fun checkpoint() = ByteArray(0)

    companion object {
        private val change = HostOperationSchema(listOf(HostValueType.I32, HostValueType.STRING), HostValueType.I32, true)
        val SCHEMA =
            HostCapabilitySchema(
                CapabilityIdentity("compukters", "drone-dock", 1, 0),
                listOf(
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.STRING, true),
                    change,
                    change,
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.UNIT, true),
                ),
            )
    }
}
