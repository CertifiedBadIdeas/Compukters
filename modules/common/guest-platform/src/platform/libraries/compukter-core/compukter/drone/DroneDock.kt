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
    private val fields: List<String>,
) {
    public val size: Int get() = 18
    public val outsideId: String? get() = if (fields[18] == "") null else fields[18]
    public val exitClear: Boolean get() = fields[19] == "1"

    /** The full computer UUID occupying this slot, or null if empty. */
    public fun idAt(slot: Int): String? {
        require(slot in 1..size)
        val id = fields[slot - 1]
        return if (id == "") null else id
    }
}

public enum class DockError { EMPTY, FULL, BLOCKED, NO_DRONE, WRONG_DRONE, ATTACHED, BUSY, UNAVAILABLE }

public value class DockResult internal constructor(public val error: DockError?) {
    public val isSuccess: Boolean get() = error == null
    public val isFailure: Boolean get() = error != null

    public fun getOrThrow() {
        val reason = error
        if (reason != null) throw IllegalStateException("Drone dock: $reason")
    }
}

/** A stationary dock with one shared exit. The controller owns the dock handle. The drone navigates to the cell above it. */
public value class DroneDock internal constructor(private val handle: Int) : Peripheral {
    public companion object : TypedPeripheralProvider<DroneDock>("compukter:drone_dock") {
        override fun wrap(handle: Int): DroneDock = DroneDock(handle)
    }

    public fun status(): DockStatus = DockStatus(DockBindings.status(handle).split('|'))

    /** Release the stored drone if its ID still matches and the exit is clear. */
    public fun launch(expectedId: String): DockResult = dockResult(DockBindings.launch(handle, expectedId))

    /** Release the first occupied slot. Pass an ID instead to select a specific drone. */
    public fun launch(): DockResult {
        val state = status()
        for (slot in 1..state.size) {
            val id = state.idAt(slot)
            if (id != null) return launch(id)
        }
        return DockResult(DockError.EMPTY)
    }

    /** Hibernate the drone directly above this dock. This does not command a flight home. */
    public fun recover(expectedId: String): DockResult = dockResult(DockBindings.recover(handle, expectedId))

    public fun recover(): DockResult {
        return recover(status().outsideId ?: return DockResult(DockError.NO_DRONE))
    }

    public fun close() {
        DockBindings.close(handle)
    }
}

private fun dockResult(code: Int): DockResult = DockResult(when (code) {
    0 -> null
    1 -> DockError.EMPTY
    2 -> DockError.FULL
    3 -> DockError.BLOCKED
    4 -> DockError.NO_DRONE
    5 -> DockError.WRONG_DRONE
    6 -> DockError.ATTACHED
    7 -> DockError.BUSY
    else -> DockError.UNAVAILABLE
})

private object DockBindings {
    external fun status(handle: Int): String
    external fun launch(handle: Int, id: String): Int
    external fun recover(handle: Int, id: String): Int
    external fun close(handle: Int)
}
