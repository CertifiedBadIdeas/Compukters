/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.lang.runtime.vm

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class FleetEventTest {
    @Test
    fun `autonomous accounting preserves execution costs and rejects malformed limits and reasons`() {
        val wire =
            ByteBuffer
                .allocate(47)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(19)
                .putLong(7)
                .putLong(12)
                .putLong(3)
                .put(0)
                .putLong(1234)
                .putInt(97)
                .putInt(15)
                .putInt(31)
                .put(7)
                .array()
        assertEquals(
            FleetEvent.Quiescent(
                7,
                12,
                3,
                false,
                FleetFrameProgress(1234, 97, 15, 31, FleetWaitReason.INSPECTION),
            ),
            FleetEventWire.decode(wire),
        )
        for (end in 0 until wire.size) assertFails { FleetEventWire.decode(wire.copyOf(end)) }
        assertFails { FleetEventWire.decode(wire + byteArrayOf(0)) }
        for (offset in listOf(37, 41, 45, 46)) {
            val malformed = wire.copyOf()
            malformed[offset] = 255.toByte()
            assertFails { FleetEventWire.decode(malformed) }
        }
    }

    @Test
    fun `buffer decoder honors position limit and tags for heap direct and read only views`() {
        val wires =
            listOf(
                ByteBuffer
                    .allocate(26)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put(8)
                    .putLong(7)
                    .putLong(12)
                    .putLong(3)
                    .put(1)
                    .array(),
                ByteBuffer
                    .allocate(9)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put(6)
                    .putLong(7)
                    .array(),
                ByteBuffer
                    .allocate(9)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put(7)
                    .putLong(7)
                    .array(),
                ByteBuffer
                    .allocate(12)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put(3)
                    .putLong(7)
                    .put("bad".encodeToByteArray())
                    .array(),
                byteArrayOf(5) + "bad".encodeToByteArray(),
                ByteBuffer
                    .allocate(26)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put(0)
                    .putLong(7)
                    .putLong(9)
                    .put(13)
                    .putLong(3)
                    .array(),
            )
        for (wire in wires) {
            val expected = FleetEventWire.decode(wire)
            for (storage in listOf(ByteBuffer.allocate(wire.size + 8), ByteBuffer.allocateDirect(wire.size + 8))) {
                storage.position(3).put(wire).put(127)
                for (input in listOf(storage, storage.asReadOnlyBuffer())) {
                    input.clear().position(3).limit(3 + wire.size)
                    input.order(ByteOrder.BIG_ENDIAN)
                    assertEquals(expected, FleetEventWire.decode(input))
                    assertEquals(input.limit(), input.position())
                }
            }
        }
    }

    @Test
    fun `reusable buffer validates the current event length instead of its capacity`() {
        val wire =
            ByteBuffer
                .allocate(26)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(8)
                .putLong(7)
                .putLong(12)
                .putLong(3)
                .put(1)
                .array()
        val input = ByteBuffer.allocateDirect(1_048_577).put(wire)
        for (length in 0 until wire.size) {
            assertFails { FleetEventWire.decode(input.clear().limit(length)) }
        }
        assertFails { FleetEventWire.decode(input.clear().limit(wire.size + 1)) }
        assertFails { FleetEventWire.decode(input.clear()) }
        assertEquals(FleetEvent.Quiescent(7, 12, 3, true), FleetEventWire.decode(input.clear().limit(wire.size)))
    }

    @Test
    fun `detach state validates scopes output and timer ownership`() {
        fun wire(
            scopes: List<Long> = listOf(0, 7),
            redstone: Int = 9,
            timerScope: Long = 7,
        ): ByteArray =
            ByteBuffer
                .allocate(21 + scopes.size * 8 + 32)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(18)
                .putLong(3)
                .putInt(redstone)
                .putInt(scopes.size)
                .apply { scopes.forEach(::putLong) }
                .putInt(1)
                .putInt(1)
                .putLong(2)
                .putLong(timerScope)
                .putInt(8)
                .putLong(4)
                .array()
        val event = FleetEventWire.decode(wire()) as FleetEvent.Detached
        assertEquals(FleetDetachedState(listOf(0, 7), 9), event.state)
        assertEquals(7L, event.timers.single().scope)
        for (size in wire().indices) assertFails { FleetEventWire.decode(wire().copyOf(size)) }
        assertFails { FleetEventWire.decode(wire() + 0) }
        for (scopes in listOf(emptyList(), listOf(-1L), listOf(0L, 0L), listOf(1L, 0L), (0L..32).toList())) {
            assertFails { FleetEventWire.decode(wire(scopes)) }
        }
        assertFails { FleetEventWire.decode(wire(redstone = -1)) }
        assertFails { FleetEventWire.decode(wire(timerScope = 8)) }
    }

    @Test
    fun `quiescent report validates pending timer flag`() {
        fun wire(flag: Int) =
            ByteBuffer
                .allocate(26)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(8)
                .putLong(7)
                .putLong(12)
                .putLong(3)
                .put(flag.toByte())
                .array()
        assertEquals(FleetEvent.Quiescent(7, 12, 3, true), FleetEventWire.decode(wire(1)))
        assertEquals(FleetEvent.Quiescent(7, 12, 3, false), FleetEventWire.decode(wire(0)))
        assertFails { FleetEventWire.decode(wire(2)) }
        for (size in 0 until 26) assertFails { FleetEventWire.decode(wire(1).copyOf(size)) }
        assertFails { FleetEventWire.decode(wire(1) + 0) }
    }

    @Test
    fun `compilation event decodes checked source snapshot`() {
        val path = "/home/main.kt".encodeToByteArray()
        val source = "fun main() = 42".encodeToByteArray()
        val wire =
            ByteBuffer
                .allocate(1 + 16 + 2 + 8 + 4 + 4 + path.size + 4 + source.size)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(9)
                .putLong(7)
                .putLong(12)
                .putShort(1)
                .putLong(3)
                .putInt(1)
                .putInt(path.size)
                .put(path)
                .putInt(source.size)
                .put(source)
                .array()
        val event = FleetEventWire.decode(wire) as FleetEvent.Compilation
        assertEquals(7L, event.machine)
        assertEquals(12L, event.tick)
        assertEquals(3L, event.request.token)
        assertEquals(
            "/home/main.kt",
            event.request.sources
                .single()
                .path,
        )
        kotlin.test.assertContentEquals(
            source,
            event.request.sources
                .single()
                .utf8Bytes(),
        )
        for (size in 0 until wire.size) assertFails { FleetEventWire.decode(wire.copyOf(size)) }
        assertFails { FleetEventWire.decode(wire + 0) }
        val input = ByteBuffer.allocateDirect(wire.size).put(wire).flip()
        val owned = FleetEventWire.decode(input) as FleetEvent.Compilation
        input.clear().put(ByteArray(wire.size))
        kotlin.test.assertContentEquals(
            source,
            owned.request.sources
                .single()
                .utf8Bytes(),
        )
    }

    @Test
    fun `deployment events validate results and preserve failures`() {
        fun wire(
            kind: Int,
            status: Int,
            value: Long,
        ): ByteArray =
            ByteBuffer
                .allocate(30)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(17)
                .putLong(7)
                .putLong(8)
                .put(kind.toByte())
                .putInt(status)
                .putLong(value)
                .array()
        val prepared = wire(0, 0, 9)
        assertEquals(
            FleetEvent.Deployment(7, 8, FleetDeploymentResult.Prepared(9)),
            FleetEventWire.decode(prepared),
        )
        assertEquals(
            FleetEvent.Deployment(7, 8, FleetDeploymentResult.Revision(VmExecutableRevision.Absent)),
            FleetEventWire.decode(wire(1, 0, 0)),
        )
        assertEquals(
            FleetEvent.Deployment(7, 8, FleetDeploymentResult.Failed(FleetDeploymentFailure.BUSY)),
            FleetEventWire.decode(wire(4, 38, 0)),
        )
        for (size in 0 until prepared.size) assertFails { FleetEventWire.decode(prepared.copyOf(size)) }
        assertFails { FleetEventWire.decode(prepared + 0) }
        assertFails { FleetEventWire.decode(wire(0, 0, 0)) }
        assertFails { FleetEventWire.decode(wire(4, 38, 9)) }
        assertFails { FleetEventWire.decode(wire(4, 0, 0)) }
    }

    @Test
    fun `detached timer event validates lengths identities and remaining duration`() {
        fun wire(
            remaining: Long = 1,
            duplicate: Boolean = false,
        ): ByteArray {
            val count = if (duplicate) 2 else 1
            val buffer =
                ByteBuffer
                    .allocate(13 + count * 32)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put(16)
                    .putLong(7)
                    .putInt(count)
            repeat(count) {
                buffer
                    .putInt(2)
                    .putLong(19)
                    .putLong(3)
                    .putInt(2)
                    .putLong(remaining)
            }
            return buffer.array()
        }
        val encoded = wire()
        assertEquals(
            FleetEvent.Detached(7, listOf(FleetTimer(VmHostRequestIdentity(2, 19), 3, 2, 1))),
            FleetEventWire.decode(encoded),
        )
        for (size in 0 until encoded.size) assertFails { FleetEventWire.decode(encoded.copyOf(size)) }
        assertFails { FleetEventWire.decode(encoded + 0) }
        assertFails { FleetEventWire.decode(wire(remaining = 3)) }
        assertFails { FleetEventWire.decode(wire(duplicate = true)) }
    }

    @Test
    fun `scope cancellation preserves machine scope and identities and rejects malformed messages`() {
        val wire =
            ByteBuffer
                .allocate(33)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(4)
                .putLong(7)
                .putLong(3)
                .putInt(1)
                .putInt(2)
                .putLong(19)
                .array()
        assertEquals(
            FleetEvent.ScopeStopped(7, 3, listOf(VmHostRequestIdentity(2, 19))),
            FleetEventWire.decode(wire),
        )
        for (size in 0 until wire.size) assertFails { FleetEventWire.decode(wire.copyOf(size)) }
        assertFails { FleetEventWire.decode(wire + 0) }
    }

    @Test
    fun `stop event carries final generation and rejects old or malformed encodings`() {
        fun wire(
            generation: Long = 0x1_0000_0002L,
            duplicate: Boolean = false,
        ): ByteArray {
            val count = if (duplicate) 2 else 1
            val buffer =
                ByteBuffer
                    .allocate(21 + 12 * count)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .put(2)
                    .putLong(7)
                    .putLong(generation)
                    .putInt(count)
            repeat(count) { buffer.putInt(2).putLong(19) }
            return buffer.array()
        }
        val encoded = wire()
        assertEquals(
            FleetEvent.Stopped(7, listOf(VmHostRequestIdentity(2, 19)), 0x1_0000_0002L),
            FleetEventWire.decode(encoded),
        )
        for (size in 0 until encoded.size) assertFails { FleetEventWire.decode(encoded.copyOf(size)) }
        assertFails { FleetEventWire.decode(encoded + 0) }
        assertFails { FleetEventWire.decode(wire(generation = -1)) }
        assertFails { FleetEventWire.decode(wire(duplicate = true)) }
        val old =
            ByteBuffer
                .allocate(13)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(2)
                .putLong(7)
                .putInt(0)
                .array()
        assertFails { FleetEventWire.decode(old) }
        val wrongCount = encoded.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(17, -1) }
        assertFails { FleetEventWire.decode(wrongCount) }
    }

    @Test
    fun `machine errors retain their source`() {
        val wire =
            ByteBuffer
                .allocate(12)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(3)
                .putLong(7)
                .put("bad".encodeToByteArray())
                .array()
        assertEquals(FleetEvent.Error(7, "bad"), FleetEventWire.decode(wire))
        assertFails { FleetEventWire.decode(wire.copyOf(8)) }
    }

    @Test
    fun `process event uses the existing outcome decoder`() {
        val wire =
            ByteBuffer
                .allocate(26)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put(0)
                .putLong(7)
                .putLong(9)
                .put(13)
                .putLong(3)
                .array()
        assertEquals(FleetEvent.Outcome(7, 9, VmOutcome.ProcessEntered(3)), FleetEventWire.decode(wire))
    }
}
