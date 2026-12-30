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
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.state.properties.AttachFace
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import ru.lazyhat.compukters.impl.assembly.Assembly
import ru.lazyhat.compukters.impl.assembly.AssemblyEntity
import ru.lazyhat.compukters.impl.assembly.BootNotice
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.GeneratorEntity
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.assembly.Socket
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.computer.ComputerPeripheralIdentity
import ru.lazyhat.compukters.minecraft.display.DisplayBlockEntity
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralNames

internal object DisplayCounterGameTestScenario {
    fun run(helper: GameTestHelper) {
        val level = helper.level
        val player = helper.makeMockServerPlayerInLevel()
        val origin = BlockPos(2, 1, 2)
        val pos = helper.absolutePos(origin)
        val model = Chassis.NETTOP
        level.setBlockAndUpdate(pos, model.block.defaultBlockState().setValue(ComputerBlock.FACING, Direction.NORTH))
        val computer = level.getBlockEntity(pos) as AssemblyEntity
        computer.chassis.setItem(model.sockets.indexOf(Socket.STORAGE), ItemStack(Part.STORAGE_I.item))
        helper.setBlock(origin.south(), Assembly.generator)
        (level.getBlockEntity(pos.south()) as GeneratorEntity).fuel.setItem(0, ItemStack(Items.COAL, 64))
        val button = Blocks.STONE_BUTTON as ButtonBlock
        val left = pos.west()
        helper.setBlock(origin.west().below(), Blocks.STONE)
        level.setBlockAndUpdate(left, button.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR))
        helper.setBlock(origin.east(), CompuktersRegistry.DISPLAY.get())
        val terminal = AssemblyTerminal(helper) { computer }
        val sequence = terminal.sequence
        sequence.thenWaitUntil { helper.assertTrue(computer.bootNotice == BootNotice.NEW_DISK, "waiting for generator") }
        sequence.thenExecute {
            player.setPos(pos.center)
            check(computer.togglePower(player, install = true))
        }
        terminal.awaitText()
        terminal.compileExample("counter", "Counter ready")

        fun checkCounter(
            command: String,
            target: BlockPos,
        ) {
            terminal.command(command, "Counter ready", waitingForInput = false)
            var previous: ByteArray? = null

            fun waitForUpdate() {
                sequence.thenWaitUntil {
                    val display = level.getBlockEntity(helper.absolutePos(target)) as DisplayBlockEntity
                    val pixels = display.snapshotUpdate()?.rgb
                    helper.assertTrue(
                        pixels != null && pixels.any { it != 0.toByte() } && !pixels.contentEquals(previous),
                        "waiting for counter on $target",
                    )
                    previous = pixels
                }
            }
            waitForUpdate()
            repeat(2) {
                sequence.thenExecute { button.press(level.getBlockState(left), level, left, player) }
                waitForUpdate()
                sequence.thenWaitUntil { helper.assertTrue(level.getSignal(left, Direction.WEST) == 0, "button still pressed") }
            }
            terminal.interrupt()
        }

        checkCounter("counter", origin.east())
        val remote = origin.east(3)
        sequence.thenExecute {
            helper.setBlock(origin.east(), Blocks.AIR)
            helper.setBlock(remote, CompuktersRegistry.DISPLAY.get())
            PeripheralNetworkGameTestFixtures.bind(helper, origin, remote)
            ComputerPeripheralNames.setName(
                level,
                ComputerPeripheralIdentity("compukters-display", helper.absolutePos(remote), "text"),
                "panel",
            )
        }
        checkCounter("counter panel", remote)
        sequence.thenSucceed()
    }
}
