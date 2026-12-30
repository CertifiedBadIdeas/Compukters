/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.component.ItemLore
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import java.util.UUID

/** An unplaced drone owns no carrier. The identity references its files in this world. */
internal object DroneItemState {
    fun data(stack: ItemStack): CompoundTag? = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.takeIf { it.contains("compukters") }

    private fun identify(
        stack: ItemStack,
        id: ComputerId,
    ) {
        val label = Component.literal("Drone-${id.hashCode().toUInt()}")
        val uuid = Component.literal(UUID(id.highBits, id.lowBits).toString())
        stack.set(DataComponents.LORE, ItemLore(listOf(label, uuid)))
    }

    fun initialize(stack: ItemStack) {
        if (data(stack) != null) return
        val id = UUID.randomUUID()
        writeIdentity(stack, ComputerId.fromLongs(id.mostSignificantBits, id.leastSignificantBits), "north", 0)
    }

    // Only durable state travels with the item. Never copy resume flags or live redstone outputs.
    private fun writeIdentity(
        stack: ItemStack,
        id: ComputerId,
        facing: String,
        experience: Int,
    ) {
        identify(stack, id)
        val payload = CompoundTag()
        payload.putLong("computer_id_high", id.highBits)
        payload.putLong("computer_id_low", id.lowBits)
        payload.putInt(DroneExperience.KEY, experience)
        CustomData.update(DataComponents.CUSTOM_DATA, stack) {
            it.put("compukters", payload)
            it.putString("dock_facing", facing)
        }
    }

    fun pack(
        body: ComputerHousingBlockEntity,
        includeCargo: Boolean,
    ): ItemStack {
        val stack = ItemStack(body.blockState.block)
        val cargo = requireNotNull(body.computer.cargo)
        val facing = body.blockState.getValue(ComputerBlock.FACING).serializedName
        writeIdentity(stack, body.computerId(), facing, if (includeCargo) cargo.experience.points else 0)
        stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(cargo.storedItems(includeCargo)))
        return stack
    }

    fun restore(
        world: ServerLevel,
        body: ComputerBlockEntity,
        stack: ItemStack,
    ) {
        val data = data(stack) ?: return
        body.loadDroneState(world.registryAccess(), data)
        requireNotNull(body.computer.cargo).restoreItems { stack.get(DataComponents.CONTAINER)?.copyInto(it) }
        body.setChanged()
    }
}
