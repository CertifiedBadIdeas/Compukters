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

/** Byte order for the simulated link and IP services. */
internal object Wire {
    fun put16(b: ByteArray, p: Int, x: Int) {
        b[p] = (x ushr 8).toByte()
        b[p + 1] = x.toByte()
    }

    fun get16(b: ByteArray, p: Int): Int =
        ((b[p].toInt() and 255) shl 8) or (b[p + 1].toInt() and 255)

    fun put32(b: ByteArray, p: Int, x: Int) {
        put16(b, p, x ushr 16)
        put16(b, p + 2, x)
    }

    fun get32(b: ByteArray, p: Int): Int = (get16(b, p) shl 16) or get16(b, p + 2)

    fun put64(b: ByteArray, p: Int, x: Long) {
        put32(b, p, (x ushr 32).toInt())
        put32(b, p + 4, x.toInt())
    }

    fun get64(b: ByteArray, p: Int): Long =
        (get32(b, p).toLong() shl 32) or (get32(b, p + 4).toLong() and 4294967295L)

    fun mask(prefix: Int): Int {
        require(prefix in 0..32)
        return if (prefix == 0) 0 else (-1 shl (32 - prefix))
    }

    fun linkLocal(ip: Int): Boolean = (ip ushr 16) == 43518
}

/** One cooperative owner per NIC. Reads, ARP and all bound sockets use the same receive loop. */
public class IpStack(public val nic: Int) {
    public val mac: Long = Network.mac(nic)
    private var generation = Network.generation(nic)
    private var local = (169 shl 24) or (254 shl 16) or (256 + (mac and 65535L).toInt() % 65024)
    private var prefix = 16
    private var gatewayIp = 0
    private var dnsIp = 0
    private var expiry = 0L
    private var probing = 0
    private var collision = false
    private val neighbors = ArrayList<Neighbor>()
    private val pending = ArrayList<Ipv4Packet>()
    // The managed link pumps exactly one frame before dispatching its protocols.
    internal var message: Ipv4Packet? = null
    internal val echoes = ArrayList<Echo>()
    private var sequence = Network.tick.toInt()
    private val sockets = ArrayList<UdpSocket>()
    internal var forwarding = false
    // Managed links dispatch supported protocols directly. Bound their shared receive
    // memory even when all sixteen ports are receiving maximum-size frames.
    internal var managed = false
    internal var queuedBytes = 0

    public val address: Int get() = local
    public val prefixLength: Int get() = prefix
    public val gateway: Int get() = gatewayIp
    public val dns: Int get() = dnsIp
    public val leaseUntil: Long get() = expiry

    public fun configure(ip: Int, prefixLength: Int, gateway: Int, dns: Int) {
        val mask = Wire.mask(prefixLength)
        require(ip != 0 && ip != -1)
        require(gateway == 0 || (gateway != ip && (gateway and mask) == (ip and mask)))
        reset()
        local = ip
        prefix = prefixLength
        gatewayIp = gateway
        dnsIp = dns
        expiry = 0L
        generation = Network.generation(nic)
    }

    internal fun lease(until: Long) { expiry = until }

    private fun reset() {
        neighbors.clear()
        pending.clear()
        message = null
        for (socket in sockets) socket.clear()
    }

    internal fun checkLink() {
        val token = Network.generation(nic)
        if (token == 0L || token != generation || (expiry != 0L && Network.tick >= expiry)) {
            reset()
            if (expiry != 0L) local = 0
            throw IOException("Link changed or lease expired")
        }
    }

    /** Test a static address before using it. An established owner defends its address. */
    public fun available(candidate: Int): Boolean {
        require(candidate != 0 && candidate != -1)
        checkLink()
        probing = candidate
        collision = false
        try {
            arp(1, 0, candidate, 0L)
            val until = Network.tick + 8
            while (!collision && Network.tick < until) pump(1)
            return !collision
        } finally {
            probing = 0
        }
    }

    /** Probe sequential link-local candidates. Simultaneous probes use a stable MAC tie-break. */
    public fun autoConfigure(): Int {
        generation = Network.generation(nic)
        expiry = 0L
        local = 0
        reset()
        val seed = (mac and 65535L).toInt()
        for (attempt in 0 until 16) {
            val candidate = (169 shl 24) or (254 shl 16) or (256 + (seed + attempt) % 65024)
            if (available(candidate)) {
                configure(candidate, 16, 0, 0)
                arp(1, local, local, 0L)
                return local
            }
        }
        throw IOException("Address conflict")
    }

    private fun arp(op: Int, source: Int, target: Int, peer: Long) {
        val b = ByteArray(11)
        b[0] = 8
        b[1] = 6
        b[2] = op.toByte()
        Wire.put32(b, 3, source)
        Wire.put32(b, 7, target)
        if (op == 1) Network.flood(nic, b) else Network.unicast(nic, peer, b)
    }

