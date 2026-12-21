/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.impl.ide

import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import java.util.BitSet
import java.util.concurrent.CompletableFuture

/** Rows stay in registry order. A posting holds each row at most once. */
private class SearchColumn(
    val values: List<String>,
) {
    // Only immutable strings cross threads. Searches can scan while the column is being built.
    private val index =
        CompletableFuture.supplyAsync {
            val map = Long2ObjectOpenHashMap<IntArrayList>()
            values.forEachIndexed { row, value ->
                for (at in 0..value.length - 3) {
                    val key = value.trigram(at)
                    val list = map.get(key) ?: IntArrayList(2).also { map.put(key, it) }
                    if (list.isEmpty() || list.getInt(list.size - 1) != row) list.add(row)
                }
            }
            map
        }

    private fun String.trigram(at: Int): Long =
        (this[at].code.toLong() shl 32) or (this[at + 1].code.toLong() shl 16) or this[at + 2].code.toLong()

    fun candidates(
        term: String,
        fuzzy: Boolean,
        rows: BitSet,
    ) {
        val postings = index.getNow(null)
        if (postings == null) {
            rows.set(0, values.size)
            return
        }
        // A central swap in a six-character word can destroy all four original trigrams.
        if (fuzzy && term.length == 6) {
            val swapped = term.take(2) + term[3]
            postings.get(swapped.trigram(0))?.let { rows.include(it) }
        }
        var shortest: IntArrayList? = null
        for (at in 0..term.length - 3) {
            val list = postings.get(term.trigram(at))
            if (fuzzy) {
                if (list != null) rows.include(list)
            } else {
                if (list == null) return
                if (shortest == null || list.size < shortest.size) shortest = list
            }
        }
        if (shortest != null) rows.include(shortest)
    }

    private fun BitSet.include(list: IntArrayList) {
        for (at in 0 until list.size) set(list.getInt(at))
    }
}

internal class IdeResourceSearch(
    private val entries: List<IdeBlock>,
    private val tags: Boolean,
) {
    private val ids = SearchColumn(entries.map { it.id })
    private var names: SearchColumn? = null

    fun languageChanged() {
        names = null
    }

    fun search(
        query: String,
        registry: ResourceTab? = null,
    ): List<QuickChoice.Block> {
        val phrase = query.lowercase().removePrefix("#")
        val parts = query.lowercase().split(' ').filter { it.isNotEmpty() }
        val filters = if (tags) emptyList() else parts.filter { it.startsWith('#') }
        val terms = parts.filterNot { it in filters }.map { it.removePrefix("#") }.filter { it.isNotEmpty() }
        if (terms.isEmpty()) {
            return entries.mapNotNull { entry ->
                if ((registry == null || registry == entry.registry) && filters.all { it in entry.tags }) QuickChoice.Block(entry) else null
            }
        }
        val labels =
            if (terms.all { ':' in it }) {
                null
            } else {
                names ?: SearchColumn(entries.map { it.searchName().lowercase() }).also { names = it }
            }
        val seed = terms.maxBy { it.length }
        val result = mutableListOf<QuickChoice.Block>()
        val rows = BitSet(entries.size)

        var exact = -1

        fun collect(fuzzy: Boolean) {
            // One transposition can destroy four overlapping trigrams.
            if (seed.length < (if (fuzzy) 6 else 3)) {
                rows.set(0, entries.size)
            } else {
                ids.candidates(seed, fuzzy, rows)
                if (':' !in seed) labels?.candidates(seed, fuzzy, rows)
            }
            var row = rows.nextSetBit(0)
            while (row >= 0) {
                val entry = entries[row]
                val label = labels?.values?.get(row).orEmpty()
                if ((registry == null || registry == entry.registry) && filters.all { it in entry.tags } &&
                    terms.all { term ->
                        term in entry.id || (':' !in term && term in label) ||
                            (fuzzy && near(term, entry.id, label))
                    }
                ) {
                    if (exact < 0 && !fuzzy && (
                            label == phrase ||
                                (terms.size == 1 && (entry.id.removePrefix("#") == seed || entry.id.substringAfter(':') == seed))
                        )
                    ) {
                        exact = result.size
                    }
                    result.add(QuickChoice.Block(entry, fuzzy))
                }
                row = rows.nextSetBit(row + 1)
            }
        }
        collect(false)
        if (result.isEmpty() && terms.any { it.substringAfter(':').length >= 4 }) collect(true)
        if (exact > 0) result.add(0, result.removeAt(exact))
        return result
    }

    private fun near(
        term: String,
        id: String,
        label: String,
    ): Boolean {
        val word = term.substringAfter(':')
        if (word.length < 4) return false
        if (':' in term) {
            if (!id.startsWith(term.substringBefore(':') + ":", if (tags) 1 else 0)) return false
            return id.nearWord(word, id.indexOf(':') + 1)
        }
        return id.nearWord(word, id.indexOf(':') + 1) || label.nearWord(word, 0)
    }

    private fun String.nearWord(
        word: String,
        start: Int,
    ): Boolean {
        var i = start
        while (i < length) {
            val begin = i
            while (i < length && (this[i].isLetterOrDigit() || (this[i] == '_' && '_' in word))) i++
            val size = i - begin
            if (kotlin.math.abs(size - word.length) <= 1) {
                var j = 0
                while (j < minOf(size, word.length) && this[begin + j] == word[j]) j++
                val skipText = if (size >= word.length) 1 else 0
                val skipQuery = if (size <= word.length) 1 else 0
                if (j == minOf(size, word.length) ||
                    regionMatches(begin + j + skipText, word, j + skipQuery, size - j - skipText)
                ) {
                    return true
                }
                if (size == word.length && j + 1 < size && this[begin + j] == word[j + 1] &&
                    this[begin + j + 1] == word[j] && regionMatches(begin + j + 2, word, j + 2, size - j - 2)
                ) {
                    return true
                }
            }
            i++
        }
        return false
    }
}
