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
import net.minecraft.world.level.block.state.properties.IntegerProperty
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

/** Optional block entity contract for a computer with a variable rear panel. Works while powered off. */
interface ComputerEthernetPanel {
    fun ethernetIndex(hit: BlockHitResult): Int?

    /** 0 = disconnected, 1 = linked, 2 = traffic. */
    fun ethernetIndicator(
        index: Int,
        value: Int,
    ) {}

    /** World position of the installed socket on this block, or null for a vacant bay. */
    fun ethernetCentre(index: Int): Vec3?
}

/** RJ45 panel coordinates relative to the centre of its outward face. */
class EthernetPort private constructor(
    val index: Int,
    private val height: Double,
) {
    val indicator = IntegerProperty.create("port$index", 0, 2)
    private val offset = if (index % 2 == 0) -.16 else .16

    fun centre(
        pos: BlockPos,
        face: Direction,
    ): Vec3 {
        val side = face.clockWise
        return Vec3.atCenterOf(pos).add(
            face.stepX * .51 + side.stepX * offset,
            height,
            face.stepZ * .51 + side.stepZ * offset,
        )
    }

    companion object {
        val COMPUTER = List(2) { EthernetPort(it, -.10) }
        val SWITCH = List(4) { EthernetPort(it, if (it < 2) .16 else -.16) }
    }
}
