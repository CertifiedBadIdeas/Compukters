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

package compukter.system.edit

import compukter.filesystem.FileKind
import compukter.filesystem.FileSystem
import compukter.filesystem.FileSystemException
import compukter.filesystem.Path
import compukter.io.Stderr
import compukter.terminal.Terminal
import compukter.terminal.TerminalColor
import compukter.terminal.TerminalEvent
import compukter.terminal.TerminalKey
import compukter.terminal.TerminalKeyAction
import kotlin.collections.copyInto
import kotlin.math.Rect2i
import kotlin.math.Vector2i

value class EditState(
    val gapStart: Int,
    val gapEnd: Int,
)

fun main(args: Array<String>) {
    val argumentError = editError(args)
    if (argumentError.isNotEmpty()) {
        Stderr.write(argumentError + "\n")
        return
    }
    val path = editPath(args)
    val source =
        try {
            val file = Path(path)
            val info = FileSystem.statOrNull(file)
            if (info != null && info.kind == FileKind.DIRECTORY) {
                Stderr.write("edit: is a directory: $path\n")
                return
            }
            if (info == null) "" else FileSystem.readText(file, 65536)
        } catch (failure: FileSystemException) {
            Stderr.write("edit: ${failure.message ?: "filesystem error"}\n")
            return
        } catch (failure: IllegalArgumentException) {
            Stderr.write("edit: invalid path: $path\n")
            return
        }

    val buffer = CharArray(16384)
    val initialState = editInsertDocument(buffer, editEmpty(buffer), source)
    if (initialState == null) {
        Stderr.write("edit: file exceeds 16384 UTF-16 units\n")
        return
    }
    var state: EditState = initialState
    var dirty = source.contains("\r\n")
    var status = if (dirty) "CRLF normalized" else ""
    var confirmExit = false
    var running = true
    val view = EditView(buffer, path)
    view.open()
    var rendered = editEmpty(buffer)
    while (running) {
        view.render(rendered, state, dirty, status, confirmExit)
        rendered = state
        status = ""

        val event = Terminal.readEvent()
        if (event is TerminalEvent.Text) {
            val text = event.text
            if (confirmExit) {
                if (editStartsWith(text, 'y', 'Y')) {
                    val saved = editSave(buffer, state, path)
                    if (saved.isEmpty()) running = false else status = saved
                    if (saved.isEmpty()) dirty = false
                    confirmExit = saved.isNotEmpty()
                } else if (editStartsWith(text, 'n', 'N')) {
                    running = false
                }
            } else {
                val next = editInsertInput(buffer, state, text)
                if (next == state && text.isNotEmpty()) {
                    status = "Buffer full"
                } else if (next != state) {
                    state = next
                    dirty = true
                }
            }
        } else if (event is TerminalEvent.Key) {
            val key = event.key
            val action = event.action
            val modifiers = event.modifiers
            if (confirmExit) {
                if (key == TerminalKey.ESCAPE && action == TerminalKeyAction.PRESS) confirmExit = false
            } else if ((action == TerminalKeyAction.PRESS || action == TerminalKeyAction.REPEAT) && modifiers.control &&
                key == TerminalKey.S
            ) {
                val saved = editSave(buffer, state, path)
                if (saved.isEmpty()) {
                    dirty = false
                    status = "Saved"
                } else {
                    status = saved
                }
            } else if ((action == TerminalKeyAction.PRESS || action == TerminalKeyAction.REPEAT) && modifiers.control &&
                key == TerminalKey.X
            ) {
                if (dirty) confirmExit = true else running = false
            } else if (action == TerminalKeyAction.PRESS || action == TerminalKeyAction.REPEAT) {
                val previous = state
                state =
                    when (key) {
                        TerminalKey.BACKSPACE -> editBackspace(buffer, state)
                        TerminalKey.RIGHT -> editMoveRight(buffer, state)
                        TerminalKey.LEFT -> editMoveLeft(buffer, state)
                        TerminalKey.TAB -> editInsertTab(buffer, state)
                        TerminalKey.ENTER -> editInsertNewline(buffer, state)
                        TerminalKey.DELETE -> editDelete(buffer, state)
                        TerminalKey.HOME -> editMoveHome(buffer, state)
                        TerminalKey.END -> editMoveEnd(buffer, state)
                        TerminalKey.PAGE_UP -> editMoveVertical(buffer, state, -16, view.column)
                        TerminalKey.PAGE_DOWN -> editMoveVertical(buffer, state, 16, view.column)
                        TerminalKey.UP -> editMoveVertical(buffer, state, -1, view.column)
                        TerminalKey.DOWN -> editMoveVertical(buffer, state, 1, view.column)
                        else -> state
                    }
                if (state != previous &&
                    (key == TerminalKey.BACKSPACE || key == TerminalKey.TAB || key == TerminalKey.ENTER || key == TerminalKey.DELETE)
                ) {
                    dirty = true
                }
                if (state == previous && (key == TerminalKey.TAB || key == TerminalKey.ENTER)) status = "Buffer full"
            }
        }
    }
}

