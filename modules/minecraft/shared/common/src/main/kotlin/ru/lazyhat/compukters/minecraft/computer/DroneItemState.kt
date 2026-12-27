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

/** An unplaced drone owns no carrier. Only the identity references the world's files and checkpoint. */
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
        identify(stack, ComputerId.fromLongs(id.mostSignificantBits, id.leastSignificantBits))
        val payload = CompoundTag()
        payload.putLong("computer_id_high", id.mostSignificantBits)
        payload.putLong("computer_id_low", id.leastSignificantBits)
        CustomData.update(DataComponents.CUSTOM_DATA, stack) {
            it.put("compukters", payload)
            it.putString("dock_facing", "north")
        }
    }

    fun pack(
        world: ServerLevel,
        body: ComputerBlockEntity,
    ): ItemStack {
        val stack = ItemStack(body.blockState.block)
        identify(stack, body.computerId())
        val tag = body.saveWithFullMetadata(world.registryAccess())
        val data = CompoundTag()
        data.put("compukters", requireNotNull(tag.get("compukters")))
        data.putString("dock_facing", body.blockState.getValue(ComputerBlock.FACING).serializedName)
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(data))
        stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(requireNotNull(body.computer.cargo).items))
        return stack
    }

    fun restore(
        world: ServerLevel,
        body: ComputerBlockEntity,
        stack: ItemStack,
    ) {
        val data = data(stack) ?: return
        body.loadDroneState(world.registryAccess(), data)
        stack.get(DataComponents.CONTAINER)?.copyInto(requireNotNull(body.computer.cargo).items)
        body.setChanged()
    }
}
