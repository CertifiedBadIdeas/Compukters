/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.InteractionResult
import net.minecraft.world.SimpleMenuProvider
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BooleanProperty
import net.minecraft.world.level.material.PushReaction
import net.minecraft.world.phys.BlockHitResult

class DroneDockBlock(
    properties: BlockBehaviour.Properties,
    private val factory: (BlockPos, BlockState) -> DroneDockBlockEntity,
) : Block(properties.pushReaction(PushReaction.BLOCK)),
    EntityBlock {
    init {
        registerDefaultState(defaultBlockState().setValue(OCCUPIED, false))
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(OCCUPIED)
    }

    override fun newBlockEntity(
        position: BlockPos,
        state: BlockState,
    ): BlockEntity = factory(position, state)

    override fun onRemove(
        state: BlockState,
        level: Level,
        position: BlockPos,
        newState: BlockState,
        movedByPiston: Boolean,
    ) {
        if (level is ServerLevel && state.block !== newState.block) {
            (level.getBlockEntity(position) as? DroneDockStorage)?.breakDock(level)
        }
        super.onRemove(state, level, position, newState, movedByPiston)
    }

    override fun useWithoutItem(
        state: BlockState,
        level: Level,
        pos: BlockPos,
        player: Player,
        hit: BlockHitResult,
    ): InteractionResult {
        val dock = level.getBlockEntity(pos) as? DroneDockStorage ?: return InteractionResult.PASS
        if (!level.isClientSide) {
            player.openMenu(
                SimpleMenuProvider(
                    { id, inventory, _ -> DroneDockMenu(id, inventory, dock) },
                    Component.translatable("block.compukters.drone_dock"),
                ),
            )
        }
        return InteractionResult.SUCCESS
    }

    companion object {
        val OCCUPIED = BooleanProperty.create("occupied")
    }
}
