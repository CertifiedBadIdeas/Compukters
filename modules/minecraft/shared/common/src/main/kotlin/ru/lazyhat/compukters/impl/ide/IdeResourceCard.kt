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

/** Shared body for a standalone literal hint or the footer of a Kotlin hover. */
internal class IdeResourceCard(
    private val resource: IdeBlock,
    private val output: IdeDrawBuilder,
    private val font: IdeCodeFontProfile,
) {
    private val lines =
        listOf(
            resource.name(),
            resource.id,
            when {
                resource.hardness == null -> "Item"
                resource.hardness < 0 -> "Unbreakable"
                else -> "Hardness ${resource.hardness}" + if (resource.needsTool) " · Tool required for drops" else ""
            },
        )
    val width = 56 + lines.maxOf(output::uiWidth)
    val height = maxOf(32, lines.size * font.cellHeight) + 16

    fun draw(
        bounds: IdeRect,
        layer: Int,
    ) {
        val mid = bounds.top + bounds.height / 2
        val left = bounds.left
        output.icon(resource.icon(IdeRect(left + 8, mid - 16, left + 40, mid + 16), layer))
        lines.forEachIndexed { index, text ->
            output.ui(
                IdeTextKind.Tooltip,
                output.fitUi(text, bounds.width - 56),
                left + 48,
                bounds.top + 8 + index * font.cellHeight,
                if (index == 0) IdeColors.TEXT else IdeColors.MUTED,
                bounds,
                layer,
            )
        }
    }
}
