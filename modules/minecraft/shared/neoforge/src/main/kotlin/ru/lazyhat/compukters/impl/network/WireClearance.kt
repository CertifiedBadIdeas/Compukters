/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSolver
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A short-lived collision cache for one placement, shared by its candidate paths. */
internal class WireClearance(
    private val level: Level,
    private val start: Long?,
    private val end: Long?,
) {
    private val boxes = mutableMapOf<BlockPos, List<AABB>>()
    val obstacles = mutableListOf<CableSolver.Box>()
    var obstruction: CablePoint? = null
        private set

    private fun shapes(pos: BlockPos) =
        level
            .getBlockState(pos)
            .getCollisionShape(level, pos)
            .toAabbs()
            .map { it.move(pos) }

    fun unchanged() = boxes.all { (pos, saved) -> level.hasChunkAt(pos) && shapes(pos) == saved }

    fun accepts(span: CableSpan): Boolean {
        for (i in 1 until span.points.size) {
            val a = span.points[i - 1]
            val b = span.points[i]

            fun cells(
                u: Double,
                v: Double,
            ) = floor(min(u, v) - R).toInt()..floor(max(u, v) + R).toInt()
            for (x in cells(a.x, b.x)) {
                for (z in cells(a.z, b.z)) {
                    for (y in cells(a.y, b.y)) {
                        val pos = BlockPos(x, y, z)
                        // Only a seated sleeve may overlap its own panel.
                        if ((i == 1 && pos.asLong() == start) || (i == span.points.lastIndex && pos.asLong() == end)) continue
                        val shapes =
                            boxes.getOrPut(pos) {
                                if (!level.hasChunkAt(pos)) return false
                                shapes(pos)
                            }
                        for (box in shapes) {
                            val hit = contact(a, b, box) ?: continue
                            if (obstruction == null) obstruction = hit
                            val bounds =
                                CableSolver.Box(
                                    CablePoint(box.minX, box.minY, box.minZ),
                                    CablePoint(box.maxX, box.maxY, box.maxZ),
                                )
                            if (bounds !in obstacles) obstacles.add(bounds)
                            return false
                        }
                    }
                }
            }
        }
        return true
    }

    companion object {
        // Permit contact and sub-millimetre chord error on rounded terrain bends.
        private const val R = CableRouting.RADIUS - .0005

        /** Minimise distance along the entire edge, including thin shapes and rounded corners. */
        fun contact(
            a: CablePoint,
            b: CablePoint,
            box: AABB,
        ): CablePoint? {
            if (max(a.x, b.x) <= box.minX - R || min(a.x, b.x) >= box.maxX + R ||
                max(a.y, b.y) <= box.minY - R || min(a.y, b.y) >= box.maxY + R ||
                max(a.z, b.z) <= box.minZ - R || min(a.z, b.z) >= box.maxZ + R
            ) {
                return null
            }
            val d = b - a
            var lo = .0
            var hi = 1.0
            // Squared point-to-box distance is convex. The sign of its derivative
            // selects the half containing a minimum even for a grazing edge.
            repeat(18) {
                val t = (lo + hi) / 2
                val p = a.toward(b, t)
                val dx = p.x - p.x.coerceIn(box.minX, box.maxX)
                val dy = p.y - p.y.coerceIn(box.minY, box.maxY)
                val dz = p.z - p.z.coerceIn(box.minZ, box.maxZ)
                if (dx * d.x + dy * d.y + dz * d.z < 0) lo = t else hi = t
            }
            val closest = a.toward(b, hi)
            return closest.takeIf { box.distanceToSqr(it.vec()) < R * R }
        }
    }
}
