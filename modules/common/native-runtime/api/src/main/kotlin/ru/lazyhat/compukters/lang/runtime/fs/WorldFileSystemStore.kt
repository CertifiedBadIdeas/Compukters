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

package ru.lazyhat.compukters.lang.runtime.fs

import ru.lazyhat.compukters.lang.runtime.vm.LowLevelVmBridge
import ru.lazyhat.compukters.lang.runtime.vm.VmBridgeException
import ru.lazyhat.compukters.lang.runtime.vm.VmCheckpointException
import ru.lazyhat.compukters.lang.runtime.vm.VmCheckpointFailure
import ru.lazyhat.compukters.lang.runtime.vm.VmGuestRam
import ru.lazyhat.compukters.lang.runtime.vm.VmRuntime
import ru.lazyhat.compukters.lang.runtime.vm.VmSession
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Immutable media captured on the owner thread. The first disk is /, the second is /mnt/data. */
data class InstalledDrive(
    val volume: VolumeId,
    val capacityMiB: Int,
) {
    init {
        require(capacityMiB in 1..64)
    }
}

data class InstalledDrives(
    val root: InstalledDrive,
    val data: InstalledDrive? = null,
) {
    init {
        require(data?.volume != root.volume)
    }

    internal fun encode(): ByteArray {
        val records = listOfNotNull(root, data)
        val buffer = ByteBuffer.allocate(records.size * 20).order(ByteOrder.LITTLE_ENDIAN)
        for (drive in records) buffer.put(drive.volume.toByteArray()).putInt(drive.capacityMiB shl 20)
        return buffer.array()
    }
}

