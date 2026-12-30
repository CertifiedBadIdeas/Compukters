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

package ru.lazyhat.compukters.impl.computer

import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.state.BlockState
import ru.lazyhat.compukters.core.device.runtime.actor.ComputerBootProfile
import ru.lazyhat.compukters.core.device.runtime.actor.CpuProfile
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.fs.NeoForgeWorldFileSystemStores
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.lang.runtime.vm.VmGuestRam
import ru.lazyhat.compukters.minecraft.computer.ArmDriver
import ru.lazyhat.compukters.minecraft.computer.ComputerBlockEntity

class NeoForgeComputerBlockEntity(
    position: BlockPos,
    blockState: BlockState,
) : ComputerBlockEntity(
        CompuktersRegistry.COMPUTER_BLOCK_ENTITY.get(),
        position,
        blockState,
        NeoForgeWorldFileSystemStores.contextSource,
    ) {
    override fun installedProfile(): ComputerBootProfile? =
        if (blockState.block === CompuktersRegistry.COMPUTER.get()) CREATIVE_PROFILE else super.installedProfile()

    override fun createArmDriver(): ArmDriver = NeoForgeArm(trackHousing())

    private companion object {
        val CREATIVE_PROFILE =
            ComputerBootProfile(
                ram = VmGuestRam(4 * 1024 * 1024),
                cpu = CpuProfile(Part.CPU_EXTREME.fuelPerTick),
            )
    }
}
