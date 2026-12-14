/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrTypeOperatorCall
import org.jetbrains.kotlin.ir.expressions.IrWhileLoop
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

/** Prove that a fresh list stays private even across a yield, and that only the
 * last statement can change the non-negative index tested by this loop. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class GuestListLoops(
    private val function: IrFunction,
    private val session: CompilationSession,
) : IrVisitorVoid() {
    class Candidate(
        val list: IrGetValue,
        val index: IrGetValue,
        val size: IrCall,
    ) {
        val accesses = mutableSetOf<IrCall>()
        val indices = mutableSetOf(index.symbol)
        var stable = true
    }

    private val loops = mutableMapOf<IrWhileLoop, Candidate>()
    private val permitted = mutableSetOf<IrGetValue>()
    private val escapes = mutableSetOf<IrValueSymbol>()
    private val writes = mutableMapOf<IrValueSymbol, Int>()
    private var active: Candidate? = null
    private var nested = false

    init {
        function.body?.accept(this, null)
    }

    operator fun get(loop: IrWhileLoop): Candidate? =
        loops[loop]?.takeIf {
            it.stable && it.accesses.isNotEmpty() && it.list.symbol !in escapes && writes[it.index.symbol] == 1
        }

    override fun visitElement(element: IrElement) = element.acceptChildren(this, null)

    override fun visitFunction(declaration: IrFunction) {
        val saved = nested
        nested = true
        super.visitFunction(declaration)
        nested = saved
    }

    override fun visitGetValue(expression: IrGetValue) {
        if (nested || expression !in permitted) escapes += expression.symbol
    }

    override fun visitSetValue(expression: IrSetValue) {
        writes[expression.symbol] = (writes[expression.symbol] ?: 0) + 1
        super.visitSetValue(expression)
    }

    override fun visitVariable(declaration: IrVariable) {
        super.visitVariable(declaration)
        val loop = active ?: return
        val read = declaration.initializer as? IrGetValue ?: return
        // Only copies made inside this iteration can stand for the tested index.
        if (!nested && !declaration.isVar && declaration.parent === function &&
            declaration.type == read.type && read.symbol in loop.indices
        ) {
            loop.indices += declaration.symbol
        }
    }

    override fun visitCall(expression: IrCall) {
        GuestCallEscape.stableListArgument(expression, session)?.let { permitted += it }
        val receiver = expression.dispatchReceiver as? IrGetValue
        if (receiver != null) {
            val name =
                expression.symbol.owner.fqNameWhenAvailable
                    ?.asString()
            val indexed = name == "kotlin.collections.ArrayList.get" || name == "kotlin.collections.ArrayList.set"
            val size = name == "kotlin.collections.ArrayList.<get-size>"
            if (indexed || size || name == "kotlin.collections.ArrayList.add" ||
                name == "kotlin.collections.ArrayList.clear" || name == "kotlin.collections.ArrayList.removeAt"
            ) {
                permitted += receiver
            }
            val loop = active
            if (loop != null && receiver.symbol == loop.list.symbol) {
                if (!indexed && !size) loop.stable = false
                if (indexed && (expression.arguments[1] as? IrGetValue)?.symbol in loop.indices) {
                    loop.accesses += expression
                }
            }
        }
        super.visitCall(expression)
    }

    override fun visitWhileLoop(loop: IrWhileLoop) {
        val outer = active
        outer?.stable = false
        active = candidate(loop)?.also { loops[loop] = it }
        super.visitWhileLoop(loop)
        active = outer
    }

    private fun candidate(loop: IrWhileLoop): Candidate? {
        val test = loop.condition as? IrCall ?: return null
        if (test.origin != IrStatementOrigin.LT || test.symbol.owner.name
                .asString() != "less"
        ) {
            return null
        }
        val index = test.arguments.getOrNull(0) as? IrGetValue ?: return null
        val size = test.arguments.getOrNull(1) as? IrCall ?: return null
        if (size.symbol.owner.fqNameWhenAvailable
                ?.asString() != "kotlin.collections.ArrayList.<get-size>"
        ) {
            return null
        }
        val receiver = size.dispatchReceiver as? IrGetValue ?: return null
        val list = receiver.symbol.owner as? IrVariable ?: return null
        val constructor = list.initializer as? IrConstructorCall ?: return null
        if (list.isVar || list.parent !== function || constructor.type != list.type) return null
        val variable = index.symbol.owner as? IrVariable ?: return null
        val first = (variable.initializer as? IrConst)?.value as? Int ?: return null
        if (first < 0 || variable.parent !== function) return null
        val last = (loop.body as? IrBlock)?.statements?.lastOrNull() as? IrExpression ?: return null
        val step = (last as? IrTypeOperatorCall)?.argument ?: last
        val increment =
            when (step) {
                is IrBlock -> {
                    if (step.origin != IrStatementOrigin.POSTFIX_INCR) return null
                    step.statements.filterIsInstance<IrSetValue>().singleOrNull() ?: return null
                }

                is IrSetValue -> {
                    val add = step.value as? IrCall ?: return null
                    if (add.symbol.owner.fqNameWhenAvailable
                            ?.asString() != "kotlin.Int.plus" ||
                        (add.dispatchReceiver as? IrGetValue)?.symbol != index.symbol ||
                        (add.arguments[1] as? IrConst)?.value != 1
                    ) {
                        return null
                    }
                    step
                }

                else -> {
                    return null
                }
            }
        if (increment.symbol != index.symbol) return null
        return Candidate(receiver, index, size)
    }
}