class WorldFileSystemStore private constructor(
    handle: Long,
    private val bridge: LowLevelVmBridge,
) : AutoCloseable {
    private val handle = AtomicLong(handle)
    private val operationLock = ReentrantLock(true)

    fun health(): FileSystemStoreHealth =
        operationLock.withLock {
            decodeNative { StoreWireDecoder(bridge.storeHealth(requireHandle())).health() }
        }

    /**
     * Select hardware for this store lifetime before boot or recovery. A newly
     * selected disk starts blank. Installation requires an explicit installSystem call.
     */
    fun selectRoot(
        id: ComputerId,
        volume: VolumeId,
    ) = operationLock.withLock {
        bridge.storeSelectRoot(requireHandle(), id.toByteArray(), volume.toByteArray())
    }

    fun selectDrives(
        id: ComputerId,
        drives: InstalledDrives,
    ) = operationLock.withLock {
        bridge.storeSelectDrives(requireHandle(), id.toByteArray(), drives.encode())
    }

    fun durableGeneration(id: ComputerId): Long =
        operationLock.withLock {
            decodeNative {
                StoreWireDecoder(bridge.storeDurableGeneration(requireHandle(), id.toByteArray())).generation()
            }
        }

    fun flush(
        id: ComputerId,
        generation: Long,
    ) = operationLock.withLock {
        require(generation >= 0) { "filesystem generation must not be negative" }
        bridge.storeFlush(requireHandle(), id.toByteArray(), generation)
    }

    fun tombstone(id: ComputerId) =
        operationLock.withLock {
            bridge.storeTombstone(requireHandle(), id.toByteArray())
        }

    fun recover(id: ComputerId) =
        operationLock.withLock {
            bridge.storeRecover(requireHandle(), id.toByteArray())
        }

    /** Explicit update/recovery; the caller must close the active machine first. */
    fun installSystem(
        id: ComputerId,
        image: ByteArray,
    ) = operationLock.withLock {
        bridge.storeInstallSystem(requireHandle(), id.toByteArray(), image.copyOf())
    }

    internal fun createMachine(
        id: ComputerId,
        romImage: ByteArray,
        artifact: ByteArray,
        capabilitySchemas: ByteArray,
        ram: VmGuestRam,
    ): Pair<LowLevelVmBridge, ByteArray> =
        operationLock.withLock {
            bridge to bridge.createInStore(requireHandle(), id.toByteArray(), romImage, artifact, capabilitySchemas, ram.bytes)
        }

    internal fun createBootMachine(
        id: ComputerId,
        romImage: ByteArray,
        capabilitySchemas: ByteArray,
        ram: VmGuestRam,
    ): Pair<LowLevelVmBridge, ByteArray> =
        operationLock.withLock {
            bridge to bridge.createBootInStore(requireHandle(), id.toByteArray(), romImage, capabilitySchemas, ram.bytes)
        }

    class Checkpoint(
        internal val session: VmSession,
        internal val id: ComputerId,
        internal val host: ByteArray,
    )

    /** Keep all members and their host state frozen until the shared durability barrier returns. */
    fun saveCheckpointGroup(entries: List<Checkpoint>) {
        require(entries.size in 2..MAX_CHECKPOINT_GROUP)
        require(entries.distinctBy { it.id }.size == entries.size)
        val size = 4L + entries.sumOf { 28L + it.host.size }
        if (size > MAX_GROUP_BYTES) throw VmCheckpointException(VmCheckpointFailure.LIMIT)
        val buffer = ByteBuffer.allocate(size.toInt()).order(ByteOrder.LITTLE_ENDIAN).putInt(entries.size)
        for (entry in entries) {
            require(entry.host.size <= 4 * 1024 * 1024)
            buffer.putLong(entry.session.checkpointHandle(bridge)).put(entry.id.toByteArray())
            buffer.putInt(entry.host.size).put(entry.host)
        }
        operationLock.withLock { bridge.checkpointSaveGroup(requireHandle(), buffer.array()) }
    }

    internal fun saveCheckpoint(
        sessionHandle: Long,
        sessionBridge: LowLevelVmBridge,
        id: ComputerId,
        hostState: ByteArray,
    ) = operationLock.withLock {
        require(bridge === sessionBridge) { "computer and filesystem store use different runtime bridges" }
        bridge.checkpointSave(sessionHandle, requireHandle(), id.toByteArray(), hostState)
    }

    internal fun restoreCheckpointMachine(
        id: ComputerId,
        romImage: ByteArray,
        capabilitySchemas: ByteArray,
        ram: VmGuestRam,
    ): Pair<LowLevelVmBridge, ByteArray?> =
        operationLock.withLock {
            bridge to bridge.checkpointRestore(requireHandle(), id.toByteArray(), romImage, capabilitySchemas, ram.bytes)
        }

    fun discardCheckpoint(id: ComputerId) =
        operationLock.withLock {
            bridge.checkpointDiscard(requireHandle(), id.toByteArray())
        }

    override fun close() =
        operationLock.withLock {
            val closing = handle.getAndSet(CLOSED)
            if (closing == CLOSED) return
            try {
                bridge.storeClose(closing)
            } catch (error: Throwable) {
                handle.compareAndSet(CLOSED, closing)
                throw error
            }
        }

    private fun requireHandle(): Long = handle.get().takeIf { it != CLOSED } ?: error("filesystem store is closed")

    companion object {
        const val MAX_CHECKPOINT_GROUP = 32
        private const val MAX_GROUP_BYTES = 8 * 1024 * 1024
        private const val CLOSED = 0L

        fun open(root: Path): WorldFileSystemStore = open(root, VmRuntime.bridge())

        fun open(
            root: Path,
            bridge: LowLevelVmBridge,
        ): WorldFileSystemStore {
            require(root.isAbsolute) { "filesystem root must be absolute" }
            require(root.normalize() == root) { "filesystem root must already be normalized" }
            val rootBytes = root.toString().encodeToByteArray()
            val handle = decodeNative { StoreWireDecoder(bridge.storeOpen(rootBytes.copyOf(), ByteArray(0))).openedHandle() }
            return WorldFileSystemStore(handle, bridge)
        }

        private inline fun <T> decodeNative(block: () -> T): T =
            try {
                block()
            } catch (error: FileSystemStoreOpenException) {
                throw error
            } catch (error: VmBridgeException) {
                throw error
            } catch (error: Exception) {
                throw VmBridgeException("invalid native filesystem store result", error)
            }
    }
}

private class StoreWireDecoder(
    bytes: ByteArray,
) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    fun openedHandle(): Long {
        version()
        return when (val code = u8()) {
            0 -> i64().also { require(it != 0L) { "native filesystem store returned a zero handle" } }

            in 1..5, 7 -> throw FileSystemStoreOpenException(
                FileSystemStoreOpenFailure.entries.first { it.wireCode == code },
            )

            6 -> throw VmBridgeException("native filesystem store handle allocation failed with code ${u8()}")

            else -> invalid()
        }.also { end() }
    }

    fun health(): FileSystemStoreHealth {
        version()
        return FileSystemStoreHealth.entries
            .firstOrNull { it.wireCode == u8() }
            ?.also { end() }
            ?: invalid()
    }

    fun generation(): Long {
        version()
        return i64().also {
            require(it >= 0) { "native filesystem generation exceeds the JVM range" }
            end()
        }
    }

    private fun version() = require(u8() == 1) { "unsupported native filesystem wire version" }

    private fun u8(): Int = buffer.get().toInt() and 0xff

    private fun i64(): Long = buffer.long

    private fun end() = require(!buffer.hasRemaining()) { "native filesystem result contains trailing bytes" }

    private fun invalid(): Nothing = throw IllegalArgumentException("invalid native filesystem store result")
}
