/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.Direction
import net.minecraft.world.level.block.Block
import net.minecraft.world.phys.AABB
import ru.lazyhat.compukters.core.drone.DriveAction
import ru.lazyhat.compukters.core.drone.DriveResult

internal class DroneDrive(
    private val binding: ComputerWorldBinding,
) {
    private var readyAt = Long.MIN_VALUE

    fun execute(action: DriveAction): DriveResult {
        val level = binding.level
        check(level.server.isSameThread)
        val from = binding.position
        val source = level.getBlockEntity(from) as? ComputerBlockEntity ?: return DriveResult.UNAVAILABLE
        val state = source.blockState
        if ((state.block as? ComputerBlock)?.mobile != true || source.computer.binding !== binding) return DriveResult.UNAVAILABLE
        if (action == DriveAction.PROBE) return DriveResult.SUCCESS
        if (level.gameTime < readyAt) return DriveResult.UNAVAILABLE
        if (binding.pinned || ComputerWorldBinding.wired(level, from)) return DriveResult.ATTACHED
        val facing = state.getValue(ComputerBlock.FACING)
        val direction =
            when (action) {
                DriveAction.FORWARD -> facing
                DriveAction.BACK -> facing.opposite
                DriveAction.LEFT, DriveAction.TURN_LEFT -> facing.counterClockWise
                DriveAction.RIGHT, DriveAction.TURN_RIGHT -> facing.clockWise
                DriveAction.UP -> Direction.UP
                DriveAction.DOWN -> Direction.DOWN
                DriveAction.PROBE -> return DriveResult.SUCCESS
            }
        if (action == DriveAction.TURN_LEFT || action == DriveAction.TURN_RIGHT) {
            val turned = state.setValue(ComputerBlock.FACING, direction)
            if (!level.setBlock(from, turned, Block.UPDATE_ALL)) return DriveResult.BLOCKED
            binding.move(from, turned)
        } else {
            val to = from.relative(direction)
            if (level.isOutsideBuildHeight(to) || !level.worldBorder.isWithinBounds(to)) return DriveResult.OUT_OF_WORLD
            if (!level.hasChunkAt(to)) return DriveResult.UNLOADED
            if (!level.getBlockState(to).isAir) return DriveResult.BLOCKED
            if (!level.noCollision(AABB(to))) return DriveResult.OCCUPIED
            // Stage a fresh body without notifying neighbours before ownership has transferred.
            if (!level.setBlock(to, state, Block.UPDATE_CLIENTS)) return DriveResult.BLOCKED
            val target = level.getBlockEntity(to) as? ComputerBlockEntity
            if (target == null || !source.transferRuntimeTo(target)) {
                if (level.getBlockState(to).block === state.block) level.removeBlock(to, false)
                return DriveResult.ATTACHED
            }
            level.removeBlock(from, false)
            level.updateNeighborsAt(to, state.block)
        }
        readyAt = level.gameTime + 4
        return DriveResult.SUCCESS
    }
}
