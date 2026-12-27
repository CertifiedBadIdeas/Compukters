/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.ContainerHelper
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import java.util.UUID

class DroneDockBlockEntity(
    type: BlockEntityType<*>,
    position: BlockPos,
    state: BlockState,
    drone: DroneBlock,
) : DroneDockStorage(type, position, state, drone) {
    override fun loadAdditional(
        tag: CompoundTag,
        registries: HolderLookup.Provider,
    ) {
        super.loadAdditional(tag, registries)
        drones.clear()
        ContainerHelper.loadAllItems(tag, drones, registries)
    }

    override fun saveAdditional(
        tag: CompoundTag,
        registries: HolderLookup.Provider,
    ) {
        super.saveAdditional(tag, registries)
        ContainerHelper.saveAllItems(tag, drones, registries)
    }

    override fun facing(tag: CompoundTag): String = tag.getString("dock_facing")

    override fun storedId(tag: CompoundTag): UUID? {
        val fields = tag.getCompound("compukters")
        if (!fields.contains("computer_id_high") || !fields.contains("computer_id_low")) return null
        return UUID(fields.getLong("computer_id_high"), fields.getLong("computer_id_low"))
    }
}
