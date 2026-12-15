/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.artifact.analysis

import ru.lazyhat.compukters.compiler.artifact.model.Block
import ru.lazyhat.compukters.compiler.artifact.model.BlockId
import ru.lazyhat.compukters.compiler.artifact.model.Constant
import ru.lazyhat.compukters.compiler.artifact.model.ConstantId
import ru.lazyhat.compukters.compiler.artifact.model.DebugEntry
import ru.lazyhat.compukters.compiler.artifact.model.DebugEntryId
import ru.lazyhat.compukters.compiler.artifact.model.Destination
import ru.lazyhat.compukters.compiler.artifact.model.Function
import ru.lazyhat.compukters.compiler.artifact.model.FunctionFlag
import ru.lazyhat.compukters.compiler.artifact.model.FunctionId
import ru.lazyhat.compukters.compiler.artifact.model.FunctionValue
import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.MetadataText
import ru.lazyhat.compukters.compiler.artifact.model.Module
import ru.lazyhat.compukters.compiler.artifact.model.ModuleKind
import ru.lazyhat.compukters.compiler.artifact.model.OrderedScalarValueType
import ru.lazyhat.compukters.compiler.artifact.model.RegisterId
import ru.lazyhat.compukters.compiler.artifact.model.ScalarValueType
import ru.lazyhat.compukters.compiler.artifact.model.StringId
import ru.lazyhat.compukters.compiler.artifact.model.TypeId
import ru.lazyhat.compukters.compiler.artifact.model.TypeRef
import ru.lazyhat.compukters.compiler.artifact.model.ValueType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IntegerFactsTest {
    private val a = RegisterId.of(0u)
    private val b = RegisterId.of(1u)
    private val flag = RegisterId.of(2u)
    private val owner = FunctionId.of(0u)
    private val one = Instruction.Const(b, ConstantId.of(0u))
    private val done = Instruction.Return(Destination.Unit)
    private val test = Instruction.Less(OrderedScalarValueType.I32, flag, a, b)

    @Test
    fun `signed intervals include concrete extrema and wrapping results`() {
        val points = listOf(Int.MIN_VALUE, Int.MIN_VALUE + 1, -3, -1, 0, 1, 3, 31, 32, Int.MAX_VALUE - 1, Int.MAX_VALUE)
        val ranges = points.flatMap { low -> points.filter { it >= low }.map { IntegerRange(low, it) } }
        for (x in ranges) {
            for (y in ranges) {
                val sum = x.binary(Instruction.Add(a, a, b), y)
                val difference = x.binary(Instruction.Subtract(a, a, b), y)
                val product = x.binary(Instruction.Multiply(a, a, b), y)
                val mask = x.binary(Instruction.BitAnd(a, a, b), y)
                for (i in listOf(x.low, x.high)) {
                    for (j in listOf(y.low, y.high)) {
                        assertTrue(i + j in sum.low..sum.high)
                        assertTrue(i - j in difference.low..difference.high)
                        assertTrue(i * j in product.low..product.high)
                        assertTrue((i and j) in mask.low..mask.high)
                        for (op in IntegerTest.entries) {
                            val actual =
                                when (op) {
                                    IntegerTest.LT -> i < j
                                    IntegerTest.GT -> i > j
                                    IntegerTest.LE -> i <= j
                                    IntegerTest.GE -> i >= j
                                    IntegerTest.EQ -> i == j
                                }
                            val known = op.compare(x, y)
                            if (known == null) {
                                val (left, right) = op.restrict(x, y, actual)
                                assertTrue(i in left.low..left.high && j in right.low..right.high)
                            } else {
                                assertEquals(actual, known)
                            }
                        }
                    }
                }
            }
        }
        assertEquals(Int.MIN_VALUE, IntegerRange(Int.MAX_VALUE).binary(Instruction.Add(a, a, b), IntegerRange(1)).constant)
        assertEquals(Int.MIN_VALUE, IntegerRange(1).binary(Instruction.ShiftLeft(ScalarValueType.I32, a, a, b), IntegerRange(-1)).constant)
        assertNull(IntegerTest.from(test.copy(type = OrderedScalarValueType.U32)))
        assertNull(IntegerRange(1).binary(Instruction.Divide(a, a, b), IntegerRange(0)).constant)
    }

    @Test
    fun `branch predicate follows a snapshot and cannot narrow an overwritten operand`() {
        val start = listOf(one, test, Instruction.Move(a, b), branch(1, 2))
        val next = listOf(test, branch(2, 3))
        val plan = lower(start, next, listOf(done), listOf(done))
        assertEquals(Instruction.Jump(block(3)), plan.blocks[1].instructions.last())
        assertTrue(plan.retained(2))
    }

    @Test
    fun `a widening loop and a resumed task cannot inherit an initial constant`() {
        val start = listOf(one, Instruction.Move(a, b), Instruction.Jump(block(1)))
        val condition = listOf(Instruction.Equal(ScalarValueType.I32, flag, a, b), branch(2, 3))
        val body = listOf(Instruction.Add(a, a, b), Instruction.Jump(block(1)))
        val loop = lower(start, condition, body, listOf(done))
        assertEquals(condition, loop.blocks[1].instructions)
        val resume = lower(listOf(one, Instruction.TaskJoin(Destination.Unit, a, block(1))), listOf(Instruction.Add(a, b, b), done))
        assertTrue(resume.blocks[1].instructions.first() is Instruction.Add)
    }

    @Test
    fun `folding respects exception regions allocation boundaries budget and debug parents`() {
        val first = listOf(one, Instruction.Move(a, b), test, branch(2, 1))
        val second = listOf(Instruction.Add(a, b, b), done)
        val normal = lower(first, second, listOf(done))
        assertFalse(normal.retained(1))
        assertFalse(normal.retained(2))
        assertEquals(done, normal.blocks[0].instructions.last())
        val budget = lower(first, second, listOf(done), budget = 1u)
        assertTrue(budget.retained(1))
        assertFalse(budget.retained(2))
        val allocation = lower(first, listOf(Instruction.NewArray(a, TypeRef.Local(TypeId.of(0u)), b), done), listOf(done))
        assertTrue(allocation.retained(1))
        val guarded = lower(first, second, listOf(done), handlers = 1u)
        assertEquals(first, guarded.blocks[0].instructions)
        val source = DebugEntry(owner, block(0), 3u, 0u, 1u, null, MetadataText.of("main.kt"), 1u, 1u)
        val inner = source.copy(block = block(1), instruction = 0u, inlineParent = DebugEntryId.of(0u))
        val anchored = lower(first, second, listOf(done), debug = listOf(source, inner))
        assertTrue(anchored.retained(1))
        assertTrue(anchored.retained(source))
        val moved = lower(first, second, listOf(done), debug = listOf(source, inner.copy(inlineParent = null)))
        assertFalse(moved.retained(source))
        assertTrue(moved.retained(inner))
        assertEquals(
            block(0),
            moved
                .relocationSource()
                .debug
                .last()
                .block,
        )
        assertEquals(
            3u,
            moved
                .relocationSource()
                .debug
                .last()
                .instruction,
        )
    }

    private fun block(id: Int) = BlockId.of(id.toUInt())

    private fun branch(
        yes: Int,
        no: Int,
    ) = Instruction.Branch(flag, block(yes), block(no))

    private fun lower(
        vararg code: List<Instruction>,
        budget: UInt = 64u,
        handlers: UInt = 0u,
        debug: List<DebugEntry> = emptyList(),
    ): IntegerFacts {
        val name = StringId.of(0u)
        val integer = FunctionValue.scalar(ValueType.I32)
        val function =
            Function(
                null,
                name,
                TypeRef.Local(TypeId.of(0u)),
                setOf(FunctionFlag.STATIC),
                listOf(integer, integer, FunctionValue.scalar(ValueType.Bool)),
                1u,
                block(0),
                code.size.toUInt(),
                0u,
                handlers,
            )
        val module =
            Module(
                name,
                ModuleKind.APPLICATION,
                listOf(MetadataText.of("test")),
                constants = listOf(Constant.I32(1)),
                functions = listOf(function),
                blocks = code.map { Block(owner, false, it) },
                debug = debug,
            )
        return IntegerFacts(module, budget).also { it.analyze(0) }
    }
}
