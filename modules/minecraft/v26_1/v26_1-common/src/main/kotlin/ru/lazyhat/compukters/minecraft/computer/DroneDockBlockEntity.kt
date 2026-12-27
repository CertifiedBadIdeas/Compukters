/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.ContainerHelper
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import java.util.UUID

class DroneDockBlockEntity(
    type: BlockEntityType<*>,
    position: BlockPos,
    state: BlockState,
    drone: DroneBlock,
) : DroneDockStorage(type, position, state, drone) {
    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        drones.clear()
        ContainerHelper.loadAllItems(input, drones)
    }

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        ContainerHelper.saveAllItems(output, drones)
    }

    override fun preRemoveSideEffects(
        pos: BlockPos,
        state: BlockState,
    ) {
        (level as? ServerLevel)?.let(::breakDock)
        // The default container hook would also spill items during a guarded structure transfer.
    }

    override fun facing(tag: CompoundTag): String = tag.getStringOr("dock_facing", "")

    override fun storedId(tag: CompoundTag): UUID? {
        val fields = tag.getCompound("compukters").orElse(null) ?: return null
        return UUID(
            fields.getLong("computer_id_high").orElse(null) ?: return null,
            fields.getLong("computer_id_low").orElse(null) ?: return null,
        )
    }
}
