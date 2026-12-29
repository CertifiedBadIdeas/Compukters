/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.lang.runtime.vm

import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path

/** Opt-in transport. Call creation and close outside the server thread. */
class JniFleetSession private constructor(
    private val bridge: JniBridge,
    @Volatile private var handle: Long,
    override val executionMode: FleetExecutionMode,
) : FleetClockTransport,
    FleetNetworkTransport {
    override val coordinatedTurns: Boolean get() = executionMode == FleetExecutionMode.COORDINATED_TURNS
    private val output = ByteArray(1_048_576)
    private val eventInput = ByteBuffer.wrap(output)
    private val written = LongArray(1)
    private val sessionBridges = mutableMapOf<Long, LowLevelVmBridge>()

    @Synchronized
    override fun adopt(
        bridge: LowLevelVmBridge,
        session: Long,
    ): Long {
        require(bridge is JniBridge) { "fleet and session must use JNI" }
        val machine = LongArray(1)
        success("attach", JniFleet.attachSession(active(), session, machine))
        sessionBridges[machine[0]] = bridge
        return machine[0]
    }

    @Synchronized
    override fun adoptWithTimers(
        bridge: LowLevelVmBridge,
        session: Long,
        tick: Long,
        timers: List<FleetTimer>,
    ): Long {
        require(bridge is JniBridge) { "fleet and session must use JNI" }
        require(tick >= 0 && timers.size <= 256)
        val packed = ByteBuffer.allocate(timers.size * 32).order(ByteOrder.LITTLE_ENDIAN)
        timers.forEach {
            packed
                .putInt(it.identity.taskId)
                .putLong(it.identity.requestId)
                .putLong(it.scope)
                .putInt(it.duration)
                .putLong(it.remaining)
        }
        val machine = LongArray(1)
        success("attach", JniFleet.attachSessionWithTimers(active(), session, tick, packed.array(), machine))
        sessionBridges[machine[0]] = bridge
        return machine[0]
    }

    @Synchronized
    override fun recover(machine: Long): FleetRestoredSession {
        val originalBridge = requireNotNull(sessionBridges[machine]) { "unknown fleet session" }
        val session = LongArray(1)
        success("restore", JniFleet.restoreSession(active(), machine, session))
        sessionBridges.remove(machine)
        return FleetRestoredSession(originalBridge, session[0])
    }

    @Synchronized
    override fun exchangeClock(
        packet: FleetClockExchange,
        length: Int,
    ): Boolean {
        require(length in 24..packet.storage.capacity())
        val status = JniFleet.clockV2(active(), packet.operation, packet.storage, length)
        if (status == 7) return false
        success("fleet clock v2", status)
        return true
    }

    @Synchronized
    override fun exchangeNetwork(
        packet: FleetNetwork,
        length: Int,
    ) {
        require(length in 72..packet.storage.capacity())
        val status = JniFleet.networkV1(active(), packet.storage, length)
        success("fleet network v1", status)
    }

    @Synchronized
    override fun submitCommands(batch: FleetCommandBatch) {
        val handle = active()
        batch.prepare()
        success("commands v1", JniFleet.commandsV1(handle, batch.transportBuffer, batch.inputLength))
    }

    /** [deadlineNanos] uses the same System.nanoTime clock as the server scheduler. */
    @Synchronized
    override fun grant(
        machine: Long,
        tick: Long,
        retirements: Int,
        deadlineNanos: Long,
    ) {
        val remainingNanos = if (deadlineNanos == Long.MAX_VALUE) -1 else (deadlineNanos - System.nanoTime()).coerceAtLeast(0)
        success("grant", JniFleet.grant(active(), machine, tick, retirements, remainingNanos))
    }

    @Synchronized
    override fun grantFrame(
        machine: Long,
        tick: Long,
        retirements: Int,
        executionNanos: Long,
        authorizedUntilNanos: Long,
    ) {
        require(machine >= 0 && tick >= 0 && retirements >= 0 && executionNanos >= 0)
        val remaining = (authorizedUntilNanos - System.nanoTime()).coerceAtLeast(0)
        success("grant frame", JniFleet.grantFrame(active(), machine, tick, retirements, executionNanos, remaining))
    }

    @Synchronized
    override fun reply(
        machine: Long,
        identity: VmHostRequestIdentity,
        response: HostResponse,
    ) {
        val status =
            when (response) {
                is HostResponse.Failure -> {
                    JniFleet.replyFailure(
                        active(),
                        machine,
                        identity.taskId,
                        identity.requestId,
                        FleetResponseWire.failureKind(response.kind),
                        FleetResponseWire.failureDetail(response.detail),
                    )
                }

                else -> {
                    JniFleet.replyWire(
                        active(),
                        machine,
                        identity.taskId,
                        identity.requestId,
                        FleetResponseWire.success(response),
                    )
                }
            }
        success("reply", status)
    }

    @Synchronized
    override fun resolveCost(
        machine: Long,
        identity: VmHostRequestIdentity,
        units: Int,
    ) = success("resolve cost", JniFleet.resolveCost(active(), machine, identity.taskId, identity.requestId, units))

    @Synchronized
    override fun completeCompilationArtifact(
        machine: Long,
        token: Long,
        artifact: ByteArray,
    ) = success("compilation completion", JniFleet.completeCompilation(active(), machine, token, 0, artifact))

    @Synchronized
    override fun completeCompilationFailure(
        machine: Long,
        token: Long,
        diagnostics: String,
    ) = success(
        "compilation completion",
        JniFleet.completeCompilation(active(), machine, token, 1, diagnostics.encodeToByteArray()),
    )

    @Synchronized
    override fun terminalKey(
        machine: Long,
        key: TerminalKey,
        action: TerminalKeyAction,
        modifiers: Set<TerminalModifier>,
        request: Long,
    ) = success(
        "terminal key",
        JniFleet.terminalKey(
            active(),
            machine,
            key.wireCode,
            action.wireCode,
            modifiers.fold(0) { bits, modifier ->
                bits or
                    modifier.mask
            },
            request,
        ),
    )

    @Synchronized
    override fun terminalUpdate(
        machine: Long,
        request: Long,
        revision: Long,
    ) = success("terminal update", JniFleet.terminalUpdate(active(), machine, request, revision))

    @Synchronized
    override fun resourceSnapshot(
        machine: Long,
        request: Long,
    ) = success("resource snapshot", JniFleet.resourceSnapshot(active(), machine, request))

    @Synchronized
    override fun filesystemGeneration(
        machine: Long,
        request: Long,
    ) = success("filesystem generation", JniFleet.filesystemGeneration(active(), machine, request))

    /** Results are delivered as Deployment events; prepared candidates remain owned by this machine. */
    @Synchronized
    override fun prepareDeployment(
        machine: Long,
        request: Long,
        artifact: ByteArray,
    ) = success("prepare deployment", JniFleet.deployment(active(), machine, request, 0, artifact, 0, 0))

    @Synchronized
    override fun deploymentRevision(
        machine: Long,
        request: Long,
        path: VmVirtualPath,
    ) = success("deployment revision", JniFleet.deployment(active(), machine, request, 1, path.value.encodeToByteArray(), 0, 0))

    @Synchronized
    override fun installDeployment(
        machine: Long,
        request: Long,
        path: VmVirtualPath,
        candidate: Long,
        expected: VmExecutableRevision,
    ) {
        val revision =
            when (expected) {
                VmExecutableRevision.Absent -> 0L
                is VmExecutableRevision.Present -> expected.generation.also { require(it > 0) }
            }
        success(
            "install deployment",
            JniFleet.deployment(active(), machine, request, 2, path.value.encodeToByteArray(), candidate, revision),
        )
    }

    @Synchronized
    override fun discardDeployment(
        machine: Long,
        request: Long,
        candidate: Long,
    ) = success("discard deployment", JniFleet.deployment(active(), machine, request, 3, byteArrayOf(), candidate, 0))

    @Synchronized
    override fun fileStat(
        machine: Long,
        request: Long,
        path: VmVirtualPath,
    ) = success(
        "file stat",
        JniFleet.filesystemQuery(active(), machine, request, 0, path.value.encodeToByteArray(), byteArrayOf(), 0, 0, 0),
    )

    @Synchronized
    override fun fileList(
        machine: Long,
        request: Long,
        path: VmVirtualPath,
        cursor: String?,
        maximum: Int,
    ) {
        require(cursor == null || cursor.isNotEmpty()) { "filesystem cursor is empty" }
        require(maximum in 1..256) { "filesystem list page must contain 1..256 entries" }
        success(
            "file list",
            JniFleet.filesystemQuery(
                active(),
                machine,
                request,
                1,
                path.value.encodeToByteArray(),
                cursor?.encodeToByteArray() ?: byteArrayOf(),
                0,
                maximum,
                0,
            ),
        )
    }

    @Synchronized
    override fun fileRead(
        machine: Long,
        request: Long,
        path: VmVirtualPath,
        offset: Long,
        maximum: Int,
        generation: Long,
    ) {
        require(offset >= 0 && generation >= 0 && maximum in 1..32768) { "invalid filesystem read range" }
        success(
            "file read",
            JniFleet.filesystemQuery(
                active(),
                machine,
                request,
                2,
                path.value.encodeToByteArray(),
                byteArrayOf(),
                offset,
                maximum,
                generation,
            ),
        )
    }

    @Synchronized
    override fun redstoneInput(
        machine: Long,
        packet: Int,
    ) = success("redstone input", JniFleet.redstoneInput(active(), machine, packet))

    @Synchronized
    override fun confirmRedstoneOutput(
        machine: Long,
        packed: Int,
    ) = success("redstone output", JniFleet.confirmRedstoneOutput(active(), machine, packed))

    @Synchronized
    override fun terminalText(
        machine: Long,
        text: String,
        request: Long,
    ) = success("terminal text", JniFleet.terminalText(active(), machine, text.codePoints().toArray(), request))

    @Synchronized
    override fun canonicalLine(
        machine: Long,
        line: CharArray,
        request: Long,
    ) = success("canonical line", JniFleet.canonicalLine(active(), machine, line, request))

    @Synchronized
    override fun stop(
        machine: Long,
        independent: Boolean,
    ) = success(
        "stop",
        if (independent) {
            JniFleet.requestLifecycle(active(), machine, 0, 0)
        } else {
            JniFleet.stop(active(), machine)
        },
    )

    @Synchronized
    override fun detach(
        machine: Long,
        independent: Boolean,
    ) = success(
        "detach",
        if (independent) {
            JniFleet.requestLifecycle(active(), machine, 1, 0)
        } else {
            JniFleet.detach(active(), machine)
        },
    )

    @Synchronized
    override fun detachWithTimers(
        machine: Long,
        tick: Long,
        independent: Boolean,
    ) = success(
        "detach",
        if (independent) {
            JniFleet.requestLifecycle(active(), machine, 2, tick)
        } else {
            JniFleet.detachWithTimers(active(), machine, tick)
        },
    )

    @Synchronized
    override fun detachForCheckpoint(
        machine: Long,
        tick: Long,
    ) {
        require(machine >= 0 && tick >= 0)
        success("checkpoint detach", JniFleet.requestLifecycle(active(), machine, 3, tick))
    }

    @Synchronized
    override fun eventGeneration(): Long {
        val value = LongArray(1)
        success("event generation", JniFleet.eventGeneration(active(), value))
        return value[0]
    }

    override fun waitEvents(
        generation: Long,
        timeoutMillis: Int,
    ): Boolean {
        require(timeoutMillis in 0..60_000)
        val value = LongArray(1)
        success("wait events", JniFleet.waitEvents(active(), generation, timeoutMillis, value))
        return value[0] != 0L
    }

    @Synchronized
    override fun poll(): FleetEvent? {
        success("poll", JniFleet.poll(active(), output, written))
        return decodePolledEvent()
    }

    @Synchronized
    override fun pollLifecycle(machine: Long): FleetEvent? {
        success("poll lifecycle", JniFleet.pollLifecycle(active(), machine, output, written))
        return decodePolledEvent()
    }

    private fun decodePolledEvent(): FleetEvent? {
        require(written[0] in 0..output.size.toLong()) { "invalid native fleet event length" }
        if (written[0] == 0L) return null
        val event = FleetEventWire.decode(eventInput.clear().limit(written[0].toInt()))
        if (event is FleetEvent.Stopped) sessionBridges.remove(event.machine)
        return event
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) {
            success("close", JniFleet.close(handle))
            handle = 0
        }
    }

    private fun active(): Long = handle.takeIf { it != 0L } ?: error("fleet is closed")

    companion object {
        /** Coordinated turns require a new grant after each Quiescent event, including after replies. */
        fun open(
            library: Path,
            workers: Int,
            mailboxCapacity: Int,
            eventCapacity: Int,
            guestBudget: Int,
            maintenanceBudget: Int,
            hostBudget: Int,
            advancesPerTick: Int,
            inspection: FleetRequestInspection? = null,
            coordinatedTurns: Boolean = false,
        ): JniFleetSession =
            openWithBridge(
                JniBridge.open(library),
                FleetConfig(
                    workers,
                    mailboxCapacity,
                    eventCapacity,
                    guestBudget,
                    maintenanceBudget,
                    hostBudget,
                    advancesPerTick,
                    inspection,
                    coordinatedTurns,
                ),
            )

        internal fun openWithBridge(
            bridge: JniBridge,
            config: FleetConfig,
        ): JniFleetSession {
            check(JniFleet.clockVersion() == FleetClockPacket.VERSION) { "fleet clock v2 required" }
            check(JniFleet.commandBatchVersion() == FleetCommandBatch.VERSION) {
                "unsupported native fleet command batch version"
            }
            val output = LongArray(1)
            val empty = byteArrayOf()
            val capability = config.inspection?.capability
            val detail = config.inspection?.let { FleetResponseWire.failureDetail(it.overBudgetDetail) } ?: empty
            success(
                "create",
                JniFleet.create(
                    empty,
                    byteArrayOf(1, 0),
                    0,
                    intArrayOf(
                        config.workers,
                        config.mailboxCapacity,
                        config.eventCapacity,
                        config.guestBudget,
                        config.maintenanceBudget,
                        config.hostBudget,
                        config.advancesPerTick,
                        config.executionMode.wireValue,
                    ),
                    capability?.namespace?.encodeToByteArray() ?: empty,
                    capability?.name?.encodeToByteArray() ?: empty,
                    detail,
                    capability?.abiMajor ?: 0,
                    capability?.abiMinor ?: 0,
                    config.inspection?.operation ?: 0,
                    output,
                ),
            )
            return JniFleetSession(bridge, output[0], config.executionMode)
        }

        private fun success(
            operation: String,
            status: Int,
        ) = requireFleetSuccess(operation, status)
    }
}
