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

/** A passive bus shares its transmission budget, even for broadcasts with many recipients. */
internal class FrameSegment(
    private val engine: FrameEngine,
    private val capacity: LinkCapacity,
    private val medium: FrameMedium,
) {
    private val members = linkedMapOf<Long, Port>()
    private val senders = ArrayDeque<Port>()
    private val flights = ArrayDeque<Flight>()
    private var scheduled = false

    private class Flight(
        val due: Long,
        val source: Port,
        val target: Port,
        val frame: ReceivedFrame,
    )

    fun attach(id: Long): FramePort {
        require(id !in members && members.size < engine.limits.maxSegmentPorts)
        return Port(id).also { members[id] = it }
    }

    private fun remove(port: Port) {
        check(members.remove(port.id) === port)
        senders.remove(port)
    }

    private fun submit(
        source: Port,
        destination: Long?,
        data: ByteArray,
        offset: Int = 0,
        count: Int = 1,
    ): SendResult {
        require(offset in 0..data.size && count > 0 && (data.size - offset) % count == 0)
        if (!source.attached) return SendResult.DETACHED
        val size = (data.size - offset) / count
        if (size > engine.limits.maxFrameBytes || size > capacity.bytesPerTick) return SendResult.OVERSIZE
        if (count > engine.limits.queueDepth - source.outbox.size) return SendResult.QUEUE_FULL
        val target = destination?.let { members[it] ?: return SendResult.NO_PEER }
        if (target === source || members.size < 2) return SendResult.NO_PEER
        val copies = if (target == null) members.size - 1 else count
        val admission = engine.reserve(copies, size)
        if (admission != SendResult.ACCEPTED) return admission

        // Hold the original attachment identities. Replacing a device cannot redirect queued frames.
        val targets = if (target == null) members.values.filter { it !== source } else listOf(target)
        if (source.outbox.isEmpty()) senders.addLast(source)
        repeat(count) { index ->
            val start = offset + size * index
            source.outbox.addLast(Transmission(targets, data.copyOfRange(start, start + size)))
        }
        if (!scheduled) {
            scheduled = true
            engine.activate(this)
        }
        return SendResult.ACCEPTED
    }

    fun step(tick: Long): Boolean {
        var bytes = capacity.bytesPerTick
        var frames = capacity.framesPerTick
        while (senders.isNotEmpty() && frames > 0) {
            val source = senders.first()
            val tx = source.outbox.first()
            // Leave the next sender first for the following tick, even under a flood of tiny frames.
            if (tx.data.size > bytes) break
            senders.removeFirst()
            source.outbox.removeFirst()
            if (source.outbox.isNotEmpty()) senders.addLast(source)
            frames--
            bytes -= tx.data.size
            for (target in tx.targets) {
                when {
                    !target.attached -> {
                        engine.stale(1, tx.data.size)
                    }

                    !medium.reaches(source.id, target.id) -> {
                        engine.unreachable(tx.data.size)
                    }

                    else -> {
                        val data = if (tx.targets.size == 1) tx.data else tx.data.copyOf()
                        val frame = ReceivedFrame(source.id, data)
                        if (capacity.delayTicks == 1) {
                            target.offer(frame)
                        } else {
                            flights.addLast(Flight(tick + capacity.delayTicks - 1, source, target, frame))
                        }
                    }
                }
            }
        }
        while (flights.isNotEmpty() && flights.first().due <= tick) {
            val flight = flights.removeFirst()
            if (flight.source.attached && flight.target.attached) {
                flight.target.offer(flight.frame)
            } else {
                engine.stale(1, flight.frame.data.size)
            }
        }
        scheduled = senders.isNotEmpty() || flights.isNotEmpty()
        return scheduled
    }

    private class Transmission(
        val targets: List<Port>,
        val data: ByteArray,
    )

    private inner class Port(
        override val id: Long,
    ) : FramePort {
        private val inbox = ArrayDeque<ReceivedFrame>()
        val outbox = ArrayDeque<Transmission>()
        override var attached = true
            private set

        override fun send(
            destination: Long,
            data: ByteArray,
        ): SendResult = submit(this, destination, data)

        override fun sendBatch(
            destination: Long,
            data: ByteArray,
            offset: Int,
            count: Int,
        ): SendResult = submit(this, destination, data, offset, count)

        override fun receiveBatch(
            maxFrames: Int,
            maxBytes: Int,
        ): List<ReceivedFrame> {
            require(maxFrames > 0 && maxBytes >= 0)
            val first = inbox.firstOrNull() ?: return emptyList()
            val frames = mutableListOf<ReceivedFrame>()
            var bytes = 0
            while (frames.size < maxFrames) {
                val next = inbox.firstOrNull() ?: break
                if (next.source != first.source || next.data.size != first.data.size || next.data.size > maxBytes - bytes) break
                frames += checkNotNull(receive())
                bytes += next.data.size
            }
            return frames
        }

        override fun broadcast(data: ByteArray): SendResult = submit(this, null, data)

        fun offer(frame: ReceivedFrame) {
            if (inbox.size >= engine.limits.queueDepth) return engine.overflow(frame.data.size)
            if (inbox.isEmpty()) engine.notifyReady(this)
            inbox.addLast(frame)
            engine.deliveredFrame()
        }

        override fun receive(): ReceivedFrame? {
            val frame = inbox.removeFirstOrNull() ?: return null
            engine.release(1, frame.data.size)
            if (inbox.isEmpty()) engine.clearReady(this)
            return frame
        }

        override fun detach() {
            if (!attached) return
            attached = false
            remove(this)
            engine.clearReady(this)
            for (frame in inbox) engine.stale(1, frame.data.size)
            for (tx in outbox) engine.stale(tx.targets.size, tx.data.size)
            inbox.clear()
            outbox.clear()
        }
    }
}

/** One attachment generation. Acquire a fresh port after a disconnect or topology change. */
internal interface FramePort {
    val id: Long
    val attached: Boolean

    fun send(
        destination: Long,
        data: ByteArray,
    ): SendResult

    /** Atomically enqueue count equal-sized unicast frames from the given offset. */
    fun sendBatch(
        destination: Long,
        data: ByteArray,
        offset: Int,
        count: Int,
    ): SendResult

    /** Drain a contiguous run of equal-sized frames from a single sender. */
    fun receiveBatch(
        maxFrames: Int,
        maxBytes: Int,
    ): List<ReceivedFrame>

    fun broadcast(data: ByteArray): SendResult

    fun receive(): ReceivedFrame?

    fun detach()
}
