/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.artifact.analysis

import ru.lazyhat.compukters.compiler.artifact.model.Block
import ru.lazyhat.compukters.compiler.artifact.model.BlockId
import ru.lazyhat.compukters.compiler.artifact.model.DebugEntry
import ru.lazyhat.compukters.compiler.artifact.model.DebugEntryId
import ru.lazyhat.compukters.compiler.artifact.model.Destination
import ru.lazyhat.compukters.compiler.artifact.model.ExceptionEntry
import ru.lazyhat.compukters.compiler.artifact.model.Function
import ru.lazyhat.compukters.compiler.artifact.model.FunctionFlag
import ru.lazyhat.compukters.compiler.artifact.model.FunctionId
import ru.lazyhat.compukters.compiler.artifact.model.FunctionRef
import ru.lazyhat.compukters.compiler.artifact.model.FunctionValue
import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.MetadataText
import ru.lazyhat.compukters.compiler.artifact.model.Module
import ru.lazyhat.compukters.compiler.artifact.model.ModuleKind
import ru.lazyhat.compukters.compiler.artifact.model.RegisterId
import ru.lazyhat.compukters.compiler.artifact.model.ScalarValueType
import ru.lazyhat.compukters.compiler.artifact.model.StringId
import ru.lazyhat.compukters.compiler.artifact.model.TypeId
import ru.lazyhat.compukters.compiler.artifact.model.TypeRef
import ru.lazyhat.compukters.compiler.artifact.model.ValueType
import kotlin.test.Test
import kotlin.test.assertEquals

class SsaValuesTest {
    private val a = RegisterId.of(0u)
    private val b = RegisterId.of(1u)
    private val condition = RegisterId.of(2u)
    private val x = RegisterId.of(3u)
    private val y = RegisterId.of(4u)
    private val z = RegisterId.of(5u)
    private val type = TypeRef.Local(TypeId.of(0u))
    private val call = FunctionRef.Local(FunctionId.of(1u))
    private val integer = FunctionValue.scalar(ValueType.I32)
    private val values = listOf(integer, integer, FunctionValue.scalar(ValueType.Bool), integer, integer, integer)

    @Test
    fun `propagates chained copies and reuses a typed expression`() {
        val sum = Instruction.Add(x, a, b)
        val code = listOf(sum, Instruction.Move(y, a), Instruction.Move(z, y), Instruction.Add(y, z, b), result(y))
        assertEquals(listOf(sum, result(x)), lower(code).single())
    }

    @Test
    fun `a copied value outlives its old register binding`() {
        val save = Instruction.Move(x, a)
        val overwrite = Instruction.Add(a, b, b)
        val code = listOf(save, overwrite, Instruction.Subtract(y, x, a), result(y))
        assertEquals(code, lower(code).single())
    }

    @Test
    fun `merges equal results from both arms but preserves a divergent phi`() {
        val start = listOf(Instruction.Branch(condition, block(1), block(2)))
        val plus = listOf(Instruction.Add(x, a, b), Instruction.Jump(block(3)))
        val minus = listOf(Instruction.Subtract(x, a, b), Instruction.Jump(block(3)))
        val join = listOf(Instruction.Add(y, a, b), Instruction.Multiply(z, x, y), result(z))
        val shared = lower(start, plus, plus, join)
        assertEquals(listOf(Instruction.Multiply(z, x, x), result(z)), shared.last())
        assertEquals(join, lower(start, plus, minus, join).last())
    }

    @Test
    fun `loop phi retains the initial and next iteration definitions`() {
        val start = listOf(Instruction.Move(x, a), Instruction.Jump(block(1)))
        val body = listOf(Instruction.Add(y, x, b), Instruction.Move(x, y), Instruction.Branch(condition, block(1), block(2)))
        val lowered = lower(start, body, listOf(result(x)))
        assertEquals(start, lowered.first())
        assertEquals(body, lowered[1])
        assertEquals(listOf(result(x)), lowered.last())
    }

