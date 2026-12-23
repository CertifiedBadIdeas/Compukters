/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.peripheral.ConfiguratorOutlineMesh.Vertex
import ru.lazyhat.compukters.minecraft.network.cableLead
import ru.lazyhat.compukters.minecraft.network.point
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** World-space geometry is built once on receipt, never during server ticks. */
internal class WireMesh(
    private val color: Int,
    private val sides: Int = 8,
    private val origin: Vec3 = Vec3.ZERO,
    private val sink: VertexConsumer? = null,
) {
    private val vertices = ArrayList<Vertex>()

    private fun face(
        a: Vec3,
        b: Vec3,
        c: Vec3,
        d: Vec3,
        shade: Int,
    ) {
        // Tiny contact faces can be below Vec3.normalize's zero-vector threshold.
        val cross = b.subtract(a).cross(d.subtract(a))
        val length = cross.length()
        if (length < 1e-12) return
        val normal = cross.scale(1.0 / length)
        val light = .78 + normal.y * .17 + normal.x * .05
        val rgb =
            (0xff shl 24) or (((shade shr 16 and 255) * light).toInt() shl 16) or (((shade shr 8 and 255) * light).toInt() shl 8) or
                ((shade and 255) * light).toInt()

        fun emit(p: Vec3) {
            if (sink == null) {
                vertices += Vertex(p, rgb, .5f, .5f, normal.x.toFloat(), normal.y.toFloat(), normal.z.toFloat())
            } else {
                sink.addVertex((p.x - origin.x).toFloat(), (p.y - origin.y).toFloat(), (p.z - origin.z).toFloat()).setColor(rgb)
            }
        }
        emit(a)
        emit(b)
        emit(c)
        emit(d)
    }

    /** Fillet visible bends on the client only. Never change the measured path. */
    private fun rounded(
        path: List<Vec3>,
        radius: Double,
    ): List<Vec3> {
        val points = ArrayList<Vec3>(path.size)
        for (p in path) {
            if (points.isEmpty() || points.last().distanceToSqr(p) > 1e-8) points += p
        }
        if (points.size < 3) return points
        return buildList {
            add(points.first())
            for (i in 1 until points.lastIndex) {
                val p = points[i]
                val before = p.subtract(points[i - 1])
                val after = points[i + 1].subtract(p)
                val incoming = before.normalize()
                val outgoing = after.normalize()
                val cosine = incoming.dot(outgoing).coerceIn(-1.0, 1.0)
                if (cosine > .94 || cosine < -.995) {
                    add(p)
                    continue
                }
                val angle = acos(cosine)
                val ratio = tan(angle / 2)
                val trim = min(WireGeometry.BEND_RADII * radius * ratio, min(before.length(), after.length()) * .45)
                val bendRadius = trim / ratio
                val start = p.subtract(incoming.scale(trim))
                val inward = outgoing.subtract(incoming.scale(cosine)).normalize()
                val steps = ceil(angle / (PI / 12)).toInt()
                for (j in 0..steps) {
                    val t = angle * j / steps
                    add(start.add(incoming.scale(bendRadius * sin(t))).add(inward.scale(bendRadius * (1 - cos(t)))))
                }
            }
            add(points.last())
        }
    }

    private fun tube(
        path: List<Vec3>,
        radius: Double,
        shade: Int,
    ) {
        // Vec3.normalize returns zero on sub-0.1 mm edges. A tiny fillet must not
        // collapse the transported cross section for the rest of the cable.
        val points = ArrayList<Vec3>()
        for (p in rounded(path, radius)) {
            if (points.isEmpty() || points.last().distanceToSqr(p) > 1e-8) points.add(p)
        }
        if (points.size < 2) return
        var previous: List<Vec3>? = null
        var tangent = points[1].subtract(points[0]).normalize()
        var axis = if (abs(tangent.y) > .98) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 1.0, 0.0)
        for ((i, p) in points.withIndex()) {
            val incoming = if (i == 0) tangent else p.subtract(points[i - 1]).normalize()
            val outgoing = if (i == points.lastIndex) incoming else points[i + 1].subtract(p).normalize()
            // Bisect unit directions so short edges never inherit a long neighbour's tilt.
            val sum = incoming.add(outgoing)
            val direction = if (sum.lengthSqr() < 1e-8) outgoing else sum.normalize()
            // Parallel transport the section without introducing a twist on steep slopes.
            val turn = tangent.cross(direction)
            val dot = tangent.dot(direction)
            if (dot > -.99999) {
                val v = turn.cross(axis)
                axis = axis.add(v).add(turn.cross(v).scale(1 / (1 + dot)))
            }
            tangent = direction
            val u = tangent.cross(axis).normalize()
            axis = u.cross(tangent).normalize()
            val ring =
                List(sides) { j -> p.add(u.scale(radius * cos(2 * PI * j / sides))).add(axis.scale(radius * sin(2 * PI * j / sides))) }
            if (i == 0 || i == points.lastIndex) {
                val end = if (i == 0) ring else ring.asReversed()
                for (j in 1..(sides - 3) step 2) face(end[0], end[j], end[j + 1], end[j + 2], shade)
            }
            val old = previous
            if (old != null) {
                for (j in ring.indices) {
                    val k = (j + 1) % sides
                    face(old[j], ring[j], ring[k], old[k], shade)
                }
            }
            previous = ring
        }
    }

    private fun plug(
        e: CableEnd,
        direction: Vec3,
    ) {
        val reference = if (abs(direction.y) < .98) Vec3(0.0, 1.0, 0.0) else Vec3(0.0, 0.0, 1.0)
        val right = reference.cross(direction).normalize()
        val up = direction.cross(right).normalize()
        val origin = e.point.vec().add(up.scale(if (e.jack == null) .037 else 0.0))

        fun box(
            x: Double,
            y: Double,
            z: Double,
            width: Double,
            height: Double,
            depth: Double,
            shade: Int,
        ) {
            fun corner(
                dx: Double,
                dy: Double,
                dz: Double,
            ) = origin.add(right.scale(x + dx)).add(up.scale(y + dy)).add(direction.scale(z + dz))
            val a = corner(.0, .0, .0)
            val b = corner(width, .0, .0)
            val c = corner(width, height, .0)
            val d = corner(.0, height, .0)
            val f = corner(.0, .0, depth)
            val g = corner(width, .0, depth)
            val h = corner(width, height, depth)
            val k = corner(.0, height, depth)
            face(d, c, b, a, shade)
            face(f, g, h, k, shade)
            face(a, b, g, f, shade)
            face(b, c, h, g, shade)
            face(c, d, k, h, shade)
            face(d, a, f, k, shade)
        }

        // Rectangular 8P8C shell, contact strip, spring latch and jacket grip.
        box(-.079, -.054, .0, .158, .108, .103, 0xc0d3de)
        if (sides < 8) {
            if (e.jack == null) box(-.068, -.042, -.098, .136, .082, .098, 0xa2c2d5)
            box(-.062, -.045, .103, .124, .09, .075, color)
            return
        }
        // The spring latch faces up. The mating surface faces down and slides inside the jack.
        if (e.jack == null) {
            // The narrower insert disappears inside the socket up to the shoulder.
            box(-.068, -.042, -.098, .136, .082, .098, 0xa2c2d5)
            for (x in listOf(-.073, .068)) box(x, -.028, -.092, .005, .051, .092, 0xe6f4fa)
            box(-.024, .040, -.065, .048, .014, .065, 0xe6f4fa)
            box(-.022, .054, -.034, .044, .010, .085, 0xe6f4fa)
            box(-.065, -.045, -.095, .130, .003, .055, 0x354858)
            for (i in 0..7) {
                val x = -.061 + i * .016
                box(x, -.048, -.094, .010, .003, .051, 0xffc258)
                box(x, -.023, -.099, .010, .031, .001, 0x50687c)
            }
        }
        box(-.062, -.045, .103, .124, .09, .033, color)
        box(-.027, .054, .050, .054, .014, .036, 0xe6f4fa)
        box(-.023, .068, .071, .046, .017, .065, 0xe6f4fa)
        for (i in 0..2) box(-.041, -.036, .136 + i * .014, .082, .070, .009, color)
    }

    private fun cap(
        e: CableEnd,
        next: Vec3,
    ) {
        val p = e.point.vec()
        val d = next.subtract(p).normalize()
        when (e.kind) {
            Termination.PLUG -> {
                plug(e, d)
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

    /** Keep a rigid plug outside the next bend, even on a single grid step. */
    private fun fitPlug(
        end: CableEnd,
        next: Vec3,
        shared: Boolean = false,
    ): CableEnd {
        if (end.kind != Termination.PLUG || end.jack != null) return end
        val point = end.point.vec()
        val edge = next.subtract(point)
        val room = edge.length() * if (shared) .5 else 1.0
        val clearance = WireGeometry.SLEEVE_LENGTH + CableRouting.RADIUS
        if (room >= clearance) return end
        return end.copy(point = point.subtract(edge.normalize().scale(clearance - room)).point())
    }

    /** The jacket terminates in the strain relief, behind the contact strip. */
    private fun seatJacket(
        points: MutableList<Vec3>,
        end: CableEnd,
        reverse: Boolean,
        shared: Boolean = false,
    ) {
        if (end.kind != Termination.PLUG || end.jack != null) return
        val path = if (reverse) points.asReversed() else points
        val tip = end.point.vec()
        val edge = path[1].subtract(tip)
        val d = edge.normalize()
        val lift = if (abs(d.y) < .98) Vec3(.0, 1.0, .0) else Vec3(.0, .0, 1.0)
        val up = d.cross(lift.cross(d)).normalize()
        path[0] = tip.add(d.scale(.108)).add(up.scale(.037))
        if (!shared && edge.length() > .33) {
            path.add(1, tip.add(d.scale(.175)).add(up.scale(.037)))
            path.add(2, tip.add(d.scale(.30)))
        }
    }

    /** Only real cable ends have fittings. Cursor points and intermediate marks are continuous jacket. */
    private fun loosePath(
        path: List<Vec3>,
        shade: Int,
        first: Termination?,
        last: Termination?,
    ) {
        if (path.size < 2) return
        val points = path.toMutableList()
        val start = first?.let { CableEnd(path.first().point(), it) }
        val end = last?.let { CableEnd(path.last().point(), it) }
        fittings(points, start, end)
        tube(points, CableRouting.RADIUS, shade)
    }

    private fun fittings(
        points: MutableList<Vec3>,
        first: CableEnd?,
        last: CableEnd?,
    ) {
        val shared =
            points.size == 2 && first?.kind == Termination.PLUG && last?.kind == Termination.PLUG &&
                first.jack == null && last.jack == null
        val short = shared && points.first().distanceTo(points.last()) <= .66
        val start = first?.let { fitPlug(it, points[1], shared) }
        val end = last?.let { fitPlug(it, points[points.lastIndex - 1], shared) }
        if (start != null) cap(start, points[1])
        if (end != null) cap(end, points[points.lastIndex - 1])
        if (start != null) seatJacket(points, start, false, short)
        if (end != null) seatJacket(points, end, true, short)
    }

    private fun draw(
        run: EthernetRun,
        held: Long = 0L,
    ) {
        val points = mutableListOf<Vec3>()
        for ((i, span) in run.spans.withIndex()) {
            if ((held == run.id && i == run.spans.lastIndex) || (held == -run.id && i == 0)) continue
            val path =
                socketPath(
                    span.points.map { it.vec() },
                    run.start.jack.takeIf { i == 0 },
                    run.end.jack.takeIf { i == run.spans.lastIndex },
                )
            points.addAll(if (points.isEmpty()) path else path.subList(1, path.size))
        }
        if (held != 0L && points.isEmpty()) return
        if (points.size > 1) {
            fittings(
                points,
                run.start.takeIf { held != -run.id && run.winding == 0L },
                run.end.takeIf { held != run.id && !run.parked },
            )
            if (!run.parked) tube(points, CableRouting.RADIUS, color)
        }
        if (run.parked) {
            val p = run.end.point.vec()
            val r = if (run.reel) .212 else .29
            val turns = (run.parkedMm / (2000 * PI * r)).coerceIn(.18, if (run.reel) 7.0 else 3.0)
            val n = ceil(turns * 32).toInt()
            val base = if (run.reel) .055 else .0
            val entry = points.getOrNull(points.size - 2)?.subtract(p)
            val angle = if (entry == null) .0 else atan2(entry.x, entry.z)
            val coil =
                (0..n).map { i ->
                    val t = i.toDouble() / n * turns
                    val phase = angle + t * 2 * PI
                    p.add(r * sin(phase), base + t * .052, r * cos(phase))
                }
            if (entry != null) {
                if (entry.horizontalDistance() > r + .02) points.removeLast()
                points.add(coil.first())
                tube(points, CableRouting.RADIUS, color)
            }
            tube(coil, .026, color)

            fun tail(
                at: Vec3,
                previous: Vec3,
                kind: Termination,
            ) {
                if (!run.reel && kind != Termination.PLUG && kind != Termination.STRIPPED) return
                val tangent = at.subtract(previous).multiply(1.0, .0, 1.0).normalize()
                val tip = at.add(tangent.scale(.17)).add(.0, if (run.reel) .085 else .0, .0)
                loosePath(listOf(at, tip), color, null, kind)
            }
            // Both loose tips are accessible on a coil. The hub of a reel stays covered.
            if (!run.reel && run.spans.isEmpty()) tail(coil.first(), coil[1], run.start.kind)
            if (!run.reel || run.spans.isEmpty()) tail(coil.last(), coil[n - 1], if (run.reel) run.start.kind else run.end.kind)
            if (run.reel) {
                val height = 2 * base + turns * .052
                tube(listOf(p, p.add(.0, height, .0)), .173, 0x424e60)
                for (y in listOf(.0, height)) {
                    tube(listOf(p.add(.0, y - .018, .0), p.add(.0, y + .018, .0)), .273, 0x697b90)
                    tube(listOf(p.add(.0, y - .026, .0), p.add(.0, y + .026, .0)), .067, 0x222c38)
                }
            }
        }
    }

    class Preview(
        val vertices: List<Vertex>,
        val feed: Vec3,
        val toCut: Double = .0,
        val floorPath: List<Vec3> = emptyList(),
        val first: Termination? = null,
    )

    class StartPlug(
        val vertices: List<Vertex>,
        val boot: Vec3,
    )

    companion object {
        fun emit(
            run: EthernetRun,
            sides: Int,
            origin: Vec3,
            sink: VertexConsumer,
        ) {
            WireMesh(colors[run.color], sides, origin, sink).draw(run)
        }

        /** Blend each socket into its own first floor edge without moving a player mark. */
        fun socketPath(
            points: List<Vec3>,
            start: EthernetJack?,
            end: EthernetJack?,
        ): List<Vec3> {
            if (start == null && end == null) return points
            val first = start?.let { socketBend(points, it, end) }
            val last = end?.let { socketBend(points.asReversed(), it, start) }
            val low = first?.replaced ?: 0
            val high = points.size - (last?.replaced ?: 0)
            if (low > high || (first == null && last == null)) return points
            return buildList {
                if (first != null) addAll(first.path)
                addAll(points.subList(low, high))
                if (last != null) {
                    val reverse = last.path.asReversed()
                    val overlap = low == high && first?.path?.last() == reverse.first()
                    addAll(if (overlap) reverse.subList(1, reverse.size) else reverse)
                }
            }
        }

        private class Bend(
            val replaced: Int,
            val path: List<Vec3>,
        )

        private fun socketBend(
            points: List<Vec3>,
            jack: EthernetJack,
            opposite: EthernetJack?,
        ): Bend? {
            val socket = points.first()
            val lead = cableLead(socket.point(), jack)
            val n = lead.size
            // A crossover or a partially lifted lead must retain its existing path.
            if (points.size <= n || lead.indices.any { points[it].distanceToSqr(lead[it].vec()) > 1e-10 }) return null
            val floor = points[n - 1]
            val edge = points[n].subtract(floor)
            // The return from a slack coil slopes down to the socket lead.
            // Preserve its full 3D tangent and leave the coil itself untouched.
            if (edge.horizontalDistanceSqr() < 1e-8) return null
            val forward = points[1].subtract(socket).normalize()
            // At an inside corner the two descents can cross by less than a jacket
            // width. Meet one diameter above the floor with a shared tangent instead of
            // turning back along the tiny edge between them.
            val shared =
                if (opposite != null && points.size == 2 * n && abs(edge.y) <= .00001 && edge.length() < 2 * WireGeometry.MIN_BEND_RADIUS) {
                    val other = cableLead(points.last().point(), opposite)
                    val outgoing = points.last().subtract(points[points.lastIndex - 1]).normalize()
                    forward.add(outgoing).normalize().takeIf { axis ->
                        axis.lengthSqr() > .0 && other.indices.all { points[points.lastIndex - it].distanceToSqr(other[it].vec()) <= 1e-10 }
                    }
                } else {
                    null
                }
            val trim = if (shared != null) edge.length() * .5 else min(.15, edge.length() * .48)
            val lateral = shared ?: edge.normalize()
            // The rigid sleeve ends just beyond the last rib.
            val start = socket.add(forward.scale(WireGeometry.SLEEVE_LENGTH))
            val finish =
                if (shared != null) {
                    floor.add(points[n]).scale(.5).add(.0, 2 * CableRouting.RADIUS, .0)
                } else {
                    floor.add(lateral.scale(trim))
                }
            val target = (1 until n).sumOf { points[it].distanceTo(points[it - 1]) } + trim - WireGeometry.SLEEVE_LENGTH
            val delta = finish.subtract(start)
            val steps = 20

            // Fit a cubic with the socket and floor tangents to the original length.
            // Relative coordinates keep the fit stable far from the world origin.
            fun sample(
                i: Int,
                handle: Double,
            ): Vec3 {
                val t = i.toDouble() / steps
                val u = 1 - t
                return delta
                    .scale(t * t * (1 + 2 * u))
                    .add(forward.scale(3 * t * u * u * handle))
                    .subtract(lateral.scale(3 * t * t * u * handle))
            }

            var low = .0
            var high = .32
            repeat(16) {
                val handle = (low + high) / 2
                var previous = Vec3.ZERO
                var length = .0
                for (i in 1..steps) {
                    val point = sample(i, handle)
                    length += previous.distanceTo(point)
                    previous = point
                }
                if (length < target) low = handle else high = handle
            }
            val path =
                buildList {
                    add(socket)
                    for (i in 0 until steps) add(start.add(sample(i, high)))
                    add(finish)
                }
            // Keep the original route if a steep step would push the bend through its support.
            if (abs(edge.y) > .00001 && path.any { it.y < min(floor.y, finish.y) - .00001 }) return null
            return Bend(n, path)
        }

        // With no fixed spans yet, the socket is the only stable reference for the plug.
        fun startPlug(
            from: WireTarget?,
            index: Int,
        ): StartPlug? {
            val jack = from?.jack ?: return null
            if (index == 5) return null // tape measure
            val boot = cableLead(from.point, jack)[1].vec()
            val mesh = WireMesh(colors[index])
            mesh.cap(CableEnd(from.point, Termination.PLUG, jack), boot)
            return StartPlug(mesh.vertices, boot)
        }

        val colors = intArrayOf(0x42c7ff, 0xffa245, 0x66e5af, 0xbb90ff, 0xfc637b, 0xffde74)

        fun build(
            run: EthernetRun,
            index: Int,
        ): List<Vertex> = WireMesh(colors[index]).apply { draw(run) }.vertices

        fun gripped(
            run: EthernetRun,
            held: Long,
        ) = WireMesh(colors[run.color]).apply { draw(run, held) }.vertices

        // Only this short visual lead moves with the hand. It never enters the measured route.
        fun inHand(
            run: EthernetRun,
            atEnd: Boolean,
            hand: WireTension.Hand,
        ): List<Vertex> {
            val end = if (atEnd) run.end else run.start
            val mesh = WireMesh(colors[run.color])
            val direction = hand.axis
            val shoulder = hand.shoulder
            val up = if (abs(direction.y) < .98) Vec3(.0, 1.0, .0) else Vec3(.0, .0, 1.0)
            val offset = direction.cross(up.cross(direction)).normalize().scale(.037)
            val plug = end.kind == Termination.PLUG
            val start = if (plug) shoulder.add(direction.scale(.108)) else shoulder
            if (plug) {
                mesh.plug(end.copy(point = shoulder.subtract(offset).point()), direction)
            } else {
                mesh.cap(end.copy(point = shoulder.point()), shoulder.add(direction))
            }
            val points = WireTension.path(run, atEnd, hand).toMutableList()
            if (run.spans.size == 1) {
                val far = if (atEnd) run.start else run.end
                mesh.fittings(points, far, null)
            }
            points.add(start)
            mesh.tube(points, CableRouting.RADIUS, mesh.color)
            return mesh.vertices
        }

        /** Sparse moving collars on the same centreline as the cable. */
        fun traffic(
            line: EthernetRun,
            tick: Int,
            forward: Boolean,
            reverse: Boolean,
            congestion: Boolean,
        ): List<Vertex> {
            val mesh = WireMesh(0)

            fun stream(back: Boolean) {
                val phase = (tick % 20) / 20.0
                val spacing = line.metres / ceil(line.metres / 1.15).coerceIn(1.0, 24.0)
                var at = (if (back) 1 - phase else phase) * spacing
                var walked = .0
                val shade =
                    if (congestion) {
                        0xff5147
                    } else if (back) {
                        0xffcb43
                    } else {
                        0x45fff2
                    }
                for (span in line.spans) {
                    for (i in 1 until span.points.size) {
                        val a = span.points[i - 1].vec()
                        val b = span.points[i].vec()
                        val length = a.distanceTo(b)
                        if (length < 1e-6) continue
                        while (at < walked + length) {
                            if (at > .17 && at < line.metres - .17) {
                                val axis = b.subtract(a).scale(1 / length)
                                val tip = a.add(axis.scale(at - walked))
                                val step = axis.scale(if (back) -.026 else .026)
                                val base = tip.subtract(step)
                                mesh.tube(listOf(base.subtract(step), base), .035, shade)
                                mesh.tube(listOf(base, tip.add(step)), .045, shade)
                            }
                            at += spacing
                        }
                        walked += length
                    }
                }
            }
            if (forward) stream(false)
            if (reverse) stream(true)
            return mesh.vertices
        }

        fun obstruction(center: Vec3): List<Vertex> {
            val mesh = WireMesh(0xff4949)
            for (x in listOf(-.08, .08)) {
                for (z in listOf(-.08, .08)) {
                    mesh.tube(listOf(center.add(x, .08, z), center.add(-x, -.08, -z)), .012, mesh.color)
                }
            }
            return mesh.vertices
        }

        /** Short arcs encircle the jacket in the plane normal to the cut. */
        fun cutRing(
            center: Vec3,
            axis: Vec3,
        ): List<Vertex> {
            val mesh = WireMesh(0xffcb58)
            val direction = axis.normalize()
            val reference = if (abs(direction.y) > .95) Vec3(1.0, .0, .0) else Vec3(.0, 1.0, .0)
            val u = direction.cross(reference).normalize().scale(.064)
            val v = direction.cross(u)

            fun at(t: Double) = center.add(u.scale(cos(t))).add(v.scale(sin(t)))
            for (i in 0 until 10) {
                val angle = 2 * PI * i / 10
                mesh.tube(listOf(at(angle), at(angle + .35)), .008, mesh.color)
            }
            return mesh.vertices
        }

        fun feed(
            from: Vec3,
            reel: Vec3,
            index: Int,
            available: Double,
            toCut: Double? = null,
            first: Termination? = null,
            last: Termination? = null,
            lead: Preview? = null,
        ): List<Vertex> {
            val length = from.distanceTo(reel)
            if (length < .001 || available <= .0) return lead?.vertices.orEmpty()
            if (lead != null) {
                // A short free tail and the floor preview share one bend at the cursor.
                val path = lead.floorPath
                val tangent = from.subtract(path[path.lastIndex - 1]).normalize()
                val towardHand = reel.subtract(from).normalize()
                val lift = ((available - WireGeometry.SLEEVE_LENGTH) / WireGeometry.MIN_BEND_RADIUS).coerceIn(.0, 1.0)
                val direction = tangent.lerp(towardHand, lift).normalize()
                val end = from.add(direction.scale(available))
                val mesh = WireMesh(colors[index])
                val joined = if (lift == .0) path.dropLast(1) + end else path + end
                mesh.loosePath(joined, mesh.color, lead.first, last)
                return mesh.vertices
            }
            val tip = from.lerp(reel, min(1.0, available / length))
            val mid = from.lerp(tip, .5)
            val sag = min(.18, min((mid.y - from.y).coerceAtLeast(.0), (available - length).coerceAtLeast(.0) * .5))
            val mesh = WireMesh(colors[index])
            val bend = mid.add(.0, -sag, .0)
            val path = if (sag > .0) listOf(from, bend, tip) else listOf(from, tip)
            mesh.loosePath(path, mesh.color, first, last.takeIf { available < length })
            if (toCut != null) {
                val first = from.distanceTo(bend)
                val a = if (toCut <= first) from else bend
                val b = if (toCut <= first) bend else tip
                val distance = if (toCut <= first) toCut else toCut - first
                val axis = b.subtract(a)
                val point = a.add(axis.normalize().scale(min(distance, axis.length())))
                mesh.vertices += cutRing(point, axis)
            }
            return mesh.vertices
        }

        /** Stop at the last available millimetre, including on a route with bends. */
        fun shortPreview(
            span: CableSpan,
            index: Int,
            start: EthernetJack?,
            available: Double,
            first: Termination?,
            last: Termination?,
        ): Preview {
            val path = mutableListOf(span.points.first().vec())
            var left = available
            for (i in 1 until span.points.size) {
                if (left <= .0) break
                val a = path.last()
                val b = span.points[i].vec()
                val length = a.distanceTo(b)
                path.add(if (length > left) a.lerp(b, left / length) else b)
                left -= length
            }
            val mesh = WireMesh(colors[index])
            mesh.loosePath(socketPath(path, start, null), 0xff4949, first.takeIf { start == null }, last)
            return Preview(mesh.vertices, path.last())
        }

        /** Measure right up to the socket, but keep the jacket on the floor until the plug is seated. */
        fun preview(
            span: CableSpan,
            target: WireTarget,
            index: Int,
            bad: Boolean,
            start: EthernetJack? = null,
            cutting: Boolean = false,
            connecting: Boolean = false,
            first: Termination? = null,
            last: Termination? = null,
        ): Preview {
            val mesh = WireMesh(colors[index])
            val points = span.points
            val looseStart = first.takeIf { start == null && index != 5 && !bad }
            if (connecting && !bad && target.jack != null) {
                val end = CableEnd(target.point, Termination.PLUG, target.jack)
                mesh.cap(end, points[points.lastIndex - 1].vec())
                mesh.loosePath(socketPath(points.map { it.vec() }, start, target.jack), mesh.color, looseStart, null)
                return Preview(mesh.vertices, target.point.vec())
            }
            val lead = cableLead(target.point, target.jack)
            val split =
                if (index == 5 ||
                    target.jack == null
                ) {
                    points.lastIndex
                } else {
                    points.indexOfLast { it.distance(lead.last()) < .00001 }
                }
            // A short jumper never reaches the floor. Preview it up to the second sleeve.
            val floor = if (split < 0) points.lastIndex - 1 else split
            val shade = if (bad) 0xff4949 else mesh.color
            val path = socketPath(points.take(floor + 1).map { it.vec() }, start, null)
            mesh.loosePath(path, shade, looseStart, last.takeIf { target.jack == null && index != 5 && !bad })
            if (cutting && !bad && target.jack != null && floor < points.lastIndex) {
                // Project the uncrimped portion onto the measured lead. Its end is fixed in
                // the socket plane even as the player's reel moves behind the preview.
                val guide = 0xffc258
                for (i in floor until points.lastIndex) {
                    val a = points[i].vec()
                    val b = points[i + 1].vec()
                    val count = ceil(a.distanceTo(b) / .064).toInt()
                    for (step in 0 until count) {
                        mesh.tube(listOf(a.lerp(b, step.toDouble() / count), a.lerp(b, (step + .55) / count)), .011, guide)
                    }
                }
                val axis = lead[1].vec().subtract(target.point.vec())
                mesh.vertices += cutRing(target.point.vec(), axis)
            }
            val toCut = (floor until points.lastIndex).sumOf { points[it].distance(points[it + 1]) }
            return Preview(mesh.vertices, points[floor].vec(), toCut, path, looseStart)
        }
    }
}
