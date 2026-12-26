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

import compukter.concurrent.Tasks
import compukter.filesystem.decodeUtf8
import compukter.io.IOException
import compukter.process.Ipc
import compukter.process.Message
import compukter.process.Process

/** One IPC message per operation, including a full 4058-byte UDP payload. */
internal object NetProtocol {
    val BIND: Int get() = 1
    val SEND: Int get() = 2
    val RECEIVE: Int get() = 3
    val CLOSE: Int get() = 4
    val INFO: Int get() = 5
    val ERROR: Int get() = 6
    val TIMEOUT: Int get() = 7
    val DISCOVER: Int get() = 8
    val RENAMED: Int get() = 9
    val ECHO: Int get() = 10
    val RESOLVE: Int get() = 11
    val DELIVER: Int get() = 12
    val REPLY: Int get() = 13
    val HEADER: Int get() = 25

    fun name(nic: Int): String {
        require(nic in 0..2)
        return "system.netd"
    }

    fun packet(op: Int, id: Int, handle: Int, port: Int, ip: Int, bytes: ByteArray): ByteArray {
        // Delivery carries an eight-byte peer and link generation in addition
        // to the message. Even at 4050 bytes the IPC request fits in 4092.
        require(bytes.size <= 4058 || (op == DELIVER && bytes.size <= 4066))
        val frame = ByteArray(HEADER + bytes.size)
        frame[0] = 78
        frame[1] = 1
        frame[2] = op.toByte()
        Wire.put32(frame, 3, id)
        Wire.put32(frame, 7, handle)
        Wire.put16(frame, 11, port)
        Wire.put32(frame, 13, ip)
        bytes.copyInto(frame, HEADER)
        return frame
    }

    // The top two operation bits select the NIC on requests only. Keep the
    // version, transaction ID and maximum UDP payload unchanged.
    fun route(request: ByteArray, nic: Int) {
        request[2] = (request[2].toInt() or (nic shl 6)).toByte()
    }

    fun takeRoute(request: ByteArray): Int {
        val op = request[2].toInt()
        request[2] = (op and 63).toByte()
        return (op ushr 6) and 3
    }

    fun valid(frame: ByteArray): Boolean =
        frame.size >= HEADER && (frame.size <= HEADER + 4058 ||
            (frame.size <= HEADER + 4066 && (frame[2].toInt() and 63) == DELIVER)) && frame[0].toInt() == 78 && frame[1].toInt() == 1

    fun payload(frame: ByteArray): ByteArray {
        val data = ByteArray(frame.size - HEADER)
        frame.copyInto(data, 0, HEADER, frame.size)
        return data
    }

    fun putLong(frame: ByteArray, bits: Long) {
        Wire.put64(frame, 17, bits)
    }

    fun longValue(frame: ByteArray): Long = Wire.get64(frame, 17)
}

public class NetworkInfo internal constructor(
    public val address: Int,
    public val prefixLength: Int,
    public val gateway: Int,
    public val dns: Int,
    public val leaseUntil: Long,
    public val sockets: Int,
)

/** A socket is valid only for the process and daemon instance which opened it. */
public class Socket internal constructor(
    private val client: Sockets,
    public val nic: Int,
    public val port: Int,
    private val owner: Int,
    private val handle: Int,
) {
    private var closed = false

    internal fun bindingId(): Int = Lan.token(owner, handle)

    internal fun reply(ticket: Int, kind: Int, bytes: ByteArray) {
        if (closed) throw IOException("Socket closed")
        client.request(nic, owner, NetProtocol.REPLY, handle, kind, ticket, bytes)
    }

    public fun send(destination: Int, remotePort: Int, payload: ByteArray) {
        if (closed) throw IOException("Socket closed")
        require(remotePort in 1..65535 && payload.size <= 4058)
        client.request(nic, owner, NetProtocol.SEND, handle, remotePort, destination, payload)
    }

    /** Zero polls the daemon queue once. The IPC round trip can still take ticks. */
    public fun receive(ticks: Int): Datagram? {
        if (closed) throw IOException("Socket closed")
        require(ticks in 0..65535)
        val b = client.request(nic, owner, NetProtocol.RECEIVE, handle, ticks, 0, ByteArray(0))
        if (b[2].toInt() == NetProtocol.TIMEOUT) return null
        return Datagram(Wire.get32(b, 13), Wire.get16(b, 11), NetProtocol.payload(b), NetProtocol.longValue(b))
    }

    public fun close() {
        if (closed) return
        client.request(nic, owner, NetProtocol.CLOSE, handle, 0, 0, ByteArray(0))
        closed = true
    }
}

/** Use one IPC reader per process. Other processes can wait independently. */
public class Sockets {
    private val deferred = ArrayList<Message>()

