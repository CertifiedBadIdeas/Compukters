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

package ru.lazyhat.compukters.lang.runtime.vm

data class NativeAdvanceResult(
    val outcomeWire: ByteArray,
    val retiredInstructions: Long,
)

interface LowLevelVmBridge {
    fun openFleet(config: FleetConfig): Fleet = error("fleet is unavailable")

    fun openTerminalTransport(): TerminalWireTransport = ByteArrayTerminalWireTransport(this)

    fun storeOpen(
        rootUtf8: ByteArray,
        limitsWire: ByteArray,
    ): ByteArray = error("filesystem store open is unavailable")

    fun storeHealth(handle: Long): ByteArray = error("filesystem store health is unavailable")

    fun storeDurableGeneration(
        handle: Long,
        id: ByteArray,
    ): ByteArray = error("filesystem durable generation is unavailable")

    fun storeFlush(
        handle: Long,
        id: ByteArray,
        generation: Long,
    ): Unit = error("filesystem flush is unavailable")

    fun storeTombstone(
        handle: Long,
        id: ByteArray,
    ): Unit = error("filesystem tombstone is unavailable")

    fun storeRecover(
        handle: Long,
        id: ByteArray,
    ): Unit = error("filesystem recovery is unavailable")

    fun storeSelectDrives(
        handle: Long,
        id: ByteArray,
        drives: ByteArray,
    ): Unit = error("installed drive selection is unavailable")

    fun storeSelectRoot(
        handle: Long,
        id: ByteArray,
        volume: ByteArray,
    ): Unit = error("root volume selection is unavailable")

    fun storeInstallSystem(
        handle: Long,
        id: ByteArray,
        image: ByteArray,
    ): Unit = error("system installation is unavailable")

    fun storeClose(handle: Long): Unit = error("filesystem store close is unavailable")

    fun verifyArtifact(artifact: ByteArray): Boolean = error("artifact verification is unavailable")

    fun create(
        artifact: ByteArray,
        capabilitySchemas: ByteArray,
        guestRamBytes: Int = VmGuestRam.DEFAULT.bytes,
    ): ByteArray

    fun createInStore(
        storeHandle: Long,
        id: ByteArray,
        rom: ByteArray,
        artifact: ByteArray,
        capabilitySchemas: ByteArray,
        guestRamBytes: Int = VmGuestRam.DEFAULT.bytes,
    ): ByteArray = error("persistent VM creation is unavailable")

    fun createBootInStore(
        storeHandle: Long,
        id: ByteArray,
        rom: ByteArray,
        capabilitySchemas: ByteArray,
        guestRamBytes: Int = VmGuestRam.DEFAULT.bytes,
    ): ByteArray = error("persistent VM boot is unavailable")

    fun checkpointSaveGroup(
        storeHandle: Long,
        input: ByteArray,
    ): Unit = error("checkpoint group saving is unavailable")

    fun checkpointSave(
        handle: Long,
        storeHandle: Long,
        id: ByteArray,
        hostState: ByteArray,
    ): Unit = error("checkpoint saving is unavailable")

    fun checkpointRestore(
        storeHandle: Long,
        id: ByteArray,
        rom: ByteArray,
        capabilitySchemas: ByteArray,
        guestRamBytes: Int = VmGuestRam.DEFAULT.bytes,
    ): ByteArray? = error("checkpoint restoration is unavailable")

    fun checkpointDiscard(
        storeHandle: Long,
        id: ByteArray,
    ): Unit = error("checkpoint consumption is unavailable")

    fun checkpointHostState(handle: Long): ByteArray = error("checkpoint host state is unavailable")

    fun filesystemGeneration(handle: Long): ByteArray = error("filesystem generation is unavailable")

    fun resourceSnapshot(handle: Long): ByteArray = error("resource snapshot is unavailable")

    fun fileStat(
        handle: Long,
        pathUtf8: ByteArray,
    ): ByteArray = error("filesystem stat is unavailable")

