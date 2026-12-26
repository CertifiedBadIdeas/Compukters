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

/** One addressed command for [Messages.sendAll]. Binary data is copied on creation. */
public class LanCommand internal constructor(
    public val target: String,
    internal val kind: Int,
    internal val data: ByteArray,
) {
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

// A delivery window can mix named commands and previously resolved destinations.
// Slots stay in input order even if netd answers them out of order.
internal class LanCall(val op: Int, val binding: Int, val kind: Int, val address: Int, val payload: ByteArray) {
    var response: ByteArray? = null
    var failure: IOException? = null
    var deliverySubmitted = false

    fun error(): IOException? {
        val cause = failure ?: return null
        if (!deliverySubmitted) return cause
        val prefix = if (Lan.isRequest(kind)) "Request outcome unknown: " else "Message delivery unknown: "
        return IOException(prefix + cause.message)
    }
}

/** Share the same Sockets reader with other IPC consumers in the process. */
public class MessageClient(private val sockets: Sockets, private val nic: Int) {
    public fun open(service: String): MessageChannel {
        require(Lan.valid(service))
        return MessageChannel(sockets.bindService(nic, 0, encodeUtf8(service, "service")))
    }

    public fun discover(): List<LanHost> {
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val response = sockets.request(nic, pid, NetProtocol.DISCOVER, 0, 0, 0, ByteArray(0))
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

    private fun record(response: ByteArray): LanHost {
        val row = decodeUtf8(NetProtocol.payload(response), "LAN")
        val ip = row.substringBefore(' ').toIntOrNull() ?: throw IOException("Invalid LAN address")
        return Lan.parse(ip, row.substringAfter(' ')) ?: throw IOException("Invalid LAN record")
    }

    /** Resolve a single computer on this interface, without enumerating the LAN. */
    public fun resolveHost(name: String): Int {
        require(Lan.valid(name))
        return record(resolve(Ipc.lookup(NetProtocol.name(nic)), name + "/")).address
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

    /** Wait for queue admission. An unconfirmed command may already have run. */
    public fun send(target: String, text: String) { deliver(target, Lan.TEXT, encodeUtf8(text, "message")) }
    public fun send(target: String, bytes: ByteArray) { deliver(target, Lan.BYTES, bytes) }

    /**
     * Resolve and send up to eight commands at a time through this IPC reader.
     * Results are in input order. Delivery order is unspecified. Each success
     * confirms admission to the remote queue, before application processing.
     * An unknown delivery may already have run. Repeated entries are distinct commands.
     */
    public fun sendAll(commands: List<LanCommand>): List<Result<Unit>> {
        val results = ArrayList<Result<Unit>>()
        var offset = 0
        while (offset < commands.size) {
            val window = ArrayList<LanCommand>()
            while (window.size < Lan.RESOLVE_LIMIT && offset < commands.size) {
                window.add(commands[offset])
                offset++
            }
            for (call in dispatch(window)) {
                val failure = call.error()
                if (failure == null) results.add(Result.success(Unit))
                else results.add(Result.failure<Unit>(failure))
            }
        }
        return results
    }

    private fun dispatch(commands: List<LanCommand>): List<LanCall> {
        val start = Network.tick
        val pid = Ipc.lookup(NetProtocol.name(nic))
        val generation = Network.generation(nic)
        val calls = ArrayList<LanCall>()
        var split = false
        for (command in commands) {
            val key = command.target
            if (command.data.size > 4050 || !Lan.validKey(key) || !Lan.valid(key.substringAfter('/'))) {
                val invalid = LanCall(NetProtocol.DISPATCH, 0, 0, 0, ByteArray(0))
                invalid.failure = IOException("Invalid LAN command")
                calls.add(invalid)
            } else if (key.length + command.data.size > NetProtocol.NAMED_LIMIT) {
                // Only this entry needs two IPC exchanges to fit the mailbox.
                calls.add(LanCall(NetProtocol.RESOLVE, 0, 0, 0, encodeUtf8(key, "LAN")))
                split = true
            } else {
                val payload = ByteArray(8 + key.length + command.data.size)
                Wire.put64(payload, 0, generation)
                for (i in 0 until key.length) payload[8 + i] = key[i].code.toByte()
                command.data.copyInto(payload, 8 + key.length)
                calls.add(LanCall(NetProtocol.DISPATCH, key.length, command.kind, 0, payload))
            }
        }
        if (split) {
            // Resolve the oversized entries first. A lost receipt for a short
            // command must not hold back the larger ones until their deadline.
            val lookups = ArrayList<LanCall>()
            for (call in calls) if (call.op == NetProtocol.RESOLVE) lookups.add(call)
            sockets.exchangeWindow(nic, pid, start, generation, lookups, true)
            for (i in 0 until calls.size) {
                val call = calls[i]
                if (call.op != NetProtocol.RESOLVE) continue
                val resolved = call.response ?: continue
                val command = commands[i]
                try {
                    calls[i] = delivery(command.target, command.kind, command.data, generation, resolved)
                } catch (failure: IOException) {
                    call.failure = failure
                }
            }
        }
        sockets.exchangeWindow(nic, pid, start, generation, calls, false)
        return calls
    }

    /** Wait for an explicit application reply within the original 128-link-tick window. */
    public fun request(target: String, text: String): LanMessage =
        ask(target, Lan.REQUEST_TEXT, encodeUtf8(text, "request"))

    public fun request(target: String, bytes: ByteArray): LanMessage = ask(target, Lan.REQUEST_BYTES, bytes)

    private fun ask(target: String, kind: Int, data: ByteArray): LanMessage {
        val response = deliver(target, kind, data)
        val reply = Wire.get16(response, 11)
        if (!Lan.isReply(reply)) throw IOException("Missing application reply")
        return LanMessage(Wire.get32(response, 13), NetProtocol.payload(response), reply == Lan.REPLY_TEXT, null, 0)
    }

    private fun deliver(target: String, kind: Int, data: ByteArray): ByteArray {
        val name = target.substringAfter('/')
        require(data.size <= 4050 && Lan.valid(name))
        require(Lan.validKey(target))
        val call = dispatch(listOf(LanCommand(target, kind, data)))[0]
        val failure = call.error()
        if (failure != null) throw failure
        return call.response ?: throw IOException("Missing network reply")
    }

    private fun delivery(target: String, kind: Int, data: ByteArray, generation: Long, response: ByteArray): LanCall {
        val name = target.substringAfter('/')
        val host = record(response)
        if (target.indexOf('/') >= 0 && target.substringBefore('/') != host.name) throw IOException("Invalid LAN host")
        if (host.services.size != 1 || host.services[0].name != name) throw IOException("Invalid LAN service")
        // Preserve the resolved link peer as well as its IP and service incarnation.
        val payload = ByteArray(16 + data.size)
        Wire.put64(payload, 0, NetProtocol.longValue(response))
        Wire.put64(payload, 8, generation)
        data.copyInto(payload, 16)
        return LanCall(NetProtocol.DELIVER, host.services[0].bindingId(), kind, host.address, payload)
    }
}

/** Simple programs using only LAN messages can use the primary cable directly. */
public object Messages {
    private fun client(): MessageClient = MessageClient(Sockets(), Network.defaultInterface())
    public fun open(service: String): MessageChannel = client().open(service)
    /** Wait for queue admission. An unconfirmed command may already have run. */
    public fun send(target: String, text: String) { client().send(target, text) }
    public fun send(target: String, bytes: ByteArray) { client().send(target, bytes) }
    /**
     * Send addressed commands in bounded groups. Success confirms remote queue admission.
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
    public fun resolveHost(name: String): Int = client().resolveHost(name)
    public fun discover(): List<LanHost> = client().discover()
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