    private fun handleArp(b: ByteArray) {
        val op = b[12].toInt()
        val peer = Network.source(b)
        val source = Wire.get32(b, 13)
        val target = Wire.get32(b, 17)
        if (op != 1 && op != 2) return
        if (probing != 0 && (source == probing || (source == 0 && target == probing && peer < mac))) collision = true
        if (op == 1 && local != 0 && target == local) {
            try {
                arp(2, local, source, peer)
            } catch (failure: IOException) {
                // A lost reply can be probed again. Preserve bindings on a live
                // link and still check for a conflicting address below.
                checkLink()
            }
        }
        if (source != 0 && source == local && peer != mac && peer < mac && probing == 0) {
            local = 0
            reset()
            throw IOException("Duplicate IPv4 address")
        }
        if (source == 0 || source == local || target != local || !onLink(source)) return
        var index = 0
        while (index < neighbors.size) {
            if (neighbors[index].ip == source) neighbors.removeAt(index) else index++
        }
        if (neighbors.size == 32) neighbors.removeAt(0)
        neighbors.add(Neighbor(source, peer, Network.tick + 600))
    }

    internal fun onLink(ip: Int): Boolean = ((ip xor local) and Wire.mask(prefix)) == 0

    public fun resolve(ip: Int): Long {
        checkLink()
        require(ip != 0 && ip != -1 && ip != local && onLink(ip))
        val cached = neighbor(ip)
        if (cached != null) return cached.mac
        for (attempt in 0 until 2) {
            arp(1, local, ip, 0L)
            val until = Network.tick + 20
            while (Network.tick < until) {
                pump(2)
                val found = neighbor(ip)
                if (found != null) return found.mac
            }
        }
        throw IOException("Neighbor did not answer")
    }

    private fun neighbor(ip: Int): Neighbor? {
        val now = Network.tick
        for (entry in neighbors) if (entry.ip == ip && now < entry.until) return entry
        return null
    }

    internal fun hasNeighbor(destination: Int): Boolean = neighbor(nextHop(destination)) != null

    private fun nextHop(destination: Int): Int {
        if (local == 0 || destination == 0 || destination == local) throw IOException("Invalid IP endpoint")
        val next = if (onLink(destination)) destination else gatewayIp
        if (next == 0 || (!onLink(destination) && (Wire.linkLocal(local) || Wire.linkLocal(destination)))) throw IOException("No route")
        return next
    }

    public fun send(destination: Int, protocol: Int, payload: ByteArray) {
        checkLink()
        val packet = Ipv4.encode(local, destination, protocol, 64, payload)
        if (destination == -1) Network.flood(nic, packet)
        else Network.unicast(nic, resolve(nextHop(destination)), packet)
    }

    // A daemon must keep servicing other ports during neighbor discovery.
    internal fun trySend(destination: Int, protocol: Int, payload: ByteArray, probe: Boolean, ttl: Int): Boolean {
        checkLink()
        if (destination == -1) {
            send(destination, protocol, payload)
            return true
        }
        val next = nextHop(destination)
        val entry = neighbor(next)
        if (entry == null) {
            if (probe) arp(1, local, next, 0L)
            return false
        }
        Network.unicast(nic, entry.mac, Ipv4.encode(local, destination, protocol, ttl, payload))
        return true
    }

    /** Service at most one frame, including requests unrelated to the current socket. */
    internal fun beginEcho(destination: Int, ttl: Int, pid: Int, id: Int): Echo {
        if (echoes.size >= 16) throw IOException("Too many pings")
        if (destination == -1 || (destination ushr 28) >= 14) throw IOException("Invalid IP endpoint")
        nextHop(destination)
        val echo = Echo(destination, sequence++, ttl, pid, id)
        echoes.add(echo)
        return echo
    }

    /** For standalone stacks. A managed NIC uses MessageClient instead. */
    public fun ping(destination: Int, ttl: Int): Long {
        require(ttl in 1..255)
        val echo = beginEcho(destination, ttl, 0, 0)
        try {
            while (!echo.done) {
                echo.progress(this)
                val left = (echo.next - Network.tick).toInt()
                if (left > 0) pump(left)
            }
            if (echo.failure.isNotEmpty()) throw IOException(echo.failure)
            return Network.tick - echo.start
        } finally {
            echoes.remove(echo)
        }
    }

    public fun pump(ticks: Int) { pump(ticks, false) }

    internal fun pump(ticks: Int, interruptible: Boolean): Boolean {
        checkLink()
        val remaining = if (expiry == 0L) ticks.toLong() else expiry - Network.tick
        val wait = if (remaining < ticks) remaining.toInt() else ticks
        if (wait < 0) throw IOException("Lease expired")
        val b = if (interruptible) Network.readOrMessage(nic, wait) else Network.read(nic, wait)
        if (expiry != 0L) checkLink()
        if (b.size == 0) return false
        acceptFrame(b)
        return true
    }

