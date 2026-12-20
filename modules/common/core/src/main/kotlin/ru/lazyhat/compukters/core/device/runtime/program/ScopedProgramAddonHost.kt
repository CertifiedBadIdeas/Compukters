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

import ru.lazyhat.compukters.api.addon.AddonCheckpointCodec
import ru.lazyhat.compukters.api.addon.ProgramAddonCompletion
import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Server-thread device owned by the computer. */
interface BuiltInDevice {
    val schema: HostCapabilitySchema

    fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch
}

interface ExclusiveBuiltInDevice : BuiltInDevice {
    var owner: Long?
}

interface ProcessDevice : ExclusiveBuiltInDevice {
    fun poll(): ProgramAddonCompletion?

    fun stopped(programId: Long)

    fun reset()

    fun saveResources(): ByteArray

    fun restoreResources(
        bytes: ByteArray,
        saved: Set<Long>,
        live: List<Long>,
    )
}

fun programScopedAddonHostOf(
    devices: List<BuiltInDevice>,
    factory: () -> ProgramAddonHost,
): ProgramAddonHost = ScopedProgramAddonHost(factory, devices)

/** One host instance per live process, created lazily; suspended parents keep their resources. */
fun programScopedAddonHostOf(factory: () -> ProgramAddonHost): ProgramAddonHost = ScopedProgramAddonHost(factory)

