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

package ru.lazyhat.compukters.impl.terminal

import ru.lazyhat.compukters.lang.runtime.vm.TerminalState

/** Foreground shell readiness is independent of timers and services on the same VM. */
internal fun TerminalState.hasShellPrompt(): Boolean = cursor.x == 2 && terminalRow(cursor.y) == ">"

internal fun TerminalState.terminalRow(y: Int): String {
    if (y !in 0 until height) return ""
    return buildString {
        for (x in 0 until width) appendCodePoint(cells[y * width + x].codePoint)
    }.trimEnd { it == ' ' || it == '\u0000' }
}
