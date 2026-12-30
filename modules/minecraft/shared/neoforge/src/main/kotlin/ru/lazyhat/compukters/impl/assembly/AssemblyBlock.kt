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
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.util.RandomSource
import net.minecraft.util.StringRepresentable
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.context.BlockPlaceContext
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityTicker
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.StateDefinition
import net.minecraft.world.level.block.state.properties.EnumProperty
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.shapes.CollisionContext
import ru.lazyhat.compukters.impl.terminal.TerminalNetwork
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock.Companion.FACING

enum class Faceplate(
    val columns: Int = 1,
    val rows: Int = 1,
) : StringRepresentable {
    BLANK,
    LAN,
    RADIO,
    DUAL(2, 1),
    QUAD(2, 2),
    ;

    override fun getSerializedName() = name.lowercase()

    companion object {
        fun of(stack: ItemStack) =
            when {
                Part.LAN.matches(stack) -> LAN
                Part.RADIO.matches(stack) -> RADIO
                Part.DUAL.matches(stack) -> DUAL
                Part.QUAD.matches(stack) -> QUAD
                else -> BLANK
            }
    }
}

open class AssemblyBlock(
    val model: Chassis,
) : AssemblyBlockBase(model),
    EntityBlock {
    companion object {
        val LEFT = EnumProperty.create("left", Faceplate::class.java) { it.rows == 1 }
        val RIGHT = EnumProperty.create("right", Faceplate::class.java) { it.columns == 1 }
    }

    private val bounds = box(0.0, 0.0, 0.0, 16.0, model.height.toDouble(), 16.0)

    init {
        registerDefaultState(
            defaultBlockState()
                .setValue(FACING, net.minecraft.core.Direction.NORTH)
                .setValue(LEFT, Faceplate.BLANK)
                .setValue(RIGHT, Faceplate.BLANK),
        )
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        builder.add(FACING, LEFT, RIGHT)
    }

    override fun getStateForPlacement(context: BlockPlaceContext) =
        defaultBlockState().setValue(FACING, context.horizontalDirection.opposite)

    override fun getShape(
        state: BlockState,
        level: BlockGetter,
        pos: BlockPos,
        context: CollisionContext,
    ) = bounds

    override fun codec(): com.mojang.serialization.MapCodec<out AssemblyBlock> = simpleCodec { AssemblyBlock(model) }

    override fun newBlockEntity(
        pos: BlockPos,
        state: BlockState,
    ) = AssemblyEntity(pos, state)

    override fun <T : BlockEntity> getTicker(
        level: Level,
        state: BlockState,
        type: BlockEntityType<T>,
    ): BlockEntityTicker<T>? {
        if (level.isClientSide || type !== Assembly.entityType) return null
        return BlockEntityTicker { _, _, _, entity -> (entity as AssemblyEntity).tickMachine() }
    }

    override fun useWithoutItem(
        state: BlockState,
        level: Level,
        pos: BlockPos,
        player: Player,
        hit: BlockHitResult,
    ): InteractionResult {
        if (!level.isClientSide) {
            (level.getBlockEntity(pos) as? AssemblyEntity)?.let { entity ->
                if (!player.isShiftKeyDown && hitsPower(state.getValue(FACING), pos, hit)) {
                    if (!entity.powered && (model.missing(entity.chassis) != null || entity.bootNotice != BootNotice.READY)) {
                        player.openMenu(entity)
                    } else {
                        entity.togglePower(player)
                    }
                } else if (entity.powered && !player.isShiftKeyDown && player is ServerPlayer) {
                    TerminalNetwork.open(player, entity)
                } else {
                    player.openMenu(entity)
                }
            }
        }
        return clickResult(level)
    }

    fun hitsPower(
        front: Direction,
        pos: BlockPos,
        hit: BlockHitResult,
    ): Boolean {
        if (hit.direction != front) return false
        val point = hit.location
        val u =
            when (front) {
                Direction.SOUTH -> point.x - pos.x
                Direction.NORTH -> 1 - (point.x - pos.x)
                Direction.EAST -> 1 - (point.z - pos.z)
                Direction.WEST -> point.z - pos.z
                else -> return false
            }
        val v = point.y - pos.y
        return u >= 7 / 32.0 && u < 16 / 32.0 && v >= 2 / 32.0 && v < 11 / 32.0
    }

    override fun tick(
        state: BlockState,
        level: ServerLevel,
        pos: BlockPos,
        random: RandomSource,
    ) {
        (level.getBlockEntity(pos) as? AssemblyEntity)?.thermalTick()
    }
}

// Only Desktop needs a second row of physical ports.
class DesktopBlock : AssemblyBlock(Chassis.DESKTOP) {
    init {
        registerDefaultState(defaultBlockState().setValue(TOP_LEFT, Faceplate.BLANK).setValue(TOP_RIGHT, Faceplate.BLANK))
    }

    companion object {
        val TOP_LEFT = EnumProperty.create("top_left", Faceplate::class.java)
        val TOP_RIGHT = EnumProperty.create("top_right", Faceplate::class.java) { it.columns == 1 }
    }

    override fun createBlockStateDefinition(builder: StateDefinition.Builder<Block, BlockState>) {
        super.createBlockStateDefinition(builder)
        builder.add(TOP_LEFT, TOP_RIGHT)
    }

    override fun codec() = simpleCodec { DesktopBlock() }
}
