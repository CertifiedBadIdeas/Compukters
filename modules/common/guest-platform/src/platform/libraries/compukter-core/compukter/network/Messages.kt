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

/** Snapshot of one computer's public directory. Reading it never sends a packet. */
public class PeerInfo internal constructor(
    public val name: String,
    public val address: Int,
    public val services: Set<String>,
)

/** Link-local identity. MAC addresses select a peer but do not authenticate it. */
public class Peer internal constructor(
    private val sockets: Sockets,
    public val nic: Int,
    public val mac: Long,
) {
    public override fun equals(other: Any?): Boolean = other is Peer && nic == other.nic && mac == other.mac
    public override fun hashCode(): Int = (mac xor (mac ushr 32)).toInt() * 31 + nic

    internal fun client(): MessageClient = MessageClient(sockets, nic)

    private fun lookup(service: String, refresh: Boolean): LanHost {
        val key = Lan.directKey(mac, service)
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val response = sockets.request(nic, pid, NetProtocol.RESOLVE, if (refresh) 2 else 0, 0, 0, encodeUtf8(key, "LAN"))
        if (NetProtocol.longValue(response) != mac) throw IOException("Invalid LAN peer")
        return lanRecord(response)
    }

    /** Use the cached snapshot or query only this MAC. Set refresh to bypass the cache. */
    public fun info(refresh: Boolean = false): PeerInfo {
        val host = lookup("", refresh)
        val names = HashSet<String>()
        for (entry in host.services) names.add(entry.name)
        return PeerInfo(host.name, host.address, names)
    }

    /** Pin the current binding. Reopen explicitly after a service restart. */
    public fun service(name: String): RemoteService {
        require(Lan.valid(name))
        val host = lookup(name, false)
        for (entry in host.services) {
            if (entry.name == name) return RemoteService(this, name, host.address, entry.bindingId())
        }
        throw IOException("Service not found")
    }

    internal fun target(name: String): MessageTarget {
        require(Lan.valid(name))
        return MessageTarget(name, mac, nic)
    }

    public fun send(service: String, text: String) { client().send(target(service), text) }
    public fun send(service: String, bytes: ByteArray) { client().send(target(service), bytes) }
    public fun request(service: String, text: String): LanMessage = client().request(target(service), text)
    public fun request(service: String, bytes: ByteArray): LanMessage = client().request(target(service), bytes)
}

/** A single binding at its advertised address. A stale command never follows a replacement. */
public class RemoteService internal constructor(
    public val peer: Peer,
    public val name: String,
    internal val address: Int,
    internal val binding: Int,
) {
    public fun command(text: String): LanCommand = LanCommand(name, Lan.TEXT, encodeUtf8(text, "message"), bound = this)
    public fun command(bytes: ByteArray): LanCommand = LanCommand(name, Lan.BYTES, bytes.copyOf(bytes.size), bound = this)
    public fun send(text: String) { peer.client().execute(command(text)) }
    public fun send(bytes: ByteArray) { peer.client().execute(command(bytes)) }
    public fun request(text: String): LanMessage = request(encodeUtf8(text, "request"), Lan.REQUEST_TEXT)
    public fun request(bytes: ByteArray): LanMessage = request(bytes, Lan.REQUEST_BYTES)
    private fun request(data: ByteArray, kind: Int): LanMessage =
        peer.client().ask(LanCommand(name, kind, data, bound = this))

    /** Transfer this exact binding to another local process over trusted IPC. */
    public fun encode(): ByteArray {
        val data = ByteArray(17 + name.length)
        data[0] = peer.nic.toByte()
        Wire.put64(data, 1, peer.mac)
        Wire.put32(data, 9, address)
        Wire.put32(data, 13, binding)
        Lan.writeName(data, 17, name)
        return data
    }
}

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
    internal val bound: RemoteService? = null,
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
    public val sender: Peer,
    public val sourceService: RemoteService?,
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

public class MessageChannel internal constructor(private val socket: Socket, public val name: String) {
    private val client = MessageClient(socket.client, socket.nic)

    /** Advertise this open channel for independent return commands. Metadata uses 5 + name.length bytes. */
    public fun send(target: String, text: String) { sendFrom(target, null, Lan.CHANNEL_TEXT, encodeUtf8(text, "message")) }
    public fun send(target: String, bytes: ByteArray) { sendFrom(target, null, Lan.CHANNEL_BYTES, bytes) }
    public fun send(peer: Peer, service: String, text: String) {
        sendFrom(service, peer.target(service), Lan.CHANNEL_TEXT, encodeUtf8(text, "message"))
    }
    public fun send(peer: Peer, service: String, bytes: ByteArray) {
        sendFrom(service, peer.target(service), Lan.CHANNEL_BYTES, bytes)
    }

