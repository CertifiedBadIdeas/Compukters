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

import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.EditorExpressionInfo

/** One screen owns one documentation layout; repeated frames do not reparse long KDoc. */
class IdeHoverDocumentation(
    val info: EditorExpressionInfo,
) {
    internal var widthColumns = 0
        private set
    private var cachedColumns = -1
    private var cachedLines: List<IdeDocumentationLine> = emptyList()

    internal fun lines(columns: Int): List<IdeDocumentationLine> {
        if (cachedColumns == columns) return cachedLines
        val content =
            buildList {
                val signature = info.signature
                if (signature == null) {
                    add(
                        IdeDocumentationLine(
                            listOf(
                                IdeDocumentationSpan("Type  ", IdeColors.MUTED),
                                IdeDocumentationSpan(info.renderedType, IdeColors.TYPE),
                            ),
                        ),
                    )
                } else {
                    signature.lines().forEach { add(IdeKDocPresentation.codeLine(it).copy(code = false)) }
                }
                info.documentation?.takeIf { it.isNotBlank() }?.let {
                    add(IdeDocumentationLine(emptyList(), divider = true))
                    addAll(IdeKDocPresentation.lines(it))
                }
                info.origin?.let { origin ->
                    val label =
                        when (origin) {
                            DeclarationOrigin.Project -> "Project source"
                            is DeclarationOrigin.Platform -> "Library · ${origin.identity.name}"
                        }
                    add(IdeDocumentationLine(emptyList(), divider = true))
                    add(IdeDocumentationLine(listOf(IdeDocumentationSpan(label, IdeColors.MUTED))))
                }
            }
        val lines =
            IdeKDocPresentation.wrap(content, columns)
        cachedColumns = columns
        cachedLines = lines
        widthColumns = lines.maxOfOrNull { IdeSourceColumns.columnAt(it.text) } ?: 0
        return lines
    }
}
