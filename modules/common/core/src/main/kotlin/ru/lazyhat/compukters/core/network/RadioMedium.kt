/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.core.network

import kotlin.math.sqrt

/** Free-space range envelope at fixed frequency, power and receiver threshold.
 * Each terminal snapshot may have different transmit and receive patterns.
 * Sample both at emission; the caller owns motion and tracking.
 */
internal class RadioMedium(
    private val omniRange: Double,
    private val terminal: (Long) -> RadioTerminal?,
) : FrameMedium {
    init {
        require(omniRange.isFinite() && omniRange > 0.0)
    }

    override fun reaches(
        from: Long,
        to: Long,
    ): Boolean {
        val sender = terminal(from) ?: return false
        val tx = sender.transmit ?: return false
        val receiver = terminal(to) ?: return false
        val rx = receiver.receive ?: return false
        val ray = receiver.position - sender.position
        val distance = ray.length()
        if (distance == 0.0 || !distance.isFinite()) return false
        return distance <= omniRange * tx.rangeFactor * rx.rangeFactor &&
            tx.covers(ray, distance) && rx.covers(ray, -distance)
    }
}

internal data class RadioTerminal(
    val position: RadioVector,
    val transmit: AntennaPattern?,
    val receive: AntennaPattern?,
)

/** Ideal main lobe with a hard cutoff. The square root of the power gain scales range. */
internal class AntennaPattern private constructor(
    private val axis: RadioVector?,
    private val minCosine: Double,
    val rangeFactor: Double,
) {
    /** Negative length reverses the ray for the receiver. */
    fun covers(
        ray: RadioVector,
        signedDistance: Double,
    ): Boolean = axis == null || axis.dot(ray) / signedDistance >= minCosine

    companion object {
        val OMNI = AntennaPattern(null, -1.0, 1.0)

        fun beam(
            direction: RadioVector,
            halfAngleDegrees: Double,
            gainDbi: Double,
        ): AntennaPattern {
            val length = direction.length()
            require(length.isFinite() && length > 0.0)
            require(halfAngleDegrees > 0.0 && halfAngleDegrees <= 180.0)
            val factor = StrictMath.pow(10.0, gainDbi / 20.0)
            require(factor.isFinite() && factor > 0.0)
            return AntennaPattern(direction * (1.0 / length), StrictMath.cos(Math.toRadians(halfAngleDegrees)), factor)
        }
    }
}

internal data class RadioVector(
    val x: Double,
    val y: Double,
    val z: Double,
) {
    operator fun minus(other: RadioVector) = RadioVector(x - other.x, y - other.y, z - other.z)

    operator fun plus(other: RadioVector) = RadioVector(x + other.x, y + other.y, z + other.z)

    operator fun times(scale: Double) = RadioVector(x * scale, y * scale, z * scale)

    fun dot(other: RadioVector) = x * other.x + y * other.y + z * other.z

    fun length() = sqrt(dot(this))
}
