/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.impl.computer

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.entity.BlockEntity
import ru.lazyhat.compukters.core.device.computer.ProgramComputerState
import ru.lazyhat.compukters.core.device.runtime.actor.CpuLevel
import ru.lazyhat.compukters.core.device.runtime.actor.CpuUsage
import ru.lazyhat.compukters.core.device.runtime.program.ProgramResourceSnapshot
import ru.lazyhat.compukters.impl.assembly.Assembly
import ru.lazyhat.compukters.impl.assembly.AssemblyEntity
import ru.lazyhat.compukters.impl.assembly.AssemblyMenu
import ru.lazyhat.compukters.impl.assembly.BootNotice
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.CpuHeat
import ru.lazyhat.compukters.impl.assembly.GeneratorEntity
import ru.lazyhat.compukters.impl.assembly.Kind
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.assembly.Socket
import ru.lazyhat.compukters.impl.assembly.deliver
import ru.lazyhat.compukters.impl.fs.NeoForgeWorldFileSystemStores
import ru.lazyhat.compukters.impl.terminal.TerminalResourceGaugeWindow
import ru.lazyhat.compukters.impl.terminal.hasShellPrompt
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalModifier
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import java.util.concurrent.CompletableFuture

internal object AssemblyGameTestScenario {
    fun run(helper: GameTestHelper) {
        checkGenerator(helper)
        val level = helper.level
        val player = helper.makeMockServerPlayerInLevel()
        for ((i, model) in Chassis.entries.withIndex()) {
            val relative = BlockPos(i + 1, 1, 1)
            helper.setBlock(relative, model.block)
            val pos = helper.absolutePos(relative)
            val entity = level.getBlockEntity(pos) as AssemblyEntity

            fun install(
                socket: Socket,
                part: Part,
            ) {
                entity.chassis.setItem(model.sockets.indexOf(socket), ItemStack(part.item))
            }
            player.setPos(pos.center)
            val menu = entity.createMenu(1, player.inventory, player)
            check(!menu.canToggle && !menu.canInstall)
            if (model != Chassis.NETTOP) {
                check(menu.missing == "install_cpu")
                install(Socket.CPU, Part.CPU_BASIC)
                check(menu.missing == "ram")
                install(Socket.RAM, Part.RAM)
            }
            check(menu.missing == "drive")
            install(Socket.STORAGE, Part.STORAGE_II)
            check(menu.notice == BootNotice.NO_POWER && !menu.canInstall && !entity.togglePower(player))
            check(deliver(level, pos, Direction.UP, 1280) == 1280)
            check(menu.storedEnergy == 1280)
            check(menu.notice == BootNotice.NEW_DISK && !menu.canToggle && menu.canInstall)
            check(!menu.clickMenuButton(player, AssemblyMenu.POWER) && !entity.powered)
            check(!menu.clickMenuButton(player, AssemblyMenu.INSTALL))
            check(menu.clickMenuButton(player, AssemblyMenu.PREPARE_INSTALL))
            check(menu.confirming && !entity.createMenu(2, player.inventory, player).confirming)
            install(Socket.STORAGE, Part.STORAGE_II)
            check(!menu.confirming && !menu.clickMenuButton(player, AssemblyMenu.INSTALL))
            if (model == Chassis.DESKTOP) {
                val second = Socket(Kind.STORAGE, 1)
                install(second, Part.STORAGE_III)
                entity.chassis.removeItem(model.sockets.indexOf(Socket.STORAGE), 1)
                check(menu.rootSlot == 1 && menu.canInstall)
                install(Socket.STORAGE, Part.STORAGE_II)
                check(menu.rootSlot == 0)
                entity.chassis.removeItem(model.sockets.indexOf(second), 1)
            }
            val card =
                when (model) {
                    Chassis.NETTOP -> Part.LAN
                    Chassis.COMPACT -> Part.DUAL
                    Chassis.DESKTOP -> Part.QUAD
                }
            install(
                model.layout.bays.keys
                    .first(),
                card,
            )
            check(entity.togglePower(player))
            val installed = checkNotNull(entity.hardware)
            val last = model.layout.bays.size
            check(installed.ethernet.keys == (0..last).toSet())
            check(entity.createMenu(1, player.inventory, player).type == model.menu)
            val saved = entity.saveWithFullMetadata(level.registryAccess())
            val restored = BlockEntity.loadStatic(pos, level.getBlockState(pos), saved, level.registryAccess()) as AssemblyEntity
            check(restored.powered && restored.hardware == installed)
            check(restored.ethernetCentre(last) != null)
            if (model == Chassis.COMPACT) {
                val fuel = installed.nominalFuel * 10L

                fun load(level: CpuLevel): CpuLevel {
                    val available = fuel * level.percent / 100
                    return entity.sampleCpu(installed, CpuUsage(level, 10, available.toULong(), fuel, available))
                }
                repeat(40) { entity.thermalTick() }
                check(menu.celsius == CpuHeat.AMBIENT && menu.cpuPercent == 100)
                var clock = CpuLevel.FULL
                val seen = mutableSetOf(clock)
                repeat(120) {
                    if (entity.powered) {
                        clock = load(clock)
                        if (seen.add(clock) && clock == CpuLevel.P90) {
                            // Drop below 90 while still throttled. Temperature alone cannot reconstruct this state.
                            val idle = CpuUsage(clock, 60, 0uL, fuel * 6, fuel * 6 * clock.percent / 100)
                            check(entity.sampleCpu(installed, idle) == clock)
                            check(menu.celsius < CpuHeat.THROTTLE && entity.heatAlarm)
                            val warm = entity.saveWithFullMetadata(level.registryAccess())
                            val loaded =
                                BlockEntity.loadStatic(
                                    pos,
                                    level.getBlockState(pos),
                                    warm,
                                    level.registryAccess(),
                                ) as AssemblyEntity
                            check(loaded.powered && loaded.cpuPercent == clock.percent && loaded.heatAlarm)
                        }
                        if (entity.powered) {
                            check(menu.cpuPercent == clock.percent)
                            check(entity.heatAlarm == (clock != CpuLevel.FULL))
                        }
                    }
                }
                check(seen.containsAll(CpuLevel.entries)) { "Missing throttle levels: $seen" }
                check(menu.overheated && menu.notice == BootNotice.COOLING)
                check(!menu.canToggle && !menu.canInstall && !entity.togglePower(player))
                repeat(24) { entity.thermalTick() }
                check(menu.celsius >= CpuHeat.RESTART && entity.heatAlarm && !menu.canToggle)
                repeat(3) { entity.thermalTick() }
                check(menu.celsius < CpuHeat.RESTART && !entity.heatAlarm && menu.canToggle && !entity.powered)
                check(entity.togglePower(player))
                val before = menu.celsius
                load(CpuLevel.FULL)
                check(menu.celsius == before && menu.cpuPercent == 100)
            } else if (model == Chassis.NETTOP) {
                entity.sampleCpu(installed, CpuUsage(CpuLevel.FULL, 1000, 768000uL, 768000, 768000))
                check(menu.celsius == CpuHeat.AMBIENT && menu.cpuPercent == 100)
            }
            val disk = entity.chassis.removeItem(model.sockets.indexOf(Socket.STORAGE), 1)
            check(!entity.powered && entity.hardware == null)
            if (model == Chassis.DESKTOP) {
                val second = model.sockets.indexOf(Socket(Kind.STORAGE, 1))
                entity.chassis.setItem(second, disk.copy())
                entity.chassis.setItem(model.sockets.indexOf(Socket.STORAGE), disk)
                check(menu.notice == BootNotice.INVALID_DISK && !menu.canInstall && !menu.canToggle)
                entity.chassis.removeItem(second, 1)
                entity.chassis.removeItem(model.sockets.indexOf(Socket.STORAGE), 1)
            }
        }
        boot(helper)
    }

