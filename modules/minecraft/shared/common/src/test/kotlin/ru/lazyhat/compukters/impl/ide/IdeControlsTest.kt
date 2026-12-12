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
import kotlin.test.assertTrue

class IdeControlsTest {
    private val bounds = IdeRect(10, 10, 90, 30)
    private val target = IdeHitTarget(IdeHitAction.Build, bounds, true, null, IdeFocusGroup.Page, IdeDrawLayers.Z_TARGET)

    @Test
    fun `roles share bounds and hover never replaces a selected or disabled surface`() {
        for (role in IdeControlStyle.entries) {
            val normal = IdeControls.target(target, role)
            assertEquals(role.idle, normal.panel.color)
            assertEquals(target.bounds, normal.panel.bounds)
            assertEquals(role.hover, normal.panel.hoverColor)
            val selected = IdeControls.target(target.copy(selected = true), role)
            assertEquals(null, selected.panel.hoverColor)
            assertEquals(if (role == IdeControlStyle.Mode) IdeColors.MODE else IdeColors.SELECTION, selected.panel.color)
            val disabled = IdeControls.target(target.copy(enabled = false), role)
            assertEquals(null, disabled.panel.hoverColor)
            assertEquals(IdeColors.DISABLED, role.label(false))
            assertEquals(target.bounds, disabled.panel.bounds)
        }
    }

    @Test
    fun `painted button has clear corners and an intact label area`() {
        val surface = IdeControls.target(target, IdeControlStyle.Primary).panel
        for (hovered in listOf(false, true)) {
            val fills = mutableListOf<IdeRect>()
            IdeControls.paint({ rect, color ->
                assertEquals(if (hovered) IdeColors.PRIMARY_HOVER else IdeColors.PRIMARY, color)
                assertTrue(bounds.contains(rect))
                fills += rect
            }, surface, hovered)
            assertFalse(fills.any { it.containsPoint(10.0, 10.0) })
            assertTrue(fills.any { it.containsPoint(50.0, 20.0) })
            assertTrue(fills.any { it.containsPoint(10.0, 20.0) })
        }
    }

    @Test
    fun `only the visible topmost control receives hover`() {
        val output = IdeDrawBuilder(IdeCodeFontProfile.DEFAULT)
        output.control(IdeControls.target(target, IdeControlStyle.Ghost))
        output.disableTargets()
        output.panel(IdePanelKind.Dialog, bounds, IdeColors.DIALOG, IdeDrawLayers.Z_DIALOG)
        output.target(IdeHitAction.Confirm, bounds, true, z = IdeDrawLayers.Z_DIALOG_TARGET, style = IdeControlStyle.Primary)
        output.hoverControl(20, 20)
        val model = output.build()
        assertEquals(listOf(IdeColors.CLEAR, IdeColors.DIALOG, IdeColors.PRIMARY_HOVER), model.panels.map { it.color })
        assertEquals(listOf(false, true), model.hitTargets.map { it.enabled })
    }
}
