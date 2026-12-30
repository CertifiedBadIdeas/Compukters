/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.NonNullList
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Container
import net.minecraft.world.SimpleContainer
import net.minecraft.world.WorldlyContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import ru.lazyhat.compukters.core.drone.CargoHost
import ru.lazyhat.compukters.core.drone.CargoPort
import ru.lazyhat.compukters.core.drone.CargoStatus
import ru.lazyhat.compukters.core.drone.CargoTransfer

internal class DroneCargo(
    private val housing: () -> ComputerHousingBlockEntity,
) : SimpleContainer(DroneEquipment.END),
    CargoPort {
    val experience = DroneExperience { housing().setChanged() }
    val hardware = DroneHardware { housing().setChanged() }
    private var equipmentDirty = true

    private fun storageSlots() = NonNullList.withSize(DroneEquipment.END + DroneSocket.entries.size, ItemStack.EMPTY)

    fun storedItems(includeCargo: Boolean = true): NonNullList<ItemStack> {
        val slots = storageSlots()
        val start = if (includeCargo) 0 else DroneEquipment.FIRST
        for (i in start until DroneEquipment.END) slots[i] = getItem(i)
        hardware.save(slots)
        return slots
    }

    fun restoreItems(read: (NonNullList<ItemStack>) -> Unit) {
        val slots = storageSlots()
        read(slots)
        for (i in 0 until DroneEquipment.END) items[i] = slots[i]
        hardware.load(slots)
        equipmentChanged()
    }

    override fun canPlaceItem(
        slot: Int,
        stack: ItemStack,
    ): Boolean =
        slot in 0 until CargoHost.SIZE || (slot in DroneEquipment.FIRST until DroneEquipment.END && DroneEquipment.accepts(this, stack))

    fun equipmentChanged() {
        equipmentDirty = true
    }

    // Project the inventory onto the current housing only after loads and menu transactions complete.
    fun syncEquipment() {
        if (!equipmentDirty) return
        val body = housing()
        val level = body.level as? ServerLevel ?: return
        val state = body.blockState
        if (body.isRemoved || state.block !is DroneBlock) return
        val fitted = DroneEquipment.hasManipulator(this)
        if (state.getValue(DroneBlock.MANIPULATOR) == fitted ||
            level.setBlock(body.blockPos, state.setValue(DroneBlock.MANIPULATOR, fitted), Block.UPDATE_CLIENTS)
        ) {
            equipmentDirty = false
        }
    }

    override fun setChanged() {
        equipmentChanged()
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

    override fun inspect(slot: Int): String {
        val stack = getItem(slot - 1)
        if (stack.isEmpty) return ""
        val tags =
            stack.item
                .builtInRegistryHolder()
                .tags()
                .map { it.location().toString() }
                .sorted()
                .toList()
        return "${BuiltInRegistries.ITEM.getKey(stack.item)}|${stack.count}|${tags.joinToString(",")}"
    }

    override fun transfer(
        push: Boolean,
        side: Int,
        slot: Int,
        count: Int,
    ): CargoTransfer {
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
        val status =
            when {
                moved == count -> CargoStatus.SUCCESS
                push && getItem(slot - 1).isEmpty -> CargoStatus.EMPTY
                push || full || getItem(slot - 1).count >= getItem(slot - 1).maxStackSize -> CargoStatus.FULL
                else -> CargoStatus.EMPTY
            }
        return CargoTransfer(moved, status)
    }
}
