/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import ru.lazyhat.compukters.impl.ide.IdeColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ConfiguratorLayoutTest {
    @Test
    fun `small and large screens keep controls inside their own rows after scrolling and resizing`() {
        for ((width, height) in listOf(320 to 240, 460 to 280, 960 to 540)) {
            for (size in listOf(0, 1, 4, 50)) {
                val layout = ConfiguratorLayout(width, height, size, 100)
                assertEquals(size, layout.end)
                assertTrue(layout.panel.left >= 0 && layout.panel.top >= 0)
                assertTrue(layout.panel.right <= width && layout.panel.bottom <= height)
                assertTrue(layout.field.bottom < layout.list.top)
                assertTrue(layout.panel.contains(layout.list))
                assertTrue(layout.panel.contains(layout.done) && layout.panel.contains(layout.cancel))
                assertTrue(layout.cancel.right < layout.done.left && layout.cancel.top > layout.list.bottom)
                assertEquals(layout.cancel.top, layout.done.top)
                assertEquals(layout.cancel.width, layout.done.width)
                for (i in layout.first until layout.end) {
                    assertTrue(layout.list.contains(layout.row(i)))
                    assertTrue(layout.row(i).contains(layout.remove(i)))
                }
            }
        }
    }

    @Test
    fun `radial selection paints exactly the pointed sector and preserves the center cancel area`() {
        val width = 320
        val height = 240
        val cx = width / 2
        val cy = height / 2
        for (selected in -1..3) {
            val pixels = IntArray(width * height)
            val colors = mutableListOf<Int>()
            ConfiguratorRadialPresentation.draw(
                width,
                height,
                cx + if (selected < 0) 0 else ConfiguratorRadialGeometry.labelX(selected),
                cy + if (selected < 0) 0 else ConfiguratorRadialGeometry.labelY(selected),
                { 40 },
                9,
                { left, top, right, bottom, color ->
                    assertTrue(left >= 0 && top >= 0 && right <= width && bottom <= height)
                    for (y in top until bottom) pixels.fill(color, y * width + left, y * width + right)
                },
                { _, _, _, color -> colors += color },
            )
            for (index in 0..3) {
                val x = cx + ConfiguratorRadialGeometry.labelX(index) / 2
                val y = cy + ConfiguratorRadialGeometry.labelY(index) / 2
                assertEquals(if (index == selected) IdeColors.PRIMARY else IdeColors.DIALOG, pixels[y * width + x])
                assertEquals(if (index == selected) IdeColors.EMPHASIS else IdeColors.TEXT, colors[index])
            }
            assertEquals(if (selected < 0) IdeColors.HOVER else IdeColors.PANEL_ALT, pixels[cy * width + cx])
            assertEquals(7, colors.size)
        }
    }
}
