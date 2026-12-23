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
import net.minecraft.world.Container
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.phys.AABB
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent
import ru.lazyhat.compukters.core.drone.ArmClick
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.impl.terminal.DroneMenu
import ru.lazyhat.compukters.impl.terminal.TerminalTarget
import ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalModifier
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.computer.DroneBlock
import ru.lazyhat.compukters.minecraft.computer.DroneEquipment
import ru.lazyhat.compukters.minecraft.network.ComputerCableMessages
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import ru.lazyhat.compukters.minecraft.network.NetworkSwitchBlock
import java.util.concurrent.CompletableFuture
import java.util.function.Consumer

/** A switched subnet routed to a second cable, on both native transports. */
internal object ComputerNetworkGameTestScenario {
    fun run(helper: GameTestHelper) {
        val first = BlockPos(2, 2, 2)
        val second = BlockPos(6, 2, 2)
        val third = BlockPos(4, 2, 4)
        val switch = BlockPos(4, 2, 2)
        val downstream = BlockPos(6, 2, 4)
        helper.setBlock(downstream, CompuktersRegistry.NETWORK_SWITCH.get())
        helper.setBlock(first, CompuktersRegistry.COMPUTER.get())
        helper.setBlock(second, CompuktersRegistry.COMPUTER.get())
        helper.setBlock(third, CompuktersRegistry.COMPUTER.get())
        helper.setBlock(switch.below(), Blocks.STONE)
        helper.setBlock(switch, CompuktersRegistry.NETWORK_SWITCH.get())
        val a = helper.compuktersComputerBlockEntity(first)
        val b = helper.compuktersComputerBlockEntity(second)
        val c = helper.compuktersComputerBlockEntity(third)
        val fourth = BlockPos(8, 2, 2)
        val origin = BlockPos(8, 2, 3)
        helper.setBlock(
            origin,
            CompuktersRegistry.DRONE
                .get()
                .defaultBlockState()
                .setValue(ComputerBlock.FACING, Direction.NORTH),
        )
        helper.setBlock(origin.below(), Blocks.BARREL)
        helper.setBlock(fourth.below(), Blocks.BARREL)
        helper.setBlock(origin.south(), Blocks.FURNACE)

        fun barrel(pos: BlockPos) = helper.level.getBlockEntity(helper.absolutePos(pos.below())) as Container
        barrel(origin).setItem(0, ItemStack(Items.STONE, 9))
        val droneState = helper.getBlockState(origin)
        helper.assertTrue(!droneState.canOcclude(), "drone must leave adjacent faces visible")
        helper.assertTrue(helper.getBlockState(first).canOcclude(), "stationary computer still covers its neighbours")
        val position = helper.absolutePos(origin)
        for (facing in listOf(Direction.NORTH, Direction.EAST)) {
            val shape = droneState.setValue(ComputerBlock.FACING, facing).getShape(helper.level, position)
            val bounds = shape.bounds()
            helper.assertTrue(bounds.maxY < 1.0 && bounds.minY == 0.0, "drone height and runners")
            helper.assertTrue((bounds.minX == 0.0) == (facing == Direction.EAST), "drone outline follows facing")
            helper.assertTrue(shape.toAabbs().none { it.contains(0.5, 0.05, 0.5) }, "gap between runners")
        }
        var d = helper.compuktersComputerBlockEntity(origin)
        val flightCargo = requireNotNull(d.cargoInventory())
        val computers = mutableListOf(a, b, c, d)
        computers.forEach { it.prepareTerminalAsync() }
        var setup: CompletableFuture<Void>? = null
        var clientStartTick = 0L
        val clientShell = ShellPromptProbe(helper, a)
        val snapshots = arrayOfNulls<CompletableFuture<TerminalState?>>(computers.size)

        val lastOutput = Array(computers.size) { "" }
        val book = EthernetStorage.get(helper.level)
        val links = mutableListOf<Long>()
        var activeSegment = 0L
        var crossedTrunk = false

        fun link(
            from: BlockPos,
            nic: Int,
            to: BlockPos,
            port: Int,
            hub: Boolean,
            fromSwitch: Boolean = false,
        ) {
            fun plug(
                pos: BlockPos,
                socket: Int,
                switch: Boolean,
            ): CableEnd {
                val at = helper.absolutePos(pos)
                return CableEnd(CablePoint(at.x + .5, at.y + .5, at.z + .5), Termination.PLUG, EthernetJack(at.asLong(), socket, switch))
            }
            val left = plug(from, nic, fromSwitch)
            val right = plug(to, port, hub)
            links += book.nextId
            book.put(EthernetRun(book.nextId, left, right, listOf(CableSpan(listOf(left.point, right.point)))))
        }

        fun output(index: Int): String {
            val computer = computers[index]
            if (snapshots[index] == null) snapshots[index] = computer.terminalFullStateAsync()
            val future = snapshots[index]!!
            helper.assertTrue(future.isDone, "terminal $index pending, last output: ${lastOutput[index]}")
            val terminal = future.getNow(null)
            snapshots[index] = null
            helper.assertTrue(terminal != null, "network terminal snapshot is unavailable")
            return (0 until terminal!!.height)
                .joinToString("\n") { y ->
                    buildString {
                        repeat(
                            terminal.width,
                        ) { x -> appendCodePoint(terminal.cells[y * terminal.width + x].codePoint) }
                    }.trimEnd()
                }.also { lastOutput[index] = it }
        }

        fun command(
            computer: NeoForgeComputerBlockEntity,
            text: String,
        ): CompletableFuture<Void> =
            computer
                .submitTerminalTextAsync(text)
                .thenCompose { accepted ->
                    check(accepted)
                    computer.submitTerminalKeyAsync(TerminalKey.ENTER, TerminalKeyAction.PRESS)
                }.thenAccept { check(it) }

        fun launch(
            computer: NeoForgeComputerBlockEntity,
            name: String,
        ): CompletableFuture<Void> =
            computer
                .verifyForDeployAsync(fixture(name))
                .thenCompose { candidate ->
                    requireNotNull(candidate)
                    computer.executableRevisionAsync("/home/$name").thenCompose { revision ->
                        computer.deployAsync("/home/$name", requireNotNull(revision), candidate)
                    }
                }.thenCompose { computer.submitTerminalTextAsync(name) }
                .thenCompose { accepted ->
                    check(accepted)
                    computer.submitTerminalKeyAsync(TerminalKey.ENTER, TerminalKeyAction.PRESS)
                }.thenAccept { check(it) }
        val binary = requireNotNull(javaClass.getResourceAsStream("/system/programs/cmatrix")).use { it.readAllBytes() }

        fun verifyCopy(): CompletableFuture<Void> {
            val path = VmVirtualPath.of("/home/received")
            return b.fileStatAsync(path).thenCompose { stat ->
                val info = requireNotNull(stat).metadata
                check(info.logicalBytes == binary.size.toLong() && binary.size > 4000)

                fun compare(at: Int): CompletableFuture<Void> =
                    b.fileReadAsync(path, at.toLong(), 4096, info.generation).thenCompose { result ->
                        val chunk = requireNotNull(result)
                        val end = chunk.nextOffset.toInt()
                        check(end > at && binary.copyOfRange(at, end).contentEquals(chunk.bytes))
                        if (chunk.eof) {
                            check(end == binary.size)
                            CompletableFuture.completedFuture(null)
                        } else {
                            compare(end)
                        }
                    }
                compare(0)
            }
        }

        fun expect(
            index: Int,
            expected: String,
        ) {
            helper.assertTrue(setup!!.isDone, "awaiting $expected")
            setup!!.getNow(null)
            val text = output(index)
            helper.assertTrue(expected in text, "$expected missing in $text")
        }

        fun line(
            computer: NeoForgeComputerBlockEntity,
            input: String,
        ): CompletableFuture<Void> =
            computer.submitCanonicalLineAsync(input.toCharArray()).thenAccept { check(it) { "input rejected: $input" } }

        fun tab(input: String) =
            a
                .submitTerminalTextAsync(input)
                .thenCompose {
                    a.submitTerminalKeyAsync(TerminalKey.TAB, TerminalKeyAction.PRESS)
                }.thenAccept { check(it) }

        val terminal = TerminalTarget(d)

        fun observeClick(
            target: BlockPos,
            face: Direction,
            sneak: Boolean,
        ): Player {
            var actor: Player? = null
            val observe = Consumer<PlayerInteractEvent.RightClickBlock> { actor = it.entity }
            NeoForge.EVENT_BUS.addListener(PlayerInteractEvent.RightClickBlock::class.java, observe)
            try {
                requireNotNull(d.armDriver).click(helper.absolutePos(target), face, ArmClick(false, 0, -1, 0, sneak))
            } finally {
                NeoForge.EVENT_BUS.unregister(observe)
            }
            return requireNotNull(actor)
        }
        lateinit var beforeFlight: Player
        val id = d.computerId()
        val epoch = d.terminalMachineId
        var prompts = ShellPromptProbe(helper, *computers.toTypedArray())
        helper
            .startSequence()
            .thenWaitUntil {
                helper.assertTrue(
                    prompts.ready(),
                    "network computer shells are not ready",
                )
            }.thenExecute {
                setup = command(d, "net name beacon")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "naming radio peer")
                setup!!.getNow(null)
            }.thenExecute {
                setup = CompletableFuture.allOf(command(a, "net radio on 17"), command(d, "net radio on 17"))
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "starting radios")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("wlan0 channel 17" in text, text)
            }.thenExecute {
                link(first, 0, origin, 0, false)
                setup = launch(d, "drone-tether")
            }.thenWaitUntil {
                expect(3, "TETHER-OK")
                helper.assertTrue(prompts.ready() && !d.isRemoved, "tethered drone moved")
            }.thenExecute {
                book.remove(links.removeAt(links.lastIndex))
                val equipment = requireNotNull(d.cargoInventory())
                helper.setBlock(fourth.east(), Blocks.NOTE_BLOCK)
                equipment.setItem(1, ItemStack(Items.TORCH))
                equipment.setItem(2, ItemStack(Items.TORCH))
                equipment.setItem(3, ItemStack(Items.IRON_PICKAXE))
                equipment.setItem(4, ItemStack(Items.OAK_LOG))
                equipment.setItem(5, ItemStack(Items.SNOWBALL))

                // Centres just beyond the top cell and cube edges, plus a stack completely outside.
                fun looseLogs(
                    x: Double,
                    z: Double,
                    count: Int,
                ) {
                    val logs = ItemEntity(helper.level, position.x + x, position.y + 1.25, position.z + z, ItemStack(Items.OAK_LOG, count))
                    logs.setNoGravity(true)
                    logs.setDeltaMovement(0.0, 0.0, 0.0)
                    logs.setNoPickUpDelay()
                    helper.level.addFreshEntity(logs)
                }
                looseLogs(-0.05, 0.5, 2)
                looseLogs(2.05, 1.5, 3)
                looseLogs(2.5, -0.5, 3)
                equipment.setItem(DroneEquipment.FIRST, ItemStack(CompuktersRegistry.MANIPULATOR.get()))
                beforeFlight = observeClick(origin.south(), Direction.NORTH, true)
                beforeFlight.cooldowns.addCooldown(armTestItem, 100000)
                setup = launch(d, "drone-flight")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "flight deployment")
                setup!!.getNow(null)
                helper.assertTrue(d.isRemoved && helper.getBlockState(fourth).block === CompuktersRegistry.DRONE.get(), "flying to beacon")
                val target = helper.compuktersComputerBlockEntity(fourth)
                helper.assertTrue(epoch != null && target.terminalMachineId == epoch && d.terminalMachineId == null, "machine epoch")
                helper.assertTrue(target.computerId() == id && helper.getBlockState(origin).isAir, "mobile identity")
                helper.assertTrue(target.cargoInventory() === flightCargo, "flight detached the inventory")
                helper.assertTrue(requireNotNull(d.cargoInventory()).isEmpty, "retired housing retained cargo")
                d = target
                computers[3] = d
                prompts = ShellPromptProbe(helper, *computers.toTypedArray())
            }.thenWaitUntil {
                expect(3, "FLIGHT-OK")
                helper.assertTrue(requireNotNull(d.cargoInventory()).getItem(3).damageValue == 1, "iron pickaxe wear")
                val loot = helper.level.getEntitiesOfClass(ItemEntity::class.java, AABB(position).inflate(4.0))
                helper.assertTrue(loot.filter { it.item.item == Items.OAK_LOG }.sumOf { it.item.count } == 3, "pickup bounds")
                helper.assertTrue(loot.none { it.item.item == Items.FURNACE }, "collected furnace left a duplicate")
                helper.assertTrue(loot.filter { it.item.item == Items.TORCH }.sumOf { it.item.count } == 2, "filtered or prior torch lost")
                helper.assertTrue(barrel(origin).isEmpty && barrel(fourth).getItem(0).count == 6, "cargo delivery")
                helper.assertTrue(prompts.ready(), "landing")
            }.thenExecute {
                setup = command(a, "net discover")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "radio discovery")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("wlan0 peers: 1" in text && "beacon 169.254." in text, text)
            }.thenExecute {
                setup = command(a, "ping wlan0 beacon")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "radio ping")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("reply from beacon in " in text, text)
            }.thenExecute {
                setup = command(a, "net radio")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "initial signal " + lastOutput[0])
                setup!!.getNow(null)
                val text = output(0)
                // The path crosses a non-occluding switch (3) and an opaque computer (12).
                helper.assertTrue("Last RX: 67/100" in text && "Busy ticks:" in text, text)
            }.thenExecute {
                helper.setBlock(BlockPos(5, 2, 2), Blocks.STONE)
                setup = command(a, "ping wlan0 beacon")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "ping through stone")
                setup!!.getNow(null)
            }.thenExecute {
                setup = command(a, "net radio")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "attenuation through stone " + lastOutput[0])
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("Last RX: 55/100" in text, text)
            }.thenExecute {
                helper.setBlock(BlockPos(5, 2, 2), Blocks.AIR)
                setup = CompletableFuture.allOf(command(a, "net radio off"), command(d, "net radio off"))
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "stopping radios")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("wlan0 off" in text, text)
            }.thenExecute {
                link(first, 0, switch, 3, true)
                link(second, 0, switch, 1, true)
                link(third, 0, downstream, 2, true)
                link(switch, 0, downstream, 0, true, fromSwitch = true)
                setup = command(a, "ping --watch station")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "starting ping watch")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("Computer not found" in text, text)
            }.thenExecute {
                setup = command(b, "net name station")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "setting hostname")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue(text.lines().count { it.startsWith("reply from station in ") } >= 2, "waiting for replies: $text")
            }.thenExecute {
                setup =
                    a
                        .submitTerminalKeyAsync(TerminalKey.C, TerminalKeyAction.PRESS, setOf(TerminalModifier.CONTROL))
                        .thenAccept { check(it) }
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "interrupting ping watch")
                setup!!.getNow(null)
                helper.assertTrue(prompts.ready(), "ping watch did not release the shell")
            }.thenExecute {
                setup = command(a, "ifconfig")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "reading interfaces")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("eth0 UP mac " in text && "inet 169.254." in text && "eth1 DOWN" in text, text)
                helper.assertTrue(prompts.ready(), "ifconfig pending")
            }.thenExecute {
                setup = command(a, "route eth0")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "reading routes")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("169.254.0.0/16 dev eth0 src 169.254." in text && "default via" !in text, text)
                helper.assertTrue(prompts.ready(), "route pending")
            }.thenExecute {
                setup = command(a, "net discover eth0")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "discovering peers")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("eth0 peers: 2 (self excluded)" in text && "station 169.254." in text, text)
                helper.assertTrue(prompts.ready(), "discovery pending")
            }.thenExecute {
                setup = command(a, "net probe eth0 station")
            }.thenWaitUntil {
                expect(0, "service reply from station in ")
                helper.assertTrue(prompts.ready(), "probe pending")
            }.thenExecute {
                setup = command(b, "remote serve")
            }.thenWaitUntil {
                expect(1, "Waiting for one client")
            }.thenExecute {
                clientStartTick = helper.level.gameTime
                setup = command(a, "remote station")
            }.thenWaitUntil {
                // GameTest runs unpaced. Give the client worker time to start the program
                // while the server is listening, without slowing the rest of the test on failure.
                if (helper.level.gameTime - clientStartTick < 600) Thread.sleep(1)
                expect(1, "Type yes")
            }.thenExecute {
                setup =
                    a
                        .submitTerminalKeyAsync(TerminalKey.C, TerminalKeyAction.PRESS, setOf(TerminalModifier.CONTROL))
                        .thenAccept { check(it) }
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && clientShell.ready(), "interrupting first remote client")
                setup!!.getNow(null)
            }.thenExecute {
                clientStartTick = helper.level.gameTime
                setup = command(a, "remote station")
            }.thenWaitUntil {
                if (helper.level.gameTime - clientStartTick < 600) Thread.sleep(1)
                expect(1, "Request changed")
            }.thenIdle(300)
            .thenWaitUntil {
                // A retransmitted HELLO (after 240 ticks) must not replace the new request.
                val text = output(1)
                helper.assertTrue(text.lines().count { "Request changed" in it } == 1, text)
            }.thenExecute {
                setup = line(b, "yes")
            }.thenWaitUntil {
                expect(1, "Check the new number")
            }.thenExecute {
                setup = line(b, "yes")
            }.thenWaitUntil {
                expect(0, "remote>")
            }.thenExecute {
                setup = tab("cat /etc/hos")
            }.thenWaitUntil {
                expect(0, "remote> cat /etc/hostname")
            }.thenExecute {
                setup = a.submitTerminalKeyAsync(TerminalKey.ENTER, TerminalKeyAction.PRESS).thenAccept { check(it) }
            }.thenWaitUntil {
                expect(0, "\nstation\n")
            }.thenExecute {
                setup = line(a, "get /bin/cmatrix sample")
            }.thenWaitUntil {
                expect(0, "Copied ${binary.size} bytes")
            }.thenExecute {
                setup = tab("put sam")
            }.thenWaitUntil {
                expect(0, "remote> put sample")
            }.thenExecute {
                setup = command(a, "received")
            }.thenWaitUntil {
                val text = output(0)
                helper.assertTrue(text.lines().count { "Copied ${binary.size} bytes" in it } == 2, text)
            }.thenExecute {
                setup = verifyCopy()
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "checking round trip")
                setup!!.getNow(null)
            }.thenExecute {
                setup = tab("put sample rec")
            }.thenWaitUntil {
                val text = output(0)
                helper.assertTrue(text.lines().count { "remote> put sample received" in it } == 2, text)
            }.thenExecute {
                setup = a.submitTerminalKeyAsync(TerminalKey.ENTER, TerminalKeyAction.PRESS).thenAccept { check(it) }
            }.thenWaitUntil {
                expect(0, "Destination exists")
            }.thenExecute {
                setup = line(a, "exit")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone && prompts.ready(), "remote sessions still active")
                setup!!.getNow(null)
            }.thenExecute {
                link(first, 1, fourth, 1, false)
                setup = CompletableFuture.allOf(command(a, "service start netd1"), command(d, "service start netd1"))
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "starting secondary interfaces")
                setup!!.getNow(null)
                helper.assertTrue("netd1 running" in output(0), "first secondary interface pending")
            }.thenWaitUntil {
                helper.assertTrue("netd1 running" in output(3), "second secondary interface pending")
                helper.assertTrue(prompts.ready(), "secondary interfaces pending")
            }.thenIdle(40)
            .thenExecute {
                setup = command(a, "net discover eth1")
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "discovering secondary peer")
                setup!!.getNow(null)
                val text = output(0)
                helper.assertTrue("eth1 peers: 1 (self excluded)" in text && "beacon" in text, text)
                helper.assertTrue(prompts.ready(), "secondary discovery pending")
            }.thenExecute {
                setup = CompletableFuture.allOf(command(a, "service stop netd1"), command(d, "service stop netd1"))
            }.thenWaitUntil {
                helper.assertTrue(setup!!.isDone, "stopping secondary interfaces")
                setup!!.getNow(null)
                helper.assertTrue(prompts.ready(), "secondary interfaces still in use")
            }.thenExecute {
                book.remove(links.removeAt(links.lastIndex))
                // Raw-frame programs require exclusive ownership of eth0 on fresh installations.
                setup =
                    CompletableFuture.allOf(
                        *computers.map { command(it, "service disable --now netd0") }.toTypedArray(),
                    )
            }.thenWaitUntil {
                helper.assertTrue(setup?.isDone == true, "service commands pending")
                setup!!.getNow(null)
                for (i in computers.indices) {
                    if ("netd0 stopped no" !in lastOutput[i]) output(i)
                    helper.assertTrue("netd0 stopped no" in lastOutput[i], "eth0 still in use: ${lastOutput[i]}")
                }
                helper.assertTrue(prompts.ready(), "shells pending")
            }.thenExecute {
                setup =
                    CompletableFuture.allOf(
                        launch(c, "network-observer"),
                        launch(b, "network-receiver"),
                        launch(a, "network-sender"),
                    )
            }.thenWaitUntil {
                helper.assertTrue(setup?.isDone == true, "network setup is pending")
                setup!!.getNow(null)
            }.thenWaitUntil {
                val traffic = ComputerCableMessages.traffic(helper.level, links[3])
                if (traffic != null && traffic.received > 0) crossedTrunk = true
                val text = output(0)
                helper.assertTrue(text.contains("NETWORK-SENDER-OK"), "IPv4 sender failed: $text")
            }.thenWaitUntil {
                val text = output(1)
                helper.assertTrue(text.contains("NETWORK-RECEIVER-OK"), "IPv4 receiver failed: $text")
            }.thenWaitUntil {
                val text = output(2)
                helper.assertTrue(text.contains("NETWORK-OBSERVER-OK"), "IPv4 filtering failed: $text")
            }.thenWaitUntil {
                helper.assertTrue(
                    prompts.ready(),
                    "network programs have not exited",
                )
            }.thenExecute {
                val level = helper.level
                val port = helper.absolutePos(first)
                helper.assertTrue(crossedTrunk, "no activity on the switch trunk")
                val old = requireNotNull(ComputerCableMessages.segment(level, port))
                link(second, 1, fourth, 0, false)
                helper.assertTrue(old == ComputerCableMessages.segment(level, port), "unrelated link interrupted the switch")
                setup = launch(a, "network-disconnect")
            }.thenWaitUntil {
                helper.assertTrue(setup?.isDone == true, "network disconnect setup is pending")
                setup!!.getNow(null)
            }.thenWaitUntil {
                helper.assertTrue(output(0).contains("NETWORK-WAITING"), "Guest has not reached network receive")
            }.thenIdle(10)
            .thenExecute {
                val level = helper.level
                val other = helper.absolutePos(second)
                val segment = requireNotNull(ComputerCableMessages.segment(level, other))
                val before = ComputerCableMessages.interfaceRevision(level, other)
                book.remove(links.removeAt(0))
                helper.assertTrue(before == ComputerCableMessages.interfaceRevision(level, other), "resampled an unrelated computer")
                helper.assertTrue(ComputerCableMessages.segment(level, other) == segment, "another port was disconnected")
            }.thenWaitUntil {
                helper.assertTrue(output(0).contains("NETWORK-INTERRUPTED"), "Guest did not catch cable interruption as IOException")
            }.thenWaitUntil {
                helper.assertTrue(prompts.ready(), "shells pending")
            }.thenExecute {
                link(first, 0, switch, 3, true)
            }.thenIdle(5)
            .thenExecute {
                setup = launch(c, "net-listen")
            }.thenWaitUntil {
                helper.assertTrue(output(2).contains("LISTEN-READY"), "monitor pending")
            }.thenIdle(5)
            .thenExecute {
                setup = launch(a, "net-emit")
            }.thenWaitUntil {
                helper.assertTrue(output(2).contains("LISTEN-OK"), "switch did not flood unknown unicast")
            }.thenWaitUntil {
                helper.assertTrue(prompts.ready(), "monitor active")
            }.thenWaitUntil {
                val state = helper.getBlockState(switch)
                helper.assertTrue(NetworkSwitchBlock.PORTS.count { state.getValue(it) == 1 } == 3, "switch links pending")
            }.thenExecute {
                setup =
                    CompletableFuture.allOf(
                        launch(c, "net-services"),
                        launch(b, "net-router"),
                        launch(d, "net-echo"),
                    )
            }.thenWaitUntil {
                helper.assertTrue(setup?.isDone == true, "service deployment pending")
                setup!!.getNow(null)
            }.thenWaitUntil {
                val text = output(2)
                helper.assertTrue(text.contains("SERVICES-READY"), "service not ready: $text")
            }.thenWaitUntil {
                val text = output(1)
                helper.assertTrue(text.contains("ROUTER-READY"), "router not ready: $text")
            }.thenWaitUntil {
                val text = output(3)
                helper.assertTrue(text.contains("ECHO-READY"), "echo not ready: $text")
            }.thenExecute {
                setup = launch(a, "net-client")
            }.thenWaitUntil {
                val state = helper.getBlockState(switch)
                helper.assertTrue(NetworkSwitchBlock.PORTS.any { state.getValue(it) == 2 }, "no port traffic")
            }.thenWaitUntil {
                val text = output(0)
                helper.assertTrue(text.contains("SERVICES-OK"), "client failed: $text")
            }.thenWaitUntil {
                val text = output(1)
                helper.assertTrue(text.contains("ROUTED-OK"), "forwarding failed: $text")
            }.thenWaitUntil {
                val text = output(3)
                helper.assertTrue(text.contains("ECHO-OK"), "UDP echo failed: $text")
            }.thenExecute {
                val remote = helper.getBlockState(downstream)
                helper.assertTrue(remote.getValue(NetworkSwitchBlock.PORTS[0]) != 0, "trunk is dark")
                helper.assertTrue(remote.getValue(NetworkSwitchBlock.PORTS[2]) != 0, "downstream link is dark")
                activeSegment = requireNotNull(ComputerCableMessages.segment(helper.level, helper.absolutePos(first)))
                helper.setBlock(switch.below(), Blocks.REDSTONE_BLOCK)
            }.thenExecuteAfter(2) {
                helper.assertTrue(
                    ComputerCableMessages.segment(helper.level, helper.absolutePos(first)) == activeSegment,
                    "redstone pulse changed the switch segment",
                )
                helper.setBlock(switch.below(), Blocks.STONE)
            }.thenExecuteAfter(2) {
                helper.assertTrue(
                    ComputerCableMessages.segment(helper.level, helper.absolutePos(first)) == activeSegment,
                    "removing redstone interrupted the switch",
                )
                val state = helper.getBlockState(switch)
                helper.assertTrue(NetworkSwitchBlock.PORTS.count { state.getValue(it) != 0 } == 3, "switch links lost")
            }.thenExecute {
                links.forEach(book::remove)
                val level = helper.level
                val at = helper.absolutePos(fourth)
                val body = requireNotNull(level.getBlockEntity(at))
                val player = helper.makeMockServerPlayerInLevel()
                val hold = requireNotNull(d.cargoInventory())
                player.setPos(at.x + 0.5, at.y + 1.0, at.z + 0.5)
                helper.assertTrue(terminal.address == helper.absolutePos(origin), "terminal address changed")
                helper.assertTrue(terminal.current(player) === d, "terminal lost the moving drone")
                player.setPos(at.x + 10.0, at.y + 1.0, at.z + 0.5)
                helper.assertTrue(terminal.current(player) == null, "remote drone still accepts terminal input")
                player.setPos(at.x + 0.5, at.y + 1.0, at.z + 0.5)
                val actor = observeClick(fourth.east(), Direction.WEST, true)
                helper.assertTrue(actor === beforeFlight, "flight or idle timeout lost the active arm cooldown")
                helper.assertTrue(actor.cooldowns.isOnCooldown(armTestItem), "cooldown lost during flight")
                helper.assertTrue(actor === observeClick(fourth.east(), Direction.WEST, false), "repeated clicks should share a player")
                val expectedName = "Drone-${id.hashCode().toUInt()}"
                helper.assertTrue(actor.name.string == expectedName && expectedName.length <= 16, "unstable drone name")
                helper.assertTrue(actor.inventory.isEmpty && !actor.isShiftKeyDown, "stale hand or shift state")
                val driver = requireNotNull(d.armDriver)
                actor.cooldowns.addCooldown(armTestItem, 102)
                repeat(101) { driver.tick() }
                helper.assertTrue(actor.cooldowns.isOnCooldown(armTestItem), "cooldown ended early")
                driver.tick()
                helper.assertTrue(!actor.cooldowns.isOnCooldown(armTestItem), "idle player stopped ticking")
                val fresh = observeClick(fourth.east(), Direction.WEST, false)
                helper.assertTrue(fresh !== actor && fresh.uuid == actor.uuid, "idle player was not released")
                val menu = DroneMenu(1, player.inventory, hold)
                helper.assertTrue(menu.slots.size == 56, "16 cargo slots, four modules and 36 player slots")
                val arm = CompuktersRegistry.MANIPULATOR.get()
                helper.assertTrue(body.blockState.getValue(DroneBlock.MANIPULATOR), "folded arm follows the drone")
                helper.assertTrue(hold.getItem(16).item == arm, "module lost during flight")
                helper.assertTrue(!menu.slots[17].mayPlace(ItemStack(arm)), "duplicate arm allowed")
                helper.assertTrue(!menu.slots[17].mayPlace(ItemStack(Items.STONE)), "ordinary item in module slot")
                helper.assertTrue(menu.quickMoveStack(player, 16).item == arm && hold.getItem(16).isEmpty, "remove module")
                val spare = menu.slots.indexOfFirst { it.item.item == arm }
                helper.assertTrue(spare >= 20 && menu.quickMoveStack(player, spare).item == arm, "install module")
                helper.assertTrue(hold.getItem(16).item == arm, "arm placed in cargo instead of equipment")
                helper.assertTrue(menu.quickMoveStack(player, 0).count == 3 && hold.getItem(0).isEmpty, "shift-click unload")
                val loaded = menu.slots.indexOfFirst { it.item.item == Items.STONE }
                helper.assertTrue(loaded >= 20 && menu.quickMoveStack(player, loaded).count == 3, "shift-click load")
                for (slot in 1..15) hold.setItem(slot, ItemStack(Items.DIRT, 64))
                val extra = ItemStack(Items.STONE, 62)
                returnArmItems(hold, extra)
                helper.assertTrue(hold.getItem(0).count == 64 && extra.count == 1, "merge extra items into full cargo")
                helper.assertTrue(hold.getItem(17).isEmpty, "overflow entered equipment")
                for (slot in 1..15) hold.removeItemNoUpdate(slot)
                hold.setItem(0, ItemStack(Items.STONE, 3))
                val registries = level.registryAccess()
                val saved = body.saveWithFullMetadata(registries)
                val restored = requireNotNull(BlockEntity.loadStatic(at, body.blockState, saved, registries))
                helper.assertTrue(
                    saved.contains("Items") && saved.get("Items") == restored.saveWithoutMetadata(registries).get("Items"),
                    "cargo reload",
                )
                helper.setBlock(fourth, Blocks.AIR)
                val drops = level.getEntitiesOfClass(ItemEntity::class.java, AABB(at).inflate(3.0))
                helper.assertTrue(drops.filter { it.item.item == arm }.sumOf { it.item.count } == 1, "arm dropped exactly once")
                helper.assertTrue(drops.filter { it.item.item == Items.STONE }.sumOf { it.item.count } == 3, "cargo dropped exactly once")
            }.thenSucceed()
    }

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fixtures/$name.cpkt")).use {
            it.readAllBytes()
        }
}
