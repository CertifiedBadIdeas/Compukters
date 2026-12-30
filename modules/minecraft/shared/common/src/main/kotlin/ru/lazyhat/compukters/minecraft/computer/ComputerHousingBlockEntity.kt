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

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import ru.lazyhat.compukters.core.device.runtime.actor.ComputerBootProfile
import ru.lazyhat.compukters.core.device.runtime.program.ProgramDeploymentCandidate
import ru.lazyhat.compukters.core.device.runtime.program.ProgramResourceSnapshot
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalModifier
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import ru.lazyhat.compukters.lang.runtime.vm.TerminalUpdate
import ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
import java.util.concurrent.CompletableFuture

/** Version-specific subclasses only encode and decode the persisted block fields. */
abstract class ComputerHousingBlockEntity internal constructor(
    type: BlockEntityType<*>,
    position: BlockPos,
    blockState: BlockState,
    carrierFactory: ComputerCarrierFactory,
    identity: ComputerIdentityStorage,
    filesystemContextSource: ComputerFileSystemContextSource?,
) : BlockEntity(type, position, blockState) {
    internal var enteringDock = false
    internal var harvestedDrone: ItemStack? = null
    internal var computer = ComputerRuntime(this, carrierFactory, identity, filesystemContextSource)
        private set

    protected open val powerEnabled: Boolean get() = true
    internal val canBoot get() = powerEnabled

    protected open fun installedProfile(): ComputerBootProfile? = null

    internal fun bootProfile() = installedProfile()

    protected fun switchPower(on: Boolean) {
        if (!on) {
            computer.closeCarrier(hibernate = false)
            computer.clearRedstoneOutput()
        }
        computer.resumeExpected = false
        computer.powerOffReason = if (on) null else "shutdown"
        computer.loaded()
    }

    protected fun tickComputer() = serverTick()

    protected fun retireComputer() = destroyFileSystem()

    private val carrier get() = computer.carrier
    val terminalMachineId get() = computer.terminalMachineId
    val runtimeState get() = computer.runtimeState
    internal val peripheralCheckpointPending get() = computer.peripheralCheckpointPending

    internal fun peripheralResourcesAvailable() = computer.peripheralResourcesAvailable()

    protected open fun createArmDriver(): ArmDriver? = null

    val armDriver: ArmDriver?
        get() = computer.armDriver ?: createArmDriver()?.also { computer.armDriver = it }

    val droneHardware: DroneHardware? get() = computer.cargo?.hardware
    val droneExperience: DroneExperience? get() = computer.cargo?.experience

    fun cargoInventory(): net.minecraft.world.Container? = computer.cargo

    /** Capture once on the server. The bound runtime follows housing transfers. */
    fun trackHousing(): () -> ComputerHousingBlockEntity = computer::currentHousing

    fun computerId() = computer.identity.id()

    /** Called by movement code after placing a fresh housing and before removing the source. */
    fun transferRuntimeTo(target: ComputerHousingBlockEntity): Boolean {
        val running = computer
        val empty = target.computer
        if (!running.transferTo(empty)) return false
        computer = empty
        target.computer = running
        setChanged()
        target.setChanged()
        ru.lazyhat.compukters.minecraft.peripheral.PeripheralNetworkAccess
            .refresh(target)
        if (running.committedRedstoneOutput != 0) {
            Direction.entries.forEach {
                notifyOutputNeighbor(it)
                target.notifyOutputNeighbor(it)
            }
        }
        return true
    }

    fun prepareTerminalAsync() = computer.prepareTerminalAsync()

    fun terminalFullStateAsync(): CompletableFuture<TerminalState?> =
        carrier?.terminalFullStateAsync() ?: CompletableFuture.completedFuture(null)

    fun terminalChangesSinceAsync(revision: Long): CompletableFuture<TerminalUpdate?> =
        carrier?.terminalChangesSinceAsync(revision) ?: CompletableFuture.completedFuture(null)

    fun resourceSnapshotAsync(): CompletableFuture<ProgramResourceSnapshot?> =
        carrier?.resourceSnapshotAsync() ?: CompletableFuture.completedFuture(null)

    fun submitTerminalKeyAsync(
        key: TerminalKey,
        action: TerminalKeyAction,
        modifiers: Set<TerminalModifier> = emptySet(),
    ): CompletableFuture<Boolean> = carrier?.sendTerminalKeyAsync(key, action, modifiers) ?: CompletableFuture.completedFuture(false)

    fun submitTerminalTextAsync(value: String): CompletableFuture<Boolean> =
        carrier?.sendTerminalTextAsync(value) ?: CompletableFuture.completedFuture(false)

    fun verifyForDeployAsync(artifact: ByteArray) =
        carrier?.verifyForDeployAsync(artifact) ?: CompletableFuture.completedFuture<ProgramDeploymentCandidate?>(null)

    fun executableRevisionAsync(path: String) =
        carrier?.executableRevisionAsync(path) ?: CompletableFuture.completedFuture<VmExecutableRevision?>(null)

    fun fileStatAsync(path: ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath) =
        carrier?.fileStatAsync(path) ?: CompletableFuture.completedFuture<ru.lazyhat.compukters.lang.runtime.fs.VmFileStat?>(null)

    fun fileListAsync(
        path: ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath,
        startAfter: String?,
        maximumEntries: Int,
    ) = carrier?.fileListAsync(path, startAfter, maximumEntries)
        ?: CompletableFuture.completedFuture<ru.lazyhat.compukters.lang.runtime.fs.VmDirectoryListing?>(null)

    fun fileReadAsync(
        path: ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath,
        offset: Long,
        maximumBytes: Int,
        expectedGeneration: Long,
    ) = carrier?.fileReadAsync(path, offset, maximumBytes, expectedGeneration)
        ?: CompletableFuture.completedFuture<ru.lazyhat.compukters.lang.runtime.fs.VmFileChunk?>(null)

    fun deployAsync(
        path: String,
        expected: VmExecutableRevision,
        candidate: ProgramDeploymentCandidate,
    ) = carrier?.deployAsync(path, expected, candidate) ?: CompletableFuture.completedFuture<VmExecutableRevision?>(null)

    fun submitCanonicalLineAsync(line: CharArray): CompletableFuture<Boolean> =
        carrier?.submitCanonicalLineAsync(line) ?: CompletableFuture.completedFuture(false)

    internal abstract fun notifyOutputNeighbor(direction: Direction)

    internal fun redstoneOutput(direction: Direction) = computer.redstoneOutput(direction)

    internal fun markRedstoneInputDirty(direction: Direction? = null) = computer.markRedstoneInputDirty(direction)

    internal fun sampleRedstoneInputs(sample: (Direction) -> Int) = computer.sampleRedstoneInputs(sample)

    internal fun serverTick() {
        computer.cargo?.syncEquipment()
        computer.serverTick()
    }

    internal fun destroyFileSystem() = computer.destroyFileSystem()

    internal fun preparePlayerBreak(player: Player) {
        if (blockState.block is DroneBlock && !player.hasInfiniteMaterials() && player.hasCorrectToolForDrops(blockState)) {
            harvestedDrone = DroneItemState.pack(this, includeCargo = false)
        } else {
            destroyFileSystem()
        }
    }

    fun reboot(installSystem: Boolean = false) = computer.reboot(installSystem)

    /** Capture world-owned resources before a construction copies or removes any source block. */
    fun prepareBlockTransfer() {
        prepareBlockTransferAsync()
    }

    /** Completion includes the final VM checkpoint and release of its filesystem identity. */
    fun prepareBlockTransferAsync(): CompletableFuture<Void> {
        check((level as? ServerLevel)?.server?.isSameThread != false)
        return computer.closeCarrier()
    }

    override fun setRemoved() {
        computer.closeCarrier(hibernate = !enteringDock && harvestedDrone == null)
        super.setRemoved()
    }
}
