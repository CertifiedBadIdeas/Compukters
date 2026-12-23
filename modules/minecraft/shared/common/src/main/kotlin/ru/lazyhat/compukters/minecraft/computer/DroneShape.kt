/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.Direction
import net.minecraft.world.level.block.Block
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape

/** The chassis and two landing runners leave the floor visible between them. */
internal object DroneShape {
    private val northSouth = build(false)
    private val eastWest = build(true)

    fun forFacing(facing: Direction): VoxelShape = if (facing.axis == Direction.Axis.X) eastWest else northSouth

    private fun build(swapAxes: Boolean): VoxelShape {
        fun box(
            x: Double,
            y: Double,
            z: Double,
            width: Double,
            height: Double,
            depth: Double,
        ) = if (swapAxes) {
            Block.box(z, y, x, z + depth, y + height, x + width)
        } else {
            Block.box(x, y, z, x + width, y + height, z + depth)
        }

        return Shapes.or(
            box(3.0, 3.0, 0.0, 10.0, 11.7, 16.0),
            box(0.25, 1.2, 2.0, 2.75, 11.2, 12.0),
            box(13.0, 1.2, 2.0, 2.75, 11.2, 12.0),
            box(0.75, 0.0, 3.0, 1.75, 1.2, 10.0),
            box(13.5, 0.0, 3.0, 1.75, 1.2, 10.0),
        )
    }
}
