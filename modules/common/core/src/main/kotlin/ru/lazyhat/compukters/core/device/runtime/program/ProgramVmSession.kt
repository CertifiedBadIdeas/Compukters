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

package ru.lazyhat.compukters.core.device.runtime.program

import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.fs.ComputerId
import ru.lazyhat.compukters.lang.runtime.fs.InstalledDrives
import ru.lazyhat.compukters.lang.runtime.fs.VmDirectoryListing
import ru.lazyhat.compukters.lang.runtime.fs.VmFileChunk
import ru.lazyhat.compukters.lang.runtime.fs.VmFileStat
import ru.lazyhat.compukters.lang.runtime.fs.VmSystemImage
import ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath
import ru.lazyhat.compukters.lang.runtime.fs.WorldFileSystemStore
import ru.lazyhat.compukters.lang.runtime.vm.FleetSessionOwner
import ru.lazyhat.compukters.lang.runtime.vm.FleetTimer
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalModifier
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import ru.lazyhat.compukters.lang.runtime.vm.TerminalUpdate
import ru.lazyhat.compukters.lang.runtime.vm.VmAdvanceResult
import ru.lazyhat.compukters.lang.runtime.vm.VmBridgeException
import ru.lazyhat.compukters.lang.runtime.vm.VmDeploymentCandidate
import ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
import ru.lazyhat.compukters.lang.runtime.vm.VmGuestRam
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmOutcome
import ru.lazyhat.compukters.lang.runtime.vm.VmResourceSnapshot
import ru.lazyhat.compukters.lang.runtime.vm.VmSession

internal class CheckpointTarget(
    val store: WorldFileSystemStore,
    val entry: WorldFileSystemStore.Checkpoint,
)

internal interface ProgramVmSession : AutoCloseable {
    fun checkpointTarget(hostState: ByteArray): CheckpointTarget? = null

    fun advance(
        guestBudget: Int,
        maintenanceBudget: Int,
        hostRequestBudget: Int,
    ): VmOutcome

    fun advanceWithRetirementLimit(
        guestBudget: Int,
        maintenanceBudget: Int,
        hostRequestBudget: Int,
        retirementLimit: Int,
    ): VmAdvanceResult = error("retirement-limited advance is unavailable")

    fun resume(
        identity: VmHostRequestIdentity,
        response: HostResponse,
    )

    fun completeCompilationArtifact(
        token: Long,
        artifact: ByteArray,
    )

    fun completeCompilationFailure(
        token: Long,
        diagnostics: String,
    )

    fun commitTerminal()

    fun terminalFullState(): TerminalState

    fun terminalChangesSince(revision: Long): TerminalUpdate

    fun sendTerminalKey(
        key: TerminalKey,
        action: TerminalKeyAction,
        modifiers: Set<TerminalModifier>,
    )

    fun sendTerminalText(value: String)

    fun filesystemGeneration(): Long

    fun resourceSnapshot(): VmResourceSnapshot = error("resource snapshot is unavailable")

    fun fileStat(path: VmVirtualPath): VmFileStat

    fun fileList(
        path: VmVirtualPath,
        startAfter: String?,
        maximumEntries: Int,
    ): VmDirectoryListing

    fun fileRead(
        path: VmVirtualPath,
        offset: Long,
        maximumBytes: Int,
        expectedGeneration: Long,
    ): VmFileChunk

    fun verifyForDeploy(artifact: ByteArray): ProgramDeploymentCandidate

    fun executableRevision(path: String): VmExecutableRevision

    fun deploy(
        path: String,
        expected: VmExecutableRevision,
        candidate: ProgramDeploymentCandidate,
    ): VmExecutableRevision

    fun submitCanonicalLine(line: CharArray)

    fun submitRedstoneInput(packet: Int)

    fun confirmRedstoneOutput(packed: Int)

    fun checkpoint(hostState: ByteArray): Unit = error("checkpoint capture is unavailable")

    /** Transfers exclusive ownership; on refusal this session remains usable. */
    fun transferToFleet(
        fleet: FleetSessionOwner,
        tick: Long,
        timers: List<FleetTimer>,
    ): Long = error("fleet transfer is unavailable")

    /** Recovers an already detached machine into this same filesystem-bound session. */
    fun recoverFromFleet(
        fleet: FleetSessionOwner,
        machine: Long,
    ): Unit = error("fleet recovery is unavailable")

