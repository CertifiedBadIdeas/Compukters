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

package ru.lazyhat.compukters.impl.benchmark

import ru.lazyhat.compukters.core.device.computer.ProgramComputerState
import ru.lazyhat.compukters.core.device.computer.ProgramComputerStopReason
import ru.lazyhat.compukters.core.device.runtime.actor.ProgramRuntimeActorRequestException
import ru.lazyhat.compukters.core.device.runtime.actor.VmActorSubmission
import ru.lazyhat.compukters.lang.runtime.vm.TerminalCell
import ru.lazyhat.compukters.lang.runtime.vm.TerminalPosition
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VmBenchmarkTerminalTest {
    private var current = true
    private var state: ProgramComputerState = ProgramComputerState.Running
    private var screen: CompletableFuture<TerminalState?> = screen(1, "> ")
    private val commands = mutableListOf<String>()
    private val sent = CompletableFuture<Boolean>()
    private val computer =
        VmBenchmarkTerminal({ current }, { state }, { screen }) {
            commands += it.concatToString()
            sent
        }

    @Test
    fun `cold boot waits for an empty prompt and background services do not hide completion`() {
        val command = VmBenchmarkAreaCommand(VmBenchmarkAreaWorkload.CPU, 2)
        val line = command.line
        val accepted = computer.submit(command)
        state = ProgramComputerState.PoweredOff(ProgramComputerStopReason.NeverStarted)
        computer.poll(1)
        state = ProgramComputerState.Running
        screen = screen(2, "boot")
        computer.poll(10)
        assertFalse(accepted.isDone)
        assertTrue(commands.isEmpty())
        screen = screen(3, "boot", "> ")
        computer.poll(20)
        computer.poll(30)
        assertEquals(listOf(line), commands)
        sent.complete(true)
        assertTrue(accepted.getNow(false))
        state = ProgramComputerState.WaitingForInput
        computer.poll(40)
        assertEquals(VmBenchmarkAreaComputerState.ACTIVE, computer.benchmarkState())
        state = ProgramComputerState.Running
        screen = screen(4, "boot", "> $line", "vmbench cpu: checksum=-365826314", "> ")
        computer.poll(50)
        assertEquals(VmBenchmarkAreaComputerState.COMPLETED, computer.benchmarkState())
        assertEquals(listOf(line), commands)
    }

    @Test
    fun `a previous acknowledgement cannot finish the next redstone run`() {
        val answer = "vmbench redstone: acknowledged transitions=4"
        screen = screen(10, answer, "> ")
        computer.submit(VmBenchmarkAreaCommand(VmBenchmarkAreaWorkload.REDSTONE, 2))
        computer.poll(0)
        sent.complete(true)
        screen = screen(11, answer, "> ")
        computer.poll(10)
        assertEquals(VmBenchmarkAreaComputerState.ACTIVE, computer.benchmarkState())
        screen = screen(12, answer, "> ", historyStart = 3)
        computer.poll(20)
        assertEquals(VmBenchmarkAreaComputerState.COMPLETED, computer.benchmarkState())
    }

    @Test
    fun `late replies cannot submit to a replacement computer`() {
        val accepted = computer.submit(VmBenchmarkAreaCommand(VmBenchmarkAreaWorkload.CPU, 2))
        screen = CompletableFuture()
        computer.poll(0)
        assertFalse(computer.poll(20))
        current = false
        screen.complete(screen(1, "> ").getNow(null))
        assertEquals(false, accepted.getNow(true))
        assertTrue(commands.isEmpty())
    }

    @Test
    fun `wrong acknowledgement and busy shell do not count as success`() {
        screen = screen(1, "> text")
        computer.submit(VmBenchmarkAreaCommand(VmBenchmarkAreaWorkload.REDSTONE, 2))
        computer.poll(0)
        assertTrue(commands.isEmpty())
        screen = screen(2, "> ")
        computer.poll(10)
        sent.complete(true)
        screen = screen(3, "vmbench redstone: acknowledged transitions=2", "> ")
        computer.poll(20)
        assertEquals(VmBenchmarkAreaComputerState.UNAVAILABLE, computer.benchmarkState())
    }

    @Test
    fun `a missing prompt expires without accepting a later terminal reply`() {
        screen = CompletableFuture()
        val run = areaRun(listOf(computer))
        assertEquals(1, run.tick(1).pendingComputers)
        val failed = run.tick(2000)
        assertEquals(VmBenchmarkAreaStatus.FAILED, failed.status)
        assertEquals(1, failed.rejectedComputers)
        screen.complete(screen(1, "> ").getNow(null))
        assertTrue(commands.isEmpty())
    }

    @Test
    fun `a hundred staggered boots share a bounded poll budget and each receive one command`() {
        var tick = 0
        var reads = 0
        val deliveries = IntArray(100)
        val computers =
            deliveries.indices.map { index ->
                VmBenchmarkTerminal(
                    current = { true },
                    state = { ProgramComputerState.Running },
                    read = {
                        reads++
                        when {
                            tick < index -> screen(1, "boot")
                            deliveries[index] == 0 -> screen(2, "> ")
                            else -> screen(3, "vmbench cpu: checksum=1", "> ")
                        }
                    },
                    send = {
                        deliveries[index]++
                        CompletableFuture.completedFuture(true)
                    },
                )
            }
        val run = areaRun(computers)
        for (t in 1..160) {
            tick = t
            reads = 0
            run.tick(t.toLong())
            assertTrue(reads <= 16)
        }
        val done = run.snapshot(161)
        assertEquals(VmBenchmarkAreaStatus.COMPLETED, done.status)
        assertEquals(100, done.completedComputers)
        assertTrue(deliveries.all { it == 1 })
    }

    @Test
    fun `only explicit pre-admission pressure allows resubmission`() {
        var attempts = 0
        val terminal =
            VmBenchmarkTerminal({ true }, { state }, { screen }) {
                attempts++
                if (attempts == 1) {
                    CompletableFuture.failedFuture(
                        CompletionException(ProgramRuntimeActorRequestException(VmActorSubmission.MAILBOX_FULL)),
                    )
                } else {
                    sent
                }
            }
        val run = areaRun(listOf(terminal))
        assertEquals(1, run.tick(1).pendingComputers)
        run.tick(2)
        assertEquals(1, attempts)
        run.tick(10)
        assertEquals(2, attempts)
        sent.completeExceptionally(IllegalStateException("unknown outcome"))
        assertEquals(VmBenchmarkAreaStatus.FAILED, run.tick(20).status)
        assertEquals(2, attempts)
    }

    private fun areaRun(computers: List<VmBenchmarkTerminal>): VmBenchmarkAreaRun {
        val command = VmBenchmarkAreaCommand(VmBenchmarkAreaWorkload.CPU, 2)
        val deliveries = computers.map { VmBenchmarkAreaDelivery(it, it.submit(command)) }
        val size = deliveries.size
        val dispatch = VmBenchmarkAreaDispatch(size, 0, size, size, 0, CompletableFuture(), deliveries)
        return VmBenchmarkAreaRun(dispatch, VmBenchmarkAreaWorkload.CPU, 2, 0)
    }

    private fun screen(
        revision: Long,
        vararg rows: String,
        historyStart: Long = 0,
    ): CompletableFuture<TerminalState?> =
        CompletableFuture.completedFuture(
            TerminalState(
                revision,
                51,
                19,
                List(51 * 19) { i -> TerminalCell(rows.getOrNull(i / 51)?.getOrNull(i % 51)?.code ?: 32, 0, 0) },
                TerminalPosition(rows.last().length, rows.lastIndex),
                true,
                historyStart,
            ),
        )
}
