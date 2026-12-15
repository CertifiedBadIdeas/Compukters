/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.peripheral.ConfiguratorOutlineMesh.Vertex
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** World-space geometry is built once on receipt, never during server ticks. */
internal class WireMesh(
    private val color: Int,
) {
    private val vertices = ArrayList<Vertex>()

    private fun face(
        a: Vec3,
        b: Vec3,
        c: Vec3,
        d: Vec3,
        shade: Int,
    ) {
        val normal = b.subtract(a).cross(d.subtract(a)).normalize()
        val light = .78 + normal.y * .17 + normal.x * .05
        val rgb =
            (0xff shl 24) or (((shade shr 16 and 255) * light).toInt() shl 16) or (((shade shr 8 and 255) * light).toInt() shl 8) or
                ((shade and 255) * light).toInt()
        for (p in listOf(a, b, c, d))vertices += Vertex(p, rgb, .5f, .5f, normal.x.toFloat(), normal.y.toFloat(), normal.z.toFloat())
    }

    private fun tube(
        points: List<Vec3>,
        radius: Double,
        shade: Int,
    ) {
        var previous: List<Vec3>? = null
        var axis = Vec3(0.0, 1.0, 0.0)
        for (i in points.indices) {
            val p = points[i]
            val normal = points[min(i + 1, points.lastIndex)].subtract(points[max(i - 1, 0)]).normalize()
            if (abs(axis.dot(normal)) > .98) axis = Vec3(1.0, 0.0, 0.0)
            val u = normal.cross(axis).normalize()
            axis = u.cross(normal).normalize()
            val ring = List(8) { j -> p.add(u.scale(radius * cos(PI * j / 4))).add(axis.scale(radius * sin(PI * j / 4))) }
            val old = previous
            if (old != null) {
                for (j in ring.indices) {
                    val k = (j + 1) % 8
                    face(old[j], ring[j], ring[k], old[k], shade)
                }
            }
            previous = ring
        }
    }

    private fun cap(
        e: CableEnd,
        next: Vec3,
    ) {
        val p = e.point.vec()
        val d = next.subtract(p).normalize()
        when (e.kind) {
            Termination.PLUG -> {
                tube(listOf(p, p.add(d.scale(.087))), .063, 0xd1e4ef)
                tube(listOf(p.add(d.scale(.085)), p.add(d.scale(.142))), .047, color)
            }

            Termination.STRIPPED -> {
                for (i in -1..1) {
                    val offset = Vec3(.011 * i, .009, .011 * i)
                    tube(listOf(p.add(offset), p.add(offset).subtract(d.scale(.05))), .006, listOf(0x62ee8a, 0xffac47, 0xffffff)[i + 1])
                }
            }

            else -> {
                return
            }
        }
    }

    private fun draw(run: EthernetRun) {
        val points = mutableListOf<Vec3>()
        for ((i, span) in run.spans.withIndex())points.addAll(span.points.drop(if (i == 0) 0 else 1).map { it.vec() })
        if (points.size > 1) {
            tube(points, CableRouting.RADIUS, color)
            cap(run.start, points[1])
            cap(run.end, points[points.size - 2])
        }
        if (run.coilMm > 0 && (run.reel || run.spans.isEmpty())) {
            val p = run.end.point.vec()
            val turns = (run.coilMm / 1800.0).coerceIn(.18, 8.0)
            val r = if (run.reel) .225 else .29
            val n = ceil(turns * 32).toInt()
            tube(
                (0..n).map { i ->
                    val t = i.toDouble() / n * turns
                    p.add(r * sin(t * 2 * PI), t * .052, r * cos(t * 2 * PI))
                },
                .026,
                color,
            )
            if (run.reel) {
                for (y in listOf(.0, turns * .052)) {
                    tube(
                        (0..32).map { i ->
                            p.add(.265 * sin(PI * i / 16), y, .265 * cos(PI * i / 16))
                        },
                        .033,
                        0x444c60,
                    )
                }
            }
        }
    }

    companion object {
        val colors = intArrayOf(0x42c7ff, 0xffa245, 0x66e5af, 0xbb90ff, 0xfc637b, 0xffde74)

        fun build(
            run: EthernetRun,
            index: Int,
        ): List<Vertex> = WireMesh(colors[index]).apply { draw(run) }.vertices

        fun span(
            span: CableSpan,
            index: Int,
            bad: Boolean,
        ): List<Vertex> =
            WireMesh(colors[index])
                .apply {
                    tube(span.points.map { it.vec() }, .022, if (bad) 0xff4949 else color)
                }.vertices
    }
}
