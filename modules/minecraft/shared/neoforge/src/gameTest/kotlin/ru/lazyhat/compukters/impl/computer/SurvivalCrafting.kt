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
import net.minecraft.world.item.crafting.CraftingInput
import net.minecraft.world.item.crafting.RecipeType

internal class SurvivalCrafting(
    private val helper: GameTestHelper,
) {
    private val player = helper.makeMockServerPlayerInLevel()
    private val level = helper.level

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
}
