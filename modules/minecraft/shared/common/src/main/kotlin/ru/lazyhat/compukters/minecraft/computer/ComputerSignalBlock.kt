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
import net.minecraft.core.Direction
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Mirror
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import ru.lazyhat.compukters.lang.runtime.vm.RedstoneWire
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock.Companion.FACING

// All computer housings have independent faces. Strong inputs must never pass through the case.
abstract class ComputerSignalBlock(
    properties: BlockBehaviour.Properties,
) : ComputerNeighborBlock(properties.isRedstoneConductor { _, _, _ -> false }) {
    override fun rotate(
        blockState: BlockState,
        rotation: Rotation,
    ): BlockState = blockState.setValue(FACING, rotateComputerFacing(blockState.getValue(FACING), rotation))

    override fun mirror(
        blockState: BlockState,
        mirror: Mirror,
    ): BlockState = blockState.setValue(FACING, mirrorComputerFacing(blockState.getValue(FACING), mirror))

    override fun onPlace(
        state: BlockState,
        level: Level,
        position: BlockPos,
        oldState: BlockState,
        movedByPiston: Boolean,
    ) {
        super.onPlace(state, level, position, oldState, movedByPiston)
        if (level.isClientSide || oldState.block !== this || oldState.getValue(FACING) == state.getValue(FACING)) return
        val housing = level.getBlockEntity(position) as? ComputerHousingBlockEntity ?: return
        housing.markRedstoneInputDirty()
        Direction.entries.forEach(housing::notifyOutputNeighbor)
    }

    override fun isSignalSource(state: BlockState): Boolean = true

    override fun getSignal(
        state: BlockState,
        level: BlockGetter,
        position: BlockPos,
        direction: Direction,
    ): Int =
        ((level.getBlockEntity(position) as? ComputerHousingBlockEntity)?.redstoneOutput(direction.opposite) ?: 0) and
            RedstoneWire.SIGNAL_MASK

    override fun getDirectSignal(
        state: BlockState,
        level: BlockGetter,
        position: BlockPos,
        direction: Direction,
    ): Int {
        val output = (level.getBlockEntity(position) as? ComputerHousingBlockEntity)?.redstoneOutput(direction.opposite) ?: 0
        return if (output and RedstoneWire.DIRECT_MASK != 0) output and RedstoneWire.SIGNAL_MASK else 0
    }
}

internal fun rotateComputerFacing(
    facing: Direction,
    rotation: Rotation,
): Direction = rotation.rotate(facing)

internal fun mirrorComputerFacing(
    facing: Direction,
    mirror: Mirror,
): Direction = mirror.getRotation(facing).rotate(facing)
