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

import ru.lazyhat.compukters.ide.client.analysis.IdeSemanticInteraction

/** Hover navigation is local presentation state, reset with the analyzed declaration. */
internal class IdeHoverViewport {
    private var hover: IdeSemanticInteraction.Hover? = null
    private val history = ArrayDeque<Pair<IdeHoverDocumentation, Int>>()
    var scroll = 0
        private set
    var documentation: IdeHoverDocumentation? = null
        private set

    fun admit(value: IdeSemanticInteraction.Hover?) {
        if (value == hover) return
        history.clear()
        hover = value
        scroll = 0
        documentation = value?.let { IdeHoverDocumentation(it.info) }
    }

    fun activate(
        action: HoverAction,
        control: Boolean,
    ): IdeSemanticInteraction.Hover? {
        val current = hover ?: return null
        val doc = documentation ?: return null
        when (action) {
            HoverAction.Back -> {
                val previous = history.removeLastOrNull() ?: return null
                documentation = previous.first
                scroll = previous.second
            }

            is HoverAction.Type -> {
                val link = current.info.typeLinks.getOrNull(action.index) ?: return null
                if (action.index == doc.index) return current
                if (link.owner != doc.index) return null
                if (control) return current
                history.addLast(doc to scroll)
                scroll = 0
                documentation = IdeHoverDocumentation(current.info, action.index)
            }
        }
        return null
    }

    fun move(position: Int) {
        scroll = position.coerceAtLeast(0)
    }

    fun scroll(
        model: IdeDrawModel,
        x: Double,
        y: Double,
        delta: Double,
    ): Boolean {
        val bounds = model.hoverBounds ?: return false
        if (!(x >= bounds.left && x < bounds.right && y >= bounds.top && y < bounds.bottom)) return false
        scroll =
            (
                scroll +
                    if (delta < 0) {
                        3
                    } else if (delta > 0) {
                        -3
                    } else {
                        0
                    }
            ).coerceIn(0, model.hoverScrollMaximum)
        return true
    }
}
