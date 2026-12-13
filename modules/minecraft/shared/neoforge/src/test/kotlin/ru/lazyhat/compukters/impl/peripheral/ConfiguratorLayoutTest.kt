/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import ru.lazyhat.compukters.impl.ide.IdeColors
import ru.lazyhat.compukters.impl.ide.IdeScrollbarInteraction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConfiguratorLayoutTest {
    @Test
    fun `network overview fits another row and keeps the scroll offset when editing`() {
        val overview = ConfiguratorLayout(400, 270, 7, 2, editing = false)
        val editor = ConfiguratorLayout(400, 270, 7, overview.first, editing = true)
        assertEquals(editor.rows + 1, overview.rows)
        assertEquals(overview.first, editor.first)
        assertEquals(overview.panel, editor.panel)
        assertEquals(overview.close, editor.close)
        assertTrue(overview.panel.contains(overview.edit))
        assertTrue(overview.edit.bottom < overview.list.top - 13)
        assertTrue(overview.list.bottom < overview.close.top)
        assertTrue(overview.remove(overview.first).right < assertNotNull(overview.scrollbar).track.left)
        assertNull(ConfiguratorLayout(400, 270, 5, 0, editing = false).scrollbar)
    }

    @Test
    fun `device scrollbar is separate from row actions and disappears when all rows fit`() {
        for (size in listOf(0, 1, 4)) assertNull(ConfiguratorLayout(400, 270, size, 1).scrollbar)
        val resized = ConfiguratorLayout(400, 540, 7, 3)
        assertNull(resized.scrollbar)
        assertEquals(0, resized.first)
        for (offset in 0..3) {
            val layout = ConfiguratorLayout(400, 270, 7, offset)
            val bar = assertNotNull(layout.scrollbar)
            assertEquals(4, bar.page)
            assertEquals(3, bar.maximum)
            assertEquals(offset, bar.position)
            assertTrue(layout.list.contains(bar.track))
            assertTrue(bar.track.contains(bar.thumb))
            for (index in layout.first until layout.end) {
                assertTrue(layout.row(index).right <= bar.track.left)
                assertTrue(layout.remove(index).right < bar.track.left)
            }
        }
    }

    @Test
    fun `device thumb follows a drag outside the track and track clicks move a page`() {
        var layout = ConfiguratorLayout(400, 270, 7, 1)
        val scroll = IdeScrollbarInteraction()
        val bar = assertNotNull(layout.scrollbar)
        val x = bar.thumb.left + 1.0

        fun move(position: Int) {
            layout = ConfiguratorLayout(400, 270, 7, position)
        }

        fun press(y: Double) = scroll.press(listOf(assertNotNull(layout.scrollbar)), x, y) { _, pos -> move(pos) }

        assertTrue(press(bar.thumb.top + 2.0))
        assertTrue(scroll.drag(x - 100, layout.list.bottom + 5.0) { _, pos -> move(pos) })
        assertEquals(3, layout.first)
        assertEquals(7, layout.end)
        assertEquals(bar.track.bottom, assertNotNull(layout.scrollbar).thumb.bottom)
        assertTrue(scroll.release())
        assertFalse(scroll.drag(x, 0.0) { _, pos -> move(pos) })
        assertTrue(press(bar.track.top + 1.0))
        assertEquals(0, layout.first)
        assertEquals(bar.track.top, assertNotNull(layout.scrollbar).thumb.top)
        assertFalse(scroll.active)
        assertTrue(press(bar.track.bottom - 1.0))
        assertEquals(3, layout.first)
    }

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
                assertTrue(layout.panel.contains(layout.save) && layout.panel.contains(layout.close))
                assertEquals(layout.field.top, layout.save.top)
                assertEquals(layout.field.bottom, layout.save.bottom)
                assertTrue(layout.field.right < layout.save.left)
                assertEquals(layout.list.left, layout.field.left)
                assertEquals(layout.list.right, layout.save.right)
                assertTrue(layout.close.top > layout.list.bottom)
                assertEquals(layout.list.left, layout.close.left)
                assertEquals(layout.list.right, layout.close.right)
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
