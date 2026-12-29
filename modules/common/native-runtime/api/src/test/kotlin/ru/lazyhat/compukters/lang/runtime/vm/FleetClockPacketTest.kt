/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.lang.runtime.vm

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FleetClockPacketTest {
    @Test
    fun `only effective changes replace the roster and busy cannot commit a change`() {
        val clock = FleetClockPacket(2)
        val sizes = mutableListOf<Int>()
        var busy = false
        var grant = 384
        val transport =
            FleetClockTransport { packet, length ->
                assertEquals(0, packet.operation)
                sizes.add(length)
                val bytes = packet.storage
                if (length == 80) {
                    assertEquals(2, bytes.getInt(36))
                    assertEquals(7, bytes.getInt(48))
                    assertEquals(grant, bytes.getInt(52))
                    assertEquals(grant * 2, bytes.getInt(68))
                } else {
                    assertEquals(-1, bytes.getInt(36))
                }
                !busy
            }

        fun publish(
            tick: Long,
            ceiling: Int = 4096,
        ): Boolean {
            clock.beginRoster()
            clock.member(10, true, true, true, grant)
            clock.member(20, false, false, false, grant * 2)
            return clock.publish(transport, tick, 128, 128, 100, 100, ceiling)
        }

        assertTrue(publish(1))
        busy = true
        assertFalse(publish(2))
        busy = false
        assertTrue(publish(2))
        grant = 768
        busy = true
        assertFalse(publish(3))
        busy = false
        assertTrue(publish(3))
        assertTrue(publish(4))
        assertTrue(publish(5, 8192))
        assertEquals(listOf(80, 48, 48, 80, 80, 48, 80), sizes)
    }

    @Test
    fun `maximum roster remains reusable across independent samples`() {
        val clock = FleetClockPacket(4096)
        val samples = FleetFuelSamples(4096)
        val sizes = mutableListOf<Pair<Int, Int>>()
        val transport =
            FleetClockTransport { packet, length ->
                sizes.add(packet.operation to length)
                true
            }
        repeat(2) { tick ->
            clock.beginRoster()
            samples.begin()
            repeat(4096) {
                clock.member(it.toLong(), true, false, false, 512)
                samples.add(it.toLong())
            }
            assertTrue(clock.publish(transport, tick.toLong(), 512, 512, 1, 1, 512))
            assertTrue(samples.read(transport))
        }
        assertEquals(listOf(0 to 65584, 1 to 65544, 0 to 48, 1 to 65544), sizes)
    }

    @Test
    fun `unmetered rows cannot be mixed into a metered publication`() {
        val clock = FleetClockPacket(2)
        val transport = FleetClockTransport { _, _ -> error("invalid grants reached native code") }
        clock.beginRoster()
        clock.member(1, true, false, false, 512)
        assertFailsWith<IllegalArgumentException> { clock.publish(transport, 0, 1, 1, 1, 1) }
        assertFailsWith<IllegalArgumentException> { clock.publish(transport, 0, 1, 1, 1, 1, 511) }
        clock.member(2, false, false, false, 0)
        assertFailsWith<IllegalArgumentException> { clock.publish(transport, 0, 1, 1, 1, 1, 512) }
    }
}
