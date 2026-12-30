/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.Direction
import net.minecraft.world.level.Level
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSolver
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.network.ComputerEthernetPanel
import ru.lazyhat.compukters.minecraft.network.EthernetPort
import ru.lazyhat.compukters.minecraft.network.NetworkSwitchBlock
import ru.lazyhat.compukters.minecraft.network.cableLead
import ru.lazyhat.compukters.minecraft.network.point
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal data class WireTarget(
    val point: CablePoint,
    val jack: EthernetJack? = null,
)

internal object WireGeometry {
    // Shift temporarily bypasses the selected allowance only for a measured port cut.
    fun cutAllowance(
        target: WireTarget?,
        selected: Int,
        shift: Boolean,
    ) = if (shift && target?.jack != null) 0 else selected.coerceAtLeast(0)

    fun target(
        level: Level,
        hit: BlockHitResult,
    ): WireTarget? {
        val pos = hit.blockPos
        if (hit.type != HitResult.Type.BLOCK || !level.hasChunkAt(pos)) return null
        val state = level.getBlockState(pos)
        val face = hit.direction
        val hub = state.block is NetworkSwitchBlock
        if (hub || state.block is ComputerBlock) {
            val panel = if (hub) state.getValue(NetworkSwitchBlock.FACING) else state.getValue(ComputerBlock.FACING).opposite
            if (face != panel) return null
            val ports = if (hub) EthernetPort.SWITCH else EthernetPort.COMPUTER
            val port = ports.minBy { it.centre(pos, face).distanceToSqr(hit.location) }
            return WireTarget(port.centre(pos, face).point(), EthernetJack(pos.asLong(), port.index, hub))
        }
        if (state.hasBlockEntity()) {
            val panel = level.getBlockEntity(pos) as? ComputerEthernetPanel
            if (panel != null) {
                val index = panel.ethernetIndex(hit)?.takeIf { it in EthernetJack.COMPUTER_SOCKETS } ?: return null
                val centre = panel.ethernetCentre(index) ?: return null
                return WireTarget(centre.point(), EthernetJack(pos.asLong(), index, false))
            }
        }
        if (face != Direction.UP) return null
        val p = hit.location
        return WireTarget(CablePoint(CableRouting.snap(p.x), p.y + CableRouting.RADIUS, CableRouting.snap(p.z)))
    }

    // The seated plug stays rigid through the last rib. Use the same bend radius as the jacket mesh.
    const val SLEEVE_LENGTH = CableSolver.SLEEVE
    const val BEND_RADII = 3.0
    const val MIN_BEND_RADIUS = CableSolver.BEND

    /** Two quarter circles replace two radii of the straight bridge. Round up to a usable millimetre. */
    fun minimumJumperMm(spacing: Double): Int? {
        val straight = spacing - 2 * MIN_BEND_RADIUS
        if (straight < 0) return null
        return ceil((2 * SLEEVE_LENGTH + straight + PI * MIN_BEND_RADIUS) * 1000).toInt()
    }

