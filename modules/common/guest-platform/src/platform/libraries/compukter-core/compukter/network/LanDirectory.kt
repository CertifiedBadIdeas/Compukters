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

import compukter.filesystem.encodeUtf8
import compukter.io.IOException
import compukter.process.Ipc

/** Private Guest protocol, not DNS. All wire packets start with CM, version, kind and a transaction ID. */
internal object Lan {
    val PORT: Int get() = 5353
    val QUERY: Int get() = 1
    val RESPONSE: Int get() = 2
    val PING: Int get() = 3
    val PONG: Int get() = 4
    val TEXT: Int get() = 5
    val BYTES: Int get() = 6
    val CHANGED: Int get() = 7

    // Versioned separately so legacy discovery cannot offer an unconfirmed service.
    val FIND: Int get() = 10
    val FOUND: Int get() = 11
    val ACCEPTED: Int get() = 12
    val RESUME: Int get() = 13
    val RETRY: Int get() = 14
    val REQUEST_TEXT: Int get() = 15
    val REQUEST_BYTES: Int get() = 16
    val REPLY_TEXT: Int get() = 17
    val REPLY_BYTES: Int get() = 18
    val GROUP_FIND: Int get() = 19
    val GROUP_FOUND: Int get() = 20
    val FIND_MANY: Int get() = 21
    val FIND_MANY_LIMIT: Int get() = 8
    val CATALOG: Int get() = 22
    val CHANNEL_TEXT: Int get() = 23
    val CHANNEL_BYTES: Int get() = 24
    fun fromChannel(kind: Int): Boolean = kind == CHANNEL_TEXT || kind == CHANNEL_BYTES

    val LIFETIME: Int get() = 128
    // A radio command can outlive a burst of discovery and return traffic.
    // The sender, admission check and duplicate receipts share one deadline.
    fun lifetime(nic: Int, request: Boolean): Int = if (Network.isRadio(nic) && !request) 256 else LIFETIME

    // Each pending caller counts, even when two lookups share a name.
    val RESOLVE_LIMIT: Int get() = 8

    fun isRequest(kind: Int): Boolean = kind == REQUEST_TEXT || kind == REQUEST_BYTES
    fun isReply(kind: Int): Boolean = kind == REPLY_TEXT || kind == REPLY_BYTES

    // Private IPC namespace. A directed key never goes on the LAN.
    fun directKey(peer: Long, service: String): String = "@" + peer + "/" + service

    // service, host/service or host/ for an address-only lookup.
    fun validKey(key: String): Boolean {
        val slash = key.indexOf('/')
        if (slash < 0) return valid(key)
        return valid(key.substringBefore('/')) && (slash == key.length - 1 || valid(key.substringAfter('/')))
    }

    // A restarted daemon can reuse the same local handle and UDP port.
    fun token(pid: Int, handle: Int): Int = ((pid * 65537 + handle) and 1073741823) + 1

    fun frame(kind: Int, id: Int, payload: ByteArray): ByteArray {
        require(payload.size <= 4050)
        val b = ByteArray(8 + payload.size)
        header(b, kind, id)
        payload.copyInto(b, 8)
        return b
    }

    fun header(b: ByteArray, kind: Int, id: Int) {
        b[0] = 67
        b[1] = 77
        b[2] = 1
        b[3] = kind.toByte()
        Wire.put32(b, 4, id)
    }

    fun kind(b: ByteArray): Int {
        if (b.size < 8 || b[0].toInt() != 67 || b[1].toInt() != 77 || b[2].toInt() != 1) return 0
        return b[3].toInt()
    }

    fun body(b: ByteArray): ByteArray {
        val bytes = ByteArray(b.size - 8)
        b.copyInto(bytes, 0, 8, b.size)
        return bytes
    }

    fun nameChar(c: Char): Boolean =
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_'

    fun valid(name: String): Boolean {
        if (name.length !in 1..32) return false
        for (c in name) {
            if (!nameChar(c)) return false
        }
        return true
    }

    // Names are ASCII. Lengths count bytes and ports and tokens use network byte order.
    fun readName(b: ByteArray, offset: Int, length: Int): String? {
        if (length !in 1..32 || offset + length > b.size) return null
        val chars = CharArray(length)
        for (i in 0 until length) {
            val c = b[offset + i].toInt().toChar()
            if (!nameChar(c)) return null
            chars[i] = c
        }
        return String(chars, 0, length)
    }

    fun writeName(b: ByteArray, offset: Int, name: String) {
        for (i in 0 until name.length) b[offset + i] = name[i].code.toByte()
    }

