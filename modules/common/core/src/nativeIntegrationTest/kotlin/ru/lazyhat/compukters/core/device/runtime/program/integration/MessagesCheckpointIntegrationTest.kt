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
import ru.lazyhat.compukters.core.network.WiredNetworkHost
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import ru.lazyhat.compukters.lang.runtime.fs.WorldFileSystemStore
import ru.lazyhat.compukters.lang.runtime.vm.Fleet
import ru.lazyhat.compukters.lang.runtime.vm.FleetConfig
import ru.lazyhat.compukters.lang.runtime.vm.FleetEvent
import ru.lazyhat.compukters.lang.runtime.vm.FleetExecutionMode
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetwork
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetworkPort
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetworkTransport
import ru.lazyhat.compukters.lang.runtime.vm.FleetTimer
import ru.lazyhat.compukters.lang.runtime.vm.VmFleetBusyException
import ru.lazyhat.compukters.lang.runtime.vm.VmOutcome
import ru.lazyhat.compukters.lang.runtime.vm.VmRuntime
import ru.lazyhat.compukters.lang.runtime.vm.VmSession
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MessagesCheckpointIntegrationTest {
    @Test
    fun `restore recovers a receipt after the one shot service closed`(
        @TempDir temp: Path,
    ) = scenario(temp, 1)

    @Test
    fun `restore recovers the application reply after the one shot service closed`(
        @TempDir temp: Path,
    ) = scenario(temp, 7)

    @Test
    fun `restore retries lost data only after the same binding answers`(
        @TempDir temp: Path,
    ) = scenario(temp, 2)

    @Test
    fun `expiry during unload prevents even a probe`(
        @TempDir temp: Path,
    ) = scenario(temp, 3)

    @Test
    fun `a replacement service cannot authorize replay`(
        @TempDir temp: Path,
    ) = scenario(temp, 4)

    @Test
    fun `a new fleet cannot authorize replay even at the same clock reading`(
        @TempDir temp: Path,
    ) {
        val timers = mutableListOf<FleetTimer>()
        scenario(temp, 5, timers)
        scenario(temp, 6, timers)
    }

    private fun scenario(
        temp: Path,
        mode: Int,
        timers: MutableList<FleetTimer> = mutableListOf(),
    ) {
        installFfmRuntime()
        VmRuntime.loadNativeLibrary(Path.of(requireNotNull(System.getProperty("compukters.ffi.library"))))
        val root = Path.of(requireNotNull(System.getProperty("compukters.services.directory")))
        val daemon = Path.of(requireNotNull(System.getProperty("compukters.netdRuntime.artifact"))).readBytes()
        val rom = testSystemImage(listOf("/bin/netd" to daemon))
        val config = FleetConfig(2, 64, 64, 131072, 131072, 64, 128, executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES)
        val schemas = listOf(WiredNetworkHost.SCHEMA)
        val senderId = ComputerId.fromLongs(1, 1)
        WorldFileSystemStore.open(temp.toRealPath()).use { store ->
            VmRuntime.openFleet(config).use { fleet ->
                val deadline = System.nanoTime() + 15_000_000_000L
                val network = FleetNetwork(fleet as FleetNetworkTransport)

                fun open(
                    name: String,
                    id: ComputerId,
                ): Long =
                    VmSession.openInStore(root.resolve("netd-checkpoint$name.cpkt").readBytes(), store, id, rom, schemas).use {
                        it.transferToFleet(fleet)
                    }

                fun restore(tick: Long): Long {
                    val restored = requireNotNull(VmSession.restoreInStore(store, senderId, rom, schemas))
                    return restored.session.use {
                        store.discardCheckpoint(senderId)
                        it.transferToFleet(fleet, tick, timers)
                    }
                }

                val first = if (mode == 6) 91L else 1L
                repeat((first - 1).toInt()) { network.advance() }
                var sender = if (mode == 6) restore(first) else open("", senderId)
                val receiver = open("", ComputerId.fromLongs(mode.toLong(), 2))
                val relay = open("-relay", ComputerId.fromLongs(mode.toLong(), 3))

                fun connect() {
                    network.configure(
                        listOf(
                            FleetNetworkPort(sender, 1, if (mode == 6) 5L else mode.toLong()),
                            FleetNetworkPort(receiver, 2, mode + 10L),
                            FleetNetworkPort(relay, 1, mode + 20L),
                            FleetNetworkPort(relay, 2, mode + 30L, index = 1),
                        ),
                    )
                }

                try {
                    connect()
                    val halted = mutableSetOf<Long>()
                    val reload = if (mode == 3) 190L else 91L
                    for (tick in first..350L) {
                        check(System.nanoTime() < deadline) { "Timed out at tick $tick" }
                        // In the lost-DATA case suspend inside the native write itself.
                        val sending = mode == 2 && tick in 50L..81L && sender >= 0L && network.status().sending > 0L
                        if (mode == 2 && tick == 82L) check(sender < 0L) { "Missed in-flight command" }
                        if (sending || (mode != 2 && tick == 82L)) {
                            check(sender !in halted)
                            val previous = sender
                            sender = -1L
                            timers.addAll(save(fleet, previous, tick, store, senderId, deadline))
                            if (mode == 5) {
                                assertEquals(setOf(receiver, relay), halted)
                                return
                            }
                        }
                        if (tick == reload && mode != 6) {
                            sender = restore(tick)
                            connect()
                        }
                        network.advance()
                        for (machine in listOf(sender, receiver, relay)) {
                            if (machine < 0L || machine in halted) continue
                            while (true) {
                                try {
                                    fleet.grantFrame(machine, tick, 131072, 1_000_000_000L, deadline)
                                    break
                                } catch (busy: VmFleetBusyException) {
                                    if (System.nanoTime() >= deadline) throw busy
                                    Thread.sleep(1)
                                }
                            }
                        }
                        Thread.sleep(10)
                        while (true) {
                            val event = fleet.poll() ?: break
                            if (event is FleetEvent.Quiescent) continue
                            val report = assertIs<FleetEvent.Outcome>(event)
                            if (report.outcome is VmOutcome.ProcessEntered || report.outcome is VmOutcome.ProcessExited) continue
                            assertIs<VmOutcome.Halted>(report.outcome, "Machine ${report.machine} at tick $tick, ${report.outcome}")
                            halted += report.machine
                        }
                        if (halted.size == 3) return
                    }
                    error("Only $halted halted")
                } finally {
                    val active = mutableSetOf(receiver, relay)
                    if (sender >= 0L) active += sender
                    active.forEach { fleet.stop(it) }
                    val end = System.nanoTime() + 5_000_000_000L
                    while (active.isNotEmpty() && System.nanoTime() < end) {
                        val event = fleet.poll()
                        if (event is FleetEvent.Stopped) active.remove(event.machine)
                    }
                    check(active.isEmpty())
                }
            }
        }
    }

    private fun save(
        fleet: Fleet,
        sender: Long,
        tick: Long,
        store: WorldFileSystemStore,
        id: ComputerId,
        deadline: Long,
    ): List<FleetTimer> {
        fleet.detachForCheckpoint(sender, tick)
        while (true) {
            check(System.nanoTime() < deadline)
            val event = fleet.pollLifecycle(sender)
            if (event == null) {
                Thread.sleep(1)
                continue
            }
            if (event is FleetEvent.Quiescent) continue
            val detached = assertIs<FleetEvent.Detached>(event)
            VmSession.restoreFromFleet(fleet, sender).use { it.checkpoint(store, id, ByteArray(0)) }
            // A timer can reach zero just before detach and still need delivery on restore.
            return detached.timers
        }
    }
}
