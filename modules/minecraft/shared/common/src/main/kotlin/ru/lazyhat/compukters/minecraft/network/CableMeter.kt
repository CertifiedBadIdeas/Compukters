/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.network

import ru.lazyhat.compukters.core.network.PortTraffic

/** Rolling one-second sample in game time, allocated only for lines with traffic. */
class CableMeter {
    private val ticks = LongArray(20) { Long.MIN_VALUE }
    private val slots = Array(20) { PortTraffic(0, 0, 0, 0) }

    fun add(
        tick: Long,
        sample: PortTraffic,
    ) {
        val i = Math.floorMod(tick, 20)
        slots[i] = if (ticks[i] == tick) combine(slots[i], sample) else sample
        ticks[i] = tick
    }

    fun read(tick: Long): PortTraffic? {
        var received = 0
        var sent = 0
        var queued = 0
        var dropped = 0
        for (i in ticks.indices) {
            if (ticks[i] !in tick - 19..tick) continue
            val t = slots[i]
            received += t.received
            sent += t.sent
            queued = maxOf(queued, t.queued)
            dropped += t.dropped
        }
        return if ((received or sent or queued or dropped) == 0) null else PortTraffic(received, sent, queued, dropped)
    }

    private fun combine(
        a: PortTraffic,
        b: PortTraffic,
    ) = PortTraffic(a.received + b.received, a.sent + b.sent, maxOf(a.queued, b.queued), a.dropped + b.dropped)
}