    /** One plan supplies the measurement, preview, installation and reattachment. */
    class Route(
        private val a: WireTarget,
        private val b: WireTarget,
        private val near: Collection<EthernetRun>,
        private val level: Level? = null,
        private val laid: List<CableSpan> = emptyList(),
    ) {
        private val space = level?.let { WireClearance(it, a.jack?.block, b.jack?.block) }
        val obstruction get() = space?.obstruction
        private val left = cableLead(a.point, a.jack)
        private val right = cableLead(b.point, b.jack)

        private fun axis(path: List<CablePoint>) = path.getOrNull(1)?.let { (it - path.first()) * (1 / it.distance(path.first())) }

        private val from = axis(left)
        private val to = axis(right)
        private val distance = a.point.distance(b.point)
        private val panel = from != null && to != null && to.dot(from) > .99999 && abs(from.dot(b.point - a.point)) < .00001
        private val tight = if (panel) minimumJumperMm(distance) else null

        private fun support(
            target: WireTarget,
            axis: CablePoint?,
            length: Double,
        ): Double? {
            if (axis == null) return target.point.y
            if (level == null) return cableLead(target.point, target.jack).last().y
            return WireTerrain.support(level, target.point + axis * SLEEVE_LENGTH, length)
        }

        private val edges by lazy(LazyThreadSafetyMode.NONE) { crossingEdges(listOf(a.point, b.point), near, laid, 2.5) }

        private fun accepts(span: CableSpan) = space?.accepts(span) != false

        val minimum: CableSpan? by lazy(LazyThreadSafetyMode.NONE) {
            tight?.let { taut(it / 1000.0) } ?: floorLeg(a, b, near, level, laid, ::accepts)
        }

        // A measured end only needs enough jacket to reach the next socket.
        // Leave floor waypoints in place and use the same path again after crimping.
        private val direct by lazy(LazyThreadSafetyMode.NONE) { stretched() }
        val measured get() = direct ?: minimum

        private fun stretched(): CableSpan? {
            val endAxis = to ?: return null
            if (panel || distance > 8.001) return null
            val radius = MIN_BEND_RADIUS
            val start = from?.let { a.point + it * SLEEVE_LENGTH } ?: a.point
            val end = b.point + endAxis * SLEEVE_LENGTH
            val gap = end - start
            if (gap.norm() < .001) return null

            // Each circular fillet trims r*tan(angle/2) off both incident lines.
            // Move the virtual corners until the bridge is tangent to both arcs.
            var direction = gap * (1 / gap.norm())

            fun trim(cosine: Double): Double = radius * sqrt((1 - cosine.coerceAtMost(1.0)) / (1 + cosine))
            for (iteration in 0 until 16) {
                val leftCos = from?.dot(direction) ?: 1.0
                val rightCos = -endAxis.dot(direction)
                if (min(leftCos, rightCos) < -.00001) return null
                val leftTrim = trim(leftCos)
                val rightTrim = trim(rightCos)
                val bridge = gap - endAxis * rightTrim - (from ?: direction) * leftTrim
                val length = bridge.norm()
                if (length <= leftTrim + rightTrim + .00001) return null
                val next = bridge * (1 / length)
                if (direction.distance(next) > 1e-7) {
                    direction = next
                    continue
                }

                fun lead(
                    origin: CablePoint,
                    axis: CablePoint?,
                    tangent: CablePoint,
                ): List<CablePoint> =
                    buildList {
                        add(origin)
                        if (axis == null) return@buildList
                        val sleeve = origin + axis * SLEEVE_LENGTH
                        add(sleeve)
                        val cosine = axis.dot(tangent).coerceIn(-1.0, 1.0)
                        val angle = kotlin.math.acos(cosine)
                        if (angle < .0001) return@buildList
                        val normal = (tangent - axis * cosine) * (1 / sin(angle))
                        val steps = ceil(angle * 24 / PI).toInt()
                        for (i in 1..steps) {
                            val t = angle * i / steps
                            add(sleeve + axis * (radius * sin(t)) + normal * (radius * (1 - cos(t))))
                        }
                    }
                return clearSpan(lead(a.point, from, direction) + lead(b.point, endAxis, direction * -1.0).asReversed())
            }
            return null
        }

        // At the geometric lower bound the bend constraint is saturated. Integrate the
        // two quarter turns directly to avoid a singular length projection on a taut cord.
        private fun taut(length: Double): CableSpan? {
            val axis = from ?: return null
            val across = (b.point - a.point) * (1 / distance)
            val r = MIN_BEND_RADIUS
            val angle = PI / 24
            val straight = (length - distance + 2 * r - 48 * r * sin(angle / 2)) / 2

            fun turn(
                origin: CablePoint,
                sign: Double,
            ) = buildList {
                add(origin)
                add(origin + axis * SLEEVE_LENGTH)
                for (i in 0..12) {
                    val t = angle * i
                    add(origin + axis * (straight + r * sin(t)) + across * (sign * r * (1 - cos(t))))
                }
            }
            val path = turn(a.point, 1.0) + turn(b.point, -1.0).asReversed()
            return clearSpan(path)
        }

        private fun clearSpan(path: List<CablePoint>): CableSpan? {
            if (edges.isNotEmpty()) {
                for ((x, y) in path.zipWithNext()) {
                    val n = ceil(x.distance(y) / .025).toInt().coerceAtLeast(1)
                    for (j in 0..n) {
                        val p = x.toward(y, j.toDouble() / n)
                        if (edges.any { (u, v) -> p.distance(p.closest(u, v)) < .054 }) return null
                    }
                }
            }
            return CableSpan(path).takeIf { accepts(it) }
        }

        fun tooShort(length: Double) = length + .0005 < (tight?.div(1000.0) ?: distance)

        private fun floor(length: Double): Double? {
            val left = support(a, from, length) ?: return null
            val right = support(b, to, length) ?: return null
            return min(left, right)
        }

        // Only this snapshot crosses the worker boundary. No Level, client or mutable route.
        class Work(
            private val start: CablePoint,
            private val end: CablePoint,
            private val from: CablePoint?,
            private val to: CablePoint?,
            private val floor: Double,
            private val edges: List<Pair<CablePoint, CablePoint>>,
            private val boxes: List<CableSolver.Box>,
            private val length: Double,
        ) {
            fun solve(): CableSpan? {
                if (from != null && to != null && start.y > end.y) {
                    val path = CableSolver(end, start, to, from, floor, edges, boxes).fit(length) ?: return null
                    return CableSpan(path.points.asReversed())
                }
                return CableSolver(start, end, from, to, floor, edges, boxes).fit(length)
            }
        }

        /** Discover solid shapes on the owning game thread, in the same order on both sides. */
        inner class Fit(
            private val length: Double,
        ) {
            private val support = floor(length)
            private var attempts = 0
            var result: CableSpan? = null
                private set
            var work: Work? = null
                private set

            init {
                if (length <= 50 && !tooShort(length) && distance <= 8.001) {
                    // Avoid probing a taut bridge when even two quarter turns leave slack.
                    if (length <= distance + 2 * SLEEVE_LENGTH + PI * MIN_BEND_RADIUS) {
                        result = direct?.takeIf { abs(it.metres - length) <= .00050001 }
                    }

                    if (tight != null && length < tight / 1000.0 + MIN_BEND_RADIUS) result = taut(length)
                    if (result == null && support != null) schedule()
                }
            }

            private fun schedule() {
                attempts++
                work = Work(a.point, b.point, from, to, requireNotNull(support), edges, space?.obstacles.orEmpty().toList(), length)
            }

            fun current() = support == floor(length) && space?.unchanged() != false

            fun complete(span: CableSpan?) {
                work = null
                if (span == null) return
                val count = space?.obstacles?.size
                if (accepts(span)) {
                    result = span
                } else if (count != space?.obstacles?.size && attempts < 4) {
                    schedule()
                }
            }
        }

        fun fit(length: Double): CableSpan? {
            val fit = Fit(length)
            while (true) {
                val work = fit.work ?: return fit.result
                fit.complete(work.solve())
            }
        }
    }

