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
import ru.lazyhat.compukters.minecraft.network.vec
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
    fun aimFollowsTheRunFromEitherEnd() {
        val eye = Vec3(2.0, 1.6, 1.0)

        fun distance(
            target: CablePoint,
            run: EthernetRun = line,
            reach: Double = 5.0,
        ) = WireGeometry.cursorMm(run, eye, target.vec().subtract(eye), reach)

        assertEquals(0, distance(a))
        assertEquals(1250, distance(a.copy(x = 1.25)))
        assertEquals(4200, distance(b.copy(z = .2)))
        assertEquals(200, distance(b.copy(z = .2), line.reversed()))
        assertEquals(4400, distance(c))
        assertEquals(0, distance(c, reach = 1.2))
        assertEquals(0, distance(a.copy(x = 1.0, z = 1.0)))
        assertEquals(0, distance(a.copy(x = 1.25), line.wind(1250)))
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
        assertTrue(contacts.all { it.point.y < 0 })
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
