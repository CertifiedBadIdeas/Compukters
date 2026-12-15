/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.artifact.analysis

import ru.lazyhat.compukters.compiler.artifact.model.ArrayStorage
import ru.lazyhat.compukters.compiler.artifact.model.Block
import ru.lazyhat.compukters.compiler.artifact.model.ConstantId
import ru.lazyhat.compukters.compiler.artifact.model.FieldRef
import ru.lazyhat.compukters.compiler.artifact.model.Function
import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.Module
import ru.lazyhat.compukters.compiler.artifact.model.RegisterId
import ru.lazyhat.compukters.compiler.artifact.model.TypeRef
import ru.lazyhat.compukters.compiler.artifact.model.ValueType

/**
 * A successful access proves both the value and the checks for that exact address.
 * Replace subsequent reads with ordinary copies before liveness and register allocation.
 */
internal object HeapValueForwarding {
    private const val MAX_FACTS = 64
    private const val MAX_PENDING = 64

    fun lower(
        module: Module,
        storage: (TypeRef) -> ArrayStorage?,
    ): Module {
        val blocks = module.blocks.toMutableList()
        val arrays = mutableMapOf<TypeRef, Boolean>()
        for (function in module.functions) {
            // A handler can enter with the state from any throwing instruction in its protected range.
            if (function.exceptionCount != 0u || function.blockCount == 0u) continue
            analyze(function, blocks) { array ->
                val type = (function.values[array.value.toInt()].semanticType as? ValueType.Ref)?.type
                type != null &&
                    arrays.getOrPut(type) {
                        when (storage(type)) {
                            ArrayStorage.NATURAL, ArrayStorage.U32, ArrayStorage.U64 -> true
                            else -> false
                        }
                    }
            }
        }
        return module.copy(blocks = blocks)
    }

    private fun analyze(
        function: Function,
        blocks: MutableList<Block>,
        exactStore: (RegisterId) -> Boolean,
    ) {
        val first = function.firstBlock.value.toInt()
        val range = first until first + function.blockCount.toInt()
        if (range.none { block ->
                blocks[block].instructions.any {
                    it is Instruction.ArrayLength || it is Instruction.ArrayLoad || it is Instruction.FieldGet
                }
            }
        ) {
            return
        }
        // Only remember copies that could feed root(), directly or through another Move.
        // Scalar arithmetic temporaries are already handled by SsaValues.
        val relevant = BooleanArray(function.values.size)
        val reset = BooleanArray(function.blockCount.toInt())
        // Forward edges form a DAG in layout order. A backedge or resume edge forces
        // an empty entry regardless of what the other predecessors prove.
        for (index in range) {
            val block = blocks[index]
            for (op in block.instructions) {
                if (op is Instruction.Move || op is Instruction.ArrayLoad || op is Instruction.ArrayStore ||
                    op is Instruction.ArrayLength || op is Instruction.FieldGet || op is Instruction.FieldSet
                ) {
                    for (id in op.readRegisters()) relevant[id.value.toInt()] = true
                }
            }
            if (block.loopHeaderSafepoint) reset[index - first] = true
            val end = block.instructions.lastOrNull() ?: continue
            for (target in end.successors()) {
                val next = target.value.toInt()
                require(next in range) { "successor outside function" }
                if (next <= index || (end !is Instruction.Jump && end !is Instruction.Branch)) reset[next - first] = true
            }
        }
        val pending = mutableMapOf<Int, State>()
        for (index in range) {
            val state = pending.remove(index) ?: State(relevant)
            val block = blocks[index]
            var changed: MutableList<Instruction>? = null
            block.instructions.forEachIndexed { position, op ->
                val lowered = state.transfer(op, function, exactStore)
                if (lowered !== op) {
                    val code = changed ?: block.instructions.toMutableList().also { changed = it }
                    code[position] = lowered
                }
            }
            changed?.let { blocks[index] = block.copy(instructions = it) }
            val end = block.instructions.lastOrNull() ?: continue
            for (target in end.successors()) {
                val next = target.value.toInt()
                if (reset[next - first]) continue
                val incoming = pending[next]
                when {
                    incoming != null -> incoming.intersect(state)
                    pending.size < MAX_PENDING -> pending[next] = state.snapshot()
                    else -> reset[next - first] = true
                }
            }
        }
    }

    /** No field or index denotes the immutable length of an array. */
    private data class Address(
        val receiver: RegisterId,
        val field: FieldRef? = null,
        val index: RegisterId? = null,
    )

