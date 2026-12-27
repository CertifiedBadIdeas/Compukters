/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.Containers
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BooleanProperty
import java.util.function.Supplier

class DroneBlock(
    properties: BlockBehaviour.Properties,
    factory: (BlockPos, BlockState) -> ComputerBlockEntity,
    blockEntityType: Supplier<out BlockEntityType<out ComputerBlockEntity>>,
    terminalOpener: (ServerPlayer, ComputerBlockEntity) -> Unit,
) : ComputerBlock(properties, factory, blockEntityType, terminalOpener, mobile = true) {
    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        super.createBlockStateDefinition(builder)
        builder.add(MANIPULATOR)
    }

    init {
        registerDefaultState(defaultBlockState().setValue(MANIPULATOR, false))
    }

    internal fun dropCargo(
        level: ServerLevel,
        pos: BlockPos,
        cargo: DroneCargo,
    ) {
        val points = cargo.experience.withdraw(DroneExperience.CAPACITY)
        if (points > 0) popExperience(level, pos, points)
        Containers.dropContents(level, pos, cargo)
    }

    companion object {
        val MANIPULATOR = BooleanProperty.create("manipulator")
    }
}
