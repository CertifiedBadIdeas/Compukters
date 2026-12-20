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
    val tags: Set<String> = emptySet(),
    val members: List<IdeBlock>? = null,
    val registry: ResourceTab = if (hardness == null) ResourceTab.Items else ResourceTab.Blocks,
) {
    fun icon(
        bounds: IdeRect,
        layer: Int,
    ) = IdeIconDraw(IdeIconKind.Resolve, bounds, IdeColors.TEXT, layer, itemId)
}

enum class ResourceTab { Blocks, Items, Tags }

class IdeResourceIndex(
    val blocks: Map<String, IdeBlock>,
    val items: Map<String, IdeBlock> = emptyMap(),
) {
    private fun group(
        resources: Collection<IdeBlock>,
        tab: ResourceTab,
    ): Map<String, IdeBlock> {
        val groups = sortedMapOf<String, MutableList<IdeBlock>>()
        for (resource in resources) {
            for (tag in resource.tags) groups.getOrPut(tag) { mutableListOf() }.add(resource)
        }
        return groups.mapValues { (id, members) ->
            IdeBlock(
                id,
                members.firstNotNullOfOrNull {
                    it.itemId
                },
                { "${tab.name} · ${members.size}" },
                null,
                false,
                members = members,
                registry = tab,
            )
        }
    }

    private val blockTags = group(blocks.values, ResourceTab.Blocks)
    private val itemTags = group(items.values, ResourceTab.Items)
    private val tags = (blockTags.values + itemTags.values).sortedBy { it.id }
    private val selectors =
        tags.groupBy { it.id }.mapValues { (id, matches) ->
            val sample = matches.flatMap { it.members.orEmpty() }.distinctBy { it.itemId }
            IdeBlock(
                id,
                sample.firstNotNullOfOrNull { it.itemId },
                { matches.joinToString("   ") { it.name() } },
                null,
                false,
                members = sample,
            )
        }
    private val tagPattern = Regex("#[a-z0-9_.-]+:[a-z0-9_./-]+")

    fun lookup(id: String): IdeBlock? {
        if (!id.startsWith('#')) return blocks[id] ?: items[id]
        return selectors[id]
            ?: if (tagPattern.matches(id)) IdeBlock(id, null, { "Unknown tag" }, null, false, members = emptyList()) else null
    }

    fun search(
        tab: ResourceTab,
        query: String,
    ): List<QuickChoice.Block> {
        val terms = query.lowercase().split(' ').filter { it.isNotEmpty() }
        val candidates =
            when (tab) {
                ResourceTab.Blocks -> blocks.values
                ResourceTab.Items -> items.values
                ResourceTab.Tags -> tags
            }
        return candidates
            .filter { entry ->
                terms.all { term ->
                    if (term.startsWith('#') && tab != ResourceTab.Tags) term in entry.tags else term in entry.id
                }
            }.map { QuickChoice.Block(it) }
    }
}

object IdeBlockCatalog {
    @Volatile private var cached: IdeResourceIndex? = null

    @Synchronized fun invalidate() {
        cached = null
    }

    fun index(): IdeResourceIndex =
        cached ?: synchronized(this) {
            cached ?: build().also { cached = it }
        }

    fun lookup(id: String): IdeBlock? = index().lookup(id)

    private fun build(): IdeResourceIndex {
        val items =
            BuiltInRegistries.ITEM
                .associate { item ->
                    val id = BuiltInRegistries.ITEM.getKey(item).toString()
                    val tags =
                        item
                            .builtInRegistryHolder()
                            .tags()
                            .map { "#${it.location()}" }
                            .toList()
                            .toSortedSet()
                    id to IdeBlock(id, id, { item.defaultInstance.hoverName.string }, null, false, tags)
                }.toSortedMap()
        val blocks =
            BuiltInRegistries.BLOCK
                .associate { block ->
                    val id = BuiltInRegistries.BLOCK.getKey(block).toString()
                    val item = block.asItem().takeUnless { it === Items.AIR }
                    val tags =
                        block
                            .builtInRegistryHolder()
                            .tags()
                            .map { "#${it.location()}" }
                            .toList()
                            .toSortedSet()
                    id to
                        IdeBlock(
                            id,
                            item?.let { BuiltInRegistries.ITEM.getKey(it).toString() },
                            { block.name.string },
                            block.defaultDestroyTime(),
                            block.defaultBlockState().requiresCorrectToolForDrops(),
                            tags,
                        )
                }.toSortedMap()
        return IdeResourceIndex(blocks, items)
    }
}