    @Test
    fun `keeps operand order and signedness and preserves failing checks`() {
        val div = Instruction.Divide(ScalarValueType.I32, x, a, b)
        val repeated = div.copy(destination = y)
        assertEquals(listOf(div, result(x)), lower(listOf(div, repeated, result(y))).single())
        for (different in listOf(repeated.copy(left = b, right = a), repeated.copy(type = ScalarValueType.U32))) {
            val code = listOf(div, different, result(y))
            assertEquals(code, lower(code).single())
        }
        val checked = Instruction.CheckedCast(x, a, type)
        val ref = FunctionValue.scalar(ValueType.Ref(false, type))
        val refs = List(values.size) { ref }
        val code = listOf(checked, checked.copy(destination = y), result(y))
        assertEquals(listOf(checked, result(x)), lower(code, types = refs).single())
    }

    @Test
    fun `keeps effectful calls and requires separate proof on resume and handler edges`() {
        val first = Instruction.Call(Destination.Register(x), call, listOf(a))
        val second = Instruction.Call(Destination.Register(y), call, listOf(a))
        val calls = listOf(first, second, result(y))
        assertEquals(calls, lower(calls).single())
        val suspend = Instruction.CallSuspend(Destination.Unit, call, emptyList(), block(1))
        val start = listOf(Instruction.Move(x, a), suspend)
        val resume = listOf(result(x))
        assertEquals(listOf(start, resume), lower(start, resume))
        val handler = ExceptionEntry(FunctionId.of(0u), block(0), 1u, null, block(1), z)
        val guarded = listOf(Instruction.Move(x, a), Instruction.Jump(block(1)))
        assertEquals(listOf(guarded, resume), lower(guarded, resume, handlers = listOf(handler)))
    }

    @Test
    fun `retains inline anchors and maps source positions through removed copies`() {
        val code = listOf(Instruction.Move(x, a), Instruction.Move(y, x), result(y))
        val source =
            module(listOf(code), values, emptyList()).copy(
                debug =
                    (0u..2u).map {
                        DebugEntry(
                            FunctionId.of(0u),
                            block(0),
                            it,
                            it,
                            it + 1u,
                            if (it == 2u) DebugEntryId.of(0u) else null,
                            MetadataText.of("main.kt"),
                            it + 1u,
                            1u,
                        )
                    },
            )
        val lowered = SsaValues.lower(source)
        assertEquals(listOf(code[0], result(a)), lowered.blocks.single().instructions)
        assertEquals(listOf(0u, 1u), lowered.debug.map { it.instruction })
        assertEquals(listOf(1u, 3u), lowered.debug.map { it.sourceLine })
        assertEquals(DebugEntryId.of(0u), lowered.debug.last().inlineParent)
    }

    private fun result(id: RegisterId) = Instruction.Return(Destination.Register(id))

    private fun block(index: Int) = BlockId.of(index.toUInt())

    private fun lower(
        vararg code: List<Instruction>,
        types: List<FunctionValue> = values,
        handlers: List<ExceptionEntry> = emptyList(),
    ) = SsaValues.lower(module(code.toList(), types, handlers)).blocks.map(Block::instructions)

    private fun module(
        code: List<List<Instruction>>,
        types: List<FunctionValue>,
        handlers: List<ExceptionEntry>,
    ): Module {
        val name = StringId.of(0u)
        val function =
            Function(
                null,
                name,
                type,
                setOf(FunctionFlag.STATIC),
                types,
                3u,
                block(0),
                code.size.toUInt(),
                0u,
                handlers.size.toUInt(),
            )
        return Module(
            name,
            ModuleKind.APPLICATION,
            listOf(MetadataText.of("test")),
            functions = listOf(function),
            blocks = code.map { Block(FunctionId.of(0u), false, it) },
            exceptions = handlers,
        )
    }
}