    // One hostname followed by up to 16 length-prefixed service, port, binding triples.
    fun parse(address: Int, b: ByteArray): LanHost? {
        if (b.size !in 2..657) return null
        val host = readName(b, 1, b[0].toInt()) ?: return null
        var pos = 1 + host.length
        val services = ArrayList<LanService>()
        while (pos < b.size) {
            if (services.size == 16) return null
            val name = readName(b, pos + 1, b[pos].toInt()) ?: return null
            pos += 1 + name.length
            if (pos + 6 > b.size) return null
            val port = Wire.get16(b, pos)
            val token = Wire.get32(b, pos + 2)
            if (port == 0 || port == PORT || token <= 0) return null
            for (prior in services) if (prior.name == name) return null
            services.add(LanService(name, port, token))
            pos += 6
        }
        return LanHost(host, address, services)
    }
}

internal class ScanRequest(
    private val pid: Int,
    private val id: Int,
    private val delivery: ReliableMessages? = null,
    private val command: ByteArray? = null,
    private val pin: LanCache? = null,
    private val service: String? = null,
) {
    fun resolved(data: ByteArray, peer: Long, ip: Int, token: Int) {
        val message = command
        if (message != null) {
            // A coalesced lookup can have several independent commands. Failure
            // to queue one must not abort the others or restart the lookup.
            try {
                delivery!!.submitNamed(pid, id, message, peer, ip, token)
            } catch (failure: IOException) {
                answer(NetProtocol.ERROR, encodeUtf8(failure.message ?: "Network error", "LAN"))
            }
            return
        }
        if (pin != null && service != null && token > 0) {
            pin.remember(Lan.directKey(peer, service), data, peer, ip, token, Network.tick)
        }
        val frame = NetProtocol.packet(NetProtocol.RESOLVE, id, 0, 0, ip, data)
        NetProtocol.putLong(frame, peer)
        Ipc.send(pid, frame)
    }

    fun alive(): Boolean = compukter.process.Process.status(pid) == -1

    fun answer(op: Int, data: ByteArray) {
        Ipc.send(pid, NetProtocol.packet(op, id, 0, 0, 0, data))
    }
}

private class ScanWaiter(val request: ScanRequest, val deadline: Long)

/** Per-link discovery, service announcements and confirmed delivery. */
internal class LanDirectory(private val net: IpStack, private val clients: List<Binding>, counters: LinkCounters) {
    private val control = net.bind(Lan.PORT)
    val resolver = LanResolver(control, net, counters)
    val delivery = ReliableMessages(net, clients, resolver.cache, counters)
    val deadline: Long get() {
        val due = delivery.nextDeadline(resolver.nextDeadline(scanDeadline))
        if (announceAt >= 0L && (due < 0L || announceAt < due)) return announceAt
        return due
    }
    private val waiting = ArrayList<ScanWaiter>()
    private val peers = ArrayList<Long>()
    private var records = ByteArray(0)
    private var overflow = false
    private var expires = 0L
    private var transaction = 0
    private var scanStart = 0L
    private var scanWindow = 0
    private var announceAt = -1L
    private var firstBind = true
    private var startupHints = 0
    private var stale = false
    private var scanDeadline = -1L

    // Peers asking for the same key on the same link tick share one answer.
    private var groupKey = ""
    private var groupTick = 0
    private var hostname = ""
    private var nameUntil = -1L

    private fun localName(): String {
        if (Network.tick >= nameUntil) {
            hostname = Messages.name()
            nameUntil = Network.tick + 60L
        }
        return hostname
    }

    // Distinct bits of the same stable rank spread even consecutive MACs.
    private fun radioRank(): Int = (net.mac xor (net.mac ushr 32)).toInt() * 1640531527

    fun invalidatePeers(registering: Boolean) {
        nameUntil = -1L
        // Every radio that boots into the same channel may bind in the same
        // tick. Spread only the first registration. Later changes are urgent.
        // Use the top five bits for 32 initial slots, reserving the next
        // eight bits for independent backoff during a startup burst.
        if (registering && firstBind && Network.isRadio(net.nic)) {
            announceAt = Network.tick + (radioRank() ushr 27)
        } else announceAt = 0L
        firstBind = false
    }

    // Coalesce local registration and name changes from the same dispatch batch.
    fun announce(force: Boolean) {
        if (announceAt < 0L || (!force && Network.tick < announceAt)) return
        announceAt = -1L
        try {
            control.send(-1, Lan.PORT, Lan.frame(Lan.CHANGED, 0, ByteArray(0)))
        } catch (failure: IOException) {
            // Missed hints are covered by the cache lifetime.
        }
    }

    private fun answer(request: ScanRequest) {
        if (stale) {
            request.answer(NetProtocol.ERROR, encodeUtf8("LAN changed, retry discovery", "LAN"))
            return
        }
        val op = if (overflow) NetProtocol.ERROR else NetProtocol.DISCOVER
        request.answer(op, if (overflow) encodeUtf8("Too many LAN services", "LAN") else records)
    }