    private fun boot(helper: GameTestHelper) {
        val level = helper.level
        val player = helper.makeMockServerPlayerInLevel()

        fun machine(model: Chassis) = level.getBlockEntity(helper.absolutePos(BlockPos(model.ordinal + 1, 1, 1))) as AssemblyEntity
        val nettop = machine(Chassis.NETTOP)
        val desktop = machine(Chassis.DESKTOP)
        val compact = machine(Chassis.COMPACT)

        fun AssemblyEntity.put(
            socket: Socket,
            stack: ItemStack,
        ) = chassis.setItem(model.sockets.indexOf(socket), stack)

        fun AssemblyEntity.take() = chassis.removeItem(model.sockets.indexOf(Socket.STORAGE), 1)
        nettop.put(Socket.STORAGE, ItemStack(Part.STORAGE_I.item))
        desktop.put(Socket.RAM, ItemStack(Part.RAM_512.item))
        desktop.put(Socket.COOLER, ItemStack(Part.COOLER.item))
        compact.put(Socket.COOLER, ItemStack(Part.COOLER.item))
        compact.put(Socket.LEFT, ItemStack(Part.RADIO.item))

        // The asynchronous VM can take thousands of accelerated GameTest ticks to finish booting.
        fun supply(entity: AssemblyEntity): GeneratorEntity {
            val pos = entity.blockPos.above()
            level.setBlockAndUpdate(pos, Assembly.generator.defaultBlockState())
            return (level.getBlockEntity(pos) as GeneratorEntity).also {
                it.fuel.setItem(0, ItemStack(Items.COAL, 64))
            }
        }
        val nettopSource = supply(nettop)
        supply(compact)
        supply(desktop)
        val data = Socket(Kind.STORAGE, 1)
        desktop.put(data, ItemStack(Part.STORAGE_IV.item))
        var current = nettop
        val sequence = helper.startSequence()
        var snapshot: CompletableFuture<TerminalState?>? = null
        var operation: CompletableFuture<Boolean>? = null

        fun awaitText(expected: String? = null) {
            sequence.thenWaitUntil {
                check(current.powered) {
                    "Power loss on ${current.model} awaiting $expected: ${current.runtimeState}, FE=${current.energy.stored}, tick=${level.gameTime}"
                }
                ComputerGameTestFixtures.paceWorkerWait(helper)
                if (snapshot == null) snapshot = current.terminalFullStateAsync()
                helper.assertTrue(snapshot!!.isDone, "pending terminal snapshot")
                val state = ComputerGameTestFixtures.awaitObservation(helper, snapshot!!) { snapshot = null }
                snapshot = null
                val text = state?.let { buildString { for (cell in it.cells) appendCodePoint(cell.codePoint) } }
                val ready =
                    if (expected == null) {
                        state?.hasShellPrompt() == true
                    } else {
                        current.runtimeState == ProgramComputerState.WaitingForInput && text?.contains(expected) == true
                    }
                helper.assertTrue(ready, "awaiting $expected on ${current.model}: ${current.runtimeState} $text")
            }
        }

        fun checkResources(observe: (ProgramResourceSnapshot.Available) -> Unit = {}) {
            var pending: CompletableFuture<ProgramResourceSnapshot?>? = null
            sequence.thenWaitUntil {
                if (pending == null) pending = current.resourceSnapshotAsync()
                val resources = ComputerGameTestFixtures.awaitObservation(helper, pending!!) { pending = null }
                check(resources is ProgramResourceSnapshot.Available)
                check(checkNotNull(resources.grantedGuestUnits) > 0) { "Missing CPU budget: $resources" }
                val installed = if (current === desktop) 512L else 256L
                check(resources.heapCapacityBytes == installed * 1024) { "Unexpected shared RAM: $resources" }
                check(resources.filesystemLogicalCapacityBytes == 8L * 1024 * 1024) { "Unexpected root quota: $resources" }
                observe(resources)
            }
        }

        fun input(action: () -> CompletableFuture<Boolean>) {
            sequence.thenExecute { operation = action() }
            sequence.thenWaitUntil {
                helper.assertTrue(operation!!.isDone, "terminal input pending")
                check(operation!!.join())
            }
        }

        fun command(
            text: String,
            expected: String,
        ) {
            input { current.submitTerminalTextAsync(text) }
            input { current.submitTerminalKeyAsync(TerminalKey.ENTER, TerminalKeyAction.PRESS) }
            awaitText(expected)
        }

        fun edit(path: String) = command("edit $path", "Compukters edit")

        fun save() {
            input { current.submitTerminalKeyAsync(TerminalKey.S, TerminalKeyAction.PRESS, setOf(TerminalModifier.CONTROL)) }
            input { current.submitTerminalKeyAsync(TerminalKey.X, TerminalKeyAction.PRESS, setOf(TerminalModifier.CONTROL)) }
            awaitText()
        }

        fun move(to: AssemblyEntity) {
            sequence.thenExecute { check(current.togglePower(player) && !current.powered) }
            sequence.thenWaitUntil {
                ComputerGameTestFixtures.paceWorkerWait(helper)
                helper.assertTrue(NeoForgeWorldFileSystemStores.contextSource.available(level, current.computerId()), "drive closing")
            }
            sequence.thenExecute {
                to.put(Socket.STORAGE, current.take())
                check(to.togglePower(player))
                current = to
            }
            awaitText()
        }

        sequence.thenExecute { check(nettop.togglePower(player)) }
        sequence.thenWaitUntil {
            ComputerGameTestFixtures.paceWorkerWait(helper)
            helper.assertTrue(!nettop.powered, "a blank drive must not boot or auto-install")
            val terminal = nettop.prepareTerminalAsync()
            check(nettop.terminalMachineId == null && terminal.isDone && terminal.join() == null)
        }
        sequence.thenExecute {
            player.setPos(nettop.blockPos.center)
            val menu = nettop.createMenu(1, player.inventory, player)
            check(menu.notice == BootNotice.START_FAILED)
            nettop.put(Socket.STORAGE, ItemStack(Part.STORAGE_I.item))
            check(menu.notice == BootNotice.NEW_DISK)
            check(menu.clickMenuButton(player, AssemblyMenu.PREPARE_INSTALL))
            check(menu.clickMenuButton(player, AssemblyMenu.CANCEL_INSTALL))
            check(!menu.clickMenuButton(player, AssemblyMenu.INSTALL) && !menu.powered)
            check(menu.clickMenuButton(player, AssemblyMenu.PREPARE_INSTALL))
            check(menu.clickMenuButton(player, AssemblyMenu.INSTALL))
            check(menu.notice == BootNotice.INSTALLING && !menu.confirming)
            check(!menu.clickMenuButton(player, AssemblyMenu.INSTALL))
        }
        awaitText()
        sequence.thenExecute { check(nettop.bootNotice == BootNotice.RUNNING) }
        val gauges = TerminalResourceGaugeWindow()
        checkResources { gauges.accept(it) }
        edit("portable.txt")
        checkResources {
            val load = gauges.accept(it).vmBudgetBasisPoints
            check(load != null && load > 0) { "Missing Nettop CPU load after launching edit: $it" }
        }
        input { current.submitTerminalTextAsync("portable-root") }
        awaitText("portable-root")
        save()
        sequence.thenExecute {
            check(nettop.celsius == CpuHeat.AMBIENT)
            check(nettop.energy.stored > 0 && nettopSource.remaining > 0)
        }
        move(desktop)
        checkResources()
        sequence.thenWaitUntil {
            helper.assertTrue(desktop.celsius > CpuHeat.AMBIENT, "waiting for VM heat sample")
        }
        command("ifconfig", "eth4 DOWN")
        awaitText()
        edit("portable.txt")
        awaitText("portable-root")
        save()
        edit("/mnt/data/second.txt")
        input { current.submitTerminalTextAsync("unsaved-second") }
        awaitText("unsaved-second")
        sequence.thenExecute {
            val pos = current.blockPos
            val tag = current.saveWithFullMetadata(level.registryAccess())
            val id = current.computerId()
            level.removeBlockEntity(pos)
            current = BlockEntity.loadStatic(pos, level.getBlockState(pos), tag, level.registryAccess()) as AssemblyEntity
            level.setBlockEntity(current)
            check(current.computerId() == id && current.powered)
            check(current.energy.stored > 0)
        }
        awaitText("unsaved-second")
        save()
        edit("/mnt/data/second.txt")
        awaitText("unsaved-second")
        save()
        move(compact)
        checkResources()
        command("ifconfig", "wlan0 DOWN")
        awaitText()
        edit("portable.txt")
        awaitText("portable-root")
        sequence
            .thenExecute {
                current.energy.consume(current.energy.stored)
                current.tickMachine()
                check(!current.powered && current.bootNotice == BootNotice.NO_POWER)
                check(deliver(level, current.blockPos, Direction.DOWN, 1280) == 1280)
                check(current.togglePower(player))
                current.put(Socket.STORAGE, ItemStack(Part.STORAGE_I.item))
                check(!current.powered && current.terminalMachineId == null)
            }.thenSucceed()
    }
}
