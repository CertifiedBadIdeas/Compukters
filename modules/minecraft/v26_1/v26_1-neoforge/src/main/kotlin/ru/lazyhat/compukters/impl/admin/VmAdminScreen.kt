/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.admin

import net.minecraft.client.gui.GuiGraphicsExtractor
import net.neoforged.neoforge.client.network.ClientPacketDistributor
import ru.lazyhat.compukters.impl.ide.IdeFillCanvas

internal class VmAdminScreen(
    initial: AdminSnapshot,
) : VmAdminBaseScreen(initial) {
    override fun send(request: AdminRequest) = ClientPacketDistributor.sendToServer(request)

    override fun extractRenderState(
        graphics: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        val canvas = IdeFillCanvas { r, color -> graphics.fill(r.left, r.top, r.right, r.bottom, color) }
        drawPanel(mouseX, mouseY, canvas) { text, x, y, color -> graphics.text(font, text, x, y, color, false) }
    }
}
