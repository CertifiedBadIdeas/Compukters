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

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FrameEngineTest {
    @Test
    fun `rotating admission prevents a fixed roster from monopolizing global slots and destination queues`() {
        for (limit in listOf(FrameLimits(maxPendingBytes = 2), FrameLimits(maxCopiesPerTick = 2), FrameLimits(queueDepth = 2))) {
            val engine = FrameEngine(limit)
            val bus = engine.segment()
            val ports = List(7) { bus.attach(it.toLong()) }
            val sink = bus.attach(10)
            val received = IntArray(ports.size)
            repeat(70) {
                engine.submitRound(ports.size) { i -> ports[i].send(10, byteArrayOf(1)) }
                engine.advance()
                while (true) {
                    val frame = sink.receive() ?: break
                    received[frame.source.toInt()]++
                }
            }
            assertContentEquals(IntArray(7) { 20 }, received)
            engine.submitRound(0) { error("no active senders") }
            engine.submitRound(1) { i -> ports[i].send(10, byteArrayOf(1)) }
            engine.advance()
            assertEquals(0L, sink.receive()?.source)
        }
    }

    @Test
    fun `every broadcaster gets a turn when only one broadcast fits the tick budget`() {
        val engine = FrameEngine(FrameLimits(maxCopiesPerTick = 4))
        val bus = engine.segment()
        val ports = List(5) { bus.attach(it.toLong()) }
        repeat(5) { tick ->
            engine.submitRound(ports.size) { i -> ports[i].broadcast(ByteArray(0)) }
            engine.advance()
            for (p in ports) {
                if (p.id == tick.toLong()) assertNull(p.receive()) else assertEquals(tick.toLong(), p.receive()?.source)
            }
        }
        assertEquals(0, engine.pendingCopies)
    }

    @Test
    fun `one bus accepts many peers and delivers immutable addressed frames after the configured delay`() {
        val engine = FrameEngine()
        val segment = engine.segment(LinkCapacity(delayTicks = 2))
        val a = segment.attach(1)
        val b = segment.attach(2)
        val c = segment.attach(3)
        val payload = byteArrayOf(42)
        assertEquals(SendResult.ACCEPTED, a.send(2, payload))
        payload[0] = 0
        assertEquals(SendResult.ACCEPTED, b.send(1, payload))
        assertEquals(SendResult.NO_PEER, c.send(4, payload))
        engine.advance()
        assertNull(engine.nextReady())
        engine.advance()
        assertSame(b, engine.nextReady())
        assertSame(a, engine.nextReady())
        assertNull(engine.nextReady())
        assertNull(c.receive())
        val received = checkNotNull(b.receive())
        assertEquals(1L, received.source)
        assertContentEquals(byteArrayOf(42), received.data)
        assertContentEquals(payload, a.receive()?.data)
        assertEquals(0, engine.pendingCopies)
        assertEquals(0L, engine.pendingBytes)
    }

    @Test
    fun `broadcast is charged for all recipients and never aliases buffers or crosses a segment`() {
        val engine = FrameEngine(FrameLimits(maxPendingBytes = 4, maxCopiesPerTick = 3))
        val bus = engine.segment()
        val a = bus.attach(1)
        val b = bus.attach(2)
        val c = bus.attach(3)
        val other = engine.segment().attach(2)
        assertEquals(SendResult.CAPACITY, a.broadcast(ByteArray(3)))
        assertEquals(0, engine.pendingCopies)
        assertEquals(SendResult.ACCEPTED, a.broadcast(byteArrayOf(7, 8)))
        assertEquals(4L, engine.pendingBytes)
        assertEquals(SendResult.TICK_LIMIT, a.broadcast(ByteArray(0)))
        val late = bus.attach(4)
        engine.advance()
        checkNotNull(b.receive()).data[0] = 0
        assertContentEquals(byteArrayOf(7, 8), c.receive()?.data)
        assertNull(late.receive())
        assertNull(a.receive())
        assertNull(other.receive())
        assertNull(engine.nextReady())
        assertEquals(0L, engine.pendingBytes)
    }

    @Test
    fun `busy senders share the bus and an oversized remainder waits at the head`() {
        val engine = FrameEngine()
        val bus = engine.segment(LinkCapacity(bytesPerTick = 4, framesPerTick = 2))
        val a = bus.attach(1)
        val b = bus.attach(2)
        val c = bus.attach(3)
        assertEquals(SendResult.OVERSIZE, a.send(3, ByteArray(5)))
        repeat(3) { a.send(3, ByteArray(1)) }
        b.send(3, ByteArray(4))
        engine.advance()
        assertEquals(1L, c.receive()?.source)
        assertNull(c.receive())
        engine.advance()
        assertEquals(2L, c.receive()?.source)
        engine.advance()
        assertSame(c, engine.nextReady())
        assertNull(engine.nextReady())
        repeat(2) { assertEquals(1L, c.receive()?.source) }
        assertEquals(0, engine.pendingCopies)
    }

    @Test
    fun `zero length frames cost slots and stalled receivers cannot grow queues`() {
        val engine = FrameEngine(FrameLimits(queueDepth = 2, maxPendingCopies = 3))
        val bus = engine.segment(LinkCapacity(framesPerTick = 1))
        val a = bus.attach(1)
        val b = bus.attach(2)
        val empty = ByteArray(0)
        repeat(2) { assertEquals(SendResult.ACCEPTED, a.send(2, empty)) }
        assertEquals(SendResult.QUEUE_FULL, a.send(2, empty))
        engine.advance()
        assertEquals(1L, engine.delivered)
        assertEquals(SendResult.ACCEPTED, a.send(2, empty))
        assertEquals(SendResult.CAPACITY, b.send(1, empty))
        engine.advance()
        repeat(1000) {
            engine.advance()
            assertEquals(2, engine.pendingCopies)
            assertEquals(SendResult.ACCEPTED, a.send(2, empty))
        }
        assertEquals(1000L, engine.overflowDrops)
        b.detach()
        engine.advance()
        assertEquals(0, engine.pendingCopies)
        assertNull(engine.nextReady())
    }

    @Test
    fun `unplugging either end invalidates outstanding work even after reusing the same address`() {
        for (removeSender in listOf(false, true)) {
            val engine = FrameEngine()
            val segment = engine.segment(LinkCapacity(framesPerTick = 1, delayTicks = 3))
            val a = segment.attach(1)
            val b = segment.attach(2)
            val independent = engine.segment()
            val peer = independent.attach(2)
            independent.attach(1).send(2, byteArrayOf(0))
            repeat(2) { a.send(2, byteArrayOf(1)) }
            engine.advance()
            val removed = if (removeSender) a else b
            removed.detach()
            val replacement = segment.attach(removed.id)
            assertFalse(removed.attached)
            assertEquals(SendResult.DETACHED, removed.send(1, ByteArray(0)))
            repeat(4) { engine.advance() }
            assertNull(replacement.receive())
            assertNull(b.receive())
            assertContentEquals(byteArrayOf(0), peer.receive()?.data)
            assertEquals(2L, engine.staleDrops)
            assertEquals(0L, engine.pendingBytes)
            assertEquals(0, engine.pendingCopies)
        }
    }

    @Test
    fun `replaying traffic and segment changes preserves order and accounting`() {
        fun run(): List<Long> {
            val engine = FrameEngine()
            val bus = engine.segment(LinkCapacity(framesPerTick = 2))
            val senders = List(4) { bus.attach(it.toLong()) }
            val sink = bus.attach(5)
            val log = mutableListOf<Long>()
            repeat(20) { tick ->
                if (tick == 6) senders[2].detach()
                for (port in senders) port.send(5, byteArrayOf(tick.toByte()))
                engine.advance()
                while (true) {
                    val message = sink.receive() ?: break
                    log += engine.tick * 10000 + message.source * 100 + message.data.single()
                }
            }
            assertTrue(engine.staleDrops > 0)
            return log
        }
        val trace = run()
        assertEquals(40, trace.size)
        assertEquals(trace, run())
    }
}
