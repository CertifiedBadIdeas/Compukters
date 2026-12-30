/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.device.computer

import ru.lazyhat.compukters.core.device.runtime.actor.ComputerBootProfile
import ru.lazyhat.compukters.core.device.runtime.actor.CpuProfile
import ru.lazyhat.compukters.lang.runtime.vm.FleetInterfaces
import ru.lazyhat.compukters.lang.runtime.vm.VmGuestRam

/** Installed hardware at power-on. Slots retain holes. Temperatures and link state are live inputs. */
data class ComputerHardware private constructor(
    val chassis: Chassis,
    val nominalFuel: Int,
    val cooling: Cooling,
    val memoryKiB: List<Int?>,
    val drivesMiB: List<Int?>,
    val cards: List<Card?>,
) {
    enum class Chassis(val memorySlots: Int, val driveSlots: Int, val bays: Int) {
        NETTOP(0, 1, 1),
        COMPACT(1, 1, 2),
        DESKTOP(2, 2, 4),
    }

    enum class Cooling { NONE, PASSIVE, AIR }

    enum class Card(val width: Int) { LAN(1), DUAL(2), QUAD(4), RADIO(1) }

    val integratedCpu = chassis == Chassis.NETTOP
    val onboardMemoryKiB = if (integratedCpu) NETTOP_RAM_KIB else 0
    val peripheralModem = true
    val bootProfile: ComputerBootProfile

    /** Socket -> first socket of its card. Zero is onboard. Radio occupies a bay without an RJ45. */
    val ethernet: Map<Int, Int> = buildMap {
        put(0, 0)
        cards.forEachIndexed { index, card ->
            if (card == null || card == Card.RADIO) return@forEachIndexed
            require(card.width == 1 || index % 2 == 0)
            require(index + card.width <= cards.size)
            for (offset in 0 until card.width) {
                require(offset == 0 || cards[index + offset] == null)
                put(index + offset + 1, index + 1)
            }
        }
    }

    init {
        require(memoryKiB.size == chassis.memorySlots && drivesMiB.size == chassis.driveSlots && cards.size == chassis.bays)
        require(drivesMiB.any { it != null })
        require(drivesMiB.all { it == null || it in setOf(8, 12, 16, 20) })
        require(memoryKiB.all { it == null || it in setOf(256, 512, 1024, 2048) })
        if (integratedCpu) {
            require(nominalFuel == NETTOP_FUEL && cooling == Cooling.PASSIVE)
        } else {
            require(nominalFuel in setOf(1536, 2560, 5120, 10240, 20480))
            require(cooling != Cooling.AIR || chassis == Chassis.DESKTOP)
        }
        val ram = onboardMemoryKiB + memoryKiB.sumOf { it ?: 0 }
        var mask = 0
        for (socket in ethernet.keys) mask = mask or (1 shl FleetInterfaces.ethernet(socket))
        cards.forEachIndexed { bay, card ->
            if (card == Card.RADIO) mask = mask or (1 shl FleetInterfaces.radio(bay))
        }
        bootProfile = ComputerBootProfile(VmGuestRam(ram * 1024), CpuProfile(nominalFuel), mask)
    }

    companion object {
        const val NETTOP_FUEL = 768
        const val NETTOP_RAM_KIB = 256

        fun capture(
            chassis: Chassis,
            nominalFuel: Int,
            cooling: Cooling,
            memoryKiB: List<Int?>,
            drivesMiB: List<Int?>,
            cards: List<Card?>,
        ) = ComputerHardware(
            chassis,
            nominalFuel,
            cooling,
            buildList { addAll(memoryKiB) },
            buildList { addAll(drivesMiB) },
            buildList { addAll(cards) },
        )
    }
}
