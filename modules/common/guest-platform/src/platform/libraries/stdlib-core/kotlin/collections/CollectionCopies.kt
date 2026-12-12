/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package kotlin.collections

/** Returns a fresh list in iteration order. Elements retain their identity. */
public fun <T> Iterable<T>.toList(): List<T> = toMutableList()

/** Copies this iterable into an independent mutable list, preserving duplicates and nulls. */
public fun <T> Iterable<T>.toMutableList(): MutableList<T> {
    val result = ArrayList<T>()
    for (element in this) result.add(element)
    return result
}

/** Returns a fresh set of distinct elements. Hash iteration order is unspecified. */
public fun <T> Iterable<T>.toSet(): Set<T> = toMutableSet()

/** Copies distinct elements to a mutable hash set. Equal elements retain the first representative. */
public fun <T> Iterable<T>.toMutableSet(): MutableSet<T> {
    val result = HashSet<T>()
    for (element in this) result.add(element)
    return result
}

/** Returns a shallow copy of the associations in this map. */
public fun <K, V> Map<K, V>.toMap(): Map<K, V> = toMutableMap()

/** Returns a fresh mutable hash map containing the current associations, including null values. */
public fun <K, V> Map<K, V>.toMutableMap(): MutableMap<K, V> {
    val result = HashMap<K, V>(size)
    result.putAll(this)
    return result
}

/** Copies each association from [from], replacing the value of an existing equal key. */
public fun <K, V> MutableMap<K, V>.putAll(from: Map<K, V>) {
    if (this === from) return
    for (entry in from.entries) put(entry.key, entry.value)
}

/** Builds a hash map from pairs in iteration order. The last value for each equal key wins. */
public fun <K, V> Iterable<Pair<K, V>>.toMap(): Map<K, V> {
    val result = HashMap<K, V>()
    for (pair in this) result.put(pair.first, pair.second)
    return result
}

/** Checks whether every element of [elements] is present, ignoring multiplicity. */
public fun <T> Collection<T>.containsAll(elements: Collection<T>): Boolean {
    for (element in elements) if (!contains(element)) return false
    return true
}

/** Adds [elements] in iteration order and reports whether the collection changed. Self-addition copies the original elements once. */
public fun <T> MutableCollection<T>.addAll(elements: Iterable<T>): Boolean {
    val source = if (this === elements) elements.toList() else elements
    var changed = false
    for (element in source) if (add(element)) changed = true
    return changed
}

/** Inserts [elements] at [index] in order. An invalid position throws [IllegalArgumentException] even for an empty source. */
public fun <T> MutableList<T>.addAll(index: Int, elements: Collection<T>): Boolean {
    require(index >= 0 && index <= size)
    val source = if (this === elements) elements.toList() else elements
    var position = index
    for (element in source) {
        add(position, element)
        position += 1
    }
    return position != index
}

/** Removes every occurrence of elements found in [elements] and reports whether the collection changed. */
public fun <T> MutableCollection<T>.removeAll(elements: Collection<T>): Boolean = filterMembership(elements, false)

/** Keeps only elements found in [elements] and reports whether the collection changed. */
public fun <T> MutableCollection<T>.retainAll(elements: Collection<T>): Boolean = filterMembership(elements, true)

internal fun <T> MutableCollection<T>.filterMembership(elements: Collection<T>, retain: Boolean): Boolean {
    if (this === elements) {
        if (retain || isEmpty()) return false
        clear()
        return true
    }
    val cursor = iterator()
    var changed = false
    while (cursor.hasNext()) {
        if (elements.contains(cursor.next()) != retain) {
            cursor.remove()
            changed = true
        }
    }
    return changed
}

/** Appends this iterable to [destination] and returns that same collection, which may have a wider element type. */
public fun <T, C : MutableCollection<in T>> Iterable<T>.toCollection(destination: C): C {
    val source = if (this === destination) toList() else this
    for (element in source) destination.add(element)
    return destination
}

/** Copies the associations to [destination], preserving unrelated keys and returning the same map. */
public fun <K, V, M : MutableMap<in K, in V>> Map<K, V>.toMap(destination: M): M {
    for (entry in entries) destination.put(entry.key, entry.value)
    return destination
}

/** Copies an array to a fresh list in index order. */
public fun <T> Array<T>.toList(): List<T> = toMutableList()

/** Copies an array to an independent mutable list, including any null elements. */
public fun <T> Array<T>.toMutableList(): MutableList<T> {
    val result = ArrayList<T>(size)
    var index = 0
    while (index < size) {
        result.add(this[index])
        index += 1
    }
    return result
}

/** Removes matching elements using this collection's iterator. Reports whether anything was removed. */
public inline fun <T> MutableCollection<T>.removeAll(predicate: (T) -> Boolean): Boolean {
    val cursor = iterator()
    var changed = false
    while (cursor.hasNext()) {
        if (predicate(cursor.next())) {
            cursor.remove()
            changed = true
        }
    }
    return changed
}

/** Removes elements that fail [predicate] and reports whether anything was removed. */
public inline fun <T> MutableCollection<T>.retainAll(predicate: (T) -> Boolean): Boolean =
    removeAll { !predicate(it) }

/** Collects transformed pairs into a fresh hash map. Later equal keys replace earlier values. */
public inline fun <T, K, V> Iterable<T>.associate(transform: (T) -> Pair<K, V>): Map<K, V> {
    val result = HashMap<K, V>()
    for (element in this) {
        val pair = transform(element)
        result.put(pair.first, pair.second)
    }
    return result
}

/** Indexes elements by [keySelector], retaining the last element for an equal key. */
public inline fun <T, K> Iterable<T>.associateBy(keySelector: (T) -> K): Map<K, T> {
    val result = HashMap<K, T>()
    for (element in this) result.put(keySelector(element), element)
    return result
}

/** Associates each element with the result of [valueSelector], evaluating the selector even for duplicate keys. */
public inline fun <K, V> Iterable<K>.associateWith(valueSelector: (K) -> V): Map<K, V> {
    val result = HashMap<K, V>()
    for (element in this) result.put(element, valueSelector(element))
    return result
}

/** Returns the first representative of each distinct element in encounter order. */
public fun <T> Iterable<T>.distinct(): List<T> {
    val seen = HashSet<T>()
    val result = ArrayList<T>()
    for (element in this) if (seen.add(element)) result.add(element)
    return result
}
