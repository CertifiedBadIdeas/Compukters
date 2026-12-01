/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.ir.symbols.IrClassSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrSimpleType
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.util.fqNameWhenAvailable
import ru.lazyhat.compukters.compiler.artifact.model.ArrayStorage
import ru.lazyhat.compukters.compiler.artifact.model.OrderedScalarValueType
import ru.lazyhat.compukters.compiler.artifact.model.ScalarValueType
import ru.lazyhat.compukters.compiler.artifact.model.StringValueType
import ru.lazyhat.compukters.compiler.artifact.model.ValueType

/** Canonical primitive identity shared by scalar, box, array and collection lowering. */
internal enum class GuestPrimitive(
    val payload: RuntimeImports.Field,
    val array: RuntimeImports.BaseType,
    val arrayStorage: ArrayStorage = ArrayStorage.NATURAL,
) {
    INT(RuntimeImports.intValue, RuntimeImports.intArray),
    BOOLEAN(RuntimeImports.booleanValue, RuntimeImports.booleanArray),
    LONG(RuntimeImports.longValue, RuntimeImports.longArray),
    FLOAT(RuntimeImports.floatValue, RuntimeImports.floatArray),
    DOUBLE(RuntimeImports.doubleValue, RuntimeImports.doubleArray),
    CHAR(RuntimeImports.charValue, RuntimeImports.charArray),
    BYTE(RuntimeImports.byteValue, RuntimeImports.byteArray, ArrayStorage.I8),
    SHORT(RuntimeImports.shortValue, RuntimeImports.shortArray, ArrayStorage.I16),
    UBYTE(RuntimeImports.ubyteValue, RuntimeImports.ubyteArray, ArrayStorage.U8),
    USHORT(RuntimeImports.ushortValue, RuntimeImports.ushortArray, ArrayStorage.U16),
    UINT(RuntimeImports.uintValue, RuntimeImports.uintArray, ArrayStorage.U32),
    ULONG(RuntimeImports.ulongValue, RuntimeImports.ulongArray, ArrayStorage.U64),
    ;

    val scalar: ValueType get() = payload.valueType
    val box: RuntimeImports.BaseType get() = payload.owner
    val sourceName: String = box.name.substringAfterLast('.')
    val qualifiedName: String get() = box.name
    val arrayName: String get() = array.name
    val arrayFactory: String get() = "kotlin.${sourceName.lowercase()}ArrayOf"
    val unsigned: Boolean get() = this == UBYTE || this == USHORT || this == UINT || this == ULONG
    val numeric: Boolean get() = this != BOOLEAN && this != CHAR
    val narrowBits: Int? get() =
        when (this) {
            BYTE, UBYTE -> 8
            SHORT, USHORT -> 16
            else -> null
        }

    val scalarForm: ScalarValueType get() =
        when (scalar) {
            ValueType.I32 -> if (unsigned) ScalarValueType.U32 else ScalarValueType.I32
            ValueType.I64 -> if (unsigned) ScalarValueType.U64 else ScalarValueType.I64
            ValueType.F32 -> ScalarValueType.F32
            ValueType.F64 -> ScalarValueType.F64
            ValueType.Bool -> ScalarValueType.BOOL
            ValueType.Char -> ScalarValueType.CHAR
            else -> error("unsupported primitive scalar")
        }
    val orderedForm: OrderedScalarValueType get() =
        OrderedScalarValueType
            .valueOf(scalarForm.name)
    val stringForm: StringValueType get() =
        StringValueType
            .valueOf(scalarForm.name)

    companion object {
        private val scalars = entries.associateBy { it.qualifiedName }
        private val arrays = entries.associateBy { it.arrayName }

        fun promote(primitives: List<GuestPrimitive>): GuestPrimitive =
            when {
                DOUBLE in primitives -> DOUBLE
                FLOAT in primitives -> FLOAT
                ULONG in primitives -> ULONG
                LONG in primitives -> LONG
                primitives.any { it.unsigned } -> UINT
                else -> INT
            }

        @OptIn(UnsafeDuringIrConstructionAPI::class)
        fun scalar(type: IrType): GuestPrimitive? = scalars[qualifiedName(type)]

        @OptIn(UnsafeDuringIrConstructionAPI::class)
        fun array(type: IrType): GuestPrimitive? = arrays[qualifiedName(type)]

        @OptIn(UnsafeDuringIrConstructionAPI::class)
        private fun qualifiedName(type: IrType): String? =
            ((type as? IrSimpleType)?.classifier as? IrClassSymbol)?.owner?.fqNameWhenAvailable?.asString()
    }
}
