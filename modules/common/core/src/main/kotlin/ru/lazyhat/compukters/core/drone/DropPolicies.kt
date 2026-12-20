/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.drone

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class DropFilter internal constructor(
    private val include: Set<String>?,
    private val exclude: Set<String>,
) {
    private val includedTags = tags(include.orEmpty())
    private val excludedTags = tags(exclude)

    private fun tags(entries: Set<String>) = entries.filter { it.startsWith('#') }.map { it.drop(1) }.toSet()

    fun accepts(
        item: String,
        tags: () -> Iterator<String> = { emptyList<String>().iterator() },
    ): Boolean {
        if (item in exclude) return false
        var allowed = include == null || item in include
        if (!allowed && includedTags.isEmpty()) return false
        if (allowed && excludedTags.isEmpty()) return true
        for (tag in tags()) {
            if (tag in excludedTags) return false
            if (tag in includedTags) allowed = true
        }
        return allowed
    }
}

/** Handles are monotonically allocated per computer, even when the last policy closes. */
internal class DropPolicies {
    private data class Entry(
        val owner: Long,
        val encoded: String,
        val filter: DropFilter,
    )

    private val entries = mutableMapOf<Int, Entry>()
    private var highWater = 0

    fun lookup(
        owner: Long,
        key: Int,
    ): DropFilter? =
        when (key) {
            0 -> all
            Int.MAX_VALUE -> none
            else -> entries[key]?.takeIf { it.owner == owner }?.filter
        }

    fun register(
        owner: Long,
        encoded: String,
    ): Int {
        if (highWater >= Int.MAX_VALUE - 1 || entries.size >= 64 || entries.values.count { it.owner == owner } >= 16) return 0
        if (encoded.length > 16384 || entries.values.sumOf { it.encoded.length } + encoded.length > 65536) return 0
        val filter = parse(encoded) ?: return -1
        val key = ++highWater
        entries[key] = Entry(owner, encoded, filter)
        return key
    }

    fun close(
        owner: Long,
        key: Int,
    ) {
        if (entries[key]?.owner == owner) entries.remove(key)
    }

    fun stopped(owner: Long) {
        entries.values.removeIf { it.owner == owner }
    }

    fun save(): ByteArray {
        if (highWater == 0) return byteArrayOf()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            output.writeInt(1)
            output.writeInt(highWater)
            output.writeInt(entries.size)
            for ((key, entry) in entries) {
                output.writeInt(key)
                output.writeLong(entry.owner)
                output.writeUTF(entry.encoded)
            }
        }
        return bytes.toByteArray()
    }

    companion object {
        private val all = DropFilter(null, emptySet())
        private val none = DropFilter(emptySet(), emptySet())
        private val itemId = Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")

        private fun parse(encoded: String): DropFilter? {
            val lines = encoded.lineSequence().iterator()
            val include =
                when (lines.next()) {
                    "*" -> null
                    "+" -> mutableSetOf<String>()
                    else -> return null
                }
            val exclude = mutableSetOf<String>()
            for (line in lines) {
                if (line.length !in 4..258) return null
                val id = line.substring(1)
                val name = id.removePrefix("#")
                if (name.length > 256 || !itemId.matches(name)) return null
                val set =
                    when (line.first()) {
                        '+' -> include ?: return null
                        '-' -> exclude
                        else -> return null
                    }
                if (!set.add(id) || exclude.size + (include?.size ?: 0) > 512) return null
            }
            return DropFilter(include, exclude)
        }

        fun restore(
            bytes: ByteArray,
            saved: Set<Long>,
            live: List<Long>,
        ): DropPolicies {
            val policies = DropPolicies()
            DataInputStream(bytes.inputStream()).use { input ->
                require(input.readInt() == 1)
                val high = input.readInt()
                val count = input.readInt()
                require(high in 1 until Int.MAX_VALUE && count in 0..64)
                repeat(count) {
                    val key = input.readInt()
                    val owner = input.readLong()
                    require(key > policies.highWater && key <= high && owner in saved)
                    policies.highWater = key - 1
                    require(policies.register(owner, input.readUTF()) == key)
                }
                require(input.available() == 0)
                policies.highWater = high
                policies.entries.values.removeIf { it.owner !in live }
            }
            return policies
        }
    }
}
