/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.minecraft.network.EthernetBook
import ru.lazyhat.compukters.minecraft.network.point
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.roundToInt

internal object WireTension {
    private const val RADIUS = 4.0
    private const val TOLERANCE = .125

    data class Hand(
        val shoulder: Vec3,
        val axis: Vec3,
    ) {
        val grip = shoulder.add(axis.scale(.19))
    }

    fun hand(
        player: Player,
        eye: Vec3 = player.eyePosition,
    ): Hand {
        val left = player.mainArm != HumanoidArm.LEFT
        val forward = player.lookAngle
        val up = player.getUpVector(1f)
        val side = forward.cross(up).scale(if (left) -1.0 else 1.0)
        return Hand(
            eye.add(forward.scale(.72)).add(side.scale(.36)).subtract(up.scale(.24)),
            side
                .scale(.48)
                .subtract(forward)
                .subtract(up.scale(.5))
                .normalize(),
        )
    }

    /** Examine only the open end. A removed mark ceases to be a span boundary.
     * Retain its floor geometry as a resting position until the end moves or drops.
     */
    fun fit(
        run: EthernetRun,
        end: Boolean,
        hand: Vec3,
        feet: Vec3,
        clear: (Vec3, Vec3) -> Boolean = { _, _ -> true },
    ): EthernetRun? {
        val spans = if (end) run.spans.asReversed() else run.spans
        var available = run.coilMm / 1000.0
        var count = 0
        var size = 1
        for (span in spans) {
            available += span.metres
            size += span.points.size - 1
            if (size > 384) return null
            val mark = (if (end) span.points.first() else span.points.last()).vec()
            count++
            if (mark.distanceTo(hand) <= available + TOLERANCE) {
                val value = if (count == 1) run else merge(run, end, count) ?: return null
                val path = path(value, end, hand)
                if (path.zipWithNext { a, b -> a.distanceTo(b) }.sum() > available + TOLERANCE ||
                    !clear(path[path.lastIndex - 1], hand)
                ) {
                    return null
                }
                return value
            }
            if (mark.distanceToSqr(feet) > RADIUS * RADIUS || !clear(mark, hand)) return null
        }
        return null
    }

    private fun merge(
        run: EthernetRun,
        end: Boolean,
        count: Int,
    ): EthernetRun? {
        val keep = run.spans.size - count
        val released = if (end) run.spans.takeLast(count) else run.spans.take(count)
        val points = released.first().points.toMutableList()
        for (span in released.drop(1)) points.addAll(span.points.drop(1))
        val joined = CableSpan(points)
        val spans = if (end) run.spans.take(keep) + joined else listOf(joined) + run.spans.takeLast(keep)
        val spare = run.mm - (spans.sumOf { it.metres } * 1000).roundToInt()
        return if (spare < 0) null else run.copy(spans = spans, coilMm = spare)
    }

    /** Keep as much as possible on the floor. The rest lifts from a point on one edge.
     * Floor distance plus distance to the hand is monotonic along the polyline.
     */
    fun path(
        run: EthernetRun,
        end: Boolean,
        hand: Vec3,
    ): List<Vec3> {
        val span = if (end) run.spans.last() else run.spans.first()
        val path = if (end) span.points else span.points.asReversed()
        val result = mutableListOf(path.first().vec())
        var remaining = span.metres + run.coilMm / 1000.0
        for (i in 1 until path.size) {
            val a = result.last()
            val b = path[i].vec()
            val length = a.distanceTo(b)
            val connector = run.spans.size == 1 && (if (end) run.start else run.end).jack != null
            if (length + b.distanceTo(hand) > remaining && !(connector && i == 1 && length <= .15)) {
                var low = .0
                var high = 1.0
                repeat(20) {
                    val t = (low + high) * .5
                    if (length * t + a.lerp(b, t).distanceTo(hand) <= remaining) low = t else high = t
                }
                if (length * low > .00001) result.add(a.lerp(b, low))
                break
            }
            remaining -= length
            result.add(b)
        }
        result.add(hand)
        return result
    }

    fun rest(
        run: EthernetRun,
        end: Boolean,
        floor: Vec3,
    ): EthernetRun {
        val route = path(run, end, floor)
        val points = route.filterIndexed { i, p -> i == 0 || p.distanceToSqr(route[i - 1]) > 1e-10 }.map { it.point() }
        if (points.size !in 2..384) return run
        val old = if (end) run.spans.last() else run.spans.first()
        if (points.size > old.points.size && run.spans.sumOf { it.points.size } - old.points.size + points.size > 4096) return run
        if (route.zipWithNext { a, b -> a.distanceTo(b) }.sum() > old.metres + run.coilMm / 1000.0 + .0005) return run
        val replacement = CableSpan(if (end) points else points.asReversed())
        val spans = if (end) run.spans.dropLast(1) + replacement else listOf(replacement) + run.spans.drop(1)
        val spare = run.mm - (spans.sumOf { it.metres } * 1000).roundToInt()
        if (spare < 0) return run
        return if (end) {
            run.copy(end = run.end.copy(point = points.last()), spans = spans, coilMm = spare)
        } else {
            run.copy(start = run.start.copy(point = points.last()), spans = spans, coilMm = spare)
        }
    }

    private fun ray(
        player: ServerPlayer,
        a: Vec3,
        b: Vec3,
    ) = player.level().clip(ClipContext(a, b, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))

    /** A measured cut must not pull out marks just to reach the player's hand. */
    fun selectMeasuredEnd(
        player: ServerPlayer,
        session: Installer,
        line: EthernetRun,
    ) {
        val grip = hand(player).grip
        val last = line.spans.last()
        val available = last.metres + line.coilMm / 1000.0
        val route = path(line, true, grip)
        session.onFloor = route.zipWithNext { a, b -> a.distanceTo(b) }.sum() > available + TOLERANCE ||
            ray(player, route[route.lastIndex - 1], grip).type != HitResult.Type.MISS
    }

    fun tick(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
    ) {
        val (line, end) = session.grip ?: return
        if (book[line.id] !== line) {
            session.grip = null
            return
        }
        if (!player.isAlive || !player.offhandItem.isEmpty) {
            drop(player, session, book)
            return
        }
        if (session.onFloor) {
            val tip = (if (end) line.end else line.start).point.vec()
            val reach = player.blockInteractionRange() + .35
            if (tip.distanceToSqr(player.eyePosition) > reach * reach ||
                ray(player, player.eyePosition, tip).type != HitResult.Type.MISS
            ) {
                session.grip = null
            }
            return
        }
        val grip = hand(player).grip
        val fitted =
            fit(line, end, grip, player.position()) { a, b ->
                ray(player, a, b).type == HitResult.Type.MISS
            }
        if (fitted == null) {
            drop(player, session, book)
            player.hint("tension")
            return
        }
        if (line !== fitted) {
            book.put(fitted)
            session.grip = fitted to end
        }
        session.lastGrip = grip
    }

    fun drop(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
    ) {
        val (line, end) = session.grip ?: return
        val hand = session.lastGrip
        session.grip = null
        if (hand == null || book[line.id] !== line || hand.distanceToSqr(player.eyePosition) > 16) return
        val hit = ray(player, hand, hand.add(.0, -3.0, .0))
        if (hit.type != HitResult.Type.BLOCK) return
        val floor = hit.location.add(.0, CableRouting.RADIUS, .0)
        val path = path(line, end, floor)
        if (ray(player, path[path.lastIndex - 1], floor).type != HitResult.Type.MISS) return
        val dropped = rest(line, end, floor)
        if (dropped != line) book.put(dropped)
    }
}
