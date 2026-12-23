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

package ru.lazyhat.compukters.impl.terminal

import net.minecraft.core.registries.Registries
import net.minecraft.world.Container
import net.minecraft.world.SimpleContainer
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.player.Player
import net.minecraft.world.flag.FeatureFlags
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.neoforged.neoforge.registries.DeferredRegister
import ru.lazyhat.compukters.core.MOD_ID
import ru.lazyhat.compukters.core.drone.CargoHost
import ru.lazyhat.compukters.minecraft.computer.DroneEquipment
import java.util.function.Supplier

internal class DroneMenu(
    id: Int,
    inventory: Inventory,
    private val cargo: Container,
    val terminal: TerminalTarget? = null,
) : AbstractContainerMenu(type.get(), id) {
    init {
        for (i in 0 until CargoHost.SIZE) addSlot(Slot(cargo, i, 12 + i % 4 * 22, 38 + i / 4 * 22))
        for (i in DroneEquipment.FIRST until DroneEquipment.END) {
            val module = i - DroneEquipment.FIRST
            addSlot(
                object : Slot(cargo, i, 126 + module % 2 * 26, 38 + module / 2 * 26) {
                    override fun mayPlace(stack: ItemStack) = DroneEquipment.accepts(cargo, stack)

                    override fun getMaxStackSize() = 1
                },
            )
        }
        for (i in 0 until 36) {
            val row = i / 9
            addSlot(Slot(inventory, (i + 9) % 36, 12 + i % 9 * 20, 171 + row * 20 + if (row == 3) 5 else 0))
        }
    }

    override fun stillValid(player: Player) = cargo.stillValid(player)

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
                index < DroneEquipment.END -> moveItemStackTo(stack, DroneEquipment.END, slots.size, true)
                DroneEquipment.accepts(cargo, stack) -> moveItemStackTo(stack, DroneEquipment.FIRST, DroneEquipment.END, false)
                else -> moveItemStackTo(stack, 0, CargoHost.SIZE, false)
            }
        if (!moved) return ItemStack.EMPTY
        if (stack.isEmpty) slot.set(ItemStack.EMPTY) else slot.setChanged()
        slot.onTake(player, stack)
        return before
    }

    companion object {
        val types = DeferredRegister.create(Registries.MENU, MOD_ID)
        val type =
            types.register(
                "drone",
                Supplier {
                    MenuType<DroneMenu>(
                        { id, inventory -> DroneMenu(id, inventory, SimpleContainer(DroneEquipment.END)) },
                        FeatureFlags.DEFAULT_FLAGS,
                    )
                },
            )
    }
}