fun editError(args: Array<String>): String = if (args.size == 1) "" else "usage: edit <path>"

fun editPath(args: Array<String>): String {
    val path = args[0]
    return if (path.startsWith("/")) path else "/home/" + path
}

fun editEmpty(buffer: CharArray): EditState = EditState(0, buffer.size)

fun editInsertText(
    buffer: CharArray,
    state: EditState,
    text: String,
): EditState {
    var gapStart = state.gapStart
    val gapEnd = state.gapEnd
    if (text.length > gapEnd - gapStart) return state
    for (index in 0 until text.length) {
        buffer[gapStart] = text[index]
        gapStart = gapStart + 1
    }
    return EditState(gapStart, gapEnd)
}

fun editMoveLeft(
    buffer: CharArray,
    state: EditState,
): EditState {
    val gapStart = state.gapStart
    val gapEnd = state.gapEnd
    if (gapStart == 0) return state
    val width = editScalarBefore(buffer, gapStart)
    if (width == 1) {
        buffer[gapEnd - 1] = buffer[gapStart - 1]
    } else {
        buffer.copyInto(buffer, gapEnd - width, gapStart - width, gapStart)
    }
    return EditState(gapStart - width, gapEnd - width)
}

fun editMoveRight(
    buffer: CharArray,
    state: EditState,
): EditState {
    val gapStart = state.gapStart
    val gapEnd = state.gapEnd
    if (gapEnd == buffer.size) return state
    val width = editScalarAt(buffer, gapEnd, buffer.size)
    if (width == 1) {
        buffer[gapStart] = buffer[gapEnd]
    } else {
        buffer.copyInto(buffer, gapStart, gapEnd, gapEnd + width)
    }
    return EditState(gapStart + width, gapEnd + width)
}

fun editBackspace(
    buffer: CharArray,
    state: EditState,
): EditState {
    val gapStart = state.gapStart
    if (gapStart == 0) return state
    return EditState(gapStart - editScalarBefore(buffer, gapStart), state.gapEnd)
}

fun editDelete(
    buffer: CharArray,
    state: EditState,
): EditState {
    val gapEnd = state.gapEnd
    if (gapEnd == buffer.size) return state
    return EditState(state.gapStart, gapEnd + editScalarAt(buffer, gapEnd, buffer.size))
}

fun editInsertTab(
    buffer: CharArray,
    state: EditState,
): EditState = editInsertText(buffer, state, "    ")

fun editInsertNewline(
    buffer: CharArray,
    state: EditState,
): EditState {
    val gapStart = state.gapStart
    var lineStart = gapStart
    while (lineStart > 0 && buffer[lineStart - 1] != '\n') lineStart = lineStart - 1
    var indentationEnd = lineStart
    while (
        indentationEnd < gapStart &&
        (buffer[indentationEnd] == ' ' || buffer[indentationEnd] == '\t')
    ) {
        indentationEnd = indentationEnd + 1
    }
    val indentation = indentationEnd - lineStart
    if (state.gapEnd - gapStart < indentation + 1) return state
    var next = editInsertText(buffer, state, "\n")
    var index = lineStart
    while (index < indentationEnd) {
        next = editInsertCharacter(buffer, next, buffer[index])
        index = index + 1
    }
    return next
}

fun editCursorColumn(
    buffer: CharArray,
    state: EditState,
): Int {
    var index = state.gapStart
    var column = 0
    while (index > 0 && buffer[index - 1] != '\n') {
        index -= editScalarBefore(buffer, index)
        column++
    }
    return column
}

fun editAdjustRowOffset(
    cursorLine: Int,
    rowOffset: Int,
    height: Int,
): Int {
    if (cursorLine < rowOffset) return cursorLine
    if (cursorLine >= rowOffset + height) return cursorLine - height + 1
    return rowOffset
}

