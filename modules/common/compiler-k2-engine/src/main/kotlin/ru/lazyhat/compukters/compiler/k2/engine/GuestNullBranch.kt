/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrStatementOrigin
import org.jetbrains.kotlin.ir.expressions.IrWhen

/** The canonical K2 temporary and null test shared by safe calls and Elvis expressions. */
internal class GuestNullBranch(
    val temporary: IrVariable,
    val test: IrCall,
    val absent: IrExpression,
    val present: IrExpression,
)

internal fun IrBlock.nullBranch(origin: IrStatementOrigin): GuestNullBranch? {
    if (this.origin != origin || statements.size != 2) return null
    val temporary = statements.first() as? IrVariable ?: return null
    if (temporary.origin != IrDeclarationOrigin.IR_TEMPORARY_VARIABLE || temporary.isVar || temporary.initializer == null) return null
    val choice = statements.last() as? IrWhen ?: return null
    if (choice.branches.size != 2) return null
    val (missing, found) = choice.branches
    val test = missing.condition as? IrCall ?: return null
    if (test.origin != IrStatementOrigin.EQEQ || test.arguments.size != 2 ||
        (test.arguments[0] as? IrGetValue)?.symbol != temporary.symbol ||
        test.arguments[1].let { it !is IrConst || it.value != null } ||
        (found.condition as? IrConst)?.value != true
    ) {
        return null
    }
    return GuestNullBranch(temporary, test, missing.result, found.result)
}
