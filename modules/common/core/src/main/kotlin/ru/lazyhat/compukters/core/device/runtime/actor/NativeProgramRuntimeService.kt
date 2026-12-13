/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.core.device.runtime.actor

import ru.lazyhat.compukters.api.addon.ProgramAddonAction
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.core.device.runtime.compiler.CompilerCompletionRouter
import ru.lazyhat.compukters.core.device.runtime.program.ProgramRuntimeHost
import ru.lazyhat.compukters.core.device.runtime.program.ProgramRuntimeState
import ru.lazyhat.compukters.core.device.runtime.program.ProgramTickBudget
import ru.lazyhat.compukters.core.device.runtime.program.ProgramWorldRequest
import ru.lazyhat.compukters.core.device.runtime.program.ProgramWorldResult
import ru.lazyhat.compukters.core.network.WiredNetworkHost
import ru.lazyhat.compukters.lang.runtime.fs.VmSystemImage
import ru.lazyhat.compukters.lang.runtime.fs.WorldFileSystemStore
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleet
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetClockPacket
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetClockTransport
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetConfig
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetEvent
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetNetwork
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetNetworkTransport
import ru.lazyhat.compukters.lang.runtime.vm.FleetExecutionMode
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetworkPort
import ru.lazyhat.compukters.lang.runtime.vm.VmOutcome
import ru.lazyhat.compukters.lang.runtime.vm.VmRuntime
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit

/** Server-owner adapter. Rust alone schedules Guest work; the owner publishes one clock per tick. */
class NativeProgramRuntimeService(
    private val config: VmActorSchedulerConfig = VmActorSchedulerConfig(),
    private val perComputerEntitlement: Int = DEFAULT_INSTRUCTIONS_PER_COMPUTER_PER_TICK,
    private val safeInstructionCapacity: Long? = null,
    private val capacityGovernor: VmCapacityGovernor = VmCapacityGovernor(),
    onResultsReady: () -> Unit = {},
    private val tickBudget: ProgramTickBudget = ProgramTickBudget(),
    private val nanoTime: () -> Long = System::nanoTime,
) : ProgramRuntimeService() {
    override val supportsCommandOnlyPump: Boolean get() = true

    // One bounded pass over the configured outbox capacity, independently of result delivery.
    private val maximumCommandAttempts = Math.multiplyExact(config.resultCapacityPerWorker, config.workerCount)
    private val owner = Thread.currentThread()
    private val registered = mutableMapOf<VmActorEndpoint, Registration>()
    private val memberBuffer = ArrayList<Frame>()
    private var frameCount = 0
    private val waiting = ArrayDeque<Frame>()
    private var network: ExperimentalFleetNetwork? = null
    private var networkDirty = false
    private val switches = mutableMapOf<Long, Switch>()

    private class Switch(
        val lamps: (Int, Int) -> Unit,
        var links: Int = 0,
    )

    private val clockPacket = ExperimentalFleetClockPacket(config.maximumActors)
    private val gates = ArrayDeque<Frame>()
    private var publication: MutableList<Frame>? = null
    private var deadline = 0L

    // Explicit pool limits are reserved for calibration and transport tests.
    private val computerLimit =
        if (safeInstructionCapacity == null) capacityGovernor.computerLimit(perComputerEntitlement) else perComputerEntitlement
    private var collecting: MutableList<Frame>? = null
    private var latestTick = -1L
    private var closed = false
    private var closing: CompletableFuture<Void>? = null

    // Observational accounting only. Native frame credit remains the sole execution authority.
    private var requested = 0L
    private var reserved = 0L
    private var runnable = 0
    private var throttled = 0
    private var waitingComputers = 0
    private var worldTotal = 0L
    private var rejectedInputs = 0L
    private var saturated = false
    private var lastPumpEvents = 0
    private var lastPumpNanos = 0L
    private val fleet: ExperimentalFleet
    private val runtime: NativeFleetActorRuntimeService

    init {
        require(perComputerEntitlement > 0)
        require(safeInstructionCapacity != null || capacityGovernor.fuelPerComputer >= tickBudget.guestBudgetPerAdvance)
        require(safeInstructionCapacity == null || safeInstructionCapacity >= 0)
        val fleetConfig =
            ExperimentalFleetConfig(
                config.workerCount,
                config.mailboxCapacity,
                maximumCommandAttempts,
                tickBudget.guestBudgetPerAdvance,
                tickBudget.maintenanceBudgetPerAdvance,
                tickBudget.hostRequestsPerTick,
                tickBudget.maximumAdvancesPerTick,
                NativeFleetCommandRequests.INSPECTION,
                executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES,
            )
        fleet = VmRuntime.openExperimentalFleet(fleetConfig)
        runtime =
            try {
                require(fleet is ExperimentalFleetClockTransport) { "native fleet clock v1 is required" }
                NativeFleetActorRuntimeService(
                    fleet,
                    config.maximumActors,
                    maximumCommandAttempts,
                    config.mailboxCapacity,
                    ::checkOwner,
                    onResultsReady,
                    ::externalEvent,
                    nanoTime,
                    onActorClosing = ::actorClosing,
                )
            } catch (failure: Throwable) {
                fleet.close()
                throw failure
            }
    }

    internal override val carrierRuntime =
        object : ActorRuntimeService {
            override val redstoneInputCapacity: Int get() = runtime.redstoneInputCapacity
            override val currentFrameTick: Long get() = latestTick

            override fun request(
                endpoint: VmActorEndpoint,
                command: (ProgramRuntimeRequestId) -> ProgramRuntimeActorCommand,
            ) = this@NativeProgramRuntimeService.request(endpoint, command)

            override fun submitHostCompletions(
                endpoint: VmActorEndpoint,
                completions: List<ProgramRuntimeHostCompletion>,
            ) = runtime.submitHostCompletions(endpoint, completions)

            override fun submitRedstoneInput(
                endpoint: VmActorEndpoint,
                packet: Int,
            ): Boolean {
                checkOwner()
                if (closed) return false
                return runtime.submitRedstoneInput(endpoint, packet)
            }

            override fun submitFrame(
                endpoint: VmActorEndpoint,
                worldTick: Long,
                effects: List<ProgramRuntimeActorEffect>,
                observer: ProgramRuntimeActorObserver,
            ): VmActorSubmission {
                checkOwner()
                require(worldTick >= 0)
                require(effects.all { it is ProgramRuntimeActorEffect.RedstoneInput || it is ProgramRuntimeActorEffect.CompleteAddons })
                if (closed) return VmActorSubmission.CLOSED
                if (!observer.requiresFrameReceipt && collecting != null && worldTick != latestTick) return VmActorSubmission.PERMIT_PENDING
                val registration = registered[endpoint] ?: return VmActorSubmission.STALE_ENDPOINT
                if (registration.pending || worldTick <= registration.lastSubmittedTick ||
                    (registration.receiptTick != null && registration.observerSource !== observer)
                ) {
                    return VmActorSubmission.PERMIT_PENDING
                }
                val bound = observer(endpoint, observer)
                val result = runtime.prepareClockFrame(endpoint, worldTick, effects, bound)
                if (result != VmActorSubmission.ACCEPTED) return result
                registration.lastSubmittedTick = worldTick
                val machine = checkNotNull(runtime.clockMachine(endpoint))
                val previous = registration.frame
                val frame =
                    if (previous != null && previous.machine == machine && previous.observer === bound) {
                        previous
                    } else {
                        Frame(endpoint, machine, bound, registration).also { registration.frame = it }
                    }
                frame.hasEffects = effects.isNotEmpty()
                frame.tick = worldTick
                if (bound.requiresFrameReceipt) registration.receiptTick = worldTick
                registration.pending = true
                frameCount++
                val collecting = collecting
                if (collecting == null) waiting.addLast(frame) else collecting.add(frame)
                return VmActorSubmission.ACCEPTED
            }

            override fun recordHostContinuationDelay(delayTicks: Long) = runtime.recordHostContinuationDelay(delayTicks)

            override fun recordCoalescedRedstoneInput() = runtime.recordCoalescedRedstoneInput()
        }

    override fun attachStandalone(
        endpoint: VmActorEndpoint,
        tickBudget: ProgramTickBudget,
    ): ProgramRuntimeActorLease? {
        checkOwner()
        require(tickBudget == this.tickBudget) { "native fleet requires uniform tick quotas" }
        check(!closed)
        val host = ProgramRuntimeHost(tickBudget)
        val lease = runtime.attach(endpoint, host) ?: return null.also { host.close() }
        registered[endpoint] = Registration(lease)
        return lease
    }

    override fun attachBootable(
        endpoint: VmActorEndpoint,
        store: WorldFileSystemStore,
        systemImage: VmSystemImage,
        tickBudget: ProgramTickBudget,
        compilerRouter: CompilerCompletionRouter?,
        initialRedstoneOutput: Int,
        addonHost: ProgramAddonHost?,
    ): ProgramRuntimeActorLease? {
        checkOwner()
        require(tickBudget == this.tickBudget) { "native fleet requires uniform tick quotas" }
        check(!closed)
        val lease =
            runtime.attachBootable(endpoint, store, systemImage, tickBudget, initialRedstoneOutput, addonHost, compilerRouter)
                ?: return null
        val cable = addonHost as? WiredNetworkHost
        val address =
            if (cable == null) {
                0L
            } else {
                val digest = MessageDigest.getInstance("SHA-256").digest(endpoint.computerId.toByteArray())
                ByteBuffer.wrap(digest).long
            }
        registered[endpoint] = Registration(lease, cable, address)
        return lease
    }

    override fun request(
        endpoint: VmActorEndpoint,
        command: (ProgramRuntimeRequestId) -> ProgramRuntimeActorCommand,
    ): CompletableFuture<ProgramRuntimeActorReply> {
        checkOwner()
        var input = false
        val future =
            runtime.request(endpoint) { id ->
                command(id).also {
                    input = it is ProgramRuntimeActorCommand.SendTerminalKey || it is ProgramRuntimeActorCommand.SendTerminalText
                }
            }
        // The source is never exposed: cancellation cannot move observation updates off the owner.
        return future.handle { reply, failure ->
            checkOwner()
            if (failure != null) {
                if (input) rejectedInputs = add(rejectedInputs, 1)
                throw CompletionException(failure)
            }
            registered[endpoint]?.state = reply.state
            if (input && (reply.value as? ProgramRuntimeActorValue.Accepted)?.accepted == false) rejectedInputs = add(rejectedInputs, 1)
            reply
        }
    }

    override fun beginCapacityFrame(worldTick: Long) {
        checkOwner()
        require(worldTick >= 0 && worldTick > latestTick)
        check(collecting == null) { "previous capacity frame has not been flushed" }
        // The rejected publication never installed credit. Expire it before
        // opening the next game tick; older membership cannot authorize a paused block.
        publication?.let { pending ->
            publication = null
            for (frame in pending.toList()) {
                if (finishFrame(frame) && frame.observer.requiresFrameReceipt) {
                    runtime.expireUnpublishedFrame(frame.endpoint, latestTick)
                }
            }
        }
        latestTick = worldTick
        memberBuffer.clear()
        while (waiting.isNotEmpty()) {
            val frame = waiting.removeFirst()
            if (frame.observer.requiresFrameReceipt || frame.tick == worldTick) memberBuffer.add(frame) else finishFrame(frame)
        }
        collecting = memberBuffer
    }

    override fun flushCapacityFrame() {
        checkOwner()
        val frame = collecting ?: return
        collecting = null
        advanceNetwork()
        deadline = nanoTime() + 50_000_000L
        frame.sort()
        publication = frame
        publishFrame()
    }

    // Idle shells still own an interface. Sample all attached machines once per world tick,
    // independently of CPU demand, clock retries and the number of registered dimensions.
    private fun advanceNetwork() {
        var active = false
        for ((endpoint, registration) in registered) {
            val cable = registration.cable ?: continue
            val machine = runtime.clockMachine(endpoint)
            val wires = if (machine == null) emptyList() else cable.interfaces()
            for (index in 0..1) {
                val previous = registration.ports[index]
                val wire = wires.getOrNull(index)
                if (machine == null || (index == 1 && wire == null)) {
                    if (previous != null) {
                        registration.ports[index] = null
                        networkDirty = true
                    }
                    continue
                }
                active = true
                val segment = wire?.segment ?: (machine * 2).inv()
                val branch = wire?.branch ?: 0
                if (previous == null || previous.machine != machine || previous.segment != segment || previous.branch != branch) {
                    val address = if (index == 0) registration.address else registration.address xor Long.MIN_VALUE
                    registration.lights[index] = wire?.lights
                    registration.ports[index] = FleetNetworkPort(machine, segment, address, index = index, branch = branch)
                    networkDirty = true
                }
            }
        }
        if (!active && network == null) return
        val control = network ?: ExperimentalFleetNetwork(fleet as ExperimentalFleetNetworkTransport).also { network = it }
        if (networkDirty) {
            val ports = registered.values.flatMap { it.ports.filterNotNull() }
            val counts = ports.groupingBy { it.segment to it.address }.eachCount()
            // Isolate both conflicting interfaces rather than misdirecting traffic.
            val actual =
                ports.map {
                    if (counts.getValue(it.segment to it.address) > 1) {
                        it.copy(segment = (it.machine * 2 + it.index).inv(), branch = 0)
                    } else {
                        it
                    }
                }
            control.configure(actual)
            val previous = switches.toMap()
            switches.clear()
            for (registration in registered.values) {
                for (port in registration.ports) {
                    if (port == null || port.branch == 0 || counts[port.segment to port.address] != 1) continue
                    val lamps = registration.lights[port.index] ?: continue
                    val panel = switches.getOrPut(port.segment) { Switch(lamps) }
                    panel.links = panel.links or (1 shl (port.branch - 1))
                }
            }
            for ((key, panel) in previous) if (key !in switches) panel.lamps(0, 0)
            networkDirty = false
        }
        if (active) {
            if (switches.isEmpty()) {
                control.advance()
            } else {
                control.advanceWithActivity(switches.keys) { key, mask ->
                    val panel = switches.getValue(key)
                    panel.lamps(panel.links, mask)
                }
            }
        }
    }

    private fun publishFrame() {
        val members = publication ?: return
        clockPacket.beginRoster()
        var demand = 0
        var previousRunnable: Frame? = null
        for (frame in members) {
            val registration = frame.registration
            val runnable = registration.state == ProgramRuntimeState.Running || registration.needsFrame || frame.hasEffects
            if (runnable) {
                require(previousRunnable?.endpoint?.computerId != frame.endpoint.computerId) { "duplicate computer in fleet tick" }
                previousRunnable = frame
                demand++
            }
            frame.gated = runtime.hasClockInputs(frame.machine)
            clockPacket.member(frame.machine, runnable, frame.observer.requiresFrameReceipt, frame.gated)
        }
        // A whole multiple of the cap gives every demanding member exactly its own credit.
        val total = demand.toLong() * computerLimit
        val capacity = safeInstructionCapacity ?: total
        val accepted =
            clockPacket.publish(
                fleet as ExperimentalFleetClockTransport,
                latestTick,
                computerLimit,
                capacity,
                if (safeInstructionCapacity == null) capacityGovernor.hostTimeBudgetNanos else Long.MAX_VALUE,
                (deadline - System.nanoTime()).coerceAtLeast(0),
                fuel = if (safeInstructionCapacity == null) capacityGovernor.fuelPerComputer else null,
            )
        if (!accepted) return
        publication = null
        runnable = demand
        waitingComputers = members.size - demand
        requested = total
        reserved = minOf(requested, capacity)
        throttled = minOf(demand.toLong(), requested - reserved).toInt()
        for (frame in members) {
            if (frame.tick != latestTick) runtime.markClockPublished(frame.machine, latestTick)
            if (frame.gated) {
                frame.tick = latestTick
                gates.addLast(frame)
            } else {
                finishFrame(frame)
            }
        }
        releaseGates(gates.size)
    }

    /** Only machines with older world effects need an ordered mailbox marker. */
    private fun releaseGates(maximum: Int) {
        repeat(minOf(maximum, gates.size)) {
            val frame = gates.removeFirst()
            if (runtime.enqueueClockReady(frame.machine, frame.tick, clockPacket)) {
                finishFrame(frame)
            } else {
                gates.addLast(frame)
            }
        }
    }

    private fun observer(
        endpoint: VmActorEndpoint,
        source: ProgramRuntimeActorObserver,
    ): ProgramRuntimeActorObserver {
        val registration = registered.getValue(endpoint)
        if (registration.observerSource !== source) {
            registration.observerSource = source
            registration.observer =
                object : ProgramRuntimeActorObserver {
                    override val requiresFrameReceipt = source.requiresFrameReceipt
                    private var failed = false

                    override fun addonAction(action: ProgramAddonAction) {
                        if (failed) return
                        if (action is ProgramAddonAction.Request) observeWorld(registration)
                        source.addonAction(action)
                    }

                    override fun worldRequest(request: ProgramWorldRequest): ProgramWorldResult? {
                        if (failed) return null
                        observeWorld(registration)
                        return source.worldRequest(request)
                    }

                    override fun updated(observation: ProgramRuntimeActorObservation) {
                        if (failed) return
                        if (registration.receiptTick?.let { observation.worldTick >= it } == true) registration.receiptTick = null
                        registration.state = observation.state
                        registration.needsFrame = observation.needsFrame
                        source.updated(observation)
                    }

                    override fun failed(failure: Throwable) {
                        if (failed) return
                        failed = true
                        source.failed(failure)
                    }
                }
        }
        return checkNotNull(registration.observer)
    }

    private fun observeWorld(registration: Registration) {
        if (registration.worldObservedTick != latestTick) {
            registration.worldObservedTick = latestTick
            worldTotal = add(worldTotal, 1)
        }
    }

    private fun finishFrame(frame: Frame): Boolean {
        if (!frame.registration.pending || frame.registration.frame !== frame) return false
        frame.registration.pending = false
        frameCount--
        return true
    }

    private fun actorClosing(endpoint: VmActorEndpoint) {
        if (registered[endpoint]?.cable != null) networkDirty = true
        clockPacket.invalidateRoster()
        val failure = CancellationException("native actor fenced")
        registered[endpoint]?.frame?.takeIf(::finishFrame)?.let { frame ->
            collecting?.remove(frame)
            waiting.remove(frame)
            publication?.remove(frame)
            gates.remove(frame)
            frame.observer.failed(failure)
        }
        if (!runtime.contains(endpoint)) {
            registered.remove(endpoint)
        } else {
            registered[endpoint]?.apply {
                receiptTick = null
                state = ProgramRuntimeState.Idle
            }
        }
    }

    private fun externalEvent(
        endpoint: VmActorEndpoint,
        event: ExperimentalFleetEvent,
    ) {
        if (event is ExperimentalFleetEvent.Outcome && event.outcome is VmOutcome.HostRequestBatch) {
            // All advertised capabilities must have a carrier route; fail only the offending actor.
            registered[endpoint]?.lease?.closeAsync()
        }
    }

    override fun pump(
        maximumEvents: Int,
        deadlineNanos: Long,
    ): Int {
        checkOwner()
        require(maximumEvents >= 0)
        val started = nanoTime()
        if (deadlineNanos == Long.MAX_VALUE || nanoTime() < deadlineNanos) {
            releaseGates(maximumCommandAttempts)
            publishFrame()
        }
        val events = runtime.pump(maximumEvents, maximumCommandAttempts, deadlineNanos)
        lastPumpEvents = events
        lastPumpNanos = (nanoTime() - started).coerceAtLeast(0)
        return events
    }

    override fun setWorkerTimeMicros(micros: Int) {
        checkOwner()
        check(!closed)
        capacityGovernor.setWorkerTimeMicros(micros)
    }

    override fun calibratedCapacity(): Long = capacityGovernor.calibratedCapacity

    override fun capacityFallbackReason(): String? = capacityGovernor.fallbackReason

    override fun acceptCapacityCalibration(measurement: VmCapacityCalibration) {
        checkOwner()
        capacityGovernor.calibrated(measurement)
    }

    override fun rejectCapacityCalibration(reason: String) {
        checkOwner()
        capacityGovernor.calibrationFailed(reason)
    }

    override fun runtimeMetrics(): ProgramRuntimeActorMetrics {
        checkOwner()
        if (!closed) clockPacket.readUsage(fleet as ExperimentalFleetClockTransport)
        return ProgramRuntimeActorMetrics(
            pendingRequests = runtime.pendingRequestCount + frameCount,
            deferredWorldRequests = null,
            totalDeferredWorldRequests = worldTotal,
            hostContinuationSamples = runtime.hostContinuationSamples,
            totalHostContinuationDelayTicks = runtime.totalHostContinuationDelayTicks,
            maximumHostContinuationDelayTicks = runtime.maximumHostContinuationDelayTicks,
            rejectedInputRequests = rejectedInputs,
            coalescedRedstoneInputs = runtime.coalescedRedstoneInputs,
            lastPumpEvents = lastPumpEvents,
            lastPumpNanos = lastPumpNanos,
            calibratedInstructionCapacity = calibratedCapacity(),
            instructionsPerComputer = computerLimit,
            workerCount = config.workerCount,
            workerTimeMicros = (capacityGovernor.hostTimeBudgetNanos / 1_000L).toInt(),
            configuredTimeMicros = (capacityGovernor.configuredTimeNanos / 1_000L).toInt(),
            fuelPerComputer = if (safeInstructionCapacity == null) capacityGovernor.fuelPerComputer else 0,
            fuelConsumedTotal = clockPacket.fuelConsumed,
            fuelExhaustionsTotal = clockPacket.fuelExhaustions,
            workerTimeExhaustionsTotal = clockPacket.timeExhaustions,
            measuredCapacityWorkers = capacityGovernor.measuredWorkers,
            capacityFallbackReason = capacityFallbackReason(),
            runnableComputersLastFrame = runnable,
            waitingComputersLastFrame = waitingComputers,
            throttledComputersLastFrame = throttled,
            requestedInstructionsLastFrame = requested,
            reservedInstructionsLastFrame = reserved,
            missedInstructionsLastFrame = requested - reserved,
            retiredInstructionsTotal = clockPacket.retired,
            unusedReservationsTotal = clockPacket.unused,
            countersSaturated = saturated,
            nativeActors = registered.size,
            nativeMaximumActors = config.maximumActors,
        )
    }

    override fun close() {
        checkOwner()
        if (!closed) {
            closed = true
            val closes = registered.values.toList().map { it.lease.closeAsync() }
            // Fencing is synchronous; native detach/close and waiter shutdown finish independently.
            // A timeout must not abandon the final fleet owner or make a second close ineffective.
            val stopped = runtime.closeAsync()
            closing = CompletableFuture.allOf(*closes.toTypedArray(), stopped).whenComplete { _, _ -> fleet.close() }
        }
        closing?.get(config.shutdownTimeoutMillis, TimeUnit.MILLISECONDS)
    }

    private fun checkOwner() = check(Thread.currentThread() === owner) { "native server runtime requires its owner thread" }

    private fun add(
        value: Long,
        delta: Long,
    ): Long {
        require(delta >= 0)
        if (delta > Long.MAX_VALUE - value) {
            saturated = true
            return Long.MAX_VALUE
        }
        return value + delta
    }

    companion object {
        const val DEFAULT_INSTRUCTIONS_PER_COMPUTER_PER_TICK = 131_072
    }

    private class Registration(
        val lease: ProgramRuntimeActorLease,
        val cable: WiredNetworkHost? = null,
        val address: Long = 0,
        var state: ProgramRuntimeState = ProgramRuntimeState.Idle,
        var lastSubmittedTick: Long = -1,
    ) {
        val ports = arrayOfNulls<FleetNetworkPort>(2)
        val lights = arrayOfNulls<(Int, Int) -> Unit>(2)
        var frame: Frame? = null
        var pending = false
        var receiptTick: Long? = null
        var observerSource: ProgramRuntimeActorObserver? = null
        var observer: ProgramRuntimeActorObserver? = null
        var needsFrame = false
        var worldObservedTick = -1L
    }

    private class Frame(
        val endpoint: VmActorEndpoint,
        val machine: Long,
        val observer: ProgramRuntimeActorObserver,
        val registration: Registration,
    ) : Comparable<Frame> {
        override fun compareTo(other: Frame): Int {
            val left = endpoint.computerId
            val right = other.endpoint.computerId
            val high = java.lang.Long.compareUnsigned(left.highBits, right.highBits)
            return if (high == 0) java.lang.Long.compareUnsigned(left.lowBits, right.lowBits) else high
        }

        var hasEffects = false
        var tick = -1L
        var gated = false
    }
}
