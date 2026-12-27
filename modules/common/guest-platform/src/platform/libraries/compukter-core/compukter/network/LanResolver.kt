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

private class Lookup(val key: String, val transaction: Int, val start: Long) {
    val callers = ArrayList<ScanRequest>()
    var end = start + 16L
    var second = false
    var registrationProbe = false
    var contended = false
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

// A contact wait has its own absolute deadline. Never join an earlier probe
// or let a name lookup consume its answer.
private class Contact(
    val request: ScanRequest,
    val key: String,
    val peer: Long,
    val transaction: Int,
    val end: Long,
    val interval: Int,
    val waiting: Boolean,
    var next: Long,
) {
    val service = key.substringAfter('/')
    var sent = false
}

/** Per-link positive cache. Keep one candidate and an ambiguity bit per lookup. */
internal class LanResolver(private val control: UdpSocket, private val net: IpStack) {
    val cache = LanCache()
    private val pending = ArrayList<Lookup>()
    private val contacts = ArrayList<Contact>()
    private var sequence = 0

    // A hit can force a pending announcement before the reply. During
    // startup that creates a burst of broadcasts followed by blocked sends.
    // Probe singly until the first registration window and one quiet round.
    private var batchAfter = if (net.nic == 2) Network.tick + 32L else 0L