fun editAdjustColumnOffset(
    cursorColumn: Int,
    columnOffset: Int,
    width: Int,
): Int {
    if (cursorColumn < columnOffset) return cursorColumn
    if (cursorColumn >= columnOffset + width) return cursorColumn - width + 1
    return columnOffset
}

fun editText(
    buffer: CharArray,
    state: EditState,
): String {
    val text = CharArray(editLogicalLength(buffer, state))
    buffer.copyInto(text, 0, 0, state.gapStart)
    buffer.copyInto(text, state.gapStart, state.gapEnd, buffer.size)
    return text.concatToString(0, text.size)
}

fun editLogicalLength(
    buffer: CharArray,
    state: EditState,
): Int = state.gapStart + buffer.size - state.gapEnd

fun editMoveHome(
    buffer: CharArray,
    state: EditState,
): EditState {
    var target = state.gapStart
    while (target > 0 && buffer[target - 1] != '\n') target = target - 1
    return editMoveTo(buffer, state, target)
}

fun editMoveEnd(
    buffer: CharArray,
    state: EditState,
): EditState {
    var end = state.gapEnd
    while (end < buffer.size && buffer[end] != '\n') end++
    return editMoveTo(buffer, state, state.gapStart + end - state.gapEnd)
}

fun editMoveVertical(
    buffer: CharArray,
    state: EditState,
    delta: Int,
    column: Int,
): EditState {
    // Both sides of the gap are contiguous. Walk only the requested lines.
    var target = state.gapStart
    var steps = delta
    if (steps < 0) {
        while (target > 0 && buffer[target - 1] != '\n') target--
        while (steps < 0 && target > 0) {
            target--
            while (target > 0 && buffer[target - 1] != '\n') target--
            steps++
        }
        if (steps == delta) return state
        var cells = 0
        while (target < state.gapStart && buffer[target] != '\n' && cells < column) {
            target += editScalarAt(buffer, target, state.gapStart)
            cells++
        }
    } else {
        var index = state.gapEnd
        while (steps > 0 && index < buffer.size) {
            if (buffer[index] == '\n') {
                target = state.gapStart + index + 1 - state.gapEnd
                steps--
            }
            index++
        }
        if (target == state.gapStart) return state
        index = state.gapEnd + target - state.gapStart
        var cells = 0
        while (index < buffer.size && buffer[index] != '\n' && cells < column) {
            index += editScalarAt(buffer, index, buffer.size)
            cells++
        }
        target = state.gapStart + index - state.gapEnd
    }
    return editMoveTo(buffer, state, target)
}

private fun editMoveTo(
    buffer: CharArray,
    state: EditState,
    target: Int,
): EditState {
    val end = state.gapEnd + target - state.gapStart
    if (target < state.gapStart) buffer.copyInto(buffer, end, target, state.gapStart)
    if (target > state.gapStart) buffer.copyInto(buffer, state.gapStart, state.gapEnd, end)
    return EditState(target, end)
}

private fun editInsertCharacter(
    buffer: CharArray,
    state: EditState,
    character: Char,
): EditState {
    val gapStart = state.gapStart
    val gapEnd = state.gapEnd
    if (gapStart == gapEnd) return state
    buffer[gapStart] = character
    return EditState(gapStart + 1, gapEnd)
}

private fun editInsertDocument(
    buffer: CharArray,
    state: EditState,
    text: String,
): EditState? {
    var outputLength = 0
    var index = 0
    while (index < text.length) {
        if (text[index] != '\r' || index + 1 >= text.length || text[index + 1] != '\n') {
            outputLength = outputLength + 1
        }
        index = index + 1
    }
    if (outputLength > state.gapEnd - state.gapStart) return null
    var next = state
    index = 0
    while (index < text.length) {
        if (text[index] == '\r' && index + 1 < text.length && text[index + 1] == '\n') {
            next = editInsertCharacter(buffer, next, '\n')
            index = index + 2
        } else {
            next = editInsertCharacter(buffer, next, text[index])
            index = index + 1
        }
    }
    return next
}

