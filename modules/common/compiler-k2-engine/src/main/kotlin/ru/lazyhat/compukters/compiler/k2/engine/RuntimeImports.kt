/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import ru.lazyhat.compukters.compiler.artifact.model.FieldId
import ru.lazyhat.compukters.compiler.artifact.model.FieldRef
import ru.lazyhat.compukters.compiler.artifact.model.FunctionRef
import ru.lazyhat.compukters.compiler.artifact.model.Import
import ru.lazyhat.compukters.compiler.artifact.model.ImportId
import ru.lazyhat.compukters.compiler.artifact.model.ModuleId
import ru.lazyhat.compukters.compiler.artifact.model.NominalType
import ru.lazyhat.compukters.compiler.artifact.model.StringId
import ru.lazyhat.compukters.compiler.artifact.model.SymbolKind
import ru.lazyhat.compukters.compiler.artifact.model.TypeId
import ru.lazyhat.compukters.compiler.artifact.model.TypeRef
import ru.lazyhat.compukters.compiler.artifact.model.ValueType

/** Declaration order is the application's runtime import prefix. Module-local IDs occupy separate index spaces. */
internal object RuntimeImports {
    sealed class Symbol(
        val name: String,
        val id: ImportId,
        val kind: SymbolKind,
    )

    open class Type(
        name: String,
        id: ImportId,
    ) : Symbol(name, id, SymbolKind.TYPE) {
        val imported = TypeRef.Imported(id)
    }

    class BaseType(
        name: String,
        id: ImportId,
        typeId: TypeId,
    ) : Type(name, id) {
        val local = TypeRef.Local(typeId)
    }

    class Field(
        val owner: BaseType,
        member: String,
        val valueType: ValueType,
        val static: Boolean,
        id: ImportId,
        fieldId: FieldId,
    ) : Symbol("${owner.name}.$member", id, SymbolKind.FIELD) {
        val imported = FieldRef.Imported(id)
        val local = FieldRef.Local(fieldId)
    }

    class Method(
        val owner: Type,
        val member: String,
        id: ImportId,
        val signatureIndex: Int,
        val result: ValueType,
        val parameters: List<ValueType>,
    ) : Symbol("${owner.name}.$member", id, SymbolKind.FUNCTION) {
        val imported = FunctionRef.Imported(id)
    }

    private val symbols = mutableListOf<Symbol>()
    private val types = mutableListOf<BaseType>()
    private val exceptions = mutableMapOf<String, BaseType>()
    private val fields = mutableListOf<Field>()
    private val methods = mutableListOf<Method>()

    private fun nextId() = ImportId.of(symbols.size.toUInt())

    private fun baseType(name: String): BaseType =
        BaseType(name, nextId(), TypeId.of(types.size.toUInt())).also {
            symbols += it
            types += it
        }

    private fun exceptionType(name: String): BaseType = baseType(name).also { exceptions[name] = it }

    private fun type(name: String): Type = Type(name, nextId()).also { symbols += it }

    private fun field(
        owner: BaseType,
        member: String,
        valueType: ValueType,
        static: Boolean = false,
    ): Field =
        Field(owner, member, valueType, static, nextId(), FieldId.of(fields.size.toUInt())).also {
            symbols += it
            fields += it
        }

    private fun method(
        owner: Type,
        member: String,
        result: ValueType,
        vararg arguments: ValueType,
    ): Method =
        Method(owner, member, nextId(), methods.size, result, listOf(ValueType.Ref(false, owner.imported)) + arguments).also {
            symbols += it
            methods += it
        }

    val charArray = baseType("kotlin.CharArray")
    val string = baseType("kotlin.String")
    val throwable = exceptionType("kotlin.Throwable")
    val illegalArgument = exceptionType("kotlin.IllegalArgumentException")
    val intArray = baseType("kotlin.IntArray")
    val any = baseType("kotlin.Any")
    val intBox = baseType("kotlin.Int")
    val exception = exceptionType("kotlin.Exception")
    val runtimeException = exceptionType("kotlin.RuntimeException")
    val illegalState = exceptionType("kotlin.IllegalStateException")
    val noWhenBranch = exceptionType("kotlin.NoWhenBranchMatchedException")
    val arithmetic = exceptionType("kotlin.ArithmeticException")
    val indexOutOfBounds = exceptionType("kotlin.IndexOutOfBoundsException")
    val negativeArraySize = exceptionType("kotlin.NegativeArraySizeException")
    val nullPointer = exceptionType("kotlin.NullPointerException")
    val classCast = exceptionType("kotlin.ClassCastException")
    val ioException = exceptionType("compukter.io.IOException")
    val booleanBox = baseType("kotlin.Boolean")
    val longBox = baseType("kotlin.Long")
    val floatBox = baseType("kotlin.Float")
    val doubleBox = baseType("kotlin.Double")
    val charBox = baseType("kotlin.Char")
    val unit = baseType("kotlin.Unit")
    val doubleArray = baseType("kotlin.DoubleArray")
    val byteBox = baseType("kotlin.Byte")
    val shortBox = baseType("kotlin.Short")
    val ubyteBox = baseType("kotlin.UByte")
    val ushortBox = baseType("kotlin.UShort")
    val uintBox = baseType("kotlin.UInt")
    val ulongBox = baseType("kotlin.ULong")
    val booleanArray = baseType("kotlin.BooleanArray")
    val byteArray = baseType("kotlin.ByteArray")
    val shortArray = baseType("kotlin.ShortArray")
    val longArray = baseType("kotlin.LongArray")
    val floatArray = baseType("kotlin.FloatArray")
    val ubyteArray = baseType("kotlin.UByteArray")
    val ushortArray = baseType("kotlin.UShortArray")
    val uintArray = baseType("kotlin.UIntArray")
    val ulongArray = baseType("kotlin.ULongArray")

