/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package compukter.drone

import compukter.concurrent.Tasks

public enum class MoveError { BLOCKED, OCCUPIED, UNLOADED, OUT_OF_WORLD, ATTACHED, UNAVAILABLE }

public value class MoveResult internal constructor(
    public val completed: Int,
    public val remaining: Int,
    public val error: MoveError?,
) {
    public val isSuccess: Boolean get() = error == null
    public val isFailure: Boolean get() = error != null

    public fun onFailure(handler: (MoveError) -> Unit): MoveResult {
        val reason = error
        if (reason != null) handler(reason)
        return this
    }

    public fun getOrThrow(): Int {
        val reason = error
        if (reason != null) throw IllegalStateException("Movement failed after $completed steps: $reason")
        return completed
    }
}

public object Drone {
    public val currentOrNull: DroneController?
        get() = if (Drive.command(0) == 0) DroneController(0) else null
    public val current: DroneController
        get() = currentOrNull ?: throw IllegalStateException("This computer has no drone drive")
}

public value class DroneController internal constructor(private val index: Int) {
    public fun forward(steps: Int = 1): MoveResult = move(1, steps)
    public fun back(steps: Int = 1): MoveResult = move(2, steps)
    public fun left(steps: Int = 1): MoveResult = move(3, steps)
    public fun right(steps: Int = 1): MoveResult = move(4, steps)
    public fun up(steps: Int = 1): MoveResult = move(5, steps)
    public fun down(steps: Int = 1): MoveResult = move(6, steps)
    public fun turnLeft(steps: Int = 1): MoveResult = move(7, steps)
    public fun turnRight(steps: Int = 1): MoveResult = move(8, steps)

    private fun move(action: Int, steps: Int): MoveResult {
        require(steps >= 0)
        var done = 0
        while (done < steps) {
            val result = Drive.command(action)
            if (result != 0) {
                val reason = when (result) {
                    1 -> MoveError.BLOCKED
                    2 -> MoveError.OCCUPIED
                    3 -> MoveError.UNLOADED
                    4 -> MoveError.OUT_OF_WORLD
                    5 -> MoveError.ATTACHED
                    else -> MoveError.UNAVAILABLE
                }
                return MoveResult(done, steps - done, reason)
            }
            done++
            Tasks.sleepTicks(4)
        }
        return MoveResult(done, 0, null)
    }
}

private object Drive {
    external fun command(action: Int): Int
}