    private class State(
        private val relevant: BooleanArray,
    ) {
        private val aliases = mutableMapOf<RegisterId, RegisterId>()
        private val constants = mutableMapOf<ConstantId, RegisterId>()
        private val available = mutableMapOf<Address, RegisterId>()

        fun snapshot(): State =
            State(relevant).also {
                it.aliases.putAll(aliases)
                it.constants.putAll(constants)
                it.available.putAll(available)
            }

        fun intersect(other: State) {
            aliases.entries.retainAll(other.aliases.entries)
            constants.entries.retainAll(other.constants.entries)
            available.entries.retainAll(other.available.entries)
        }

        private fun clear() {
            aliases.clear()
            constants.clear()
            available.clear()
        }

        private fun root(id: RegisterId): RegisterId = aliases[id] ?: id

        private fun kill(id: RegisterId) {
            aliases.remove(id)
            aliases.values.removeAll { it == id }
            constants.values.removeAll { it == id }
            available.entries.removeAll { (address, value) -> address.receiver == id || address.index == id || value == id }
        }

        fun transfer(
            op: Instruction,
            function: Function,
            exactStore: (RegisterId) -> Boolean,
        ): Instruction {
            val result = applyInstruction(op, function, exactStore)
            // One instruction adds at most one fact. Drop an old copy first:
            // repeated literal indices still need the same canonical register.
            if (available.size + aliases.size + constants.size > MAX_FACTS) {
                when {
                    aliases.isNotEmpty() -> aliases.remove(aliases.keys.first())
                    constants.isNotEmpty() -> constants.remove(constants.keys.first())
                    else -> available.remove(available.keys.first())
                }
            }
            return result
        }

        private fun applyInstruction(
            op: Instruction,
            function: Function,
            exactStore: (RegisterId) -> Boolean,
        ): Instruction {
            fun load(
                address: Address,
                destination: RegisterId,
            ): Instruction {
                val source = available[address]
                kill(destination)
                if (source != null && function.values[source.value.toInt()] == function.values[destination.value.toInt()]) {
                    if (source != destination && relevant[destination.value.toInt()]) aliases[destination] = source
                    return Instruction.Move(destination, source)
                }
                if (address.receiver != destination && address.index != destination) available[address] = destination
                return op
            }

            when (op) {
                is Instruction.Move -> {
                    val source = root(op.source)
                    kill(op.destination)
                    if (source != op.destination && relevant[op.destination.value.toInt()]) aliases[op.destination] = source
                }

                is Instruction.Const -> {
                    kill(op.destination)
                    if (relevant[op.destination.value.toInt()]) {
                        val source = constants.getOrPut(op.constant) { op.destination }
                        if (source != op.destination) aliases[op.destination] = source
                    }
                }

                is Instruction.ArrayLength -> {
                    return load(Address(root(op.array)), op.destination)
                }

                is Instruction.ArrayLoad -> {
                    return load(Address(root(op.array), index = root(op.index)), op.destination)
                }

                is Instruction.FieldGet -> {
                    return load(Address(root(op.receiver), field = op.field), op.destination)
                }

                is Instruction.ArrayStore -> {
                    // Different registers and indices may refer to exactly the same slot.
                    available.keys.removeAll { it.index != null }
                    if (exactStore(op.array)) available[Address(root(op.array), index = root(op.index))] = root(op.value)
                }

                is Instruction.FieldSet -> {
                    // Local field IDs are unique. Multiple imports may resolve to the same field.
                    available.keys.removeAll {
                        it.field != null && (it.field == op.field || it.field is FieldRef.Imported || op.field is FieldRef.Imported)
                    }
                    available[Address(root(op.receiver), field = op.field)] = root(op.value)
                }

                is Instruction.ArrayCopy -> {
                    available.keys.removeAll { it.index != null }
                }

                is Instruction.Null, is Instruction.Convert, is Instruction.CheckedCast, is Instruction.IsType,
                is Instruction.InlineConstruct, is Instruction.InlineComponent, is Instruction.ValueHash,
                is Instruction.MathUnary, is Instruction.MathBinary, is Instruction.MatrixMath,
                is Instruction.Add, is Instruction.Subtract, is Instruction.Multiply, is Instruction.Divide,
                is Instruction.Remainder, is Instruction.BitAnd, is Instruction.BitOr, is Instruction.BitXor,
                is Instruction.ShiftLeft, is Instruction.ShiftRight, is Instruction.ShiftUnsigned,
                is Instruction.Equal, is Instruction.RefEqual, is Instruction.RefNotEqual,
                is Instruction.Less, is Instruction.LessOrEqual, is Instruction.Greater, is Instruction.GreaterOrEqual,
                is Instruction.Jump, is Instruction.Branch,
                -> {
                    op.writtenRegisters().forEach(::kill)
                }

                else -> {
                    // Unknown operations, calls, class initialization, task operations and allocations are barriers.
                    clear()
                }
            }
            return op
        }
    }
}