    /** Read unrelated messages through the same single reader, in FIFO order. */
    public fun receiveMessage(block: Boolean): Message? {
        if (busy) throw IOException("Concurrent socket request")
        if (deferred.size > 0) return deferred.removeAt(0)
        busy = true
        try {
            return Ipc.receive(block)
        } finally {
            busy = false
        }
    }

    private fun pollFrom(pid: Int): Message? {
        while (deferred.size < 8) {
            val message = Ipc.receive(false) ?: return null
            if (message.sender == pid) return message
            deferred.add(message)
        }
        throw IOException("Drain IPC mailbox before using sockets")
    }

    private var sequence = 0
    private var busy = false

    // Keep a single reader for the whole window. No extra tasks, reply
    // mailbox or retransmission of an application command are needed.
    internal fun exchangeWindow(nic: Int, pid: Int, op: Int, start: Long, calls: List<LanCall>) {
        require(calls.size in 1..Lan.RESOLVE_LIMIT && (op == NetProtocol.RESOLVE || op == NetProtocol.DELIVER))
        if (busy) throw IOException("Concurrent socket request")
        busy = true
        try {
            if (deferred.size >= 8) throw IOException("Drain IPC mailbox before using sockets")
            val endpoint = NetProtocol.name(nic)
            if (pid == 0 || Ipc.lookup(endpoint) != pid) throw IOException("Network service unavailable")
            val first = sequence + 1
            sequence += calls.size
            var waiting = 0
            var pauses = 0
            var generation = 0L
            for (i in 0 until calls.size) {
                val call = calls[i]
                if (call.failure != null) continue
                val request = NetProtocol.packet(op, first + i, call.binding, call.kind, call.address, call.payload)
                NetProtocol.route(request, nic)
                if (op == NetProtocol.DELIVER) {
                    NetProtocol.putLong(request, start)
                    if (waiting == 0) generation = Wire.get64(call.payload, 8)
                }
                // netd also sends itself wakeups. Its eight-slot, 16 KiB mailbox
                // can fill even with a single client. Only retry a refused enqueue,
                // with a shared wait budget for this window. Never replay a send.
                var accepted = Ipc.send(pid, request)
                while (!accepted && pauses < 4) {
                    Tasks.sleepTicks(1)
                    pauses++
                    if (Process.isStopping || Ipc.lookup(endpoint) != pid) throw IOException("Network service restarted")
                    accepted = Ipc.send(pid, request)
                }
                if (accepted) {
                    call.deliverySubmitted = op == NetProtocol.DELIVER
                    waiting++
                } else call.failure = IOException("Network service busy")
            }
            var remaining = if (op == NetProtocol.DELIVER) Lan.LIFETIME + 16 else 128
            while (waiting > 0) {
                if (remaining <= 0) throw IOException("Network service timeout")
                try {
                    remaining = Network.awaitMessage(remaining, pid)
                } catch (interrupted: IOException) {
                    generation = rejoin(nic, op, start, generation, interrupted)
                    remaining = Lan.LIFETIME + 16 - (Network.tick - start).toInt()
                    continue
                }
                if (remaining == -2) throw IOException("Network service stopped")
                if (remaining < 0) throw IOException("Network service timeout")
                val message = pollFrom(pid)
                if (Process.isStopping || Ipc.lookup(endpoint) != pid) throw IOException("Network service restarted")
                if (message == null) continue
                val b = message.payload()
                if (!NetProtocol.valid(b)) continue
                val index = Wire.get32(b, 3) - first
                if (index !in 0 until calls.size) continue
                val call = calls[index]
                if (call.failure != null || call.response != null) continue
                try {
                    call.response = checkedReply(b, op, start, call.binding, call.address) ?: continue
                } catch (failure: IOException) {
                    call.failure = failure
                }
                waiting--
            }
        } catch (failure: IOException) {
            for (call in calls) {
                if (call.failure == null && call.response == null) call.failure = failure
            }
        } finally {
            busy = false
        }
    }

    private fun checkedReply(b: ByteArray, op: Int, start: Long, handle: Int, ip: Int): ByteArray? {
        val code = b[2].toInt()
        if (code == NetProtocol.ERROR) throw IOException(decodeUtf8(NetProtocol.payload(b), "netd"))
        if (code == NetProtocol.DELIVER && (NetProtocol.longValue(b) != start ||
            Wire.get32(b, 7) != handle || Wire.get32(b, 13) != ip)) return null
        if (code == op || (op == NetProtocol.RECEIVE && code == NetProtocol.TIMEOUT)) return b
        throw IOException("Invalid network reply")
    }

