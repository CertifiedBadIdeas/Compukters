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
    // The port field carries the scan window in link ticks. Zero selects the default.
    val DISCOVER: Int get() = 8
    val RENAMED: Int get() = 9
    val ECHO: Int get() = 10
    // RESOLVE normally carries a LAN name. Handle 1 also seeds its @mac/service
    // cache entry. For a live check, port is the probe interval, IP the timeout
    // and the 64-bit field the absolute link deadline. Only netd sees the @key.
    val RESOLVE: Int get() = 11
    val DELIVER: Int get() = 12
    val REPLY: Int get() = 13
    val DISPATCH: Int get() = 14
    val STATS: Int get() = 15
    val STATS_SIZE: Int get() = 128
    val HEADER: Int get() = 25
    // ASCII target plus data, following the link generation.
    val NAMED_LIMIT: Int get() = 4092 - HEADER - 8

    private fun limit(op: Int): Int {
        if (op == DISPATCH) return 8 + NAMED_LIMIT
        if (op == DELIVER) return 16 + 4050
        return 4058
    }

    fun name(nic: Int): String {
        require(nic in 0..8)
        return "system.netd"
    }

    fun packet(op: Int, id: Int, handle: Int, port: Int, ip: Int, bytes: ByteArray): ByteArray {
        // Delivery carries an eight-byte peer and link generation in addition
        // to the message. Even at 4050 bytes the IPC request fits in 4092.
        require(bytes.size <= limit(op))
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

    // Requests carry the NIC in the upper nibble of the version byte. The
    // operation and the full UDP payload survive re-reading the IPC message.
    fun route(request: ByteArray, nic: Int) {
        require(nic in 0..8)
        request[1] = (1 or (nic shl 4)).toByte()
    }

    fun takeRoute(request: ByteArray): Int = (request[1].toInt() ushr 4) and 15

    fun valid(frame: ByteArray): Boolean =
        frame.size >= HEADER && frame.size <= HEADER + limit(frame[2].toInt()) &&
            frame[0].toInt() == 78 && frame[1].toInt() and 15 == 1 && takeRoute(frame) <= 8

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
    internal val client: Sockets,
    public val nic: Int,
    public val port: Int,
    private val owner: Int,
    private val handle: Int,
) {
    private var closed = false

    internal fun serviceHandle(): Int {
        if (closed || Ipc.lookup(NetProtocol.name(nic)) != owner) throw IOException("Channel closed")
        return handle
    }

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

    // Retry only refused IPC submissions. Once accepted, netd owns retries.
    private fun submit(nic: Int, pid: Int, call: LanCall, packet: ByteArray): Boolean {
        NetProtocol.route(packet, nic)
        if (!call.resolving) NetProtocol.putLong(packet, call.start)
        var pauses = 0
        while (!Ipc.send(pid, packet)) {
            if (pauses >= 4) return false
            Tasks.sleepTicks(1)
            pauses++
            if (Process.isStopping || Ipc.lookup(NetProtocol.name(nic)) != pid) throw IOException("Network service restarted")
        }
        call.submitted = !call.resolving
        return true
    }

    private fun lookahead(commands: List<LanCommand>, index: Int): String {
        if (index >= commands.size) return ""
        val next = commands[index]
        if (next.bound != null) return ""
        val key = next.target
        if (next.data.size > 4050 || key.indexOf('/') < 0 || !Lan.validKey(key) || key.endsWith("/")) return ""
        return key
    }

    // A cold lookup shares its deadline with the command. Probe with
    // two calls and grow only if the measured rate could drain a full window
    // with a quarter of the delivery lifetime left for jitter and retries.
    private fun nextWidth(nic: Int, width: Int, elapsed: Long, failed: Boolean): Int {
        val budget = Lan.lifetime(nic, false) * 3 / 4
        val reduced = if (width > 2) width / 2 else 2
        if (failed || elapsed < 0L || elapsed >= budget) return reduced
        if (width < Lan.RESOLVE_LIMIT && elapsed * Lan.RESOLVE_LIMIT <= budget * width) return width * 2
        return width
    }

    // Only the result list grows with the input. Active calls stay in start
    // order even when their replies arrive in a different order.
    internal fun exchangeWindow(nic: Int, commands: List<LanCommand>, results: ArrayList<Result<Unit>>): ByteArray? {
        if (busy) throw IOException("Concurrent socket request")
        val active = ArrayList<LanCall>()
        var reply: ByteArray? = null
        busy = true
        try {
            if (deferred.size >= 8) throw IOException("Drain IPC mailbox before using sockets")
            val endpoint = NetProtocol.name(nic)
            val pid = Ipc.lookup(endpoint)
            if (pid == 0) throw IOException("Network service unavailable")
            var generation = 0L
            val adaptive = commands.size > 2
            var width = if (adaptive) 2 else Lan.RESOLVE_LIMIT
            var sampleEnd = if (adaptive) width else commands.size
            var started = if (adaptive) Network.tick else 0L
            var failed = false
            while (true) {
                // Count completions, including out-of-order replies. On cable a
                // blocked service must not prevent another from making progress.
                val completed = results.size - active.size
                if (completed >= sampleEnd && sampleEnd < commands.size) {
                    val now = Network.tick
                    width = nextWidth(nic, width, now - started, failed)
                    started = now
                    failed = false
                    sampleEnd = if (commands.size - completed > width) completed + width else commands.size
                }
                // Radios share airtime with receipts. Drain each batch there,
                // but refill free wired slots as soon as a reply arrives.
                var end = if (Network.isRadio(nic)) sampleEnd else commands.size
                if (results.size < end && active.size < width) generation = Network.generation(nic)
                while (active.size < width && results.size < end) {
                    val index = results.size
                    val command = commands[index]
                    val key = command.target
                    if ((command.bound != null && command.bound.peer.nic != nic) || command.data.size > 4050 || !Lan.validKey(key) || !Lan.valid(key.substringAfter('/'))) {
                        failed = true
                        results.add(Result.failure<Unit>(IOException("Invalid LAN command")))
                        continue
                    }
                    val call = LanCall(index, command, Network.tick, generation)
                    sequence++
                    call.id = sequence
                    // Preserve batched discovery on fast senders. A first call
                    // prepared in the starting tick can carry the usual hint.
                    val first = adaptive && index == 0 && call.start == started
                    val hint = if (first || width == Lan.RESOLVE_LIMIT) lookahead(commands, index + Lan.RESOLVE_LIMIT) else ""
                    if (submit(nic, pid, call, call.initial(hint))) {
                        // Reserve the input position. Every failure replaces this
                        // result, including a daemon exit while the slot is live.
                        results.add(Result.success(Unit))
                        active.add(call)
                        // Cable can overlap the next submission with a receipt.
                        val fast = if (first) Network.tick - started else -1L
                        if (fast == 0L || (!Network.isRadio(nic) && fast == 1L)) {
                            width = Lan.RESOLVE_LIMIT
                            sampleEnd = if (width < commands.size) width else commands.size
                            if (Network.isRadio(nic)) end = sampleEnd
                        }
                    } else {
                        failed = true
                        results.add(Result.failure<Unit>(IOException("Network service busy")))
                        // Give queued replies a turn before spending another four
                        // ticks retrying a full daemon mailbox.
                        if (active.size > 0) break
                    }
                }
                if (active.size == 0) {
                    if (results.size == commands.size) break
                    // A whole batch can fail validation or IPC submission.
                    continue
                }
                val oldest = active[0]
                val elapsed = Network.tick - oldest.start
                if (elapsed < 0L) throw IOException("Network clock changed")
                val timeout = Lan.lifetime(nic, Lan.isRequest(oldest.command.kind)) + 16
                var remaining = 0
                if (elapsed >= timeout || active.size >= width || results.size == end) {
                    try {
                        // A result already in the mailbox wins even when this
                        // process did not get a turn until after its deadline.
                        remaining = Network.awaitMessage(if (elapsed >= timeout) 0 else timeout - elapsed.toInt(), pid)
                    } catch (interrupted: IOException) {
                        // An older command expiring during unload must not cancel newer ones.
                        generation = rejoin(nic, active[active.size - 1], generation, interrupted)
                        continue
                    }
                }
                if (remaining == -2) throw IOException("Network service stopped")
                if (remaining < 0) {
                    failed = true
                    results[oldest.index] = oldest.failure(IOException("Network service timeout"))
                    active.removeAt(0)
                    continue
                }
                val message = pollFrom(pid)
                if (Process.isStopping || Ipc.lookup(endpoint) != pid) throw IOException("Network service restarted")
                if (message == null) continue
                val b = message.payload()
                if (!NetProtocol.valid(b)) continue
                val id = Wire.get32(b, 3)
                var slot = 0
                while (slot < active.size && active[slot].id != id) slot++
                if (slot == active.size) continue
                val call = active[slot]
                if (!call.matches(b)) continue
                try {
                    if (call.resolving) {
                        checkedReply(b, NetProtocol.RESOLVE)
                        sequence++
                        call.id = sequence
                        val packet = call.resolved(b)
                        if (submit(nic, pid, call, packet)) continue
                        throw IOException("Network service busy")
                    }
                    reply = checkedReply(b, NetProtocol.DELIVER)
                } catch (failure: IOException) {
                    failed = true
                    results[call.index] = call.failure(failure)
                }
                active.removeAt(slot)
            }
        } catch (failure: IOException) {
            for (call in active) results[call.index] = call.failure(failure)
            while (results.size < commands.size) results.add(Result.failure<Unit>(failure))
        } finally {
            busy = false
        }
        return reply
    }

    private fun checkedReply(b: ByteArray, op: Int): ByteArray {
        val code = b[2].toInt()
        if (code == NetProtocol.ERROR) throw IOException(decodeUtf8(NetProtocol.payload(b), "netd"))
        if (code == op || ((op == NetProtocol.RECEIVE || op == NetProtocol.RESOLVE) && code == NetProtocol.TIMEOUT)) return b
        throw IOException("Invalid network reply")
    }

    // Checkpoint settlement interrupts the native wait. Rejoin the same IPC
    // operation only once per new connection, never resubmit.
    private fun rejoin(nic: Int, call: LanCall, generation: Long, interrupted: IOException): Long {
        if (Process.isStopping) throw interrupted
        val current = Network.generation(nic)
        val elapsed = Network.tick - call.start
        val lifetime = Lan.lifetime(nic, Lan.isRequest(call.command.kind))
        if (current == 0L || current == generation || elapsed < 0L || elapsed >= lifetime) throw interrupted
        return current
    }

    internal fun request(nic: Int, pid: Int, op: Int, handle: Int, port: Int, ip: Int, payload: ByteArray): ByteArray {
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
            var remaining = if (op == NetProtocol.RECEIVE || op == NetProtocol.DISCOVER) port + 64 else 128
            if (op == NetProtocol.RESOLVE && port > 0) {
                NetProtocol.putLong(request, Network.tick + ip)
                remaining = ip + 16
            }
            // A receive can spend several link ticks behind a busy link worker.
            // Count those ticks once, within the caller's original wait.
            if (op == NetProtocol.RECEIVE && port > 0) NetProtocol.putLong(request, Network.tick + port)
            // Radio setup may outlast the caller. Reuse the echo timing field for its deadline.
            if (Network.isRadio(nic) && op == NetProtocol.ECHO) NetProtocol.putLong(request, Network.tick + remaining)
            if (!Ipc.send(pid, request)) throw IOException("Network service busy")
            while (remaining > 0) {
                // The worker checks already queued mail before parking, including
                // replies that raced with submission. Do not poll before the wait.
                remaining = Network.awaitMessage(remaining, pid)
                if (remaining == -2) throw IOException("Network service stopped")
                if (remaining < 0) break
                val message = pollFrom(pid)
                if (message != null) {
                    val b = message.payload()
                    if (NetProtocol.valid(b) && Wire.get32(b, 3) == id) {
                        return checkedReply(b, op)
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

    /** Local snapshot from the same IPC reader. Never probes the network. */
    public fun stats(nic: Int = Network.defaultInterface()): NetworkStats {
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val b = request(nic, pid, NetProtocol.STATS, 0, 0, 0, ByteArray(0))
        if (b.size != NetProtocol.HEADER + NetProtocol.STATS_SIZE) throw IOException("Invalid network statistics")
        return NetworkStats(NetProtocol.payload(b))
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
