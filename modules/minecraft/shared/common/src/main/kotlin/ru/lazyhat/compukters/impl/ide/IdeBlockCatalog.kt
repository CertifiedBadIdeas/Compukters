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

import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.Items

class IdeBlock(
    val id: String,
    val itemId: String?,
    val name: () -> String,
    val hardness: Float?,
    val needsTool: Boolean,
) {
    fun icon(
        bounds: IdeRect,
        layer: Int,
    ) = IdeIconDraw(IdeIconKind.Resolve, bounds, IdeColors.TEXT, layer, itemId)
}

internal object IdeBlockCatalog {
    private val items by lazy {
        BuiltInRegistries.ITEM.associate { item ->
            val id = BuiltInRegistries.ITEM.getKey(item).toString()
            id to IdeBlock(id, id, { item.defaultInstance.hoverName.string }, null, false)
        }
    }

    fun lookup(id: String): IdeBlock? = entries[id] ?: items[id]

    // Registry keys are stable after bootstrap. Resolve the localized label only for a hovered entry.
    val entries by lazy {
        BuiltInRegistries.BLOCK
            .associate { block ->
                val id = BuiltInRegistries.BLOCK.getKey(block).toString()
                val item = block.asItem().takeUnless { it === Items.AIR }
                id to
                    IdeBlock(
                        id,
                        item?.let { BuiltInRegistries.ITEM.getKey(it).toString() },
                        { block.name.string },
                        block.defaultDestroyTime(),
                        block.defaultBlockState().requiresCorrectToolForDrops(),
                    )
            }.toSortedMap()
    }
}
