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

package ru.lazyhat.compukters.ide.analysis

import ru.lazyhat.compukters.ide.editor.EditorRange

/** Match ordered contiguous fragments of name words, never skipping letters within a matched fragment. */
class CompletionNameMatcher(
    private val pattern: String,
) {
    private val folded = pattern.codePoints().map(Character::toLowerCase).toArray()
    val initial: Int? = folded.firstOrNull()

    fun quality(name: String): Int = match(name, false)?.quality ?: 0

    fun ranges(name: String): List<EditorRange> = matchingRanges(name).orEmpty()

    /** Null denotes no match; an empty prefix matches without highlighting any characters. */
    fun matchingRanges(name: String): List<EditorRange>? = scoredMatch(name)?.ranges

    fun scoredMatch(name: String): Match? = match(name, true)

    private fun match(
        name: String,
        capture: Boolean,
    ): Match? {
        fun prefix(quality: Int) =
            Match(
                quality,
                if (capture &&
                    pattern.isNotEmpty()
                ) {
                    listOf(EditorRange(0, pattern.length))
                } else {
                    emptyList()
                },
            )
        if (name == pattern) return prefix(Int.MAX_VALUE)
        if (name.startsWith(pattern)) return prefix(Int.MAX_VALUE - 1)
        val points = name.codePoints().toArray()
        if (folded.isEmpty() || folded.size > points.size) return null
        if (folded.indices.all { folded[it] == Character.toLowerCase(points[it]) }) return prefix(Int.MAX_VALUE - 2)

        var best = IntArray(folded.size + 1)
        var next = IntArray(folded.size + 1)
        val run = IntArray(folded.size + 1)
        var paths = if (capture) arrayOfNulls<Node>(folded.size + 1) else null
        var nextPaths = if (capture) arrayOfNulls<Node>(folded.size + 1) else null
        val runParents = if (capture) arrayOfNulls<Node>(folded.size + 1) else null
        val runStarts = if (capture) IntArray(folded.size + 1) else null
        val offsets =
            if (capture) {
                IntArray(points.size + 1).also { values ->
                    for (i in points.indices) values[i + 1] = values[i] + Character.charCount(points[i])
                }
            } else {
                null
            }
        // Zero means unreachable. Matching the first character outweighs all later word initials combined.
        best[0] = 1
        var start = 0
        while (start < points.size) {
            var end = start + 1
            while (end < points.size && !wordStart(points, end)) end++
            best.copyInto(next)
            paths?.copyInto(requireNotNull(nextPaths))
            run.fill(0)
            for (cursor in start until end) {
                val current = Character.toLowerCase(points[cursor])
                // Only earlier words may start a new fragment; this word's matches must stay consecutive.
                val boundaryBonus = if (cursor == start) 1 else 0
                val initialBonus = if (cursor == 0) folded.size + 1 else 0
                for (offset in minOf(folded.lastIndex, cursor) downTo 0) {
                    if (folded[offset] != current) {
                        run[offset + 1] = 0
                        continue
                    }
                    val restart = if (best[offset] > 0) best[offset] + boundaryBonus + initialBonus else 0
                    val continuing = run[offset] > 0 && run[offset] >= restart
                    val score = if (continuing) run[offset] else restart
                    run[offset + 1] = score
                    if (score == 0) continue
                    if (capture) {
                        requireNotNull(runStarts)[offset + 1] = if (continuing) runStarts[offset] else cursor
                        requireNotNull(runParents)[offset + 1] = if (continuing) runParents[offset] else requireNotNull(paths)[offset]
                    }
                    if (score > next[offset + 1]) {
                        next[offset + 1] = score
                        if (capture) {
                            requireNotNull(nextPaths)[offset + 1] =
                                Node(
                                    EditorRange(requireNotNull(offsets)[requireNotNull(runStarts)[offset + 1]], offsets[cursor + 1]),
                                    requireNotNull(runParents)[offset + 1],
                                )
                        }
                    }
                }
            }
            val previous = best
            best = next
            next = previous
            val previousPaths = paths
            paths = nextPaths
            nextPaths = previousPaths
            start = end
        }
        val quality = best[folded.size]
        if (quality == 0) return null
        if (!capture) return Match(quality, emptyList())
        val ranges = generateSequence(paths?.get(folded.size)) { it.previous }.map { it.range }.toList().asReversed()
        val merged = mutableListOf<EditorRange>()
        for (range in ranges) {
            val last = merged.lastOrNull()
            if (last?.endUtf16 == range.startUtf16) {
                merged[merged.lastIndex] = EditorRange(last.startUtf16, range.endUtf16)
            } else {
                merged += range
            }
        }
        return Match(quality, merged)
    }

    data class Match(
        val quality: Int,
        val ranges: List<EditorRange>,
    )

    private data class Node(
        val range: EditorRange,
        val previous: Node?,
    )

    private fun wordStart(
        points: IntArray,
        index: Int,
    ): Boolean {
        val previous = points[index - 1]
        val current = points[index]
        return !Character.isLetterOrDigit(previous) ||
            (
                Character.isUpperCase(current) &&
                    (
                        Character.isLowerCase(previous) ||
                            (Character.isUpperCase(previous) && points.getOrNull(index + 1)?.let(Character::isLowerCase) == true)
                    )
            ) ||
            (Character.isDigit(current) && !Character.isDigit(previous)) ||
            (Character.isDigit(previous) && Character.isLetter(current))
    }
}
