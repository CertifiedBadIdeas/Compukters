/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal object GuestStableLocals {
    // All uses, including nested functions and callbacks, must agree before
    // changing a binding. Mutating the object does not rebind the local.
    fun lower(files: List<IrFile>) {
        val candidates = mutableListOf<IrVariable>()
        val written = mutableSetOf<IrValueSymbol>()
        val scan =
            object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildren(this, null)

                override fun visitVariable(declaration: IrVariable) {
                    if (declaration.isVar && !declaration.isLateinit && declaration.initializer != null &&
                        declaration.parent is IrFunction && declaration.origin == IrDeclarationOrigin.DEFINED
                    ) {
                        candidates += declaration
                    }
                    super.visitVariable(declaration)
                }

                override fun visitSetValue(expression: IrSetValue) {
                    written += expression.symbol
                    super.visitSetValue(expression)
                }
            }
        files.forEach { it.accept(scan, null) }
        for (variable in candidates) {
            if (variable.symbol !in written) variable.isVar = false
        }
    }

    inline fun <T : Any> commonBranchFact(
        choice: IrWhen,
        prove: (IrExpression) -> T?,
    ): T? {
        if ((choice.branches.lastOrNull()?.condition as? IrConst)?.value != true) return null
        val first = prove(choice.branches.first().result) ?: return null
        for (index in 1 until choice.branches.size) {
            if (prove(choice.branches[index].result) != first) return null
        }
        return first
    }

    // Only the implementation and type arguments are shared at a join.
    // The chosen instance is still read from the original receiver at the call.
    data class Factory(
        val implementation: String,
        val arguments: List<IrType?>,
    )

    fun collectionFactory(
        read: IrGetValue,
        versions: GuestLocalVersions,
    ): Factory? {
        var remaining = 64

        fun prove(value: IrExpression): Factory? {
            if (--remaining < 0 || value.type != read.type) return null
            return when (value) {
                is IrGetValue -> {
                    val variable = value.symbol.owner as? IrVariable ?: return null
                    if (variable.type != read.type) return null
                    if (variable.isVar) return versions.common(value, ::prove)
                    prove(variable.initializer ?: return null)
                }

                is IrWhen -> {
                    commonBranchFact(value, ::prove)
                }

                is IrCall -> {
                    val target = compilerSourceDependencies(value).singleOrNull() ?: return null
                    Factory(target, value.typeArguments.toList())
                }

                else -> {
                    null
                }
            }
        }
        return prove(read)
    }
}
