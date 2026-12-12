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

package ru.lazyhat.compukters.core.device.runtime.actor

import java.math.BigInteger

data class VmCapacityCalibration(
    val retiredInstructions: Long,
    val elapsedNanos: Long,
    val concurrentWorkers: Int,
) {
    init {
        require(retiredInstructions > 0) { "calibration must retire Guest instructions" }
        require(elapsedNanos > 0) { "calibration duration must be positive" }
        require(concurrentWorkers > 0) { "calibration worker count must be positive" }
    }
}

data class VmCapacityGovernorConfig(
    val hostSharePercent: Int = 5,
    val safetyPercent: Int = 50,
    val fallbackCapacity: Long = 8_192,
    val tickNanos: Long = 50_000_000,
    val nominalInstructionsPerComputerPerTick: Int = DEFAULT_NOMINAL_INSTRUCTIONS,
) {
    init {
        require(hostSharePercent in 1..100) { "host share must be 1..100 percent" }
        require(safetyPercent in 1..100) { "safety factor must be 1..100 percent" }
        require(fallbackCapacity > 0) { "fallback capacity must be positive" }
        require(tickNanos > 0) { "tick duration must be positive" }
        require(nominalInstructionsPerComputerPerTick > 0) { "nominal computer credit must be positive" }
    }

    companion object {
        const val DEFAULT_NOMINAL_INSTRUCTIONS = 65_536
    }
}

/**
 * Starts at the measured concurrent throughput scaled by the configured share and safety margin.
 * Only instruction credit adapts. Rust enforces the same time allowance on each worker throughout.
 */
class VmCapacityGovernor(
    private val config: VmCapacityGovernorConfig = VmCapacityGovernorConfig(),
) {
    var calibratedCapacity: Long = config.fallbackCapacity
        private set
    var currentCapacity: Long = config.fallbackCapacity
        private set
    var fallbackReason: String? = "calibration pending"
        private set
    var measuredWorkers: Int = 0
        private set
    val minimumCapacity: Long
        get() = minOf(calibratedCapacity, config.fallbackCapacity)
    val hostTimeBudgetNanos: Long =
        BigInteger
            .valueOf(config.tickNanos)
            .multiply(BigInteger.valueOf(config.hostSharePercent.toLong()))
            .divide(BigInteger.valueOf(100))
            .max(BigInteger.ONE)
            .toLong()
    private var overrunStreak = 0
    private var headroomStreak = 0
    private var saturatedTicks = 0
    private var busyTicks = 0
    private var burstAllowed = false
    private var peakRetired = 0L
    private var maximumCapacity = config.fallbackCapacity

    // A fleet-wide ceiling keeps the compact roster and deterministic native split intact.
    internal fun computerLimit(maximum: Int): Int =
        if (burstAllowed) maximum else minOf(config.nominalInstructionsPerComputerPerTick, maximum)

    fun calibrated(measurement: VmCapacityCalibration) {
        val throughput = BigInteger.valueOf(measurement.retiredInstructions).multiply(BigInteger.valueOf(config.tickNanos))
        val numerator =
            throughput
                .multiply(BigInteger.valueOf(config.hostSharePercent.toLong()))
                .multiply(BigInteger.valueOf(config.safetyPercent.toLong()))
        val denominator = BigInteger.valueOf(measurement.elapsedNanos).multiply(BigInteger.valueOf(10_000))
        val result = numerator.divide(denominator).max(BigInteger.ONE).min(BigInteger.valueOf(Long.MAX_VALUE))
        calibratedCapacity = result.toLong()
        maximumCapacity = result.multiply(BigInteger.valueOf(MAXIMUM_MULTIPLIER)).min(BigInteger.valueOf(Long.MAX_VALUE)).toLong()
        currentCapacity = calibratedCapacity
        measuredWorkers = measurement.concurrentWorkers
        fallbackReason = null
        burstAllowed = false
        overrunStreak = 0
        resetWindow()
    }

    fun calibrationFailed(reason: String) {
        require(reason.isNotBlank()) { "calibration failure reason must not be blank" }
        calibratedCapacity = config.fallbackCapacity
        maximumCapacity = calibratedCapacity
        currentCapacity = config.fallbackCapacity
        measuredWorkers = 0
        fallbackReason = reason
        burstAllowed = false
        overrunStreak = 0
        resetWindow()
    }

    // Keep the original entry point for callers without native retirement counters.
    fun observeTick(
        hadDemand: Boolean,
        deadlineOverrun: Boolean,
    ) = observeTick(hadDemand, deadlineOverrun, 0, 0)

    internal fun observeTick(
        hadDemand: Boolean,
        deadlineOverrun: Boolean,
        requestedInstructions: Long,
        retiredInstructions: Long,
        runnableComputers: Int = 1,
    ) {
        if (!hadDemand || deadlineOverrun) {
            // Extra credit is speculative. A single exhausted worker revokes it immediately.
            burstAllowed = false
            currentCapacity = minOf(currentCapacity, calibratedCapacity)
            resetWindow()
            if (!hadDemand) {
                overrunStreak = 0
            } else if (++overrunStreak >= OVERRUN_TICKS) {
                currentCapacity = (currentCapacity - maxOf(1, currentCapacity / 5)).coerceAtLeast(minimumCapacity)
                overrunStreak = 0
            }
            return
        }

        overrunStreak = 0
        if (currentCapacity < calibratedCapacity) {
            if (++headroomStreak >= RECOVERY_TICKS) {
                currentCapacity += minOf(maxOf(1, currentCapacity / 20), calibratedCapacity - currentCapacity)
                resetWindow()
            }
            return
        }
        if (fallbackReason != null) return

        // Periodic programs can alternate between spending the full grant and waiting for a timer.
        // Count actual retirement, since every runnable computer requests its entire entitlement.
        // Measure burst demand against the normal grant even while boosted.
        // Measuring against the larger ceiling would repeatedly slow a steady
        // program that needs slightly more than its nominal allowance.
        val nominal =
            minOf(requestedInstructions, currentCapacity, runnableComputers.toLong() * config.nominalInstructionsPerComputerPerTick)
        if (nominal > 0 && retiredInstructions >= nominal - nominal / 10) busyTicks++
        if (requestedInstructions > currentCapacity && retiredInstructions >= currentCapacity - currentCapacity / 10) {
            saturatedTicks++
        }
        peakRetired = maxOf(peakRetired, retiredInstructions)
        if (++headroomStreak < WINDOW_TICKS) return
        burstAllowed = busyTicks >= WINDOW_TICKS / 2
        val limit = minOf(requestedInstructions, maximumCapacity)
        if (saturatedTicks >= WINDOW_TICKS / 2 && limit > currentCapacity) {
            currentCapacity += minOf(maxOf(1, currentCapacity / 2), limit - currentCapacity)
        } else if (peakRetired < currentCapacity / 2) {
            currentCapacity = maxOf(calibratedCapacity, currentCapacity / 2)
        }
        resetWindow()
    }

    private fun resetWindow() {
        headroomStreak = 0
        saturatedTicks = 0
        busyTicks = 0
        peakRetired = 0
    }

    private companion object {
        const val WINDOW_TICKS = 4
        const val MAXIMUM_MULTIPLIER = 8L
        const val OVERRUN_TICKS = 4
        const val RECOVERY_TICKS = 100
    }
}
