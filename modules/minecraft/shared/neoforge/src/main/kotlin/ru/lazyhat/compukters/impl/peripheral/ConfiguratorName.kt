/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import ru.lazyhat.compukters.minecraft.peripheral.PeripheralConfiguratorMode

private val namePattern = Regex("[a-z][a-z0-9_-]{0,31}")

internal enum class NameStatus {
    EMPTY,
    INVALID,
    CURRENT,
    CONFLICT,
    LIMIT,
    FREE,
    SAVING,
}

/** The name field, Save and Enter share the same decision across screen resizes. */
internal class ConfiguratorName(
    private val mode: PeripheralConfiguratorMode,
    configuredName: String,
    private val deviceNames: Set<String>,
    private val topologyLimitExceeded: Boolean,
) {
    private val current = configuredName.trim().lowercase()
    private val conflicts = mutableSetOf<String>()
    private var pending: String? = null
    var value = current
        private set

    val status: NameStatus
        get() =
            when {
                pending != null -> NameStatus.SAVING
                value.isEmpty() -> NameStatus.EMPTY
                !namePattern.matches(value) -> NameStatus.INVALID
                value == current -> NameStatus.CURRENT
                value in conflicts -> NameStatus.CONFLICT
                mode == PeripheralConfiguratorMode.INSPECT_NETWORK -> NameStatus.FREE
                topologyLimitExceeded -> NameStatus.LIMIT
                value in deviceNames -> NameStatus.CONFLICT
                else -> NameStatus.FREE
            }

    fun edit(input: String) {
        value = input.trim().lowercase()
    }

    fun beginSave(): String? {
        if (status != NameStatus.FREE) return null
        pending = value
        return value
    }

    fun failed(conflict: Boolean) {
        if (conflict) pending?.let(conflicts::add)
        pending = null
    }
}
