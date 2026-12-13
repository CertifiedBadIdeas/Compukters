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

package ru.lazyhat.compukters.core.device.runtime.program

import ru.lazyhat.compukters.api.addon.ProgramAddonAction
import ru.lazyhat.compukters.api.addon.ProgramAddonCompletion
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.compiler.runtime.CompilerSubmissionResult
import ru.lazyhat.compukters.core.device.runtime.compiler.CompilerCompletionRouter
import ru.lazyhat.compukters.core.device.runtime.compiler.ComputerCompilationAddress
import ru.lazyhat.compukters.core.device.runtime.compiler.ComputerCompilationOutcome
import ru.lazyhat.compukters.core.device.runtime.compiler.ComputerCompilationRequest
import ru.lazyhat.compukters.core.device.runtime.compiler.ComputerCompiler
import ru.lazyhat.compukters.core.device.runtime.compiler.ComputerCompilerCompletion
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostOperationSchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.capability.HostValueType
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import ru.lazyhat.compukters.lang.runtime.fs.VmDirectoryListing
import ru.lazyhat.compukters.lang.runtime.fs.VmFileChunk
import ru.lazyhat.compukters.lang.runtime.fs.VmFileStat
import ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath
import ru.lazyhat.compukters.lang.runtime.vm.CapabilityIdentity
import ru.lazyhat.compukters.lang.runtime.vm.GuestTrap
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
import ru.lazyhat.compukters.lang.runtime.vm.QuotaKind
import ru.lazyhat.compukters.lang.runtime.vm.RedstoneWire
import ru.lazyhat.compukters.lang.runtime.vm.TerminalCell
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalModifier
import ru.lazyhat.compukters.lang.runtime.vm.TerminalPosition
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import ru.lazyhat.compukters.lang.runtime.vm.TerminalUpdate
import ru.lazyhat.compukters.lang.runtime.vm.VmAdmissionException
import ru.lazyhat.compukters.lang.runtime.vm.VmAdvanceResult
import ru.lazyhat.compukters.lang.runtime.vm.VmBootException
import ru.lazyhat.compukters.lang.runtime.vm.VmBridgeException
import ru.lazyhat.compukters.lang.runtime.vm.VmCompilationRequest
import ru.lazyhat.compukters.lang.runtime.vm.VmCompilationSource
import ru.lazyhat.compukters.lang.runtime.vm.VmFault
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequest
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmOutcome
import ru.lazyhat.compukters.lang.runtime.vm.VmResourceSnapshot
import ru.lazyhat.compukters.lang.runtime.vm.VmStartException
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import ru.lazyhat.compukters.lang.runtime.vm.VmVerificationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProgramRuntimeHostTest {
    @Test
    fun `capture publishes before closing and retains the session on write failure`() {
        val request = timer(51, 20)
        val session = ScriptedSession(listOf(VmOutcome.HostRequestBatch(listOf(request))), defaultOutcome = VmOutcome.WaitingForHostQuota)
        val host = ProgramRuntimeHost(ProgramVmSessionFactory { session })
        host.start(byteArrayOf(1))
        host.serverTick(10)
        session.checkpointError = VmBridgeException("write failed")
        assertFailsWith<VmBridgeException> { host.hibernate(11, byteArrayOf(4)) }
        assertEquals(0, session.closeCalls)
        assertEquals(ProgramRuntimeState.Running, host.state)
        session.checkpointError = null
        assertTrue(host.hibernate(11, byteArrayOf(4)))
        val saved = ProgramHostCheckpoint.decode(requireNotNull(session.capturedCheckpoint))
        assertEquals(19L, saved.timers.single().remainingTicks)
        assertEquals(request.identity, saved.timers.single().identity)
        assertEquals(1, session.closeCalls)
        assertEquals(ProgramRuntimeState.Closed, host.state)
    }

    @Test
    fun `unsettled addon mutation prevents publication`() {
        val request = VmHostRequest(1, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)))
        val session = ScriptedSession(listOf(VmOutcome.HostRequestBatch(listOf(request))), defaultOutcome = VmOutcome.WaitingForHostQuota)
        val host =
            ProgramRuntimeHost(
                ProgramVmSessionFactory { session },
                addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA),
                addonRequestPort = { true },
            )
        host.start(byteArrayOf(1))
        host.serverTick(10)
        assertFailsWith<IllegalStateException> { host.hibernate(10, byteArrayOf()) }
        assertNull(session.capturedCheckpoint)
        assertTrue(host.completeAddon(ProgramAddonCompletion(request.identity, HostResponse.IntSuccess(3))))
        assertTrue(host.hibernate(10, byteArrayOf()))
    }

    @Test
    fun `restoration parks execution until durable consumption and preserves timer remaining time`() {
        // Include checkpoints written before terminal waits kept pending timers runnable.
        for (waitingForInput in listOf(false, true)) {
            val request = VmHostRequest(51, CapabilityIdentity("compukter", "timer", 1, 0), 0, listOf(VmValue.I32(20)))
            val saved =
                ProgramHostCheckpoint(
                    waitingForInput,
                    GrantedResourceBudgetSnapshot(701, 81, false),
                    0,
                    listOf(0),
                    listOf(ProgramTimerCheckpoint(request.identity, 0, 20, 9)),
                    byteArrayOf(1, 2),
                ).encode()
            val restored = ScriptedSession(listOf(VmOutcome.WaitingForHostQuota), defaultOutcome = VmOutcome.WaitingForHostQuota)
            var discarded = false
            val host =
                ProgramRuntimeHost(
                    object : ProgramVmSessionFactory {
                        override fun open(artifact: ByteArray): ProgramVmSession = error("cold boot must not run")

                        override fun restoreBoot() = ProgramVmRestoration(restored, saved)

                        override fun discardCheckpoint() {
                            discarded = true
                        }
                    },
                )
            val checkpoint = requireNotNull(host.prepareRestoreBoot(1000))
            assertEquals(listOf(0L), checkpoint.programScopes)
            assertEquals(ProgramRuntimeState.Idle, host.serverTick(1000))
            assertTrue(restored.advances.isEmpty())
            assertFalse(discarded)
            host.completeRestoration(1005)
            assertTrue(discarded)
            val resources =
                assertIs<ru.lazyhat.compukters.core.device.runtime.program.ProgramResourceSnapshot.Available>(host.resourceSnapshot())
            assertEquals(701L, resources.grantedGuestUnits)
            host.serverTick(1013)
            assertTrue(restored.responses.isEmpty())
            host.serverTick(1014)
            assertEquals(listOf(response(request.taskId, request.id, HostResponse.UnitSuccess)), restored.responses)
        }
    }

    @Test
    fun `failed consumption leaves restored execution parked and allows retry`() {
        val saved =
            ProgramHostCheckpoint(
                false,
                GrantedResourceBudgetSnapshot(0, 0, false),
                0,
                listOf(0),
                emptyList(),
                byteArrayOf(),
            ).encode()
        val restored = ScriptedSession(emptyList())
        var fail = true
        val host =
            ProgramRuntimeHost(
                object : ProgramVmSessionFactory {
                    override fun open(artifact: ByteArray): ProgramVmSession = error("cold boot must not run")

                    override fun restoreBoot() = ProgramVmRestoration(restored, saved)

                    override fun discardCheckpoint() {
                        if (fail) throw VmBridgeException("disk failure")
                    }
                },
            )
        host.prepareRestoreBoot(1000)
        assertFailsWith<VmBridgeException> { host.completeRestoration(1000) }
        assertEquals(ProgramRuntimeState.Idle, host.serverTick(1000))
        assertTrue(restored.advances.isEmpty())
        fail = false
        host.completeRestoration(1001)
        assertEquals(ProgramRuntimeState.Running, host.state)
    }

    @Test
    fun `repeated parked addon batch is charged once and yields without burning advance slots`() {
        val request = VmHostRequest(1, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)))
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        VmOutcome.HostRequestBatch(listOf(request)),
                        VmOutcome.HostRequestBatch(listOf(request)),
                        VmOutcome.WaitingForHostQuota,
                    ),
                retiredCounts = listOf(1L, 0L, 0L),
            )
        var dispatched = 0
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(maximumAdvancesPerTick = 4, hostRequestsPerTick = 2),
                addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA),
                addonRequestPort = {
                    dispatched++
                    true
                },
            )
        host.start(byteArrayOf(1))
        host.serverTick(10, retirementAllowance = 8)
        assertEquals(2, session.advances.size)
        assertEquals(1, dispatched)
        assertTrue(host.completeAddon(ProgramAddonCompletion(request.identity, HostResponse.IntSuccess(3))))
        host.serverTick(10, retirementAllowance = 7)
        assertEquals(1, session.advances.last().hostRequests)
        assertEquals(1, session.responses.size)
    }

    @Test
    fun `weighted command group waits intact for next tick credit and is dispatched once`() {
        val ordinary = VmHostRequest(1, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)))
        val group = commandGroup(2, 3)
        val session =
            ScriptedSession(
                listOf(
                    VmOutcome.HostRequestBatch(listOf(ordinary)),
                    VmOutcome.HostRequestBatch(listOf(group)),
                    VmOutcome.HostRequestBatch(listOf(group)),
                    VmOutcome.HostRequestBatch(listOf(group)),
                    VmOutcome.WaitingForHostQuota,
                ),
                defaultOutcome = VmOutcome.WaitingForHostQuota,
            )
        var tick = 10L
        val dispatched = ArrayList<Pair<Long, Long>>()
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(maximumAdvancesPerTick = 8, hostRequestsPerTick = 3),
                addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA, CommandBatchProgramHost.SCHEMA),
                addonRequestPort = {
                    dispatched += tick to it.identity.requestId
                    true
                },
            )
        host.start(byteArrayOf(1))
        host.serverTick(tick)
        assertEquals(listOf(10L to 1L), dispatched)
        tick = 11
        host.serverTick(tick)
        assertEquals(listOf(10L to 1L, 11L to 2L), dispatched)
        host.serverTick(tick)
        assertEquals(2, dispatched.size)
    }

    @Test
    fun `command group larger than an entire tick grant fails without submission`() {
        val group = commandGroup(1, 4)
        val session = ScriptedSession(listOf(VmOutcome.HostRequestBatch(listOf(group)), VmOutcome.WaitingForHostQuota))
        var submitted = false
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(hostRequestsPerTick = 3),
                addonCapabilitySchemas = listOf(CommandBatchProgramHost.SCHEMA),
                addonRequestPort = {
                    submitted = true
                    true
                },
            )
        host.start(byteArrayOf(1))
        host.serverTick(10)
        assertFalse(submitted)
        assertIs<HostResponse.Failure>(session.responses.single().second)
    }

    @Test
    fun `malformed command group consumes one credit and does not block a following request`() {
        val malformed = VmHostRequest(1, CommandBatchProgramHost.SCHEMA.identity, 0, listOf(VmValue.ByteArrayValue(byteArrayOf(2, 32))))
        val ordinary = VmHostRequest(2, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)))
        val session =
            ScriptedSession(
                listOf(VmOutcome.HostRequestBatch(listOf(malformed, ordinary)), VmOutcome.WaitingForHostQuota),
            )
        val submitted = mutableListOf<Long>()
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(hostRequestsPerTick = 2),
                addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA, CommandBatchProgramHost.SCHEMA),
                addonRequestPort = {
                    submitted += it.identity.requestId
                    true
                },
            )
        host.start(byteArrayOf(1))
        host.serverTick(10)
        assertEquals(listOf(1L, 2L), submitted)
    }

    private fun commandGroup(
        id: Long,
        count: Int,
    ): VmHostRequest {
        val bytes =
            ru.lazyhat.compukters.api.commands.CommandBatchCodec.encode(
                List(count) {
                    ru.lazyhat.compukters.api.commands.CommandBatchCodec
                        .Command("fixture.Binding.write", listOf(VmValue.I32(it)))
                },
            )
        return VmHostRequest(id, CommandBatchProgramHost.SCHEMA.identity, 0, listOf(VmValue.ByteArrayValue(bytes)))
    }

    @Test
    fun `same tick continuations share advance and host quotas`() {
        val request = VmHostRequest(1, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)))
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        VmOutcome.HostRequestBatch(listOf(request)),
                        VmOutcome.WaitingForHostQuota,
                        VmOutcome.WaitingForHostQuota,
                    ),
            )
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(maximumAdvancesPerTick = 2, hostRequestsPerTick = 1),
                addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA),
                addonRequestPort = { true },
            )
        host.start(byteArrayOf(1))
        host.serverTick(10)
        assertEquals(listOf(1, 1), session.advances.map { it.hostRequests })
        host.serverTick(10)
        assertEquals(2, session.advances.size)
        host.serverTick(11)
        assertEquals(3, session.advances.size)
        assertEquals(2, session.advances.last().hostRequests)
    }

    @Test
    fun `same tick host quota remains exhausted before advance quota`() {
        val request = VmHostRequest(1, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)))
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        VmOutcome.HostRequestBatch(listOf(request)),
                        VmOutcome.WaitingForHostQuota,
                        VmOutcome.WaitingForHostQuota,
                        VmOutcome.WaitingForHostQuota,
                    ),
            )
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(maximumAdvancesPerTick = 4, hostRequestsPerTick = 1),
                addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA),
                addonRequestPort = { true },
            )
        host.start(byteArrayOf(1))
        host.serverTick(10)
        assertTrue(host.completeAddon(ProgramAddonCompletion(request.identity, HostResponse.IntSuccess(3))))
        host.serverTick(10)
        assertEquals(listOf(1, 1, 0), session.advances.map { it.hostRequests })
        host.serverTick(11)
        assertEquals(1, session.advances.last().hostRequests)
    }

    @Test
    fun `expired host deadline skips guest execution without consuming the tick allowance`() {
        val session = ScriptedSession(outcomes = listOf(VmOutcome.SliceExhausted), retiredCounts = listOf(2L))
        val host = host(session, ProgramTickBudget(maximumAdvancesPerTick = 4))
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Running, host.serverTick(0, retirementAllowance = 3, deadlineNanos = 1))
        assertEquals(0L, host.retiredInstructionsLastTick)
        assertTrue(session.retirementLimits.isEmpty())
        assertEquals(ProgramRuntimeState.Running, host.serverTick(1, retirementAllowance = 2))
        assertEquals(2L, host.retiredInstructionsLastTick)
    }

    @Test
    fun `retirement allowance is shared across advances and resets on the next tick`() {
        val session =
            ScriptedSession(
                outcomes = listOf(VmOutcome.SliceExhausted, VmOutcome.SliceExhausted, VmOutcome.SliceExhausted),
                retiredCounts = listOf(2L, 1L, 0L),
            )
        val host = host(session, ProgramTickBudget(maximumAdvancesPerTick = 4))
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Running, host.serverTick(0, retirementAllowance = 3))
        assertEquals(3L, host.retiredInstructionsLastTick)
        assertEquals(listOf(3, 1), session.retirementLimits)

        assertEquals(ProgramRuntimeState.Running, host.serverTick(1, retirementAllowance = 0))
        assertEquals(0L, host.retiredInstructionsLastTick)
        assertEquals(listOf(3, 1, 0), session.retirementLimits)
    }

    @Test
    fun `addon requests suspend independently and reject completions after lifecycle reset`() {
        val first = VmHostRequest(11, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)), taskId = 2)
        val second = VmHostRequest(12, TEST_ADDON_CAPABILITY, 2, listOf(VmValue.I32(4)), taskId = 3)
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        VmOutcome.HostRequestBatch(listOf(first)),
                        VmOutcome.HostRequestBatch(listOf(first)),
                        VmOutcome.HostRequestBatch(listOf(second)),
                        VmOutcome.SliceExhausted,
                    ),
            )
        val submitted = mutableListOf<ProgramAddonRequest>()
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(maximumAdvancesPerTick = 4),
                addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA),
                addonRequestPort =
                    ProgramAddonRequestPort { request ->
                        submitted += request
                        true
                    },
            )
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(listOf(first.identity, second.identity), submitted.map(ProgramAddonRequest::identity))
        assertEquals(4, session.advances.size)
        assertEquals(emptyList(), session.responses)

        val fleet =
            java.lang.reflect.Proxy.newProxyInstance(
                ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetSessionOwner::class.java.classLoader,
                arrayOf(ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetSessionOwner::class.java),
            ) { _, _, _ -> error("fleet must not receive a session with outstanding world requests") }
                as ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetSessionOwner
        assertFailsWith<IllegalStateException> { host.transferToFleet(fleet, 1) }
        assertTrue(host.completeAddon(ProgramAddonCompletion(second.identity, HostResponse.FloatSuccess(2.5f))))
        assertEquals(listOf(response(3, 12, HostResponse.FloatSuccess(2.5f))), session.responses)
        host.shutdown()
        assertFalse(host.completeAddon(ProgramAddonCompletion(first.identity, HostResponse.IntSuccess(7))))
        assertEquals(1, session.responses.size)
    }

    @Test
    fun `nested program exit cancels only its own requests and keeps parent completion alive`() {
        val parent = VmHostRequest(11, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)), taskId = 2)
        val child = VmHostRequest(12, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(4)), taskId = 2)
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        VmOutcome.HostRequestBatch(listOf(parent)),
                        VmOutcome.ProcessEntered(1),
                        VmOutcome.HostRequestBatch(listOf(child.copy(scope = 1))),
                        VmOutcome.ProcessExited(1),
                        VmOutcome.SliceExhausted,
                    ),
            )
        val actions = mutableListOf<ProgramAddonAction>()
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(maximumAdvancesPerTick = 5),
                addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA),
                addonRequestPort =
                    ProgramAddonRequestPort {
                        actions += ProgramAddonAction.Request(it)
                        true
                    },
                addonLifecyclePort =
                    ProgramAddonLifecyclePort {
                        actions += it
                        true
                    },
            )
        host.start(byteArrayOf(1))
        host.serverTick()
        assertEquals(listOf(0L, 1L), actions.filterIsInstance<ProgramAddonAction.Request>().map { it.request.programId })
        assertIs<ProgramAddonAction.Request>(actions[0])
        assertEquals(ProgramAddonAction.Started(1), actions[1])
        assertIs<ProgramAddonAction.Request>(actions[2])
        assertEquals(ProgramAddonAction.Stopped(1), actions[3])
        assertFalse(host.completeAddon(ProgramAddonCompletion(child.identity, HostResponse.IntSuccess(1))))
        assertTrue(host.completeAddon(ProgramAddonCompletion(parent.identity, HostResponse.IntSuccess(2))))
        assertEquals(listOf(response(2, 11, HostResponse.IntSuccess(2))), session.responses)
        host.shutdown()
    }

    @Test
    fun `replacement cancels old requests and timers and checkpoints the surviving scopes`() {
        for (nested in listOf(false, true)) {
            val previous = if (nested) 1L else 0L
            val parent = VmHostRequest(11, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(3)), taskId = 2)
            val old = VmHostRequest(12, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(4)), taskId = 2)
            val replacement = VmHostRequest(13, TEST_ADDON_CAPABILITY, 1, listOf(VmValue.I32(5)), taskId = 2)
            val outcomes =
                buildList {
                    if (nested) {
                        add(VmOutcome.HostRequestBatch(listOf(parent)))
                        add(VmOutcome.ProcessEntered(previous))
                    }
                    add(VmOutcome.HostRequestBatch(listOf(old.copy(scope = previous), timer(51, 20).copy(scope = previous))))
                    add(VmOutcome.ProcessReplaced(previous, 2))
                    add(VmOutcome.HostRequestBatch(listOf(replacement.copy(scope = 2))))
                    add(VmOutcome.WaitingForTerminalEvent)
                }
            val session = ScriptedSession(outcomes)
            val actions = mutableListOf<ProgramAddonAction>()
            val host =
                ProgramRuntimeHost(
                    sessionFactory = ProgramVmSessionFactory { session },
                    tickBudget = ProgramTickBudget(maximumAdvancesPerTick = 10),
                    addonCapabilitySchemas = listOf(TEST_ADDON_SCHEMA),
                    addonRequestPort =
                        ProgramAddonRequestPort {
                            actions += ProgramAddonAction.Request(it)
                            true
                        },
                    addonLifecyclePort =
                        ProgramAddonLifecyclePort {
                            actions += it
                            true
                        },
                )
            host.start(byteArrayOf(1))
            assertEquals(ProgramRuntimeState.WaitingForInput, host.serverTick(10))
            assertFalse(host.completeAddon(ProgramAddonCompletion(old.identity, HostResponse.IntSuccess(1))))
            assertTrue(host.completeAddon(ProgramAddonCompletion(replacement.identity, HostResponse.IntSuccess(2))))
            if (nested) assertTrue(host.completeAddon(ProgramAddonCompletion(parent.identity, HostResponse.IntSuccess(3))))
            val stopped = actions.indexOf(ProgramAddonAction.Stopped(previous))
            assertTrue(stopped >= 0)
            assertEquals(ProgramAddonAction.Started(2), actions[stopped + 1])
            assertEquals(
                2L,
                actions
                    .filterIsInstance<ProgramAddonAction.Request>()
                    .last()
                    .request.programId,
            )
            assertTrue(host.hibernate(11, byteArrayOf()))
            val saved = ProgramHostCheckpoint.decode(requireNotNull(session.capturedCheckpoint))
            assertEquals(if (nested) listOf(0L, 2L) else listOf(2L), saved.programScopes)
            assertTrue(saved.timers.isEmpty())
        }
    }

    @Test
    fun `resource snapshots are pull based and include only budgets granted to native advances`() {
        val session =
            ScriptedSession(
                outcomes = listOf(VmOutcome.WaitingForTerminalEvent),
                resourceSnapshotResult = vmResourceSnapshot(),
            )
        val budget = ProgramTickBudget(8, 4, 2, 3)
        val host = host(session, budget)

        assertEquals(
            ProgramResourceSnapshot.Unavailable(ProgramRuntimeState.Idle, budget),
            host.resourceSnapshot(),
        )
        assertEquals(ProgramStartResult.Started, host.start(byteArrayOf(1)))
        assertEquals(0, session.resourceSnapshotCalls)
        assertEquals(
            ProgramRuntimeState.Running,
            assertIs<ProgramResourceSnapshot.Available>(host.resourceSnapshot()).state,
        )
        assertEquals(1, session.resourceSnapshotCalls)

        assertEquals(ProgramRuntimeState.WaitingForInput, host.serverTick())
        val snapshot = assertIs<ProgramResourceSnapshot.Available>(host.resourceSnapshot())
        assertEquals(ProgramRuntimeState.WaitingForInput, snapshot.state)
        assertEquals(budget, snapshot.configuredBudget)
        assertEquals(8, snapshot.grantedGuestUnits)
        assertEquals(4, snapshot.grantedMaintenanceUnits)
        assertEquals(11, snapshot.fixedGuestUnits)
        assertEquals(23, snapshot.executedInstructions)
        assertEquals(100, snapshot.heapCapacityBytes)
        assertEquals(40, snapshot.heapUsedBytes)
        assertEquals(8, snapshot.taskCapacity)
        assertEquals(3, snapshot.liveTasks)
        assertEquals(1, snapshot.runnableTasks)
        assertEquals(2, snapshot.suspendedTasks)
        assertEquals(4, snapshot.completedTasks)
        assertEquals(80, snapshot.filesystemLogicalBytes)
        assertEquals(100, snapshot.filesystemLogicalCapacityBytes)

        host.shutdown()
        assertEquals(
            ProgramResourceSnapshot.Unavailable(ProgramRuntimeState.Idle, budget),
            host.resourceSnapshot(),
        )
        assertEquals(2, session.resourceSnapshotCalls)
    }

    @Test
    fun `granted resource budget diagnostics saturate without overflowing`() {
        val budgets = GrantedResourceBudgets(Long.MAX_VALUE - 1, Long.MAX_VALUE - 2)

        budgets.grant(2, 2)
        budgets.grant(1, 1)

        assertEquals(
            GrantedResourceBudgetSnapshot(Long.MAX_VALUE, Long.MAX_VALUE, true),
            budgets.snapshot(),
        )
    }

    @Test
    fun `resource snapshot bridge failure terminates the active session without a partial value`() {
        val session = ScriptedSession(resourceSnapshotError = VmBridgeException("snapshot failed"))
        val host = host(session)
        host.start(byteArrayOf(1))

        assertFailsWith<VmBridgeException> { host.resourceSnapshot() }

        assertEquals(ProgramRuntimeState.Failed(ProgramFailure.Bridge("snapshot failed")), host.state)
        assertEquals(1, session.closeCalls)
    }

    @Test
    fun `deferred redstone commit suspends advancement until the matching host completion`() {
        val request = redstoneSide(1, 2, 7)
        val candidate = RedstoneWire.replaceOutput(0, 2, 7)
        val session = ScriptedSession(outcomes = listOf(VmOutcome.HostRequestBatch(listOf(request)), VmOutcome.Halted(null)))
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                redstoneHostPort = RedstoneHostPort { RedstoneCommitResult.Deferred },
            )
        host.start(byteArrayOf(1))
        session.confirmedOutputs.clear()

        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(emptyList(), session.responses)
        assertEquals(1, session.advances.size)
        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(1, session.advances.size)
        assertFalse(host.completeRedstoneOutput(candidate + 1, RedstoneCommitResult.Committed))

        assertTrue(host.completeRedstoneOutput(candidate, RedstoneCommitResult.Committed))
        assertEquals(listOf(candidate), session.confirmedOutputs)
        assertEquals(listOf(response(1, 1, HostResponse.UnitSuccess)), session.responses)
        assertEquals(ProgramRuntimeState.Halted(null), host.serverTick())
    }

    @Test
    fun `deferred sound batch suspends advancement and resumes each task with its admission`() {
        val requests = listOf(sound(1, 12, 100, 2), sound(2, 24, 50, 3))
        val session = ScriptedSession(outcomes = listOf(VmOutcome.HostRequestBatch(requests), VmOutcome.Halted(null)))
        var emitted: List<SoundRequest>? = null
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                soundHostPort =
                    SoundHostPort { sounds ->
                        emitted = sounds
                        SoundCommitResult.Deferred
                    },
            )
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(listOf(SoundRequest(12, 100), SoundRequest(24, 50)), emitted)
        assertEquals(emptyList(), session.responses)
        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(1, session.advances.size)

        assertTrue(host.completeSound(SoundCommitResult.Completed(listOf(true, false))))
        assertEquals(
            listOf(
                response(2, 1, HostResponse.BoolSuccess(true)),
                response(3, 2, HostResponse.BoolSuccess(false)),
            ),
            session.responses,
        )
        assertEquals(ProgramRuntimeState.Halted(null), host.serverTick())
    }

    @Test
    fun `timer requests resume on deterministic server tick boundaries`() {
        val requests = listOf(timer(1, 3, 2), timer(2, 0, 3))
        val session = ScriptedSession(outcomes = listOf(VmOutcome.HostRequestBatch(requests)), defaultOutcome = VmOutcome.SliceExhausted)
        val host = ProgramRuntimeHost(sessionFactory = ProgramVmSessionFactory { session })
        host.start(byteArrayOf(1))

        host.serverTick(10)
        assertEquals(emptyList(), session.responses)
        host.serverTick(11)
        assertEquals(listOf(response(3, 2, HostResponse.UnitSuccess)), session.responses)
        host.serverTick(12)
        assertEquals(1, session.responses.size)
        host.serverTick(13)
        assertEquals(
            listOf(
                response(3, 2, HostResponse.UnitSuccess),
                response(2, 1, HostResponse.UnitSuccess),
            ),
            session.responses,
        )
    }

    @Test
    fun `terminal waiter does not prevent another task timer from waking`() {
        val request = timer(1, 3, 2)
        val session =
            ScriptedSession(
                outcomes = listOf(VmOutcome.HostRequestBatch(listOf(request))),
                defaultOutcome = VmOutcome.WaitingForTerminalEvent,
            )
        val host = ProgramRuntimeHost(sessionFactory = ProgramVmSessionFactory { session })
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Running, host.serverTick(10))
        assertEquals(ProgramRuntimeState.Running, host.serverTick(12))
        assertEquals(emptyList(), session.responses)
        assertEquals(ProgramRuntimeState.WaitingForInput, host.serverTick(13))
        assertEquals(listOf(response(2, 1, HostResponse.UnitSuccess)), session.responses)
        val advances = session.advances.size
        host.serverTick(14)
        assertEquals(advances, session.advances.size)
    }

    @Test
    fun `invalid timer request fails without being retained`() {
        val request = timer(1, -1)
        val session =
            ScriptedSession(
                outcomes = listOf(VmOutcome.HostRequestBatch(listOf(request))),
                defaultOutcome = VmOutcome.SliceExhausted,
            )
        val host = ProgramRuntimeHost(sessionFactory = ProgramVmSessionFactory { session })
        host.start(byteArrayOf(1))

        host.serverTick(20)

        assertEquals(
            listOf(response(1, 1, HostResponse.Failure(HostFailureKind.OTHER, "Invalid timer sleep request"))),
            session.responses,
        )
    }

    @Test
    fun `root completion discards pending timer requests`() {
        val request = timer(1, 3)
        val session = ScriptedSession(outcomes = listOf(VmOutcome.HostRequestBatch(listOf(request)), VmOutcome.Halted(null)))
        val host = ProgramRuntimeHost(sessionFactory = ProgramVmSessionFactory { session })
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Halted(null), host.serverTick(10))
        assertEquals(ProgramRuntimeState.Halted(null), host.serverTick(13))
        assertEquals(emptyList(), session.responses)
    }

    @Test
    fun `sound completion rejects a mismatched admission count without resuming the VM`() {
        val session = ScriptedSession(outcomes = listOf(VmOutcome.HostRequestBatch(listOf(sound(1, 12, 100)))))
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                soundHostPort = SoundHostPort { SoundCommitResult.Deferred },
            )
        host.start(byteArrayOf(1))
        host.serverTick()

        assertTrue(host.completeSound(SoundCommitResult.Completed(emptyList())))
        assertEquals(ProgramRuntimeState.Failed(ProgramFailure.Bridge("sound completion size mismatch")), host.state)
        assertEquals(emptyList(), session.responses)
        assertEquals(1, session.closeCalls)
    }

    @Test
    fun `redstone batch commits once confirms before every success and stops this tick`() {
        val events = mutableListOf<String>()
        val requests =
            listOf(
                redstoneSide(1, 2, 7),
                redstoneAll(2, RedstoneWire.REGISTER_MASK),
                redstoneSide(3, 4, 0),
            )
        val candidate = RedstoneWire.replaceOutput(RedstoneWire.REGISTER_MASK, 4, 0)
        val session =
            ScriptedSession(
                outcomes = listOf(VmOutcome.HostRequestBatch(requests), VmOutcome.Halted(null)),
                lifecycleEvents = events,
            )
        val committed = mutableListOf<Int>()
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(8, 4, 2),
                redstoneHostPort =
                    RedstoneHostPort { packed ->
                        events += "port:$packed"
                        committed += packed
                        RedstoneCommitResult.Committed
                    },
            )
        host.start(byteArrayOf(1))
        events.clear()

        assertEquals(ProgramRuntimeState.Running, host.serverTick())

        assertEquals(listOf(candidate), committed)
        assertEquals(1, session.advances.size)
        assertEquals(
            listOf("port:$candidate", "confirm:$candidate", "resume:1", "resume:2", "resume:3"),
            events,
        )
        assertEquals(requests.map { response(it.taskId, it.id, HostResponse.UnitSuccess) }, session.responses)
    }

    @Test
    fun `redstone port failure fails every request while a no-op skips the physical port`() {
        val failure = RedstoneCommitResult.Failed(HostFailureKind.INPUT_OUTPUT, "Redstone output failed")
        val failedSession = ScriptedSession(outcomes = listOf(VmOutcome.HostRequestBatch(listOf(redstoneSide(1, 0, 4)))))
        val failedHost =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { failedSession },
                redstoneHostPort = RedstoneHostPort { failure },
            )
        failedHost.start(byteArrayOf(1))
        failedSession.confirmedOutputs.clear()

        failedHost.serverTick()

        assertEquals(emptyList(), failedSession.confirmedOutputs)
        assertEquals(
            listOf(response(1, 1, HostResponse.Failure(HostFailureKind.INPUT_OUTPUT, "Redstone output failed"))),
            failedSession.responses,
        )

        var commits = 0
        val noOpSession = ScriptedSession(outcomes = listOf(VmOutcome.HostRequestBatch(listOf(redstoneAll(2, 7)))))
        val noOpHost =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { noOpSession },
                initialRedstoneOutput = 7,
                redstoneHostPort =
                    RedstoneHostPort {
                        commits++
                        RedstoneCommitResult.Committed
                    },
            )
        noOpHost.start(byteArrayOf(1))
        noOpSession.confirmedOutputs.clear()

        noOpHost.serverTick()

        assertEquals(0, commits)
        assertEquals(emptyList(), noOpSession.confirmedOutputs)
        assertEquals(listOf(response(1, 2, HostResponse.UnitSuccess)), noOpSession.responses)
    }

    @Test
    fun `replacement seeds confirmed output and the latest complete input snapshot`() {
        val first = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val second = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val sessions = ArrayDeque(listOf(first, second))
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { sessions.removeFirst() },
                initialRedstoneOutput = 17,
            )
        host.start(byteArrayOf(1))
        val packet = RedstoneWire.packInput(1 shl 2, intArrayOf(1, 2, 3, 4, 5, 6))
        assertTrue(host.submitRedstoneInput(packet))

        host.start(byteArrayOf(2))

        assertEquals(listOf(17), second.confirmedOutputs)
        assertEquals(listOf(RedstoneWire.withAllInputSidesChanged(packet)), second.redstoneInputs)
        assertEquals(0, second.advances.size)
    }

    @Test
    fun `lifecycle transitions never synthesize a redstone reset`() {
        val first = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val second = ScriptedSession(outcomes = listOf(VmOutcome.Faulted(VmFault.CORRUPT_LIFECYCLE)))
        val sessions = ArrayDeque(listOf(first, second))
        val commits = mutableListOf<Int>()
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { sessions.removeFirst() },
                initialRedstoneOutput = 23,
                redstoneHostPort =
                    RedstoneHostPort {
                        commits += it
                        RedstoneCommitResult.Committed
                    },
            )

        host.start(byteArrayOf(1))
        host.shutdown()
        host.start(byteArrayOf(2))
        host.serverTick()
        host.close()

        assertEquals(emptyList(), commits)
    }

    @Test
    fun `deployment facade delegates to the active VM session without exposing its handle`() {
        val candidate = fakeDeploymentCandidate()
        val session =
            ScriptedSession(
                defaultOutcome = VmOutcome.SliceExhausted,
                deploymentCandidate = candidate,
                executableRevision =
                    ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
                        .Present(4),
                deployedRevision =
                    ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
                        .Present(5),
            )
        val host = host(session)
        host.start(byteArrayOf(1))
        val artifact = byteArrayOf(7, 8, 9)

        assertSame(candidate, host.verifyForDeploy(artifact))
        artifact[0] = 0
        assertEquals(listOf<Byte>(7, 8, 9), session.verifiedArtifacts.single())
        assertEquals(
            ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
                .Present(4),
            host.executableRevision("/home/demo"),
        )
        assertEquals(
            ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
                .Present(5),
            host.deploy(
                "/home/demo",
                ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
                    .Present(4),
                candidate,
            ),
        )
        val line = "/home/demo".toCharArray()
        assertTrue(host.submitCanonicalLine(line))
        line[0] = 'X'

        assertEquals(listOf("/home/demo"), session.revisionPaths)
        assertEquals(listOf("/home/demo"), session.deploymentPaths)
        assertEquals(listOf("/home/demo"), session.canonicalLines)
    }

    @Test
    fun `deployment facade is unavailable before boot and after shutdown`() {
        val host = host(ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted))

        assertNull(host.verifyForDeploy(byteArrayOf(1)))
        assertNull(host.executableRevision("/home/demo"))
        assertFalse(host.submitCanonicalLine("/home/demo".toCharArray()))

        host.start(byteArrayOf(1))
        host.shutdown()
        assertNull(host.verifyForDeploy(byteArrayOf(1)))
    }

    @Test
    fun `terminate wakes compilation wait cancels compiler and releases child scope`() {
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        VmOutcome.ProcessEntered(1),
                        compilationRequest(7),
                        VmOutcome.ProcessExited(1),
                        VmOutcome.WaitingForTerminalEvent,
                    ),
            )
        val compiler = FakeComputerCompiler()
        val actions = mutableListOf<ProgramAddonAction>()
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(guestBudgetPerAdvance = 8, maintenanceBudgetPerAdvance = 4, maximumAdvancesPerTick = 4),
                computerId = ComputerId.fromLongs(10, 20),
                compilerRouter = CompilerCompletionRouter(compiler, maximumCompletionsPerDrain = 2),
                addonLifecyclePort =
                    ProgramAddonLifecyclePort {
                        actions += it
                        true
                    },
            )
        host.start(byteArrayOf(1))
        assertEquals(ProgramRuntimeState.WaitingForCompiler, host.serverTick())
        assertTrue(host.sendTerminalKey(TerminalKey.C, TerminalKeyAction.PRESS, setOf(TerminalModifier.CONTROL)))
        assertEquals(listOf(compiler.submissions.single().address), compiler.cancellations)
        assertEquals(ProgramRuntimeState.WaitingForInput, host.serverTick())
        assertTrue(ProgramAddonAction.Stopped(1) in actions)
        assertTrue(session.compilationArtifacts.isEmpty())
        host.close()
    }

    @Test
    fun `compilation waits without advancing and applies completion on a tick before resuming`() {
        val sourceBytes = "fun main() {}".encodeToByteArray()
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        VmOutcome.CompilationRequested(
                            VmCompilationRequest(7, listOf(VmCompilationSource("/home/main.kt", sourceBytes))),
                        ),
                    ),
                defaultOutcome = VmOutcome.SliceExhausted,
            )
        val compiler = FakeComputerCompiler()
        val router = CompilerCompletionRouter(compiler, maximumCompletionsPerDrain = 2)
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { session },
                tickBudget = ProgramTickBudget(8, 4, 1),
                computerId = ComputerId.fromLongs(10, 20),
                compilerRouter = router,
            )
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.WaitingForCompiler, host.serverTick())
        assertEquals(1, session.advances.size)
        assertEquals(1, compiler.submissions.size)
        assertEquals(
            sourceBytes.toList(),
            compiler.submissions
                .single()
                .sources
                .single()
                .utf8Bytes()
                .toList(),
        )
        assertTrue(host.sendTerminalText("queued while compiling"))
        assertEquals(listOf("queued while compiling"), session.terminalTexts)

        assertEquals(ProgramRuntimeState.WaitingForCompiler, host.serverTick())
        assertEquals(1, session.advances.size)
        val address = compiler.submissions.single().address
        compiler.completions +=
            ComputerCompilerCompletion(
                address,
                ComputerCompilationOutcome.Success(byteArrayOf(4, 5)),
            )

        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(listOf(address.token to byteArrayOf(4, 5).toList()), session.compilationArtifacts)
        assertEquals(1, session.advances.size)

        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(2, session.advances.size)
    }

    @Test
    fun `a compiler wait does not stop another computer from advancing`() {
        val compiler = FakeComputerCompiler()
        val router = CompilerCompletionRouter(compiler)
        val waitingSession =
            ScriptedSession(
                outcomes = listOf(compilationRequest(token = 1)),
                defaultOutcome = VmOutcome.SliceExhausted,
            )
        val runningSession = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val waitingHost = compilerHost(waitingSession, router, computer = 1)
        val runningHost = compilerHost(runningSession, router, computer = 2)
        waitingHost.start(byteArrayOf(1))
        runningHost.start(byteArrayOf(2))

        assertEquals(ProgramRuntimeState.WaitingForCompiler, waitingHost.serverTick())
        assertEquals(ProgramRuntimeState.Running, runningHost.serverTick())
        assertEquals(1, waitingSession.advances.size)
        assertEquals(1, runningSession.advances.size)
        assertEquals(ProgramRuntimeState.WaitingForCompiler, waitingHost.serverTick())
        assertEquals(ProgramRuntimeState.Running, runningHost.serverTick())
        assertEquals(1, waitingSession.advances.size)
        assertEquals(2, runningSession.advances.size)
    }

    @Test
    fun `replacement cancels the old epoch before close and a repeated token gets a new address`() {
        val events = mutableListOf<String>()
        val compiler = FakeComputerCompiler(events)
        val router = CompilerCompletionRouter(compiler)
        val first = ScriptedSession(outcomes = listOf(compilationRequest(token = 5)), closeEvent = { events += "close" })
        val second = ScriptedSession(outcomes = listOf(compilationRequest(token = 5)))
        val sessions = ArrayDeque(listOf(first, second))
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { sessions.removeFirst() },
                tickBudget = ProgramTickBudget(8, 4, 1),
                computerId = ComputerId.fromLongs(0, 11),
                compilerRouter = router,
            )
        host.start(byteArrayOf(1))
        host.serverTick()
        val oldAddress = compiler.submissions.single().address

        host.start(byteArrayOf(2))
        host.serverTick()
        val newAddress = compiler.submissions.last().address

        assertEquals(listOf("cancel", "close"), events)
        assertEquals(oldAddress.computerId, newAddress.computerId)
        assertEquals(oldAddress.token, newAddress.token)
        assertTrue(newAddress.vmEpoch > oldAddress.vmEpoch)
    }

    @Test
    fun `compilation completion bridge failure closes the VM as a typed bridge failure`() {
        val compiler = FakeComputerCompiler()
        val router = CompilerCompletionRouter(compiler)
        val session =
            ScriptedSession(
                outcomes = listOf(compilationRequest(token = 3)),
                completionError = VmBridgeException("completion bridge failed"),
            )
        val host = compilerHost(session, router, computer = 1)
        host.start(byteArrayOf(1))
        host.serverTick()
        val address = compiler.submissions.single().address
        compiler.completions +=
            ComputerCompilerCompletion(address, ComputerCompilationOutcome.Success(byteArrayOf(1)))

        assertEquals(
            ProgramRuntimeState.Failed(ProgramFailure.Bridge("completion bridge failed")),
            host.serverTick(),
        )
        assertEquals(1, session.closeCalls)
    }

    @Test
    fun `boot opens a ROM session without artifact bytes`() {
        val session = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        var bootCalls = 0
        val host =
            ProgramRuntimeHost(
                sessionFactory =
                    object : ProgramVmSessionFactory {
                        override fun open(artifact: ByteArray): ProgramVmSession = error("artifact launch is not expected")

                        override fun boot(): ProgramVmSession {
                            bootCalls++
                            return session
                        }
                    },
            )

        assertEquals(ProgramStartResult.Started, host.startBoot())
        assertEquals(1, bootCalls)
        assertEquals(ProgramRuntimeState.Running, host.state)
    }

    @Test
    fun `execution limits must be positive`() {
        assertFailsWith<IllegalArgumentException> {
            ProgramTickBudget(
                guestBudgetPerAdvance = 0,
                maintenanceBudgetPerAdvance = 1,
                maximumAdvancesPerTick = 1,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ProgramTickBudget(
                guestBudgetPerAdvance = 1,
                maintenanceBudgetPerAdvance = 0,
                maximumAdvancesPerTick = 1,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ProgramTickBudget(
                guestBudgetPerAdvance = 1,
                maintenanceBudgetPerAdvance = 1,
                maximumAdvancesPerTick = 0,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            ProgramTickBudget(hostRequestsPerTick = 0)
        }
    }

    @Test
    fun `defaults expose a bounded idle runtime model`() {
        assertEquals(4_096, ProgramTickBudget().guestBudgetPerAdvance)
        assertEquals(256, ProgramTickBudget().maintenanceBudgetPerAdvance)
        assertEquals(32, ProgramTickBudget().maximumAdvancesPerTick)
        assertEquals(16, ProgramTickBudget().hostRequestsPerTick)
        assertEquals(ProgramRuntimeState.Idle, ProgramRuntimeState.Idle)
    }

    @Test
    fun `valid artifact starts one session in running state`() {
        val session = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val host = host(session)

        assertEquals(ProgramRuntimeState.Idle, host.state)
        assertEquals(ProgramStartResult.Started, host.start(byteArrayOf(1, 2, 3)))
        assertEquals(ProgramRuntimeState.Running, host.state)
    }

    @Test
    fun `tick never advances more than configured maximum`() {
        val session = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val host = host(session, ProgramTickBudget(7, 3, 4))
        assertEquals(ProgramStartResult.Started, host.start(byteArrayOf(1)))

        assertEquals(ProgramRuntimeState.Running, host.serverTick())

        assertEquals(
            listOf(
                AdvanceBudget(7, 3, 16),
                AdvanceBudget(7, 3, 16),
                AdvanceBudget(7, 3, 16),
                AdvanceBudget(7, 3, 16),
            ),
            session.advances,
        )
    }

    @Test
    fun `tick shares host credits and stops only when vm cannot progress`() {
        val addon = CapabilityIdentity("addon", "device", 1, 0)

        fun batch(
            first: Long,
            count: Int,
        ): VmOutcome.HostRequestBatch =
            VmOutcome.HostRequestBatch(
                List(count) { offset ->
                    VmHostRequest(
                        id = first + offset,
                        capability = addon,
                        operation = 0,
                        arguments = emptyList(),
                        taskId = if (offset % 2 == 0) 1 else 2,
                    )
                },
            )
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        batch(1, 10),
                        batch(11, 6),
                        VmOutcome.SliceExhausted,
                        VmOutcome.WaitingForHostQuota,
                    ),
            )
        val host = host(session, ProgramTickBudget(8, 4, 4, hostRequestsPerTick = 16))
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(
            listOf(
                AdvanceBudget(8, 4, 16),
                AdvanceBudget(8, 4, 6),
                AdvanceBudget(8, 4, 0),
                AdvanceBudget(8, 4, 0),
            ),
            session.advances,
        )
    }

    @Test
    fun `host credits refill after quota wait on the next tick`() {
        val session =
            ScriptedSession(
                outcomes = listOf(VmOutcome.WaitingForHostQuota, VmOutcome.Halted(null)),
            )
        val host = host(session, ProgramTickBudget(8, 4, 1, hostRequestsPerTick = 16))
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(ProgramRuntimeState.Halted(null), host.serverTick())
        assertEquals(
            listOf(AdvanceBudget(8, 4, 16), AdvanceBudget(8, 4, 16)),
            session.advances,
        )
    }

    @Test
    fun `Rust terminal is committed once per active tick and remains available after halt`() {
        val terminal = terminalState(revision = 7)
        val session =
            ScriptedSession(
                outcomes = listOf(VmOutcome.WaitingForTerminalEvent, VmOutcome.Halted(VmValue.I32(0))),
                terminalState = terminal,
                terminalUpdate = TerminalUpdate.Unchanged(7),
            )
        val host = host(session, ProgramTickBudget(8, 4, 1))
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.WaitingForInput, host.serverTick())
        assertEquals(1, session.terminalCommits)
        assertEquals(terminal, host.terminalFullState())
        assertEquals(TerminalUpdate.Unchanged(7), host.terminalChangesSince(7))
        host.sendTerminalKey(TerminalKey.ENTER, TerminalKeyAction.PRESS, setOf(TerminalModifier.SHIFT))
        host.sendTerminalText("λ😀")
        assertEquals(ProgramRuntimeState.Halted(VmValue.I32(0)), host.serverTick())
        assertEquals(2, session.terminalCommits)
        assertEquals(0, session.closeCalls)
        assertEquals(terminal, host.terminalFullState())
        host.shutdown()
        assertEquals(1, session.closeCalls)
    }

    @Test
    fun `canonical line wakes a runtime waiting for input`() {
        val session =
            ScriptedSession(
                outcomes = listOf(VmOutcome.WaitingForTerminalEvent, VmOutcome.Halted(VmValue.I32(0))),
            )
        val host = host(session, ProgramTickBudget(8, 4, 1))
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.WaitingForInput, host.serverTick())
        assertTrue(host.submitCanonicalLine("/home/demo".toCharArray()))
        assertEquals(ProgramRuntimeState.Halted(VmValue.I32(0)), host.serverTick())
        assertEquals(listOf("/home/demo"), session.canonicalLines)
    }

    @Test
    fun `typed creation failures never publish running`() {
        val cases =
            listOf(
                VmVerificationException() to ProgramFailure.Verification,
                VmAdmissionException(7) to ProgramFailure.Admission(7),
                VmStartException(8) to ProgramFailure.Start(8),
                VmBridgeException("bridge down") to ProgramFailure.Bridge("bridge down"),
            )

        cases.forEach { (error, expected) ->
            val host =
                ProgramRuntimeHost(
                    sessionFactory = ProgramVmSessionFactory { throw error },
                )

            assertEquals(ProgramStartResult.Rejected(expected), host.start(byteArrayOf(1)))
            assertEquals(ProgramRuntimeState.Failed(expected), host.state)
        }
    }

    @Test
    fun `typed boot failure is a bounded start rejection`() {
        val host =
            ProgramRuntimeHost(
                sessionFactory =
                    object : ProgramVmSessionFactory {
                        override fun open(artifact: ByteArray): ProgramVmSession = error("artifact launch is not expected")

                        override fun boot(): ProgramVmSession = throw VmBootException(9)
                    },
            )

        assertEquals(ProgramStartResult.Rejected(ProgramFailure.Start(9)), host.startBoot())
        assertEquals(ProgramRuntimeState.Failed(ProgramFailure.Start(9)), host.state)
    }

    @Test
    fun `starting a replacement closes the previous session exactly once`() {
        val first = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val second = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val sessions = ArrayDeque(listOf(first, second))
        val host = ProgramRuntimeHost(sessionFactory = ProgramVmSessionFactory { sessions.removeFirst() })

        assertEquals(ProgramStartResult.Started, host.start(byteArrayOf(1)))
        assertEquals(ProgramStartResult.Started, host.start(byteArrayOf(2)))

        assertEquals(1, first.closeCalls)
        assertEquals(0, second.closeCalls)
        assertEquals(ProgramRuntimeState.Running, host.state)
    }

    @Test
    fun `active session publishes its current filesystem generation`() {
        val session = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted, filesystemGeneration = 7)
        val host = host(session)

        host.start(byteArrayOf(1))
        assertEquals(7, host.filesystemGeneration())
        host.shutdown()
        assertNull(host.filesystemGeneration())
    }

    @Test
    fun `halt retains its session while VM failures release theirs`() {
        val cases =
            listOf(
                Triple(VmOutcome.Halted(VmValue.I32(42)), ProgramRuntimeState.Halted(VmValue.I32(42)), 0),
                Triple(
                    VmOutcome.UncaughtException("Uncaught exception: CustomFailure"),
                    ProgramRuntimeState.Failed(ProgramFailure.UncaughtException("Uncaught exception: CustomFailure")),
                    1,
                ),
                Triple(
                    VmOutcome.AllocationExhausted(true, "at allocate (src/Other.kt:2:5)"),
                    ProgramRuntimeState.Failed(ProgramFailure.Allocation(true, "at allocate (src/Other.kt:2:5)")),
                    1,
                ),
                Triple(
                    VmOutcome.Crashed(GuestTrap.DIVISION_BY_ZERO, "at divide (src/Other.kt:3:9)"),
                    ProgramRuntimeState.Failed(ProgramFailure.Trap(GuestTrap.DIVISION_BY_ZERO, "at divide (src/Other.kt:3:9)")),
                    1,
                ),
                Triple(
                    VmOutcome.Faulted(VmFault.CORRUPT_LIFECYCLE, "Detected while executing:\nat main (src/main.kt:1:1)"),
                    ProgramRuntimeState.Failed(
                        ProgramFailure.Fault(VmFault.CORRUPT_LIFECYCLE, "Detected while executing:\nat main (src/main.kt:1:1)"),
                    ),
                    1,
                ),
                Triple(
                    VmOutcome.AllocationExhausted(true),
                    ProgramRuntimeState.Failed(ProgramFailure.Allocation(collectionAttempted = true)),
                    1,
                ),
                Triple(
                    VmOutcome.QuotaExhausted(QuotaKind.HOST_REQUESTS, 10, 11),
                    ProgramRuntimeState.Failed(ProgramFailure.Quota(QuotaKind.HOST_REQUESTS, 10, 11)),
                    1,
                ),
                Triple(
                    VmOutcome.Crashed(GuestTrap.DIVISION_BY_ZERO),
                    ProgramRuntimeState.Failed(ProgramFailure.Trap(GuestTrap.DIVISION_BY_ZERO)),
                    1,
                ),
                Triple(
                    VmOutcome.Faulted(VmFault.CORRUPT_LIFECYCLE),
                    ProgramRuntimeState.Failed(ProgramFailure.Fault(VmFault.CORRUPT_LIFECYCLE)),
                    1,
                ),
                Triple(
                    VmOutcome.HostFailed(HostFailureKind.INPUT_OUTPUT, "Addon request failed"),
                    ProgramRuntimeState.Failed(ProgramFailure.Host(HostFailureKind.INPUT_OUTPUT, "Addon request failed")),
                    1,
                ),
            )

        cases.forEach { (outcome, expected, closeCalls) ->
            val session = ScriptedSession(outcomes = listOf(outcome))
            val host = host(session)
            host.start(byteArrayOf(1))

            assertEquals(expected, host.serverTick())
            assertEquals(expected, host.serverTick())
            assertEquals(closeCalls, session.closeCalls)
            assertEquals(1, session.advances.size)
        }
    }

    @Test
    fun `shutdown is reusable while close is permanent and both are idempotent`() {
        val first = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val second = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val sessions = ArrayDeque(listOf(first, second))
        val host = ProgramRuntimeHost(sessionFactory = ProgramVmSessionFactory { sessions.removeFirst() })
        host.start(byteArrayOf(1))

        host.shutdown()
        host.shutdown()
        assertEquals(ProgramRuntimeState.Idle, host.state)
        assertEquals(1, first.closeCalls)
        assertEquals(ProgramStartResult.Started, host.start(byteArrayOf(2)))

        host.close()
        host.close()
        assertEquals(ProgramRuntimeState.Closed, host.state)
        assertEquals(1, second.closeCalls)
        assertEquals(ProgramStartResult.Closed, host.start(byteArrayOf(3)))
        assertEquals(ProgramRuntimeState.Closed, host.serverTick())
    }

    @Test
    fun `addon host requests remain host owned and receive stable unavailable failures`() {
        val unknown = CapabilityIdentity("addon", "terminal", 1, 0)
        val requests =
            VmOutcome.HostRequestBatch(
                listOf(
                    VmHostRequest(1, unknown, 0, listOf(VmValue.StringValue("x")), taskId = 2),
                    VmHostRequest(2, unknown, 0, listOf(VmValue.StringValue("y")), taskId = 3),
                ),
            )
        val session = ScriptedSession(outcomes = listOf(requests), defaultOutcome = VmOutcome.SliceExhausted)
        val host = host(session, ProgramTickBudget(8, 4, 1))
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.Running, host.serverTick())
        assertEquals(
            listOf(
                response(2, 1, HostResponse.Failure(HostFailureKind.UNAVAILABLE, "Host capability is unavailable")),
                response(3, 2, HostResponse.Failure(HostFailureKind.UNAVAILABLE, "Host capability is unavailable")),
            ),
            session.responses,
        )
    }

    @Test
    fun `raw terminal wait wakes after accepted input and executes only on the next tick`() {
        val session =
            ScriptedSession(
                outcomes =
                    listOf(
                        VmOutcome.WaitingForTerminalEvent,
                        VmOutcome.Halted(VmValue.StringValue("done")),
                    ),
            )
        val host = host(session)
        host.start(byteArrayOf(1))

        assertEquals(ProgramRuntimeState.WaitingForInput, host.serverTick())
        assertEquals(1, session.advances.size)
        assertEquals(1, session.terminalCommits)
        assertTrue(host.sendTerminalText("λ😀"))
        assertEquals(listOf("λ😀"), session.terminalTexts)
        assertEquals(ProgramRuntimeState.Running, host.state)
        assertEquals(1, session.advances.size)
        assertEquals(1, session.terminalCommits)

        assertEquals(ProgramRuntimeState.Halted(VmValue.StringValue("done")), host.serverTick())
        assertEquals(2, session.terminalCommits)
    }

    @Test
    fun `replacement and shutdown close the previous retained terminal`() {
        val first =
            ScriptedSession(
                outcomes = listOf(VmOutcome.WaitingForTerminalEvent),
            )
        val second = ScriptedSession(defaultOutcome = VmOutcome.SliceExhausted)
        val sessions = ArrayDeque(listOf(first, second))
        val host =
            ProgramRuntimeHost(
                sessionFactory = ProgramVmSessionFactory { sessions.removeFirst() },
                tickBudget = ProgramTickBudget(8, 4, 2),
            )
        host.start(byteArrayOf(1))
        assertEquals(ProgramRuntimeState.WaitingForInput, host.serverTick())

        host.start(byteArrayOf(2))

        assertEquals(1, first.closeCalls)
        host.shutdown()
        assertEquals(ProgramRuntimeState.Idle, host.state)
        assertEquals(1, second.closeCalls)
    }

    private fun host(
        session: ScriptedSession,
        budget: ProgramTickBudget = ProgramTickBudget(),
    ): ProgramRuntimeHost =
        ProgramRuntimeHost(
            tickBudget = budget,
            sessionFactory = ProgramVmSessionFactory { session },
        )

    private fun compilerHost(
        session: ScriptedSession,
        router: CompilerCompletionRouter,
        computer: Long,
    ): ProgramRuntimeHost =
        ProgramRuntimeHost(
            sessionFactory = ProgramVmSessionFactory { session },
            tickBudget = ProgramTickBudget(8, 4, 1),
            computerId = ComputerId.fromLongs(0, computer),
            compilerRouter = router,
        )

    private class ScriptedSession(
        outcomes: List<VmOutcome> = emptyList(),
        retiredCounts: List<Long> = emptyList(),
        private val defaultOutcome: VmOutcome? = null,
        private val resumeError: VmBridgeException? = null,
        val terminalState: TerminalState = terminalState(0),
        val terminalUpdate: TerminalUpdate = TerminalUpdate.Unchanged(0),
        private val filesystemGeneration: Long = 0,
        private val deploymentCandidate: ProgramDeploymentCandidate = fakeDeploymentCandidate(),
        private val executableRevision: ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision =
            ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision.Absent,
        private val deployedRevision: ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision =
            ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
                .Present(1),
        private val completionError: VmBridgeException? = null,
        private val closeEvent: (() -> Unit)? = null,
        private val lifecycleEvents: MutableList<String>? = null,
        private val resourceSnapshotResult: VmResourceSnapshot = vmResourceSnapshot(),
        private val resourceSnapshotError: VmBridgeException? = null,
    ) : ProgramVmSession {
        private val outcomes = ArrayDeque(outcomes)
        private val retiredCounts = ArrayDeque(retiredCounts)
        val advances = mutableListOf<AdvanceBudget>()
        val retirementLimits = mutableListOf<Int>()
        val responses = mutableListOf<Pair<VmHostRequestIdentity, HostResponse>>()
        var closeCalls = 0
        var checkpointError: VmBridgeException? = null
        var capturedCheckpoint: ByteArray? = null

        override fun checkpoint(hostState: ByteArray) {
            checkpointError?.let { throw it }
            check(closeCalls == 0)
            capturedCheckpoint = hostState.copyOf()
        }

        var terminalCommits = 0
        val terminalKeys = mutableListOf<Triple<TerminalKey, TerminalKeyAction, Set<TerminalModifier>>>()
        val terminalTexts = mutableListOf<String>()
        val compilationArtifacts = mutableListOf<Pair<Long, List<Byte>>>()
        val compilationFailures = mutableListOf<Pair<Long, String>>()
        val verifiedArtifacts = mutableListOf<List<Byte>>()
        val revisionPaths = mutableListOf<String>()
        val deploymentPaths = mutableListOf<String>()
        val canonicalLines = mutableListOf<String>()
        val redstoneInputs = mutableListOf<Int>()
        val confirmedOutputs = mutableListOf<Int>()
        var resourceSnapshotCalls = 0

        override fun advance(
            guestBudget: Int,
            maintenanceBudget: Int,
            hostRequestBudget: Int,
        ): VmOutcome {
            advances += AdvanceBudget(guestBudget, maintenanceBudget, hostRequestBudget)
            return outcomes.removeFirstOrNull() ?: requireNotNull(defaultOutcome) { "no scripted outcome" }
        }

        override fun advanceWithRetirementLimit(
            guestBudget: Int,
            maintenanceBudget: Int,
            hostRequestBudget: Int,
            retirementLimit: Int,
        ): VmAdvanceResult {
            retirementLimits += retirementLimit
            val outcome = advance(guestBudget, maintenanceBudget, hostRequestBudget)
            return VmAdvanceResult(outcome, retiredCounts.removeFirst())
        }

        override fun resume(
            identity: VmHostRequestIdentity,
            response: HostResponse,
        ) {
            resumeError?.let { throw it }
            lifecycleEvents?.add("resume:${identity.requestId}")
            responses += identity to response
        }

        override fun submitRedstoneInput(packet: Int) {
            redstoneInputs += packet
            lifecycleEvents?.add("input:$packet")
        }

        override fun confirmRedstoneOutput(packed: Int) {
            confirmedOutputs += packed
            lifecycleEvents?.add("confirm:$packed")
        }

        override fun completeCompilationArtifact(
            token: Long,
            artifact: ByteArray,
        ) {
            completionError?.let { throw it }
            compilationArtifacts += token to artifact.toList()
        }

        override fun completeCompilationFailure(
            token: Long,
            diagnostics: String,
        ) {
            completionError?.let { throw it }
            compilationFailures += token to diagnostics
        }

        override fun close() {
            closeEvent?.invoke()
            closeCalls++
        }

        override fun commitTerminal() {
            terminalCommits++
        }

        override fun terminalFullState(): TerminalState = terminalState

        override fun terminalChangesSince(revision: Long): TerminalUpdate = terminalUpdate

        override fun sendTerminalKey(
            key: TerminalKey,
            action: TerminalKeyAction,
            modifiers: Set<TerminalModifier>,
        ) {
            terminalKeys += Triple(key, action, modifiers)
        }

        override fun sendTerminalText(value: String) {
            terminalTexts += value
        }

        override fun filesystemGeneration(): Long = filesystemGeneration

        override fun resourceSnapshot(): VmResourceSnapshot {
            resourceSnapshotCalls++
            resourceSnapshotError?.let { throw it }
            return resourceSnapshotResult
        }

        override fun fileStat(path: VmVirtualPath): VmFileStat = error("unexpected fileStat($path)")

        override fun fileList(
            path: VmVirtualPath,
            startAfter: String?,
            maximumEntries: Int,
        ): VmDirectoryListing = error("unexpected fileList($path, $startAfter, $maximumEntries)")

        override fun fileRead(
            path: VmVirtualPath,
            offset: Long,
            maximumBytes: Int,
            expectedGeneration: Long,
        ): VmFileChunk = error("unexpected fileRead($path, $offset, $maximumBytes, $expectedGeneration)")

        override fun verifyForDeploy(artifact: ByteArray): ProgramDeploymentCandidate {
            verifiedArtifacts += artifact.toList()
            return deploymentCandidate
        }

        override fun executableRevision(path: String): ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision {
            revisionPaths += path
            return executableRevision
        }

        override fun deploy(
            path: String,
            expected: ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision,
            candidate: ProgramDeploymentCandidate,
        ): ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision {
            deploymentPaths += path
            assertEquals(deploymentCandidate, candidate)
            return deployedRevision
        }

        override fun submitCanonicalLine(line: CharArray) {
            canonicalLines += line.concatToString()
        }
    }

    private class FakeComputerCompiler(
        private val events: MutableList<String>? = null,
    ) : ComputerCompiler {
        val submissions = mutableListOf<ComputerCompilationRequest>()
        val cancellations = mutableListOf<ComputerCompilationAddress>()
        val completions = ArrayDeque<ComputerCompilerCompletion>()

        override fun submit(request: ComputerCompilationRequest): CompilerSubmissionResult {
            submissions += request
            return CompilerSubmissionResult.ACCEPTED
        }

        override fun drain(maximum: Int): List<ComputerCompilerCompletion> =
            List(minOf(maximum, completions.size)) { completions.removeFirst() }

        override fun cancel(address: ComputerCompilationAddress): Boolean {
            events?.add("cancel")
            cancellations += address
            return true
        }
    }

    private fun response(
        taskId: Int,
        requestId: Long,
        response: HostResponse,
    ): Pair<VmHostRequestIdentity, HostResponse> = VmHostRequestIdentity(taskId, requestId) to response

    private data class AdvanceBudget(
        val guest: Int,
        val maintenance: Int,
        val hostRequests: Int,
    )

    private companion object {
        val TEST_ADDON_CAPABILITY = CapabilityIdentity("fixture", "device", 1, 0)
        val TEST_ADDON_SCHEMA =
            HostCapabilitySchema(
                TEST_ADDON_CAPABILITY,
                listOf(
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.F32, asynchronous = true),
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.I32, asynchronous = true),
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.I32, asynchronous = true),
                ),
            )
        val REDSTONE = CapabilityIdentity("compukter", "redstone", 1, 0)
        val SOUND = CapabilityIdentity("compukter", "sound", 1, 0)
        val TIMER = CapabilityIdentity("compukter", "timer", 1, 0)

        fun redstoneSide(
            id: Long,
            side: Int,
            output: Int,
        ): VmHostRequest = VmHostRequest(id, REDSTONE, 6, listOf(VmValue.I32(side), VmValue.I32(output)))

        fun redstoneAll(
            id: Long,
            packed: Int,
        ): VmHostRequest = VmHostRequest(id, REDSTONE, 7, listOf(VmValue.I32(packed)))

        fun sound(
            id: Long,
            note: Int,
            volume: Int,
            taskId: Int = 1,
        ): VmHostRequest = VmHostRequest(id, SOUND, 0, listOf(VmValue.I32(note), VmValue.I32(volume)), taskId)

        fun timer(
            id: Long,
            ticks: Int,
            taskId: Int = 1,
        ): VmHostRequest = VmHostRequest(id, TIMER, 0, listOf(VmValue.I32(ticks)), taskId)

        fun fakeDeploymentCandidate(): ProgramDeploymentCandidate =
            object : ProgramDeploymentCandidate {
                override fun close() = Unit
            }

        fun compilationRequest(token: Long): VmOutcome.CompilationRequested =
            VmOutcome.CompilationRequested(
                VmCompilationRequest(token, listOf(VmCompilationSource("/home/main.kt", byteArrayOf(1)))),
            )

        fun terminalState(revision: Long): TerminalState =
            TerminalState(
                revision = revision,
                width = 51,
                height = 19,
                cells = List(51 * 19) { TerminalCell(' '.code, 15, 0) },
                cursor = TerminalPosition(0, 0),
                cursorVisible = true,
            )

        fun vmResourceSnapshot(): VmResourceSnapshot =
            VmResourceSnapshot(
                fixedGuestUnits = 11,
                dynamicGuestUnits = 12,
                maintenanceUnits = 13,
                enteredBlocks = 17,
                executedInstructions = 23,
                heapCapacityBytes = 100,
                heapUsedBytes = 40,
                liveObjects = 5,
                mutableExecutionResidentBytes = 30,
                filesystemLogicalBytes = 80,
                filesystemLogicalCapacityBytes = 100,
                filesystemNodes = 6,
                filesystemNodeCapacity = 10,
                countersSaturated = false,
                taskCapacity = 8,
                liveTasks = 3,
                runnableTasks = 1,
                suspendedTasks = 2,
                completedTasks = 4,
            )
    }
}
