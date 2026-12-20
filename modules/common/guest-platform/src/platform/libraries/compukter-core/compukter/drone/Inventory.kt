/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package compukter.drone

import compukter.peripheral.Side

public enum class TransferError { NO_CONTAINER, EMPTY, FULL, UNLOADED, UNAVAILABLE }

public value class TransferResult internal constructor(
    public val completed: Int,
    public val remaining: Int,
    public val error: TransferError?,
) {
    public val isSuccess: Boolean get() = error == null
    public val isFailure: Boolean get() = error != null

    public fun onFailure(handler: (TransferError) -> Unit): TransferResult {
        val reason = error
        if (reason != null) handler(reason)
        return this
    }

    public fun getOrThrow(): Int {
        val reason = error
        if (reason != null) throw IllegalStateException("Transferred $completed items: $reason")
        return completed
    }
}

public value class ItemInfo internal constructor(
    public val id: String,
    public val count: Int,
    private val tagIds: String,
) {
    public val tags: List<String> get() = if (tagIds == "") emptyList() else tagIds.split(',')

    public fun matches(selector: String): Boolean =
        if (selector.startsWith("#")) selector.removePrefix("#") in tags else selector == id
}

public object Inventory {
    public val currentOrNull: Cargo?
        get() = if (CargoBindings.count(0) == 16) Cargo(16) else null
    public val current: Cargo
        get() = currentOrNull ?: throw IllegalStateException("This computer has no cargo inventory")
}

public value class Cargo internal constructor(public val size: Int) {
    public fun count(slot: Int): Int {
        require(slot in 1..size)
        return CargoBindings.count(slot)
    }

    /** Registry name, or an empty string for an empty slot. */
    public fun item(slot: Int): String {
        require(slot in 1..size)
        return CargoBindings.item(slot)
    }

    public fun inspect(slot: Int): ItemInfo? {
        require(slot in 1..size)
        val snapshot = CargoBindings.inspect(slot)
        if (snapshot == "") return null
        val fields = snapshot.split('|')
        return ItemInfo(fields[0], fields[1].toInt(), fields[2])
    }

    public fun pull(side: Side, slot: Int, count: Int = 1): TransferResult = transfer(0, side, slot, count)
    public fun push(side: Side, slot: Int, count: Int = 1): TransferResult = transfer(1, side, slot, count)

    private fun transfer(mode: Int, side: Side, slot: Int, count: Int): TransferResult {
        require(slot in 1..size && count in 1..99)
        val result = CargoBindings.transfer(mode, side.index, slot, count)
        val moved = result % 100
        val reason = result / 100
        if (reason == 0) return TransferResult(moved, count - moved, null)
        val failure = when (reason) {
            1 -> TransferError.NO_CONTAINER
            2 -> TransferError.EMPTY
            3 -> TransferError.FULL
            4 -> TransferError.UNLOADED
            else -> TransferError.UNAVAILABLE
        }
        return TransferResult(moved, count - moved, failure)
    }
}

private object CargoBindings {
    external fun count(slot: Int): Int
    external fun inspect(slot: Int): String
    external fun item(slot: Int): String
    external fun transfer(mode: Int, side: Int, slot: Int, count: Int): Int
}
