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
        val tail = assertNotNull(CableRouting.slack(CableSpan(listOf(b, c)), 1.5))
        val wire = EthernetRun(1, CableEnd(a, Termination.PLUG), CableEnd(c, Termination.CUT), listOf(first, tail))
        assertEquals(7500, wire.mm)
        assertSame(first, wire.spans[0])
        assertTrue(tail.points.all { it.x >= b.x })
        assertNull(CableRouting.slack(CableSpan(listOf(b, c.copy(x = 5.1))), 1.5))
        for (step in 1..29)assertEquals(7500 - step * 250, wire.wind(step * 250).mm)
    }

    @Test fun independentEnds() {
        val coil = CableStock(50000, inner = Termination.PLUG)
        assertNull(coil.prepare(true))
        val (wire, rest) = coil.prepare(false)!!.prepare(true)!!.cut(6888)
        assertEquals(Termination.PLUG, wire.outer)
        assertEquals(Termination.CUT, wire.inner)
        assertEquals(CableStock(43112, inner = Termination.PLUG), rest)
        assertEquals(3, CableStock(23000, reel = false).slots)
        assertFailsWith<IllegalArgumentException> { CableEnd(a, Termination.STRIPPED, EthernetJack(0, 0, false)) }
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
        val remaining = wire.wind(250)
        assertEquals(4251, remaining.mm)
        val bytes = EthernetCodec.encode(remaining)
        assertEquals(remaining, EthernetCodec.decode(bytes))
        assertFails { EthernetCodec.decode(bytes.copyOf(bytes.size - 1)) }
        assertFails { EthernetCodec.decode(bytes + 0) }
        assertFails { EthernetCodec.decode(ByteArray(EthernetCodec.MAX_BYTES + 1)) }
        assertEquals(wire.mm, wire.reversed().mm)
        assertEquals(5, CableStock(50000, reel = false).slots)
        assertEquals(1, CableStock(10000, reel = false).slots)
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
