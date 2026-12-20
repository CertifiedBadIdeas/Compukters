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
    showSamples: Boolean = true,
) {
    private val samples =
        if (showSamples) {
            resource.members
                .orEmpty()
                .asSequence()
                .filter { it.itemId != null }
                .take(12)
                .toList()
        } else {
            emptyList()
        }
    private val lines =
        listOf(
            resource.name(),
            resource.id,
            when {
                resource.members != null -> if (resource.members.isEmpty()) "No entries on this server" else "Resource tag"
                resource.hardness == null -> "Item"
                resource.hardness < 0 -> "Unbreakable"
                else -> "Hardness ${resource.hardness}" + if (resource.needsTool) " · Tool required for drops" else ""
            },
        )
    val width = maxOf(56 + lines.maxOf(output::uiWidth), 16 + minOf(6, samples.size) * 24)
    private val header = maxOf(32, lines.size * font.cellHeight) + 16
    val height = header + ((samples.size + 5) / 6) * 24

    fun draw(
        bounds: IdeRect,
        layer: Int,
    ) {
        val mid = bounds.top + minOf(header, bounds.height) / 2
        val left = bounds.left
        output.icon(resource.icon(IdeRect(left + 8, mid - 16, left + 40, mid + 16), layer))
        samples.forEachIndexed { index, sample ->
            val x = left + 8 + index % 6 * 24
            val y = bounds.top + header + index / 6 * 24
            if (x + 20 <= bounds.right && y + 20 <= bounds.bottom) output.icon(sample.icon(IdeRect(x, y, x + 20, y + 20), layer))
        }
        lines.forEachIndexed { index, text ->
            output.ui(
                IdeTextKind.Tooltip,
                output.fitUi(text, bounds.width - 56),
                left + 48,
                bounds.top + 8 + index * font.cellHeight,
                when {
                    index == 0 -> IdeColors.TEXT
                    index != 1 -> IdeColors.MUTED
                    resource.id.startsWith('#') -> IdeColors.RESOURCE_TAG
                    else -> IdeColors.BLOCK_ID
                },
                bounds,
                layer,
            )
        }
    }
}
