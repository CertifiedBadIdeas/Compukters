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

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.EntityRenderersEvent
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent
import ru.lazyhat.compukters.impl.compat.Identifier

@EventBusSubscriber(modid = MOD, value = [Dist.CLIENT])
object AssemblyClient {
    @JvmStatic @SubscribeEvent
    fun renderers(event: EntityRenderersEvent.RegisterRenderers) {
        event.registerBlockEntityRenderer(Assembly.entityType) { PanelRenderer() }
    }

    @JvmStatic @SubscribeEvent
    fun screens(event: RegisterMenuScreensEvent) {
        event.register(Assembly.generatorMenu, ::GeneratorScreen)
        for (model in Chassis.entries) event.register(model.menu, ::AssemblyScreen)
    }
}

typealias GuiGraphics = net.minecraft.client.gui.GuiGraphicsExtractor

abstract class AssemblyContainer<M : AbstractContainerMenu>(
    menu: M,
    inventory: Inventory,
    title: Component,
    panelWidth: Int,
) : AbstractContainerScreen<M>(menu, inventory, title, panelWidth, 206) {
    protected abstract fun clickControl(
        x: Double,
        y: Double,
        button: Int,
    ): Boolean

    protected abstract fun drawBoard(
        g: GuiGraphics,
        partial: Float,
        x: Int,
        y: Int,
    )

    protected abstract fun drawPart(
        g: GuiGraphics,
        slot: Slot,
    ): Boolean

    protected abstract fun highlight(
        g: GuiGraphics,
        slot: Slot,
    ): Boolean

    protected abstract fun hints(
        g: GuiGraphics,
        x: Int,
        y: Int,
    )

    protected fun GuiGraphics.image(
        texture: Identifier,
        x: Int,
        y: Int,
        u: Float,
        v: Float,
        w: Int,
        h: Int,
        width: Int,
        height: Int,
    ) = blit(RenderPipelines.GUI_TEXTURED, texture, x, y, u, v, w, h, width, height)

    protected fun GuiGraphics.beginBoard(
        x: Int,
        y: Int,
    ) {
        pose().pushMatrix()
        pose().translate(x.toFloat(), y.toFloat())
    }

    protected fun GuiGraphics.endBoard() {
        pose().popMatrix()
    }

    protected fun GuiGraphics.hint(
        value: Component,
        x: Int,
        y: Int,
    ) = setTooltipForNextFrame(font, value, x, y)

    protected fun GuiGraphics.drawString(
        f: Font,
        value: String,
        x: Int,
        y: Int,
        color: Int,
        shadow: Boolean,
    ) = text(f, value, x, y, color, shadow)

    protected fun GuiGraphics.drawString(
        f: Font,
        value: FormattedCharSequence,
        x: Int,
        y: Int,
        color: Int,
        shadow: Boolean,
    ) = text(f, value, x, y, color, shadow)

    override fun mouseClicked(
        event: MouseButtonEvent,
        doubleClick: Boolean,
    ) = clickControl(event.x(), event.y(), event.button()) || super.mouseClicked(event, doubleClick)

    override fun extractBackground(
        g: GuiGraphics,
        x: Int,
        y: Int,
        partial: Float,
    ) {
        super.extractBackground(g, x, y, partial)
        drawBoard(g, partial, x, y)
    }

    override fun extractSlot(
        g: GuiGraphics,
        slot: Slot,
        x: Int,
        y: Int,
    ) {
        if (!drawPart(g, slot)) {
            super.extractSlot(g, slot, x, y)
        } else if (hoveredSlot === slot) {
            highlight(g, slot)
        }
    }

    override fun extractLabels(
        g: GuiGraphics,
        x: Int,
        y: Int,
    ) = Unit

    override fun extractTooltip(
        g: GuiGraphics,
        x: Int,
        y: Int,
    ) {
        super.extractTooltip(g, x, y)
        hints(g, x, y)
    }
}
