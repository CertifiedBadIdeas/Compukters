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
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import ru.lazyhat.compukters.lang.runtime.fs.VmSystemImage
import ru.lazyhat.compukters.lang.runtime.fs.WorldFileSystemStore
import ru.lazyhat.compukters.lang.runtime.vm.FleetDetachedState
import ru.lazyhat.compukters.lang.runtime.vm.FleetEvent
import ru.lazyhat.compukters.lang.runtime.vm.FleetSessionOwner
import ru.lazyhat.compukters.lang.runtime.vm.FleetTimer
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
import ru.lazyhat.compukters.lang.runtime.vm.RedstoneWire
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalModifier
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import ru.lazyhat.compukters.lang.runtime.vm.TerminalUpdate
import ru.lazyhat.compukters.lang.runtime.vm.VmAdmissionException
import ru.lazyhat.compukters.lang.runtime.vm.VmBootException
import ru.lazyhat.compukters.lang.runtime.vm.VmBridgeException
import ru.lazyhat.compukters.lang.runtime.vm.VmCheckpointException
import ru.lazyhat.compukters.lang.runtime.vm.VmCheckpointFailure
import ru.lazyhat.compukters.lang.runtime.vm.VmCompilationRequest
import ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
import ru.lazyhat.compukters.lang.runtime.vm.VmGuestRam
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequest
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmOutcome
import ru.lazyhat.compukters.lang.runtime.vm.VmResourceSnapshot
import ru.lazyhat.compukters.lang.runtime.vm.VmStartException
import ru.lazyhat.compukters.lang.runtime.vm.VmStoreBusyException
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import ru.lazyhat.compukters.lang.runtime.vm.VmVerificationException

