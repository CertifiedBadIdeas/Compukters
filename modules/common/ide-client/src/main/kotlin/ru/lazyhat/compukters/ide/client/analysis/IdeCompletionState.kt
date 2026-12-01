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

package ru.lazyhat.compukters.ide.client.analysis

import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.ide.analysis.AnalysisSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.CompletionKind
import ru.lazyhat.compukters.ide.analysis.CompletionNameMatcher
import ru.lazyhat.compukters.ide.editor.EditorChange
import ru.lazyhat.compukters.ide.editor.EditorChangeOrigin
import ru.lazyhat.compukters.ide.editor.EditorRange
import java.util.Collections

const val IDE_COMPLETION_VISIBLE_ROWS = 8

data class IdeCompletionSelection(
    val identity: AnalysisSnapshotIdentity,
    val path: VirtualSourcePath,
    val documentRevision: Long,
    val targetRevision: Long,
    val replacement: EditorRange,
    val entry: IdeCompletionEntry,
    val analysisVersion: Long = 0,
)

@ConsistentCopyVisibility
data class IdeCompletionState private constructor(
    val identity: AnalysisSnapshotIdentity,
    val path: VirtualSourcePath,
    val documentRevision: Long,
    val targetRevision: Long,
    val replacement: EditorRange,
    val entries: List<IdeCompletionEntry>,
    private val initialEntries: List<IdeCompletionEntry>,
    private val candidates: List<IdeCompletionEntry>,
    private val hiddenSelection: IdeCompletionEntry?,
    private val manualSelection: Boolean,
    val selectedIndex: Int,
    val firstVisibleIndex: Int,
) {
    val selectedEntry: IdeCompletionEntry
        get() = entries[selectedIndex]

    val visibleEntries: List<IdeCompletionEntry>
        get() = entries.subList(firstVisibleIndex, minOf(entries.size, firstVisibleIndex + IDE_COMPLETION_VISIBLE_ROWS))

    /** Carry the open popup only across edits at the end of its identifier, in the same source context. */
    fun filterEdit(
        change: EditorChange,
        text: String,
        caret: Int,
    ): IdeCompletionState? {
        val edited = change.oldRange
        if (change.origin != EditorChangeOrigin.User || change.oldRevision != documentRevision ||
            edited.endUtf16 != replacement.endUtf16 || edited.startUtf16 < replacement.startUtf16 ||
            caret != edited.startUtf16 + change.insertedCodeUnits || caret !in replacement.startUtf16..text.length
        ) {
            return null
        }
        val prefix = text.substring(replacement.startUtf16, caret)
        if (!prefix.codePoints().allMatch { it != '$'.code && Character.isJavaIdentifierPart(it) }) return null
        val matcher = CompletionNameMatcher(prefix)
        val matches =
            candidates
                .mapNotNull { entry ->
                    val item = entry.proposal
                    // Import insertions before the identifier keep their coordinates. Any other edit awaits fresh analysis.
                    if (item.additionalEdits.any { it.range.endUtf16 > replacement.startUtf16 }) return@mapNotNull null
                    val name = item.label.takeWhile { it != '(' && !it.isWhitespace() }
                    val shortName = name.substringAfterLast('.').trim('`')
                    val fullMatch = matcher.scoredMatch(name)
                    val shortMatch = if (item.kind == CompletionKind.EnumEntry) matcher.scoredMatch(shortName) else null
                    val match = if (shortMatch != null && shortMatch.quality >= (fullMatch?.quality ?: 0)) shortMatch else fullMatch
                    if (match == null) return@mapNotNull null
                    val offset = if (match === shortMatch) name.lastIndexOf(shortName) else 0
                    val ranges =
                        if (offset ==
                            0
                        ) {
                            match.ranges
                        } else {
                            match.ranges.map { EditorRange(it.startUtf16 + offset, it.endUtf16 + offset) }
                        }
                    match.quality to entry.copy(proposal = item.withNameMatches(ranges))
                }.sortedByDescending { it.first }
                .map { it.second }
        val updated = copy(documentRevision = change.newRevision, replacement = EditorRange(replacement.startUtf16, caret))
        val preferred = hiddenSelection ?: selectedEntry
        if (matches.isEmpty()) {
            return updated.copy(
                entries = emptyList(),
                hiddenSelection = preferred,
                selectedIndex = 0,
                firstVisibleIndex = 0,
            )
        }
        return updated.withEntries(matches, preferred)
    }

    /** Keep the initial pool for Backspace and the latest bounded semantic result for further typing. */
    fun refreshed(previous: IdeCompletionState): IdeCompletionState {
        val pool = (entries + previous.initialEntries).distinctBy { it.proposal.withNameMatches(emptyList()) }
        return copy(
            initialEntries = previous.initialEntries,
            candidates = pool,
            manualSelection = previous.manualSelection,
            firstVisibleIndex = previous.firstVisibleIndex,
        ).withEntries(entries, previous.hiddenSelection ?: previous.selectedEntry)
    }

    private fun withEntries(
        next: List<IdeCompletionEntry>,
        preferred: IdeCompletionEntry,
    ): IdeCompletionState {
        val wanted = preferred.proposal
        val selected =
            if (manualSelection) {
                next
                    .indexOfFirst {
                        val item = it.proposal
                        item.label == wanted.label && item.kind == wanted.kind && item.detail == wanted.detail &&
                            item.symbol == wanted.symbol && item.origin == wanted.origin && item.insertText == wanted.insertText
                    }
            } else {
                -1
            }
        return copy(
            entries = next,
            manualSelection = selected >= 0,
            hiddenSelection = null,
            firstVisibleIndex =
                firstVisibleIndex.coerceAtMost(
                    (
                        next.size -
                            IDE_COMPLETION_VISIBLE_ROWS
                    ).coerceAtLeast(0),
                ),
        ).withSelection(selected.coerceAtLeast(0).toLong())
    }

    fun withIdentity(identity: AnalysisSnapshotIdentity): IdeCompletionState = copy(identity = identity)

    fun move(delta: Int): IdeCompletionState = copy(manualSelection = true).withSelection(selectedIndex.toLong() + delta)

    fun movePage(
        pages: Int,
        pageSize: Int,
    ): IdeCompletionState {
        require(pageSize > 0) { "completion page size must be positive" }
        return copy(manualSelection = true).withSelection(selectedIndex.toLong() + pages.toLong() * pageSize)
    }

    fun select(
        currentIdentity: AnalysisSnapshotIdentity,
        currentPath: VirtualSourcePath,
        currentDocumentRevision: Long,
        currentTargetRevision: Long,
    ): IdeCompletionSelection? {
        if (
            identity != currentIdentity || path != currentPath || documentRevision != currentDocumentRevision ||
            targetRevision != currentTargetRevision
        ) {
            return null
        }
        return IdeCompletionSelection(identity, path, documentRevision, targetRevision, replacement, selectedEntry)
    }

    private fun withSelection(index: Long): IdeCompletionState {
        val selected = index.coerceIn(0, entries.lastIndex.toLong()).toInt()
        val first =
            when {
                selected < firstVisibleIndex -> selected
                selected >= firstVisibleIndex + IDE_COMPLETION_VISIBLE_ROWS -> selected - IDE_COMPLETION_VISIBLE_ROWS + 1
                else -> firstVisibleIndex
            }
        return copy(selectedIndex = selected, firstVisibleIndex = first)
    }

    companion object {
        fun create(
            identity: AnalysisSnapshotIdentity,
            path: VirtualSourcePath,
            documentRevision: Long,
            targetRevision: Long,
            replacement: EditorRange,
            entries: List<IdeCompletionEntry>,
            selectedIndex: Int = 0,
        ): IdeCompletionState {
            require(documentRevision >= 0 && targetRevision >= 0) { "completion revisions must not be negative" }
            require(entries.isNotEmpty()) { "completion popup must contain at least one entry" }
            require(selectedIndex in entries.indices) { "completion selection exceeds entry range" }
            val pool = Collections.unmodifiableList(entries.toList())
            return IdeCompletionState(
                identity,
                VirtualSourcePath.kotlin(path.value),
                documentRevision,
                targetRevision,
                replacement,
                pool,
                pool,
                pool,
                null,
                selectedIndex != 0,
                selectedIndex,
                (selectedIndex - IDE_COMPLETION_VISIBLE_ROWS + 1).coerceAtLeast(0),
            )
        }
    }
}
