/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.core.device.runtime.actor

import ru.lazyhat.compukters.lang.runtime.vm.FleetClockTransport
import ru.lazyhat.compukters.lang.runtime.vm.FleetFuelSamples

/** Immutable boot rating. The optional hardware controller runs on the server owner thread. */
class CpuProfile(
    val nominalFuel: Int,
    val initialLevel: CpuLevel = CpuLevel.FULL,
    val onSample: ((CpuUsage) -> CpuLevel)? = null,
) {
    init {
        require(nominalFuel >= 768) { "a half-speed CPU must provide at least 384 fuel" }
    }
}

enum class CpuLevel(
    val percent: Int,
) {
    FULL(100),
    P90(90),
    P80(80),
    P70(70),
    P60(60),
    HALF(50),
}

/** Five increasing transition temperatures in the same units as the hardware sensor. */
class CpuThrottle(
    transitions: List<Int>,
    private val hysteresis: Int,
) {
    private val rising = transitions.toIntArray()

    init {
        require(hysteresis > 0 && rising.size == CpuLevel.entries.size - 1)
        require(rising.indices.drop(1).all { rising[it] > rising[it - 1] })
    }

    fun level(
        current: CpuLevel,
        temperature: Int,
    ): CpuLevel {
        var index = current.ordinal
        while (index < rising.size && temperature >= rising[index]) index++
        while (index > 0 && temperature.toLong() <= rising[index - 1].toLong() - hysteresis) index--
        return CpuLevel.entries[index]
    }
}

/** Completed charges can straddle the sampling boundary. Only the normalized loads are clamped. */
data class CpuUsage(
    val level: CpuLevel,
    val ticks: Long,
    val charged: ULong,
    val nominal: Long,
    val available: Long,
) {
    val nominalLoad: Double get() = (charged.toDouble() / nominal).coerceAtMost(1.0)
    val utilization: Double get() = (charged.toDouble() / available).coerceAtMost(1.0)
}

internal class FleetCpu(
    private val profile: CpuProfile,
) {
    private var level = profile.initialLevel
    private var previous = 0L
    private var ticks = 0L
    private var available = 0L
    var machine = -1L
        private set

    // Called once per powered frame, before the first publication attempt, even for an idle CPU.
    fun grant(
        handle: Long,
        ceiling: Int,
    ): Int {
        val grant = minOf(ceiling.toLong(), profile.nominalFuel.toLong() * level.percent / 100).toInt()
        if (profile.onSample != null) {
            if (machine != handle) {
                detach()
                machine = handle
            }
            ticks++
            available += grant
        }
        return grant
    }

    fun detach() {
        machine = -1
        previous = 0
        ticks = 0
        available = 0
    }

    fun pending() = ticks != 0L

    fun accept(
        handle: Long,
        total: Long,
    ) {
        if (machine != handle) return detach()
        if (!pending()) return
        val usage = CpuUsage(level, ticks, (total - previous).toULong(), profile.nominalFuel * ticks, available)
        previous = total
        ticks = 0
        available = 0
        level = checkNotNull(profile.onSample)(usage)
    }
}

/** One read across all dimensions. A busy read keeps every interval open until the next tick. */
internal class FleetCpuSampler(
    maximumActors: Int,
) {
    private val samples = FleetFuelSamples(maximumActors)
    private val rows = ArrayList<FleetCpu>()
    private var retry = false
    private var lastTick = -1L

    fun begin(tick: Long): Boolean {
        if (tick <= lastTick) return false
        lastTick = tick
        if (!retry && tick % 10L != 1L) return false
        samples.begin()
        rows.clear()
        return true
    }

    fun include(
        cpu: FleetCpu,
        machine: Long?,
    ) {
        if (!cpu.pending()) return
        if (cpu.machine != machine) return cpu.detach()
        samples.add(cpu.machine)
        rows.add(cpu)
    }

    fun read(transport: FleetClockTransport) {
        retry = rows.isNotEmpty() && !samples.read(transport)
        if (!retry) {
            for (index in rows.indices) rows[index].accept(samples.machine(index), samples.total(index))
        }
        rows.clear()
    }
}
