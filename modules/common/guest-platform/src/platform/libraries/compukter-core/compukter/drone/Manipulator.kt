/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package compukter.drone

import compukter.concurrent.Tasks
import compukter.peripheral.Side

public enum class ArmError { UNAVAILABLE, UNLOADED, OUT_OF_WORLD, DENIED, NO_TARGET, NO_ACTION, BUSY, EMPTY }

public value class ArmResult internal constructor(public val error: ArmError?) {
    public val isSuccess: Boolean get() = error == null
    public val isFailure: Boolean get() = error != null

    public fun getOrThrow() {
        val reason = error
        if (reason != null) throw IllegalStateException("Manipulator action failed: $reason")
    }

    public fun onFailure(handler: (ArmError) -> Unit): ArmResult {
        val reason = error
        if (reason != null) handler(reason)
        return this
    }
}

public object Manipulator {
    public val currentOrNull: Arm?
        get() = if (ArmBindings.probe() == 0) Arm() else null
    public val current: Arm
        get() = currentOrNull ?: throw IllegalStateException("No manipulator installed")
}

/** Each handle starts empty-handed. Selecting a slot never takes the item out of cargo. */
public class Arm internal constructor() {
    private var slot: Int = 0

    public fun select(slot: Int) {
        require(slot in 1..16)
        this.slot = slot
    }

    public fun emptyHand() {
        slot = 0
    }

    /** Release the arm for another process. All handles in this process share the claim. */
    public fun release(): ArmResult = result(ArmBindings.release())

    public fun attack(side: Side): ArmResult = click(1, side, -1, false)

    public fun use(side: Side): ArmResult = use(side, false)

    public fun use(side: Side, sneaking: Boolean): ArmResult = click(2, side, -1, sneaking)

    public fun use(side: Side, face: Side): ArmResult = use(side, face, false)

    public fun use(side: Side, face: Side, sneaking: Boolean): ArmResult = click(2, side, face.index, sneaking)

    private fun click(action: Int, side: Side, face: Int, sneaking: Boolean): ArmResult {
        val status = ArmBindings.click(action, side.index, face, slot, if (sneaking) 1 else 0)
        if (status != 7) Tasks.sleepTicks(1)
        return result(status)
    }

    private fun result(status: Int): ArmResult {
        val error = when (status) {
            0 -> null
            1 -> ArmError.UNAVAILABLE
            2 -> ArmError.UNLOADED
            3 -> ArmError.OUT_OF_WORLD
            4 -> ArmError.DENIED
            5 -> ArmError.NO_TARGET
            6 -> ArmError.NO_ACTION
            7 -> ArmError.BUSY
            else -> ArmError.EMPTY
        }
        return ArmResult(error)
    }
}

private object ArmBindings {
    external fun probe(): Int
    external fun release(): Int
    external fun click(action: Int, side: Int, face: Int, slot: Int, sneaking: Int): Int
}
