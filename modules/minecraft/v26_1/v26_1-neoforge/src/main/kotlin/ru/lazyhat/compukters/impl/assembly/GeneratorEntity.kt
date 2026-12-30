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
import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.ContainerHelper
import net.minecraft.world.Containers
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.RecipeType
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.HorizontalDirectionalBlock
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.PushReaction
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import net.neoforged.neoforge.capabilities.Capabilities
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent
import net.neoforged.neoforge.transfer.energy.EnergyHandler
import net.neoforged.neoforge.transfer.item.VanillaContainerWrapper
import net.neoforged.neoforge.transfer.transaction.SnapshotJournal
import net.neoforged.neoforge.transfer.transaction.Transaction
import net.neoforged.neoforge.transfer.transaction.TransactionContext
import ru.lazyhat.compukters.impl.config.CompuktersServerConfig

internal fun generatorEntityType(): BlockEntityType<GeneratorEntity> = BlockEntityType(::GeneratorEntity, false, Assembly.generator)

internal fun registerPower(event: RegisterCapabilitiesEvent) {
    event.registerBlockEntity(Capabilities.Energy.BLOCK, Assembly.entityType) { entity, _ -> entity.port }
    event.registerBlockEntity(Capabilities.Energy.BLOCK, Assembly.generatorType) { entity, _ -> entity.port }
    event.registerBlockEntity(Capabilities.Item.BLOCK, Assembly.generatorType) { entity, _ -> VanillaContainerWrapper.of(entity.fuel) }
}

internal fun burnTime(
    stack: ItemStack,
    level: Level?,
): Int {
    if (level == null) return 0
    return stack.getBurnTime(RecipeType.SMELTING, level.fuelValues())
}

internal fun fuelRemainder(stack: ItemStack) = stack.craftingRemainder?.create() ?: ItemStack.EMPTY

internal fun deliver(
    world: ServerLevel,
    pos: BlockPos,
    face: Direction,
    amount: Int,
): Int {
    val target = world.getCapability(Capabilities.Energy.BLOCK, pos, face) ?: return 0
    return Transaction.openRoot().use { transaction ->
        val accepted = target.insert(amount, transaction)
        transaction.commit()
        accepted
    }
}

internal class PowerPort(
    private val owner: BlockEntity,
    private val buffer: PowerBuffer,
) : SnapshotJournal<PowerBuffer.Snapshot>(),
    EnergyHandler {
    override fun createSnapshot() = buffer.snapshot()

    override fun revertToSnapshot(snapshot: PowerBuffer.Snapshot) = buffer.rollback(snapshot)

    override fun onRootCommit(originalState: PowerBuffer.Snapshot) {
        owner.level?.blockEntityChanged(owner.blockPos)
    }

    override fun getAmountAsLong() = buffer.stored.toLong()

    override fun getCapacityAsLong() = buffer.capacity.toLong()

    override fun insert(
        amount: Int,
        transaction: TransactionContext,
    ): Int {
        require(amount >= 0)
        if (buffer.output || owner.isRemoved || owner.level !is ServerLevel || buffer.stored == buffer.capacity || amount == 0) return 0
        updateSnapshots(transaction)
        return buffer.add(amount)
    }

    override fun extract(
        amount: Int,
        transaction: TransactionContext,
    ): Int {
        require(amount >= 0)
        val world = owner.level as? ServerLevel ?: return 0
        if (!buffer.output || owner.isRemoved || buffer.stored == 0 || amount == 0) return 0
        updateSnapshots(transaction)
        return buffer.extract(world.gameTime, CompuktersServerConfig.generatorPower(), amount)
    }
}

abstract class GeneratorBase :
    HorizontalDirectionalBlock(
        BlockBehaviour.Properties
            .of()
            .strength(2f)
            .pushReaction(PushReaction.BLOCK)
            .setId(ResourceKey.create(Registries.BLOCK, assemblyId("generator"))),
    )

class GeneratorEntity(
    pos: BlockPos,
    state: BlockState,
) : GeneratorStorage(pos, state) {
    override fun preRemoveSideEffects(
        pos: BlockPos,
        state: BlockState,
    ) {
        super.preRemoveSideEffects(pos, state)
        val world = level as? ServerLevel ?: return
        Containers.dropContents(world, pos, fuel)
    }

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        output.putInt("Energy", energy.stored)
        output.putLong("Remaining", remaining)
        ContainerHelper.saveAllItems(output, fuel.items)
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        energy.restore(input.getIntOr("Energy", 0))
        remaining = input.getLongOr("Remaining", 0L).coerceAtLeast(0)
        fuel.items.clear()
        ContainerHelper.loadAllItems(input, fuel.items)
    }
}
