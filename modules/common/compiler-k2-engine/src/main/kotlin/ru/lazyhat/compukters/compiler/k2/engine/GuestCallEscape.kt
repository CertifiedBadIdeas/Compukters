/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetObjectValue
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrInlinedFunctionBlock
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrReturnableBlock
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.symbols.IrFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrReturnTargetSymbol
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isUnit
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

/** Prove which calls can borrow a list without retaining it or changing its size.
 * Small helpers also expose their individual accesses to the caller's scalar passes. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal object GuestCallEscape {
    private const val LIST = "kotlin.collections.ArrayList"
    private const val MAX_NODES = 48
    private const val MAX_DEPTH = 4

    private val comparisons = setOf(IrStatementOrigin.LT, IrStatementOrigin.GT, IrStatementOrigin.LTEQ, IrStatementOrigin.GTEQ)

    private fun scalar(type: IrType) = !type.isNullable() && GuestPrimitive.scalar(type) != null

    private class Summary(
        val function: IrSimpleFunction,
        val index: Int,
    ) : IrVisitorVoid() {
        private val parameter = function.parameters[index]
        private val typeName =
            parameter.type.classOrNull
                ?.owner
                ?.fqNameWhenAvailable
                ?.asString()
        val list = typeName == LIST
        val map = typeName == "kotlin.collections.Map" || typeName == "kotlin.collections.MutableMap"
        private val borrowed = mutableSetOf<IrValueSymbol>(parameter.symbol)
        private var uses = 0
        private var matched = 0
        private var expandable = true
        private var nested = false
        var nodes = 0
            private set
        val dependencies = mutableSetOf<IrSimpleFunctionSymbol>()
        val safe get() = !nested && uses > 0 && matched == uses
        val small: Boolean
            get() {
                val statements = (function.body as IrBlockBody).statements
                // A short record helper can read, update and return several
                // fields. All uses must still pass the non-retention proof.
                val limit = if (list || map) 1 else 8
                return expandable && nodes <= MAX_NODES && statements.size in 1..limit
            }

        override fun visitElement(element: IrElement) {
            nodes++
            element.acceptChildren(this, null)
        }

        override fun visitFunction(declaration: IrFunction) {
            nested = true
        }

        override fun visitClass(declaration: IrClass) {
            nested = true
        }

        override fun visitVariable(declaration: IrVariable) {
            val read = declaration.initializer as? IrGetValue
            if (!list && !map && !declaration.isVar && read?.symbol in borrowed &&
                declaration.type == parameter.type && declaration.parent === function
            ) {
                // Compound assignments may introduce an immutable copy of the
                // receiver. Check every later use of that copy as well.
                borrowed += declaration.symbol
                matched++
            }
            super.visitVariable(declaration)
        }

        override fun visitGetValue(expression: IrGetValue) {
            if (expression.symbol in borrowed) uses++
            super.visitGetValue(expression)
        }

        override fun visitCall(expression: IrCall) {
            val target = expression.symbol.owner
            val receiver = expression.dispatchReceiver as? IrGetValue
            if (receiver != null && receiver.symbol in borrowed && receiver.type == parameter.type && allowedReceiver(target)) {
                matched++
            } else if (target.parent is IrFile && target.origin == IrDeclarationOrigin.DEFINED && !target.isExternal) {
                val index = expression.arguments.indexOfFirst { (it as? IrGetValue)?.symbol in borrowed }
                if (index >= 0 && target.parameters.getOrNull(index)?.type == parameter.type) {
                    matched++
                    dependencies += target.symbol
                } else {
                    expandable = false
                }
            } else if (expression.origin != IrStatementOrigin.EQEQ &&
                !scalarComparison(expression) &&
                !(target.isExternal && target.dispatchReceiverParameter?.type?.let(::scalar) == true)
            ) {
                expandable = false
            }
            super.visitCall(expression)
        }

        private fun scalarComparison(call: IrCall): Boolean =
            !list && !map && call.origin in comparisons && call.arguments.all { it != null && scalar(it.type) }

        private fun allowedReceiver(target: IrSimpleFunction): Boolean {
            val name = target.fqNameWhenAvailable?.asString()
            if (list) return name == "$LIST.get" || name == "$LIST.set" || name == "$LIST.<get-size>"
            if (map) return name == "kotlin.collections.Map.get" || name == "kotlin.collections.MutableMap.get"
            if (target.origin != IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR || target.modality != Modality.FINAL) return false
            val property = target.correspondingPropertySymbol?.owner ?: return false
            return when (target) {
                property.getter -> scalar(target.returnType)
                property.setter -> target.parameters.size == 2 && scalar(target.parameters.last().type)
                else -> false
            }
        }
    }

    fun stableListArgument(
        call: IrCall,
        session: CompilationSession,
    ): IrGetValue? {
        val index = session.stableListParameters[call.symbol] ?: return null
        val value = call.arguments.getOrNull(index) as? IrGetValue ?: return null
        return value.takeIf {
            it.type ==
                call.symbol.owner.parameters[index]
                    .type
        }
    }

    // An interface lookup may invoke a user implementation. Expose it only for a proven
    // factory result. It never grants the list stability proof used by loop lowering.
    private fun factoryMap(argument: IrExpression?): Boolean {
        var read = argument as? IrGetValue ?: return false
        repeat(64) {
            val variable = read.symbol.owner as? IrVariable ?: return false
            val source = variable.initializer ?: return false
            if (variable.isVar || variable.type != read.type || source.type != variable.type) return false
            if (source is IrCall) return compilerSourceDependencies(source).singleOrNull() == "kotlin.collections.HashMap"
            read = source as? IrGetValue ?: return false
        }
        return false
    }

    private fun inspect(function: IrSimpleFunction): Summary? {
        if (function.origin != IrDeclarationOrigin.DEFINED || function.modality != Modality.FINAL ||
            function.isInline || function.isSuspend || function.typeParameters.isNotEmpty() ||
            function.parameters.size !in 1..4 || function.parameters.any { it.defaultValue != null || it.varargElementType != null } ||
            !(scalar(function.returnType) || function.returnType.isUnit())
        ) {
            return null
        }
        val body = function.body as? IrBlockBody ?: return null
        val index = function.parameters.indices.singleOrNull { !scalar(function.parameters[it].type) } ?: return null
        if (function.parameters[index].type.isNullable()) return null
        val summary = Summary(function, index)
        body.accept(summary, null)
        return summary.takeIf { it.safe }
    }

    fun lower(
        files: List<IrFile>,
        context: IrPluginContext,
        budget: GuestIrOptimizations.ExpansionBudget,
        session: CompilationSession,
    ): Set<IrVariable> {
        val pending =
            files
                .flatMap { it.declarations }
                .filterIsInstance<IrSimpleFunction>()
                .mapNotNull(::inspect)
                .toMutableList()
        val known = mutableSetOf<IrSimpleFunctionSymbol>()
        val maps = mutableMapOf<IrSimpleFunctionSymbol, Int>()
        val layers = mutableListOf<Map<IrFunctionSymbol, Pair<IrSimpleFunction, Int>>>()
        while (pending.isNotEmpty() && layers.size < MAX_DEPTH) {
            // Prove callees before callers. Unknown targets and cycles never become ready.
            val ready = pending.filter { known.containsAll(it.dependencies) }
            if (ready.isEmpty()) break
            val candidates = linkedMapOf<IrFunctionSymbol, Pair<IrSimpleFunction, Int>>()
            for (summary in ready) {
                val function = summary.function
                known += function.symbol
                if (summary.list) session.stableListParameters[function.symbol] = summary.index
                if (summary.map) maps[function.symbol] = summary.index
                if (summary.small) candidates[function.symbol] = function to summary.nodes
            }
            pending.removeAll(ready.toSet())
            layers += candidates
        }
        // Expand callers first. Each copied call to a deeper helper is counted and
        // charged on its own turn, before any changes to that helper's definition.
        for (candidates in layers.asReversed()) {
            GuestSmallFunctionInlining.expand(files, context, budget, candidates) { call ->
                val index = maps[call.symbol]
                index == null || factoryMap(call.arguments.getOrNull(index))
            }
        }
        val helpers = layers.flatMapTo(mutableSetOf()) { it.keys }
        if (helpers.isEmpty()) return emptySet()
        val copies = InlineCopies(helpers)
        files.forEach { it.accept(copies, null) }
        return copies.variables
    }

    /** Keep K2's argument evaluation and source locations. An inline body with just a final
     * return can deliver its value directly, without creating a continuation on every iteration. */
    private class InlineCopies(
        private val helpers: Set<IrFunctionSymbol>,
    ) : IrVisitorVoid() {
        val variables = mutableSetOf<IrVariable>()
        private val exits = mutableMapOf<IrReturnTargetSymbol, Int>()

        override fun visitElement(element: IrElement) = element.acceptChildren(this, null)

        override fun visitReturn(expression: IrReturn) {
            exits.merge(expression.returnTargetSymbol, 1, Int::plus)
            super.visitReturn(expression)
        }

        override fun visitBlock(expression: IrBlock) {
            super.visitBlock(expression)
            if (expression.origin != IrStatementOrigin.INLINE_ARGS_CONTAINER) return
            val result = expression.statements.lastOrNull() as? IrReturnableBlock ?: return
            val body = result.statements.singleOrNull() as? IrInlinedFunctionBlock ?: return
            if (body.inlinedFunctionSymbol !in helpers) return
            expression.statements.filterIsInstanceTo(variables)
            body.statements.filterIsInstanceTo(variables)
            val tail = body.statements.lastOrNull() as? IrReturn ?: return
            if (exits[result.symbol] != 1 || tail.returnTargetSymbol != result.symbol ||
                body.type != result.type || tail.value.type != result.type
            ) {
                return
            }
            if (result.type.isUnit() && tail.value is IrGetObjectValue) {
                body.statements.removeAt(body.statements.lastIndex)
            } else {
                body.statements[body.statements.lastIndex] = tail.value
            }
            expression.statements[expression.statements.lastIndex] = body
        }
    }
}
