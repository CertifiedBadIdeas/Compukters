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
import net.minecraft.world.inventory.Slot
import ru.lazyhat.compukters.impl.compat.Identifier

class AssemblyScreen(
    menu: AssemblyMenu,
    inventory: Inventory,
    title: Component,
) : AssemblyContainer(menu, inventory, title) {
    private companion object {
        val texture = Identifier.fromNamespaceAndPath(MOD, "textures/gui/industrial.png")
        val nettop = Identifier.fromNamespaceAndPath(MOD, "textures/gui/nettop.png")
        val fan = Identifier.fromNamespaceAndPath(MOD, "textures/gui/rotor.png")
        val power = Area(13, 182, 59, 17)
        val secondary = Area(75, 182, 54, 17)
        val components = Identifier.fromNamespaceAndPath(MOD, "textures/gui/components.png")
        val details = Identifier.fromNamespaceAndPath(MOD, "textures/gui/desktop.png")
        const val ACCENT = 0xffd277
        const val CAPTION = 0xd9e5ed
    }

    private fun GuiGraphics.rect(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        color: Int,
    ) = fill(x, y, x + w, y + h, color)

    private fun GuiGraphics.label(
        s: String,
        x: Int,
        y: Int,
        color: Int = CAPTION,
    ) {
        drawString(font, s, x - font.width(s) / 2, y, color or 0xff000000.toInt(), false)
    }

    private fun GuiGraphics.sprite(
        x: Int,
        y: Int,
        u: Int,
        v: Int,
        w: Int,
        h: Int,
    ) {
        image(texture, x, y, u.toFloat(), v.toFloat(), w, h, 512, 256)
    }

    private fun GuiGraphics.detail(
        area: Area,
        u: Int,
        v: Int,
    ) = image(details, area.x, area.y, u.toFloat(), v.toFloat(), area.w, area.h, 256, 256)

    private fun GuiGraphics.component(
        area: Area,
        u: Int,
        v: Int,
    ) = image(components, area.x, area.y, u.toFloat(), v.toFloat(), area.w, area.h, 256, 256)

    private val tick get() = minecraft?.level?.gameTime ?: 0L

    private fun GuiGraphics.portLights(
        x: Int,
        y: Int,
        port: Int,
    ) {
        val signals = menu.indicators
        val dark = 0xff223342.toInt()
        rect(x + 4, y + 4, 5, 2, if (signals.linkLit(port)) 0xff53ffcd.toInt() else dark)
        rect(x + 23, y + 4, 5, 2, if (signals.trafficLit(port, tick)) 0xffffc444.toInt() else dark)
    }

    private fun GuiGraphics.panel() {
        val bays = menu.layout.bays
        val used = bays.keys.count { menu.owner(it) != null }
        label(Component.translatable("assembly.$MOD.bays", used, bays.size).string, 228, 10, ACCENT)
        val lan = menu.layout.onboardLan
        label("LAN", lan.x + 16, if (menu.layout.denseBoard) lan.y - 12 else 25)
        sprite(lan.x, lan.y, 338, 98, lan.w, lan.h)
        portLights(lan.x, lan.y, PanelSignals.ONBOARD)
        rect(bays.values.first().x - 6, 24, 1, 69, 0xff192332.toInt())
        for ((socket, cell) in bays) {
            if (menu.owner(socket)?.let { it != socket } == true) continue
            val plate = menu.plate(socket)
            val area = menu.bounds(socket)
            // Stretch the metal plate around the original full-size sockets.
            rect(area.x, area.y, area.w, area.h, 0xff101924.toInt())
            rect(area.x + 1, area.y + 1, area.w - 2, area.h - 2, 0xff8194a2.toInt())
            rect(area.x + 2, area.y + 2, area.w - 3, area.h - 3, 0xff536477.toInt())
            for (port in menu.layout.footprint(socket, plate)) {
                val bay = bays.getValue(port)
                val centerX = bay.x + bay.w / 2
                val centerY = bay.y + bay.h / 2
                when (plate) {
                    Faceplate.BLANK -> {
                        detail(Area(centerX - 18, centerY - 8, 36, 16), 16, 131)
                    }

                    Faceplate.RADIO -> {
                        detail(Area(centerX - 12, centerY - 12, 24, 24), 22, 163)
                    }

                    Faceplate.LAN, Faceplate.DUAL, Faceplate.QUAD -> {
                        sprite(centerX - 16, centerY - 15, 338, 98, 32, 31)
                        portLights(centerX - 16, centerY - 15, menu.model.portBit(port))
                    }
                }
            }
            if (plate.columns > 1) {
                val mid = area.x + area.w / 2
                rect(mid - 1, area.y + 3, 3, area.h - 6, 0xff192332.toInt())
                rect(mid - 4, area.y + area.h / 2 - 2, 9, 4, 0xffe68b3a.toInt())
            }
            if (cell.h == 51) {
                val name =
                    when (plate) {
                        Faceplate.BLANK -> ('A' + bays.keys.indexOf(socket)).toString()
                        Faceplate.LAN -> "LAN"
                        Faceplate.DUAL -> "LAN ×2"
                        Faceplate.RADIO -> "Radio"
                        Faceplate.QUAD -> "LAN ×4"
                    }
                label(name, area.x + area.w / 2, area.y - 12)
            }
        }
    }

    private fun GuiGraphics.caseView(partial: Float) {
        label(menu.model.name, 71, 10, ACCENT)
        val layout = menu.layout
        val modem = layout.peripheralModem
        rect(modem.x - 4, modem.y, modem.w + 8, modem.h, 0xff344455.toInt())
        for (i in 1 until modem.w step 3) {
            rect(modem.x + i, modem.y, 1, modem.h, 0xffb2c5cf.toInt())
        }
        rect(modem.x, modem.y + 2, modem.w, modem.h - 4, 0xff101924.toInt())
        rect(modem.x + 2, modem.y + 4, 2, 2, 0xff9582ce.toInt())
        rect(modem.x + 6, modem.y + 8, 9, 1, 0xff778fa4.toInt())
        if (menu.model == Chassis.NETTOP) {
            val board = layout.board
            image(nettop, board.x, board.y, 0f, 0f, board.w, board.h, board.w, board.h)
        }
        if (layout.denseBoard) detail(layout.board, 136, 74)
        layout.processors.forEachIndexed { index, cpu ->
            if (cpu.fixedCooler) return@forEachIndexed // The Nettop board includes its processor and memory.
            val area = cpu.area
            when {
                menu.part(Socket(Kind.COOLER, index)) == Part.COOLER_AIR -> {
                    component(cpu.mount, 0, 51)
                    if (menu.powered) {
                        val frame = ((tick % 8 + partial) * 2).toInt() % 8
                        image(
                            fan,
                            cpu.mount.x,
                            cpu.mount.y,
                            (frame % 4 * 75).toFloat(),
                            (frame / 4 * 75).toFloat(),
                            75,
                            75,
                            300,
                            150,
                        )
                    }
                }

                menu.hasCooler(index) -> {
                    sprite(area.x, area.y, 80, 205, area.w, area.h)
                }

                menu.hasCpu(index) -> {
                    component(area, (menu.part(Socket(Kind.CPU, index))?.tier ?: 0) * 51, 0)
                }

                else -> {
                    sprite(area.x, area.y, 18, 54, area.w, area.h)
                    label("CPU", area.x + area.w / 2, area.y + 22, ACCENT)
                }
            }
        }
        layout.memory.forEachIndexed { index, area ->
            val ram = menu.part(Socket(Kind.RAM, index))
            if (layout.denseBoard) {
                component(area, 75 + ((ram?.tier ?: -1) + 1) * 18, 51)
            } else if (ram == null) {
                sprite(area.x, area.y, 82, 54, area.w, area.h)
            } else {
                component(area, ram.tier * 43, 126)
            }
            if (ram == null) label("RAM", area.x + area.w / 2, area.y + area.h / 2 - 4, ACCENT)
        }
        layout.drives.forEachIndexed { index, area ->
            val drive = menu.part(Socket(Kind.STORAGE, index))
            if (drive == null) {
                sprite(area.x, area.y, 18, 116, area.w, area.h)
                label(Component.translatable("assembly.$MOD.storage").string, area.x + area.w / 2, area.y + area.h / 2 - 4, ACCENT)
            } else {
                component(area.copy(y = area.y + (area.h - 18) / 2, h = 18), 0, 178 + drive.tier * 18)
            }
        }
        val cooler = Part.of(menu.carried)?.size
        val processor = layout.processors.first()
        val hint =
            when {
                menu.confirming -> {
                    val key = if (menu.notice == BootNotice.NEW_DISK) "confirm_new" else "confirm_replace"
                    Component.translatable("assembly.$MOD.$key", driveNumber)
                }

                menu.powered && menu.cpuPercent < 100 -> {
                    Component.translatable("assembly.$MOD.throttle", menu.celsius, menu.cpuPercent)
                }

                menu.powered && !menu.hasCooler() -> {
                    Component.translatable("assembly.$MOD.heating", menu.celsius)
                }

                menu.testing -> {
                    Component.translatable("assembly.$MOD.testing")
                }

                menu.powered -> {
                    Component.translatable("assembly.$MOD.${menu.notice.key}")
                }

                cooler != null && !cooler.fits(processor.clearance) -> {
                    coolerClearanceHint(cooler, processor.clearance)
                }

                menu.missing != null -> {
                    missingParts()
                }

                menu.notice == BootNotice.NEW_DISK -> {
                    Component.translatable("assembly.$MOD.new_disk", driveNumber)
                }

                menu.notice != BootNotice.READY -> {
                    Component.translatable("assembly.$MOD.${menu.notice.key}")
                }

                menu.overheated && !menu.hasCooler() -> {
                    Component.translatable("assembly.$MOD.trip", menu.celsius)
                }

                !menu.hasCooler() -> {
                    Component.translatable("assembly.$MOD.no_cooler")
                }

                else -> {
                    Component.translatable("assembly.$MOD.ready")
                }
            }
        val rating = if (menu.powered) menu.effectiveFuel else menu.nominalFuel
        if (rating > 0) {
            label(Component.translatable("assembly.$MOD.spec", rating, menu.ramKiB).string, 71, 148, ACCENT)
        }
        val warning =
            menu.confirming || (!menu.powered && menu.notice != BootNotice.READY) ||
                (menu.powered && menu.cpuPercent < 100) ||
                (!menu.hasCooler() && menu.missing == null && (cooler == null || menu.powered))
        val lines = font.split(hint, 116)
        for ((i, line) in lines.withIndex()) {
            drawString(
                font,
                line,
                71 - font.width(line) / 2,
                168 - lines.size * 5 + i * 10,
                (if (warning) 0xff9273 else CAPTION) or 0xff000000.toInt(),
                false,
            )
        }
    }

    private fun GuiGraphics.control(
        area: Area,
        key: String,
        enabled: Boolean,
        x: Int,
        y: Int,
    ) {
        val hover = enabled && area.contains(x - leftPos, y - topPos)
        rect(area.x, area.y, area.w, area.h, 0xff101924.toInt())
        rect(
            area.x + 1,
            area.y + 1,
            area.w - 2,
            area.h - 2,
            when {
                hover -> 0xff59768b.toInt()
                enabled -> 0xff405b70.toInt()
                else -> 0xff263544.toInt()
            },
        )
        val color =
            when {
                !enabled -> 0x8798a6
                menu.powered && area == power -> 0x65ffcf
                else -> CAPTION
            }
        label(Component.translatable("assembly.$MOD.$key").string, area.x + area.w / 2, area.y + 5, color)
    }

    private val driveNumber get() = (menu.rootSlot ?: 0) + 1

    private fun missingParts(): Component {
        val missing =
            buildList {
                if (!menu.hasCpu()) add("CPU")
                if (menu.ramKiB == 0) add("RAM")
                if (menu.rootSlot == null) add(Component.translatable("assembly.$MOD.disk").string)
            }
        return if (missing.size > 1) {
            Component.translatable("assembly.$MOD.missing", missing.joinToString(", "))
        } else {
            Component.translatable("assembly.$MOD.${menu.missing}")
        }
    }

    private val primaryAction get() =
        when {
            menu.confirming -> AssemblyMenu.CANCEL_INSTALL
            menu.canToggle -> AssemblyMenu.POWER
            else -> null
        }
    private val secondaryAction get() =
        when {
            menu.powered && !menu.testing -> AssemblyMenu.TEST
            !menu.canInstall -> null
            menu.confirming -> AssemblyMenu.INSTALL
            else -> AssemblyMenu.PREPARE_INSTALL
        }

    override fun clickControl(
        x: Double,
        y: Double,
        button: Int,
    ): Boolean {
        if (button == 0 && menu.carried.isEmpty) {
            val sx = x.toInt() - leftPos
            val sy = y.toInt() - topPos
            val id =
                when {
                    power.contains(sx, sy) -> primaryAction
                    secondary.contains(sx, sy) -> secondaryAction
                    else -> null
                }
            if (id != null) {
                minecraft?.gameMode?.handleInventoryButtonClick(menu.containerId, id)
                return true
            }
        }
        return false
    }

    override fun drawBoard(
        g: GuiGraphics,
        partial: Float,
        x: Int,
        y: Int,
    ) {
        g.beginBoard(leftPos, topPos)
        g.sprite(0, 0, 0, 0, imageWidth, imageHeight)
        g.caseView(partial)
        val primary =
            when {
                menu.confirming -> "cancel"
                menu.powered -> "turn_off"
                else -> "turn_on"
            }
        val action =
            when {
                menu.powered -> "test_led"
                menu.confirming -> "confirm"
                else -> "install"
            }
        g.control(power, primary, primaryAction != null, x, y)
        g.control(secondary, action, secondaryAction != null, x, y)
        g.panel()
        g.label(playerInventoryTitle.string, 229, 109)
        g.endBoard()
    }

    override fun isHovering(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mouseX: Double,
        mouseY: Double,
    ): Boolean {
        val socket =
            menu.layout.areas.entries
                .firstOrNull { it.value.x == x && it.value.y == y && w == 16 && h == 16 }
                ?.key
        if (socket == null) return super.isHovering(x, y, w, h, mouseX, mouseY)
        val area =
            if (socket.kind == Kind.CPU) {
                val cooler = Socket(Kind.COOLER, socket.index)
                when {
                    menu.accepts(cooler, menu.carried) -> menu.bounds(cooler, menu.carried)
                    menu.hasCooler(socket.index) -> menu.bounds(cooler)
                    else -> menu.bounds(socket)
                }
            } else {
                menu.bounds(socket)
            }
        return area.contains((mouseX - leftPos).toInt(), (mouseY - topPos).toInt())
    }

    override fun drawPart(
        g: GuiGraphics,
        slot: Slot,
    ): Boolean {
        val socket = menu.sockets.getOrNull(slot.index) ?: return false
        if (!menu.carried.isEmpty && slot.mayPlace(menu.carried)) {
            val area = menu.bounds(socket, menu.carried)
            g.rect(area.x, area.y, area.w, area.h, 0x554aff8c)
        }
        return true
    }

    override fun highlight(
        g: GuiGraphics,
        slot: Slot,
    ): Boolean {
        val area =
            menu.sockets.getOrNull(slot.index)?.let {
                if (slot.mayPlace(menu.carried)) menu.bounds(it, menu.carried) else menu.bounds(it)
            } ?: return false
        g.rect(area.x, area.y, area.w, area.h, 0x55ffffff)
        return true
    }

    override fun hints(
        g: GuiGraphics,
        x: Int,
        y: Int,
    ) {
        if (!menu.carried.isEmpty) return
        val sx = x - leftPos
        val sy = y - topPos
        val layout = menu.layout
        val hint =
            when {
                power.contains(sx, sy) -> {
                    when {
                        menu.confirming -> "cancel"
                        menu.powered -> "locked"
                        menu.missing != null -> menu.missing!!
                        !menu.canToggle -> menu.notice.key
                        !menu.hasCooler() -> "no_cooler"
                        else -> "ready"
                    }
                }

                secondary.contains(sx, sy) -> {
                    when {
                        menu.powered -> "test_hint"
                        menu.missing != null -> menu.missing!!
                        !menu.canInstall -> menu.notice.key
                        !menu.hasCooler() && menu.notice == BootNotice.NEW_DISK -> "hot_install"
                        menu.notice == BootNotice.NEW_DISK -> "new_hint"
                        else -> "install_hint"
                    }
                }

                layout.onboardLan.contains(sx, sy) -> {
                    "fixed_io"
                }

                layout.peripheralModem.contains(sx, sy) -> {
                    "internal_modem"
                }

                layout.processors.any { it.fixedCooler && it.area.contains(sx, sy) } -> {
                    "redstone_cpu"
                }

                layout.fixedMemory?.contains(sx, sy) == true -> {
                    "memory"
                }

                hoveredSlot?.hasItem() == true -> {
                    return
                }

                else -> {
                    when (hoveredSlot?.index?.let(menu.sockets::getOrNull)?.kind) {
                        Kind.BAY -> {
                            when (layout.bays.size) {
                                1 -> "single"
                                2 -> "panel"
                                else -> "grid"
                            }
                        }

                        Kind.CPU -> {
                            "install_cpu"
                        }

                        Kind.RAM -> {
                            "ram"
                        }

                        Kind.STORAGE -> {
                            "drive"
                        }

                        else -> {
                            return
                        }
                    }
                }
            }
        val message =
            if (hint == "install_hint" || hint == "new_hint" || hint == "new_disk" || hint == "hot_install") {
                Component.translatable("assembly.$MOD.$hint", driveNumber)
            } else {
                Component.translatable("assembly.$MOD.$hint")
            }
        if (power.contains(sx, sy) && menu.nominalFuel > 0) {
            val cpu = CpuPower.forFuel(menu.nominalFuel)
            val info = Component.translatable("assembly.$MOD.energy", menu.storedEnergy, PowerBuffer.CASE_CAPACITY, cpu.idle, cpu.peak)
            message.append("\n").append(info)
        }
        g.hint(message, x, y)
    }
}
