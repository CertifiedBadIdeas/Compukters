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

import compukter.filesystem.FileSystem
import compukter.filesystem.Path
import compukter.filesystem.decodeUtf8
import compukter.filesystem.encodeUtf8
import compukter.io.IOException
import compukter.process.Ipc

public class LanService internal constructor(public val name: String, public val port: Int, private val token: Int) {
    internal fun bindingId(): Int = token
}

public class LanHost internal constructor(
    public val name: String,
    public val address: Int,
    public val services: List<LanService>,
)

/**
 * A service on one remembered LAN interface. Reusable across changes of IP,
 * hostname and service binding. A MAC address does not authenticate a peer.
 */
public class MessageTarget internal constructor(
    public val service: String,
    internal val peer: Long,
    internal val nic: Int,
) {
    internal val key = Lan.directKey(peer, service)
}

/** One addressed command for [Messages.sendAll]. Binary data is copied on creation. */
public class LanCommand internal constructor(
    public val target: String,
    internal val kind: Int,
    internal val data: ByteArray,
    internal val remembered: MessageTarget? = null,
) {
    internal val key: String get() = remembered?.key ?: target

    public companion object {
        public fun text(target: String, text: String): LanCommand =
            LanCommand(target, Lan.TEXT, encodeUtf8(text, "message"))

        public fun bytes(target: String, bytes: ByteArray): LanCommand =
            LanCommand(target, Lan.BYTES, bytes.copyOf(bytes.size))
    }
}

public class LanMessage internal constructor(
    public val source: Int,
    public val bytes: ByteArray,
    public val isText: Boolean,
    private val channel: Socket?,
    private val ticket: Int,
) {
    public val isRequest: Boolean get() = channel != null

    /** Commit one application reply to the local daemon while the channel is open. */
    public fun reply(text: String) { respond(Lan.REPLY_TEXT, encodeUtf8(text, "reply")) }
    public fun reply(bytes: ByteArray) { respond(Lan.REPLY_BYTES, bytes) }

    private fun respond(kind: Int, data: ByteArray) {
        val socket = channel ?: throw IOException("Not a request")
        require(data.size <= 4050)
        socket.reply(ticket, kind, data)
    }

    public fun text(): String {
        if (!isText) throw IOException("Binary message")
        return decodeUtf8(bytes, "message")
    }
}

public class MessageChannel internal constructor(private val socket: Socket) {
    public fun receive(ticks: Int): LanMessage? {
        require(ticks in 0..65535)
        val until = Network.tick + ticks
        var left = ticks
        while (true) {
            val d = socket.receive(left) ?: return null
            val kind = Lan.kind(d.payload)
            if ((kind == Lan.TEXT || kind == Lan.BYTES) && Wire.get32(d.payload, 4) == socket.bindingId()) {
                return LanMessage(d.source, Lan.body(d.payload), kind == Lan.TEXT, null, 0)
            }
            if (Lan.isRequest(kind)) {
                return LanMessage(d.source, Lan.body(d.payload), kind == Lan.REQUEST_TEXT, socket, Wire.get32(d.payload, 4))
            }
            left = (until - Network.tick).toInt()
            if (left <= 0) return null
        }
    }

    public fun receive(): LanMessage {
        while (true) {
            val message = receive(65535)
            if (message != null) return message
        }
    }

    public fun close() { socket.close() }
}

private fun lanRecord(response: ByteArray): LanHost {
    val row = decodeUtf8(NetProtocol.payload(response), "LAN")
    val ip = row.substringBefore(' ').toIntOrNull() ?: throw IOException("Invalid LAN address")
    return Lan.parse(ip, row.substringAfter(' ')) ?: throw IOException("Invalid LAN record")
}

// A slot retains the command's original clock and link through both phases of
// an oversized send. Each phase gets a fresh IPC ID so late replies cannot match.
internal class LanCall(val index: Int, val command: LanCommand, val start: Long, val generation: Long) {
    var id = 0
    var resolving = false
    var submitted = false
    private var binding = 0
    private var address = 0

