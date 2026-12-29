/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.lang.runtime.vm

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Source-matched clock_v2 capability. The fleet borrows the packet only during exchange. */
fun interface FleetClockTransport {
    fun exchangeClock(
        packet: FleetClockExchange,
        length: Int,
    ): Boolean
}

sealed class FleetClockExchange(
    val operation: Int,
    capacity: Int,
) {
    val storage: ByteBuffer = ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN)
}

/** Reusable read buffer, independent of the clock's cached member records. */
class FleetFuelSamples(
    maximumActors: Int,
) : FleetClockExchange(1, HEADER + maximumActors.coerceIn(1, FleetClockPacket.MAXIMUM_ACTORS) * RECORD) {
    private var count = 0

    fun begin() {
        count = 0
    }

    fun add(machine: Long) {
        val offset = HEADER + count * RECORD
        require(machine >= 0 && offset + RECORD <= storage.capacity())
        storage.putLong(offset, machine).putLong(offset + 8, 0)
        count++
    }

    /** Busy leaves the request intact. Rebuild the rows after a successful read. */
    fun read(transport: FleetClockTransport): Boolean {
        require(count > 0)
        storage.putInt(0, count).putInt(4, 0)
        return transport.exchangeClock(this, HEADER + count * RECORD)
    }

    /** An absent or closing machine has handle -1. */
    fun machine(index: Int): Long {
        require(index in 0 until count)
        return storage.getLong(HEADER + index * RECORD)
    }

    /** Unsigned cumulative fuel bits. Subtraction wraps across the counter boundary. */
    fun total(index: Int): Long {
        require(index in 0 until count)
        return storage.getLong(HEADER + index * RECORD + 8)
    }

    private companion object {
        const val HEADER = 8
        const val RECORD = 16
    }
}

/** One owner serializes membership updates, publication, and usage reads. */
class FleetClockPacket(
    maximumActors: Int,
) : FleetClockExchange(0, HEADER + maximumActors.coerceIn(1, MAXIMUM_ACTORS) * RECORD + FUEL_BYTES) {
    private val slots = maximumActors.coerceIn(1, MAXIMUM_ACTORS)
    private var acceptedCeiling: Int? = null
    private var maximumGrant = 0
    private var minimumGrant = Int.MAX_VALUE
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
        minimumGrant = Int.MAX_VALUE
        maximumGrant = 0
    }

    fun member(
        machine: Long,
        demand: Boolean,
        receipt: Boolean,
        gated: Boolean,
        fuel: Int,
    ) {
        require(machine >= 0 && size < slots && fuel >= 0)
        minimumGrant = minOf(minimumGrant, fuel)
        maximumGrant = maxOf(maximumGrant, fuel)
        val offset = HEADER + size++ * RECORD
        val flags = (if (demand) 1 else 0) + (if (receipt) 2 else 0) + (if (gated) 4 else 0)
        val policy = (fuel.toLong() shl 32) or flags.toLong()
        if (storage.getLong(offset) != machine || storage.getLong(offset + 8) != policy) {
            storage.putLong(offset, machine)
            storage.putLong(offset + 8, policy)
            dirty = true
        }
    }

    fun publish(
        transport: FleetClockTransport,
        tick: Long,
        cap: Int,
        capacity: Long,
        executionNanos: Long,
        authorizationRemainingNanos: Long,
        fuel: Int? = null,
    ): Boolean {
        require(tick >= 0 && cap > 0 && capacity >= 0 && executionNanos >= 0 && authorizationRemainingNanos >= 0)
        require(if (fuel == null) maximumGrant == 0 else minimumGrant > 0 && maximumGrant <= fuel)
        val replace = dirty || acceptedSize != size || acceptedCeiling != fuel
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
        acceptedCeiling = fuel
        dirty = false
        return true
    }

    fun release(
        transport: FleetClockTransport,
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

    fun readUsage(transport: FleetClockTransport) {
        check(transport.exchangeClock(this, 24))
        readCounters()
    }

    companion object {
        const val VERSION = 2
        const val MAXIMUM_ACTORS = 4096
        private const val FUEL_TAG = 0x4C455546 // FUEL in little-endian order
        private const val FUEL_BYTES = 8
        private const val HEADER = 40
        private const val RECORD = 16
    }
}
