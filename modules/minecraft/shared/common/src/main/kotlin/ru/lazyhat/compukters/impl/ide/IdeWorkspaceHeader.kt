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
import ru.lazyhat.compukters.ide.client.target.IdeTargetState

/** Header layout reserves independent bounds for project navigation, file and target. */
internal object IdeWorkspaceHeader {
    fun draw(
        output: IdeDrawBuilder,
        geometry: IdeRenderGeometry,
        workspace: IdeWorkspaceView,
        target: IdeTargetState,
        projectSwitcherOpen: Boolean,
    ): IdeRect {
        val header = geometry.header
        val title = workspace.project.displayName
        val right = header.right - IdeUiScaleControl.WIDTH - 14
        val available = right - header.left
        val brand = available >= 580
        val full = available >= 255
        val projectLeft = header.left + if (brand) 88 else 4
        if (brand) {
            val badge = IdeRect(header.left + 2, header.top + 5, header.left + 16, header.bottom - 5)
            output.panel(IdePanelKind.Header, badge, IdeColors.ACCENT, radius = IdeMetrics.BUTTON_RADIUS)
            output.centeredUi(IdeTextKind.Header, "C", badge.left + 4, badge, IdeColors.PANEL)
            output.ui(IdeTextKind.Header, "Compukters", badge.right + 5, geometry.font.centeredCellTop(header), IdeColors.TEXT)
        }
        val modeWidths = if (full) listOf(42, 60, 48) else listOf(16, 16, 16)
        val modeWidth = modeWidths.sum() + 4
        val maxProject = minOf((header.width / 4).coerceAtLeast(64), right - projectLeft - modeWidth - 4)
        val width = (output.uiWidth(title) + 24).coerceIn(minOf(maxProject, 64), maxProject)
        val project = IdeRect(projectLeft, header.top + 3, projectLeft + width, header.bottom - 3)
        output.target(
            IdeHitAction.ProjectSwitcher,
            project,
            true,
            if (projectSwitcherOpen) null else "Choose or manage projects",
            selected = projectSwitcherOpen,
            style = IdeControlStyle.Ghost,
        )
        output.ui(
            IdeTextKind.Header,
            "${output.fitUi(title, project.width - 22)} ▾",
            project.left + 6,
            geometry.font.centeredCellTop(project),
            clip = project,
        )
        val modeLeft = ((header.left + header.right - modeWidth) / 2).coerceIn(project.right + 4, right - modeWidth)
        val track = IdeRect(modeLeft - 2, project.top - 2, modeLeft + modeWidth + 2, project.bottom + 2)
        output.panel(IdePanelKind.Header, track, IdeColors.TAB_BAR, radius = IdeMetrics.PANEL_RADIUS)
        var x = modeLeft
        val actions = listOf(IdeHitAction.CodeMode, IdeHitAction.Peripherals, IdeHitAction.FocusMode)
        for ((i, mode) in IdeWorkspaceMode.entries.withIndex()) {
            val rect = IdeRect(x, project.top, x + modeWidths[i], project.bottom)
            val selected = geometry.mode == mode
            output.target(actions[i], rect, true, if (full) null else mode.name, selected = selected, style = IdeControlStyle.Mode)
            val label = if (full) mode.name else mode.name.take(1)
            output.centeredUi(
                IdeTextKind.Header,
                label,
                rect.left + (rect.width - output.uiWidth(label)) / 2,
                rect,
                if (selected) IdeColors.TEXT else IdeColors.MUTED,
            )
            x = rect.right + 2
        }
        if (right - x >= 36) {
            val bounds = IdeRect(x + 4, header.top, right, header.bottom)
            val label = output.fitUi(targetLabel(target), bounds.width)
            output.ui(
                IdeTextKind.Header,
                label,
                right - output.uiWidth(label),
                geometry.font.centeredCellTop(header),
                if (target.attachedTarget != null) IdeColors.ONLINE else IdeColors.MUTED,
                bounds,
            )
        }
        return project
    }
}
