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
import ru.lazyhat.compukters.core.device.runtime.actor.CpuUsage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CpuHeatTest {
    private fun cpu(
        fuel: Int,
        cooling: Cooling,
    ) = ComputerHardware.capture(
        ComputerHardware.Chassis.DESKTOP,
        fuel,
        cooling,
        listOf(512, null),
        listOf(8, null),
        List(4) { null },
    )

    private fun CpuHeat.run(
        cpu: ComputerHardware,
        ticks: Long = 10,
        busy: Boolean = true,
    ) {
        val nominal = cpu.nominalFuel * ticks
        val available = nominal * level.percent / 100
        sample(cpu, CpuUsage(level, ticks, if (busy) available.toULong() else 0uL, nominal, available))
    }

    @Test
    fun `a powered idle CPU stays safe even without a heatsink`() {
        val cpu = cpu(20480, Cooling.NONE)
        val heat = CpuHeat()
        repeat(600) { heat.run(cpu, busy = false) }
        assertTrue(heat.celsius in 49..50)
        assertEquals(CpuLevel.FULL, heat.level)
    }

    @Test
    fun `cumulative samples account for partial windows and do not round away short work`() {
        val cpu = cpu(2560, Cooling.PASSIVE)
        val split = CpuHeat()
        val batched = CpuHeat()
        repeat(30) { split.run(cpu, ticks = 1) }
        batched.run(cpu, ticks = 30)
        assertEquals(40, split.celsius)
        assertEquals(batched.celsius, split.celsius)
        split.run(cpu, ticks = 500, busy = false)
        assertTrue(split.celsius in 33..35)
    }

    @Test
    fun `a half busy Extreme can run on a passive heatsink without throttling`() {
        val cpu = cpu(20480, Cooling.PASSIVE)
        val heat = CpuHeat()
        repeat(300) {
            heat.sample(cpu, CpuUsage(heat.level, 10, 102400uL, 204800, 204800))
            assertEquals(CpuLevel.FULL, heat.level)
        }
        assertEquals(74, heat.celsius)
    }

    @Test
    fun `the first throttle step is at 90 and persists across a warm reload`() {
        val heat = CpuHeat()
        heat.restore(89, 100)
        assertEquals(CpuLevel.FULL, heat.level)
        heat.restore(90, 100)
        assertEquals(CpuLevel.P90, heat.level)
        heat.restore(89, heat.level.percent)
        assertEquals(CpuLevel.P90, heat.level)
        heat.restore(82, heat.level.percent)
        assertEquals(CpuLevel.FULL, heat.level)
        heat.restore(102, 100)
        assertEquals(CpuLevel.HALF, heat.level)
        heat.restore(105, 50)
        assertEquals(CpuLevel.HALF, heat.level)
    }

    @Test
    fun `full available work stabilizes with cooling and trips every bare processor`() {
        val expected = mapOf(1536 to 100, 2560 to 100, 5120 to 100, 10240 to 90, 20480 to 70)
        for ((fuel, percent) in expected) {
            val bare = cpu(fuel, Cooling.NONE)
            val passive = cpu(fuel, Cooling.PASSIVE)
            val air = cpu(fuel, Cooling.AIR)
            val hot = CpuHeat()
            val warm = CpuHeat()
            val cool = CpuHeat()
            repeat(120) {
                if (hot.celsius < CpuHeat.SHUTDOWN) hot.run(bare)
                warm.run(passive)
                cool.run(air)
            }
            assertEquals(CpuHeat.SHUTDOWN, hot.celsius)
            repeat(240) {
                warm.run(passive)
                cool.run(air)
                assertEquals(percent, warm.level.percent, "passive CPU $fuel")
                assertTrue(cool.celsius < warm.celsius && warm.celsius < CpuHeat.SHUTDOWN)
                assertEquals(CpuLevel.FULL, cool.level)
            }
            repeat(60) { warm.run(passive, busy = false) }
            assertEquals(CpuLevel.FULL, warm.level)
        }
    }
}
