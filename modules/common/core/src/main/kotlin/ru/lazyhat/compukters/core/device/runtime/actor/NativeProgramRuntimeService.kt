/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.core.device.runtime.actor

import ru.lazyhat.compukters.api.addon.ProgramAddonAction
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.core.device.runtime.compiler.CompilerCompletionRouter
import ru.lazyhat.compukters.core.device.runtime.program.BootStorage
import ru.lazyhat.compukters.core.device.runtime.program.ProgramResourceSnapshot
import ru.lazyhat.compukters.core.device.runtime.program.ProgramRuntimeHost
import ru.lazyhat.compukters.core.device.runtime.program.ProgramRuntimeState
import ru.lazyhat.compukters.core.device.runtime.program.ProgramTickBudget
import ru.lazyhat.compukters.core.device.runtime.program.ProgramWorldRequest
import ru.lazyhat.compukters.core.device.runtime.program.ProgramWorldResult
import ru.lazyhat.compukters.core.network.PortTraffic
import ru.lazyhat.compukters.core.network.WiredAttachment
import ru.lazyhat.compukters.core.network.WiredFabric
import ru.lazyhat.compukters.core.network.WiredNetworkHost
import ru.lazyhat.compukters.lang.runtime.fs.VmSystemImage
import ru.lazyhat.compukters.lang.runtime.fs.WorldFileSystemStore
import ru.lazyhat.compukters.lang.runtime.vm.Fleet
import ru.lazyhat.compukters.lang.runtime.vm.FleetClockPacket
import ru.lazyhat.compukters.lang.runtime.vm.FleetClockTransport
import ru.lazyhat.compukters.lang.runtime.vm.FleetConfig
import ru.lazyhat.compukters.lang.runtime.vm.FleetEvent
import ru.lazyhat.compukters.lang.runtime.vm.FleetExecutionMode
import ru.lazyhat.compukters.lang.runtime.vm.FleetInterfaces
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetwork
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetworkPort
import ru.lazyhat.compukters.lang.runtime.vm.FleetNetworkTransport
import ru.lazyhat.compukters.lang.runtime.vm.RadioPosition
import ru.lazyhat.compukters.lang.runtime.vm.VmGuestRam
import ru.lazyhat.compukters.lang.runtime.vm.VmOutcome
import ru.lazyhat.compukters.lang.runtime.vm.VmRuntime
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit

/** Captured once on the owner thread. Replacing hardware requires a new registration. */
class ComputerBootProfile(
    val ram: VmGuestRam = VmGuestRam.DEFAULT,
    val cpu: CpuProfile? = null,
    val interfaceMask: Int = FleetInterfaces.CLASSIC,
    val storage: BootStorage? = null,
) {
    companion object {
        val DEFAULT = ComputerBootProfile()
    }
}

