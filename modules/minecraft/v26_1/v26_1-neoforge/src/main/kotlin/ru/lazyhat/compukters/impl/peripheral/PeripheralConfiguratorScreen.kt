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
 */

package ru.lazyhat.compukters.impl.peripheral

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.world.InteractionHand
import net.neoforged.neoforge.client.network.ClientPacketDistributor
import org.lwjgl.glfw.GLFW
import ru.lazyhat.compukters.impl.ide.IdeFillCanvas
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralConfiguratorSnapshot

internal class PeripheralConfiguratorScreen(
    hand: InteractionHand,
    snapshot: PeripheralConfiguratorSnapshot,
) : ConfiguratorBaseScreen(hand, snapshot) {
    override fun sendName(payload: SavePayload) = ClientPacketDistributor.sendToServer(payload)

    override fun removeMember(payload: RemoveMemberPayload) = ClientPacketDistributor.sendToServer(payload)

    override fun mouseClicked(
        event: MouseButtonEvent,
        doubleClick: Boolean,
    ): Boolean = (event.button() == 0 && pressScrollbar(event.x(), event.y())) || super.mouseClicked(event, doubleClick)

    override fun mouseDragged(
        event: MouseButtonEvent,
        dragX: Double,
        dragY: Double,
    ): Boolean = (event.button() == 0 && dragScrollbar(event.x(), event.y())) || super.mouseDragged(event, dragX, dragY)

    override fun mouseReleased(event: MouseButtonEvent): Boolean = (event.button() == 0 && scroll.release()) || super.mouseReleased(event)

    override fun keyPressed(event: KeyEvent): Boolean {
        if (nameBox?.isFocused == true && (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)) {
            save()
            return true
        }
        return super.keyPressed(event)
    }

    override fun extractRenderState(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        val canvas = IdeFillCanvas { r, color -> graphics.fill(r.left, r.top, r.right, r.bottom, color) }
        drawPanel(mouseX, mouseY, canvas) { text, x, y, color -> graphics.text(font, text, x, y, color, false) }
        nameBox?.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }
}
