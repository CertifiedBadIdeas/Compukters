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

import compukter.filesystem.decodeUtf8
import compukter.filesystem.encodeUtf8
import compukter.io.IOException

private class Resolved(private val key: String, private val record: ByteArray, private val peer: Long, private val until: Long) {
    fun expired(now: Long): Boolean = now >= until

    fun answer(target: String, request: ScanRequest): Boolean {
        if (key != target) return false
        request.resolved(record, peer)
        return true
    }
}

private class Lookup(val key: String, val transaction: Int, val start: Long) {
    val callers = ArrayList<ScanRequest>()
    var end = start + 16L
    var sendAt = -1L
    var shared = false
    private var observed = 0
    var first: LanHost? = null
    var peer = 0L
    var record = ""
    var ambiguous = false
    var stale = false

    // A bit for each tick in this lookup. Never accept unsolicited records.
    fun join(stamp: Int) {
        val offset = stamp - start.toInt()
        if (offset !in 0..31) return
        observed = observed or (1 shl offset)
        shared = true
        if (offset >= (end - start).toInt() - 16) sendAt = -1L
    }

    fun heard(stamp: Int): Boolean {
        val offset = stamp - start.toInt()
        return offset in 0..31 && (observed and (1 shl offset)) != 0
    }

    fun due(): Long = if (sendAt < 0L || sendAt > end) end else sendAt

    fun answer(op: Int, data: ByteArray) {
        for (request in callers) request.answer(op, data)
    }

    fun fail(reason: String) {
        answer(NetProtocol.ERROR, encodeUtf8(reason, "LAN"))
    }
}

/** Per-link positive cache. Keep one candidate and an ambiguity bit per lookup. */
internal class LanResolver(private val control: UdpSocket, private val net: IpStack) {
    private val cache = ArrayList<Resolved>()
    private val pending = ArrayList<Lookup>()
    private var sequence = 0

    fun nextDeadline(scan: Long): Long {
        var next = scan
        for (query in pending) {
            val due = query.due()
            if (next < 0L || due < next) next = due
        }
        return next
    }

    // Spread first attempts within the existing round. Sparse early slots
    // let peers hear one another before the bulk of a synchronized fleet sends.
    private fun schedule(query: Lookup, start: Long) {
        val salt = (net.mac xor (net.mac ushr 32)).toInt() xor query.transaction xor start.toInt()
        // Six high bits of a multiplicative hash give 64 ranks across 12 slots.
        val rank = (salt * 1640531527) ushr 26
        val slot = if (rank < 6) rank else 6 + (rank - 6) / 10
        query.sendAt = start + slot
    }

    fun observe(key: String, stamp: Int, group: Boolean) {
        for (query in pending) {
            if (query.key != key) continue
            if (group) query.join(stamp) else query.shared = true
        }
    }

    private fun send(query: Lookup) {
        query.sendAt = -1L
        val group = query.shared
        val id = if (group) Network.tick.toInt() else query.transaction
        if (group) query.join(id)
        val kind = if (group) Lan.GROUP_FIND else Lan.FIND
        control.send(-1, Lan.PORT, Lan.frame(kind, id, encodeUtf8(query.key, "LAN")))
    }

    fun resolve(pid: Int, id: Int, key: String) {
        if (!Lan.validKey(key)) throw IOException("Invalid LAN target")
        val request = ScanRequest(pid, id)
        val now = Network.tick
        var i = 0
        while (i < cache.size) {
            val hit = cache[i]
            if (hit.expired(now)) cache.removeAt(i)
            else if (hit.answer(key, request)) return
            else i++
        }
        var count = 0
        var shared: Lookup? = null
        for (query in pending) {
            count += query.callers.size
            if (query.key == key) shared = query
        }
        if (count >= Lan.RESOLVE_LIMIT) throw IOException("Resolver busy")
        val existing = shared
        if (existing != null) {
            existing.callers.add(request)
            return
        }
        sequence++
        val query = Lookup(key, sequence, now)
        if (net.nic == 2) send(query) else schedule(query, now)
        query.callers.add(request)
        pending.add(query)
    }

    fun changed(peer: Long) {
        // A newly published duplicate can invalidate even another host's entry.
        cache.clear()
        for (query in pending) if (query.first != null && query.peer == peer) query.stale = true
    }

    fun accept(d: Datagram, transaction: Int, group: Boolean) {
        if (pending.size == 0) return
        val b = d.payload
        if (b.size !in 9..156) return
        for (i in 8 until b.size) if (b[i].toInt() !in 32..126) return
        val body = decodeUtf8(Lan.body(b), "LAN")
        if (group && body.indexOf(' ') !in 1..65) return
        val key = if (group) body.substringBefore(' ') else ""
        val text = if (group) body.substringAfter(' ') else body
        if (text.length !in 1..82) return
        for (query in pending) {
            if (query.ambiguous || query.stale) continue
            if (group) {
                if (key != query.key || !query.heard(transaction)) continue
            } else if (query.transaction != transaction) continue
            val host = Lan.parse(d.source, text) ?: return
            val service = query.key.substringAfter('/')
            val qualified = query.key != service
            if (qualified && host.name != query.key.substringBefore('/')) return
            if (host.services.size > 1 || (host.services.size == 0 && !qualified)) return
            if (host.services.size == 1 && host.services[0].name != service) return
            val record = d.source.toString() + " " + text
            if (query.first == null) {
                query.first = host
                query.peer = d.peer
                query.record = record
            } else if (query.peer != d.peer) query.ambiguous = true
            else if (query.record != record) query.stale = true
            return
        }
    }

    private fun finish(query: Lookup) {
        val qualified = query.key.indexOf('/') >= 0
        val match = query.first
        if (query.stale) query.fail("LAN changed, retry resolution")
        else if (query.ambiguous) query.fail(if (qualified) "Ambiguous computer name" else "Ambiguous service")
        else if (match == null) query.fail(if (qualified) "Computer not found" else "Service not found")
        else if (match.services.size == 0 && query.key.substringAfter('/').isNotEmpty()) query.fail("Service not found")
        else {
            val bytes = encodeUtf8(query.record, "LAN")
            if (cache.size >= 64) cache.removeAt(0)
            cache.add(Resolved(query.key, bytes, query.peer, Network.tick + 60L))
            for (caller in query.callers) caller.resolved(bytes, query.peer)
        }
    }

    fun progress() {
        if (pending.size == 0) return
        val now = Network.tick
        var i = 0
        while (i < pending.size) {
            val query = pending[i]
            if (now >= query.end) {
                if (query.end == query.start + 16L && !query.ambiguous && !query.stale && now < query.start + 32L) {
                    // Uncontended lookups keep the full second round for replies.
                    if (query.shared) schedule(query, query.end) else query.sendAt = query.end
                    query.end += 16L
                } else {
                    pending.removeAt(i)
                    finish(query)
                    continue
                }
            }
            if (query.sendAt >= 0L && now >= query.sendAt) {
                try {
                    send(query)
                } catch (failure: IOException) {
                    // Another client or the second round can still supply an answer.
                }
            }
            i++
        }
    }

    fun disconnect() {
        for (query in pending) query.fail("Link changed")
        pending.clear()
        cache.clear()
    }
}
