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
import net.minecraft.world.item.Items
import net.neoforged.neoforge.capabilities.Capabilities
import net.neoforged.neoforge.transfer.item.ItemResource
import net.neoforged.neoforge.transfer.transaction.Transaction

internal fun feedCoal(
    world: ServerLevel,
    pos: BlockPos,
) {
    val handler = checkNotNull(world.getCapability(Capabilities.Item.BLOCK, pos, Direction.UP))
    Transaction.openRoot().use {
        check(handler.insert(0, ItemResource.of(Items.COAL), 1, it) == 1)
        it.commit()
    }
}

internal fun pull(
    world: ServerLevel,
    pos: BlockPos,
    amount: Int,
    simulate: Boolean,
): Int {
    val port = checkNotNull(world.getCapability(Capabilities.Energy.BLOCK, pos, Direction.DOWN))
    return Transaction.openRoot().use {
        val sent = port.extract(amount, it)
        if (!simulate) it.commit()
        sent
    }
}
