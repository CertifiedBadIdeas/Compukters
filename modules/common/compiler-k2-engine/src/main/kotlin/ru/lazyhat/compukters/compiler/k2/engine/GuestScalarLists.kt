/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irLong
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.makeNotNull
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.util.functions
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

/** Change the specialization only when no operation can observe an element as a reference. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal object GuestScalarLists {
    private const val LIST = "kotlin.collections.ArrayList"

    private class Candidate(
        val variable: IrVariable,
        val constructor: IrConstructorCall,
        val scalar: IrType,
    ) {
        val calls = mutableListOf<IrCall>()
        val reads = mutableMapOf<IrBlock, GuestNullBranch>()
        val stores = mutableSetOf<IrCall>()
        var uses = 0
        var needsNull = false
        var hasScalar = false
        var cost = 1L

        fun accepts(value: IrExpression): Boolean {
            cost += 2
            if (value.type == scalar) {
                hasScalar = true
                return true
            }
            if (GuestPrimitive.scalar(scalar) != GuestPrimitive.INT) return false
            needsNull = true
            return (value is IrConst && value.value == null) ||
                (value is IrWhen && value.branches.all { accepts(it.result) })
        }
    }

    private class Analysis : IrVisitorVoid() {
        val candidates = linkedMapOf<IrValueSymbol, Candidate>()
        private val consumed = mutableMapOf<IrCall, Pair<IrBlock, GuestNullBranch>>()
        private var function: IrFunction? = null

        override fun visitElement(element: IrElement) = element.acceptChildren(this, null)

        override fun visitFunction(declaration: IrFunction) {
            val previous = function
            function = declaration
            super.visitFunction(declaration)
            function = previous
        }

        override fun visitVariable(declaration: IrVariable) {
            val call = declaration.initializer as? IrConstructorCall
            if (call != null && !declaration.isVar && declaration.parent === function &&
                declaration.origin == IrDeclarationOrigin.DEFINED && call.type == declaration.type &&
                call.type.classOrNull
                    ?.owner
                    ?.fqNameWhenAvailable
                    ?.asString() == LIST
            ) {
                val element = call.typeArguments.singleOrNull()
                if (element != null && element.isNullable() && GuestPrimitive.scalar(element) != null) {
                    candidates[declaration.symbol] = Candidate(declaration, call, element.makeNotNull())
                }
            }
            super.visitVariable(declaration)
        }

        override fun visitBlock(expression: IrBlock) {
            val branch = expression.nullBranch(IrStatementOrigin.ELVIS)
            val read = branch?.temporary?.initializer as? IrCall
            if (read != null && (read.dispatchReceiver as? IrGetValue)?.symbol in candidates &&
                (branch.present as? IrGetValue)?.symbol == branch.temporary.symbol
            ) {
                consumed[read] = expression to branch
            }
            super.visitBlock(expression)
        }

        override fun visitGetValue(expression: IrGetValue) {
            candidates[expression.symbol]?.let { it.uses++ }
        }

        override fun visitCall(expression: IrCall) {
            val receiver = expression.dispatchReceiver as? IrGetValue
            val list = receiver?.let { candidates[it.symbol] }
            if (list != null && list.variable.parent === function && receiver.type == list.variable.type &&
                allowed(list, expression)
            ) {
                list.calls += expression
            }
            super.visitCall(expression)
        }

        private fun allowed(
            list: Candidate,
            call: IrCall,
        ): Boolean {
            val name =
                call.symbol.owner.fqNameWhenAvailable
                    ?.asString()
            when (name) {
                "$LIST.<get-size>", "$LIST.clear" -> {
                    return true
                }

                "$LIST.add", "$LIST.set" -> {
                    val value = call.arguments.lastOrNull() ?: return false
                    if (!list.accepts(value)) return false
                    list.stores += call
                    if (name == "$LIST.add" || call.origin == IrStatementOrigin.EQ) return true
                }

                "$LIST.get", "$LIST.removeAt" -> {
                    Unit
                }

                else -> {
                    return false
                }
            }
            val (block, branch) = consumed[call] ?: return false
            if (block.type != list.scalar) return false
            list.reads[block] = branch
            list.cost += 4
            return true
        }
    }

    fun lower(
        files: List<IrFile>,
        context: IrPluginContext,
        budget: GuestIrOptimizations.ExpansionBudget,
    ) {
        val analysis = Analysis()
        files.forEach { it.accept(analysis, null) }
        val direct = mutableMapOf<IrBlock, IrExpression>()
        for (list in analysis.candidates.values) {
            if (list.calls.size != list.uses || list.reads.isEmpty() || !list.hasScalar || !budget.reserve(list.cost)) continue
            val element = if (list.needsNull) context.irBuiltIns.longType else list.scalar
            val type = requireNotNull(list.variable.type.classOrNull).typeWith(element)
            list.variable.type = type
            list.constructor.type = type
            list.constructor.typeArguments[0] = element
            for (call in list.calls) {
                requireNotNull(call.dispatchReceiver).type = type
                if (call.type.isNullable()) call.type = element
            }
            if (list.needsNull) {
                TaggedInts(context, list.variable.parent as IrFunction).rewrite(list)
            } else {
                for ((block, branch) in list.reads) direct[block] = requireNotNull(branch.temporary.initializer)
            }
        }
        if (direct.isEmpty()) return
        val rewrite =
            object : IrElementTransformerVoid() {
                override fun visitBlock(expression: IrBlock): IrExpression =
                    direct[expression]?.transform(this, null) ?: super.visitBlock(expression)
            }
        files.forEach { it.transformChildren(rewrite, null) }
    }

    /** Widen Int before storage. Long.MIN_VALUE is outside the entire signed Int range.
     * Retain the Elvis temporary and its lazy branch so each read and default runs at most once. */
    private class TaggedInts(
        private val context: IrPluginContext,
        private val function: IrFunction,
    ) {
        private val longType = context.irBuiltIns.longType
        private val widen =
            context.irBuiltIns.intClass.functions
                .single { it.owner.name.asString() == "toLong" }
        private val narrow =
            context.irBuiltIns.longClass.functions
                .single { it.owner.name.asString() == "toInt" }

        private fun builder(site: IrExpression) = DeclarationIrBuilder(context, function.symbol, site.startOffset, site.endOffset)

        private fun encode(value: IrExpression): IrExpression =
            when {
                !value.type.isNullable() -> {
                    builder(value).irCall(widen).apply { arguments[0] = value }
                }

                value is IrWhen -> {
                    value.apply {
                        type = longType
                        branches.forEach { it.result = encode(it.result) }
                    }
                }

                else -> {
                    check(value is IrConst && value.value == null)
                    builder(value).irLong(Long.MIN_VALUE)
                }
            }

        fun rewrite(list: Candidate) {
            for (store in list.stores) {
                store.arguments[store.arguments.lastIndex] = encode(requireNotNull(store.arguments.last()))
            }
            for ((block, branch) in list.reads) {
                val builder = builder(block)
                branch.temporary.type = longType
                requireNotNull(branch.test.arguments[0]).type = longType
                branch.test.arguments[1] = builder.irLong(Long.MIN_VALUE)
                branch.present.type = longType
                val choice = block.statements.last() as IrWhen
                choice.branches.last().result = builder.irCall(narrow).apply { arguments[0] = branch.present }
            }
        }
    }
}
