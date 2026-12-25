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

private class Lookup(val key: String, val transaction: Int, var due: Long) {
    val callers = ArrayList<ScanRequest>()
    var retry = true
    var first: LanHost? = null
    var peer = 0L
    var record = ""
    var ambiguous = false
    var stale = false

    fun answer(op: Int, data: ByteArray) {
        for (request in callers) request.answer(op, data)
    }

    fun fail(reason: String) {
        answer(NetProtocol.ERROR, encodeUtf8(reason, "LAN"))
    }
}

/** Per-link positive cache. Keep one candidate and an ambiguity bit per lookup. */
internal class LanResolver(private val control: UdpSocket) {
    private val cache = ArrayList<Resolved>()
    private val pending = ArrayList<Lookup>()
    private var sequence = 0

    fun nextDeadline(scan: Long): Long {
        var next = scan
        for (query in pending) if (next < 0L || query.due < next) next = query.due
        return next
    }

    private fun send(query: Lookup) {
        val frame = Lan.frame(Lan.FIND, query.transaction, encodeUtf8(query.key, "LAN"))
        control.send(-1, Lan.PORT, frame)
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
        if (count >= 8) throw IOException("Resolver busy")
        val existing = shared
        if (existing != null) {
            existing.callers.add(request)
            return
        }
        sequence++
        val query = Lookup(key, sequence, now + 16L)
        send(query)
        query.callers.add(request)
        pending.add(query)
    }

    fun changed(peer: Long) {
        // A newly published duplicate can invalidate even another host's entry.
        cache.clear()
        for (query in pending) if (query.first != null && query.peer == peer) query.stale = true
    }

    fun accept(d: Datagram, transaction: Int) {
        for (query in pending) {
            if (query.transaction != transaction || query.ambiguous || query.stale) continue
            val b = d.payload
            if (b.size !in 9..90) return
            for (i in 8 until b.size) if (b[i].toInt() !in 32..126) return
            val text = decodeUtf8(Lan.body(b), "LAN")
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
            if (now < query.due) {
                i++
                continue
            }
            if (query.retry && !query.ambiguous && !query.stale && now < query.due + 16L) {
                query.retry = false
                query.due += 16L
                try {
                    send(query)
                } catch (failure: IOException) {
                    // The first round may still produce a valid answer.
                }
                i++
            } else {
                pending.removeAt(i)
                finish(query)
            }
        }
    }

    fun disconnect() {
        for (query in pending) query.fail("Link changed")
        pending.clear()
        cache.clear()
    }
}