    fun discover(pid: Int, id: Int, timeout: Int) {
        val now = Network.tick
        val request = ScanRequest(pid, id)
        if (now < expires && timeout <= scanWindow) {
            answer(request)
            return
        }
        if (waiting.size >= 8) throw IOException("Discovery busy")
        if (waiting.size == 0) {
            transaction++
            control.send(-1, Lan.PORT, Lan.frame(Lan.QUERY, transaction, ByteArray(0)))
            scanStart = Network.tick
            scanWindow = 0
            expires = 0L
            stale = false
            records = ByteArray(0)
            overflow = false
            peers.clear()
        }
        // Share the broadcast, but a long scan must not hold up shorter callers
        // or let a short cached snapshot satisfy a longer request.
        val until = scanStart + timeout
        if (now >= until) {
            answer(request)
            return
        }
        if (timeout > scanWindow) scanWindow = timeout
        if (scanDeadline < 0L || until < scanDeadline) scanDeadline = until
        waiting.add(ScanWaiter(request, until))
    }

    private fun reply(d: Datagram, kind: Int, id: Int, body: ByteArray) {
        // Never let our delayed change invalidate the record we just supplied.
        if (announceAt > 0L && (kind == Lan.FOUND || kind == Lan.RESPONSE)) announce(true)
        // Reply directly on the incoming link. Blocking on ARP would stall unrelated sockets.
        val packet = control.encode(d.port, Lan.frame(kind, id, body))
        Network.unicast(net.nic, d.peer, Ipv4.encode(net.address, d.source, 17, 1, packet))
    }

    private fun find(d: Datagram, id: Int, group: Boolean) {
        val b = d.payload
        if (b.size !in 9..73) return
        if (group && Network.tick.toInt() - id !in 0..31) return
        // Observers may coalesce a pending lookup even when another host is addressed.
        val listening = resolver.listening()
        var slash = -1
        for (i in 8 until b.size) {
            if (b[i].toInt() == 47) {
                if (slash >= 0) return
                slash = i
            }
        }
        if (slash >= 0 && !listening) {
            val local = localName()
            if (local.length != slash - 8) return
            for (i in 0 until local.length) if (local[i].code != b[8 + i].toInt()) return
        }
        val host = if (slash < 0) "" else Lan.readName(b, 8, slash - 8) ?: return
        val pos = if (slash < 0) 8 else slash + 1
        val service = if (pos == b.size) "" else Lan.readName(b, pos, b.size - pos) ?: return
        val key = if (slash < 0) service else host + "/" + service
        if (listening) resolver.observe(key, id, group)
        if (group && groupKey == key && groupTick == id) return
        if (slash >= 0 && host != localName()) return
        respond(d, id, service, slash >= 0, if (group) key else "")
    }

    private fun record(service: String): ByteArray {
        val name = localName()
        var size = 1 + name.length
        for (c in clients) {
            if (c.service.isNotEmpty() && (service.isEmpty() || service == c.service)) size += 7 + c.service.length
        }
        val b = ByteArray(size)
        b[0] = name.length.toByte()
        Lan.writeName(b, 1, name)
        var pos = 1 + name.length
        for (c in clients) {
            if (c.service.isEmpty() || (service.isNotEmpty() && service != c.service)) continue
            b[pos] = c.service.length.toByte()
            Lan.writeName(b, pos + 1, c.service)
            pos += 1 + c.service.length
            Wire.put16(b, pos, c.socket.port)
            Wire.put32(b, pos + 2, delivery.token(c.handle))
            pos += 6
        }
        return b
    }

    private fun respond(d: Datagram, id: Int, service: String, qualified: Boolean, group: String) {
        val data = record(service)
        if (!qualified && data.size == 1 + data[0].toInt()) return
        if (group.isEmpty()) {
            reply(d, Lan.FOUND, id, data)
        } else {
            val body = ByteArray(1 + group.length + data.size)
            body[0] = group.length.toByte()
            Lan.writeName(body, 1, group)
            data.copyInto(body, 1 + group.length)
            control.send(-1, Lan.PORT, Lan.frame(Lan.GROUP_FOUND, id, body))
            groupKey = group
            groupTick = id
        }
    }

