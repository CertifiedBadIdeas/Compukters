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

import ru.lazyhat.compukters.ide.client.state.IdePageState
import ru.lazyhat.compukters.ide.client.state.IdeProjectSummary
import ru.lazyhat.compukters.ide.client.state.IdeViewState

internal class IdeProjectSearch : AutoCloseable {
    private var editor = IdeTextField("", 256)
    private var terms = emptyList<String>()
    private var dragBounds: IdeRect? = null
    var selected = -1
        private set

    fun view() = editor.view()

    fun clear() {
        editor.close()
        editor = IdeTextField("", 256)
        dragBounds = null
        terms = emptyList()
        selected = -1
    }

    override fun close() = editor.close()

    fun type(text: String) = update { editor.type(text) }

    fun edit(
        event: IdeKeyInput,
        read: () -> String,
        write: (String) -> Unit,
    ) = update { editor.keyPressed(event, read, write) }

    private fun update(action: () -> Unit): Boolean {
        val before = view().text
        action()
        val after = view().text
        if (before == after) return false
        terms = after.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        selected = if (terms.isEmpty()) -1 else 0
        return true
    }

    fun move(
        delta: Int,
        count: Int,
        first: Int,
    ) {
        if (count == 0) return
        selected = if (selected < 0) first.coerceIn(0, count - 1) else (selected + delta).coerceIn(0, count - 1)
    }

    // Both drawing and hit testing consume this same projection, including the folder actions.
    fun filtered(state: IdeViewState): IdeViewState {
        if (terms.isEmpty()) return state

        fun matches(project: IdeProjectSummary) =
            terms.all { term ->
                project.displayName.contains(term, ignoreCase = true) ||
                    (!project.external && project.directoryName.contains(term, ignoreCase = true)) ||
                    project.path.contains(term, ignoreCase = true)
            }

        val page =
            when (val page = state.page) {
                IdePageState.Opening -> return state
                is IdePageState.Start -> IdePageState.Start(page.projects.filter(::matches), page.error)
                is IdePageState.Workspace -> IdePageState.Workspace(page.value.copy(projects = page.value.projects.filter(::matches)))
            }
        return state.copy(page = page)
    }

    fun press(
        event: IdePointerInput,
        model: IdeDrawModel,
        doubleClick: Boolean,
    ): Boolean {
        val panel =
            model.panels.firstOrNull { it.kind == IdePanelKind.ProjectSelection || it.kind == IdePanelKind.ProjectSwitcher } ?: return false
        val bounds = bounds(panel.bounds, panel.kind == IdePanelKind.ProjectSwitcher)
        if (!editor.press(event.x(), event.y(), bounds, event.modifiers() and IdeModifier.SHIFT != 0, doubleClick)) return false
        dragBounds = bounds
        return true
    }

    fun drag(x: Double) = dragBounds?.let { editor.drag(x, it) } ?: false

    fun scrolled(first: Int) {
        selected = if (terms.isEmpty()) -1 else first
    }

    fun release() {
        dragBounds = null
        editor.release()
    }

    companion object {
        const val HEIGHT = 24

        fun bounds(
            panel: IdeRect,
            switcher: Boolean,
        ): IdeRect {
            val top = panel.top + if (switcher) IdeWindowSurface.PADDING else 2
            val right = panel.right - if (switcher) IdeWindowSurface.PADDING else 4
            return IdeRect(panel.left + 76, top, right, top + HEIGHT - 4)
        }
    }
}
