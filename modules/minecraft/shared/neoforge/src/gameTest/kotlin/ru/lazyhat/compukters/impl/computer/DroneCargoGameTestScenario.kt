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
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.Container
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.drone.ArmStatus
import ru.lazyhat.compukters.core.drone.ManipulatorHost
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.impl.terminal.DroneMenu
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import ru.lazyhat.compukters.minecraft.computer.DroneEquipment

internal object DroneCargoGameTestScenario {
    fun run(helper: GameTestHelper) {
        val origin = BlockPos(3, 2, 3)
        val level = helper.level
        val at = helper.absolutePos(origin)
        helper.setBlock(origin, CompuktersRegistry.DRONE.get())
        val drone = helper.compuktersComputerBlockEntity(origin)
        val hold = requireNotNull(drone.cargoInventory())
        hold.setItem(DroneEquipment.FIRST, ItemStack(CompuktersRegistry.MANIPULATOR.get()))
        hold.setItem(0, ItemStack(Items.STONE, 3))
        hold.setItem(1, ItemStack(Items.IRON_PICKAXE))
        val operator = helper.makeMockServerPlayerInLevel()
        operator.setPos(at.x + 0.5, at.y + 1.0, at.z + 0.5)
        val cargoMenu = DroneMenu(1, operator.inventory, hold)
        val furnace = origin.east()
        val mining =
            ManipulatorHost { click ->
                requireNotNull(drone.armDriver).click(helper.absolutePos(furnace), Direction.WEST, requireNotNull(click))
            }

        fun beginDig(sequence: Long) {
            val args = listOf(0, 2, 0).map { VmValue.I32(it) }
            val request = ProgramAddonRequest(VmHostRequestIdentity(1, sequence), mining.schema.identity, 5, args, 1)
            helper.assertTrue(mining.dispatch(request) == ProgramAddonDispatch.Pending, "expected multi-tick mining")
        }

        fun interrupted(reason: String) {
            val response = mining.poll()?.response
            helper.assertTrue(response == HostResponse.IntSuccess(ArmStatus.INTERRUPTED.ordinal), "$reason returned $response")
            helper.assertTrue(mining.poll() == null, "duplicate mining completion")
        }

        helper
            .startSequence()
            .thenExecute {
                helper.setBlock(furnace, Blocks.FURNACE)
                helper.assertTrue(cargoMenu.stillValid(operator), "live drone inventory unavailable")
                beginDig(1)
                helper.assertTrue(cargoMenu.quickMoveStack(operator, 1).item == Items.IRON_PICKAXE, "take mining tool")
                helper.assertTrue(hold.getItem(1).isEmpty, "tool retained by drone")
            }.thenExecuteAfter(2) {
                interrupted("tool removed through menu")
                val picks =
                    cargoMenu.slots
                        .drop(DroneEquipment.END)
                        .map { it.item }
                        .filter { it.item == Items.IRON_PICKAXE }
                helper.assertTrue(picks.size == 1 && picks.single().damageValue == 0, "player did not keep one intact tool")
                helper.assertTrue(hold.getItem(1).isEmpty, "interrupted tool reappeared")
                hold.setItem(1, ItemStack(Items.DIAMOND_PICKAXE))
                beginDig(2)
                helper.setBlock(furnace, Blocks.AIR)
                helper.setBlock(furnace, Blocks.FURNACE)
                val replacement = helper.level.getBlockEntity(helper.absolutePos(furnace)) as Container
                replacement.setItem(0, ItemStack(Items.RAW_IRON, 7))
            }.thenExecuteAfter(2) {
                interrupted("replaced furnace")
                beginDig(3)
                helper.assertTrue(!cargoMenu.quickMoveStack(operator, DroneEquipment.FIRST).isEmpty, "remove active arm")
            }.thenExecuteAfter(2) {
                helper.assertTrue(mining.poll()?.response == HostResponse.IntSuccess(ArmStatus.UNAVAILABLE.ordinal), "arm removed")
                val spare = cargoMenu.slots.indexOfFirst { it.item.item == CompuktersRegistry.MANIPULATOR.get() }
                helper.assertTrue(spare >= DroneEquipment.END && !cargoMenu.quickMoveStack(operator, spare).isEmpty, "restore arm")
                beginDig(4)
                helper.setBlock(origin, Blocks.AIR)
            }.thenExecuteAfter(2) {
                interrupted("drone removed")
                helper.assertTrue(!cargoMenu.stillValid(operator), "removed drone still accepts inventory input")
                val arm = CompuktersRegistry.MANIPULATOR.get()
                val remaining = level.getBlockEntity(helper.absolutePos(furnace)) as Container
                helper.assertTrue(remaining.getItem(0).count == 7, "replacement inventory changed")
                val drops = level.getEntitiesOfClass(ItemEntity::class.java, AABB(at).inflate(3.0))
                val tools = drops.filter { it.item.item == Items.DIAMOND_PICKAXE }
                helper.assertTrue(tools.size == 1 && tools.single().item.damageValue == 0, "tool lost, duplicated or worn")
                helper.assertTrue(drops.filter { it.item.item == arm }.sumOf { it.item.count } == 1, "arm dropped exactly once")
                helper.assertTrue(drops.filter { it.item.item == Items.STONE }.sumOf { it.item.count } == 3, "cargo dropped exactly once")
            }.thenSucceed()
    }
}
