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

import compukter.io.IOException

/** Compukters-local lease messages over UDP 67/68. The physical source owns the offer. */
public object Dhcp {
    internal fun message(kind: Int, client: Long, address: Int): ByteArray {
        val b = ByteArray(30)
        b[0] = kind.toByte()
        Wire.put32(b, 1, (client ushr 32).toInt())
        Wire.put32(b, 5, client.toInt())
        Wire.put32(b, 9, address)
        return b
    }

    internal fun matches(b: ByteArray, client: Long): Boolean =
        b.size == 30 && Wire.get32(b, 1) == (client ushr 32).toInt() && Wire.get32(b, 5) == client.toInt()

    private fun response(socket: UdpSocket, client: Long, kind: Int, server: Long): Datagram {
        val deadline = Network.tick + 100
        while (Network.tick < deadline) {
            val reply = socket.receive(10) ?: continue
            if (reply.port == 67 && matches(reply.payload, client) && reply.payload[0].toInt() == kind &&
                (kind == 2 || reply.peer == server)) return reply
        }
        throw IOException("DHCP timeout")
    }

    /** Request or renew a lease. Reject an occupied offer before installing any configuration. */
    public fun acquire(stack: IpStack): Int {
        val socket = stack.bind(68)
        try {
            socket.send(-1, 67, message(1, stack.mac, 0))
            val offer = response(socket, stack.mac, 2, 0L)
            val ip = Wire.get32(offer.payload, 9)
            if (ip == 0 || ip == -1 || !stack.available(ip)) throw IOException("DHCP address conflict")
            val request = message(3, stack.mac, ip)
            Wire.put32(request, 26, offer.source)
            val requested = Network.tick
            socket.send(-1, 67, request)
            val ack = response(socket, stack.mac, 4, offer.peer)
            val b = ack.payload
            val prefix = b[13].toInt()
            val duration = Wire.get32(b, 22)
            if (ack.source != offer.source || Wire.get32(b, 9) != ip || prefix !in 1..30 || duration !in 20..1000000 || requested + duration <= Network.tick) {
                throw IOException("Invalid DHCP lease")
            }
            val gateway = Wire.get32(b, 14)
            val dns = Wire.get32(b, 18)
            if (gateway == -1 || gateway == ip || dns == -1 ||
                (gateway != 0 && ((gateway xor ip) and Wire.mask(prefix)) != 0)) {
                throw IOException("Invalid DHCP gateway or resolver")
            }
            stack.configure(ip, prefix, gateway, dns)
            stack.lease(requested + duration)
            return ip
        } finally {
            socket.close()
        }
    }
}

public class DhcpLease internal constructor(public val peer: Long, public val ip: Int, public var until: Long)

public class DhcpServer(
    private val stack: IpStack,
    private val start: Int,
    private val count: Int,
    private val gateway: Int,
    private val dns: Int,
    private val duration: Int,
) {
    private val socket = stack.bind(67)
    private val leases = ArrayList<DhcpLease>()

    private fun select(peer: Long): DhcpLease? {
        val now = Network.tick
        var i = 0
        while (i < leases.size) {
            if (leases[i].until <= now) leases.removeAt(i) else i++
        }
        for (lease in leases) if (lease.peer == peer) return lease
        val mask = Wire.mask(stack.prefixLength)
        for (slot in 0 until count) {
            val ip = start + slot
            if (ip == stack.address || ip == gateway || ip == dns || !stack.onLink(ip)) continue
            if ((ip and mask) == ip || (ip or mask) == -1) continue
            var free = true
            for (other in leases) if (other.ip == ip) free = false
            if (free) {
                val entry = DhcpLease(peer, ip, now + 200)
                leases.add(entry)
                return entry
            }
        }
        return null
    }

    public fun step(ticks: Int): Boolean {
        require(count in 1..64 && duration in 20..1000000 && stack.prefixLength in 1..30)
        val d = socket.receive(ticks) ?: return false
        val b = d.payload
        if (d.port != 68 || !Dhcp.matches(b, d.peer)) return false
        val kind = b[0].toInt()
        if (kind != 1 && kind != 3) return false
        if (kind == 3 && Wire.get32(b, 26) != stack.address) return false
        val lease = select(d.peer) ?: return false
        if (kind == 3) {
            if (lease.ip != Wire.get32(b, 9)) return false
            lease.until = Network.tick + duration
        }
        val reply = Dhcp.message(kind + 1, d.peer, lease.ip)
        reply[13] = stack.prefixLength.toByte()
        Wire.put32(reply, 14, gateway)
        Wire.put32(reply, 18, dns)
        Wire.put32(reply, 22, duration)
        Wire.put32(reply, 26, stack.address)
        socket.send(-1, 68, reply)
        return true
    }

    public fun close() { socket.close() }
}

/** Local, authoritative IPv4 names on UDP 53. Names use ASCII labels. */
public object Dns {
    internal fun query(name: String, transaction: Int): ByteArray {
        require(name.length in 1..253)
        val b = ByteArray(9 + name.length)
        Wire.put32(b, 1, transaction)
        var label = 0
        for (i in 0 until name.length) {
            var code = name[i].code
            if (code in 65..90) code += 32
            if (code == 46) {
                require(label in 1..63 && b[8 + i].toInt() != 45)
                label = 0
            } else {
                require(code in 97..122 || code in 48..57 || (code == 45 && label > 0))
                label++
            }
            b[i + 9] = code.toByte()
        }
        require(label in 1..63 && b[b.size - 1].toInt() != 45)
        return b
    }

    internal fun sameName(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        for (i in 9 until a.size) if (a[i] != b[i]) return false
        return true
    }

    internal fun matches(reply: Datagram, server: Int, query: ByteArray, xid: Int): Boolean {
        val b = reply.payload
        return reply.source == server && reply.port == 53 && sameName(query, b) &&
            b[0].toInt() == 1 && Wire.get32(b, 1) == xid
    }

    /** Zero means the authority has no record. A timeout is an I/O failure. */
    public fun lookup(stack: IpStack, name: String): Int {
        val server = stack.dns
        if (server == 0) throw IOException("No DNS server configured")
        val xid = Network.tick.toInt()
        val q = query(name, xid)
        val socket = stack.bind(49152 + (xid and 16383))
        try {
            socket.send(server, 53, q)
            val deadline = Network.tick + 100
            while (Network.tick < deadline) {
                val reply = socket.receive(10) ?: continue
                if (matches(reply, server, q, xid)) return Wire.get32(reply.payload, 5)
            }
            throw IOException("DNS timeout")
        } finally {
            socket.close()
        }
    }
}

public class DnsServer(stack: IpStack) {
    private val socket = stack.bind(53)
    private val names = ArrayList<ByteArray>()

    public fun put(name: String, address: Int) {
        require(address != 0 && address != -1)
        val record = Dns.query(name, 0)
        for (other in names) {
            if (Dns.sameName(record, other)) {
                Wire.put32(other, 5, address)
                return
            }
        }
        require(names.size < 64)
        Wire.put32(record, 5, address)
        names.add(record)
    }

    public fun step(ticks: Int): Boolean {
        val d = socket.receive(ticks) ?: return false
        val b = d.payload
        if (b.size !in 10..262 || b[0].toInt() != 0 || d.port == 0 || d.source == 0 || d.source == -1) return false
        var address = 0
        for (record in names) if (Dns.sameName(record, b)) address = Wire.get32(record, 5)
        b[0] = 1
        Wire.put32(b, 5, address)
        socket.send(d.source, d.port, b)
        return true
    }

    public fun close() { socket.close() }
}
