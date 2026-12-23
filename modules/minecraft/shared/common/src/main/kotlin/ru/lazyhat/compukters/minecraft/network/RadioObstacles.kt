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

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.state.BlockState
import java.util.BitSet

/** Server thread only. Watch bits never retain a level, chunk, block state or drone. */
internal class RadioObstacles {
    private class Watch(
        var sampled: Long,
    ) {
        val cells = BitSet(4096)
    }

    private var round = 0L
    private val watched = Long2ObjectLinkedOpenHashMap<Watch>()
    private val edits = Long2IntOpenHashMap()
    private val invalid = LongOpenHashSet()
    private var reset = false

    fun sample(
        level: ServerLevel,
        pos: BlockPos,
    ): Int {
        check(level.server.isSameThread)
        watch(pos)
        return if (level.hasChunkAt(pos)) material(level.getBlockState(pos)) else 0
    }

    private fun section(p: BlockPos) = BlockPos.asLong(p.x and -16, p.y and -16, p.z and -16)

    private fun index(p: BlockPos) = (p.x and 15) or ((p.z and 15) shl 4) or ((p.y and 15) shl 8)

    internal fun watch(pos: BlockPos) {
        val key = section(pos)
        var mask = watched.getAndMoveToLast(key)
        if (mask == null) {
            if (watched.size == MAX_SECTIONS) {
                invalidate(watched.firstLongKey())
                watched.removeFirst()
            }
            mask = Watch(round)
            watched.put(key, mask)
        }
        mask.sampled = round
        mask.cells.set(index(pos))
    }

    fun changed(
        pos: BlockPos,
        before: BlockState,
        after: BlockState,
    ) {
        if (reset || watched.isEmpty() || watched.get(section(pos))?.cells?.get(index(pos)) != true) return
        val next = material(after)
        if (material(before) != next) {
            edits.put(pos.asLong(), next)
            checkLimit()
        }
    }

    fun chunkChanged(
        level: ServerLevel,
        chunk: ChunkPos,
    ) {
        if (watched.isEmpty()) return
        for (i in 0 until level.sectionsCount) {
            val y = level.getSectionYFromSectionIndex(i) shl 4
            val key = BlockPos.asLong(chunk.x shl 4, y, chunk.z shl 4)
            if (watched.remove(key) != null) invalidate(key)
        }
    }

    private fun invalidate(key: Long) {
        if (reset) return
        invalid.add(key)
        checkLimit()
    }

    // Never lose a notification silently, even when a large edit exceeds a packet.
    private fun checkLimit() {
        if (edits.size + invalid.size > MAX_CHANGES) reset = true
    }

    fun drain(emit: (Int, Int, Int, Int) -> Unit) {
        round++
        // Age out stale masks incrementally. Invalidate explicitly so different
        // host and fleet tick rates cannot leave an unwatched native sample.
        var budget = 64
        while (budget-- > 0 && !watched.isEmpty()) {
            val oldest = watched.firstLongKey()
            if (round - watched.get(oldest).sampled < WATCH_LIFETIME) break
            watched.removeFirst()
            invalidate(oldest)
        }
        if (!reset && edits.isEmpty() && invalid.isEmpty()) return
        if (reset) {
            emit(0, 0, 0, 5)
            watched.clear()
            reset = false
        } else {
            val iterator = edits.long2IntEntrySet().fastIterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val p = BlockPos.of(entry.longKey)
                emit(p.x, p.y, p.z, entry.intValue)
            }
            val sections = invalid.iterator()
            while (sections.hasNext()) {
                val p = BlockPos.of(sections.nextLong())
                emit(p.x, p.y, p.z, 4)
            }
        }
        edits.clear()
        invalid.clear()
    }

    private fun material(state: BlockState): Int =
        when {
            state.isAir -> 0
            !state.fluidState.isEmpty -> 3
            state.canOcclude() -> 2
            else -> 1
        }

    private companion object {
        const val WATCH_LIFETIME = 220
        const val MAX_SECTIONS = 4096
        const val MAX_CHANGES = 2048
    }
}
