/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack

/** Vanilla two-row layout with server-side restrictions for drones and pending checkpoints. */
class DroneDockMenu(
    id: Int,
    inventory: Inventory,
    private val dock: DroneDockStorage,
) : AbstractContainerMenu(MenuType.GENERIC_9x2, id) {
    init {
        for (i in 0 until dock.containerSize) {
            addSlot(
                object : Slot(dock, i, 8 + i % 9 * 18, 18 + i / 9 * 18) {
                    override fun mayPlace(stack: ItemStack) = dock.canPlaceItem(i, stack)

                    override fun mayPickup(player: Player) = dock.accessible(i)
                },
            )
        }
        for (i in 0 until 36) {
            val row = i / 9
            addSlot(Slot(inventory, (i + 9) % 36, 8 + i % 9 * 18, 67 + row * 18 + if (row == 3) 4 else 0))
        }
    }

    override fun stillValid(player: Player) = dock.stillValid(player)

    override fun quickMoveStack(
        player: Player,
        index: Int,
    ): ItemStack {
        val slot = slots.getOrNull(index) ?: return ItemStack.EMPTY
        if (!slot.hasItem() || !slot.mayPickup(player)) return ItemStack.EMPTY
        val stack = slot.item
        val before = stack.copy()
        val moved =
            if (index < dock.containerSize) {
                moveItemStackTo(stack, dock.containerSize, slots.size, true)
            } else {
                moveItemStackTo(stack, 0, dock.containerSize, false)
            }
        if (!moved) return ItemStack.EMPTY
        if (stack.isEmpty) slot.set(ItemStack.EMPTY) else slot.setChanged()
        slot.onTake(player, stack)
        return before
    }
}
