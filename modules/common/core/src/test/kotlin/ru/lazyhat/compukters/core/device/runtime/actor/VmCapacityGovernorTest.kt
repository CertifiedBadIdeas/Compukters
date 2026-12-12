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
    fun `changing host power only changes the throughput estimate`() {
        val governor = VmCapacityGovernor()
        assertEquals(2_500_000L, governor.hostTimeBudgetNanos)
        assertEquals(0L, governor.calibratedCapacity)
        assertEquals(65_536, governor.computerLimit(131_072))
        governor.calibrated(VmCapacityCalibration(1_000_000, 100_000_000, 2))
        assertEquals(25_000L, governor.calibratedCapacity)
        assertEquals(2, governor.measuredWorkers)
        assertEquals(65_536, governor.computerLimit(131_072))
        governor.calibrated(VmCapacityCalibration(20_000_000, 100_000_000, 8))
        assertEquals(500_000L, governor.calibratedCapacity)
        assertEquals(65_536, governor.computerLimit(131_072))
        governor.calibrationFailed("unavailable")
        assertEquals(0L, governor.calibratedCapacity)
        assertEquals(0, governor.measuredWorkers)
        assertEquals("unavailable", governor.fallbackReason)
        assertEquals(65_536, governor.computerLimit(131_072))
    }

    @Test
    fun `physical time scales independently of the configured nominal and maximum grants`() {
        for (share in listOf(1, 5, 20, 100)) {
            val config = VmCapacityGovernorConfig(hostSharePercent = share, nominalInstructionsPerComputerPerTick = 100)
            val governor = VmCapacityGovernor(config)
            assertEquals(500_000L * share, governor.hostTimeBudgetNanos)
            assertEquals(50, governor.computerLimit(50))
            assertEquals(100, governor.computerLimit(200))
        }
    }

    @Test
    fun `estimate saturates without overflowing intermediate calculations`() {
        val governor = VmCapacityGovernor(VmCapacityGovernorConfig(tickNanos = Long.MAX_VALUE, hostSharePercent = 100))
        governor.calibrated(VmCapacityCalibration(Long.MAX_VALUE, 1, 8))
        assertEquals(Long.MAX_VALUE, governor.calibratedCapacity)
        assertEquals(Long.MAX_VALUE, governor.hostTimeBudgetNanos)
    }
}
