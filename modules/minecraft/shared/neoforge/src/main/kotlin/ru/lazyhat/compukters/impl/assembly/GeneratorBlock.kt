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
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.InteractionResult
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityTicker
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.BlockHitResult
import ru.lazyhat.compukters.impl.config.CompuktersServerConfig

class GeneratorBlock :
    GeneratorBase(),
    EntityBlock {
    init {
        registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH).setValue(BlockStateProperties.LIT, false))
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(FACING, BlockStateProperties.LIT)
    }

    override fun getStateForPlacement(context: BlockPlaceContext) =
        defaultBlockState().setValue(FACING, context.horizontalDirection.opposite)

    override fun codec(): com.mojang.serialization.MapCodec<out GeneratorBlock> = simpleCodec { GeneratorBlock() }

    override fun newBlockEntity(
        pos: BlockPos,
        state: BlockState,
    ) = GeneratorEntity(pos, state)

    override fun <T : BlockEntity> getTicker(
        level: Level,
        state: BlockState,
        type: BlockEntityType<T>,
    ): BlockEntityTicker<T>? {
        if (level !is ServerLevel || type !== Assembly.generatorType) return null
        return BlockEntityTicker { _, _, _, entity -> (entity as GeneratorEntity).generate(level) }
    }

    override fun useWithoutItem(
        state: BlockState,
        level: Level,
        pos: BlockPos,
        player: Player,
        hit: BlockHitResult,
    ): InteractionResult {
        if (level is ServerLevel) (level.getBlockEntity(pos) as? GeneratorEntity)?.interact(player)
        return InteractionResult.SUCCESS
    }
}

abstract class GeneratorStorage(
    pos: BlockPos,
    state: BlockState,
) : BlockEntity(Assembly.generatorType, pos, state) {
    internal val energy = PowerBuffer(2000, output = true)
    internal val port = PowerPort(this, energy)
    internal var remaining = 0L
    internal val fuel: SimpleContainer =
        object : SimpleContainer(2) {
            override fun setChanged() {
                super.setChanged()
                this@GeneratorStorage.setChanged()
            }

            override fun canPlaceItem(
                slot: Int,
                stack: ItemStack,
            ) = slot == 0 && !isRemoved && burnTime(stack, level) > 0
        }

    internal fun interact(player: Player) {
        val stack = player.mainHandItem
        when {
            player.isShiftKeyDown && stack.isEmpty -> {
                val slot = if (fuel.getItem(1).isEmpty) 0 else 1
                player.inventory.placeItemBackInInventory(fuel.removeItem(slot, Int.MAX_VALUE))
            }

            fuel.canPlaceItem(0, stack) -> {
                val stored = fuel.getItem(0)
                if (stored.isEmpty || ItemStack.isSameItemSameComponents(stored, stack)) {
                    val count = minOf(stack.count, stack.maxStackSize - stored.count)
                    if (count > 0) {
                        fuel.setItem(0, stack.copyWithCount(stored.count + count))
                        stack.consume(count, player)
                    }
                }
            }
        }
        assemblyMessage(
            player,
            Component.translatable("block.$MOD.generator.status", energy.stored, energy.capacity, remaining, fuel.getItem(0).count),
        )
    }

    private fun ignite(): Boolean {
        val stack = fuel.getItem(0)
        if (stack.isEmpty) return false
        val produced = CompuktersServerConfig.generatorYield(burnTime(stack, level))
        if (produced <= 0) return false
        val remainder = fuelRemainder(stack.copyWithCount(1))
        if (!remainder.isEmpty) {
            val result = fuel.getItem(1)
            if (!result.isEmpty && !ItemStack.isSameItemSameComponents(result, remainder)) return false
            if (result.count + remainder.count > remainder.maxStackSize) return false
            fuel.setItem(1, remainder.copyWithCount(result.count + remainder.count))
        }
        fuel.removeItem(0, 1)
        remaining = produced
        return true
    }

    internal fun produce(rate: Int): Boolean {
        if (energy.stored == energy.capacity || (remaining == 0L && !ignite())) return false
        remaining -= energy.add(minOf(rate.toLong(), remaining).toInt())
        level?.blockEntityChanged(blockPos)
        return true
    }

    internal fun generate(world: ServerLevel) {
        val rate = CompuktersServerConfig.generatorPower()
        val active = produce(rate)
        if (active != blockState.getValue(BlockStateProperties.LIT)) {
            world.setBlock(blockPos, blockState.setValue(BlockStateProperties.LIT, active), Block.UPDATE_CLIENTS)
        }
        if (energy.stored == 0) return
        val sides = Direction.entries
        val sent =
            energy.distribute(world.gameTime, rate, sides.size) { index, amount ->
                val side = sides[index]
                val target = blockPos.relative(side)
                if (world.hasChunkAt(target)) deliver(world, target, side.opposite, amount) else 0
            }
        if (!active && sent > 0) world.blockEntityChanged(blockPos)
    }
}
