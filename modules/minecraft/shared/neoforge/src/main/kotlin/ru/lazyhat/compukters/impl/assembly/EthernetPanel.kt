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

package ru.lazyhat.compukters.impl.assembly

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/** A hit on any supporting block resolves to the same device owner and zero-based socket. */
interface EthernetPanel {
    fun socketAt(hit: BlockHitResult): PanelSocket?

    fun socket(
        slot: Int,
        index: Int,
    ): PanelSocket?
}

data class PanelSocket(
    val owner: BlockPos,
    val slot: Int,
    val index: Int,
    val face: Direction,
    val centre: Vec3,
) {
    // The block outline is flat even when the panel is recessed or stands proud.
    fun contains(hit: BlockHitResult): Boolean {
        if (hit.type != HitResult.Type.BLOCK || hit.direction != face) return false
        val across = if (face.axis == Direction.Axis.Z) hit.location.x - centre.x else hit.location.z - centre.z
        val x = if (face == Direction.SOUTH || face == Direction.WEST) across else -across
        return x >= -7.0 / 48 && x < 7.0 / 48 && kotlin.math.abs(hit.location.y - centre.y) <= 6.0 / 48
    }
}
