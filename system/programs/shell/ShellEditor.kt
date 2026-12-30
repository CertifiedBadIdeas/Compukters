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

package compukter.system.shell

import compukter.terminal.Terminal
import compukter.terminal.TerminalColor
import compukter.terminal.TerminalEvent
import compukter.terminal.TerminalKey
import compukter.terminal.TerminalKeyAction
import kotlin.math.Vector2i

/** Bounded session history; draft edits never change stored commands. */
class ShellEditor(
    private val prompt: String,
    private val complete: (String, Int, Int) -> ShellCompletion?,
) {
    private val history = Array(32) { "" }
    private var count = 0

    private fun remember(line: String) {
        if (line.isNotBlank() && (count == 0 || history[count - 1] != line)) {
            if (count == history.size) {
                for (index in 1 until count) history[index - 1] = history[index]
                count--
            }
            history[count] = line
            count++
        }
    }

    fun readCommand(): String? {
        Terminal.setColors(TerminalColor.WHITE, TerminalColor.BLACK)
        if (Terminal.cursor.x != 0) println()
        val width = Terminal.size.x
        val line = ShellLine(prompt, width)
        line.showPrompt()
        Terminal.setCursorVisible(true)
        var choices = ""
        var selected = count
        var draft = ""
        var draftCursor = 0
        while (true) {
            when (val event = Terminal.readEvent(if (line.text.isEmpty()) 256 else 0)) {
                is TerminalEvent.Text -> {
                    choices = ""
                    line.insert(event.text)
                }

                is TerminalEvent.SubmittedLine -> {
                    // Submitted lines are only accepted at an empty prompt.
                    println(event.text)
                    remember(event.text)
                    return event.text
                }

                is TerminalEvent.Key -> {
                    val key = event.key
                    if (key == TerminalKey.TAB) {
                        if (event.action != TerminalKeyAction.PRESS || event.modifiers.control) continue
                        if (choices.isNotEmpty()) {
                            println()
                            println(choices)
                            line.showPrompt()
                            choices = ""
                        } else {
                            val result = complete(line.text, line.cursor, width)
                            if (result != null) {
                                line.replace(result.line, result.cursor)
                                choices = result.choices
                            }
                        }
                        continue
                    }
                    choices = ""
                    if (event.modifiers.control && key == TerminalKey.C) {
                        line.replace("^C", 2)
                        println()
                        return null
                    } else if (event.modifiers.control && key == TerminalKey.U) {
                        line.replace("", 0)
                    } else {
                        when (key) {
                            TerminalKey.ENTER -> {
                                if (event.action == TerminalKeyAction.PRESS) {
                                    line.finish()
                                    remember(line.text)
                                    return line.text
                                }
                            }

                            TerminalKey.LEFT -> line.left()
                            TerminalKey.RIGHT -> line.right()
                            TerminalKey.HOME -> line.home()
                            TerminalKey.END -> line.end()
                            TerminalKey.BACKSPACE -> line.backspace()
                            TerminalKey.DELETE -> line.delete()
                            TerminalKey.UP -> {
                                if (selected > 0) {
                                    if (selected == count) {
                                        draft = line.text
                                        draftCursor = line.cursor
                                    }
                                    selected--
                                    val saved = history[selected]
                                    line.replace(saved, saved.length)
                                }
                            }

                            TerminalKey.DOWN -> {
                                if (selected < count) {
                                    selected++
                                    val saved = if (selected == count) draft else history[selected]
                                    line.replace(saved, if (selected == count) draftCursor else saved.length)
                                }
                            }

                            else -> {}
                        }
                    }
                }
            }
        }
    }
}

// String indices count UTF-16 units. The terminal uses one cell per Unicode scalar.
private class ShellLine(private val prompt: String, width: Int) {
    var text = ""
    var cursor = 0
    private val capacity = width - prompt.length
    private var row = 0
    private var offset = 0
    private var column = 0
    private var visible = 0

    fun showPrompt() {
        print(prompt)
        row = Terminal.cursor.y
        visible = 0
        if (text.isNotEmpty()) paint(offset, 0)
    }

