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

/** A control's visual bounds and interaction target are created together. */
data class IdeControlDraw(
    val panel: IdePanelDraw,
    val target: IdeHitTarget,
)

/** Shared measurements are in virtual UI pixels. Hit rectangles keep their full size. */
object IdeMetrics {
    const val BUTTON_RADIUS = 3
    const val PANEL_RADIUS = 5
    const val FIELD_RADIUS = 3
    const val GUTTER = 4
    const val ROW = 18
    const val TREE_TOP = 5
    const val ICON = 13
    const val TOOLTIP_X = 2 * GUTTER
    const val TOOLTIP_Y = GUTTER + 2
}

/** A quiet action is transparent until hovered. Selected states always remain identifiable. */
enum class IdeControlStyle(
    val idle: Int,
    val hover: Int,
    val foreground: Int = IdeColors.TEXT,
) {
    Standard(IdeColors.TAB_BAR, IdeColors.HOVER),
    Ghost(IdeColors.CLEAR, IdeColors.HOVER, IdeColors.MUTED),
    Neutral(IdeColors.CONTROL, IdeColors.CONTROL_HOVER),
    Primary(IdeColors.PRIMARY, IdeColors.PRIMARY_HOVER, IdeColors.EMPHASIS),
    Mode(IdeColors.TAB_BAR, IdeColors.HOVER, IdeColors.MUTED),
    Danger(IdeColors.DANGER, IdeColors.DANGER_HOVER, IdeColors.EMPHASIS),
    Run(IdeColors.RUN, IdeColors.RUN_HOVER, IdeColors.RUN_TEXT),
    ;

    fun label(
        enabled: Boolean,
        selected: Boolean = false,
    ): Int =
        when {
            selected -> IdeColors.EMPHASIS
            !enabled -> IdeColors.DISABLED
            else -> foreground
        }
}

object IdeControls {
    const val BACKGROUND_OFFSET = 20

    fun target(
        target: IdeHitTarget,
        style: IdeControlStyle = IdeControlStyle.Neutral,
    ): IdeControlDraw {
        val color =
            when {
                target.selected && style == IdeControlStyle.Mode -> IdeColors.MODE
                target.selected -> IdeColors.SELECTION
                !target.enabled && style != IdeControlStyle.Ghost -> IdeColors.PANEL_ALT
                else -> style.idle
            }
        val panel =
            IdePanelDraw(
                IdePanelKind.Control,
                target.bounds,
                color,
                target.zIndex - BACKGROUND_OFFSET,
                radius = if (style == IdeControlStyle.Standard) 0 else IdeMetrics.BUTTON_RADIUS,
                hoverColor = style.hover.takeIf { target.enabled && !target.selected },
            )
        return IdeControlDraw(panel, target)
    }

    fun field(
        bounds: IdeRect,
        inside: IdeRect,
        focused: Boolean,
        z: Int,
    ): List<IdeFillDraw> {
        val border = if (focused) IdeColors.ACCENT else IdeColors.CONTROL_BORDER
        return listOf(
            IdeFillDraw(IdeFillKind.Border, bounds, border, z, IdeMetrics.FIELD_RADIUS),
            IdeFillDraw(IdeFillKind.Background, inside, IdeColors.FIELD, z + 1, IdeMetrics.FIELD_RADIUS - 1),
        )
    }

    fun paint(
        canvas: IdeFillCanvas,
        panel: IdePanelDraw,
        hovered: Boolean = false,
    ) {
        val color = if (hovered) panel.hoverColor ?: panel.color else panel.color
        if (color != IdeColors.CLEAR) IdeWindowSurface.roundedFill(canvas, panel.bounds, color, panel.radius)
    }
}
