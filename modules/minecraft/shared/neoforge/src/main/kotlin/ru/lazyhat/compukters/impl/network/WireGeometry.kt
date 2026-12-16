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
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.network.NetworkSwitchBlock
import ru.lazyhat.compukters.minecraft.network.EthernetPort
import ru.lazyhat.compukters.minecraft.network.cableLead
import ru.lazyhat.compukters.minecraft.network.point
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal data class WireTarget(
    val point: CablePoint,
    val jack: EthernetJack? = null,
)

internal object WireGeometry {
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
        if (face != Direction.UP) return null
        val p = hit.location
        return WireTarget(CablePoint(CableRouting.snap(p.x), p.y + CableRouting.RADIUS, CableRouting.snap(p.z)))
    }

    // The seated plug stays rigid through the last rib. Use the same bend radius as the jacket mesh.
    const val SLEEVE_LENGTH = .174
    const val BEND_RADII = 3.0
    const val MIN_BEND_RADIUS = BEND_RADII * CableRouting.RADIUS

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
        private val bridge = PortBridge.between(a, b)
        private val floor by lazy(LazyThreadSafetyMode.NONE) { floorLeg(a, b, near, level, laid) }
        private fun accepts(span: CableSpan) =
            space?.accepts(span) != false && (bridge == null || bridge.inFront(span))

        val minimum: CableSpan? = bridge?.let { it.span(it.minimumMm / 1000.0) }?.takeIf { clear(it) }
            ?: floor?.takeIf { accepts(it) }

        fun fit(length: Double): CableSpan? {
            val base = minimum ?: return null
            if (length < base.metres - .0005) return null
            if (length < base.metres + .0005) return base
            val ground = floor
            if (ground != null && length >= ground.metres - .0005) {
                fitFloor(ground, length)?.let { return it }
            }
            val pair = bridge ?: return null
            for (mirror in listOf(false, true)) {
                val span = pair.span(length, mirror) ?: continue
                if (clear(span)) return span
            }
            return null
        }

        // Crossings were lifted on the measured stroke. Check only the replacement
        // section, including the two tangents, against the actual footprint of the coil.
        private fun clear(route: CableSpan, floor: CableSpan? = null): Boolean {
            if (!accepts(route)) return false
            if (near.isEmpty() && laid.isEmpty()) return true
            val path = route.points
            val original = floor?.points.orEmpty()
            val limit = min(path.size, original.size)
            var lo = 0
            var hi = 0
            while (lo < limit && path[lo] == original[lo]) lo++
            while (hi < limit - lo && path[path.lastIndex - hi] == original[original.lastIndex - hi]) hi++
            if (lo == path.size) return true
            val changed = path.subList(max(0, lo - 1), min(path.size, path.size - hi + 1))
            val edges = crossingEdges(changed, near, laid)
            if (edges.isEmpty()) return true
            for (i in 1 until changed.size) {
                val u = changed[i - 1]
                val v = changed[i]
                val steps = ceil(u.distance(v) / .025).toInt().coerceAtLeast(1)
                for ((p, q) in edges) {
                    if (max(p.x, q.x) < min(u.x, v.x) - LIFT || min(p.x, q.x) > max(u.x, v.x) + LIFT ||
                        max(p.z, q.z) < min(u.z, v.z) - LIFT || min(p.z, q.z) > max(u.z, v.z) + LIFT
                    ) continue
                    // A point within one diameter of the edge has a sample at
                    // most hypot(.052, .0125) away, including both endpoints.
                    for (j in 0..steps) {
                        val point = u.toward(v, j.toDouble() / steps)
                        if (point.distance(point.closest(p, q)) < .054) return false
                    }
                }
            }
            return true
        }

        private fun fitFloor(floor: CableSpan, length: Double): CableSpan? {
            val spare = length - floor.metres
            val first = CableRouting.slack(floor, spare)
            if (first != null && clear(first, floor)) return first
            val opposite = CableRouting.slack(floor, spare, side = -1)
            if (opposite != null && opposite != first && clear(opposite, floor)) return opposite

            // Two parallel leads may straddle another run. A wider U can go around
            // its coil instead of following the short measured crossing over it.
            if (bridge == null) return null
            val left = cableLead(a.point, a.jack)
            val right = cableLead(b.point, b.jack)
            if (abs(left.last().y - right.last().y) > .00001) return null
            val flat = CableSpan(left + right.asReversed())
            var previous: CableSpan? = null
            for (unwind in 0..8) {
                val route = CableRouting.slack(flat, length - flat.metres, unwind = unwind) ?: continue
                if (route == previous) break
                if (route != first && route != opposite && clear(route, floor)) return route
                previous = route
            }
            return null
        }
    }

    private fun floorLeg(
        a: WireTarget,
        b: WireTarget,
        near: Collection<EthernetRun>,
        level: Level? = null,
        laid: List<CableSpan> = emptyList(),
    ): CableSpan? {
        val left = cableLead(a.point, a.jack)
        val right = cableLead(b.point, b.jack)
        val edges = crossingEdges(left + right, near, laid)
        val floor = left.last()
        // A mark on a crossing is already elevated. Trace the terrain from the
        // support below it and preserve the exact saved position at the join.
        val ground = if (a.jack == null && laid.isNotEmpty()) beneathMark(floor, edges) else floor
        val middle =
            if (level == null) {
                if (abs(ground.y - right.last().y) > .00001) return null
                listOf(ground, right.last())
            } else {
                WireTerrain.route(level, ground, right.last()) ?: return null
            }
        val points = left.dropLast(1) + middle + right.asReversed().drop(1)
        return CableRouting.span(points, start = left.first(), liftEnd = b.jack == null) { p ->
            var support: Double? = null
            for ((u, v) in edges) {
                val q = p.closest(u, v)
                if (abs(p.y - q.y) < .22 && hypot(p.x - q.x, p.z - q.z) < .054) {
                    support = maxOf(support ?: p.y, q.y + LIFT)
                }
            }
            support
        }
    }

    private const val LIFT = 2 * CableRouting.RADIUS + .005

    private fun beneathMark(
        p: CablePoint,
        edges: List<Pair<CablePoint, CablePoint>>,
    ): CablePoint {
        var bottom = p.y
        var raised = false
        for ((u, v) in edges) {
            val q = p.closest(u, v)
            if (q.y >= p.y || p.y - q.y > .26 || hypot(p.x - q.x, p.z - q.z) >= .054) continue
            if (abs(q.y + LIFT - p.y) < .00001) raised = true
            bottom = min(bottom, q.y)
        }
        return if (raised) p.copy(y = bottom) else p
    }

    private fun crossingEdges(
        points: List<CablePoint>,
        near: Collection<EthernetRun>,
        laid: List<CableSpan>,
    ): List<Pair<CablePoint, CablePoint>> =
        buildList {
            val minX = points.minOf { it.x } - .06
            val maxX = points.maxOf { it.x } + .06
            val minZ = points.minOf { it.z } - .06
            val maxZ = points.maxOf { it.z } + .06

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
