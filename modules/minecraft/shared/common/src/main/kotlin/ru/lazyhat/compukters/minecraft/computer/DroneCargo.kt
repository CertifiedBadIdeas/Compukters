/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.Container
import net.minecraft.world.SimpleContainer
import net.minecraft.world.SimpleMenuProvider
import net.minecraft.world.WorldlyContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import ru.lazyhat.compukters.core.drone.CargoHost
import ru.lazyhat.compukters.core.drone.CargoPort
import ru.lazyhat.compukters.core.drone.CargoStatus
import ru.lazyhat.compukters.core.drone.CargoTransfer

internal class DroneCargo(private val housing: () -> ComputerHousingBlockEntity) : SimpleContainer(CargoHost.SIZE), CargoPort {
    override fun setChanged() {
        super.setChanged()
        housing().setChanged()
    }

    override fun stillValid(player: Player): Boolean =
        housing().computer.cargo === this && Container.stillValidBlockEntity(housing(), player)

    override fun count(slot: Int) = getItem(slot - 1).count

    override fun item(slot: Int): String {
        val stack = getItem(slot - 1)
        return if (stack.isEmpty) "" else BuiltInRegistries.ITEM.getKey(stack.item).toString()
    }

    fun open(player: ServerPlayer) {
        player.openMenu(SimpleMenuProvider({ id, inventory, _ ->
            val view = object : Container by this {
                override fun getContainerSize() = 18
            }
            // The vanilla two-row screen has two more cells than the physical hold.
            object : ChestMenu(MenuType.GENERIC_9x2, id, inventory, view, 2) {
                override fun addSlot(slot: Slot): Slot {
                    if (slots.size !in 16..17) return super.addSlot(slot)
                    val pane = ItemStack(Items.GRAY_STAINED_GLASS_PANE).apply {
                        set(DataComponents.MAX_STACK_SIZE, 1)
                        set(DataComponents.CUSTOM_NAME, Component.translatable("container.compukters.drone.locked"))
                    }
                    val mask = SimpleContainer(pane)
                    return super.addSlot(object : Slot(mask, 0, slot.x, slot.y) {
                        override fun mayPlace(stack: ItemStack) = false
                        override fun mayPickup(player: Player) = false
                    })
                }
            }
        }, Component.translatable("block.compukters.drone")))
    }

    override fun transfer(push: Boolean, side: Int, slot: Int, count: Int): CargoTransfer {
        val body = housing()
        val level = body.level as? ServerLevel ?: return CargoTransfer(0, CargoStatus.UNAVAILABLE)
        val facing = body.blockState.getValue(ComputerBlock.FACING)
        val direction = worldDirection(facing, LocalRedstoneSide.entries[side])
        val pos = body.blockPos.relative(direction)
        if (level.isOutsideBuildHeight(pos) || !level.worldBorder.isWithinBounds(pos) || !level.hasChunkAt(pos)) {
            return CargoTransfer(0, CargoStatus.UNLOADED)
        }
        val neighbor = level.getBlockEntity(pos) as? Container ?: return CargoTransfer(0, CargoStatus.NO_CONTAINER)
        val sided = neighbor as? WorldlyContainer
        val face = direction.opposite
        val indices = sided?.getSlotsForFace(face) ?: IntArray(neighbor.containerSize) { it }
        val source = if (push) this else neighbor
        val target = if (push) neighbor else this
        var moved = 0
        var full = false
        for (index in indices) {
            val from = if (push) slot - 1 else index
            val to = if (push) index else slot - 1
            val stack = source.getItem(from)
            if (stack.isEmpty || !source.canTakeItem(target, from, stack)) continue
            if (!push && sided?.canTakeItemThroughFace(from, stack, face) == false) continue
            val stored = target.getItem(to)
            val capacity = minOf(target.getMaxStackSize(stack), stack.maxStackSize) - stored.count
            if (capacity <= 0 || (!stored.isEmpty && !ItemStack.isSameItemSameComponents(stored, stack)) ||
                !target.canPlaceItem(to, stack) || (push && sided?.canPlaceItemThroughFace(to, stack, face) == false)
            ) {
                full = true
                continue
            }
            val taken = source.removeItem(from, minOf(count - moved, capacity, stack.count))
            if (taken.isEmpty) continue
            moved += taken.count
            target.setItem(to, taken.copyWithCount(stored.count + taken.count))
            if (moved == count) break
        }
        if (moved > 0) {
            source.setChanged()
            target.setChanged()
        }
        val status = when {
            moved == count -> CargoStatus.SUCCESS
            push && getItem(slot - 1).isEmpty -> CargoStatus.EMPTY
            push || full || getItem(slot - 1).count >= getItem(slot - 1).maxStackSize -> CargoStatus.FULL
            else -> CargoStatus.EMPTY
        }
        return CargoTransfer(moved, status)
    }
}
