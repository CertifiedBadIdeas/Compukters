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

import net.minecraft.client.gui.GuiGraphics
import net.minecraft.world.InteractionHand
import net.neoforged.neoforge.network.PacketDistributor
import org.lwjgl.glfw.GLFW
import ru.lazyhat.compukters.impl.ide.IdeFillCanvas
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralConfiguratorSnapshot

internal class PeripheralConfiguratorScreen(
    hand: InteractionHand,
    snapshot: PeripheralConfiguratorSnapshot,
) : ConfiguratorBaseScreen(hand, snapshot) {
    override fun sendName(payload: SavePayload) = PacketDistributor.sendToServer(payload)

    override fun removeMember(payload: RemoveMemberPayload) = PacketDistributor.sendToServer(payload)

    override fun keyPressed(
        keyCode: Int,
        scanCode: Int,
        modifiers: Int,
    ): Boolean {
        if (nameBox.isFocused && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            save()
            return true
        }
        return super.keyPressed(keyCode, scanCode, modifiers)
    }

    override fun render(
        graphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        val canvas = IdeFillCanvas { r, color -> graphics.fill(r.left, r.top, r.right, r.bottom, color) }
        drawPanel(mouseX, mouseY, canvas) { text, x, y, color -> graphics.drawString(font, text, x, y, color, false) }
        nameBox.render(graphics, mouseX, mouseY, partialTick)
    }
}
