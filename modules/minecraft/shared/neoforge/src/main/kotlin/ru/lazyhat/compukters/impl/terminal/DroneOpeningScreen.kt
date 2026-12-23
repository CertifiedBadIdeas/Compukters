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

package ru.lazyhat.compukters.impl.terminal

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.MenuAccess
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent

/** The vanilla open-menu packet precedes the full terminal snapshot, which can include scrollback. */
internal class DroneOpeningScreen(
    private val cargo: DroneMenu,
    title: Component,
) : Screen(title),
    MenuAccess<DroneMenu> {
    override fun getMenu() = cargo

    override fun isPauseScreen() = false

    override fun onClose() {
        Minecraft.getInstance().player?.closeContainer()
    }

    companion object {
        fun register(event: RegisterMenuScreensEvent) {
            event.register(DroneMenu.type.get()) { menu, _, title -> DroneOpeningScreen(menu, title) }
        }
    }
}

internal class CargoPanel(
    val menu: DroneMenu,
    screen: TerminalRenderGeometry,
) {
    val left = screen.panel.right + 10
    val top = screen.panel.top
    val bottom = screen.panel.bottom

    fun hit(
        x: Int,
        y: Int,
    ) = menu.slots.firstOrNull {
        x - left - it.x in -1..16 && y - top - it.y in -1..16
    }

    companion object {
        const val WIDTH = 200
        const val SPACE = WIDTH + 10
    }
}

/** Screen.removed is already inside setScreen. LocalPlayer.closeContainer would re-enter it. */
internal fun DroneMenu.releaseIfCurrent() {
    val player = Minecraft.getInstance().player ?: return
    if (player.containerMenu !== this) return
    player.connection.send(ServerboundContainerClosePacket(containerId))
    player.containerMenu = player.inventoryMenu
}