private class ScopedProgramAddonHost(
    private val factory: () -> ProgramAddonHost,
    devices: List<BuiltInDevice> = emptyList(),
) : ProgramAddonHost {
    private val hosts = mutableMapOf<Long, ProgramAddonHost?>(0L to factory())
    private var lastProgramId = 0L
    private val processSchemas = hosts.getValue(0L)!!.capabilitySchemas.toList()
    private val builtIns = devices.associateBy { it.schema.identity }
    private val exclusive =
        devices.filterIsInstance<ExclusiveBuiltInDevice>().associateBy {
            val id = it.schema.identity
            "${id.namespace}:${id.name}:${id.abiMajor}:${id.abiMinor}"
        }
    private val managed = exclusive.values.filterIsInstance<ProcessDevice>()
    override val capabilitySchemas = processSchemas + devices.map { it.schema }

    init {
        require(builtIns.size == devices.size && processSchemas.none { it.identity in builtIns }) {
            "duplicate built-in capability"
        }
    }

    override fun programStarted(programId: Long) {
        require(programId > lastProgramId) { "addon process identity must not be reused" }
        require(hosts.size < 32) { "addon process depth limit exceeded" }
        lastProgramId = programId
        hosts[programId] = null
    }

    override fun programStopped(programId: Long) {
        require(hosts.containsKey(programId)) { "unknown addon process scope" }
        exclusive.values.forEach { if (it.owner == programId) it.owner = null }
        managed.forEach { it.stopped(programId) }
        hosts.remove(programId)?.close()
    }

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch {
        require(hosts.containsKey(request.programId)) { "addon request targets a retired process" }
        builtIns[request.capability]?.let { return it.dispatch(request) }
        val host =
            hosts[request.programId] ?: factory().also { created ->
                try {
                    require(created.capabilitySchemas == processSchemas) { "addon process schemas changed" }
                    hosts[request.programId] = created
                } catch (failure: Throwable) {
                    runCatching(created::close).onFailure(failure::addSuppressed)
                    throw failure
                }
            }
        return host.dispatch(request)
    }

    override fun poll(maximumCompletions: Int): List<ProgramAddonCompletion> {
        require(maximumCompletions > 0)
        val result = mutableListOf<ProgramAddonCompletion>()
        for (device in managed) {
            if (result.size == maximumCompletions) break
            device.poll()?.let(result::add)
        }
        hosts.values.filterNotNull().forEach { host ->
            val remaining = maximumCompletions - result.size
            if (remaining == 0) return@forEach
            val polled = host.poll(remaining)
            require(polled.size <= remaining) { "addon process exceeded completion budget" }
            result += polled
        }
        return result
    }

    override fun checkpoint(): ByteArray {
        // Keep the original eight-byte metadata when no device is claimed.
        val metadata = ByteArrayOutputStream()
        DataOutputStream(metadata).use { output ->
            output.writeLong(java.lang.Long.reverseBytes(lastProgramId))
            exclusive.forEach { (key, device) ->
                device.owner?.let { owner ->
                    output.writeUTF(key)
                    output.writeLong(owner)
                }
                if (device is ProcessDevice) {
                    val bytes = device.saveResources()
                    if (bytes.isNotEmpty()) {
                        output.writeUTF("")
                        output.writeUTF(key)
                        output.writeInt(bytes.size)
                        output.write(bytes)
                    }
                }
            }
        }
        val parts =
            hosts.toSortedMap().map { (id, host) ->
                val payload = host?.checkpoint() ?: byteArrayOf()
                require(payload.size <= 1024 * 1024 - 9)
                ByteBuffer
                    .allocate(9 + payload.size)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putLong(id)
                    .put(if (host == null) 0.toByte() else 1.toByte())
                    .put(payload)
                    .array()
            }
        return AddonCheckpointCodec.encode(listOf(metadata.toByteArray()) + parts)
    }

    override fun restoreCheckpoint(
        state: ByteArray,
        programScopes: List<Long>,
    ) {
        require(programScopes.size in 1..32 && programScopes.first() >= 0L)
        require(programScopes.zipWithNext().all { (parent, child) -> child > parent })
        require(state.size in 8..1024 * 1024)
        val count = ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
        require(count in 2..33)
        val parts = AddonCheckpointCodec.decode(state, count)
        require(parts.first().size >= 8)
        val highWater = ByteBuffer.wrap(parts.first()).order(ByteOrder.LITTLE_ENDIAN).long
        require(highWater >= 0)
        val saved = linkedMapOf<Long, ByteArray?>()
        parts.drop(1).forEach { part ->
            require(part.size >= 9)
            val bytes = ByteBuffer.wrap(part).order(ByteOrder.LITTLE_ENDIAN)
            val id = bytes.long
            require(id >= 0 && id <= highWater && id !in saved)
            val present = bytes.get().toInt()
            require(present in 0..1 && (present == 1 || !bytes.hasRemaining()))
            saved[id] = if (present == 0) null else ByteArray(bytes.remaining()).also(bytes::get)
        }
        require(saved.isNotEmpty())
        val claims = mutableMapOf<ExclusiveBuiltInDevice, Long>()
        val resources = mutableMapOf<ProcessDevice, ByteArray>()
        DataInputStream(parts.first().inputStream(8, parts.first().size - 8)).use { input ->
            while (input.available() > 0) {
                val key = input.readUTF()
                if (key.isEmpty()) {
                    val device = requireNotNull(exclusive[input.readUTF()] as? ProcessDevice)
                    val size = input.readInt()
                    require(size in 1..input.available() && device !in resources)
                    resources[device] = ByteArray(size).also(input::readFully)
                    continue
                }
                val device = requireNotNull(exclusive[key])
                val owner = input.readLong()
                require(owner in saved && claims.put(device, owner) == null)
            }
        }
        reset()
        resources.forEach { (device, bytes) -> device.restoreResources(bytes, saved.keys, programScopes) }
        hosts.clear()
        claims.forEach { (device, owner) -> if (owner in programScopes) device.owner = owner }
        lastProgramId = maxOf(highWater, programScopes.last())
        programScopes.forEach { id ->
            val payload = saved[id]
            hosts[id] =
                if (payload == null) {
                    null
                } else {
                    factory().also { host ->
                        try {
                            require(host.capabilitySchemas == processSchemas)
                            host.restoreCheckpoint(payload)
                        } catch (failure: Throwable) {
                            runCatching(host::close).onFailure(failure::addSuppressed)
                            throw failure
                        }
                    }
                }
        }
    }

    override fun reset() {
        exclusive.values.forEach { it.owner = null }
        managed.forEach { it.reset() }
        val previous = hosts.values.filterNotNull().asReversed()
        hosts.clear()
        hosts[0] = null
        lastProgramId = 0
        var failure: Throwable? = null
        previous.forEach { host ->
            try {
                host.close()
            } catch (caught: Throwable) {
                if (failure == null) failure = caught else failure?.addSuppressed(caught)
            }
        }
        failure?.let { throw it }
    }
}
