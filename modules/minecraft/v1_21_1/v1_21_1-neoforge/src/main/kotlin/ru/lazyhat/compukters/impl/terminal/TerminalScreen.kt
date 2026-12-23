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

@file:Suppress("ktlint:standard:filename")

package ru.lazyhat.compukters.impl.terminal

import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.neoforged.neoforge.network.PacketDistributor
import org.lwjgl.glfw.GLFW
import ru.lazyhat.compukters.impl.font.JetBrainsMonoRendering
import ru.lazyhat.compukters.impl.ide.ChildScreenParent
import ru.lazyhat.compukters.impl.ide.IdeClientBootstrap
import ru.lazyhat.compukters.impl.ui.CompuktersUiViewport
import ru.lazyhat.compukters.impl.ui.withTransform
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction

internal class TerminalScreen(
    initial: TerminalFullPayload,
    private val transport: TerminalScreenTransport = ProductionTerminalScreenTransport,
    private val cargo: DroneMenu? = null,
) : Screen(Component.literal((if (cargo == null) "Compukter-" else "Drone-") + requireNotNull(initial.openingDeviceId).toUInt())),
    ChildScreenParent {
    private val deviceNumber = requireNotNull(initial.openingDeviceId).toUInt().toString()
    val position = initial.position
    internal var machineId: Long = initial.machineId
        private set

    private val replica = TerminalReplica(initial.state)
    private val resourceReplica = TerminalResourceReplica(initial.machineId)
    internal val resourceGauges: TerminalResourceGauges
        get() = resourceReplica.gauges
    private val pressedKeys = mutableSetOf<Int>()
    private lateinit var ideButton: Button
    private val childLifecycle =
        TerminalChildLifecycle(
            transport::connectionIdentity,
            transport::connected,
            { transport.send(TerminalClosePayload(position, machineId)) },
            ::requestResync,
            { cargo?.releaseIfCurrent() },
        )

    private fun geometry(viewport: CompuktersUiViewport) =
        TerminalRenderGeometry(viewport.width - (if (cargo == null) 0 else CargoPanel.SPACE), viewport.height)

    override fun onClose() {
        val player =
            net.minecraft.client.Minecraft
                .getInstance()
                .player
        if (cargo != null && player != null && player.containerMenu === cargo) player.closeContainer() else super.onClose()
    }

    override fun init() {
        super.init()
        val viewport = viewport()
        if (!viewport.supported) return
        val geometry = geometry(viewport)
        val ideBounds = geometry.ideButton
        ideButton =
            addRenderableWidget(
                Button
                    .builder(Component.literal("IDE  Ctrl+I")) { openIde() }
                    .bounds(ideBounds.left, ideBounds.top, ideBounds.width, ideBounds.height)
                    .build(),
            )
    }

    override fun setInitialFocus() = Unit

    override fun mouseClicked(
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean {
        val viewport = viewport()
        if (!viewport.supported) return true
        val header = geometry(viewport)
        val pointerX = viewport.toVirtualX(mouseX).toInt()
        val pointerY = viewport.toVirtualY(mouseY).toInt()
        if (button == 0 && pointerX in header.titleX until header.titleX + font.width(title) &&
            pointerY in header.titleY until header.titleY + font.lineHeight
        ) {
            net.minecraft.client.Minecraft
                .getInstance()
                .keyboardHandler.clipboard = deviceNumber
            return true
        }
        if (cargo != null) {
            val client =
                net.minecraft.client.Minecraft
                    .getInstance()
            val player = client.player ?: return true
            val panel = CargoPanel(cargo, header)
            val slot = panel.hit(pointerX, pointerY)
            if (slot != null && player.containerMenu === cargo && button in 0..1) {
                val kind = if (Screen.hasShiftDown()) net.minecraft.world.inventory.ClickType.QUICK_MOVE else net.minecraft.world.inventory.ClickType.PICKUP
                client.gameMode?.handleInventoryMouseClick(cargo.containerId, slot.index, button, kind, player)
                return true
            }
            if (pointerX >= panel.left || !cargo.carried.isEmpty) return true
        }
        val grid = geometry(viewport).gridGeometry
        if (replica.viewport.press(grid, viewport.toVirtualX(mouseX), viewport.toVirtualY(mouseY), button)) {
            clearFocus()
            return true
        }
        val handled = super.mouseClicked(viewport.toVirtualX(mouseX), viewport.toVirtualY(mouseY), button)
        if (handled) clearFocus()
        return handled
    }

    override fun mouseDragged(
        mouseX: Double,
        mouseY: Double,
        button: Int,
        dragX: Double,
        dragY: Double,
    ): Boolean {
        val viewport = viewport()
        if (!viewport.supported) return true
        return replica.viewport.drag(
            geometry(viewport).gridGeometry,
            viewport.toVirtualX(mouseX),
            viewport.toVirtualY(mouseY),
        ) ||
            super.mouseDragged(
                viewport.toVirtualX(mouseX),
                viewport.toVirtualY(mouseY),
                button,
                viewport.toVirtualDelta(dragX),
                viewport.toVirtualDelta(dragY),
            )
    }

    override fun mouseReleased(
        mouseX: Double,
        mouseY: Double,
        button: Int,
    ): Boolean = replica.viewport.release() || super.mouseReleased(viewport().toVirtualX(mouseX), viewport().toVirtualY(mouseY), button)

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        scrollX: Double,
        scrollY: Double,
    ): Boolean {
        val viewport = viewport()
        if (!viewport.supported) return true
        val grid = geometry(viewport).gridGeometry
        if (!TerminalViewport.inside(grid.bounds, viewport.toVirtualX(mouseX), viewport.toVirtualY(mouseY))) return false
        replica.viewport.wheel(scrollY)
        return true
    }

    fun update(payload: TerminalFullPayload): Boolean {
        if (payload.position != position || payload.machineId <= 0 || !replica.replace(payload.state)) return false
        if (machineId != payload.machineId) replica.viewport.reset()
        resourceReplica.replaceMachine(payload.machineId)
        machineId = payload.machineId
        return true
    }

    fun update(payload: TerminalDeltaPayload): Boolean =
        payload.position == position && payload.machineId == machineId && replica.apply(payload.delta)

    fun update(payload: TerminalResourcePayload): Boolean =
        payload.position == position && resourceReplica.update(payload.machineId, payload.gauges)

    fun requestResync() {
        transport.send(TerminalResyncPayload(position, machineId, replica.state.revision))
    }

    override fun suspendForChild(): Screen {
        childLifecycle.suspend()
        pressedKeys.clear()
        replica.viewport.release()
        return this
    }

    override fun resumeFromChild(): Boolean = childLifecycle.resume()

    override fun abandonChild() {
        childLifecycle.abandon()
        pressedKeys.clear()
        replica.viewport.release()
    }

    override fun removed() {
        if (!childLifecycle.suspended) {
            cargo?.releaseIfCurrent()
            transport.send(TerminalClosePayload(position, machineId))
        }
        pressedKeys.clear()
        replica.viewport.release()
        super.removed()
    }

    override fun keyPressed(
        keyCode: Int,
        scanCode: Int,
        modifiers: Int,
    ): Boolean {
        if (childLifecycle.suspended) return true
        if (!viewport().supported) return if (keyCode == GLFW.GLFW_KEY_ESCAPE) super.keyPressed(keyCode, scanCode, modifiers) else true
        if (replica.viewport.key(keyCode, modifiers) { minecraft?.keyboardHandler?.clipboard = it }) return true
        if (Screen.isPaste(keyCode)) {
            val pasted = TerminalInput.boundedText(minecraft?.keyboardHandler?.clipboard.orEmpty())
            if (pasted.isNotEmpty()) sendText(pasted)
            return true
        }
        val key = TerminalInput.key(keyCode, modifiers) ?: return super.keyPressed(keyCode, scanCode, modifiers)
        replica.viewport.input()
        val action = if (pressedKeys.add(keyCode)) TerminalKeyAction.PRESS else TerminalKeyAction.REPEAT
        transport.send(TerminalKeyPayload(position, machineId, key, action, TerminalInput.modifiers(modifiers)))
        return if (key == TerminalKey.ESCAPE) super.keyPressed(keyCode, scanCode, modifiers) else true
    }

    override fun keyReleased(
        keyCode: Int,
        scanCode: Int,
        modifiers: Int,
    ): Boolean {
        if (childLifecycle.suspended) return true
        if (!viewport().supported) return true
        val mapped = TerminalInput.isMappedKeyCode(keyCode)
        pressedKeys.remove(keyCode)
        return mapped || super.keyReleased(keyCode, scanCode, modifiers)
    }

    override fun charTyped(
        codePoint: Char,
        modifiers: Int,
    ): Boolean {
        if (childLifecycle.suspended) return true
        if (!viewport().supported) return true
        if (codePoint.code >= GLFW.GLFW_KEY_SPACE) {
            sendText(codePoint.toString())
        }
        return true
    }

    override fun render(
        graphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        graphics.fill(0, 0, width, height, TerminalScreenStyle.DIM_COLOR)
        val viewport = viewport()
        viewport.withTransform(graphics.pose()) {
            if (!viewport.supported) {
                graphics.drawString(font, TerminalScreenStyle.UNSUPPORTED_MESSAGE, 4, 4, TerminalScreenStyle.TITLE_COLOR, false)
                return@withTransform
            }
            val geometry = geometry(viewport)
            graphics.fill(
                geometry.panel.left - 1,
                geometry.panel.top - 1,
                geometry.panel.right + 1,
                geometry.panel.bottom + 1,
                TerminalScreenStyle.PANEL_BORDER_COLOR,
            )
            graphics.fill(
                geometry.panel.left,
                geometry.panel.top,
                geometry.panel.right,
                geometry.panel.bottom,
                TerminalScreenStyle.PANEL_COLOR,
            )
            graphics.drawString(font, title, geometry.titleX, geometry.titleY, TerminalScreenStyle.TITLE_COLOR, false)
            TerminalGridRenderer.draw(
                graphics,
                font,
                replica.viewport.state(),
                geometry.gridGeometry,
                viewport,
                TerminalScreenStyle.animationMillis(),
            )
            replica.viewport.selectionBounds(geometry.gridGeometry).forEach { bounds ->
                graphics.fill(bounds.left, bounds.top, bounds.right, bounds.bottom, TerminalSurfaceStyle.SELECTION_COLOR)
            }
            val resources =
                Component
                    .literal(
                        if (replica.viewport.live) {
                            TerminalResourceText.format(
                                resourceReplica.gauges,
                            )
                        } else {
                            "History: ${replica.viewport.rowsBehind} rows up · Shift+End"
                        },
                    ).withStyle { it.withFont(TerminalFontProfile.fontDescription) }
            JetBrainsMonoRendering.drawString(
                graphics,
                font,
                resources,
                geometry.footer.left,
                geometry.footer.top + TerminalFontProfile.glyphDrawOffsetY,
                TerminalScreenStyle.RESOURCE_COLOR,
            )
            if (cargo != null) {
                drawCargo(
                    graphics,
                    CargoPanel(cargo, geometry),
                    viewport.toVirtualX(mouseX.toDouble()).toInt(),
                    viewport.toVirtualY(mouseY.toDouble()).toInt(),
                )
            }
            super.render(
                graphics,
                viewport.toVirtualX(mouseX.toDouble()).toInt(),
                viewport.toVirtualY(mouseY.toDouble()).toInt(),
                partialTick,
            )
        }
    }

    override fun renderBackground(
        graphics: GuiGraphics,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) = Unit

    override fun isPauseScreen(): Boolean = false

    private fun drawCargo(
        graphics: GuiGraphics,
        panel: CargoPanel,
        x: Int,
        y: Int,
    ) {
        val left = panel.left
        val top = panel.top
        val right = left + CargoPanel.WIDTH
        graphics.fill(left - 1, top - 1, right + 1, panel.bottom + 1, TerminalScreenStyle.PANEL_BORDER_COLOR)
        graphics.fill(left, top, right, panel.bottom, TerminalScreenStyle.PANEL_COLOR)
        graphics.drawString(
            font,
            Component.translatable("container.compukters.drone"),
            left + 10,
            top + 10,
            TerminalScreenStyle.TITLE_COLOR,
            false,
        )
        val modules = Component.translatable("container.compukters.modules")
        graphics.drawString(font, modules, left + 120, top + 10, TerminalScreenStyle.TITLE_COLOR, false)
        graphics.fill(left + 10, top + 139, right - 10, top + 140, TerminalScreenStyle.PANEL_BORDER_COLOR)
        graphics.drawString(
            font,
            Component.translatable("container.inventory"),
            left + 10,
            top + 151,
            TerminalScreenStyle.TITLE_COLOR,
            false,
        )
        val hover = panel.hit(x, y)
        for (slot in panel.menu.slots) {
            val sx = left + slot.x
            val sy = top + slot.y
            val color = if (slot === hover) 0xff54748a.toInt() else 0xff303840.toInt()
            graphics.fill(sx - 1, sy - 1, sx + 17, sy + 17, color)
            if (slot.hasItem()) {
                graphics.renderItem(slot.item, sx, sy)
                graphics.renderItemDecorations(font, slot.item, sx, sy)
            }
        }
        val cursor = panel.menu.carried
        if (!cursor.isEmpty) {
            graphics.renderItem(cursor, x - 8, y - 8)
            graphics.renderItemDecorations(font, cursor, x - 8, y - 8)
        } else if (hover != null && hover.hasItem()) {
            graphics.renderTooltip(font, hover.item, x, y)
        }
    }

    private fun openIde() {
        IdeClientBootstrap.open(requireNotNull(minecraft) { "terminal screen is not attached to a Minecraft client" })
    }

    private fun sendText(text: String) {
        replica.viewport.input()
        transport.send(TerminalTextPayload(position, machineId, text))
    }

    private fun viewport(): CompuktersUiViewport {
        val window = requireNotNull(minecraft).window
        return CompuktersUiViewport.admit(window.width, window.height, window.guiScale.toInt())
    }
}

internal interface TerminalScreenTransport {
    fun send(payload: CustomPacketPayload)

    fun connectionIdentity(): Any?

    fun connected(): Boolean
}

private object ProductionTerminalScreenTransport : TerminalScreenTransport {
    override fun send(payload: CustomPacketPayload) {
        PacketDistributor.sendToServer(payload)
    }

    override fun connectionIdentity(): Any? =
        net.minecraft.client.Minecraft
            .getInstance()
            .connection

    override fun connected(): Boolean =
        net.minecraft.client.Minecraft
            .getInstance()
            .connection != null && net.minecraft.client.Minecraft
            .getInstance()
            .level != null
}
