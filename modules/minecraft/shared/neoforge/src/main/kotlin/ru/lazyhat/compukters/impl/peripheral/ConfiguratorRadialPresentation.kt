/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import net.minecraft.network.chat.Component
import ru.lazyhat.compukters.impl.ide.IdeColors
import ru.lazyhat.compukters.impl.ide.IdeFillCanvas
import ru.lazyhat.compukters.impl.ide.IdeRect
import ru.lazyhat.compukters.impl.ide.IdeWindowSurface

/** Canonical radial presentation; target leaves supply only their drawing API and font metrics. */
internal object ConfiguratorRadialPresentation {
    fun draw(
        width: Int,
        height: Int,
        mouseX: Int,
        mouseY: Int,
        textWidth: (Component) -> Int,
        lineHeight: Int,
        fill: (Int, Int, Int, Int, Int) -> Unit,
        text: (Component, Int, Int, Int) -> Unit,
    ) {
        val cx = width / 2
        val cy = height / 2
        val selected = ConfiguratorRadialGeometry.select((mouseX - cx).toDouble(), (mouseY - cy).toDouble())
        val canvas = IdeFillCanvas { r, color -> fill(r.left, r.top, r.right, r.bottom, color) }

        fun circle(
            radius: Int,
            color: Int,
        ) {
            IdeWindowSurface.roundedFill(canvas, IdeRect(cx - radius, cy - radius, cx + radius + 1, cy + radius + 1), color, radius)
        }
        circle(ConfiguratorRadialGeometry.OUTER + 1, IdeColors.WINDOW_BORDER)
        circle(ConfiguratorRadialGeometry.OUTER, IdeColors.PANEL)
        ConfiguratorRadialGeometry.spans.forEach { span ->
            if (span.width < 3) return@forEach
            fill(
                cx + span.x + 1,
                cy + span.y,
                cx + span.x + span.width - 1,
                cy + span.y + 1,
                if (selected == span.sector) IdeColors.PRIMARY else IdeColors.DIALOG,
            )
        }

        fun label(
            component: Component,
            x: Int,
            y: Int,
            color: Int,
        ) {
            text(component, x - textWidth(component) / 2, y - lineHeight / 2, color)
        }
        circle(ConfiguratorRadialGeometry.INNER - 1, IdeColors.CONTROL_BORDER)
        circle(ConfiguratorRadialGeometry.INNER - 2, if (selected == null) IdeColors.HOVER else IdeColors.PANEL_ALT)
        ConfiguratorRadialGeometry.modes.forEachIndexed { index, mode ->
            val x = cx + ConfiguratorRadialGeometry.labelX(index)
            val y = cy + ConfiguratorRadialGeometry.labelY(index)
            val active = index == selected
            val icon = if (active) IdeColors.EMPHASIS else IdeColors.ACCENT
            val pixels = icons.getValue(mode)
            pixels.forEachIndexed { row, bits ->
                bits.forEachIndexed { col, bit ->
                    if (bit == '#') {
                        val left = x - bits.length + col * 2
                        val top = y - 14 + row * 2
                        fill(left, top, left + 2, top + 2, icon)
                    }
                }
            }
            label(
                Component.translatable("screen.compukters.configurator.radial.$mode"),
                x,
                y + 9,
                if (active) IdeColors.EMPHASIS else IdeColors.TEXT,
            )
        }
        label(Component.translatable("gui.cancel"), cx, cy, if (selected == null) IdeColors.TEXT else IdeColors.MUTED)

        fun caption(
            key: String,
            y: Int,
            color: Int,
        ) {
            val value = Component.translatable(key)
            val half = textWidth(value) / 2 + 8
            IdeWindowSurface.paint(canvas, IdeRect(cx - half, y - 9, cx + half, y + 9), IdeColors.DIALOG)
            label(value, cx, y, color)
        }
        caption("screen.compukters.configurator.radial", maxOf(9, cy - ConfiguratorRadialGeometry.OUTER - 17), IdeColors.EMPHASIS)
        caption("screen.compukters.configurator.radial.hint", minOf(height - 9, cy + ConfiguratorRadialGeometry.OUTER + 17), IdeColors.TEXT)
    }

    private val icons =
        mapOf(
            "name" to listOf("####....", "#...#...", "#.#..#..", "#.....#.", ".#.....#", "..#...#.", "...#.#..", "....#..."),
            "network" to
                listOf("...###...", "...#.#...", "...###...", "....#....", ".#######.", ".#.....#.", "###...###", "#.#...#.#", "###...###"),
            "display" to listOf("#########", "#.......#", "#.......#", "#.......#", "#.......#", "#########", "....#....", "..#####.."),
            "keyboard" to
                listOf(
                    "...........",
                    "###########",
                    "#.........#",
                    "#.#.#.#.#.#",
                    "#.........#",
                    "#..#####..#",
                    "#.........#",
                    "###########",
                ),
        )
}
