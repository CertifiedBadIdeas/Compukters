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

package ru.lazyhat.compukters.impl.benchmark

internal class VmBenchmarkAreaRun(
    private val dispatch: VmBenchmarkAreaDispatch,
    private val workload: VmBenchmarkAreaWorkload,
    private val rounds: Int,
    private val startedTick: Long,
) {
    init {
        require(rounds > 0) { "area benchmark rounds must be positive" }
        require(startedTick >= 0) { "area benchmark start tick must not be negative" }
    }

    private var cursor = 0
    private var finished: VmBenchmarkAreaSnapshot? = null

    /** Bound terminal requests per server tick, rotating through larger groups fairly. */
    fun tick(worldTick: Long): VmBenchmarkAreaSnapshot {
        finished?.let { return it }
        val elapsed = worldTick - startedTick
        var remaining = MAX_READS_PER_TICK
        val deliveries = dispatch.deliveries
        val bootLimit = BOOT_GRACE_TICKS + deliveries.size * 8L
        for (i in deliveries.indices) {
            val delivery = deliveries[cursor]
            cursor = (cursor + 1) % deliveries.size
            val deadline = if (delivery.accepted.isDone) bootLimit + rounds * 16L else bootLimit
            if (elapsed >= deadline) {
                delivery.computer.expire()
            } else if (delivery.computer.poll(elapsed) && --remaining == 0) {
                break
            }
        }
        return snapshot(worldTick)
    }

    private companion object {
        const val MAX_READS_PER_TICK = 16
        const val BOOT_GRACE_TICKS = 1200L
    }

    fun snapshot(worldTick: Long): VmBenchmarkAreaSnapshot {
        require(worldTick >= startedTick) { "area benchmark world tick precedes its start" }
        finished?.let { return it }
        var pending = 0
        var accepted = 0
        var rejected = 0
        var active = 0
        var completed = 0
        var unavailable = 0
        dispatch.deliveries.forEach { delivery ->
            if (!delivery.accepted.isDone) {
                pending++
                return@forEach
            }
            if (delivery.accepted.getNow(false) != true) {
                rejected++
                return@forEach
            }
            accepted++
            when (delivery.computer.benchmarkState()) {
                VmBenchmarkAreaComputerState.ACTIVE -> active++
                VmBenchmarkAreaComputerState.COMPLETED -> completed++
                VmBenchmarkAreaComputerState.UNAVAILABLE -> unavailable++
            }
        }
        val status =
            when {
                pending > 0 || active > 0 -> VmBenchmarkAreaStatus.RUNNING
                rejected > 0 || unavailable > 0 || dispatch.limitedComputers > 0 -> VmBenchmarkAreaStatus.FAILED
                else -> VmBenchmarkAreaStatus.COMPLETED
            }
        return VmBenchmarkAreaSnapshot(
            status = status,
            workload = workload,
            rounds = rounds,
            scheduledComputers = dispatch.scheduledComputers,
            pendingComputers = pending,
            acceptedComputers = accepted,
            rejectedComputers = rejected,
            activeComputers = active,
            completedComputers = completed,
            unavailableComputers = unavailable,
            limitedComputers = dispatch.limitedComputers,
            elapsedTicks = worldTick - startedTick,
            expectedWorldRequests = accepted.toLong() * rounds * workload.worldRequestsPerRound,
        ).also { if (status != VmBenchmarkAreaStatus.RUNNING) finished = it }
    }
}

internal data class VmBenchmarkAreaSnapshot(
    val status: VmBenchmarkAreaStatus,
    val workload: VmBenchmarkAreaWorkload,
    val rounds: Int,
    val scheduledComputers: Int,
    val pendingComputers: Int,
    val acceptedComputers: Int,
    val rejectedComputers: Int,
    val activeComputers: Int,
    val completedComputers: Int,
    val unavailableComputers: Int,
    val limitedComputers: Int,
    val elapsedTicks: Long,
    val expectedWorldRequests: Long,
)

internal enum class VmBenchmarkAreaStatus {
    RUNNING,
    COMPLETED,
    FAILED,
}
