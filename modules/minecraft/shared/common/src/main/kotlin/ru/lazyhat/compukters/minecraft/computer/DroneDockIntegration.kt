/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import ru.lazyhat.compukters.core.device.runtime.peripheral.PeripheralEndpoint
import ru.lazyhat.compukters.core.drone.DroneDockEndpoint
import ru.lazyhat.compukters.core.drone.DroneDockHost
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralContract
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralNetworkAccess

object DroneDockIntegration {
    private const val PROVIDER = "compukters-dock"
    private const val DEVICE = "drone_dock"
    private val contract =
        ComputerPeripheralContract<DroneDockEndpoint>(
            "compukter:drone_dock",
            PROVIDER,
            DEVICE,
            false,
            "compukter.drone.DroneDock",
        ) { level, position, identity ->
            val owner = level.getBlockEntity(position) as? ComputerBlockEntity ?: return@ComputerPeripheralContract null
            val epoch = owner.terminalMachineId ?: return@ComputerPeripheralContract null
            val at = identity.anchor
            if (!level.hasChunkAt(at)) return@ComputerPeripheralContract null
            val dock = level.getBlockEntity(at) as? DroneDockStorage ?: return@ComputerPeripheralContract null
            val stamp = PeripheralNetworkAccess.instance(dock, true) ?: return@ComputerPeripheralContract null
            PeripheralEndpoint(dock, dock, stamp.toString()) {
                !owner.isRemoved && owner.terminalMachineId == epoch && owner.peripheralResourcesAvailable() &&
                    level.hasChunkAt(position) && level.getBlockEntity(position) === owner &&
                    !dock.isRemoved && level.hasChunkAt(at) && level.getBlockEntity(at) === dock
            }
        }

    fun register() {
        ComputerAddonHosts.registerPeripheral(
            factory =
                ComputerPeripheralHostFactory { level, position, _, peripherals ->
                    DroneDockHost(
                        { peripherals.endpoint(contract, it) },
                        { peripherals.close(contract, it) },
                    ) { endpoint, id, program, args ->
                        val dock = endpoint as DroneDockStorage
                        val owner = level.getBlockEntity(position) as? ComputerBlockEntity
                        val target = dock.releasedDrone(id)
                        if (owner == null || target == null || owner === target) {
                            null
                        } else {
                            DroneInstallation(owner, dock, target, id, program, args)
                        }
                    }
                },
            registrationIdentity = this,
            contracts = listOf(contract),
            peripheralProvider =
                ComputerPeripheralProvider { level, position, _ ->
                    if (level.hasChunkAt(position) && level.getBlockEntity(position) is DroneDockStorage) {
                        ComputerPeripheralIdentity(PROVIDER, position.immutable(), DEVICE)
                    } else {
                        null
                    }
                },
        )
    }
}
