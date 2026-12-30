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
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry

internal class UpgradeKit(
    val storage: ItemStack,
    val compact: ItemStack,
    val cpu: ItemStack,
    val ram: ItemStack,
    val heatsink: ItemStack,
    val desktop: ItemStack,
    val airCooler: ItemStack,
    val dataDrive: ItemStack,
)

internal fun craftUpgradeKit(helper: GameTestHelper): UpgradeKit {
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
    val glass = Items.GLASS
    craft(CompuktersRegistry.DISPLAY_ITEM.get(), glass, glass, glass, iron, pcb.item, iron, null, dust, null)
    craft(CompuktersRegistry.PERIPHERAL_CONFIGURATOR_ITEM.get(), copper, pcb.item, iron, width = 1)
    val gold = Items.GOLD_INGOT
    val ic = craft(CraftingComponent.IC.item, gold, Items.LAPIS_LAZULI, gold, dust, pcb.item, dust, count = 2)
    discover(transmitter)
    craft(Part.RADIO.item, transmitter.item, ic.item, pcb.item, width = 1)
    val memory = craft(CraftingComponent.MEMORY_CHIP.item, torch, dust, torch, slab, slab, slab, count = 2)
    discover(memory)
    val chip = memory.item
    craft(Chassis.NETTOP.block.asItem(), iron, transmitter.item, iron, copper, cpu.item, copper, chip, board.item, chip)
    val drive = craft(Part.STORAGE_I.item, chip, iron, chip, null, copper, null, chip, iron, chip)

    val boardItem = pcb.item
    val circuit = ic.item
    val lapis = Items.LAPIS_LAZULI
    val diamond = Items.DIAMOND
    craft(Part.RAM.item, copper, dust, copper, null, boardItem, null)
    discover(ItemStack(copper))
    val heatsink = craft(Part.COOLER.item, copper, copper, copper, iron, null, iron)
    discover(ic)
    val compact = craft(Chassis.COMPACT.block.asItem(), iron, copper, iron, boardItem, circuit, transmitter.item, iron, copper, iron)
    craft(Part.CPU.item, null, copper, null, dust, circuit, dust, null, boardItem, null)
    val basic = craft(Part.CPU_BASIC.item, copper, circuit, copper, dust, boardItem, dust, null, circuit, null)
    craft(Part.CPU_ADVANCED.item, circuit, diamond, circuit, gold, boardItem, gold, null, circuit, null)
    val ram = craft(Part.RAM_512.item, circuit, lapis, circuit, null, boardItem, null)
    craft(Part.RAM_1024.item, circuit, lapis, circuit, gold, boardItem, gold, null, circuit, null)

    val airCooler = craft(Part.COOLER_AIR.item, iron, copper, iron, copper, circuit, copper, iron, dust, iron)
    craft(Part.STORAGE_II.item, iron, copper, iron, circuit, boardItem, circuit, null, dust, null)
    craft(Part.STORAGE_III.item, iron, gold, iron, circuit, boardItem, circuit, copper, dust, copper)
    val advanced = craft(CraftingComponent.ADVANCED_IC.item, Items.QUARTZ, diamond, Items.QUARTZ, circuit, dust, circuit)
    discover(advanced)
    val chipItem = advanced.item
    craft(Part.CPU_PROFESSIONAL.item, gold, chipItem, gold, circuit, diamond, circuit, boardItem, chipItem, boardItem)
    craft(Part.CPU_EXTREME.item, gold, chipItem, gold, chipItem, diamond, chipItem, boardItem, chipItem, boardItem)
    craft(Part.RAM_2048.item, circuit, chipItem, circuit, gold, lapis, gold, circuit, boardItem, circuit)
    val desktop = craft(Chassis.DESKTOP.block.asItem(), iron, chipItem, iron, boardItem, transmitter.item, boardItem, iron, chipItem, iron)
    val dataDrive = craft(Part.STORAGE_IV.item, iron, chipItem, iron, circuit, boardItem, circuit, copper, dust, copper)
    return UpgradeKit(drive, compact, basic, ram, heatsink, desktop, airCooler, dataDrive)
}
