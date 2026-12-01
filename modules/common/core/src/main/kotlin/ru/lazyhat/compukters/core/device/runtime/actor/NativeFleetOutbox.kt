/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.core.device.runtime.actor

import ru.lazyhat.compukters.core.device.runtime.program.ProgramHostCheckpoint
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleet
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetClockPacket
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetClockTransport
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetCommandBatch
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetCommandTransport
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetEvent
import ru.lazyhat.compukters.lang.runtime.vm.ExperimentalFleetResponseMemory
import ru.lazyhat.compukters.lang.runtime.vm.VmFleetBusyException
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.requireFleetSuccess
import java.util.ArrayDeque

internal class NativeFleetCommandException(
    val machine: Long,
    cause: Exception,
) : IllegalStateException("native fleet command failed for machine $machine", cause)

/** Shared admission limits; no storage is preallocated for an idle machine. */
internal data class NativeFleetOutboxLimits(
    val totalBytes: Long = 16L * 1024 * 1024,
    val perMachineBytes: Long = 16L * 1024 * 1024,
) {
    init {
        require(totalBytes >= 64 && perMachineBytes >= 64) { "native queue must fit a scalar command" }
    }
}

/** Owner-thread queue between world effects and the bounded native worker mailboxes. */
internal class NativeFleetOutbox(
    private val fleet: ExperimentalFleet,
    private val maximumCommands: Int,
    private val maximumCommandsPerMachine: Int,
    private val checkOwner: () -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
    private val byteLimits: NativeFleetOutboxLimits = NativeFleetOutboxLimits(),
    private val onCommandsReady: () -> Unit = {},
) {
    init {
        require(maximumCommands > 0 && maximumCommandsPerMachine > 0)
    }

    internal sealed interface Command {
        val retainedBytes: Long get() = 64L

        fun send(
            fleet: ExperimentalFleet,
            machine: Long,
        )

        sealed interface Lifecycle : Command

        data class Reply(
            val identity: VmHostRequestIdentity,
            val response: HostResponse,
        ) : Command {
            override val retainedBytes: Long = 64L + ExperimentalFleetResponseMemory.retainedBytes(response)

            override fun send(
                fleet: ExperimentalFleet,
                machine: Long,
            ) = fleet.reply(machine, identity, response)
        }

        data class ResolveCost(
            val identity: VmHostRequestIdentity,
            val units: Int,
        ) : Command {
            override fun send(
                fleet: ExperimentalFleet,
                machine: Long,
            ) = fleet.resolveCost(machine, identity, units)
        }

        data class RedstoneInput(
            val packet: Int,
        ) : Command {
            override fun send(
                fleet: ExperimentalFleet,
                machine: Long,
            ) = fleet.redstoneInput(machine, packet)
        }

        data class ConfirmRedstoneOutput(
            val packed: Int,
        ) : Command {
            override fun send(
                fleet: ExperimentalFleet,
                machine: Long,
            ) = fleet.confirmRedstoneOutput(machine, packed)
        }

        data class ClockReady(
            val tick: Long,
            val packet: ExperimentalFleetClockPacket,
        ) : Command {
            override fun send(
                fleet: ExperimentalFleet,
                machine: Long,
            ) = packet.release(fleet as ExperimentalFleetClockTransport, machine, tick)
        }

        data class FrameGrant(
            val tick: Long,
            val retirements: Int,
            val executionNanos: Long,
            val authorizedUntilNanos: Long,
        ) : Command {
            override fun send(
                fleet: ExperimentalFleet,
                machine: Long,
            ) = fleet.grantFrame(machine, tick, retirements, executionNanos, authorizedUntilNanos)
        }

        data object Stop : Lifecycle {
            override fun send(
                fleet: ExperimentalFleet,
                machine: Long,
            ) = fleet.stop(machine, independent = true)
        }

        data class DetachWithTimers(
            val tick: Long,
        ) : Lifecycle {
            override fun send(
                fleet: ExperimentalFleet,
                machine: Long,
            ) = fleet.detachWithTimers(machine, tick, independent = true)
        }
    }

    /** The common one-command queue needs no deque or backing array. */
    internal class Queue {
        private var head: Command? = null
        private var tail: ArrayDeque<Command>? = null
        val size: Int get() = (if (head == null) 0 else 1) + (tail?.size ?: 0)
        var bytes = 0L
            private set

        fun first(): Command? = head

        fun add(
            command: Command,
            remainingCapacity: Int = 1,
        ) {
            if (head == null) {
                head = command
            } else {
                (tail ?: ArrayDeque<Command>(remainingCapacity).also { tail = it }).addLast(command)
            }
            bytes += command.retainedBytes
        }

        fun removeFirst(): Command {
            val command = checkNotNull(head)
            head = tail?.pollFirst()
            if (head == null) tail = null
            bytes -= command.retainedBytes
            return command
        }

        fun cancelGrants(budget: Budget) {
            while (head is Command.FrameGrant || head is Command.ClockReady) {
                val command = removeFirst()
                budget.release(1, command.retainedBytes)
            }
            val iterator = tail?.iterator() ?: return
            while (iterator.hasNext()) {
                val command = iterator.next()
                if (command is Command.FrameGrant || command is Command.ClockReady) {
                    iterator.remove()
                    bytes -= command.retainedBytes
                    budget.release(1, command.retainedBytes)
                }
            }
            if (tail?.isEmpty() == true) tail = null
        }

        fun toList(): List<Command> =
            buildList(size) {
                head?.let { add(it) }
                tail?.let { addAll(it) }
            }
    }

    private class Batch {
        val wire = ExperimentalFleetCommandBatch()
        val machines = LongArray(ExperimentalFleetCommandBatch.MAXIMUM_COMMANDS)
        val queues = arrayOfNulls<Queue>(ExperimentalFleetCommandBatch.MAXIMUM_COMMANDS)
    }

    private val commandTransport = fleet as? ExperimentalFleetCommandTransport
    private var batch: Batch? = null
    private val queues = mutableMapOf<Long, Queue>()
    private val ready = ArrayDeque<Long>()
    private var notificationPending = false
    private val closing = mutableMapOf<Long, Command.Lifecycle>()
    private val awaitingLifecycle = ArrayDeque<Long>()
    private val budget = Budget(maximumCommands, byteLimits.totalBytes)

    fun hasCommands(machine: Long): Boolean = machine in queues

    internal val retainedBytes: Long get() = budget.bytes
    internal val hasPendingCommands: Boolean get() = ready.isNotEmpty()

    /** Shared across an ownership handoff; no native call holds this admission lock. */
    internal class Budget(
        private val maximumEntries: Int,
        private val maximumBytes: Long,
    ) {
        private var entries = 0
        var bytes = 0L
            @Synchronized get
            private set

        @Synchronized fun canReserve(
            count: Int,
            charge: Long,
        ): Boolean = count <= maximumEntries - entries && charge <= maximumBytes - bytes

        @Synchronized fun reserve(
            count: Int,
            charge: Long,
        ): Boolean {
            if (count > maximumEntries - entries || charge > maximumBytes - bytes) return false
            entries += count
            bytes += charge
            return true
        }

        @Synchronized fun release(
            count: Int,
            charge: Long,
        ) {
            check(count <= entries && charge <= bytes)
            entries -= count
            bytes -= charge
        }
    }

    /** Restore decoding and defensive response copies share the ordinary byte/entry budget. */
    fun reserveBootstrap(additionalBytes: Long = 0): AutoCloseable? {
        checkOwner()
        require(additionalBytes >= 0)
        val charge = Math.addExact(64L + 4L * (ProgramHostCheckpoint.MAXIMUM_METADATA_BYTES + 1024 * 1024), additionalBytes)
        require(charge <= byteLimits.perMachineBytes && charge <= byteLimits.totalBytes) {
            "native bootstrap result exceeds the configured byte limit"
        }
        if (!budget.reserve(1, charge)) return null
        return object : AutoCloseable {
            private var released = false

            @Synchronized override fun close() {
                if (!released) {
                    released = true
                    budget.release(1, charge)
                }
            }
        }
    }

    /** A closing machine's copied addon state shares the ordinary outbox byte budget. */
    internal class CheckpointPayload(
        bytes: ByteArray,
        private val budget: Budget,
        private var charge: Long,
    ) : AutoCloseable {
        var bytes = bytes
            private set
        private var released = false

        /** Swap addon bytes for their encoded envelope, releasing the conservative metadata slack. */
        fun replaceWithHostState(encoded: ByteArray) {
            check(!released && encoded.size + 64L <= charge)
            budget.release(0, charge - encoded.size - 64L)
            charge = encoded.size + 64L
            bytes = encoded
        }

        @Synchronized override fun close() {
            if (!released) {
                released = true
                budget.release(0, charge)
            }
        }
    }

    /** Admission precedes actor fencing and copying; refusal leaves the live actor untouched. */
    fun reserveCheckpointPayload(
        machine: Long,
        bytes: ByteArray,
        includeMetadata: Boolean = true,
        precedingCommands: List<Command> = emptyList(),
    ): CheckpointPayload? {
        checkOwner()
        require(bytes.size <= 1024 * 1024)
        val charge = 64L + (if (includeMetadata) ProgramHostCheckpoint.MAXIMUM_METADATA_BYTES else 0) + bytes.size
        var precedingBytes = 0L
        for (command in precedingCommands) {
            if (command.retainedBytes > byteLimits.perMachineBytes - precedingBytes) return null
            precedingBytes += command.retainedBytes
        }
        val remaining = byteLimits.perMachineBytes - (queues[machine]?.bytes ?: 0L)
        if (precedingBytes > remaining || charge > remaining - precedingBytes || !budget.reserve(0, charge)) return null
        return try {
            CheckpointPayload(bytes.copyOf(), budget, charge)
        } catch (failure: Throwable) {
            budget.release(0, charge)
            throw failure
        }
    }

    /** Exclusive ownership of unsent commands, retaining the original shared reservation. */
    internal class Handoff internal constructor(
        private val commands: Queue?,
        private val budget: Budget,
    ) {
        fun sendNext(
            fleet: ExperimentalFleet,
            machine: Long,
        ): Boolean {
            val command = commands?.first() ?: return false
            command.send(fleet, machine)
            commands.removeFirst()
            budget.release(1, command.retainedBytes)
            return true
        }
    }

    /** The caller fences the actor before transferring this batch to its lifecycle worker. */
    fun handoffForClose(machine: Long): Handoff {
        checkOwner()
        check(machine !in closing) { "native lifecycle already submitted" }
        val queue = queues.remove(machine)
        if (queue != null) {
            check(ready.remove(machine))
            // A terminal fence cancels unsent execution credit, but preserves acknowledged effects.
            queue.cancelGrants(budget)
        }
        return Handoff(queue, budget)
    }

    /** Largest ordered completion prefix that fits now. A grant is admitted separately, even with a one-entry queue. */
    fun offerPrefix(
        machine: Long,
        commands: List<Command>,
    ): Int {
        checkOwner()
        for (command in commands) {
            require(command.retainedBytes <= byteLimits.perMachineBytes && command.retainedBytes <= byteLimits.totalBytes) {
                "native completion exceeds the configured byte limit"
            }
        }
        val queue = queues[machine]
        val capacity = maximumCommandsPerMachine - (queue?.size ?: 0)
        val remainingBytes = byteLimits.perMachineBytes - (queue?.bytes ?: 0L)
        var count = 0
        var bytes = 0L
        for (command in commands) {
            if (count == capacity || command.retainedBytes > remainingBytes - bytes ||
                !budget.canReserve(count + 1, bytes + command.retainedBytes)
            ) {
                break
            }
            count++
            bytes += command.retainedBytes
        }
        return if (count > 0 && offer(machine, commands.subList(0, count))) count else 0
    }

    fun fits(command: Command): Boolean {
        checkOwner()
        return command.retainedBytes <= byteLimits.totalBytes && command.retainedBytes <= byteLimits.perMachineBytes
    }

    /** Permanent oversize is a validation error, distinct from temporary queue pressure. */
    fun requireFits(command: Command) {
        checkOwner()
        require(fits(command)) {
            "native request exceeds the configured byte limit"
        }
    }

    /** Either retain the entire batch in order, or retain none of it. */
    fun offer(
        machine: Long,
        commands: List<Command>,
    ): Boolean {
        checkOwner()
        if (commands.isEmpty()) return true
        return offer(machine, commands[0], commands, 1)
    }

    /** Scalar admission shares batch validation without allocating a temporary list. */
    fun offer(
        machine: Long,
        command: Command,
    ): Boolean {
        checkOwner()
        return offer(machine, command, emptyList(), 0)
    }

    private fun offer(
        machine: Long,
        first: Command,
        commands: List<Command>,
        fromIndex: Int,
    ): Boolean {
        check(machine !in closing) { "machine is closing" }
        val count = 1 + commands.size - fromIndex
        for (index in 0 until count) {
            val command = if (index == 0) first else commands[fromIndex + index - 1]
            require(command !is Command.Lifecycle || index == count - 1) { "lifecycle command must be last" }
        }
        val existing = queues[machine]
        if (count > maximumCommandsPerMachine - (existing?.size ?: 0)) return false
        var bytes = 0L
        var lifecycle: Command.Lifecycle? = null
        for (index in 0 until count) {
            val command = if (index == 0) first else commands[fromIndex + index - 1]
            if (command is Command.Lifecycle) lifecycle = command
            require(command.retainedBytes >= 64L) { "invalid native command byte charge" }
            if (command.retainedBytes > byteLimits.totalBytes - bytes ||
                command.retainedBytes > byteLimits.perMachineBytes - bytes
            ) {
                return false
            }
            bytes += command.retainedBytes
        }
        if (lifecycle != null && closing.size >= maximumCommands) return false
        if (bytes > byteLimits.perMachineBytes - (existing?.bytes ?: 0L) || !budget.reserve(count, bytes)) return false
        val queue =
            existing ?: Queue().also {
                queues[machine] = it
                ready.addLast(machine)
            }
        queue.add(first)
        NativeRuntimePerformanceTrace.command("queued", machine, first, nanoTime)
        for (index in fromIndex until commands.size) {
            queue.add(commands[index], commands.size - index)
            NativeRuntimePerformanceTrace.command("queued", machine, commands[index], nanoTime)
        }
        if (lifecycle != null) closing[machine] = lifecycle
        // Notify only; the owner runs native work later within its shared pump budget.
        if (!notificationPending) {
            notificationPending = true
            onCommandsReady()
        }
        return true
    }

    /**
     * Attempts are bounded even when every native mailbox is full. A busy machine stays queued,
     * while other machines still get a chance. Other failures propagate with the head intact.
     * Call again on the next owner tick as command consumption need not publish an event.
     */
    fun flush(
        maximumAttempts: Int,
        deadlineNanos: Long = Long.MAX_VALUE,
    ): Int {
        require(maximumAttempts >= 0)
        beginFlush()
        var attempts = 0
        var sent = 0
        while (ready.isNotEmpty() && attempts < maximumAttempts &&
            (deadlineNanos == Long.MAX_VALUE || nanoTime() - deadlineNanos < 0)
        ) {
            attempts++
            if (sendNext()) sent++
        }
        return sent
    }

    /** Acknowledge once before an owner-controlled attempt loop, including empty queues. */
    internal fun beginFlush() {
        checkOwner()
        // New admissions can request another pump even if an older mailbox remains busy.
        // Retrying an existing queue alone must not create a notification spin.
        notificationPending = false
    }

    /** One attempt from a nonempty queue; the owning loop checks its allowance first. */
    internal fun sendNext(): Boolean {
        val machine = ready.removeFirst()
        val queue = checkNotNull(queues[machine])
        val sent =
            try {
                checkNotNull(queue.first()).send(fleet, machine)
                val accepted = queue.removeFirst()
                NativeRuntimePerformanceTrace.command("sent", machine, accepted, nanoTime)
                if (accepted is Command.Lifecycle) awaitingLifecycle.addLast(machine)
                budget.release(1, accepted.retainedBytes)
                true
            } catch (_: VmFleetBusyException) {
                // The operation was not accepted, so it remains at the head.
                false
            } catch (error: Exception) {
                ready.addFirst(machine)
                throw NativeFleetCommandException(machine, error)
            } catch (error: Throwable) {
                ready.addFirst(machine)
                throw error
            }
        if (queue.size == 0) queues.remove(machine) else ready.addLast(machine)
        return sent
    }

    /** One bounded round of distinct machine heads, never waiting for a packet to fill. */
    internal fun sendNextGroup(
        maximumAttempts: Int,
        deadlineNanos: Long,
    ): Int {
        require(maximumAttempts > 0)
        if (commandTransport == null || ready.size < 2 || !isScalar(checkNotNull(queues[ready.first]).first())) {
            sendNext()
            return 1
        }
        val batch = batch ?: Batch().also { this.batch = it }
        batch.wire.clear()
        val count = minOf(maximumAttempts, ready.size, ExperimentalFleetCommandBatch.MAXIMUM_COMMANDS)
        try {
            while (batch.wire.size < count) {
                if (batch.wire.size > 0 && deadlineNanos != Long.MAX_VALUE && nanoTime() - deadlineNanos >= 0) break
                val machine = ready.first
                val queue = checkNotNull(queues[machine])
                val command = checkNotNull(queue.first())
                if (!isScalar(command)) break
                val index = batch.wire.size
                when (command) {
                    is Command.FrameGrant -> {
                        batch.wire.grantFrame(
                            machine,
                            command.tick,
                            command.retirements,
                            command.executionNanos,
                            command.authorizedUntilNanos,
                        )
                    }

                    is Command.ResolveCost -> {
                        batch.wire.resolveCost(machine, command.identity, command.units)
                    }

                    is Command.RedstoneInput -> {
                        batch.wire.redstoneInput(machine, command.packet)
                    }

                    is Command.ConfirmRedstoneOutput -> {
                        batch.wire.confirmRedstoneOutput(machine, command.packed)
                    }

                    else -> {
                        error("unsupported scalar command")
                    }
                }
                ready.removeFirst()
                batch.machines[index] = machine
                batch.queues[index] = queue
            }
        } catch (failure: Throwable) {
            val failedMachine = ready.first
            for (index in batch.wire.size - 1 downTo 0) {
                ready.addFirst(batch.machines[index])
                batch.queues[index] = null
            }
            if (failure is Exception) throw NativeFleetCommandException(failedMachine, failure)
            throw failure
        }
        // No owner callback runs between selection and reconciliation.
        var transportFailure: Throwable? = null
        try {
            commandTransport.submitCommands(batch.wire)
        } catch (failure: Throwable) {
            transportFailure = failure
        }
        var commandFailure: NativeFleetCommandException? = null
        for (index in 0 until batch.wire.size) {
            val machine = batch.machines[index]
            val queue = checkNotNull(batch.queues[index])
            batch.queues[index] = null
            val status = batch.wire.result(index)
            if (status == 0) {
                val accepted = queue.removeFirst()
                NativeRuntimePerformanceTrace.command("sent", machine, accepted, nanoTime)
                budget.release(1, accepted.retainedBytes)
                if (queue.size == 0) queues.remove(machine) else ready.addLast(machine)
            } else {
                ready.addLast(machine)
                if (status != 7 && status != ExperimentalFleetCommandBatch.NOT_ATTEMPTED && commandFailure == null) {
                    try {
                        requireFleetSuccess("command batch", status)
                    } catch (failure: Exception) {
                        commandFailure = NativeFleetCommandException(machine, failure)
                    }
                }
            }
        }
        // Reconcile every accepted head even when another machine failed.
        transportFailure?.let { throw it }
        commandFailure?.let { throw it }
        return batch.wire.size
    }

    private fun isScalar(command: Command?): Boolean =
        command is Command.FrameGrant || command is Command.ResolveCost ||
            command is Command.RedstoneInput || command is Command.ConfirmRedstoneOutput

    /** Discard only after the owner has dealt with the machine's pending operations. */
    fun remove(machine: Long): List<Command> {
        checkOwner()
        check(machine !in closing || machine in queues) { "native lifecycle must complete before removal" }
        closing.remove(machine)
        val queue = queues.remove(machine) ?: return emptyList()
        check(ready.remove(machine))
        budget.release(queue.size, queue.bytes)
        return queue.toList()
    }

    /**
     * Probe at most [maximumAttempts] submitted closes, stopping after a full empty round.
     * Slots rotate after each probe so one large detach cannot monopolize delivery, while
     * a lone machine can drain more than one prefix event within the caller's allowance.
     * This never polls ordinary output. Prefixes belong to lifecycle reconciliation, not world
     * execution: already-published ordinary observations can still be waiting in that queue.
     */
    fun pumpLifecycle(
        maximumEvents: Int,
        maximumAttempts: Int,
        deadlineNanos: Long = Long.MAX_VALUE,
        deliver: (ExperimentalFleetEvent) -> Unit,
    ): Int {
        checkOwner()
        require(maximumEvents >= 0 && maximumAttempts >= 0)
        var attempted = 0
        var delivered = 0
        var emptyProbes = 0
        while (attempted < maximumAttempts && delivered < maximumEvents && awaitingLifecycle.isNotEmpty() &&
            (deadlineNanos == Long.MAX_VALUE || nanoTime() - deadlineNanos < 0)
        ) {
            val machine = awaitingLifecycle.removeFirst()
            val event =
                try {
                    fleet.pollLifecycle(machine)
                } catch (error: Throwable) {
                    awaitingLifecycle.addFirst(machine)
                    throw error
                }
            attempted++
            when (event) {
                is ExperimentalFleetEvent.Stopped, is ExperimentalFleetEvent.Detached,
                is ExperimentalFleetEvent.DetachRejected,
                -> acknowledgeLifecycle(machine, event)

                // Rotate before invoking owner code, which can synchronously close another machine.
                else -> awaitingLifecycle.addLast(machine)
            }
            if (event == null) {
                emptyProbes++
                if (emptyProbes >= awaitingLifecycle.size) break
                continue
            }
            emptyProbes = 0
            delivered++
            deliver(event)
        }
        return delivered
    }

    /** A lifecycle result may only arrive after its command and all earlier work were submitted. */
    private fun acknowledgeLifecycle(
        machine: Long,
        event: ExperimentalFleetEvent,
    ) {
        val eventMachine =
            when (event) {
                is ExperimentalFleetEvent.Stopped -> event.machine
                is ExperimentalFleetEvent.Detached -> event.machine
                is ExperimentalFleetEvent.DetachRejected -> event.machine
                else -> error("not a native lifecycle result")
            }
        val expected = closing[machine]
        check(
            machine == eventMachine && machine !in queues &&
                when (event) {
                    is ExperimentalFleetEvent.Stopped -> expected == Command.Stop
                    is ExperimentalFleetEvent.Detached, is ExperimentalFleetEvent.DetachRejected -> expected is Command.DetachWithTimers
                    else -> false
                },
        ) { "unexpected native lifecycle result" }
        closing.remove(machine)
    }
}
