/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.ir.declarations.IrFile

/** Optional project passes run in order after mandatory inline normalization and before layout. */
internal object GuestIrOptimizations {
    fun lower(
        files: List<IrFile>,
        pluginContext: IrPluginContext,
        maximumExpansionNodes: Long,
    ) {
        val budget = ExpansionBudget(maximumExpansionNodes)
        GuestSmallFunctionInlining.lower(files, pluginContext, budget)
        GuestConcreteReceivers.lower(files, budget)
        GuestLocalAliases.lower(files, pluginContext.irBuiltIns.unitType, budget)
        GuestScalarReplacement.lower(files, pluginContext.irBuiltIns.unitType, budget)
        GuestScalarLists.lower(files, pluginContext, budget)
    }

    class ExpansionBudget(
        maximumNodes: Long,
    ) {
        private var remaining = maximumNodes.coerceAtLeast(0)

        fun reserve(
            nodes: Long,
            copies: Long = 1,
        ): Boolean {
            require(nodes > 0 && copies > 0)
            if (copies > remaining / nodes) return false
            remaining -= nodes * copies
            return true
        }
    }
}