private fun editInsertInput(
    buffer: CharArray,
    state: EditState,
    text: String,
): EditState {
    if (text.length == 1 && text[0] >= ' ' && text[0] != '\u007f') {
        return editInsertCharacter(buffer, state, text[0])
    }
    if (text.length == 2 && editHighSurrogate(text[0]) && editLowSurrogate(text[1])) {
        return editInsertText(buffer, state, text)
    }
    // Preflight the expanded paste before changing any buffer contents.
    var lineStart = state.gapStart
    while (lineStart > 0 && buffer[lineStart - 1] != '\n') lineStart = lineStart - 1
    var indentationEnd = lineStart
    while (indentationEnd < state.gapStart && (buffer[indentationEnd] == ' ' || buffer[indentationEnd] == '\t')) {
        indentationEnd = indentationEnd + 1
    }
    var indentation = indentationEnd - lineStart
    var inIndentation = indentationEnd == state.gapStart
    var required = 0
    var index = 0
    while (index < text.length) {
        val character = text[index]
        if (character == '\n') {
            required = required + 1 + indentation
            inIndentation = true
        } else if (character == '\t') {
            required = required + 4
            if (inIndentation) indentation = indentation + 4
        } else if (character >= ' ' && character != '\u007f') {
            required = required + 1
            if (inIndentation && character == ' ') {
                indentation = indentation + 1
            } else {
                inIndentation = false
            }
        }
        if (required > state.gapEnd - state.gapStart) return state
        index = index + 1
    }
    var next = state
    index = 0
    while (index < text.length) {
        val character = text[index]
        if (character == '\n') {
            next = editInsertNewline(buffer, next)
        } else if (character == '\t') {
            next = editInsertTab(buffer, next)
        } else if (character >= ' ' && character != '\u007f') {
            next = editInsertCharacter(buffer, next, character)
        }
        index = index + 1
    }
    return next
}

// Cursor positions count Unicode scalars. Gap positions count UTF-16 units.
private class EditView(private val buffer: CharArray, path: String) {
    private val title = "Compukters edit  " + path
    private var titleCells = 0
    private val widths = IntArray(16)
    private val scratch = CharArray(102)
    private var line = 0
    var column = 0
    private var top = 0
    private var left = 0
    private var modified = false
    private var confirming = false
    private var message = ""

    fun open() {
        var index = 0
        while (index < title.length && titleCells < 51) {
            if (editHighSurrogate(title[index]) && index + 1 < title.length && editLowSurrogate(title[index + 1])) index++
            titleCells++
            index++
        }
        Terminal.setColors(TerminalColor.WHITE, TerminalColor.BLACK)
        Terminal.fill(Rect2i(Vector2i(0, 0), Terminal.size))
        Terminal.writeAt(Vector2i(0, 0), title)
        Terminal.writeAt(Vector2i(0, 18), "^S Save  ^X Exit")
        Terminal.setCursor(Vector2i(0, 1))
        Terminal.setCursorVisible(true)
    }

    fun render(previous: EditState, state: EditState, dirty: Boolean, status: String, confirm: Boolean) {
        if (state != previous) {
            val oldLine = line
            val oldColumn = column
            // Cursor movement shifts both ends of the gap equally. An edit changes its length.
            val delta = state.gapStart - previous.gapStart
            if (delta == 1 && buffer[previous.gapStart] != '\n') column++ else advance(previous, state)
            var cursorMoved = false
            val row = editAdjustRowOffset(line, top, 16)
            val col = editAdjustColumnOffset(column, left, 51)
            if (row != top || col != left) {
                top = row
                left = col
                rows(state, top)
            } else if (delta != state.gapEnd - previous.gapEnd) {
                if (line != oldLine || (state.gapEnd > previous.gapEnd && buffer[previous.gapEnd] == '\n')) {
                    rows(state, if (line < oldLine) line else oldLine)
                } else {
                    val inserting = state.gapStart > previous.gapStart
                    val start = if (inserting) previous.gapStart else state.gapStart
                    val x = (if (inserting) oldColumn else column) - left
                    val y = line - top
                    if (inserting && (state.gapEnd == buffer.size || buffer[state.gapEnd] == '\n')) {
                        if (delta == 1 && buffer[start] >= ' ') {
                            Terminal.write(buffer[start])
                            cursorMoved = true
                        } else {
                            Terminal.writeAt(Vector2i(x, y + 1), buffer, start, state.gapStart)
                        }
                        widths[y] = column - left
                    } else {
                        draw(state, start, y, x, 0, false)
                    }
                }
            }
            if (!cursorMoved && (line != oldLine || column != oldColumn)) {
                Terminal.setCursor(Vector2i(column - left, line - top + 1))
            }
        }
        if (modified != dirty) {
            modified = dirty
            if (titleCells < 51) Terminal.writeAt(Vector2i(titleCells, 0), if (dirty) " *" else "  ")
        }
        val next = if (confirm) "Save modified buffer? Y/N" else if (status.isNotEmpty()) status else "Ln ${line + 1}, Col ${column + 1}"
        if (next != message) {
            val padding = message.length - next.length
            val text = if (padding > 0) next + CharArray(padding) { ' ' }.concatToString(0, padding) else next
            Terminal.writeAt(Vector2i(0, 17), text)
            message = next
        }
        if (confirming != confirm) {
            confirming = confirm
            Terminal.setCursorVisible(!confirm)
        }
    }

