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
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.IntegerProperty
import ru.lazyhat.compukters.core.network.CableNode

class NetworkSwitchBlock(
    properties: BlockBehaviour.Properties,
) : Block(properties) {
    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        for (port in PORTS) builder.add(port)
    }

    override fun getStateForPlacement(context: BlockPlaceContext): BlockState? =
        if (ComputerCableLinks.allowPlacement(context, CableNode.SWITCH)) defaultBlockState() else null

    override fun onPlace(
        state: BlockState,
        level: Level,
        position: BlockPos,
        oldState: BlockState,
        movedByPiston: Boolean,
    ) {
        super.onPlace(state, level, position, oldState, movedByPiston)
        ComputerCableLinks.invalidate(level)
        if (oldState.block !== state.block) ComputerCableMessages.changed(level, position, true)
    }

    override fun onRemove(
        state: BlockState,
        level: Level,
        position: BlockPos,
        newState: BlockState,
        movedByPiston: Boolean,
    ) {
        super.onRemove(state, level, position, newState, movedByPiston)
        if (level is net.minecraft.server.level.ServerLevel &&
            newState.block !== state.block
        ) {
            ru.lazyhat.compukters.minecraft.network.EthernetStorage
                .get(level)
                .detach(position)
        }
        ComputerCableLinks.invalidate(level)
        if (newState.block !== state.block) ComputerCableMessages.changed(level, position, true)
    }

    companion object {
        val FACES = listOf(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST)
        val PORTS = FACES.map { IntegerProperty.create(it.serializedName, 0, 2) }
    }
}
