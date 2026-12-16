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
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.WiredAttachment
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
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
        val book = EthernetStorage.get(level)
        val world = worlds.getOrPut(level) { World().also { book.onChange = it::invalidateRun } }
        return (0..1).map { socket ->
            val jack = EthernetJack(position.asLong(), socket, false)
            val line = book.at(jack) ?: return@map null
            val remote = (if (line.start.jack == jack) line.end else line.start).jack ?: return@map null
            if (!book.loaded(level, line.id)) return@map null
            val destination = BlockPos.of(remote.block)
            val block = level.getBlockState(destination).block
            when {
                remote.switch && block is NetworkSwitchBlock -> {
                    val panel = world.switches.getOrPut(remote.block) { Switch(level, destination) }
                    panel.attachment(level, line.id, remote.socket)
                }

                !remote.switch && block is ComputerBlock -> {
                    world.direct.getOrPut(line.id) { WiredAttachment(nextSegment.getAndIncrement(), 0) }
                }

                else -> null
            }
        }
    }

    fun chunkChanged(
        level: ServerLevel,
        chunk: ChunkPos,
    ) {
        check(level.server.isSameThread)
        val world = worlds[level] ?: return
        val book = EthernetStorage.get(level)
        book.near(chunk.x, chunk.z, 0).forEach(world::invalidateRun)
    }

    fun clear(level: ServerLevel) {
        worlds.remove(level)
    }

    private class Switch(
        level: ServerLevel,
        private val hub: BlockPos,
    ) {
        private val owner = WeakReference(level)
        val runs = mutableSetOf<Long>()
        private val until = LongArray(NetworkSwitchBlock.PORTS.size)
        private var powered: Boolean? = null
        private var sampled = Long.MIN_VALUE
        private var base = nextSegment.getAndAdd(1L + until.size)

        fun attachment(
            level: ServerLevel,
            run: Long,
            socket: Int,
        ): WiredAttachment {
            runs.add(run)
            val branch = socket + 1
            if (sampled != level.gameTime) {
                val current = level.hasNeighborSignal(hub)
                if (powered != null && powered != current) base = nextSegment.getAndAdd(1L + until.size)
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
    }

    private class World {
        val direct = hashMapOf<Long, WiredAttachment>()
        val switches = hashMapOf<Long, Switch>()

        fun invalidateRun(run: EthernetRun) {
            direct.remove(run.id)
            // Other ports keep their segment when one cable is unplugged.
            for (jack in listOfNotNull(run.start.jack, run.end.jack)) {
                if (!jack.switch) continue
                val panel = switches[jack.block] ?: continue
                panel.runs.remove(run.id)
                if (panel.runs.isEmpty()) switches.remove(jack.block)
            }
        }
    }
}
