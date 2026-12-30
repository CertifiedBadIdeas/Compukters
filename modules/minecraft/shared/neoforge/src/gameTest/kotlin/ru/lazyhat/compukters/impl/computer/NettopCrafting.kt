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
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.assembly.RedstoneComponent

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
    ): ItemStack {
        val input = CraftingInput.of(3, cells.size / 3, cells.map { if (it == null) ItemStack.EMPTY else ItemStack(it) })
        val recipe =
            level.server.recipeManager.getRecipeFor(RecipeType.CRAFTING, input, level).orElseThrow {
                IllegalStateException("Missing crafting recipe for $output")
            }
        check(player.recipeBook.contains(recipe.id())) { "Recipe for $output was not unlocked" }
        val stack = recipe.value().craftForTest(input, helper)
        check(stack.item == output && stack.count == if (output == RedstoneComponent.MEMORY_CHIP.item) 2 else 1)
        return stack
    }

    val dust = Items.REDSTONE
    val slab = Items.SMOOTH_STONE_SLAB
    val torch = Items.REDSTONE_TORCH
    val copper = Items.COPPER_INGOT
    val iron = Items.IRON_INGOT
    discover(ItemStack(dust))
    craft(Assembly.generator.asItem(), null, iron, null, copper, Items.FURNACE, copper, null, dust, null)
    val board = craft(RedstoneComponent.LOGIC_BOARD.item, dust, null, dust, slab, slab, slab)
    val cpu = craft(RedstoneComponent.PROCESSOR.item, null, torch, null, Items.REPEATER, copper, Items.REPEATER, null, dust, null)
    val transmitter = craft(RedstoneComponent.TRANSMITTER.item, null, Items.LIGHTNING_ROD, null, copper, copper, copper, null, dust, null)
    val memory = craft(RedstoneComponent.MEMORY_CHIP.item, torch, dust, torch, slab, slab, slab)
    discover(transmitter)
    craft(Part.RADIO.item, null, transmitter.item, null, iron, board.item, iron)
    discover(memory)
    val chip = memory.item
    craft(Chassis.NETTOP.block.asItem(), iron, transmitter.item, iron, copper, cpu.item, copper, chip, board.item, chip)
    return craft(Part.STORAGE_I.item, chip, iron, chip, null, copper, null, chip, iron, chip)
}