    /** Releases the wrapper only after the fleet reports that it stopped the machine. */
    fun acknowledgeFleetStop(
        fleet: FleetSessionOwner,
        machine: Long,
    ): Unit = error("fleet stop is unavailable")
}

interface ProgramDeploymentCandidate : AutoCloseable

private class NativeProgramDeploymentCandidate(
    val delegate: VmDeploymentCandidate,
) : ProgramDeploymentCandidate {
    override fun close() = delegate.close()
}

internal fun interface ProgramVmSessionFactory {
    fun open(artifact: ByteArray): ProgramVmSession

    fun boot(): ProgramVmSession = throw VmBridgeException("system boot is not configured")

    fun restoreBoot(): ProgramVmRestoration? = null

    fun discardCheckpoint() = Unit

    fun installSystem(): Unit = throw VmBridgeException("system installation is not configured")
}

internal data class ProgramVmRestoration(
    val session: ProgramVmSession,
    val hostState: ByteArray,
)

class BootStorage(
    val drives: InstalledDrives,
    val resume: Boolean,
    val install: Boolean,
) {
    init {
        require(!resume || !install)
    }
}

internal class ProgramFileSystemLaunchContext(
    val store: WorldFileSystemStore,
    val computerId: ComputerId,
    private val systemImage: VmSystemImage,
    private val storage: BootStorage? = null,
) {
    private var installPending = storage?.install == true

    // Only the bootstrap worker may acquire drives or wait on durable writes.
    private fun selectDrives() {
        storage?.let { store.selectDrives(computerId, it.drives) }
    }

    fun open(
        artifact: ByteArray,
        capabilitySchemas: List<HostCapabilitySchema>,
        ram: VmGuestRam,
    ): VmSession {
        selectDrives()
        return VmSession.openInStore(artifact, store, computerId, systemImage.copyBytes(), capabilitySchemas, ram)
    }

    fun restoreBoot(
        capabilitySchemas: List<HostCapabilitySchema>,
        ram: VmGuestRam,
    ): ru.lazyhat.compukters.lang.runtime.vm.VmCheckpointRestoration? {
        if (storage?.resume == false) return null
        selectDrives()
        return VmSession.restoreInStore(store, computerId, systemImage.copyBytes(), capabilitySchemas, ram)
    }

    fun checkpoint(
        session: VmSession,
        hostState: ByteArray,
    ) = session.checkpoint(store, computerId, hostState)

    fun discardCheckpoint() = store.discardCheckpoint(computerId)

    fun installSystem() {
        selectDrives()
        store.installSystem(computerId, systemImage.copyBytes())
        installPending = false
    }

    fun boot(
        capabilitySchemas: List<HostCapabilitySchema>,
        ram: VmGuestRam,
    ): VmSession {
        if (installPending) installSystem() else selectDrives()
        return VmSession.bootInStore(store, computerId, systemImage.copyBytes(), capabilitySchemas, ram)
    }
}

internal class NativeProgramVmSessionFactory(
    private val filesystem: ProgramFileSystemLaunchContext? = null,
    capabilitySchemas: List<HostCapabilitySchema> = emptyList(),
    private val ram: VmGuestRam = VmGuestRam.DEFAULT,
) : ProgramVmSessionFactory {
    private val capabilitySchemas = capabilitySchemas.toList()

    override fun open(artifact: ByteArray): ProgramVmSession =
        NativeProgramVmSession(
            filesystem?.open(artifact, capabilitySchemas, ram) ?: VmSession.open(artifact, capabilitySchemas, ram),
            filesystem,
        )

    override fun boot(): ProgramVmSession {
        val context = filesystem ?: throw VmBridgeException("system boot requires a persistent filesystem")
        return NativeProgramVmSession(context.boot(capabilitySchemas, ram), context)
    }

    override fun restoreBoot(): ProgramVmRestoration? {
        val context = filesystem ?: return null
        val restored = context.restoreBoot(capabilitySchemas, ram) ?: return null
        return ProgramVmRestoration(NativeProgramVmSession(restored.session, context), restored.hostStateBytes())
    }

    override fun installSystem() {
        requireNotNull(filesystem) { "system installation requires persistent storage" }.installSystem()
    }

    override fun discardCheckpoint() {
        filesystem?.discardCheckpoint()
    }
}

