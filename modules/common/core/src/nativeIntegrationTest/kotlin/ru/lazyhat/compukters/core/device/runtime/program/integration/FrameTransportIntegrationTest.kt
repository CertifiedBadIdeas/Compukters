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

import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.network.FrameEngine
import ru.lazyhat.compukters.core.network.FramePort
import ru.lazyhat.compukters.core.network.FrameProgramHost
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetConfig
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetEvent
import ru.lazyhat.compukters.lang.runtime.vm.FleetExecutionMode
import ru.lazyhat.compukters.lang.runtime.vm.VmOutcome
import ru.lazyhat.compukters.lang.runtime.vm.VmRuntime
import ru.lazyhat.compukters.lang.runtime.vm.VmSession
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

class FrameTransportIntegrationTest {
    @Test
    fun `autonomous VM sessions forward two addressed frames through a waiting Guest relay`() {
        installFfmRuntime()
        VmRuntime.loadNativeLibrary(Path.of(requireNotNull(System.getProperty("compukters.ffi.library"))))
        val root = Path.of(requireNotNull(System.getProperty("compukters.frame.artifacts")))
        val engine = FrameEngine()
        val segment = engine.segment()
        val config = ExperimentalFleetConfig(1, 64, 64, 131072, 131072, 32, 64, executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES)
        VmRuntime.openExperimentalFleet(config).use { fleet ->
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
                    if (event is ExperimentalFleetEvent.Quiescent) continue
                    val report = assertIs<ExperimentalFleetEvent.Outcome>(event)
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
                    if (event is ExperimentalFleetEvent.Stopped) stopped += event.machine
                }
                assertEquals(nodes.size, stopped.size)
            }
        }
    }
}
