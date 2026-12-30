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

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import ru.lazyhat.compukters.core.device.computer.ProgramComputerState
import ru.lazyhat.compukters.core.device.computer.ProgramComputerStopReason
import ru.lazyhat.compukters.core.device.runtime.program.RedstoneCommitResult
import ru.lazyhat.compukters.core.device.runtime.program.RedstoneHostPort
import ru.lazyhat.compukters.core.device.runtime.program.SoundCommitResult
import ru.lazyhat.compukters.core.device.runtime.program.SoundHostPort
import ru.lazyhat.compukters.core.device.runtime.program.SoundRequest
import ru.lazyhat.compukters.lang.runtime.vm.RedstoneWire
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import java.util.concurrent.CompletableFuture
import kotlin.math.pow

/** The VM, filesystem lease and callbacks travel together. Only the current housing supplies world I/O. */
internal class ComputerRuntime(
    private var body: ComputerHousingBlockEntity,
    private val carrierFactory: ComputerCarrierFactory,
    val identity: ComputerIdentityStorage,
    private val filesystemContextSource: ComputerFileSystemContextSource?,
) {
    private val level get() = body.level
    private val blockPos get() = body.blockPos
    private val blockState get() = body.blockState

    private fun setChanged() = body.setChanged()

    fun currentHousing() = body

    val cargo = if ((blockState.block as? ComputerBlock)?.mobile == true) DroneCargo(::currentHousing) else null

    var binding: ComputerWorldBinding? = null
        private set
    var armDriver: ArmDriver? = null
    private var lastTick: Int? = null
    private var retired = false
    private var fresh = true

    var carrier: ComputerCarrier? = null
        private set
    var resumeExpected = false
    var powerOffReason: String? = null

    @Volatile
    internal var peripheralCheckpointPending: Boolean = false
        private set

    internal fun peripheralResourcesAvailable(): Boolean = runtimeState.isPoweredOn() || carrier?.restoring == true

    private var filesystemLease: ComputerFileSystemLease? = null
    private var carrierClosed = CompletableFuture.completedFuture<Void>(null)
    var committedRedstoneOutput = 0
    private var sampledRedstoneInputs = IntArray(RedstoneWire.SIDE_COUNT)
    private var dirtyRedstoneInputs = RedstoneWire.ALL_SIDES_MASK
    private var pendingInitialRedstoneInput: Int? = null
    private var carrierRetryTicks = 0
    private val soundCooldown = SoundCooldown(SOUND_COOLDOWN_TICKS)
    private val redstoneHostPort = RedstoneHostPort(::commitRedstoneOutput)
    private val soundHostPort = SoundHostPort(::emitSounds)

    var terminalMachineId: Long? = null
        private set

    var runtimeState: ProgramComputerState = neverStarted()
        private set

    fun prepareTerminalAsync(): CompletableFuture<TerminalState?> {
        if (!body.canBoot || powerOffReason != null) return CompletableFuture.completedFuture(null)
        val current = carrier ?: attachCarrier() ?: return CompletableFuture.completedFuture(null)
        if (current.state == neverStarted() && !current.restoring) runtimeState = current.restore(resumeExpected)
        return current.terminalFullStateAsync()
    }

    internal fun redstoneOutput(direction: Direction): Int =
        redstoneOutputField(committedRedstoneOutput, localSide(blockState.getValue(ComputerBlock.FACING), direction))

    internal fun markRedstoneInputDirty(direction: Direction? = null) {
        dirtyRedstoneInputs =
            if (direction == null) {
                RedstoneWire.ALL_SIDES_MASK
            } else {
                dirtyRedstoneInputs or (1 shl localSide(blockState.getValue(ComputerBlock.FACING), direction).ordinal)
            }
    }

    internal fun sampleRedstoneInputs(sample: (Direction) -> Int): Int? {
        val dirty = dirtyRedstoneInputs
        var changed = 0
        LocalRedstoneSide.entries.forEach { side ->
            val bit = 1 shl side.ordinal
            if (dirty and bit == 0) return@forEach
            val level = sample(worldDirection(blockState.getValue(ComputerBlock.FACING), side))
            require(level in 0..RedstoneWire.SIGNAL_MASK) { "vanilla redstone level is out of range" }
            if (sampledRedstoneInputs[side.ordinal] != level) {
                sampledRedstoneInputs[side.ordinal] = level
                changed = changed or bit
            }
        }
        dirtyRedstoneInputs = 0
        return changed.takeIf { it != 0 }?.let { RedstoneWire.packInput(it, sampledRedstoneInputs) }
    }

    internal fun serverTick() {
        if (!body.canBoot || retired || powerOffReason != null) return
        val tick = (level as? ServerLevel)?.server?.tickCount
        if (tick != null && lastTick == tick) return
        lastTick = tick
        armDriver?.tick()
        if (carrier == null && carrierRetryTicks > 0) {
            carrierRetryTicks--
            return
        }
        val current = carrier ?: attachCarrier() ?: return
        if (current.state == neverStarted() && !current.restoring) {
            runtimeState = current.restore(resumeExpected)
        }
        val serverLevel = level as? ServerLevel
        val redstoneInput =
            serverLevel?.let {
                sampleRedstoneInputs { direction ->
                    serverLevel.getSignal(blockPos.relative(direction), direction)
                }
            }
        if (runtimeState.isPoweredOn()) {
            // A sampled startup signal may predate the asynchronous actor's boot completion.
            // Replay its latest complete snapshot once, then resume ordinary changed-side packets.
            val initialInput = pendingInitialRedstoneInput
            val input =
                if (initialInput != null) {
                    RedstoneWire.withAllInputSidesChanged(redstoneInput ?: initialInput)
                } else {
                    redstoneInput
                }
            pendingInitialRedstoneInput = null
            runtimeState = current.serverTick(serverLevel?.server?.tickCount?.toLong() ?: 0L, input)
        } else {
            if (redstoneInput != null) pendingInitialRedstoneInput = redstoneInput
            // Initial admission can be waiting for storage before a powered-on state exists.
            runtimeState = current.serverTick(serverLevel?.server?.tickCount?.toLong() ?: 0L)
        }
    }

    /** Discards execution state while retaining the computer identity and /home files. */
    fun reboot(installSystem: Boolean = false): ProgramComputerState {
        if (!body.canBoot) return runtimeState
        powerOffReason = null
        resumeExpected = false
        setChanged()
        val current = carrier ?: attachCarrier() ?: return runtimeState
        runtimeState = current.reboot(installSystem)
        return runtimeState
    }

    internal fun destroyFileSystem() {
        if (retired) return
        ru.lazyhat.compukters.minecraft.peripheral.PeripheralNetworkAccess
            .detach(body)
        val serverLevel = level as? ServerLevel ?: return
        val source = filesystemContextSource ?: return
        closeCarrier(hibernate = false)
        source.tombstone(serverLevel, identity.id())
    }

    fun loaded() {
        cargo?.equipmentChanged()
        fresh = false
        sampledRedstoneInputs = IntArray(RedstoneWire.SIDE_COUNT)
        pendingInitialRedstoneInput = null
        dirtyRedstoneInputs = RedstoneWire.ALL_SIDES_MASK
        runtimeState =
            when (powerOffReason) {
                "halted" -> ProgramComputerState.PoweredOff(ProgramComputerStopReason.Halted(null))
                "shutdown" -> ProgramComputerState.PoweredOff(ProgramComputerStopReason.Shutdown)
                else -> neverStarted()
            }
    }

    /** Both bodies are loaded and owned by the server thread. No detach window is observable. */
    fun transferTo(empty: ComputerRuntime): Boolean {
        if (body === empty.body || body.isRemoved || empty.body.isRemoved || level !== empty.level) return false
        if (blockState.block !== empty.blockState.block) return false
        if (!empty.fresh || empty.retired || carrier == null || !runtimeState.isPoweredOn() || carrier?.restoring == true) return false
        val world = level as? ServerLevel
        if (world != null) {
            check(world.server.isSameThread)
            for (housing in listOf(body, empty.body)) {
                val pos = housing.blockPos
                if (!world.hasChunkAt(pos) || world.getBlockEntity(pos) !== housing ||
                    ru.lazyhat.compukters.minecraft.peripheral.PeripheralBlockTransfers
                        .blocksComputer(world, pos) ||
                    ComputerWorldBinding.wired(world, pos)
                ) {
                    return false
                }
            }
        } else if (level != null) {
            return false
        }
        if (binding?.pinned == true) return false
        val previous = body
        body = empty.body
        empty.body = previous
        empty.retired = true
        binding?.move(blockPos, blockState)
        dirtyRedstoneInputs = RedstoneWire.ALL_SIDES_MASK
        pendingInitialRedstoneInput = RedstoneWire.packInput(RedstoneWire.ALL_SIDES_MASK, sampledRedstoneInputs)
        return true
    }

    private fun createCarrier(): ComputerCarrier? {
        fresh = false
        val deviceId = identity.id().hashCode()
        val machineId = ComputerMachineEpochs.next()
        val filesystem =
            (level as? ServerLevel)?.let { serverLevel ->
                filesystemContextSource?.create(serverLevel, identity.id(), SystemDistributionImage.packaged())
            }
        filesystem?.installed = body.bootProfile()
        val worldBinding = (level as? ServerLevel)?.let { ComputerWorldBinding(it, blockPos, blockState) }
        val created =
            carrierFactory.create(
                deviceId = deviceId,
                machineEpoch = machineId,
                stateSink = publish@{ _, state ->
                    if (terminalMachineId != machineId) return@publish
                    runtimeState = state
                    if (state.isPoweredOn()) {
                        powerOffReason = null
                        resumeExpected = true
                        setChanged()
                    } else if (state is ProgramComputerState.PoweredOff &&
                        (state.reason is ProgramComputerStopReason.Halted || state.reason == ProgramComputerStopReason.Shutdown)
                    ) {
                        powerOffReason = if (state.reason == ProgramComputerStopReason.Shutdown) "shutdown" else "halted"
                        resumeExpected = false
                        setChanged()
                    }
                },
                filesystem = filesystem,
                redstoneHostPort = redstoneHostPort,
                soundHostPort = soundHostPort,
                addonHost = worldBinding?.host,
                initialRedstoneOutput = committedRedstoneOutput,
            )
        if (created == null) return null
        binding = worldBinding
        terminalMachineId = machineId
        filesystemLease = filesystem?.attach(created::filesystemGeneration) { drainCarrier(created) }
        return created
    }

    private fun attachCarrier(): ComputerCarrier? {
        if (!body.canBoot || retired || !carrierClosed.isDone || carrierClosed.isCompletedExceptionally ||
            (level as? ServerLevel)?.let {
                ru.lazyhat.compukters.minecraft.peripheral.PeripheralBlockTransfers
                    .blocksComputer(it, blockPos)
            } == true
        ) {
            return null
        }
        if (!filesystemAvailable()) {
            scheduleCarrierRetry()
            return null
        }
        return createCarrier()?.also {
            carrier = it
            carrierRetryTicks = 0
        } ?: run {
            scheduleCarrierRetry()
            null
        }
    }

    private fun scheduleCarrierRetry() {
        // A moving/reloading carrier may briefly wait for its predecessor's close barrier.
        // Retry saved execution next tick rather than adding a full second at ordinary 20 TPS.
        carrierRetryTicks = if (resumeExpected) 0 else CARRIER_RETRY_INTERVAL_TICKS - 1
    }

    private fun filesystemAvailable(): Boolean =
        (level as? ServerLevel)?.let { filesystemContextSource?.available(it, identity.id()) } != false

    fun clearRedstoneOutput() {
        if (committedRedstoneOutput == 0) return
        // NBT can be read before the housing is attached to a world.
        if (level is ServerLevel && !body.isRemoved) {
            commitRedstoneOutput(0)
        } else {
            committedRedstoneOutput = 0
        }
    }

    private fun commitRedstoneOutput(packed: Int): RedstoneCommitResult {
        val serverLevel = requireNotNull(level as? ServerLevel) { "redstone output requires a server level" }
        check(serverLevel.server.isSameThread) { "redstone output must be committed on the server thread" }
        val validated = RedstoneWire.requireOutputRegister(packed)
        if (validated == committedRedstoneOutput) return RedstoneCommitResult.Committed
        val previous = committedRedstoneOutput
        committedRedstoneOutput = validated
        setChanged()
        LocalRedstoneSide.entries.forEach { side ->
            if (redstoneOutputField(previous, side) != redstoneOutputField(validated, side)) {
                val direction = worldDirection(blockState.getValue(ComputerBlock.FACING), side)
                body.notifyOutputNeighbor(direction)
            }
        }
        return RedstoneCommitResult.Committed
    }

    private fun emitSounds(requests: List<SoundRequest>): SoundCommitResult {
        val serverLevel = requireNotNull(level as? ServerLevel) { "sound emission requires a server level" }
        check(serverLevel.server.isSameThread) { "sound emission must run on the server thread" }
        val tick = serverLevel.server.tickCount.toLong()
        val admissions =
            requests.map { request ->
                if (!soundCooldown.isReady(tick) || !ComputerSoundBudget.tryAcquire(serverLevel, tick)) {
                    false
                } else {
                    serverLevel.playSound(
                        null,
                        blockPos,
                        SoundEvents.NOTE_BLOCK_PLING.value(),
                        SoundSource.BLOCKS,
                        request.volume / 100.0f,
                        2.0.pow((request.note - 12) / 12.0).toFloat(),
                    )
                    soundCooldown.markEmitted(tick)
                    true
                }
            }
        return SoundCommitResult.Completed(admissions)
    }

    fun closeCarrier(hibernate: Boolean = true): CompletableFuture<Void> {
        armDriver = null
        if (carrier == null && filesystemLease == null) return carrierClosed
        val current = carrier
        val close = { closeRuntime(current, hibernate) }
        carrier = null
        binding = null
        carrierRetryTicks = 0
        terminalMachineId = null
        runtimeState = ProgramComputerState.Closed
        carrierClosed =
            filesystemLease?.release(close) ?: requireNotNull(close()) { "deferred close requires a filesystem lifecycle" }.thenAccept { }
        filesystemLease = null
        return carrierClosed
    }

    private fun drainCarrier(current: ComputerCarrier): CompletableFuture<Long?>? {
        val closed = closeRuntime(current, hibernate = true)
        if (carrier !== current) return closed
        armDriver = null
        carrier = null
        binding = null
        carrierRetryTicks = 0
        terminalMachineId = null
        runtimeState = ProgramComputerState.Closed
        filesystemLease = null
        return closed
    }

    private fun closeRuntime(
        current: ComputerCarrier?,
        hibernate: Boolean,
    ): CompletableFuture<Long?>? {
        if (current == null) return CompletableFuture.completedFuture(null)
        peripheralCheckpointPending = hibernate
        val closed: CompletableFuture<Long?>? =
            try {
                if (hibernate) {
                    current.tryHibernateAsync(
                        (level as? ServerLevel)?.server?.tickCount?.toLong() ?: 0L,
                    )
                } else {
                    current.closeAsync()
                }
            } catch (failure: Exception) {
                current.closeAsync().handle { _, closing ->
                    if (closing != null) failure.addSuppressed(closing)
                    throw java.util.concurrent.CompletionException(failure)
                }
            }
        return closed?.whenComplete { _, _ -> peripheralCheckpointPending = false }
    }

    private fun ProgramComputerState.isPoweredOn(): Boolean =
        this == ProgramComputerState.Running ||
            this == ProgramComputerState.WaitingForInput ||
            this == ProgramComputerState.WaitingForCompiler

    private companion object {
        const val CARRIER_RETRY_INTERVAL_TICKS = 20
        const val SOUND_COOLDOWN_TICKS = 4

        fun neverStarted(): ProgramComputerState = ProgramComputerState.PoweredOff(ProgramComputerStopReason.NeverStarted)
    }
}
