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

import net.minecraft.world.SimpleContainer
import ru.lazyhat.compukters.core.device.computer.ComputerHardware
import ru.lazyhat.compukters.core.device.computer.ComputerHardware.Card
import ru.lazyhat.compukters.core.device.computer.ComputerHardware.Cooling

// Saved data and automation can bypass the menu's placement checks.
internal fun Chassis.validBays(items: SimpleContainer): Boolean {
    val occupied = mutableSetOf<Socket>()
    for (socket in layout.bays.keys) {
        val stack = stack(items, socket)
        if (stack.isEmpty) continue
        val plate = Faceplate.of(stack)
        if (plate == Faceplate.BLANK || stack.count != 1) return false
        for (cell in layout.footprint(socket, plate)) {
            if (cell !in layout.bays || !occupied.add(cell)) return false
        }
    }
    return true
}

internal fun Chassis.validParts(items: SimpleContainer): Boolean {
    for (socket in sockets) {
        val stack = stack(items, socket)
        if (stack.isEmpty) continue
        val part = Part.of(stack) ?: return false
        if (stack.count != 1 || part.kind != socket.kind) return false
        if (socket.kind == Kind.COOLER && part.size?.fits(layout.processors[socket.index].clearance) != true) return false
    }
    return validBays(items)
}

internal fun Chassis.capture(items: SimpleContainer): ComputerHardware? {
    if (missing(items) != null) return null

    fun part(socket: Socket) = Part.of(stack(items, socket))
    val cpu = layout.processors.single()
    return ComputerHardware.capture(
        when (this) {
            Chassis.NETTOP -> ComputerHardware.Chassis.NETTOP
            Chassis.COMPACT -> ComputerHardware.Chassis.COMPACT
            Chassis.DESKTOP -> ComputerHardware.Chassis.DESKTOP
        },
        if (cpu.fixedCpu) ComputerHardware.NETTOP_FUEL else requireNotNull(part(Socket.CPU)).fuelPerTick,
        cooling(items),
        layout.memory.indices.map { part(Socket(Kind.RAM, it))?.ramKiB },
        layout.drives.indices.map { part(Socket(Kind.STORAGE, it))?.storageMiB },
        layout.bays.keys.map {
            when (Faceplate.of(stack(items, it))) {
                Faceplate.BLANK -> null
                Faceplate.LAN -> Card.LAN
                Faceplate.DUAL -> Card.DUAL
                Faceplate.QUAD -> Card.QUAD
                Faceplate.RADIO -> Card.RADIO
            }
        },
    )
}

internal fun Chassis.cooling(items: SimpleContainer): Cooling =
    when {
        layout.processors.single().fixedCooler -> Cooling.PASSIVE
        Part.of(stack(items, Socket.COOLER)) == Part.COOLER_AIR -> Cooling.AIR
        Part.of(stack(items, Socket.COOLER)) == Part.COOLER -> Cooling.PASSIVE
        else -> Cooling.NONE
    }
