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
import compukter.process.Process

private class Delivery(
    val pid: Int,
    val request: Int,
    val peer: Long,
    val ip: Int,
    val token: Int,
    val sequence: Int,
    val start: Long,
    val packet: ByteArray,
) {
    var due = start
    var sent = false
    var probing = false

    fun probe(generation: Long): ByteArray {
        val body = ByteArray(24)
        Lan.header(body, Lan.RESUME, token)
        Wire.put32(body, 8, sequence)
        Wire.put32(body, 12, start.toInt())
        Wire.put64(body, 16, generation)
        return body
    }

    fun answer(accepted: Boolean) {
        val op = if (accepted) NetProtocol.DELIVER else NetProtocol.ERROR
        val data = if (accepted) ByteArray(0) else encodeUtf8("No receipt", "LAN")
        val response = NetProtocol.packet(op, request, token, 0, ip, data)
        NetProtocol.putLong(response, start)
        Ipc.send(pid, response)
    }
}

private class Receipt(
    private val peer: Long,
    private val ip: Int,
    private val token: Int,
    private val sequence: Int,
    private val start: Int,
) {
    fun expired(now: Int): Boolean = now - start >= Lan.LIFETIME

    fun matches(p: Ipv4Packet, target: Int, id: Int, stamp: Int): Boolean =
        peer == p.peer && ip == p.source && token == target && sequence == id && start == stamp
}

/**
 * Link-local IPv4 protocol 253. CM/version/kind, binding, operation and low 32 bits
 * of the original link tick occupy 16 bytes, leaving 4050 for the application.
 * Both endpoints use the same fleet clock. A new connection must prove continuity before replay.
 */
internal class ReliableMessages(private val net: IpStack, private val clients: List<Binding>) {
    private val outgoing = ArrayList<Delivery>()
    private val receipts = ArrayList<Receipt>()
    private val generation = Network.generation(net.nic)
    private val epoch = (generation xor (generation ushr 32)).toInt() xor (Process.pid * 65537)
    private var sequence = epoch
    private var bytes = 0

    fun token(handle: Int): Int = ((epoch + handle) and 1073741823) + 1

    // A checkpoint preserves the Guest heap but the native port is new. Only
    // the original peer can confirm admission or authorize retry on this link.
    fun resume(old: ReliableMessages) {
        val now = Network.tick
        for (d in old.outgoing) {
            if (net.mac != old.net.mac || net.address != old.net.address ||
                now < d.start || now >= d.start + Lan.LIFETIME) {
                d.answer(false)
            } else {
                d.probing = true
                d.due = now
                outgoing.add(d)
                bytes += d.packet.size
            }
        }
        old.outgoing.clear()
        old.bytes = 0
    }

    fun submit(pid: Int, request: Int, b: ByteArray) {
        val start = NetProtocol.longValue(b)
        val now = Network.tick
        if (start > now || now - start >= Lan.LIFETIME) throw IOException("Expired message")
        val target = Wire.get32(b, 7)
        val kind = Wire.get16(b, 11)
        val ip = Wire.get32(b, 13)
        if (b.size < NetProtocol.HEADER + 16 || target <= 0 || (kind != Lan.TEXT && kind != Lan.BYTES) ||
            !net.onLink(ip) || ip == net.address || ip == 0 || ip == -1) throw IOException("Invalid message")
        if (Wire.get64(b, NetProtocol.HEADER + 8) != generation) throw IOException("Link changed")
        val size = b.size - NetProtocol.HEADER
        if (outgoing.size >= 32 || bytes + size + 20 > 49152) throw IOException("Message queue full")
        val peer = Wire.get64(b, NetProtocol.HEADER)
        val body = NetProtocol.payload(b)
        sequence++
        Lan.header(body, kind, target)
        Wire.put32(body, 8, sequence)
        Wire.put32(body, 12, start.toInt())
        val packet = Ipv4.encode(net.address, ip, 253, 1, body)
        outgoing.add(Delivery(pid, request, peer, ip, target, sequence, start, packet))
        bytes += packet.size
    }

    private fun remove(i: Int) {
        val d: Delivery = outgoing.removeAt(i)
        bytes -= d.packet.size
    }

    fun nextDeadline(other: Long): Long {
        var next = other
        for (d in outgoing) if (next < 0L || d.due < next) next = d.due
        return next
    }

