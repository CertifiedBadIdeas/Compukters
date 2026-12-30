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

import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.CraftingComponent
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.network.WireParts
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.minecraft.network.NetworkSwitchBlock

internal class CableKit(
    val spool: ItemStack,
    val reel: ItemStack,
    val connectors: ItemStack,
    val stripper: ItemStack,
    val crimper: ItemStack,
    val networkSwitch: NetworkSwitchBlock,
)

private fun SurvivalCrafting.connectors(): ItemStack {
    val copper = Items.COPPER_INGOT
    discover(ItemStack(copper))
    val plugs = craft(CompuktersRegistry.CONNECTOR.get(), Items.GLASS, copper, Items.GLASS, count = 8)
    discover(plugs.copy())
    return plugs
}

internal fun SurvivalCrafting.craftCableKit(): CableKit {
    val reg = CompuktersRegistry
    val iron = Items.IRON_INGOT
    val copper = Items.COPPER_INGOT
    val oak = Items.OAK_PLANKS
    val spruce = Items.SPRUCE_PLANKS
    val plugs = connectors()
    val jack = plugs.item
    discover(ItemStack(iron))
    val spool = craft(reg.SPOOL.get(), oak, iron, spruce, null, oak, null)
    discover(spool)
    val reel = craft(reg.REEL.get(), copper, copper, copper, copper, spool.item, copper)
    check(WireParts.stock(reel)?.mm == 50000)
    val stripper = craft(reg.STRIPPER.get(), iron, null, iron, null, copper, null, oak, null, spruce)
    val crimper = craft(reg.CRIMPER.get(), iron, jack, iron, null, iron, null, spruce, null, oak)
    val pcb = CraftingComponent.PCB.item
    val ic = CraftingComponent.IC.item
    craft(reg.TAPE.get(), Items.STRING, copper, Items.STRING, null, iron, null)
    craft(reg.TESTER.get(), null, jack, null, Items.REDSTONE, pcb, ic, null, iron, null)
    val switch = craft(reg.NETWORK_SWITCH_ITEM.get(), jack, iron, jack, pcb, ic, pcb, jack, iron, jack)
    return CableKit(spool, reel, plugs, stripper, crimper, (switch.item as BlockItem).block as NetworkSwitchBlock)
}

internal fun SurvivalCrafting.craftLanCard(): ItemStack {
    val jack = connectors().item
    val copper = Items.COPPER_INGOT
    val logic = CraftingComponent.LOGIC_BOARD.item
    return craft(Part.LAN.item, null, jack, null, copper, Items.REDSTONE, copper, null, logic, null)
}

internal fun SurvivalCrafting.craftEthernetCards(): Map<Chassis, ItemStack> {
    val jack = connectors().item
    val copper = Items.COPPER_INGOT
    val pcb = CraftingComponent.PCB.item
    val ic = CraftingComponent.IC.item
    return mapOf(
        Chassis.NETTOP to craftLanCard(),
        Chassis.COMPACT to craft(Part.DUAL.item, jack, null, jack, copper, pcb, copper, null, ic, null),
        Chassis.DESKTOP to craft(Part.QUAD.item, jack, ic, jack, copper, pcb, copper, jack, ic, jack),
    )
}
