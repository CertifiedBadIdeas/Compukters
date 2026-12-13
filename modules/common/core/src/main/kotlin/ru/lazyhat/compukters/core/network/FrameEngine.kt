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

/** One loaded simulation domain. A single owner submits events in stable order, then advances one tick. */
internal class FrameEngine(
    val limits: FrameLimits = FrameLimits(),
) {
    private val active = ArrayDeque<FrameSegment>()
    private val ready = linkedSetOf<FramePort>()
    private var admitted = 0
    private var firstSender = 0

    var tick = 0L
        private set
    var pendingCopies = 0
        private set
    var pendingBytes = 0L
        private set
    var delivered = 0L
        private set
    var overflowDrops = 0L
        private set
    var staleDrops = 0L
        private set
    var unreachableDrops = 0L
        private set

    fun segment(
        capacity: LinkCapacity = LinkCapacity(),
        medium: FrameMedium = FrameMedium.WIRED,
    ) = FrameSegment(this, capacity, medium)

    /**
     * Submit one frame per active sender in stable roster order before advance().
     * Begin the next round at the first sender blocked by the shared reservation budget.
     * Rotate even if admission succeeded: the destination inbox may still have overflowed.
     * Only the index is retained. The caller owns retry policy and supplies the next roster.
     */
    inline fun submitRound(
        senderCount: Int,
        attempt: (Int) -> SendResult,
    ) {
        require(senderCount >= 0)
        if (senderCount == 0) return
        val start = firstSender % senderCount
        var blocked = -1
        var index = start
        repeat(senderCount) {
            val result = attempt(index)
            if (blocked < 0 && (result == SendResult.CAPACITY || result == SendResult.TICK_LIMIT)) blocked = index
            index++
            if (index == senderCount) index = 0
        }
        firstSender = if (blocked < 0 || blocked == start) (start + 1) % senderCount else blocked
    }

    /** Only segments with waiting senders or frames in flight participate. */
    fun advance() {
        tick++
        admitted = 0
        repeat(active.size) {
            val segment = active.removeFirst()
            if (segment.step(tick)) active.addLast(segment)
        }
    }

    /** Edge notification. The consumer drains the inbox before waiting again. */
    fun nextReady(): FramePort? = ready.firstOrNull()?.also { ready.remove(it) }

    fun activate(segment: FrameSegment) {
        active.addLast(segment)
    }

    fun reserve(
        copies: Int,
        size: Int,
    ): SendResult {
        if (copies > limits.maxCopiesPerTick - admitted) return SendResult.TICK_LIMIT
        val bytes = copies.toLong() * size
        if (copies > limits.maxPendingCopies - pendingCopies || bytes > limits.maxPendingBytes - pendingBytes) {
            return SendResult.CAPACITY
        }
        admitted += copies
        pendingCopies += copies
        pendingBytes += bytes
        return SendResult.ACCEPTED
    }

    fun release(
        copies: Int,
        size: Int,
    ) {
        pendingCopies -= copies
        pendingBytes -= copies.toLong() * size
    }

    fun stale(
        copies: Int,
        size: Int,
    ) {
        staleDrops += copies
        release(copies, size)
    }

    fun unreachable(size: Int) {
        unreachableDrops++
        release(1, size)
    }

    fun overflow(size: Int) {
        overflowDrops++
        release(1, size)
    }

    fun deliveredFrame() {
        delivered++
    }

    fun notifyReady(port: FramePort) {
        ready.add(port)
    }

    fun clearReady(port: FramePort) {
        ready.remove(port)
    }
}

/** Reservations cover all destinations through transmission, propagation and receive queues. */
internal data class FrameLimits(
    val queueDepth: Int = 16,
    val maxFrameBytes: Int = 4096,
    val maxSegmentPorts: Int = 1024,
    val maxCopiesPerTick: Int = 4096,
    val maxPendingCopies: Int = 16384,
    val maxPendingBytes: Long = 1024L * 1024,
) {
    init {
        require(queueDepth > 0 && maxFrameBytes > 0 && maxSegmentPorts > 0)
        require(maxCopiesPerTick > 0 && maxPendingCopies > 0 && maxPendingBytes > 0)
    }
}

internal data class LinkCapacity(
    val framesPerTick: Int = 64,
    val bytesPerTick: Int = 16384,
    val delayTicks: Int = 1,
) {
    init {
        require(framesPerTick > 0 && bytesPerTick > 0 && delayTicks > 0)
    }
}

internal enum class SendResult {
    ACCEPTED,
    DETACHED,
    NO_PEER,
    OVERSIZE,
    QUEUE_FULL,
    TICK_LIMIT,
    CAPACITY,
}

internal data class ReceivedFrame(
    val source: Long,
    val data: ByteArray,
)

/** Physical eligibility at transmission time. The payload is opaque to the medium. */
internal fun interface FrameMedium {
    fun reaches(
        from: Long,
        to: Long,
    ): Boolean

    companion object {
        val WIRED = FrameMedium { _, _ -> true }
    }
}
