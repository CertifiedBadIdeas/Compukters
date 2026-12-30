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
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerListener
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.BlockHitResult
import ru.lazyhat.compukters.impl.assembly.Assembly
import ru.lazyhat.compukters.impl.assembly.AssemblyEntity
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.GeneratorEntity
import ru.lazyhat.compukters.impl.assembly.GeneratorMenu
import ru.lazyhat.compukters.impl.assembly.deliver

internal fun checkGenerator(helper: GameTestHelper) {
    val world = helper.level
    val center = BlockPos(2, 1, 1)
    val pos = helper.absolutePos(center)
    helper.setBlock(center, Assembly.generator)
    val generator = world.getBlockEntity(pos) as GeneratorEntity
    check(deliver(world, pos, Direction.UP, 8) == 0)
    check(!generator.fuel.canPlaceItem(0, ItemStack(Items.STONE)))
    val player = helper.makeMockServerPlayerInLevel()
    player.setPos(pos.center)
    generator.blockState.useWithoutItem(world, player, BlockHitResult(pos.center, Direction.NORTH, pos, false))
    val menu = player.containerMenu as GeneratorMenu
    val mirror = Assembly.generatorMenu.create(2, player.inventory)
    menu.addSlotListener(
        object : ContainerListener {
            override fun slotChanged(
                container: AbstractContainerMenu,
                slot: Int,
                stack: ItemStack,
            ) = Unit

            override fun dataChanged(
                container: AbstractContainerMenu,
                index: Int,
                value: Int,
            ) = mirror.setData(index, value.toShort().toInt())
        },
    )
    check(menu.stillValid(player) && menu.status == "empty" && menu.maximum == 4)
    check(!menu.slots[1].mayPlace(ItemStack(Items.COAL)))
    player.inventory.setItem(9, ItemStack(Items.STONE))
    check(menu.quickMoveStack(player, 2).isEmpty && generator.fuel.isEmpty)
    player.inventory.setItem(9, ItemStack(Items.COAL, 3))
    check(menu.quickMoveStack(player, 2).count == 3 && generator.fuel.getItem(0).count == 3)
    check(menu.quickMoveStack(player, 0).count == 3 && generator.fuel.isEmpty)
    feedCoal(world, pos)
    repeat(500) { check(generator.produce(4)) }
    check(generator.energy.stored == 2000 && generator.remaining == 4400L)
    check(!generator.produce(4) && generator.remaining == 4400L)
    menu.broadcastChanges()
    check(mirror.stored == 2000 && mirror.remaining == 4400L && mirror.status == "full" && mirror.generated == 0)
    val tag = generator.saveWithFullMetadata(world.registryAccess())
    val copy = BlockEntity.loadStatic(pos, generator.blockState, tag, world.registryAccess()) as GeneratorEntity
    check(copy.energy.stored == 2000 && copy.remaining == 4400L && copy.fuel.isEmpty)
    check(pull(world, pos, 3, true) == 3 && generator.energy.stored == 2000)
    check(pull(world, pos, 2, false) == 2)
    menu.broadcastChanges()
    check(mirror.stored == 1998 && mirror.generated == 0 && mirror.status == "ready")
    val computers =
        listOf(center.west(), center.east()).map {
            helper.setBlock(it, Chassis.NETTOP.block)
            world.getBlockEntity(helper.absolutePos(it)) as AssemblyEntity
        }
    generator.generate(world)
    check(generator.blockState.getValue(BlockStateProperties.LIT))
    check(generator.remaining == 4398L && generator.energy.stored == 1998)
    check(computers.sumOf { it.energy.stored } == 2)
    check(pull(world, pos, 4, false) == 0)
    generator.energy.consume(1998)
    var total = 2002
    while (generator.produce(4)) {
        total += generator.energy.stored
        generator.energy.consume(generator.energy.stored)
    }
    check(total == 6400 && generator.remaining == 0L)
    player.inventory.setItem(9, ItemStack(Items.LAVA_BUCKET))
    check(menu.quickMoveStack(player, 2).item === Items.LAVA_BUCKET)
    check(menu.status == "ready")
    generator.fuel.setItem(1, ItemStack(Items.BUCKET, 16))
    check(!generator.produce(4) && generator.fuel.getItem(0).item === Items.LAVA_BUCKET)
    menu.broadcastChanges()
    check(mirror.status == "blocked")
    check(menu.quickMoveStack(player, 1).count == 16)
    check(generator.produce(4))
    menu.broadcastChanges()
    check(mirror.status == "running" && mirror.generated == 4 && mirror.remaining == 79996L)
    check(menu.quickMoveStack(player, 1).item === Items.BUCKET && generator.fuel.isEmpty)
    player.setPos(pos.center.add(40.0, 0.0, 0.0))
    check(!menu.stillValid(player))
    player.setPos(pos.center)
    for (x in 1..3) helper.setBlock(BlockPos(x, 1, 1), Blocks.AIR)
    check(!menu.stillValid(player))
    player.closeContainer()
}
