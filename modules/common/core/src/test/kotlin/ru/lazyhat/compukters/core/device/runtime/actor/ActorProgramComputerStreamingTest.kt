/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.core.device.runtime.actor

import ru.lazyhat.compukters.api.addon.ProgramAddonAction
import ru.lazyhat.compukters.api.addon.ProgramAddonCompletion
import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.device.computer.ActorProgramComputer
import ru.lazyhat.compukters.core.device.runtime.program.ProgramRuntimeState
import ru.lazyhat.compukters.core.device.runtime.program.ProgramWorldRequest
import ru.lazyhat.compukters.core.device.runtime.program.RedstoneCommitResult
import ru.lazyhat.compukters.core.device.runtime.program.SoundCommitResult
import ru.lazyhat.compukters.core.device.runtime.program.SoundRequest
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import ru.lazyhat.compukters.lang.runtime.vm.CapabilityIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActorProgramComputerStreamingTest {
    @Test
    fun `physical redstone confirms immediately and releases ordered replies only on a later tick`() {
        val service = Service()
        val carrier = computer(service, TestAddon())
        carrier.turnOn().join()
        carrier.serverTick(1)
        val observer = checkNotNull(service.completion)
        val identities = (1L..2L).map { VmHostRequestIdentity(1, it) }
        observer.worldRequest(ProgramWorldRequest.Redstone(identities, 0, 17))
        observer.deliver(reply(), null)
        carrier.serverTick(1)
        assertEquals(listOf<ProgramRuntimeHostCompletion>(ProgramRuntimeHostCompletion.ConfirmRedstoneOutput(17)), service.hostCompletions)
        carrier.serverTick(2)
        assertEquals(identities, service.acceptedReplies)
        // The owner can deliver more results before the next block tick.
        service.currentFrameTick = 3
        val next = VmHostRequestIdentity(1, 3)
        observer.worldRequest(ProgramWorldRequest.Redstone(listOf(next), 0, 0))
        carrier.serverTick(3)
        assertEquals(identities, service.acceptedReplies)
        carrier.serverTick(4)
        assertEquals(identities + next, service.acceptedReplies)
        val unchanged = VmHostRequestIdentity(1, 4)
        observer.worldRequest(ProgramWorldRequest.Redstone(listOf(unchanged), 0, 0, changed = false))
        assertEquals(identities + next + unchanged, service.acceptedReplies)
        carrier.closeAsync().join()
    }

    @Test
    fun `power control waits for physical output confirmation admission without another Guest turn`() {
        for (reboot in listOf(false, true)) {
            val service = Service(1)
            val carrier = computer(service, TestAddon())
            carrier.turnOn().join()
            carrier.serverTick(1)
            val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
            observer.worldRequest(ProgramWorldRequest.Redstone(listOf(VmHostRequestIdentity(1, 1)), 0, 17))
            observer.deliver(reply().copy(state = ProgramRuntimeState.Halted(null)), null)
            val power = if (reboot) carrier.reboot() else carrier.shutdown()
            assertFalse(power.isDone)
            assertTrue(service.hostCompletions.isEmpty())
            service.queued = 0
            carrier.serverTick(2)
            assertTrue(power.isDone)
            assertEquals(
                listOf<ProgramRuntimeHostCompletion>(ProgramRuntimeHostCompletion.ConfirmRedstoneOutput(17)),
                service.hostCompletions,
            )
            assertEquals(1, service.acceptedTurns)
            carrier.closeAsync().join()
        }
    }

    @Test
    fun `physical output confirmation survives stopped scopes and terminal state before hibernation`() {
        val service = Service(1)
        var captured: ProgramActorHibernation? = null
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(1, 2), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint) { request ->
                captured = request
                ProgramActorCloseReservation { CompletableFuture.completedFuture(7) }
            }
        val carrier = ActorProgramComputer(service, lease, { RedstoneCommitResult.Committed })
        carrier.turnOn().join()
        carrier.serverTick(1) // Keep the one-entry native queue occupied by its initial grant.
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        observer.worldRequest(ProgramWorldRequest.Redstone(listOf(VmHostRequestIdentity(1, 1)), 7, 17))
        observer.addonAction(ProgramAddonAction.Stopped(7))
        observer.deliver(reply().copy(state = ProgramRuntimeState.Halted(null)), null)
        assertNull(carrier.tryHibernateAsync(1))
        assertNull(captured)
        service.queued = 0
        assertEquals(7L, checkNotNull(carrier.tryHibernateAsync(1)).join())
        assertEquals(listOf<ProgramRuntimeHostCompletion>(ProgramRuntimeHostCompletion.ConfirmRedstoneOutput(17)), service.hostCompletions)
        assertEquals(1, service.acceptedTurns)
        assertTrue(checkNotNull(captured).effects.isEmpty())
    }

    @Test
    fun `streamed world actions execute once and their ordered completions drain through one slot`() {
        val service = Service(1)
        val writes = mutableListOf<Int>()
        var sounds = 0
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(1, 2), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint, CompletableFuture.completedFuture(7L), {}, { CompletableFuture.completedFuture(true) })
        val carrier =
            ActorProgramComputer(
                service,
                lease,
                { packed ->
                    writes += packed
                    RedstoneCommitResult.Committed
                },
                { requests ->
                    sounds++
                    SoundCommitResult.Completed(requests.map { it.note == 12 })
                },
            )
        carrier.turnOn().join()
        carrier.serverTick(1)
        service.queued = 0
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        val identities = (1L..4L).map { VmHostRequestIdentity(1, it) }
        assertEquals(17, observer.worldRequest(ProgramWorldRequest.Redstone(identities.take(2), 0, 17))?.confirmedRedstoneOutput)
        observer.worldRequest(ProgramWorldRequest.Sound(identities.drop(2), 0, listOf(SoundRequest(12, 100), SoundRequest(24, 50))))
        observer.deliver(reply().copy(state = ProgramRuntimeState.WaitingForInput), null)
        for (tick in 2L..8L) {
            service.queued = 0
            carrier.serverTick(tick)
        }
        assertEquals(listOf(17), writes)
        assertEquals(1, sounds)
        assertEquals(ProgramRuntimeHostCompletion.ConfirmRedstoneOutput(17), service.hostCompletions.first())
        val replies = service.hostCompletions.filterIsInstance<ProgramRuntimeHostCompletion.Reply>()
        assertEquals(identities, replies.map { it.identity })
        assertEquals(
            listOf(
                HostResponse.UnitSuccess,
                HostResponse.UnitSuccess,
                HostResponse.BoolSuccess(true),
                HostResponse.BoolSuccess(false),
            ),
            replies.map {
                it.response
            },
        )
        assertEquals(1, service.acceptedTurns)
        carrier.closeAsync().join()
    }

    @Test
    fun `world queue rejects overflow before mutation and a reentrant close fences completions`() {
        val service = Service(1)
        var writes = 0
        lateinit var carrier: ActorProgramComputer
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(1, 2), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint, CompletableFuture.completedFuture(7L), {}, { CompletableFuture.completedFuture(true) })
        carrier =
            ActorProgramComputer(service, lease, {
                writes++
                carrier.closeAsync()
                RedstoneCommitResult.Committed
            })
        carrier.turnOn().join()
        carrier.serverTick(1)
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        assertFailsWith<IllegalStateException> {
            observer.worldRequest(ProgramWorldRequest.Redstone((1L..513L).map { VmHostRequestIdentity(1, it) }, 0, 17))
        }
        assertEquals(0, writes)
        assertNull(observer.worldRequest(ProgramWorldRequest.Redstone(listOf(VmHostRequestIdentity(1, 1)), 0, 17)))
        observer.deliver(reply(), null)
        assertEquals(1, writes)
        assertTrue(service.hostCompletions.isEmpty())
        assertEquals(ProgramRuntimeState.Closed, carrier.state)
    }

    @Test
    fun `world port failure returns failures without confirming output or repeating a sound`() {
        val service = Service(8)
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(1, 2), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint, CompletableFuture.completedFuture(7L), {}, { CompletableFuture.completedFuture(true) })
        val carrier =
            ActorProgramComputer(service, lease, {
                throw IllegalStateException("world unavailable")
            }, { throw IllegalStateException("world unavailable") })
        carrier.turnOn().join()
        carrier.serverTick(1)
        service.queued = 0
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        assertNull(observer.worldRequest(ProgramWorldRequest.Redstone(listOf(VmHostRequestIdentity(1, 1)), 0, 17))?.confirmedRedstoneOutput)
        observer.worldRequest(ProgramWorldRequest.Sound(listOf(VmHostRequestIdentity(1, 2)), 0, listOf(SoundRequest(12, 100))))
        observer.deliver(reply(), null)
        assertEquals(2, service.hostCompletions.size)
        service.hostCompletions.forEach { assertIs<HostResponse.Failure>(assertIs<ProgramRuntimeHostCompletion.Reply>(it).response) }
        carrier.closeAsync().join()
    }

    @Test
    fun `hibernation retries remaining reply prefix without executing Guest`() {
        val service = Service(1)
        var captured: ProgramActorHibernation? = null
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(1, 2), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint) { request ->
                captured = request
                ProgramActorCloseReservation { CompletableFuture.completedFuture(7) }
            }
        val carrier =
            ActorProgramComputer(
                service,
                lease,
                { RedstoneCommitResult.Committed },
                addon =
                    object : TestAddon() {
                        override fun dispatch(request: ProgramAddonRequest) = ProgramAddonDispatch.Completed(HostResponse.UnitSuccess)
                    },
            )
        carrier.turnOn().join()
        carrier.serverTick(1)
        service.queued = 0
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        observer.addonAction(request(1))
        observer.addonAction(request(2))
        observer.deliver(reply().copy(state = ProgramRuntimeState.WaitingForInput), null)
        assertNull(carrier.tryHibernateAsync(1))
        assertEquals(ProgramRuntimeState.WaitingForInput, carrier.state)
        assertNull(captured)
        service.queued = 0
        assertEquals(7L, checkNotNull(carrier.tryHibernateAsync(1)).join())
        assertTrue(checkNotNull(captured).effects.isEmpty())
        assertEquals(listOf(VmHostRequestIdentity(1, 1), VmHostRequestIdentity(1, 2)), service.acceptedReplies)
        assertEquals(1, service.acceptedTurns)
    }

    @Test
    fun `bounded reply prefixes resume a waiting carrier after grant refusal`() {
        for (capacity in listOf(1, 2)) {
            val service = Service(capacity)
            val carrier =
                computer(
                    service,
                    object : TestAddon() {
                        override fun dispatch(request: ProgramAddonRequest) = ProgramAddonDispatch.Completed(HostResponse.UnitSuccess)
                    },
                )
            carrier.turnOn().join()
            carrier.serverTick(1)
            service.queued = 0 // Native worker consumed the initial grant.
            val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
            observer.addonAction(request(1))
            observer.addonAction(request(2))
            observer.deliver(reply().copy(state = ProgramRuntimeState.WaitingForInput), null)
            assertEquals(capacity, service.acceptedReplies.size)
            assertEquals(1, service.acceptedTurns)
            for (tick in 2L..4L) {
                service.queued = 0 // Worker consumes the accepted prefix between ticks.
                carrier.serverTick(tick)
            }
            assertEquals(listOf(VmHostRequestIdentity(1, 1), VmHostRequestIdentity(1, 2)), service.acceptedReplies)
            assertEquals(1, service.acceptedTurns)
            carrier.closeAsync().join()
        }
    }

    @Test
    fun `refused hibernation retains carrier state addon resources and acknowledged replies`() {
        val service = Service()
        var addonClosed = 0
        val addon =
            object : TestAddon() {
                override fun dispatch(request: ProgramAddonRequest) = ProgramAddonDispatch.Completed(HostResponse.UnitSuccess)

                override fun close() {
                    addonClosed++
                }
            }
        var busy = true
        var accepted: ProgramActorHibernation? = null
        var commits = 0
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(0, 1), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint) { request ->
                if (busy) throw ProgramActorCloseDeferredException()
                accepted = request
                ProgramActorCloseReservation {
                    commits++
                    CompletableFuture.completedFuture(7)
                }
            }
        val carrier = ActorProgramComputer(service, lease, { RedstoneCommitResult.Committed }, addon = addon)
        carrier.turnOn().join()
        carrier.serverTick(4)
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        observer.addonAction(request(1))
        assertNull(carrier.tryHibernateAsync(4))
        val refused = carrier.hibernateAsync(4)
        assertTrue(refused.isCompletedExceptionally)
        assertEquals(ProgramRuntimeState.Running, carrier.state)
        assertEquals(0, addonClosed)
        assertEquals(0, commits)
        busy = false
        assertEquals(7L, carrier.hibernateAsync(4).join())
        assertTrue(checkNotNull(accepted).effects.isEmpty())
        assertEquals(listOf(VmHostRequestIdentity(1, 1)), service.acceptedReplies)
        observer.deliver(reply(), null)
        assertEquals(1, service.acceptedTurns)
        assertEquals(ProgramRuntimeState.Closed, carrier.state)
        assertEquals(1, addonClosed)
        assertEquals(1, commits)
    }

    @Test
    fun `accepted close failing immediately is a terminal barrier rather than deferred admission`() {
        val service = Service()
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(0, 1), 1)
        var commits = 0
        val lease =
            ProgramRuntimeActorLease(endpoint) {
                ProgramActorCloseReservation {
                    commits++
                    CompletableFuture.failedFuture(ProgramActorCloseDeferredException())
                }
            }
        val carrier = ActorProgramComputer(service, lease, { RedstoneCommitResult.Committed })
        carrier.turnOn().join()
        val accepted = checkNotNull(carrier.tryHibernateAsync(4))
        assertTrue(accepted.isCompletedExceptionally)
        assertEquals(ProgramRuntimeState.Closed, carrier.state)
        assertTrue(checkNotNull(carrier.tryHibernateAsync(5)).isCompletedExceptionally)
        assertEquals(1, commits)
    }

    @Test
    fun `carrier fences callbacks before backend commits reentrant close`() {
        val service = Service()
        lateinit var carrier: ActorProgramComputer
        var commits = 0
        var addonClosed = 0
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(0, 1), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint) {
                ProgramActorCloseReservation {
                    commits++
                    val nested = carrier.closeAsync()
                    assertFalse(nested.isDone)
                    checkNotNull(service.completion).deliver(reply(), IllegalStateException("turn canceled"))
                    CompletableFuture.completedFuture(8)
                }
            }
        carrier =
            ActorProgramComputer(
                service,
                lease,
                { RedstoneCommitResult.Committed },
                addon =
                    object : TestAddon() {
                        override fun close() {
                            addonClosed++
                            error("cleanup failed")
                        }
                    },
            )
        carrier.turnOn().join()
        carrier.serverTick(4)
        assertEquals(8L, carrier.closeAsync().join())
        assertEquals(ProgramRuntimeState.Closed, carrier.state)
        assertEquals(1, commits)
        assertEquals(1, addonClosed)
    }

    @Test
    fun `streamed result is sent immediately without another frame and is not repeated by observations`() {
        val service = Service()
        var dispatched = 0
        val addon =
            object : TestAddon() {
                override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch {
                    dispatched++
                    return ProgramAddonDispatch.Completed(HostResponse.UnitSuccess)
                }
            }
        val carrier = computer(service, addon)
        carrier.turnOn().join()
        carrier.serverTick(4)
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        observer.addonAction(request(1))
        assertEquals(1, dispatched)
        assertEquals(listOf(VmHostRequestIdentity(1, 1)), service.acceptedReplies)
        observer.deliver(reply(), null)
        assertEquals(listOf(VmHostRequestIdentity(1, 1)), service.acceptedReplies)
        checkNotNull(service.completion).deliver(reply(), null)
        assertEquals(1, service.acceptedTurns)
        carrier.closeAsync().join()
    }

    @Test
    fun `reentrant addon close fences later streamed actions`() {
        val service = Service()
        lateinit var carrier: ActorProgramComputer
        var dispatched = 0
        val addon =
            object : TestAddon() {
                override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch {
                    dispatched++
                    carrier.closeAsync()
                    return ProgramAddonDispatch.Completed(HostResponse.UnitSuccess)
                }
            }
        carrier = computer(service, addon)
        carrier.turnOn().join()
        carrier.serverTick(4)
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        observer.addonAction(request(1))
        observer.addonAction(request(2))
        observer.deliver(reply(), null)
        assertEquals(1, dispatched)
        assertTrue(service.acceptedReplies.isEmpty())
        assertEquals(ProgramRuntimeState.Closed, carrier.state)
    }

    @Test
    fun `streamed child exit preserves replies already admitted before cancellation`() {
        val service = Service()
        val lifecycle = mutableListOf<Long>()
        val addon =
            object : TestAddon() {
                override fun dispatch(request: ProgramAddonRequest) = ProgramAddonDispatch.Completed(HostResponse.UnitSuccess)

                override fun programStarted(programId: Long) {
                    lifecycle += programId
                }

                override fun programStopped(programId: Long) {
                    lifecycle += -programId
                }
            }
        val carrier = computer(service, addon)
        carrier.turnOn().join()
        carrier.serverTick(4)
        val observer = assertIs<ProgramRuntimeActorObserver>(service.completion)
        observer.addonAction(request(1))
        observer.addonAction(ProgramAddonAction.Started(1))
        observer.addonAction(request(2, 1))
        observer.addonAction(ProgramAddonAction.Stopped(1))
        observer.deliver(reply(), null)
        assertEquals(listOf(1L, -1L), lifecycle)
        assertEquals(listOf(VmHostRequestIdentity(1, 1), VmHostRequestIdentity(1, 2)), service.acceptedReplies)
        carrier.closeAsync().join()
    }

    @Test
    fun `state observer closing the carrier fences final world effects`() {
        val service = Service()
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(830, 1), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint, CompletableFuture.completedFuture(7L), {}, { CompletableFuture.completedFuture(true) })
        var closeOnRunning = false
        var writes = 0
        lateinit var carrier: ActorProgramComputer
        carrier =
            ActorProgramComputer(
                service,
                lease,
                {
                    writes++
                    RedstoneCommitResult.Committed
                },
                stateSink = { if (closeOnRunning && it == ProgramRuntimeState.Running) carrier.closeAsync() },
            )
        carrier.turnOn().join()
        carrier.serverTick(0)
        checkNotNull(service.completion).deliver(reply().copy(state = ProgramRuntimeState.WaitingForInput), null)
        closeOnRunning = true
        carrier.serverTick(1, 1)
        val observer = checkNotNull(service.completion)
        observer.deliver(reply(), null)
        observer.worldRequest(ProgramWorldRequest.Redstone(listOf(VmHostRequestIdentity(1, 1)), 0, 7))
        assertEquals(ProgramRuntimeState.Closed, carrier.state)
        assertEquals(0, writes)
    }

    @Test
    fun `native quota wait receives the next frame while input idle stays asleep`() {
        val service = Service()
        val carrier = computer(service, object : TestAddon() {})
        carrier.turnOn().join()
        carrier.serverTick(1)
        val observer = checkNotNull(service.completion)
        observer.updated(ProgramRuntimeActorObservation(1, 10, ProgramRuntimeState.WaitingForInput, null, needsFrame = true))
        carrier.serverTick(2)
        assertEquals(2, service.acceptedTurns, "native quota exhaustion must receive fresh credit")
        observer.updated(ProgramRuntimeActorObservation(2, 4, ProgramRuntimeState.WaitingForInput, null, needsFrame = false))
        carrier.serverTick(3)
        assertEquals(2, service.acceptedTurns, "input idle must wait for an actual event")
        carrier.closeAsync().join()
    }

    private fun ProgramRuntimeActorObserver.deliver(
        reply: ProgramRuntimeActorReply,
        failure: Throwable?,
    ) {
        if (failure !=
            null
        ) {
            failed(failure)
        } else {
            updated(
                ProgramRuntimeActorObservation(
                    1,
                    reply.retiredInstructions,
                    reply.state,
                    reply.fileSystemGeneration,
                    needsFrame = false,
                ),
            )
        }
    }

    private fun computer(
        service: Service,
        addon: ProgramAddonHost,
    ): ActorProgramComputer {
        val endpoint = VmActorEndpoint(ComputerId.fromLongs(1, 2), 1)
        val lease =
            ProgramRuntimeActorLease(endpoint, CompletableFuture.completedFuture(7L), {}, { CompletableFuture.completedFuture(true) })
        return ActorProgramComputer(service, lease, { RedstoneCommitResult.Committed }, addon = addon)
    }

    private fun request(
        id: Long,
        programId: Long = 0,
    ) = ProgramAddonAction.Request(
        ProgramAddonRequest(VmHostRequestIdentity(1, id), CapabilityIdentity("test", "device", 1, 0), 0, emptyList(), programId),
    )

    private fun reply() = ProgramRuntimeActorReply(ProgramRuntimeRequestId(1), ProgramRuntimeState.Running, ProgramRuntimeActorValue.None)

    private open class TestAddon : ProgramAddonHost {
        override val capabilitySchemas: List<HostCapabilitySchema> = emptyList()

        override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch = error("unexpected dispatch")

        override fun reset() = Unit
    }

    private class Service(
        private val replyCapacity: Int = Int.MAX_VALUE,
    ) : ActorRuntimeService {
        override var currentFrameTick = -1L
        var queued = 0
        var acceptedTurns = 0
        val acceptedReplies = mutableListOf<VmHostRequestIdentity>()
        val hostCompletions = mutableListOf<ProgramRuntimeHostCompletion>()

        override fun submitHostCompletions(
            endpoint: VmActorEndpoint,
            completions: List<ProgramRuntimeHostCompletion>,
        ): Int? {
            val capacity = replyCapacity
            val accepted = minOf(completions.size, capacity - queued)
            acceptedReplies += completions.take(accepted).filterIsInstance<ProgramRuntimeHostCompletion.Reply>().map { it.identity }
            hostCompletions += completions.take(accepted)
            queued += accepted
            return accepted
        }

        override val redstoneInputCapacity = 1
        var completion: ProgramRuntimeActorObserver? = null

        override fun request(
            endpoint: VmActorEndpoint,
            command: (ProgramRuntimeRequestId) -> ProgramRuntimeActorCommand,
        ): CompletableFuture<ProgramRuntimeActorReply> {
            val id = ProgramRuntimeRequestId(1)
            command(id)
            return CompletableFuture.completedFuture(
                ProgramRuntimeActorReply(id, ProgramRuntimeState.Running, ProgramRuntimeActorValue.None),
            )
        }

        override fun submitFrame(
            endpoint: VmActorEndpoint,
            worldTick: Long,
            effects: List<ProgramRuntimeActorEffect>,
            observer: ProgramRuntimeActorObserver,
        ): VmActorSubmission {
            if (queued >= replyCapacity) return VmActorSubmission.MAILBOX_FULL
            queued++
            acceptedTurns++
            this.completion = observer
            return VmActorSubmission.ACCEPTED
        }

        override fun recordHostContinuationDelay(delayTicks: Long) = Unit

        override fun recordCoalescedRedstoneInput() = Unit
    }
}
