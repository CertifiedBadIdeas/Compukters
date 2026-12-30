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

import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.DataSlot
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import ru.lazyhat.compukters.impl.config.CompuktersServerConfig

class GeneratorMenu(
    id: Int,
    inventory: Inventory,
    private val host: GeneratorStorage? = null,
) : AbstractContainerMenu(Assembly.generatorMenu, id) {
    private val fuel = host?.fuel ?: SimpleContainer(2)

    private fun sync(read: (GeneratorStorage) -> Int): DataSlot =
        addDataSlot(
            object : DataSlot() {
                private var value = 0

                override fun get() = host?.let(read) ?: value

                override fun set(newValue: Int) {
                    value = newValue
                }
            },
        )

    private val charge = sync { it.energy.stored }
    private val production = sync { it.generated }
    private val limit = sync { CompuktersServerConfig.generatorPower() }
    private val blocked = sync { if (it.blocked) 1 else 0 }

    // Container data can arrive as signed shorts. A single lava bucket already exceeds 65535 FE.
    private val reserve = Array(4) { i -> sync { ((it.remaining ushr (i * 16)) and 0xffffL).toInt() } }

    val stored get() = charge.get()
    val generated get() = production.get()
    val maximum get() = limit.get()
    val remaining: Long
        get() {
            var result = 0L
            for (i in reserve.indices) result = result or ((reserve[i].get().toLong() and 0xffffL) shl (i * 16))
            return result
        }

    internal val status
        get() =
            when {
                blocked.get() != 0 -> "blocked"
                stored == GeneratorStorage.CAPACITY -> "full"
                generated > 0 -> "running"
                remaining > 0L || slots[0].hasItem() -> "ready"
                else -> "empty"
            }

    init {
        addSlot(
            object : Slot(fuel, 0, 13, 39) {
                override fun mayPlace(stack: ItemStack) = burnTime(stack, inventory.player.level()) > 0
            },
        )
        addSlot(
            object : Slot(fuel, 1, 13, 70) {
                override fun mayPlace(stack: ItemStack) = false
            },
        )
        for (i in 0 until 36) {
            addSlot(Slot(inventory, (i + 9) % 36, 5 + i % 9 * 18, 122 + i / 9 * 18 + if (i >= 27) 4 else 0))
        }
    }

    override fun stillValid(player: Player): Boolean {
        val entity = host ?: return true
        return !entity.isRemoved && entity.level === player.level() &&
            entity.level?.getBlockEntity(entity.blockPos) === entity && withinReach(player, entity.blockPos)
    }

    override fun quickMoveStack(
        player: Player,
        index: Int,
    ): ItemStack {
        val slot = slots.getOrNull(index) ?: return ItemStack.EMPTY
        if (!slot.hasItem() || !slot.mayPickup(player)) return ItemStack.EMPTY
        val stack = slot.item
        val before = stack.copy()
        val moved =
            when {
                index < fuel.containerSize -> moveItemStackTo(stack, fuel.containerSize, slots.size, true)
                slots[0].mayPlace(stack) -> moveItemStackTo(stack, 0, 1, false)
                else -> false
            }
        if (!moved) return ItemStack.EMPTY
        if (stack.isEmpty) slot.set(ItemStack.EMPTY) else slot.setChanged()
        slot.onTake(player, stack)
        return before
    }
}