    val intValue = field(intBox, "<boxed-value>", ValueType.I32)
    val throwableMessage = field(throwable, "message", ValueType.Ref(true, string.local))
    val throwableCause = field(throwable, "cause", ValueType.Ref(true, throwable.local))
    val booleanValue = field(booleanBox, "<boxed-value>", ValueType.Bool)
    val longValue = field(longBox, "<boxed-value>", ValueType.I64)
    val floatValue = field(floatBox, "<boxed-value>", ValueType.F32)
    val doubleValue = field(doubleBox, "<boxed-value>", ValueType.F64)
    val charValue = field(charBox, "<boxed-value>", ValueType.Char)
    val unitInstance = field(unit, "INSTANCE", ValueType.Ref(false, unit.local), static = true)
    val anyToString = method(any, "toString", ValueType.Ref(false, string.imported))
    val anyHashCode = method(any, "hashCode", ValueType.I32)
    val anyEquals = method(any, "equals", ValueType.Bool, ValueType.Ref(true, any.imported))
    val anyMethods = listOf(anyToString, anyHashCode, anyEquals)
    val byteValue = field(byteBox, "<boxed-value>", ValueType.I32)
    val shortValue = field(shortBox, "<boxed-value>", ValueType.I32)
    val ubyteValue = field(ubyteBox, "<boxed-value>", ValueType.I32)
    val ushortValue = field(ushortBox, "<boxed-value>", ValueType.I32)
    val uintValue = field(uintBox, "<boxed-value>", ValueType.I32)
    val ulongValue = field(ulongBox, "<boxed-value>", ValueType.I64)

    val charSequence = baseType("kotlin.CharSequence")
    val charSequenceMethods =
        listOf(
            method(charSequence, "<get-length>", ValueType.I32),
            method(charSequence, "get", ValueType.Char, ValueType.I32),
            method(charSequence, "subSequence", ValueType.Ref(false, charSequence.imported), ValueType.I32, ValueType.I32),
        )
    val enumBase = baseType("kotlin.Enum")
    val enumName = field(enumBase, "name", ValueType.Ref(false, string.local))
    val enumOrdinal = field(enumBase, "ordinal", ValueType.I32)

    // These owners are appended after the base library's function signatures at runtime construction.
    val number = type("kotlin.Number")
    val comparable = type("kotlin.Comparable")
    val numberMethods =
        listOf(
            method(number, "toInt", ValueType.I32),
            method(number, "toLong", ValueType.I64),
            method(number, "toFloat", ValueType.F32),
            method(number, "toDouble", ValueType.F64),
            method(number, "toByte", ValueType.I32),
            method(number, "toShort", ValueType.I32),
        )
    val compareTo = method(comparable, "compareTo", ValueType.I32, ValueType.Ref(true, any.imported))

    val names = symbols.map { it.name }
    val baseTypes: List<BaseType> get() = types
    val baseFields: List<Field> get() = fields
    val size: Int get() = symbols.size
    val functionCount: Int get() = methods.size

    fun exceptionTypeOrNull(name: String?): BaseType? = exceptions[name]

    fun signatures(ids: Map<String, StringId>): List<NominalType.Function> =
        methods.map { NominalType.Function(ids.getValue(it.name), false, it.result, it.parameters) }

    fun records(
        ids: Map<String, StringId>,
        libraryHash: ByteArray,
        functionTypeBase: Int,
    ): List<Import> =
        symbols.map { symbol ->
            val signature =
                when (symbol) {
                    is Type -> symbol.imported
                    is Field -> symbol.owner.imported
                    is Method -> TypeRef.Local(TypeId.of((functionTypeBase + symbol.signatureIndex).toUInt()))
                }
            Import(symbol.kind, ModuleId.of(1u), ids.getValue(symbol.name), signature, libraryHash)
        }
}
