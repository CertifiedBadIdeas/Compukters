/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.artifact.analysis

import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.OrderedScalarValueType
import ru.lazyhat.compukters.compiler.artifact.model.ScalarValueType

/** A closed signed Int interval. Exact arithmetic wraps, uncertain overflow loses the proof. */
internal data class IntegerRange(
    val low: Int,
    val high: Int = low,
) {
    val constant get() = low.takeIf { it == high }

    fun union(
        other: IntegerRange,
        widen: Boolean,
    ): IntegerRange {
        if (other.low >= low && other.high <= high) return this
        return IntegerRange(
            if (widen && other.low < low) Int.MIN_VALUE else minOf(low, other.low),
            if (widen && other.high > high) Int.MAX_VALUE else maxOf(high, other.high),
        )
    }

    fun binary(
        op: Instruction,
        b: IntegerRange,
    ): IntegerRange {
        val x = constant
        val y = b.constant
        if (x != null && y != null) {
            val value =
                when (op) {
                    is Instruction.Add -> if (op.type == ScalarValueType.I32) x + y else null
                    is Instruction.Subtract -> if (op.type == ScalarValueType.I32) x - y else null
                    is Instruction.Multiply -> if (op.type == ScalarValueType.I32) x * y else null
                    is Instruction.BitAnd -> if (op.type == ScalarValueType.I32) x and y else null
                    is Instruction.BitOr -> if (op.type == ScalarValueType.I32) x or y else null
                    is Instruction.BitXor -> if (op.type == ScalarValueType.I32) x xor y else null
                    is Instruction.ShiftLeft -> if (op.type == ScalarValueType.I32) x shl y else null
                    is Instruction.ShiftRight -> if (op.type == ScalarValueType.I32) x shr y else null
                    is Instruction.ShiftUnsigned -> if (op.type == ScalarValueType.I32) x ushr y else null
                    else -> null
                }
            if (value != null) return IntegerRange(value)
        }
        when (op) {
            is Instruction.Add -> {
                if (op.type == ScalarValueType.I32) return safe(low.toLong() + b.low, high.toLong() + b.high)
            }

            is Instruction.Subtract -> {
                if (op.type == ScalarValueType.I32) return safe(low.toLong() - b.high, high.toLong() - b.low)
            }

            is Instruction.Multiply -> {
                if (op.type == ScalarValueType.I32) {
                    val p = low.toLong() * b.low
                    val q = low.toLong() * b.high
                    val r = high.toLong() * b.low
                    val s = high.toLong() * b.high
                    return safe(minOf(p, q, r, s), maxOf(p, q, r, s))
                }
            }

            is Instruction.BitAnd -> {
                if (op.type == ScalarValueType.I32 && (low >= 0 || b.low >= 0)) {
                    return IntegerRange(0, minOf(if (low >= 0) high else Int.MAX_VALUE, if (b.low >= 0) b.high else Int.MAX_VALUE))
                }
            }

            else -> {
                Unit
            }
        }
        return ANY
    }

    companion object {
        val ANY = IntegerRange(Int.MIN_VALUE, Int.MAX_VALUE)
        val LENGTH = IntegerRange(0, Int.MAX_VALUE)

        private fun safe(
            low: Long,
            high: Long,
        ): IntegerRange = if (low >= Int.MIN_VALUE && high <= Int.MAX_VALUE) IntegerRange(low.toInt(), high.toInt()) else ANY
    }
}

internal enum class IntegerTest {
    LT,
    LE,
    GT,
    GE,
    EQ,
    ;

    fun compare(
        a: IntegerRange,
        b: IntegerRange,
    ): Boolean? =
        when (this) {
            LT -> decide(a.high < b.low, a.low >= b.high)
            LE -> decide(a.high <= b.low, a.low > b.high)
            GT -> LT.compare(b, a)
            GE -> LE.compare(b, a)
            EQ -> decide(a.constant != null && a == b, a.high < b.low || b.high < a.low)
        }

    private fun decide(
        yes: Boolean,
        no: Boolean,
    ): Boolean? =
        when {
            yes -> true
            no -> false
            else -> null
        }

    // Called only for an undecided test, hence both narrowed ranges have a value.
    fun restrict(
        a: IntegerRange,
        b: IntegerRange,
        yes: Boolean,
    ): Pair<IntegerRange, IntegerRange> {
        val relation =
            if (yes) {
                this
            } else {
                when (this) {
                    LT -> GE
                    LE -> GT
                    GT -> LE
                    GE -> LT
                    EQ -> return a to b
                }
            }
        if (relation == EQ) {
            val both = IntegerRange(maxOf(a.low, b.low), minOf(a.high, b.high))
            return both to both
        }
        val reverse = relation == GT || relation == GE
        val left = if (reverse) b else a
        val right = if (reverse) a else b
        val gap = if (relation == LT || relation == GT) 1 else 0
        val l = IntegerRange(left.low, minOf(left.high, right.high - gap))
        val r = IntegerRange(maxOf(right.low, left.low + gap), right.high)
        return if (reverse) r to l else l to r
    }

    companion object {
        fun from(op: Instruction): IntegerTest? =
            when (op) {
                is Instruction.Less -> LT.takeIf { op.type == OrderedScalarValueType.I32 }
                is Instruction.LessOrEqual -> LE.takeIf { op.type == OrderedScalarValueType.I32 }
                is Instruction.Greater -> GT.takeIf { op.type == OrderedScalarValueType.I32 }
                is Instruction.GreaterOrEqual -> GE.takeIf { op.type == OrderedScalarValueType.I32 }
                is Instruction.Equal -> EQ.takeIf { op.type == ScalarValueType.I32 || op.type == ScalarValueType.BOOL }
                else -> null
            }
    }
}