    fun initial(hint: String): ByteArray {
        val key = command.key
        if (key.length + command.data.size > NetProtocol.NAMED_LIMIT) {
            resolving = true
            return NetProtocol.packet(NetProtocol.RESOLVE, id, 0, 0, 0, encodeUtf8(key, "LAN"))
        }
        // The optional lookahead must never push a command into a second IPC exchange.
        val extra = if (key.length + command.data.size + hint.length <= NetProtocol.NAMED_LIMIT) hint.length else 0
        val payload = ByteArray(8 + key.length + extra + command.data.size)
        Wire.put64(payload, 0, generation)
        for (i in 0 until key.length) payload[8 + i] = key[i].code.toByte()
        for (i in 0 until extra) payload[8 + key.length + i] = hint[i].code.toByte()
        command.data.copyInto(payload, 8 + key.length + extra)
        val lengths = key.length or (extra shl 8)
        return NetProtocol.packet(NetProtocol.DISPATCH, id, lengths, command.kind, 0, payload)
    }

    fun resolved(response: ByteArray): ByteArray {
        val key = command.key
        val host = lanRecord(response)
        val target = command.remembered
        if (target != null) {
            if (NetProtocol.longValue(response) != target.peer) throw IOException("Invalid LAN peer")
        } else if (key.indexOf('/') >= 0 && key.substringBefore('/') != host.name) throw IOException("Invalid LAN host")
        if (host.services.size != 1 || host.services[0].name != key.substringAfter('/')) throw IOException("Invalid LAN service")
        binding = host.services[0].bindingId()
        address = host.address
        resolving = false
        val payload = ByteArray(16 + command.data.size)
        Wire.put64(payload, 0, NetProtocol.longValue(response))
        Wire.put64(payload, 8, generation)
        command.data.copyInto(payload, 16)
        return NetProtocol.packet(NetProtocol.DELIVER, id, binding, command.kind, address, payload)
    }

    fun matches(b: ByteArray): Boolean {
        val code = b[2].toInt()
        val handle = Wire.get32(b, 7)
        if (code == NetProtocol.ERROR && handle == 0) {
            // The daemon rejected this operation before admitting a delivery.
            submitted = false
            return true
        }
        if (resolving) return code == NetProtocol.RESOLVE
        if (code != NetProtocol.DELIVER && code != NetProtocol.ERROR) return false
        if (NetProtocol.longValue(b) != start || handle <= 0) return false
        return binding == 0 || (handle == binding && Wire.get32(b, 13) == address)
    }

    fun failure(cause: IOException): Result<Unit> {
        if (!submitted) return Result.failure<Unit>(cause)
        val prefix = if (Lan.isRequest(command.kind)) "Request outcome unknown: " else "Message delivery unknown: "
        return Result.failure<Unit>(IOException(prefix + cause.message))
    }
}

/** Share the same Sockets reader with other IPC consumers in the process. */
public class MessageClient(private val sockets: Sockets, private val nic: Int) {
    public fun open(service: String): MessageChannel {
        require(Lan.valid(service))
        return MessageChannel(sockets.bindService(nic, 0, encodeUtf8(service, "service")))
    }

    /**
     * Collect distinct peers for up to [timeout] link ticks (1..65535). Names may repeat.
     * A snapshot collected for at least this long can be reused for 60 ticks.
     */
    public fun discover(timeout: Int = 20): List<LanHost> {
        require(timeout in 1..65535)
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val response = sockets.request(nic, pid, NetProtocol.DISCOVER, 0, timeout, 0, ByteArray(0))
        val hosts = ArrayList<LanHost>()
        for (row in decodeUtf8(NetProtocol.payload(response), "LAN").split('\n')) {
            if (row.isEmpty()) continue
            val address = row.substringBefore(' ').toInt()
            val host = Lan.parse(address, row.substringAfter(' ')) ?: throw IOException("Invalid LAN directory")
            hosts.add(host)
        }
        return hosts
    }

    private fun resolve(pid: Int, key: String): ByteArray =
        sockets.request(nic, pid, NetProtocol.RESOLVE, 0, 0, 0, encodeUtf8(key, "LAN"))

    /** Use a cached match or the first reply offering this service. The target retains its MAC on this interface. */
    public fun resolve(target: String): MessageTarget {
        require(Lan.validKey(target) && !target.endsWith("/"))
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val response = sockets.request(nic, pid, NetProtocol.RESOLVE, 1, 0, 0, encodeUtf8(target, "LAN"))
        val host = lanRecord(response)
        val service = target.substringAfter('/')
        if (host.services.size != 1 || host.services[0].name != service) throw IOException("Invalid LAN service")
        return MessageTarget(service, NetProtocol.longValue(response), nic)
    }

