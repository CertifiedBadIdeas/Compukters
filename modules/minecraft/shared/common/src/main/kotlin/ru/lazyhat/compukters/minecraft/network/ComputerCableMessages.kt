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
import ru.lazyhat.compukters.core.network.WiredAttachment
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

/** Loaded cable generations. Keep the same ID across unrelated block and chunk updates. */
object ComputerCableMessages {
    private val worlds = WeakHashMap<ServerLevel, World>()
    private val nextSegment = AtomicLong(1)

    fun segment(
        level: ServerLevel,
        position: BlockPos,
    ): Long? = interfaces(level, position).firstOrNull()?.segment

    fun interfaces(
        level: ServerLevel,
        position: BlockPos,
    ): List<WiredAttachment?> {
        check(level.server.isSameThread)
        val world = worlds.getOrPut(level) { World() }
        val wires = world.terminals.getOrPut(position) { ComputerCableLinks.cables(level, position) }
        if (wires.size > 2) return emptyList()
        return wires.map { cable ->
            val record = world.nodes[cable] ?: world.trace(level, cable) ?: return@map null
            record.attachment(level, position)
        }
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
        world.terminals.remove(position)
        world.nodes[position]?.let(affected::add)
        Direction.entries.forEach { direction ->
            val neighbor = position.relative(direction)
            if (cable) world.terminals.remove(neighbor)
            world.nodes[neighbor]?.let(affected::add)
        }
        affected.forEach(world::remove)
    }

    fun chunkChanged(
        level: ServerLevel,
        chunk: ChunkPos,
    ) {
        check(level.server.isSameThread)
        val world = worlds[level] ?: return
        world.terminals.clear()
        world.chunks[chunk.x to chunk.z]?.toList()?.forEach(world::remove)
    }

    fun clear(level: ServerLevel) {
        worlds.remove(level)
    }

    private class Record(
        level: ServerLevel,
        val nodes: Set<BlockPos>,
        private val switch: BlockPos?,
        private val branches: Map<BlockPos, Int>,
    ) {
        private val owner = WeakReference(level)
        private val until = LongArray(4)
        private var powered: Boolean? = null
        private var sampled = Long.MIN_VALUE
        private var base = nextSegment.getAndAdd(7)

        fun attachment(
            level: ServerLevel,
            position: BlockPos,
        ): WiredAttachment? {
            val hub = switch ?: return WiredAttachment(base, 0)
            val branch = branches[position] ?: return null
            if (sampled != level.gameTime) {
                val current = level.hasNeighborSignal(hub)
                if (powered != null && powered != current) base = nextSegment.getAndAdd(7)
                powered = current
                sampled = level.gameTime
            }
            return if (powered == true) WiredAttachment(base, branch, ::updateLights) else WiredAttachment(base + branch, 0)
        }

        private fun updateLights(
            links: Int,
            traffic: Int,
        ) {
            val level = owner.get() ?: return
            val hub = switch ?: return
            if (!level.hasChunkAt(hub)) return
            val current = level.getBlockState(hub)
            if (current.block !is NetworkSwitchBlock) return
            var next = current
            for ((i, port) in NetworkSwitchBlock.PORTS.withIndex()) {
                val bit = 1 shl i
                if ((traffic and bit) != 0) until[i] = level.gameTime + 3
                val value =
                    when {
                        (links and bit) == 0 -> 0
                        level.gameTime < until[i] -> 2
                        else -> 1
                    }
                next = next.setValue(port, value)
            }
            if (next != current) level.setBlock(hub, next, 2)
        }

        val chunks =
            nodes
                .flatMap { node ->
                    (listOf(node) + Direction.entries.map(node::relative)).map { (it.x shr 4) to (it.z shr 4) }
                }.toSet()
    }

    private class World {
        val nodes = hashMapOf<BlockPos, Record>()
        val terminals = hashMapOf<BlockPos, List<BlockPos>>()

        fun trace(
            level: ServerLevel,
            cable: BlockPos,
        ): Record? {
            val line = ComputerCableLinks.line(level, cable) ?: return null
            if (line.switch == null && line.computers.size < 2) return null
            if (nodes.size + line.nodes.size > MAXIMUM_POSITIONS) return null
            val endpoints = line.computers.toSet()
            val branches = hashMapOf<BlockPos, Int>()
            line.switch?.let { hub ->
                for ((index, face) in NetworkSwitchBlock.FACES.withIndex()) {
                    val queue = ArrayDeque<BlockPos>()
                    queue.addLast(hub.relative(face))
                    while (queue.isNotEmpty()) {
                        val pos = queue.removeFirst()
                        if (pos == hub || pos !in line.nodes || pos in branches) continue
                        branches[pos] = index + 1
                        if (pos !in endpoints) Direction.entries.forEach { queue.addLast(pos.relative(it)) }
                    }
                }
            }
            val record = Record(level, line.nodes, line.switch, branches)
            for (node in line.nodes) if (node !in endpoints) nodes[node] = record
            record.chunks.forEach { chunks.getOrPut(it) { hashSetOf() }.add(record) }
            return record
        }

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
