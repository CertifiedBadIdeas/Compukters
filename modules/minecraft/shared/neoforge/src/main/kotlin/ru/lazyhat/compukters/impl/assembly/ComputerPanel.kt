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
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.Vec3

// The client knows the faceplates through the block state even with the menu closed.
internal fun Chassis.panel(
    pos: BlockPos,
    state: BlockState,
): List<PanelSocket> =
    buildList {
        val back = state.getValue(BlockStateProperties.HORIZONTAL_FACING).opposite

        fun port(
            index: Int,
            x: Double,
            y: Double,
            depth: Double,
        ) {
            val centre =
                Vec3
                    .atBottomCenterOf(pos)
                    .relative(back, depth / 32)
                    .relative(back.counterClockWise, (x - 16) / 32)
                    .add(0.0, y / 32, 0.0)
            add(PanelSocket(pos, 0, index, back, centre))
        }
        port(0, if (this@panel == Chassis.NETTOP) 6.5 else 5.5, 7.0, 16.0)
        val desktop = this@panel == Chassis.DESKTOP
        val top = if (desktop) state.getValue(DesktopBlock.TOP_LEFT) else Faceplate.BLANK
        for (bay in layout.bays.keys) {
            val upper = desktop && bay.row == 0
            val left = if (upper) top else state.getValue(AssemblyBlock.LEFT)
            val plate =
                when {
                    top == Faceplate.QUAD -> top
                    bay.index == 0 || left.columns == 2 -> left
                    upper -> state.getValue(DesktopBlock.TOP_RIGHT)
                    else -> state.getValue(AssemblyBlock.RIGHT)
                }
            if (plate == Faceplate.LAN || plate.columns == 2) {
                val x = if (this@panel == Chassis.NETTOP) 24.5 else 15.5 + 11 * bay.index
                port(portBit(bay).countTrailingZeroBits(), x, if (upper) 17.0 else 7.0, 16.25)
            }
        }
    }