private class NativeProgramVmSession(
    private var session: VmSession,
    private val filesystem: ProgramFileSystemLaunchContext?,
) : ProgramVmSession {
    private var transferred: Pair<FleetSessionOwner, Long>? = null
    private var stopped = false

    override fun transferToFleet(
        fleet: FleetSessionOwner,
        tick: Long,
        timers: List<FleetTimer>,
    ): Long {
        check(!stopped && transferred == null) { "session is not owned by the host" }
        val machine = session.transferToFleet(fleet, tick, timers)
        transferred = fleet to machine
        return machine
    }

    override fun recoverFromFleet(
        fleet: FleetSessionOwner,
        machine: Long,
    ) {
        check(transferred?.let { it.first === fleet && it.second == machine } == true) { "fleet does not own this session" }
        val restored = VmSession.restoreFromFleet(fleet, machine)
        session = restored
        transferred = null
    }

    override fun acknowledgeFleetStop(
        fleet: FleetSessionOwner,
        machine: Long,
    ) {
        check(transferred?.let { it.first === fleet && it.second == machine } == true) { "fleet does not own this session" }
        transferred = null
        stopped = true
    }

    override fun checkpointTarget(hostState: ByteArray): CheckpointTarget? =
        filesystem?.let { CheckpointTarget(it.store, WorldFileSystemStore.Checkpoint(session, it.computerId, hostState)) }

    override fun checkpoint(hostState: ByteArray) = requireNotNull(filesystem).checkpoint(session, hostState)

    override fun advance(
        guestBudget: Int,
        maintenanceBudget: Int,
        hostRequestBudget: Int,
    ): VmOutcome = session.advance(guestBudget, maintenanceBudget, hostRequestBudget)

    override fun advanceWithRetirementLimit(
        guestBudget: Int,
        maintenanceBudget: Int,
        hostRequestBudget: Int,
        retirementLimit: Int,
    ): VmAdvanceResult =
        session.advanceWithRetirementLimit(
            guestBudget,
            maintenanceBudget,
            hostRequestBudget,
            retirementLimit,
        )

    override fun resume(
        identity: VmHostRequestIdentity,
        response: HostResponse,
    ) = session.resume(identity, response)

    override fun completeCompilationArtifact(
        token: Long,
        artifact: ByteArray,
    ) = session.completeCompilationArtifact(token, artifact)

    override fun completeCompilationFailure(
        token: Long,
        diagnostics: String,
    ) = session.completeCompilationFailure(token, diagnostics)

    override fun commitTerminal() = session.commitTerminal()

    override fun terminalFullState(): TerminalState = session.terminalFullState()

    override fun terminalChangesSince(revision: Long): TerminalUpdate = session.terminalChangesSince(revision)

    override fun sendTerminalKey(
        key: TerminalKey,
        action: TerminalKeyAction,
        modifiers: Set<TerminalModifier>,
    ) = session.sendTerminalKey(key, action, modifiers)

    override fun sendTerminalText(value: String) = session.sendTerminalText(value)

    override fun filesystemGeneration(): Long = session.filesystemGeneration()

    override fun resourceSnapshot(): VmResourceSnapshot = session.resourceSnapshot()

    override fun fileStat(path: VmVirtualPath): VmFileStat = session.fileStat(path)

    override fun fileList(
        path: VmVirtualPath,
        startAfter: String?,
        maximumEntries: Int,
    ): VmDirectoryListing = session.fileList(path, startAfter, maximumEntries)

    override fun fileRead(
        path: VmVirtualPath,
        offset: Long,
        maximumBytes: Int,
        expectedGeneration: Long,
    ): VmFileChunk = session.fileRead(path, offset, maximumBytes, expectedGeneration)

    override fun verifyForDeploy(artifact: ByteArray): ProgramDeploymentCandidate =
        NativeProgramDeploymentCandidate(session.verifyForDeploy(artifact))

    override fun executableRevision(path: String): VmExecutableRevision = session.executableRevision(path)

    override fun deploy(
        path: String,
        expected: VmExecutableRevision,
        candidate: ProgramDeploymentCandidate,
    ): VmExecutableRevision {
        require(candidate is NativeProgramDeploymentCandidate) { "deployment candidate was not produced by the native VM" }
        return session.deploy(path, expected, candidate.delegate)
    }

    override fun submitCanonicalLine(line: CharArray) = session.submitCanonicalLine(line)

    override fun submitRedstoneInput(packet: Int) = session.submitRedstoneInput(packet)

    override fun confirmRedstoneOutput(packed: Int) = session.confirmRedstoneOutput(packed)

    override fun close() {
        check(transferred == null) { "fleet still owns this session" }
        session.close()
        stopped = true
    }
}
