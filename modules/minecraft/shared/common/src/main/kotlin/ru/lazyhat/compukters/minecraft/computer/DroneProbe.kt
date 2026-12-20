/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.Property
import kotlin.math.roundToInt

internal class DroneProbe(
    private val binding: ComputerWorldBinding,
) {
    fun read(
        side: Int,
        details: Boolean,
    ): String {
        val level = binding.level
        check(level.server.isSameThread)
        val from = binding.position
        if (!level.hasChunkAt(from)) return "!unloaded"
        val body = level.getBlockEntity(from) as? ComputerBlockEntity ?: return "!unavailable"
        val state = body.blockState
        if ((state.block as? ComputerBlock)?.mobile != true || body.computer.binding !== binding) return "!unavailable"
        val to = from.relative(worldDirection(state.getValue(ComputerBlock.FACING), LocalRedstoneSide.entries[side]))
        if (level.isOutsideBuildHeight(to) || !level.worldBorder.isWithinBounds(to)) return "!out_of_world"
        if (!level.hasChunkAt(to)) return "!unloaded"
        val block = level.getBlockState(to)
        if (block.isAir) return ""
        if (!details) return "1"
        val id = BuiltInRegistries.BLOCK.getKey(block.block)
        val hardness = (block.getDestroySpeed(level, to) * 1000).roundToInt()
        val properties = block.properties.sortedBy { it.name }.joinToString(",") { propertyValue(block, it) }
        val tags =
            block.block
                .builtInRegistryHolder()
                .tags()
                .map { it.location().toString() }
                .sorted()
                .toList()
                .joinToString(",")
        return "$id|$hardness|${block.requiresCorrectToolForDrops()}|$properties|$tags"
    }

    private fun <T : Comparable<T>> propertyValue(
        state: BlockState,
        key: Property<T>,
    ): String = "${key.name}=${key.getName(state.getValue(key))}"
}
