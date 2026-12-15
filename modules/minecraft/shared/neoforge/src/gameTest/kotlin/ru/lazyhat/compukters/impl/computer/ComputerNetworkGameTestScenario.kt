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
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.level.block.Blocks
import ru.lazyhat.compukters.core.device.computer.ProgramComputerState
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import ru.lazyhat.compukters.minecraft.network.ComputerCableMessages
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import ru.lazyhat.compukters.minecraft.network.NetworkSwitchBlock
import java.util.concurrent.CompletableFuture

/** A passive bus and a switched subnet routed to a second cable, on both native transports. */
internal object ComputerNetworkGameTestScenario {
    fun run(helper: GameTestHelper) {
        // An external passive bus fixture exercises sniffing without a production bus item.
        ru.lazyhat.compukters.minecraft.peripheral.PeripheralCableBlocks
            .register { Blocks.BLUE_WOOL }
        val first = BlockPos(2, 2, 2)
        val second = BlockPos(6, 2, 2)
        val third = BlockPos(4, 2, 4)
        val cables = (3..5).map { BlockPos(it, 2, 2) } + BlockPos(4, 2, 3)
        helper.setBlock(first, CompuktersRegistry.COMPUTER.get())
        helper.setBlock(second, CompuktersRegistry.COMPUTER.get())
        helper.setBlock(third, CompuktersRegistry.COMPUTER.get())
        cables.forEach {
            helper.setBlock(it.below(), Blocks.STONE)
            helper.setBlock(it, Blocks.BLUE_WOOL)
        }
        val a = helper.compuktersComputerBlockEntity(first)
        val b = helper.compuktersComputerBlockEntity(second)
        val c = helper.compuktersComputerBlockEntity(third)
        val fourth = BlockPos(8, 2, 2)
        helper.setBlock(fourth, CompuktersRegistry.COMPUTER.get())
        val d = helper.compuktersComputerBlockEntity(fourth)
        val computers = listOf(a, b, c, d)
        computers.forEach { it.prepareTerminalAsync() }
        var setup: CompletableFuture<Void>? = null
        val snapshots = arrayOfNulls<CompletableFuture<TerminalState?>>(computers.size)

        val lastOutput = Array(computers.size) { "" }
        val book = EthernetStorage.get(helper.level)
        val links = mutableListOf<Long>()

        fun link(
            from: BlockPos,
            nic: Int,
            to: BlockPos,
            port: Int,
            hub: Boolean,
        ) {
            fun plug(
                pos: BlockPos,
                socket: Int,
                switch: Boolean,
            ): CableEnd {
                val at = helper.absolutePos(pos)
                return CableEnd(CablePoint(at.x + .5, at.y + .5, at.z + .5), Termination.PLUG, EthernetJack(at.asLong(), socket, switch))
            }
            val left = plug(from, nic, false)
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
        helper
            .startSequence()
            .thenWaitUntil {
                helper.assertTrue(
                    computers.all { it.runtimeState == ProgramComputerState.WaitingForInput },
                    "network computer shells are not ready",
                )
            }.thenExecute {
                // Raw-frame programs require exclusive ownership of eth0 on fresh installations.
                setup =
                    CompletableFuture.allOf(
                        *computers
                            .map { computer ->
                                computer
                                    .submitTerminalTextAsync("service disable --now netd0")
                                    .thenCompose { accepted ->
                                        check(accepted)
                                        computer.submitTerminalKeyAsync(TerminalKey.ENTER, TerminalKeyAction.PRESS)
                                    }.thenAccept { check(it) }
                            }.toTypedArray(),
                    )
            }.thenWaitUntil {
                helper.assertTrue(setup?.isDone == true, "service commands pending")
                setup!!.getNow(null)
                for (i in computers.indices) {
                    if ("netd0 stopped no" !in lastOutput[i]) output(i)
                    helper.assertTrue("netd0 stopped no" in lastOutput[i], "eth0 still in use: ${lastOutput[i]}")
                }
                helper.assertTrue(computers.all { it.runtimeState == ProgramComputerState.WaitingForInput }, "shells pending")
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
                    computers.all { it.runtimeState == ProgramComputerState.WaitingForInput },
                    "network programs have not exited",
                )
            }.thenExecute {
                val level = helper.level
                val port = helper.absolutePos(first)
                val old = requireNotNull(ComputerCableMessages.segment(level, port))
                helper.setBlock(BlockPos(3, 2, 5).below(), Blocks.STONE)
                helper.setBlock(BlockPos(3, 2, 5), Blocks.BLUE_WOOL)
                helper.assertTrue(old == ComputerCableMessages.segment(level, port), "unrelated cable interrupted the bus")
                setup = launch(a, "network-disconnect")
            }.thenWaitUntil {
                helper.assertTrue(setup?.isDone == true, "network disconnect setup is pending")
                setup!!.getNow(null)
            }.thenWaitUntil {
                helper.assertTrue(output(0).contains("NETWORK-WAITING"), "Guest has not reached network receive")
            }.thenIdle(10)
            .thenExecute {
                helper.setBlock(cables[1], Blocks.AIR)
                ru.lazyhat.compukters.minecraft.network.ComputerCableLinks
                    .invalidate(helper.level)
                ComputerCableMessages.changed(helper.level, helper.absolutePos(cables[1]), true)
                helper.setBlock(cables[1], Blocks.BLUE_WOOL)
            }.thenWaitUntil {
                helper.assertTrue(output(0).contains("NETWORK-INTERRUPTED"), "Guest did not catch cable interruption as IOException")
            }.thenWaitUntil {
                helper.assertTrue(computers.all { it.runtimeState == ProgramComputerState.WaitingForInput }, "shells pending")
            }.thenExecute {
                setup = launch(c, "net-listen")
            }.thenWaitUntil {
                helper.assertTrue(output(2).contains("LISTEN-READY"), "monitor pending")
            }.thenIdle(5)
            .thenExecute {
                setup = launch(a, "net-emit")
            }.thenWaitUntil {
                helper.assertTrue(output(2).contains("LISTEN-OK"), "passive bus missed unicast")
            }.thenWaitUntil {
                helper.assertTrue(computers.all { it.runtimeState == ProgramComputerState.WaitingForInput }, "monitor active")
            }.thenExecute {
                cables.forEach { helper.setBlock(it, Blocks.AIR) }
                helper.setBlock(cables[1], CompuktersRegistry.NETWORK_SWITCH.get())
                helper.setBlock(cables[1].below(), Blocks.REDSTONE_BLOCK)
                link(first, 0, cables[1], 3, true)
                link(second, 0, cables[1], 1, true)
                link(third, 0, cables[1], 2, true)
                link(second, 1, fourth, 0, false)
            }.thenWaitUntil {
                val state = helper.getBlockState(cables[1])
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
                val state = helper.getBlockState(cables[1])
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
                helper.setBlock(cables[1].below(), Blocks.STONE)
            }.thenWaitUntil {
                val state = helper.getBlockState(cables[1])
                helper.assertTrue(NetworkSwitchBlock.PORTS.all { state.getValue(it) == 0 }, "unpowered switch still lit")
            }.thenExecute { links.forEach(book::remove) }
            .thenSucceed()
    }

    private fun fixture(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fixtures/$name.cpkt")).use {
            it.readAllBytes()
        }
}
