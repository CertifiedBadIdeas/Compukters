/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.artifact.analysis

import ru.lazyhat.compukters.compiler.artifact.model.Block
import ru.lazyhat.compukters.compiler.artifact.model.Function
import ru.lazyhat.compukters.compiler.artifact.model.FunctionValue
import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.Module
import ru.lazyhat.compukters.compiler.artifact.model.RegisterId

/**
 * Build SSA names alongside the original registers. A phi always lives in the same
 * register as its incoming definitions, so the output needs no edge copies or new opcodes.
 */
internal object SsaValues {
    private const val MAX_BLOCK_VALUES = 65_536
    private const val MAX_INSTRUCTIONS = 8192
    private val placeholder = RegisterId.of(0u)

    fun lower(module: Module): Module {
        val blocks = module.blocks.toMutableList()
        val boundaries = mutableMapOf<Int, IntArray>()
        val anchors = module.debugAnchors()
        for (function in module.functions) {
            val count = function.blockCount.toInt()
            if (function.exceptionCount != 0u || count == 0 || function.values.isEmpty() ||
                count.toLong() * function.values.size > MAX_BLOCK_VALUES
            ) {
                continue
            }
            val first = function.firstBlock.value.toInt()
            val body = blocks.subList(first, first + count)
            if (body.sumOf { it.instructions.size.toLong() } > MAX_INSTRUCTIONS) continue
            Analysis(function, body, first).run(anchors, boundaries)
        }
        return module.copy(blocks = blocks, debug = module.relocateDebug(boundaries))
    }

    /** Definitions are distinct even when they have the same proven value number. */
    private class Definition(
        val number: Int,
        var inputs: List<Definition> = emptyList(),
    ) {
        var needed = false
    }

    private data class Expression(
        val type: FunctionValue,
        val operation: Instruction,
        val operands: List<Int>,
    )

