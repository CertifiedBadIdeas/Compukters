/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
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
import ru.lazyhat.compukters.minecraft.network.cableLead
import ru.lazyhat.compukters.minecraft.network.point
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
        val centre = Vec3.atCenterOf(pos)
        val delta = hit.location.subtract(centre)
        if (state.block is NetworkSwitchBlock) {
            val index = NetworkSwitchBlock.FACES.indexOf(face)
            if (index < 0) return null
            return socket(pos, face, index, true)
        }
        if (state.block is ComputerBlock) {
            if (face != state.getValue(ComputerBlock.FACING).opposite) return null
            val side = face.clockWise
            return socket(pos, face, if (delta.x * side.stepX + delta.z * side.stepZ > 0) 1 else 0, false)
        }
        if (face != Direction.UP) return null
        val p = hit.location
        return WireTarget(CablePoint(CableRouting.snap(p.x), p.y + CableRouting.RADIUS, CableRouting.snap(p.z)))
    }

    private fun socket(
        pos: BlockPos,
        face: Direction,
        index: Int,
        hub: Boolean,
    ): WireTarget {
        val centre = Vec3.atCenterOf(pos)
        val offset =
            if (hub) {
                0.0
            } else if (index == 0) {
                -.16
            } else {
                .16
            }
        val side = face.clockWise
        val p = centre.add(face.stepX * .51 + side.stepX * offset, if (hub) 0.0 else -.10, face.stepZ * .51 + side.stepZ * offset)
        return WireTarget(p.point(), EthernetJack(pos.asLong(), index, hub))
    }

    fun leg(
        a: WireTarget,
        b: WireTarget,
        near: Collection<EthernetRun>,
        extra: Double = 0.0,
    ): CableSpan? {
        val points = cableLead(a.point, a.jack) + cableLead(b.point, b.jack).asReversed()
        val minX = points.minOf { it.x } - .06
        val maxX = points.maxOf { it.x } + .06
        val minZ = points.minOf { it.z } - .06
        val maxZ = points.maxOf { it.z } + .06
        val edges =
            buildList {
                for (run in near) {
                    for (span in run.spans) {
                        val path = span.points
                        for (i in 1 until path.size) {
                            val u = path[i - 1]
                            val v = path[i]
                            if (max(u.x, v.x) < minX || min(u.x, v.x) > maxX ||
                                max(u.z, v.z) < minZ || min(u.z, v.z) > maxZ
                            ) {
                                continue
                            }
                            add(u to v)
                        }
                    }
                }
            }
        val base =
            CableRouting.span(points) { p ->
                var support: Double? = null
                for ((u, v) in edges) {
                    val q = p.closest(u, v)
                    if (abs(p.y - q.y) < .22 && hypot(p.x - q.x, p.z - q.z) < .054) support = maxOf(support ?: p.y, q.y + .057)
                }
                support
            } ?: return null
        return CableRouting.slack(base, extra)
    }

    /** Project onto the first visible portion of this run under the reticle.
     * Stop at the first gap so that crossing a loop cannot select a later turn.
     */
    fun cursorMm(
        line: EthernetRun,
        eye: Vec3,
        look: Vec3,
        reach: Double,
    ): Int {
        var length = 0.0
        var best = .12 * .12
        var along = -1.0
        val direction = look.normalize()
        search@ for (span in line.spans) {
            for (i in 1 until span.points.size) {
                val a = span.points[i - 1].vec().subtract(eye)
                val segment =
                    span.points[i]
                        .vec()
                        .subtract(eye)
                        .subtract(a)
                val size = segment.length()
                if (size < 1e-8) continue
                // Closest point on the edge after projecting both endpoints into the view plane.
                val across = segment.subtract(direction.scale(segment.dot(direction)))
                val t = if (across.lengthSqr() < 1e-12) 0.0 else (-a.dot(across) / across.lengthSqr()).coerceIn(0.0, 1.0)
                val p = a.add(segment.scale(t))
                val depth = p.dot(direction)
                val gap = p.subtract(direction.scale(depth)).lengthSqr()
                if (depth !in 0.0..reach || gap > .12 * .12) {
                    if (along >= 0.0) break@search
                } else if (gap < best) {
                    best = gap
                    along = length + size * t
                }
                length += size
                if (length >= 2 * reach) break@search
            }
        }
        if (along < 0.0) return 0
        val left = line.metres - along
        if (left <= .06) return line.mm
        if (along < .015) return 0
        return (along * 1000).roundToInt() + line.coilMm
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
