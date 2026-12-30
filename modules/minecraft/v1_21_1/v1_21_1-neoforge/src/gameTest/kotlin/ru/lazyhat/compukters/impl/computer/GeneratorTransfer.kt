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
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.neoforged.neoforge.capabilities.Capabilities

internal fun feedCoal(
    world: ServerLevel,
    pos: BlockPos,
) {
    val handler = checkNotNull(world.getCapability(Capabilities.ItemHandler.BLOCK, pos, Direction.UP))
    check(handler.insertItem(0, ItemStack(Items.COAL), false).isEmpty)
}

internal fun pull(
    world: ServerLevel,
    pos: BlockPos,
    amount: Int,
    simulate: Boolean,
): Int = checkNotNull(world.getCapability(Capabilities.EnergyStorage.BLOCK, pos, Direction.DOWN)).extractEnergy(amount, simulate)
