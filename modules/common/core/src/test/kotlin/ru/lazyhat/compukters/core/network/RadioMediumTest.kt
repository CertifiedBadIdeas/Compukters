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

package ru.lazyhat.compukters.core.network

import ru.lazyhat.compukters.core.device.runtime.program.programAddonHostOf
import ru.lazyhat.compukters.lang.runtime.vm.FleetTrunk
import ru.lazyhat.compukters.lang.runtime.vm.RadioPosition
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RadioMediumTest {
    @Test
    fun `radio motion preserves hardware without revising wired attachments`() {
        val fabric =
            object : WiredFabric {
                override val revision = 42L

                override fun trunks() = emptyList<FleetTrunk>()

                override fun lights(
                    segment: Long,
                    links: Int,
                    activity: Int,
                ) = Unit
            }
        val origin = RadioPosition(9, 0, 0, 0, 250, 25)
        var position: RadioPosition? = origin
        val host = WiredNetworkHost(programAddonHostOf(emptyList()), fabric, { position }) { error("unexpected cable read") }
        assertEquals(origin, host.radio)
        position = null
        assertNull(host.radio)
        position = origin.copy(x = -65, y = 17, z = 200)
        assertEquals(position, host.radio)
        assertEquals(42L, host.interfaceRevision())
        val wired = WiredNetworkHost(programAddonHostOf(emptyList()), fabric) { emptyList() }
        assertNull(wired.radio)
    }

    private val origin = RadioVector(0.0, 0.0, 0.0)
    private val omni = AntennaPattern.OMNI

    private fun dish(direction: RadioVector) = AntennaPattern.beam(direction, halfAngleDegrees = 3.0, gainDbi = 20.0)

    @Test
    fun `a directional broadcast reaches only the in-beam receiver and releases other reservations`() {
        val engine = FrameEngine()
        val east = RadioVector(1.0, 0.0, 0.0)
        val nodes =
            mapOf(
                1L to RadioTerminal(origin, dish(east), null),
                2L to RadioTerminal(east * 5000.0, null, omni),
                3L to RadioTerminal(east * -5000.0, null, omni),
            )
        val radio = engine.segment(medium = RadioMedium(1000.0, nodes::get))
        val tx = radio.attach(1)
        val listener = radio.attach(2)
        val behind = radio.attach(3)
        tx.broadcast(byteArrayOf(42))
        engine.advance()
        assertEquals(1L, engine.pendingBytes)
        assertEquals(1L, engine.unreachableDrops)
        assertContentEquals(byteArrayOf(42), listener.receive()?.data)
        assertNull(behind.receive())
        assertEquals(0, engine.pendingCopies)
    }

    @Test
    fun `ship advertises its trajectory and the station aims ahead to open the return path`() {
        val engine = FrameEngine()
        val antennas = mutableMapOf<Long, RadioTerminal>()
        val channel = engine.segment(LinkCapacity(delayTicks = 2), RadioMedium(1000.0, antennas::get))
        val station = channel.attach(1)
        val ship = channel.attach(2)
        val initial = RadioVector(8000.0, 0.0, 0.0)
        val velocity = RadioVector(0.0, 300.0, 0.0)
        val wrongWay = dish(RadioVector(0.0, 1.0, 0.0))
        antennas[station.id] = RadioTerminal(origin, wrongWay, omni)
        val request =
            ByteBuffer
                .allocate(56)
                .putLong(engine.tick)
                .putDouble(initial.x)
                .putDouble(initial.y)
                .putDouble(initial.z)
                .putDouble(velocity.x)
                .putDouble(velocity.y)
                .putDouble(velocity.z)
                .array()
        val ack = byteArrayOf(42)
        val towardStation = dish(origin - initial)
        // The narrow transmitter can reach the wide receiver. No reverse link is implied.
        antennas[ship.id] = RadioTerminal(initial, towardStation, towardStation)
        assertEquals(SendResult.ACCEPTED, ship.broadcast(request))
        station.send(ship.id, ack)
        engine.advance()
        assertNull(station.receive())
        engine.advance()
        assertNull(ship.receive())
        val received = checkNotNull(station.receive())
        assertEquals(ship.id, received.source)
        val data = ByteBuffer.wrap(received.data)
        val sent = data.long
        val position = RadioVector(data.double, data.double, data.double)
        val speed = RadioVector(data.double, data.double, data.double)
        val moved = initial + velocity * 2.0
        antennas[ship.id] = RadioTerminal(moved, dish(origin - moved), dish(origin - moved))
        antennas[station.id] = RadioTerminal(origin, dish(position - origin), omni)
        station.send(ship.id, ack)
        engine.advance()
        // The old pointing direction missed. Use the announced velocity to extrapolate.
        val predicted = position + speed * (engine.tick - sent).toDouble()
        val actual = initial + velocity * 3.0
        antennas[ship.id] = RadioTerminal(actual, dish(origin - actual), dish(origin - actual))
        antennas[station.id] = RadioTerminal(origin, dish(predicted - origin), omni)
        station.send(ship.id, ack)
        engine.advance()
        assertNull(ship.receive())
        engine.advance()
        assertContentEquals(ack, ship.receive()?.data)
        assertEquals(2L, engine.delivered)
        assertEquals(2L, engine.unreachableDrops)
        assertEquals(0, engine.pendingCopies)
    }

    @Test
    fun `both receive and transmit gain contribute to range and an off-axis terminal loses contact`() {
        val east = RadioVector(1.0, 0.0, 0.0)
        val west = origin - east
        val nodes = mutableMapOf<Long, RadioTerminal>()
        val medium = RadioMedium(1000.0, nodes::get)
        nodes[1] = RadioTerminal(origin, omni, omni)
        nodes[2] = RadioTerminal(east * 8000.0, omni, omni)
        assertFalse(medium.reaches(1, 2))
        nodes[2] = RadioTerminal(east * 8000.0, dish(west), dish(west))
        assertTrue(medium.reaches(1, 2))
        assertTrue(medium.reaches(2, 1))
        nodes[2] = RadioTerminal(east * 50000.0, dish(west), dish(west))
        assertFalse(medium.reaches(2, 1))
        nodes[1] = RadioTerminal(origin, dish(east), dish(east))
        assertTrue(medium.reaches(1, 2))
        assertTrue(medium.reaches(2, 1))
        nodes[2] = RadioTerminal(RadioVector(50000.0, 5000.0, 0.0), dish(west), dish(west))
        assertFalse(medium.reaches(1, 2))
        assertFalse(medium.reaches(2, 1))
        nodes[2] = RadioTerminal(east * 101000.0, dish(west), dish(west))
        assertFalse(medium.reaches(1, 2))
    }

    @Test
    fun `silent receiver and transmit-only beacon are independent of attachment`() {
        val nodes =
            mapOf(
                1L to RadioTerminal(origin, omni, null),
                2L to RadioTerminal(RadioVector(100.0, 0.0, 0.0), null, omni),
            )
        val medium = RadioMedium(1000.0, nodes::get)
        assertTrue(medium.reaches(1, 2))
        assertFalse(medium.reaches(2, 1))
        assertFalse(medium.reaches(1, 3))
        assertFailsWith<IllegalArgumentException> { dish(origin) }
        assertFailsWith<IllegalArgumentException> { RadioMedium(Double.NaN, nodes::get) }
    }
}
