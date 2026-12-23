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

@file:Suppress("ktlint:standard:filename")

package ru.lazyhat.compukters.impl.registry

import net.minecraft.core.registries.Registries
import net.minecraft.network.chat.Component
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.CreativeModeTab
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockBehaviour
import net.neoforged.bus.api.IEventBus
import net.neoforged.neoforge.registries.DeferredBlock
import net.neoforged.neoforge.registries.DeferredHolder
import net.neoforged.neoforge.registries.DeferredItem
import net.neoforged.neoforge.registries.DeferredRegister
import ru.lazyhat.compukters.core.MOD_ID
import ru.lazyhat.compukters.impl.computer.NeoForgeComputerBlockEntity
import ru.lazyhat.compukters.impl.display.NeoForgeDisplayBlockEntity
import ru.lazyhat.compukters.impl.network.WireParts
import ru.lazyhat.compukters.impl.peripheral.NeoForgePeripheralConfiguratorItem
import ru.lazyhat.compukters.impl.redstone.NeoForgeRedstonePortBlockEntity
import ru.lazyhat.compukters.impl.terminal.TerminalNetwork
import ru.lazyhat.compukters.minecraft.computer.ComputerAddonCreativeItems
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.computer.DroneBlock
import ru.lazyhat.compukters.minecraft.computer.ManipulatorItem
import ru.lazyhat.compukters.minecraft.display.DisplayBlock
import ru.lazyhat.compukters.minecraft.network.NetworkSwitchBlock
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralConfiguratorItem
import ru.lazyhat.compukters.minecraft.redstone.RedstonePortBlock
import java.util.function.Supplier

