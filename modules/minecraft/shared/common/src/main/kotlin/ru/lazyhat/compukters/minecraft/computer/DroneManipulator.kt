/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import ru.lazyhat.compukters.core.drone.ArmClick
import ru.lazyhat.compukters.core.drone.ArmStatus

interface ArmDriver {
    fun tick()

    fun click(
        target: BlockPos,
        face: Direction,
        action: ArmClick,
    ): ArmStatus
}

internal class DroneManipulator(
    private val binding: ComputerWorldBinding,
) {
    private var lastClick: Long? = null

    fun execute(action: ArmClick?): ArmStatus {
        val level = binding.level
        check(level.server.isSameThread)
        val from = binding.position
        if (!level.hasChunkAt(from)) return ArmStatus.UNLOADED
        val body = level.getBlockEntity(from) as? ComputerBlockEntity ?: return ArmStatus.UNAVAILABLE
        val cargo = body.computer.cargo ?: return ArmStatus.UNAVAILABLE
        val driver = body.armDriver ?: return ArmStatus.UNAVAILABLE
        if (body.computer.binding !== binding || !DroneEquipment.hasManipulator(cargo)) return ArmStatus.UNAVAILABLE
        if (action == null) return ArmStatus.SUCCESS
        val facing = body.blockState.getValue(ComputerBlock.FACING)
        val surrounding = action.pickup != null && action.side == -1
        val direction = if (surrounding) facing else worldDirection(facing, LocalRedstoneSide.entries[action.side])
        val target = if (surrounding) from else from.relative(direction)
        val face = if (action.face < 0) direction.opposite else worldDirection(facing, LocalRedstoneSide.entries[action.face])
        if (level.isOutsideBuildHeight(target) || !level.worldBorder.isWithinBounds(target)) return ArmStatus.OUT_OF_WORLD
        if (!level.hasChunkAt(target)) return ArmStatus.UNLOADED
        if (action.slot != 0 && cargo.getItem(action.slot - 1).isEmpty) return ArmStatus.EMPTY
        if (lastClick == level.gameTime) return ArmStatus.BUSY
        lastClick = level.gameTime
        return driver.click(target, face, action)
    }
}
