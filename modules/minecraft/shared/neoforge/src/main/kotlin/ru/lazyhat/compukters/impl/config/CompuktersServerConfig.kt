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

package ru.lazyhat.compukters.impl.config

import net.neoforged.neoforge.common.ModConfigSpec
import ru.lazyhat.compukters.core.device.runtime.actor.NativeProgramRuntimeService
import ru.lazyhat.compukters.core.device.runtime.actor.VmActorSchedulerConfig
import ru.lazyhat.compukters.core.device.runtime.actor.VmCapacityGovernorConfig

object CompuktersServerConfig {
    private val builder = ModConfigSpec.Builder()
    private val defaultWorkers = VmActorSchedulerConfig.defaultWorkerCount()

    private val workerCount =
        builder
            .comment("Number of Rust worker threads used to execute VM actors")
            .defineInRange("vm.workers", defaultWorkers, 1, MAXIMUM_WORKERS)
    private val maximumActors =
        builder
            .comment("Maximum number of resident VM actors per server")
            .defineInRange(
                "vm.maximum_actors",
                VmActorSchedulerConfig.DEFAULT_MAXIMUM_ACTORS,
                1,
                16_384,
            )
    private val mailboxCapacity =
        builder
            .comment("Maximum accepted commands waiting for one VM actor")
            .defineInRange("vm.mailbox_capacity", 64, 1, 1_024)
    private val resultCapacityPerWorker =
        builder
            .comment("Per-worker contribution to the bounded fleet result and transport capacity")
            .defineInRange("vm.result_capacity_per_worker", 256, 1, 4_096)
    private val instructionsPerComputerPerTick =
        builder
            .comment("Maximum Guest instructions a single computer may retire per server tick")
            .defineInRange(
                "vm.instructions_per_computer_per_tick",
                NativeProgramRuntimeService.DEFAULT_INSTRUCTIONS_PER_COMPUTER_PER_TICK,
                1,
                Int.MAX_VALUE,
            )
    private val nominalInstructionsPerComputerPerTick =
        builder
            .comment("Normal per-computer Guest credit before sustained demand permits bursts up to the configured maximum")
            .defineInRange(
                "vm.nominal_instructions_per_computer_per_tick",
                VmCapacityGovernorConfig.DEFAULT_NOMINAL_INSTRUCTIONS,
                1,
                Int.MAX_VALUE,
            )
    private val hostSharePercent =
        builder
            .comment("Maximum calibrated share of one server tick granted to Guest VM instructions, in percent")
            .defineInRange("vm.host_share_percent", 5, 1, 50)

    private val peripheralRadius =
        builder
            .comment(
                "Maximum Euclidean distance in blocks from a computer to its bound peripheral; loaded devices in the same dimension only",
            ).defineInRange("peripherals.access_radius", 64, 1, 1024)

    fun peripheralAccessRadius(): Int = peripheralRadius.get()

    val SPEC: ModConfigSpec = builder.build()

    fun maximumActors(): Int = maximumActors.get()

    fun instructionsPerComputerPerTick(): Int = instructionsPerComputerPerTick.get()

    fun capacityGovernorConfig(): VmCapacityGovernorConfig =
        VmCapacityGovernorConfig(
            hostSharePercent = hostSharePercent.get(),
            nominalInstructionsPerComputerPerTick = nominalInstructionsPerComputerPerTick.get(),
        )

    fun schedulerConfig(): VmActorSchedulerConfig =
        VmActorSchedulerConfig(
            workerCount = workerCount.get(),
            maximumActors = maximumActors(),
            mailboxCapacity = mailboxCapacity.get(),
            resultCapacityPerWorker = resultCapacityPerWorker.get(),
        )

    private const val MAXIMUM_WORKERS = 64
}
