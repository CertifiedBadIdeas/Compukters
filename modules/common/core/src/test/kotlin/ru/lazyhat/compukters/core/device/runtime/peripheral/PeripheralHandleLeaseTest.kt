/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.device.runtime.peripheral

import ru.lazyhat.compukters.api.addon.ResourceCheckpointWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PeripheralHandleLeaseTest {
    private class Device : PeripheralHandleLease {
        var valid = true
        var acquisitions = 0
        var releases = 0
        var busy = false

        override fun acquire() {
            if (busy) throw PeripheralFailure(ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind.UNAVAILABLE, "Busy")
            acquisitions += 1
        }

        override fun release() {
            releases += 1
        }
    }

    private class Fixture(
        shared: Boolean = false,
    ) {
        val device = Device()
        val contract =
            PeripheralContract<Int, Device>("test:lease", "test", "lease", shared) {
                PeripheralEndpoint(device, device, "stamp") { device.valid }
            }
        val session =
            PeripheralSession(
                listOf(contract),
                discover = { listOf(PeripheralIdentity("test", 1, "lease")) },
                side = { listOf(PeripheralIdentity("test", 1, "lease")) },
                lookupName = { _, _ -> PeripheralIdentity("test", 1, "lease") },
                decodeLocation = { it.single().toInt() },
            )
    }

    @Test
    fun `snapshot inspection never acquires a device and duplicate handles acquire only once`() {
        val f = Fixture()
        val snapshot = f.session.openSnapshot(f.contract.id)
        assertEquals(1, f.session.snapshotSize(snapshot))
        assertEquals(0, f.device.acquisitions)
        val handle = f.session.snapshotGet(snapshot, 0)
        assertEquals(handle, f.session.named(f.contract.id, "device"))
        assertEquals(1, f.device.acquisitions)
        f.session.closeSnapshot(snapshot)
        assertEquals(0, f.device.releases)
        f.session.close(f.contract, handle)
        assertEquals(1, f.device.releases)
        f.session.reset()
        assertEquals(1, f.device.releases)
    }

    @Test
    fun `passive expiry releases exactly once and stale handle stays invalid`() {
        val f = Fixture()
        val handle = f.session.at(f.contract.id, 0)
        f.device.valid = false
        f.session.expire()
        f.session.expire()
        assertEquals(1, f.device.releases)
        f.device.valid = true
        assertFailsWith<PeripheralFailure> { f.session.endpoint(f.contract, handle) }
        f.session.reset()
        assertEquals(1, f.device.releases)
    }

    @Test
    fun `failed acquisition does not retain a handle or release another owners lease`() {
        val f = Fixture()
        f.device.busy = true
        assertFailsWith<PeripheralFailure> { f.session.named(f.contract.id, "device") }
        f.session.reset()
        assertEquals(0, f.device.acquisitions)
        assertEquals(0, f.device.releases)
        f.device.busy = false
        f.session.named(f.contract.id, "device")
        f.session.reset()
        assertEquals(1, f.device.acquisitions)
        assertEquals(1, f.device.releases)
    }

    @Test
    fun `invalid device access releases ownership without waiting for polling`() {
        val f = Fixture()
        val handle = f.session.at(f.contract.id, 0)
        f.device.valid = false
        assertFailsWith<PeripheralFailure> { f.session.endpoint(f.contract, handle) }
        assertEquals(1, f.device.releases)
        f.session.reset()
        assertEquals(1, f.device.releases)
    }

    @Test
    fun `old checkpoints only reclaim devices still registered as exclusive`() {
        val writer = ResourceCheckpointWriter()
        writer.int(2)
        writer.int(2) // next handle
        writer.int(1) // next snapshot
        writer.int(1) // one retained handle
        writer.int(1)
        writer.text("test:lease", 128)
        writer.bytes(byteArrayOf(1), 256)
        writer.text("stamp", 128)
        writer.int(0) // no open snapshots
        val saved = writer.finish()
        for (shared in listOf(false, true)) {
            val f = Fixture(shared)
            f.session.restoreCheckpoint(saved)
            assertEquals(f.device, f.session.endpoint(f.contract, 1))
            assertEquals(!shared, f.session.controls(f.contract))
            assertEquals(if (shared) 0 else 1, f.device.acquisitions)
            f.session.reset()
        }
    }

    @Test
    fun `shared discovery and checkpoint distinguish a reader from its controller`() {
        val device = Device()
        val ownership = PeripheralOwnership()
        val contract =
            PeripheralContract<Int, Device>("test:shared", "test", "lease", true) {
                PeripheralEndpoint(device, device, "stamp") { device.valid }
            }

        fun process() =
            PeripheralSession(
                listOf(contract),
                discover = { listOf(PeripheralIdentity("test", 1, "lease")) },
                side = { listOf(PeripheralIdentity("test", 1, "lease")) },
                lookupName = { _, _ -> null },
                ownership = ownership,
                encodeLocation = { byteArrayOf(it.toByte()) },
                decodeLocation = { it.single().toInt() },
            )

        val a = process()
        val b = process()
        val snapshot = a.openSnapshot(contract.id)
        val x = a.snapshotGet(snapshot, 0)
        a.closeSnapshot(snapshot)
        val y = b.at(contract.id, 0)
        assertEquals(0, device.acquisitions)
        device.busy = true
        assertFailsWith<PeripheralFailure> { a.acquireControl(contract, x) }
        device.busy = false
        assertEquals(true, a.acquireControl(contract, x))
        assertEquals(false, a.acquireControl(contract, x))
        assertEquals(device, b.endpoint(contract, y))
        assertEquals(true, a.controls(contract))
        assertEquals(false, b.controls(contract))
        b.releaseControl(contract, y)
        assertEquals(0, device.releases)
        assertFailsWith<PeripheralFailure> { b.acquireControl(contract, y) }
        val controller = a.checkpoint()
        val reader = b.checkpoint()
        a.reset()
        b.reset()
        b.restoreCheckpoint(reader)
        a.restoreCheckpoint(controller)
        assertFailsWith<PeripheralFailure> { process().restoreCheckpoint(controller) }
        assertEquals(2, device.acquisitions)
        assertFailsWith<PeripheralFailure> { b.acquireControl(contract, y) }
        a.releaseControl(contract, x)
        assertEquals(false, a.controls(contract))
        assertEquals(device, a.endpoint(contract, x))
        b.acquireControl(contract, y)
        a.close(contract, x)
        assertEquals(2, device.releases)
        device.valid = false
        ownership.expire()
        device.valid = true
        assertFailsWith<PeripheralFailure> { b.acquireControl(contract, y) }
        b.reset()
        assertEquals(3, device.releases)
    }
}
