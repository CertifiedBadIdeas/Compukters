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
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** A single uncommitted length. Previously laid edges and both sleeves are immovable. */
class CableSolver(
    private val start: CablePoint,
    private val end: CablePoint,
    private val from: CablePoint?,
    private val to: CablePoint?,
    private val floor: Double,
    edges: List<Pair<CablePoint, CablePoint>>,
    private val boxes: List<Box> = emptyList(),
) {
    data class Box(
        val low: CablePoint,
        val high: CablePoint,
    )

    companion object {
        const val SLEEVE = .174
        const val BEND = 3 * CableRouting.RADIUS
        private const val GAP = 2 * CableRouting.RADIUS
        private const val CLEAR = GAP + .004
        private const val GROUP_SIZE = 8
        private const val STEPS = 135
        private const val GRAVITY = .00625
        private const val SETTLING_BUDGET = 2 * STEPS
    }

    private val a = from?.let { start + it * SLEEVE } ?: start
    private val b = to?.let { end + it * SLEEVE } ?: end
    private val rigid = (if (from == null) .0 else SLEEVE) + (if (to == null) .0 else SLEEVE)
    private val forward = from ?: to ?: CablePoint(.0, .0, 1.0)
    private val side = CablePoint(forward.z, .0, -forward.x)
    private val fixed = edges.map { (x, y) -> Edge(Node(x), Node(y)) }
    private val groups =
        fixed.chunked(GROUP_SIZE).map { group ->
            Group(
                group.minOf { min(it.a.x, it.b.x) } - CLEAR,
                group.maxOf { max(it.a.x, it.b.x) } + CLEAR,
                group.minOf { min(it.a.y, it.b.y) } - CLEAR,
                group.maxOf { max(it.a.y, it.b.y) } + CLEAR,
                group.minOf { min(it.a.z, it.b.z) } - CLEAR,
                group.maxOf { max(it.a.z, it.b.z) } + CLEAR,
                group,
            )
        }
    private val depth =
        edges.maxOfOrNull { (x, y) ->
            if (abs((x - a).dot(side)) < .75) max((x - start).dot(forward), (y - start).dot(forward)) else .0
        } ?: .0

    /** Mutable solver coordinates never escape this placement. */
    private class Node(
        var x: Double = .0,
        var y: Double = .0,
        var z: Double = .0,
    ) {
        constructor(p: CablePoint) : this(p.x, p.y, p.z)

        fun point() = CablePoint(x, y, z)

        fun set(
            dx: Double,
            dy: Double,
            dz: Double,
        ): Node {
            x = dx
            y = dy
            z = dz
            return this
        }

        fun diff(
            a: Node,
            b: Node,
        ) = set(a.x - b.x, a.y - b.y, a.z - b.z)

        fun dot(b: Node) = x * b.x + y * b.y + z * b.z

        fun length() = sqrt(dot(this))

        fun scale(f: Double) = set(x * f, y * f, z * f)

        fun add(
            b: Node,
            f: Double,
        ) = set(x + b.x * f, y + b.y * f, z + b.z * f)
    }

    private class Edge(
        val a: Node,
        val b: Node,
    )

    private class Group(
        var x0: Double,
        var x1: Double,
        var y0: Double,
        var y1: Double,
        var z0: Double,
        var z1: Double,
        val edges: List<Edge>,
    ) {
        fun reset(a: Node) {
            x0 = a.x - CLEAR
            x1 = a.x + CLEAR
            y0 = a.y - CLEAR
            y1 = a.y + CLEAR
            z0 = a.z - CLEAR
            z1 = a.z + CLEAR
        }

        fun include(a: Node) {
            x0 = min(x0, a.x - CLEAR)
            x1 = max(x1, a.x + CLEAR)
            y0 = min(y0, a.y - CLEAR)
            y1 = max(y1, a.y + CLEAR)
            z0 = min(z0, a.z - CLEAR)
            z1 = max(z1, a.z + CLEAR)
        }

        fun overlaps(
            a: Node,
            b: Node,
        ) = max(a.x, b.x) >= x0 && min(a.x, b.x) <= x1 &&
            max(a.y, b.y) >= y0 && min(a.y, b.y) <= y1 &&
            max(a.z, b.z) >= z0 && min(a.z, b.z) <= z1
    }

    fun fit(length: Double): CableSpan? {
        val free = length - rigid
        if (!length.isFinite() || length > 50.0 || free < max(.001, a.distance(b) - 1e-8)) return null
        return Chain(free).solve()
    }

    private inner class Chain(
        val free: Double,
    ) {
        val n = ceil(free / .055).toInt().coerceIn(4, 380)
        val pitch = free / n
        val last = n + 1
        val firstEdge = if (from == null) 1 else 0
        val lastEdge = if (to == null) n else last
        val p =
            Array(n + 3) { Node() }.apply {
                this[0] = Node(start)
                this[1] = Node(a)
                this[last] = Node(b)
                this[last + 1] = Node(end)
            }
        val dirs = Array(n + 1) { Node() }
        val rhs = DoubleArray(n + 1)
        val diag = DoubleArray(n + 1)
        val off = DoubleArray(n + 1)
        val u = Node()
        val w = Node()
        val q = Node()
        val delta = Node()

        fun mobile(i: Int) = i in 2 until last

        fun seed(attempt: Int) {
            val width = hypot(b.x - a.x, b.z - a.z)
            val slack = sqrt(max(.0, free * free - (b - a).dot(b - a)))
            val spare = free - (a.y + b.y - 2 * floor) - width
            val offset = doubleArrayOf(.0, .18, -.18, .36, -.36, .0, .24, -.24)[attempt]
            val turns = max(1, ((free - a.distance(b)) / 1.65).roundToInt())
            var normal = if (width > .000001) CablePoint(a.z - b.z, .0, b.x - a.x) * (1 / width) else forward
            if (normal.dot(forward) < 0) normal = normal * -1.0
            // Vertical projection of two taut legs, with room for rounding the lowest point.
            val height = sqrt(max(.0, free * free - width * width))
            val low = max(floor + .002, min(a.y, b.y) - .46 * (height - abs(a.y - b.y)))
            val reach = min(slack * .24, .34 + abs(offset))
            val left = hypot(a.y - low, reach)
            val right = hypot(b.y - low, reach)
            val scale = min(1.0, free * .95 / max(.000001, left + right))
            val across = from != null && to != null && from.dot(to) < 0 && fixed.isNotEmpty() && slack > 2 * SLEEVE
            val coil = spare > 1.3 && attempt < 6
            val f0 = if (coil) min(.28, (a.y - floor + .306) / free) else left * scale / free
            val f1 = if (coil) min(.28, (b.y - floor + .306) / free) else right * scale / free
            val order = (attempt + if (depth > .8) 2 else 0) % 3
            val sign = (if ((b - a).dot(side) < 0) 1 else -1) * (if (order == 1) -1 else 1)
            for (i in 1 until n) {
                val f = i.toDouble() / n
                val t = ((f - f0) / (1 - f0 - f1)).coerceIn(.0, 1.0)
                val mix = minOf(1.0, f / max(1e-9, f0), (1 - f) / max(1e-9, f1))
                val wave = sin(PI * f)
                val point =
                    when {
                        // A marked tail has no second sleeve. Spread its slack sideways above
                        // the pile before settling, leaving the first attempts for direct paths.
                        from == null && to != null && attempt >= 4 -> {
                            val base = a.toward(b, t)
                            val bed = low + min(4 * CLEAR, slack * .15)
                            val arc = min(.85, slack * .33) * (if (attempt % 2 == 0) 1 else -1)
                            base.copy(y = base.y + (bed - base.y) * mix) +
                                forward * (mix * (.30 + .18 * (attempt / 2 - 2)) + .21 * sin(t * PI * 2 * turns)) +
                                side * (arc * sin(PI * (t + f) * .5))
                        }

                        // Start above existing coils and approach both sleeves along their own axes.
                        // Gravity settles the free turns onto the first supporting surfaces.
                        across && attempt < 4 -> {
                            val outward = from.toward(to, t)
                            val base = a.toward(b, t)
                            val bed = low + min(4 * CLEAR, slack * .15)
                            val loop = sin(t * PI * 2 * turns) * min(.20, slack * .12)
                            base.copy(y = base.y + (bed - base.y) * mix) +
                                outward * ((.42 + .14 * (attempt / 2)) * mix) +
                                side * ((if (attempt % 2 == 0) 1 else -1) * (loop + .18 * wave))
                        }

                        coil -> {
                            val theta = 2 * PI * turns * t
                            val r = max(.12, free * (1 - f0 - f1) / (2 * PI * turns))
                            val depth = (.48 + order * .25 + (attempt / 3) * .33) * mix + r * sin(theta)
                            val base = a.toward(b, t)
                            base.copy(y = base.y + (floor + .004 + .065 * t * turns - base.y) * mix) +
                                side * (sign * r * (1 - cos(theta))) + forward * depth
                        }

                        spare > 0 -> {
                            val base = a.toward(b, t)
                            base.copy(y = base.y + (low - base.y) * mix) +
                                normal * (reach * mix + sin(PI * t) * spare * .4) + side * (offset * wave)
                        }

                        else -> {
                            val y = a.y + (b.y - a.y) * f - 2 * (1 - f) * f * (a.y + b.y - 2 * low)
                            a.toward(b, (t + f) * .5).copy(y = y) +
                                normal * (min(slack * .4, reach + .08) * wave) + side * (offset * wave)
                        }
                    }
                p[i + 1] = Node(point)
            }
        }

        // Project all edge lengths simultaneously. Only neighbouring constraints share a node,
        // so the normal equations are tridiagonal and take two linear passes.
        fun stretch() {
            for (i in 1..n) {
                val dir = dirs[i].diff(p[i + 1], p[i])
                val len = dir.length()
                dir.scale(1 / max(len, 1e-12))
                rhs[i] = pitch - len
                diag[i] = if (i == 1 || i == n) 1.000001 else 2.000001
                if (i > 1) {
                    off[i] = -dir.dot(dirs[i - 1])
                    val factor = off[i] / diag[i - 1]
                    diag[i] -= factor * off[i]
                    rhs[i] -= factor * rhs[i - 1]
                }
            }
            for (i in n downTo 1) {
                rhs[i] = (rhs[i] - if (i < n) off[i + 1] * rhs[i + 1] else .0) / diag[i]
                if (mobile(i)) p[i].add(dirs[i], -rhs[i])
                if (mobile(i + 1)) p[i + 1].add(dirs[i], rhs[i])
            }
        }

        fun curves(check: Boolean): Boolean {
            for (i in firstEdge + 1..lastEdge) {
                val l = delta.diff(p[i - 1], p[i]).length()
                val r = u.diff(p[i + 1], p[i]).length()
                val h = min(l, r)
                if (h < 1e-9) return false
                val size = delta.scale(h / l).add(u, h / r).length()
                if (size == .0) continue
                val radius = h * h / size
                if (check && radius < BEND) return false
                if (!check && radius < BEND + .008) {
                    val f = if (mobile(i - 1)) h / l else .0
                    val g = if (mobile(i + 1)) h / r else .0
                    val m = if (mobile(i)) h / l + h / r else .0
                    delta.scale((1 - radius / (BEND + .008)) / (f * f + g * g + m * m))
                    p[i - 1].add(delta, -f)
                    p[i].add(delta, m)
                    p[i + 1].add(delta, -g)
                }
            }
            return true
        }

        var s = .0
        var t = .0

        // Closest pair on two finite segments, including parallel and endpoint cases.
        fun distance(
            x: Node,
            y: Node,
            c: Node,
            d: Node,
        ): Double {
            if (max(x.x, y.x) + CLEAR < min(c.x, d.x) || max(c.x, d.x) + CLEAR < min(x.x, y.x) ||
                max(x.y, y.y) + CLEAR < min(c.y, d.y) || max(c.y, d.y) + CLEAR < min(x.y, y.y) ||
                max(x.z, y.z) + CLEAR < min(c.z, d.z) || max(c.z, d.z) + CLEAR < min(x.z, y.z)
            ) {
                return Double.POSITIVE_INFINITY
            }
            u.diff(y, x)
            w.diff(d, c)
            q.diff(x, c)
            val aa = u.dot(u)
            val bb = u.dot(w)
            val cc = w.dot(w)
            val e = q.dot(u)
            val f = q.dot(w)
            val det = aa * cc - bb * bb
            s = if (det > 1e-14) ((bb * f - cc * e) / det).coerceIn(.0, 1.0) else .0
            t = if (cc > 0) ((bb * s + f) / cc).coerceIn(.0, 1.0) else .0
            s = if (aa > 0) ((bb * t - e) / aa).coerceIn(.0, 1.0) else .0
            return delta
                .set(q.x, q.y, q.z)
                .add(u, s)
                .add(w, -t)
                .length()
        }

        // A projection may move an earlier edge during the same pass. Grow all
        // affected bounds immediately, including the group sharing a boundary node.
        val moving = Array(lastEdge / GROUP_SIZE + 1) { Group(.0, .0, .0, .0, .0, .0, emptyList()) }

        fun expand(i: Int) {
            val group = i / GROUP_SIZE
            if (group < moving.size) moving[group].include(p[i])
            if (i > 0 && i % GROUP_SIZE == 0) moving[group - 1].include(p[i])
        }

        fun push(
            i: Int,
            j: Int,
        ) {
            val f = if (mobile(i)) 1 - s else .0
            val g = if (mobile(i + 1)) s else .0
            val m = if (mobile(j)) 1 - t else .0
            val h = if (mobile(j + 1)) t else .0
            delta.scale(1 / max(.15, f * f + g * g + m * m + h * h))
            p[i].add(delta, f)
            p[i + 1].add(delta, g)
            expand(i)
            expand(i + 1)
            if (j >= 0) {
                p[j].add(delta, -m)
                p[j + 1].add(delta, -h)
                expand(j)
                expand(j + 1)
            }
        }

        fun repel(
            i: Int,
            j: Int,
            c: Node,
            d: Node,
            check: Boolean,
        ): Boolean {
            val length = distance(p[i], p[i + 1], c, d)
            if (check) return length >= GAP - 1e-7
            if (length < CLEAR) {
                if (length < 1e-9) delta.set(.0, CLEAR, .0) else delta.scale((CLEAR - length) / length)
                push(i, j)
            }
            return true
        }

        var lo = .0
        var hi = 1.0

        fun clip(
            a: Double,
            b: Double,
            low: Double,
            high: Double,
        ): Boolean {
            if (abs(b - a) < 1e-12) return a > low && a < high
            val l = (low - a) / (b - a)
            val r = (high - a) / (b - a)
            lo = max(lo, min(l, r))
            hi = min(hi, max(l, r))
            return lo < hi
        }

        fun box(
            i: Int,
            box: Box,
        ) {
            val x = p[i]
            val y = p[i + 1]
            val l = box.low
            val h = box.high
            val r = CableRouting.RADIUS + .003
            lo = .0
            hi = 1.0
            if (!clip(x.x, y.x, l.x - r, h.x + r) || !clip(x.y, y.y, l.y - r, h.y + r) ||
                !clip(x.z, y.z, l.z - r, h.z + r)
            ) {
                return
            }
            s = (lo + hi) / 2
            q.diff(y, x).scale(s).add(x, 1.0)

            fun shift(
                value: Double,
                min: Double,
                max: Double,
            ) = if (value < (min + max) / 2) min - r - value else max + r - value
            val dx = shift(q.x, l.x, h.x)
            val dy = shift(q.y, l.y, h.y)
            val dz = shift(q.z, l.z, h.z)
            when (minOf(abs(dx), abs(dy), abs(dz))) {
                abs(dx) -> delta.set(dx, .0, .0)
                abs(dy) -> delta.set(.0, dy, .0)
                else -> delta.set(.0, .0, dz)
            }
            push(i, -1)
        }

        fun contacts(check: Boolean): Boolean {
            for (g in moving.indices) {
                val start = max(firstEdge, g * GROUP_SIZE)
                moving[g].reset(p[start])
                for (j in start + 1..min(lastEdge + 1, (g + 1) * GROUP_SIZE)) moving[g].include(p[j])
            }
            for (i in firstEdge..lastEdge) {
                if (check && p[i].y < floor - 1e-7) return false
                if (!check) {
                    if (mobile(i) && p[i].y < floor + .0003) {
                        p[i].y = floor + .0003
                        expand(i)
                    }
                    for (box in boxes) box(i, box)
                }
                for (group in groups) {
                    if (!group.overlaps(p[i], p[i + 1])) continue
                    for (edge in group.edges) if (!repel(i, -1, edge.a, edge.b, check)) return false
                }
                for (g in moving.indices) {
                    val first = max(firstEdge, g * GROUP_SIZE)
                    if (first >= i - 2) break
                    if (!moving[g].overlaps(p[i], p[i + 1])) continue
                    for (j in first until min(i - 2, (g + 1) * GROUP_SIZE)) {
                        if (!repel(i, j, p[j], p[j + 1], check)) return false
                    }
                }
            }
            return true
        }

        // Do not accept an inverted arch between two lower supports just because it fits.
        fun energy(): Double {
            var low = a.y
            var high = low
            var energy = .0
            var error = .0
            for (i in 2..last) {
                val x = p[i]
                val y = p[i - 1]
                error += abs(u.diff(x, y).length() - pitch)
                if (error >= .00045) return Double.POSITIVE_INFINITY
                energy += pitch * (x.y + y.y) / 2
                high = max(high, x.y)
                if (i == last || x.y <= floor + .004 ||
                    boxes.any {
                        abs(x.y - it.high.y - CableRouting.RADIUS) < .01 &&
                            x.x in it.low.x - CLEAR..it.high.x + CLEAR && x.z in it.low.z - CLEAR..it.high.z + CLEAR
                    } || fixed.any { distance(x, x, it.a, it.b) < CLEAR + .006 && delta.y > 0 }
                ) {
                    if (high - max(low, x.y) > BEND) return Double.POSITIVE_INFINITY
                    low = x.y
                    high = low
                }
            }
            return energy
        }

        fun solve(): CableSpan? {
            var best = Double.POSITIVE_INFINITY
            var result: CableSpan? = null
            // Share a bounded number of extra projection steps across all seeds.
            // These apply no further gravity and only run if the span has not settled.
            var remaining = SETTLING_BUDGET
            for (attempt in 0 until 8) {
                seed(attempt)
                for (step in 0 until STEPS + remaining) {
                    if (Thread.currentThread().isInterrupted) return null
                    if (step >= STEPS) {
                        if (result != null) break
                        remaining--
                    }
                    val gravity = GRAVITY * max(.0, 1 - step / (STEPS * .42))
                    for (i in 2 until last) {
                        val x = p[i]
                        x.y -= gravity
                        if (step < STEPS * .67) {
                            q.diff(p[i - 1], x).add(p[i + 1], 1.0).add(x, -1.0)
                            x.add(q, .12)
                        }
                    }
                    if (!curves(false)) break
                    contacts(false)
                    stretch()
                    if (step < STEPS * .67 || step % 15 != 14 || !curves(true) || !contacts(true)) continue
                    val energy = energy()
                    if (energy < best) {
                        val points = (firstEdge..lastEdge + 1).map { p[it].point() }
                        if (points.any { !it.x.isFinite() || !it.y.isFinite() || !it.z.isFinite() }) break
                        result = CableSpan(points)
                        best = energy
                    }
                }
                if (result != null) return result
            }
            return null
        }
    }
}