    // Checkpoint settlement interrupts the native wait. Rejoin the same IPC
    // operation only once per new connection, never resubmit.
    private fun rejoin(nic: Int, op: Int, start: Long, generation: Long, interrupted: IOException): Long {
        if (op != NetProtocol.DELIVER || Process.isStopping) throw interrupted
        val current = Network.generation(nic)
        val elapsed = Network.tick - start
        if (current == 0L || current == generation || elapsed < 0L || elapsed >= Lan.LIFETIME) throw interrupted
        return current
    }

    internal fun request(nic: Int, pid: Int, op: Int, handle: Int, port: Int, ip: Int, payload: ByteArray): ByteArray =
        exchange(nic, pid, op, handle, port, ip, payload, 0L)

    internal fun exchange(nic: Int, pid: Int, op: Int, handle: Int, port: Int, ip: Int, payload: ByteArray, start: Long): ByteArray {
        if (busy) throw IOException("Concurrent socket request")
        if (deferred.size >= 8) throw IOException("Drain IPC mailbox before using sockets")
        busy = true
        try {
            val endpoint = NetProtocol.name(nic)
            if (pid == 0 || Ipc.lookup(endpoint) != pid) throw IOException("Network service unavailable")
            // Refuse a bind before it allocates a port if the mailbox already
            // contains more unrelated traffic than the client can defer.
            if (op == NetProtocol.BIND) {
                while (deferred.size < 8) {
                    val message = Ipc.receive(false) ?: break
                    deferred.add(message)
                }
                if (deferred.size == 8) throw IOException("Drain IPC mailbox before using sockets")
            }
            sequence++
            val id = sequence
            val request = NetProtocol.packet(op, id, handle, port, ip, payload)
            NetProtocol.route(request, nic)
            var remaining = if (op == NetProtocol.RECEIVE) port + 64 else 128
            if (op == NetProtocol.DELIVER) {
                NetProtocol.putLong(request, start)
                remaining = Lan.LIFETIME + 16
            }
            // Radio setup may outlast the caller. Reuse the echo timing field for its deadline.
            if (nic == 2 && op == NetProtocol.ECHO) NetProtocol.putLong(request, Network.tick + remaining)
            var waitingOn = if (op == NetProtocol.DELIVER) Wire.get64(payload, 8) else 0L
            if (!Ipc.send(pid, request)) throw IOException("Network service busy")
            while (remaining > 0) {
                // The worker checks already queued mail before parking, including
                // replies that raced with submission. Do not poll before the wait.
                try {
                    remaining = Network.awaitMessage(remaining, pid)
                } catch (interrupted: IOException) {
                    waitingOn = rejoin(nic, op, start, waitingOn, interrupted)
                    remaining = Lan.LIFETIME + 16 - (Network.tick - start).toInt()
                    continue
                }
                if (remaining == -2) throw IOException("Network service stopped")
                if (remaining < 0) break
                val message = pollFrom(pid)
                if (message != null) {
                    val b = message.payload()
                    if (NetProtocol.valid(b) && Wire.get32(b, 3) == id) {
                        return checkedReply(b, op, start, handle, ip) ?: continue
                    }
                }
                if (Process.isStopping || Ipc.lookup(endpoint) != pid) throw IOException("Network service restarted")
            }
            throw IOException("Network service timeout")
        } finally {
            busy = false
        }
    }

    /** Port zero requests a free ephemeral port. */
    public fun bind(nic: Int, port: Int): Socket = bindService(nic, port, ByteArray(0))

    internal fun bindService(nic: Int, port: Int, service: ByteArray): Socket {
        require(port in 0..65535)
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val b = request(nic, pid, NetProtocol.BIND, 0, port, 0, service)
        return Socket(this, nic, Wire.get16(b, 11), pid, Wire.get32(b, 7))
    }

    public fun info(nic: Int): NetworkInfo {
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val b = request(nic, pid, NetProtocol.INFO, 0, 0, 0, ByteArray(0))
        if (b.size != NetProtocol.HEADER + 8) throw IOException("Invalid network status")
        return NetworkInfo(Wire.get32(b, 13), Wire.get16(b, 11), Wire.get32(b, 25), Wire.get32(b, 29),
            NetProtocol.longValue(b), Wire.get32(b, 7))
    }

    public fun lookup(nic: Int, name: String): Int {
        val server = info(nic).dns
        if (server == 0) throw IOException("No DNS server configured")
        val xid = sequence
        val query = Dns.query(name, xid)
        val socket = bind(nic, 0)
        try {
            socket.send(server, 53, query)
            val deadline = Network.tick + 100
            while (true) {
                val left = deadline - Network.tick
                if (left <= 0L) throw IOException("DNS timeout")
                val reply = socket.receive(left.toInt()) ?: throw IOException("DNS timeout")
                if (Dns.matches(reply, server, query, xid)) return Wire.get32(reply.payload, 5)
            }
        } finally {
            socket.close()
        }
    }
}
