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

@file:Suppress("ktlint:standard:filename")

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.world.ContainerHelper
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import ru.lazyhat.compukters.lang.runtime.vm.RedstoneWire

open class ComputerBlockEntity internal constructor(
    type: BlockEntityType<*>,
    position: BlockPos,
    blockState: BlockState,
    carrierFactory: ComputerCarrierFactory,
    identity: ComputerIdentityStorage = ComputerIdentityStorage(),
    filesystemContextSource: ComputerFileSystemContextSource? = null,
) : ComputerHousingBlockEntity(type, position, blockState, carrierFactory, identity, filesystemContextSource) {
    constructor(
        type: BlockEntityType<*>,
        position: BlockPos,
        blockState: BlockState,
    ) : this(type, position, blockState, RuntimeComputerCarrierFactory)

    constructor(
        type: BlockEntityType<*>,
        position: BlockPos,
        blockState: BlockState,
        filesystemContextSource: ComputerFileSystemContextSource,
    ) : this(type, position, blockState, RuntimeComputerCarrierFactory, filesystemContextSource = filesystemContextSource)

    internal override fun notifyOutputNeighbor(direction: net.minecraft.core.Direction) {
        (level as? net.minecraft.server.level.ServerLevel)?.neighborChanged(blockPos.relative(direction), blockState.block, blockPos)
    }

    internal fun loadDroneState(
        registries: HolderLookup.Provider,
        data: CompoundTag,
    ) {
        loadAdditional(data, registries)
    }

    override fun loadAdditional(
        tag: CompoundTag,
        registries: HolderLookup.Provider,
    ) {
        super.loadAdditional(tag, registries)
        computer.cargo?.let {
            it.items.clear()
            ContainerHelper.loadAllItems(tag, it.items, registries)
        }
        computer.closeCarrier()
        val payload = tag.takeIf { it.contains(ROOT_KEY) }?.getCompound(ROOT_KEY)
        computer.cargo?.experience?.load(payload?.getInt(DroneExperience.KEY) ?: 0)
        computer.identity.load(payload)
        computer.committedRedstoneOutput =
            payload
                ?.getInt(REDSTONE_OUTPUT_KEY)
                ?.let { packed -> runCatching { RedstoneWire.requireOutputRegister(packed) }.getOrDefault(0) }
                ?: 0
        computer.resumeExpected = payload?.getBoolean(RESUME_EXPECTED_KEY) ?: false
        computer.powerOffReason = payload?.getString(POWER_OFF_KEY)?.takeIf { it == "halted" || it == "shutdown" }
        computer.loaded()
    }

    override fun saveAdditional(
        tag: CompoundTag,
        registries: HolderLookup.Provider,
    ) {
        super.saveAdditional(tag, registries)
        computer.cargo?.let { ContainerHelper.saveAllItems(tag, it.items, registries) }
        val payload = CompoundTag()
        computer.identity.save(payload)
        computer.cargo?.experience?.let { payload.putInt(DroneExperience.KEY, it.points) }
        payload.putInt(REDSTONE_OUTPUT_KEY, computer.committedRedstoneOutput)
        payload.putBoolean(RESUME_EXPECTED_KEY, computer.resumeExpected)
        computer.powerOffReason?.let { payload.putString(POWER_OFF_KEY, it) }
        tag.put(ROOT_KEY, payload)
    }

    private companion object {
        const val ROOT_KEY = "compukters"
        const val POWER_OFF_KEY = "powerOffReason"
        const val RESUME_EXPECTED_KEY = "resumeExpected"
        const val REDSTONE_OUTPUT_KEY = "redstoneOutput"
    }
}