    fun finish() {
        // A scrolled command must enter terminal history in full.
        if (offset != 0 || visible == capacity) {
            Terminal.setCursor(Vector2i(prompt.length, row))
            print(text)
        }
        println()
    }

    fun replace(value: String, position: Int) {
        text = value
        cursor = position
        offset = 0
        column = shellColumns(value, 0, position)
        paint(0, 0)
    }

    fun insert(raw: String) {
        val added = shellInputText(raw, 256 - text.length)
        if (added.isEmpty()) return
        val cells = if (added.length == 1) 1 else shellColumns(added, 0, added.length)
        val start = cursor
        val first = column
        val append = start == text.length
        text = if (append) text + added else text.substring(0, start) + added + text.substring(start, text.length)
        cursor += added.length
        column += cells
        if (append && column < capacity) {
            Terminal.write(added)
            visible = column
        } else {
            paint(start, first)
        }
    }

    fun left() {
        if (cursor == 0) return
        cursor = shellPrevious(text, cursor)
        column--
        move()
    }

    fun right() {
        if (cursor == text.length) return
        cursor = shellNext(text, cursor)
        column++
        move()
    }

    fun home() {
        cursor = 0
        column = 0
        move()
    }

    fun end() {
        column += shellColumns(text, cursor, text.length)
        cursor = text.length
        move()
    }

    private fun move() {
        if (cursor < offset || column >= capacity) paint(offset, 0)
        else Terminal.setCursor(Vector2i(prompt.length + column, row))
    }

    fun backspace() {
        if (cursor == 0) return
        val previous = shellPrevious(text, cursor)
        text = text.substring(0, previous) + text.substring(cursor, text.length)
        cursor = previous
        column--
        paint(cursor, column)
    }

    fun delete() {
        if (cursor == text.length) return
        text = text.substring(0, cursor) + text.substring(shellNext(text, cursor), text.length)
        paint(cursor, column)
    }

    // Only the suffix after the edit can change, unless the viewport itself moves.
    private fun paint(start: Int, first: Int) {
        var from = start
        var x = first
        if (cursor < offset || column >= capacity) {
            if (cursor < offset) {
                offset = cursor
                column = 0
            }
            while (column >= capacity) {
                offset = shellNext(text, offset)
                column--
            }
            from = offset
            x = 0
        }
        var end = cursor
        var cells = column
        while (end < text.length && cells < capacity) {
            end = shellNext(text, end)
            cells++
        }
        var patch = text.substring(from, end)
        if (cells < visible) patch += CharArray(visible - cells) { ' ' }.concatToString(0, visible - cells)
        if (patch.isNotEmpty()) Terminal.writeAt(Vector2i(prompt.length + x, row), patch)
        visible = cells
        Terminal.setCursor(Vector2i(prompt.length + column, row))
    }
}

private fun shellPrevious(
    text: String,
    index: Int,
): Int {
    if (index == 0) return 0
    val previous = index - 1
    return if (previous > 0 && text[previous].code in 56320..57343 && text[previous - 1].code in 55296..56319) previous - 1 else previous
}

private fun shellNext(
    text: String,
    index: Int,
): Int {
    if (index == text.length) return index
    return if (text[index].code in 55296..56319 && index + 1 < text.length && text[index + 1].code in 56320..57343) index + 2 else index + 1
}

private fun shellInputText(
    text: String,
    capacity: Int,
): String {
    if (capacity <= 0) return ""
    if (text.length == 1 && text[0] >= ' ' && text[0].code != 127) return text
    val buffer = CharArray(if (text.length < capacity) text.length else capacity)
    var length = 0
    var index = 0
    while (index < text.length) {
        val end = shellNext(text, index)
        if (text[index] >= ' ' && text[index] != '\u007f') {
            if (length + end - index > capacity) break
            while (index < end) {
                buffer[length] = text[index]
                length++
                index++
            }
        } else {
            index = end
        }
    }
    return buffer.concatToString(0, length)
}

private fun shellColumns(
    text: String,
    start: Int,
    end: Int,
): Int {
    var index = start
    var columns = 0
    while (index < end) {
        index = shellNext(text, index)
        columns++
    }
    return columns
}
