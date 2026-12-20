/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package compukter.drone

import compukter.concurrent.Tasks
import compukter.peripheral.Side

public enum class ArmError { UNAVAILABLE, UNLOADED, OUT_OF_WORLD, DENIED, NO_TARGET, NO_ACTION, BUSY, EMPTY, INVALID_POLICY, INTERRUPTED, UNBREAKABLE }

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

public value class CollectResult internal constructor(public val count: Int, public val error: ArmError?) {
    public val isSuccess: Boolean get() = error == null
    public val isFailure: Boolean get() = error != null

    public fun getOrThrow(): Int {
        ArmResult(error).getOrThrow()
        return count
    }
}

/** Immutable process resource. Closing a policy invalidates every copy of its handle. */
public value class CollectPolicy internal constructor(internal val handle: Int) {
    public companion object {
        public val ALL: CollectPolicy = CollectPolicy(0)
        public val NONE: CollectPolicy = CollectPolicy(2147483647)

        public fun register(include: Set<String>? = null, exclude: Set<String>? = null): CollectPolicy {
            val encoded = StringBuilder()
            encoded.append(if (include == null) "*" else "+")
            if (include != null) {
                for (id in include) {
                    require(!id.contains('\n') && !id.contains('\r'))
                    encoded.append("\n+").append(id)
                }
            }
            if (exclude != null) {
                for (id in exclude) {
                    require(!id.contains('\n') && !id.contains('\r'))
                    encoded.append("\n-").append(id)
                }
            }
            val key = ArmBindings.register(encoded.toString())
            require(key != -1) { "Invalid collection policy" }
            check(key > 0) { "Collection policy limit reached" }
            return CollectPolicy(key)
        }
    }

    public fun close() {
        if (handle > 0 && handle != 2147483647) ArmBindings.closePolicy(handle)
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
    private var collection: CollectPolicy = CollectPolicy.ALL

    public fun withCollectPolicy(policy: CollectPolicy): Arm {
        val copy = Arm()
        copy.slot = slot
        copy.collection = policy
        return copy
    }

    public fun <T> withCollectPolicy(policy: CollectPolicy, block: Arm.() -> T): T = withCollectPolicy(policy).block()

    public fun collect(): CollectResult = collect(collection)

    public fun collect(policy: CollectPolicy): CollectResult = pickup(-1, policy)

    public fun collect(side: Side): CollectResult = collect(side, collection)

    public fun collect(side: Side, policy: CollectPolicy): CollectResult = pickup(side.index, policy)

    public fun mine(side: Side): ArmResult = mine(side, collection)

    public fun mine(side: Side, policy: CollectPolicy): ArmResult {
        val status = ArmBindings.mine(side.index, slot, policy.handle)
        if (status == 0) Tasks.sleepTicks(1)
        return result(status)
    }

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
}

internal fun pickup(side: Int, policy: CollectPolicy): CollectResult {
    val count = ArmBindings.collect(side, policy.handle)
    if (count != -7) Tasks.sleepTicks(1)
    if (count < 0) return CollectResult(0, result(-count).error)
    return CollectResult(count, null)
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
        8 -> ArmError.EMPTY
        9 -> ArmError.INVALID_POLICY
        10 -> ArmError.INTERRUPTED
        11 -> ArmError.UNBREAKABLE
        else -> throw IllegalStateException("Unknown arm result")
    }
    return ArmResult(error)
}

private object ArmBindings {
    external fun register(encoded: String): Int
    external fun closePolicy(handle: Int): Int
    external fun collect(side: Int, policy: Int): Int
    external fun mine(side: Int, slot: Int, policy: Int): Int
    external fun probe(): Int
    external fun release(): Int
    external fun click(action: Int, side: Int, face: Int, slot: Int, sneaking: Int): Int
}
