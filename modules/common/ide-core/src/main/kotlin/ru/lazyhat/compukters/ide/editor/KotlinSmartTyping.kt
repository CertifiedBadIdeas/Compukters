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

package ru.lazyhat.compukters.ide.editor

import ru.lazyhat.compukters.ide.highlight.IncrementalKotlinHighlighter
import ru.lazyhat.compukters.ide.highlight.KotlinLexicalKind
import ru.lazyhat.compukters.ide.highlight.KotlinLexicalState
import ru.lazyhat.compukters.ide.highlight.KotlinLineLexer

class KotlinSmartTyping(
    private val document: EditorDocument,
    private val highlighter: IncrementalKotlinHighlighter,
) : AutoCloseable {
    private val automaticClosers = linkedMapOf<Int, Char>()
    private val subscription = document.addChangeListener(::documentChanged)
    private var closed = false

    fun type(text: String): EditorEditResult {
        if (closed || text.length != 1) return document.type(text)
        val typed = text.single()
        val caret = document.caretOffset
        if (
            document.selectionRange == null && automaticClosers[caret] == typed &&
            caret < document.length && document.charAt(caret) == typed && !isEscaped(caret)
        ) {
            automaticClosers.remove(caret)
            document.setCaret(caret + 1)
            return EditorEditResult.NoChange
        }
        val closer = PAIRS[typed] ?: return document.type(text)
        if (document.selectionRange == null && !isCodeAtCaret(caret)) return document.type(text)
        val before = document.selectionState
        val range = before.range
        val selected = document.copyRange(range)
        val inserted = "$typed$selected$closer"
        val after =
            if (range.length == 0) {
                EditorSelection(range.startUtf16 + 1, range.startUtf16 + 1)
            } else if (before.anchorUtf16 <= before.caretUtf16) {
                EditorSelection(range.startUtf16 + 1, range.endUtf16 + 1)
            } else {
                EditorSelection(range.endUtf16 + 1, range.startUtf16 + 1)
            }
        val result = document.replaceSelection(inserted, EditorHistoryKind.Atomic, after)
        if (result is EditorEditResult.Applied) automaticClosers[range.startUtf16 + inserted.length - 1] = closer
        return result
    }

    /** Rebase a code fragment's common indentation without changing string literal content. */
    fun paste(text: String): EditorEditResult {
        val start = document.selectionState.range.startUtf16
        if (closed || ('\n' !in text && '\r' !in text) || !isCodeAtCaret(start)) return document.paste(text)
        val parts = Regex("\\r\\n|\\r|\\n").split(text)
        var state = KotlinLexicalState()
        for (part in parts) {
            val scanned = KotlinLineLexer.scan(part, state)
            if (scanned.spans.any { it.kind == KotlinLexicalKind.MultilineString }) return document.paste(text)
            state = scanned.endState
        }
        val base = parts.filter { it.isNotBlank() }.minOfOrNull(::indentColumns) ?: return document.paste(text)
        val line = document.line(document.lineOfOffset(start))
        val target = leadingIndent(line.startUtf16, minOf(start, line.contentEndUtf16))
        val separator = document.preferredLineSeparator
        val maximumInserted = document.limits.maxCodeUnits - document.length + document.selectionState.range.length
        val adjusted = StringBuilder()
        for ((index, part) in parts.withIndex()) {
            val content = removeIndent(part, base)
            val prefix = if (index == 0 || (part.isBlank() && index != parts.lastIndex)) "" else target
            val ending = if (index == parts.lastIndex) "" else separator
            if (adjusted.length.toLong() + prefix.length + content.length + ending.length > maximumInserted) {
                return EditorEditResult.Rejected(EditorRejection.CodeUnitLimit)
            }
            adjusted.append(prefix).append(content).append(ending)
        }
        return document.paste(adjusted.toString())
    }

    private fun indentColumns(text: String): Int {
        var column = 0
        for (char in text) {
            column =
                when (char) {
                    ' ' -> column + 1
                    '\t' -> column + document.limits.tabWidth - column % document.limits.tabWidth
                    else -> return column
                }
        }
        return column
    }

    private fun removeIndent(
        text: String,
        columns: Int,
    ): String {
        val prefixLength = text.takeWhile { it == ' ' || it == '\t' }.length
        val remaining = (indentColumns(text) - columns).coerceAtLeast(0)
        return " ".repeat(remaining) + text.substring(prefixLength)
    }

    fun backspace(): EditorEditResult = deleteEmptyPair() ?: document.backspace()

    fun deleteWordBackward(): EditorEditResult = deleteEmptyPair() ?: document.deleteWordBackward()

    private fun deleteEmptyPair(): EditorEditResult? {
        if (closed) return null
        val caret = document.caretOffset
        val closer = automaticClosers[caret]
        if (
            document.selectionRange == null && closer != null && caret > 0 && caret < document.length &&
            document.charAt(caret) == closer && PAIRS[document.charAt(caret - 1)] == closer
        ) {
            return document.replaceRange(EditorRange(caret - 1, caret + 1), "")
        }
        return null
    }

    /** Admit only closing delimiters deliberately generated by a completion insertion. */
    fun rememberAutomaticCloser(offsetUtf16: Int): Boolean {
        if (closed || offsetUtf16 !in 0 until document.length) return false
        val closer = document.charAt(offsetUtf16)
        if (closer !in PAIRS.values || !isCodeAt(offsetUtf16)) return false
        automaticClosers[offsetUtf16] = closer
        return true
    }

    fun enter(): EditorEditResult {
        if (closed || document.selectionRange != null) return document.enter()
        val caret = document.caretOffset
        val lineIndex = document.lineOfOffset(caret)
        val line = document.line(lineIndex)
        val opener = previousNonWhitespace(line.startUtf16, caret)
        if (opener == null || document.charAt(opener) != '{' || !isCodeAt(opener)) return document.enter()
        val indent = leadingIndent(line.startUtf16, line.contentEndUtf16)
        val contentIndent = indent + " ".repeat(document.limits.tabWidth)
        val separator = document.preferredLineSeparator
        var closing = caret
        while (closing < line.contentEndUtf16 && document.charAt(closing).isWhitespace()) closing++
        if (closing < line.contentEndUtf16 && document.charAt(closing) == '}' && isCodeAt(closing)) {
            return document.replaceRanges(
                EditorRange(opener + 1, closing),
                separator + contentIndent + separator + indent,
                emptyList(),
                separator.length + contentIndent.length,
            )
        }
        val inserted = separator + contentIndent
        val after = EditorSelection(caret + separator.length + contentIndent.length, caret + separator.length + contentIndent.length)
        return document.replaceSelection(inserted, EditorHistoryKind.Atomic, after)
    }

    override fun close() {
        if (closed) return
        closed = true
        automaticClosers.clear()
        subscription.close()
    }

    private fun documentChanged(change: EditorChange) {
        if (change.origin != EditorChangeOrigin.User) {
            automaticClosers.clear()
            return
        }
        val delta = change.insertedCodeUnits - change.oldRange.length
        val shifted = linkedMapOf<Int, Char>()
        automaticClosers.forEach { (offset, closer) ->
            when {
                offset < change.oldRange.startUtf16 -> shifted[offset] = closer
                offset >= change.oldRange.endUtf16 -> shifted[offset + delta] = closer
            }
        }
        automaticClosers.clear()
        automaticClosers.putAll(shifted)
    }

    private fun leadingIndent(
        start: Int,
        end: Int,
    ): String {
        var offset = start
        while (offset < end && (document.charAt(offset) == ' ' || document.charAt(offset) == '\t')) offset++
        return document.copyRange(EditorRange(start, offset))
    }

    private fun previousNonWhitespace(
        start: Int,
        end: Int,
    ): Int? {
        var offset = end - 1
        while (offset >= start && document.charAt(offset).isWhitespace()) offset--
        return offset.takeIf { it >= start }
    }

    private fun isCodeAtCaret(offset: Int): Boolean = lexicalKindAt(offset)?.let { it !in NON_CODE_KINDS } ?: true

    private fun isCodeAt(offset: Int): Boolean = lexicalKindAt(offset)?.let { it !in NON_CODE_KINDS } ?: true

    private fun lexicalKindAt(offset: Int): KotlinLexicalKind? {
        if (document.length == 0) return null
        val bounded = offset.coerceAtMost(document.length - 1)
        val lineIndex = document.lineOfOffset(bounded)
        val lineStart = document.line(lineIndex).startUtf16
        val relative = offset - lineStart
        val line = highlighter.snapshot().lines[lineIndex]
        line.spans
            .firstOrNull { span ->
                relative >= span.startUtf16 && relative < span.endUtf16
            }?.let { return if (it.inDocumentation) KotlinLexicalKind.BlockComment else it.kind }
        if (relative != line.sourceLengthUtf16) return null
        val trailing = line.spans.lastOrNull()?.takeIf { it.endUtf16 == relative } ?: return null
        if (trailing.inDocumentation && line.endState.inKDoc) return KotlinLexicalKind.BlockComment
        return when (trailing.kind) {
            KotlinLexicalKind.LineComment -> trailing.kind
            KotlinLexicalKind.BlockComment -> trailing.kind.takeIf { line.endState.blockCommentDepth > 0 }
            KotlinLexicalKind.MultilineString -> trailing.kind.takeIf { line.endState.inMultilineString }
            KotlinLexicalKind.String -> trailing.kind.takeUnless { document.charAt(offset - 1) == '"' }
            KotlinLexicalKind.Character -> trailing.kind.takeUnless { document.charAt(offset - 1) == '\'' }
            else -> null
        }
    }

    private fun isEscaped(offset: Int): Boolean {
        var cursor = offset - 1
        var slashes = 0
        while (cursor >= 0 && document.charAt(cursor) == '\\') {
            slashes++
            cursor--
        }
        return slashes % 2 != 0
    }

    private companion object {
        val PAIRS = mapOf('(' to ')', '[' to ']', '{' to '}', '"' to '"', '\'' to '\'')
        val NON_CODE_KINDS =
            setOf(
                KotlinLexicalKind.String,
                KotlinLexicalKind.Character,
                KotlinLexicalKind.MultilineString,
                KotlinLexicalKind.LineComment,
                KotlinLexicalKind.BlockComment,
            )
    }
}