    /**
     * Wait for a fresh reply from this peer, even on a cache hit. Returns false on
     * timeout. Only service probes repeat, at most once per [interval] link ticks.
     * Link and daemon failures throw IOException.
     */
    public fun awaitContact(target: MessageTarget, timeout: Int, interval: Int = 4): Boolean {
        require(target.nic == nic && timeout in 1..65535 && interval in 2..65535)
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val response = sockets.request(nic, pid, NetProtocol.RESOLVE, 0, interval, timeout, encodeUtf8(target.key, "LAN"))
        return response[2].toInt() != NetProtocol.TIMEOUT
    }

    /** Use a cached address or the first computer to answer to this name. */
    public fun resolveHost(name: String): Int {
        require(Lan.valid(name))
        return lanRecord(resolve(Ipc.lookup(NetProtocol.name(nic)), name + "/")).address
    }

    public fun probe(name: String): Long = probe(resolveHost(name))

    public fun ping(name: String): Long = ping(resolveHost(name))

    public fun ping(address: Int): Long {
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val response = sockets.request(nic, pid, NetProtocol.ECHO, 0, 0, address, ByteArray(0))
        return NetProtocol.longValue(response)
    }

    /** Round trip to a live netd, in link ticks. */
    public fun probe(address: Int): Long {
        require(address != 0 && address != -1)
        val socket = sockets.bind(nic, 0)
        try {
            val start = Network.tick
            val id = start.toInt() xor socket.bindingId()
            socket.send(address, Lan.PORT, Lan.frame(Lan.PING, id, ByteArray(0)))
            while (true) {
                val left = start + 80 - Network.tick
                if (left <= 0L) throw IOException("Ping timeout")
                val d = socket.receive(left.toInt()) ?: throw IOException("Ping timeout")
                if (d.source == address && d.port == Lan.PORT && d.payload.size == 8 &&
                    Lan.kind(d.payload) == Lan.PONG && Wire.get32(d.payload, 4) == id) return Network.tick - start
            }
        } finally {
            socket.close()
        }
    }

    /**
     * Wait for queue admission for up to 256 link ticks on radio or 128 on cable.
     * An unconfirmed command may already have run.
     */
    public fun send(target: String, text: String) { deliver(target, Lan.TEXT, encodeUtf8(text, "message")) }
    public fun send(target: String, bytes: ByteArray) { deliver(target, Lan.BYTES, bytes) }

    /** Send only to the remembered peer. Success confirms remote queue admission. */
    public fun send(target: MessageTarget, text: String) { deliver(target.service, Lan.TEXT, encodeUtf8(text, "message"), target) }
    public fun send(target: MessageTarget, bytes: ByteArray) { deliver(target.service, Lan.BYTES, bytes, target) }

    /**
     * Keep up to eight commands in flight, adapting to confirmation times.
     * Wired links refill available slots immediately. Radio waits for each
     * batch to finish before sending the next one.
     * Results are in input order. Delivery order is unspecified. Each success
     * confirms admission to the remote queue, before application processing.
     * An unknown delivery may already have run. Repeated entries are distinct commands.
     */
    public fun sendAll(commands: List<LanCommand>): List<Result<Unit>> {
        val results = ArrayList<Result<Unit>>()
        if (commands.size > 0) sockets.exchangeWindow(nic, commands, results)
        return results
    }

    /** Wait for an explicit application reply within the original 128-link-tick window. */
    public fun request(target: String, text: String): LanMessage =
        ask(target, Lan.REQUEST_TEXT, encodeUtf8(text, "request"))

    public fun request(target: String, bytes: ByteArray): LanMessage = ask(target, Lan.REQUEST_BYTES, bytes)

    /** Request a reply from the remembered peer within the original delivery window. */
    public fun request(target: MessageTarget, text: String): LanMessage =
        ask(target.service, Lan.REQUEST_TEXT, encodeUtf8(text, "request"), target)

    public fun request(target: MessageTarget, bytes: ByteArray): LanMessage =
        ask(target.service, Lan.REQUEST_BYTES, bytes, target)

