/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

import kotlin.math.Rotation3d
import kotlin.math.Vector3d

// Heights refer to the same stationary launch-pad snapshot reference, not terrain below the nozzle.
fun flightCommand(
    state: FlightState,
    height: Double,
    verticalSpeed: Double,
    horizontalSpeed: Double,
    positionVelocity: Vector3d,
    orientation: Rotation3d,
    worldAngularVelocity: Vector3d,
    climbHeight: Double,
    holdSeconds: Double,
    hoverPn: Double,
    maxPn: Double,
    dt: Double,
    padOffset: Vector3d = Vector3d(0.0, 0.0, 0.0),
    profile: FlightProfile = FlightProfile(),
): FlightCommand {
    require(height >= -0.5 && height <= climbHeight + 10.0) { "Outside vertical flight envelope" }
    validateFlightProfile(profile, climbHeight, holdSeconds)
    require(verticalSpeed >= -40.0 && verticalSpeed <= 40.0) {
        "Vertical solver speed outside +/-40 m/s: $verticalSpeed m/s"
    }
    require(horizontalSpeed >= 0.0 && horizontalSpeed <= 2.0) {
        "Horizontal solver speed exceeds 2 m/s: $horizontalSpeed m/s"
    }
    require(positionVelocity.length <= 45.0) { "Invalid observed position motion" }
    require(hoverPn > 0.0 && hoverPn <= maxPn && maxPn <= Double.MAX_VALUE) {
        "Invalid thrust limits: hover $hoverPn pN; maximum $maxPn pN"
    }
    require(dt > 0.0 && dt <= 0.5) { "Invalid observation interval: $dt s (maximum 0.5 s)" }
    require(state.settledSeconds >= 0.0 && state.settledSeconds <= 60.0) { "Invalid hold timer: ${state.settledSeconds} s" }
    require(state.integral >= -9.81 && state.integral <= 9.81) { "Invalid speed integral: ${state.integral}" }
    val horizontal = padGuidance(padOffset, positionVelocity)
    val attitude = attitudeCommand(orientation, worldAngularVelocity, horizontal.targetUp)
    val next =
        nextFlightState(
            state,
            height,
            verticalSpeed,
            positionVelocity,
            attitude.angularSpeed,
            climbHeight,
            holdSeconds,
            dt,
            horizontal.centered,
        )
    if (next.phase == FlightPhase.COMPLETE) {
        return FlightCommand(FlightState(next.phase, next.settledSeconds, 0.0), 0.0, 0.0, 0.0, 0.0)
    }
    val vertical =
        verticalCommand(next, height, verticalSpeed, climbHeight, hoverPn, maxPn, attitude.tilt, dt, horizontal.centered, profile)
    return FlightCommand(
        FlightState(next.phase, next.settledSeconds, vertical.integral),
        vertical.targetSpeed,
        vertical.thrustPn,
        attitude.vectorX,
        attitude.vectorY,
    )
}