    private fun advance(previous: EditState, state: EditState) {
        if (state.gapStart > previous.gapStart) {
            var index = previous.gapStart
            while (index < state.gapStart) {
                if (buffer[index] == '\n') {
                    line++
                    column = 0
                } else {
                    column++
                }
                index += editScalarAt(buffer, index, state.gapStart)
            }
        } else if (state.gapStart < previous.gapStart) {
            // Moving left copies the crossed text behind the gap. Backspace leaves it inside.
            var index = if (state.gapEnd < previous.gapEnd) state.gapEnd else state.gapStart
            val end = index + previous.gapStart - state.gapStart
            val oldLine = line
            while (index < end) {
                if (buffer[index] == '\n') line--
                column--
                index += editScalarAt(buffer, index, end)
            }
            if (oldLine != line) column = editCursorColumn(buffer, state)
        }
    }

    // Find the first affected row relative to the cursor, then stream rows in order.
    private fun rows(state: EditState, first: Int) {
        var index = state.gapStart
        var remaining = line - first
        if (remaining == 0) {
            var back = column - left
            while (back > 0) {
                index -= editScalarBefore(buffer, index)
                back--
            }
        } else {
            while (index > 0) {
                if (buffer[index - 1] == '\n') {
                    if (remaining == 0) break
                    remaining--
                }
                index--
            }
        }
        var y = first - top
        while (y < 16) {
            val skip = if (first == line && y == line - top) 0 else left
            index = draw(state, index, y, 0, skip, y < 15)
            y++
        }
    }

    // Emit one patch containing the new suffix and spaces over any stale cells.
    private fun draw(state: EditState, start: Int, y: Int, x: Int, skip: Int, moreRows: Boolean): Int {
        var index = start
        var hidden = skip
        var cells = x
        var units = 0
        while (index < buffer.size) {
            if (cells == 51 && !moreRows) break
            if (index == state.gapStart) index = state.gapEnd
            if (index == buffer.size) break
            if (buffer[index] == '\n') {
                index++
                break
            }
            val width = editScalarAt(buffer, index, buffer.size)
            if (hidden > 0) {
                hidden--
            } else if (cells < 51) {
                scratch[units++] = buffer[index]
                if (width == 2) scratch[units++] = buffer[index + 1]
                cells++
            }
            index += width
        }
        var tail = widths[y]
        widths[y] = cells
        while (tail > cells) {
            scratch[units++] = ' '
            tail--
        }
        if (units > 0) Terminal.writeAt(Vector2i(x, y + 1), scratch, 0, units)
        return index
    }
}

private fun editSave(
    buffer: CharArray,
    state: EditState,
    path: String,
): String =
    try {
        FileSystem.writeText(Path(path), editText(buffer, state))
        ""
    } catch (failure: FileSystemException) {
        failure.message ?: "filesystem error"
    } catch (failure: IllegalArgumentException) {
        "invalid path: $path"
    }

private fun editStartsWith(
    value: String,
    lower: Char,
    upper: Char,
): Boolean = value.isNotEmpty() && (value[0] == lower || value[0] == upper)

private fun editScalarBefore(
    buffer: CharArray,
    end: Int,
): Int {
    if (end >= 2 && editLowSurrogate(buffer[end - 1]) && editHighSurrogate(buffer[end - 2])) return 2
    return 1
}

private fun editScalarAt(
    buffer: CharArray,
    start: Int,
    end: Int,
): Int {
    if (start + 1 < end && editHighSurrogate(buffer[start]) && editLowSurrogate(buffer[start + 1])) return 2
    return 1
}

private fun editHighSurrogate(value: Char): Boolean = value >= '\uD800' && value <= '\uDBFF'

private fun editLowSurrogate(value: Char): Boolean = value >= '\uDC00' && value <= '\uDFFF'
