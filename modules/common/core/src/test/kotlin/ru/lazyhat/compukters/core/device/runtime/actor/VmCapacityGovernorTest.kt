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

import kotlin.test.Test
import kotlin.test.assertEquals

class VmCapacityGovernorTest {
    @Test
    fun `calibration uses measured concurrent work once and applies host share`() {
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(hostSharePercent = 10, safetyPercent = 50))
        governor.calibrated(VmCapacityCalibration(1_000_000, 100_000_000, concurrentWorkers = 4))

        assertEquals(25_000, governor.currentCapacity)
        assertEquals(4, governor.measuredWorkers)
        assertEquals(null, governor.fallbackReason)
    }

    @Test
    fun `failure retains bounded fallback and counters saturate explicitly`() {
        val governor = VmCapacityGovernor()
        governor.calibrationFailed("native sample unavailable")
        assertEquals(8_192, governor.currentCapacity)
        assertEquals("native sample unavailable", governor.fallbackReason)

        governor.calibrated(VmCapacityCalibration(Long.MAX_VALUE, 1, 1))
        assertEquals(Long.MAX_VALUE, governor.currentCapacity)
    }

    @Test
    fun `governor needs sustained pressure and restores slowly`() {
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(hostSharePercent = 100, safetyPercent = 100, fallbackCapacity = 1))
        governor.calibrated(VmCapacityCalibration(10_000, 50_000_000, 1))
        repeat(3) { governor.observeTick(hadDemand = true, deadlineOverrun = true) }
        assertEquals(10_000, governor.currentCapacity)
        governor.observeTick(hadDemand = true, deadlineOverrun = true)
        assertEquals(8_000, governor.currentCapacity)
        repeat(99) { governor.observeTick(hadDemand = true, deadlineOverrun = false) }
        assertEquals(8_000, governor.currentCapacity)
        governor.observeTick(hadDemand = true, deadlineOverrun = false)
        assertEquals(8_400, governor.currentCapacity)
        repeat(100) { governor.observeTick(hadDemand = false, deadlineOverrun = false) }
        assertEquals(8_400, governor.currentCapacity)
    }

    @Test
    fun `governor keeps a conservative progress floor under persistent deadline misses`() {
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(hostSharePercent = 100, safetyPercent = 100))
        governor.calibrated(VmCapacityCalibration(100_000, 50_000_000, 8))
        repeat(200) { governor.observeTick(hadDemand = true, deadlineOverrun = true) }
        assertEquals(8_192, governor.currentCapacity)

        governor.calibrated(VmCapacityCalibration(100, 50_000_000, 8))
        repeat(200) { governor.observeTick(hadDemand = true, deadlineOverrun = true) }
        assertEquals(100, governor.currentCapacity)
    }

    @Test
    fun `growth requires actual retirements and contention across multiple ticks`() {
        val governor = calibratedGovernor()
        repeat(12) {
            governor.observeTick(true, false, requestedInstructions = 1_000, retiredInstructions = 1_000)
        }
        repeat(12) {
            governor.observeTick(true, false, requestedInstructions = 10_000, retiredInstructions = 200)
        }
        assertEquals(1_000, governor.currentCapacity)
        repeat(3) { governor.observeTick(true, false, 10_000, 1_000) }
        assertEquals(1_000, governor.currentCapacity)
        governor.observeTick(true, false, 10_000, 0)
        assertEquals(1_500, governor.currentCapacity)
        assertEquals(1_000, governor.calibratedCapacity)
        assertEquals(2_500_000, governor.hostTimeBudgetNanos)
    }

    @Test
    fun `extra credit is bounded by demand and withdrawn on exhaustion or idle`() {
        val governor = calibratedGovernor()
        repeat(8) { governor.observeTick(true, false, 1_100, 1_000) }
        assertEquals(1_100, governor.currentCapacity)
        governor.observeTick(true, true, 1_100, 1_100)
        assertEquals(1_000, governor.currentCapacity)
        repeat(100) { governor.observeTick(true, false, 100_000, governor.currentCapacity) }
        assertEquals(8_000, governor.currentCapacity)
        repeat(4) { governor.observeTick(true, false, 100_000, 10) }
        assertEquals(4_000, governor.currentCapacity)
        governor.observeTick(false, false)
        assertEquals(1_000, governor.currentCapacity)
    }

    @Test
    fun `fallback and reduced budgets cannot be boosted by excess demand`() {
        val governor = calibratedGovernor()
        repeat(4) { governor.observeTick(true, true, 2_000, 1_000) }
        repeat(20) { governor.observeTick(true, false, 2_000, 800) }
        assertEquals(800, governor.currentCapacity)
        governor.calibrationFailed("unavailable")
        repeat(20) { governor.observeTick(true, false, 2_000, 1) }
        assertEquals(1, governor.currentCapacity)
    }

    @Test
    fun `alternating timer waits allow growth but stale pressure cannot survive recalibration`() {
        val governor = calibratedGovernor()
        repeat(2) {
            governor.observeTick(true, false, 10_000, 900)
            governor.observeTick(true, false, 10_000, 0)
        }
        assertEquals(1_500, governor.currentCapacity)
        repeat(3) { governor.observeTick(true, false, 10_000, 1_500) }
        governor.calibrated(VmCapacityCalibration(80_000, 50_000_000, 1))
        governor.observeTick(true, false, 10_000, 2_000)
        assertEquals(2_000, governor.currentCapacity)
    }

    @Test
    fun `large calibrated capacities grow without overflowing`() {
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(hostSharePercent = 100, safetyPercent = 100))
        governor.calibrated(VmCapacityCalibration(Long.MAX_VALUE - 1, 50_000_000, 1))
        repeat(8) { governor.observeTick(true, false, Long.MAX_VALUE, governor.currentCapacity) }
        assertEquals(Long.MAX_VALUE, governor.currentCapacity)
    }

    @Test
    fun `spare capacity permits a bounded burst only after sustained use of nominal credit`() {
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(nominalInstructionsPerComputerPerTick = 100))
        val calibration = VmCapacityCalibration(40_000, 50_000_000, 1)
        repeat(4) { governor.observeTick(true, false, 100, 100) }
        assertEquals(100, governor.computerLimit(200))
        governor.calibrated(calibration)
        repeat(4) { governor.observeTick(true, false, 100, 89) }
        assertEquals(100, governor.computerLimit(200))
        repeat(3) { governor.observeTick(true, false, 100, 100) }
        assertEquals(100, governor.computerLimit(200))
        governor.observeTick(true, false, 100, 0)
        assertEquals(200, governor.computerLimit(200))
        repeat(8) { governor.observeTick(true, false, 200, 110) }
        assertEquals(200, governor.computerLimit(200))
        assertEquals(50, governor.computerLimit(50))
        assertEquals(1_000L, governor.currentCapacity)
        assertEquals(2_500_000L, governor.hostTimeBudgetNanos)
        governor.observeTick(true, true, 200, 200)
        assertEquals(100, governor.computerLimit(200))

        repeat(4) { governor.observeTick(true, false, 100, 100) }
        governor.observeTick(false, false)
        assertEquals(100, governor.computerLimit(200))
        repeat(4) { governor.observeTick(true, false, 100, 100) }
        governor.calibrated(calibration)
        assertEquals(100, governor.computerLimit(200))
        repeat(4) { governor.observeTick(true, false, 200, 110, runnableComputers = 2) }
        assertEquals(100, governor.computerLimit(200))
    }

    private fun calibratedGovernor() =
        VmCapacityGovernor(VmCapacityGovernorConfig(fallbackCapacity = 1)).apply {
            calibrated(VmCapacityCalibration(40_000, 50_000_000, 1))
        }
}