    /** Advertise this channel to the exact binding, even for the first message. */
    public fun send(target: RemoteService, text: String) {
        sendFrom(target.name, null, Lan.CHANNEL_TEXT, encodeUtf8(text, "message"), target)
    }
    public fun send(target: RemoteService, bytes: ByteArray) {
        sendFrom(target.name, null, Lan.CHANNEL_BYTES, bytes, target)
    }

    private fun sendFrom(target: String, peer: MessageTarget?, kind: Int, data: ByteArray, bound: RemoteService? = null) {
        require(data.size <= 4045 - name.length)
        val body = ByteArray(5 + name.length + data.size)
        Wire.put32(body, 0, socket.serviceHandle())
        body[4] = name.length.toByte()
        Lan.writeName(body, 5, name)
        data.copyInto(body, 5 + name.length)
        client.execute(LanCommand(target, kind, body, peer, bound))
    }

    public fun receive(ticks: Int): LanMessage? {
        require(ticks in 0..65535)
        val until = Network.tick + ticks
        var left = ticks
        while (true) {
            val d = socket.receive(left) ?: return null
            val kind = Lan.kind(d.payload)
            val sender = Peer(socket.client, socket.nic, d.peer)
            if (Lan.isRequest(kind)) {
                return LanMessage(sender, null, d.source, Lan.body(d.payload), kind == Lan.REQUEST_TEXT, socket, Wire.get32(d.payload, 4))
            }
            if (kind == Lan.TEXT || kind == Lan.BYTES || Lan.fromChannel(kind)) {
                if (Wire.get32(d.payload, 4) == socket.bindingId()) {
                    if (!Lan.fromChannel(kind)) return LanMessage(sender, null, d.source, Lan.body(d.payload), kind == Lan.TEXT, null, 0)
                    val service = Lan.readName(d.payload, 13, d.payload[12].toInt()) ?: throw IOException("Invalid return service")
                    val remote = RemoteService(sender, service, d.source, Wire.get32(d.payload, 8))
                    val bytes = ByteArray(d.payload.size - 13 - service.length)
                    d.payload.copyInto(bytes, 0, 13 + service.length, d.payload.size)
                    return LanMessage(sender, remote, d.source, bytes, kind == Lan.CHANNEL_TEXT, null, 0)
                }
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
    val ip = Wire.get32(response, 13)
    return Lan.parse(ip, NetProtocol.payload(response)) ?: throw IOException("Invalid LAN record")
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
        val direct = command.bound
        if (direct != null) {
            binding = direct.binding
            address = direct.address
            return packet(direct.peer.mac)
        }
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
        val service = key.substringAfter('/')
        for (entry in host.services) if (entry.name == service) binding = entry.bindingId()
        if (binding == 0) throw IOException("Invalid LAN service")
        address = host.address
        resolving = false
        return packet(NetProtocol.longValue(response))
    }

    private fun packet(peer: Long): ByteArray {
        val payload = ByteArray(16 + command.data.size)
        Wire.put64(payload, 0, peer)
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
        return MessageChannel(sockets.bindService(nic, 0, encodeUtf8(service, "service")), service)
    }

    /**
     * Collect distinct peers for up to [timeout] link ticks (1..65535). Names may repeat.
     * A snapshot collected for at least this long can be reused for 60 ticks.
     */
    public fun discover(timeout: Int = 20): List<Peer> {
        require(timeout in 1..65535)
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val response = sockets.request(nic, pid, NetProtocol.DISCOVER, 0, timeout, 0, ByteArray(0))
        val hosts = ArrayList<Peer>()
        var pos = NetProtocol.HEADER
        while (pos < response.size) {
            if (pos + 8 > response.size) throw IOException("Invalid LAN directory")
            hosts.add(Peer(sockets, nic, Wire.get64(response, pos)))
            pos += 8
        }
        return hosts
    }

    /** Resolve a hostname and cache its complete directory on this link. */
    public fun resolve(name: String): Peer {
        require(Lan.valid(name))
        val response = resolve(Ipc.lookup(NetProtocol.name(nic)), name + "/")
        if (lanRecord(response).name != name) throw IOException("Invalid LAN host")
        return Peer(sockets, nic, NetProtocol.longValue(response))
    }

    /** Restore a binding received from a trusted local process on this interface. */
    public fun decodeService(data: ByteArray): RemoteService {
        require(data.size in 18..49 && data[0].toInt() == nic)
        val name = Lan.readName(data, 17, data.size - 17) ?: throw IOException("Invalid LAN service")
        val token = Wire.get32(data, 13)
        require(token > 0)
        return RemoteService(Peer(sockets, nic, Wire.get64(data, 1)), name, Wire.get32(data, 9), token)
    }

    private fun resolve(pid: Int, key: String): ByteArray =
        sockets.request(nic, pid, NetProtocol.RESOLVE, 0, 0, 0, encodeUtf8(key, "LAN"))

    /** Use a cached match or the first reply offering this service. The target retains its MAC on this interface. */
    public fun resolveService(target: String): MessageTarget {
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
        return ask(LanCommand(target, kind, data, peer))
    }

    internal fun ask(command: LanCommand): LanMessage {
        val response = execute(command)
        val reply = Wire.get16(response, 11)
        if (!Lan.isReply(reply)) throw IOException("Missing application reply")
        if (response.size < NetProtocol.HEADER + 8) throw IOException("Missing reply address")
        val sender = Peer(sockets, nic, Wire.get64(response, NetProtocol.HEADER))
        val data = ByteArray(response.size - NetProtocol.HEADER - 8)
        response.copyInto(data, 0, NetProtocol.HEADER + 8, response.size)
        return LanMessage(sender, null, Wire.get32(response, 13), data, reply == Lan.REPLY_TEXT, null, 0)
    }

    private fun deliver(target: String, kind: Int, data: ByteArray, peer: MessageTarget? = null): ByteArray {
        return execute(LanCommand(target, kind, data, peer))
    }

    internal fun execute(command: LanCommand): ByteArray {
        val peer = command.remembered
        val target = command.target
        require(peer == null || peer.nic == nic)
        val name = target.substringAfter('/')
        require(command.data.size <= 4050 && Lan.valid(name))
        require(Lan.validKey(target))
        val results = ArrayList<Result<Unit>>()
        val reply = sockets.exchangeWindow(nic, listOf(command), results)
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
    public fun resolve(name: String): Peer = client().resolve(name)
    public fun resolveService(target: String): MessageTarget = client().resolveService(target)
    public fun awaitContact(target: MessageTarget, timeout: Int, interval: Int = 4): Boolean =
        client(target).awaitContact(target, timeout, interval)
    public fun send(target: MessageTarget, text: String) { client(target).send(target, text) }
    public fun send(target: MessageTarget, bytes: ByteArray) { client(target).send(target, bytes) }
    public fun request(target: MessageTarget, text: String): LanMessage = client(target).request(target, text)
    public fun request(target: MessageTarget, bytes: ByteArray): LanMessage = client(target).request(target, bytes)
    public fun resolveHost(name: String): Int = client().resolveHost(name)
    /** Collect distinct peers in one scan. Multiple computers can share a name. */
    public fun discover(timeout: Int = 20): List<Peer> = client().discover(timeout)
    public fun ping(name: String): Long = client().ping(name)
    public fun ping(address: Int): Long = client().ping(address)

    public fun name(): String {
        val path = Path("/etc/hostname")
        if (FileSystem.statOrNull(path) != null) {
            val value = FileSystem.readText(path, 64).trim()
            if (Lan.valid(value)) return value
        }
        // The default hostname must not depend on which cable is plugged in.
        val mask = Network.installedMask
        for (nic in 0..8) {
            if (mask and (1 shl nic) != 0) return "pc-" + (Network.mac(nic) and 4294967295L)
        }
        throw IOException("No network interface")
    }

    public fun setName(name: String) {
        require(Lan.valid(name))
        FileSystem.writeText(Path("/etc/hostname"), name + "\n")
        val pid = Ipc.lookup(NetProtocol.name(0))
        if (pid <= 0) return
        val mask = Network.installedMask
        for (nic in 0..8) {
            if (mask and (1 shl nic) == 0) continue
            val request = NetProtocol.packet(NetProtocol.RENAMED, 0, 0, 0, 0, ByteArray(0))
            NetProtocol.route(request, nic)
            Ipc.send(pid, request)
        }
    }
}
