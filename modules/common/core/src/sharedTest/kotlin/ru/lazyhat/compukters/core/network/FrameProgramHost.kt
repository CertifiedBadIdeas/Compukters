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

package ru.lazyhat.compukters.core.network

import ru.lazyhat.compukters.api.addon.ProgramAddonCompletion
import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilityLimits
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import java.nio.ByteBuffer

/**
 * Experimental, single-owner frame interface for isolated VM sessions. Uses the network byte-array
 * operations as a carrier. Never register alongside the game's point-to-point adapter.
 * Wire format: version, count, big-endian peer ID, then equal-sized frames. The peer is the
 * destination on send and the actual physical source on receive. Batches can split in transit.
 */
internal class FrameProgramHost(
    private val port: FramePort,
) : ProgramAddonHost {
    override val capabilitySchemas = listOf(WiredNetworkHost.SCHEMA)
    private var waiting: VmHostRequestIdentity? = null

    override fun dispatch(request: ProgramAddonRequest): ProgramAddonDispatch {
        if (request.capability != capabilitySchemas.single().identity ||
            request.arguments.size != (if (request.operation == 1) 1 else 0)
        ) {
            return invalid()
        }
        val response =
            when (request.operation) {
                3 -> {
                    HostResponse.LongSuccess(port.id)
                }

                0 -> {
                    HostResponse.BoolSuccess(port.attached)
                }

                1 -> {
                    val packet = (request.arguments.single() as? VmValue.ByteArrayValue)?.value ?: return invalid()
                    if (packet.size < HEADER || packet[0] != VERSION) return invalid()
                    val count = packet[1].toInt()
                    if (count !in 1..BATCH_LIMIT || (packet.size - HEADER) % count != 0) return invalid()
                    val destination = ByteBuffer.wrap(packet).getLong(2)
                    val result = port.sendBatch(destination, packet, HEADER, count)
                    if (result == SendResult.ACCEPTED) HostResponse.UnitSuccess else failure(result.name)
                }

                2 -> {
                    if (waiting != null) return ProgramAddonDispatch.Completed(failure("Receive already pending"))
                    receive() ?: run {
                        waiting = request.identity
                        return ProgramAddonDispatch.Pending
                    }
                }

                else -> {
                    return invalid()
                }
            }
        return ProgramAddonDispatch.Completed(response)
    }

    /** Called on a ready notification or detach. An old generation cannot be rebound. */
    override fun poll(maximumCompletions: Int): List<ProgramAddonCompletion> {
        require(maximumCompletions > 0)
        val identity = waiting ?: return emptyList()
        val response = receive() ?: return emptyList()
        waiting = null
        return listOf(ProgramAddonCompletion(identity, response))
    }

    override fun reset() {
        waiting = null
    }

    private fun receive(): HostResponse? {
        if (!port.attached) return failure("Detached frame port")
        val frames = port.receiveBatch(BATCH_LIMIT, HostCapabilityLimits.MAXIMUM_BYTE_ARRAY_BYTES - HEADER)
        if (frames.isEmpty()) {
            // A raw peer may exceed the envelope MTU. Drain that one frame to avoid blocking the FIFO.
            if (port.receive() == null) return null
            return failure("Frame exceeds VM envelope limit")
        }
        val first = frames.first()
        val buffer = ByteBuffer.allocate(HEADER + first.data.size * frames.size)
        buffer.put(VERSION).put(frames.size.toByte()).putLong(first.source)
        for (frame in frames) buffer.put(frame.data)
        return HostResponse.ByteArraySuccess(buffer.array())
    }

    private fun invalid() = ProgramAddonDispatch.Completed(failure("Malformed frame request"))

    private fun failure(reason: String) = HostResponse.Failure(HostFailureKind.INPUT_OUTPUT, reason)

    private companion object {
        const val VERSION: Byte = 1
        const val HEADER = 10
        const val BATCH_LIMIT = 16
    }
}
