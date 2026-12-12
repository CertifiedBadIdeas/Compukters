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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class IdeRenderGeometryTest {
    @Test
    fun `bottom panel stays below the editor and does not shorten project tree`() {
        val bounds = geometry()
        assertEquals(bounds.editor.left, bounds.diagnostics!!.left)
        assertEquals(bounds.editor.right, bounds.diagnostics.right)
        assertEquals(bounds.content.bottom, bounds.tree!!.bottom)
        assertEquals(bounds.editor.bottom, bounds.diagnosticsSplitter!!.top)
        assertEquals(bounds.editor.left, bounds.diagnosticsSplitter.left)
        assertEquals(bounds.tree.bottom, bounds.treeSplitter!!.bottom)
    }

    @Test
    fun `focus starts beside the stripe and devices reserve the same width for tabs and source`() {
        for (width in listOf(300, 474, 620, 960, 1280, 2560, 3840)) {
            fun layout(mode: IdeWorkspaceMode) =
                IdeRenderGeometry.compute(
                    width,
                    540,
                    240,
                    160,
                    true,
                    true,
                    IdeCodeFontProfile.DEFAULT,
                    true,
                    true,
                    mode,
                )
            val focus = layout(IdeWorkspaceMode.Focus)
            assertEquals(focus.toolStripe.right, focus.editor.left)
            assertEquals(width, focus.editor.right)
            assertFalse(focus.treeVisible || focus.diagnosticsExpanded)
            assertEquals(null, focus.devices)
            val layout = layout(IdeWorkspaceMode.Devices)
            assertTrue(layout.editor.width >= IdeRenderGeometry.MINIMUM_EDITOR_WIDTH)
            assertEquals(layout.editor.right, layout.fileTabs!!.right)
            assertEquals(layout.editor.left, layout.findBar!!.left)
            if (width >= 474) {
                val devices = checkNotNull(layout.devices)
                assertEquals(layout.editor.right + IdeRenderGeometry.SPLITTER_SIZE, devices.left)
                assertEquals(layout.editor.right, layout.diagnostics!!.right)
                assertTrue(layout.tree == null || layout.tree.right < layout.editor.left)
            } else {
                assertEquals(null, layout.devices)
                assertTrue(layout.content.contains(layout.deviceBounds))
            }
        }
    }

    @Test
    fun `tabs and find reserve independent rows while preserving editor minimum and origin`() {
        val original = geometry()
        val tabs = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT, tabsVisible = true)
        val both =
            IdeRenderGeometry.compute(
                960,
                540,
                180,
                120,
                true,
                true,
                IdeCodeFontProfile.DEFAULT,
                findVisible = true,
                tabsVisible = true,
            )
        assertEquals(original.editor.top, tabs.fileTabs!!.top)
        assertEquals(original.editor.top + IdeRenderGeometry.FILE_TABS_HEIGHT, tabs.editor.top)
        assertEquals(both.fileTabs!!.bottom, both.findBar!!.top)
        assertEquals(both.findBar.bottom, both.editor.top)
        assertEquals(original.editor.bottom, both.editor.bottom)
        val compact =
            IdeRenderGeometry.compute(
                500,
                240,
                96,
                64,
                true,
                true,
                IdeCodeFontProfile.DEFAULT,
                findVisible = true,
                tabsVisible = true,
            )
        assertTrue(compact.supported)
        assertTrue(compact.editor.height >= IdeRenderGeometry.MINIMUM_EDITOR_HEIGHT)
    }

    @Test
    fun `find bar reserves space without changing source hit testing origin or minimum editor size`() {
        val normal = geometry()
        val searching = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT, findVisible = true)
        assertEquals(normal.editor.top + IdeRenderGeometry.FIND_BAR_HEIGHT, searching.editor.top)
        assertEquals(searching.editor.top, searching.findBar!!.bottom)
        assertEquals(normal.editor.bottom, searching.editor.bottom)
        val compact = IdeRenderGeometry.compute(500, 240, 96, 64, true, true, IdeCodeFontProfile.DEFAULT, findVisible = true)
        assertTrue(compact.supported)
        assertTrue(compact.editor.height >= IdeRenderGeometry.MINIMUM_EDITOR_HEIGHT)
    }

    @Test
    fun `normal scaled viewport produces exact half-open panels and code cells`() {
        val geometry = geometry()

        assertEquals(IdeRect(0, 0, 960, 540), geometry.panel)
        assertEquals(IdeRect(0, 0, 20, 540), geometry.toolStripe)
        assertEquals(IdeRect(20, 0, 960, 24), geometry.header)
        assertEquals(IdeRect(20, 24, 960, 46), geometry.toolbar)
        assertEquals(IdeRect(20, 522, 960, 540), geometry.status)
        assertEquals(IdeRect(20, 46, 200, 522), geometry.tree)
        assertEquals(IdeRect(200, 46, 205, 522), geometry.treeSplitter)
        assertEquals(IdeRect(205, 46, 960, 397), geometry.editor)
        assertEquals(IdeRect(205, 397, 960, 402), geometry.diagnosticsSplitter)
        assertEquals(IdeRect(205, 402, 960, 522), geometry.diagnostics)
        assertEquals(124, geometry.codeColumns)
        assertEquals(28, geometry.codeRows)
        assertEquals(0, geometry.panel.left % 2, "1920 physical pixels at GUI scale 2 maps deterministically to 960 GUI pixels")
    }

    @Test
    fun `small viewport collapses diagnostics then hides tree`() {
        val collapsed =
            IdeRenderGeometry.compute(500, 240, 96, 64, diagnosticsExpanded = true, treeVisible = true, font = IdeCodeFontProfile.DEFAULT)
        assertTrue(collapsed.supported)
        assertFalse(collapsed.diagnosticsExpanded)
        assertTrue(collapsed.treeVisible)
        assertTrue(collapsed.editor.width >= IdeRenderGeometry.MINIMUM_EDITOR_WIDTH)
        assertTrue(collapsed.editor.height >= IdeRenderGeometry.MINIMUM_EDITOR_HEIGHT)

        val hidden =
            IdeRenderGeometry.compute(300, 200, 96, 64, diagnosticsExpanded = true, treeVisible = true, font = IdeCodeFontProfile.DEFAULT)
        assertTrue(hidden.supported)
        assertFalse(hidden.diagnosticsExpanded)
        assertFalse(hidden.treeVisible)
        assertEquals(null, hidden.tree)
        assertEquals(null, hidden.treeSplitter)

        val unsupported =
            IdeRenderGeometry.compute(200, 170, 96, 64, diagnosticsExpanded = true, treeVisible = true, font = IdeCodeFontProfile.DEFAULT)
        assertFalse(unsupported.supported)
        assertIs<IdeGeometryFallback.Unsupported>(unsupported.fallback)
        assertTrue(unsupported.unsupportedMessage.isNotBlank())
    }

    @Test
    fun `explicitly hidden panels remain hidden and editor metrics derive the row count`() {
        val font = IdeCodeFontProfile.DEFAULT
        val geometry =
            IdeRenderGeometry.compute(960, 540, 180, 120, diagnosticsExpanded = false, treeVisible = false, font = font)
        assertFalse(geometry.treeVisible)
        assertFalse(geometry.diagnosticsExpanded)
        assertEquals((geometry.editor.width - IDE_SCROLLBAR_SIZE) / font.cellWidth, geometry.codeColumns)
        assertEquals((geometry.editor.height - IDE_SCROLLBAR_SIZE) / font.cellHeight, geometry.codeRows)
    }

    @Test
    fun `splitter projections clamp before persistence`() {
        val geometry = geometry()

        assertEquals(IdeRenderGeometry.MINIMUM_TREE_WIDTH, geometry.treeWidthAt(-10_000))
        assertEquals(695, geometry.treeWidthAt(10_000))
        assertEquals(IdeRenderGeometry.MINIMUM_DIAGNOSTICS_HEIGHT, geometry.diagnosticsHeightAt(10_000))
        assertEquals(351, geometry.diagnosticsHeightAt(-10_000))
        assertEquals(233, geometry.treeWidthAt(geometry.content.left + 233))
        assertEquals(151, geometry.diagnosticsHeightAt(geometry.content.bottom - 151))
    }

    @Test
    fun `completion popup chooses below then above and remains clipped to editor`() {
        val geometry = geometry()
        val below = geometry.completionPopup(IdeRect(300, 100, 306, 110), 260, 100)
        assertEquals(CompletionPopupPlacement.Below, below.placement)
        assertEquals(IdeRect(300, 110, 560, 210), below.bounds)

        val above = geometry.completionPopup(IdeRect(900, 350, 906, 360), 260, 100)
        assertEquals(CompletionPopupPlacement.Above, above.placement)
        assertEquals(IdeRect(700, 250, 960, 350), above.bounds)
    }

    @Test
    fun `anchored semantic popup stays inside editor at both edge anchors`() {
        val geometry = geometry()
        val below = geometry.anchoredPopup(IdeRect(205, 46, 207, 56), 300, 90)
        val above = geometry.anchoredPopup(IdeRect(954, 387, 960, 397), 300, 90)

        assertEquals(AnchoredPopupPlacement.Below, below.placement)
        assertEquals(IdeRect(205, 56, 505, 146), below.bounds)
        assertEquals(AnchoredPopupPlacement.Above, above.placement)
        assertEquals(IdeRect(660, 297, 960, 387), above.bounds)
    }

    private fun geometry() =
        IdeRenderGeometry.compute(
            viewportWidth = 960,
            viewportHeight = 540,
            treeWidth = 180,
            diagnosticsHeight = 120,
            diagnosticsExpanded = true,
            treeVisible = true,
            font = IdeCodeFontProfile.DEFAULT,
        )
}
