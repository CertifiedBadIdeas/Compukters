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
    val tickNanos: Long = 50_000_000,
    val nominalInstructionsPerComputerPerTick: Int = DEFAULT_NOMINAL_INSTRUCTIONS,
) {
    init {
        require(hostSharePercent in 1..100) { "host share must be 1..100 percent" }
        require(tickNanos > 0) { "tick duration must be positive" }
        require(nominalInstructionsPerComputerPerTick > 0) { "nominal computer credit must be positive" }
    }

    companion object {
        const val DEFAULT_NOMINAL_INSTRUCTIONS = 65_536
    }
}

/** Physical worker time and calibration are independent of each computer's logical speed. */
class VmCapacityGovernor(
    private val config: VmCapacityGovernorConfig = VmCapacityGovernorConfig(),
) {
    var calibratedCapacity: Long = 0
        private set
    var fallbackReason: String? = "calibration pending"
        private set
    var measuredWorkers: Int = 0
        private set
    val hostTimeBudgetNanos: Long =
        BigInteger
            .valueOf(config.tickNanos)
            .multiply(BigInteger.valueOf(config.hostSharePercent.toLong()))
            .divide(BigInteger.valueOf(100))
            .max(BigInteger.ONE)
            .toLong()

    internal fun computerLimit(maximum: Int): Int = minOf(config.nominalInstructionsPerComputerPerTick, maximum)

    fun calibrated(measurement: VmCapacityCalibration) {
        // The sample already includes all workers. Scale it once for the configured time allowance.
        calibratedCapacity =
            BigInteger
                .valueOf(measurement.retiredInstructions)
                .multiply(BigInteger.valueOf(hostTimeBudgetNanos))
                .divide(BigInteger.valueOf(measurement.elapsedNanos))
                .min(BigInteger.valueOf(Long.MAX_VALUE))
                .toLong()
        measuredWorkers = measurement.concurrentWorkers
        fallbackReason = null
    }

    fun calibrationFailed(reason: String) {
        require(reason.isNotBlank()) { "calibration failure reason must not be blank" }
        calibratedCapacity = 0
        measuredWorkers = 0
        fallbackReason = reason
    }
}