    // Validate the entire packet before observing queries or replying. A
    // receiver normally needs only its own name, not strings for every peer.
    private fun findMany(d: Datagram, count: Int) {
        val b = d.payload
        if (count !in 2..Lan.FIND_MANY_LIMIT || b.size < 9) return
        val length = b[8].toInt()
        if (length !in 1..32 || b.size < 9 + length) return
        val service = CharArray(length)
        for (i in 0 until length) service[i] = b[9 + i].toInt().toChar()
        val serviceName = String(service, 0, length)
        if (!Lan.valid(serviceName)) return
        val local = localName()
        var match = -1
        var pos = 9 + length
        for (i in 0 until count) {
            if (pos + 5 > b.size) return
            val n = b[pos + 4].toInt()
            if (n !in 1..32 || pos + 5 + n > b.size) return
            var same = n == local.length
            for (j in 0 until n) {
                val c = b[pos + 5 + j].toInt().toChar()
                if (!Lan.nameChar(c)) return
                if (same && local[j] != c) same = false
            }
            if (same) {
                if (match >= 0) return
                match = pos
            }
            pos += 5 + n
        }
        if (pos != b.size) return
        if (!Network.isRadio(net.nic) && resolver.listening()) {
            pos = 9 + length
            for (i in 0 until count) {
                val n = b[pos + 4].toInt()
                val host = CharArray(n)
                for (j in 0 until n) host[j] = b[pos + 5 + j].toInt().toChar()
                resolver.observe(String(host, 0, n) + "/" + serviceName, Wire.get32(b, pos), false)
                pos += 5 + n
            }
        }
        if (match >= 0) respond(d, Wire.get32(b, match), serviceName, true, "")
    }

    private fun accept(d: Datagram) {
        val b = d.payload
        val kind = Lan.kind(b)
        if (kind == 0 || !net.onLink(d.source) || d.source == 0 || d.source == -1 || d.source == net.address || d.port == 0) return
        val id = Wire.get32(b, 4)
        if (kind == Lan.CHANGED && b.size == 8 && d.port == Lan.PORT) {
            expires = 0L
            resolver.changed(d.peer)
            // Hearing two other registrations while waiting indicates a burst.
            // Back off once, without extending the delay on subsequent traffic.
            if (announceAt > 0L && startupHints < 2) {
                startupHints++
                if (startupHints == 2) announceAt += (radioRank() ushr 19) and 255
            }
            if (waiting.size > 0) {
                for (peer in peers) if (peer == d.peer) stale = true
            }
        } else if (kind == Lan.FIND_MANY && d.port == Lan.PORT) {
            findMany(d, id)
        } else if (kind == Lan.FIND && d.port == Lan.PORT) {
            find(d, id, false)
        } else if (kind == Lan.GROUP_FIND && d.port == Lan.PORT && !Network.isRadio(net.nic)) {
            find(d, id, true)
        } else if (kind == Lan.GROUP_FOUND && d.port == Lan.PORT && !Network.isRadio(net.nic)) {
            resolver.accept(d, id, true)
        } else if (kind == Lan.FOUND && d.port == Lan.PORT) {
            resolver.accept(d, id, false)
        } else if (kind == Lan.PING && b.size == 8) {
            reply(d, Lan.PONG, id, ByteArray(0))
        } else if (kind == Lan.QUERY && d.port == Lan.PORT && b.size == 8) {
            reply(d, Lan.RESPONSE, id, record(""))
        } else if (kind == Lan.CATALOG && d.port == Lan.PORT && b.size == 8) {
            reply(d, Lan.FOUND, id, record(""))
        } else if (kind == Lan.RESPONSE && d.port == Lan.PORT && id == transaction && waiting.size > 0) {
            if (overflow || b.size !in 10..665) return
            for (peer in peers) if (peer == d.peer) return
            val data = Lan.body(b)
            val host = Lan.parse(d.source, data) ?: return
            val pos = records.size
            if (peers.size >= 32 || pos + 8 > 4058) {
                overflow = true
                return
            }
            resolver.catalog(d.peer, host, data)
            peers.add(d.peer)
            records = records.copyOf(pos + 8)
            Wire.put64(records, pos, d.peer)
        }
    }

    fun receive() {
        delivery.receive()
        val d = control.poll()
        if (d != null) {
            try {
                accept(d)
            } catch (failure: IOException) {
                // A failed best-effort reply must not disconnect local clients.
            }
        }
    }

    fun progress() {
        if (scanDeadline < 0L) return
        val now = Network.tick
        if (now < scanDeadline) return
        scanDeadline = -1L
        var i = waiting.size
        while (i > 0) {
            i--
            val waiter = waiting[i]
            if (waiter.deadline <= now) {
                waiting.removeAt(i)
                answer(waiter.request)
            } else if (scanDeadline < 0L || waiter.deadline < scanDeadline) scanDeadline = waiter.deadline
        }
        if (waiting.size == 0 && !stale) expires = now + 60L
    }

    fun disconnect() {
        resolver.disconnect()
        for (waiter in waiting) {
            waiter.request.answer(NetProtocol.ERROR, encodeUtf8("Link changed", "LAN"))
        }
        waiting.clear()
    }
}
