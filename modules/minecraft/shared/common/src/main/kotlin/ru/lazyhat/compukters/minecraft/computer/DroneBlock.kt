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
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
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

    override fun setPlacedBy(
        level: Level,
        pos: BlockPos,
        state: BlockState,
        placer: LivingEntity?,
        stack: ItemStack,
    ) {
        super.setPlacedBy(level, pos, state, placer, stack)
        if (level is ServerLevel) {
            val body = level.getBlockEntity(pos) as? ComputerBlockEntity ?: return
            DroneItemState.restore(level, body, stack)
        }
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
