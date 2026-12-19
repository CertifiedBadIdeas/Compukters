/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.lang.runtime.vm

import java.nio.ByteBuffer
import java.nio.ByteOrder

interface ExperimentalFleetNetworkTransport : ExperimentalFleetCommandTransport {
    fun exchangeNetwork(
        packet: ExperimentalFleetNetwork,
        length: Int,
    )
}

data class RadioPosition(
    val world: Long,
    val x: Int,
    val y: Int,
    val z: Int,
    val powerMilliwatts: Int = 100,
    val sensitivityPicowatts: Int = 100,
) {
    init {
        require(powerMilliwatts > 0 && sensitivityPicowatts > 0)
    }
}

data class FleetNetworkPort(
    val machine: Long,
    val segment: Long,
    val address: Long,
    val delayTicks: Int = 1,
    val directional: Boolean = false,
    val index: Int = 0,
    val branch: Int = 0,
    val radio: RadioPosition? = null,
)

data class FleetNetworkLink(
    val fromMachine: Long,
    val toMachine: Long,
)

/** Each endpoint packs a positive switch ID followed by two socket bits. */
data class FleetTrunk(
    val first: Long,
    val second: Long,
)

data class FleetNetworkStatus(
    val tick: Long,
    val sending: Long,
    val receiving: Long,
    val backloggedReplies: Long,
    val pendingCopies: Long,
    val pendingBytes: Long,
    val delivered: Long,
    val dropped: Long,
    val nativeRequests: Long,
)

/** One owner serializes topology updates, link ticks and reads. No Guest payload crosses this buffer. */
class ExperimentalFleetNetwork(
    private val transport: ExperimentalFleetNetworkTransport,
) {
    var storage: ByteBuffer = allocate(HEADER)
        private set

    /** Replace the complete topology. Omitted machines stay disconnected until rebound or removed. */
    fun configure(
        ports: List<FleetNetworkPort>,
        links: List<FleetNetworkLink> = emptyList(),
        trunks: Collection<FleetTrunk> = emptyList(),
    ): FleetNetworkStatus {
        require(ports.size <= 4096 * 3 && trunks.size <= 16384 && links.size + trunks.size <= 65536)
        val radio = ports.any { it.radio != null }
        val stride = if (radio) 60 else 40
        val length = HEADER + ports.size * stride + (links.size + trunks.size) * 16
        if (storage.capacity() < length) storage = allocate(length)
        storage.clear()
        val operation =
            when {
                radio -> 10
                trunks.isEmpty() -> 3
                else -> 5
            }
        storage
            .putInt(operation)
            .putInt(ports.size)
            .putInt(links.size)
            .putInt(trunks.size)
        storage.position(HEADER)
        for (port in ports) {
            storage.putLong(port.machine).putLong(port.segment).putLong(port.address)
            storage.putInt(port.delayTicks).putInt(if (port.directional) 1 else 0)
            storage.putInt(port.index).putInt(port.branch)
            if (radio) {
                val position = port.radio
                storage.putInt(position?.x ?: 0).putInt(position?.y ?: 0).putInt(position?.z ?: 0)
                storage.putInt(position?.powerMilliwatts ?: 0).putInt(position?.sensitivityPicowatts ?: 0)
            }
        }
        for (link in links) storage.putLong(link.fromMachine).putLong(link.toMachine)
        for (trunk in trunks) storage.putLong(trunk.first).putLong(trunk.second)
        return exchange(length)
    }

    /** Position-only updates for existing radio interfaces. World and hardware stay fixed. */
    fun moveRadios(positions: Map<Long, RadioPosition>): FleetNetworkStatus {
        require(positions.size in 1..4096)
        val length = HEADER + positions.size * 20
        if (storage.capacity() < length) storage = allocate(length)
        storage.clear().putInt(11).putInt(positions.size)
        storage.position(HEADER)
        for ((machine, pos) in positions) {
            storage
                .putLong(machine)
                .putInt(pos.x)
                .putInt(pos.y)
                .putInt(pos.z)
        }
        return exchange(length)
    }

    /** Poll staged links without holding the native network lock while sampling the world. */
    fun sampleRadio(loss: (Long, Long) -> Int) {
        val length = HEADER + 32 * 24
        if (storage.capacity() < length) storage = allocate(length)
        storage.clear().putInt(8)
        transport.exchangeNetwork(this, length)
        var at = HEADER
        while (at < length) {
            val from = storage.getLong(at)
            val to = storage.getLong(at + 8)
            if (from == to) break
            storage.putLong(at + 16, loss(from, to).coerceIn(0, 100).toLong())
            at += 24
        }
        if (at == HEADER) return
        storage.putInt(0, 9)
        transport.exchangeNetwork(this, at)
    }

    fun advance(): FleetNetworkStatus {
        storage.putInt(0, 1)
        return exchange(HEADER)
    }

    /** Advance once and read switch activity in the same native call. */
    fun advanceWithActivity(
        segments: Set<Long>,
        observe: (Long, Int) -> Unit,
    ) {
        require(segments.size <= 8192)
        val length = HEADER + segments.size * 8
        if (storage.capacity() < length) storage = allocate(length)
        storage.clear().putInt(4).position(HEADER)
        for (id in segments) storage.putLong(id)
        transport.exchangeNetwork(this, length)
        storage.position(HEADER)
        for (id in segments) observe(id, storage.long.toInt())
    }

    /** Reuse one direct buffer for the clock and the four local port samples. */
    fun advanceWithTraffic(
        segments: Set<Long>,
        lights: (Long, Int) -> Unit,
        sample: (Long, Int, Long) -> Unit,
    ) {
        require(segments.size <= 8192)
        val length = HEADER + segments.size * 40
        if (storage.capacity() < length) storage = allocate(length)
        storage.clear().putInt(6)
        var at = HEADER
        for (id in segments) {
            storage.putLong(at, id)
            at += 40
        }
        transport.exchangeNetwork(this, length)
        storage.position(HEADER)
        for (id in segments) {
            lights(id, storage.long.toInt())
            for (socket in 0..3) {
                val counters = storage.long
                if (counters != 0L) sample(id, socket, counters)
            }
        }
    }

    fun status(): FleetNetworkStatus {
        storage.putInt(0, 0)
        return exchange(HEADER)
    }

    private fun exchange(length: Int): FleetNetworkStatus {
        transport.exchangeNetwork(this, length)
        storage.clear()
        return FleetNetworkStatus(
            storage.long,
            storage.long,
            storage.long,
            storage.long,
            storage.long,
            storage.long,
            storage.long,
            storage.long,
            storage.long,
        )
    }

    private companion object {
        const val HEADER = 72

        fun allocate(size: Int): ByteBuffer = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN)
    }
}