class ProgramRuntimeHost internal constructor(
    private val sessionFactory: ProgramVmSessionFactory,
    private val tickBudget: ProgramTickBudget = ProgramTickBudget(),
    private val computerId: ComputerId = ComputerId.fromLongs(0, 1),
    private val compilerRouter: CompilerCompletionRouter? = null,
    private val redstoneHostPort: RedstoneHostPort = UNAVAILABLE_REDSTONE_PORT,
    private val soundHostPort: SoundHostPort = UNAVAILABLE_SOUND_PORT,
    addonCapabilitySchemas: List<HostCapabilitySchema> = emptyList(),
    private val addonRequestPort: ProgramAddonRequestPort = UNAVAILABLE_ADDON_PORT,
    initialRedstoneOutput: Int = 0,
    private val addonLifecyclePort: ProgramAddonLifecyclePort = ProgramAddonLifecyclePort { true },
) : AutoCloseable {
    constructor(
        tickBudget: ProgramTickBudget = ProgramTickBudget(),
        ram: VmGuestRam = VmGuestRam.DEFAULT,
    ) : this(NativeProgramVmSessionFactory(ram = ram), tickBudget)

    constructor(
        store: WorldFileSystemStore,
        computerId: ComputerId,
        systemImage: VmSystemImage,
        tickBudget: ProgramTickBudget = ProgramTickBudget(),
        compilerRouter: CompilerCompletionRouter? = null,
        redstoneHostPort: RedstoneHostPort = UNAVAILABLE_REDSTONE_PORT,
        soundHostPort: SoundHostPort = UNAVAILABLE_SOUND_PORT,
        addonCapabilitySchemas: List<HostCapabilitySchema> = emptyList(),
        addonRequestPort: ProgramAddonRequestPort = UNAVAILABLE_ADDON_PORT,
        initialRedstoneOutput: Int = 0,
        addonLifecyclePort: ProgramAddonLifecyclePort = ProgramAddonLifecyclePort { true },
        ram: VmGuestRam = VmGuestRam.DEFAULT,
        storage: BootStorage? = null,
    ) : this(
        NativeProgramVmSessionFactory(
            ProgramFileSystemLaunchContext(store, computerId, systemImage, storage),
            addonCapabilitySchemas,
            ram,
        ),
        tickBudget,
        computerId,
        compilerRouter,
        redstoneHostPort,
        soundHostPort,
        addonCapabilitySchemas,
        addonRequestPort,
        initialRedstoneOutput,
        addonLifecyclePort,
    )

    private val programScopes = ArrayDeque<Long>().apply { addLast(0) }
    private var session: ProgramVmSession? = null
    private var fleetOwnership: Pair<FleetSessionOwner, Long>? = null
    private var preparedRestoration: ProgramHostCheckpoint? = null
    private var activeVmEpoch = 0L
    private var pendingCompilation: ComputerCompilationAddress? = null
    private var lastCompilationToken = 0L
    internal val currentProgramScope: Long get() = programScopes.last()
    private var pendingRedstoneCommit: PendingRedstoneCommit? = null
    private var pendingSoundCommit: PendingSoundCommit? = null
    private val pendingAddonRequests = mutableMapOf<ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity, PendingAddonRequest>()
    private val pendingTimerRequests = mutableMapOf<ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity, PendingTimerRequest>()
    private val addonCapabilitySchemas = addonCapabilitySchemas.toList()
    internal var lastClosedFileSystemGeneration: Long? = null
        private set
    private var confirmedRedstoneOutput = RedstoneWire.requireOutputRegister(initialRedstoneOutput)
    private var lastRedstoneInput = 0
    private val grantedBudgets = GrantedResourceBudgets()
    private var lastObservedTick = -1L
    private var remainingAdvances = 0
    private var remainingHostRequests = 0
    private val chargedHostRequests = mutableSetOf<HostCharge>()
    var retiredInstructionsLastTick: Long = 0
        private set
    var state: ProgramRuntimeState = ProgramRuntimeState.Idle
        private set

    init {
        require(this.addonCapabilitySchemas.none { it.identity.namespace == "compukter" }) {
            "addon capabilities cannot use the reserved compukter namespace"
        }
    }

    fun start(artifact: ByteArray): ProgramStartResult {
        val launchArtifact = artifact.copyOf()
        return startSession { sessionFactory.open(launchArtifact) }
    }

    fun startBoot(installSystem: Boolean = false): ProgramStartResult =
        startSession {
            if (installSystem) sessionFactory.installSystem()
            sessionFactory.boot()
        }

    internal fun discardCheckpoint() = sessionFactory.discardCheckpoint()

    internal fun abortRestoration(detail: String): ProgramStartResult {
        releaseSession()
        return rejectStart(ProgramFailure.Bridge(detail.take(1024)))
    }

    /** Accepted completions have drained; remaining requests have no acknowledged world result. */
    internal fun settleExternalRequestsForHibernation() {
        val active = session ?: return
        val detail = "Computer hibernated before the external request completed"
        pendingRedstoneCommit?.let {
            check(completeRedstoneOutput(it.packed, RedstoneCommitResult.Failed(HostFailureKind.UNAVAILABLE, detail)))
        }
        pendingSoundCommit?.let {
            check(completeSound(SoundCommitResult.Failed(HostFailureKind.UNAVAILABLE, detail)))
        }
        pendingAddonRequests.keys.toList().forEach { identity ->
            check(completeAddon(ProgramAddonCompletion(identity, HostResponse.Failure(HostFailureKind.UNAVAILABLE, detail))))
        }
        check(session === active) { "external settlement failed before checkpoint publication" }
    }

    /** The actor must stop advancement and settle all accepted world actions first. */
    internal fun hibernate(
        worldTick: Long,
        addonState: ByteArray,
    ): Boolean {
        val encoded = prepareHibernation(worldTick, addonState) ?: return false
        capturePreparedHibernation(encoded)
        return true
    }

    /** Called once after exclusive recovery, so Busy retries retain one encoded host payload. */
    internal fun prepareHibernation(
        worldTick: Long,
        addonState: ByteArray,
    ): ByteArray? {
        check(fleetOwnership == null) { "fleet owns the VM session" }
        require(worldTick >= 0)
        if (preparedRestoration != null) return null // Keep the unconsumed durable snapshot.
        check(pendingRedstoneCommit == null && pendingSoundCommit == null && pendingAddonRequests.isEmpty()) {
            "external requests must be settled before hibernation"
        }
        if (session == null) return null
        val checkpoint =
            ProgramHostCheckpoint(
                state == ProgramRuntimeState.WaitingForInput,
                grantedBudgets.snapshot(),
                confirmedRedstoneOutput,
                programScopes.toList(),
                pendingTimerRequests.values.map { timer ->
                    val duration = (timer.request.arguments.single() as VmValue.I32).value
                    ProgramTimerCheckpoint(
                        timer.request.identity,
                        timer.programId,
                        duration,
                        maxOf(
                            0,
                            timer.wakeTick - maxOf(worldTick, lastObservedTick),
                        ),
                    )
                },
                addonState.copyOf(),
            )
        return checkpoint.encode()
    }

    internal fun checkpointTarget(encoded: ByteArray): CheckpointTarget? = requireNotNull(session).checkpointTarget(encoded)

    internal fun capturePreparedHibernation(encoded: ByteArray) {
        check(fleetOwnership == null && preparedRestoration == null)
        requireNotNull(session).checkpoint(encoded)
        finishPreparedHibernation()
    }

    /** Called only after durable publication of this session. */
    internal fun finishPreparedHibernation() {
        releaseSession()
        state = ProgramRuntimeState.Closed
    }

    internal val hasPreparedRestoration: Boolean get() = preparedRestoration != null

    internal fun requireIdleForBootstrap() {
        check(state == ProgramRuntimeState.Idle && session == null && fleetOwnership == null && preparedRestoration == null) {
            "bootstrap requires an idle host without an owned session"
        }
    }

    /** Native admission runs no Guest code. Resource rebinding must precede completeRestoration. */
    internal fun prepareRestoreBoot(worldTick: Long): ProgramHostCheckpoint? {
        require(worldTick >= 0)
        check(session == null && state == ProgramRuntimeState.Idle && preparedRestoration == null)
        val restored = sessionFactory.restoreBoot() ?: return null
        try {
            val checkpoint =
                try {
                    ProgramHostCheckpoint.decode(restored.hostState)
                } catch (error: IllegalArgumentException) {
                    throw VmCheckpointException(VmCheckpointFailure.CORRUPT).also { it.initCause(error) }
                }
            session = restored.session
            activeVmEpoch = nextEpoch()
            programScopes.clear()
            programScopes.addAll(checkpoint.programScopes)
            pendingTimerRequests.clear()
            checkpoint.timers.forEach { timer ->
                val request =
                    VmHostRequest(
                        timer.identity.requestId,
                        HostRequestRoutes.timer,
                        0,
                        listOf(VmValue.I32(timer.durationTicks)),
                        timer.identity.taskId,
                        scope = timer.programId,
                    )
                pendingTimerRequests[timer.identity] =
                    PendingTimerRequest(
                        restored.session,
                        request,
                        worldTick.saturatingAdd(timer.remainingTicks),
                        timer.programId,
                    )
            }
            grantedBudgets.restore(checkpoint.granted)
            confirmedRedstoneOutput = checkpoint.confirmedRedstoneOutput
            lastObservedTick = worldTick - 1
            remainingAdvances = 0
            remainingHostRequests = 0
            chargedHostRequests.clear()
            retiredInstructionsLastTick = 0
            preparedRestoration = checkpoint
            return checkpoint
        } catch (error: Throwable) {
            try {
                restored.session.close()
            } catch (closing: Throwable) {
                error.addSuppressed(closing)
            }
            session = null
            throw error
        }
    }

    /** Consume durably before re-enabling Guest execution and world dispatch. */
    internal fun completeRestoration(worldTick: Long) {
        require(worldTick >= 0 && worldTick >= lastObservedTick)
        val checkpoint = checkNotNull(preparedRestoration) { "no prepared restoration" }
        sessionFactory.discardCheckpoint()
        checkpoint.timers.forEach { timer ->
            val pending = checkNotNull(pendingTimerRequests[timer.identity])
            pendingTimerRequests[timer.identity] = pending.copy(wakeTick = worldTick.saturatingAdd(timer.remainingTicks))
        }
        lastObservedTick = worldTick - 1
        preparedRestoration = null
        state =
            if (checkpoint.waitingForInput &&
                pendingTimerRequests.isEmpty()
            ) {
                ProgramRuntimeState.WaitingForInput
            } else {
                ProgramRuntimeState.Running
            }
    }

    private fun startSession(open: () -> ProgramVmSession): ProgramStartResult {
        if (state == ProgramRuntimeState.Closed) return ProgramStartResult.Closed
        check(preparedRestoration == null) { "restoration must be completed before starting" }
        releaseSession()
        state = ProgramRuntimeState.Idle
        val openingEpoch = nextEpoch()
        return try {
            session = open()
            grantedBudgets.reset()
            requireNotNull(session).confirmRedstoneOutput(confirmedRedstoneOutput)
            requireNotNull(session).submitRedstoneInput(RedstoneWire.withAllInputSidesChanged(lastRedstoneInput))
            activeVmEpoch = openingEpoch
            state = ProgramRuntimeState.Running
            ProgramStartResult.Started
        } catch (_: VmVerificationException) {
            rejectStart(ProgramFailure.Verification)
        } catch (error: VmAdmissionException) {
            rejectStart(ProgramFailure.Admission(error.code))
        } catch (error: VmStartException) {
            rejectStart(ProgramFailure.Start(error.code))
        } catch (error: VmBootException) {
            rejectStart(ProgramFailure.Start(error.code))
        } catch (error: VmStoreBusyException) {
            releaseSession()
            throw error
        } catch (error: VmBridgeException) {
            releaseSession()
            rejectStart(ProgramFailure.Bridge(error.bridgeDetail()))
        }
    }

    /** Transfers a quiescent host and its pending timers without duplicating ownership. */
    internal fun transferToFleet(
        fleet: FleetSessionOwner,
        worldTick: Long,
    ): Long {
        require(worldTick >= 0 && worldTick >= lastObservedTick) { "fleet transfer tick must not move backwards" }
        check(fleetOwnership == null && preparedRestoration == null) { "host is not available for fleet transfer" }
        check(state == ProgramRuntimeState.Running || state == ProgramRuntimeState.WaitingForInput) { "host is not running" }
        check(pendingCompilation == null && pendingRedstoneCommit == null && pendingSoundCommit == null && pendingAddonRequests.isEmpty()) {
            "external requests must be settled before fleet transfer"
        }
        val active = requireNotNull(session)
        val timers =
            pendingTimerRequests.values.map { timer ->
                check(timer.session === active) { "timer belongs to a different session" }
                val duration = (timer.request.arguments.single() as VmValue.I32).value
                FleetTimer(timer.request.identity, timer.programId, duration, (timer.wakeTick - worldTick).coerceAtLeast(0))
            }
        val machine = active.transferToFleet(fleet, worldTick, timers)
        fleetOwnership = fleet to machine
        pendingTimerRequests.clear()
        lastObservedTick = worldTick
        return machine
    }

    /** Rebinds detached timer state before the host is allowed to advance again. */
    internal fun recoverFromFleet(
        fleet: FleetSessionOwner,
        machine: Long,
        worldTick: Long,
        timers: List<FleetTimer>,
        detachedState: FleetDetachedState? = null,
    ) {
        require(worldTick >= 0 && worldTick >= lastObservedTick) { "fleet recovery tick must not move backwards" }
        check(fleetOwnership?.let { it.first === fleet && it.second == machine } == true) { "fleet does not own this host" }
        require(timers.size <= MAXIMUM_PENDING_TIMER_REQUESTS && timers.map { it.identity }.toSet().size == timers.size)
        val scopes = detachedState?.programScopes ?: programScopes
        require(timers.all { it.scope in scopes }) { "timer references an unknown program scope" }
        val active = requireNotNull(session)
        val restored =
            timers.associate { timer ->
                val request =
                    VmHostRequest(
                        timer.identity.requestId,
                        HostRequestRoutes.timer,
                        0,
                        listOf(VmValue.I32(timer.duration)),
                        timer.identity.taskId,
                        scope = timer.scope,
                    )
                timer.identity to PendingTimerRequest(active, request, worldTick.saturatingAdd(timer.remaining), timer.scope)
            }
        active.recoverFromFleet(fleet, machine)
        if (detachedState != null) {
            programScopes.clear()
            programScopes.addAll(detachedState.programScopes)
            confirmedRedstoneOutput = detachedState.confirmedRedstoneOutput
            // Scheduling is reevaluated on the first later grant. A terminal/input observation
            // may still be queued in the fleet; its old waiting hint must not park this machine.
            state = ProgramRuntimeState.Running
        }
        pendingTimerRequests.putAll(restored)
        fleetOwnership = null
        // A returned machine may have spent this tick's allowance in the fleet.
        // Do not mint another allowance until a later server tick.
        remainingAdvances = 0
        remainingHostRequests = 0
        lastObservedTick = worldTick
        if (state == ProgramRuntimeState.WaitingForInput && timers.isNotEmpty()) state = ProgramRuntimeState.Running
    }

    /**
     * Worker-only capture after checkpoint detach. Native state replaces potentially undelivered
     * lifecycle observations; no prefix is dispatched as a fresh external world action.
     * On capture failure this host retains the recovered session for retry or explicit close.
     */
    internal fun hibernateFromFleet(
        fleet: FleetSessionOwner,
        detached: FleetEvent.Detached,
        worldTick: Long,
        addonState: ByteArray,
    ): Boolean {
        recoverCheckpointFromFleet(fleet, detached, worldTick)
        return hibernate(worldTick, addonState)
    }

    internal val lastObservedWorldTick: Long get() = lastObservedTick.coerceAtLeast(0)

    internal fun validateFleetCheckpointTick(worldTick: Long) {
        require(worldTick >= 0 && worldTick >= lastObservedTick) { "checkpoint tick must not move backwards" }
    }

    internal fun recoverCheckpointFromFleet(
        fleet: FleetSessionOwner,
        detached: FleetEvent.Detached,
        worldTick: Long,
    ) {
        val detachedState = requireNotNull(detached.state) { "checkpoint detach requires authoritative native state" }
        recoverFromFleet(fleet, detached.machine, worldTick, detached.timers, detachedState)
    }

    /**
     * Release host-side state after the fleet reports that it destroyed the machine.
     * The caller must cancel the external requests named by [event] before acknowledging it.
     * The final generation comes from the stop barrier itself; ordinary output need not be polled.
     */
    internal fun acknowledgeFleetStop(
        fleet: FleetSessionOwner,
        event: FleetEvent.Stopped,
        finalState: ProgramRuntimeState,
    ) {
        check(fleetOwnership?.let { it.first === fleet && it.second == event.machine } == true) { "fleet does not own this host" }
        require(
            finalState == ProgramRuntimeState.Idle || finalState == ProgramRuntimeState.Closed || finalState is ProgramRuntimeState.Failed,
        )
        val active = requireNotNull(session)
        active.acknowledgeFleetStop(fleet, event.machine)
        fleetOwnership = null
        session = null
        lastClosedFileSystemGeneration = event.filesystemGeneration
        try {
            active.close()
        } finally {
            releaseSession()
            state = finalState
        }
    }

    fun serverTick(): ProgramRuntimeState = serverTick(if (lastObservedTick == Long.MAX_VALUE) Long.MAX_VALUE else lastObservedTick + 1)

    fun serverTick(
        worldTick: Long,
        retirementAllowance: Int = Int.MAX_VALUE,
        deadlineNanos: Long = Long.MAX_VALUE,
    ): ProgramRuntimeState {
        check(fleetOwnership == null) { "fleet owns the VM session" }
        require(worldTick >= 0) { "world tick must not be negative" }
        require(worldTick >= lastObservedTick) { "world tick must not move backwards" }
        require(retirementAllowance >= 0) { "retirement allowance must not be negative" }
        retiredInstructionsLastTick = 0
        if (worldTick > lastObservedTick) {
            remainingAdvances = tickBudget.maximumAdvancesPerTick
            remainingHostRequests = tickBudget.hostRequestsPerTick
            chargedHostRequests.clear()
        }
        lastObservedTick = worldTick
        if (state != ProgramRuntimeState.Running && state != ProgramRuntimeState.WaitingForCompiler) return state
        val activeSession = requireNotNull(session)
        completeDueTimers(activeSession, worldTick)
        if (session !== activeSession) return state
        compilerRouter?.routeCompletions()
        if (state == ProgramRuntimeState.WaitingForCompiler) {
            applyCompilationCompletion(activeSession)
            return state
        }
        if (pendingRedstoneCommit != null || pendingSoundCommit != null) return state
        advanceForTick(activeSession, retirementAllowance, deadlineNanos)
        if (session !== activeSession) return state
        try {
            activeSession.commitTerminal()
        } catch (error: VmBridgeException) {
            return finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
        }
        return state
    }

    private fun advanceForTick(
        activeSession: ProgramVmSession,
        retirementAllowance: Int,
        deadlineNanos: Long,
    ) {
        while (remainingAdvances > 0) {
            if (
                retirementAllowance > retiredInstructionsLastTick &&
                deadlineNanos != Long.MAX_VALUE &&
                System.nanoTime() - deadlineNanos >= 0
            ) {
                return
            }
            val retiredBeforeAdvance = retiredInstructionsLastTick
            val outstanding =
                pendingAddonRequests.values.count { it.session === activeSession } +
                    pendingTimerRequests.values.count { it.session === activeSession }
            val requestAllowance = remainingHostRequests + outstanding
            remainingAdvances--
            val outcome =
                try {
                    grantedBudgets.grant(tickBudget.guestBudgetPerAdvance, tickBudget.maintenanceBudgetPerAdvance)
                    if (retirementAllowance == Int.MAX_VALUE) {
                        activeSession.advance(
                            tickBudget.guestBudgetPerAdvance,
                            tickBudget.maintenanceBudgetPerAdvance,
                            requestAllowance,
                        )
                    } else {
                        val remaining = (retirementAllowance.toLong() - retiredInstructionsLastTick).coerceAtLeast(0)
                        val result =
                            activeSession.advanceWithRetirementLimit(
                                tickBudget.guestBudgetPerAdvance,
                                tickBudget.maintenanceBudgetPerAdvance,
                                requestAllowance,
                                remaining.toInt(),
                            )
                        check(result.retiredInstructions in 0..remaining) {
                            "native VM exceeded supplied retirement allowance"
                        }
                        retiredInstructionsLastTick += result.retiredInstructions
                        result.outcome
                    }
                } catch (error: VmBridgeException) {
                    finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
                    return
                }
            when (outcome) {
                is VmOutcome.ProcessEntered, is VmOutcome.ProcessExited, is VmOutcome.ProcessReplaced -> {
                    applyProcessLifecycle(outcome)
                }

                VmOutcome.SliceExhausted -> {
                    if (retirementAllowance != Int.MAX_VALUE && retiredInstructionsLastTick >= retirementAllowance) return
                    continue
                }

                VmOutcome.WaitingForTerminalEvent -> {
                    // Terminal input suspends one Guest task. Other tasks may still own timers,
                    // whose deadlines must keep receiving server ticks without a key press.
                    state = if (pendingTimerRequests.isEmpty()) ProgramRuntimeState.WaitingForInput else ProgramRuntimeState.Running
                    return
                }

                VmOutcome.WaitingForHostQuota -> {
                    return
                }

                is VmOutcome.Halted -> {
                    pendingTimerRequests.clear()
                    state = ProgramRuntimeState.Halted(outcome.value)
                    return
                }

                is VmOutcome.AllocationExhausted, is VmOutcome.QuotaExhausted, is VmOutcome.Crashed,
                is VmOutcome.UncaughtException, is VmOutcome.Faulted, is VmOutcome.HostFailed,
                -> {
                    finish(ProgramRuntimeState.Failed(requireNotNull(outcome.programFailure())))
                    return
                }

                is VmOutcome.HostRequestBatch -> {
                    check(outcome.requests.size <= requestAllowance) { "native VM exceeded supplied host request batch allowance" }
                    val newlyReported =
                        outcome.requests.count { request ->
                            HostCharge(activeVmEpoch, request.scope, request.identity) !in chargedHostRequests &&
                                pendingAddonRequests[request.identity]?.programId != request.scope &&
                                pendingTimerRequests[request.identity]?.programId != request.scope
                        }
                    check(newlyReported <= remainingHostRequests) { "native VM exceeded supplied new host request budget" }
                    val deliverable = ArrayList<VmHostRequest>()
                    var preparedBatches: MutableMap<VmHostRequestIdentity, ProgramAddonRequest>? = null
                    var fresh = 0
                    var deferredGroup = false
                    for (request in outcome.requests) {
                        val charge = HostCharge(activeVmEpoch, request.scope, request.identity)
                        val uncharged =
                            charge !in chargedHostRequests &&
                                pendingAddonRequests[request.identity]?.programId != request.scope &&
                                pendingTimerRequests[request.identity]?.programId != request.scope
                        if (!uncharged) {
                            deliverable += request
                            continue
                        }
                        val prepared = prepareCommandRequest(request, request.scope)
                        val cost = commandRequestCost(prepared)
                        if (cost > tickBudget.hostRequestsPerTick) {
                            if (remainingHostRequests == 0) {
                                deferredGroup = true
                                continue
                            }
                            remainingHostRequests--
                            fresh++
                            chargedHostRequests += charge
                            if (!resume(
                                    request,
                                    HostResponse.Failure(HostFailureKind.OTHER, "Command group exceeds per-tick host budget"),
                                )
                            ) {
                                return
                            }
                        } else if (cost > remainingHostRequests) {
                            // Keep the whole native request parked; a later tick admits it without splitting.
                            deferredGroup = true
                        } else {
                            remainingHostRequests -= cost
                            fresh++
                            chargedHostRequests += charge
                            deliverable += request
                            if (prepared != null) {
                                if (preparedBatches == null) preparedBatches = HashMap()
                                preparedBatches[request.identity] = prepared
                            }
                        }
                    }
                    val routes = HostRequestRoutes.partition(deliverable, addonCapabilitySchemas)
                    val redstone = routes.redstone
                    val sound = routes.sound
                    val timers = routes.timers
                    val addon = routes.addons
                    routes.unavailable.forEach { request ->
                        if (!resume(
                                request,
                                HostResponse.Failure(HostFailureKind.UNAVAILABLE, "Host capability is unavailable"),
                            )
                        ) {
                            return
                        }
                    }
                    addon.forEach { request ->
                        if (!deferAddonRequest(activeSession, request, preparedBatches?.get(request.identity))) return
                    }
                    timers.forEach { request ->
                        if (!deferTimerRequest(activeSession, request, lastObservedTick)) return
                    }
                    if (redstone.isNotEmpty() && sound.isNotEmpty()) {
                        (redstone + sound).forEach { request ->
                            if (!resume(
                                    request,
                                    HostResponse.Failure(HostFailureKind.UNAVAILABLE, "Host capability is unavailable"),
                                )
                            ) {
                                return
                            }
                        }
                        continue
                    }
                    if (redstone.isNotEmpty()) {
                        commitRedstoneBatch(activeSession, redstone)
                        return
                    }
                    if (sound.isNotEmpty()) {
                        commitSoundBatch(activeSession, sound)
                        return
                    }
                    // Re-reporting a parked request with no retired work cannot make progress until its owner replies.
                    if (deferredGroup) return
                    if (fresh == 0 && retirementAllowance != Int.MAX_VALUE && retiredInstructionsLastTick == retiredBeforeAdvance) return
                }

                is VmOutcome.CompilationRequested -> {
                    submitCompilation(activeSession, outcome.request)
                    return
                }
            }
        }
    }

    internal fun requireFleetOwnership(
        fleet: FleetSessionOwner,
        machine: Long,
    ) {
        check(fleetOwnership?.let { it.first === fleet && it.second == machine } == true) { "fleet does not own this host" }
    }

    /** Records input accepted by the ordered fleet mailbox; never touches the transferred session. */
    internal fun observeFleetRedstoneInput(
        fleet: FleetSessionOwner,
        machine: Long,
        packet: Int,
    ) {
        requireFleetOwnership(fleet, machine)
        lastRedstoneInput = RedstoneWire.requireInputPacket(packet)
        if (state == ProgramRuntimeState.WaitingForInput) state = ProgramRuntimeState.Running
    }

    /** Acknowledges accepted terminal input without accessing the transferred native session. */
    internal fun observeFleetTerminalInput(
        fleet: FleetSessionOwner,
        machine: Long,
        interruptNestedProgram: Boolean,
    ) {
        requireFleetOwnership(fleet, machine)
        if (state == ProgramRuntimeState.WaitingForInput) state = ProgramRuntimeState.Running
        if (interruptNestedProgram && programScopes.size > 1) {
            preparedRestoration = null
            cancelCompilation()
            state = ProgramRuntimeState.Running
        }
    }

    /** Updates only host observations; native execution and timers remain fleet-owned. */
    internal fun observeFleetOutcome(
        fleet: FleetSessionOwner,
        machine: Long,
        outcome: VmOutcome,
        lifecyclePort: ProgramAddonLifecyclePort = addonLifecyclePort,
    ) {
        requireFleetOwnership(fleet, machine)
        when (outcome) {
            is VmOutcome.ProcessEntered, is VmOutcome.ProcessExited, is VmOutcome.ProcessReplaced -> {
                applyProcessLifecycle(
                    outcome,
                    lifecyclePort,
                )
            }

            VmOutcome.WaitingForTerminalEvent -> {
                state = ProgramRuntimeState.WaitingForInput
            }

            is VmOutcome.Halted -> {
                state = ProgramRuntimeState.Halted(outcome.value)
            }

            is VmOutcome.CompilationRequested -> {
                state = ProgramRuntimeState.WaitingForCompiler
            }

            else -> {
                outcome.programFailure()?.let { state = ProgramRuntimeState.Failed(it) }
            }
        }
    }

    internal fun prepareFleetWorldRequest(
        fleet: FleetSessionOwner,
        machine: Long,
        requests: List<VmHostRequest>,
    ): ProgramWorldRequest? {
        requireFleetOwnership(fleet, machine)
        val routes = HostRequestRoutes.partition(requests, emptyList())
        val identities = requests.map(VmHostRequest::identity)
        val scope = requests.first().scope
        return when {
            routes.redstone.size == requests.size -> {
                val batch = RedstoneOutputBatch.reduce(confirmedRedstoneOutput, requests)
                ProgramWorldRequest.Redstone(identities, scope, batch.packed, batch.packed != confirmedRedstoneOutput)
            }

            routes.sound.size == requests.size -> {
                ProgramWorldRequest.Sound(
                    identities,
                    scope,
                    requests.map(::decodeSoundRequest),
                )
            }

            routes.redstone.size + routes.sound.size == requests.size -> {
                ProgramWorldRequest.Rejected(
                    identities,
                    scope,
                    HostResponse.Failure(HostFailureKind.UNAVAILABLE, "Host capability is unavailable"),
                )
            }

            else -> {
                null
            }
        }
    }

    internal fun observeFleetRedstoneOutput(
        fleet: FleetSessionOwner,
        machine: Long,
        packed: Int,
    ) {
        requireFleetOwnership(fleet, machine)
        confirmedRedstoneOutput = RedstoneWire.requireOutputRegister(packed)
    }

    internal fun observeFleetFailure(
        fleet: FleetSessionOwner,
        machine: Long,
        detail: String,
    ) {
        requireFleetOwnership(fleet, machine)
        state = ProgramRuntimeState.Failed(ProgramFailure.Bridge(detail.take(1024)))
    }

    /** Host schema/scope metadata only; the fleet remains the sole owner of pending native requests. */
    internal fun prepareFleetAddonRequest(
        fleet: FleetSessionOwner,
        machine: Long,
        request: VmHostRequest,
        prepared: ProgramAddonRequest? = null,
    ): ProgramAddonRequest? {
        requireFleetOwnership(fleet, machine)
        if (!HostRequestRoutes.isAddon(request, addonCapabilitySchemas)) return null
        if (prepared != null) {
            check(
                prepared.identity == request.identity && prepared.capability == request.capability &&
                    prepared.operation == request.operation && prepared.programId == request.scope,
            )
            return prepared
        }
        return prepareCommandRequest(request, request.scope)
            ?: ProgramAddonRequest(request.identity, request.capability, request.operation, request.arguments, request.scope)
    }

    internal fun observeFleetQuiescent(
        fleet: FleetSessionOwner,
        event: FleetEvent.Quiescent,
    ) {
        requireFleetOwnership(fleet, event.machine)
        require(event.tick >= lastObservedTick) { "fleet observation tick moved backwards" }
        lastObservedTick = event.tick
        if (state == ProgramRuntimeState.WaitingForInput && event.timersPending) state = ProgramRuntimeState.Running
    }

    /** Applies process events delivered by the fleet on the owner thread. */
    internal fun observeFleetLifecycle(
        fleet: FleetSessionOwner,
        machine: Long,
        outcome: VmOutcome,
    ) {
        check(fleetOwnership?.let { it.first === fleet && it.second == machine } == true) { "fleet does not own this host" }
        applyProcessLifecycle(outcome)
    }

    private fun applyProcessLifecycle(
        outcome: VmOutcome,
        lifecyclePort: ProgramAddonLifecyclePort = addonLifecyclePort,
    ) {
        when (outcome) {
            is VmOutcome.ProcessEntered -> {
                check(!programScopes.contains(outcome.programId)) { "duplicate native program id" }
                programScopes.addLast(outcome.programId)
                check(lifecyclePort.submit(ProgramAddonAction.Started(outcome.programId))) { "addon lifecycle action limit exceeded" }
            }

            is VmOutcome.ProcessExited -> {
                cancelCompilation()
                check(programScopes.first() != outcome.programId && programScopes.remove(outcome.programId)) {
                    "native program scope mismatch"
                }
                pendingAddonRequests.entries.removeAll { it.value.programId == outcome.programId }
                pendingTimerRequests.entries.removeAll { it.value.programId == outcome.programId }
                check(lifecyclePort.submit(ProgramAddonAction.Stopped(outcome.programId))) { "addon lifecycle action limit exceeded" }
            }

            is VmOutcome.ProcessReplaced -> {
                cancelCompilation()
                check(programScopes.contains(outcome.previousProgramId)) { "native replacement scope mismatch" }
                check(outcome.programId > programScopes.last()) { "native replacement identity must increase" }
                programScopes.remove(outcome.previousProgramId)
                programScopes.addLast(outcome.programId)
                pendingAddonRequests.entries.removeAll { it.value.programId == outcome.previousProgramId }
                pendingTimerRequests.entries.removeAll { it.value.programId == outcome.previousProgramId }
                check(
                    lifecyclePort.submit(ProgramAddonAction.Stopped(outcome.previousProgramId)),
                ) { "addon lifecycle action limit exceeded" }
                check(lifecyclePort.submit(ProgramAddonAction.Started(outcome.programId))) { "addon lifecycle action limit exceeded" }
            }

            else -> {
                throw IllegalArgumentException("outcome is not a process lifecycle event")
            }
        }
    }

    /** Compiler addressing/admission shared by direct hosts and the native carrier. No Guest execution. */
    internal fun beginCompilation(request: VmCompilationRequest): ComputerCompilationOutcome.Failure? {
        check(pendingCompilation == null) { "compilation is already pending" }
        check(isNewCompilation(request.token)) { "obsolete compilation token" }
        lastCompilationToken = request.token
        val address = ComputerCompilationAddress(computerId, activeVmEpoch, request.token)
        pendingCompilation = address
        state = ProgramRuntimeState.WaitingForCompiler
        val router = compilerRouter ?: return ComputerCompilationOutcome.Failure("compiler is unavailable")
        val submission =
            try {
                router.submit(address, request.sources)
            } catch (error: IllegalArgumentException) {
                return ComputerCompilationOutcome.Failure((error.message ?: "invalid compilation request").take(16000))
            }
        return when (submission) {
            CompilerSubmissionResult.ACCEPTED -> null
            CompilerSubmissionResult.BUSY -> ComputerCompilationOutcome.Failure("compiler is busy")
            CompilerSubmissionResult.CLOSED -> ComputerCompilationOutcome.Failure("compiler is unavailable")
        }
    }

    internal fun isNewCompilation(token: Long): Boolean = token > lastCompilationToken

    internal fun isCompilationCurrent(token: Long): Boolean = pendingCompilation?.token == token

    internal fun pollCompilation(token: Long): ComputerCompilationOutcome? {
        val address = pendingCompilation?.takeIf { it.token == token } ?: return null
        compilerRouter?.routeCompletions(1)
        return compilerRouter?.peek(address)
    }

    /** Move payload ownership to an admitted native command; keep its transaction until acceptance. */
    internal fun claimCompilationResult(token: Long) {
        pendingCompilation?.takeIf { it.token == token }?.let { compilerRouter?.take(it) }
    }

    internal fun finishCompilation(token: Long) {
        if (!isCompilationCurrent(token)) return
        claimCompilationResult(token)
        pendingCompilation = null
        state = ProgramRuntimeState.Running
    }

    internal fun cancelCompilation() {
        val address = pendingCompilation
        pendingCompilation = null
        if (state == ProgramRuntimeState.WaitingForCompiler) state = ProgramRuntimeState.Running
        address?.let { compilerRouter?.cancel(it) }
    }

    private fun submitCompilation(
        activeSession: ProgramVmSession,
        request: VmCompilationRequest,
    ) {
        val failure = beginCompilation(request) ?: return
        completeCompilationFailure(activeSession, request.token, failure.diagnostics)
        if (session === activeSession) finishCompilation(request.token)
    }

    private fun applyCompilationCompletion(activeSession: ProgramVmSession) {
        val address = requireNotNull(pendingCompilation)
        val outcome = compilerRouter?.take(address) ?: return
        try {
            when (outcome) {
                is ComputerCompilationOutcome.Success -> activeSession.completeCompilationArtifact(address.token, outcome.artifactBytes())
                is ComputerCompilationOutcome.Failure -> activeSession.completeCompilationFailure(address.token, outcome.diagnostics)
            }
        } catch (error: VmBridgeException) {
            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
            return
        }
        finishCompilation(address.token)
    }

    private fun completeCompilationFailure(
        activeSession: ProgramVmSession,
        token: Long,
        diagnostics: String,
    ) {
        try {
            activeSession.completeCompilationFailure(token, diagnostics)
        } catch (error: VmBridgeException) {
            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
        }
    }

    fun terminalFullState(): TerminalState? = terminalQuery { terminalFullState() }

    fun terminalChangesSince(revision: Long): TerminalUpdate? = terminalQuery { terminalChangesSince(revision) }

    fun sendTerminalKey(
        key: TerminalKey,
        action: TerminalKeyAction,
        modifiers: Set<TerminalModifier> = emptySet(),
    ): Boolean {
        val accepted = terminalInput { sendTerminalKey(key, action, modifiers) }
        if (accepted && key == TerminalKey.C && action == TerminalKeyAction.PRESS &&
            TerminalModifier.CONTROL in modifiers && programScopes.size > 1
        ) {
            preparedRestoration = null
            cancelCompilation()
            state = ProgramRuntimeState.Running
        }
        return accepted
    }

    fun sendTerminalText(value: String): Boolean = terminalInput { sendTerminalText(value) }

    fun filesystemGeneration(): Long? = session?.filesystemGeneration()

    fun resourceSnapshot(): ProgramResourceSnapshot {
        val activeSession = session ?: return ProgramResourceSnapshot.Unavailable(state, tickBudget)
        return try {
            val native = activeSession.resourceSnapshot()
            native.toProgramSnapshot(state, tickBudget, grantedBudgets.snapshot())
        } catch (error: VmBridgeException) {
            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
            throw error
        }
    }

    internal fun fleetResourceSnapshot(
        fleet: FleetSessionOwner,
        machine: Long,
        snapshot: VmResourceSnapshot,
    ): ProgramResourceSnapshot.Available {
        requireFleetOwnership(fleet, machine)
        return snapshot.toProgramSnapshot(state, tickBudget, null)
    }

    fun fileStat(path: ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath) = session?.fileStat(path)

    fun fileList(
        path: ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath,
        startAfter: String?,
        maximumEntries: Int,
    ) = session?.fileList(path, startAfter, maximumEntries)

    fun fileRead(
        path: ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath,
        offset: Long,
        maximumBytes: Int,
        expectedGeneration: Long,
    ) = session?.fileRead(path, offset, maximumBytes, expectedGeneration)

    fun verifyForDeploy(artifact: ByteArray): ProgramDeploymentCandidate? = deploymentOperation { verifyForDeploy(artifact.copyOf()) }

    fun executableRevision(path: String): VmExecutableRevision? = deploymentOperation { executableRevision(path) }

    fun deploy(
        path: String,
        expected: VmExecutableRevision,
        candidate: ProgramDeploymentCandidate,
    ): VmExecutableRevision? = deploymentOperation { deploy(path, expected, candidate) }

    fun submitCanonicalLine(line: CharArray): Boolean {
        val activeSession = session ?: return false
        deploymentOperation(activeSession) { submitCanonicalLine(line.copyOf()) }
        if (session !== activeSession) return false
        if (state == ProgramRuntimeState.WaitingForInput) state = ProgramRuntimeState.Running
        return true
    }

    fun submitRedstoneInput(packet: Int): Boolean {
        val validated = RedstoneWire.requireInputPacket(packet)
        lastRedstoneInput = validated
        if (
            state != ProgramRuntimeState.Running &&
            state != ProgramRuntimeState.WaitingForInput &&
            state != ProgramRuntimeState.WaitingForCompiler
        ) {
            return false
        }
        val activeSession = session ?: return false
        return try {
            activeSession.submitRedstoneInput(validated)
            if (state == ProgramRuntimeState.WaitingForInput) state = ProgramRuntimeState.Running
            true
        } catch (error: VmBridgeException) {
            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
            false
        }
    }

    fun completeRedstoneOutput(
        packed: Int,
        result: RedstoneCommitResult,
    ): Boolean {
        val validated = RedstoneWire.requireOutputRegister(packed)
        if (result == RedstoneCommitResult.Deferred) return false
        val pending = pendingRedstoneCommit ?: return false
        if (pending.packed != validated || session !== pending.session) return false
        pendingRedstoneCommit = null
        val response =
            when (result) {
                RedstoneCommitResult.Committed -> {
                    confirmedRedstoneOutput = validated
                    try {
                        pending.session.confirmRedstoneOutput(validated)
                    } catch (error: VmBridgeException) {
                        finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
                        return true
                    }
                    HostResponse.UnitSuccess
                }

                is RedstoneCommitResult.Failed -> {
                    HostResponse.Failure(result.kind, result.detail)
                }

                RedstoneCommitResult.Deferred -> {
                    error("deferred redstone completion was rejected")
                }
            }
        for (request in pending.requests) {
            if (!resume(request, response)) break
        }
        return true
    }

    fun completeSound(result: SoundCommitResult): Boolean {
        if (result == SoundCommitResult.Deferred) return false
        val pending = pendingSoundCommit ?: return false
        if (session !== pending.session) return false
        pendingSoundCommit = null
        completeSoundBatch(pending, result)
        return true
    }

    fun completeAddon(completion: ProgramAddonCompletion): Boolean {
        val pending = pendingAddonRequests.remove(completion.identity) ?: return false
        if (session !== pending.session) return false
        return resume(pending.request, completion.response)
    }

    fun shutdown() {
        if (state == ProgramRuntimeState.Closed) return
        releaseSession()
        state = ProgramRuntimeState.Idle
    }

    override fun close() {
        if (state == ProgramRuntimeState.Closed) return
        releaseSession()
        state = ProgramRuntimeState.Closed
    }

    private fun resume(
        request: VmHostRequest,
        response: HostResponse,
    ): Boolean =
        try {
            requireNotNull(session).resume(request.identity, response)
            true
        } catch (error: VmBridgeException) {
            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
            false
        }

    private fun commitRedstoneBatch(
        activeSession: ProgramVmSession,
        requests: List<VmHostRequest>,
    ) {
        val batch =
            try {
                RedstoneOutputBatch.reduce(confirmedRedstoneOutput, requests)
            } catch (error: IllegalArgumentException) {
                finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.message ?: "invalid redstone output batch")))
                return
            }
        if (session !== activeSession) return
        val response =
            if (batch.packed == confirmedRedstoneOutput) {
                HostResponse.UnitSuccess
            } else {
                when (val result = redstoneHostPort.commitOutput(batch.packed)) {
                    RedstoneCommitResult.Committed -> {
                        if (session !== activeSession) return
                        confirmedRedstoneOutput = batch.packed
                        try {
                            activeSession.confirmRedstoneOutput(batch.packed)
                        } catch (error: VmBridgeException) {
                            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
                            return
                        }
                        HostResponse.UnitSuccess
                    }

                    is RedstoneCommitResult.Failed -> {
                        HostResponse.Failure(result.kind, result.detail)
                    }

                    RedstoneCommitResult.Deferred -> {
                        pendingRedstoneCommit = PendingRedstoneCommit(activeSession, batch.packed, requests)
                        return
                    }
                }
            }
        for (request in requests) {
            if (!resume(request, response)) return
        }
    }

    private fun commitSoundBatch(
        activeSession: ProgramVmSession,
        requests: List<VmHostRequest>,
    ) {
        val sounds =
            try {
                requests.map(::decodeSoundRequest)
            } catch (error: IllegalArgumentException) {
                finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.message ?: "invalid sound request batch")))
                return
            }
        val pending = PendingSoundCommit(activeSession, requests)
        when (val result = soundHostPort.emit(sounds)) {
            is SoundCommitResult.Completed,
            is SoundCommitResult.Failed,
            -> completeSoundBatch(pending, result)

            SoundCommitResult.Deferred -> pendingSoundCommit = pending
        }
    }

    private fun completeSoundBatch(
        pending: PendingSoundCommit,
        result: SoundCommitResult,
    ) {
        when (result) {
            is SoundCommitResult.Completed -> {
                if (result.admissions.size != pending.requests.size) {
                    finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge("sound completion size mismatch")))
                    return
                }
                pending.requests.zip(result.admissions).forEach { (request, admitted) ->
                    if (!resume(request, HostResponse.BoolSuccess(admitted))) return
                }
            }

            is SoundCommitResult.Failed -> {
                pending.requests.forEach { request ->
                    if (!resume(request, HostResponse.Failure(result.kind, result.detail))) return
                }
            }

            SoundCommitResult.Deferred -> {
                error("deferred sound completion was rejected")
            }
        }
    }

    private fun decodeSoundRequest(request: VmHostRequest): SoundRequest {
        require(HostRequestRoutes.isSound(request)) { "unexpected capability in sound request batch" }
        require(request.arguments.size == 2) { "sound beep requires exactly two arguments" }
        val note = requireNotNull((request.arguments[0] as? VmValue.I32)?.value) { "sound note must be I32" }
        val volume = requireNotNull((request.arguments[1] as? VmValue.I32)?.value) { "sound volume must be I32" }
        return SoundRequest(note, volume)
    }

    private fun <T> terminalQuery(query: ProgramVmSession.() -> T): T? {
        val activeSession = session ?: return null
        return try {
            activeSession.query()
        } catch (error: VmBridgeException) {
            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
            null
        }
    }

    private fun terminalInput(input: ProgramVmSession.() -> Unit): Boolean {
        if (
            state != ProgramRuntimeState.Running &&
            state != ProgramRuntimeState.WaitingForInput &&
            state != ProgramRuntimeState.WaitingForCompiler
        ) {
            return false
        }
        val activeSession = session ?: return false
        return try {
            activeSession.input()
            if (state == ProgramRuntimeState.WaitingForInput) state = ProgramRuntimeState.Running
            true
        } catch (error: VmBridgeException) {
            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
            false
        }
    }

    private fun <T> deploymentOperation(operation: ProgramVmSession.() -> T): T? {
        val activeSession = session ?: return null
        return deploymentOperation(activeSession, operation)
    }

    private fun <T> deploymentOperation(
        activeSession: ProgramVmSession,
        operation: ProgramVmSession.() -> T,
    ): T =
        try {
            activeSession.operation()
        } catch (error: VmBridgeException) {
            finish(ProgramRuntimeState.Failed(ProgramFailure.Bridge(error.bridgeDetail())))
            throw error
        }

    private fun rejectStart(failure: ProgramFailure): ProgramStartResult.Rejected {
        state = ProgramRuntimeState.Failed(failure)
        return ProgramStartResult.Rejected(failure)
    }

    private fun finish(finalState: ProgramRuntimeState): ProgramRuntimeState {
        releaseSession()
        state = finalState
        return finalState
    }

    private fun releaseSession() {
        check(fleetOwnership == null) { "fleet owns the VM session" }
        preparedRestoration = null
        cancelCompilation()
        pendingRedstoneCommit = null
        pendingSoundCommit = null
        pendingAddonRequests.clear()
        programScopes.clear()
        programScopes.addLast(0)
        pendingTimerRequests.clear()
        activeVmEpoch = 0
        lastCompilationToken = 0
        try {
            try {
                session?.filesystemGeneration()?.let { lastClosedFileSystemGeneration = it }
            } finally {
                session?.close()
            }
        } finally {
            session = null
        }
    }

    private fun VmBridgeException.bridgeDetail(): String = message ?: "native VM bridge failure"

    private companion object {
        val epochs =
            java.util.concurrent.atomic
                .AtomicLong()

        fun nextEpoch(): Long = epochs.updateAndGet { Math.incrementExact(it) }

        val UNAVAILABLE_REDSTONE_PORT =
            RedstoneHostPort { RedstoneCommitResult.Failed(HostFailureKind.UNAVAILABLE, "Redstone is unavailable") }
        val UNAVAILABLE_SOUND_PORT =
            SoundHostPort { SoundCommitResult.Failed(HostFailureKind.UNAVAILABLE, "Sound is unavailable") }
        val UNAVAILABLE_ADDON_PORT = ProgramAddonRequestPort { false }
        const val MAXIMUM_PENDING_ADDON_REQUESTS = 256
        const val MAXIMUM_PENDING_TIMER_REQUESTS = 256
    }

    private fun deferAddonRequest(
        activeSession: ProgramVmSession,
        request: VmHostRequest,
        prepared: ProgramAddonRequest? = null,
    ): Boolean {
        val existing = pendingAddonRequests[request.identity]
        if (existing != null) {
            check(existing.session === activeSession && existing.request == request) {
                "pending addon request identity changed before completion"
            }
            return true
        }
        if (pendingAddonRequests.size >= MAXIMUM_PENDING_ADDON_REQUESTS) {
            return resume(request, HostResponse.Failure(HostFailureKind.UNAVAILABLE, "Addon pending request limit was reached"))
        }
        val submitted =
            addonRequestPort.submit(
                prepared
                    ?: ProgramAddonRequest(
                        request.identity,
                        request.capability,
                        request.operation,
                        request.arguments,
                        request.scope,
                    ),
            )
        if (!submitted) return resume(request, HostResponse.Failure(HostFailureKind.UNAVAILABLE, "Addon request was not accepted"))
        pendingAddonRequests[request.identity] = PendingAddonRequest(activeSession, request, request.scope)
        return true
    }

    private fun deferTimerRequest(
        activeSession: ProgramVmSession,
        request: VmHostRequest,
        requestTick: Long,
    ): Boolean {
        val duration = (request.arguments.singleOrNull() as? VmValue.I32)?.value
        if (duration == null || duration < 0) {
            return resume(request, HostResponse.Failure(HostFailureKind.OTHER, "Invalid timer sleep request"))
        }
        val existing = pendingTimerRequests[request.identity]
        if (existing != null) {
            check(existing.session === activeSession && existing.request == request) {
                "pending timer request identity changed before completion"
            }
            return true
        }
        if (pendingTimerRequests.size >= MAXIMUM_PENDING_TIMER_REQUESTS) {
            return resume(request, HostResponse.Failure(HostFailureKind.UNAVAILABLE, "Timer pending request limit was reached"))
        }
        val delay = maxOf(1L, duration.toLong())
        pendingTimerRequests[request.identity] =
            PendingTimerRequest(activeSession, request, requestTick.saturatingAdd(delay), request.scope)
        return true
    }

    private fun completeDueTimers(
        activeSession: ProgramVmSession,
        worldTick: Long,
    ) {
        val due =
            pendingTimerRequests.values
                .asSequence()
                .filter { it.session === activeSession && it.wakeTick <= worldTick }
                .sortedWith(compareBy({ it.request.taskId }, { it.request.id }))
                .toList()
        for (pending in due) {
            pendingTimerRequests.remove(pending.request.identity)
            if (!resume(pending.request, HostResponse.UnitSuccess)) return
        }
    }

    private fun Long.saturatingAdd(value: Long): Long = if (this > Long.MAX_VALUE - value) Long.MAX_VALUE else this + value

    private data class PendingRedstoneCommit(
        val session: ProgramVmSession,
        val packed: Int,
        val requests: List<VmHostRequest>,
    )

    private data class PendingSoundCommit(
        val session: ProgramVmSession,
        val requests: List<VmHostRequest>,
    )

    private data class HostCharge(
        val epoch: Long,
        val programId: Long,
        val identity: ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity,
    )

    private data class PendingAddonRequest(
        val session: ProgramVmSession,
        val request: VmHostRequest,
        val programId: Long,
    )

    private data class PendingTimerRequest(
        val session: ProgramVmSession,
        val request: VmHostRequest,
        val wakeTick: Long,
        val programId: Long,
    )
}

