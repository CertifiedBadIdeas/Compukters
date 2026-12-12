/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.lang.runtime.vm

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Source-matched clock_v1 capability. The fleet borrows the packet only during exchange. */
interface ExperimentalFleetClockTransport : ExperimentalFleetCommandTransport {
    fun exchangeClock(
        packet: ExperimentalFleetClockPacket,
        length: Int,
    ): Boolean
}

/** One owner serializes membership updates, publication, and usage reads. */
class ExperimentalFleetClockPacket(
    maximumActors: Int,
) {
    private val slots = maximumActors.coerceIn(1, MAXIMUM_ACTORS)
    val storage: ByteBuffer = ByteBuffer.allocateDirect(HEADER + slots * RECORD + FUEL_BYTES).order(ByteOrder.LITTLE_ENDIAN)
    private var acceptedSize = -1
    private var dirty = true
    private var size = 0

    var retired = 0L
        private set
    var unused = 0L
        private set
    var timeExhaustions = 0L
        private set

    var fuelConsumed = 0L
        private set
    var fuelExhaustions = 0L
        private set

    fun invalidateRoster() {
        dirty = true
    }

    private fun readCounters() {
        retired = storage.getLong(0)
        unused = storage.getLong(8)
        timeExhaustions = storage.getLong(16)
    }

    fun beginRoster() {
        size = 0
    }

    fun member(
        machine: Long,
        demand: Boolean,
        receipt: Boolean,
        gated: Boolean,
    ) {
        require(machine >= 0 && size < slots)
        val offset = HEADER + size++ * RECORD
        val flags = (if (demand) 1L else 0L) + (if (receipt) 2L else 0L) + (if (gated) 4L else 0L)
        if (storage.getLong(offset) != machine || storage.getLong(offset + 8) != flags) {
            storage.putLong(offset, machine)
            storage.putLong(offset + 8, flags)
            dirty = true
        }
    }

    fun publish(
        transport: ExperimentalFleetClockTransport,
        tick: Long,
        cap: Int,
        capacity: Long,
        executionNanos: Long,
        authorizationRemainingNanos: Long,
        fuel: Int? = null,
    ): Boolean {
        require(tick >= 0 && cap > 0 && capacity >= 0 && executionNanos >= 0 && authorizationRemainingNanos >= 0)
        val replace = dirty || acceptedSize != size
        storage
            .putLong(0, tick)
            .putLong(8, capacity)
            .putLong(16, executionNanos)
            .putLong(24, authorizationRemainingNanos)
        storage.putInt(32, cap).putInt(36, if (replace) size else -1)
        val end = if (replace) HEADER + size * RECORD else HEADER
        if (fuel == null) {
            if (!transport.exchangeClock(this, end)) return false
        } else {
            require(fuel > 0)
            // A header-only publication borrows the first cached machine word for its trailer.
            val cached = storage.getLong(end)
            try {
                storage.putInt(end, FUEL_TAG).putInt(end + 4, fuel)
                if (!transport.exchangeClock(this, end + FUEL_BYTES)) return false
                fuelConsumed = storage.getLong(24)
                fuelExhaustions = storage.getLong(32)
            } finally {
                storage.putLong(end, cached)
            }
        }
        readCounters()
        acceptedSize = size
        dirty = false
        return true
    }

    fun release(
        transport: ExperimentalFleetClockTransport,
        machine: Long,
        tick: Long,
    ) {
        storage
            .putLong(0, machine)
            .putLong(8, tick)
            .putLong(16, 0)
            .putLong(24, 0)
        if (!transport.exchangeClock(this, 32)) throw VmFleetBusyException("native clock gate is busy")
    }

    fun readUsage(transport: ExperimentalFleetClockTransport) {
        check(transport.exchangeClock(this, 24))
        readCounters()
    }

    companion object {
        const val VERSION = 1
        const val MAXIMUM_ACTORS = 4096
        private const val FUEL_TAG = 0x4C455546 // FUEL in little-endian order
        private const val FUEL_BYTES = 8
        private const val HEADER = 40
        private const val RECORD = 16
    }
}
