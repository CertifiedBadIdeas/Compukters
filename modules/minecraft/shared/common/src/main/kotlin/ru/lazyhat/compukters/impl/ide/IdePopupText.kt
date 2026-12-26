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

package ru.lazyhat.compukters.impl.ide

import ru.lazyhat.compukters.ide.editor.EditorRange

internal object IdePopupText {
    /** Keep the start and filename suffix without splitting supplementary characters. */
    fun middleEllipsis(
        value: String,
        columns: Int,
    ): String {
        if (columns <= 0) return ""
        if (value.codePointCount(0, value.length) <= columns) return value
        val suffix = (columns - 1) / 2
        val prefix = columns - 1 - suffix
        val start = value.offsetByCodePoints(0, prefix)
        val end = value.offsetByCodePoints(value.length, -suffix)
        return value.substring(0, start) + "…" + value.substring(end)
    }

    fun singleLine(value: String): String = displayText(value, multiline = false)

    fun lines(
        value: String,
        columns: Int,
        maximumRows: Int,
    ): List<String> {
        val text = displayText(value, multiline = true)
        return wrap(text, columns, maximumRows).map { text.substring(it.startUtf16, it.endUtf16).trimEnd() }
    }

    private fun displayText(
        value: String,
        multiline: Boolean,
    ): String =
        buildString {
            for (character in value.replace("\r\n", "\n").replace('\r', '\n')) {
                when {
                    character == '\t' -> append("    ")
                    character == '\n' && multiline -> append(character)
                    character.isISOControl() -> append(' ')
                    else -> append(character)
                }
            }
        }

    fun wrap(
        value: String,
        columns: Int,
        maximumRows: Int,
    ): List<EditorRange> {
        require(columns > 0 && maximumRows > 0)
        val result = mutableListOf<EditorRange>()
        var start = 0
        while (start < value.length && result.size < maximumRows) {
            val newline = value.indexOf('\n', start).takeIf { it >= 0 } ?: value.length
            var end = start
            var count = 0
            while (end < newline && count < columns) {
                end += Character.charCount(value.codePointAt(end))
                count++
            }
            if (end < newline) {
                val space = value.lastIndexOf(' ', end - 1)
                if (space > start) end = space + 1
            }
            result += EditorRange(start, end)
            start = if (end == newline && newline < value.length) end + 1 else end
        }
        if (value.isEmpty()) result += EditorRange(0, 0)
        return result
    }
}