    private fun floorLeg(
        a: WireTarget,
        b: WireTarget,
        near: Collection<EthernetRun>,
        level: Level?,
        laid: List<CableSpan>,
        accepts: (CableSpan) -> Boolean,
    ): CableSpan? {
        val left = cableLead(a.point, a.jack)
        val right = cableLead(b.point, b.jack)
        val edges = crossingEdges(left + right, near, laid, .65)
        val layers = ArrayList<Double>()

        fun support(p: CablePoint): Double? {
            layers.clear()
            for ((u, v) in edges) {
                val q = p.closest(u, v)
                if (q.y >= p.y - LIFT && hypot(p.x - q.x, p.z - q.z) < .054) layers.add(q.y)
            }
            // Only a continuous stack supports the new jacket. Leave overhead spans alone.
            layers.sort()
            var height = p.y
            for (y in layers) {
                if (y - height >= LIFT) break
                height = max(height, y + LIFT)
            }
            return height.takeIf { it > p.y }
        }

        fun landing(
            path: List<CablePoint>,
            extra: Double,
        ): CablePoint? {
            if (path.size == 1) return path.first()
            val axis = path[1] - path.first()
            val foot = path.last() + axis * (extra / axis.norm())
            if (level == null) return foot
            val height = WireTerrain.landing(level, foot.copy(y = path.first().y)) ?: return null
            return foot.copy(y = height)
        }

        // Try successively deeper drops when another lead occupies this column.
        val onGround = a.jack == null && b.jack == null
        val attempts = if (onGround) 1 else 6
        for (i in 0 until attempts) {
            val depth = i * 2 * LIFT
            val floor = landing(left, depth) ?: continue
            val end = landing(right, depth) ?: continue
            val ground = if (a.jack == null && laid.isNotEmpty()) beneathMark(level, floor, edges) else floor
            val middle =
                if (level == null) {
                    if (abs(ground.y - end.y) > .00001) continue
                    listOf(ground, end)
                } else {
                    WireTerrain.route(level, ground, end) ?: continue
                }
            val start = if (a.jack == null) a.point else floor.copy(y = support(floor) ?: floor.y)
            val stroke = CableRouting.span(middle, start, true, ::support) ?: continue
            if (onGround) return stroke.takeIf(accepts)
            val path = stroke.points
            val first = drop(left, path.first(), path[1], edges) ?: continue
            val last = drop(right, path.last(), path[path.lastIndex - 1], edges) ?: continue
            val points = first + path + last.asReversed()
            if (points.size > 384 || (1 until points.size).sumOf { points[it - 1].distance(points[it]) } > 50.001) continue
            val span = CableSpan(points)
            if (accepts(span)) return span
        }
        return null
    }

