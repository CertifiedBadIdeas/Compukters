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

import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FrameProgramHostTest {
    private val id = VmHostRequestIdentity(1, 1)

    private fun request(
        operation: Int,
        vararg args: VmValue,
    ) = ProgramAddonRequest(id, ComputerNetworkProgramHost.SCHEMA.identity, operation, args.toList())

    private fun batch(
        peer: Long,
        count: Int,
        vararg data: Byte,
    ) = ByteBuffer
        .allocate(10 + data.size)
        .put(1)
        .put(count.toByte())
        .putLong(peer)
        .put(data)
        .array()

    private fun FrameProgramHost.send(bytes: ByteArray) =
        assertIs<ProgramAddonDispatch.Completed>(dispatch(request(1, VmValue.ByteArrayValue(bytes)))).response

    private fun FrameProgramHost.read() = assertIs<ProgramAddonDispatch.Completed>(dispatch(request(2))).response

    @Test
    fun `invalid or over-budget batches have no partial delivery`() {
        val engine = FrameEngine(FrameLimits(queueDepth = 3, maxPendingBytes = 4, maxCopiesPerTick = 3))
        val bus = engine.segment()
        val host = FrameProgramHost(bus.attach(1))
        val peer = bus.attach(2)
        for (invalid in listOf(
            ByteArray(9),
            batch(2, 0),
            batch(2, 17),
            batch(2, 2, 1),
            batch(2, 1).apply { this[0] = 2 },
            batch(2, 2, 1, 2, 3, 4, 5, 6),
            batch(3, 1, 0),
        )) {
            assertIs<HostResponse.Failure>(host.send(invalid))
            assertEquals(0, engine.pendingCopies)
        }
        assertSame(HostResponse.UnitSuccess, host.send(batch(2, 2, 1, 2, 3, 4)))
        assertIs<HostResponse.Failure>(host.send(batch(2, 2)))
        assertEquals(2, engine.pendingCopies)
        assertSame(HostResponse.UnitSuccess, host.send(batch(2, 1)))
        engine.advance()
        assertContentEquals(byteArrayOf(1, 2), peer.receive()?.data)
        assertContentEquals(byteArrayOf(3, 4), peer.receive()?.data)
        assertContentEquals(ByteArray(0), peer.receive()?.data)
        assertNull(peer.receive())
        assertEquals(0L, engine.pendingBytes)
    }

    @Test
    fun `receiving preserves source and size boundaries when a batch splits across ticks`() {
        val engine = FrameEngine()
        val bus = engine.segment(LinkCapacity(framesPerTick = 2))
        val sender = FrameProgramHost(bus.attach(101))
        val port = bus.attach(202)
        val receiver = FrameProgramHost(port)
        assertSame(ProgramAddonDispatch.Pending, receiver.dispatch(request(2)))
        assertIs<HostResponse.Failure>(receiver.read())
        assertTrue(receiver.poll(1).isEmpty())
        assertSame(HostResponse.UnitSuccess, sender.send(batch(202, 3, 1, 2, 3)))
        engine.advance()
        assertSame(port, engine.nextReady())
        val result = receiver.poll(1).single()
        assertEquals(id, result.identity)
        assertContentEquals(batch(101, 2, 1, 2), assertIs<HostResponse.ByteArraySuccess>(result.response).value)
        val other = bus.attach(303)
        other.send(202, byteArrayOf(4))
        other.send(202, byteArrayOf(5, 6))
        repeat(2) { engine.advance() }
        for (expected in listOf(batch(101, 1, 3), batch(303, 1, 4), batch(303, 1, 5, 6))) {
            assertContentEquals(expected, assertIs<HostResponse.ByteArraySuccess>(receiver.read()).value)
        }
        assertEquals(0, engine.pendingCopies)
    }

    @Test
    fun `an oversized raw frame cannot wedge a receiver or leak through a replacement`() {
        val engine = FrameEngine()
        val bus = engine.segment()
        val a = bus.attach(1)
        val b = bus.attach(2)
        val host = FrameProgramHost(b)
        a.send(2, ByteArray(4096))
        a.send(2, ByteArray(4086))
        engine.advance()
        assertIs<HostResponse.Failure>(host.read())
        assertEquals(4096, assertIs<HostResponse.ByteArraySuccess>(host.read()).value.size)
        assertSame(ProgramAddonDispatch.Pending, host.dispatch(request(2)))
        b.detach()
        val next = bus.attach(2)
        a.send(2, byteArrayOf(7))
        engine.advance()
        assertIs<HostResponse.Failure>(host.poll(1).single().response)
        assertTrue(host.poll(1).isEmpty())
        assertContentEquals(byteArrayOf(7), next.receive()?.data)
    }
}
