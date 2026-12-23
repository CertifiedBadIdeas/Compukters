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
import ru.lazyhat.compukters.impl.terminal.hasShellPrompt
import ru.lazyhat.compukters.impl.terminal.terminalRow
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

internal class VmBenchmarkAreaCommand(
    private val workload: VmBenchmarkAreaWorkload,
    private val rounds: Int,
) {
    val line = workload.command(rounds)

    fun acknowledgedBy(result: String): Boolean =
        when (workload) {
            VmBenchmarkAreaWorkload.CPU -> {
                result.startsWith(CHECKSUM) && result.removePrefix(CHECKSUM).toIntOrNull() != null
            }

            VmBenchmarkAreaWorkload.REDSTONE -> {
                result == "vmbench redstone: acknowledged transitions=${2 * rounds}"
            }
        }

    private companion object {
        const val CHECKSUM = "vmbench cpu: checksum="
    }
}

/** One physical run, confined to the server thread. Services can keep a shell at its prompt in Running. */
internal class VmBenchmarkTerminal(
    private val current: () -> Boolean,
    private val state: () -> ProgramComputerState,
    private val read: () -> CompletableFuture<TerminalState?>,
    private val send: (CharArray) -> CompletableFuture<Boolean>,
) : VmBenchmarkAreaComputer {
    private val accepted = CompletableFuture<Boolean>()
    private lateinit var command: VmBenchmarkAreaCommand
    private var startRow: Long? = null
    private var revision = -1L
    private var nextRead = 0L
    private var reading = false
    private var result = VmBenchmarkAreaComputerState.ACTIVE

    override fun submit(command: VmBenchmarkAreaCommand): CompletableFuture<Boolean> {
        check(!::command.isInitialized)
        this.command = command
        return accepted
    }

    override fun benchmarkState(): VmBenchmarkAreaComputerState = result

    override fun poll(elapsed: Long): Boolean {
        if (result != VmBenchmarkAreaComputerState.ACTIVE) return false
        if (!current()) return unavailable()
        when (val status = state()) {
            is ProgramComputerState.PoweredOff -> {
                if (status.reason != ProgramComputerStopReason.NeverStarted || startRow != null) return unavailable()
                return false
            }

            ProgramComputerState.Closed -> {
                return unavailable()
            }

            else -> {
                Unit
            }
        }
        if (reading || elapsed < nextRead || (startRow != null && !accepted.isDone)) return false
        nextRead = elapsed + READ_INTERVAL
        reading = true
        read().whenComplete { terminal, failure ->
            reading = false
            if (result != VmBenchmarkAreaComputerState.ACTIVE || !current()) {
                unavailable()
            } else if (failure != null) {
                if (!failure.admissionBusy()) unavailable()
            } else if (terminal != null && terminal.revision != revision) {
                revision = terminal.revision
                observe(terminal)
            }
        }
        return true
    }

    private fun observe(terminal: TerminalState) {
        val y = terminal.cursor.y
        if (!terminal.hasShellPrompt()) return
        // Count scrollback too. The screen position stops changing once the terminal fills up.
        val row = terminal.historyStart + terminal.historyCells.size / terminal.width + y
        val before = startRow
        if (before == null) {
            startRow = row
            send(command.line.toCharArray()).whenComplete { delivered, failure ->
                when {
                    failure == null && delivered == true -> {
                        accepted.complete(true)
                    }

                    failure != null && failure.admissionBusy() -> {
                        // This request never entered the mailbox. Recheck the prompt before resubmitting.
                        startRow = null
                        revision = -1L
                    }

                    else -> {
                        unavailable()
                    }
                }
            }
        } else if (row > before) {
            result =
                if (command.acknowledgedBy(terminal.terminalRow(y - 1))) {
                    VmBenchmarkAreaComputerState.COMPLETED
                } else {
                    VmBenchmarkAreaComputerState.UNAVAILABLE
                }
        }
    }

    private fun Throwable.admissionBusy(): Boolean {
        var error = this
        while (error is CompletionException) error = error.cause ?: return false
        return error is ProgramRuntimeActorRequestException &&
            (error.submission == VmActorSubmission.MAILBOX_FULL || error.submission == VmActorSubmission.PERMIT_PENDING)
    }

    override fun expire() {
        if (result == VmBenchmarkAreaComputerState.ACTIVE) unavailable()
    }

    private fun unavailable(): Boolean {
        result = VmBenchmarkAreaComputerState.UNAVAILABLE
        accepted.complete(false)
        return false
    }

    private companion object {
        const val READ_INTERVAL = 5L
    }
}