    private class Analysis(
        val function: Function,
        val blocks: MutableList<Block>,
        val first: Int,
    ) {
        private val predecessors = List(blocks.size) { mutableListOf<Int>() }
        private val outputs = mutableListOf<Array<Definition>>()
        private val deferred = mutableMapOf<Int, Array<Definition>>()
        private val candidates = mutableMapOf<Pair<Int, Int>, Definition>()
        private val work = ArrayDeque<Definition>()
        private val expressions = mutableMapOf<Expression, Int>()
        private var next = 0

        fun run(
            anchors: Set<Pair<Int, Int>>,
            boundaries: MutableMap<Int, IntArray>,
        ) {
            val resume = BooleanArray(blocks.size)
            for ((index, block) in blocks.withIndex()) {
                val end = block.instructions.lastOrNull() ?: continue
                for (target in end.successors()) {
                    val to = target.value.toInt() - first
                    require(to in blocks.indices) { "successor outside function" }
                    predecessors[to] += index
                    if (end !is Instruction.Jump && end !is Instruction.Branch) resume[to] = true
                }
            }
            for ((index, block) in blocks.withIndex()) {
                val names = entry(index, resume[index])
                val holders = mutableMapOf<Int, RegisterId>()
                names.forEachIndexed { id, name -> holders.putIfAbsent(name.number, RegisterId.of(id.toUInt())) }
                val code =
                    block.instructions.mapIndexed { position, op ->
                        val key = first + index to position
                        rewrite(op, names, holders, key, key in anchors)
                    }
                blocks[index] = block.copy(instructions = code)
                outputs += names
            }

            // Complete cyclic phi operands only after every outgoing definition exists.
            deferred.forEach { (index, phis) ->
                phis.forEachIndexed { id, phi -> phi.inputs = predecessors[index].map { outputs[it][id] } }
            }
            while (work.isNotEmpty()) {
                val definition = work.removeLast()
                if (definition.needed) continue
                definition.needed = true
                work.addAll(definition.inputs)
            }
            for ((index, block) in blocks.withIndex()) {
                val positions = IntArray(block.instructions.size + 1)
                val code = mutableListOf<Instruction>()
                block.instructions.forEachIndexed { position, op ->
                    positions[position] = code.size
                    if (candidates[first + index to position]?.needed != false) code += op
                }
                if (code.size != block.instructions.size) {
                    positions[block.instructions.size] = code.size
                    boundaries[first + index] = positions
                    blocks[index] = block.copy(instructions = code)
                }
            }
        }

        private fun entry(
            index: Int,
            resume: Boolean,
        ): Array<Definition> {
            val incoming = predecessors[index]
            if (incoming.isEmpty()) return Array(function.values.size) { Definition(next++) }
            if (index == 0 || resume || incoming.any { it >= index }) {
                // A fresh number prevents carrying facts from an earlier iteration or task turn.
                return Array(function.values.size) { Definition(next++) }.also { deferred[index] = it.copyOf() }
            }
            if (incoming.size == 1) return outputs[incoming.single()].copyOf()
            return Array(function.values.size) { id ->
                val inputs = incoming.map { outputs[it][id] }
                val head = inputs.first()
                when {
                    inputs.all { it === head } -> head
                    inputs.all { it.number == head.number } -> Definition(head.number, inputs)
                    else -> Definition(next++, inputs)
                }
            }
        }

        private fun rewrite(
            op: Instruction,
            names: Array<Definition>,
            holders: MutableMap<Int, RegisterId>,
            key: Pair<Int, Int>,
            anchored: Boolean,
        ): Instruction {
            fun definition(id: RegisterId) = names[id.value.toInt()]

            fun type(id: RegisterId) = function.values[id.value.toInt()]
            val destination = op.writtenRegisters().singleOrNull()
            val reads = op.readRegisters()
            val value =
                when {
                    destination == null -> {
                        null
                    }

                    op is Instruction.Move && type(op.source) == type(destination) -> {
                        definition(op.source).number
                    }

                    op.reusable() -> {
                        // The operation retains its signedness, conversion flags, type operands
                        // and immediates. Input names are ordered, even for floating-point math.
                        val expression =
                            Expression(type(destination), op.remapRegisters { placeholder }, reads.map { definition(it).number })
                        expressions.getOrPut(expression) { next++ }
                    }

                    else -> {
                        next++
                    }
                }

            fun input(id: RegisterId): RegisterId {
                if (id == destination) return id
                val source = holders[definition(id).number] ?: return id
                return if (source != destination && type(source) == type(id)) source else id
            }

            val equivalent = value?.let(holders::get)
            val instruction =
                if (equivalent != null && destination != null && type(equivalent) == type(destination)) {
                    Instruction.Move(destination, equivalent)
                } else if (reads.any { input(it) != it }) {
                    op.remapRegisters(::input)
                } else {
                    op
                }
            val inputs = instruction.readRegisters().map(::definition)
            if (destination != null && value != null) {
                val result = Definition(value)
                if (!anchored && (instruction is Instruction.Move || instruction is Instruction.Const || instruction is Instruction.Null)) {
                    result.inputs = inputs
                    candidates[key] = result
                } else {
                    work.addAll(inputs)
                }
                holders.remove(definition(destination).number, destination)
                names[destination.value.toInt()] = result
                holders.putIfAbsent(value, destination)
            } else {
                work.addAll(inputs)
            }
            return instruction
        }
    }

    // Only successful computations already available on this path can be reused.
    // Heap accesses and calls are never value-numbered here.
    private fun Instruction.reusable(): Boolean =
        when (this) {
            is Instruction.Const, is Instruction.Null, is Instruction.Convert,
            is Instruction.Add, is Instruction.Subtract, is Instruction.Multiply,
            is Instruction.Divide, is Instruction.Remainder, is Instruction.BitAnd,
            is Instruction.BitOr, is Instruction.BitXor, is Instruction.ShiftLeft,
            is Instruction.ShiftRight, is Instruction.ShiftUnsigned, is Instruction.Equal,
            is Instruction.Less, is Instruction.LessOrEqual, is Instruction.Greater,
            is Instruction.GreaterOrEqual, is Instruction.RefEqual, is Instruction.RefNotEqual,
            is Instruction.IsType, is Instruction.CheckedCast, is Instruction.InlineComponent,
            -> true

            else -> false
        }
}
