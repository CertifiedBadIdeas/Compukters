/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package compukter.drone

import compukter.peripheral.Peripheral
import compukter.peripheral.TypedPeripheralProvider

/** A snapshot of all 18 slots and the shared exit. Slots are numbered from 1. */
public class DockStatus internal constructor(
    private val dock: DroneDock,
    private val fields: List<String>,
) {
    public val size: Int get() = 18
    public val outsideId: String? get() = if (fields[18] == "") null else fields[18]
    public val exitClear: Boolean get() = fields[19] == "1"

    /** Select a slot from this snapshot without reading the dock again. */
    public operator fun get(slot: Int): DockSlot = DockSlot(dock, slot, idAt(slot))

    /** The full computer UUID occupying this slot, or null if empty. */
    public fun idAt(slot: Int): String? {
        require(slot in 1..size)
        val id = fields[slot - 1]
        return if (id == "") null else id
    }
}

public enum class DockError { EMPTY, FULL, BLOCKED, NO_DRONE, WRONG_DRONE, ATTACHED, BUSY, UNAVAILABLE, EXISTS, NOT_READY, NO_PROGRAM, START_FAILED, INVALID_ARGUMENT }

public value class DockResult internal constructor(public val error: DockError?) {
    public val isSuccess: Boolean get() = error == null
    public val isFailure: Boolean get() = error != null

    public fun getOrThrow() {
        val reason = error
        if (reason != null) throw IllegalStateException("Drone dock: ${reason.name}")
    }
}

/** The outcome of launch followed by installation. A failed installation leaves the drone outside. */
public class DockLaunch internal constructor(
    public val launched: Boolean,
    public val error: DockError?,
) {
    public val isSuccess: Boolean get() = error == null
    public val isFailure: Boolean get() = error != null

    public fun getOrThrow() {
        val reason = error ?: return
        val stage = if (launched) "Drone released, deployment failed" else "Launch failed"
        throw IllegalStateException("$stage: ${reason.name}")
    }
}

/** One slot at the time of inspection. Read dock[number] again to refresh it. */
public class DockSlot internal constructor(
    private val dock: DroneDock,
    public val number: Int,
    public val droneId: String?,
) {
    public val isEmpty: Boolean get() = droneId == null

    /** Release only if this exact drone is still in this slot. */
    public fun launch(): DockResult {
        val id = droneId ?: return DockResult(DockError.EMPTY)
        return dock.launchAt(number, id)
    }

    /** Release and install in sequence. Check launched before deciding how to recover from a failure. */
    public fun launch(program: String, arguments: String): DockLaunch {
        val id = droneId ?: return DockLaunch(false, DockError.EMPTY)
        if (!validCommand(program, arguments)) return DockLaunch(false, DockError.INVALID_ARGUMENT)
        val result = dock.launchAt(number, id)
        if (result.isFailure) return DockLaunch(false, result.error)
        return DockLaunch(true, dock.deploy(id, program, arguments).error)
    }

    public fun launch(program: String): DockLaunch = launch(program, "")
}

/** A stationary dock with one shared exit. The controller owns the dock handle. The drone navigates to the cell above it. */
public value class DroneDock internal constructor(private val handle: Int) : Peripheral {
    public companion object : TypedPeripheralProvider<DroneDock>("compukter:drone_dock") {
        override fun wrap(handle: Int): DroneDock = DroneDock(handle)
    }

    public fun status(): DockStatus = DockStatus(this, DockBindings.status(handle).split('|'))

    /** Read one slot. Use status()[slot] to inspect several slots in a single snapshot. */
    public operator fun get(slot: Int): DockSlot = status()[slot]

    internal fun launchAt(slot: Int, expectedId: String): DockResult =
        dockResult(DockBindings.launchAt(handle, expectedId, slot))

    /** Release only the selected slot. Empty slots never fall back to another drone. */
    public fun launch(slot: Int): DockResult = this[slot].launch()

    public fun launch(slot: Int, program: String): DockLaunch = this[slot].launch(program)

    public fun launch(slot: Int, program: String, arguments: String): DockLaunch = this[slot].launch(program, arguments)

    /** Release the stored drone if its ID still matches and the exit is clear. */
    public fun launch(expectedId: String): DockResult = dockResult(DockBindings.launch(handle, expectedId))

    private fun firstOccupied(): DockSlot? {
        val state = status()
        for (slot in 1..state.size) {
            val entry = state[slot]
            if (!entry.isEmpty) return entry
        }
        return null
    }

    /** Choose the first occupied slot in ascending order. */
    public fun launch(): DockResult {
        val slot = firstOccupied() ?: return DockResult(DockError.EMPTY)
        return slot.launch()
    }

    /** Launch the first occupied slot and install a program. Use "" for no arguments. */
    public fun launch(program: String, arguments: String): DockLaunch {
        val slot = firstOccupied() ?: return DockLaunch(false, DockError.EMPTY)
        return slot.launch(program, arguments)
    }

    /** Shut down and store the drone directly above this dock. Launch boots a fresh session. */
    public fun recover(expectedId: String): DockResult = dockResult(DockBindings.recover(handle, expectedId))

    public fun recover(): DockResult {
        return recover(status().outsideId ?: return DockResult(DockError.NO_DRONE))
    }

    /**
     * Copy /home/[program] from this controller and start it on the drone just launched here.
     * Waits for the shell. Never replaces a file or deploys to a visiting drone.
     * The executable must be at most 2 MiB. Arguments are at most 384 ASCII letters, digits,
     * spaces or characters from _.:-. Success means the shell accepted the command.
     */
    public fun deploy(expectedId: String, program: String, arguments: String): DockResult =
        if (validCommand(program, arguments)) dockResult(DockBindings.deploy(handle, expectedId, program, arguments))
        else DockResult(DockError.INVALID_ARGUMENT)

    public fun deploy(expectedId: String, program: String): DockResult = deploy(expectedId, program, "")

    public fun close() {
        DockBindings.close(handle)
    }
}

// Catch mistakes before launch moves a drone. The host checks these limits independently.
private fun validCommand(program: String, arguments: String): Boolean {
    if (program.length !in 1..63 || arguments.length > 384) return false
    for (i in 0 until program.length) {
        val c = program[i]
        if (!wordChar(c) && (i == 0 || (c != '.' && c != '-'))) return false
    }
    for (i in 0 until arguments.length) {
        val c = arguments[i]
        if (!wordChar(c) && c != ' ' && c != '.' && c != ':' && c != '-') return false
    }
    return true
}

private fun wordChar(c: Char): Boolean = c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z' || c == '_'

private fun dockResult(code: Int): DockResult = DockResult(when (code) {
    0 -> null
    1 -> DockError.EMPTY
    2 -> DockError.FULL
    3 -> DockError.BLOCKED
    4 -> DockError.NO_DRONE
    5 -> DockError.WRONG_DRONE
    6 -> DockError.ATTACHED
    7 -> DockError.BUSY
    9 -> DockError.EXISTS
    10 -> DockError.NOT_READY
    11 -> DockError.NO_PROGRAM
    12 -> DockError.START_FAILED
    else -> DockError.UNAVAILABLE
})

private object DockBindings {
    external fun status(handle: Int): String
    external fun launch(handle: Int, id: String): Int
    external fun launchAt(handle: Int, id: String, slot: Int): Int
    external fun recover(handle: Int, id: String): Int
    external fun close(handle: Int)
    external fun deploy(handle: Int, id: String, program: String, arguments: String): Int
}
