/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.network

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class Termination { CUT, ROUGH, STRIPPED, PLUG }

data class CableStock(
    val mm: Int,
    val outer: Termination = Termination.CUT,
    val inner: Termination = Termination.CUT,
    val reel: Boolean = true,
    val color: Int = 0,
) {
    init {
        require(mm in 1..50000 && color in 0..4)
    }

    val slots get() = if (reel) 1 else (mm + 9999) / 10000

    fun prepare(crimp: Boolean): CableStock? =
        when {
            crimp && outer == Termination.STRIPPED -> copy(outer = Termination.PLUG)
            !crimp && outer in listOf(Termination.CUT, Termination.ROUGH) -> copy(outer = Termination.STRIPPED)
            else -> null
        }

    fun cut(
        length: Int,
        rough: Boolean = false,
    ): Pair<CableStock, CableStock?> {
        require(length in 1..mm)
        if (length == mm) return copy(reel = false) to null
        val cut = if (rough) Termination.ROUGH else Termination.CUT
        return copy(mm = length, inner = cut, reel = false) to copy(mm = mm - length, outer = cut)
    }
}

data class CablePoint(
    val x: Double,
    val y: Double,
    val z: Double,
) {
    init {
        require(abs(x) <= 30000001 && abs(z) <= 30000001 && abs(y) <= 32768)
    }

    operator fun plus(b: CablePoint) = CablePoint(x + b.x, y + b.y, z + b.z)

    operator fun minus(b: CablePoint) = CablePoint(x - b.x, y - b.y, z - b.z)

    operator fun times(t: Double) = CablePoint(x * t, y * t, z * t)

    fun dot(b: CablePoint) = x * b.x + y * b.y + z * b.z

    fun norm() = sqrt(dot(this))

    fun distance(b: CablePoint) = (this - b).norm()

    fun toward(
        b: CablePoint,
        t: Double,
    ) = this + (b - this) * t

    fun closest(
        a: CablePoint,
        b: CablePoint,
    ): CablePoint {
        val d = b - a
        return a.toward(b, ((this - a).dot(d) / d.dot(d).coerceAtLeast(1e-12)).coerceIn(0.0, 1.0))
    }
}

/** Socket indices 0..1 on a computer and 0..3 clockwise on the switch. */
data class EthernetJack(
    val block: Long,
    val socket: Int,
    val switch: Boolean,
) {
    init {
        require(socket in 0..(if (switch) 3 else 1))
    }
}

data class CableEnd(
    val point: CablePoint,
    val kind: Termination,
    val jack: EthernetJack? = null,
) {
    init {
        require(jack == null || kind == Termination.PLUG)
    }
}

data class CableSpan(
    val points: List<CablePoint>,
) {
    init {
        require(points.size in 2..384)
    }

    val metres = points.zipWithNext { a, b -> a.distance(b) }.sum()

    init {
        require(metres > 0.0 && metres <= 50.001)
    }

    val mm get() = (metres * 1000).roundToInt()

    /** Return the actual remaining polyline without re-routing untouched bends. */
    fun skip(distance: Double): CableSpan {
        var rest = distance
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val len = a.distance(b)
            if (rest < len - 1e-8) return CableSpan(listOf(a.toward(b, rest / len)) + points.drop(i))
            rest = (rest - len).coerceAtLeast(0.0)
        }
        error("No remaining span")
    }
}

data class EthernetRun(
    val id: Long,
    val start: CableEnd,
    val end: CableEnd,
    val spans: List<CableSpan>,
    val color: Int = 0,
    val coilMm: Int = 0,
    val reel: Boolean = false,
    val winding: Long = 0,
    // Portion of coilMm actually resting in a coil or on a reel. Excludes slack from unplugging.
    val parkedMm: Int = if (reel || spans.isEmpty()) coilMm else 0,
) {
    val metres = spans.sumOf { it.metres }
    val mm = (metres * 1000).roundToInt() + coilMm

    init {
        require(parkedMm in 0..coilMm && (parkedMm == 0 || winding == 0L))
        require(id > 0 && color in 0..4 && coilMm in 0..50000 && mm in 1..50000)
        require(spans.size <= 256 && spans.sumOf { it.points.size } <= 4096)
        require(start.jack == null || start.jack.block != end.jack?.block)
        require(start.jack?.switch != true || end.jack?.switch != true)
        if (spans.isEmpty()) {
            require(start.point == end.point && start.jack == null && end.jack == null)
        } else {
            require(spans.first().points.first() == start.point && spans.last().points.last() == end.point)
            require(spans.zipWithNext().all { (a, b) -> a.points.last() == b.points.first() })
        }
    }

    val parked get() = parkedMm > 0 || reel

    /** Store the recovered portion at the working end without cutting or rerouting the cable. */
    fun parkRecovery(held: CableStock): EthernetRun {
        require(winding != 0L && start.jack == null && !parked)
        return reversed().copy(coilMm = coilMm + held.mm, parkedMm = held.mm, reel = held.reel, winding = 0)
    }

    fun reversed() = copy(start = end, end = start, spans = spans.asReversed().map { CableSpan(it.points.asReversed()) })

    fun stock() = CableStock(mm, start.kind, end.kind, reel, color)

    fun wind(distance: Int): EthernetRun {
        require(coilMm == 0 && distance in 1 until mm)
        var rest = distance / 1000.0
        var i = 0
        while (i < spans.size && rest >= spans[i].metres - 1e-8) {
            rest -= spans[i++].metres
        }
        val left = spans.drop(i).toMutableList()
        if (rest > 1e-8) left[0] = left[0].skip(rest)
        return copy(
            start = start.copy(point = left.first().points.first(), jack = null),
            spans = left,
        ).also { check(it.mm == mm - distance) }
    }
}

