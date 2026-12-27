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

import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.ProjectTree

/** Selection and clipboard are local to one project session, independent of the text clipboard. */
internal class IdeExplorerSelection {
    private val selected = linkedSetOf<ProjectPath>()
    private var anchor: ProjectPath? = null
    var focus: ProjectPath? = null
        private set
    val paths: Set<ProjectPath> get() = selected
    private var clipboard: IdeCommand.PasteEntries? = null
    private var checkedTree: ProjectTree? = null
    val canPaste: Boolean get() = clipboard != null
    val cut: Set<ProjectPath> get() = clipboard?.takeIf { it.move }?.sources.orEmpty()

    fun reset() {
        select(null)
        clipboard = null
        checkedTree = null
    }

    fun cancelCut() {
        if (clipboard?.move == true) clipboard = null
    }

    fun select(path: ProjectPath?) {
        selected.clear()
        if (path != null) selected.add(path)
        focus = path
        anchor = path
    }

    fun context(path: ProjectPath?) {
        if (path == null || path !in selected) select(path) else focus = path
    }

    fun extend(
        path: ProjectPath,
        rows: List<IdeExplorerRow>,
        range: Boolean,
        additive: Boolean,
    ) {
        if (range) {
            val ordered = rows.mapNotNull { (it as? IdeExplorerRow.ProjectEntry)?.entry?.path }
            val from = ordered.indexOf(anchor)
            val to = ordered.indexOf(path)
            if (from < 0 || to < 0) return select(path)
            if (!additive) selected.clear()
            selected.addAll(ordered.subList(minOf(from, to), maxOf(from, to) + 1))
            focus = path
        } else {
            if (!selected.add(path)) selected.remove(path)
            focus = path.takeIf { it in selected } ?: selected.lastOrNull()
            anchor = focus
        }
    }

    fun synchronize(
        rows: List<IdeExplorerRow>,
        tree: ProjectTree,
    ) {
        if (selected.isNotEmpty()) {
            val visible = rows.mapNotNullTo(hashSetOf()) { (it as? IdeExplorerRow.ProjectEntry)?.entry?.path }
            selected.retainAll(visible)
            if (focus !in selected) focus = selected.lastOrNull()
            if (anchor !in selected) anchor = focus
        }
        val staged = clipboard ?: return
        if (tree === checkedTree) return
        checkedTree = tree
        val remaining = tree.flatten().mapNotNullTo(linkedSetOf()) { it.path.takeIf(staged.sources::contains) }
        if (remaining.size != staged.sources.size) clipboard = if (remaining.isEmpty()) null else staged.copy(sources = remaining)
    }

    fun stage(
        tree: ProjectTree,
        move: Boolean,
    ) {
        if (selected.isEmpty()) return
        checkedTree = tree
        clipboard = IdeCommand.PasteEntries(selected.toSet(), null, tree, move)
    }

    fun paste(directory: ProjectPath?): IdeCommand.PasteEntries? = clipboard?.copy(directory = directory)
}
