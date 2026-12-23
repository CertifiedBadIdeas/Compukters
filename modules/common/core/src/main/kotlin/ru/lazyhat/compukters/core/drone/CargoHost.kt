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

interface CargoPort {
    fun count(slot: Int): Int

    fun item(slot: Int): String

    fun inspect(slot: Int): String

    fun transfer(
        push: Boolean,
        side: Int,
        slot: Int,
        count: Int,
    ): CargoTransfer
}

enum class CargoStatus { SUCCESS, NO_CONTAINER, EMPTY, FULL, UNLOADED, UNAVAILABLE }

data class CargoTransfer(
    val moved: Int,
    val status: CargoStatus,
) {
    init {
        require(moved in 0..99)
    }
}

class CargoHost(
    private val resolve: () -> CargoPort?,
) : BuiltInDevice {
    override val schema = SCHEMA

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch.Completed {
        fun invalid() = ProgramAddonDispatch.Completed(HostResponse.Failure(HostFailureKind.OTHER, "Invalid cargo request"))
        if (request.capability != schema.identity) return invalid()
        val args = request.arguments.map { (it as? VmValue.I32)?.value ?: return invalid() }
        val reply =
            when (request.operation) {
                0, 1, 3 -> {
                    val slot = args.singleOrNull() ?: return invalid()
                    if (slot !in 0..SIZE || (slot == 0 && request.operation != 0)) return invalid()
                    val cargo = resolve()
                    when {
                        slot == 0 -> HostResponse.IntSuccess(if (cargo == null) 0 else SIZE)
                        cargo == null -> HostResponse.Failure(HostFailureKind.OTHER, "Cargo unavailable")
                        request.operation == 0 -> HostResponse.IntSuccess(cargo.count(slot))
                        request.operation == 3 -> HostResponse.StringSuccess(cargo.inspect(slot))
                        else -> HostResponse.StringSuccess(cargo.item(slot))
                    }
                }

                2 -> {
                    if (args.size != 4) return invalid()
                    val (mode, side, slot, count) = args
                    if (mode !in 0..1 || side !in 0..5 || slot !in 1..SIZE || count !in 1..99) return invalid()
                    val result = resolve()?.transfer(mode == 1, side, slot, count) ?: CargoTransfer(0, CargoStatus.UNAVAILABLE)
                    HostResponse.IntSuccess(result.status.ordinal * 100 + result.moved)
                }

                else -> {
                    return invalid()
                }
            }
        return ProgramAddonDispatch.Completed(reply)
    }

    companion object {
        const val SIZE = 16
        val SCHEMA =
            HostCapabilitySchema(
                CapabilityIdentity("compukters", "cargo", 1, 0),
                listOf(
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.I32, true),
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.STRING, true),
                    HostOperationSchema(List(4) { HostValueType.I32 }, HostValueType.I32, true),
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.STRING, true),
                ),
            )
    }
}
