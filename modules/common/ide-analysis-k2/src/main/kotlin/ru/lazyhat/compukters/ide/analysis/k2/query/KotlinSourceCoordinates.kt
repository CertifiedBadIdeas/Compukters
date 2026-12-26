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

package ru.lazyhat.compukters.ide.analysis.k2.query

import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.ide.analysis.CompletionTextEdit
import ru.lazyhat.compukters.ide.analysis.DeclarationLocation
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.k2.standalone.AdmittedK2Snapshot
import ru.lazyhat.compukters.ide.editor.EditorRange

/** PSI uses LF. Keep internal analysis in PSI coordinates and convert only at the editor boundary. */
internal class KotlinSourceCoordinates(
    source: String,
) {
    private val rawOffsets =
        if ("\r\n" !in source) {
            null
        } else {
            val offsets = IntArray(source.length + 1)
            var index = 0
            var count = 0
            while (index < source.length) {
                if (source[index] == '\r' && source.getOrNull(index + 1) == '\n') index++
                offsets[++count] = ++index
            }
            offsets.copyOf(count + 1)
        }

    fun toPsi(offset: Int): Int {
        val index = rawOffsets?.binarySearch(offset) ?: return offset
        return if (index >= 0) index else (-index - 2).coerceAtLeast(0)
    }

    fun toSource(range: EditorRange): EditorRange =
        if (rawOffsets == null) range else EditorRange(rawOffsets[range.startUtf16], rawOffsets[range.endUtf16])

    fun toSource(edit: CompletionTextEdit): CompletionTextEdit =
        if (rawOffsets == null) edit else edit.copy(range = toSource(edit.range), text = edit.text.replace("\n", "\r\n"))

    companion object {
        val Identity = KotlinSourceCoordinates("")
    }
}

internal fun AdmittedK2Snapshot.coordinates(path: VirtualSourcePath): KotlinSourceCoordinates =
    if (files.getValue(path).textLength == sourceLengthsUtf16.getValue(path)) {
        KotlinSourceCoordinates.Identity
    } else {
        KotlinSourceCoordinates(sourceText(path))
    }

internal fun AdmittedK2Snapshot.editorLocation(location: DeclarationLocation): DeclarationLocation =
    if (location is DeclarationLocation.Source && location.origin == DeclarationOrigin.Project) {
        location.copy(range = coordinates(location.path).toSource(location.range))
    } else {
        location
    }