/** Server-owner adapter. Rust alone schedules Guest work; the owner publishes one clock per tick. */
class NativeProgramRuntimeService(
    private val config: VmActorSchedulerConfig = VmActorSchedulerConfig(),
    private val perComputerEntitlement: Int = DEFAULT_INSTRUCTIONS_PER_COMPUTER_PER_TICK,
    private val safeInstructionCapacity: Long? = null,
    private val capacityGovernor: VmCapacityGovernor = VmCapacityGovernor(),
    onResultsReady: () -> Unit = {},
    private val tickBudget: ProgramTickBudget = DEFAULT_FLEET_BUDGET,
    private val hardwareFor: ((VmActorEndpoint) -> ComputerBootProfile)? = null,
    profiledFleet: Boolean = hardwareFor != null,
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
    private var network: FleetNetwork? = null
    private var networkDirty = false
    private val movedRadios = mutableMapOf<Long, RadioPosition>()
    private val radioWorlds = mutableMapOf<Long, WiredFabric>()
    private val switches = mutableMapOf<Long, Switch>()

    private class Switch(
        val fabric: WiredFabric,
        var links: Int = 0,
    ) {
        val indicators = mutableListOf<Pair<Int, (Int) -> Unit>>()
        private var lowest: ULong? = null
        private var reverse = false

        fun direct(
            address: ULong,
            start: Boolean,
        ) {
            if (lowest == null || address < lowest!!) {
                lowest = address
                reverse = !start
            }
        }

        fun traffic(
            segment: Long,
            socket: Int,
            word: Long,
        ) {
            val t = PortTraffic.decode(word)
            fabric.traffic(segment, socket, if (reverse) t.copy(received = t.sent, sent = t.received) else t)
        }

        private var previous = -1
        private var recent = 0
        private var older = 0

        fun update(
            segment: Long,
            mask: Int,
        ) {
            val traffic = mask or recent or older
            older = recent
            recent = mask
            if (previous == traffic) return
            previous = traffic
            fabric.lights(segment, links, traffic)
            for ((bit, indicator) in indicators) indicator(if (traffic and bit == 0) 1 else 2)
        }
    }

    private var cpuSampler: FleetCpuSampler? = null
    private val clockPacket = FleetClockPacket(config.maximumActors)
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
    private val fleet: Fleet
    private val runtime: NativeFleetActorRuntimeService

    init {
        require(perComputerEntitlement > 0)
        require(!profiledFleet || safeInstructionCapacity == null) { "CPU profiles require metered frames" }
        require(safeInstructionCapacity != null || capacityGovernor.fuelPerComputer >= tickBudget.guestBudgetPerAdvance)
        require(safeInstructionCapacity == null || safeInstructionCapacity >= 0)
        val fleetConfig =
            FleetConfig(
                config.workerCount,
                config.mailboxCapacity,
                maximumCommandAttempts,
                if (!profiledFleet) tickBudget.guestBudgetPerAdvance else minOf(512, tickBudget.guestBudgetPerAdvance),
                tickBudget.maintenanceBudgetPerAdvance,
                tickBudget.hostRequestsPerTick,
                if (!profiledFleet) tickBudget.maximumAdvancesPerTick else minOf(128, tickBudget.maximumAdvancesPerTick),
                NativeFleetCommandRequests.INSPECTION,
                executionMode = FleetExecutionMode.AUTONOMOUS_FRAMES,
            )
        fleet = VmRuntime.openFleet(fleetConfig)
        runtime =
            try {
                require(fleet is FleetClockTransport) { "native fleet clock v2 is required" }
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

    private fun bootCpu(profile: CpuProfile?): FleetCpu? {
        if (profile == null) return null
        if (profile.onSample != null && cpuSampler == null) cpuSampler = FleetCpuSampler(config.maximumActors)
        return FleetCpu(profile)
    }

    override fun attachStandalone(
        endpoint: VmActorEndpoint,
        tickBudget: ProgramTickBudget,
    ): ProgramRuntimeActorLease? {
        checkOwner()
        require(tickBudget == this.tickBudget) { "native fleet requires uniform tick quotas" }
        check(!closed)
        val hardware = hardwareFor?.invoke(endpoint) ?: ComputerBootProfile.DEFAULT
        val cpu = bootCpu(hardware.cpu)
        val host = ProgramRuntimeHost(tickBudget, hardware.ram)
        val lease = runtime.attach(endpoint, host) ?: return null.also { host.close() }
        registered[endpoint] = Registration(lease, cpu, hardware.ram)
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
        installed: ComputerBootProfile?,
    ): ProgramRuntimeActorLease? {
        checkOwner()
        require(tickBudget == this.tickBudget) { "native fleet requires uniform tick quotas" }
        check(!closed)
        val hardware = installed ?: hardwareFor?.invoke(endpoint) ?: ComputerBootProfile.DEFAULT
        val cpu = bootCpu(hardware.cpu)
        val lease =
            runtime.attachBootable(
                endpoint,
                store,
                systemImage,
                tickBudget,
                initialRedstoneOutput,
                addonHost,
                compilerRouter,
                hardware.ram,
                hardware.storage,
            )
                ?: return null
        val cable = addonHost as? WiredNetworkHost
        val address =
            if (cable == null) {
                0L
            } else {
                val digest = MessageDigest.getInstance("SHA-256").digest(endpoint.computerId.toByteArray())
                ByteBuffer.wrap(digest).long
            }
        registered[endpoint] = Registration(lease, cpu, hardware.ram, cable, address, hardware.interfaceMask)
        return lease
    }

    override fun request(
        endpoint: VmActorEndpoint,
        command: (ProgramRuntimeRequestId) -> ProgramRuntimeActorCommand,
    ): CompletableFuture<ProgramRuntimeActorReply> {
        checkOwner()
        var input = false
        var granted: Long? = null
        val future =
            runtime.request(endpoint) { id ->
                command(id).also {
                    // Capture at submission. Later clock publications can precede delivery of this reply.
                    if (it is ProgramRuntimeActorCommand.ResourceSnapshot && safeInstructionCapacity == null) {
                        granted = registered[endpoint]?.grantedFuel
                    }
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
            val registration = registered[endpoint]
            registration?.state = reply.state
            if (input && (reply.value as? ProgramRuntimeActorValue.Accepted)?.accepted == false) rejectedInputs = add(rejectedInputs, 1)
            val snapshot = (reply.value as? ProgramRuntimeActorValue.ResourceSnapshotValue)?.snapshot
            if (registration != null && snapshot is ProgramResourceSnapshot.Available) {
                val measured =
                    snapshot.copy(
                        grantedGuestUnits = granted,
                        countersSaturated = snapshot.countersSaturated || granted == Long.MAX_VALUE,
                        // Native snapshots sum process heap ceilings, but all heaps share this RAM.
                        heapCapacityBytes = registration.ram.bytes.toLong(),
                    )
                reply.copy(value = ProgramRuntimeActorValue.ResourceSnapshotValue(measured))
            } else {
                reply
            }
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
        val sampler = cpuSampler
        if (sampler != null && sampler.begin(worldTick)) {
            for ((endpoint, registration) in registered) {
                val cpu = registration.cpu ?: continue
                sampler.include(cpu, runtime.clockMachine(endpoint))
            }
            sampler.read(fleet as FleetClockTransport)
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
        publishFrame(firstAttempt = true)
    }

    // Idle shells still own an interface. Sample all attached machines once per world tick,
    // independently of CPU demand, clock retries and the number of registered dimensions.
    private fun advanceNetwork() {
        movedRadios.clear()
        var active = false
        for ((endpoint, registration) in registered) {
            val cable = registration.cable ?: continue
            val machine = runtime.clockMachine(endpoint)
            val trunks = cable.fabric.revision
            if (registration.trunkRevision != trunks) {
                networkDirty = true
                registration.trunkRevision = trunks
            }
            val radio = if (machine == null || registration.radios.isEmpty()) null else cable.radio
            for (index in registration.radios) {
                val port = registration.ports[index]
                if (machine != null && radio != null) {
                    if (port == null || port.machine != machine || port.segment != radio.world) {
                        registration.ports[index] =
                            FleetNetworkPort(
                                machine,
                                radio.world,
                                registration.mac(index),
                                directional = true,
                                index = index,
                                radio = radio,
                            )
                        networkDirty = true
                    } else if (port.radio != radio) {
                        movedRadios[machine] = radio
                        registration.ports[index] = port.copy(radio = radio)
                    }
                } else if (port != null) {
                    // An unloaded construction must not leave a transmitter at its last known position.
                    registration.ports[index] = null
                    networkDirty = true
                }
            }
            val revision = cable.interfaceRevision()
            if (registration.networkRevision == revision && registration.networkMachine == machine) {
                if (machine != null) active = true
                continue
            }
            registration.networkRevision = revision
            registration.networkMachine = machine
            networkDirty = true
            val wires = if (machine == null) emptyList() else cable.interfaces()
            for (socket in registration.sockets) {
                val index = FleetInterfaces.ethernet(socket)
                val previous = registration.ports[index]
                val wire = wires.getOrNull(socket)
                val old = registration.wires[index]
                if (old != null && wire == null) old.indicator(0)
                registration.wires[index] = wire
                if (machine == null) {
                    if (previous != null) {
                        registration.ports[index] = null
                        networkDirty = true
                    }
                    continue
                }
                active = true
                val segment = wire?.segment ?: (machine * FleetInterfaces.COUNT + index).inv()
                val branch = wire?.branch ?: 0
                if (previous == null || previous.machine != machine || previous.segment != segment || previous.branch != branch) {
                    val address = registration.mac(index)
                    registration.ports[index] = FleetNetworkPort(machine, segment, address, index = index, branch = branch)
                    networkDirty = true
                }
            }
        }
        if (!active && network == null) return
        val control = network ?: FleetNetwork(fleet as FleetNetworkTransport).also { network = it }
        if (networkDirty) {
            val ports = registered.values.flatMap { it.ports.filterNotNull() }
            val counts = ports.groupingBy { it.segment to it.address }.eachCount()
            // Isolate both conflicting interfaces rather than misdirecting traffic.
            val actual =
                ports.map {
                    if (counts.getValue(it.segment to it.address) > 1) {
                        it.copy(segment = (it.machine * FleetInterfaces.COUNT + it.index).inv(), branch = 0)
                    } else {
                        it
                    }
                }
            val fabrics = registered.values.mapNotNull { it.cable?.fabric }.toSet()
            // Native trunk graphs allow 8192 switches. Keep connected
            // interfaces first and leave excess trunks dark until capacity frees up.
            val segments = actual.mapNotNullTo(mutableSetOf()) { it.segment.takeIf { id -> id > 0 } }
            val trunks =
                fabrics.associateWith { fabric ->
                    fabric.trunks().filter { edge ->
                        val a = edge.first ushr 2
                        val b = edge.second ushr 2
                        val extra = (if (a in segments) 0 else 1) + (if (a == b || b in segments) 0 else 1)
                        if (segments.size + extra > 8192) {
                            false
                        } else {
                            segments.add(a)
                            segments.add(b)
                            true
                        }
                    }
                }
            control.configure(actual, trunks = trunks.values.flatten())
            radioWorlds.clear()
            for (registration in registered.values) {
                val radio = registration.ports.firstOrNull { it?.radio != null } ?: continue
                radioWorlds[radio.segment] = checkNotNull(registration.cable).fabric
            }
            val previous = switches.toMap()
            switches.clear()
            for ((fabric, edges) in trunks) {
                for (edge in edges) {
                    for (socket in listOf(edge.first, edge.second)) {
                        val panel = switches.getOrPut(socket ushr 2) { Switch(fabric) }
                        panel.links = panel.links or (1 shl (socket.toInt() and 3))
                    }
                }
            }
            for (registration in registered.values) {
                val fabric = registration.cable?.fabric ?: continue
                for (port in registration.ports) {
                    if (port == null || port.radio != null) continue
                    val wire = registration.wires[port.index] ?: continue
                    if (counts[port.segment to port.address] != 1) {
                        wire.indicator(0)
                        continue
                    }
                    val panel = switches.getOrPut(port.segment) { Switch(fabric) }
                    val bit = 1 shl (port.branch - 1).coerceAtLeast(0)
                    panel.links = panel.links or bit
                    if (port.branch == 0) panel.direct(port.address.toULong(), wire.directStart)
                    panel.indicators.add(bit to wire.indicator)
                }
            }
            for ((key, panel) in previous) {
                if (key !in switches) panel.fabric.lights(key, 0, 0)
            }
            networkDirty = false
        } else if (movedRadios.isNotEmpty()) {
            control.moveRadios(movedRadios)
        }
        if (active) {
            if (radioWorlds.isNotEmpty()) control.sampleRadio(radioWorlds)
            if (switches.isEmpty()) {
                control.advance()
            } else {
                control.advanceWithTraffic(
                    switches.keys,
                    { key, mask -> switches.getValue(key).update(key, mask) },
                    { key, socket, word -> switches.getValue(key).traffic(key, socket, word) },
                )
            }
        }
    }

    private fun publishFrame(firstAttempt: Boolean) {
        val members = publication ?: return
        val ceiling = if (safeInstructionCapacity == null) capacityGovernor.fuelPerComputer else null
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
            // Freeze credit once, including idle ticks. Owner pumps can retry a busy publication.
            if (firstAttempt) {
                val limit = ceiling ?: 0
                frame.fuel = registration.cpu?.grant(frame.machine, limit) ?: limit
            }
            clockPacket.member(
                frame.machine,
                runnable,
                frame.observer.requiresFrameReceipt,
                frame.gated,
                frame.fuel,
            )
        }
        // A whole multiple of the cap gives every demanding member exactly its own credit.
        val total = demand.toLong() * computerLimit
        val capacity = safeInstructionCapacity ?: total
        val accepted =
            clockPacket.publish(
                fleet as FleetClockTransport,
                latestTick,
                computerLimit,
                capacity,
                if (safeInstructionCapacity == null) capacityGovernor.hostTimeBudgetNanos else Long.MAX_VALUE,
                (deadline - System.nanoTime()).coerceAtLeast(0),
                fuel = ceiling,
            )
        if (!accepted) return
        publication = null
        runnable = demand
        waitingComputers = members.size - demand
        requested = total
        reserved = minOf(requested, capacity)
        throttled = minOf(demand.toLong(), requested - reserved).toInt()
        for (frame in members) {
            // Only a successful publication installs credit. Retries reuse the frozen grant.
            frame.registration.grantedFuel = add(frame.registration.grantedFuel, frame.fuel.toLong())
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
        registered[endpoint]?.let { registration ->
            registration.cpu?.detach()
            registration.grantedFuel = 0
            if (registration.cable != null) {
                registration.wires.forEach { it?.indicator?.invoke(0) }
                networkDirty = true
            }
        }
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
        event: FleetEvent,
    ) {
        if (event is FleetEvent.Outcome && event.outcome is VmOutcome.HostRequestBatch) {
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
            publishFrame(firstAttempt = false)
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
        if (!closed) clockPacket.readUsage(fleet as FleetClockTransport)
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
        val cpu: FleetCpu?,
        val ram: VmGuestRam,
        val cable: WiredNetworkHost? = null,
        private val address: Long = 0,
        mask: Int = FleetInterfaces.CLASSIC,
        var state: ProgramRuntimeState = ProgramRuntimeState.Idle,
        var lastSubmittedTick: Long = -1,
    ) {
        val sockets = (0..4).filter { mask and (1 shl FleetInterfaces.ethernet(it)) != 0 }.toIntArray()
        val radios = (0..3).map { FleetInterfaces.radio(it) }.filter { mask and (1 shl it) != 0 }.toIntArray()
        val ports = arrayOfNulls<FleetNetworkPort>(FleetInterfaces.COUNT)
        val wires = arrayOfNulls<WiredAttachment>(FleetInterfaces.COUNT)

        fun mac(index: Int): Long =
            address xor
                when (index) {
                    0 -> 0L
                    1 -> Long.MIN_VALUE
                    2 -> 0x4000000000008000L
                    else -> index.toLong() shl 48
                }

        var grantedFuel = 0L
        var trunkRevision = Long.MIN_VALUE
        var networkRevision = Long.MIN_VALUE
        var networkMachine: Long? = null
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

        var fuel = 0
        var hasEffects = false
        var tick = -1L
        var gated = false
    }
}