object CableRouting {
    const val RADIUS = .026
    const val SPACING = .0625

    fun snap(v: Double) = round(v * 16) / 16

    /** Only the open section is sampled. Contact heights come from nearby occupied cells. */
    fun span(
        via: List<CablePoint>,
        support: (CablePoint) -> Double? = { null },
    ): CableSpan? {
        val out = mutableListOf(via.first())
        for ((a, b) in via.zipWithNext()) {
            val length = a.distance(b)
            if (length > 8.0) return null
            if (length < .0001) continue
            val samples = if (abs(a.y - b.y) < .001) ceil(length * 32).toInt() else 1
            if (samples > 1) {
                val heights = DoubleArray(samples + 1)
                for (i in 1 until samples) {
                    val p = a.toward(b, i.toDouble() / samples)
                    val h = support(p) ?: continue
                    if (h > p.y + .26) return null
                    for (j in max(1, i - 4)..min(samples - 1, i + 4)) {
                        heights[j] = max(heights[j], (h - p.y) * (.5 + .5 * cos((j - i) * PI / 5)))
                    }
                }
                for (i in 1 until samples) {
                    if (heights[i] == 0.0 && heights[i - 1] == 0.0 && heights[i + 1] == 0.0) continue
                    out += a.toward(b, i.toDouble() / samples).copy(y = a.y + heights[i])
                }
            }
            out += b
        }
        return if (out.size in 2..384) CableSpan(out) else null
    }

    /** Fit the cable allowance entirely between the last anchor and destination. */
    fun slack(
        span: CableSpan,
        metres: Double,
        side: Int = 1,
    ): CableSpan? {
        if (metres < .0005) return span
        if (metres > 5.001) return null
        val pts = span.points
        val i =
            (1 until pts.size)
                .filter {
                    abs(
                        pts[it].y - pts[it - 1].y,
                    ) < .00001
                }.maxByOrNull { pts[it].distance(pts[it - 1]) } ?: return null
        val a = pts[i - 1]
        val b = pts[i]
        val len = a.distance(b)
        if (len < .28) return null
        val dir = (b - a) * (1 / len)
        val normal = CablePoint(-dir.z, 0.0, dir.x) * side.toDouble()
        val mid = a.toward(b, .5)
        val half = min(.5, len * .38)
        val turns = ceil(metres / 2.5).toInt()

        fun shape(r: Double): List<CablePoint> {
            if (metres < .79) {
                return (0..32).map { j ->
                    val t = j / 32.0
                    mid + dir * ((2 * t - 1) * half) + normal * (r * sin(PI * t).pow(2))
                }
            }
            val count = 48 * turns
            return listOf(mid - dir * half) +
                (0..count).map { j ->
                    val t = 2 * PI * j / 48
                    mid + dir * (sin(t) * r) + normal * ((1 - cos(t)) * r) + CablePoint(0.0, j * .06 / 48, 0.0)
                } + (mid + dir * half)
        }
        var lo = 0.0
        var hi = .95
        repeat(22) {
            val m = (lo + hi) / 2
            if (shape(m).zipWithNext { p, q -> p.distance(q) }.sum() - half * 2 < metres) lo = m else hi = m
        }
        if (metres >= .79 && hi + RADIUS > len / 2) return null
        val path = pts.take(i) + shape(hi) + pts.drop(i)
        if (path.size > 384) return null
        return CableSpan(path).takeIf { abs(it.metres - span.metres - metres) < .00001 }
    }
}