    private fun ask(target: String, kind: Int, data: ByteArray, peer: MessageTarget? = null): LanMessage {
        val response = deliver(target, kind, data, peer)
        val reply = Wire.get16(response, 11)
        if (!Lan.isReply(reply)) throw IOException("Missing application reply")
        return LanMessage(Wire.get32(response, 13), NetProtocol.payload(response), reply == Lan.REPLY_TEXT, null, 0)
    }

    private fun deliver(target: String, kind: Int, data: ByteArray, peer: MessageTarget? = null): ByteArray {
        require(peer == null || peer.nic == nic)
        val name = target.substringAfter('/')
        require(data.size <= 4050 && Lan.valid(name))
        require(Lan.validKey(target))
        val results = ArrayList<Result<Unit>>()
        val reply = sockets.exchangeWindow(nic, listOf(LanCommand(target, kind, data, peer)), results)
        results[0].getOrThrow()
        return reply ?: throw IOException("Missing network reply")
    }
}

/**
 * Simple LAN programs use the default interface. Names select a cached match or the first
 * matching reply. Use [resolve] to keep addressing the same peer on the original interface.
 */
public object Messages {
    private fun client(): MessageClient = MessageClient(Sockets(), Network.defaultInterface())
    private fun client(target: MessageTarget): MessageClient = MessageClient(Sockets(), target.nic)
    public fun open(service: String): MessageChannel = client().open(service)
    /**
     * Wait for queue admission for up to 256 link ticks on radio or 128 on cable.
     * An unconfirmed command may already have run.
     */
    public fun send(target: String, text: String) { client().send(target, text) }
    public fun send(target: String, bytes: ByteArray) { client().send(target, bytes) }
    /**
     * Send addressed commands with up to eight in flight. Success confirms remote queue admission.
     * Results match input order. An unconfirmed command may already have run.
     * Programs using other IPC should share a [Sockets] reader via [MessageClient].
     *
     * ```kotlin
     * val jobs = listOf(LanCommand.text("miner-1/jobs", "north"), LanCommand.text("miner-2/jobs", "south"))
     * val results = Messages.sendAll(jobs)
     * for (i in 0 until jobs.size) if (results[i].isFailure) println(jobs[i].target)
     * ```
     */
    public fun sendAll(commands: List<LanCommand>): List<Result<Unit>> = client().sendAll(commands)

    /** Return the handler's reply. A timeout does not cancel the original request. */
    public fun request(target: String, text: String): LanMessage = client().request(target, text)
    public fun request(target: String, bytes: ByteArray): LanMessage = client().request(target, bytes)
    public fun resolve(target: String): MessageTarget = client().resolve(target)
    public fun awaitContact(target: MessageTarget, timeout: Int, interval: Int = 4): Boolean =
        client(target).awaitContact(target, timeout, interval)
    public fun send(target: MessageTarget, text: String) { client(target).send(target, text) }
    public fun send(target: MessageTarget, bytes: ByteArray) { client(target).send(target, bytes) }
    public fun request(target: MessageTarget, text: String): LanMessage = client(target).request(target, text)
    public fun request(target: MessageTarget, bytes: ByteArray): LanMessage = client(target).request(target, bytes)
    public fun resolveHost(name: String): Int = client().resolveHost(name)
    /** Collect distinct peers in one scan. Multiple computers can share a name. */
    public fun discover(timeout: Int = 20): List<LanHost> = client().discover(timeout)
    public fun ping(name: String): Long = client().ping(name)
    public fun ping(address: Int): Long = client().ping(address)

    public fun name(): String {
        val path = Path("/etc/hostname")
        if (FileSystem.statOrNull(path) != null) {
            val value = FileSystem.readText(path, 64).trim()
            if (Lan.valid(value)) return value
        }
        // Only attached ports expose a MAC. Both ports share the low 32 bits.
        val nic = if (Network.generation(0) == 0L && Network.generation(1) != 0L) 1 else 0
        return "pc-" + (Network.mac(nic) and 4294967295L)
    }

    public fun setName(name: String) {
        require(Lan.valid(name))
        FileSystem.writeText(Path("/etc/hostname"), name + "\n")
        for (nic in 0..2) {
            val pid = Ipc.lookup(NetProtocol.name(nic))
            if (pid > 0) {
                val request = NetProtocol.packet(NetProtocol.RENAMED, 0, 0, 0, 0, ByteArray(0))
                NetProtocol.route(request, nic)
                Ipc.send(pid, request)
            }
        }
    }
}
