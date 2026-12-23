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

import net.minecraft.SharedConstants
import net.minecraft.core.BlockPos
import net.minecraft.server.Bootstrap
import net.minecraft.world.level.block.Blocks
import kotlin.test.Test
import kotlin.test.assertEquals

class RadioObstaclesTest {
    init {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
    }

    private val cache = RadioObstacles()
    private val air = Blocks.AIR.defaultBlockState()
    private val stone = Blocks.STONE.defaultBlockState()

    private fun drain() =
        buildList {
            cache.drain { x, y, z, kind -> add(BlockPos(x, y, z) to kind) }
        }

    @Test
    fun onlyObservedMaterialChangesAreCoalesced() {
        val p = BlockPos(-1, -17, 15)
        cache.watch(p)
        cache.changed(p.west(), air, stone)
        cache.changed(p, stone, Blocks.ANDESITE.defaultBlockState())
        assertEquals(emptyList(), drain())
        cache.changed(p, air, stone)
        cache.changed(p, stone, Blocks.WATER.defaultBlockState())
        assertEquals(listOf(p to 3), drain())
        repeat(220) { drain() }
        cache.changed(p, air, stone)
        assertEquals(emptyList(), drain())
    }

    @Test
    fun overflowingEditsInvalidateTheDimensionOnce() {
        repeat(2049) {
            val p = BlockPos(it, 0, 0)
            cache.watch(p)
            cache.changed(p, air, stone)
        }
        assertEquals(listOf(BlockPos.ZERO to 5), drain())
        assertEquals(emptyList(), drain())
    }
}
