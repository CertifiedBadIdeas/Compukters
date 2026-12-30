/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.lang.runtime.vm

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Stable indices in the Guest API and fleet topology. Physical sockets keep their holes. */
object FleetInterfaces {
    const val COUNT = 9
    const val MAX_PORTS = 4096 * COUNT
    const val CLASSIC = 7

    fun ethernet(socket: Int): Int {
        require(socket in 0..4)
        return if (socket < 2) socket else socket + 1
    }

    fun radio(bay: Int): Int {
        require(bay in 0..3)
        return if (bay == 0) 2 else bay + 5
    }

    fun isRadio(index: Int) = index == 2 || index in 6..8
}

interface FleetNetworkTransport : FleetCommandTransport {
    fun exchangeNetwork(
        packet: FleetNetwork,
        length: Int,
    )
}

/** Server-thread view of one dimension. Material codes follow the fleet network protocol. */
interface RadioTerrain {
    fun material(
        x: Int,
        y: Int,
        z: Int,
    ): Int = 0

    /** Emit at most 2048 edits, section invalidations (4), or one dimension reset (5). */
    fun drainChanges(emit: (Int, Int, Int, Int) -> Unit) {}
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
class FleetNetwork(
    private val transport: FleetNetworkTransport,
) {
    var storage: ByteBuffer = allocate(HEADER)
        private set

    /** Replace the complete topology. Omitted machines stay disconnected until rebound or removed. */
    fun configure(
        ports: List<FleetNetworkPort>,
        links: List<FleetNetworkLink> = emptyList(),
        trunks: Collection<FleetTrunk> = emptyList(),
    ): FleetNetworkStatus {
        require(ports.size <= FleetInterfaces.MAX_PORTS && trunks.size <= 16384 && links.size + trunks.size <= 65536)
        val modular = ports.any { it.index > 2 }
        val radio = modular || ports.any { it.radio != null }
        val stride = if (radio) 60 else 40
        val length = HEADER + ports.size * stride + (links.size + trunks.size) * 16
        if (storage.capacity() < length) storage = allocate(length)
        storage.clear()
        val operation =
            when {
                modular -> 15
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
            require(port.index in 0 until FleetInterfaces.COUNT)
            require(FleetInterfaces.isRadio(port.index) == (port.radio != null))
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

    /** Dirty positions are coalesced by the world adapter before polling new misses. */
    fun sampleRadio(worlds: Map<Long, RadioTerrain>) {
        val length = HEADER + 2048 * 24
        if (storage.capacity() < length) storage = allocate(length)
        for ((world, terrain) in worlds) {
            var end = HEADER
            terrain.drainChanges { x, y, z, kind ->
                check(end < length)
                storage.putLong(end, world)
                storage.putInt(end + 8, x)
                storage.putInt(end + 12, y)
                storage.putInt(end + 16, z)
                storage.putInt(end + 20, kind)
                end += 24
            }
            if (end > HEADER) {
                storage.putInt(0, 14)
                transport.exchangeNetwork(this, end)
            }
        }
        storage.clear().putInt(12)
        transport.exchangeNetwork(this, length)
        var at = HEADER
        while (at < length && storage.getInt(at + 20) != 0) {
            val terrain = worlds.getValue(storage.getLong(at))
            val material = terrain.material(storage.getInt(at + 8), storage.getInt(at + 12), storage.getInt(at + 16))
            storage.putInt(at + 20, material)
            at += 24
        }
        if (at == HEADER) return
        storage.putInt(0, 13)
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
        require(segments.size <= FleetInterfaces.MAX_PORTS)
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
        require(segments.size <= FleetInterfaces.MAX_PORTS)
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
