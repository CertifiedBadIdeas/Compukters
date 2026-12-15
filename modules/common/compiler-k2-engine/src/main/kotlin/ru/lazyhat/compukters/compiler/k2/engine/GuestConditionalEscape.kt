/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrBranch
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

/** Only split a local at a decision in its own statement list. In particular,
 * a loop cannot visit the decision twice for the same allocation. */
internal abstract class GuestConditionalEscape : IrVisitorVoid() {
    class Path(
        val choice: IrWhen,
        val branch: IrBranch,
    )

    class Plan(
        val escape: Path?,
    )

    private val scopes = mutableMapOf<IrElement, IrElement>()
    private val active = mutableMapOf<IrElement, Path>()

    private fun index(
        scope: IrElement,
        statements: List<IrStatement>,
    ) {
        for (statement in statements) {
            val value =
                when (statement) {
                    is IrVariable -> {
                        scopes[statement] = scope
                        statement.initializer
                    }

                    is IrReturn -> {
                        statement.value
                    }

                    else -> {
                        statement
                    }
                }
            if (value is IrWhen) scopes[value] = scope
        }
    }

    override fun visitBlockBody(body: IrBlockBody) {
        index(body, body.statements)
        super.visitBlockBody(body)
    }

    override fun visitContainerExpression(expression: IrContainerExpression) {
        index(expression, expression.statements)
        super.visitContainerExpression(expression)
    }

    override fun visitWhen(expression: IrWhen) {
        val scope = scopes[expression] ?: return super.visitWhen(expression)
        for (branch in expression.branches) {
            branch.condition.accept(this, null)
            active[scope] = Path(expression, branch)
            branch.result.accept(this, null)
            active.remove(scope)
        }
    }

    protected fun path(local: IrVariable): Path? = scopes[local]?.let(active::get)

    class Uses {
        private val reads = linkedMapOf<IrGetValue, Path?>()
        private val scalar = mutableSetOf<IrGetValue>()
        private var last: Path? = null
        private var captured = false

        fun read(
            expression: IrGetValue,
            path: Path?,
            sameFunction: Boolean,
        ) {
            reads[expression] = path
            last = path
            if (!sameFunction) captured = true
        }

        fun handled(receiver: IrGetValue) {
            scalar += receiver
        }

        // All remaining uses must be in a single arm. In particular no
        // scalar read may observe stale slots after the arms rejoin.
        fun plan(): Plan? {
            if (reads.isEmpty() || captured) return null
            var escape: Path? = null
            for ((read, path) in reads) {
                if (read in scalar) continue
                if (path == null || path.choice !== last?.choice || (escape != null && escape !== path)) return null
                escape = path
            }
            return Plan(escape)
        }

        fun inBranch(
            read: IrGetValue,
            path: Path,
        ): Boolean = reads[read] === path
    }
}
