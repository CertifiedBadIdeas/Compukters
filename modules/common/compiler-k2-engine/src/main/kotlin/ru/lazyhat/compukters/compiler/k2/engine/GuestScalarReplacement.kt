/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.IrStatement
import org.jetbrains.kotlin.ir.builders.declarations.buildVariable
import org.jetbrains.kotlin.ir.declarations.IrAnonymousInitializer
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrField
import org.jetbrains.kotlin.ir.declarations.IrFile
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlockBody
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrConstructorCall
import org.jetbrains.kotlin.ir.expressions.IrExpression
import org.jetbrains.kotlin.ir.expressions.IrGetValue
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrWhen
import org.jetbrains.kotlin.ir.expressions.impl.IrBlockImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrCompositeImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrGetValueImpl
import org.jetbrains.kotlin.ir.expressions.impl.IrSetValueImpl
import org.jetbrains.kotlin.ir.symbols.IrSimpleFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.IrValueSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.types.classOrNull
import org.jetbrains.kotlin.ir.types.isAny
import org.jetbrains.kotlin.ir.util.constructors
import org.jetbrains.kotlin.ir.util.deepCopyWithSymbols
import org.jetbrains.kotlin.ir.util.isNullable
import org.jetbrains.kotlin.ir.visitors.IrElementTransformerVoid
import org.jetbrains.kotlin.name.Name

