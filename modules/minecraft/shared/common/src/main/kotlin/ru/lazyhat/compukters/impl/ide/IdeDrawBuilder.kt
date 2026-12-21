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

import ru.lazyhat.compukters.ide.client.git.IdeGitField
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.ide.git.GitOperation
import ru.lazyhat.compukters.impl.ide.IdeDrawLayers.Z_CONTENT
import ru.lazyhat.compukters.impl.ide.IdeDrawLayers.Z_POPUP
import ru.lazyhat.compukters.impl.ide.IdeDrawLayers.Z_TARGET
import ru.lazyhat.compukters.impl.ide.IdeDrawLayers.Z_TEXT

/** Per-assembly primitive collector; controls share their visual and interactive bounds. */
internal open class IdeDrawBuilder(
    protected val font: IdeCodeFontProfile,
    val hoverScroll: Int = 0,
    val hoverDocumentation: IdeHoverDocumentation? = null,
) {
    var hoverPointer: Pair<Int, Int>? = null
    var hoverControlDown = false
    var blockLookup: (String) -> IdeBlock? = { null }
    val blockHints = mutableListOf<Pair<IdeRect, IdeBlock>>()
    protected val panels = mutableListOf<IdePanelDraw>()
    protected val text = mutableListOf<IdeTextDraw>()
    protected val fills = mutableListOf<IdeFillDraw>()
    protected val scissors = mutableListOf<IdeScissorDraw>()
    protected val hitTargets = mutableListOf<IdeHitTarget>()
    protected val icons = mutableListOf<IdeIconDraw>()
    protected var gitScrollMaximum: Int? = null
    protected var gitPreviewScrollMaximum: Int? = null
    protected var gitPreviewBounds: IdeRect? = null
    protected val gitFieldFocusScroll = mutableMapOf<IdeGitField, Int>()
    protected var bottomScrollMaximum = 0
    private val scrollbars = mutableListOf<IdeScrollbar>()
    var hoverBounds: IdeRect? = null
        private set
    var resources: ResourceSuggestions? = null
    val resourceRows = mutableMapOf<IdeRect, Int>()
    val hoverActions = mutableMapOf<IdeRect, HoverAction>()
    private var hoverScrollMaximum = 0

    fun scrollbar(
        bar: IdeScrollbar,
        zIndex: Int,
    ) {
        if (bar.maximum <= 0 || bar.track.width <= 4 || bar.track.height <= 4) return
        scrollbars += bar
        fill(IdeFillDraw(IdeFillKind.Background, bar.track, IdeColors.EDITOR, zIndex))
        fill(IdeFillDraw(IdeFillKind.Background, bar.thumb, IdeColors.SCROLLBAR, zIndex + 1, IdeMetrics.BUTTON_RADIUS))
    }

    fun hoverViewport(
        bounds: IdeRect,
        maximum: Int,
    ) {
        hoverBounds = bounds
        hoverScrollMaximum = maximum
    }

    fun disableTargets() {
        for (index in hitTargets.indices) hitTargets[index] = hitTargets[index].copy(enabled = false)
    }

    fun icon(draw: IdeIconDraw) {
        icons += draw
    }

    fun fill(draw: IdeFillDraw) {
        fills += draw
    }

    fun scissor(draw: IdeScissorDraw) {
        scissors += draw
    }

    fun hit(target: IdeHitTarget) {
        hitTargets += target
    }

    fun uiWidth(value: String): Int = value.codePointCount(0, value.length) * font.cellWidth

    /** Bound fitting work by the visible code-point budget, matching the font used for drawing. */
    fun fitUi(
        value: String,
        width: Int,
    ): String {
        val columns = (width / font.cellWidth).coerceAtLeast(0)
        val points = value.codePoints().limit(columns.toLong() + 1).toArray()
        if (points.size <= columns) return value
        if (columns == 0) return ""
        return String(points, 0, columns - 1) + "…"
    }

    fun ui(
        kind: IdeTextKind,
        value: String,
        x: Int,
        y: Int,
        color: Int = IdeColors.TEXT,
        clip: IdeRect? = null,
        z: Int = Z_TEXT,
        rotation: IdeTextRotation = IdeTextRotation.None,
    ) {
        text += IdeTextDraw(kind, value, x, y + font.glyphDrawOffsetY, color, IdeTextStyle.Ui, font, clip, null, z, rotation)
    }

    fun centeredUi(
        kind: IdeTextKind,
        value: String,
        x: Int,
        bounds: IdeRect,
        color: Int = IdeColors.TEXT,
        z: Int = Z_TEXT,
    ) = ui(kind, value, x, font.centeredCellTop(bounds), color, bounds, z)

    fun code(
        kind: IdeTextKind,
        value: String,
        x: Int,
        y: Int,
        color: Int,
        clip: IdeRect,
        style: IdeTextStyle = IdeTextStyle.Plain,
        sourceRange: EditorRange? = null,
        z: Int = Z_TEXT,
    ) {
        text += IdeTextDraw(kind, value, x, y, color, style, font, clip, sourceRange, z)
    }

    fun panel(
        kind: IdePanelKind,
        bounds: IdeRect,
        color: Int,
        z: Int = Z_CONTENT,
        radius: Int = 0,
    ) {
        if (z >= Z_POPUP) {
            fills += IdeWindowSurface.shadows(bounds, z - 1)
        }
        panels += IdePanelDraw(kind, bounds, color, z, radius)
    }

    fun target(
        action: IdeHitAction,
        bounds: IdeRect,
        enabled: Boolean,
        tooltip: String? = null,
        focusGroup: IdeFocusGroup = IdeFocusGroup.Page,
        z: Int = Z_TARGET,
        selected: Boolean = false,
        choiceIndex: Int? = null,
        gitOperation: GitOperation? = null,
        gitCommand: IdeCommand? = null,
        style: IdeControlStyle = IdeControlStyle.Neutral,
    ) {
        val control =
            IdeControls.target(
                IdeHitTarget(
                    action,
                    bounds,
                    enabled,
                    tooltip,
                    focusGroup,
                    z,
                    selected,
                    choiceIndex,
                    gitOperation = gitOperation,
                    gitCommand = gitCommand,
                ),
                style,
            )
        control(control)
    }

    fun control(draw: IdeControlDraw) {
        panels += draw.panel
        hitTargets += draw.target
    }

    /** Hover follows the topmost target after dialogs have disabled the controls underneath. */
    fun hoverControl(
        x: Int,
        y: Int,
    ) {
        val target =
            hitTargets.asReversed().firstOrNull {
                it.bounds.containsPoint(x.toDouble(), y.toDouble())
            } ?: return
        if (!target.enabled) return
        val z = target.zIndex - IdeControls.BACKGROUND_OFFSET
        val index = panels.indexOfLast { it.hoverColor != null && it.zIndex == z && it.bounds == target.bounds }
        if (index < 0 ||
            panels.any {
                it.zIndex > z && it.kind != IdePanelKind.Control && it.bounds.containsPoint(x.toDouble(), y.toDouble())
            }
        ) {
            return
        }
        val panel = panels[index]
        panels[index] = panel.copy(color = checkNotNull(panel.hoverColor))
    }

    fun buttonLabel(
        kind: IdeTextKind,
        value: String,
        bounds: IdeRect,
        color: Int = IdeColors.TEXT,
        z: Int = Z_TEXT,
    ) {
        val padding = minOf(IdeMetrics.GUTTER, (bounds.width / 10).coerceAtLeast(1))
        val text = fitUi(value, bounds.width - 2 * padding)
        centeredUi(kind, text, bounds.left + (bounds.width - uiWidth(text)) / 2, bounds, color, z)
    }

    fun build(): IdeDrawModel =
        IdeDrawModel(
            panels.toList(),
            text.toList(),
            fills.toList(),
            scissors.toList(),
            hitTargets.toList(),
            icons.toList(),
            scrollbars = scrollbars.toList(),
            hoverBounds = hoverBounds,
            hoverActions = hoverActions,
            resourceRows = resourceRows,
            hoverScrollMaximum = hoverScrollMaximum,
            bottomScrollMaximum = bottomScrollMaximum,
            gitScrollMaximum = gitScrollMaximum,
            gitPreviewScrollMaximum = gitPreviewScrollMaximum,
            gitPreviewBounds = gitPreviewBounds,
            gitFieldFocusScroll = gitFieldFocusScroll.toMap(),
        )
}
