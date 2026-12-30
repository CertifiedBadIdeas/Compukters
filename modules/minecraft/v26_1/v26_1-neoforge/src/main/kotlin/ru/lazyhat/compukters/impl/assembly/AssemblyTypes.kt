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

package ru.lazyhat.compukters.impl.assembly

import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.entity.BlockEntityType

internal fun assemblyType(): BlockEntityType<AssemblyEntity> =
    BlockEntityType(::AssemblyEntity, false, *Chassis.entries.map { it.block }.toTypedArray())

internal fun assemblyItemProperties(
    name: String,
    block: Boolean,
): Item.Properties {
    val props = Item.Properties().setId(ResourceKey.create(Registries.ITEM, assemblyId(name))).stacksTo(1)
    return if (block) props.useBlockDescriptionPrefix() else props
}