    /** Join the rigid sleeve to the lifted stroke, leaving the landing itself to the stroke. */
    private fun drop(
        lead: List<CablePoint>,
        foot: CablePoint,
        next: CablePoint,
        edges: List<Pair<CablePoint, CablePoint>>,
    ): List<CablePoint>? {
        if (lead.size == 1) return emptyList()
        val socket = lead.first()
        val axis = lead[1] - socket
        val boot = socket + axis * (SLEEVE_LENGTH / axis.norm())
        val height = boot.y - foot.y
        if (height < 2 * MIN_BEND_RADIUS) return null
        val horizontal = (next - foot).copy(y = .0)
        val forward = axis * (1 / axis.norm())
        val direction = if (horizontal.norm() < .00001) forward else horizontal * (1 / horizontal.norm())

        // One cubic spans the entire drop. Its handles follow the sleeve and the
        // ground stroke. For a planar drop the endpoint radius is 3h² / (2 * height).
        val handle = sqrt(2 * height * (1.5 * MIN_BEND_RADIUS) / 3)
        val reach = (foot - boot).dot(forward)
        if (reach < handle * (1 + max(.0, direction.dot(forward)) * .5)) return null
        val control = boot + forward * max(handle, reach * .75)
        val descent = foot - direction * handle
        val path = arrayListOf(socket, boot)
        val samples = ceil(boot.distance(foot) / CableRouting.SPACING).toInt().coerceIn(32, 96)
        for (i in 1 until samples) {
            val t = i.toDouble() / samples
            val u = 1 - t
            path += boot * (u * u * u) + control * (3 * u * u * t) + descent * (3 * u * t * t) + foot * (t * t * t)
        }
        for (i in 1..path.size) {
            val a = path[i - 1]
            val b = path.getOrElse(i) { foot }
            for ((u, v) in edges) {
                if (max(u.x, v.x) < min(a.x, b.x) - LIFT || min(u.x, v.x) > max(a.x, b.x) + LIFT ||
                    max(u.z, v.z) < min(a.z, b.z) - LIFT || min(u.z, v.z) > max(a.z, b.z) + LIFT ||
                    max(u.y, v.y) < min(a.y, b.y) - LIFT || min(u.y, v.y) > max(a.y, b.y) + LIFT
                ) {
                    continue
                }
                val steps = ceil(a.distance(b) / .015).toInt().coerceAtLeast(1)
                for (j in 0..steps) {
                    val p = a.toward(b, j.toDouble() / steps)
                    if (p.distance(p.closest(u, v)) < 2 * CableRouting.RADIUS + .001) return null
                }
            }
        }
        return path
    }

