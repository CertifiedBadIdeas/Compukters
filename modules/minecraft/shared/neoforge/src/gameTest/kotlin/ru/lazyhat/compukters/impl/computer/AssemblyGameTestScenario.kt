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
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.entity.BlockEntity
import ru.lazyhat.compukters.impl.assembly.AssemblyEntity
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.assembly.Socket

internal object AssemblyGameTestScenario {
    fun run(helper: GameTestHelper) {
        val level = helper.level
        val player = helper.makeMockServerPlayerInLevel()
        for ((i, model) in Chassis.entries.withIndex()) {
            val relative = BlockPos(i + 1, 1, 1)
            helper.setBlock(relative, model.block)
            val pos = helper.absolutePos(relative)
            val entity = level.getBlockEntity(pos) as AssemblyEntity

            fun install(
                socket: Socket,
                part: Part,
            ) {
                entity.chassis.setItem(model.sockets.indexOf(socket), ItemStack(part.item))
            }
            if (model != Chassis.NETTOP) {
                install(Socket.CPU, Part.CPU_BASIC)
                install(Socket.RAM, Part.RAM)
            }
            install(Socket.STORAGE, Part.STORAGE_II)
            val card =
                when (model) {
                    Chassis.NETTOP -> Part.LAN
                    Chassis.COMPACT -> Part.DUAL
                    Chassis.DESKTOP -> Part.QUAD
                }
            install(
                model.layout.bays.keys
                    .first(),
                card,
            )
            check(entity.togglePower(player))
            val installed = checkNotNull(entity.hardware)
            val last = model.layout.bays.size
            check(installed.ethernet.keys == (0..last).toSet())
            check(entity.createMenu(1, player.inventory, player).type == model.menu)
            val saved = entity.saveWithFullMetadata(level.registryAccess())
            val restored = BlockEntity.loadStatic(pos, level.getBlockState(pos), saved, level.registryAccess()) as AssemblyEntity
            check(restored.powered && restored.hardware == installed)
            check(restored.ethernetCentre(last) != null)
            entity.chassis.removeItem(model.sockets.indexOf(Socket.STORAGE), 1)
            check(!entity.powered && entity.hardware == null)
        }
        helper.succeed()
    }
}
