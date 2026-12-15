/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WireInteractionTest {
    private val a = CablePoint(0.0, 0.0, 0.0)
    private val b = CablePoint(4.0, 0.0, 0.0)
    private val c = CablePoint(4.0, 0.0, .4)
    private val line =
        EthernetRun(
            1,
            CableEnd(a, Termination.CUT),
            CableEnd(c, Termination.CUT),
            listOf(CableSpan(listOf(a, b)), CableSpan(listOf(b, c))),
        )

    @Test
    fun recoveryRemovesOneMarkedSectionFromEitherEnd() {
        for (run in listOf(line, line.reversed())) {
            val remaining = requireNotNull(run.afterRecoveryStep(123L))
            assertEquals(run.spans.drop(1), remaining.spans)
            assertEquals(b, remaining.start.point)
            assertEquals(run.spans.first().mm, run.mm - remaining.mm)
            assertEquals(null, remaining.afterRecoveryStep(123L))
        }
    }

    @Test
    fun rightAngleKeepsItsDiameterUntilTheBend() {
        for (run in listOf(line, line.reversed())) {
            val vertices = WireMesh.build(run, 0)
            // Inspect a single cross section at the tangent point, excluding the arc beyond it.
            val tangentX = b.x - 3 * CableRouting.RADIUS
            val straight = vertices.map { it.point }.filter { kotlin.math.abs(it.x - tangentX) < .004 }
            assertTrue(straight.isNotEmpty())
            assertEquals(2 * CableRouting.RADIUS, straight.maxOf { it.z } - straight.minOf { it.z }, .001)
            for (v in vertices) {
                val n = Vec3(v.nx.toDouble(), v.ny.toDouble(), v.nz.toDouble())
                assertEquals(1.0, n.length(), .00001)
            }
        }
    }

    @Test
    fun plugHasFlatSidesAndRaisedLatch() {
        val plug = line.copy(start = line.start.copy(kind = Termination.PLUG))
        val loose = WireMesh.build(plug, 0)
        val connected = WireMesh.build(plug.copy(start = plug.start.copy(jack = EthernetJack(1, 0, false))), 0)

        fun gold(color: Int) = (color shr 16 and 255) > 120 && (color and 255) < 110
        val contacts = loose.filter { gold(it.color) }
        assertEquals(8 * 24, contacts.size)
        assertTrue(contacts.all { it.point.y < 0 && it.point.x < 0 })
        assertTrue(loose.minOf { it.point.x } < -.09)
        assertTrue(connected.minOf { it.point.x } >= 0)
        assertTrue(connected.none { gold(it.color) })
        assertTrue(loose.none { it.point.x < .05 && it.color and 255 > 130 && (it.color shr 16 and 255) < 100 })
        val points = loose.map { it.point }.filter { it.x < .19 }
        assertTrue(points.maxOf { it.z } - points.minOf { it.z } >= .14)
        assertTrue(points.maxOf { it.y } > .08)
        assertTrue(
            points
                .filter { it.z == points.maxOf { p -> p.z } }
                .map { it.y }
                .distinct()
                .size >= 2,
        )
    }
}
