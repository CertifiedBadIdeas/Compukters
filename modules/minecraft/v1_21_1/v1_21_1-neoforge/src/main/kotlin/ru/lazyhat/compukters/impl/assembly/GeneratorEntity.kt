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
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.ContainerHelper
import net.minecraft.world.Containers
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.RecipeType
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.HorizontalDirectionalBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.PushReaction
import net.neoforged.neoforge.capabilities.Capabilities
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent
import net.neoforged.neoforge.energy.IEnergyStorage
import net.neoforged.neoforge.items.wrapper.InvWrapper
import ru.lazyhat.compukters.impl.config.CompuktersServerConfig

internal fun generatorEntityType(): BlockEntityType<GeneratorEntity> =
    BlockEntityType.Builder.of(::GeneratorEntity, Assembly.generator).build(null)

internal fun registerPower(event: RegisterCapabilitiesEvent) {
    event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, Assembly.entityType) { entity, _ -> entity.port }
    event.registerBlockEntity(Capabilities.EnergyStorage.BLOCK, Assembly.generatorType) { entity, _ -> entity.port }
    event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, Assembly.generatorType) { entity, _ -> InvWrapper(entity.fuel) }
}

internal fun burnTime(
    stack: ItemStack,
    @Suppress("UNUSED_PARAMETER") level: Level?,
) = stack.getBurnTime(RecipeType.SMELTING)

internal fun fuelRemainder(stack: ItemStack) = stack.craftingRemainingItem

internal fun deliver(
    world: ServerLevel,
    pos: BlockPos,
    face: Direction,
    amount: Int,
): Int = world.getCapability(Capabilities.EnergyStorage.BLOCK, pos, face)?.receiveEnergy(amount, false) ?: 0

internal class PowerPort(
    private val owner: BlockEntity,
    private val buffer: PowerBuffer,
) : IEnergyStorage {
    override fun canReceive() = !buffer.output

    override fun canExtract() = buffer.output

    override fun getEnergyStored() = buffer.stored

    override fun getMaxEnergyStored() = buffer.capacity

    override fun receiveEnergy(
        amount: Int,
        simulate: Boolean,
    ): Int {
        if (!canReceive() || owner.isRemoved || owner.level !is ServerLevel) return 0
        val received = buffer.add(amount, simulate)
        if (!simulate && received > 0) owner.level?.blockEntityChanged(owner.blockPos)
        return received
    }

    override fun extractEnergy(
        amount: Int,
        simulate: Boolean,
    ): Int {
        val world = owner.level as? ServerLevel ?: return 0
        if (!canExtract() || owner.isRemoved) return 0
        val sent = buffer.extract(world.gameTime, CompuktersServerConfig.generatorPower(), amount, simulate)
        if (!simulate && sent > 0) owner.level?.blockEntityChanged(owner.blockPos)
        return sent
    }
}

abstract class GeneratorBase :
    HorizontalDirectionalBlock(
        BlockBehaviour.Properties
            .of()
            .strength(2f)
            .pushReaction(PushReaction.BLOCK),
    ) {
    override fun onRemove(
        state: BlockState,
        level: Level,
        pos: BlockPos,
        next: BlockState,
        moving: Boolean,
    ) {
        if (level is ServerLevel && state.block !== next.block) {
            (level.getBlockEntity(pos) as? GeneratorEntity)?.let { Containers.dropContents(level, pos, it.fuel) }
        }
        super.onRemove(state, level, pos, next, moving)
    }
}

class GeneratorEntity(
    pos: BlockPos,
    state: BlockState,
) : GeneratorStorage(pos, state) {
    override fun saveAdditional(
        tag: CompoundTag,
        registries: HolderLookup.Provider,
    ) {
        super.saveAdditional(tag, registries)
        tag.putInt("Energy", energy.stored)
        tag.putLong("Remaining", remaining)
        ContainerHelper.saveAllItems(tag, fuel.items, registries)
    }

    override fun loadAdditional(
        tag: CompoundTag,
        registries: HolderLookup.Provider,
    ) {
        super.loadAdditional(tag, registries)
        energy.restore(tag.getInt("Energy"))
        remaining = tag.getLong("Remaining").coerceAtLeast(0)
        fuel.items.clear()
        ContainerHelper.loadAllItems(tag, fuel.items, registries)
    }
}
