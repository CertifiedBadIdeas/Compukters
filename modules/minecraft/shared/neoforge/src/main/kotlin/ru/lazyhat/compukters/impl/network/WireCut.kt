/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.abs
import kotlin.math.roundToInt

/** A hit on the laid jacket. Both sides independently pick from the player's sight line. */
internal class WireCut(
    val line: EthernetRun,
    val point: Vec3,
    val axis: Vec3,
    val firstMm: Int,
) {
    val secondMm get() = line.mm - firstMm

    /** Leave a visible gap. Each tip retains its small retraction as recoverable slack. */
    fun split(
        id: Long,
        rough: Boolean,
    ): Pair<EthernetRun, EthernetRun> {
        val kind = if (rough) Termination.ROUGH else Termination.CUT
        val left = prefix(line.spans, firstMm / 1000.0 - RETRACT)
        val right = prefix(line.reversed().spans, line.metres - firstMm / 1000.0 - RETRACT)
        val first =
            EthernetRun(
                line.id,
                line.start,
                CableEnd(left.last().points.last(), kind),
                left,
                line.color,
                coilMm = firstMm - (left.sumOf { it.metres } * 1000).roundToInt(),
            )
        val second =
            line.copy(
                id = id,
                start = CableEnd(right.last().points.last(), kind),
                spans = right.asReversed().map { CableSpan(it.points.asReversed()) },
                coilMm = secondMm - (right.sumOf { it.metres } * 1000).roundToInt(),
            )
        return first to second
    }

    private fun prefix(
        spans: List<CableSpan>,
        metres: Double,
    ): List<CableSpan> =
        buildList {
            var left = metres
            for (span in spans) {
                if (left < .00001) break
                if (left >= span.metres) {
                    add(span)
                    left -= span.metres
                    continue
                }
                val points = mutableListOf(span.points.first())
                for (p in span.points.drop(1)) {
                    val a = points.last()
                    val distance = a.distance(p)
                    if (left <= distance) {
                        if (left > .00001) points += a.toward(p, left / distance)
                        break
                    }
                    points += p
                    left -= distance
                }
                if (points.size > 1) add(CableSpan(points))
                break
            }
        }

    companion object {
        private const val RETRACT = .045
        private const val AIM = .06

        fun aim(
            player: Player,
            lines: Collection<EthernetRun>,
        ): WireCut? {
            val range = player.blockInteractionRange()
            val hit = player.pick(range, 1f, false)
            val reach = minOf(range, player.eyePosition.distanceTo(hit.location) + .015)
            return pick(lines, player.eyePosition, player.lookAngle, reach)
        }

        fun pick(
            lines: Collection<EthernetRun>,
            eye: Vec3,
            look: Vec3,
            reach: Double,
        ): WireCut? {
            var result: WireCut? = null
            var best = Double.POSITIVE_INFINITY
            for (line in lines) {
                if (line.winding != 0L || line.spans.isEmpty()) continue
                var walked = .0
                for (span in line.spans) {
                    for (i in 1 until span.points.size) {
                        val a = span.points[i - 1]
                        val b = span.points[i]
                        val length = a.distance(b)
                        val before = walked
                        walked += length
                        if (length < .00001) continue
                        val origin = a.vec().subtract(eye)
                        if (origin.lengthSqr() > (reach + length + AIM) * (reach + length + AIM)) continue
                        val edge = b.vec().subtract(a.vec())
                        val projected = edge.subtract(look.scale(look.dot(edge)))
                        val t = (-origin.dot(projected) / projected.lengthSqr().coerceAtLeast(1e-12)).coerceIn(.0, 1.0)
                        val offset = origin.add(edge.scale(t))
                        val depth = look.dot(offset)
                        if (depth !in .0..reach) continue
                        val gap = offset.subtract(look.scale(depth)).length()
                        if (gap > AIM) continue
                        val mm = ((before + t * length) * 1000).roundToInt()
                        val point = eye.add(offset)
                        // Keep the existing endpoint and coil interactions accessible.
                        if (mm < 100 || line.metres - mm / 1000.0 < .1 ||
                            point.distanceTo(line.start.point.vec()) < clearance(line.start) ||
                            point.distanceTo(line.end.point.vec()) < if (line.parked) .33 else clearance(line.end)
                        ) {
                            continue
                        }
                        val score = gap + depth * .01
                        if (score < best || (abs(score - best) < 1e-9 && line.id < (result?.line?.id ?: Long.MAX_VALUE))) {
                            best = score
                            result = WireCut(line, point, edge.normalize(), mm)
                        }
                    }
                }
            }
            return result
        }

        private fun clearance(end: CableEnd) = if (end.kind == Termination.PLUG) WireGeometry.SLEEVE_LENGTH + RETRACT else .145
    }
}
