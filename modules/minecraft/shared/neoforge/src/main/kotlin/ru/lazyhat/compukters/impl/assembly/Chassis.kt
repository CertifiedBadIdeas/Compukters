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

package ru.lazyhat.compukters.impl.assembly

import net.minecraft.network.chat.Component
import net.minecraft.world.SimpleContainer
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import ru.lazyhat.compukters.core.MOD_ID

internal const val MOD = MOD_ID

fun coolerClearanceHint(
    cooler: Dimensions,
    space: Dimensions,
): Component = Component.translatable("assembly.$MOD.too_large", cooler.toString(), space.toString())

enum class Part(
    val kind: Kind,
    val tier: Int = 0,
    val fuelPerTick: Int = 0,
    val ramKiB: Int = 0,
    val storageMiB: Int = 0,
    val size: Dimensions? = null,
) {
    CPU(Kind.CPU, 0, fuelPerTick = 1536),
    CPU_BASIC(Kind.CPU, 1, fuelPerTick = 2560),
    CPU_ADVANCED(Kind.CPU, 2, fuelPerTick = 5120),
    CPU_PROFESSIONAL(Kind.CPU, 3, fuelPerTick = 10240),
    CPU_EXTREME(Kind.CPU, 4, fuelPerTick = 20480),
    COOLER(Kind.COOLER, size = Dimensions(4, 4, 2)),
    COOLER_AIR(Kind.COOLER, size = Dimensions(6, 6, 5)),
    RAM(Kind.RAM, 0, ramKiB = 256),
    RAM_512(Kind.RAM, 1, ramKiB = 512),
    RAM_1024(Kind.RAM, 2, ramKiB = 1024),
    RAM_2048(Kind.RAM, 3, ramKiB = 2048),
    STORAGE_I(Kind.STORAGE, 0, storageMiB = 8),
    STORAGE_II(Kind.STORAGE, 1, storageMiB = 12),
    STORAGE_III(Kind.STORAGE, 2, storageMiB = 16),
    STORAGE_IV(Kind.STORAGE, 3, storageMiB = 20),
    LAN(Kind.BAY),
    DUAL(Kind.BAY),
    QUAD(Kind.BAY),
    RADIO(Kind.BAY),
    ;

    // Storage registry keys are persisted in world inventories, independently of tier ratings.
    val registryKey get() =
        when (this) {
            STORAGE_I -> "storage"
            STORAGE_II -> "storage_4"
            STORAGE_III -> "storage_16"
            STORAGE_IV -> "storage_32"
            else -> name.lowercase()
        }

    lateinit var item: Item

    fun matches(stack: ItemStack) = stack.item === item

    companion object {
        fun of(stack: ItemStack) = entries.firstOrNull { it.matches(stack) }
    }
}

enum class Chassis(
    val height: Int,
    val layout: AssemblyLayout,
) {
    NETTOP(7, AssemblyLayout.nettop),
    COMPACT(11, AssemblyLayout.compact),
    DESKTOP(16, AssemblyLayout.desktop),
    ;

    val sockets get() = layout.sockets

    fun stack(
        items: SimpleContainer,
        socket: Socket,
    ): ItemStack {
        val index = sockets.indexOf(socket)
        return if (index < 0) ItemStack.EMPTY else items.getItem(index)
    }

    fun missing(items: SimpleContainer): String? {
        fun present(kind: Kind) = sockets.any { it.kind == kind && Part.of(stack(items, it))?.kind == kind }
        return when {
            !layout.processors.first().fixedCpu && !present(Kind.CPU) -> "install_cpu"
            layout.fixedMemory == null && !present(Kind.RAM) -> "ram"
            !present(Kind.STORAGE) -> "drive"
            !validParts(items) -> "invalid_parts"
            else -> null
        }
    }

    // Port zero is onboard. Expansion positions follow in row order, including empty bays.
    fun portBit(socket: Socket): Int {
        val position = layout.bays.keys.indexOf(socket)
        require(position >= 0)
        return 2 shl position
    }

    fun ethernetMask(items: SimpleContainer): Int {
        var mask = PanelSignals.ONBOARD
        for (socket in layout.bays.keys) {
            val plate = Faceplate.of(stack(items, socket))
            if (plate == Faceplate.LAN || plate == Faceplate.DUAL || plate == Faceplate.QUAD) {
                for (port in layout.footprint(socket, plate)) mask = mask or portBit(port)
            }
        }
        return mask
    }

    lateinit var block: AssemblyBlock
    lateinit var menu: MenuType<AssemblyMenu>
}
