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

import net.neoforged.fml.config.ModConfig
import net.neoforged.fml.event.config.ModConfigEvent
import net.neoforged.neoforge.common.ModConfigSpec
import ru.lazyhat.compukters.core.device.runtime.actor.NativeProgramRuntimeService
import ru.lazyhat.compukters.core.device.runtime.actor.VmActorSchedulerConfig
import ru.lazyhat.compukters.core.device.runtime.actor.VmCapacityGovernorConfig
import java.util.concurrent.CompletableFuture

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
            .comment("Fixed Guest instructions per computer per tick, capped by instructions_per_computer_per_tick")
            .defineInRange(
                "vm.nominal_instructions_per_computer_per_tick",
                VmCapacityGovernorConfig.DEFAULT_NOMINAL_INSTRUCTIONS,
                1,
                Int.MAX_VALUE,
            )
    private val workerTimeBudgetMicros =
        builder
            .comment("Microseconds per VM worker per tick. Zero uses host_share_percent.")
            .defineInRange("vm.worker_time_budget_us", 0, 0, VmCapacityGovernorConfig.MAX_WORKER_MICROS)
    private val fuelPerComputer =
        builder
            .comment("Fixed plus dynamic Guest work units per active computer per tick")
            .defineInRange(
                "vm.fuel_per_computer_per_tick",
                VmCapacityGovernorConfig.DEFAULT_FUEL,
                VmCapacityGovernorConfig.MIN_FUEL,
                Int.MAX_VALUE,
            )
    private val hostSharePercent =
        builder
            .comment("Execution time per VM worker as a percentage of 50 ms, independent of instruction credit")
            .defineInRange("vm.host_share_percent", 20, 1, 50)

    private val peripheralRadius =
        builder
            .comment(
                "Maximum Euclidean distance in blocks from a computer to its bound peripheral; loaded devices in the same dimension only",
            ).defineInRange("peripherals.access_radius", 64, 1, 1024)

    fun peripheralAccessRadius(): Int = peripheralRadius.get()

    private val generatorPower =
        builder
            .comment("Maximum FE generated and delivered per tick across all sides.")
            .defineInRange("generator.power", 4, 1, 2000)
    private val generatorEfficiency =
        builder
            .comment("Fuel yield in percent. At 100%, one furnace burn tick yields 4 FE.")
            .defineInRange("generator.efficiency_percent", 100, 1, 10000)

    fun generatorPower(): Int = generatorPower.get()

    fun generatorYield(ticks: Int): Long = ticks.toLong() * 4 * generatorEfficiency.get() / 100

    val SPEC: ModConfigSpec = builder.build()

    @Volatile
    private var serverConfig: ModConfig? = null

    fun onConfigLoading(event: ModConfigEvent.Loading) {
        if (event.config.spec === SPEC) serverConfig = event.config
    }

    /** Capture the loaded file before dispatch. A later world must never receive this write. */
    internal fun saveWorkerTime(micros: Int): CompletableFuture<Void> {
        require(micros in 0..VmCapacityGovernorConfig.MAX_WORKER_MICROS)
        val loaded = checkNotNull(serverConfig?.loadedConfig)
        val path = workerTimeBudgetMicros.path
        val before = workerTimeBudgetMicros.get()
        return CompletableFuture.runAsync {
            val config = loaded.config()
            config.set<Any>(path, micros)
            try {
                loaded.save()
            } catch (failure: Exception) {
                config.set<Any>(path, before)
                throw failure
            }
        }
    }

    internal fun refreshWorkerTime() = workerTimeBudgetMicros.clearCache()

    fun maximumActors(): Int = maximumActors.get()

    fun instructionsPerComputerPerTick(): Int = instructionsPerComputerPerTick.get()

    fun capacityGovernorConfig(): VmCapacityGovernorConfig =
        VmCapacityGovernorConfig(
            hostSharePercent = hostSharePercent.get(),
            workerTimeBudgetMicros = workerTimeBudgetMicros.get(),
            fuelPerComputerPerTick = fuelPerComputer.get(),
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
