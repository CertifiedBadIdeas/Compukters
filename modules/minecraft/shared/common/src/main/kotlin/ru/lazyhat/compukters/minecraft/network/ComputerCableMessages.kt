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
import ru.lazyhat.compukters.lang.runtime.vm.RadioPosition
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.PortTraffic
import ru.lazyhat.compukters.core.network.WiredAttachment
import ru.lazyhat.compukters.core.network.WiredFabric
import ru.lazyhat.compukters.lang.runtime.vm.FleetTrunk
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

/** Loaded cable generations. Keep the same ID across unrelated block and chunk updates. */
object ComputerCableMessages {
    private val worlds = WeakHashMap<ServerLevel, World>()
    private val nextSegment = AtomicLong(1)

    fun radioWorld(level: ServerLevel): Long = world(level).radioWorld

    fun fabric(level: ServerLevel): WiredFabric = world(level)

    private fun world(level: ServerLevel): World =
        worlds.getOrPut(level) {
            World(level).also { world ->
                val book = EthernetStorage.get(level)
                for (jack in book.attached) if (!jack.switch) world.interfaces[jack.block] = 1L
                book.onChange = world::cableChanged
            }
        }

    fun interfaceRevision(level: ServerLevel, pos: BlockPos): Long =
        world(level).interfaces[pos.asLong()] ?: 0L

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
        val world = world(level)
        return (0..1).map { socket ->
            val jack = EthernetJack(position.asLong(), socket, false)
            val line = book.at(jack) ?: return@map null
            val remote = (if (line.start.jack == jack) line.end else line.start).jack ?: return@map null
            if (!book.loaded(level, line.id)) return@map null
            val destination = BlockPos.of(remote.block)
            val block = level.getBlockState(destination).block
            val segment = when {
                remote.switch && block is NetworkSwitchBlock -> world.panel(remote.block)
                !remote.switch && block is ComputerBlock -> world.direct.getOrPut(line.id) { nextSegment.getAndIncrement().also { world.cables[it] = line.id } }
                else -> return@map null
            }
            WiredAttachment(segment, if (remote.switch) remote.socket + 1 else 0, line.start.jack == jack) { value ->
                world.computerLight(position, socket, value)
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

    fun traffic(level: ServerLevel, id: Long) = worlds[level]?.meters?.get(id)?.read(level.gameTime)

    // Traverse voxel centres with exact boundary ties. Exclude both computers.
    private fun samplePath(from: RadioPosition, to: RadioPosition, cost: (BlockPos) -> Int): Int {
        val pos = intArrayOf(from.x, from.y, from.z)
        val end = intArrayOf(to.x, to.y, to.z)
        val distance = LongArray(3) { kotlin.math.abs(end[it].toLong() - pos[it]) }
        // Bound server-thread work on long paths. Symmetric samples exclude both endpoints.
        if (distance.sum() > 128) {
            fun coordinate(axis: Int, i: Long): Int =
                Math.floorDiv(pos[axis] * (129L - i) + end[axis] * i + 64L, 129L).toInt()
            var previous = BlockPos(from.x, from.y, from.z)
            val target = BlockPos(to.x, to.y, to.z)
            var loss = 0
            for (i in 1L..128L) {
                val sample = BlockPos(coordinate(0, i), coordinate(1, i), coordinate(2, i))
                if (sample == previous || sample == target) continue
                previous = sample
                loss += cost(sample)
                if (loss >= 100) return 100
            }
            return loss
        }
        val step = IntArray(3) { end[it].compareTo(pos[it]) }
        val boundary = intArrayOf(1, 1, 1)
        var loss = 0
        while (loss < 100) {
            var axis = -1
            for (i in 0..2) {
                if (pos[i] == end[i]) continue
                if (axis < 0 || boundary[i] * distance[axis] < boundary[axis] * distance[i]) axis = i
            }
            if (axis < 0) return loss
            val numerator = boundary[axis]
            for (i in 0..2) {
                if (boundary[i] * distance[axis] == numerator * distance[i]) {
                    pos[i] += step[i]
                    boundary[i] += 2
                }
            }
            if (pos.contentEquals(end)) return loss
            loss += cost(BlockPos(pos[0], pos[1], pos[2]))
        }
        return 100
    }

    private class World(level: ServerLevel) : WiredFabric {
        val radioWorld = nextSegment.getAndIncrement()
        private val paths = LinkedHashMap<Pair<RadioPosition, RadioPosition>, Pair<Long, Int>>()

        override fun radioLoss(from: RadioPosition, to: RadioPosition): Int {
            val level = owner.get() ?: return 100
            check(level.server.isSameThread)
            val key = from to to
            val tick = level.gameTime
            paths[key]?.let { if (tick - it.first in 0L..19L) return it.second }
            val loss = samplePath(from, to) { pos ->
                if (!level.hasChunkAt(pos)) {
                    0
                } else {
                    val state = level.getBlockState(pos)
                    when {
                        state.isAir -> 0
                        !state.fluidState.isEmpty -> 18
                        state.canOcclude() -> 12
                        else -> 3
                    }
                }
            }
            paths.remove(key)
            if (paths.size >= 640) paths.remove(paths.keys.first())
            paths[key] = tick to loss
            return loss
        }
        private val owner = WeakReference(level)
        private var generation = 1L
        val interfaces = hashMapOf<Long, Long>()
        val direct = hashMapOf<Long, Long>()
        val cables = hashMapOf<Long, Long>()
        val meters = hashMapOf<Long, CableMeter>()

        override fun traffic(segment: Long, socket: Int, sample: PortTraffic) {
            val level = owner.get() ?: return
            val hub = positions[segment]
            if (hub == null) {
                val id = cables[segment] ?: return
                meters.getOrPut(id, ::CableMeter).add(level.gameTime, sample)
                return
            }
            val jack = EthernetJack(hub.asLong(), socket, true)
            val line = EthernetStorage.get(level).at(jack) ?: return
            val first = line.start.jack == jack
            val peer = (if (first) line.end else line.start).jack ?: return
            // A trunk reports the same bytes at both ends. Count each egress once.
            val inbound = if (peer.switch) 0 else sample.received
            val forward = if (first) sample.sent else inbound
            val backward = if (first) inbound else sample.sent
            meters.getOrPut(line.id, ::CableMeter).add(level.gameTime, PortTraffic(forward, backward, sample.queued, sample.dropped))
        }
        private val switches = hashMapOf<Long, Long>()
        private val positions = hashMapOf<Long, BlockPos>()
        override var revision = 0L
            private set

        fun panel(block: Long): Long = switches.getOrPut(block) {
            nextSegment.getAndIncrement().also { positions[it] = BlockPos.of(block) }
        }

        override fun trunks(): Collection<FleetTrunk> {
            val level = owner.get() ?: return emptyList()
            val book = EthernetStorage.get(level)
            fun packed(jack: EthernetJack): Long = (panel(jack.block) shl 2) or jack.socket.toLong()
            return book.trunks.mapNotNull { line ->
                if (!book.loaded(level, line.id)) return@mapNotNull null
                val a = requireNotNull(line.start.jack)
                val b = requireNotNull(line.end.jack)
                if (level.getBlockState(BlockPos.of(a.block)).block !is NetworkSwitchBlock ||
                    level.getBlockState(BlockPos.of(b.block)).block !is NetworkSwitchBlock
                ) return@mapNotNull null
                FleetTrunk(packed(a), packed(b))
            }
        }

        fun computerLight(pos: BlockPos, socket: Int, value: Int) {
            val level = owner.get() ?: return
            if (!level.hasChunkAt(pos)) return
            val state = level.getBlockState(pos)
            if (state.block !is ComputerBlock) return
            val led = EthernetPort.COMPUTER[socket].indicator
            if (state.getValue(led) != value) level.setBlock(pos, state.setValue(led, value), 2)
        }

        override fun lights(segment: Long, links: Int, activity: Int) {
            val hub = positions[segment] ?: return
            val level = owner.get() ?: return
            if (!level.hasChunkAt(hub)) return
            val current = level.getBlockState(hub)
            if (current.block !is NetworkSwitchBlock) return
            var next = current
            for ((i, port) in NetworkSwitchBlock.PORTS.withIndex()) {
                val bit = 1 shl i
                val value = when {
                    links and bit == 0 -> 0
                    activity and bit != 0 -> 2
                    else -> 1
                }
                next = next.setValue(port, value)
            }
            if (next != current) level.setBlock(hub, next, 2)
        }

        // Passive switches have no VM registration. Their physical trunk LEDs
        // must also work in dimensions where there are no computers at all.
        fun cableChanged(run: EthernetRun) {
            invalidateRun(run)
            val a = run.start.jack ?: return
            val b = run.end.jack ?: return
            if (!a.switch || !b.switch) return
            val level = owner.get() ?: return
            val book = EthernetStorage.get(level)
            val value = if (book.loaded(level, run.id)) 1 else 0
            for (jack in listOf(a, b)) {
                val pos = BlockPos.of(jack.block)
                if (!level.hasChunkAt(pos)) continue
                val state = level.getBlockState(pos)
                if (state.block !is NetworkSwitchBlock) continue
                val led = EthernetPort.SWITCH[jack.socket].indicator
                if (state.getValue(led) != value) level.setBlock(pos, state.setValue(led, value), 2)
            }
        }

        fun invalidateRun(run: EthernetRun) {
            if (run.start.jack == null && run.end.jack == null) return
            generation++
            if (run.start.jack?.switch == true && run.end.jack?.switch == true) revision++
            meters.remove(run.id)
            direct.remove(run.id)?.let(cables::remove)
            val level = owner.get() ?: return
            val book = EthernetStorage.get(level)
            for (jack in listOfNotNull(run.start.jack, run.end.jack)) {
                if (!jack.switch) {
                    if (EthernetPort.COMPUTER.any { book.at(jack.copy(socket = it.index)) != null }) {
                        interfaces[jack.block] = generation
                    } else {
                        interfaces.remove(jack.block)
                    }
                    continue
                }
                val segment = switches[jack.block] ?: continue
                if (EthernetPort.SWITCH.none { book.at(jack.copy(socket = it.index)) != null }) {
                    lights(segment, 0, 0)
                    positions.remove(segment)
                    switches.remove(jack.block)
                }
            }
        }
    }
}
