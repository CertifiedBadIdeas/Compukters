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

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.lang.runtime.vm.RadioPosition
import kotlin.math.floor

/** A drone changes its block position. A moving construction changes the projection of that block. */
internal class RadioAntenna(
    private val world: Long,
    position: BlockPos,
    private val project: (Vec3) -> Vec3?,
) {
    private var center = Vec3.atCenterOf(position)
    private var last: RadioPosition? = null

    fun move(position: BlockPos) {
        center = Vec3.atCenterOf(position)
    }

    fun sample(): RadioPosition? {
        val point = project(center) ?: return null
        val x = floor(point.x).toInt()
        val y = floor(point.y).toInt()
        val z = floor(point.z).toInt()
        val previous = last
        if (previous != null && previous.x == x && previous.y == y && previous.z == z) return previous
        return RadioPosition(world, x, y, z).also { last = it }
    }
}