/** Represent local objects as field slots until a branch requires their identity. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal object GuestScalarReplacement {
    private fun scalar(type: IrType): Boolean = !type.isNullable() && GuestPrimitive.scalar(type) != null

    private class Layout(
        val getters: Map<IrSimpleFunctionSymbol, Int>,
        val setters: Map<IrSimpleFunctionSymbol, Int>,
    ) {
        val methods = mutableMapOf<IrSimpleFunctionSymbol, Leaf?>()
    }

    private class Leaf(
        val result: IrExpression,
        val nodes: Int,
    )

    private class Candidate(
        val variable: IrVariable,
        val layout: Layout,
    ) {
        val written = mutableSetOf<Int>()
        val uses = GuestConditionalEscape.Uses()
        var escape: GuestConditionalEscape.Path? = null
        var cost = layout.getters.size * 2L
        val slots = mutableListOf<IrVariable>()
    }

    private const val MAX_LAYERS = 4

    fun lower(
        files: List<IrFile>,
        unitType: IrType,
        budget: GuestIrOptimizations.ExpansionBudget,
        session: CompilationSession,
    ) {
        val classes = files.flatMap { it.declarations }.filterIsInstance<IrClass>().toSet()
        val layouts = classes.mapNotNull { owner -> layout(owner, classes)?.let { owner to it } }.toMap()
        if (layouts.isEmpty()) return
        val fieldSlots = mutableSetOf<IrVariable>()
        val moved = mutableSetOf<IrVariable>()
        repeat(MAX_LAYERS) {
            val before = fieldSlots.size
            replace(files, unitType, budget, layouts, fieldSlots, moved)
            if (fieldSlots.size == before) return
            // A reference slot may now hold a constructor, an alias of a shared
            // child, or an opaque reference. Only fold proven immutable copies.
            GuestLocalAliases.lower(files, unitType, budget, emptySet(), session, fieldSlots)
        }
    }

    private fun replace(
        files: List<IrFile>,
        unitType: IrType,
        budget: GuestIrOptimizations.ExpansionBudget,
        layouts: Map<IrClass, Layout>,
        fieldSlots: MutableSet<IrVariable>,
        moved: MutableSet<IrVariable>,
    ) {
        val candidates = linkedMapOf<IrValueSymbol, Candidate>()
        val analysis =
            object : GuestConditionalEscape() {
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
                    val call = declaration.initializer as? IrConstructorCall
                    if (call != null && !declaration.isVar && declaration.parent === function &&
                        (declaration.origin == IrDeclarationOrigin.DEFINED || declaration in fieldSlots) &&
                        declaration !in moved && declaration.type == call.type &&
                        call.symbol.owner.isPrimary && call.arguments.none { it == null }
                    ) {
                        layouts[call.symbol.owner.parent]?.let { candidates[declaration.symbol] = Candidate(declaration, it) }
                    }
                    super.visitVariable(declaration)
                }

                override fun visitGetValue(expression: IrGetValue) {
                    candidates[expression.symbol]?.let {
                        it.uses.read(expression, path(it.variable), it.variable.parent === function)
                    }
                    super.visitGetValue(expression)
                }

                override fun visitCall(expression: IrCall) {
                    super.visitCall(expression)
                    val receiver = expression.dispatchReceiver as? IrGetValue ?: return
                    val candidate = candidates[receiver.symbol] ?: return
                    if (candidate.variable.parent !== function) return
                    val layout = candidate.layout
                    val written = layout.setters[expression.symbol]
                    if (written != null) {
                        if (expression.arguments.size != 2 || expression.arguments[1] == null) return
                        candidate.written += written
                    } else if (expression.arguments.size != 1) {
                        return
                    } else if (expression.symbol !in layout.getters) {
                        val target = expression.symbol
                        if (target !in layout.methods) layout.methods[target] = leaf(target.owner, layout)
                        candidate.cost += (layout.methods[target] ?: return).nodes
                    }
                    candidate.uses.handled(receiver)
                }
            }
        files.forEach { it.accept(analysis, null) }
        val materialize = mutableMapOf<IrWhen, MutableList<Candidate>>()
        candidates.values.removeAll { candidate ->
            val plan = candidate.uses.plan() ?: return@removeAll true
            val escape = plan.escape
            val extra = if (escape == null) 0L else 2L + candidate.layout.getters.size
            if (!budget.reserve(candidate.cost + extra)) return@removeAll true
            if (escape != null) {
                candidate.escape = escape
                moved += candidate.variable
                materialize.getOrPut(escape.choice) { mutableListOf() } += candidate
            }
            false
        }
        if (candidates.isEmpty()) return
        val rewrite =
            object : IrElementTransformerVoid() {
                override fun visitVariable(declaration: IrVariable): IrStatement {
                    val candidate = candidates[declaration.symbol] ?: return super.visitVariable(declaration)
                    super.visitVariable(declaration)
                    val constructor = declaration.initializer as IrConstructorCall
                    val block = IrCompositeImpl(declaration.startOffset, declaration.endOffset, unitType)
                    val parameters = constructor.symbol.owner.parameters
                    for ((index, parameter) in parameters.withIndex()) {
                        val argument = requireNotNull(constructor.arguments[index])
                        val slot =
                            buildVariable(
                                declaration.parent,
                                argument.startOffset,
                                argument.endOffset,
                                IrDeclarationOrigin.IR_TEMPORARY_VARIABLE,
                                Name.identifier("scalar$index"),
                                parameter.type,
                                isVar = index in candidate.written,
                            )
                        slot.initializer = argument
                        if (!scalar(parameter.type)) fieldSlots += slot
                        candidate.slots += slot
                    }
                    // Match compileConstructorArguments, including named arguments in source order.
                    block.statements += candidate.slots.sortedBy { it.startOffset.takeIf { offset -> offset >= 0 } ?: Int.MAX_VALUE }
                    return block
                }

                override fun visitWhen(expression: IrWhen): IrExpression {
                    val result = super.visitWhen(expression)
                    for (candidate in materialize[expression].orEmpty()) {
                        val branch = requireNotNull(candidate.escape).branch
                        val body = branch.result
                        val constructor = candidate.variable.initializer as IrConstructorCall
                        // The argument expressions already ran at the original declaration.
                        // Only the branch which needs identity reconstructs the reference.
                        for ((index, slot) in candidate.slots.withIndex()) {
                            constructor.arguments[index] = IrGetValueImpl(body.startOffset, body.endOffset, slot.symbol)
                        }
                        branch.result =
                            IrBlockImpl(body.startOffset, body.endOffset, body.type).apply {
                                statements += candidate.variable
                                statements += body
                            }
                    }
                    return result
                }

                override fun visitCall(expression: IrCall): IrExpression {
                    val receiver = expression.dispatchReceiver as? IrGetValue
                    val candidate = receiver?.let { candidates[it.symbol] } ?: return super.visitCall(expression)
                    val escape = candidate.escape
                    if (escape != null && candidate.uses.inBranch(receiver, escape)) return super.visitCall(expression)
                    val layout = candidate.layout

                    fun read(index: Int): IrExpression =
                        IrGetValueImpl(expression.startOffset, expression.endOffset, candidate.slots[index].symbol)

                    layout.getters[expression.symbol]?.let { return read(it) }
                    layout.setters[expression.symbol]?.let { index ->
                        // Evaluate the RHS before overwriting the slot. Mutable local
                        // reads retain their snapshots even across nested mutations.
                        val value = requireNotNull(expression.arguments[1]).transform(this, null)
                        return IrSetValueImpl(
                            expression.startOffset,
                            expression.endOffset,
                            unitType,
                            candidate.slots[index].symbol,
                            value,
                            expression.origin,
                        )
                    }
                    val leaf = requireNotNull(layout.methods[expression.symbol])
                    val substitute =
                        object : IrElementTransformerVoid() {
                            override fun visitCall(expression: IrCall): IrExpression =
                                layout.getters[expression.symbol]?.let(::read) ?: super.visitCall(expression)
                        }
                    // Preserve argument ordering in enclosing calls that sort by source offset.
                    return leaf.result.deepCopyWithSymbols().transform(substitute, null).apply {
                        startOffset = expression.startOffset
                        endOffset = expression.endOffset
                        attributeOwnerId = expression.attributeOwnerId
                    }
                }
            }
        files.forEach { it.transformChildren(rewrite, null) }
    }

    private fun layout(
        owner: IrClass,
        classes: Set<IrClass>,
    ): Layout? {
        fun supported(type: IrType): Boolean {
            if (scalar(type)) return true
            val child = type.classOrNull?.owner ?: return false
            return !type.isNullable() && child in classes && child.kind == ClassKind.CLASS &&
                child.modality == Modality.FINAL && !child.isValue && child.typeParameters.isEmpty()
        }

        if (owner.kind != ClassKind.CLASS || owner.modality != Modality.FINAL || owner.isValue ||
            owner.typeParameters.isNotEmpty() || owner.superTypes.singleOrNull()?.isAny() != true ||
            owner.declarations.any { it is IrAnonymousInitializer || it is IrField }
        ) {
            return null
        }
        val constructor = owner.constructors.singleOrNull()?.takeIf { it.isPrimary } ?: return null
        val parameters = constructor.parameters
        if (parameters.size !in 1..8 ||
            parameters.any {
                it.kind != IrParameterKind.Regular || !supported(it.type) || it.defaultValue != null || it.varargElementType != null
            }
        ) {
            return null
        }
        val getters = mutableMapOf<IrSimpleFunctionSymbol, Int>()
        val setters = mutableMapOf<IrSimpleFunctionSymbol, Int>()
        for (property in owner.declarations.filterIsInstance<IrProperty>()) {
            val field = property.backingField ?: return null
            val argument = field.initializer?.expression as? IrGetValue ?: return null
            val index = parameters.indexOfFirst { it.symbol == argument.symbol && it.name == property.name && it.type == field.type }
            val getter = property.getter ?: return null
            if (index < 0 || getter.origin != IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR ||
                property.setter?.let { it.origin != IrDeclarationOrigin.DEFAULT_PROPERTY_ACCESSOR } == true
            ) {
                return null
            }
            getters[getter.symbol] = index
            property.setter?.let { setters[it.symbol] = index }
        }
        return Layout(getters, setters).takeIf { getters.size == parameters.size }
    }

    private fun leaf(
        method: IrSimpleFunction,
        layout: Layout,
    ): Leaf? {
        if (method.origin != IrDeclarationOrigin.DEFINED || method.isInline || method.isSuspend ||
            method.typeParameters.isNotEmpty() || method.parameters.size != 1 || !scalar(method.returnType)
        ) {
            return null
        }
        val receiver = method.dispatchReceiverParameter?.symbol ?: return null
        val returned = (method.body as? IrBlockBody)?.statements?.singleOrNull() as? IrReturn ?: return null
        if (returned.returnTargetSymbol != method.symbol) return null
        var nodes = 0

        fun admissible(expression: IrExpression): Boolean {
            if (++nodes > 48 || !scalar(expression.type)) return false
            if (expression is IrConst) return true
            if (expression !is IrCall) return false
            if (expression.symbol in layout.getters) return (expression.dispatchReceiver as? IrGetValue)?.symbol == receiver
            val target = expression.symbol.owner
            return target.isExternal && target.dispatchReceiverParameter?.type?.let(::scalar) == true &&
                target.name.asString() in arithmetic && expression.arguments.all { it != null && admissible(it) }
        }
        return if (admissible(returned.value)) Leaf(returned.value, nodes) else null
    }

    private val arithmetic = setOf("plus", "minus", "times", "unaryMinus", "unaryPlus", "and", "or", "xor", "shl", "shr", "ushr", "inv")
}
