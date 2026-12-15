/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.artifact.analysis

import ru.lazyhat.compukters.compiler.artifact.model.ArrayStorage
import ru.lazyhat.compukters.compiler.artifact.model.Block
import ru.lazyhat.compukters.compiler.artifact.model.BlockId
import ru.lazyhat.compukters.compiler.artifact.model.ConstantId
import ru.lazyhat.compukters.compiler.artifact.model.Destination
import ru.lazyhat.compukters.compiler.artifact.model.ExceptionEntry
import ru.lazyhat.compukters.compiler.artifact.model.FieldId
import ru.lazyhat.compukters.compiler.artifact.model.FieldRef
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
import ru.lazyhat.compukters.compiler.artifact.model.StringId
import ru.lazyhat.compukters.compiler.artifact.model.TypeId
import ru.lazyhat.compukters.compiler.artifact.model.TypeRef
import ru.lazyhat.compukters.compiler.artifact.model.ValueType
import kotlin.test.Test
import kotlin.test.assertEquals

class HeapValueForwardingTest {
    private val type = TypeRef.Local(TypeId.of(0u))
    private val ref = FunctionValue.scalar(ValueType.Ref(false, type))
    private val integer = FunctionValue.scalar(ValueType.I32)
    private val receiver = RegisterId.of(0u)
    private val other = RegisterId.of(1u)
    private val index = RegisterId.of(2u)
    private val input = RegisterId.of(3u)
    private val output = RegisterId.of(4u)
    private val condition = RegisterId.of(5u)
    private val field = FieldRef.Local(FieldId.of(0u))
    private val store = Instruction.FieldSet(receiver, field, input)
    private val read = Instruction.FieldGet(output, receiver, field)
    private val load = Instruction.ArrayLoad(output, receiver, index)
    private val write = Instruction.ArrayStore(receiver, index, input)
    private val forwarded = Instruction.Move(output, input)
    private val end = Instruction.Return(Destination.Register(output))
    private val target = FunctionRef.Local(FunctionId.of(1u))

    @Test
    fun `retains first check and follows copied receivers and equivalent index constants`() {
        val c = ConstantId.of(0u)
        val first = Instruction.ArrayLoad(input, receiver, index)
        val code =
            listOf(
                Instruction.Const(index, c),
                first,
                Instruction.Move(other, receiver),
                Instruction.Const(output, c),
                Instruction.ArrayLoad(output, other, output),
                end,
            )
        assertEquals(code.take(4) + forwarded + end, lower(code))
    }

    @Test
    fun `intersects both sides of a branch and invalidates a potentially aliased store`() {
        val split = listOf(store, Instruction.Branch(condition, block(1), block(2)))
        val jump = Instruction.Jump(block(3))
        val join = listOf(read, end)
        val unrelated = store.copy(receiver = other, field = FieldRef.Local(FieldId.of(1u)))
        assertEquals(forwarded, lower(split, listOf(jump), listOf(unrelated, jump), join).first())
        assertEquals(read, lower(split, listOf(jump), listOf(store.copy(receiver = other), jump), join).first())
        assertEquals(read, lower(split, listOf(jump), listOf(Instruction.Move(input, index), jump), join).first())
    }

    @Test
    fun `does not reuse values at loop headers handlers or resumes`() {
        val enter = listOf(store, Instruction.Jump(block(1)))
        val loop = listOf(read, Instruction.Branch(condition, block(1), block(2)))
        val exit = listOf(read, end)
        assertEquals(read, lower(enter, loop, exit, inspect = 1).first())
        val suspend = Instruction.CallSuspend(Destination.Unit, target, emptyList(), block(2))
        assertEquals(read, lower(listOf(store, Instruction.Branch(condition, block(1), block(2))), listOf(suspend), exit).first())
        val handler = ExceptionEntry(FunctionId.of(0u), block(0), 1u, null, block(1), other)
        assertEquals(exit, lower(enter, exit, handlers = listOf(handler)))
    }

    @Test
    fun `retains calls writes and reads after changed addresses or values`() {
        val call = Instruction.Call(Destination.Unit, target, listOf(other))
        for (barrier in listOf(call, Instruction.Move(receiver, other), Instruction.Move(input, index))) {
            val code = listOf(store, barrier, read, end)
            assertEquals(code, lower(code))
        }
        for (barrier in listOf(
            Instruction.Move(index, input),
            write.copy(array = other),
            Instruction.ArrayCopy(other, receiver, index, index, input),
        )) {
            val code = listOf(write, barrier, load, end)
            assertEquals(code, lower(code))
        }
    }

    @Test
    fun `keeps array stores and only forwards exact representations`() {
        val code = listOf(write, load, end)
        assertEquals(listOf(write, forwarded, end), lower(code))
        for (storage in listOf(ArrayStorage.I8, ArrayStorage.I16, ArrayStorage.U8, ArrayStorage.U16, null)) {
            assertEquals(code, lower(code, storage = storage))
        }
        val length = Instruction.ArrayLength(input, receiver)
        val replace = write.copy(array = other)
        assertEquals(listOf(length, replace, forwarded, end), lower(listOf(length, replace, length.copy(destination = output), end)))
    }

    @Test
    fun `constant pressure keeps recent heap proofs but still respects intervening writes`() {
        val constants = List(80) { Instruction.Const(RegisterId.of(6u + it.toUInt()), ConstantId.of(it.toUInt())) }
        val checked = load.copy(destination = input)
        val before = listOf(checked) + constants
        val tail = constants.map { load.copy(index = it.destination) } + end
        assertEquals(forwarded, lower(before + load + tail, extra = constants.size)[before.size])
        val modified = before + write.copy(array = other) + load + tail
        assertEquals(modified, lower(modified, extra = constants.size))
    }

    private fun block(index: Int) = BlockId.of(index.toUInt())

    private fun lower(
        vararg code: List<Instruction>,
        storage: ArrayStorage? = ArrayStorage.NATURAL,
        handlers: List<ExceptionEntry> = emptyList(),
        inspect: Int = code.lastIndex,
        extra: Int = 0,
    ): List<Instruction> {
        val name = StringId.of(0u)
        val function =
            Function(
                null,
                name,
                type,
                setOf(FunctionFlag.STATIC),
                listOf(ref, ref, integer, integer, integer, FunctionValue.scalar(ValueType.Bool)) + List(extra) { integer },
                6u,
                block(0),
                code.size.toUInt(),
                0u,
                handlers.size.toUInt(),
            )
        val module =
            Module(
                name,
                ModuleKind.APPLICATION,
                listOf(MetadataText.of("test")),
                functions = listOf(function),
                blocks = code.map { Block(FunctionId.of(0u), false, it) },
                exceptions = handlers,
            )
        return HeapValueForwarding.lower(module) { storage }.blocks[inspect].instructions
    }
}
