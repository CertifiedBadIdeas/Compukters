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
import java.util.TreeMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Vertical profile along the player's straight horizontal stroke. Never visits previous spans. */
internal object WireTerrain {
    private const val EPS = 1e-6
    private const val BEND = 2 * CableRouting.RADIUS
    private const val REACH = 8

    private data class Event(
        val t: Double,
        val height: Double,
        val change: Int,
    )

    /** Clip a stroke to the box footprint, leaving room for the turn over the lip. */
    private fun interval(
        a: CablePoint,
        b: CablePoint,
        box: AABB,
    ): Pair<Double, Double>? {
        var enter = .0
        var exit = 1.0

        fun clip(
            origin: Double,
            delta: Double,
            low: Double,
            high: Double,
        ): Boolean {
            if (abs(delta) < EPS) return origin > low - CableRouting.RADIUS && origin < high + CableRouting.RADIUS
            val u = (low - BEND - origin) / delta
            val v = (high + BEND - origin) / delta
            enter = max(enter, min(u, v))
            exit = min(exit, max(u, v))
            return exit - enter > EPS
        }
        if (!clip(a.x, b.x - a.x, box.minX, box.maxX) || !clip(a.z, b.z - a.z, box.minZ, box.maxZ)) return null
        return enter to exit
    }

    /** Probe below the exposed sleeve, not inside the equipment. Only a loaded
     * collision surface within reach of the free cable can support its weight. */
    fun support(
        level: Level,
        point: CablePoint,
        reach: Double,
    ): Double? {
        val x = floor(point.x).toInt()
        val z = floor(point.z).toInt()
        val top = floor(point.y).toInt()
        if (!level.hasChunkAt(BlockPos(x, top, z))) return null
        val bottom = point.y - reach
        for (y in top downTo floor(bottom - CableRouting.RADIUS).toInt()) {
            val pos = BlockPos(x, y, z)
            val shape = level.getBlockState(pos).getCollisionShape(level, pos)
            val surface =
                shape
                    .toAabbs()
                    .filter {
                        point.x - x in it.minX..it.maxX && point.z - z in it.minZ..it.maxZ &&
                            y + it.maxY + CableRouting.RADIUS <= point.y + EPS
                    }.maxOfOrNull { y + it.maxY }
            if (surface != null) return min(point.y, surface + CableRouting.RADIUS)
        }
        return bottom
    }

    fun landing(
        level: Level,
        point: CablePoint,
    ): Double? = support(level, point, REACH.toDouble())?.takeIf { it > point.y - REACH }

    fun route(
        level: Level,
        a: CablePoint,
        b: CablePoint,
    ): List<CablePoint>? {
        if (a.distance(b) > REACH) return null
        val low = min(a.y, b.y) - CableRouting.RADIUS
        val high = max(a.y, b.y) - CableRouting.RADIUS
        val base = floor(low + EPS).toInt()
        val boxes = mutableListOf<AABB>()

        fun columns(
            u: Double,
            v: Double,
        ) = floor(min(u, v) - BEND).toInt()..floor(max(u, v) + BEND).toInt()
        for (x in columns(a.x, b.x)) {
            for (z in columns(a.z, b.z)) {
                if (interval(a, b, AABB(BlockPos(x, base, z))) == null) continue
                if (!level.hasChunkAt(BlockPos(x, base, z))) return null
                for (y in base..base + REACH) {
                    val pos = BlockPos(x, y, z)
                    val shape = level.getBlockState(pos).getCollisionShape(level, pos)
                    if (shape.isEmpty && y + 1 >= high - EPS) break
                    for (local in shape.toAabbs()) {
                        val box = local.move(pos)
                        if (box.maxY > low + EPS) boxes.add(box)
                    }
                }
            }
        }
        return profile(a, b, boxes)
    }

    /** Sweep overlapping collision boxes in travel order, retaining the highest support. */
    fun profile(
        a: CablePoint,
        b: CablePoint,
        boxes: List<AABB>,
    ): List<CablePoint>? {
        val events = mutableListOf<Event>()
        val base = min(a.y, b.y)
        for (box in boxes) {
            val height = box.maxY + CableRouting.RADIUS
            if (height <= base + EPS) continue
            val (enter, exit) = interval(a, b, box) ?: continue
            events.add(Event(enter, height, 1))
            events.add(Event(exit, height, -1))
        }
        if (events.isEmpty()) return if (abs(a.y - b.y) < EPS) listOf(a, b) else null
        events.sortBy { it.t }
        val active = TreeMap<Double, Int>()
        active[base] = 1
        val path = mutableListOf(a)

        fun append(p: CablePoint) {
            if (path.last().distance(p) > EPS) path.add(p)
        }
        var i = 0
        while (i < events.size) {
            val t = events[i].t
            do {
                val event = events[i++]
                val count = (active[event.height] ?: 0) + event.change
                if (count == 0) active.remove(event.height) else active[event.height] = count
            } while (i < events.size && events[i].t - t < EPS)
            val height = if (t >= 1 - EPS) b.y else active.lastKey()
            if (abs(height - path.last().y) < EPS) continue
            val point = a.toward(b, t)
            append(point.copy(y = path.last().y))
            append(point.copy(y = height))
        }
        if (abs(path.last().y - b.y) > EPS) return null
        append(b)
        return corners(path)
    }

    /** Include each quarter circle in the measured route and the saved geometry. */
    private fun corners(path: List<CablePoint>): List<CablePoint> =
        buildList {
            add(path.first())
            for (i in 1 until path.lastIndex) {
                val p = path[i]
                val before = p - path[i - 1]
                val after = path[i + 1] - p
                val radius = min(BEND, .45 * min(before.norm(), after.norm()))
                val incoming = before * (radius / before.norm())
                val outgoing = after * (radius / after.norm())
                for (j in 0..6) {
                    val angle = j * PI / 12
                    add(p - incoming * (1 - sin(angle)) + outgoing * (1 - cos(angle)))
                }
            }
            add(path.last())
        }
}
