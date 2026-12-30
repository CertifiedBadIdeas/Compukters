/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.device.computer

import ru.lazyhat.compukters.core.device.computer.ComputerHardware.Card
import ru.lazyhat.compukters.core.device.computer.ComputerHardware.Chassis
import ru.lazyhat.compukters.core.device.computer.ComputerHardware.Cooling
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ComputerHardwareTest {
    @Test
    fun builtInAndRemovableCpu() {
        val nettop = ComputerHardware.capture(Chassis.NETTOP, 768, Cooling.PASSIVE, emptyList(), listOf(8), listOf(Card.RADIO))
        assertEquals(256 * 1024, nettop.bootProfile.ram.bytes)
        assertEquals(768, nettop.bootProfile.cpu?.nominalFuel)
        assertEquals(5, nettop.bootProfile.interfaceMask)
        assertEquals(mapOf(0 to 0), nettop.ethernet)
        val compact = ComputerHardware.capture(Chassis.COMPACT, 1536, Cooling.NONE, listOf(512), listOf(12), listOf(null, Card.LAN))
        assertEquals(mapOf(0 to 0, 2 to 2), compact.ethernet)
        assertEquals(1536, compact.bootProfile.cpu?.nominalFuel)
        assertEquals(9, compact.bootProfile.interfaceMask)
    }

    @Test
    fun snapshotOwnsAllSlotLists() {
        val drives = mutableListOf(null, 20)
        val memory = mutableListOf(512, 2048)
        val cards = mutableListOf(null, Card.RADIO, Card.DUAL, null)
        val hardware = ComputerHardware.capture(Chassis.DESKTOP, 20480, Cooling.AIR, memory, drives, cards)
        drives.clear()
        memory.clear()
        cards.clear()
        assertEquals(listOf(null, 20), hardware.drivesMiB)
        assertEquals(2, hardware.memoryKiB.size)
        assertEquals(2560 * 1024, hardware.bootProfile.ram.bytes)
        assertEquals(Card.RADIO, hardware.cards[1])
        assertEquals(113, hardware.bootProfile.interfaceMask)
        assertEquals(mapOf(0 to 0, 3 to 3, 4 to 3), hardware.ethernet)
        assertFailsWith<UnsupportedOperationException> { (hardware.cards as MutableList).clear() }
    }

    @Test
    fun quadSkipsTheOriginalRadioIndex() {
        val hardware = ComputerHardware.capture(
            Chassis.DESKTOP, 20480, Cooling.AIR, listOf(512, null), listOf(8, null), listOf(Card.QUAD, null, null, null),
        )
        assertEquals(0b111011, hardware.bootProfile.interfaceMask)
    }

    @Test
    fun invalidConfigurationsCannotPowerOn() {
        fun reject(
            cards: List<Card?> = listOf(null, null),
            cpu: Int = 1536,
            ram: Int? = 256,
            drive: Int? = 8,
            cooling: Cooling = Cooling.NONE,
        ) {
            assertFailsWith<IllegalArgumentException> {
                ComputerHardware.capture(Chassis.COMPACT, cpu, cooling, listOf(ram), listOf(drive), cards)
            }
        }
        reject(listOf(Card.DUAL, Card.RADIO))
        reject(listOf(null, Card.DUAL))
        reject(listOf(Card.QUAD, null))
        reject(listOf(Card.LAN))
        reject(cpu = 0)
        reject(ram = null)
        reject(drive = null)
        reject(drive = 32)
        reject(cooling = Cooling.AIR)
    }
}
