/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.impl.assembly

import ru.lazyhat.compukters.core.device.runtime.actor.CpuUsage

internal enum class CpuPower(
    val idle: Int,
    val peak: Int,
) {
    NETTOP(1, 2),
    STARTER(2, 4),
    BASIC(3, 8),
    ADVANCED(5, 16),
    PROFESSIONAL(8, 32),
    EXTREME(12, 64),
    ;

    companion object {
        fun forFuel(fuel: Int): CpuPower =
            when (fuel) {
                768 -> NETTOP
                1536 -> STARTER
                2560 -> BASIC
                5120 -> ADVANCED
                10240 -> PROFESSIONAL
                20480 -> EXTREME
                else -> error("Unknown CPU rating: $fuel")
            }
    }
}

/** Input-only case capacitor or output-only generator. All sides share one tick allowance. */
internal class PowerBuffer(
    val capacity: Int,
    val output: Boolean = false,
) {
    var stored = 0
        private set
    private var tick = Long.MIN_VALUE
    private var sent = 0
    private var nextSide = 0
    var fraction = 0
        private set

    data class Snapshot(
        val stored: Int,
        val tick: Long,
        val sent: Int,
    )

    fun snapshot() = Snapshot(stored, tick, sent)

    fun rollback(state: Snapshot) {
        stored = state.stored
        tick = state.tick
        sent = state.sent
    }

    fun restore(
        amount: Int,
        remainder: Int = 0,
    ) {
        stored = amount.coerceIn(0, capacity)
        fraction = remainder.coerceIn(0, UNITS - 1)
    }

    fun add(
        amount: Int,
        simulate: Boolean = false,
    ): Int {
        val accepted = amount.coerceIn(0, capacity - stored)
        if (!simulate) stored += accepted
        return accepted
    }

    fun extract(
        now: Long,
        rate: Int,
        amount: Int,
        simulate: Boolean = false,
    ): Int {
        val used = if (now == tick) sent else 0
        val accepted = minOf(stored, amount, rate - used).coerceAtLeast(0)
        if (!simulate && accepted > 0) {
            tick = now
            sent = used + accepted
            stored -= accepted
        }
        return accepted
    }

    // Rotate after successful delivery. Reserve before calling a neighbour so nested pulls see the same budget.
    inline fun distribute(
        now: Long,
        rate: Int,
        sides: Int,
        deliver: (Int, Int) -> Int,
    ): Int {
        val start = nextSide
        var total = 0
        for (i in 0 until sides) {
            val index = (start + i) % sides
            val offered = extract(now, rate, rate)
            if (offered == 0) break
            var accepted = 0
            try {
                accepted = deliver(index, offered).coerceIn(0, offered)
            } finally {
                refund(offered - accepted)
            }
            if (accepted > 0) {
                nextSide = (index + 1) % sides
                total += accepted
            }
        }
        return total
    }

    fun refund(amount: Int) {
        stored += amount
        sent -= amount
    }

    fun consume(amount: Int): Boolean {
        val enough = stored >= amount
        stored = (stored - amount).coerceAtLeast(0)
        return enough
    }

    // Idle is billed by the server tick. Carry fractional FE between samples, even across CPU changes.
    fun work(
        fuel: Int,
        usage: CpuUsage,
    ): Boolean {
        val cpu = CpuPower.forFuel(fuel)
        val charge = usage.charged.coerceAtMost(usage.nominal.toULong())
        val units = (cpu.peak - cpu.idle) * (UNITS / fuel)
        val bounded = charge.coerceAtMost(((capacity + 1L) * fuel).toULong())
        val debt = fraction + bounded.toLong() * units
        fraction = (debt % UNITS).toInt()
        return consume((debt / UNITS).toInt())
    }

    companion object {
        // Common multiple of the six nominal fuel rates.
        private const val UNITS = 61440
        const val CASE_CAPACITY = 1280
    }
}
