/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.lang.runtime.vm

import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostOperationSchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.capability.HostValueType
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import ru.lazyhat.compukters.lang.runtime.fs.VmFileSystemReadFailure
import ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath
import ru.lazyhat.compukters.lang.runtime.fs.WorldFileSystemStore
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JniExperimentalFleetIntegrationTest {
    @Test
    fun `native network rejects unknown members without advancing its clock`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val config = ExperimentalFleetConfig(1, 32, 32, 128, 64, 64, 32, executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES)
        JniBridge.open(library).openExperimentalFleet(config).use { fleet ->
            val network = ExperimentalFleetNetwork(fleet as ExperimentalFleetNetworkTransport)
            val initial = network.configure(emptyList())
            assertEquals(0L, initial.tick)
            kotlin.test.assertFails { network.configure(listOf(FleetNetworkPort(42, 1, 1))) }
            kotlin.test.assertFails { network.moveRadios(mapOf(42L to RadioPosition(1, 0, 0, 0))) }
            assertEquals(initial, network.status())
            assertEquals(initial.copy(tick = 1), network.advance())
            val masks = mutableMapOf<Long, Int>()
            network.advanceWithTraffic(setOf(7L, 15L), { id, mask -> masks[id] = mask }) { _, _, _ -> error("idle traffic") }
            assertEquals(mapOf(7L to 0, 15L to 0), masks)
            assertEquals(2L, network.status().tick)
        }
    }

    @Test
    fun `autonomous frame resumes inspection and host reply without another grant`() = resumeHostReply(false)

    @Test
    fun `fleet clock resumes inspection and host reply through the native transport`() = resumeHostReply(true)

    private fun resumeHostReply(clock: Boolean) {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.host.fixture"))).readBytes()
        val capability = CapabilityIdentity("app", "entry", 1, 2)
        val schema = HostCapabilitySchema(capability, listOf(HostOperationSchema(emptyList(), HostValueType.UNIT, true)))
        val bridge = JniBridge.open(library)
        val fleet =
            bridge.openExperimentalFleet(
                ExperimentalFleetConfig(
                    1,
                    32,
                    32,
                    128,
                    64,
                    64,
                    32,
                    ExperimentalRequestInspection(capability, 0, "request exceeds budget"),
                    executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES,
                ),
            )
        val session = VmSession.open(artifact, listOf(schema), bridge)
        val machine = session.transferToFleet(fleet)
        val deadline = System.nanoTime() + 5_000_000_000L

        fun nextEvent(): ExperimentalFleetEvent {
            while (System.nanoTime() < deadline) {
                fleet.poll()?.let { return it }
                Thread.yield()
            }
            error("timed out waiting for autonomous fleet event")
        }
        try {
            assertEquals(FleetExecutionMode.AUTONOMOUS_FRAMES, fleet.executionMode)
            val network = ExperimentalFleetNetwork(fleet as ExperimentalFleetNetworkTransport)
            val pos = RadioPosition(2, 0, 0, 0)
            val before =
                network.configure(
                    listOf(
                        FleetNetworkPort(machine, 1, 1),
                        FleetNetworkPort(machine, 2, 2, directional = true, index = 2, radio = pos),
                    ),
                )
            assertEquals(before, network.moveRadios(mapOf(machine to pos.copy(x = -65, y = 124, z = 99))))
            if (clock) {
                val packet = ExperimentalFleetClockPacket(1)
                packet.beginRoster()
                packet.member(machine, demand = true, receipt = true, gated = true)
                val transport = fleet as ExperimentalFleetClockTransport
                assertTrue(packet.publish(transport, 1, 256, 1024, 1_000_000_000L, deadline - System.nanoTime(), fuel = 512))
                packet.release(transport, machine, 1)
            } else {
                fleet.grantFrame(machine, 1, 256, 1_000_000_000L, deadline)
            }
            val inspection = nextEvent() as ExperimentalFleetEvent.Inspection
            // Waiting reports are observations; consuming them does not revoke credit.
            val waiting = nextEvent() as ExperimentalFleetEvent.Quiescent
            assertEquals(FleetWaitReason.INSPECTION, waiting.frame?.reason)
            assertTrue(requireNotNull(waiting.frame).instructionsLeft > 0)
            fleet.resolveCost(machine, inspection.request.identity, 1)
            var event = nextEvent()
            while (event is ExperimentalFleetEvent.Quiescent) event = nextEvent()
            assertTrue((event as ExperimentalFleetEvent.Outcome).outcome is VmOutcome.HostRequestBatch)
            fleet.reply(machine, inspection.request.identity, HostResponse.UnitSuccess)
            event = nextEvent()
            while (event is ExperimentalFleetEvent.Quiescent) event = nextEvent()
            assertEquals(VmOutcome.Halted(null), (event as ExperimentalFleetEvent.Outcome).outcome)
        } finally {
            fleet.stop(machine)
            while (nextEvent() !is ExperimentalFleetEvent.Stopped) { }
            session.close()
            fleet.close()
        }
    }

    @Test
    fun `scalar batch reports each admission and rejects malformed suffix before any command`() {
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.timer.fixture"))).readBytes()
        JniBridge.open(Path.of(requireNotNull(System.getProperty("compukter.jni.library")))).let { bridge ->
            bridge.openExperimentalFleet(ExperimentalFleetConfig(1, 32, 32, 128, 64, 64, 32, coordinatedTurns = true)).use { fleet ->
                val transport = fleet as ExperimentalFleetCommandTransport
                val first = VmSession.open(artifact, bridge)
                val second = VmSession.open(artifact, bridge)
                val one = first.transferToFleet(fleet)
                val two = second.transferToFleet(fleet)
                val batch = ExperimentalFleetCommandBatch()
                batch.redstoneInput(one, 1)
                batch.redstoneInput(two, 2)
                batch.transportBuffer.putInt(8 + 40 + 8, 99)
                kotlin.test.assertFailsWith<VmBridgeException> { transport.submitCommands(batch) }
                assertEquals(ExperimentalFleetCommandBatch.NOT_ATTEMPTED, batch.result(0))
                batch.clear()
                batch.grant(one, 1, 128, Long.MAX_VALUE)
                batch.grant(Long.MAX_VALUE, 1, 128, Long.MAX_VALUE)
                batch.grant(two, 1, 128, Long.MAX_VALUE)
                transport.submitCommands(batch)
                assertEquals(0, batch.result(0))
                assertEquals(1, batch.result(1))
                assertEquals(0, batch.result(2))
                val quiescent = mutableSetOf<Long>()
                val deadline = System.nanoTime() + 10_000_000_000L
                while (quiescent.size < 2 && System.nanoTime() < deadline) {
                    val event = fleet.poll()
                    if (event is ExperimentalFleetEvent.Quiescent) quiescent += event.machine
                    if (event == null) Thread.yield()
                }
                assertEquals(setOf(one, two), quiescent)
                batch.clear()
                batch.redstoneInput(one, 1)
                batch.redstoneInput(one, 2)
                kotlin.test.assertFailsWith<VmBridgeException> { transport.submitCommands(batch) }
                assertEquals(ExperimentalFleetCommandBatch.NOT_ATTEMPTED, batch.result(0))
                fleet.stop(one, independent = true)
                fleet.stop(two, independent = true)
                val stopped = mutableSetOf<Long>()
                while (stopped.size < 2 && System.nanoTime() < deadline) {
                    for (machine in listOf(one, two)) {
                        if (machine !in stopped &&
                            fleet.pollLifecycle(machine) is ExperimentalFleetEvent.Stopped
                        ) {
                            stopped += machine
                        }
                    }
                    Thread.yield()
                }
                assertEquals(setOf(one, two), stopped)
                first.close()
                second.close()
            }
        }
    }

    @Test
    fun `checkpoint detach settles ordinary and inspected requests without polling unrelated output`() {
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.host.fixture"))).readBytes()
        val timer = Path.of(requireNotNull(System.getProperty("compukters.fleet.timer.fixture"))).readBytes()
        val capability = CapabilityIdentity("app", "entry", 1, 2)
        val schema = HostCapabilitySchema(capability, listOf(HostOperationSchema(emptyList(), HostValueType.UNIT, true)))
        for (inspect in listOf(false, true)) {
            JniBridge.open(Path.of(requireNotNull(System.getProperty("compukter.jni.library")))).let { bridge ->
                bridge
                    .openExperimentalFleet(
                        ExperimentalFleetConfig(
                            1,
                            32,
                            1,
                            128,
                            64,
                            64,
                            32,
                            if (inspect) ExperimentalRequestInspection(capability, 0, "over budget") else null,
                            coordinatedTurns = true,
                        ),
                    ).use { fleet ->
                        val session = VmSession.open(artifact, listOf(schema), bridge)
                        val observer = VmSession.open(timer, bridge)
                        val machine = session.transferToFleet(fleet)
                        val other = observer.transferToFleet(fleet)
                        val deadline = System.nanoTime() + 10_000_000_000L

                        fun next(lifecycle: Long? = null): ExperimentalFleetEvent {
                            while (System.nanoTime() < deadline) {
                                (if (lifecycle == null) fleet.poll() else fleet.pollLifecycle(lifecycle))?.let { return it }
                                Thread.yield()
                            }
                            error("timed out waiting for checkpoint lifecycle")
                        }
                        kotlin.test.assertFailsWith<IllegalArgumentException> { fleet.detachForCheckpoint(machine, -1) }
                        fleet.grant(machine, 1, 512)
                        val request = next()
                        assertTrue(
                            if (inspect) {
                                request is ExperimentalFleetEvent.Inspection
                            } else {
                                request is ExperimentalFleetEvent.Outcome &&
                                    request.outcome is VmOutcome.HostRequestBatch
                            },
                        )
                        val before = next() as ExperimentalFleetEvent.Quiescent
                        val generation = fleet.eventGeneration()
                        fleet.resourceSnapshot(other, 42)
                        assertTrue(fleet.waitEvents(generation, 5_000))
                        fleet.detachForCheckpoint(machine, 1)
                        var event = next(machine)
                        while (event !is ExperimentalFleetEvent.Detached) event = next(machine)
                        assertTrue(event.timers.isEmpty())
                        assertEquals(ExperimentalFleetDetachedState(listOf(0), 0), event.state)
                        VmSession.restoreFromFleet(fleet, machine).use { restored ->
                            assertEquals(before.retired, restored.resourceSnapshot().executedInstructions)
                            var outcome = restored.advance(512, 512, 64)
                            repeat(16) {
                                if (outcome is VmOutcome.SliceExhausted) outcome = restored.advance(512, 512, 64)
                            }
                            assertTrue(outcome is VmOutcome.UncaughtException)
                        }
                        val preserved = next() as ExperimentalFleetEvent.Resources
                        assertEquals(other, preserved.machine)
                        assertEquals(42L, preserved.request)
                        fleet.stop(other, independent = true)
                        while (next(other) !is ExperimentalFleetEvent.Stopped) { }
                        observer.close()
                        session.close()
                    }
            }
        }
    }

    @Test
    fun `independent stop returns generation after accepted deployment with ordinary output full`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.timer.fixture"))).readBytes()
        val header =
            ByteBuffer
                .allocate(16)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put("CPKTSYS\u0000".encodeToByteArray())
                .putShort(1)
                .putShort(0)
                .putInt(0)
                .array()
        val image = header + MessageDigest.getInstance("SHA-256").digest(header)
        val root = Files.createTempDirectory("fleet-stop-generation-").toRealPath()
        val bridge = JniBridge.open(library)
        try {
            WorldFileSystemStore.open(root, bridge).use { store ->
                bridge.openExperimentalFleet(ExperimentalFleetConfig(1, 32, 1, 128, 64, 64, 32)).use { fleet ->
                    assertTrue(!fleet.coordinatedTurns)
                    val id = ComputerId.fromLongs(171, 172)
                    val session = VmSession.openInStore(artifact, store, id, image)
                    val before = session.filesystemGeneration()
                    val observer = VmSession.open(artifact, bridge)
                    val machine = session.transferToFleet(fleet)
                    val other = observer.transferToFleet(fleet)
                    val deadline = System.nanoTime() + 10_000_000_000L

                    fun next(machine: Long? = null): ExperimentalFleetEvent {
                        while (System.nanoTime() < deadline) {
                            (if (machine == null) fleet.poll() else fleet.pollLifecycle(machine))?.let { return it }
                            Thread.yield()
                        }
                        error("timed out waiting for fleet event")
                    }
                    fleet.prepareDeployment(machine, 1, artifact)
                    val candidate =
                        ((next() as ExperimentalFleetEvent.Deployment).result as ExperimentalFleetDeploymentResult.Prepared)
                            .candidate
                    val published = fleet.eventGeneration()
                    fleet.resourceSnapshot(other, 2)
                    assertTrue(fleet.waitEvents(published, 5_000))
                    fleet.installDeployment(machine, 3, VmVirtualPath.of("/home/demo"), candidate, VmExecutableRevision.Absent)
                    fleet.stop(machine, independent = true)
                    val stopped = next(machine) as ExperimentalFleetEvent.Stopped
                    assertEquals(machine, stopped.machine)
                    assertEquals(before + 1, stopped.filesystemGeneration)
                    store.flush(id, stopped.filesystemGeneration)
                    assertEquals(stopped.filesystemGeneration, store.durableGeneration(id))
                    val queued = next() as ExperimentalFleetEvent.Resources
                    assertEquals(other, queued.machine)
                    assertEquals(2L, queued.request)
                    fleet.stop(other, independent = true)
                    assertTrue(next(other) is ExperimentalFleetEvent.Stopped)
                    session.close()
                    observer.close()
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `JNI lifecycle copy retries retain the detached session until delivery`() {
        val bridge = JniBridge.open(Path.of(requireNotNull(System.getProperty("compukter.jni.library"))))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.terminal.fixture"))).readBytes()
        val created = bridge.create(artifact, byteArrayOf(1, 0))
        assertEquals(0, created[0].toInt())
        val original = ByteBuffer.wrap(created, 1, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val fleet = LongArray(1)
        val none = byteArrayOf()
        assertEquals(
            0,
            JniExperimentalFleet.create(none, byteArrayOf(1, 0), 0, intArrayOf(1, 32, 1, 64, 64, 64, 16), none, none, none, 0, 0, 0, fleet),
        )
        val machine = LongArray(1)
        assertEquals(0, JniExperimentalFleet.attachSession(fleet[0], original, machine))
        assertEquals(0, JniExperimentalFleet.requestLifecycle(fleet[0], machine[0], 1, 0))
        val written = LongArray(1)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (true) {
            val status = JniExperimentalFleet.pollLifecycle(fleet[0], machine[0], none, written)
            if (status == 10) break
            assertEquals(0, status)
            assertEquals(0L, written[0])
            check(System.nanoTime() < deadline)
            Thread.yield()
        }
        assertEquals(29L, written[0])
        assertEquals(1, JniExperimentalFleet.pollLifecycle(fleet[0], machine[0], none, LongArray(0)))
        assertEquals(10, JniExperimentalFleet.pollLifecycle(fleet[0], machine[0], none, written))
        assertEquals(29L, written[0])
        assertEquals(7, JniExperimentalFleet.restoreSession(fleet[0], machine[0], LongArray(1)))
        assertEquals(7, JniExperimentalFleet.close(fleet[0]))
        val bytes = ByteArray(29)
        assertEquals(0, JniExperimentalFleet.pollLifecycle(fleet[0], machine[0], bytes, written))
        assertEquals(
            ExperimentalFleetEvent.Detached(machine[0], state = ExperimentalFleetDetachedState(listOf(0), 0)),
            ExperimentalFleetEventWire.decode(bytes),
        )
        val restored = LongArray(1)
        assertEquals(0, JniExperimentalFleet.restoreSession(fleet[0], machine[0], restored))
        assertEquals(1, JniExperimentalFleet.restoreSession(fleet[0], machine[0], LongArray(1)))
        assertEquals(6, JniNative.close(original))
        assertEquals(0, JniNative.close(restored[0]))
        assertEquals(0, JniExperimentalFleet.close(fleet[0]))
    }

    @Test
    fun `independent timer detach preserves remaining ticks through readoption`() {
        val bridge = JniBridge.open(Path.of(requireNotNull(System.getProperty("compukter.jni.library"))))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.timer.fixture"))).readBytes()
        val fleet = bridge.openExperimentalFleet(ExperimentalFleetConfig(1, 32, 1, 128, 64, 64, 32, coordinatedTurns = true))
        assertTrue(fleet.coordinatedTurns)
        val session = VmSession.open(artifact, bridge)
        val machine = session.transferToFleet(fleet)
        val deadline = System.nanoTime() + 10_000_000_000L

        fun next(lifecycle: Long? = null): ExperimentalFleetEvent {
            while (System.nanoTime() < deadline) {
                (if (lifecycle == null) fleet.poll() else fleet.pollLifecycle(lifecycle))?.let { return it }
                Thread.yield()
            }
            error("timed out waiting for timer lifecycle")
        }
        fleet.grant(machine, 1, 512)
        assertTrue((next() as ExperimentalFleetEvent.Quiescent).timersPending)
        fleet.detachWithTimers(machine, 2, independent = true)
        val detached = next(machine) as ExperimentalFleetEvent.Detached
        assertEquals(1L, detached.timers.single().remaining)
        val restored = VmSession.restoreFromFleet(fleet, machine)
        val adopted = restored.transferToFleet(fleet, 100, detached.timers)
        fleet.grant(adopted, 100, 512)
        assertTrue((next() as ExperimentalFleetEvent.Quiescent).timersPending)
        fleet.grant(adopted, 101, 512)
        assertTrue((next() as ExperimentalFleetEvent.Outcome).outcome is VmOutcome.Halted)
        fleet.stop(adopted, independent = true)
        while (next(adopted) !is ExperimentalFleetEvent.Stopped) { }
        restored.close()
        session.close()
        fleet.close()
    }

    @Test
    fun `independent detach and stop bypass saturated ordinary output`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.terminal.fixture"))).readBytes()
        val bridge = JniBridge.open(library)
        val fleet = bridge.openExperimentalFleet(ExperimentalFleetConfig(1, 4, 1, 128, 64, 64, 32))
        val first = VmSession.open(artifact, bridge)
        val second = VmSession.open(artifact, bridge)
        val a = first.transferToFleet(fleet)
        val b = second.transferToFleet(fleet)
        val deadline = System.nanoTime() + 10_000_000_000L
        fleet.resourceSnapshot(a, 100)
        fleet.resourceSnapshot(b, 200)
        var accepted = 0
        while (true) {
            check(System.nanoTime() < deadline) { "native output did not saturate" }
            try {
                fleet.resourceSnapshot(a, 300L + accepted)
                accepted++
            } catch (
                _: VmFleetBusyException,
            ) {
                if (accepted >= 4) break else Thread.yield()
            }
        }
        fleet.detach(b, independent = true)
        var observedQuery = false
        var detached = false
        while (!detached) {
            check(System.nanoTime() < deadline) { "detach depended on ordinary polling" }
            when (val event = fleet.pollLifecycle(b)) {
                null -> {
                    Thread.yield()
                }

                is ExperimentalFleetEvent.Resources -> {
                    assertEquals(b, event.machine)
                    assertEquals(200L, event.request)
                    observedQuery = true
                }

                is ExperimentalFleetEvent.Detached -> {
                    assertEquals(b, event.machine)
                    detached = true
                }

                else -> {
                    error("unexpected lifecycle event $event")
                }
            }
        }
        assertTrue(observedQuery, "accepted query was lost on detach")
        VmSession.restoreFromFleet(fleet, b).close()
        fleet.stop(a, independent = true)
        while (fleet.pollLifecycle(a) !is ExperimentalFleetEvent.Stopped) {
            check(System.nanoTime() < deadline) { "stop depended on ordinary polling" }
            Thread.yield()
        }
        assertEquals(100L, (fleet.poll() as ExperimentalFleetEvent.Resources).request)
        first.close()
        second.close()
        fleet.close()
    }

    @Test
    fun `full native mailbox reports retryable contention`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.terminal.fixture"))).readBytes()
        val bridge = JniBridge.open(library)
        val fleet = bridge.openExperimentalFleet(ExperimentalFleetConfig(1, 1, 1, 128, 64, 64, 32))
        val session = VmSession.open(artifact, bridge)
        var machine: Long? = null
        val deadline =
            System.nanoTime() +
                java.util.concurrent.TimeUnit.SECONDS
                    .toNanos(10)
        while (machine == null) {
            check(System.nanoTime() < deadline)
            try {
                machine = session.transferToFleet(fleet)
            } catch (_: VmFleetBusyException) {
                Thread.yield()
            }
        }
        var accepted = 0L
        while (true) {
            check(System.nanoTime() < deadline) { "mailbox did not fill" }
            try {
                fleet.resourceSnapshot(machine, accepted)
                accepted++
            } catch (
                _: VmFleetBusyException,
            ) {
                if (accepted >= 3) break else Thread.yield()
            }
        }
        var sent = false
        var observed = false
        while (!observed) {
            check(System.nanoTime() < deadline) { "mailbox did not recover" }
            if (!sent) {
                try {
                    fleet.resourceSnapshot(machine, 10_000)
                    sent = true
                } catch (_: VmFleetBusyException) {
                }
            }
            val event = fleet.poll()
            if (event is ExperimentalFleetEvent.Resources && event.request == 10_000L) observed = true
            if (event == null) Thread.yield()
        }
        var stopping = false
        var stopped = false
        while (!stopped) {
            check(System.nanoTime() < deadline) { "fleet did not stop" }
            if (!stopping) {
                try {
                    fleet.stop(machine)
                    stopping = true
                } catch (_: VmFleetBusyException) {
                }
            }
            stopped = fleet.poll() is ExperimentalFleetEvent.Stopped
            if (!stopped) Thread.yield()
        }
        session.close()
        fleet.close()
    }

    @Test
    fun `closing an empty fleet releases an event waiter`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val bridge = JniBridge.open(library)
        val fleet = bridge.openExperimentalFleet(ExperimentalFleetConfig(1, 32, 32, 128, 64, 64, 32))
        val generation = fleet.eventGeneration()
        val wait =
            java.util.concurrent.CompletableFuture
                .supplyAsync { fleet.waitEvents(generation, 5_000) }
        kotlin.test.assertFailsWith<java.util.concurrent.TimeoutException> { wait.get(100, java.util.concurrent.TimeUnit.MILLISECONDS) }
        fleet.close()
        assertTrue(!wait.get(5, java.util.concurrent.TimeUnit.SECONDS))
    }

    @Test
    fun `event waiting wakes for work and does not block command submission`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.terminal.fixture"))).readBytes()
        val bridge = JniBridge.open(library)
        val fleet = bridge.openExperimentalFleet(ExperimentalFleetConfig(1, 32, 32, 128, 64, 64, 32))
        val session = VmSession.open(artifact, bridge)
        val machine = session.transferToFleet(fleet)
        val generation = fleet.eventGeneration()
        assertEquals(null, fleet.poll())
        val wait =
            java.util.concurrent.CompletableFuture
                .supplyAsync { fleet.waitEvents(generation, 5_000) }
        kotlin.test.assertFailsWith<java.util.concurrent.TimeoutException> { wait.get(100, java.util.concurrent.TimeUnit.MILLISECONDS) }
        fleet.resourceSnapshot(machine, 42)
        assertTrue(wait.get(5, java.util.concurrent.TimeUnit.SECONDS))
        assertEquals(42L, (fleet.poll() as ExperimentalFleetEvent.Resources).request)
        val nextGeneration = fleet.eventGeneration()
        assertTrue(!fleet.waitEvents(nextGeneration, 0))
        fleet.stop(machine)
        val deadline = System.nanoTime() + 5_000_000_000L
        while (fleet.poll() !is ExperimentalFleetEvent.Stopped) {
            check(System.nanoTime() < deadline)
            Thread.yield()
        }
        session.close()
        fleet.close()
    }

    @Test
    fun `deployment candidates are isolated and survive a revision conflict over JNI`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.timer.fixture"))).readBytes()
        val bridge = JniBridge.open(library)
        val header =
            ByteBuffer
                .allocate(16)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put("CPKTSYS\u0000".encodeToByteArray())
                .putShort(1)
                .putShort(0)
                .putInt(0)
                .array()
        val image = header + MessageDigest.getInstance("SHA-256").digest(header)
        val root = Files.createTempDirectory("fleet-deployment-").toRealPath()
        try {
            WorldFileSystemStore.open(root, bridge).use { store ->
                ExperimentalJniFleet.open(library, 2, 32, 32, 128, 64, 64, 32).use { fleet ->
                    val first = VmSession.openInStore(artifact, store, ComputerId.fromLongs(95, 96), image)
                    val second = VmSession.openInStore(artifact, store, ComputerId.fromLongs(97, 98), image)
                    val a = first.transferToFleet(fleet)
                    val b = second.transferToFleet(fleet)
                    val deadline = System.nanoTime() + 10_000_000_000L

                    fun next(): ExperimentalFleetEvent {
                        while (System.nanoTime() < deadline) {
                            fleet.poll()?.let { return it }
                            Thread.yield()
                        }
                        error("timed out waiting for fleet event")
                    }
                    val path = VmVirtualPath.of("/home/demo")
                    fleet.prepareDeployment(a, 1, artifact)
                    val candidateA =
                        ((next() as ExperimentalFleetEvent.Deployment).result as ExperimentalFleetDeploymentResult.Prepared)
                            .candidate
                    fleet.prepareDeployment(b, 2, artifact)
                    val candidateB =
                        ((next() as ExperimentalFleetEvent.Deployment).result as ExperimentalFleetDeploymentResult.Prepared)
                            .candidate
                    kotlin.test.assertNotEquals(candidateA, candidateB)
                    fleet.installDeployment(b, 3, path, candidateA, VmExecutableRevision.Absent)
                    assertEquals(
                        ExperimentalFleetEvent.Deployment(
                            b,
                            3,
                            ExperimentalFleetDeploymentResult.Failed(ExperimentalFleetDeploymentFailure.INVALID_CANDIDATE),
                        ),
                        next(),
                    )
                    fleet.installDeployment(a, 4, path, candidateA, VmExecutableRevision.Absent)
                    assertTrue((next() as ExperimentalFleetEvent.Deployment).result is ExperimentalFleetDeploymentResult.Installed)
                    fleet.prepareDeployment(a, 5, artifact)
                    val retry =
                        ((next() as ExperimentalFleetEvent.Deployment).result as ExperimentalFleetDeploymentResult.Prepared)
                            .candidate
                    fleet.installDeployment(a, 6, path, retry, VmExecutableRevision.Absent)
                    assertEquals(
                        ExperimentalFleetEvent.Deployment(
                            a,
                            6,
                            ExperimentalFleetDeploymentResult.Failed(ExperimentalFleetDeploymentFailure.BUSY),
                        ),
                        next(),
                    )
                    fleet.deploymentRevision(a, 7, path)
                    val revision =
                        ((next() as ExperimentalFleetEvent.Deployment).result as ExperimentalFleetDeploymentResult.Revision)
                            .revision
                    fleet.installDeployment(a, 8, path, retry, revision)
                    assertTrue((next() as ExperimentalFleetEvent.Deployment).result is ExperimentalFleetDeploymentResult.Installed)
                    fleet.discardDeployment(b, 9, candidateB)
                    assertEquals(ExperimentalFleetEvent.Deployment(b, 9, ExperimentalFleetDeploymentResult.Discarded), next())
                    fleet.stop(a)
                    fleet.stop(b)
                    var stopped = 0
                    while (stopped < 2) if (next() is ExperimentalFleetEvent.Stopped) stopped++
                    first.close()
                    second.close()
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `timer survives checkpoint and resumes on the restored tick`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.timer.fixture"))).readBytes()
        val bridge = JniBridge.open(library)
        val header =
            ByteBuffer
                .allocate(16)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put("CPKTSYS\u0000".encodeToByteArray())
                .putShort(1)
                .putShort(0)
                .putInt(0)
                .array()
        val image = header + MessageDigest.getInstance("SHA-256").digest(header)
        val root = Files.createTempDirectory("fleet-timer-").toRealPath()
        try {
            WorldFileSystemStore.open(root, bridge).use { store ->
                val id = ComputerId.fromLongs(93, 94)
                ExperimentalJniFleet.open(library, 1, 32, 32, 128, 64, 64, 32, coordinatedTurns = true).use { fleet ->
                    val deadline = System.nanoTime() + 10_000_000_000L

                    fun next(): ExperimentalFleetEvent {
                        while (System.nanoTime() < deadline) {
                            fleet.poll()?.let { return it }
                            Thread.yield()
                        }
                        error("timed out waiting for fleet event")
                    }
                    val session = VmSession.openInStore(artifact, store, id, image)
                    val machine = session.transferToFleet(fleet)
                    fleet.grant(machine, 1, 512)
                    assertTrue((next() as ExperimentalFleetEvent.Quiescent).timersPending)
                    fleet.detachWithTimers(machine, 2)
                    val detached = next() as ExperimentalFleetEvent.Detached
                    assertEquals(1, detached.timers.size)
                    assertEquals(1L, detached.timers.single().remaining)
                    val timer = detached.timers.single()
                    val host =
                        ByteBuffer
                            .allocate(32)
                            .order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(timer.identity.taskId)
                            .putLong(timer.identity.requestId)
                            .putLong(timer.scope)
                            .putInt(timer.duration)
                            .putLong(timer.remaining)
                            .array()
                    VmSession.restoreFromFleet(fleet, machine).use { it.checkpoint(store, id, host) }
                    val restored = requireNotNull(VmSession.restoreInStore(store, id, image))
                    val encoded = ByteBuffer.wrap(restored.hostStateBytes()).order(ByteOrder.LITTLE_ENDIAN)
                    val persisted =
                        ExperimentalFleetTimer(VmHostRequestIdentity(encoded.int, encoded.long), encoded.long, encoded.int, encoded.long)
                    assertEquals(timer, persisted)
                    store.discardCheckpoint(id)
                    val restoredMachine = restored.session.transferToFleet(fleet, 100, listOf(persisted))
                    fleet.grant(restoredMachine, 100, 512)
                    assertTrue(next() is ExperimentalFleetEvent.Quiescent)
                    fleet.grant(restoredMachine, 101, 512)
                    val outcome = next() as ExperimentalFleetEvent.Outcome
                    assertTrue(outcome.outcome is VmOutcome.Halted)
                    fleet.stop(restoredMachine)
                    while (next() !is ExperimentalFleetEvent.Stopped) { }
                    session.close()
                    restored.session.close()
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `redstone input and confirmed output reach the correct machine over JNI`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val bridge = JniBridge.open(library)

        fun fixture(name: String) = Path.of(requireNotNull(System.getProperty(name))).readBytes()
        ExperimentalJniFleet.open(library, 2, 32, 32, 128, 64, 64, 32).use { fleet ->
            val input = VmSession.open(fixture("compukters.fleet.redstone.input.fixture"), bridge)
            val output = VmSession.open(fixture("compukters.fleet.redstone.output.fixture"), bridge)
            val inputId = input.transferToFleet(fleet)
            val outputId = output.transferToFleet(fleet)
            val deadline = System.nanoTime() + 5_000_000_000L

            fun next(): ExperimentalFleetEvent {
                while (System.nanoTime() < deadline) {
                    fleet.poll()?.let { return it }
                    Thread.yield()
                }
                error("timed out waiting for fleet event")
            }
            try {
                kotlin.test.assertFailsWith<VmBridgeException> { fleet.redstoneInput(inputId, 1 shl 30) }
                fleet.redstoneInput(inputId, (1 shl 2) or (11 shl 14))
                fleet.confirmRedstoneOutput(outputId, 0x12345678)
                fleet.grant(inputId, 1, 512)
                fleet.grant(outputId, 1, 512)
                val outcomes =
                    (0..1).associate {
                        val event = next() as ExperimentalFleetEvent.Outcome
                        event.machine to event.outcome
                    }
                assertEquals(VmOutcome.Halted(VmValue.I32(11)), outcomes[inputId])
                assertEquals(VmOutcome.Halted(VmValue.I32(0x12345678)), outcomes[outputId])
            } finally {
                fleet.stop(inputId)
                fleet.stop(outputId)
                var stopped = 0
                while (stopped < 2) if (next() is ExperimentalFleetEvent.Stopped) stopped++
                input.close()
                output.close()
            }
        }
    }

    @Test
    fun `text and complete line reach waiting guest through JNI`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.terminal.fixture"))).readBytes()
        val bridge = JniBridge.open(library)
        ExperimentalJniFleet.open(library, 1, 32, 32, 1024, 64, 64, 32).use { fleet ->
            for (canonical in listOf(false, true)) {
                val session = VmSession.open(artifact, bridge)
                if (canonical) {
                    var outcome: VmOutcome
                    do {
                        outcome = session.advance(1024, 64, 64)
                    } while (outcome == VmOutcome.SliceExhausted)
                    assertEquals(VmOutcome.WaitingForTerminalEvent, outcome)
                }
                val machine = session.transferToFleet(fleet)
                val deadline = System.nanoTime() + 5_000_000_000L

                fun next(): ExperimentalFleetEvent {
                    while (System.nanoTime() < deadline) {
                        fleet.poll()?.let { return it }
                        Thread.yield()
                    }
                    error("timed out waiting for fleet event")
                }
                try {
                    if (!canonical) {
                        fleet.canonicalLine(machine, charArrayOf(), request = 80)
                        assertEquals(
                            ExperimentalFleetEvent.InputResult(
                                machine,
                                80,
                                ExperimentalFleetInputResult.CanonicalRejected(VmCanonicalLineFailure.NO_PENDING_READ),
                            ),
                            next(),
                        )
                    }
                    fleet.grant(machine, 1, 512)
                    assertEquals(VmOutcome.WaitingForTerminalEvent, (next() as ExperimentalFleetEvent.Outcome).outcome)
                    if (canonical) {
                        fleet.canonicalLine(machine, "hello".toCharArray(), request = 81)
                        assertEquals(ExperimentalFleetEvent.InputResult(machine, 81, ExperimentalFleetInputResult.Accepted), next())
                    } else {
                        fleet.terminalText(machine, "hello")
                        fleet.terminalKey(machine, TerminalKey.ENTER, TerminalKeyAction.PRESS, emptySet())
                    }
                    var outcome: VmOutcome? = null
                    for (tick in 2L..300L) {
                        fleet.grant(machine, tick, 512)
                        Thread.sleep(1)
                        val event = fleet.poll()
                        if (event is ExperimentalFleetEvent.Outcome && event.outcome is VmOutcome.Halted) {
                            outcome = event.outcome
                            break
                        }
                        if (event is ExperimentalFleetEvent.Error) error(event.message)
                    }
                    assertEquals(VmOutcome.Halted(VmValue.I32("hello".hashCode())), outcome)
                    fleet.terminalUpdate(machine, 11, Long.MAX_VALUE)
                    val full = next() as ExperimentalFleetEvent.Terminal
                    assertEquals(machine, full.machine)
                    assertEquals(11L, full.request)
                    val state = (full.update as TerminalUpdate.Full).state
                    assertEquals(
                        "hello",
                        state.cells
                            .take(5)
                            .map { it.codePoint.toChar() }
                            .joinToString(""),
                    )
                    fleet.terminalUpdate(machine, 12, state.revision)
                    assertEquals(ExperimentalFleetEvent.Terminal(machine, 12, TerminalUpdate.Unchanged(state.revision)), next())
                } finally {
                    fleet.stop(machine)
                    while (next() !is ExperimentalFleetEvent.Stopped) { }
                    session.close()
                }
            }
        }
    }

    @Test
    fun `compilation request and result cross JNI and install into stored filesystem`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))

        fun fixture(name: String) = Path.of(requireNotNull(System.getProperty(name))).readBytes()
        val sourceWriter = fixture("compukters.fleet.compiler.source.fixture")
        val compiler = fixture("compukters.fleet.compiler.fixture")
        val resultArtifact = fixture("compukters.shell.artifact")
        val bridge = JniBridge.open(library)
        val header =
            ByteBuffer
                .allocate(16)
                .order(ByteOrder.LITTLE_ENDIAN)
                .put("CPKTSYS\u0000".encodeToByteArray())
                .putShort(1)
                .putShort(0)
                .putInt(0)
                .array()
        val image = header + MessageDigest.getInstance("SHA-256").digest(header)
        val root = Files.createTempDirectory("fleet-compiler-").toRealPath()
        try {
            WorldFileSystemStore.open(root, bridge).use { store ->
                val id = ComputerId.fromLongs(91, 92)
                VmSession.openInStore(sourceWriter, store, id, image).use { writer ->
                    var result: VmOutcome
                    do {
                        result = writer.advance(128, 64, 64)
                    } while (result == VmOutcome.SliceExhausted)
                    assertTrue(result is VmOutcome.Halted)
                }
                ExperimentalJniFleet.open(library, 1, 32, 32, 128, 64, 64, 32).use { fleet ->
                    val session = VmSession.openInStore(compiler, store, id, image)
                    val machine = session.transferToFleet(fleet)
                    val deadline = System.nanoTime() + 5_000_000_000L

                    fun next(): ExperimentalFleetEvent {
                        while (System.nanoTime() < deadline) {
                            fleet.poll()?.let { return it }
                            Thread.yield()
                        }
                        error("timed out waiting for fleet event")
                    }
                    var detached = false
                    try {
                        fleet.grant(machine, 1, 1024)
                        val request = next() as ExperimentalFleetEvent.Compilation
                        assertEquals(machine, request.machine)
                        assertEquals(
                            "/home/main.kt",
                            request.request.sources
                                .single()
                                .path,
                        )
                        assertEquals(
                            "fun main() = 42",
                            request.request.sources
                                .single()
                                .utf8Bytes()
                                .decodeToString(),
                        )
                        val path = VmVirtualPath.of("/home/main.kt")
                        fleet.fileStat(machine, 31, path)
                        val stat = next() as ExperimentalFleetEvent.FileStat
                        assertEquals(machine, stat.machine)
                        assertEquals(31L, stat.request)
                        fleet.fileList(machine, 32, VmVirtualPath.of("/home"))
                        val listing = next() as ExperimentalFleetEvent.FileList
                        assertTrue(listing.listing.entries.any { it.name == "main.kt" })
                        fleet.fileRead(machine, 33, path, 0, 1024, stat.stat.metadata.generation)
                        val chunk = next() as ExperimentalFleetEvent.FileRead
                        assertEquals("fun main() = 42", chunk.chunk.bytes.decodeToString())
                        fleet.fileRead(machine, 34, path, 0, 1024, stat.stat.metadata.generation + 1)
                        assertEquals(ExperimentalFleetEvent.FileFailure(machine, 34, VmFileSystemReadFailure.STALE_GENERATION), next())
                        fleet.fileStat(machine, 35, VmVirtualPath.of("/home/missing"))
                        assertEquals(ExperimentalFleetEvent.FileFailure(machine, 35, VmFileSystemReadFailure.NOT_FOUND), next())
                        fleet.completeCompilationArtifact(machine, request.request.token, resultArtifact)
                        assertEquals(VmOutcome.Halted(VmValue.I32(0)), (next() as ExperimentalFleetEvent.Outcome).outcome)
                        fleet.detach(machine)
                        assertEquals(ExperimentalFleetEvent.Detached(machine, state = ExperimentalFleetDetachedState(listOf(0), 0)), next())
                        detached = true
                        VmSession.restoreFromFleet(fleet, machine).use { restored ->
                            assertTrue(restored.fileStat(VmVirtualPath.of("/home/main")).metadata.executable)
                        }
                    } finally {
                        if (!detached) {
                            fleet.stop(machine)
                            while (next() !is ExperimentalFleetEvent.Stopped) { }
                        }
                        session.close()
                    }
                }
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `tick retirement reports survive a host continuation over JNI`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.host.fixture"))).readBytes()
        val capability = CapabilityIdentity("app", "entry", 1, 2)
        val schema = HostCapabilitySchema(capability, listOf(HostOperationSchema(emptyList(), HostValueType.UNIT, true)))
        ExperimentalJniFleet.open(library, 1, 32, 32, 128, 64, 64, 32, coordinatedTurns = true).use { fleet ->
            val session = VmSession.open(artifact, listOf(schema), JniBridge.open(library))
            val machine = session.transferToFleet(fleet)
            val deadline = System.nanoTime() + 5_000_000_000L

            fun next(): ExperimentalFleetEvent {
                while (System.nanoTime() < deadline) {
                    fleet.poll()?.let { return it }
                    Thread.yield()
                }
                error("timed out waiting for fleet event")
            }
            try {
                fleet.grant(machine, 4, 256)
                val request = ((next() as ExperimentalFleetEvent.Outcome).outcome as VmOutcome.HostRequestBatch).requests.single()
                val before = next() as ExperimentalFleetEvent.Quiescent
                assertEquals(machine, before.machine)
                assertEquals(4L, before.tick)
                fleet.reply(machine, request.identity, HostResponse.UnitSuccess)
                fleet.terminalUpdate(machine, 7, Long.MAX_VALUE)
                assertTrue(next() is ExperimentalFleetEvent.Terminal)
                fleet.grant(machine, 4, 256)
                assertEquals(VmOutcome.Halted(null), (next() as ExperimentalFleetEvent.Outcome).outcome)
                val after = next() as ExperimentalFleetEvent.Quiescent
                assertEquals(before.machine, after.machine)
                assertEquals(before.tick, after.tick)
                assertTrue(after.retired > before.retired)
                assertTrue(after.retired <= 256)
            } finally {
                fleet.stop(machine)
                while (next() !is ExperimentalFleetEvent.Stopped) { }
                session.close()
            }
        }
    }

    @Test
    fun `zero instruction grant settles without execution and accepts the next frame`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.host.fixture"))).readBytes()
        val capability = CapabilityIdentity("app", "entry", 1, 2)
        val schema = HostCapabilitySchema(capability, listOf(HostOperationSchema(emptyList(), HostValueType.UNIT, true)))
        val bridge = JniBridge.open(library)
        bridge.openExperimentalFleet(ExperimentalFleetConfig(1, 32, 32, 128, 64, 64, 32, coordinatedTurns = true)).use { fleet ->
            val session = VmSession.open(artifact, listOf(schema), bridge)
            val machine = session.transferToFleet(fleet)

            fun next(): ExperimentalFleetEvent {
                val deadline = System.nanoTime() + 5_000_000_000L
                while (System.nanoTime() < deadline) {
                    fleet.poll()?.let { return it }
                    Thread.yield()
                }
                error("Timed out waiting for fleet event")
            }
            try {
                fleet.grant(machine, 1, 0)
                val idle = next() as ExperimentalFleetEvent.Quiescent
                assertEquals(machine, idle.machine)
                assertEquals(1L, idle.tick)
                assertEquals(0L, idle.retired)
                fleet.grant(machine, 2, 256)
                val resumed = next() as ExperimentalFleetEvent.Outcome
                assertEquals(2L, resumed.tick)
                assertTrue(resumed.outcome is VmOutcome.HostRequestBatch)
            } finally {
                fleet.stop(machine)
                while (next() !is ExperimentalFleetEvent.Stopped) { }
                session.close()
            }
        }
    }

    @Test
    fun `expired absolute deadline does not grant execution time`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.host.fixture"))).readBytes()
        val capability = CapabilityIdentity("app", "entry", 1, 2)
        val schema = HostCapabilitySchema(capability, listOf(HostOperationSchema(emptyList(), HostValueType.UNIT, true)))
        ExperimentalJniFleet.open(library, 1, 32, 32, 128, 64, 64, 32).use { fleet ->
            val session = VmSession.open(artifact, listOf(schema), JniBridge.open(library))
            val machine = session.transferToFleet(fleet)
            try {
                fleet.grant(machine, 1, 256, System.nanoTime() - 1_000_000_000L)
                Thread.sleep(20)
                assertEquals(null, fleet.poll())
                fleet.grant(machine, 2, 256)
                val deadline = System.nanoTime() + 5_000_000_000L
                var event: ExperimentalFleetEvent?
                do {
                    event = fleet.poll()
                    if (event == null) Thread.yield()
                    assertTrue(System.nanoTime() < deadline)
                } while (event == null)
                assertEquals(2L, (event as ExperimentalFleetEvent.Outcome).tick)
                assertTrue(event.outcome is VmOutcome.HostRequestBatch)
            } finally {
                fleet.stop(machine)
                val deadline = System.nanoTime() + 5_000_000_000L
                while (fleet.poll() !is ExperimentalFleetEvent.Stopped) {
                    assertTrue(System.nanoTime() < deadline)
                    Thread.yield()
                }
                session.close()
            }
        }
    }

    @Test
    fun `host inspection and response resume a real guest through JNI`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.fleet.host.fixture"))).readBytes()
        val capability = CapabilityIdentity("app", "entry", 1, 2)
        val schema = HostCapabilitySchema(capability, listOf(HostOperationSchema(emptyList(), HostValueType.UNIT, true)))
        val bridge = JniBridge.open(library)
        val fleet =
            bridge.openExperimentalFleet(
                ExperimentalFleetConfig(1, 32, 32, 128, 64, 64, 32, ExperimentalRequestInspection(capability, 0, "request exceeds budget")),
            )
        val session = VmSession.open(artifact, listOf(schema), bridge)
        val machine = session.transferToFleet(fleet)
        val deadline = System.nanoTime() + 5_000_000_000L

        fun nextEvent(): ExperimentalFleetEvent {
            while (System.nanoTime() < deadline) {
                fleet.poll()?.let { return it }
                Thread.yield()
            }
            error("timed out waiting for fleet event")
        }
        var detached = false
        try {
            fleet.grant(machine, 1, 256)
            val inspection = nextEvent() as ExperimentalFleetEvent.Inspection
            assertEquals(machine, inspection.machine)
            assertEquals(capability, inspection.request.capability)
            assertEquals(0, inspection.request.operation)
            fleet.resolveCost(machine, inspection.request.identity, 1)
            val request = (nextEvent() as ExperimentalFleetEvent.Outcome).outcome as VmOutcome.HostRequestBatch
            assertEquals(inspection.request.identity, request.requests.single().identity)
            fleet.reply(machine, inspection.request.identity, HostResponse.UnitSuccess)
            assertEquals(VmOutcome.Halted(null), (nextEvent() as ExperimentalFleetEvent.Outcome).outcome)
            fleet.detach(machine)
            assertEquals(ExperimentalFleetEvent.Detached(machine, state = ExperimentalFleetDetachedState(listOf(0), 0)), nextEvent())
            detached = true
            VmSession.restoreFromFleet(fleet, machine).close()
        } finally {
            if (!detached) {
                fleet.stop(machine)
                while (nextEvent() !is ExperimentalFleetEvent.Stopped) { }
            }
            session.close()
            fleet.close()
        }
    }

    @Test
    fun `stop event survives a short output buffer and handles are isolated`() {
        JniBridge.open(Path.of(requireNotNull(System.getProperty("compukter.jni.library"))))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.shell.artifact"))).readBytes()
        val config = intArrayOf(1, 32, 32, 64, 64, 64, 16)
        val none = byteArrayOf()

        fun create(): Long {
            val handle = LongArray(1)
            assertEquals(0, JniExperimentalFleet.create(artifact, byteArrayOf(1, 0), 1, config, none, none, none, 0, 0, 0, handle))
            return handle[0]
        }
        val first = create()
        val second = create()
        try {
            assertEquals(0, JniExperimentalFleet.stop(first, 0))
            val written = LongArray(1)
            val deadline = System.nanoTime() + 5_000_000_000L
            var result: Int
            do {
                result = JniExperimentalFleet.poll(first, none, written)
                if (result == 0) Thread.yield()
            } while (result == 0 && System.nanoTime() < deadline)
            assertEquals(10, result)
            assertEquals(21L, written[0])
            val event = ByteArray(written[0].toInt())
            assertEquals(0, JniExperimentalFleet.poll(first, event, written))
            assertEquals(ExperimentalFleetEvent.Stopped(0, emptyList(), 0), ExperimentalFleetEventWire.decode(event))
            assertEquals(0, JniExperimentalFleet.close(first))
            assertEquals(6, JniExperimentalFleet.stop(first, 0))
            assertEquals(6, JniExperimentalFleet.terminalKey(first, 0, 67, 0, 2, -1))
            assertEquals(1, JniExperimentalFleet.terminalKey(first, 0, 999, 0, 2, -1))
            assertEquals(6, JniExperimentalFleet.replyWire(first, 0, 1, 1, byteArrayOf(1, 0)))
            assertEquals(1, JniExperimentalFleet.replyWire(first, 0, 1, 1, byteArrayOf(1, 99)))
            assertEquals(6, JniExperimentalFleet.replyFailure(first, 0, 1, 1, 4, byteArrayOf(65)))
            assertEquals(1, JniExperimentalFleet.replyFailure(first, 0, 1, 1, 4, none))
            assertEquals(0, JniExperimentalFleet.stop(second, 0))
            assertTrue(JniExperimentalFleet.poll(second, none, LongArray(0)) != 0)
        } finally {
            JniExperimentalFleet.close(first)
            JniExperimentalFleet.close(second)
        }
    }

    @Test
    fun `terminal queue failure reaches JVM with its machine identity`() {
        JniBridge.open(Path.of(requireNotNull(System.getProperty("compukter.jni.library"))))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.shell.artifact"))).readBytes()
        val handle = LongArray(1)
        val none = byteArrayOf()
        assertEquals(
            0,
            JniExperimentalFleet.create(
                artifact,
                byteArrayOf(1, 0),
                1,
                intArrayOf(1, 32, 32, 64, 64, 64, 16),
                none,
                none,
                none,
                0,
                0,
                0,
                handle,
            ),
        )
        try {
            val deadline = System.nanoTime() + 5_000_000_000L
            repeat(257) {
                var status: Int
                do {
                    status = JniExperimentalFleet.terminalKey(handle[0], 0, 13, 0, 0, -1)
                    if (status == 7) Thread.yield()
                    assertTrue(System.nanoTime() < deadline, "terminal queue submission timed out")
                } while (status == 7)
                assertEquals(0, status)
            }
            val output = ByteArray(1024)
            val written = LongArray(1)
            do {
                assertEquals(0, JniExperimentalFleet.poll(handle[0], output, written))
                if (written[0] == 0L) Thread.yield()
                assertTrue(System.nanoTime() < deadline, "fleet error timed out")
            } while (written[0] == 0L)
            assertEquals(
                ExperimentalFleetEvent.Error(0, "terminal key: QueueFull"),
                ExperimentalFleetEventWire.decode(output.copyOf(written[0].toInt())),
            )
        } finally {
            JniExperimentalFleet.close(handle[0])
        }
    }

    @Test
    fun `existing JNI session transfers to fleet and back without two owners`() {
        val bridge = JniBridge.open(Path.of(requireNotNull(System.getProperty("compukter.jni.library"))))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.shell.artifact"))).readBytes()
        val created = bridge.create(artifact, byteArrayOf(1, 0))
        assertEquals(0, created[0].toInt())
        val original = ByteBuffer.wrap(created, 1, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val fleet = LongArray(1)
        val none = byteArrayOf()
        assertEquals(
            0,
            JniExperimentalFleet.create(
                none,
                byteArrayOf(1, 0),
                0,
                intArrayOf(1, 32, 32, 64, 64, 64, 16),
                none,
                none,
                none,
                0,
                0,
                0,
                fleet,
            ),
        )
        var restored = 0L
        try {
            val machine = LongArray(1)
            assertEquals(0, JniExperimentalFleet.attachSession(fleet[0], original, machine))
            assertEquals(6, JniNative.close(original))
            assertEquals(0, JniExperimentalFleet.detach(fleet[0], machine[0]))
            val deadline = System.nanoTime() + 5_000_000_000L
            val bytes = ByteArray(64)
            val written = LongArray(1)
            do {
                assertEquals(0, JniExperimentalFleet.poll(fleet[0], bytes, written))
                if (written[0] == 0L) Thread.yield()
                assertTrue(System.nanoTime() < deadline)
            } while (written[0] == 0L)
            assertEquals(
                ExperimentalFleetEvent.Detached(machine[0], state = ExperimentalFleetDetachedState(listOf(0), 0)),
                ExperimentalFleetEventWire.decode(bytes.copyOf(written[0].toInt())),
            )
            val result = LongArray(1)
            assertEquals(0, JniExperimentalFleet.restoreSession(fleet[0], machine[0], result))
            restored = result[0]
            assertTrue(restored != original)
            assertEquals(1, JniExperimentalFleet.restoreSession(fleet[0], machine[0], LongArray(1)))
            val output = ByteArray(JniNative.maximumOutcomeBytes().toInt())
            val advanceWritten = LongArray(1)
            assertEquals(0, JniNative.advanceWithRetirementLimit(restored, 128, 64, Int.MAX_VALUE, 0, output, advanceWritten, LongArray(1)))
            val controlBytes = bridge.create(artifact, byteArrayOf(1, 0))
            val control = ByteBuffer.wrap(controlBytes, 1, 8).order(ByteOrder.LITTLE_ENDIAN).long
            try {
                val controlOutput = ByteArray(output.size)
                val controlWritten = LongArray(1)
                val expected = JniNative.advance(control, 128, 64, Int.MAX_VALUE, controlOutput, controlWritten)
                val actual = JniNative.advance(restored, 128, 64, Int.MAX_VALUE, output, advanceWritten)
                assertEquals(expected, actual)
                if (actual == 0) {
                    assertEquals(controlWritten[0], advanceWritten[0])
                    kotlin.test.assertContentEquals(
                        controlOutput.copyOf(controlWritten[0].toInt()),
                        output.copyOf(advanceWritten[0].toInt()),
                    )
                }
            } finally {
                bridge.close(control)
            }
        } finally {
            if (restored != 0L) bridge.close(restored)
            JniExperimentalFleet.close(fleet[0])
        }
    }

    @Test
    fun `typed session moves into fleet and returns as a usable session`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.shell.artifact"))).readBytes()
        val bridge = JniBridge.open(library)
        ExperimentalJniFleet
            .open(
                library,
                1,
                32,
                32,
                128,
                64,
                64,
                16,
                ExperimentalRequestInspection(CapabilityIdentity("app", "entry", 1, 0), 0, "request exceeds budget"),
            ).use { fleet ->
                val original = VmSession.open(artifact, bridge)
                val resources = original.resourceSnapshot()
                val generation = original.filesystemGeneration()
                val machine = original.transferToFleet(fleet)
                kotlin.test.assertFailsWith<VmBridgeException> { fleet.close() }
                kotlin.test.assertFailsWith<IllegalStateException> { original.advance(128, 64, 64) }
                original.close()
                fleet.resourceSnapshot(machine, 21)
                fleet.filesystemGeneration(machine, 22)
                val observationDeadline = System.nanoTime() + 5_000_000_000L

                fun observation(): ExperimentalFleetEvent {
                    while (System.nanoTime() < observationDeadline) {
                        fleet.poll()?.let { return it }
                        Thread.yield()
                    }
                    error("timed out waiting for observation")
                }
                assertEquals(ExperimentalFleetEvent.Resources(machine, 21, resources), observation())
                assertEquals(ExperimentalFleetEvent.FilesystemGeneration(machine, 22, generation), observation())
                fleet.detach(machine)
                kotlin.test.assertFailsWith<VmBridgeException> { fleet.resourceSnapshot(machine, 23) }
                val deadline = System.nanoTime() + 5_000_000_000L
                var event: ExperimentalFleetEvent?
                do {
                    event = fleet.poll()
                    if (event == null) Thread.yield()
                    assertTrue(System.nanoTime() < deadline)
                } while (event == null)
                assertEquals(ExperimentalFleetEvent.Detached(machine, state = ExperimentalFleetDetachedState(listOf(0), 0)), event)
                VmSession.restoreFromFleet(fleet, machine).use { restored ->
                    assertEquals(VmOutcome.SliceExhausted, restored.advanceWithRetirementLimit(128, 64, Int.MAX_VALUE, 0).outcome)
                }
            }
    }

    @Test
    fun `executed quiescent session transfers without losing its progress`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library")))
        val artifact = Path.of(requireNotNull(System.getProperty("compukters.shell.artifact"))).readBytes()
        val bridge = JniBridge.open(library)
        ExperimentalJniFleet.open(library, 1, 32, 32, 128, 64, 64, 16).use { fleet ->
            VmSession.open(artifact, bridge).use { session ->
                val progress = session.advanceWithRetirementLimit(128, 64, Int.MAX_VALUE, 1)
                assertTrue(progress.retiredInstructions > 0)
                val before = session.resourceSnapshot().executedInstructions
                val machine = session.transferToFleet(fleet)
                fleet.detach(machine)
                val deadline = System.nanoTime() + 5_000_000_000L
                var event: ExperimentalFleetEvent?
                do {
                    event = fleet.poll()
                    if (event == null) Thread.yield()
                    assertTrue(System.nanoTime() < deadline)
                } while (event == null)
                assertEquals(ExperimentalFleetEvent.Detached(machine, state = ExperimentalFleetDetachedState(listOf(0), 0)), event)
                VmSession.restoreFromFleet(fleet, machine).use { restored ->
                    assertEquals(before, restored.resourceSnapshot().executedInstructions)
                }
            }
        }
    }

    @Test
    fun `a second native library cannot supply handles to the fleet`() {
        val library = Path.of(requireNotNull(System.getProperty("compukter.jni.library"))).toAbsolutePath()
        JniBridge.open(library)
        val different = library.resolveSibling("different-native-library")
        kotlin.test.assertFailsWith<VmBridgeException> { JniBridge.open(different) }
    }
}