object CompuktersRegistry {
    private val blocks = DeferredRegister.createBlocks(MOD_ID)
    private val items = DeferredRegister.createItems(MOD_ID)
    private val blockEntities = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MOD_ID)
    private val creativeTabs = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MOD_ID)

    val COMPUTER: DeferredBlock<ComputerBlock> =
        blocks.register(
            "compukter",
            Supplier {
                ComputerBlock(
                    BlockBehaviour.Properties.of().strength(2.0f),
                    ::NeoForgeComputerBlockEntity,
                    Supplier { COMPUTER_BLOCK_ENTITY.get() },
                    TerminalNetwork::open,
                )
            },
        )

    val DRONE: DeferredBlock<ComputerBlock> =
        blocks.register(
            "drone",
            Supplier {
                DroneBlock(
                    BlockBehaviour.Properties
                        .of()
                        .strength(2.0f)
                        .noOcclusion(),
                    ::NeoForgeComputerBlockEntity,
                    Supplier { COMPUTER_BLOCK_ENTITY.get() },
                    TerminalNetwork::open,
                )
            },
        )

    val MANIPULATOR = items.registerItem("manipulator", ::ManipulatorItem, Item.Properties().stacksTo(1))
    val DRONE_ITEM: DeferredItem<BlockItem> = items.registerSimpleBlockItem(DRONE)
    val COMPUTER_ITEM: DeferredItem<BlockItem> = items.registerSimpleBlockItem(COMPUTER)

    val DISPLAY: DeferredBlock<DisplayBlock> =
        blocks.register(
            "display",
            Supplier {
                DisplayBlock(
                    BlockBehaviour.Properties.of().strength(2.0f),
                    ::NeoForgeDisplayBlockEntity,
                    Supplier { DISPLAY_BLOCK_ENTITY.get() },
                )
            },
        )

    val DISPLAY_ITEM: DeferredItem<BlockItem> = items.registerSimpleBlockItem(DISPLAY)

    val REDSTONE_PORT: DeferredBlock<RedstonePortBlock> =
        blocks.register(
            "redstone_port",
            Supplier {
                RedstonePortBlock(
                    BlockBehaviour.Properties.of().strength(2.0f),
                    ::NeoForgeRedstonePortBlockEntity,
                    Supplier {
                        REDSTONE_PORT_BLOCK_ENTITY.get()
                    },
                )
            },
        )

    val REDSTONE_PORT_ITEM: DeferredItem<BlockItem> = items.registerSimpleBlockItem(REDSTONE_PORT)

    val NETWORK_SWITCH: DeferredBlock<NetworkSwitchBlock> =
        blocks.register(
            "network_switch",
            Supplier {
                NetworkSwitchBlock(
                    BlockBehaviour.Properties
                        .of()
                        .strength(1.0f)
                        .noOcclusion(),
                )
            },
        )

    private fun cableItem(
        name: String,
        size: Int = 1,
    ): DeferredItem<Item> = items.registerItem(name, ::Item, Item.Properties().stacksTo(size))

    val REEL = cableItem("ethernet_reel")
    val PATCH = cableItem("ethernet_cable")
    val SPOOL = cableItem("empty_spool")
    val STRIPPER = cableItem("cable_stripper")
    val CRIMPER = cableItem("cable_crimper")
    val CONNECTOR = cableItem("rj45", 64)
    val TAPE = cableItem("cable_tape")
    val TESTER = cableItem("cable_tester")
    val NETWORK_SWITCH_ITEM: DeferredItem<BlockItem> = items.registerSimpleBlockItem(NETWORK_SWITCH)
    val PERIPHERAL_CONFIGURATOR_ITEM: DeferredItem<PeripheralConfiguratorItem> =
        items.registerItem(
            "peripheral_configurator",
            ::NeoForgePeripheralConfiguratorItem,
            Item.Properties().stacksTo(1),
        )

    val COMPUKTERS_TAB: DeferredHolder<CreativeModeTab, CreativeModeTab> =
        creativeTabs.register(
            "compukters",
            Supplier {
                CreativeModeTab
                    .builder()
                    .title(Component.translatable("itemGroup.compukters"))
                    .icon { ItemStack(COMPUTER_ITEM.get()) }
                    .displayItems { _, output ->
                        output.accept(COMPUTER_ITEM.get())
                        output.accept(DRONE_ITEM.get())
                        output.accept(MANIPULATOR.get())
                        output.accept(DISPLAY_ITEM.get())
                        output.accept(REDSTONE_PORT_ITEM.get())
                        output.accept(REEL.get())
                        WireParts.patchCables().forEach { output.accept(it) }
                        listOf(SPOOL, STRIPPER, CRIMPER, CONNECTOR, TAPE, TESTER).forEach { output.accept(it.get()) }
                        output.accept(NETWORK_SWITCH_ITEM.get())
                        output.accept(PERIPHERAL_CONFIGURATOR_ITEM.get())
                        ComputerAddonCreativeItems.items().forEach { output.accept(it) }
                    }.build()
            },
        )

    val COMPUTER_BLOCK_ENTITY: DeferredHolder<BlockEntityType<*>, BlockEntityType<NeoForgeComputerBlockEntity>> =
        blockEntities.register(
            "compukter",
            Supplier {
                BlockEntityType.Builder.of(::NeoForgeComputerBlockEntity, COMPUTER.get(), DRONE.get()).build(null)
            },
        )

    val DISPLAY_BLOCK_ENTITY: DeferredHolder<BlockEntityType<*>, BlockEntityType<NeoForgeDisplayBlockEntity>> =
        blockEntities.register(
            "display",
            Supplier { BlockEntityType.Builder.of(::NeoForgeDisplayBlockEntity, DISPLAY.get()).build(null) },
        )

    val REDSTONE_PORT_BLOCK_ENTITY: DeferredHolder<BlockEntityType<*>, BlockEntityType<NeoForgeRedstonePortBlockEntity>> =
        blockEntities.register(
            "redstone_port",
            Supplier {
                BlockEntityType.Builder.of(::NeoForgeRedstonePortBlockEntity, REDSTONE_PORT.get()).build(null)
            },
        )

    fun register(eventBus: IEventBus) {
        blocks.register(eventBus)
        ru.lazyhat.compukters.impl.terminal.DroneMenu.types
            .register(eventBus)
        items.register(eventBus)
        blockEntities.register(eventBus)
        creativeTabs.register(eventBus)
    }
}
