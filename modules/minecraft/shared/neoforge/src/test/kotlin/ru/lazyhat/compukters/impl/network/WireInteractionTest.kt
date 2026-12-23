/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSolver
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetCodec
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.PortTraffic
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.minecraft.network.CableMeter
import ru.lazyhat.compukters.minecraft.network.cableLead
import ru.lazyhat.compukters.minecraft.network.point
import ru.lazyhat.compukters.minecraft.network.releasePlug
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WireInteractionTest {
    private val a = CablePoint(0.0, 0.0, 0.0)
    private val b = CablePoint(4.0, 0.0, 0.0)
    private val c = CablePoint(4.0, 0.0, .4)
    private val line =
        EthernetRun(
            1,
            CableEnd(a, Termination.CUT),
            CableEnd(c, Termination.CUT),
            listOf(CableSpan(listOf(a, b)), CableSpan(listOf(b, c))),
        )

    @Test
    fun floorMarkOnThickPileIgnoresSuspendedLinesAndPreservesEarlierSpans() {
        val mark = CablePoint(2.0, .0, .0)

        fun crossing(
            id: Long,
            y: Double,
        ): EthernetRun {
            val left = mark.copy(y = y, z = -1.0)
            val right = left.copy(z = 1.0)
            return EthernetRun(
                id,
                CableEnd(left, Termination.CUT),
                CableEnd(right, Termination.CUT),
                listOf(CableSpan(listOf(left, right))),
            )
        }
        val step = 2 * CableRouting.RADIUS + .005
        for (count in 0..10) {
            val pile = (0 until count).map { crossing(it + 1L, it * step) }.reversed() + crossing(20, .9)
            val saved =
                pile.map {
                    it.spans
                        .single()
                        .points
                        .toList()
                }
            val incoming = requireNotNull(WireGeometry.Route(WireTarget(a), WireTarget(mark), pile).minimum)
            val raised = incoming.points.last()
            assertEquals(count * step, raised.y, .00001)
            val outgoing = requireNotNull(WireGeometry.Route(WireTarget(raised), WireTarget(b), pile, laid = listOf(incoming)).minimum)
            assertEquals(raised, outgoing.points.first())
            assertEquals(b, outgoing.points.last())
            val through = requireNotNull(WireGeometry.Route(WireTarget(a), WireTarget(b), pile).minimum)
            assertEquals(count * step, through.points.maxOf { it.y }, .00001)
            assertEquals(saved, pile.map { it.spans.single().points })
        }
    }

    @Test
    fun facingCabinetsSettleAboveCrossedLayersWithoutStretching() {
        val floor = CableRouting.RADIUS
        val axis = CablePoint(.0, .0, 1.0)
        val pile =
            (0..20).flatMap { i ->
                val z = .4 + i * .06
                val x = .5 + i * .06
                listOf(
                    CablePoint(-1.0, floor, z) to CablePoint(4.0, floor, z),
                    CablePoint(x, floor + .057, .25) to CablePoint(x, floor + .057, 1.75),
                )
            }
        val start = CablePoint(2.5, 1.4, 2.0)
        val end = CablePoint(.0, 2.34, .0)
        val path = requireNotNull(CableSolver(start, end, axis * -1.0, axis, floor, pile).fit(8.0))
        assertEquals(8000, path.mm)
        assertBends(path.points.map { it.vec() })
        for ((u, v) in pile) assertClear(path, CableSpan(listOf(u, v)))
    }

    @Test
    fun shortReachFromRaisedMarkCanStoreExcessLengthBesideThePort() {
        val mark = CablePoint(.0, CableRouting.RADIUS + .114, .5)
        val socket = CablePoint(.0, 1.4, .0)
        val pile =
            (0..12).flatMap { i ->
                val z = .5 + i * .0625
                listOf(
                    CablePoint(-1.0, CableRouting.RADIUS, z) to CablePoint(1.0, CableRouting.RADIUS, z),
                    CablePoint(-1.0, CableRouting.RADIUS + .057, z) to CablePoint(1.0, CableRouting.RADIUS + .057, z),
                )
            }
        val fixed = pile + listOf(mark.copy(x = -.5) to mark.copy(x = -CableRouting.SPACING))
        for (length in listOf(3.0, 3.5, 4.0, 4.5)) {
            val solver = CableSolver(mark, socket, null, CablePoint(.0, .0, 1.0), CableRouting.RADIUS, fixed)
            val path = requireNotNull(solver.fit(length)) { "failed at $length" }
            assertEquals(mark, path.points.first())
            assertEquals(socket, path.points.last())
            assertEquals(length, path.metres, .0005)
            for ((u, v) in fixed) assertClear(path, CableSpan(listOf(u, v)))
        }
    }

    @Test
    fun highPanelDropContinuesOutwardAcrossTheWholeDescent() {
        val port = WireTarget(CablePoint(.34, 2.34, 1.01), EthernetJack(0, 0, false))
        val mark = WireTarget(CablePoint(.34, CableRouting.RADIUS, 3.5))
        val points = requireNotNull(WireGeometry.Route(port, mark, emptyList()).minimum).points
        val middle = points.filter { it.y in .5..1.9 }
        assertTrue(middle.size > 8)
        assertTrue(middle.last().z - middle.first().z > CableRouting.RADIUS)
        for ((a, b) in points.zipWithNext()) assertTrue(b.z >= a.z && b.y <= a.y + 1e-8, "$a to $b")
    }

    @Test
    fun socketDropRoundsOntoThePileAndAvoidsEarlierVerticalLeads() {
        val port = WireTarget(CablePoint(.34, .4, 1.01), EthernetJack(0, 0, false))
        val mark = WireTarget(CablePoint(.34, CableRouting.RADIUS, 2.5))
        val pile =
            (0..2).map { i ->
                val start = CablePoint(.0, CableRouting.RADIUS + i * .057, 1.35)
                val end = start.copy(x = 1.0)
                EthernetRun(i + 1L, CableEnd(start, Termination.CUT), CableEnd(end, Termination.CUT), listOf(CableSpan(listOf(start, end))))
            }
        val down = requireNotNull(WireGeometry.Route(port, mark, pile).minimum)
        val up = requireNotNull(WireGeometry.Route(mark, port, pile).minimum)
        for (span in listOf(down, up)) for (run in pile) assertClear(span, run.spans.single())
        assertEquals(down.mm, up.mm)
        val start = CablePoint(.34, .026, 1.35)
        val end = start.copy(y = .32)
        val lead = CableSpan(listOf(start, end))
        val occupied = EthernetRun(4L, CableEnd(start, Termination.CUT), CableEnd(end, Termination.CUT), listOf(lead))
        val shifted = requireNotNull(WireGeometry.Route(port, mark, listOf(occupied)).minimum)
        assertClear(shifted, lead)
    }

    @Test
    fun recoveryRemovesOneMarkedSectionFromEitherEnd() {
        for (run in listOf(line, line.reversed())) {
            val remaining = requireNotNull(run.afterRecoveryStep(123L))
            assertEquals(run.spans.drop(1), remaining.spans)
            assertEquals(b, remaining.start.point)
            assertEquals(run.spans.first().mm, run.mm - remaining.mm)
            assertEquals(null, remaining.afterRecoveryStep(123L))
        }
    }

    @Test
    fun tensionUsesOnlyTheNeededNearbyMarksAndNeverPullsAPlug() {
        val corner = CablePoint(2.0, .0, 2.0)
        val route = listOf(a, a.copy(z = 2.0), corner, corner.copy(z = 3.0), corner.copy(z = 3.5))
        val socket = EthernetJack(1, 0, false)
        val run =
            EthernetRun(
                9,
                CableEnd(a, Termination.PLUG, socket),
                CableEnd(route.last(), Termination.CUT),
                route.zipWithNext { x, y -> CableSpan(listOf(x, y)) },
            )

        fun pull(
            hand: Vec3,
            reverse: Boolean = false,
        ) = WireTension.fit(if (reverse) run.reversed() else run, !reverse, hand, hand)
        val once = requireNotNull(pull(Vec3(2.0, .0, 2.0)))
        assertEquals(3, once.spans.size)
        val twice = requireNotNull(pull(Vec3(2.0, .0, .3)))
        assertEquals(2, twice.spans.size)
        assertTrue(twice.spans.first() === run.spans.first())
        assertEquals(run.mm, twice.mm)
        assertEquals(socket, twice.start.jack)
        assertEquals(twice.reversed(), pull(Vec3(2.0, .0, .3), true))
        assertEquals(null, pull(Vec3(2.0, .0, -3.0)))
        val hand = Vec3(2.0, .0, .3)
        assertEquals(null, WireTension.fit(run, true, hand, hand) { _, _ -> false })
    }

    @Test
    fun radiusLimitsReleasingAMarkEvenWhenPlentyOfWireRemains() {
        val hand = Vec3(2.0, 1.0, 2.0)
        val mark = b.vec()
        val limit = mark.add(.0, .0, 4.0)
        assertEquals(1, WireTension.fit(line, true, hand, limit)?.spans?.size)
        assertEquals(null, WireTension.fit(line, true, hand, limit.add(.0, .0, .001)))
    }

    @Test
    fun longFreeSpanUsesItsLengthAndDropKeepsTheFarEnd() {
        val far = a.copy(x = 6.0)
        val run = line.copy(end = line.end.copy(point = far), spans = listOf(CableSpan(listOf(a, far))))
        val hand = Vec3(0.0, 1.0, 5.6)
        assertTrue(WireTension.fit(run, true, hand, hand) === run)
        val path = WireTension.path(run, true, hand)
        assertEquals(6.0, path.zipWithNext { x, y -> x.distanceTo(y) }.sum(), .0001)
        assertEquals(hand, path.last())
        assertTrue(WireTension.fit(run, true, Vec3(6.1, .0, .0), hand) === run)
        assertEquals(null, WireTension.fit(run, true, Vec3(6.2, .0, .0), hand))
        val dropped = WireTension.rest(run, true, Vec3(.0, .0, 5.6))
        assertEquals(run.mm, dropped.mm)
        assertEquals(run.start, dropped.start)
        assertEquals(5.6, dropped.end.point.z, .001)
    }

    @Test
    fun shortGripRespectsBothSleevesAndDoesNotStretchTheJumper() {
        val socket = EthernetJack(0, 0, false)
        val start = CablePoint(.66, .4, 1.01)
        val lead = cableLead(start, socket)
        val floor = lead.last().copy(x = .52)
        val run =
            EthernetRun(9, CableEnd(start, Termination.PLUG, socket), CableEnd(floor, Termination.PLUG), listOf(CableSpan(lead + floor)))
        val hand = WireTension.Hand(Vec3(.18, .99, 2.23), Vec3(.0, .0, 1.0))
        val pose = WireTension.reach(run, true, hand)
        assertEquals(pose, WireTension.reach(run.reversed(), false, hand))
        assertTrue(pose.shoulder.distanceTo(hand.shoulder) in .1..1.15)
        assertTrue(pose.shoulder.y > start.y)
        val path = WireTension.path(run, true, pose)
        assertEquals(lead[1].vec(), path[1])
        assertEquals(run.metres, path.zipWithNext { x, y -> x.distanceTo(y) }.sum() + pose.sleeve, .00001)
        assertTrue(WireMesh.inHand(run, true, pose).isNotEmpty())
        val resting = WireTension.Hand(Vec3(.5, .0, .1), Vec3(1.0, .0, .0))
        assertTrue(WireTension.reach(line, false, resting) === resting)
    }

    @Test
    fun floorStrokeClimbsTheWallAndRoundsBothCornersInEitherDirection() {
        val radius = CableRouting.RADIUS
        val from = CablePoint(.5, radius, .5)
        for (height in listOf(.5, 1.0, 2.0, 3.0, 5.0)) {
            val to = CablePoint(1.5, height + radius, .5)
            val boxes = listOf(AABB(1.0, .0, .0, 2.0, height, 1.0))
            val up = requireNotNull(WireTerrain.profile(from, to, boxes))
            val down = requireNotNull(WireTerrain.profile(to, from, boxes))
            assertEquals(from, up.first())
            assertEquals(to, up.last())
            assertEquals(up.size, down.size)
            assertTrue(up.zip(down.asReversed()).all { (u, v) -> u.distance(v) < .000001 })
            // At the lip the nearest point is the corner of the block, not its infinite side plane.
            for (p in up) {
                val gap = kotlin.math.hypot(maxOf(1 - p.x, .0), maxOf(p.y - height, .0))
                assertTrue(gap >= radius - .000001, "jacket intersects wall at $p")
            }
            assertTrue(up.zipWithNext().any { (x, y) -> x.x == y.x && y.y - x.y > height - .12 })
            assertEquals(1 + height - 4 * radius * (2 - kotlin.math.PI / 2), CableSpan(up).metres, .0006)
            for ((p, q, r) in up.windowed(3)) {
                val u = q - p
                val v = r - q
                assertTrue(u.dot(v) / (u.norm() * v.norm()) > .95)
            }
        }
    }

    @Test
    fun strokeCrossesStackedBlocksAndStairsWithoutRewritingTheFloor() {
        val from = CablePoint(-.5, CableRouting.RADIUS, .5)
        val to = from.copy(x = 3.5)
        val boxes =
            listOf(
                AABB(.0, .0, .0, 1.0, .5, 1.0),
                AABB(.5, .5, .0, 1.0, 1.0, 1.0),
                AABB(1.0, .0, .0, 3.0, 1.0, 1.0),
                AABB(1.0, 1.0, .0, 2.0, 2.0, 1.0),
            )
        val path = requireNotNull(WireTerrain.profile(from, to, boxes))
        assertEquals(from, path.first())
        assertEquals(to, path.last())
        for (height in listOf(.5, 1.0, 2.0)) {
            assertTrue(path.zipWithNext().any { (p, q) -> p.y == q.y && kotlin.math.abs(p.y - height - CableRouting.RADIUS) < .00001 })
        }
        assertEquals(path, WireTerrain.profile(from, to, boxes.reversed()))
        assertEquals(listOf(from, to), WireTerrain.profile(from, to, emptyList()))
        assertEquals(null, WireTerrain.profile(from, to.copy(y = 3.0), emptyList()))
        val diagonal = requireNotNull(WireTerrain.profile(from, to.copy(z = 1.5), boxes))
        assertTrue(diagonal.all { kotlin.math.abs(it.z - .5 - (it.x + .5) / 4) < .000001 })
    }

    @Test
    fun selfCrossingLiftsOnlyTheNewStrokeIncludingOverAFormerMark() {
        val floor = CableRouting.RADIUS

        fun p(
            x: Double,
            z: Double,
        ) = CablePoint(x, floor, z)
        val marks = listOf(p(1.3125, 7.5), p(2.1875, 7.5), p(2.875, 7.5), p(2.875, 7.25), p(2.1875, 7.25))
        val fixed = marks.zipWithNext { x, y -> CableSpan(listOf(x, y)) }
        val high = p(2.1875, 8.6875)
        val span = requireNotNull(WireGeometry.Route(WireTarget(marks.last()), WireTarget(high), emptyList(), laid = fixed).minimum)
        assertEquals(marks.last(), span.points.first())
        assertEquals(high, span.points.last())
        assertTrue(span.metres > marks.last().distance(high))
        assertTrue(fixed.all { it.points.all { p -> p.y == floor } })
        val crossing = marks[1]
        for ((u, v) in span.points.zipWithNext()) {
            assertTrue(crossing.distance(crossing.closest(u, v)) >= 2 * CableRouting.RADIUS)
        }
        val run = EthernetRun(9, CableEnd(marks.first(), Termination.CUT), CableEnd(high, Termination.CUT), fixed + span)
        assertEquals(run, EthernetCodec.decode(EthernetCodec.encode(run)))
    }

    @Test
    fun markingDirectlyOnASelfCrossingRetainsTheLiftAndThenReturnsToTheFloor() {
        val marks = listOf(a, b, b.copy(z = 2.0), CablePoint(2.0, .0, 2.0))
        val fixed = marks.zipWithNext { x, y -> CableSpan(listOf(x, y)) }
        val crossing = CablePoint(2.0, .0, .0)
        val incoming = requireNotNull(WireGeometry.Route(WireTarget(marks.last()), WireTarget(crossing), emptyList(), laid = fixed).minimum)
        val lifted = incoming.points.last()
        assertTrue(lifted.y > 2 * CableRouting.RADIUS)
        val finish = crossing.copy(z = -1.0)
        val outgoing =
            requireNotNull(WireGeometry.Route(WireTarget(lifted), WireTarget(finish), emptyList(), laid = fixed + incoming).minimum)
        assertEquals(lifted, outgoing.points.first())
        assertEquals(finish, outgoing.points.last())
        assertTrue(outgoing.points.all { it.y <= lifted.y + .00001 })
        assertTrue(outgoing.points.any { it.y == .0 && it.z > -.4 })
        val straight = requireNotNull(WireGeometry.Route(WireTarget(b), WireTarget(c), emptyList(), laid = fixed.take(1)).minimum)
        assertEquals(listOf(b, c), straight.points)
    }

    @Test
    fun rightAngleKeepsItsDiameterUntilTheBend() {
        for (run in listOf(line, line.reversed())) {
            val vertices = WireMesh.build(run, 0)
            // Inspect a single cross section at the tangent point, excluding the arc beyond it.
            val tangentX = b.x - 3 * CableRouting.RADIUS
            val straight = vertices.map { it.point }.filter { kotlin.math.abs(it.x - tangentX) < .004 }
            assertTrue(straight.isNotEmpty())
            assertEquals(2 * CableRouting.RADIUS, straight.maxOf { it.z } - straight.minOf { it.z }, .001)
            for (v in vertices) {
                val n = Vec3(v.nx.toDouble(), v.ny.toDouble(), v.nz.toDouble())
                assertEquals(1.0, n.length(), .00001)
            }
        }
    }

    @Test
    fun socketShowsTheSamePlugBeforeTheFirstMarkAndAfterIt() {
        for ((i, point) in listOf(
            CablePoint(.66, .4, 1.01),
            CablePoint(.34, .4, -.01),
            CablePoint(1.01, .5, .5),
            CablePoint(-.01, .5, .5),
        ).withIndex()) {
            val jack = EthernetJack(0, i, i >= 2)
            val target = WireTarget(point, jack)
            val lead = cableLead(point, jack)
            val plug = requireNotNull(WireMesh.startPlug(target, i))
            val fixed =
                EthernetRun(
                    1,
                    CableEnd(point, Termination.PLUG, jack),
                    CableEnd(lead.last(), Termination.CUT),
                    listOf(CableSpan(lead)),
                )
            assertTrue(plug.vertices.isNotEmpty())
            assertEquals(lead[1].vec(), plug.boot)
            assertEquals(plug.vertices, WireMesh.build(fixed, i).take(plug.vertices.size))
            assertEquals(null, WireMesh.startPlug(target, 5))
        }
        assertEquals(null, WireMesh.startPlug(WireTarget(a), 0))
        assertEquals(null, WireMesh.startPlug(null, 0))
    }

    @Test
    fun socketBendsAreSmoothAndPreserveLengthAndAnchors() {
        val ports = listOf(.34, .66).mapIndexed { i, x -> WireTarget(CablePoint(x, .4, 1.01), EthernetJack(0, i, false)) }
        val (a, b) = ports
        assertEquals(758, WireGeometry.Route(a, b, emptyList()).minimum?.mm)
        val route = requireNotNull(WireGeometry.Route(a, b, emptyList()).fit(1.469))
        val raw = route.points.map { it.vec() }
        val path = WireMesh.socketPath(raw, a.jack, b.jack)
        assertEquals(raw.first(), path.first())
        assertEquals(raw.last(), path.last())
        assertEquals(path, WireMesh.socketPath(raw.asReversed(), b.jack, a.jack).asReversed())
        assertEquals(route.metres, path.zipWithNext { x, y -> x.distanceTo(y) }.sum(), .0001)
        assertTrue(path.all { it.y >= CableRouting.RADIUS - .00001 })
        for ((p, q, r) in path.windowed(3)) {
            val incoming = q.subtract(p).normalize()
            val outgoing = r.subtract(q).normalize()
            assertTrue(incoming.dot(outgoing) > .74, "sharp turn at $q")
            val radius = p.distanceTo(r) / (2 * incoming.cross(outgoing).length())
            assertTrue(radius >= WireGeometry.MIN_BEND_RADIUS - .0001, "folded jacket at $q")
        }
        val mark = Vec3(.8, CableRouting.RADIUS, 2.0)
        val marked = cableLead(a.point, a.jack).map { it.vec() } + mark
        val rendered = WireMesh.socketPath(marked, a.jack, null)
        assertEquals(mark, rendered.last())
        assertEquals(marked.zipWithNext { x, y -> x.distanceTo(y) }.sum(), rendered.zipWithNext { x, y -> x.distanceTo(y) }.sum(), .0001)
        val lifted = marked.toMutableList()
        lifted[4] = lifted[4].add(.0, .06, .0)
        assertEquals(lifted, WireMesh.socketPath(lifted, a.jack, null))
    }

    @Test
    fun solvedCornerPreservesSleevesAndBendRadius() {
        val south = WireTarget(CablePoint(.34, .4, 1.01), EthernetJack(0, 1, false))
        val west = WireTarget(CablePoint(.99, .4, 1.66), EthernetJack(BlockPos(1, 0, 1).asLong(), 0, false))
        val span = requireNotNull(WireGeometry.Route(south, west, emptyList()).fit(8.0))
        val raw = span.points.map { it.vec() }
        val path = WireMesh.socketPath(raw, south.jack, west.jack)
        assertEquals(raw, path)
        assertEquals(8000, span.mm)
        assertTrue(path.all { it.y >= CableRouting.RADIUS - .00001 })
        for (lead in listOf(path, path.asReversed())) {
            assertEquals(WireGeometry.SLEEVE_LENGTH, lead.first().distanceTo(lead[1]), .00001)
            assertBends(lead)
        }
    }

    private fun assertBends(path: List<Vec3>) {
        for ((p, q, r) in path.windowed(3)) {
            val incoming = q.subtract(p)
            val outgoing = r.subtract(q)
            val turn = incoming.normalize().distanceTo(outgoing.normalize())
            val radius = minOf(incoming.length(), outgoing.length()) / turn
            assertTrue(radius >= WireGeometry.MIN_BEND_RADIUS - .00001, "bend at $q has radius $radius")
        }
    }

    @Test
    fun tinyFilletDoesNotCollapseTheFollowingJacket() {
        val corner = CablePoint(1.0, .0, .0)
        val step = corner.copy(z = .0003)
        val finish = step.copy(x = 2.0)
        val span = CableSpan(listOf(a, corner, step, finish))
        val run = line.copy(end = CableEnd(finish, Termination.CUT), spans = listOf(span))
        for (cable in listOf(run, run.reversed())) {
            val end = cable.end.point.vec()
            val ring = WireMesh.build(cable, 0).map { it.point }.filter { it.distanceTo(end) < .1 }
            assertTrue(ring.isNotEmpty())
            assertTrue(ring.all { kotlin.math.abs(it.distanceTo(end) - CableRouting.RADIUS) < .00001 })
        }
    }

    @Test
    fun perpendicularSocketLeadsKeepBothHalvesOfTheJacket() {
        val south = WireTarget(CablePoint(.66, .4, 1.01), EthernetJack(0, 0, false))
        val west = WireTarget(CablePoint(.99, .4, 1.34), EthernetJack(BlockPos(1, 0, 1).asLong(), 1, false))
        for ((from, to) in listOf(south to west, west to south)) {
            val span = requireNotNull(WireGeometry.Route(from, to, emptyList()).minimum)
            val run =
                EthernetRun(
                    1,
                    CableEnd(from.point, Termination.PLUG, from.jack),
                    CableEnd(to.point, Termination.PLUG, to.jack),
                    listOf(span),
                )
            val restored = EthernetCodec.decode(EthernetCodec.encode(run))
            val preview = WireMesh.preview(span, to, 0, false, from.jack, connecting = true)
            for (mesh in listOf(WireMesh.build(restored, 0), preview.vertices)) {
                val jacket = mesh.map { it.point }.filter { it.y in 0.12..0.28 }
                assertTrue(jacket.any { it.z + it.x < 1.98 }, "south lead disappeared")
                assertTrue(jacket.any { it.z + it.x > 2.02 }, "west lead disappeared")
            }
            val raw = span.points.map { it.vec() }
            val path = WireMesh.socketPath(raw, from.jack, to.jack)
            assertEquals(path, WireMesh.socketPath(raw.asReversed(), to.jack, from.jack).asReversed())
            assertEquals(span.metres, path.zipWithNext { x, y -> x.distanceTo(y) }.sum(), .0001)
            assertTrue(path.all { it.y >= CableRouting.RADIUS - .00001 })
            for ((p, q, r) in path.windowed(3)) {
                assertTrue(q.subtract(p).normalize().dot(r.subtract(q).normalize()) > .9, "kink at $q")
            }
        }
    }

    @Test
    fun thinObstaclesAndGrazingContactsUseTheJacketRadius() {
        val box = AABB(.501, .0, .0, .502, 1.0, 1.0)

        fun hit(height: Double) = WireClearance.contact(CablePoint(.0, height, .5), CablePoint(2.0, height, .5), box)
        assertTrue(hit(.5) != null)
        assertTrue(hit(1.02) != null)
        assertEquals(null, hit(1.0 + CableRouting.RADIUS))
        assertEquals(null, hit(1.1))
    }

    @Test
    fun panelGeometryDeterminesLengthInEveryDirection() {
        val bottom = WireTarget(CablePoint(.34, .4, 1.01), EthernetJack(0, 1, false))
        for ((x, y) in listOf(0 to 1, 0 to 2, 1 to 0, 1 to 1)) {
            val top = WireTarget(CablePoint(x + .34, y + .4, 1.01), EthernetJack(BlockPos(x, y, 0).asLong(), 1, false))
            for ((from, to) in listOf(bottom to top, top to bottom)) {
                val route = requireNotNull(WireGeometry.Route(from, to, emptyList()).minimum)
                assertEquals(WireGeometry.minimumJumperMm(from.point.distance(to.point)), route.mm)
                assertEquals(null, WireGeometry.Route(from, to, emptyList()).fit((route.mm - 1) / 1000.0))
                val jumper =
                    EthernetRun(
                        1,
                        CableEnd(from.point, Termination.PLUG, from.jack),
                        CableEnd(to.point, Termination.PLUG, to.jack),
                        listOf(route),
                    )
                val dropped = releasePlug(jumper, requireNotNull(to.jack))
                assertEquals(route.mm, dropped.mm)
                assertEquals(null, dropped.end.jack)
                // A short jumper hanging from the upper port may run out before the floor.
                val lead = cableLead(from.point, from.jack)
                val reach = route.mm / 1000.0 - CableSpan(lead).metres
                val height = maxOf(CableRouting.RADIUS, lead.last().y - reach)
                assertEquals(height, dropped.end.point.y, .00001)
                for (length in listOf(2.0, 4.0, 8.0).filter { it >= route.metres }) {
                    val span = requireNotNull(WireGeometry.Route(from, to, emptyList()).fit(length))
                    assertEquals(length, span.metres, .0005)
                    assertEquals(from.point, span.points.first())
                    assertEquals(to.point, span.points.last())
                    assertTrue(span.points.all { it.z >= 1.01 && it.y >= CableRouting.RADIUS - .00001 })
                }
            }
        }
        val high = WireTarget(CablePoint(.34, .66, 1.01), EthernetJack(0, 1, true))
        val low = WireTarget(CablePoint(.34, .34, 1.01), EthernetJack(0, 3, true))
        val span = requireNotNull(WireGeometry.Route(high, low, emptyList()).minimum)
        assertEquals(758, span.mm)
        assertEquals(1000, WireGeometry.Route(high, low, emptyList()).fit(1.0)?.mm)
    }

    @Test
    fun opposedPortsMeasureStraightAndReconnectAtTheCutLength() {
        val a = WireTarget(CablePoint(.34, .4, 1.01), EthernetJack(0, 0, false))
        for (height in listOf(.4, 1.4)) {
            val b = WireTarget(CablePoint(.34, height, 2.99), EthernetJack(BlockPos(0, height.toInt(), 3).asLong(), 1, false))
            val route = WireGeometry.Route(a, b, emptyList())
            val span = requireNotNull(route.measured)
            if (height == .4) assertEquals(1980, span.mm)
            assertTrue(span.points.all { it.y in .4..height })
            assertEquals(span.mm, WireGeometry.Route(b, a, emptyList()).measured?.mm)
            assertEquals(span.mm, route.fit(span.mm / 1000.0)?.mm)
        }
    }

    @Test
    fun measuredBridgeDoesNotPassThroughAnExistingCable() {
        val a = WireTarget(CablePoint(.34, .4, 1.01), EthernetJack(0, 0, false))
        val b = WireTarget(CablePoint(.34, .4, 2.99), EthernetJack(BlockPos(0, 0, 3).asLong(), 1, false))
        val cross = CableSpan(listOf(CablePoint(.0, .4, 2.0), CablePoint(1.0, .4, 2.0)))
        val other =
            EthernetRun(1, CableEnd(cross.points.first(), Termination.CUT), CableEnd(cross.points.last(), Termination.CUT), listOf(cross))
        val route = requireNotNull(WireGeometry.Route(a, b, listOf(other)).measured)
        assertTrue(route.mm > 1980)
        assertClear(route, cross)
    }

    @Test
    fun measuredTailLeavesTheMarkFixedAndTheBareEndOutsideTheSocket() {
        val mark = WireTarget(CablePoint(.34, CableRouting.RADIUS, 2.5))
        val port = WireTarget(CablePoint(.34, .4, 1.01), EthernetJack(0, 0, false))
        val route = WireGeometry.Route(mark, port, emptyList())
        val tail = requireNotNull(route.measured)
        assertTrue(tail.mm < requireNotNull(route.minimum).mm)
        val run = EthernetRun(1, CableEnd(mark.point, Termination.CUT), CableEnd(port.point, Termination.CUT), listOf(tail))
        val free = releasePlug(run, requireNotNull(port.jack))
        assertEquals(run.mm, free.mm)
        assertEquals(mark.point, free.start.point)
        assertTrue(free.end.point.distance(port.point) > .17)
        assertEquals(run.mm, route.fit(run.mm / 1000.0)?.mm)
    }

    @Test
    fun scrollReleaseConsumesQueuedRepeatsWithoutCyclingPresets() {
        val input = WireAllowanceInput()
        var pending = 0

        fun tick(
            down: Boolean,
            clicks: Int = 0,
            enabled: Boolean = true,
        ): WireInput? {
            pending += clicks
            return input.poll(down, enabled) {
                if (pending == 0) {
                    false
                } else {
                    pending--
                    true
                }
            }
        }
        assertEquals(null, tick(true, 1))
        input.scroll(2.0)
        assertEquals(WireInput(WireAction.WHEEL, 2), tick(true, 7))
        repeat(4) { assertEquals(null, tick(true, 3)) }
        assertEquals(null, tick(false, 5))
        repeat(10) { assertEquals(null, tick(false)) }
        assertEquals(WireInput(WireAction.EXTRA), tick(false, 1))
        input.scroll(-1.0)
        assertEquals(WireInput(WireAction.WHEEL, -1), tick(false, 3))
        assertEquals(null, tick(false))
        assertEquals(null, tick(true, 4, enabled = false))
        assertEquals(null, tick(false))
    }

    @Test
    fun wheelAdjustsSlackWithoutWrappingAndTapStillCyclesPresets() {
        assertEquals(0, WireInstall.allowance(0, -1))
        assertEquals(100, WireInstall.allowance(50, 1))
        assertEquals(350, WireInstall.allowance(100, 5))
        assertEquals(50, WireInstall.allowance(100, -1))
        assertEquals(200, WireInstall.allowance(100, null))
        assertEquals(1500, WireInstall.allowance(1500, 1))
        assertEquals(0, WireInstall.allowance(1500, null))
    }

    @Test
    fun measuredCutMarksTheSocketPlaneForBothFloorRunsAndJumpers() {
        val port = WireTarget(CablePoint(.34, .4, 1.01), EthernetJack(0, 0, false))
        val mark = WireTarget(CablePoint(.5, CableRouting.RADIUS, 1.75))
        val other = WireTarget(CablePoint(.66, .4, 1.01), EthernetJack(0, 1, false))
        assertEquals(50, WireGeometry.cutAllowance(port, 50, false))
        assertEquals(0, WireGeometry.cutAllowance(port, 50, true))
        assertEquals(50, WireGeometry.cutAllowance(mark, 50, true))
        for (start in listOf(mark, other)) {
            val route = requireNotNull(WireGeometry.Route(start, port, emptyList()).minimum)
            val axis = cableLead(port.point, port.jack)[1].vec().subtract(port.point.vec())
            val ring = WireMesh.cutRing(port.point.vec(), axis)
            val preview = WireMesh.preview(route, port, 0, false, start.jack, cutting = true)
            assertEquals(ring, preview.vertices.takeLast(ring.size))
            val plain = WireMesh.preview(route, port, 0, false, start.jack)
            assertTrue(plain.vertices.takeLast(ring.size) != ring)
        }
    }

    @Test
    fun directJumperClearsTheFloorUntilAMarkIsPlaced() {
        val ports = listOf(.34, .66).mapIndexed { i, x -> WireTarget(CablePoint(x, .4, 1.01), EthernetJack(0, i, false)) }
        val mark = WireTarget(CablePoint(.5, CableRouting.RADIUS, 1.75))
        for ((from, to) in listOf(ports.first() to ports.last(), ports.last() to ports.first())) {
            val direct = requireNotNull(WireGeometry.Route(from, to, emptyList()).minimum)
            assertEquals(758, direct.mm)
            assertEquals(858, WireGeometry.minimumJumperMm(.42))
            assertEquals(null, WireGeometry.minimumJumperMm(.10))
            assertEquals(null, WireGeometry.Route(from, to, emptyList()).fit(.757))
            for (mm in listOf(758, 759, 770, 800, 801, 850, 1000, 1200, 1468)) {
                val path = requireNotNull(WireGeometry.Route(from, to, emptyList()).fit(mm / 1000.0))
                assertEquals(mm, path.mm)
                assertTrue(path.points.all { it.y > CableRouting.RADIUS && it.z >= 1.01 })
                assertEquals(from.point, path.points.first())
                assertEquals(to.point, path.points.last())
                val plugged = WireMesh.preview(path, to, 0, false, from.jack, connecting = true)
                assertEquals(to.point.vec(), plugged.feed)
                val bare = WireMesh.preview(path, to, 0, false, from.jack)
                val preview = WireMesh.preview(path, to, 0, false, from.jack, cutting = true)
                assertTrue(preview.vertices.size > bare.vertices.size)
                assertEquals(WireGeometry.SLEEVE_LENGTH, preview.toCut, .00001)
                assertTrue(preview.feed.distanceTo(to.point.vec()) > .15)
                val run =
                    EthernetRun(
                        1,
                        CableEnd(from.point, Termination.PLUG, from.jack),
                        CableEnd(to.point, Termination.PLUG, to.jack),
                        listOf(path),
                    )
                val released = releasePlug(run, requireNotNull(to.jack))
                assertEquals(mm, released.mm)
                assertEquals(null, released.end.jack)
                assertEquals(CableRouting.RADIUS, released.end.point.y, .00001)
                assertEquals(run.start, released.start)
            }
            val first = requireNotNull(WireGeometry.Route(from, mark, emptyList()).minimum)
            val last = requireNotNull(WireGeometry.Route(mark, to, emptyList()).minimum)
            assertEquals(mark.point, first.points.last())
            assertEquals(mark.point, last.points.first())
            assertTrue(first.mm + last.mm > 1469)
        }
    }

    @Test
    fun trafficWindowPreservesDirectionsAndExpiresWithoutIdleTicks() {
        val meter = CableMeter()
        meter.add(11, PortTraffic.decode(0x0002000304000100L))
        meter.add(11, PortTraffic(12, 0, 7, 0))
        meter.add(12, PortTraffic(64, 128, 1, 4))
        val t = requireNotNull(meter.read(30))
        assertEquals(PortTraffic(332, 1152, 7, 6), t)
        assertEquals(PortTraffic(64, 128, 1, 4), meter.read(31))
        assertEquals(null, meter.read(32))
        val packet = WireTraffic.encode((1L..200L).asSequence().map { it to t })
        assertEquals(128, WireTraffic.decode(packet).size)
        assertEquals(t, WireTraffic.decode(packet)[1L])
        assertTrue(WireTraffic.decode(packet.copyOf(packet.size - 1)).isEmpty())
        assertTrue(WireMesh.traffic(line, 5, true, true, false).isNotEmpty())
    }

    @Test
    fun previewPollDoesNotSolveInlineOrPublishSupersededWork() {
        val tasks = mutableListOf<Runnable>()
        val preview = WirePreview { tasks.add(it) }
        val a = WireTarget(CablePoint(.34, .4, 1.01), EthernetJack(0, 0, false))
        val b = WireTarget(CablePoint(.66, .4, 1.01), EthernetJack(0, 1, false))

        fun route() = WireGeometry.Route(a, b, emptyList())
        val old = route()
        repeat(30) { assertTrue(!preview.ready(old, 50.0)) }
        assertEquals(1, tasks.size)
        preview.clear()
        val current = route()
        assertTrue(!preview.ready(current, 8.0))
        tasks.first().run()
        assertTrue(!preview.ready(current, 8.0))
        assertEquals(null, preview.result)
        tasks.last().run()
        repeat(30) { assertTrue(preview.ready(current, 8.0)) }
        assertEquals(2, tasks.size)
        assertEquals(current.fit(8.0), preview.result)
        assertEquals(8000, preview.result?.mm)
    }

    @Test
    fun crossedPanelDropsSpareLengthWithoutMovingItsNeighbours() {
        fun port(
            x: Double,
            y: Double,
            i: Int,
        ) = WireTarget(
            CablePoint(x, y, -.01),
            EthernetJack(BlockPos(kotlin.math.floor(x).toInt(), y.toInt(), 0).asLong(), i, x < 0),
        )
        val lines = mutableListOf<EthernetRun>()

        fun connect(
            a: WireTarget,
            b: WireTarget,
        ) {
            val span = requireNotNull(WireGeometry.Route(a, b, lines).fit(2.0))
            lines +=
                EthernetRun(
                    lines.size.toLong() + 1,
                    CableEnd(a.point, Termination.PLUG, a.jack),
                    CableEnd(b.point, Termination.PLUG, b.jack),
                    listOf(span),
                )
        }
        connect(port(-.34, .34, 3), port(.34, .4, 0))
        connect(port(-.66, .34, 2), port(.34, 1.4, 0))
        val saved =
            lines.map {
                it.spans
                    .single()
                    .points
                    .toList()
            }
        val a = port(-.34, .66, 1)
        val b = port(.66, 1.4, 1)
        for (mm in listOf(2000, 3920, 4410, 4420, 4430, 4920)) {
            val path = requireNotNull(WireGeometry.Route(a, b, lines).fit(mm / 1000.0)) { "failed at $mm" }
            assertEquals(mm, path.mm)
            assertBends(path.points.map { it.vec() })
            assertTrue(path.points.all { it.y <= 1.4 })
            if (mm > 3000) assertTrue(path.points.any { it.y < .04 })
            lines.forEach { assertClear(path, it.spans.single()) }
            assertEquals(path, WireGeometry.Route(a, b, lines).fit(mm / 1000.0))
        }
        assertEquals(saved, lines.map { it.spans.single().points })
    }

    @Test
    fun fourPanelLeadsAndTheirSpareLoopsKeepJacketClearance() {
        val installed = mutableListOf<EthernetRun>()
        for (row in listOf(2, 0)) {
            for (side in listOf(-1, 1)) {
                val upper = row == 0
                val x = .5 + side * (if (upper) 1.16 else .84)
                val pc =
                    WireTarget(
                        CablePoint(x, .4, -.01),
                        EthernetJack(
                            BlockPos(side, 0, 0).asLong(),
                            if ((side > 0) ==
                                upper
                            ) {
                                1
                            } else {
                                0
                            },
                            false,
                        ),
                    )
                val socket = EthernetJack(0, row + if (side > 0) 1 else 0, true)
                val hub = WireTarget(CablePoint(.5 + side * .16, if (upper) .66 else .34, -.01), socket)
                val route = requireNotNull(WireGeometry.Route(pc, hub, installed).fit(8.0))
                assertEquals(8000, route.mm)
                val rendered = WireMesh.socketPath(route.points.map { it.vec() }, pc.jack, hub.jack)
                for (other in installed) {
                    assertClear(route, other.spans.single())
                    val previous =
                        WireMesh.socketPath(
                            other.spans
                                .single()
                                .points
                                .map { it.vec() },
                            other.start.jack,
                            other.end.jack,
                        )
                    assertClear(CableSpan(rendered.map { it.point() }), CableSpan(previous.map { it.point() }))
                }
                installed +=
                    EthernetRun(
                        installed.size + 1L,
                        CableEnd(pc.point, Termination.PLUG, pc.jack),
                        CableEnd(hub.point, Termination.PLUG, hub.jack),
                        listOf(route),
                    )
            }
        }
        // A manually marked last section beside a coil must be free to turn either way.
        val lower = installed.take(2)
        for (right in listOf(false, true)) {
            val upper = installed[if (right) 3 else 2]
            val start = WireTarget(upper.end.point, upper.end.jack)
            val end = WireTarget(upper.start.point, upper.start.jack)
            val turn =
                WireTarget(
                    if (right) CablePoint(.625, CableRouting.RADIUS, -1.3125) else CablePoint(.4375, CableRouting.RADIUS, -1.0625),
                )
            val mark =
                WireTarget(
                    if (right) CablePoint(1.4375, CableRouting.RADIUS, -1.8125) else CablePoint(-.375, CableRouting.RADIUS, -1.5),
                )
            val first = requireNotNull(WireGeometry.Route(start, turn, lower).minimum)
            val second = requireNotNull(WireGeometry.Route(turn, mark, lower, laid = listOf(first)).minimum)
            val prefix = listOf(first, second)
            val remaining = 8.0 - first.metres - second.metres
            val final = requireNotNull(WireGeometry.Route(mark, end, lower, laid = prefix).fit(remaining))
            assertEquals(remaining, final.metres, .0005)
            for (other in lower) assertClear(final, other.spans.single())
        }
    }

    private fun assertClear(
        route: CableSpan,
        other: CableSpan,
    ) {
        for ((a, b) in route.points.zipWithNext()) {
            val steps =
                kotlin.math
                    .ceil(a.distance(b) * 100)
                    .toInt()
                    .coerceAtLeast(1)
            for (i in 0..steps) {
                val p = a.toward(b, i.toDouble() / steps)
                for (j in 1 until other.points.size) {
                    val q = p.closest(other.points[j - 1], other.points[j])
                    check(p.distance(q) >= 2 * CableRouting.RADIUS) { "jackets overlap at $p and $q" }
                }
            }
        }
    }

    @Test
    fun stockPatchFitsBetweenNeighbouringComputerAndSwitchInBothDirections() {
        fun port(
            x: Double,
            y: Double,
            block: Int,
            index: Int,
            hub: Boolean,
        ) = WireTarget(CablePoint(x, y, -.01), EthernetJack(BlockPos(block, 0, 0).asLong(), index, hub))

        val pc = port(-.34, .4, -1, 1, false)
        val hub = port(.34, .34, 0, 2, true)
        val installed = requireNotNull(WireGeometry.Route(pc, hub, emptyList()).fit(8.0))
        val existing =
            EthernetRun(
                1,
                CableEnd(pc.point, Termination.PLUG, pc.jack),
                CableEnd(hub.point, Termination.PLUG, hub.jack),
                listOf(installed),
            )
        val near = listOf(existing)
        for (x in listOf(1.66, 1.34)) {
            val computer = port(x, .4, 1, if (x == 1.66) 1 else 0, false)
            for (row in listOf(3, 1)) {
                val socket = port(.66, if (row == 3) .34 else .66, 0, row, true)
                for ((a, b) in listOf(computer to socket, socket to computer)) {
                    val base = requireNotNull(WireGeometry.Route(a, b, near).minimum)
                    val route = requireNotNull(WireGeometry.Route(a, b, near).fit(8.0)) { "failed for $a to $b, base ${base.mm} mm" }
                    assertEquals(8000, route.mm)
                    assertEquals(a.point, route.points.first())
                    assertEquals(b.point, route.points.last())
                    assertTrue(route.points.all { it.z < 0 })
                    assertClear(route, installed)
                    assertBends(route.points.map { it.vec() })
                }
            }
        }
    }

    @Test
    fun adjacentSocketsUseTheSpaceInFrontInEitherDirection() {
        val ports = listOf(.34, .66).mapIndexed { i, x -> WireTarget(CablePoint(x, .4, 1.01), EthernetJack(0, i, false)) }
        for ((from, to) in listOf(ports.first() to ports.last(), ports.last() to ports.first())) {
            val base = requireNotNull(WireGeometry.Route(from, to, emptyList()).minimum)
            assertEquals(758, base.mm)
            for (mm in listOf(1470, 1519, 1600, 1669, 1983, 2969, 3037, 8000, 10000)) {
                val route = requireNotNull(WireGeometry.Route(from, to, emptyList()).fit(mm / 1000.0)) { "failed to fit $mm mm" }
                assertEquals(mm, route.mm)
                assertEquals(from.point, route.points.first())
                assertEquals(to.point, route.points.last())
                assertBends(route.points.map { it.vec() })
                assertTrue(route.points.all { it.z >= 1.01 && it.y >= CableRouting.RADIUS - .00001 })
                val preview = WireMesh.preview(route, to, 0, false)
                assertEquals(route.points[route.points.lastIndex - 1].vec(), preview.feed)
                assertTrue(preview.vertices.none { it.point.distanceTo(to.point.vec()) < .12 })
            }
        }
    }

    @Test
    fun cutsKeepBothOuterEndsAndAllMillimetresEvenAtAMark() {
        val installed =
            line.copy(
                start = CableEnd(a, Termination.PLUG, EthernetJack(1, 0, false)),
                end = CableEnd(c, Termination.PLUG, EthernetJack(2, 0, false)),
            )

        fun pick(
            x: Double,
            run: EthernetRun = installed,
            reach: Double = 3.0,
        ) = WireCut.pick(listOf(run), Vec3(x, 2.0, .0), Vec3(.0, -1.0, .0), reach)
        assertEquals(null, pick(2.0, reach = 1.0))
        assertEquals(null, pick(.05))
        assertEquals(null, pick(2.0, line.copy(winding = 11L)))
        for (x in listOf(.6, 2.34567, 3.970, 4.0)) {
            val hit = requireNotNull(pick(x))
            val (one, two) = hit.split(2, false)
            assertEquals(installed.start, one.start)
            assertEquals(installed.end, two.end)
            assertEquals(installed.mm, one.mm + two.mm)
            assertEquals(hit.firstMm, one.mm)
            assertEquals(Termination.CUT, one.end.kind)
            assertEquals(Termination.CUT, two.start.kind)
            assertTrue(one.end.point.distance(two.start.point) > .05)
            for (piece in listOf(one, two)) assertEquals(piece, EthernetCodec.decode(EthernetCodec.encode(piece)))
        }
        val parked = line.copy(coilMm = 2500, parkedMm = 2500, reel = true)
        val (left, right) = requireNotNull(pick(1.0, parked)).split(2, true)
        assertEquals(parked.mm, left.mm + right.mm)
        assertEquals(2500, right.parkedMm)
        assertEquals(Termination.ROUGH, left.end.kind)
        assertEquals(Termination.ROUGH, right.start.kind)
        assertTrue(right.reel && !left.reel)
    }

    @Test
    fun ringEncirclesTheJacketOnlyWhenThereIsACut() {
        val origin = Vec3(.0, .1, .0)
        val reel = Vec3(.0, .1, 1.0)
        val plain = WireMesh.feed(origin, reel, 0, 1.0)
        val marked = WireMesh.feed(origin, reel, 0, 1.0, .35)
        val ring = marked.drop(plain.size)
        assertTrue(ring.isNotEmpty())
        assertTrue(ring.all { kotlin.math.abs(it.point.z - .35) < .01 })
        assertTrue(ring.all { it.point.distanceTo(Vec3(.0, .1, .35)) > CableRouting.RADIUS })
    }

    @Test
    fun loosePlugFollowsTheRealEndDuringPlacement() {
        val span = line.spans.first()
        val plug = Termination.PLUG
        val cut = Termination.CUT
        val target = WireTarget(b)

        fun preview(
            first: Termination?,
            last: Termination?,
        ) = WireMesh.preview(span, target, 0, false, first = first, last = last).vertices

        val loose = line.copy(start = CableEnd(a, plug), end = CableEnd(b, plug), spans = listOf(span))
        assertEquals(WireMesh.build(loose, 0), preview(plug, plug))
        assertEquals(WireMesh.build(loose.copy(end = CableEnd(b, cut)), 0), preview(plug, null))
        assertEquals(WireMesh.build(loose.copy(start = CableEnd(a, cut)), 0), preview(null, plug))
        assertEquals(preview(null, null), preview(cut, cut))

        val hand = Vec3(6.0, .0, .0)
        assertEquals(preview(plug, plug), WireMesh.feed(a.vec(), hand, 0, 4.0, first = plug, last = plug))
        assertEquals(preview(null, plug), WireMesh.feed(a.vec(), hand, 0, 4.0, last = plug))
        assertEquals(WireMesh.feed(a.vec(), hand, 0, 8.0), WireMesh.feed(a.vec(), hand, 0, 8.0, last = plug))
    }

    @Test
    fun shortPreviewStopsAtTheAvailableLengthEvenAroundACorner() {
        val span = CableSpan(listOf(a, b, c))
        val stop = WireMesh.shortPreview(span, 0, null, 4.125, null, Termination.CUT)
        assertEquals(Vec3(4.0, .0, .125), stop.feed)
        assertTrue(stop.vertices.isNotEmpty())
        assertTrue(stop.vertices.all { it.point.z <= .1250001 })
        assertTrue(WireMesh.shortPreview(span, 0, null, .0, null, Termination.PLUG).vertices.isEmpty())
        val plugs = WireMesh.shortPreview(span, 0, null, .875, Termination.PLUG, Termination.PLUG)
        assertEquals(Vec3(.875, .0, .0), plugs.feed)
        assertTrue(plugs.vertices.all { it.point.x < .98 })
        assertEquals(
            2 * 8 * 24,
            plugs.vertices.count {
                (it.color shr 16 and 255) > 120 && (it.color and 255) < 110 &&
                    (it.color shr 8 and 255) > 110
            },
        )
    }

    @Test
    fun shortTailUsesOneJacketUpToTheFinalPlug() {
        val mark = CablePoint(.8125, .0, .0)
        val tip = CablePoint(.875, .0, .0)
        val plug = Termination.PLUG
        val preview = WireMesh.preview(CableSpan(listOf(a, mark)), WireTarget(mark), 0, false, first = plug)
        val held = WireMesh.feed(mark.vec(), Vec3(.0, 1.0, .0), 0, .0625, last = plug, lead = preview)
        val straight = WireMesh.preview(CableSpan(listOf(a, tip)), WireTarget(tip), 0, false, first = plug, last = plug)
        assertEquals(straight.vertices, held)
        val tiny = WireMesh.preview(CableSpan(listOf(a, CablePoint(.0625, .0, .0))), WireTarget(mark), 0, false, first = plug, last = plug)
        assertTrue(tiny.vertices.any { it.point.x < -.2 })
        assertTrue(tiny.vertices.any { it.point.x > .26 })
    }

    @Test
    fun looseCoilExposesBothPlugsAndReelOnlyItsOutsidePlug() {
        val tip = CableEnd(a, Termination.PLUG)
        val coil = EthernetRun(1, tip, tip, emptyList(), coilMm = 2500)

        fun contacts(run: EthernetRun) = WireMesh.build(run, 0).count { (it.color shr 16 and 255) > 120 && (it.color and 255) < 110 }
        assertEquals(2 * 8 * 24, contacts(coil))
        assertEquals(8 * 24, contacts(coil.copy(end = line.start)))
        assertEquals(8 * 24, contacts(coil.copy(reel = true)))
        assertEquals(0, contacts(coil.copy(start = line.start, reel = true)))
    }

    @Test
    fun plugHasFlatSidesAndRaisedLatch() {
        val plug = line.copy(start = line.start.copy(kind = Termination.PLUG))
        val loose = WireMesh.build(plug, 0)
        val connected = WireMesh.build(plug.copy(start = plug.start.copy(jack = EthernetJack(1, 0, false))), 0)

        fun gold(color: Int) = (color shr 16 and 255) > 120 && (color and 255) < 110
        val contacts = loose.filter { gold(it.color) }
        assertEquals(8 * 24, contacts.size)
        assertTrue(contacts.all { it.point.y < 0 && it.point.x < 0 })
        assertTrue(loose.minOf { it.point.x } < -.09)
        assertTrue(connected.minOf { it.point.x } >= 0)
        assertTrue(connected.none { gold(it.color) })
        assertTrue(loose.none { it.point.x < .05 && it.color and 255 > 130 && (it.color shr 16 and 255) < 100 })
        val points = loose.map { it.point }.filter { it.x < .19 }
        assertTrue(points.maxOf { it.z } - points.minOf { it.z } >= .14)
        assertTrue(points.maxOf { it.y } > .08)
        assertTrue(
            points
                .filter { it.z == points.maxOf { p -> p.z } }
                .map { it.y }
                .distinct()
                .size >= 2,
        )
    }
}
