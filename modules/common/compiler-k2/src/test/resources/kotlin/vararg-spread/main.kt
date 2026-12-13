/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

import kotlin.collections.*

class Trace {
    var order = 0
    fun mark(n: Int): Int { order = order * 10 + n; return n }
    fun take(xs: IntArray): IntArray { mark(2); return xs }
}

fun modify(vararg xs: Int): Int {
    val result = xs[0]
    xs[0] = 9
    return result
}

fun first(vararg values: Int): Int = values[0]

fun <T> last(vararg values: T): T = values[values.size - 1]

fun <T> forward(vararg values: T): T = last(*values)

value class Position(val x: Int, val y: Long)

fun main() {
    var before = 1
    val direct = intArrayOf(before, run { before = 2; before })
    check(direct[0] == 1 && direct[1] == 2)
    check(first(before, run { before = 3; before }) == 2)
    val set = setOf(before, run { before = 4; before })
    check(set.size == 2 && set.contains(3) && set.contains(4))
    val sum = before + run { before = 8; before }
    check(sum == 12) { "binary operands yielded $sum instead of 12" }
    val trace = Trace()
    val xs = intArrayOf(5, 6)
    val copied = intArrayOf(*xs)
    copied[0] = 9
    check(copied.size == 2 && copied[1] == 6 && xs[0] == 5)
    val result = intArrayOf(trace.mark(1), *trace.take(xs), trace.mark(3), *intArrayOf(), *xs)
    check(trace.order == 123 && result.size == 6)
    check(result[0] == 1 && result[1] == 5 && result[2] == 6 && result[3] == 3 && result[5] == 6)
    val snapshot = intArrayOf(*xs, run { xs[0] = 8; 7 })
    check(snapshot[0] == 5 && snapshot[2] == 7 && xs[0] == 8)
    xs[0] = 5
    check(modify(*xs) == 5 && xs[0] == 5)
    check(intArrayOf(*intArrayOf()).size == 0)
    val bytes = UByteArray(2048) { it.toUByte() }
    val packedBytes = ubyteArrayOf(7u, *bytes, 9u)
    check(packedBytes.size == 2050 && packedBytes[256] == 255.toUByte() && packedBytes[2049] == 9.toUByte())
    val flags = booleanArrayOf(false, true)
    check(booleanArrayOf(*flags)[1])
    var current = 4
    val locals = intArrayOf(current, *xs, run { current = 7; current })
    check(locals[0] == 4 && locals[3] == 7)
    val shared = arrayOf(trace)
    check(last(*shared) === trace)
    val points = arrayOf(Position(3, 5L))
    check(listOf(*points)[0].y == 5L)
    val refs = arrayOf("one", "two")
    check(forward(*arrayOf(2L, 3L)) == 3L)
    check(last("zero", *refs) == "two")
    val nullable = arrayOf<String?>(null, *refs, null)
    check(nullable.size == 4 && nullable[0] == null && nullable[2] == "two" && nullable[3] == null)
    val dense = arrayOf(1, 2)
    val wide = arrayOf<Any>("zero", *dense)
    check(wide.size == 3 && wide[2] == 2)
    check(listOf<Any>(*dense, "end")[0] == 1)
    check(setOf("two", *refs).size == 2)
    check(mutableSetOf(*refs, "three").size == 3)
    val pairs = arrayOf("a" to 1, "b" to 2)
    check(mapOf(*pairs, "a" to 3)["a"] == 3)
    check(mutableMapOf("a" to 3, *pairs)["a"] == 1)
}
