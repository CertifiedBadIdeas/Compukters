/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.declarations.buildVariable
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrContainerExpression
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid

/** Local SSA for reference bindings. Joins keep their storage and only share proven facts. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal class GuestLocalVersions {
    private val reaching = mutableMapOf<IrGetValue, List<IrExpression>>()

    fun <T : Any> common(
        read: IrGetValue,
        prove: (IrExpression) -> T?,
    ): T? {
        val inputs = reaching[read] ?: return null
        val fact = prove(inputs.first()) ?: return null
        for (i in 1 until inputs.size) {
            if (prove(inputs[i]) != fact) return null
        }
        return fact
    }

    private class Scope(
        val statements: MutableList<IrStatement>,
        val body: Boolean,
    ) {
        var index = -1
    }

    private class Uses(
        val statement: IrStatement,
    ) {
        val reads = mutableListOf<IrGetValue>()
        val writes = mutableListOf<IrSetValue>()
        val assignment get() = writes.singleOrNull()?.takeIf { it === statement }
    }

    private class Local(
        val variable: IrVariable,
        val scope: Scope,
    ) {
        val uses = linkedMapOf<Int, Uses>()

        fun current(): Uses = uses.getOrPut(scope.index) { Uses(scope.statements[scope.index]) }

        // Every assignment must be a statement in the declaring block. A trailing expression
        // in a container can supply its Unit result, so never replace it with a declaration.
        fun split(budget: GuestIrOptimizations.ExpansionBudget): Boolean {
            var count = 0L
            for ((index, use) in uses) {
                if (use.writes.isEmpty()) continue
                if (use.assignment == null || (!scope.body && index == scope.statements.lastIndex)) return false
                count++
            }
            if (count == 0L || !budget.reserve(count)) return false
            variable.isVar = false
            var current = variable
            for ((index, use) in uses) {
                // Reads in the RHS still refer to the previous version.
                for (read in use.reads) read.symbol = current.symbol
                val write = use.assignment ?: continue
                current =
                    buildVariable(
                        variable.parent,
                        write.startOffset,
                        write.endOffset,
                        IrDeclarationOrigin.DEFINED,
                        variable.name,
                        variable.type,
                        isVar = false,
                    )
                current.initializer = write.value
                scope.statements[index] = current
            }
            return true
        }
    }

    fun lower(
        files: List<IrFile>,
        budget: GuestIrOptimizations.ExpansionBudget,
    ) = analyze(files, budget)

    // The common inliner copies reads and may introduce argument temporaries.
    fun refreshCopies(files: List<IrFile>) {
        if (reaching.isNotEmpty()) analyze(files, null)
    }

    private fun analyze(
        files: List<IrFile>,
        budget: GuestIrOptimizations.ExpansionBudget?,
    ) {
        val scan = Scan()
        files.forEach { it.accept(scan, null) }
        for ((symbol, local) in scan.locals) {
            if (symbol in scan.excluded) continue
            if (budget != null && local.split(budget)) continue
            track(local)
        }
    }

    private fun track(local: Local) {
        var inputs: List<IrExpression>? = listOf(requireNotNull(local.variable.initializer))
        for (use in local.uses.values) {
            val assignment = use.assignment
            if (assignment != null || use.writes.isEmpty()) {
                inputs?.let { values -> use.reads.forEach { reaching[it] = values } }
                if (assignment != null) inputs = listOf(assignment.value)
                continue
            }

            // A compound statement may take no path, repeat, throw, or exit early. Include
            // the entry value and every possible write for reads inside it, including back edges.
            val incoming = inputs
            val joined =
                if (incoming != null && incoming.size + use.writes.size <= MAX_INPUTS) {
                    incoming + use.writes.map { it.value }
                } else {
                    null
                }
            joined?.let { values -> use.reads.forEach { reaching[it] = values } }
            // Only a guaranteed assignment on every arm kills the incoming definition.
            val choice = use.statement as? IrWhen
            inputs =
                if (choice != null && use.writes.size <= MAX_INPUTS &&
                    GuestStableLocals.commonBranchFact(choice) { (it as? IrSetValue)?.symbol } == local.variable.symbol
                ) {
                    use.writes.map { it.value }
                } else {
                    joined
                }
        }
    }

    private class Scan : IrVisitorVoid() {
        val locals = linkedMapOf<IrValueSymbol, Local>()
        val excluded = mutableSetOf<IrValueSymbol>()
        private var function: IrFunction? = null
        private var scope: Scope? = null

        override fun visitElement(element: IrElement) = element.acceptChildren(this, null)

        override fun visitFunction(declaration: IrFunction) {
            val saved = function
            function = declaration
            super.visitFunction(declaration)
            function = saved
        }

        override fun visitClass(declaration: IrClass) {
            val saved = function
            function = null
            super.visitClass(declaration)
            function = saved
        }

        private fun visitScope(block: Scope) {
            val saved = scope
            scope = block
            for (index in block.statements.indices) {
                block.index = index
                block.statements[index].accept(this, null)
            }
            block.index = -1
            scope = saved
        }

        override fun visitBlockBody(body: IrBlockBody) = visitScope(Scope(body.statements, true))

        override fun visitContainerExpression(expression: IrContainerExpression) = visitScope(Scope(expression.statements, false))

        override fun visitVariable(declaration: IrVariable) {
            super.visitVariable(declaration)
            val block = scope ?: return
            if (declaration.isVar && !declaration.isLateinit && declaration.initializer != null &&
                declaration.parent === function && declaration.origin == IrDeclarationOrigin.DEFINED &&
                block.statements[block.index] === declaration && !declaration.type.isNullable() &&
                GuestPrimitive.scalar(declaration.type) == null && declaration.type.classOrNull
                    ?.owner
                    ?.isValue == false
            ) {
                locals[declaration.symbol] = Local(declaration, block)
            }
        }

        private fun access(symbol: IrValueSymbol): Uses? {
            val variable = symbol.owner as? IrVariable ?: return null
            if (!variable.isVar) return null
            val local = locals[symbol]
            // A capture may observe another version. Transparent composites can also
            // expose a local outside the statement list that declared it.
            if (variable.parent !== function || local == null || local.scope.index < 0) {
                excluded += symbol
                return null
            }
            return local.current()
        }

        override fun visitGetValue(expression: IrGetValue) {
            access(expression.symbol)?.reads?.add(expression)
        }

        override fun visitSetValue(expression: IrSetValue) {
            access(expression.symbol)?.writes?.add(expression)
            super.visitSetValue(expression)
        }
    }

    private companion object {
        const val MAX_INPUTS = 16
    }
}
