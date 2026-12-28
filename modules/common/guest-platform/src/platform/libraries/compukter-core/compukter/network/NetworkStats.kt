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

package compukter.network

/**
 * Snapshot of one managed interface. Totals cover this netd instance, including
 * reconnects. Queue sizes describe the instant the link handles the request.
 * These are logical operations, not hardware packet or VM mailbox counters.
 */
public class NetworkStats internal constructor(private val data: ByteArray) {
    public val sockets: Int get() = Wire.get32(data, 0)
    public val queuedBytes: Int get() = Wire.get32(data, 4)
    /** Pending lookups (including prefetch) and directed contact checks. */
    public val resolving: Int get() = Wire.get32(data, 8)
    public val outgoing: Int get() = Wire.get32(data, 12)
    public val outgoingBytes: Int get() = Wire.get32(data, 16)
    /** Largest IPC batch dispatched together, including diagnostics. */
    public val peakBatch: Int get() = Wire.get32(data, 20)
    /** Local operations handled, excluding stats and rename notifications. */
    public val calls: Long get() = Wire.get64(data, 24)
    /** Rejections at the link queue, after the daemon received the request. */
    public val busy: Long get() = Wire.get64(data, 32)
    public val cacheHits: Long get() = Wire.get64(data, 40)
    /** Uncached callers including coalesced requests, excluding forced refreshes. */
    public val cacheMisses: Long get() = Wire.get64(data, 48)
    /** Expired caller lookups and directed contact checks. */
    public val lookupTimeouts: Long get() = Wire.get64(data, 56)
    public val submitted: Long get() = Wire.get64(data, 64)
    /** Repeated payload attempts, excluding probes for an outstanding reply. */
    public val retries: Long get() = Wire.get64(data, 72)
    /** Commands acknowledged or requests answered. */
    public val confirmed: Long get() = Wire.get64(data, 80)
    public val expired: Long get() = Wire.get64(data, 88)
    public val duplicates: Long get() = Wire.get64(data, 96)
    /** Incoming attempts refused for lack of inbox or receipt capacity. */
    public val inboxFull: Long get() = Wire.get64(data, 104)
    public val outboxFull: Long get() = Wire.get64(data, 112)
    /** Failed IPC handoffs to a socket reader. The datagram stays queued. */
    public val blockedReads: Long get() = Wire.get64(data, 120)
}

// Owned by LinkProtocols for the lifetime of the interface. Only the local
// STATS request allocates a snapshot. Ordinary traffic just increments totals.
internal class LinkCounters {
    var peakBatch = 0
    var calls = 0L
    var busy = 0L
    var cacheHits = 0L
    var cacheMisses = 0L
    var lookupTimeouts = 0L
    var submitted = 0L
    var retries = 0L
    var confirmed = 0L
    var expired = 0L
    var duplicates = 0L
    var inboxFull = 0L
    var outboxFull = 0L
    var blockedReads = 0L

    fun snapshot(sockets: Int, queuedBytes: Int, lan: LanDirectory): ByteArray {
        val data = ByteArray(NetProtocol.STATS_SIZE)
        Wire.put32(data, 0, sockets)
        Wire.put32(data, 4, queuedBytes)
        Wire.put32(data, 8, lan.resolver.resolving)
        Wire.put32(data, 12, lan.delivery.pendingCount)
        Wire.put32(data, 16, lan.delivery.pendingBytes)
        Wire.put32(data, 20, peakBatch)
        Wire.put64(data, 24, calls)
        Wire.put64(data, 32, busy)
        Wire.put64(data, 40, cacheHits)
        Wire.put64(data, 48, cacheMisses)
        Wire.put64(data, 56, lookupTimeouts)
        Wire.put64(data, 64, submitted)
        Wire.put64(data, 72, retries)
        Wire.put64(data, 80, confirmed)
        Wire.put64(data, 88, expired)
        Wire.put64(data, 96, duplicates)
        Wire.put64(data, 104, inboxFull)
        Wire.put64(data, 112, outboxFull)
        Wire.put64(data, 120, blockedReads)
        return data
    }
}
