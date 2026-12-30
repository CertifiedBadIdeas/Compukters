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

class GeneratorScreen(
    menu: GeneratorMenu,
    inventory: Inventory,
    title: Component,
) : IndustrialScreen<GeneratorMenu>(menu, inventory, title, 172) {
    private fun text(
        key: String,
        vararg args: Any,
    ) = Component.translatable("generator.$MOD.$key", *args)

    override fun drawBoard(
        g: GuiGraphics,
        partial: Float,
        x: Int,
        y: Int,
    ) {
        g.beginBoard(leftPos, topPos)
        // The right-hand panel of the assembly atlas includes the inventory and hotbar.
        g.sprite(0, 0, 144, 0, imageWidth, imageHeight)
        g.label(text("title").string, 86, 10, ACCENT)
        val state = menu.status
        val color =
            when (state) {
                "running" -> 0x53ffcd
                "blocked" -> 0xff9977
                else -> CAPTION
            }
        g.label(text(state).string, 86, 24, color)

        for (i in 0..1) {
            val slot = menu.slots[i]
            g.sprite(slot.x - 1, slot.y - 1, 148, 121, 18, 18)
        }
        // Flow from the fuel slot to the returned container.
        g.rect(20, 58, 2, 6, 0xff95aaba.toInt())
        for (i in 0..2) g.rect(18 + i, 63 + i, 6 - 2 * i, 1, 0xff95aaba.toInt())

        val capacity = GeneratorStorage.CAPACITY
        g.label("${menu.stored} / $capacity FE", 99, 39)
        g.rect(40, 51, 118, 8, 0xff101924.toInt())
        val fill = menu.stored * 116 / capacity
        if (fill > 0) {
            g.rect(41, 52, fill, 6, 0xff29b994.toInt())
            g.rect(41, 52, fill, 1, 0xff8fffe0.toInt())
        }
        g.label(text("rate", menu.generated, menu.maximum).string, 99, 64)
        val reserve = text("reserve", menu.remaining).string
        g.label(if (font.width(reserve) <= 120) reserve else "${menu.remaining} FE", 99, 78, ACCENT)
        g.label(playerInventoryTitle.string, 86, 109)
        g.endBoard()
    }

    override fun hints(
        g: GuiGraphics,
        x: Int,
        y: Int,
    ) {
        if (!menu.carried.isEmpty) return
        val sx = x - leftPos
        val sy = y - topPos
        val slot = hoveredSlot
        val hint =
            when {
                slot != null && slot.hasItem() -> return
                slot === menu.slots[0] -> "fuel_hint"
                slot === menu.slots[1] -> "return_hint"
                sx !in 39..159 -> return
                sy in 37..60 -> "buffer_hint"
                sy in 62..74 -> "rate_hint"
                sy in 76..90 -> "reserve_hint"
                else -> return
            }
        g.hint(text(hint), x, y)
    }
}
