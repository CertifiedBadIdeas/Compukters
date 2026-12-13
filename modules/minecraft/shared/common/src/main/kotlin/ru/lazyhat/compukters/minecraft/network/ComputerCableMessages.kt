/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.minecraft.network

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralCableBlocks
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

/** Loaded cable generations. Keep the same ID across unrelated block and chunk updates. */
object ComputerCableMessages {
    private val worlds = WeakHashMap<ServerLevel, World>()
    private val nextSegment = AtomicLong(1)

    fun segment(
        level: ServerLevel,
        position: BlockPos,
    ): Long? {
        check(level.server.isSameThread)
        val world = worlds.getOrPut(level) { World() }
        world.nodes[position]?.let { return it.id }
        val line = ComputerCableLinks.line(level, position) ?: return null
        if (line.computers.size < 2 || world.nodes.size + line.nodes.size > MAXIMUM_POSITIONS) return null
        val record = Record(nextSegment.getAndIncrement(), line.nodes)
        record.nodes.forEach { world.nodes[it] = record }
        record.chunks.forEach { world.chunks.getOrPut(it) { hashSetOf() }.add(record) }
        return record.id
    }

    fun changed(
        level: Level,
        position: BlockPos,
        cable: Boolean,
    ) {
        if (level !is ServerLevel) return
        check(level.server.isSameThread)
        val world = worlds[level] ?: return
        val affected = hashSetOf<Record>()
        world.nodes[position]?.let(affected::add)
        Direction.entries.forEach { direction ->
            val neighbor = position.relative(direction)
            // Adjacent PCs do not connect directly; a new cable can touch either kind of endpoint.
            if (cable || (level.hasChunkAt(neighbor) && PeripheralCableBlocks.contains(level.getBlockState(neighbor)))) {
                world.nodes[neighbor]?.let(affected::add)
            }
        }
        affected.forEach(world::remove)
    }

    fun chunkChanged(
        level: ServerLevel,
        chunk: ChunkPos,
    ) {
        check(level.server.isSameThread)
        val world = worlds[level] ?: return
        world.chunks[chunk.x to chunk.z]?.toList()?.forEach(world::remove)
    }

    fun clear(level: ServerLevel) {
        worlds.remove(level)
    }

    private class Record(
        val id: Long,
        val nodes: Set<BlockPos>,
    ) {
        val chunks =
            nodes
                .flatMap { node ->
                    (listOf(node) + Direction.entries.map(node::relative)).map { (it.x shr 4) to (it.z shr 4) }
                }.toSet()
    }

    private class World {
        val nodes = hashMapOf<BlockPos, Record>()
        val chunks = hashMapOf<Pair<Int, Int>, MutableSet<Record>>()

        fun remove(record: Record) {
            record.nodes.forEach { if (nodes[it] === record) nodes.remove(it) }
            record.chunks.forEach { chunk ->
                chunks[chunk]?.let { set ->
                    set.remove(record)
                    if (set.isEmpty()) chunks.remove(chunk)
                }
            }
        }
    }

    private const val MAXIMUM_POSITIONS = 65_536
}
