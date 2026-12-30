/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.network
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EthernetRunTest {
    private val a = CablePoint(0.0, 0.0, 0.0)
    private val b = CablePoint(5.0, 0.0, 0.0)
    private val c = CablePoint(6.0, 0.0, 0.0)

    @Test fun onlyTailTakesSlack() {
        val first = CableSpan(listOf(a, b))
        val tail = assertNotNull(CableSolver(b, c, null, null, .0, emptyList()).fit(2.5))
        val wire = EthernetRun(1, CableEnd(a, Termination.PLUG), CableEnd(c, Termination.CUT), listOf(first, tail))
        assertEquals(7500, wire.mm)
        assertSame(first, wire.spans[0])
        assertEquals(b, tail.points.first())
        assertEquals(c, tail.points.last())
        assertNull(CableSolver(b, c, null, null, .0, emptyList()).fit(.9))
        val rest = assertNotNull(wire.afterRecoveryStep(123L))
        assertEquals(2500, rest.mm)
        assertSame(tail, rest.spans.single())
        assertNull(rest.afterRecoveryStep(123L))
    }

    @Test fun tooManyRisesRejectTheStrokeWithoutBuildingAnOversizeSpan() {
        val ridges = List(9) { a.copy(x = it * .5, y = if (it % 2 == 0) .0 else 7.0) }
        assertNull(CableRouting.span(ridges))
    }

    @Test fun independentEnds() {
        val coil = CableStock(50000, inner = Termination.PLUG)
        assertNull(coil.prepare(true))
        val (wire, rest) = coil.prepare(false)!!.prepare(true)!!.cut(6888)
        assertEquals(Termination.PLUG, wire.outer)
        assertEquals(Termination.CUT, wire.inner)
        assertEquals(CableStock(43112, inner = Termination.PLUG), rest)
        assertTrue(!CableStock(10001, reel = false).fitsInventory)
        assertFailsWith<IllegalArgumentException> { CableEnd(a, Termination.STRIPPED, EthernetJack(0, 0, false)) }
    }

    @Test fun twoPortsOnTheSameComputer() {
        val socket = EthernetJack(1L, 0, false)
        val start = CableEnd(a, Termination.PLUG, socket)
        val end = CableEnd(b, Termination.PLUG, socket.copy(socket = 1))
        val loop = EthernetRun(10, start, end, listOf(CableSpan(listOf(a, b))))
        assertEquals(loop, EthernetCodec.decode(EthernetCodec.encode(loop)))
        val expanded = loop.copy(end = end.copy(jack = socket.copy(socket = 4)))
        assertEquals(expanded, EthernetCodec.decode(EthernetCodec.encode(expanded)))
        assertFailsWith<IllegalArgumentException> { socket.copy(socket = 5) }
        assertFailsWith<IllegalArgumentException> { socket.copy(socket = 4, switch = true) }
        assertFailsWith<IllegalArgumentException> { loop.copy(end = end.copy(jack = socket)) }
    }

    @Test fun overlap() {
        val span = CableRouting.span(listOf(a, b)) { if (kotlin.math.abs(it.x - 2) < .03) .0625 else null }!!
        assertTrue(span.mm > 5000)
        assertEquals(.0625, span.points.maxOf { it.y })
    }

    @Test fun persistedWindingKeepsBothEndsAndExactLength() {
        val join = a.copy(x = .25004)
        val finish = b.copy(x = 4.50051)
        val wire =
            EthernetRun(
                9,
                CableEnd(a, Termination.ROUGH),
                CableEnd(finish, Termination.PLUG, EthernetJack(1, 1, false)),
                listOf(CableSpan(listOf(a, join)), CableSpan(listOf(join, finish))),
                winding = 754L,
            )
        val remaining = assertNotNull(wire.afterRecoveryStep(754L))
        assertEquals(4250, remaining.mm)
        assertSame(wire.spans.last(), remaining.spans.single())
        assertEquals(251, wire.mm - remaining.mm)
        val bytes = EthernetCodec.encode(remaining)
        assertEquals(remaining, EthernetCodec.decode(bytes))
        assertFails { EthernetCodec.decode(bytes.copyOf(bytes.size - 1)) }
        assertFails { EthernetCodec.decode(bytes + 0) }
        assertFails { EthernetCodec.decode(ByteArray(EthernetCodec.MAX_BYTES + 1)) }
        assertEquals(wire.mm, wire.reversed().mm)
        assertTrue(CableStock(50000, reel = true).fitsInventory)
        assertTrue(CableStock(10000, reel = false).fitsInventory)
    }

    @Test fun legacySlackIsNotAParkedCoil() {
        val span = CableSpan(listOf(a, b))
        val slack = EthernetRun(7, CableEnd(a, Termination.PLUG), CableEnd(b, Termination.CUT), listOf(span), coilMm = 700)
        for (line in listOf(slack, slack.copy(reel = true, parkedMm = 700))) {
            // v1 ended the fixed header at the winding token, before the new unsigned short.
            val bytes = EthernetCodec.encode(line)
            val legacy = byteArrayOf(1) + bytes.copyOfRange(1, 21) + bytes.copyOfRange(23, bytes.size)
            assertEquals(line, EthernetCodec.decode(legacy))
        }
        val loose = slack.copy(winding = 41L).parkRecovery(CableStock(15230, reel = false))
        assertEquals(15230, loose.parkedMm)
        assertEquals(20930, loose.mm)
        assertTrue(loose.parked)
        assertEquals(loose, EthernetCodec.decode(EthernetCodec.encode(loose)))
    }
}
