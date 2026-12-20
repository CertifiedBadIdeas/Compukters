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

enum class DriveAction { PROBE, FORWARD, BACK, LEFT, RIGHT, UP, DOWN, TURN_LEFT, TURN_RIGHT }

enum class DriveResult { SUCCESS, BLOCKED, OCCUPIED, UNLOADED, OUT_OF_WORLD, ATTACHED, UNAVAILABLE }

/** Built-ins use the runtime binding directly. Dispatching them must never open a positional peripheral session. */
class DriveHost(
    private val execute: (DriveAction) -> DriveResult,
) : BuiltInDevice {
    override val schema = SCHEMA

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch.Completed {
        val code = (request.arguments.singleOrNull() as? VmValue.I32)?.value
        val action = code?.let { DriveAction.entries.getOrNull(it) }
        if (request.capability != schema.identity || request.operation != 0 || action == null) {
            return ProgramAddonDispatch.Completed(HostResponse.Failure(HostFailureKind.OTHER, "Invalid drive request"))
        }
        return ProgramAddonDispatch.Completed(HostResponse.IntSuccess(execute(action).ordinal))
    }

    companion object {
        val SCHEMA =
            HostCapabilitySchema(
                CapabilityIdentity("compukters", "drone", 1, 0),
                listOf(HostOperationSchema(listOf(HostValueType.I32), HostValueType.I32, true)),
            )
    }
}
