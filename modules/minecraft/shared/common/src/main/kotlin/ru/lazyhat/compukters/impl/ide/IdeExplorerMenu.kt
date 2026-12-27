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

import ru.lazyhat.compukters.ide.project.fs.ProjectPath

data class IdeExplorerMenu(
    val project: String,
    val path: ProjectPath?,
    val computer: Boolean,
    val x: Int,
    val y: Int,
    val index: Int = -1,
    val count: Int = 1,
    val canPaste: Boolean = false,
) {
    val items =
        buildList {
            if (computer) {
                add(IdeHitAction.RefreshComputer to "Refresh computer")
            } else {
                if (count <= 1) {
                    add(IdeHitAction.CreateText to "New file…")
                    add(IdeHitAction.CreateDirectory to "New directory…")
                }
                if (path != null) {
                    val suffix = if (count > 1) " ($count)" else ""
                    add(IdeHitAction.CopyEntries to "Copy$suffix    Ctrl+C")
                    add(IdeHitAction.CutEntries to "Cut$suffix     Ctrl+X")
                }
                if (canPaste && count <= 1) add(IdeHitAction.PasteEntries to "Paste       Ctrl+V")
                if (path != null && count <= 1) {
                    add(IdeHitAction.Rename to "Rename…    F2")
                    add(IdeHitAction.MoveEntry to "Move…")
                }
                if (path != null) {
                    val label = if (count > 1) "Delete ($count)…" else "Delete…"
                    add(IdeHitAction.Delete to "$label     Del")
                }
            }
        }

    internal fun draw(
        output: IdeDrawBuilder,
        panelBounds: IdeRect,
    ) = with(output) {
        disableTargets()
        val width = minOf(158, panelBounds.width)
        val height = items.size * 22 + 8
        val left = x.coerceIn(panelBounds.left, panelBounds.right - width)
        val top = y.coerceIn(panelBounds.top, panelBounds.bottom - height)
        val popup = IdeRect(left, top, left + width, top + height)
        panel(IdePanelKind.ExplorerMenu, popup, IdeColors.DIALOG, IdeDrawLayers.Z_TOOL_WINDOW)
        items.forEachIndexed { i, (action, label) ->
            val start = top + 4 + i * 22
            val rect = IdeRect(left + 4, start, popup.right - 4, start + 22)
            target(
                action,
                rect,
                true,
                z = IdeDrawLayers.Z_TOOL_WINDOW_TARGET,
                selected = i == index,
                style = IdeControlStyle.Ghost,
            )
            centeredUi(
                IdeTextKind.Dialog,
                fitUi(label, rect.width - 14),
                rect.left + 7,
                rect,
                if (action == IdeHitAction.Delete) IdeColors.ERROR else IdeColors.TEXT,
                z = IdeDrawLayers.Z_TOOL_WINDOW_TEXT,
            )
        }
    }
}
