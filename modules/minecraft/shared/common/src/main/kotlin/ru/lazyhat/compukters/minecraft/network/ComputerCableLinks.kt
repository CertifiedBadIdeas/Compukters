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
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.Level
import ru.lazyhat.compukters.core.network.CableNode
import ru.lazyhat.compukters.core.network.ComputerCableResult
import ru.lazyhat.compukters.core.network.ComputerCableTopology
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralCableBlocks
import java.util.Locale
import java.util.WeakHashMap

/** Loaded physical components; no saved link identity or arbitrary peer selection. */
object ComputerCableLinks {
    private val caches = WeakHashMap<ServerLevel, MutableMap<BlockPos, ComputerCableResult.Line<BlockPos>>>()
    private const val MAXIMUM_CACHED_POSITIONS = 65_536

    fun invalidate(level: Level) {
        if (level is ServerLevel) caches.remove(level)
    }

    fun allowPlacement(
        context: BlockPlaceContext,
        type: CableNode,
    ): Boolean {
        val level = context.level as? ServerLevel ?: return true
        check(level.server.isSameThread)
        val position = context.clickedPos.immutable()
        val result =
            if (type == CableNode.COMPUTER) {
                val adjacent = cables(level, position)
                if (adjacent.size > 2) {
                    ComputerCableResult.Rejected(ru.lazyhat.compukters.core.network.CableRejection.PORT_OCCUPIED)
                } else {
                    adjacent.firstNotNullOfOrNull { inspect(level, it, type, position) as? ComputerCableResult.Rejected }
                }
            } else {
                inspect(level, position, type)
            }
        if (result is ComputerCableResult.Rejected) {
            (context.player as? net.minecraft.server.level.ServerPlayer)?.sendSystemMessage(
                Component.translatable("message.compukters.cable.${result.reason.name.lowercase(Locale.ROOT)}"),
            )
            return false
        }
        return true
    }

    fun peer(
        level: ServerLevel,
        computer: BlockPos,
    ): BlockPos? {
        val book = EthernetStorage.get(level)
        val connected =
            (0..1).mapNotNull { i ->
                val jack =
                    ru.lazyhat.compukters.core.network
                        .EthernetJack(computer.asLong(), i, false)
                val run = book.at(jack) ?: return@mapNotNull null
                val other = (if (jack == run.start.jack) run.end else run.start).jack
                if (other == null || other.switch || !book.loaded(level, run.id)) null else BlockPos.of(other.block)
            }
        if (connected.isNotEmpty()) return connected.singleOrNull()
        val cable = cables(level, computer).singleOrNull() ?: return null
        return line(level, cable)?.computers?.takeIf { it.size == 2 }?.firstOrNull { it != computer }
    }

    internal fun cables(
        level: ServerLevel,
        computer: BlockPos,
    ): List<BlockPos> =
        Direction.entries.mapNotNull { face ->
            val pos = computer.relative(face)
            if (!level.hasChunkAt(pos)) return@mapNotNull null
            val state = level.getBlockState(pos)
            pos.takeIf { PeripheralCableBlocks.contains(state) }
        }

    internal fun line(
        level: ServerLevel,
        cable: BlockPos,
    ): ComputerCableResult.Line<BlockPos>? {
        val cache = caches.getOrPut(level) { hashMapOf() }
        val result =
            cache[cable] ?: inspect(level, cable).also { result ->
                if (result is ComputerCableResult.Line) {
                    if (cache.size + result.nodes.size > MAXIMUM_CACHED_POSITIONS) cache.clear()
                    val terminals = result.computers.toSet()
                    result.nodes.forEach { if (it !in terminals) cache[it] = result }
                }
            }
        return result as? ComputerCableResult.Line
    }

    private fun inspect(
        level: ServerLevel,
        start: BlockPos,
        proposed: CableNode? = null,
        proposal: BlockPos = start,
    ): ComputerCableResult<BlockPos> =
        ComputerCableTopology<BlockPos>(
            kind = { position ->
                if (position == proposal && proposed != null) {
                    proposed
                } else if (!level.hasChunkAt(position)) {
                    CableNode.UNLOADED
                } else {
                    val state = level.getBlockState(position)
                    when {
                        state.block is NetworkSwitchBlock -> CableNode.SWITCH
                        state.block is ComputerBlock -> CableNode.COMPUTER
                        PeripheralCableBlocks.contains(state) -> CableNode.CABLE
                        else -> CableNode.EMPTY
                    }
                }
            },
            neighbors = { position ->
                fun hub(pos: BlockPos): Boolean =
                    if (pos == proposal && proposed != null) {
                        proposed == CableNode.SWITCH
                    } else {
                        level.hasChunkAt(pos) && level.getBlockState(pos).block is NetworkSwitchBlock
                    }
                Direction.entries.mapNotNull { face ->
                    val other = position.relative(face).immutable()
                    other.takeIf { face in NetworkSwitchBlock.FACES || (!hub(position) && !hub(other)) }
                }
            },
        ).inspectWiring(start)
}
