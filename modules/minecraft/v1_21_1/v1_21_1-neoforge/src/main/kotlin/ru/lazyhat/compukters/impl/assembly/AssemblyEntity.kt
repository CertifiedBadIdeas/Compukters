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
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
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
import ru.lazyhat.compukters.minecraft.network.EthernetStorage

// 1.21 delegates slot highlighting to the screen. 26.1 draws a fixed 16x16 overlay.
internal const val USE_SLOT_HIGHLIGHT = true

internal typealias ClickType = net.minecraft.world.inventory.ClickType

internal fun withinReach(
    player: Player,
    pos: BlockPos,
) = player.canInteractWithBlock(pos, 4.0)

internal fun assemblyMessage(
    player: Player,
    hint: Component,
) = player.displayClientMessage(hint, true)

abstract class AssemblyBlockBase(
    @Suppress("UNUSED_PARAMETER") chassis: Chassis,
) : HorizontalDirectionalBlock(
        BlockBehaviour.Properties
            .of()
            .strength(1.5f)
            .noOcclusion()
            .pushReaction(PushReaction.BLOCK),
    ) {
    protected fun clickResult(level: Level) = InteractionResult.sidedSuccess(level.isClientSide)

    override fun onRemove(
        state: BlockState,
        level: Level,
        pos: BlockPos,
        next: BlockState,
        moving: Boolean,
    ) {
        if (level is ServerLevel && state.block !== next.block) {
            EthernetStorage.get(level).detach(pos)
            (level.getBlockEntity(pos) as? AssemblyEntity)?.let {
                it.retire()
                Containers.dropContents(level, pos, it.chassis)
            }
        }
        super.onRemove(state, level, pos, next, moving)
    }
}

class AssemblyEntity(
    pos: BlockPos,
    state: BlockState,
) : AssemblyStorage(pos, state) {
    override fun saveAdditional(
        tag: CompoundTag,
        registries: HolderLookup.Provider,
    ) {
        super.saveAdditional(tag, registries)
        savedConfiguration?.let { tag.putString("Configuration", it) }
        tag.putInt("Energy", energy.stored)
        tag.putInt("EnergyFraction", energy.fraction)
        tag.putBoolean("Powered", powered)
        tag.putInt("CpuCelsius", celsius)
        tag.putInt("CpuPercent", cpuPercent)
        tag.putBoolean("Overheated", overheated)
        tag.put("Components", ContainerHelper.saveAllItems(CompoundTag(), chassis.items, registries))
    }

    override fun loadAdditional(
        tag: CompoundTag,
        registries: HolderLookup.Provider,
    ) {
        super.loadAdditional(tag, registries)
        val temperature = tag.getInt("CpuCelsius")
        val percent = tag.getInt("CpuPercent")
        val tripped = tag.getBoolean("Overheated")
        val running = tag.getBoolean("Powered")
        if (level?.isClientSide == true && tag.contains("Signals")) {
            restorePanel(temperature, percent, tripped, running, tag.getInt("Signals"), tag.getLong("TestUntil"))
            return
        }
        energy.restore(tag.getInt("Energy"), tag.getInt("EnergyFraction"))
        chassis.items.clear()
        ContainerHelper.loadAllItems(tag.getCompound("Components"), chassis.items, registries)
        restore(temperature, percent, tripped, running, tag.getString("Configuration"))
    }
}

internal fun volumeText(
    tag: net.minecraft.nbt.CompoundTag,
    key: String,
) = tag.getString(key)
