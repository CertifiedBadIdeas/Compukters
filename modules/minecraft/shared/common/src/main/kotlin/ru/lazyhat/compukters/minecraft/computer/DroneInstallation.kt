/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import ru.lazyhat.compukters.core.device.runtime.actor.ProgramRuntimeActorRequestException
import ru.lazyhat.compukters.core.device.runtime.actor.VmActorSubmission
import ru.lazyhat.compukters.core.device.runtime.program.ProgramDeploymentCandidate
import ru.lazyhat.compukters.core.drone.DockDeployment
import ru.lazyhat.compukters.core.drone.DockOutcome
import ru.lazyhat.compukters.impl.terminal.hasShellPrompt
import ru.lazyhat.compukters.lang.runtime.fs.VmFileSystemReadException
import ru.lazyhat.compukters.lang.runtime.fs.VmFileSystemReadFailure
import ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath
import ru.lazyhat.compukters.lang.runtime.vm.VmExecutableRevision
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

/** Only poll advances the operation. Worker completions never access the level or start another action. */
internal class DroneInstallation(
    private val source: ComputerBlockEntity,
    private val dock: DroneDockStorage,
    private val target: ComputerBlockEntity,
    private val id: UUID,
    program: String,
    arguments: String,
) : DockDeployment {
    private val path = VmVirtualPath.of("/home/$program")
    private val command = (path.value + if (arguments.isEmpty()) "" else " $arguments").toCharArray()
    private val sourceEpoch = source.terminalMachineId
    private var targetEpoch = target.terminalMachineId
    private val deadline = requireNotNull(dock.level).gameTime + 600L
    private var written = false
    private var candidate: CompletableFuture<ProgramDeploymentCandidate?>? = null
    private var step: () -> DockOutcome? = ::waitForShell

    override fun poll(): DockOutcome? {
        if (source.isRemoved || source.terminalMachineId != sourceEpoch || dock.releasedDrone(id) !== target) {
            return DockOutcome.WRONG_DRONE
        }
        if (targetEpoch == null) targetEpoch = target.terminalMachineId
        if (targetEpoch != target.terminalMachineId) return DockOutcome.WRONG_DRONE
        if (requireNotNull(dock.level).gameTime >= deadline) return if (written) DockOutcome.START_FAILED else DockOutcome.NOT_READY
        return try {
            step()
        } catch (failure: CompletionException) {
            val cause = failure.cause
            when {
                written -> DockOutcome.START_FAILED
                cause is VmFileSystemReadException && cause.failure == VmFileSystemReadFailure.NOT_FOUND -> DockOutcome.NO_PROGRAM
                else -> DockOutcome.UNAVAILABLE
            }
        }
    }

    // Retry only observations refused before admission. A submitted write or command is never replayed.
    private fun <T> observe(
        read: () -> CompletableFuture<T>,
        next: (T) -> DockOutcome?,
    ): DockOutcome? {
        val future = read()
        step = observation@{
            if (!future.isDone) {
                null
            } else {
                val value =
                    try {
                        future.join()
                    } catch (failure: CompletionException) {
                        val cause = failure.cause
                        if (cause !is ProgramRuntimeActorRequestException ||
                            cause.submission != VmActorSubmission.MAILBOX_FULL
                        ) {
                            throw failure
                        }
                        return@observation observe(read, next)
                    }
                next(value)
            }
        }
        return null
    }

    private fun <T> await(
        future: CompletableFuture<T>,
        next: (T) -> DockOutcome?,
    ): DockOutcome? {
        step = { if (future.isDone) next(future.join()) else null }
        return null
    }

    private fun waitForShell(): DockOutcome? {
        if (targetEpoch == null) return null
        return observe({ target.terminalFullStateAsync() }) { terminal ->
            if (terminal?.hasShellPrompt() != true) {
                step = ::waitForShell
                null
            } else {
                observe({ target.executableRevisionAsync(path.value) }) { revision ->
                    when (revision) {
                        null -> DockOutcome.UNAVAILABLE
                        VmExecutableRevision.Absent -> readProgram()
                        is VmExecutableRevision.Present -> DockOutcome.EXISTS
                    }
                }
            }
        }
    }

    private fun readProgram(): DockOutcome? =
        observe({ source.fileStatAsync(path) }) { stat ->
            val file = stat?.metadata
            if (file == null || !file.executable || file.logicalBytes !in 1L..MAX_BYTES) {
                DockOutcome.NO_PROGRAM
            } else {
                readChunk(ByteArray(file.logicalBytes.toInt()), file.generation, 0)
            }
        }

    private fun readChunk(
        bytes: ByteArray,
        generation: Long,
        offset: Int,
    ): DockOutcome? =
        observe({ source.fileReadAsync(path, offset.toLong(), minOf(32768, bytes.size - offset), generation) }) { chunk ->
            if (chunk == null || chunk.generation != generation || chunk.bytes.isEmpty() ||
                chunk.nextOffset != offset + chunk.bytes.size.toLong() || chunk.nextOffset > bytes.size ||
                chunk.eof != (chunk.nextOffset == bytes.size.toLong())
            ) {
                DockOutcome.NO_PROGRAM
            } else {
                chunk.bytes.copyInto(bytes, offset)
                if (chunk.eof) verify(bytes) else readChunk(bytes, generation, chunk.nextOffset.toInt())
            }
        }

    private fun verify(bytes: ByteArray): DockOutcome? {
        val prepared = target.verifyForDeployAsync(bytes)
        candidate = prepared
        return await(prepared) { verified ->
            if (verified == null) return@await DockOutcome.NO_PROGRAM
            val deployment = target.deployAsync(path.value, VmExecutableRevision.Absent, verified)
            candidate = null
            await(deployment) { revision ->
                if (revision !is VmExecutableRevision.Present) {
                    DockOutcome.UNAVAILABLE
                } else {
                    written = true
                    start()
                }
            }
        }
    }

    private fun start(): DockOutcome? =
        observe({ target.terminalFullStateAsync() }) { terminal ->
            if (terminal?.hasShellPrompt() != true) {
                DockOutcome.START_FAILED
            } else {
                await(target.submitCanonicalLineAsync(command)) { accepted ->
                    if (accepted) DockOutcome.SUCCESS else DockOutcome.START_FAILED
                }
            }
        }

    override fun close() {
        candidate?.thenAccept { it?.close() }
        candidate = null
    }

    private companion object {
        const val MAX_BYTES = 2L * 1024 * 1024
    }
}