internal class GrantedResourceBudgets(
    initialGuestUnits: Long = 0,
    initialMaintenanceUnits: Long = 0,
    initialSaturated: Boolean = false,
) {
    private var guestUnits = initialGuestUnits
    private var maintenanceUnits = initialMaintenanceUnits
    private var saturated = initialSaturated

    init {
        require(initialGuestUnits >= 0) { "initial Guest budget must not be negative" }
        require(initialMaintenanceUnits >= 0) { "initial maintenance budget must not be negative" }
    }

    fun grant(
        guest: Int,
        maintenance: Int,
    ) {
        guestUnits = add(guestUnits, guest)
        maintenanceUnits = add(maintenanceUnits, maintenance)
    }

    fun reset() {
        guestUnits = 0
        maintenanceUnits = 0
        saturated = false
    }

    fun restore(snapshot: GrantedResourceBudgetSnapshot) {
        require(snapshot.guestUnits >= 0 && snapshot.maintenanceUnits >= 0)
        guestUnits = snapshot.guestUnits
        maintenanceUnits = snapshot.maintenanceUnits
        saturated = snapshot.saturated
    }

    fun snapshot(): GrantedResourceBudgetSnapshot = GrantedResourceBudgetSnapshot(guestUnits, maintenanceUnits, saturated)

    private fun add(
        current: Long,
        granted: Int,
    ): Long {
        require(granted >= 0) { "granted resource budget must not be negative" }
        if (current > Long.MAX_VALUE - granted) {
            saturated = true
            return Long.MAX_VALUE
        }
        return current + granted
    }
}

