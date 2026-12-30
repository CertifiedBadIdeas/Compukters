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

package ru.lazyhat.compukters.core.device.runtime.program.integration

import org.junit.jupiter.api.io.TempDir
import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.network.AntennaPattern
import ru.lazyhat.compukters.core.network.FrameEngine
import ru.lazyhat.compukters.core.network.FramePort
import ru.lazyhat.compukters.core.network.FrameProgramHost
import ru.lazyhat.compukters.core.network.RadioMedium
import ru.lazyhat.compukters.core.network.RadioTerminal
import ru.lazyhat.compukters.core.network.RadioVector
import ru.lazyhat.compukters.core.network.WiredNetworkHost
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import ru.lazyhat.compukters.lang.runtime.fs.WorldFileSystemStore
import ru.lazyhat.compukters.lang.runtime.vm.FleetConfig
import ru.lazyhat.compukters.lang.runtime.vm.FleetEvent
import ru.lazyhat.compukters.lang.runtime.vm.FleetExecutionMode
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetwork
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetworkLink
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetworkPort
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetworkTransport
import ru.lazyhat.compukters.lang.runtime.vm.FleetTrunk
import ru.lazyhat.compukters.lang.runtime.vm.FleetWaitReason
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
import ru.lazyhat.compukters.lang.runtime.vm.RadioPosition
import ru.lazyhat.compukters.lang.runtime.vm.RadioTerrain
import ru.lazyhat.compukters.lang.runtime.vm.VmFleetBusyException
import ru.lazyhat.compukters.lang.runtime.vm.VmOutcome
import ru.lazyhat.compukters.lang.runtime.vm.VmRuntime
import ru.lazyhat.compukters.lang.runtime.vm.VmSession
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

class FrameTransportIntegrationTest {
    @Test
    fun `netd keeps a bound UDP socket after ARP reply capacity is exhausted`(
        @TempDir temp: Path,
    ) {
        // 32 simultaneous floods to 128 peers exhaust 4096 copies in one tick.
        runNetworkPair(temp, false, List(129) { "pressure" })
    }

    @Test
    fun `netd wait interruptions reach Guest IO handlers with their original cause`() {
        installFfmRuntime()
        VmRuntime.loadNativeLibrary(Path.of(requireNotNull(System.getProperty("compukters.ffi.library"))))
        val root = Path.of(requireNotNull(System.getProperty("compukters.services.directory")))
        VmSession.open(root.resolve("netd-interrupt.cpkt").readBytes(), listOf(WiredNetworkHost.SCHEMA)).use { vm ->
            fun next(): VmOutcome {
                repeat(100) {
                    val outcome = vm.advance(131072, 131072, 64)
                    if (outcome != VmOutcome.SliceExhausted) return outcome
                }
                error("No boundary after network wait")
            }
            for (op in listOf(9, 10, 12)) {
                val request = assertIs<VmOutcome.HostRequestBatch>(next()).requests.single()
                assertEquals(op, request.operation)
                vm.resumeFailure(request.identity, HostFailureKind.UNAVAILABLE, "detached")
            }
            assertIs<VmOutcome.Halted>(next())
        }
    }

