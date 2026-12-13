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

data class FleetNetworkPort(
    val machine: Long,
    val segment: Long,
    val address: Long,
    val delayTicks: Int = 1,
    val directional: Boolean = false,
)

data class FleetNetworkLink(
    val fromMachine: Long,
    val toMachine: Long,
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
    ): FleetNetworkStatus {
        require(ports.size <= 4096 && links.size <= 65536)
        val length = HEADER + ports.size * 32 + links.size * 16
        if (storage.capacity() < length) storage = allocate(length)
        storage.clear()
        storage.putInt(2).putInt(ports.size).putInt(links.size)
        storage.position(HEADER)
        for (port in ports) {
            storage.putLong(port.machine).putLong(port.segment).putLong(port.address)
            storage.putInt(port.delayTicks).putInt(if (port.directional) 1 else 0)
        }
        for (link in links) storage.putLong(link.fromMachine).putLong(link.toMachine)
        return exchange(length)
    }

    fun advance(): FleetNetworkStatus {
        storage.putInt(0, 1)
        return exchange(HEADER)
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
