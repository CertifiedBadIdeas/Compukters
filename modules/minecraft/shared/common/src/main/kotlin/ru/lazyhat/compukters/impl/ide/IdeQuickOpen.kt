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

import ru.lazyhat.compukters.ide.client.state.IdeWorkspaceView
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.ProjectFileSearch
import ru.lazyhat.compukters.ide.project.tree.ProjectTree

sealed interface QuickChoice {
    val value: String

    data class File(
        val path: ProjectPath,
    ) : QuickChoice {
        override val value get() = path.value
    }

    data class Block(
        val entry: IdeBlock,
        val approximate: Boolean = false,
    ) : QuickChoice {
        override val value get() = entry.id
    }
}

class IdeQuickOpen(
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
) : AutoCloseable {
    private var editor: IdeTextField? = null
    private var project: String? = null
    private var tree: ProjectTree? = null
    private var preferred: List<ProjectPath> = emptyList()
    private var catalog: (() -> IdeResourceIndex)? = null
    private var index: IdeResourceIndex? = null
    private var tab = ResourceTab.Blocks
    private var detailFirst = 0
    private var copied: IdeCatalogCopy? = null
    private var copiedAt = 0L
    private var languageRevision = 0
    private var preview: IdeBlock? = null

    private fun current() = preview ?: (results.getOrNull(selected) as? QuickChoice.Block)?.entry

    private var target: ProjectPath? = null
    private var results: List<QuickChoice> = emptyList()
    private var selected = 0
    private var first = 0
    val visible: Boolean get() = editor != null

    fun open(workspace: IdeWorkspaceView) {
        close()
        project = workspace.project.directoryName
        tree = workspace.tree
        preferred = listOfNotNull(workspace.activeFile) + workspace.openFiles.asReversed().map { it.path }
        editor = IdeTextField("", 256)
        search()
    }

    fun openBlocks(
        workspace: IdeWorkspaceView,
        source: () -> IdeResourceIndex,
    ) {
        close()
        project = workspace.project.directoryName
        target = workspace.activeFile
        catalog = source
        index = source()
        tab = ResourceTab.Blocks
        editor = IdeTextField("", 256)
        search()
    }

    fun synchronize(workspace: IdeWorkspaceView?) {
        if (!visible) return
        if (workspace == null || workspace.project.directoryName != project) {
            close()
            return
        }
        if (catalog != null) {
            val fresh = catalog?.invoke()
            if (index !== fresh || fresh?.languageRevision != languageRevision) {
                index = fresh
                search()
            }
            if (workspace.activeFile != target) close()
            return
        }
        if (workspace.tree !== tree) {
            val path = results.getOrNull(selected)
            tree = workspace.tree
            search()
            selected = results.indexOf(path).coerceAtLeast(0)
        }
    }

    private fun search() {
        copied = null
        val query = editor?.view()?.text.orEmpty()
        val resources = index
        results =
            if (resources != null) {
                languageRevision = resources.languageRevision
                val active = resources.activeTab(tab, query)
                resources.search(active, query)
            } else {
                tree?.let { ProjectFileSearch.search(it.flatten(), query, preferred).map { QuickChoice.File(it) } }.orEmpty()
            }
        preview = null
        detailFirst = 0
        selected = 0
        first = 0
    }

    fun view(panel: IdeRect): IdeQuickOpenView? {
        val field = editor ?: return null
        val geometry = layout(panel)
        field.layout(geometry.field)
        if (selected < first) first = selected
        if (selected >= first + geometry.rows) first = selected - geometry.rows + 1
        first = first.coerceIn(0, (results.size - geometry.rows).coerceAtLeast(0))
        val input = field.view()
        val active = index?.activeTab(tab, input.text) ?: tab
        return IdeQuickOpenView(
            input,
            results,
            selected,
            first,
            index != null,
            active,
            current(),
            detailFirst,
            copied?.takeIf { nowMillis() - copiedAt < 1_500L },
        )
    }

    fun type(text: String) {
        val field = editor ?: return
        val before = field.view().text
        field.type(text)
        if (before != field.view().text) search()
    }

    fun key(
        event: IdeKeyInput,
        clipboard: () -> String,
        copy: (String) -> Unit,
        panel: IdeRect,
    ) {
        preview = null
        detailFirst = 0
        when (event.key) {
            IdeKeyCode.TAB -> {
                if (index != null) switch(ResourceTab.entries[(tab.ordinal + 1) % 3])
            }

            IdeKeyCode.UP -> {
                selected = (selected - 1).coerceAtLeast(0)
            }

            IdeKeyCode.DOWN -> {
                selected = (selected + 1).coerceAtMost((results.size - 1).coerceAtLeast(0))
            }

            IdeKeyCode.PAGE_UP -> {
                selected = (selected - layout(panel).rows).coerceAtLeast(0)
            }

            IdeKeyCode.PAGE_DOWN -> {
                selected =
                    (selected + layout(panel).rows).coerceAtMost((results.size - 1).coerceAtLeast(0))
            }

            else -> {
                val field = editor ?: return
                val before = field.view().text
                field.keyPressed(event, clipboard, copy)
                if (before != field.view().text) search()
            }
        }
    }

    private fun layout(panel: IdeRect) = IdeQuickOpenGeometry.compute(panel, index != null)

    private fun switch(
        next: ResourceTab,
        query: String = editor?.view()?.text.orEmpty(),
    ) {
        tab = next
        val text = if (next != ResourceTab.Tags && index?.activeTab(next, query) == ResourceTab.Tags) "" else query
        if (editor?.view()?.text != text) {
            editor?.close()
            editor = IdeTextField(text, 256)
        }
        search()
    }

    private fun browse(
        choice: IdeBlock,
        registry: ResourceTab,
    ) {
        switch(if (choice.members == null) registry else ResourceTab.Tags, choice.id)
        // The same tag ID can have different members in the two registries.
        selected =
            results
                .indexOfFirst { it is QuickChoice.Block && it.entry.registry == registry && it.value == choice.id }
                .coerceAtLeast(0)
    }

    private fun rowAt(
        x: Double,
        y: Double,
        layout: IdeQuickOpenGeometry,
    ): Int? {
        if (!layout.list.containsPoint(x, y)) return null
        return (first + ((y - layout.list.top) / IdeQuickOpenGeometry.ROW_HEIGHT).toInt()).takeIf { it in results.indices }
    }

    fun hover(
        x: Double,
        y: Double,
        panel: IdeRect,
    ) {
        if (index == null) return
        val row = rowAt(x, y, layout(panel)) ?: return
        val entry = (results[row] as QuickChoice.Block).entry
        if (entry !== current()) detailFirst = 0
        preview = entry
    }

    private fun copied(
        entry: IdeBlock,
        detail: Int? = null,
    ) {
        copied = IdeCatalogCopy(entry, detail)
        copiedAt = nowMillis()
    }

    fun press(
        x: Double,
        y: Double,
        panel: IdeRect,
        shift: Boolean,
        doubleClick: Boolean,
        control: Boolean = false,
        right: Boolean = false,
        copy: (String) -> Unit = {},
    ): QuickChoice? {
        val geometry = layout(panel)
        val field = editor ?: return null
        if (index != null) {
            for (next in ResourceTab.entries) {
                if (geometry.tab(next).containsPoint(x, y)) {
                    if (!right) switch(next)
                    return null
                }
            }
            val entry = current()
            if (entry != null) {
                for (offset in 0 until geometry.detailRows) {
                    if (!geometry.detailRow(offset).containsPoint(x, y)) continue
                    val at = detailFirst + offset
                    val choice =
                        entry.members?.getOrNull(at) ?: entry.tags.elementAtOrNull(at)?.let { tag ->
                            index?.lookup(tag)
                        } ?: return null
                    if (right) {
                        copy(choice.id)
                        copied(entry, at)
                    } else if (control) {
                        return QuickChoice.Block(choice).also { close() }
                    } else {
                        browse(choice, entry.registry)
                    }
                    return null
                }
            }
        }
        if (!right && field.press(x, y, geometry.field, shift, doubleClick)) return null
        val row = rowAt(x, y, geometry) ?: return null
        val result = results[row]
        if (right) {
            if (result is QuickChoice.Block) {
                copy(result.value)
                copied(result.entry)
            }
            return null
        }
        selected = row
        preview = null
        detailFirst = 0
        if (result is QuickChoice.Block) {
            if (control) return takeSelected()
            if (result.entry.members != null) {
                browse(result.entry, result.entry.registry)
                return null
            }
        }
        return if (doubleClick) takeSelected() else null
    }

    fun drag(
        x: Double,
        panel: IdeRect,
    ) {
        editor?.drag(x, layout(panel).field)
    }

    fun release() {
        editor?.release()
    }

    fun scroll(
        x: Double,
        y: Double,
        direction: Int,
        panel: IdeRect,
    ) {
        val geometry = layout(panel)
        if (geometry.field.containsPoint(x, y)) editor?.scroll(direction * 3)
        if (index != null && geometry.detail.containsPoint(x, y)) {
            val resource = current() ?: return
            val count = resource.members?.size ?: resource.tags.size
            detailFirst = (detailFirst + direction).coerceIn(0, (count - geometry.detailRows).coerceAtLeast(0))
        }
        if (geometry.list.containsPoint(x, y) && results.isNotEmpty()) {
            first = (first + direction).coerceIn(0, (results.size - geometry.rows).coerceAtLeast(0))
            selected = (selected + direction).coerceIn(results.indices)
            preview = null
            detailFirst = 0
            hover(x, y, panel)
        }
    }

    fun takeSelected(): QuickChoice? = results.getOrNull(selected)?.also { close() }

    override fun close() {
        editor?.close()
        editor = null
        copied = null
        catalog = null
        index = null
        target = null
        tree = null
        project = null
        results = emptyList()
        preferred = emptyList()
        preview = null
        detailFirst = 0
        selected = 0
        first = 0
    }
}

