/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */
package ru.lazyhat.compukters.core.device.runtime.actor

import ru.lazyhat.compukters.lang.runtime.vm.FleetClockTransport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FleetCpuTest {
    @Test
    fun `one busy cohort keeps partial and idle intervals and applies all levels together`() {
        val readings = mutableListOf<CpuUsage>()
        val active =
            FleetCpu(
                CpuProfile(1536, CpuLevel.HALF) {
                    readings.add(it)
                    CpuLevel.FULL
                },
            )
        val idle =
            FleetCpu(
                CpuProfile(768) {
                    readings.add(it)
                    CpuLevel.HALF
                },
            )
        val sampler = FleetCpuSampler(2)
        var calls = 0
        val transport =
            FleetClockTransport { packet, length ->
                calls++
                assertEquals(1, packet.operation)
                assertEquals(40, length)
                assertEquals(12L, packet.storage.getLong(8))
                assertEquals(7L, packet.storage.getLong(24))
                if (calls == 1) {
                    false
                } else {
                    packet.storage.putLong(16, 7680)
                    true
                }
            }

        for (tick in 1L..11L) {
            if (sampler.begin(tick)) {
                sampler.include(active, 12)
                sampler.include(idle, 7)
                sampler.read(transport)
            }
            assertTrue(readings.isEmpty())
            if (tick >= 2) assertEquals(768, active.grant(12, 4096))
            if (tick >= 8) assertEquals(768, idle.grant(7, 4096))
        }
        assertFalse(sampler.begin(11))
        assertTrue(sampler.begin(12))
        sampler.include(active, 12)
        sampler.include(idle, 7)
        sampler.read(transport)
        assertEquals(2, calls)
        assertEquals(10L, readings[0].ticks)
        assertEquals(0.5, readings[0].nominalLoad)
        assertEquals(1.0, readings[0].utilization)
        assertEquals(4L, readings[1].ticks)
        assertEquals(0.0, readings[1].nominalLoad)
        assertEquals(1536, active.grant(12, 4096))
        assertEquals(384, idle.grant(7, 4096))
        assertFalse(sampler.begin(13))
        assertTrue(sampler.begin(21))
    }

    @Test
    fun `charges wrap and detached counters cannot leak into a new interval`() {
        val readings = mutableListOf<CpuUsage>()
        val cpu =
            FleetCpu(
                CpuProfile(1024) {
                    readings.add(it)
                    it.level
                },
            )
        assertEquals(1024, cpu.grant(1, 4096))
        cpu.accept(1, -2)
        cpu.accept(1, -2)
        cpu.grant(1, 4096)
        cpu.accept(1, 1)
        cpu.grant(1, 4096)
        cpu.accept(-1, 0)
        cpu.grant(2, 4096)
        cpu.grant(3, 4096)
        cpu.accept(3, 7)
        assertEquals(listOf(ULong.MAX_VALUE - 1uL, 3uL, 7uL), readings.map { it.charged })
        assertEquals(1.0, readings.first().nominalLoad)
        assertEquals(1L, readings.last().ticks)
    }

    @Test
    fun `operator clamp and floor preserve guest ratings without thermal readers`() {
        val sampler = FleetCpuSampler(1)
        val cpu = FleetCpu(CpuProfile(Int.MAX_VALUE, CpuLevel.P90))
        assertEquals(4096, cpu.grant(7, 4096))
        assertEquals(1932735282, cpu.grant(7, Int.MAX_VALUE))
        assertTrue(sampler.begin(11))
        sampler.include(cpu, 7)
        sampler.read { _, _ -> error("no consumer") }
    }

    @Test
    fun `thermal transitions use separate heating and cooling thresholds`() {
        val throttle = CpuThrottle(listOf(70, 75, 80, 85, 90), 3)
        assertEquals(CpuLevel.P90, throttle.level(CpuLevel.FULL, 70))
        assertEquals(CpuLevel.P90, throttle.level(CpuLevel.P90, 68))
        assertEquals(CpuLevel.FULL, throttle.level(CpuLevel.P90, 67))
        assertEquals(CpuLevel.HALF, throttle.level(CpuLevel.FULL, 93))
        assertEquals(CpuLevel.P70, throttle.level(CpuLevel.HALF, 80))
        assertEquals(CpuLevel.FULL, throttle.level(CpuLevel.HALF, 60))
    }
}
