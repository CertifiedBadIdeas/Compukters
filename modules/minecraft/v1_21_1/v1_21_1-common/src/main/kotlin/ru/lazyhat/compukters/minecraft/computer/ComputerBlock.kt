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
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityTicker
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.shapes.CollisionContext
import net.minecraft.world.phys.shapes.VoxelShape
import ru.lazyhat.compukters.minecraft.network.EthernetPort
import java.util.function.Supplier

abstract class ComputerNeighborBlock(
    properties: BlockBehaviour.Properties,
) : Block(properties) {
    override fun neighborChanged(
        state: BlockState,
        level: Level,
        position: BlockPos,
        block: Block,
        neighborPosition: BlockPos,
        movedByPiston: Boolean,
    ) {
        super.neighborChanged(state, level, position, block, neighborPosition, movedByPiston)
        val direction =
            Direction.fromDelta(
                neighborPosition.x - position.x,
                neighborPosition.y - position.y,
                neighborPosition.z - position.z,
            )
        (level.getBlockEntity(position) as? ComputerHousingBlockEntity)?.markRedstoneInputDirty(direction)
    }
}

open class ComputerBlock(
    properties: BlockBehaviour.Properties,
    private val factory: (BlockPos, BlockState) -> ComputerBlockEntity,
    private val blockEntityType: Supplier<out BlockEntityType<out ComputerBlockEntity>>,
    private val terminalOpener: (ServerPlayer, ComputerBlockEntity) -> Unit,
    internal val mobile: Boolean = false,
) : ComputerSignalBlock(properties),
    EntityBlock {
    init {
        registerDefaultState(stateDefinition.any().setValue(FACING, COMPUTER_DEFAULT_FACING))
    }

    override fun getShape(
        state: BlockState,
        level: BlockGetter,
        position: BlockPos,
        context: CollisionContext,
    ): VoxelShape = if (mobile) DroneShape.forFacing(state.getValue(FACING)) else super.getShape(state, level, position, context)

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(FACING)
        for (port in EthernetPort.COMPUTER) builder.add(port.indicator)
    }

    override fun getStateForPlacement(context: BlockPlaceContext): BlockState =
        defaultBlockState().setValue(FACING, placementFacing(context.horizontalDirection))

    override fun newBlockEntity(
        position: BlockPos,
        blockState: BlockState,
    ): ComputerBlockEntity = factory(position, blockState)

    override fun <T : BlockEntity> getTicker(
        level: Level,
        blockState: BlockState,
        actualType: BlockEntityType<T>,
    ): BlockEntityTicker<T>? = computerTickerFor(level.isClientSide, actualType, blockEntityType.get())

    override fun useWithoutItem(
        blockState: BlockState,
        level: Level,
        position: BlockPos,
        player: Player,
        hitResult: BlockHitResult,
    ): InteractionResult {
        if (level.isClientSide) return InteractionResult.SUCCESS
        val serverPlayer = player as? ServerPlayer ?: return InteractionResult.PASS
        val entity = level.getBlockEntity(position) as? ComputerBlockEntity ?: return InteractionResult.PASS
        terminalOpener(serverPlayer, entity)
        return InteractionResult.SUCCESS
    }

    override fun onRemove(
        state: BlockState,
        level: Level,
        position: BlockPos,
        newState: BlockState,
        movedByPiston: Boolean,
    ) {
        if (this is DroneBlock && level is net.minecraft.server.level.ServerLevel && newState.block !== state.block) {
            val entity = level.getBlockEntity(position) as? ComputerBlockEntity
            if (entity?.enteringDock != true) entity?.computer?.cargo?.let { dropCargo(level, position, it) }
        }
        super.onRemove(state, level, position, newState, movedByPiston)
        if (level is net.minecraft.server.level.ServerLevel &&
            newState.block !== state.block
        ) {
            ru.lazyhat.compukters.minecraft.network.EthernetStorage
                .get(level)
                .detach(position)
        }
    }

    override fun playerWillDestroy(
        level: Level,
        position: BlockPos,
        blockState: BlockState,
        player: Player,
    ): BlockState {
        if (!level.isClientSide) {
            (level.getBlockEntity(position) as? ComputerBlockEntity)?.destroyFileSystem()
        }
        return super.playerWillDestroy(level, position, blockState, player)
    }

    companion object {
        val FACING = BlockStateProperties.HORIZONTAL_FACING
    }
}

internal fun placementFacing(playerFacing: Direction): Direction {
    require(playerFacing.axis.isHorizontal) { "computer placement facing must be horizontal" }
    return playerFacing.opposite
}

internal val COMPUTER_DEFAULT_FACING: Direction = Direction.NORTH

internal fun <T : BlockEntity> computerTickerFor(
    isClientSide: Boolean,
    actualType: BlockEntityType<T>,
    expectedType: BlockEntityType<out ComputerBlockEntity>,
): BlockEntityTicker<T>? {
    if (isClientSide || actualType !== expectedType) return null
    return BlockEntityTicker { _, _, _, entity -> tickComputerEntity(entity as ComputerBlockEntity) }
}

internal fun tickComputerEntity(entity: ComputerBlockEntity) = entity.serverTick()
