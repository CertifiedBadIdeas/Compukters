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
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.properties.AttachFace
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import ru.lazyhat.compukters.core.device.computer.ComputerHardware.Cooling
import ru.lazyhat.compukters.impl.assembly.Assembly
import ru.lazyhat.compukters.impl.assembly.AssemblyEntity
import ru.lazyhat.compukters.impl.assembly.AssemblyMenu
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.GeneratorEntity
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.assembly.Socket
import ru.lazyhat.compukters.impl.fs.NeoForgeWorldFileSystemStores
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock

internal object ChassisDoorGameTestScenario {
    fun run(helper: GameTestHelper) {
        val level = helper.level
        val player = helper.makeMockServerPlayerInLevel()
        val pos = helper.absolutePos(BlockPos(2, 1, 2))
        val facing = listOf(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST)
        val button = Blocks.STONE_BUTTON as ButtonBlock
        for (side in facing) level.setBlockAndUpdate(pos.relative(side).below(), Blocks.STONE.defaultBlockState())
        for (model in Chassis.entries) {
            val state = model.block.defaultBlockState()
            check(state.isSignalSource && !state.isRedstoneConductor(level, pos))
        }
        level.setBlockAndUpdate(pos, Chassis.NETTOP.block.defaultBlockState())
        var computer = level.getBlockEntity(pos) as AssemblyEntity
        player.setPos(pos.center)
        val kit = SurvivalCrafting(helper).craftUpgradeKit()
        computer.chassis.setItem(computer.model.sockets.indexOf(Socket.STORAGE), kit.storage)
        val terminal = AssemblyTerminal(helper) { computer }
        val sequence = terminal.sequence

        fun layout(front: Direction) {
            for (side in facing) {
                val neighbor = pos.relative(side)
                level.setBlockAndUpdate(neighbor.above(), Blocks.AIR.defaultBlockState())
                level.setBlockAndUpdate(neighbor, Blocks.AIR.defaultBlockState())
            }
            level.setBlockAndUpdate(pos, computer.blockState.setValue(ComputerBlock.FACING, front))
            val rear = pos.relative(front.opposite)
            level.setBlockAndUpdate(rear, Assembly.generator.defaultBlockState())
            (level.getBlockEntity(rear) as GeneratorEntity).fuel.setItem(0, ItemStack(Items.COAL, 64))
            level.setBlockAndUpdate(
                pos.relative(front.counterClockWise),
                button.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR),
            )
            val door = pos.relative(front.clockWise)
            val state = Blocks.IRON_DOOR.defaultBlockState()
            level.setBlock(door, state, 18)
            level.setBlockAndUpdate(door.above(), state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER))
        }

        fun press(front: Direction) {
            val left = pos.relative(front.counterClockWise)
            button.press(level.getBlockState(left), level, left, player)
            check(level.getSignal(left, front.counterClockWise) == 15)
        }

        fun checkDoor(
            front: Direction,
            open: Boolean,
        ) {
            val right = front.clockWise
            val expected = if (open) 15 else 0
            check(level.getSignal(pos, right.opposite) == expected)
            check(level.getDirectSignal(pos, right.opposite) == 0)
            for (half in DoubleBlockHalf.entries) {
                val door = pos.relative(right).above(if (half == DoubleBlockHalf.UPPER) 1 else 0)
                val state = level.getBlockState(door)
                check(state.block == Blocks.IRON_DOOR && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == half)
                check(state.getValue(BlockStateProperties.OPEN) == open) { "Door $half facing $front expected open=$open" }
            }
        }

        fun awaitDoor(
            front: Direction,
            open: Boolean,
        ) {
            sequence.thenWaitUntil {
                val input = level.getSignal(pos.relative(front.counterClockWise), front.counterClockWise)
                val output = level.getSignal(pos, front.clockWise.opposite)
                val expected = if (open) 15 else 0
                helper.assertTrue(input == expected && output == expected, "$front expected $expected, input=$input output=$output")
                checkDoor(front, open)
            }
        }

        fun awaitDriveRelease() {
            sequence.thenWaitUntil {
                ComputerGameTestFixtures.paceWorkerWait(helper)
                helper.assertTrue(NeoForgeWorldFileSystemStores.contextSource.available(level, computer.computerId()), "drive closing")
            }
        }

        layout(Direction.NORTH)
        press(Direction.NORTH)
        checkDoor(Direction.NORTH, false)
        awaitDoor(Direction.NORTH, false)
        sequence.thenExecute { check(computer.togglePower(player, install = true)) }
        terminal.awaitText()
        sequence.thenExecute {
            press(Direction.NORTH)
            checkDoor(Direction.NORTH, false)
        }
        awaitDoor(Direction.NORTH, false)
        terminal.compileExample("door", "Redstone.right.set(15)")
        terminal.command("door", "Door ready", waitingForInput = false)

        for (front in facing) {
            if (front != Direction.NORTH) sequence.thenExecute { layout(front) }
            repeat(2) {
                sequence.thenExecute { press(front) }
                awaitDoor(front, true)
                awaitDoor(front, false)
            }
        }
        sequence.thenExecute { press(Direction.WEST) }
        awaitDoor(Direction.WEST, true)
        sequence.thenExecute {
            computer.energy.consume(computer.energy.stored)
            computer.tickMachine()
            check(!computer.powered)
            checkDoor(Direction.WEST, false)
        }
        awaitDoor(Direction.WEST, false)

        // Reload the unpowered case and run the installed program without reinstalling or compiling.
        awaitDriveRelease()
        sequence.thenExecute {
            val tag = computer.saveWithFullMetadata(level.registryAccess())
            level.removeBlockEntity(pos)
            computer = BlockEntity.loadStatic(pos, level.getBlockState(pos), tag, level.registryAccess()) as AssemblyEntity
            level.setBlockEntity(computer)
            check(!computer.powered && computer.togglePower(player))
        }
        terminal.awaitText()
        terminal.command("door", "Door ready", waitingForInput = false)
        sequence.thenExecute {
            level.setBlockAndUpdate(pos.relative(Direction.SOUTH), Blocks.REDSTONE_BLOCK.defaultBlockState())
        }
        awaitDoor(Direction.WEST, true)
        terminal.interrupt()
        sequence.thenExecute {
            checkDoor(Direction.WEST, true)
            check(computer.togglePower(player) && !computer.powered)
            checkDoor(Direction.WEST, false)
        }

        fun upgrade(case: ItemStack) {
            awaitDriveRelease()
            sequence.thenExecute {
                val original = computer.createMenu(1, player.inventory, player)

                fun remove(socket: Socket) {
                    val removed = original.quickMoveStack(player, original.sockets.indexOf(socket))
                    check(!removed.isEmpty && original.stack(socket).isEmpty)
                }

                remove(Socket.STORAGE)
                if (computer.model == Chassis.COMPACT) {
                    remove(Socket.COOLER)
                    remove(Socket.CPU)
                    remove(Socket.RAM)
                    player.inventory.setItem(9, kit.airCooler)
                    player.inventory.setItem(10, kit.dataDrive)
                } else {
                    player.inventory.setItem(9, kit.cpu)
                    player.inventory.setItem(10, kit.heatsink)
                    player.inventory.setItem(11, kit.ram)
                }
                level.setBlockAndUpdate(pos, (case.item as BlockItem).block.defaultBlockState())
                computer = level.getBlockEntity(pos) as AssemblyEntity
                layout(Direction.NORTH)
                val top = pos.above()
                level.setBlockAndUpdate(top, Assembly.generator.defaultBlockState())
                (level.getBlockEntity(top) as GeneratorEntity).fuel.setItem(0, ItemStack(Items.COAL, 64))
                val menu = computer.createMenu(2, player.inventory, player)

                fun install(part: Part) {
                    val slot = menu.slots.indices.single { it >= menu.sockets.size && part.matches(menu.slots[it].item) }
                    check(part.matches(menu.quickMoveStack(player, slot)) && !menu.slots[slot].hasItem()) { "Cannot install $part" }
                }

                install(Part.CPU_BASIC)
                val desktop = computer.model == Chassis.DESKTOP
                check(menu.accepts(Socket.COOLER, kit.airCooler) == desktop)
                install(if (desktop) Part.COOLER_AIR else Part.COOLER)
                install(Part.RAM_512)
                install(Part.STORAGE_I)
                if (desktop) install(Part.STORAGE_IV)
                check(Part.STORAGE_I.matches(menu.stack(Socket.STORAGE)))
            }
            sequence.thenWaitUntil {
                val menu = computer.createMenu(2, player.inventory, player)
                helper.assertTrue(menu.canToggle, "${computer.model} waiting for power or drive: ${menu.notice}")
                check(menu.clickMenuButton(player, AssemblyMenu.POWER))
                val hardware = checkNotNull(computer.hardware)
                check(hardware.nominalFuel == Part.CPU_BASIC.fuelPerTick)
                if (computer.model == Chassis.DESKTOP) {
                    check(hardware.memoryKiB == listOf(512, null))
                    check(hardware.cooling == Cooling.AIR && hardware.drivesMiB == listOf(8, 20))
                } else {
                    check(hardware.memoryKiB == listOf(512))
                    check(hardware.cooling == Cooling.PASSIVE && hardware.drivesMiB == listOf(8))
                }
            }
            terminal.awaitText()
            terminal.command("door", "Door ready", waitingForInput = false)
            sequence.thenExecute { press(Direction.NORTH) }
            awaitDoor(Direction.NORTH, true)
            awaitDoor(Direction.NORTH, false)
        }

        // Reuse the original boot drive and executable through both upgrades.
        upgrade(kit.compact)
        terminal.interrupt()
        sequence.thenExecute { check(computer.togglePower(player) && !computer.powered) }
        upgrade(kit.desktop)
        sequence.thenSucceed()
    }
}
