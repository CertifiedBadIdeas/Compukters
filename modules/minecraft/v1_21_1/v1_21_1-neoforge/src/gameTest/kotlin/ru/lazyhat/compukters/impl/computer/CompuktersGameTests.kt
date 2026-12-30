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

import net.minecraft.gametest.framework.GameTest
import net.minecraft.gametest.framework.GameTestHelper
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.event.RegisterGameTestsEvent
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate
import ru.lazyhat.compukters.core.MOD_ID
import ru.lazyhat.compukters.impl.benchmark.VmBenchmarkGameTestScenario

@PrefixGameTestTemplate(false)
object CompuktersGameTests {
    @JvmStatic
    @GameTest(batch = "redstone_port", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun redstonePort(helper: GameTestHelper) = RedstonePortGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "peripheral_transfer", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun peripheralTransfer(helper: GameTestHelper) = PeripheralTransferGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "chassis_door", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun chassisDoor(helper: GameTestHelper) = ChassisDoorGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "remote_door", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun remoteDoor(helper: GameTestHelper) = RemoteDoorGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "wired_door", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun wiredDoor(helper: GameTestHelper) = RemoteDoorGameTestScenario.run(helper, wired = true)

    @JvmStatic
    @GameTest(batch = "creative_hardware", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun creativeHardware(helper: GameTestHelper) = CreativeHardwareGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "display_counter", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun displayCounter(helper: GameTestHelper) = DisplayCounterGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "modular_assembly", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun modularAssembly(helper: GameTestHelper) = AssemblyGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "drone_dock", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun droneDock(helper: GameTestHelper) = DroneDockGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "drone_cargo", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun droneCargo(helper: GameTestHelper) = DroneCargoGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "computer_network", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun computerNetwork(helper: GameTestHelper) = ComputerNetworkGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "computer_cable", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun computerCable(helper: GameTestHelper) = ComputerCableGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "lifecycle",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun computerLifecycle(helper: GameTestHelper) = ComputerLifecycleGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "hibernation",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun computerHibernation(helper: GameTestHelper) = ComputerHibernationGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "redstone",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun computerRedstone(helper: GameTestHelper) = ComputerRedstoneGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "sound",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun computerSound(helper: GameTestHelper) = ComputerSoundGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "text_display",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun textDisplay(helper: GameTestHelper) = TextDisplayGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "graphical_display", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = TIMEOUT_TICKS)
    fun graphicalDisplay(helper: GameTestHelper) = GraphicalDisplayGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "graphical_display_hibernation",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun graphicalDisplayHibernation(helper: GameTestHelper) = GraphicalDisplayHibernationGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "peripheral_binding",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun peripheralBinding(helper: GameTestHelper) = PeripheralBindingGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "actor_service",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun vmActorService(helper: GameTestHelper) = VmActorServiceGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(
        batch = "benchmark",
        template = EMPTY_TEMPLATE,
        templateNamespace = "compukters",
        timeoutTicks = TIMEOUT_TICKS,
    )
    fun vmBenchmark(helper: GameTestHelper) = VmBenchmarkGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "keyboard", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = 5000)
    fun computerKeyboard(helper: GameTestHelper) = ComputerKeyboardGameTestScenario.run(helper)

    @JvmStatic
    @GameTest(batch = "attached_display", template = EMPTY_TEMPLATE, templateNamespace = "compukters", timeoutTicks = 5000)
    fun attachedDisplay(helper: GameTestHelper) = AttachedDisplayGameTestScenario.run(helper)

    private const val EMPTY_TEMPLATE = "empty"
    private const val TIMEOUT_TICKS = 100_000
}

@EventBusSubscriber(modid = MOD_ID)
object CompuktersGameTestRegistration {
    @JvmStatic
    @SubscribeEvent
    fun registerTests(event: RegisterGameTestsEvent) {
        event.register(CompuktersGameTests::class.java)
    }
}