    @Test
    fun `netd mailbox and frame waits complete under a single grant`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, true)
    }

    @Test
    fun `a primary socket survives adding and removing a second active link`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("hotplug", "hotplug")) { tick, network, machines ->
            if (tick == 1L || tick == 60L || tick == 140L) {
                // Both machines boot with eth1 installed. Only the cable changes at runtime.
                val primary = machines.mapIndexed { i, machine -> FleetNetworkPort(machine, 1, i + 1L) }
                val extra = machines.mapIndexed { i, machine -> FleetNetworkPort(machine, if (tick == 60L) 2L else -1L - i, i + 3L, index = 1) }
                network.configure(primary + extra)
            }
        }
    }

    @Test
    fun `one daemon isolates DHCP waits timers and identical UDP ports on two links`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("multi", "multi"), secondary = true)
    }

    @Test
    fun `extended interfaces isolate eth4 and wlan3 events and netd sockets`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("indexed", "indexed"))
    }

    @Test
    fun `network events preserve secondary frames and expire on the link clock`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("events", "events"), secondary = true)
    }

    @Test
    fun `netd shares one native link between processes and invalidates sockets on restart`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false)
    }

    @Test
    fun `netd discovers named services and exchanges text and bytes on automatic addresses`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("lan", "lan", "lan"))
    }

    @Test
    fun `netd discovers services across three physical switches`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("lan", "lan", "lan"), cascaded = true)
    }

    @Test
    fun `targeted resolution reaches the last of 64 peers caches and refreshes the binding`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(65) { "resolve" })
    }

    @Test
    fun `confirmed commands and requests keep service bindings warm without extending host lookups`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("confirmed", "confirmed"))
    }

    @Test
    fun `two clients share a lookup and positive hits expire without change announcements`(
        @TempDir temp: Path,
    ) {
        // Cold lookup and one refresh, each with one query and one reply.
        runNetworkPair(temp, false, listOf("cache", "cache"), expectedFrames = 4L)
    }

    @Test
    fun `messages survive lost data and receipts without redelivery after close or expiry`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("reliable", "reliable", "relay"))
    }

    @Test
    fun `services accept 32 short commands and recover from overflow`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("full", "full"))
    }

    @Test
    fun `eight maximum messages exhaust the service byte budget`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("large", "large"))
    }

    @Test
    fun `radio messages confirm admission and recover after queue pressure`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("full", "full"), wireless = true, tickLimit = 1200L)
    }

    @Test
    fun `radio recovers a missing receipt and a lost command after a long interruption`(
        @TempDir temp: Path,
    ) {
        var baseline = 0L
        var interrupted = 0L
        runNetworkPair(temp, false, List(2) { "radio-recovery" }, wireless = true) { tick, network, machines ->
            // The warm-up exchange leaves a cached binding. Move the receiver
            // just after the next data frame, before its receipt can travel.
            if (tick <= 220L) {
                baseline = network.status().delivered
            } else if (interrupted == 0L && network.status().delivered > baseline) {
                interrupted = tick
                network.moveRadios(mapOf(machines[1] to RadioPosition(1, 1000, 0, 0)))
            } else if (interrupted != 0L && tick == interrupted + 150L) {
                network.moveRadios(mapOf(machines[1] to RadioPosition(1, 16, 0, 0)))
            }
        }
        check(interrupted != 0L)
    }

    @Test
    fun `radio remembers a peer across a service restart and a thirteen tick contact with a namesake nearby`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(3) { "contact" }, wireless = true, tickLimit = 1100L) { tick, network, machines ->
            // The real peer is reachable only during a head-on encounter, then at the dock.
            when (tick) {
                180L, 527L -> network.moveRadios(mapOf(machines[1] to RadioPosition(1, 1000, 0, 0)))
                in 514L..526L -> network.moveRadios(mapOf(machines[1] to RadioPosition(1, (tick.toInt() - 520) * 10, 0, 2)))
                780L -> network.moveRadios(mapOf(machines[1] to RadioPosition(1, 16, 0, 0)))
            }
        }
    }

    @Test
    fun `radio scans keep namesakes separate and respect the requested window`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(3) { "radio-scan" }, wireless = true)
    }

    @Test
    fun `net stats and concurrent local clients share netd without traffic and recover after mailbox pressure`(
        @TempDir temp: Path,
    ) {
        for (radio in listOf(false, true)) {
            val store = Files.createDirectory(temp.resolve("radio-$radio"))
            runNetworkPair(store, false, List(2) { "stats" }, wireless = radio, expectedFrames = 0L, maxCopies = 0L)
        }
    }

    @Test
    fun `peers reuse a directory and returned services pin the original binding on both links`(
        @TempDir temp: Path,
    ) {
        for (radio in listOf(false, true)) {
            val store = Files.createDirectory(temp.resolve("radio-$radio"))
            runNetworkPair(store, false, List(2) { "peers" }, wireless = radio)
        }
    }

    @Test
    fun `a cold radio request completes on the first service reply and the next reuses it`(
        @TempDir temp: Path,
    ) {
        var baseline = 0L
        var cold = 0L
        var warm = 0L
        runNetworkPair(temp, false, List(2) { "radio-first" }, wireless = true) { tick, network, _ ->
            val delivered = network.status().delivered
            if (tick <= 100L) baseline = delivered
            if (tick == 150L) cold = delivered - baseline
            if (tick in 151L..166L) warm = delivered - baseline - cold
        }
        // Only the first request needs a discovery probe and its reply.
        check(warm > 0)
        assertEquals(warm + 2, cold)
    }

    @Test
    fun `radio clients accept late direct lookup replies from a busy dispatcher`(
        @TempDir temp: Path,
    ) {
        // Both miners broadcast at tick 100. Their peer gets no CPU until
        // both discovery rounds have ended, but its radio still queues frames.
        runNetworkPair(temp, false, List(3) { "radio-lookup" }, wireless = true, pauseFirst = 90L..175L)
    }

    @Test
    fun `wired discovery traffic cannot starve a receive submitted during a burst`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(
            temp,
            false,
            listOf("discovery-timer", "discovery-queries"),
            // Let the daemon start at full speed before limiting the receiver.
            firstBudget = { tick -> if (tick >= 85L) 500 else 131072 },
        )
    }

    @Test
    fun `radio discovery traffic cannot starve a receive timer on a slow host`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(
            temp,
            false,
            listOf("discovery-timer", "discovery-queries"),
            wireless = true,
            // Let the daemon start at full speed before limiting the receiver.
            firstBudget = { tick -> if (tick >= 85L) 500 else 131072 },
        )
    }

    @Test
    fun `a slow wired sender confirms a cold batch in input order without replaying commands`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(
            temp,
            false,
            List(9) { "slow-sender" },
            tickLimit = 1200L,
            firstBudget = { tick -> if (tick >= 85L) 1000 else 131072 },
        )
    }

    @Test
    fun `a slow radio sender confirms a cold batch in input order without replaying commands`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(
            temp,
            false,
            List(9) { "slow-sender" },
            wireless = true,
            tickLimit = 1200L,
            firstBudget = { tick -> if (tick >= 85L) 600 else 131072 },
        )
    }

    @Test
    fun `radio dispatch drains discovery and confirms distinct follow-up commands without duplicates`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(25) { "radio-window" }, wireless = true)
    }

    @Test
    fun `cold find scales across simultaneous wired clients`(
        @TempDir temp: Path,
    ) {
        for (miners in listOf(32, 64, 128)) {
            val store = Files.createDirectory(temp.resolve("miners-$miners"))
            // Bound total copies, including full inbox drops, as the fleet grows.
            runNetworkPair(store, false, List(miners + 1) { "lookup" }, maxCopies = 32L * miners)
        }
    }

    @Test
    fun `cold find separates overlapping keys and skips a namesake missing the service`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(35) { "mixed" })
    }

    @Test
    fun `short replies free reservations while retaining more than 32 live receipts`(
        @TempDir temp: Path,
    ) {
        // Isolate retained capacity from the dispatcher's throughput. Give the
        // Guest several frames per link tick only in this test.
        runNetworkPair(temp, false, List(49) { "hold" }, framesPerTick = 3, tickLimit = 1200L)
    }

    @Test
    fun `a full wired inbox of simultaneous requests gets distinct replies without application retries`(
        @TempDir temp: Path,
    ) {
        // Exercise repeated receive/reply handoffs and closing the service
        // immediately after the final local reply commit.
        runNetworkPair(temp, false, List(17) { "wave" })
    }

    @Test
    fun `128 miners recover from simultaneous cold requests with one staggered retry each`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(129) { "burst" }, tickLimit = 2200L)
    }

    @Test
    fun `128 miners requesting jobs in small groups receive their assignments without retrying`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(129) { "paced" }, tickLimit = 2000L)
    }

    @Test
    fun `batch dispatcher sends a distinct command to each of 128 miners`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(129) { "batch" }, tickLimit = 1400L)
    }

    @Test
    fun `stopped senders release pending bytes and cannot retry into a reopened inbox`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("reclaim", "reclaim"))
    }

    @Test
    fun `a full service queue cannot block the ninth command to another service`(
        @TempDir temp: Path,
    ) {
        var delivered = 0L
        var peak = 0L
        runNetworkPair(temp, false, listOf("sliding", "sliding")) { _, network, _ ->
            val total = network.status().delivered
            peak = maxOf(peak, total - delivered)
            delivered = total
        }
        // On this two-port cable a serialized sender can deliver one command
        // and receive one receipt per tick. The short commands must overlap.
        check(peak > 2) { "No pipelined delivery on the cable (peak = $peak)" }
    }

    @Test
    fun `batch results isolate missing and invalid targets from namesakes while preserving unrelated mail`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(4) { "batch-errors" })
    }

    @Test
    fun `radio batch discovery rejects malformed probes and selects the matching service without retrying`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(4) { "batch-errors" }, wireless = true)
    }

    @Test
    fun `dispatcher verifies a distinct assignment with each of 32 miners`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, List(33) { "dispatch" }, tickLimit = 2200L)
    }

    @Test
    fun `requests recover a lost reply after close and reject unrelated duplicate or late replies`(
        @TempDir temp: Path,
    ) {
        runNetworkPair(temp, false, listOf("replies", "replies", "reply-relay"))
    }

    private fun runNetworkPair(
        temp: Path,
        singleGrant: Boolean,
        roles: List<String> = if (singleGrant) listOf("turn", "turn") else listOf("parent", "peer"),
        cascaded: Boolean = false,
        secondary: Boolean = false,
        wireless: Boolean = false,
        expectedFrames: Long? = null,
        maxCopies: Long? = null,
        tickLimit: Long = 750L,
        framesPerTick: Int = 1,
        pauseFirst: LongRange = LongRange.EMPTY,
        firstBudget: (Long) -> Int = { 131072 },
        beforeTick: ((Long, FleetNetwork, List<Long>) -> Unit)? = null,
    ) {
        installFfmRuntime()
        VmRuntime.loadNativeLibrary(Path.of(requireNotNull(System.getProperty("compukters.ffi.library"))))
        val root = Path.of(requireNotNull(System.getProperty("compukters.services.directory")))
        val daemon = Path.of(requireNotNull(System.getProperty("compukters.netdRuntime.artifact"))).readBytes()
        val large = roles.size > 32
        val config =
            if (large) {
                FleetConfig(8, 256, 512, 131072, 131072, 64, 128, executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES)
            } else {
                FleetConfig(2, 64, 64, 131072, 131072, 64, 128, executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES)
            }
        val rom =
            testSystemImage(
                listOf(
                    "/bin/abandon" to root.resolve("netd-abandon.cpkt").readBytes(),
                    "/bin/cache-client" to root.resolve("netd-cache-client.cpkt").readBytes(),
                    "/bin/client" to root.resolve("netd-client.cpkt").readBytes(),
                    "/bin/contender" to root.resolve("netd-contender.cpkt").readBytes(),
                    "/bin/netd" to daemon,
                    "/bin/net" to Path.of(requireNotNull(System.getProperty("compukters.netRuntime.artifact"))).readBytes(),
                    "/bin/turn" to root.resolve("netd-turn.cpkt").readBytes(),
                ),
            )
        WorldFileSystemStore.open(temp.toRealPath()).use { store ->
            VmRuntime.openFleet(config).use { fleet ->
                val machines =
                    roles.mapIndexed { index, name ->
                        val id = ComputerId.fromLongs(1, index + 1L)
                        val app = root.resolve("netd-$name.cpkt").readBytes()
                        VmSession.openInStore(app, store, id, rom, listOf(WiredNetworkHost.SCHEMA)).use { it.transferToFleet(fleet) }
                    }
                val network = FleetNetwork(fleet as FleetNetworkTransport)
                val deadline = System.nanoTime() + if (large) 45_000_000_000L else 15_000_000_000L
                val halted = mutableSetOf<Long>()
                try {
                    val worlds = mapOf(1L to object : RadioTerrain {})
                    if (roles.first() == "indexed") {
                        network.configure(
                            machines.flatMapIndexed { i, machine ->
                                listOf(
                                    FleetNetworkPort(machine, 1, i + 1L),
                                    FleetNetworkPort(machine, 2, i + 3L, index = 5),
                                    FleetNetworkPort(machine, 3, i + 5L, directional = true, index = 8, radio = RadioPosition(3, i, 0, 0)),
                                )
                            },
                        )
                    } else if (wireless) {
                        // Keep each cable isolated.
                        val cables = machines.mapIndexed { i, machine -> FleetNetworkPort(machine, i + 2L, i + 3L) }
                        val radios =
                            machines.mapIndexed { i, machine ->
                                // Keep the entire fleet in one collision domain.
                                val spacing = if (machines.size == 2) 16 else 4
                                val position = RadioPosition(1, i % 5 * spacing, 0, i / 5 * spacing)
                                FleetNetworkPort(machine, 1, i + 1L, directional = true, index = 2, radio = position)
                            }
                        network.configure(cables + radios)
                    } else if (roles.last() == "relay" || roles.last() == "reply-relay") {
                        network.configure(
                            listOf(
                                FleetNetworkPort(machines[0], 1, 1),
                                FleetNetworkPort(machines[1], 2, 2),
                                FleetNetworkPort(machines[2], 1, 3),
                                FleetNetworkPort(machines[2], 2, 4, index = 1),
                            ),
                        )
                    } else if (cascaded) {
                        network.configure(
                            machines.mapIndexed { i, machine -> FleetNetworkPort(machine, i + 1L, i + 1L, branch = 1) },
                            trunks = listOf(FleetTrunk(5, 9), FleetTrunk(10, 13)),
                        )
                    } else {
                        val ports = machines.mapIndexed { i, machine -> FleetNetworkPort(machine, 1, i + 1L) }
                        network.configure(
                            if (secondary) {
                                ports + machines.mapIndexed { i, machine -> FleetNetworkPort(machine, 2, i + 3L, index = 1) }
                            } else {
                                ports
                            },
                        )
                    }
                    if (singleGrant) {
                        machines.forEach { fleet.grantFrame(it, 1, 131072, 1_000_000_000L, deadline) }
                        while (halted.size < machines.size) {
                            check(System.nanoTime() < deadline) { "Local exchange required a second grant, ${network.status()}" }
                            val event = fleet.poll() ?: continue
                            if (event is FleetEvent.Quiescent) continue
                            val report = assertIs<FleetEvent.Outcome>(event)
                            if (report.outcome is VmOutcome.ProcessEntered || report.outcome is VmOutcome.ProcessExited) continue
                            assertIs<VmOutcome.Halted>(report.outcome, report.outcome.toString())
                            halted += report.machine
                        }
                        assertEquals(0L, network.status().receiving)
                        return
                    }

                    fun drainEvents(tick: Long) {
                        while (true) {
                            when (val event = fleet.poll() ?: break) {
                                is FleetEvent.Quiescent -> {
                                    continue
                                }

                                is FleetEvent.Outcome -> {
                                    if (event.outcome is VmOutcome.ProcessEntered || event.outcome is VmOutcome.ProcessExited) continue
                                    assertIs<VmOutcome.Halted>(event.outcome, "Machine ${event.machine} at tick $tick, ${event.outcome}")
                                    halted += event.machine
                                }

                                else -> {
                                    error("Unexpected fleet event $event")
                                }
                            }
                        }
                    }

                    var observed = 0L
                    for (tick in 1L..tickLimit) {
                        beforeTick?.invoke(tick, network, machines)
                        if (wireless) network.sampleRadio(worlds)
                        if ((tick - 1) % framesPerTick == 0L) {
                            network.advanceWithTraffic(setOf(1L, 2L, 3L), { _, _ -> }) { _, _, sample ->
                                observed += (sample and 65535) + ((sample ushr 16) and 65535)
                            }
                        }
                        for (machine in machines) {
                            if (machine in halted || (machine == machines.first() && tick in pauseFirst)) continue
                            while (true) {
                                try {
                                    val budget = if (machine == machines.first()) firstBudget(tick) else 131072
                                    fleet.grantFrame(machine, tick, budget, 1_000_000_000L, deadline)
                                    break
                                } catch (busy: VmFleetBusyException) {
                                    // Let workers publish outcomes while their input queue is full.
                                    drainEvents(tick)
                                    if (machine in halted) break
                                    if (System.nanoTime() >= deadline) throw busy
                                    Thread.sleep(1)
                                }
                            }
                        }
                        // A pure native link wait intentionally emits no quiescent event.
                        // Drive the link clock independently, as the server does.
                        Thread.sleep(10)
                        check(System.nanoTime() < deadline) { "Timed out at tick $tick, ${network.status()}" }
                        drainEvents(tick)
                        if (halted.size == machines.size) break
                    }
                    assertEquals(machines.toSet(), halted, network.status().toString())
                    if (maxCopies != null) {
                        val status = network.status()
                        val copies = status.delivered + status.dropped + status.pendingCopies
                        check(copies <= maxCopies) { "Too many frame copies: $status" }
                    }
                    if (expectedFrames != null) assertEquals(expectedFrames, network.status().delivered)
                    if (cascaded) check(observed > 0) { "No trunk activity" }
                } finally {
                    machines.forEach { fleet.stop(it) }
                    val stopped = mutableSetOf<Long>()
                    val cleanup = System.nanoTime() + 5_000_000_000L
                    while (stopped.size < machines.size && System.nanoTime() < cleanup) {
                        val event = fleet.poll()
                        if (event is FleetEvent.Stopped) stopped += event.machine
                    }
                    assertEquals(machines.toSet(), stopped)
                }
            }
        }
    }

    @Test
    fun `autonomous VM sessions forward two addressed frames through a waiting Guest relay`() {
        installFfmRuntime()
        VmRuntime.loadNativeLibrary(Path.of(requireNotNull(System.getProperty("compukters.ffi.library"))))
        val root = Path.of(requireNotNull(System.getProperty("compukters.frame.artifacts")))
        val engine = FrameEngine()
        val segment = engine.segment()
        val config = FleetConfig(1, 64, 64, 131072, 131072, 32, 64, executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES)
        VmRuntime.openFleet(config).use { fleet ->
            class Node(
                id: Long,
                name: String,
            ) {
                val port: FramePort = segment.attach(id)
                val host = FrameProgramHost(port)
                val machine =
                    VmSession.open(root.resolve(name + ".cpkt").readBytes(), host.capabilitySchemas).use {
                        it.transferToFleet(fleet)
                    }

                fun start() = fleet.grantFrame(machine, 1, 131072, 1_000_000_000L, System.nanoTime() + 10_000_000_000L)
            }

            val source = Node(1, "source")
            val relay = Node(2, "relay")
            val sink = Node(3, "sink")
            val nodes = listOf(source, relay, sink)
            val deadline = System.nanoTime() + 10_000_000_000L
            val halted = mutableSetOf<Long>()

            fun nextCall(
                node: Node,
                operation: Int,
            ) {
                while (System.nanoTime() < deadline) {
                    val event = fleet.poll() ?: continue
                    if (event is FleetEvent.Quiescent) continue
                    val report = assertIs<FleetEvent.Outcome>(event)
                    if (report.outcome is VmOutcome.Halted) {
                        halted += report.machine
                        if (halted.size == nodes.size) return
                        continue
                    }
                    assertEquals(node.machine, report.machine)
                    val req = assertIs<VmOutcome.HostRequestBatch>(report.outcome).requests.single()
                    assertEquals(operation, req.operation)
                    val action = node.host.dispatch(ProgramAddonRequest(req.identity, req.capability, req.operation, req.arguments))
                    if (operation == 2) {
                        assertSame(ProgramAddonDispatch.Pending, action)
                    } else {
                        fleet.reply(node.machine, req.identity, assertIs<ProgramAddonDispatch.Completed>(action).response)
                    }
                    return
                }
                error("Timed out waiting for a VM network event")
            }

            fun deliver(node: Node) {
                engine.advance()
                assertSame(node.port, engine.nextReady())
                val completion = node.host.poll(1).single()
                fleet.reply(node.machine, completion.identity, completion.response)
            }
            try {
                for (node in listOf(sink, relay)) {
                    node.start()
                    nextCall(node, 2)
                }
                source.start()
                nextCall(source, 1)
                deliver(relay)
                nextCall(relay, 1)
                deliver(sink)
                nextCall(sink, -1)
                assertEquals(nodes.map { it.machine }.toSet(), halted)
                assertEquals(4L, engine.delivered)
                assertEquals(0, engine.pendingCopies)
            } finally {
                nodes.forEach { fleet.stop(it.machine) }
                val stopped = mutableSetOf<Long>()
                val cleanup = System.nanoTime() + 5_000_000_000L
                while (stopped.size < nodes.size && System.nanoTime() < cleanup) {
                    val event = fleet.poll()
                    if (event is FleetEvent.Stopped) stopped += event.machine
                }
                assertEquals(nodes.size, stopped.size)
            }
        }
    }

    @Test
    fun `native MAC reads and external fallback each stop at their own per-frame limit`() {
        installFfmRuntime()
        VmRuntime.loadNativeLibrary(Path.of(requireNotNull(System.getProperty("compukters.ffi.library"))))
        val root = Path.of(requireNotNull(System.getProperty("compukters.services.directory")))
        val app = root.resolve("netd-credits.cpkt").readBytes()
        val config = FleetConfig(1, 64, 64, 4096, 256, 16, 256, executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES)
        for (native in listOf(true, false)) {
            VmRuntime.openFleet(config).use { fleet ->
                val machine = VmSession.open(app, listOf(WiredNetworkHost.SCHEMA)).use { it.transferToFleet(fleet) }
                val network = FleetNetwork(fleet as FleetNetworkTransport)
                if (native) network.configure(listOf(FleetNetworkPort(machine, 1, 1)))
                val deadline = System.nanoTime() + 10_000_000_000L
                try {
                    var tick = 1L
                    var external = 0
                    fleet.grantFrame(machine, tick, 131072, 1_000_000_000L, deadline)
                    while (true) {
                        check(System.nanoTime() < deadline) { "MAC reads stalled at tick $tick" }
                        when (val event = fleet.poll() ?: continue) {
                            is FleetEvent.Quiescent -> {
                                val frame = event.frame ?: continue
                                if (frame.reason != FleetWaitReason.REQUESTS) continue
                                assertEquals(if (native) 16 else 0, frame.requestsLeft)
                                assertEquals(tick * (if (native) 128 else 16), network.status().nativeRequests + external)
                                fleet.grantFrame(machine, ++tick, 131072, 1_000_000_000L, deadline)
                            }

                            is FleetEvent.Outcome -> {
                                val outcome = event.outcome
                                if (outcome is VmOutcome.Halted) break
                                for (request in assertIs<VmOutcome.HostRequestBatch>(outcome).requests) {
                                    check(!native)
                                    assertEquals(5, request.operation)
                                    external++
                                    fleet.reply(machine, request.identity, HostResponse.LongSuccess(1L))
                                }
                            }

                            else -> {
                                error("Unexpected event $event")
                            }
                        }
                    }
                    assertEquals(if (native) 2L else 9L, tick)
                    assertEquals(129L, network.status().nativeRequests + external)
                } finally {
                    fleet.stop(machine)
                    val cleanup = System.nanoTime() + 5_000_000_000L
                    while (fleet.poll() !is FleetEvent.Stopped) {
                        check(System.nanoTime() < cleanup) { "Timed out stopping MAC reader" }
                    }
                }
            }
        }
    }

    @Test
    fun `native delivery wakes other workers without JVM requests or extra host credit`() = nativeRelay(false)

    @Test
    fun `station can aim the return beam after the first native transmission`() = nativeRelay(true)

    private fun nativeRelay(radio: Boolean) {
        installFfmRuntime()
        VmRuntime.loadNativeLibrary(Path.of(requireNotNull(System.getProperty("compukters.ffi.library"))))
        val root = Path.of(requireNotNull(System.getProperty("compukters.frame.artifacts")))
        val config = FleetConfig(3, 64, 64, 131072, 131072, 1, 64, executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES)
        VmRuntime.openFleet(config).use { fleet ->
            val machines =
                listOf("source", "relay", "sink").map { name ->
                    VmSession.open(root.resolve(name + ".cpkt").readBytes(), listOf(WiredNetworkHost.SCHEMA)).use {
                        it.transferToFleet(fleet)
                    }
                }
            val network = FleetNetwork(fleet as FleetNetworkTransport)
            val deadline = System.nanoTime() + 10_000_000_000L
            val halted = mutableSetOf<Long>()

            fun await(condition: () -> Boolean) {
                while (!condition()) {
                    check(System.nanoTime() < deadline) { "Timed out waiting for native network ${network.status()}" }
                    when (val event = fleet.poll() ?: continue) {
                        is FleetEvent.Quiescent -> {
                            check(event.frame?.reason != FleetWaitReason.REQUESTS)
                        }

                        is FleetEvent.Outcome -> {
                            assertIs<VmOutcome.Halted>(event.outcome)
                            halted += event.machine
                        }

                        else -> {
                            error("Unexpected fleet event $event")
                        }
                    }
                }
            }

            val ports = machines.mapIndexed { index, machine -> FleetNetworkPort(machine, 1, index + 1L, directional = radio) }

            fun aimStation(aimed: Boolean) {
                val ship = RadioVector(0.0, 0.0, 0.0)
                val station = RadioVector(5000.0, 0.0, 0.0)
                val beam = AntennaPattern.beam(station - ship, 5.0, 20.0)
                val reply = if (aimed) AntennaPattern.beam(ship - station, 5.0, 20.0) else AntennaPattern.OMNI
                val terminals =
                    mapOf(
                        machines[0] to RadioTerminal(ship, beam, null),
                        machines[1] to RadioTerminal(station, reply, AntennaPattern.OMNI),
                        machines[2] to RadioTerminal(ship, null, AntennaPattern.OMNI),
                    )
                val medium = RadioMedium(1000.0, terminals::get)
                val links =
                    machines.flatMap { from ->
                        machines.filter { to -> medium.reaches(from, to) }.map { to -> FleetNetworkLink(from, to) }
                    }
                assertEquals(if (aimed) 2 else 1, links.size)
                network.configure(ports, links)
            }

            try {
                val origin = RadioPosition(2, 0, 0, 0)
                val receivers = ports.map { it.copy(segment = 2, directional = true, index = 2, radio = origin) }
                val initial = network.configure(ports + receivers)
                val positions = machines.associateWith { origin.copy(x = -65, y = 256, z = 1) }
                assertEquals(initial, network.moveRadios(positions))
                kotlin.test.assertFails { network.moveRadios(positions + (Long.MAX_VALUE to origin)) }
                assertEquals(initial, network.status())
                if (radio) aimStation(false) else network.configure(ports)
                machines.forEach { fleet.grantFrame(it, 1, 131072, 1_000_000_000L, deadline) }
                await { network.status().let { it.sending == 1L && it.receiving == 2L } }
                assertEquals(2L, network.advance().delivered)
                // The relay can receive and forward on one grant even with one external credit.
                await { network.status().sending == 1L }
                if (radio) aimStation(true)
                val status = network.advance()
                assertEquals(4L, status.nativeRequests)
                assertEquals(4L, status.delivered)
                assertEquals(0L, status.pendingCopies)
                assertEquals(0L, status.backloggedReplies)
                await { halted.size == machines.size }
                assertEquals(machines.toSet(), halted)
            } finally {
                machines.forEach { fleet.stop(it) }
                val stopped = mutableSetOf<Long>()
                val cleanup = System.nanoTime() + 5_000_000_000L
                while (stopped.size < machines.size && System.nanoTime() < cleanup) {
                    val event = fleet.poll()
                    if (event is FleetEvent.Stopped) stopped += event.machine
                }
                assertEquals(machines.size, stopped.size)
            }
        }
    }
}
