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

package ru.lazyhat.compukters.impl

import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.EventPriority
import net.neoforged.bus.api.IEventBus
import net.neoforged.fml.ModContainer
import net.neoforged.fml.common.Mod
import net.neoforged.fml.config.ModConfig
import net.neoforged.fml.loading.FMLEnvironment
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.event.tick.ServerTickEvent
import ru.lazyhat.compukters.core.LOGGER
import ru.lazyhat.compukters.core.MOD_ID
import ru.lazyhat.compukters.impl.admin.VmAdminNetwork
import ru.lazyhat.compukters.impl.benchmark.VmBenchmarkCommands
import ru.lazyhat.compukters.impl.compiler.NeoForgeCompilerServices
import ru.lazyhat.compukters.impl.computer.ComputerCommands
import ru.lazyhat.compukters.impl.computer.NeoForgeVmActorServices
import ru.lazyhat.compukters.impl.config.CompuktersClientConfig
import ru.lazyhat.compukters.impl.config.CompuktersServerConfig
import ru.lazyhat.compukters.impl.display.DisplayClientBootstrap
import ru.lazyhat.compukters.impl.fs.NeoForgeWorldFileSystemStores
import ru.lazyhat.compukters.impl.ide.IdeClientBootstrap
import ru.lazyhat.compukters.impl.ide.target.IdeTargetNetwork
import ru.lazyhat.compukters.impl.peripheral.PeripheralConfiguratorNetwork
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.impl.terminal.TerminalNetwork
import ru.lazyhat.compukters.lang.runtime.vm.JniRuntimeBackend
import ru.lazyhat.compukters.lang.runtime.vm.VmRuntime
import ru.lazyhat.compukters.minecraft.display.DisplayPeripheralIntegration

@Mod(MOD_ID)
class CompuktersMod(
    eventBus: IEventBus,
    modContainer: ModContainer,
) {
    init {
        val native = requireNativeRuntime()
        CompuktersRegistry.register(eventBus)
        eventBus.addListener(ru.lazyhat.compukters.impl.network.WireNetwork::register)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.network.WireNetwork::logout)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.network.WireNetwork::tick)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.network.WireInstall::click)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.network.WireInstall::useTool)
        DisplayPeripheralIntegration.register()
        ru.lazyhat.compukters.minecraft.computer.DroneDockIntegration
            .register()
        ru.lazyhat.compukters.minecraft.redstone.RedstonePortIntegration
            .register()
        ru.lazyhat.compukters.minecraft.peripheral.PeripheralNetworkAccess.install(
            ru.lazyhat.compukters.impl.peripheral.PeripheralInstanceStamps::stamp,
            CompuktersServerConfig::peripheralAccessRadius,
        )
        eventBus.addListener(TerminalNetwork::register)
        eventBus.addListener(IdeTargetNetwork::register)
        eventBus.addListener(ru.lazyhat.compukters.impl.display.DisplayPointerNetwork::register)
        eventBus.addListener(ru.lazyhat.compukters.impl.display.DisplaySnapshotNetwork::register)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.display.DisplaySnapshotNetwork::tick)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.display.DisplaySnapshotNetwork::unload)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.display.DisplaySnapshotNetwork::stop)
        eventBus.addListener(ru.lazyhat.compukters.impl.display.AttachedDisplayNetwork::register)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.display.AttachedDisplayNetwork::tick)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.display.AttachedDisplayInteraction::click)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.display.AttachedDisplayNetwork::stop)
        eventBus.addListener(CompuktersServerConfig::onConfigLoading)
        eventBus.addListener(VmAdminNetwork::register)
        eventBus.addListener(PeripheralConfiguratorNetwork::register)
        eventBus.addListener(ru.lazyhat.compukters.impl.input.KeyboardControlNetwork::register)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.input.KeyboardControlLifecycle::tick)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.input.KeyboardControlLifecycle::logout)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.input.KeyboardControlLifecycle::stop)
        if (FMLEnvironment.dist == Dist.CLIENT) {
            IdeClientBootstrap.register(eventBus)
            eventBus.addListener(ru.lazyhat.compukters.impl.terminal.DroneOpeningScreen::register)
            ru.lazyhat.compukters.impl.network.WireClient
                .register(eventBus)
            DisplayClientBootstrap.register(eventBus)
            ru.lazyhat.compukters.impl.redstone.RedstonePortClientBootstrap
                .register(eventBus)
            ru.lazyhat.compukters.impl.peripheral.ConfiguratorOverlayBootstrap
                .register()
        }
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.peripheral.PeripheralNetworkLifecycle::onChunkLoad)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.peripheral.PeripheralOwnershipLifecycle::beforeServerTick)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.peripheral.PeripheralOwnershipLifecycle::onServerStopped)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.network.ComputerCableLifecycle::onChunkLoad)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.network.ComputerCableLifecycle::onChunkUnload)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.network.ComputerCableLifecycle::onLevelUnload)
        NeoForge.EVENT_BUS.addListener(NeoForgeWorldFileSystemStores::onLevelSave)
        NeoForge.EVENT_BUS.addListener(NeoForgeWorldFileSystemStores::beforeServerTick)
        NeoForge.EVENT_BUS.addListener(VmBenchmarkCommands::register)
        NeoForge.EVENT_BUS.addListener(ComputerCommands::register)
        NeoForge.EVENT_BUS.addListener(NeoForgeVmActorServices::onServerStarting)
        NeoForge.EVENT_BUS.addListener(NeoForgeWorldFileSystemStores::onServerStarting)
        NeoForge.EVENT_BUS.addListener(NeoForgeCompilerServices::onServerStarting)
        NeoForge.EVENT_BUS.addListener(
            EventPriority.HIGHEST,
            ServerTickEvent.Pre::class.java,
            NeoForgeVmActorServices::beforeServerTick,
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.NORMAL,
            ServerTickEvent.Post::class.java,
            VmBenchmarkCommands::afterServerTick,
        )
        NeoForge.EVENT_BUS.addListener(
            EventPriority.LOWEST,
            ServerTickEvent.Post::class.java,
            NeoForgeVmActorServices::afterServerTick,
        )
        NeoForge.EVENT_BUS.addListener(VmBenchmarkCommands::onServerStopping)
        NeoForge.EVENT_BUS.addListener(NeoForgeWorldFileSystemStores::onServerStopping)
        NeoForge.EVENT_BUS.addListener(NeoForgeVmActorServices::onServerStopping)
        NeoForge.EVENT_BUS.addListener(NeoForgeCompilerServices::onServerStopping)
        modContainer.registerConfig(ModConfig.Type.CLIENT, CompuktersClientConfig.SPEC)
        modContainer.registerConfig(ModConfig.Type.SERVER, CompuktersServerConfig.SPEC)
        LOGGER.debug { "$MOD_ID loaded Java 21 JNI VM from ${native.source}" }
    }

    companion object {
        internal fun requireNativeRuntime() =
            VmRuntime
                .also { it.install(JniRuntimeBackend) }
                .requireLoaded()
    }
}
