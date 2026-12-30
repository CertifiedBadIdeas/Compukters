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
import kotlin.math.round
import kotlin.math.roundToInt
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

    val fitsInventory get() = reel || mm <= HAND_LIMIT_MM

    companion object {
        const val HAND_LIMIT_MM = 10000
    }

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

/** Physical positions, including unpopulated expansion bays. A device validates its own installed sockets. */
data class EthernetJack(
    val block: Long,
    val socket: Int,
    val switch: Boolean,
) {
    init {
        require(socket in if (switch) SWITCH_SOCKETS else COMPUTER_SOCKETS)
    }

    companion object {
        val COMPUTER_SOCKETS = 0..4
        val SWITCH_SOCKETS = 0..3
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
        require(start.jack == null || start.jack != end.jack)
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

    /** The caller orients the working end first. A parked coil takes one press to pick up.
     * Remove whole spans so that all remaining anchors and their measured lengths stay exact.
     */
    fun afterRecoveryStep(token: Long): EthernetRun? {
        require(token != 0L && start.jack == null)
        if (spans.isEmpty()) return null
        if (parkedMm > 0) {
            return copy(coilMm = coilMm - parkedMm, parkedMm = 0, reel = false, winding = token)
        }
        if (spans.size == 1) return null
        val rest = spans.drop(1)
        return copy(
            start = start.copy(point = rest.first().points.first()),
            spans = rest,
            coilMm = 0,
            reel = false,
            winding = token,
        )
    }
}

object CableRouting {
    const val RADIUS = .026
    const val SPACING = .0625

    fun snap(v: Double) = round(v * 16) / 16

    /** Only the open section is sampled. Contact heights come from nearby occupied cells. */
    fun span(
        via: List<CablePoint>,
        start: CablePoint = via.first(),
        liftEnd: Boolean = false,
        support: (CablePoint) -> Double? = { null },
    ): CableSpan? {
        val out = mutableListOf(start)
        for (edge in 1 until via.size) {
            val a = via[edge - 1]
            val b = via[edge]
            val length = a.distance(b)
            if (length > 8.0) return null
            if (length < .0001) continue
            val samples = if (abs(a.y - b.y) < .001) ceil(length * 32).toInt() else 1
            val lift = liftEnd && edge == via.lastIndex && abs(a.y - b.y) < .001
            if (samples > 1 || lift) {
                val heights = DoubleArray(samples + 1)
                val first = if (edge == 1 && start.y > a.y) 0 else 1
                val last = if (lift) samples else samples - 1
                for (i in first..last) {
                    val p = a.toward(b, i.toDouble() / samples)
                    val h = if (i == 0) start.y else support(p) ?: continue
                    if (h > p.y + 8.0) return null
                    if (i == samples) heights[i] = h - p.y
                    val ramp = max(5, ceil((h - p.y) * 32).toInt())
                    for (j in max(1, i - ramp + 1)..min(samples - 1, i + ramp - 1)) {
                        heights[j] = max(heights[j], (h - p.y) * (.5 + .5 * cos((j - i) * PI / ramp)))
                    }
                }
                for (i in 1 until samples) {
                    if (heights[i] == 0.0 && heights[i - 1] == 0.0 && heights[i + 1] == 0.0) continue
                    out += a.toward(b, i.toDouble() / samples).copy(y = a.y + heights[i])
                }
                if (lift && heights.last() > .0) {
                    out += b.copy(y = b.y + heights.last())
                    continue
                }
            }
            out += b
        }
        if (out.size !in 2..384) return null
        // Several rises and descents can exceed a full reel within one short stroke.
        if ((1 until out.size).sumOf { out[it - 1].distance(out[it]) } > 50.001) return null
        return CableSpan(out)
    }
}