    private fun acceptFrame(b: ByteArray) {
        if (b.size < 10 || b[1].toInt() != 1) return
        if (b.size == 21 && b[10].toInt() == 8 && b[11].toInt() == 6) {
            handleArp(b)
            return
        }
        val packet = Ipv4.decode(b) ?: return
        val mine = packet.destination == local || packet.destination == -1
        if (!mine && !forwarding) return
        if (packet.destination == local && packet.protocol == 1 && Icmp.accept(this, packet, echoes)) return
        if (managed && packet.destination == local && packet.protocol == 253) {
            message = packet
            return
        }
        if (mine && packet.protocol == 17 && (sockets.size > 0 || forwarding)) {
            val data = packet.payload
            if (data.size < 8 || Wire.get16(data, 4) != data.size || Wire.get16(data, 6) != 0) return
            val port = Wire.get16(data, 2)
            for (socket in sockets) {
                if (socket.port == port) {
                    socket.offer(packet)
                    return
                }
            }
            if (packet.destination == local) Icmp.error(this, packet, 3, 3)
            return
        }
        if (!managed && pending.size < 16) pending.add(packet)
    }

    public fun receive(): Ipv4Packet {
        checkLink()
        while (pending.size == 0) pump(65535)
        return pending.removeAt(0)
    }

    internal fun poll(): Ipv4Packet? {
        if (pending.size == 0) pump(0) else checkLink()
        return if (pending.size == 0) null else pending.removeAt(0)
    }

    public fun bind(port: Int): UdpSocket {
        require(port in 1..65535)
        for (socket in sockets) if (socket.port == port) throw IOException("UDP port in use")
        if (sockets.size >= (if (managed) 17 else 16)) throw IOException("Too many sockets")
        val socket = UdpSocket(this, port)
        sockets.add(socket)
        return socket
    }

    internal fun release(socket: UdpSocket) { sockets.remove(socket) }
}

public class Neighbor internal constructor(public val ip: Int, public val mac: Long, public val until: Long)

public class Datagram internal constructor(
    public val source: Int,
    public val port: Int,
    public val payload: ByteArray,
    public val peer: Long,
)

public class UdpSocket internal constructor(private val stack: IpStack, public val port: Int) {
    private val queue = ArrayList<Datagram>()
    private var closed = false
    private var inboxBytes = 0

    internal fun clear() {
        stack.queuedBytes -= inboxBytes
        inboxBytes = 0
        queue.clear()
    }

    internal var managedService = false

    private fun fits(size: Int): Boolean {
        if (stack.managed && stack.queuedBytes + size > 49152) return false
        // Services can buffer more short commands within the old eight-packet byte budget.
        if (managedService) return queue.size < 32 && inboxBytes + size <= 8 * 4058
        return queue.size < 8
    }

    internal fun enqueue(d: Datagram): Boolean {
        if (!fits(d.payload.size)) return false
        inboxBytes += d.payload.size
        stack.queuedBytes += d.payload.size
        queue.add(d)
        return true
    }

    internal fun offer(packet: Ipv4Packet) {
        val b = packet.payload
        if (managedService || !fits(b.size - 8)) return
        val payload = ByteArray(b.size - 8)
        b.copyInto(payload, 0, 8, b.size)
        enqueue(Datagram(packet.source, Wire.get16(b, 0), payload, packet.peer))
    }

    internal fun encode(remotePort: Int, payload: ByteArray): ByteArray {
        if (closed) throw IOException("Socket closed")
        require(remotePort in 1..65535 && payload.size <= 4058)
        val b = ByteArray(8 + payload.size)
        Wire.put16(b, 0, port)
        Wire.put16(b, 2, remotePort)
        Wire.put16(b, 4, b.size)
        payload.copyInto(b, 8)
        return b
    }

    public fun send(destination: Int, remotePort: Int, payload: ByteArray) {
        stack.send(destination, 17, encode(remotePort, payload))
    }

    private fun take(): Datagram {
        val datagram = queue.removeAt(0)
        inboxBytes -= datagram.payload.size
        stack.queuedBytes -= datagram.payload.size
        return datagram
    }

    internal fun peek(): Datagram? = if (queue.size == 0) null else queue[0]

    internal fun poll(): Datagram? = if (queue.size == 0) null else take()

    public fun receive(ticks: Int): Datagram? {
        require(ticks in 0..65535)
        if (closed) throw IOException("Socket closed")
        stack.checkLink()
        val until = Network.tick + ticks
        while (queue.size == 0) {
            val remaining = until - Network.tick
            stack.pump(if (remaining <= 0L) 0 else remaining.toInt())
            if (queue.size == 0 && Network.tick >= until) return null
        }
        return take()
    }

    public fun close() {
        if (!closed) {
            closed = true
            clear()
            stack.release(this)
        }
    }
}
