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

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.Slot
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.client.event.EntityRenderersEvent
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent
import ru.lazyhat.compukters.impl.compat.Identifier

@EventBusSubscriber(modid = MOD, bus = EventBusSubscriber.Bus.MOD, value = [Dist.CLIENT])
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

typealias GuiGraphics = net.minecraft.client.gui.GuiGraphics

abstract class AssemblyContainer<M : AbstractContainerMenu>(
    menu: M,
    inventory: Inventory,
    title: Component,
    panelWidth: Int,
) : AbstractContainerScreen<M>(menu, inventory, title) {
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
    ) = blit(texture, x, y, u, v, w, h, width, height)

    init {
        imageWidth = panelWidth
        imageHeight = 206
    }

    protected fun GuiGraphics.beginBoard(
        x: Int,
        y: Int,
    ) {
        pose().pushPose()
        pose().translate(x.toFloat(), y.toFloat(), 0f)
    }

    protected fun GuiGraphics.endBoard() = pose().popPose()

    protected fun GuiGraphics.hint(
        value: Component,
        x: Int,
        y: Int,
    ) = renderTooltip(font, value, x, y)

    override fun mouseClicked(
        x: Double,
        y: Double,
        button: Int,
    ) = clickControl(x, y, button) || super.mouseClicked(x, y, button)

    override fun renderBg(
        g: GuiGraphics,
        partial: Float,
        x: Int,
        y: Int,
    ) = drawBoard(g, partial, x, y)

    override fun renderSlot(
        g: GuiGraphics,
        slot: Slot,
    ) {
        if (!drawPart(g, slot)) super.renderSlot(g, slot)
    }

    override fun renderSlotHighlight(
        g: GuiGraphics,
        slot: Slot,
        x: Int,
        y: Int,
        z: Float,
    ) {
        if (!highlight(g, slot)) super.renderSlotHighlight(g, slot, x, y, z)
    }

    override fun renderLabels(
        g: GuiGraphics,
        x: Int,
        y: Int,
    ) = Unit

    override fun render(
        g: GuiGraphics,
        x: Int,
        y: Int,
        partial: Float,
    ) {
        super.render(g, x, y, partial)
        renderTooltip(g, x, y)
        hints(g, x, y)
    }
}
