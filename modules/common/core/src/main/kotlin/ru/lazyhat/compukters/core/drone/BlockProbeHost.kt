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

class BlockProbeHost(
    private val read: (side: Int, details: Boolean) -> String,
) : BuiltInDevice {
    override val schema =
        HostCapabilitySchema(
            CapabilityIdentity("compukters", "block-probe", 1, 0),
            List(2) { HostOperationSchema(listOf(HostValueType.I32), HostValueType.STRING, true) },
        )

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch.Completed {
        val side = (request.arguments.singleOrNull() as? VmValue.I32)?.value
        if (request.capability != schema.identity || request.operation !in 0..1 || side == null || side !in 0..5) {
            return ProgramAddonDispatch.Completed(HostResponse.Failure(HostFailureKind.OTHER, "Invalid block probe"))
        }
        val value = read(side, request.operation == 1)
        return ProgramAddonDispatch.Completed(HostResponse.StringSuccess(if (value.length <= 16384) value else "!too_large"))
    }
}
