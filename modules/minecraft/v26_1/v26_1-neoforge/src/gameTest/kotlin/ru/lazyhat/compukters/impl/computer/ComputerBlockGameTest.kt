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

package ru.lazyhat.compukters.impl.computer

import net.minecraft.core.Holder
import net.minecraft.gametest.framework.TestData
import net.minecraft.gametest.framework.TestEnvironmentDefinition
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Rotation
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.RegisterGameTestsEvent
import ru.lazyhat.compukters.core.MOD_ID
import ru.lazyhat.compukters.impl.benchmark.VmBenchmarkGameTest

@EventBusSubscriber(modid = MOD_ID)
object ComputerBlockGameTest {
    @JvmStatic
    @SubscribeEvent
    fun registerTests(event: RegisterGameTestsEvent) {
        fun testData(name: String): TestData<Holder<TestEnvironmentDefinition<*>>> =
            TestData(
                event.registerEnvironment(
                    Identifier.fromNamespaceAndPath(MOD_ID, name),
                    TestEnvironmentDefinition.AllOf(),
                ),
                Identifier.fromNamespaceAndPath(MOD_ID, "empty"),
                // GameTestServer runs ticks without pacing; allow real filesystem/compiler workers to finish.
                if (System.getProperty("compukters.memoryProbe.population") != null) 2_000_000 else 100_000,
                0,
                true,
                Rotation.NONE,
                false,
                1,
                1,
                false,
                0,
            )
        if (System.getProperty("compukters.memoryProbe.population") != null) {
            event.registerTest(
                Identifier.fromNamespaceAndPath(MOD_ID, "vm_benchmark"),
                VmBenchmarkGameTest(testData("vm_benchmark")),
            )
            return
        }
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "redstone_port"),
            RedstonePortGameTest(testData("redstone_port")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "peripheral_transfer"),
            PeripheralTransferGameTest(testData("peripheral_transfer")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "chassis_door"),
            ChassisDoorGameTest(testData("chassis_door")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "remote_door"),
            RemoteDoorGameTest(false, testData("remote_door")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "wired_door"),
            RemoteDoorGameTest(true, testData("wired_door")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "creative_hardware"),
            CreativeHardwareGameTest(testData("creative_hardware")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "display_counter"),
            DisplayCounterGameTest(testData("display_counter")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "modular_assembly"),
            AssemblyGameTest(testData("modular_assembly")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "drone_dock"),
            DroneDockGameTest(testData("drone_dock")),
        )

        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "drone_cargo"),
            DroneCargoGameTest(testData("drone_cargo")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "computer_network"),
            ComputerNetworkGameTest(testData("computer_network")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "computer_cable"),
            ComputerCableGameTest(testData("computer_cable")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "computer_lifecycle"),
            ComputerLifecycleGameTest(testData("computer_lifecycle")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "computer_hibernation"),
            ComputerHibernationGameTest(testData("computer_hibernation")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "computer_redstone"),
            ComputerRedstoneGameTest(testData("computer_redstone")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "computer_sound"),
            ComputerSoundGameTest(testData("computer_sound")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "text_display"),
            TextDisplayGameTest(testData("text_display")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "graphical_display"),
            GraphicalDisplayGameTest(testData("graphical_display")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "graphical_display_hibernation"),
            GraphicalDisplayHibernationGameTest(testData("graphical_display_hibernation")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "peripheral_binding"),
            PeripheralBindingGameTest(testData("peripheral_binding")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "vm_actor_service"),
            VmActorServiceGameTest(testData("vm_actor_service")),
        )
        event.registerTest(
            Identifier.fromNamespaceAndPath(MOD_ID, "vm_benchmark"),
            VmBenchmarkGameTest(testData("vm_benchmark")),
        )
    }
}
