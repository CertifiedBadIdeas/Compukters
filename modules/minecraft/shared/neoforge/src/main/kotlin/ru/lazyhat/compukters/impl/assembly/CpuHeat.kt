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

import ru.lazyhat.compukters.core.device.computer.ComputerHardware
import ru.lazyhat.compukters.core.device.computer.ComputerHardware.Cooling
import ru.lazyhat.compukters.core.device.runtime.actor.CpuLevel
import ru.lazyhat.compukters.core.device.runtime.actor.CpuThrottle
import ru.lazyhat.compukters.core.device.runtime.actor.CpuUsage
import kotlin.math.exp

/** One thermal mass. The cooler changes heat loss, the CPU determines heat input. */
internal class CpuHeat {
    companion object {
        const val AMBIENT = 30
        const val RESTART = 75
        const val THROTTLE = 90
        const val SHUTDOWN = 105
        const val INTERVAL = 10

        // The largest single step changes steady-state rise by about 8 degrees on a passive heatsink.
        private val throttle = CpuThrottle(listOf(THROTTLE, 93, 96, 99, 102), hysteresis = 8)
        private const val IDLE_RISE = 4.0
        private const val PASSIVE_TIME_TICKS = 100.0
    }

    private var temperature = AMBIENT.toDouble()
    val celsius get() = temperature.toInt()
    var level = CpuLevel.FULL
        private set

    fun restore(
        degrees: Int,
        percent: Int,
    ) {
        temperature = degrees.coerceIn(AMBIENT, SHUTDOWN).toDouble()
        val previous = CpuLevel.entries.firstOrNull { it.percent == percent } ?: CpuLevel.FULL
        level = throttle.level(previous, celsius)
    }

    fun sample(
        cpu: ComputerHardware,
        usage: CpuUsage,
    ) {
        // Equilibrium rise above ambient at full nominal work with a passive heatsink.
        val fullRise =
            when (cpu.nominalFuel) {
                1536 -> 33.0
                2560 -> 40.0
                5120 -> 52.0
                10240 -> 66.0
                20480 -> 85.0
                else -> error("Unsupported replaceable CPU")
            }
        val rise = IDLE_RISE + (fullRise - IDLE_RISE) * usage.nominalLoad
        advance(cpu.cooling, rise, usage.ticks)
    }

    fun cool(cooling: Cooling) = advance(cooling, 0.0, INTERVAL.toLong())

    private fun advance(
        cooling: Cooling,
        rise: Double,
        ticks: Long,
    ) {
        val conductance =
            when (cooling) {
                Cooling.NONE -> 0.2
                Cooling.PASSIVE -> 1.0
                Cooling.AIR -> 2.0
            }
        // Exact solution for constant average power, including short first samples and busy retries.
        val target = AMBIENT + rise / conductance
        val retention = exp(-ticks * conductance / PASSIVE_TIME_TICKS)
        temperature = (target + (temperature - target) * retention).coerceIn(AMBIENT.toDouble(), SHUTDOWN.toDouble())
        level = throttle.level(level, celsius)
    }
}
