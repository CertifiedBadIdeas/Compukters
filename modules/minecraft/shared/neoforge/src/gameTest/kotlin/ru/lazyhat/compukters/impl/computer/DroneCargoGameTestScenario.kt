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
import net.minecraft.core.registries.Registries
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.Container
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.ExperienceOrb
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.entity.player.PlayerXpEvent
import net.neoforged.neoforge.event.level.BlockDropsEvent
import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.drone.ArmStatus
import ru.lazyhat.compukters.core.drone.ManipulatorHost
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.impl.terminal.DroneMenu
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import ru.lazyhat.compukters.minecraft.computer.DroneEquipment
import ru.lazyhat.compukters.minecraft.computer.DroneSocket
import java.util.function.Consumer

internal object DroneCargoGameTestScenario {
    fun run(helper: GameTestHelper) {
        val origin = BlockPos(3, 2, 3)
        val level = helper.level
        val at = helper.absolutePos(origin)
        helper.setBlock(origin, CompuktersRegistry.DRONE.get())
        val drone = helper.compuktersComputerBlockEntity(origin)
        requireNotNull(drone.droneHardware)[DroneSocket.RAM] = ItemStack(Part.RAM.item)
        val hold = requireNotNull(drone.cargoInventory())
        hold.setItem(DroneEquipment.FIRST, ItemStack(CompuktersRegistry.MANIPULATOR.get()))
        hold.setItem(0, ItemStack(Items.STONE, 3))
        hold.setItem(1, ItemStack(Items.IRON_PICKAXE))
        val operator = helper.makeMockServerPlayerInLevel()
        operator.setPos(at.x + 0.5, at.y + 1.0, at.z + 0.5)
        val cargoMenu = DroneMenu(1, operator.inventory, hold)
        val furnace = origin.east()
        var target = furnace
        val mining =
            ManipulatorHost { click ->
                val face = if (target == furnace) Direction.WEST else Direction.NORTH
                requireNotNull(drone.armDriver).click(helper.absolutePos(target), face, requireNotNull(click))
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

        val area = AABB(at).inflate(3.0)
        val pick = ItemStack(Items.DIAMOND_PICKAXE)
        val hit = BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false)
        val xp = requireNotNull(drone.droneExperience)

        fun mined(fixedXp: Int? = null) {
            val adjust =
                Consumer<BlockDropsEvent> {
                    if (fixedXp != null && it.pos == helper.absolutePos(target)) it.droppedExperience = fixedXp
                }
            NeoForge.EVENT_BUS.addListener(BlockDropsEvent::class.java, adjust)
            val result =
                try {
                    mining.poll()
                } finally {
                    NeoForge.EVENT_BUS.unregister(adjust)
                }
            helper.assertTrue(result != null, "still mining")
            helper.assertTrue(result!!.response == HostResponse.IntSuccess(ArmStatus.SUCCESS.ordinal), "mining failed")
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
                target = origin.south()
                helper.setBlock(target, Blocks.DIAMOND_ORE)
                pick.damageValue = 15
                pick.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.MENDING), 1)
                hold.setItem(1, pick.copy())
                beginDig(4)
            }.thenWaitUntil {
                mined()
            }.thenExecute {
                // Diamond ore yields 3..7 XP after one point of tool wear.
                helper.assertTrue(hold.getItem(1).damageValue in 2..10 && xp.points == 0, "repair the held tool first")
                helper.assertTrue(level.getEntitiesOfClass(ExperienceOrb::class.java, area).isEmpty(), "repair duplicated XP")
                hold.setItem(1, ItemStack(Items.DIAMOND_PICKAXE))
                helper.setBlock(target, Blocks.DIAMOND_ORE)
                beginDig(5)
            }.thenWaitUntil {
                mined()
            }.thenExecute {
                val stored = xp.points
                helper.assertTrue(stored in 3..7 && hold.getItem(1).damageValue == 1, "store unspent XP")
                helper.assertTrue(level.getEntitiesOfClass(ExperienceOrb::class.java, area).isEmpty(), "loose XP after digging")
                val registries = level.registryAccess()
                val saved = drone.saveWithFullMetadata(registries)
                val restored = BlockEntity.loadStatic(at, drone.blockState, saved, registries) as NeoForgeComputerBlockEntity
                val parts = requireNotNull(restored.droneHardware)
                helper.assertTrue(Part.RAM.matches(parts[DroneSocket.RAM]), "lost RAM on reload")
                helper.assertTrue(restored.droneExperience?.points == stored, "lost XP on reload")
                val before = operator.totalExperience
                operator.isShiftKeyDown = true
                operator.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
                val deny = Consumer<PlayerXpEvent.XpChange> { if (it.entity === operator) it.isCanceled = true }
                NeoForge.EVENT_BUS.addListener(PlayerXpEvent.XpChange::class.java, deny)
                try {
                    drone.blockState.useWithoutItem(level, operator, hit)
                    helper.assertTrue(operator.totalExperience == before && xp.points == stored, "cancelled XP grant")
                } finally {
                    NeoForge.EVENT_BUS.unregister(deny)
                }
                repeat(2) { drone.blockState.useWithoutItem(level, operator, hit) }
                operator.isShiftKeyDown = false
                helper.assertTrue(operator.totalExperience == before + stored && xp.points == 0, "claim XP exactly once")
                helper.setBlock(target, Blocks.DIAMOND_ORE)
                pick.damageValue = 3
                hold.setItem(1, pick.copy())
                beginDig(6)
            }.thenWaitUntil {
                mined(fixedXp = 5)
            }.thenExecute {
                helper.assertTrue(hold.getItem(1).damageValue == 0 && xp.points == 3, "store only the remainder after mending")
                target = furnace
                hold.setItem(1, ItemStack(Items.DIAMOND_PICKAXE))
                beginDig(7)
                helper.setBlock(origin, Blocks.AIR)
                val orbs = level.getEntitiesOfClass(ExperienceOrb::class.java, area)
                helper.assertTrue(xp.points == 0 && orbs.singleOrNull()?.value == 3, "release stored XP on removal")
            }.thenExecuteAfter(2) {
                interrupted("drone removed")
                helper.assertTrue(!cargoMenu.stillValid(operator), "removed drone still accepts inventory input")
                val arm = CompuktersRegistry.MANIPULATOR.get()
                val remaining = level.getBlockEntity(helper.absolutePos(furnace)) as Container
                helper.assertTrue(remaining.getItem(0).count == 7, "replacement inventory changed")
                val drops = level.getEntitiesOfClass(ItemEntity::class.java, AABB(at).inflate(3.0))
                helper.assertTrue(drops.count { Part.RAM.matches(it.item) } == 1, "lost or duplicated RAM on removal")
                val tools = drops.filter { it.item.item == Items.DIAMOND_PICKAXE }
                helper.assertTrue(tools.size == 1 && tools.single().item.damageValue == 0, "tool lost, duplicated or worn")
                helper.assertTrue(drops.filter { it.item.item == arm }.sumOf { it.item.count } == 1, "arm dropped exactly once")
                helper.assertTrue(drops.filter { it.item.item == Items.STONE }.sumOf { it.item.count } == 3, "cargo dropped exactly once")
            }.thenSucceed()
    }
}
