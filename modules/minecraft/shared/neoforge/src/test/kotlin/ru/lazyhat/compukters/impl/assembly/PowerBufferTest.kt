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

import ru.lazyhat.compukters.core.device.runtime.actor.CpuLevel
import ru.lazyhat.compukters.core.device.runtime.actor.CpuUsage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PowerBufferTest {
    private fun bill(
        fuel: Int,
        active: Int,
        duration: Int = 10,
    ): Int {
        val buffer = PowerBuffer(2000)
        buffer.add(2000)
        val nominal = fuel * duration.toLong()
        assertTrue(buffer.consume(CpuPower.forFuel(fuel).idle * duration))
        assertTrue(buffer.work(fuel, CpuUsage(CpuLevel.FULL, duration.toLong(), (active * fuel).toULong(), nominal, nominal)))
        return 2000 - buffer.stored
    }

    @Test
    fun `idle and full costs follow installed CPU on incomplete and full samples`() {
        val fuels = listOf(768, 1536, 2560, 5120, 10240, 20480)
        for ((i, fuel) in fuels.withIndex()) {
            assertEquals(listOf(1, 2, 3, 5, 8, 12)[i] * 3, bill(fuel, 0, 3))
            assertEquals(listOf(2, 4, 8, 16, 32, 64)[i] * 10, bill(fuel, 10))
        }
        assertEquals(40, bill(768, 10) * 2)
        assertEquals(40, bill(1536, 10))
    }

    @Test
    fun `partial charges survive restore and use nominal capacity under throttling`() {
        val source = PowerBuffer(20)
        source.add(20)
        val sample = CpuUsage(CpuLevel.HALF, 1, 1280uL, 2560, 1280)
        assertTrue(source.work(2560, sample))
        val copy = PowerBuffer(20)
        copy.restore(source.stored, source.fraction)
        assertTrue(copy.work(2560, sample))
        assertEquals(15, copy.stored)
        assertFalse(copy.consume(16))
        assertEquals(0, copy.stored)
    }

    @Test
    fun `partial pushes simulations and rollbacks share one output budget`() {
        val buffer = PowerBuffer(2000, output = true)
        assertEquals(2000, buffer.add(2100))
        assertEquals(4, buffer.extract(1, 4, 50, simulate = true))
        val before = buffer.snapshot()
        assertEquals(2, buffer.extract(1, 4, 2))
        buffer.rollback(before)
        assertEquals(4, buffer.extract(1, 4, 4))
        buffer.refund(2)
        assertEquals(2, buffer.extract(1, 4, 3))
        assertEquals(0, buffer.extract(1, 4, 1))
        assertEquals(4, buffer.extract(2, 4, 8))
        assertEquals(1992, buffer.stored)
    }

    @Test
    fun `one coal sustains two fully loaded Nettops or one Starter without drawing down reserves`() {
        for (count in 1..2) {
            val source = PowerBuffer(2000, output = true)
            val fuel = if (count == 1) 1536 else 768
            val cpu = CpuPower.forFuel(fuel)
            val machines = List(count) { PowerBuffer(1280).apply { add(10 * cpu.peak) } }
            for (tick in 1L..1600L) {
                assertEquals(4, source.add(4))
                val sent =
                    source.distribute(tick, 4, 6) { side, offered ->
                        assertEquals(0, source.extract(tick, 4, 4))
                        machines.getOrNull(side)?.add(offered) ?: 0
                    }
                assertEquals(4, sent)
                for (machine in machines) {
                    assertTrue(machine.consume(cpu.idle))
                    if (tick % 10 == 0L) {
                        val nominal = fuel * 10L
                        assertTrue(machine.work(fuel, CpuUsage(CpuLevel.FULL, 10, nominal.toULong(), nominal, nominal)))
                    }
                }
            }
            assertEquals(0, source.stored)
            for (machine in machines) assertEquals(10 * cpu.peak, machine.stored)
        }
    }
}
