/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.impl.IrCompositeImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrGetValueImpl
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

/** Fold immutable copies before the object, list and map passes inspect their receivers.
 * A receiver is not itself proof of safety: each consumer still checks the actual operations. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal object GuestLocalAliases {
    private class Group(
        val root: IrVariable,
    ) {
        val aliases = mutableListOf<IrValueSymbol>()
        var reads = 0
        var matched = 0
    }

    private class Analysis(
        private val arguments: Set<IrVariable>,
        private val session: CompilationSession,
    ) : IrVisitorVoid() {
        val groups = mutableListOf<Group>()
        private val owners = mutableMapOf<IrValueSymbol, Group>()
        private var function: IrFunction? = null

        override fun visitElement(element: IrElement) = element.acceptChildren(this, null)

        override fun visitFunction(declaration: IrFunction) {
            val previous = function
            function = declaration
            super.visitFunction(declaration)
            function = previous
        }

        override fun visitClass(declaration: IrClass) {
            val previous = function
            function = null
            super.visitClass(declaration)
            function = previous
        }

        override fun visitVariable(declaration: IrVariable) {
            super.visitVariable(declaration)
            val source = declaration.initializer ?: return
            if (declaration.isVar || declaration.parent !== function || declaration.type != source.type) return
            val local = declaration.origin == IrDeclarationOrigin.DEFINED
            if (source is IrGetValue) {
                if (!local && declaration !in arguments) return
                val group = matchLocalRead(source) ?: return
                group.aliases += declaration.symbol
                owners[declaration.symbol] = group
            } else if (local && (source is IrConstructorCall || (source is IrCall && compilerSourceDependencies(source).isNotEmpty()))) {
                val group = Group(declaration)
                groups += group
                owners[declaration.symbol] = group
            }
        }

        private fun matchLocalRead(read: IrGetValue): Group? {
            val group = owners[read.symbol] ?: return null
            if (group.root.parent !== function || group.root.type != read.type) return null
            if (read.symbol != group.root.symbol) group.matched++
            return group
        }

        override fun visitCall(expression: IrCall) {
            (expression.dispatchReceiver as? IrGetValue)?.let(::matchLocalRead)
            GuestCallEscape.stableListArgument(expression, session)?.let(::matchLocalRead)
            super.visitCall(expression)
        }

        override fun visitGetValue(expression: IrGetValue) {
            val group = owners[expression.symbol] ?: return
            // Only copies disappear. Every use of the root remains visible to escape analysis,
            // including arguments, captures and writes emitted by inline library operations.
            if (expression.symbol != group.root.symbol) group.reads++
        }
    }

    fun lower(
        files: List<IrFile>,
        unitType: IrType,
        budget: GuestIrOptimizations.ExpansionBudget,
        inlineCopies: Set<IrVariable>,
        session: CompilationSession,
    ) {
        val analysis = Analysis(inlineCopies, session)
        files.forEach { it.accept(analysis, null) }
        val roots = mutableMapOf<IrValueSymbol, IrValueSymbol>()
        for (group in analysis.groups) {
            if (group.aliases.isEmpty() || group.reads != group.matched) continue
            if (!budget.reserve(group.aliases.size.toLong() + group.reads)) continue
            for (alias in group.aliases) roots[alias] = group.root.symbol
        }
        if (roots.isEmpty()) return
        val rewrite =
            object : IrElementTransformerVoid() {
                override fun visitVariable(declaration: IrVariable): IrStatement {
                    if (declaration.symbol !in roots) return super.visitVariable(declaration)
                    // Only a bare local read disappears. The original constructor remains in place.
                    return IrCompositeImpl(declaration.startOffset, declaration.endOffset, unitType)
                }

                override fun visitGetValue(expression: IrGetValue): IrExpression {
                    val root = roots[expression.symbol] ?: return expression
                    return IrGetValueImpl(expression.startOffset, expression.endOffset, root, expression.origin)
                }
            }
        files.forEach { it.transformChildren(rewrite, null) }
    }
}