internal data class GrantedResourceBudgetSnapshot(
    val guestUnits: Long,
    val maintenanceUnits: Long,
    val saturated: Boolean,
)

private fun VmResourceSnapshot.toProgramSnapshot(
    state: ProgramRuntimeState,
    configuredBudget: ProgramTickBudget,
    granted: GrantedResourceBudgetSnapshot?,
): ProgramResourceSnapshot.Available =
    ProgramResourceSnapshot.Available(
        state = state,
        configuredBudget = configuredBudget,
        grantedGuestUnits = granted?.guestUnits,
        grantedMaintenanceUnits = granted?.maintenanceUnits,
        fixedGuestUnits = fixedGuestUnits,
        dynamicGuestUnits = dynamicGuestUnits,
        maintenanceUnits = maintenanceUnits,
        enteredBlocks = enteredBlocks,
        executedInstructions = executedInstructions,
        heapCapacityBytes = heapCapacityBytes,
        heapUsedBytes = heapUsedBytes,
        liveObjects = liveObjects,
        mutableExecutionResidentBytes = mutableExecutionResidentBytes,
        filesystemLogicalBytes = filesystemLogicalBytes,
        filesystemLogicalCapacityBytes = filesystemLogicalCapacityBytes,
        filesystemNodes = filesystemNodes,
        filesystemNodeCapacity = filesystemNodeCapacity,
        countersSaturated = countersSaturated || granted?.saturated == true,
        taskCapacity = taskCapacity,
        liveTasks = liveTasks,
        runnableTasks = runnableTasks,
        suspendedTasks = suspendedTasks,
        completedTasks = completedTasks,
    )
