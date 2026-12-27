/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

// A single server-owned balance follows the cargo through housing transfers.
// Bound both saved data and the number of orbs released on destruction.
class DroneExperience internal constructor(
    private val changed: () -> Unit,
) {
    var points = 0
        private set

    internal fun load(saved: Int) {
        points = saved.coerceIn(0, CAPACITY)
    }

    /** Return the part that must still drop in the world. */
    fun deposit(amount: Int): Int {
        require(amount >= 0)
        val accepted = minOf(amount, CAPACITY - points)
        if (accepted > 0) {
            points += accepted
            changed()
        }
        return amount - accepted
    }

    fun withdraw(limit: Int): Int {
        require(limit >= 0)
        val taken = minOf(limit, points)
        if (taken > 0) {
            points -= taken
            changed()
        }
        return taken
    }

    internal companion object {
        const val KEY = "droneExperience"
        const val CAPACITY = 100_000
    }
}
