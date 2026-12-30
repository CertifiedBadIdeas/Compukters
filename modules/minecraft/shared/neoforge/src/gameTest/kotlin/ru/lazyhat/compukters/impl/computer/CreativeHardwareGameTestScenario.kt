/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.computer

import net.minecraft.core.BlockPos
import net.minecraft.gametest.framework.GameTestHelper
import ru.lazyhat.compukters.core.device.runtime.program.ProgramResourceSnapshot
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.config.CompuktersServerConfig
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.lang.runtime.vm.VmGuestRam
import java.util.concurrent.CompletableFuture

internal object CreativeHardwareGameTestScenario {
    fun run(helper: GameTestHelper) {
        val desk = BlockPos(2, 2, 2)
        val pad = desk.east(2)
        helper.setBlock(desk, CompuktersRegistry.COMPUTER.get())
        helper.setBlock(pad, CompuktersRegistry.DRONE.get())
        val creative = helper.compuktersComputerBlockEntity(desk)
        val drone = helper.compuktersComputerBlockEntity(pad)
        creative.prepareTerminalAsync()
        drone.prepareTerminalAsync()
        val prompts = ShellPromptProbe(helper, creative, drone)
        val sequence = helper.startSequence()
        sequence.thenWaitUntil { helper.assertTrue(prompts.ready(), "waiting for creative computer and drone") }

        fun checkHardware(
            machine: NeoForgeComputerBlockEntity,
            bytes: Int,
            fuel: Int,
        ) {
            // Grant counters are captured on submission, even if both replies arrive later.
            lateinit var before: CompletableFuture<ProgramResourceSnapshot?>
            lateinit var after: CompletableFuture<ProgramResourceSnapshot?>
            sequence.thenExecute { before = machine.resourceSnapshotAsync() }
            sequence.thenExecuteAfter(1) { after = machine.resourceSnapshotAsync() }
            sequence.thenWaitUntil {
                helper.assertTrue(before.isDone && after.isDone, "waiting for resource snapshots")
                val first = before.join() as ProgramResourceSnapshot.Available
                val second = after.join() as ProgramResourceSnapshot.Available
                check(second.heapCapacityBytes == bytes.toLong()) { "Unexpected RAM at ${machine.blockPos}: $second" }
                val grant = checkNotNull(second.grantedGuestUnits) - checkNotNull(first.grantedGuestUnits)
                check(grant == fuel.toLong()) { "Expected $fuel per tick at ${machine.blockPos}, got $grant" }
            }
        }

        val ceiling = CompuktersServerConfig.capacityGovernorConfig().fuelPerComputerPerTick
        checkHardware(creative, 4 * 1024 * 1024, minOf(Part.CPU_EXTREME.fuelPerTick, ceiling))
        checkHardware(drone, VmGuestRam.DEFAULT.bytes, ceiling)
        sequence.thenSucceed()
    }
}
