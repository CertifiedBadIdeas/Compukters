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
import ru.lazyhat.compukters.compiler.artifact.model.Function
import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.Module
import ru.lazyhat.compukters.compiler.artifact.model.RegisterId
import ru.lazyhat.compukters.compiler.artifact.model.ValueType
import ru.lazyhat.compukters.compiler.artifact.write.instructionFixedCost

/** A linker-local view. Preserve original IDs until the normal relocation and constant-pool freeze. */
internal class IntegerFacts(
    private val original: Module,
    private val blockBudget: UInt,
) {
    private val pool by lazy { original.constants.toMutableList() }
    private val ids by lazy {
        original.constants
            .withIndex()
            .associate { it.value to ConstantId.of(it.index.toUInt()) }
            .toMutableMap()
    }
    private val code by lazy { original.blocks.toMutableList() }
    private val declarations by lazy { original.functions.toMutableList() }
    private val anchors by lazy { original.debugAnchors() }
    private val anchoredBlocks by lazy { anchors.mapTo(mutableSetOf()) { it.first } }
    private val moved = mutableMapOf<Int, Pair<Int, Int>>()
    private val dropped = mutableSetOf<Pair<Int, Int>>()
    private val removed = mutableSetOf<Int>()
    private var changed = false

    val blocks get() = if (changed) code else original.blocks
    val constants get() = if (changed) pool else original.constants

    fun retained(block: Int): Boolean = block !in removed

    fun retained(entry: DebugEntry): Boolean {
        val id = entry.block.value.toInt()
        return (id !in removed || id in moved) && (id to entry.instruction.toInt()) !in dropped
    }

    fun relocationSource(): Module {
        if (!changed) return original
        val debug =
            original.debug.map { entry ->
                val (block, offset) = moved[entry.block.value.toInt()] ?: return@map entry
                entry.copy(block = BlockId.of(block.toUInt()), instruction = entry.instruction + offset.toUInt())
            }
        return original.copy(blocks = code, functions = declarations, constants = pool, debug = debug)
    }

    fun analyze(index: Int) {
        val function = original.functions[index]
        val count = function.blockCount.toInt()
        val first = function.firstBlock.value.toInt()
        if (function.exceptionCount != 0u || count == 0 || function.values.isEmpty() ||
            count.toLong() * function.values.size > 65536
        ) {
            return
        }
        val body = original.blocks.subList(first, first + count)
        val size = body.sumOf { it.instructions.size.toLong() }
        if (size > 8192) return
        val flow = Flow(function, body, first)
        if (!flow.solve()) return
        val dead = body.indices.filter { flow.entries[it] == null }.map { first + it }
        // Never orphan an inline-parent debug record.
        if (dead.any { it in anchoredBlocks }) return
        removed += dead
        var simplified = false
        for ((i, block) in body.withIndex()) {
            val input = flow.entries[i] ?: continue
            val state = State(input)
            val rewritten =
                block.instructions.map { op ->
                    val result = state.step(op)
                    when {
                        op is Instruction.Branch && result != null -> {
                            Instruction.Jump(if (result != 0) op.trueTarget else op.falseTarget)
                        }

                        result != null -> {
                            val dest = op.writtenRegisters().single()
                            val value =
                                if (function.values[dest.id].semanticType ==
                                    ValueType.Bool
                                ) {
                                    Constant.Bool(result != 0)
                                } else {
                                    Constant.I32(result)
                                }
                            val id = ids.getOrPut(value) { ConstantId.of(pool.size.toUInt()).also { pool += value } }
                            Instruction.Const(dest, id)
                        }

                        else -> {
                            op
                        }
                    }
                }
            if (rewritten != block.instructions) {
                if (block.instructions.last() is Instruction.Branch && rewritten.last() is Instruction.Jump) simplified = true
                code[first + i] = block.copy(instructions = rewritten)
                changed = true
            }
        }
        val merged = if (simplified) joinFallthroughs(function, first, count) else 0
        if (dead.isNotEmpty() || merged > 0) {
            // TemporaryRegisters and ReferenceLiveness rebuild all roots on the compact graph.
            declarations[index] = function.copy(blockCount = (count - dead.size - merged).toUInt(), safepointRoots = emptyList())
            changed = true
        }
    }

    // Fuse only adjacent surviving blocks. No new entry points, loop headers, allocation
    // boundaries or higher minimum slice cost may result from eliminating a guard.
    private fun joinFallthroughs(
        function: Function,
        first: Int,
        count: Int,
    ): Int {
        val incoming = IntArray(count)
        val live = (first until first + count).filter(::retained)
        for (index in live) {
            for (target in code[index].instructions.last().successors()) incoming[target.value.toInt() - first]++
        }
        var merged = 0
        var head = first
        for (i in 1 until live.size) {
            val tail = live[i - 1]
            val target = live[i]
            val left = code[head].instructions
            val right = code[target].instructions
            val jump = tail to original.blocks[tail].instructions.lastIndex
            if (incoming[target - first] == 1 && !code[target].loopHeaderSafepoint &&
                (left.last() as? Instruction.Jump)?.target?.value == target.toUInt() &&
                (original.blocks[tail].instructions.last() is Instruction.Branch || head != tail) &&
                jump !in anchors && mergeable(left, right, function)
            ) {
                dropped += jump
                moved[target] = head to left.lastIndex
                removed += target
                code[head] = code[head].copy(instructions = left.dropLast(1) + right)
                merged++
            } else {
                head = target
            }
        }
        return merged
    }

    private fun mergeable(
        left: List<Instruction>,
        right: List<Instruction>,
        function: Function,
    ): Boolean {
        val limit = minOf(blockBudget, 64u).toLong()
        if (left.size + right.size - 1 > limit) return false
        var cost = 0L
        for (op in left.dropLast(1) + right) {
            when (op) {
                is Instruction.Const, is Instruction.Move, is Instruction.Null, is Instruction.Add,
                is Instruction.Subtract, is Instruction.Multiply, is Instruction.BitAnd, is Instruction.BitOr,
                is Instruction.BitXor, is Instruction.ShiftLeft, is Instruction.ShiftRight, is Instruction.ShiftUnsigned,
                is Instruction.Less, is Instruction.LessOrEqual, is Instruction.Greater, is Instruction.GreaterOrEqual,
                is Instruction.Equal, is Instruction.ArrayLength, is Instruction.ArrayLoad, is Instruction.ArrayStore,
                is Instruction.Jump, is Instruction.Branch, is Instruction.Return,
                -> Unit

                else -> return false
            }
            cost += instructionFixedCost(op, function.values).toLong()
        }
        return cost <= limit
    }

    private val RegisterId.id get() = value.toInt()

    private inner class Flow(
        val function: Function,
        val body: List<Block>,
        val first: Int,
    ) {
        val entries = arrayOfNulls<Array<IntegerRange>>(body.size)
        private val queue = ArrayDeque<Int>()
        private val queued = BooleanArray(body.size)

        private fun unknown() = Array(function.values.size) { IntegerRange.ANY }

        private fun merge(
            from: Int,
            target: BlockId,
            values: Array<IntegerRange>,
        ) {
            val to = target.value.toInt() - first
            require(to in body.indices) { "successor outside function" }
            val entry = entries[to]
            var update = false
            if (entry == null) {
                entries[to] = values
                update = true
            } else {
                for (id in entry.indices) {
                    val union = entry[id].union(values[id], to <= from)
                    if (entry[id] != union) {
                        entry[id] = union
                        update = true
                    }
                }
            }
            if (update && !queued[to]) {
                queued[to] = true
                queue.addLast(to)
            }
        }

        // Widen growing loop bounds. No instruction changes until the worklist converges.
        fun solve(): Boolean {
            merge(-1, function.firstBlock, unknown())
            val visits = IntArray(body.size)
            while (queue.isNotEmpty()) {
                val index = queue.removeFirst()
                queued[index] = false
                if (++visits[index] > 12) return false
                val state = State(requireNotNull(entries[index]))
                val instructions = body[index].instructions
                for (op in instructions) state.step(op)
                when (val end = instructions.last()) {
                    is Instruction.Jump -> {
                        merge(index, end.target, state.values)
                    }

                    is Instruction.Branch -> {
                        val taken = state.values[end.condition.id].constant
                        if (taken != 0) merge(index, end.trueTarget, state.edge(end.condition, true))
                        if (taken == null || taken == 0) merge(index, end.falseTarget, state.edge(end.condition, false))
                    }

                    else -> {
                        end.successors().forEach { merge(index, it, unknown()) }
                    }
                }
            }
            return true
        }
    }

    private data class Predicate(
        val result: Int,
        val test: IntegerTest,
        val left: Int,
        val right: Int,
        val a: IntegerRange,
        val b: IntegerRange,
    )

    private inner class State(
        input: Array<IntegerRange>,
    ) {
        val values = input.copyOf()

        // Within a block a copied operand can outlive its register. Narrow only the same definition.
        private val names = IntArray(input.size) { it }
        private var next = input.size
        private var predicate: Predicate? = null

        fun edge(
            condition: RegisterId,
            yes: Boolean,
        ): Array<IntegerRange> {
            val output = values.copyOf()
            val test = predicate
            if (test != null && test.result == names[condition.id] && test.left != test.right) {
                val (left, right) = test.test.restrict(test.a, test.b, yes)
                for (id in names.indices) {
                    when (names[id]) {
                        test.left -> output[id] = left
                        test.right -> output[id] = right
                    }
                }
            }
            output[condition.id] = IntegerRange(if (yes) 1 else 0)
            return output
        }

        // Return a replacement only for a total operation or a length of a proven allocation.
        fun step(op: Instruction): Int? {
            if (op is Instruction.Branch) return values[op.condition.id].constant
            val writes = op.writtenRegisters()
            val destination = writes.singleOrNull()?.id
            if (destination == null) {
                for (id in writes) {
                    values[id.id] = IntegerRange.ANY
                    names[id.id] = next++
                }
                return null
            }
            val name = if (op is Instruction.Move) names[op.source.id] else next++
            val value =
                when (op) {
                    is Instruction.Const -> {
                        when (val literal = original.constants[op.constant.value.toInt()]) {
                            is Constant.I32 -> IntegerRange(literal.value)
                            is Constant.Bool -> IntegerRange(if (literal.value) 1 else 0)
                            else -> IntegerRange.ANY
                        }
                    }

                    is Instruction.Move -> {
                        values[op.source.id]
                    }

                    // Reference facts describe immutable lengths only. An unknown reference
                    // might be null, so its first length operation must still execute.
                    is Instruction.NewArray -> {
                        values[op.length.id].let { if (it.low >= 0) it else IntegerRange.LENGTH }
                    }

                    is Instruction.ArrayLength -> {
                        values[op.array.id].let { if (it.low >= 0) it else IntegerRange.LENGTH }
                    }

                    else -> {
                        val reads = op.readRegisters()
                        if (reads.size == 2) binary(op, reads[0].id, reads[1].id, name) else IntegerRange.ANY
                    }
                }
            names[destination] = name
            values[destination] = value
            return if (op is Instruction.Const || op is Instruction.Move || op is Instruction.NewArray) null else value.constant
        }

        private fun binary(
            op: Instruction,
            left: Int,
            right: Int,
            name: Int,
        ): IntegerRange {
            val a = values[left]
            val b = values[right]
            val test = IntegerTest.from(op) ?: return a.binary(op, b)
            val known = test.compare(a, b)
            if (known != null) return IntegerRange(if (known) 1 else 0)
            predicate = Predicate(name, test, names[left], names[right], a, b)
            return IntegerRange(0, 1)
        }
    }
}
