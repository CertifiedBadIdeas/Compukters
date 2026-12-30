/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.NonNullList
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack

/** Stable positions after the expansion slots in both block and item storage. */
enum class DroneSocket(
    internal val offset: Int,
) {
    CPU(0),
    COOLER(1),
    RAM(2),
    STORAGE(3),
    BATTERY(4),
}

class DroneComponentItem(
    properties: Item.Properties,
    val socket: DroneSocket,
) : Item(properties)

/** Internal parts are never exposed to cargo operations or the terminal inventory. */
class DroneHardware internal constructor(
    private val changed: () -> Unit,
) {
    private val parts = NonNullList.withSize(DroneSocket.entries.size, ItemStack.EMPTY)

    operator fun get(socket: DroneSocket): ItemStack = parts[socket.offset].copy()

    operator fun set(
        socket: DroneSocket,
        stack: ItemStack,
    ) {
        require(stack.isEmpty || (stack.count == 1 && (stack.item as? DroneComponentItem)?.socket == socket))
        parts[socket.offset] = stack.copy()
        changed()
    }

    internal fun save(slots: NonNullList<ItemStack>) {
        for (socket in DroneSocket.entries) slots[DroneEquipment.END + socket.offset] = parts[socket.offset]
    }

    internal fun load(slots: NonNullList<ItemStack>) {
        for (socket in DroneSocket.entries) parts[socket.offset] = slots[DroneEquipment.END + socket.offset]
    }
}
