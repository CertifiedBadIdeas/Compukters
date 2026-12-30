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

package ru.lazyhat.compukters.impl.assembly

import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import ru.lazyhat.compukters.impl.compat.Identifier

abstract class IndustrialScreen<M : AbstractContainerMenu>(
    menu: M,
    inventory: Inventory,
    title: Component,
    panelWidth: Int,
) : AssemblyContainer<M>(menu, inventory, title, panelWidth) {
    protected companion object {
        val texture = Identifier.fromNamespaceAndPath(MOD, "textures/gui/industrial.png")
        const val ACCENT = 0xffd277
        const val CAPTION = 0xd9e5ed
    }

    protected fun GuiGraphics.rect(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        color: Int,
    ) = fill(x, y, x + w, y + h, color)

    protected fun GuiGraphics.label(
        s: String,
        x: Int,
        y: Int,
        color: Int = CAPTION,
    ) {
        drawString(font, s, x - font.width(s) / 2, y, color or 0xff000000.toInt(), false)
    }

    protected fun GuiGraphics.sprite(
        x: Int,
        y: Int,
        u: Int,
        v: Int,
        w: Int,
        h: Int,
    ) {
        image(texture, x, y, u.toFloat(), v.toFloat(), w, h, 512, 256)
    }

    override fun clickControl(
        x: Double,
        y: Double,
        button: Int,
    ) = false

    override fun drawPart(
        g: GuiGraphics,
        slot: Slot,
    ) = false

    override fun highlight(
        g: GuiGraphics,
        slot: Slot,
    ) = false
}
