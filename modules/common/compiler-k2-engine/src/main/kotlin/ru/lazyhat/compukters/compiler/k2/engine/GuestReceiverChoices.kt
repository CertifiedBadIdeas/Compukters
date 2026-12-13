/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.isNothing
import org.jetbrains.kotlin.ir.types.isUnit
import org.jetbrains.kotlin.ir.util.deepCopyWithSymbols

/** Sink a single call into both arms before the receiver types merge. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class GuestReceiverChoices(
    private val budget: GuestIrOptimizations.ExpansionBudget,
) {
    private val uses = mutableMapOf<IrValueSymbol, Int>()
    private val containers = mutableListOf<MutableList<IrStatement>>()

    fun read(expression: IrGetValue) {
        if ((expression.symbol.owner as? IrVariable)?.initializer is IrWhen) {
            uses.merge(expression.symbol, 1, Int::plus)
        }
    }

    fun collect(statements: MutableList<IrStatement>) {
        if (statements.any { it is IrVariable && !it.isVar && it.initializer is IrWhen }) containers += statements
    }

    fun lower(canDispatch: (IrCall, IrExpression) -> Boolean) {
        for (statements in containers) {
            val removed = mutableSetOf<IrVariable>()
            for (index in 1 until statements.size) {
                val variable = statements[index - 1] as? IrVariable ?: continue
                if (variable.isVar || uses[variable.symbol] != 1) continue
                val choice = variable.initializer as? IrWhen ?: continue
                if (choice.branches.size != 2 || choice.type != variable.type) continue
                if ((choice.branches.last().condition as? IrConst)?.value != true) continue
                // No intervening evaluation, including another call's receiver or earlier arguments.
                val consumer = statements[index]
                val call =
                    when (consumer) {
                        is IrVariable -> consumer.initializer
                        is IrSetValue -> consumer.value
                        is IrReturn -> consumer.value
                        else -> null
                    } as? IrCall ?: continue
                if ((call.dispatchReceiver as? IrGetValue)?.symbol != variable.symbol ||
                    call.type.isUnit() || call.type.isNothing()
                ) {
                    continue
                }
                val size = copySize(call) ?: continue
                if (!choice.branches.all { it.result is IrGetValue && canDispatch(call, it.result) }) continue
                if (!budget.reserve(size)) continue

                // Only one branch runs. Keep the condition and each original receiver read in place.
                val duplicate = call.deepCopyWithSymbols()
                choice.branches.forEachIndexed { branchIndex, branch ->
                    val invocation = if (branchIndex == 0) call else duplicate
                    invocation.dispatchReceiver = branch.result
                    branch.result = invocation
                }
                choice.type = call.type
                when (consumer) {
                    is IrVariable -> consumer.initializer = choice
                    is IrSetValue -> consumer.value = choice
                    is IrReturn -> consumer.value = choice
                }
                removed += variable
            }
            if (removed.isNotEmpty()) statements.removeAll(removed)
        }
    }

    // Only copy small expression trees without declarations, control transfers or suspension.
    private fun copySize(call: IrCall): Long? {
        var nodes = 0L

        fun admissible(expression: IrExpression): Boolean {
            if (++nodes > 48) return false
            return when (expression) {
                is IrCall -> !expression.symbol.owner.isSuspend && expression.arguments.all { it != null && admissible(it) }
                is IrConst, is IrGetValue -> true
                else -> false
            }
        }
        return if (admissible(call)) nodes else null
    }
}
