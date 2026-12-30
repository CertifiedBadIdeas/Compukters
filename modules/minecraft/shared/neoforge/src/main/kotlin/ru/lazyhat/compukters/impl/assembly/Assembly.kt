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
import net.minecraft.world.flag.FeatureFlags
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.entity.BlockEntityType
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent
import net.neoforged.neoforge.registries.RegisterEvent
import ru.lazyhat.compukters.impl.compat.Identifier
import ru.lazyhat.compukters.minecraft.computer.DroneComponentItem
import ru.lazyhat.compukters.minecraft.computer.DroneSocket

internal fun assemblyId(path: String) = Identifier.fromNamespaceAndPath(MOD, path)

enum class CraftingComponent(
    val registryKey: String,
) {
    LOGIC_BOARD("redstone_logic_board"),
    PROCESSOR("redstone_processor"),
    MEMORY_CHIP("redstone_memory_chip"),
    TRANSMITTER("redstone_transmitter"),
    PCB("pcb"),
    IC("ic"),
    ADVANCED_IC("advanced_ic"),
    ;

    lateinit var item: Item
}

object Assembly {
    lateinit var entityType: BlockEntityType<AssemblyEntity>

    lateinit var generator: GeneratorBlock
    lateinit var generatorMenu: MenuType<GeneratorMenu>
    lateinit var generatorType: BlockEntityType<GeneratorEntity>

    fun powerCapabilities(event: RegisterCapabilitiesEvent) = registerPower(event)

    fun register(event: RegisterEvent) {
        event.register(Registries.BLOCK) { registry ->
            generator = GeneratorBlock()
            registry.register(assemblyId("generator"), generator)
            for (model in Chassis.entries) {
                model.block = if (model == Chassis.DESKTOP) DesktopBlock() else AssemblyBlock(model)
                registry.register(assemblyId(model.name.lowercase()), model.block)
            }
        }
        event.register(Registries.ITEM) { registry ->
            registry.register(assemblyId("generator"), BlockItem(generator, assemblyItemProperties("generator", true)))
            for (model in Chassis.entries) {
                registry.register(
                    assemblyId(model.name.lowercase()),
                    BlockItem(model.block, assemblyItemProperties(model.name.lowercase(), true)),
                )
            }
            for (component in CraftingComponent.entries) {
                val name = component.registryKey
                component.item = Item(assemblyItemProperties(name, false).stacksTo(64))
                registry.register(assemblyId(name), component.item)
            }
            for (part in Part.entries) {
                val properties = assemblyItemProperties("desktop_" + part.registryKey, false)
                part.item =
                    when (part.kind) {
                        Kind.CPU -> DroneComponentItem(properties, DroneSocket.CPU)
                        Kind.COOLER -> DroneComponentItem(properties, DroneSocket.COOLER)
                        Kind.RAM -> DroneComponentItem(properties, DroneSocket.RAM)
                        Kind.STORAGE -> DroneComponentItem(properties, DroneSocket.STORAGE)
                        Kind.BAY -> Item(properties)
                    }
                registry.register(assemblyId("desktop_" + part.registryKey), part.item)
            }
        }
        event.register(Registries.BLOCK_ENTITY_TYPE) { registry ->
            generatorType = generatorEntityType()
            registry.register(assemblyId("generator"), generatorType)
            entityType = assemblyType()
            registry.register(assemblyId("assembly"), entityType)
        }
        event.register(Registries.MENU) { registry ->
            generatorMenu = MenuType({ id, inventory -> GeneratorMenu(id, inventory) }, FeatureFlags.DEFAULT_FLAGS)
            registry.register(assemblyId("generator"), generatorMenu)
            for (model in Chassis.entries) {
                model.menu = MenuType({ n, inv -> AssemblyMenu(n, inv, model) }, FeatureFlags.DEFAULT_FLAGS)
                registry.register(assemblyId(model.name.lowercase()), model.menu)
            }
        }
    }
}