    fun fileList(
        handle: Long,
        pathUtf8: ByteArray,
        startAfterUtf8: ByteArray,
        maximumEntries: Int,
    ): ByteArray = error("filesystem list is unavailable")

    fun fileRead(
        handle: Long,
        pathUtf8: ByteArray,
        offset: Long,
        maximumBytes: Int,
        expectedGeneration: Long,
    ): ByteArray = error("filesystem read is unavailable")

    fun verifyForDeploy(
        handle: Long,
        artifact: ByteArray,
    ): Long = error("deployment verification is unavailable")

    fun deploymentCandidateClose(handle: Long): Unit = error("deployment candidate close is unavailable")

    fun executableRevision(
        handle: Long,
        pathUtf8: ByteArray,
    ): ByteArray = error("executable revision is unavailable")

    fun deploy(
        handle: Long,
        candidateHandle: Long,
        pathUtf8: ByteArray,
        expectedKind: Int,
        expectedGeneration: Long,
    ): ByteArray = error("deployment is unavailable")

    fun submitCanonicalLine(
        handle: Long,
        line: CharArray,
    ): Unit = error("canonical line submission is unavailable")

    fun submitRedstoneInput(
        handle: Long,
        packet: Int,
    ): Unit = error("redstone input is unavailable")

    fun confirmRedstoneOutput(
        handle: Long,
        packed: Int,
    ): Unit = error("redstone output is unavailable")

    fun advance(
        handle: Long,
        guestBudget: Int,
        maintenanceBudget: Int,
        hostRequestBudget: Int,
    ): ByteArray

    fun advanceWithRetirementLimit(
        handle: Long,
        guestBudget: Int,
        maintenanceBudget: Int,
        hostRequestBudget: Int,
        retirementLimit: Int,
    ): NativeAdvanceResult = error("retirement-limited advance is unavailable")

    fun compilationRequest(
        handle: Long,
        token: Long,
    ): ByteArray = error("compilation requests are unavailable")

    fun completeCompilationArtifact(
        handle: Long,
        token: Long,
        artifact: ByteArray,
    ): Unit = error("compilation completion is unavailable")

    fun completeCompilationFailure(
        handle: Long,
        token: Long,
        diagnostics: String,
    ): Unit = error("compilation completion is unavailable")

    fun resumeUnit(
        handle: Long,
        taskId: Int,
        requestId: Long,
    )

    fun resumeInt(
        handle: Long,
        taskId: Int,
        requestId: Long,
        value: Int,
    ): Unit = error("Int host responses are unavailable")

    fun resumeFloatBits(
        handle: Long,
        taskId: Int,
        requestId: Long,
        bits: Int,
    ): Unit = error("Float host responses are unavailable")

    fun resumeBool(
        handle: Long,
        taskId: Int,
        requestId: Long,
        value: Boolean,
    ): Unit = error("Boolean host responses are unavailable")

    fun resumeString(
        handle: Long,
        taskId: Int,
        requestId: Long,
        value: CharArray,
    )

    /** Copies a bounded, versioned value payload before this call returns. */
    fun resumeValue(
        handle: Long,
        taskId: Int,
        requestId: Long,
        payload: ByteArray,
    ): Unit = error("encoded host responses are unavailable")

    fun resumeFailure(
        handle: Long,
        taskId: Int,
        requestId: Long,
        kind: Int,
        detail: ByteArray,
    )

    fun close(handle: Long)

    fun terminalCommit(handle: Long): Unit = error("terminal commit is unavailable")

    fun terminalFullState(handle: Long): ByteArray = error("terminal state is unavailable")

    fun terminalChangesSince(
        handle: Long,
        revision: Long,
    ): ByteArray = error("terminal changes are unavailable")

    fun terminalKey(
        handle: Long,
        key: Int,
        action: Int,
        modifiers: Int,
    ): Unit = error("terminal key input is unavailable")

    fun terminalText(
        handle: Long,
        codePoints: IntArray,
    ): Unit = error("terminal text input is unavailable")
}
