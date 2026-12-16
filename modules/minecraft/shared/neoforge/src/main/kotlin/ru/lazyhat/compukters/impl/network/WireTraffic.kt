/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.world.entity.player.Player
import ru.lazyhat.compukters.core.network.PortTraffic
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import java.nio.ByteBuffer

internal object WireTraffic {
    private const val LIMIT = 128
    private const val SIZE = 24

    fun enabled(player: Player): Boolean {
        val tester = CompuktersRegistry.TESTER.get()
        return player.mainHandItem.item === tester || player.offhandItem.item === tester
    }

    fun encode(active: Sequence<Pair<Long, PortTraffic>>): ByteArray {
        val rows = active.take(LIMIT).toList()
        val out = ByteBuffer.allocate(rows.size * SIZE)
        for ((id, t) in rows) {
            out
                .putLong(id)
                .putInt(t.received)
                .putInt(t.sent)
                .putInt(t.queued)
                .putInt(t.dropped)
        }
        return out.array()
    }

    fun decode(bytes: ByteArray): Map<Long, PortTraffic> {
        if (bytes.size > LIMIT * SIZE || bytes.size % SIZE != 0) return emptyMap()
        val input = ByteBuffer.wrap(bytes)
        return buildMap {
            while (input.hasRemaining()) put(input.long, PortTraffic(input.int, input.int, input.int, input.int))
        }
    }
}
