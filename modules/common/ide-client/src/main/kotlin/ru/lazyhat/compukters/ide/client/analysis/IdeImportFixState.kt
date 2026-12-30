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
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.AnalysisSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.ImportQuickFix
import ru.lazyhat.compukters.ide.editor.EditorRange

/** Immutable worker proposals, bound to the exact document and target that requested them. */
data class IdeImportFixState(
    val identity: AnalysisSnapshotIdentity,
    val path: VirtualSourcePath,
    val documentRevision: Long,
    val targetRevision: Long,
    val reference: EditorRange,
    val items: List<ImportQuickFix>,
    val selectedIndex: Int = 0,
    val afterDot: Boolean = false,
) {
    init {
        require(items.isNotEmpty() && selectedIndex in items.indices)
    }

    fun move(delta: Int): IdeImportFixState =
        copy(selectedIndex = (selectedIndex.toLong() + delta).coerceIn(0, items.lastIndex.toLong()).toInt())

    companion object {
        fun create(
            result: AnalysisResult.ImportFixes,
            path: VirtualSourcePath,
            revision: Long,
            targetRevision: Long,
        ): IdeImportFixState? =
            result.reference?.takeIf { result.items.isNotEmpty() }?.let {
                IdeImportFixState(result.identity, path, revision, targetRevision, it, result.items)
            }
    }
}
