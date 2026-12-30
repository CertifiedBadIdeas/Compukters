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
import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.ContainerHelper
import net.minecraft.world.Containers
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.HorizontalDirectionalBlock
import net.minecraft.world.level.block.state.BlockBehaviour
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.material.PushReaction
import net.minecraft.world.level.storage.ValueInput
import net.minecraft.world.level.storage.ValueOutput
import ru.lazyhat.compukters.minecraft.network.EthernetStorage

// 1.21 delegates slot highlighting to the screen. 26.1 draws a fixed 16x16 overlay.
internal const val USE_SLOT_HIGHLIGHT = false

internal typealias ClickType = net.minecraft.world.inventory.ContainerInput

internal fun withinReach(
    player: Player,
    pos: BlockPos,
) = player.isWithinBlockInteractionRange(pos, 4.0)

internal fun assemblyMessage(
    player: Player,
    hint: Component,
) = player.sendOverlayMessage(hint)

abstract class AssemblyBlockBase(
    chassis: Chassis,
) : HorizontalDirectionalBlock(
        BlockBehaviour.Properties
            .of()
            .strength(1.5f)
            .noOcclusion()
            .pushReaction(PushReaction.BLOCK)
            .setId(ResourceKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath(MOD, chassis.name.lowercase()))),
    ) {
    protected fun clickResult(
        @Suppress("UNUSED_PARAMETER") level: Level,
    ) = InteractionResult.SUCCESS
}

class AssemblyEntity(
    pos: BlockPos,
    state: BlockState,
) : AssemblyStorage(pos, state) {
    override fun preRemoveSideEffects(
        pos: BlockPos,
        state: BlockState,
    ) {
        super.preRemoveSideEffects(pos, state)
        val world = level as? ServerLevel ?: return
        EthernetStorage.get(world).detach(blockPos)
        retire()
        Containers.dropContents(world, blockPos, chassis)
    }

    override fun saveAdditional(output: ValueOutput) {
        super.saveAdditional(output)
        savedConfiguration?.let { output.putString("Configuration", it) }
        output.putInt("Energy", energy.stored)
        output.putInt("EnergyFraction", energy.fraction)
        output.putBoolean("Powered", powered)
        output.putInt("CpuCelsius", celsius)
        output.putInt("CpuPercent", cpuPercent)
        output.putBoolean("Overheated", overheated)
        ContainerHelper.saveAllItems(output.child("Components"), chassis.items)
    }

    override fun loadAdditional(input: ValueInput) {
        super.loadAdditional(input)
        val temperature = input.getIntOr("CpuCelsius", CpuHeat.AMBIENT)
        val percent = input.getIntOr("CpuPercent", 100)
        val tripped = input.getBooleanOr("Overheated", false)
        val running = input.getBooleanOr("Powered", false)
        if (level?.isClientSide == true && input.getInt("Signals").isPresent) {
            restorePanel(temperature, percent, tripped, running, input.getIntOr("Signals", 0), input.getLongOr("TestUntil", 0L))
            return
        }
        energy.restore(input.getIntOr("Energy", 0), input.getIntOr("EnergyFraction", 0))
        chassis.items.clear()
        ContainerHelper.loadAllItems(input.childOrEmpty("Components"), chassis.items)
        restore(temperature, percent, tripped, running, input.getStringOr("Configuration", ""))
    }
}

internal fun volumeText(
    tag: net.minecraft.nbt.CompoundTag,
    key: String,
) = tag.getStringOr(key, "")
