/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.core.device.runtime.actor.integration

import ru.lazyhat.compukters.core.device.computer.ActorProgramComputer
import ru.lazyhat.compukters.core.device.runtime.actor.ComputerBootProfile
import ru.lazyhat.compukters.core.device.runtime.actor.CpuLevel
import ru.lazyhat.compukters.core.device.runtime.actor.CpuProfile
import ru.lazyhat.compukters.core.device.runtime.actor.CpuUsage
import ru.lazyhat.compukters.core.device.runtime.actor.NativeProgramRuntimeService
import ru.lazyhat.compukters.core.device.runtime.actor.ProgramRuntimeActorCommand
import ru.lazyhat.compukters.core.device.runtime.actor.ProgramRuntimeActorLease
import ru.lazyhat.compukters.core.device.runtime.actor.ProgramRuntimeActorObservation
import ru.lazyhat.compukters.core.device.runtime.actor.ProgramRuntimeActorReply
import ru.lazyhat.compukters.core.device.runtime.actor.ProgramRuntimeActorValue
import ru.lazyhat.compukters.core.device.runtime.actor.VmActorEndpoint
import ru.lazyhat.compukters.core.device.runtime.actor.VmActorSchedulerConfig
import ru.lazyhat.compukters.core.device.runtime.actor.VmCapacityCalibration
import ru.lazyhat.compukters.core.device.runtime.actor.VmCapacityGovernor
import ru.lazyhat.compukters.core.device.runtime.actor.VmCapacityGovernorConfig
import ru.lazyhat.compukters.core.device.runtime.program.ProgramResourceSnapshot
import ru.lazyhat.compukters.core.device.runtime.program.ProgramRuntimeState
import ru.lazyhat.compukters.core.device.runtime.program.ProgramStartResult
import ru.lazyhat.compukters.core.device.runtime.program.RedstoneCommitResult
import ru.lazyhat.compukters.core.device.runtime.program.integration.installFfmRuntime
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import ru.lazyhat.compukters.lang.runtime.vm.VmGuestRam
import ru.lazyhat.compukters.lang.runtime.vm.VmRuntime
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeProgramRuntimeServiceIntegrationTest {
    @Test
    fun `command only pumps deliver credit before expiry without completing owner observations`() {
        install()
        NativeProgramRuntimeService(config()).use { service ->
            assertTrue(service.supportsCommandOnlyPump)
            val endpoint = endpoint(13)
            val lease = start(service, endpoint, "timer")
            var retired = 0L
            for (tick in 1L..20L) {
                service.beginCapacityFrame(tick)
                val pending = service.frame(endpoint, tick)
                service.flushCapacityFrame()
                assertEquals(0, service.pump(0, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2)))
                assertFalse(pending.isDone, "sending credit must not complete an owner observation")
                // A grant first sent by the later result pump would already have expired.
                Thread.sleep(10)
                assertFalse(pending.isDone)
                retired += await(service, pending).retiredInstructions
                if (retired > 0) break
            }
            assertTrue(retired > 0, "zero-event pumping must send credit before its 2.5 ms deadline")
            lease.closeAsync().get(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `owner notifications dispatch ordinary grants within the server deadline without another tick`() {
        install()
        val notifications = LinkedBlockingQueue<Unit>()
        NativeProgramRuntimeService(config(), onResultsReady = { notifications.offer(Unit) }).use { service ->
            val endpoint = endpoint(12)
            val lease = start(service, endpoint, "timer")
            var pending: CompletableFuture<ProgramRuntimeActorObservation>? = null
            var tick = 0L
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (service.runtimeMetrics().retiredInstructionsTotal == 0L && System.nanoTime() < deadline) {
                val nextTick = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50)
                service.pump(32)
                service.beginCapacityFrame(++tick)
                if (pending == null || pending.isDone) pending = service.frame(endpoint, tick)
                service.flushCapacityFrame()
                var pumpNanos = 0L
                while (System.nanoTime() < nextTick) {
                    val wait = nextTick - System.nanoTime()
                    if (wait <= 0) break
                    if (pumpNanos < TimeUnit.MILLISECONDS.toNanos(2) && notifications.poll(wait, TimeUnit.NANOSECONDS) != null) {
                        val started = System.nanoTime()
                        service.pump(32, started + TimeUnit.MILLISECONDS.toNanos(2) - pumpNanos)
                        pumpNanos += System.nanoTime() - started
                    } else {
                        LockSupport.parkNanos((nextTick - System.nanoTime()).coerceAtLeast(0))
                    }
                }
            }
            assertTrue(
                service.runtimeMetrics().retiredInstructionsTotal > 0,
                "notification must dispatch credit before its 2.5 ms deadline",
            )
            lease.closeAsync().get(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `server service bootstraps an artifact and retires only after a capacity frame`() {
        install()
        NativeProgramRuntimeService(config(), safeInstructionCapacity = 512).use { service ->
            val endpoint = endpoint(1)
            val lease = start(service, endpoint, "timer")
            val before = await(service, service.request(endpoint, ProgramRuntimeActorCommand::ResourceSnapshot))
            service.beginCapacityFrame(1)
            val turn = service.frame(endpoint, 1)
            repeat(10) { service.pump(32) }
            assertFalse(turn.isDone)
            assertEquals(0L, service.runtimeMetrics().retiredInstructionsTotal)
            service.flushCapacityFrame()
            val first = await(service, turn)
            assertEquals(ProgramRuntimeState.Running, first.state)
            assertTrue(first.retiredInstructions in 1..512)
            assertTrue(
                service.frame(endpoint, 1).isCompletedExceptionally,
                "duplicate ordinary turn must reject instead of waiting forever",
            )
            val second = frame(service, endpoint, 2)
            assertEquals(0L, second.retiredInstructions)
            val third = frame(service, endpoint, 3)
            assertEquals(ProgramRuntimeState.Halted(null), third.state)
            assertTrue(before.retiredInstructions == 0L)
            assertEquals(first.retiredInstructions + third.retiredInstructions, service.runtimeMetrics().retiredInstructionsTotal)
            lease.closeAsync().get(5, TimeUnit.SECONDS)
            assertEquals(0, service.runtimeMetrics().nativeActors)
        }
    }

    @Test
    fun `mixed CPU ratings share a native clock and sample before the next grant`() {
        install()
        val endpoints = (1L..5L).map(::endpoint)
        val ratings = listOf(768, 1024, 1536, 3072, 20480)
        val readings = endpoints.associateWith { mutableListOf<CpuUsage>() }
        var lookups = 0
        val service =
            NativeProgramRuntimeService(config(), perComputerEntitlement = 1, hardwareFor = { endpoint ->
                lookups++
                val index = endpoints.indexOf(endpoint)
                val cpu =
                    CpuProfile(ratings[index], if (index == 4) CpuLevel.FULL else CpuLevel.HALF) {
                        readings.getValue(endpoint).add(it)
                        CpuLevel.FULL
                    }
                ComputerBootProfile(VmGuestRam((256 shl index) * 1024), cpu)
            })
        service.use {
            endpoints.forEach { start(service, it, "redstone") }
            endpoints.forEachIndexed { index, endpoint ->
                val snapshot = resources(service, endpoint)
                assertEquals((256L shl index) * 1024, snapshot.heapCapacityBytes)
            }
            for (tick in 1L..21L) {
                service.beginCapacityFrame(tick)
                val pending = endpoints.map { service.frame(it, tick) }
                service.flushCapacityFrame()
                pending.forEach { await(service, it) }
            }
            assertEquals(endpoints.size, lookups)
            endpoints.forEachIndexed { index, endpoint ->
                val samples = readings.getValue(endpoint)
                assertEquals(2, samples.size)
                assertEquals(listOf(10L, 10L), samples.map { it.ticks })
                assertTrue(samples.first().charged > 0uL)
                assertEquals(listOf(3840L, 5120L, 7680L, 15360L, 204800L)[index], samples.first().available)
                assertEquals(ratings[index] * 10L, samples.last().available)
                val budget = samples.sumOf { it.available } + ratings[index]
                assertEquals(budget, resources(service, endpoint).grantedGuestUnits)
            }
        }
    }

    @Test
    fun `a computer cannot bank instruction credit across skipped ticks`() {
        install()
        NativeProgramRuntimeService(config(), perComputerEntitlement = 1).use { service ->
            val endpoint = endpoint(14)
            start(service, endpoint, "timer")
            assertEquals(1L, frame(service, endpoint, 1).retiredInstructions)
            assertEquals(1L, frame(service, endpoint, 101).retiredInstructions)
            assertTrue(service.frame(endpoint, 101).isCompletedExceptionally)
            assertEquals(2L, service.runtimeMetrics().retiredInstructionsTotal)
        }
    }

    @Test
    fun `adding busy peers and recalibrating cannot change an active computer grant`() {
        install()
        NativeProgramRuntimeService(config(), perComputerEntitlement = 1).use { service ->
            val endpoints = (1L..8L).map(::endpoint)
            endpoints.forEach { start(service, it, "redstone") }
            service.acceptCapacityCalibration(VmCapacityCalibration(40, 50_000_000, 2))
            for (tick in 1L..8L) {
                if (tick == 6L) service.rejectCapacityCalibration("sample failed")
                if (tick == 7L) service.acceptCapacityCalibration(VmCapacityCalibration(100_000, 50_000_000, 2))
                val active = if (tick == 1L || tick == 8L) endpoints.take(1) else endpoints.reversed()
                service.beginCapacityFrame(tick)
                val pending = active.map { service.frame(it, tick) }
                service.flushCapacityFrame()
                val retired = pending.map { await(service, it).retiredInstructions }
                assertEquals(List(active.size) { 1L }, retired, "tick $tick")
                val metrics = service.runtimeMetrics()
                assertEquals(active.size.toLong(), metrics.reservedInstructionsLastFrame)
                if (tick > 1) assertTrue(metrics.fuelConsumedTotal > 0)
                assertEquals(65_536, metrics.fuelPerComputer)
                assertEquals(0, metrics.throttledComputersLastFrame)
            }
        }
    }

    @Test
    fun `worker time exhaustion never changes the next grant or creates debt`() {
        install()
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(tickNanos = 1))
        NativeProgramRuntimeService(config(), perComputerEntitlement = 1, capacityGovernor = governor).use { service ->
            val endpoint = endpoint(1)
            start(service, endpoint, "redstone")
            for (tick in 1L..8L) {
                assertEquals(1L, frame(service, endpoint, tick).retiredInstructions)
                val metrics = service.runtimeMetrics()
                assertEquals(1, metrics.instructionsPerComputer)
                assertEquals(1L, metrics.reservedInstructionsLastFrame)
                assertEquals(tick, metrics.workerTimeExhaustionsTotal)
            }
        }
    }

    @Test
    fun `a saturated worker still makes progress on every busy computer`() {
        install()
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(tickNanos = 1))
        val singleWorker = config().copy(workerCount = 1)
        NativeProgramRuntimeService(singleWorker, perComputerEntitlement = 1, capacityGovernor = governor).use { service ->
            val endpoints = (1L..8L).map(::endpoint)
            endpoints.forEach { start(service, it, "redstone") }
            val totals = LongArray(endpoints.size)
            for (tick in 1L..16L) {
                service.beginCapacityFrame(tick)
                val pending = endpoints.map { service.frame(it, tick) }
                service.flushCapacityFrame()
                pending.forEachIndexed { index, future -> totals[index] += await(service, future).retiredInstructions }
                assertEquals(8L, service.runtimeMetrics().reservedInstructionsLastFrame)
            }
            assertEquals(List(endpoints.size) { 2L }, totals.toList())
        }
    }

    @Test
    fun `sustained demand and idle ticks cannot raise the nominal grant`() {
        install()
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(nominalInstructionsPerComputerPerTick = 1))
        NativeProgramRuntimeService(config(), perComputerEntitlement = 2, capacityGovernor = governor).use { service ->
            val endpoint = endpoint(1)
            start(service, endpoint, "redstone")
            service.acceptCapacityCalibration(VmCapacityCalibration(40_000, 50_000_000, 2))
            for (tick in 1L..7L) {
                service.beginCapacityFrame(tick)
                val pending = if (tick == 6L) null else service.frame(endpoint, tick)
                service.flushCapacityFrame()
                val expected = if (pending == null) 0L else 1L
                if (pending != null) {
                    assertEquals(expected, await(service, pending).retiredInstructions, "tick $tick")
                }
                assertEquals(expected, service.runtimeMetrics().reservedInstructionsLastFrame)
            }
        }
    }

    @Test
    fun `native capacity is shared with rotating single instruction grants`() {
        install()
        NativeProgramRuntimeService(config(), perComputerEntitlement = 10, safeInstructionCapacity = 2).use { service ->
            val endpoints = (1L..3L).map(::endpoint)
            endpoints.forEach { start(service, it, "timer") }
            val totals = endpoints.associateWith { 0L }.toMutableMap()
            for (tick in 1L..3L) {
                service.beginCapacityFrame(tick)
                val pending = endpoints.map { it to service.frame(it, tick) }
                service.flushCapacityFrame()
                val replies = pending.map { (endpoint, future) -> endpoint to await(service, future) }
                assertEquals(2L, replies.sumOf { it.second.retiredInstructions })
                assertEquals(2L, service.runtimeMetrics().reservedInstructionsLastFrame)
                replies.forEach { (endpoint, reply) -> totals[endpoint] = totals.getValue(endpoint) + reply.retiredInstructions }
            }
            assertEquals(setOf(2L), totals.values.toSet())
        }
    }

    @Test
    fun `idle terminal retains a measurable CPU budget without a thermal sampler`() {
        install()
        val hardware = ComputerBootProfile(cpu = CpuProfile(768))
        NativeProgramRuntimeService(config(), hardwareFor = { hardware }).use { service ->
            val endpoint = endpoint(5)
            start(service, endpoint, "terminal")
            assertEquals(ProgramRuntimeState.WaitingForInput, frame(service, endpoint, 1).state)
            val waiting = resources(service, endpoint)
            assertEquals(768L, waiting.grantedGuestUnits)
            assertTrue(waiting.fixedGuestUnits + waiting.dynamicGuestUnits > 0)
            for (tick in 2L..11L) frame(service, endpoint, tick)
            val idle = resources(service, endpoint)
            assertEquals(11 * 768L, idle.grantedGuestUnits)
            assertEquals(waiting.fixedGuestUnits, idle.fixedGuestUnits)
            assertEquals(waiting.dynamicGuestUnits, idle.dynamicGuestUnits)
        }
    }

    @Test
    fun `terminal input wakes a waiting native computer without a second authority for credit`() {
        install()
        NativeProgramRuntimeService(config(), safeInstructionCapacity = 512).use { service ->
            val endpoint = endpoint(5)
            start(service, endpoint, "terminal")
            assertEquals(ProgramRuntimeState.WaitingForInput, frame(service, endpoint, 1).state)
            assertEquals(null, resources(service, endpoint).grantedGuestUnits)
            val input =
                await(service, service.request(endpoint) { ProgramRuntimeActorCommand.SubmitCanonicalLine(it, "hello".toCharArray()) })
            assertEquals(ProgramRuntimeActorValue.Accepted(true), input.value)
            assertEquals(ProgramRuntimeState.Running, input.state)
            var state: ProgramRuntimeState = input.state
            for (tick in 2L..128L) {
                val reply = frame(service, endpoint, tick)
                assertTrue(reply.retiredInstructions <= 512)
                state = reply.state
                if (state is ProgramRuntimeState.Halted) break
            }
            assertEquals(
                ProgramRuntimeState.Halted(
                    ru.lazyhat.compukters.lang.runtime.vm.VmValue
                        .I32("hello".hashCode()),
                ),
                state,
            )
        }
    }

    @Test
    fun `closing a collected native turn cancels it without owner pumping`() {
        install()
        NativeProgramRuntimeService(config(), safeInstructionCapacity = 512).use { service ->
            val endpoint = endpoint(8)
            val lease = start(service, endpoint, "timer")
            service.beginCapacityFrame(1)
            val pending = service.frame(endpoint, 1)
            lease.closeAsync().get(5, TimeUnit.SECONDS)
            assertTrue(pending.isCompletedExceptionally)
            service.flushCapacityFrame()
            assertEquals(0L, service.runtimeMetrics().reservedInstructionsLastFrame)
            assertEquals(0, service.runtimeMetrics().nativeActors)
        }
    }

    @Test
    fun `native close after shutdown fences the reused bootstrap lease`() {
        install()
        NativeProgramRuntimeService(config(), safeInstructionCapacity = 512).use { service ->
            val endpoint = endpoint(9)
            val lease = start(service, endpoint, "timer")
            frame(service, endpoint, 1)
            val shutdown = await(service, service.request(endpoint, ProgramRuntimeActorCommand::Shutdown))
            assertEquals(ProgramRuntimeState.Idle, shutdown.state)
            assertEquals(1, service.runtimeMetrics().nativeActors)
            lease.closeAsync().get(5, TimeUnit.SECONDS)
            assertEquals(0, service.runtimeMetrics().nativeActors)
        }
    }

    @Test
    fun `expired server frames finish without retiring Guest instructions`() {
        install()
        // The transport translates this past JVM deadline to zero native time allowance.
        val past = System.nanoTime() - TimeUnit.SECONDS.toNanos(10)
        NativeProgramRuntimeService(config(), nanoTime = { past }).use { service ->
            val endpoint = endpoint(10)
            start(service, endpoint, "timer")
            val first = frame(service, endpoint, 1)
            assertEquals(0L, first.retiredInstructions)
            assertEquals(ProgramRuntimeState.Running, first.state)
            assertEquals(0L, frame(service, endpoint, 2).retiredInstructions)
        }
    }

    @Test
    fun `native carrier delivers redstone with one mailbox slot`() {
        install()
        val config = VmActorSchedulerConfig(workerCount = 1, maximumActors = 1, mailboxCapacity = 1, resultCapacityPerWorker = 1)
        NativeProgramRuntimeService(config, safeInstructionCapacity = 512).use { service ->
            val endpoint = endpoint(11)
            val lease = start(service, endpoint, "timer")
            val carrier = ActorProgramComputer(service, lease, { RedstoneCommitResult.Committed })
            await(service, carrier.resourceSnapshot())
            service.beginCapacityFrame(1)
            carrier.serverTick(1, 1)
            service.flushCapacityFrame()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (service.runtimeMetrics().retiredInstructionsTotal == 0L && System.nanoTime() < deadline) {
                service.pump(32)
                Thread.yield()
            }
            assertTrue(service.runtimeMetrics().retiredInstructionsTotal > 0, "redstone and Grant cannot deadlock a one-slot mailbox")
            carrier.closeAsync().get(5, TimeUnit.SECONDS)
        }
    }

    private fun install() {
        installFfmRuntime()
        VmRuntime.loadNativeLibrary(Path.of(requireNotNull(System.getProperty("compukters.ffi.library"))))
    }

    private fun config() = VmActorSchedulerConfig(workerCount = 2, maximumActors = 8, mailboxCapacity = 4, resultCapacityPerWorker = 8)

    private fun endpoint(id: Long) = VmActorEndpoint(ComputerId.fromLongs(716, id), 1)

    private fun start(
        service: NativeProgramRuntimeService,
        endpoint: VmActorEndpoint,
        fixture: String,
    ): ProgramRuntimeActorLease {
        val lease = assertNotNull(service.attachStandalone(endpoint))
        val bytes = Path.of(requireNotNull(System.getProperty("compukters.fleet.$fixture.fixture"))).readBytes()
        val result = await(service, service.request(endpoint) { ProgramRuntimeActorCommand.Start(it, bytes) })
        assertEquals(ProgramStartResult.Started, assertIs<ProgramRuntimeActorValue.Start>(result.value).result)
        return lease
    }

    private fun resources(
        service: NativeProgramRuntimeService,
        endpoint: VmActorEndpoint,
    ): ProgramResourceSnapshot.Available {
        val reply = await(service, service.request(endpoint, ProgramRuntimeActorCommand::ResourceSnapshot))
        val value = assertIs<ProgramRuntimeActorValue.ResourceSnapshotValue>(reply.value)
        return assertIs<ProgramResourceSnapshot.Available>(value.snapshot)
    }

    private fun frame(
        service: NativeProgramRuntimeService,
        endpoint: VmActorEndpoint,
        tick: Long,
    ): ProgramRuntimeActorObservation {
        service.beginCapacityFrame(tick)
        val pending = service.frame(endpoint, tick)
        service.flushCapacityFrame()
        return await(service, pending)
    }

    private fun <T> await(
        service: NativeProgramRuntimeService,
        future: CompletableFuture<T>,
    ): T {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!future.isDone) {
            check(System.nanoTime() - deadline < 0) { "native server service stalled" }
            service.pump(32)
            Thread.yield()
        }
        return future.join()
    }
}
