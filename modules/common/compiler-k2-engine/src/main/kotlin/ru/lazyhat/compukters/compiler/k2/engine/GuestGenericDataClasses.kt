/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.backend.common.extensions.IrPluginContext
import org.jetbrains.kotlin.backend.common.lower.DeclarationIrBuilder
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.descriptors.DescriptorVisibilities
import org.jetbrains.kotlin.descriptors.Modality
import org.jetbrains.kotlin.ir.builders.declarations.buildClass
import org.jetbrains.kotlin.ir.builders.declarations.buildFun
import org.jetbrains.kotlin.ir.builders.declarations.buildReceiverParameter
import org.jetbrains.kotlin.ir.builders.irAs
import org.jetbrains.kotlin.ir.builders.irBlockBody
import org.jetbrains.kotlin.ir.builders.irCall
import org.jetbrains.kotlin.ir.builders.irEqeqeq
import org.jetbrains.kotlin.ir.builders.irGet
import org.jetbrains.kotlin.ir.builders.irGetField
import org.jetbrains.kotlin.ir.builders.irIfThenReturnFalse
import org.jetbrains.kotlin.ir.builders.irIfThenReturnTrue
import org.jetbrains.kotlin.ir.builders.irNotEquals
import org.jetbrains.kotlin.ir.builders.irNotIs
import org.jetbrains.kotlin.ir.builders.irReturn
import org.jetbrains.kotlin.ir.builders.irReturnTrue
import org.jetbrains.kotlin.ir.builders.irTemporary
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOrigin
import org.jetbrains.kotlin.ir.declarations.IrDeclarationOriginImpl
import org.jetbrains.kotlin.ir.declarations.IrParameterKind
import org.jetbrains.kotlin.ir.declarations.IrProperty
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.typeWith
import org.jetbrains.kotlin.ir.util.defaultType
import org.jetbrains.kotlin.ir.util.primaryConstructor
import org.jetbrains.kotlin.name.Name

@OptIn(UnsafeDuringIrConstructionAPI::class)
internal fun IrClass.dataClassProperties(): List<IrProperty> {
    val properties = declarations.filterIsInstance<IrProperty>().associateBy { it.name }
    return requireNotNull(primaryConstructor).parameters.filter { it.kind == IrParameterKind.Regular }.map { properties.getValue(it.name) }
}

/** Each source declaration owns one comparison interface shared by all its concrete layouts. */
@OptIn(UnsafeDuringIrConstructionAPI::class)
internal object GuestGenericDataClasses {
    private val origin = IrDeclarationOriginImpl("COMPUKTERS_DATA_CLASS_EQUALITY")

    data class Generated(
        val interfaces: List<IrClass>,
        val functions: List<IrSimpleFunction>,
    )

    fun lower(
        classes: List<IrClass>,
        context: IrPluginContext,
    ): Generated {
        val interfaces = mutableListOf<IrClass>()
        val functions = mutableListOf<IrSimpleFunction>()
        for (owner in classes.filter { it.isData && it.typeParameters.isNotEmpty() }) {
            val view =
                owner.declarations.filterIsInstance<IrClass>().singleOrNull { it.origin == origin }
                    ?: comparisonInterface(owner, context)
            if (view != null) {
                interfaces += view
                functions += view.declarations.filterIsInstance<IrSimpleFunction>()
            }
            // K2 gives copy, componentN and the value methods real bodies but no source offsets.
            functions +=
                owner.declarations.filterIsInstance<IrSimpleFunction>().filter {
                    it.origin == IrDeclarationOrigin.GENERATED_DATA_CLASS_MEMBER || it.origin == origin
                }
        }
        return Generated(interfaces, functions)
    }

    private fun comparisonInterface(
        owner: IrClass,
        context: IrPluginContext,
    ): IrClass? {
        val equals =
            owner.declarations.filterIsInstance<IrSimpleFunction>().singleOrNull {
                it.name.asString() == "equals" && it.origin == IrDeclarationOrigin.GENERATED_DATA_CLASS_MEMBER
            } ?: return null
        val view =
            context.irFactory
                .buildClass {
                    startOffset = owner.startOffset
                    endOffset = owner.endOffset
                    origin = GuestGenericDataClasses.origin
                    name = Name.special("<data-components>")
                    kind = ClassKind.INTERFACE
                    visibility = DescriptorVisibilities.PRIVATE
                    modality = Modality.ABSTRACT
                }.apply {
                    parent = owner
                    superTypes = listOf(context.irBuiltIns.anyType)
                }
        view.thisReceiver =
            view
                .buildReceiverParameter {
                    name = Name.special("<this>")
                    type = view.symbol.typeWith()
                    kind = IrParameterKind.DispatchReceiver
                }.apply { parent = view }
        owner.declarations += view
        owner.superTypes += view.defaultType
        val readers =
            owner.dataClassProperties().mapIndexed { index, property ->
                val field = requireNotNull(property.backingField)
                val name = Name.special("<data-read-${index + 1}>")
                val read = reader(context, view, name, Modality.ABSTRACT)
                val implementation = reader(context, owner, name, Modality.FINAL)
                implementation.overriddenSymbols = listOf(read.symbol)
                implementation.body =
                    DeclarationIrBuilder(context, implementation.symbol, field.startOffset, field.endOffset).irBlockBody {
                        +irReturn(irGetField(irGet(requireNotNull(implementation.dispatchReceiverParameter)), field))
                    }
                read
            }
        val receiver = requireNotNull(equals.dispatchReceiverParameter)
        val argument = equals.parameters.single { it.kind == IrParameterKind.Regular }
        equals.origin = origin
        equals.body =
            DeclarationIrBuilder(context, equals.symbol, owner.startOffset, owner.endOffset).irBlockBody {
                +irIfThenReturnTrue(irEqeqeq(irGet(receiver), irGet(argument)))
                +irIfThenReturnFalse(irNotIs(irGet(argument), view.defaultType))
                val other = irTemporary(irAs(irGet(argument), view.defaultType))
                for (read in readers) {
                    val left = irCall(read).apply { arguments[0] = irGet(receiver) }
                    val right = irCall(read).apply { arguments[0] = irGet(other) }
                    +irIfThenReturnFalse(irNotEquals(left, right))
                }
                +irReturnTrue()
            }
        return view
    }

    private fun reader(
        context: IrPluginContext,
        owner: IrClass,
        methodName: Name,
        methodModality: Modality,
    ): IrSimpleFunction {
        val method =
            context.irFactory
                .buildFun {
                    startOffset = owner.startOffset
                    endOffset = owner.endOffset
                    name = methodName
                    origin = GuestGenericDataClasses.origin
                    returnType = context.irBuiltIns.anyNType
                    visibility = DescriptorVisibilities.PUBLIC
                    modality = methodModality
                }.apply { parent = owner }
        method.parameters +=
            method
                .buildReceiverParameter {
                    name = Name.special("<this>")
                    type = owner.defaultType
                    kind = IrParameterKind.DispatchReceiver
                }.apply { parent = method }
        owner.declarations += method
        return method
    }
}
