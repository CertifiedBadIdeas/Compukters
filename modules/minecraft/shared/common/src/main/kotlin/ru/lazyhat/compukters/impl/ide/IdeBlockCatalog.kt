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
import net.minecraft.locale.Language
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
    internal val searchName: () -> String = name,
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
    private val translation: (String) -> String? = { null },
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
            val registry = if (tab == ResourceTab.Blocks) "block" else "item"
            val key = "tag.$registry." + id.drop(1).replace(':', '.').replace('/', '.')
            IdeBlock(
                id,
                members.firstNotNullOfOrNull {
                    it.itemId
                },
                {
                    val prefix = translation(key)?.let { "$it · " }.orEmpty()
                    "$prefix${tab.name} · ${members.size}"
                },
                null,
                false,
                members = members,
                registry = tab,
                searchName = { translation(key).orEmpty() },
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

    private val searches = mutableMapOf<ResourceTab, IdeResourceSearch>()
    internal var languageRevision = 0
        private set

    internal fun languageChanged() {
        searches.values.forEach { it.languageChanged() }
        languageRevision++
    }

    internal fun activeTab(
        tab: ResourceTab,
        query: String,
    ): ResourceTab {
        val text = query.trim()
        if (!text.startsWith('#')) return tab
        if (':' !in text.substringBefore(' ')) return ResourceTab.Tags
        val registry = if (tab == ResourceTab.Blocks) blockTags else itemTags
        if (' ' !in text && text.lowercase() !in registry) return ResourceTab.Tags
        return tab
    }

    fun search(
        tab: ResourceTab,
        query: String,
        registry: ResourceTab? = null,
    ): List<QuickChoice.Block> =
        searches
            .getOrPut(tab) {
                val entries =
                    when (tab) {
                        ResourceTab.Blocks -> blocks.values.toList()
                        ResourceTab.Items -> items.values.toList()
                        ResourceTab.Tags -> tags
                    }
                IdeResourceSearch(entries, tab == ResourceTab.Tags)
            }.search(query, registry)
}

object IdeBlockCatalog {
    private var cached: IdeResourceIndex? = null

    private var language: Language? = null

    @Synchronized fun invalidate() {
        cached = null
    }

    @Synchronized
    fun index(): IdeResourceIndex {
        val current = Language.getInstance()
        if (language !== current) {
            language = current
            cached?.languageChanged()
        }
        return cached ?: build().also { cached = it }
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
        return IdeResourceIndex(blocks, items) { key ->
            val current = Language.getInstance()
            if (current.has(key)) current.getOrDefault(key) else null
        }
    }
}
