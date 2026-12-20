/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package compukter.drone

import compukter.concurrent.Tasks
import compukter.peripheral.Side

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
    public fun detect(side: Side): Boolean = checkedProbe(Probe.detect(side.index)) != ""

    public fun inspect(side: Side): BlockInfo? {
        val snapshot = checkedProbe(Probe.inspect(side.index))
        if (snapshot == "") return null
        val fields = snapshot.split('|')
        return BlockInfo(fields[0], fields[1].toInt() / 1000.0f, fields[2] == "true", fields[3], fields[4])
    }

    private fun checkedProbe(value: String): String {
        if (value.startsWith("!")) throw IllegalStateException("Cannot inspect block: $value")
        return value
    }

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

public value class BlockInfo internal constructor(
    public val id: String,
    public val hardness: Float,
    public val requiresCorrectToolForDrops: Boolean,
    private val states: String,
    private val tagIds: String,
) {
    public val properties: List<String> get() = if (states == "") emptyList() else states.split(',')
    public val tags: List<String> get() = if (tagIds == "") emptyList() else tagIds.split(',')

    public fun matches(selector: String): Boolean =
        if (selector.startsWith("#")) selector.removePrefix("#") in tags else selector == id

    public fun property(name: String): String? {
        for (entry in properties) {
            if (entry.substringBefore('=') == name) return entry.substringAfter('=')
        }
        return null
    }
}

private object Probe {
    external fun detect(side: Int): String
    external fun inspect(side: Int): String
}