    fun nextDeadline(scan: Long): Long {
        var next = scan
        for (query in pending) {
            val due = query.due()
            if (next < 0L || due < next) next = due
        }
        for (c in contacts) {
            val due = if (c.next < c.end) c.next else c.end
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

    fun listening(): Boolean = pending.size > 0

    fun observe(key: String, stamp: Int, group: Boolean) {
        for (query in pending) {
            if (query.key != key) continue
            if (net.nic == 2) query.contended = true
            else if (group) query.join(stamp) else query.shared = true
        }
    }

    private fun send(query: Lookup) {
        query.sendAt = -1L
        val group = query.shared && Network.tick - query.start < 32L
        val id = if (group) Network.tick.toInt() else query.transaction
        if (group) query.join(id)
        val kind = if (group) Lan.GROUP_FIND else Lan.FIND
        control.send(-1, Lan.PORT, Lan.frame(kind, id, encodeUtf8(query.key, "LAN")))
    }

    // A fast dispatcher refills the command window one name at a time.
    // Let neighbors join a probe within the existing 16-tick round.
    private fun radioProbe(query: Lookup, start: Long): Long {
        if (start < batchAfter || query.key.indexOf('/') < 0 || query.key.endsWith("/")) return start
        if (pending.size <= 1) return start
        // Hints have no waiting sender. Give them room to batch across
        // successive admissions while leaving ten ticks for replies.
        return if (query.callers.size == 0) start + 6L else start + 3L
    }

    fun contact(request: ScanRequest, key: String, now: Long, end: Long, interval: Int, waiting: Boolean) {
        if (!key.startsWith("@")) throw IOException("Invalid LAN peer")
        val peer = key.substringBefore('/').substring(1).toLongOrNull() ?: throw IOException("Invalid LAN peer")
        val service = key.substringAfter('/')
        if (!Lan.valid(service) || key != Lan.directKey(peer, service) || interval !in 2..65535 || end > now + 65535L) {
            throw IOException("Invalid LAN contact")
        }
        if (now >= end) {
            request.answer(NetProtocol.TIMEOUT, ByteArray(0))
            return
        }
        var count = contacts.size
        for (query in pending) count += query.callers.size
        if (count >= Lan.RESOLVE_LIMIT) throw IOException("Resolver busy")
        sequence++
        contacts.add(Contact(request, key, peer, sequence, end, interval, waiting, now))
    }

    fun resolve(request: ScanRequest, key: String, now: Long) {
        if (key.startsWith("@")) {
            if (!cache.answer(key, request, now)) contact(request, key, now, now + 32L, 4, false)
            return
        }
        if (!Lan.validKey(key)) throw IOException("Invalid LAN target")
        if (cache.answer(key, request, now)) return
        var count = contacts.size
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
        query.callers.add(request)
        enqueue(query, now)
    }

    private fun enqueue(query: Lookup, now: Long) {
        pending.add(query)
        if (net.nic == 2) query.sendAt = radioProbe(query, now) else schedule(query, now)
    }

    // A speculative lookup owns no command, PID or IPC response. Real callers
    // can join it through resolve() without giving up a delivery slot early.
    fun prefetch(key: String, now: Long) {
        // Registration announcements clear pending hints. Avoid spending
        // radio airtime on them until batched discovery is available.
        if (now < batchAfter) return
        if (key.indexOf('/') < 0 || key.endsWith("/") || !Lan.validKey(key) || cache.fresh(key, now)) return
        var hints = 0
        for (query in pending) {
            if (query.key == key) return
            if (query.callers.size == 0) hints++
        }
        if (hints >= Lan.RESOLVE_LIMIT) return
        sequence++
        enqueue(Lookup(key, sequence, now), now)
    }

    // A qualified radio probe can reach the daemon before the application
    // opens its service. The hostname still counts for duplicate detection,
    // but no binding exists yet for a registration to invalidate.
    private fun awaitingService(query: Lookup): Boolean =
        net.nic == 2 && query.first?.services?.size == 0 && !query.key.endsWith("/")

    fun changed(peer: Long) {
        // A newly published duplicate can invalidate even another host's entry.
        cache.clear()
        if (net.nic == 2) {
            val until = Network.tick + 16L
            if (until > batchAfter) batchAfter = until
        }
        var i = pending.size
        while (i > 0) {
            i--
            val query = pending[i]
            if (query.callers.size == 0) pending.removeAt(i)
            else if (query.first != null && query.peer == peer && !awaitingService(query)) query.stale = true
        }
    }

    fun accept(d: Datagram, transaction: Int, group: Boolean) {
        if (pending.size == 0 && contacts.size == 0) return
        val b = d.payload
        if (b.size !in 9..156) return
        for (i in 8 until b.size) if (b[i].toInt() !in 32..126) return
        val body = decodeUtf8(Lan.body(b), "LAN")
        if (group && body.indexOf(' ') !in 1..65) return
        val key = if (group) body.substringBefore(' ') else ""
        val text = if (group) body.substringAfter(' ') else body
        if (text.length !in 1..82) return
        if (!group) {
            for (i in 0 until contacts.size) {
                val c = contacts[i]
                if (c.transaction != transaction) continue
                if (!c.sent || d.peer != c.peer || Network.tick >= c.end || !net.onLink(d.source) ||
                    d.source == 0 || d.source == -1 || d.source == net.address) return
                val host = Lan.parse(d.source, text) ?: return
                if (host.services.size != 1 || host.services[0].name != c.service) return
                val token = host.services[0].bindingId()
                val record = encodeUtf8(d.source.toString() + " " + text, "LAN")
                contacts.removeAt(i)
                cache.remember(c.key, record, c.peer, d.source, token, Network.tick)
                c.request.resolved(record, c.peer, d.source, token)
                return
            }
        }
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
            val first = query.first
            if (first == null || (query.peer == d.peer && first.address == d.source &&
                host.services.size == 1 && awaitingService(query))) {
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
            val token = if (match.services.size == 0) 0 else match.services[0].bindingId()
            cache.remember(query.key, bytes, query.peer, match.address, token, Network.tick)
            for (caller in query.callers) caller.resolved(bytes, query.peer, match.address, token)
        }
    }

    // Send at most one probe per turn. The IP address may have changed, so
    // use link-local discovery inside a frame addressed only to the known MAC.
    private fun progressContacts(now: Long) {
        var i = 0
        var next: Contact? = null
        while (i < contacts.size) {
            val c = contacts[i]
            if (now >= c.end) {
                contacts.removeAt(i)
                if (c.waiting) c.request.answer(NetProtocol.TIMEOUT, ByteArray(0))
                else c.request.answer(NetProtocol.ERROR, encodeUtf8("Service not found", "LAN"))
                continue
            }
            if (now >= c.next && (next == null || c.next < next.next)) next = c
            i++
        }
        val c = next ?: return
        if (!c.request.alive()) {
            contacts.remove(c)
            return
        }
        val payload = Lan.frame(Lan.FIND, c.transaction, encodeUtf8(c.service, "LAN"))
        val packet = control.encode(Lan.PORT, payload)
        c.next = now + c.interval
        try {
            Network.unicast(net.nic, c.peer, Ipv4.encode(net.address, -1, 17, 1, packet))
            c.sent = true
        } catch (failure: IOException) {
            // A missed probe leaves the caller waiting only until its deadline.
        }
    }

    fun progress() {
        if (contacts.size > 0) progressContacts(Network.tick)
        if (pending.size == 0) return
        val now = Network.tick
        var next: Lookup? = null
        // Probes and replies compete for radio airtime. Allow
        // queued probes more time, keeping 32 ticks of the command lifetime
        // for data and confirmation. Uncontended rounds still take 16 each.
        val queueLimit = if (net.nic == 2) Lan.LIFETIME - 32 else 64
        var i = 0
        while (i < pending.size) {
            val query = pending[i]
            // A queued lookup keeps its turn even if the round deadline passes.
            // Shared discoveries still use a fixed 32-tick observation mask.
            val direct = !query.shared
            val overdue = direct && now >= query.start + queueLimit
            if (overdue && (!query.second || query.sendAt >= 0L)) query.stale = true
            if (now >= query.end && (!direct || query.sendAt < 0L || overdue)) {
                if (!query.second && !query.ambiguous && !query.stale && (direct || now < query.start + 32L)) {
                    query.second = true
                    if (query.contended && query.first == null && now >= batchAfter && now < query.start + 48L) {
                        // Radios calling the same host can saturate its receive
                        // queue. Spread the second probe after the first burst
                        // and keep listening on our own transaction throughout.
                        schedule(query, query.start + 48L)
                        query.end = query.start + queueLimit
                    } else {
                        if (query.shared) schedule(query, query.end)
                        else query.sendAt = if (net.nic == 2) radioProbe(query, query.end) else query.end
                        query.end += 16L
                    }
                } else if (now < batchAfter && query.second && !query.registrationProbe &&
                    !query.ambiguous && !query.stale && now + 16L <= query.start + queueLimit &&
                    (query.first == null || awaitingService(query))) {
                    // Both probes can precede registration during radio startup.
                    // Give a miss one last round, retaining any observed peer
                    // and the original deadline. No command has been sent yet.
                    query.registrationProbe = true
                    query.sendAt = now
                    query.end = now + 16L
                } else {
                    pending.removeAt(i)
                    finish(query)
                    continue
                }
            }
            if (query.sendAt >= 0L && now >= query.sendAt) {
                if (next == null || query.sendAt < next.sendAt) next = query
            }
            i++
        }
        // A broadcast suspends until emission. Pick the oldest due transmission
        // and let the next turn drain replies before another broadcast.
        val ready = next ?: return
        if (now >= batchAfter && pending.size > 1 && !ready.shared && batch(ready)) return
        attempt(ready)
        if (!ready.shared) listen(ready, Network.tick + 4L)
    }

    private fun listen(query: Lookup, until: Long) {
        if (until > query.end) query.end = until
    }

    // Only independent host/service queries in the same round can share a
    // broadcast. Each host keeps its original transaction and reply deadline.
    private fun batch(first: Lookup): Boolean {
        val slash = first.key.indexOf('/')
        if (slash < 0 || slash + 1 == first.key.length) return false
        val suffix = first.key.substring(slash)
        val queries = ArrayList<Lookup>()
        queries.add(first)
        var size = 8 + suffix.length + 5 + slash
        for (q in pending) {
            if (q === first || q.shared || q.second != first.second || q.sendAt < 0L) continue
            if (!q.key.endsWith(suffix)) continue
            queries.add(q)
            size += 5 + q.key.length - suffix.length
            if (queries.size == Lan.FIND_MANY_LIMIT) break
        }
        if (queries.size == 1) return false
        val packet = ByteArray(size)
        Lan.header(packet, Lan.FIND_MANY, queries.size)
        packet[8] = (suffix.length - 1).toByte()
        for (i in 1 until suffix.length) packet[8 + i] = suffix[i].code.toByte()
        var pos = 8 + suffix.length
        for (q in queries) {
            q.sendAt = -1L
            Wire.put32(packet, pos, q.transaction)
            val length = q.key.length - suffix.length
            packet[pos + 4] = length.toByte()
            pos += 5
            for (i in 0 until length) packet[pos + i] = q.key[i].code.toByte()
            pos += length
        }
        try {
            control.send(-1, Lan.PORT, packet)
        } catch (failure: IOException) {
            // As for FIND, each lookup retains its own retry and timeout.
        }
        // Reserve a full tick per response even when short frames can share
        // airtime. A late responder may face contention or send a long reply.
        val extra = if (net.nic == 2) queries.size - 1 else 0
        val until = Network.tick + 4L + extra
        for (q in queries) listen(q, until)
        return true
    }

    private fun attempt(query: Lookup) {
        try {
            send(query)
        } catch (failure: IOException) {
            // Another client or the second round can still supply an answer.
        }
    }

    fun disconnect() {
        for (c in contacts) c.request.answer(NetProtocol.ERROR, encodeUtf8("Link changed", "LAN"))
        contacts.clear()
        for (query in pending) query.fail("Link changed")
        pending.clear()
        cache.clear()
    }
}
