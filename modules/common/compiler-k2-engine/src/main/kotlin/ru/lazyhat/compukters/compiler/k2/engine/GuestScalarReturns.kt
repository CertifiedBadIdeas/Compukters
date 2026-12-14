/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionReference
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrReturnableBlock
import org.jetbrains.kotlin.ir.expressions.IrRichFunctionReference
import org.jetbrains.kotlin.ir.expressions.IrTry
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

/**
 * Prove the entire return path before emitting anything. Only direct scalar values and
 * literal null can end the path. Forwarding an existing nullable reference keeps its box.
 */
internal class GuestScalarReturns(
    private val type: IrType,
    private val resolve: (IrCall) -> GuestFunctionInstance?,
) {
    class Plan(
        val instance: GuestFunctionInstance,
        val forwarded: MutableMap<IrCall, Plan> = mutableMapOf(),
    )

    private companion object {
        const val MAX_DEPTH = 4
        const val MAX_NODES = 256
    }

    private var nodes = 0L
    private var hasScalar = false

    fun plan(
        call: IrCall,
        budget: GuestIrOptimizations.ExpansionBudget,
    ): Plan? {
        val plan = producer(call, 0) ?: return null
        return plan.takeIf { hasScalar && budget.reserve(nodes) }
    }

    private fun producer(
        call: IrCall,
        depth: Int,
    ): Plan? {
        if (depth >= MAX_DEPTH || call.superQualifierSymbol != null || call.arguments.any { it == null }) return null
        val instance = resolve(call) ?: return null
        val function = instance.concreteDeclaration
        val body = function.body as? IrBlockBody ?: return null
        if ((function.parent !is IrFile && function.parent !is IrClass) ||
            function.isSuspend || function.isInline || function.isFakeOverride ||
            !function.returnType.isNullable() || function.returnType.makeNotNull() != type ||
            function.parameters.size != call.arguments.size ||
            function.parameters.any { it.defaultValue != null || it.varargElementType != null }
        ) {
            return null
        }
        nodes += 16L + function.parameters.size * 8L
        val plan = Plan(instance)
        var valid = true
        val returns = mutableListOf<IrExpression>()
        val visitor =
            object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) {
                    if (!valid) return
                    if (++nodes > MAX_NODES || element is IrFunction || element is IrClass || element is IrTry ||
                        element is IrFunctionReference || element is IrRichFunctionReference || element is IrReturnableBlock
                    ) {
                        valid = false
                        return
                    }
                    if (element is IrReturn) {
                        if (element.returnTargetSymbol != function.symbol) valid = false
                        returns += element.value
                    }
                    element.acceptChildren(this, null)
                }
            }
        body.accept(visitor, null)
        if (!valid || returns.isEmpty()) return null

        fun accepts(value: IrExpression): Boolean =
            when {
                value.type == type -> {
                    hasScalar = true
                    true
                }

                value is IrConst -> {
                    value.value == null
                }

                value is IrBlock -> {
                    (value.statements.lastOrNull() as? IrExpression)?.let(::accepts) == true
                }

                value is IrWhen -> {
                    (value.branches.lastOrNull()?.condition as? IrConst)?.value == true &&
                        value.branches.all { accepts(it.result) }
                }

                value is IrCall -> {
                    producer(value, depth + 1)?.also { plan.forwarded[value] = it } != null
                }

                else -> {
                    false
                }
            }

        return plan.takeIf { returns.all(::accepts) }
    }
}
