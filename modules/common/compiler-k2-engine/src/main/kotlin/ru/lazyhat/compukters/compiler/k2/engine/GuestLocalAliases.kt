/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.impl.IrCompositeImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrGetValueImpl
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

/** Fold immutable copies before the object, list and map passes inspect their receivers.
 * A receiver is not itself proof of safety: each consumer still checks the actual operations. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal object GuestLocalAliases {
    private const val MAX_FORWARDING_CALLS = 4
    private const val MAX_FORWARDING_STATEMENTS = 8

    private class Group(
        val root: IrVariable,
    ) {
        val aliases = mutableListOf<IrValueSymbol>()
        var reads = 0
        var matched = 0
        var forwardedCalls = 0L
    }

    /** A disappearing initializer must evaluate to a single local read. Check the entire
     * path, including every argument and statement, before registering it as a copy. */
    private class ForwardingProof(
        private val files: Set<IrFile>,
    ) {
        var calls = 0
            private set

        fun source(expression: IrExpression): IrGetValue? {
            if (expression is IrGetValue) return expression
            if (expression !is IrCall || calls >= MAX_FORWARDING_CALLS) return null
            calls++
            val target = expression.symbol.owner
            val parameter = target.parameters.singleOrNull() ?: return null
            val argument = expression.arguments.singleOrNull() ?: return null
            if (target.parent !in files || target.origin != IrDeclarationOrigin.DEFINED || target.modality != Modality.FINAL ||
                target.isInline || target.isSuspend || target.typeParameters.isNotEmpty() ||
                parameter.kind != IrParameterKind.Regular || parameter.defaultValue != null || parameter.varargElementType != null ||
                parameter.type.isNullable() || parameter.type != target.returnType ||
                expression.type != parameter.type || argument.type != parameter.type
            ) {
                return null
            }
            val statements = (target.body as? IrBlockBody)?.statements ?: return null
            val result = statements.lastOrNull() as? IrReturn ?: return null
            if (result.returnTargetSymbol != target.symbol || statements.size > MAX_FORWARDING_STATEMENTS) return null
            var value: IrValueSymbol = parameter.symbol
            for (index in 0 until statements.lastIndex) {
                val local = statements[index] as? IrVariable ?: return null
                if (local.isVar || local.type != parameter.type || local.origin != IrDeclarationOrigin.DEFINED) return null
                if (source(local.initializer ?: return null)?.symbol != value) return null
                value = local.symbol
            }
            if (source(result.value)?.symbol != value) return null
            return source(argument)
        }
    }

    private class Analysis(
        private val files: Set<IrFile>,
        private val arguments: Set<IrVariable>,
        private val fieldSlots: Set<IrVariable>,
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
            val local = declaration.origin == IrDeclarationOrigin.DEFINED || declaration in fieldSlots
            if (!local && declaration !in arguments) {
                // A compound property assignment can copy its receiver. Only follow
                // project constructors here. Library temporaries can have other
                // uses that would block folding unrelated collection aliases.
                if (declaration.origin != IrDeclarationOrigin.IR_TEMPORARY_VARIABLE || source !is IrGetValue) return
                val call = owners[source.symbol]?.root?.initializer as? IrConstructorCall ?: return
                val owner = call.symbol.owner.parent as? IrClass ?: return
                if (owner.parent !in files) return
            }
            val proof = if (source is IrCall) ForwardingProof(files) else null
            val read = source as? IrGetValue ?: proof?.source(source)
            if (read != null) {
                val group = matchLocalRead(read) ?: return
                group.forwardedCalls += proof?.calls ?: 0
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
        fieldSlots: Set<IrVariable> = emptySet(),
    ) {
        val analysis = Analysis(files.toSet(), inlineCopies, fieldSlots, session)
        files.forEach { it.accept(analysis, null) }
        val roots = mutableMapOf<IrValueSymbol, IrValueSymbol>()
        for (group in analysis.groups) {
            if (group.aliases.isEmpty() || group.reads != group.matched) continue
            if (!budget.reserve(group.forwardedCalls + group.aliases.size + group.reads)) continue
            for (alias in group.aliases) roots[alias] = group.root.symbol
        }
        if (roots.isEmpty()) return
        val rewrite =
            object : IrElementTransformerVoid() {
                override fun visitVariable(declaration: IrVariable): IrStatement {
                    if (declaration.symbol !in roots) return super.visitVariable(declaration)
                    // The initializer only forwards a local reference. The original constructor remains in place.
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
