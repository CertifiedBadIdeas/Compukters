/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package compukter.drone

import compukter.concurrent.Tasks

public enum class MoveResult { SUCCESS, BLOCKED, OCCUPIED, UNLOADED, OUT_OF_WORLD, ATTACHED, UNAVAILABLE }

/** Relative movement of this computer. Each successful command takes one grid step or a quarter turn. */
public object Drone {
    public fun current(): DroneController {
        val status = Drive.command(0)
        if (status != 0) throw IllegalStateException("This computer has no drone drive")
        return DroneController(0)
    }
}

public value class DroneController internal constructor(private val index: Int) {
    public fun forward(): MoveResult = move(1)
    public fun back(): MoveResult = move(2)
    public fun left(): MoveResult = move(3)
    public fun right(): MoveResult = move(4)
    public fun up(): MoveResult = move(5)
    public fun down(): MoveResult = move(6)
    public fun turnLeft(): MoveResult = move(7)
    public fun turnRight(): MoveResult = move(8)

    private fun move(action: Int): MoveResult {
        if (index != 0) return MoveResult.UNAVAILABLE
        val result = Drive.command(action)
        if (result == 0) Tasks.sleepTicks(4)
        return when (result) {
            0 -> MoveResult.SUCCESS
            1 -> MoveResult.BLOCKED
            2 -> MoveResult.OCCUPIED
            3 -> MoveResult.UNLOADED
            4 -> MoveResult.OUT_OF_WORLD
            5 -> MoveResult.ATTACHED
            else -> MoveResult.UNAVAILABLE
        }
    }
}

private object Drive {
    external fun command(action: Int): Int
}
