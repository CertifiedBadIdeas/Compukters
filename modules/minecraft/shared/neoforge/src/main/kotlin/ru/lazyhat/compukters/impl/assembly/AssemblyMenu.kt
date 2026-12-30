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

import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.DataSlot
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import ru.lazyhat.compukters.core.device.computer.ComputerHardware

class AssemblyMenu(
    id: Int,
    inventory: Inventory,
    val model: Chassis,
    private val host: AssemblyStorage? = null,
) : AbstractContainerMenu(model.menu, id) {
    val layout = model.layout
    val sockets = model.sockets
    private val chassis = host?.chassis ?: SimpleContainer(sockets.size)

    companion object {
        const val POWER = 0
        const val TEST = 1
        const val INSTALL = 2
        const val PREPARE_INSTALL = 3
        const val CANCEL_INSTALL = 4
    }

    // A confirmation belongs to one open menu and one unchanged assembly, including its drives.
    private var preparedRevision: Long? = null
    private val startup =
        object : DataSlot() {
            private var value = 0

            override fun get(): Int {
                val entity = host ?: return value
                val prepared = preparedRevision == entity.assemblyRevision
                return entity.bootNotice.ordinal * 2 + if (prepared) 1 else 0
            }

            override fun set(newValue: Int) {
                value = newValue
            }
        }
    internal val notice get() = BootNotice.entries[startup.get() / 2]
    internal val confirming get() = startup.get() and 1 != 0
    internal val canInstall get() =
        !powered && missing == null && notice != BootNotice.INVALID_DISK && notice != BootNotice.COOLING &&
            notice != BootNotice.NO_POWER
    internal val canToggle get() = powered || (canInstall && notice != BootNotice.NEW_DISK)

    private val status =
        object : DataSlot() {
            private var value = 0

            override fun get(): Int {
                val entity = host ?: return value
                return (if (entity.powered) 1 else 0) or (if (entity.testing) 2 else 0) or
                    (entity.indicators.bits shl 2)
            }

            override fun set(newValue: Int) {
                value = newValue
            }
        }

    private val energy =
        object : DataSlot() {
            private var value = 0

            override fun get() = host?.energy?.stored ?: value

            override fun set(newValue: Int) {
                value = newValue
            }
        }
    internal val storedEnergy get() = energy.get()

    // A throttled CPU can have two different speeds at the same temperature. Send the actual clock in 10% units.
    private val heat =
        object : DataSlot() {
            private var value = CpuHeat.AMBIENT

            override fun get(): Int {
                val entity = host ?: return value
                return entity.celsius or (if (entity.overheated) 256 else 0) or ((entity.cpuPercent / 10) shl 9)
            }

            override fun set(newValue: Int) {
                value = newValue
            }
        }
    val celsius get() = heat.get() and 255
    val overheated get() = heat.get() and 256 != 0
    val cpuPercent get() = (heat.get() ushr 9) * 10
    val nominalFuel get() = part(Socket.CPU)?.fuelPerTick ?: if (layout.processors.first().fixedCpu) ComputerHardware.NETTOP_FUEL else 0
    val effectiveFuel get() = nominalFuel * cpuPercent / 100

    val powered get() = status.get() and 1 != 0
    val testing get() = status.get() and 2 != 0
    val indicators get() = PanelSignals.fromBits(status.get() shr 2)
    val missing get() = model.missing(chassis)
    val rootSlot get() = layout.drives.indices.firstOrNull { !stack(Socket(Kind.STORAGE, it)).isEmpty }
    val storageMiB get() = layout.drives.indices.sumOf { part(Socket(Kind.STORAGE, it))?.storageMiB ?: 0 }

    override fun clickMenuButton(
        player: Player,
        id: Int,
    ): Boolean {
        val entity = host ?: return false
        if (!stillValid(player) || !carried.isEmpty) return false
        return when (id) {
            POWER -> {
                !confirming && canToggle && entity.togglePower(player)
            }

            TEST -> {
                entity.testLights()
            }

            PREPARE_INSTALL -> {
                if (!canInstall || confirming) return false
                preparedRevision = entity.assemblyRevision
                true
            }

            CANCEL_INSTALL -> {
                preparedRevision = null
                true
            }

            INSTALL -> {
                if (!confirming || !canInstall) return false
                preparedRevision = null
                entity.togglePower(player, install = true)
            }

            else -> {
                false
            }
        }
    }

    fun stack(socket: Socket) = model.stack(chassis, socket)

    fun part(socket: Socket) = Part.of(stack(socket))

    val ramKiB get() =
        (if (layout.fixedMemory != null) ComputerHardware.NETTOP_RAM_KIB else 0) +
            layout.memory.indices.sumOf { part(Socket(Kind.RAM, it))?.ramKiB ?: 0 }

    fun hasCpu(i: Int = 0) = layout.processors[i].fixedCpu || part(Socket(Kind.CPU, i))?.kind == Kind.CPU

    fun hasCooler(i: Int = 0) = layout.processors[i].fixedCooler || part(Socket(Kind.COOLER, i))?.kind == Kind.COOLER

    fun plate(socket: Socket) = Faceplate.of(stack(socket))

    fun owner(cell: Socket): Socket? =
        layout.bays.keys.firstOrNull { anchor ->
            val card = plate(anchor)
            card != Faceplate.BLANK && cell.index in anchor.index until anchor.index + card.columns &&
                cell.row in anchor.row until anchor.row + card.rows
        }

    fun placement(
        cell: Socket,
        card: Faceplate,
    ): Socket? {
        if (card == Faceplate.BLANK || cell !in layout.bays) return null
        return layout.bays.keys.firstOrNull { anchor ->
            val cells = layout.footprint(anchor, card)
            cell in cells && cells.all { it in layout.bays && owner(it) == null }
        }
    }

    fun bounds(
        socket: Socket,
        preview: ItemStack = ItemStack.EMPTY,
    ): Area {
        val installed = stack(socket)
        val item = if (preview.isEmpty) installed else preview
        return when (socket.kind) {
            Kind.BAY -> {
                layout.bounds(socket, Faceplate.of(item))
            }

            Kind.COOLER -> {
                if (Part.COOLER_AIR.matches(item)) {
                    layout.processors[socket.index].mount
                } else {
                    layout.processors[socket.index].area
                }
            }

            else -> {
                layout.areas.getValue(socket)
            }
        }
    }

    fun accepts(
        socket: Socket,
        stack: ItemStack,
    ): Boolean {
        if (powered || socket !in sockets) return false
        val part = Part.of(stack) ?: return false
        if (part.kind != socket.kind) return false
        return when (socket.kind) {
            Kind.CPU -> !hasCooler(socket.index)
            Kind.COOLER -> hasCpu(socket.index) && part.size?.fits(layout.processors[socket.index].clearance) == true
            Kind.RAM, Kind.STORAGE -> true
            Kind.BAY -> placement(socket, Faceplate.of(stack)) == socket
        }
    }

    init {
        addDataSlot(status)
        addDataSlot(heat)
        addDataSlot(energy)
        addDataSlot(startup)
        for ((index, socket) in sockets.withIndex()) {
            val area = layout.areas.getValue(socket)
            addSlot(
                object : Slot(chassis, index, area.x, area.y) {
                    override fun mayPlace(stack: ItemStack) = accepts(socket, stack)

                    override fun getMaxStackSize() = 1

                    override fun isHighlightable() = USE_SLOT_HIGHLIGHT

                    override fun mayPickup(player: Player) = !powered && (socket.kind != Kind.CPU || !hasCooler(socket.index))

                    // CPU and cooler share one footprint. Only the exposed part receives mouse events.
                    private fun coolerOnTop() = hasCooler(socket.index) || accepts(Socket(Kind.COOLER, socket.index), carried)

                    override fun isActive() =
                        when (socket.kind) {
                            Kind.CPU -> !coolerOnTop()
                            Kind.COOLER -> coolerOnTop()
                            Kind.BAY -> owner(socket)?.let { it == socket } ?: true
                            else -> true
                        }
                },
            )
        }
        for (i in 0 until 36) {
            addSlot(Slot(inventory, (i + 9) % 36, 149 + i % 9 * 18, 122 + i / 9 * 18 + if (i >= 27) 4 else 0))
        }
    }

    override fun stillValid(player: Player): Boolean {
        val entity = host ?: return true
        return !entity.isRemoved && entity.level === player.level() &&
            entity.level?.getBlockEntity(entity.blockPos) === entity &&
            withinReach(player, entity.blockPos)
    }

    override fun clicked(
        index: Int,
        button: Int,
        type: ClickType,
        player: Player,
    ) {
        val socket = sockets.getOrNull(index)
        // A multi-cell card is stored exactly once, at the top-left corner.
        val target =
            if (socket?.kind == Kind.BAY) {
                val anchor = owner(socket) ?: placement(socket, Faceplate.of(carried)) ?: socket
                sockets.indexOf(anchor)
            } else {
                index
            }
        if (target in sockets.indices && !slots[target].isActive) return
        super.clicked(target, button, type, player)
    }

    override fun quickMoveStack(
        player: Player,
        index: Int,
    ): ItemStack {
        val slot = slots.getOrNull(index) ?: return ItemStack.EMPTY
        if (!slot.isActive || !slot.hasItem() || !slot.mayPickup(player)) return ItemStack.EMPTY
        val stack = slot.item
        val before = stack.copy()
        val moved =
            if (index < sockets.size) {
                moveItemStackTo(stack, sockets.size, slots.size, true)
            } else {
                moveItemStackTo(stack, 0, sockets.size, false)
            }
        if (!moved) return ItemStack.EMPTY
        if (stack.isEmpty) slot.set(ItemStack.EMPTY) else slot.setChanged()
        slot.onTake(player, stack)
        return before
    }
}
