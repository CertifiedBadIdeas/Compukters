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

import net.minecraft.advancements.CriteriaTriggers
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.crafting.CraftingInput
import net.minecraft.world.item.crafting.RecipeType
import ru.lazyhat.compukters.impl.assembly.Assembly
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.CraftingComponent
import ru.lazyhat.compukters.impl.assembly.Part

internal fun craftNettopKit(helper: GameTestHelper): ItemStack {
    val player = helper.makeMockServerPlayerInLevel()
    val level = helper.level

    fun discover(stack: ItemStack) {
        player.inventory.setItem(0, stack)
        CriteriaTriggers.INVENTORY_CHANGED.trigger(player, player.inventory, stack)
    }

    fun craft(
        output: Item,
        vararg cells: Item?,
        count: Int = 1,
        width: Int = 3,
    ): ItemStack {
        val input = CraftingInput.of(width, cells.size / width, cells.map { if (it == null) ItemStack.EMPTY else ItemStack(it) })
        val recipe =
            level.server.recipeManager.getRecipeFor(RecipeType.CRAFTING, input, level).orElseThrow {
                IllegalStateException("Missing crafting recipe for $output")
            }
        check(player.recipeBook.contains(recipe.id())) { "Recipe for $output was not unlocked" }
        val stack = recipe.value().craftForTest(input, helper)
        check(stack.item == output && stack.count == count)
        return stack
    }

    val dust = Items.REDSTONE
    val slab = Items.SMOOTH_STONE_SLAB
    val torch = Items.REDSTONE_TORCH
    val copper = Items.COPPER_INGOT
    val iron = Items.IRON_INGOT
    discover(ItemStack(dust))
    craft(Assembly.generator.asItem(), null, iron, null, copper, Items.FURNACE, copper, null, dust, null)
    val board = craft(CraftingComponent.LOGIC_BOARD.item, dust, null, dust, slab, slab, slab)
    val cpu = craft(CraftingComponent.PROCESSOR.item, null, torch, null, Items.REPEATER, copper, Items.REPEATER, null, dust, null)
    val transmitter = craft(CraftingComponent.TRANSMITTER.item, null, Items.LIGHTNING_ROD, null, copper, copper, copper, null, dust, null)
    val pcb = craft(CraftingComponent.PCB.item, copper, dust, copper, null, Items.GLASS, null, count = 2)
    discover(pcb)
    val gold = Items.GOLD_INGOT
    val ic = craft(CraftingComponent.IC.item, gold, Items.LAPIS_LAZULI, gold, dust, pcb.item, dust, count = 2)
    discover(transmitter)
    craft(Part.RADIO.item, transmitter.item, ic.item, pcb.item, width = 1)
    val memory = craft(CraftingComponent.MEMORY_CHIP.item, torch, dust, torch, slab, slab, slab, count = 2)
    discover(memory)
    val chip = memory.item
    craft(Chassis.NETTOP.block.asItem(), iron, transmitter.item, iron, copper, cpu.item, copper, chip, board.item, chip)
    return craft(Part.STORAGE_I.item, chip, iron, chip, null, copper, null, chip, iron, chip)
}