    fun progress() {
        var i = 0
        while (i < outgoing.size) {
            val d: Delivery = outgoing[i]
            val now = Network.tick
            if (Process.status(d.pid) != -1) {
                remove(i)
            } else if (now < d.start || now >= d.start + Lan.LIFETIME) {
                d.answer(false)
                remove(i)
            } else if (now < d.due) {
                i++
            } else {
                // Yield to inbound frames and IPC between transmissions.
                val retry = now + 12L + (d.sequence and 7)
                val end = d.start + Lan.LIFETIME
                d.due = if (retry < end) retry else end
                net.checkLink()
                try {
                    if (d.probing) {
                        Network.unicast(net.nic, d.peer, Ipv4.encode(net.address, d.ip, 253, 1, d.probe(generation)))
                    } else {
                        // A checkpoint can interrupt the write after transmission.
                        // A matching receipt is valid even without a local completion.
                        d.sent = true
                        Network.unicast(net.nic, d.peer, d.packet)
                    }
                } catch (failure: IOException) {
                    // A transient send failure uses the same bounded retry window.
                } catch (interrupted: IllegalStateException) {
                    // Hibernation settles a blocked native write as unavailable.
                    // Finish the worker turn so the coordinator can rebind this link.
                    if (Network.generation(net.nic) == generation) throw interrupted
                }
                outgoing.removeAt(i)
                outgoing.add(d)
                return
            }
        }
    }

    private fun admitted(p: Ipv4Packet, token: Int, id: Int, stamp: Int): Boolean {
        val now = Network.tick.toInt()
        var i = 0
        while (i < receipts.size) {
            val receipt = receipts[i]
            if (receipt.expired(now)) receipts.removeAt(i)
            else if (receipt.matches(p, token, id, stamp)) return true
            else i++
        }
        return false
    }

    private fun admit(p: Ipv4Packet, kind: Int, token: Int, id: Int, stamp: Int): Boolean {
        // Never evict a live receipt. A full inbox or replay table withholds
        // acceptance, allowing another attempt within the same lifetime.
        if (receipts.size >= 128) return false
        for (c in clients) {
            if (c.service.isEmpty() || token(c.handle) != token) continue
            val data = ByteArray(p.payload.size - 16)
            p.payload.copyInto(data, 0, 16, p.payload.size)
            val payload = Lan.frame(kind, Lan.token(Process.pid, c.handle), data)
            if (!c.socket.enqueue(Datagram(p.source, Lan.PORT, payload, p.peer))) return false
            receipts.add(Receipt(p.peer, p.source, token, id, stamp))
            return true
        }
        return false
    }

    fun receive() {
        val p = net.message ?: return
        net.message = null
        val b = p.payload
        if (b.size < 16 || p.ttl != 1 || !net.onLink(p.source) || p.source == 0 || p.source == -1 || p.source == net.address) return
        val kind = Lan.kind(b)
        val token = Wire.get32(b, 4)
        val id = Wire.get32(b, 8)
        val stamp = Wire.get32(b, 12)
        val age = Network.tick.toInt() - stamp
        if (age < 0 || age >= Lan.LIFETIME) return
        if ((kind == Lan.ACCEPTED && b.size == 16) || (kind == Lan.RETRY && b.size == 24)) {
            for (i in 0 until outgoing.size) {
                val d: Delivery = outgoing[i]
                if (d.peer != p.peer || d.ip != p.source || d.token != token ||
                    d.sequence != id || d.start.toInt() != stamp) continue
                if (kind == Lan.ACCEPTED && d.sent) {
                    remove(i)
                    d.answer(true)
                } else if (kind == Lan.RETRY && d.probing && Wire.get64(b, 16) == generation) {
                    d.probing = false
                    d.due = Network.tick
                }
                return
            }
            return
        }
        val probe = kind == Lan.RESUME && b.size == 24
        if (!probe && kind != Lan.TEXT && kind != Lan.BYTES) return
        if (admitted(p, token, id, stamp)) {
            respond(p, Lan.ACCEPTED, 16)
        } else if (probe) {
            // A probe never queues data. A replacement service cannot authorize
            // this operation, even if it has exactly the same name and port.
            for (c in clients) {
                if (c.service.isNotEmpty() && token(c.handle) == token) {
                    respond(p, Lan.RETRY, 24)
                    return
                }
            }
        } else if (admit(p, kind, token, id, stamp)) {
            respond(p, Lan.ACCEPTED, 16)
        }
    }

    private fun respond(p: Ipv4Packet, kind: Int, size: Int) {
        val reply = ByteArray(size)
        p.payload.copyInto(reply, 0, 0, size)
        reply[3] = kind.toByte()
        try {
            Network.unicast(net.nic, p.peer, Ipv4.encode(net.address, p.source, 253, 1, reply))
        } catch (failure: IOException) {
            // A retry can recover a lost response.
        }
    }

    fun disconnect() {
        for (d in outgoing) d.answer(false)
        outgoing.clear()
        receipts.clear()
        bytes = 0
    }
}
