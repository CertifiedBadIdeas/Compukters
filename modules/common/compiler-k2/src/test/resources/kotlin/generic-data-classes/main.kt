/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

data class Box<T>(val value: T)
data class Other<T>(val value: T)
data class Entry<A, B>(val key: A, val value: B)

data class Custom<T>(val value: T) {
    override fun equals(other: Any?): Boolean = this === other
    override fun hashCode(): Int = 17
    override fun toString(): String = "custom"
}

fun main() {
    val number = Box(1)
    val nullable = Box<Int?>(1)
    val absent = nullable.copy(value = null)
    val text = Box("one")
    val (n) = number
    val (s) = text
    val (missing) = absent
    check(n == 1 && s == "one" && missing == null)
    check(number.copy() == number && number.copy() !== number && number.copy(2).value == 2)
    check(text.copy(value = "two").value == "two")
    check(number.equals(nullable) && nullable.equals(number))
    check(number.hashCode() == nullable.hashCode() && number.hashCode() == 1)
    check(absent == Box<Int?>(null) && absent.hashCode() == 0)
    check(!number.equals(text) && !number.equals(Other(1)) && !absent.equals(null))
    check(number.toString() == "Box(value=1)" && text.toString() == "Box(value=one)" && absent.toString() == "Box(value=null)")
    val erased = Box<Any>(1)
    check(erased.equals(number) && number.equals(erased) && erased.hashCode() == number.hashCode())
    val array = intArrayOf(1, 2)
    val typedArray = Box(array)
    val erasedArray = Box<Any>(array)
    check(typedArray.equals(erasedArray) && typedArray.hashCode() == erasedArray.hashCode())
    check(!typedArray.equals(Box(intArrayOf(1, 2))))
    check(Box(Double.NaN).equals(Box<Any>(Double.NaN)))
    check(!Box(-0.0).equals(Box<Any>(0.0)))
    val custom = Custom(3)
    check(!custom.equals(custom.copy()) && custom.hashCode() == 17 && custom.toString() == "custom")
    val entry = Entry("count", number)
    val (key, value) = entry.copy(value = number.copy(2))
    check(key == "count" && value.value == 2 && entry.value.value == 1)
}
