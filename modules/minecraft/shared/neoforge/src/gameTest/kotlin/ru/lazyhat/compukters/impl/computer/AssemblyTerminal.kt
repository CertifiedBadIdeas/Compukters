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

import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.gametest.framework.GameTestSequence
import ru.lazyhat.compukters.core.device.computer.ProgramComputerState
import ru.lazyhat.compukters.impl.assembly.AssemblyEntity
import ru.lazyhat.compukters.impl.terminal.hasShellPrompt
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalModifier
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import java.util.concurrent.CompletableFuture

internal class AssemblyTerminal(
    private val helper: GameTestHelper,
    val sequence: GameTestSequence = helper.startSequence(),
    private val machine: () -> AssemblyEntity,
) {
    private val current get() = machine()
    private var snapshot: CompletableFuture<TerminalState?>? = null
    private var operation: CompletableFuture<Boolean>? = null

    fun awaitText(
        expected: String? = null,
        waitingForInput: Boolean = true,
    ) {
        sequence.thenWaitUntil {
            check(current.powered) {
                "Power loss on ${current.model} awaiting $expected: ${current.runtimeState}, FE=${current.energy.stored}, tick=${helper.level.gameTime}"
            }
            // GameTest ticks are unpaced. Give the external compiler time to finish a cold start.
            if (current.runtimeState == ProgramComputerState.WaitingForCompiler) {
                Thread.sleep(1)
                helper.fail("compiler still running while awaiting $expected")
            }
            ComputerGameTestFixtures.paceWorkerWait(helper)
            if (snapshot == null) snapshot = current.terminalFullStateAsync()
            helper.assertTrue(snapshot!!.isDone, "pending terminal snapshot for $expected in ${current.runtimeState}")
            val state = ComputerGameTestFixtures.awaitObservation(helper, snapshot!!) { snapshot = null }
            snapshot = null
            val text = state?.let { buildString { for (cell in it.cells) appendCodePoint(cell.codePoint) } }
            val ready =
                if (expected == null) {
                    state?.hasShellPrompt() == true
                } else {
                    (!waitingForInput || current.runtimeState == ProgramComputerState.WaitingForInput) && text?.contains(expected) == true
                }
            helper.assertTrue(ready, "awaiting $expected on ${current.model}: ${current.runtimeState} $text")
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
        expected: String? = null,
        waitingForInput: Boolean = true,
    ) {
        input { current.submitTerminalTextAsync(text) }
        input { current.submitTerminalKeyAsync(TerminalKey.ENTER, TerminalKeyAction.PRESS) }
        awaitText(expected, waitingForInput)
    }

    fun compileExample(
        name: String,
        marker: String,
    ) {
        val source = checkNotNull(javaClass.getResourceAsStream("/fixtures/$name.kt")).bufferedReader().use { it.readText() }
        edit("$name.kt")
        input { current.submitTerminalTextAsync(source) }
        awaitText(marker)
        save()
        command("kotlinc $name.kt", "compiled: /home/$name")
        awaitText()
    }

    fun edit(path: String) = command("edit $path", "Compukters edit")

    fun interrupt() {
        input { current.submitTerminalKeyAsync(TerminalKey.C, TerminalKeyAction.PRESS, setOf(TerminalModifier.CONTROL)) }
        awaitText()
    }

    fun save() {
        input { current.submitTerminalKeyAsync(TerminalKey.S, TerminalKeyAction.PRESS, setOf(TerminalModifier.CONTROL)) }
        input { current.submitTerminalKeyAsync(TerminalKey.X, TerminalKeyAction.PRESS, setOf(TerminalModifier.CONTROL)) }
        awaitText()
    }
}
