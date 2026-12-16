/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.minecraft.network.cableLead
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** A jumper between coplanar sockets, expressed in the local frame of their panel. */
internal class PortBridge private constructor(
    private val a: CablePoint,
    private val b: CablePoint,
    private val forward: CablePoint,
    private val across: CablePoint,
    private val down: CablePoint,
    private val clearance: Double,
    val minimumMm: Int,
) {
    companion object {
        private const val STEPS = 12
        private const val R = WireGeometry.MIN_BEND_RADIUS

        fun between(from: WireTarget, to: WireTarget): PortBridge? {
            val first = from.jack ?: return null
            val last = to.jack ?: return null
            val a = from.point
            val b = to.point
            val delta = b - a
            val width = delta.norm()
            if (width > 8) return null
            val minimum = WireGeometry.minimumJumperMm(width) ?: return null
            val left = cableLead(a, first)
            val right = cableLead(b, last)
            val axis = left[1] - a
            if (axis.dot(right[1] - b) <= 0 || abs(axis.dot(delta)) > .00001) return null
            val forward = axis * (1 / axis.norm())
            val across = delta * (1 / width)
            // Gravity projected perpendicular to the bridge. For a vertical pair
            // fold toward the outside of the panel so both columns remain usable.
            val gravity = CablePoint(.0, -1.0, .0) + across * across.y
            val down =
                if (gravity.norm() > .00001) {
                    gravity * (1 / gravity.norm())
                } else {
                    val side = CablePoint(-forward.z, .0, forward.x)
                    val block = BlockPos.of(first.block)
                    val centre = CablePoint(block.x + .5, a.y, block.z + .5)
                    if ((a - centre).dot(side) < 0) side * -1.0 else side
                }
            return PortBridge(a, b, forward, across, down, min(a.y, b.y) - min(left.last().y, right.last().y), minimum)
        }
    }

    fun inFront(span: CableSpan) = span.points.all { (it - a).dot(forward) >= -.00001 }

    /** Each half leaves a straight sleeve, turns toward gravity, then turns
     * through 90 degrees into the bridge. Account for the actual sampled chords. */
    fun span(length: Double, mirrored: Boolean = false): CableSpan? {
        if (length < minimumMm / 1000.0 || length > 50.0) return null
        val sag = if (mirrored) down * -1.0 else down
        fun arc(angle: Double) = 2 * R * STEPS * sin(angle / (2 * STEPS))
        val spare = (length - a.distance(b)) / 2 - WireGeometry.SLEEVE_LENGTH + R - arc(PI / 2)
        var low = .0
        var high = PI / 2
        repeat(24) {
            val t = (high + low) / 2
            val straight = spare - arc(t)
            val drop = R * (1 - cos(t)) + (straight + R) * sin(t)
            if (straight < 0 || -sag.y * drop >= clearance) high = t else low = t
        }
        val tangent = forward * cos(low) + sag * sin(low)
        val sleeve = forward * WireGeometry.SLEEVE_LENGTH
        fun bend(t: Double) = sleeve + forward * (R * sin(t)) + sag * (R * (1 - cos(t)))
        val corner = bend(low) + tangent * (spare - arc(low))
        fun half(origin: CablePoint, inward: CablePoint) = buildList {
            add(origin)
            add(origin + sleeve)
            if (low > 1e-6) for (i in 1..STEPS) add(origin + bend(low * i / STEPS))
            if (spare - arc(low) > 1e-7) add(origin + corner)
            for (i in 1..STEPS) {
                val angle = PI / 2 * i / STEPS
                add(origin + corner + tangent * (R * sin(angle)) + inward * (R * (1 - cos(angle))))
            }
        }
        val path = half(a, across) + half(b, across * -1.0).asReversed()
        return CableSpan(path).takeIf { abs(it.metres - length) < .00001 }
    }
}
