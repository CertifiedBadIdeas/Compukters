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
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import ru.lazyhat.compukters.impl.assembly.Assembly
import ru.lazyhat.compukters.impl.assembly.AssemblyEntity
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.GeneratorEntity
import ru.lazyhat.compukters.impl.assembly.deliver

internal fun checkGenerator(helper: GameTestHelper) {
    val world = helper.level
    val center = BlockPos(2, 1, 1)
    val pos = helper.absolutePos(center)
    helper.setBlock(center, Assembly.generator)
    val generator = world.getBlockEntity(pos) as GeneratorEntity
    check(deliver(world, pos, Direction.UP, 8) == 0)
    check(!generator.fuel.canPlaceItem(0, ItemStack(Items.STONE)))
    feedCoal(world, pos)
    repeat(500) { check(generator.produce(4)) }
    check(generator.energy.stored == 2000 && generator.remaining == 4400L)
    check(!generator.produce(4) && generator.remaining == 4400L)
    val tag = generator.saveWithFullMetadata(world.registryAccess())
    val copy = BlockEntity.loadStatic(pos, generator.blockState, tag, world.registryAccess()) as GeneratorEntity
    check(copy.energy.stored == 2000 && copy.remaining == 4400L && copy.fuel.isEmpty)
    check(pull(world, pos, 3, true) == 3 && generator.energy.stored == 2000)
    check(pull(world, pos, 2, false) == 2)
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
    generator.fuel.setItem(0, ItemStack(Items.LAVA_BUCKET))
    check(generator.produce(4))
    check(generator.fuel.getItem(1).item === Items.BUCKET)
    generator.fuel.clearContent()
    for (x in 1..3) helper.setBlock(BlockPos(x, 1, 1), Blocks.AIR)
}
