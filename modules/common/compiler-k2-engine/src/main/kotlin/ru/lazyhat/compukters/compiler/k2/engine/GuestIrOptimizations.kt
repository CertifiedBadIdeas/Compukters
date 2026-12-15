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
        session: CompilationSession,
    ) {
        val budget = ExpansionBudget(maximumExpansionNodes)
        GuestStableLocals.lower(files)
        GuestSmallFunctionInlining.lower(files, pluginContext, budget)
        if (maximumExpansionNodes > 0) session.localVersions.lower(files, budget)
        GuestConcreteReceivers.lower(files, budget, session.localVersions)
        val copies = if (maximumExpansionNodes > 0) GuestCallEscape.lower(files, pluginContext, budget, session) else emptySet()
        if (copies.isNotEmpty()) session.localVersions.refreshCopies(files)
        GuestLocalAliases.lower(files, pluginContext.irBuiltIns.unitType, budget, copies, session)
        GuestScalarReplacement.lower(files, pluginContext.irBuiltIns.unitType, budget, session)
        GuestScalarLists.lower(files, pluginContext, budget)
        session.expansionBudget = budget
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
