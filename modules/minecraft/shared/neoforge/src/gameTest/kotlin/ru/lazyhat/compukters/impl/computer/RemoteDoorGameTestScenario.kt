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
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.assembly.Assembly
import ru.lazyhat.compukters.impl.assembly.AssemblyEntity
import ru.lazyhat.compukters.impl.assembly.BootNotice
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.GeneratorEntity
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.assembly.Socket
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import ru.lazyhat.compukters.minecraft.network.point

internal object RemoteDoorGameTestScenario {
    fun run(
        helper: GameTestHelper,
        wired: Boolean = false,
    ) {
        val crafting = if (wired) SurvivalCrafting(helper) else null
        val level = helper.level
        val player = helper.makeMockServerPlayerInLevel()
        val sequence = helper.startSequence()

        fun install(x: Int): AssemblyEntity {
            val pos = helper.absolutePos(BlockPos(x, 1, 2))
            val model = Chassis.NETTOP
            level.setBlockAndUpdate(pos, model.block.defaultBlockState().setValue(ComputerBlock.FACING, Direction.NORTH))
            val computer = level.getBlockEntity(pos) as AssemblyEntity
            val rear = pos.south()
            level.setBlockAndUpdate(rear, Assembly.generator.defaultBlockState())
            (level.getBlockEntity(rear) as GeneratorEntity).fuel.setItem(0, ItemStack(Items.COAL, 64))
            computer.chassis.setItem(model.sockets.indexOf(Socket.STORAGE), ItemStack(Part.STORAGE_I.item))
            val bays = model.layout.bays
            computer.chassis.setItem(model.sockets.indexOf(bays.keys.single()), crafting?.craftLanCard() ?: ItemStack(Part.RADIO.item))
            sequence.thenWaitUntil {
                helper.assertTrue(computer.bootNotice == BootNotice.NEW_DISK, "Waiting for power at $pos")
            }
            sequence.thenExecute {
                player.setPos(pos.center)
                check(computer.togglePower(player, install = true))
            }
            return computer
        }

        val sender = install(2)
        val receiver = install(7)
        val cable = if (wired) connect(helper, sender, receiver) else null
        val buttonPos = sender.blockPos.west()
        val doorPos = receiver.blockPos.east()
        val button = Blocks.STONE_BUTTON as ButtonBlock
        level.setBlockAndUpdate(buttonPos.below(), Blocks.STONE.defaultBlockState())
        level.setBlockAndUpdate(buttonPos, button.defaultBlockState().setValue(BlockStateProperties.ATTACH_FACE, AttachFace.FLOOR))
        level.setBlockAndUpdate(doorPos.below(), Blocks.STONE.defaultBlockState())
        val door = Blocks.IRON_DOOR.defaultBlockState()
        level.setBlock(doorPos, door, 18)
        level.setBlockAndUpdate(doorPos.above(), door.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER))

        fun press() {
            sequence.thenExecute {
                button.press(level.getBlockState(buttonPos), level, buttonPos, player)
                check(level.getSignal(buttonPos, Direction.WEST) == 15)
            }
        }

        fun awaitDoor(open: Boolean) {
            sequence.thenWaitUntil {
                for (pos in listOf(doorPos, doorPos.above())) {
                    val state = level.getBlockState(pos)
                    check(state.block == Blocks.IRON_DOOR)
                    helper.assertTrue(
                        state.getValue(BlockStateProperties.OPEN) == open,
                        "Expected open=$open at $pos, remote=${sender.runtimeState}, gate=${receiver.runtimeState}",
                    )
                }
            }
        }

        val gate = AssemblyTerminal(helper, sequence) { receiver }
        val remote = AssemblyTerminal(helper, sequence) { sender }
        gate.awaitText()
        gate.command("net name porch", "name porch")
        if (!wired) gate.command("net radio on 17", "wlan0 channel 17")
        gate.compileExample("gate", "Tasks.sleepTicks(60)")
        remote.awaitText()
        if (!wired) remote.command("net radio on 17", "wlan0 channel 17")
        remote.compileExample("button", "Redstone.left.await(0)")
        remote.command("button", "Button ready", waitingForInput = false)
        // The receiver is online but has no service yet. The remote must survive a failed send.
        press()
        remote.awaitText("No confirmation", waitingForInput = false)
        awaitDoor(false)
        gate.command("gate", "Gate ready", waitingForInput = false)
        press()
        awaitDoor(true)
        remote.awaitText("Queued", waitingForInput = false)
        awaitDoor(false)

        remote.interrupt()
        val device = if (wired) "eth1" else "wlan0"
        remote.command("net discover $device", "porch/door")
        remote.awaitText()
        // The first "Button ready" is still visible until the prompt is cleared.
        remote.command("clear")
        remote.command("button", "Button ready", waitingForInput = false)

        // The second pulse must expire even if the remote disappears while the door is open.
        press()
        awaitDoor(true)
        var opened = 0L
        sequence.thenExecute {
            opened = level.gameTime
            player.setPos(sender.blockPos.center)
            check(sender.togglePower(player) && !sender.powered)
        }
        awaitDoor(false)
        sequence.thenExecute {
            // The test observes the output once per tick, independent of the VM's phase.
            check(level.gameTime - opened >= 59) { "Door closed before the 60-tick pulse elapsed" }
            check(receiver.powered)
            player.setPos(receiver.blockPos.center)
            check(receiver.togglePower(player) && !receiver.powered)
            if (cable != null) EthernetStorage.get(level).remove(cable)
        }
        sequence.thenSucceed()
    }

    // Manual termination is covered by ComputerCableGameTestScenario. Use only the add-in ports here.
    private fun connect(
        helper: GameTestHelper,
        sender: AssemblyEntity,
        receiver: AssemblyEntity,
    ): Long {
        fun plug(computer: AssemblyEntity): CableEnd {
            val jack = EthernetJack(computer.blockPos.asLong(), 1, false)
            return CableEnd(checkNotNull(computer.ethernetCentre(1)).point(), Termination.PLUG, jack)
        }
        val left = plug(sender)
        val right = plug(receiver)
        val book = EthernetStorage.get(helper.level)
        val id = book.nextId
        book.put(EthernetRun(id, left, right, listOf(CableSpan(listOf(left.point, right.point)))))
        return id
    }
}