    private const val LIFT = 2 * CableRouting.RADIUS + .005

    private fun beneathMark(
        level: Level?,
        p: CablePoint,
        edges: List<Pair<CablePoint, CablePoint>>,
    ): CablePoint {
        var bottom = p.y
        val layers =
            edges
                .mapNotNull { (u, v) ->
                    val q = p.closest(u, v)
                    q.y.takeIf { it < p.y && hypot(p.x - q.x, p.z - q.z) < .054 }
                }.sortedDescending()
        if (layers.none { abs(it + LIFT - p.y) < .00001 }) return p
        if (level != null) WireTerrain.landing(level, p)?.let { return p.copy(y = it) }
        for (y in layers) {
            if (bottom - y > 2 * LIFT) break
            bottom = y
        }
        return p.copy(y = bottom)
    }

    private fun crossingEdges(
        points: List<CablePoint>,
        near: Collection<EthernetRun>,
        laid: List<CableSpan>,
        margin: Double = .06,
    ): List<Pair<CablePoint, CablePoint>> =
        buildList {
            val minX = points.minOf { it.x } - margin
            val maxX = points.maxOf { it.x } + margin
            val minZ = points.minOf { it.z } - margin
            val maxZ = points.maxOf { it.z } + margin

            fun collect(
                span: CableSpan,
                joint: Boolean,
            ) {
                val path = span.points
                // Exclude the continuous joint itself, not earlier bends in the same span.
                var skip = if (joint) CableRouting.SPACING else .0
                for (i in path.lastIndex downTo 1) {
                    val u = path[i - 1]
                    var v = path[i]
                    if (skip > .0) {
                        val length = u.distance(v)
                        if (length <= skip) {
                            skip -= length
                            continue
                        }
                        v = v.toward(u, skip / length)
                        skip = .0
                    }
                    if (max(u.x, v.x) < minX || min(u.x, v.x) > maxX ||
                        max(u.z, v.z) < minZ || min(u.z, v.z) > maxZ
                    ) {
                        continue
                    }
                    add(u to v)
                }
            }
            for (run in near) for (span in run.spans) collect(span, false)
            for ((i, span) in laid.withIndex()) collect(span, i == laid.lastIndex)
        }

    fun nearest(
        lines: Collection<EthernetRun>,
        eye: Vec3,
        look: Vec3,
        reach: Double,
    ): Pair<EthernetRun, Boolean>? {
        var selected: Pair<EthernetRun, Boolean>? = null
        var distance = .145
        for (line in lines) {
            for (reverse in listOf(false, true)) {
                val end = if (reverse) line.end else line.start
                val coil = line.parked && (reverse || line.spans.isEmpty())
                val p = end.point.vec().subtract(eye)
                val t = p.dot(look)
                if (t < 0 || t > reach + (if (coil) .5 else .0)) continue
                val gap =
                    if (coil) {
                        // A tall reel can be hit on its side or on the upper flange.
                        val height = if (line.reel) .47 else .16
                        val offset = p.subtract(look.scale(t))
                        val up = Vec3(.0, 1.0, .0).subtract(look.scale(look.y))
                        val y = (-offset.dot(up) / up.lengthSqr().coerceAtLeast(1e-8)).coerceIn(.0, height)
                        offset.add(up.scale(y)).length() * .42
                    } else {
                        p.subtract(look.scale(t)).length()
                    }
                if (gap < distance) {
                    distance = gap
                    selected = line to reverse
                }
            }
        }
        return selected
    }
}
