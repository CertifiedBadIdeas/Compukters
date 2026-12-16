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
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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

    private fun adjacent(
        a: WireTarget,
        b: WireTarget,
    ): Boolean {
        val first = a.jack ?: return false
        val second = b.jack ?: return false
        return !first.switch && !second.switch && first.block == second.block && first.socket != second.socket
    }

    /** Two symmetric bends leave the sleeves straight and meet a central bridge.
     * More stock increases both the projection and the sag until the cable reaches the floor. */
    private fun jumper(
        a: WireTarget,
        b: WireTarget,
        length: Double,
    ): CableSpan? {
        val axis = cableLead(a.point, a.jack)[1].vec().subtract(a.point.vec()).normalize()
        val across =
            b.point
                .vec()
                .subtract(a.point.vec())
                .normalize()
        val halfWidth = a.point.distance(b.point) / 2
        val minimum = minimumJumperMm(halfWidth * 2) ?: return null
        if (length < minimum / 1000.0) return null
        val clearance = a.point.y - cableLead(a.point, a.jack).last().y
        val steps = 16

        fun sample(
            i: Int,
            looseness: Double,
        ): Vec3 {
            val t = i.toDouble() / steps
            val u = 1 - t
            val blend = t * t * (1 + 2 * u)
            // Open the two bends before letting gravity pull the loop down.
            val radius = MIN_BEND_RADIUS + (halfWidth - MIN_BEND_RADIUS) * looseness
            val angle = t * PI / 2
            val sag = looseness * looseness
            val outward = radius * sin(angle) * (1 - sag) + (.255 * blend + 3 * t * u * u * .202) * sag
            val sideways = radius * (1 - cos(angle)) * (1 - sag) + (halfWidth * blend - 3 * t * t * u * .207) * sag
            return Vec3(sideways, -clearance * sag * blend, SLEEVE_LENGTH + outward)
        }
        var low = .0
        var high = 1.0
        repeat(18) {
            val looseness = (low + high) / 2
            var previous = Vec3.ZERO
            var distance = .0
            for (i in 0..steps) {
                val point = sample(i, looseness)
                distance += point.distanceTo(previous)
                previous = point
            }
            val bridge = 2 * (halfWidth - previous.x)
            if (distance * 2 + bridge < length) low = looseness else high = looseness
        }
        val points =
            buildList {
                add(a.point)
                for (i in 0..(2 * steps + 1)) {
                    val left = i <= steps
                    val relative = sample(if (left) i else 2 * steps + 1 - i, high)
                    val origin = if (left) a.point else b.point
                    add(
                        origin
                            .vec()
                            .add(axis.scale(relative.z))
                            .add(across.scale(if (left) relative.x else -relative.x))
                            .add(.0, relative.y, .0)
                            .point(),
                    )
                }
                add(b.point)
            }
        return CableSpan(points).takeIf { abs(it.metres - length) < .00001 }
    }

    fun leg(
        a: WireTarget,
        b: WireTarget,
        near: Collection<EthernetRun>,
        level: Level? = null,
        laid: List<CableSpan> = emptyList(),
    ): CableSpan? {
        if (!adjacent(a, b)) return floorLeg(a, b, near, level, laid)
        val mm = minimumJumperMm(a.point.distance(b.point)) ?: return null
        return jumper(a, b, mm / 1000.0)
    }

    fun fit(
        a: WireTarget,
        b: WireTarget,
        base: CableSpan,
        length: Double,
        near: Collection<EthernetRun>,
        laid: List<CableSpan> = emptyList(),
    ): CableSpan? {
        if (length < base.metres - .0005) return null
        if (length < base.metres + .0005) return base
        val floor = if (adjacent(a, b)) floorLeg(a, b, near) else base
        if (floor == null || length < floor.metres - .0005) return jumper(a, b, length)

        // Crossings were lifted on the measured stroke. Check only the replacement
        // section, including the two tangents, against the actual footprint of the coil.
        fun clear(route: CableSpan): Boolean {
            if (near.isEmpty() && laid.isEmpty()) return true
            val path = route.points
            val original = floor.points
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

        val spare = length - floor.metres
        val first = CableRouting.slack(floor, spare)
        if (first != null && clear(first)) return first
        val opposite = CableRouting.slack(floor, spare, side = -1)
        if (opposite != null && opposite != first && clear(opposite)) return opposite

        // Two parallel leads may straddle another run. A wider U can go around
        // its coil instead of following the short measured crossing over it.
        if (a.jack == null || b.jack == null) return null
        val left = cableLead(a.point, a.jack)
        val right = cableLead(b.point, b.jack)
        val axis = left[1] - left.first()
        if (axis.dot(right[1] - right.first()) <= 0 ||
            abs(axis.dot(left.last() - right.last())) > .00001 ||
            abs(left.last().y - right.last().y) > .00001
        ) return null
        val flat = CableSpan(left + right.asReversed())
        var previous: CableSpan? = null
        for (unwind in 0..8) {
            val route = CableRouting.slack(flat, length - flat.metres, unwind = unwind) ?: continue
            if (route == previous) break
            if (route != first && route != opposite && clear(route)) return route
            previous = route
        }
        return null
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
