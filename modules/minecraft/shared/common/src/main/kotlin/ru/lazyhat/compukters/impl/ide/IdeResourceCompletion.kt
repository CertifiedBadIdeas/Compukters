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

import ru.lazyhat.compukters.ide.analysis.SemanticCategory
import ru.lazyhat.compukters.ide.client.analysis.presentationOrNull
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.highlight.KotlinLexicalKind

data class ResourceSuggestions(
    val entries: List<IdeBlock>,
    val selected: Int,
)

internal class IdeResourceCompletion(
    private val catalog: () -> IdeResourceIndex,
) {
    private data class Literal(
        val quote: Int,
        val start: Int,
        val end: Int,
        val prefix: String,
    )

    private data class Search(
        val index: IdeResourceIndex,
        val language: Int,
        val registry: ResourceTab?,
        val query: String,
    )

    private var anchor: IdeEditorView.Text? = null
    private var literal: Literal? = null
    private var manual = false
    private var search: Search? = null
    private var suggestions: ResourceSuggestions? = null

    fun dismiss() {
        anchor = null
        literal = null
        search = null
        manual = false
        suggestions = null
    }

    fun request(
        editor: IdeEditorView.Text?,
        explicit: Boolean = false,
    ): Boolean {
        val keepManual = manual
        dismiss()
        if (editor == null || editor.find != null || editor.readOnly || editor.selectionStartUtf16 != null ||
            editor.path?.value?.endsWith(".kt") != true
        ) {
            return false
        }
        val row = editor.visibleLineStartsUtf16.indexOfLast { it <= editor.caretUtf16 }
        val line = editor.visibleLines.getOrNull(row) ?: return false
        val offset = editor.visibleLineStartsUtf16[row]
        val column = editor.caretUtf16 - offset
        val span =
            editor.lexical.lines.getOrNull(editor.firstVisibleLine + row)?.spans?.firstOrNull {
                column > it.startUtf16 && column < it.endUtf16
            } ?: return false
        val quotes =
            when (span.kind) {
                KotlinLexicalKind.String -> 1
                KotlinLexicalKind.MultilineString -> 3
                else -> return false
            }
        val start = span.startUtf16 + quotes
        val end = span.endUtf16 - quotes
        if (column !in start..end || span.endUtf16 > line.length ||
            !line.startsWith("\"".repeat(quotes), span.startUtf16) || !line.startsWith("\"".repeat(quotes), end)
        ) {
            return false
        }
        if (line.substring(start, end).any { it == '$' || it == '\\' }) return false
        anchor = editor
        manual = explicit || keepManual
        literal = Literal(offset + span.startUtf16, offset + start, offset + end, line.substring(start, column))
        return true
    }

    fun view(editor: IdeEditorView.Text?): ResourceSuggestions? {
        val original = anchor ?: return null
        if (editor == null || editor.source != original.source || editor.contentRevision != original.contentRevision ||
            editor.caretUtf16 != original.caretUtf16 || editor.selectionStartUtf16 != null || editor.find != null || editor.readOnly
        ) {
            dismiss()
            return null
        }
        val target = literal ?: return null
        val query = target.prefix
        val registry =
            when (
                editor.analysis
                    .presentationOrNull()
                    ?.semanticTokens
                    ?.firstOrNull {
                        it.range.startUtf16 == target.quote &&
                            (it.category == SemanticCategory.BlockSelector || it.category == SemanticCategory.ItemSelector)
                    }?.category
            ) {
                SemanticCategory.BlockSelector -> ResourceTab.Blocks
                SemanticCategory.ItemSelector -> ResourceTab.Items
                else -> null
            }
        if (registry == null && !manual && search?.registry != null) {
            search = null
            suggestions = null
        }
        if (!manual && !query.startsWith('#') && !namespace.matches(query) && (query.isBlank() || registry == null)) return null
        val index = catalog()
        val key = Search(index, index.languageRevision, registry, query)
        if (key != search) {
            search = key
            val tabs =
                when {
                    query.startsWith('#') -> listOf(ResourceTab.Tags)
                    registry != null -> listOf(registry)
                    else -> listOf(ResourceTab.Blocks, ResourceTab.Items)
                }
            val matches = tabs.flatMap { index.search(it, query, registry) }
            val exact = matches.any { !it.approximate }
            val path = query.removePrefix("#").lowercase()
            val entries =
                matches
                    .asSequence()
                    .filter { !exact || !it.approximate }
                    .map { it.entry }
                    .distinctBy { it.id }
                    .sortedBy {
                        val id = it.id.removePrefix("#")
                        when {
                            id == path || id.substringAfter(':') == path -> 0
                            id.startsWith(path) || id.substringAfter(':').startsWith(path) -> 1
                            else -> 2
                        }
                    }.take(64)
                    .toList()
            suggestions = if (entries.isEmpty()) null else ResourceSuggestions(entries, 0)
        }
        return suggestions
    }

    fun move(delta: Int) {
        val current = suggestions ?: return
        suggestions = current.copy(selected = (current.selected + delta).coerceIn(current.entries.indices))
    }

    fun accept(
        index: Int,
        edit: (IdeEditorInput) -> Unit,
    ) {
        val id = suggestions?.entries?.getOrNull(index)?.id ?: return
        val target = literal ?: return
        dismiss()
        edit(IdeEditorInput.SetCaret(target.start, false))
        edit(IdeEditorInput.SetCaret(target.end, true))
        edit(IdeEditorInput.Paste(id))
    }

    companion object {
        private val namespace = Regex("[a-z0-9_.-]+:[a-z0-9_./-]*")
    }
}
