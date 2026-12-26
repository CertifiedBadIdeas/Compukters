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

import ru.lazyhat.compukters.ide.client.files.IdeComputerChildren
import ru.lazyhat.compukters.ide.client.files.IdeComputerNode
import ru.lazyhat.compukters.ide.client.files.IdeComputerTreeState
import ru.lazyhat.compukters.ide.client.state.IdeWorkspaceView
import ru.lazyhat.compukters.ide.client.target.IdeTargetVirtualPath
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.ProjectFileKind
import ru.lazyhat.compukters.ide.project.tree.ProjectTreeEntry

sealed interface IdeExplorerRow {
    data class ProjectRoot(
        val name: String,
        val expanded: Boolean = true,
    ) : IdeExplorerRow

    data class ProjectEntry(
        val entry: ProjectTreeEntry,
        val expanded: Boolean? = if (entry.kind is ProjectFileKind.Directory) true else null,
    ) : IdeExplorerRow

    data class ComputerRoot(
        val state: IdeComputerTreeState,
    ) : IdeExplorerRow

    data class ComputerEntry(
        val node: IdeComputerNode,
        val depth: Int,
    ) : IdeExplorerRow
}

fun IdeWorkspaceView.explorerRows(
    collapsed: Set<ProjectPath> = emptySet(),
    projectExpanded: Boolean = true,
): List<IdeExplorerRow> =
    buildList {
        add(IdeExplorerRow.ProjectRoot(project.displayName, projectExpanded))
        if (projectExpanded) {
            // ProjectTree is ordered depth first. Skip descendants only in the presentation.
            var hiddenPrefix: String? = null
            for (entry in tree.flatten()) {
                if (hiddenPrefix?.let { entry.path.value.startsWith(it) } == true) continue
                hiddenPrefix = null
                val directory = entry.kind is ProjectFileKind.Directory
                val expanded = if (directory) entry.path !in collapsed else null
                if (expanded == false) hiddenPrefix = entry.path.value + "/"
                add(IdeExplorerRow.ProjectEntry(entry, expanded))
            }
        }
        add(IdeExplorerRow.ComputerRoot(computerTree))
        val available = computerTree as? IdeComputerTreeState.Available ?: return@buildList
        appendComputerChildren(available.root, depth = 1, available.expanded)
    }

private fun MutableList<IdeExplorerRow>.appendComputerChildren(
    directory: IdeComputerNode.Directory,
    depth: Int,
    expanded: Set<IdeTargetVirtualPath>,
) {
    if (directory.path !in expanded) return
    val children = (directory.children as? IdeComputerChildren.Loaded)?.nodes ?: return
    children.forEach { node ->
        add(IdeExplorerRow.ComputerEntry(node, depth))
        if (node is IdeComputerNode.Directory) appendComputerChildren(node, depth + 1, expanded)
    }
}

internal fun visibleExplorerRows(height: Int): Int = (height - IdeMetrics.TREE_TOP).coerceAtLeast(0) / IdeMetrics.ROW