/** Keep identical selectors in different registries and panels visually distinct. */
data class IdeCatalogCopy(
    val entry: IdeBlock,
    val detail: Int?,
)

data class IdeQuickOpenView(
    val field: IdeTextFieldView,
    val results: List<QuickChoice>,
    val selected: Int,
    val first: Int,
    val blocks: Boolean,
    val tab: ResourceTab = ResourceTab.Blocks,
    val preview: IdeBlock? = null,
    val detailFirst: Int = 0,
    val copied: IdeCatalogCopy? = null,
)

data class IdeQuickOpenGeometry(
    val bounds: IdeRect,
    val field: IdeRect,
    val list: IdeRect,
    val rows: Int,
) {
    val detail get() = IdeRect(list.right + 8, list.top, bounds.right - 12, list.bottom)
    val detailRows get() = ((list.height - 70) / 20).coerceAtLeast(0)

    fun detailRow(offset: Int): IdeRect {
        val top = detail.top + 70 + offset * 20
        return IdeRect(detail.left, top, detail.right, top + 20)
    }

    fun tab(tab: ResourceTab): IdeRect {
        val width = minOf(88, field.width / 3)
        val left = field.right - (3 - tab.ordinal) * width
        return IdeRect(left + 2, bounds.top + 4, left + width, bounds.top + 26)
    }

    companion object {
        const val ROW_HEIGHT = 30

        fun compute(
            panel: IdeRect,
            catalog: Boolean = false,
        ): IdeQuickOpenGeometry {
            val width = minOf(if (catalog) 760 else 480, panel.width - 32)
            val height = minOf(if (catalog) 420 else 316, panel.height - 40)
            val left = panel.left + (panel.width - width) / 2
            val top = panel.top + (panel.height - height) / 3
            val bounds = IdeRect(left, top, left + width, top + height)
            val field = IdeRect(left + 12, top + 30, bounds.right - 12, top + 54)
            val rows = ((height - 104) / ROW_HEIGHT).coerceAtLeast(1)
            val list = IdeRect(left + 12, top + 78, if (catalog) left + width / 2 else bounds.right - 12, top + 78 + rows * ROW_HEIGHT)
            return IdeQuickOpenGeometry(bounds, field, list, rows)
        }
    }
}
