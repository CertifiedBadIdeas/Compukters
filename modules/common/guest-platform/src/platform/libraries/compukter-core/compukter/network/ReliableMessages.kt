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
    val expires: Long,
    val submitted: Long,
    val packet: ByteArray,
    val wantsReply: Boolean,
) {
    var due = start
    var retries = 0
    var sent = false
    var probing = false
    var admitted = false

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
        val reason = if (admitted) "Admitted but no application reply" else "No receipt"
        finish(op, 0, if (accepted) ByteArray(0) else encodeUtf8(reason, "LAN"))
    }

    fun finish(op: Int, kind: Int, data: ByteArray) {
        val response = NetProtocol.packet(op, request, token, kind, ip, data)
        NetProtocol.putLong(response, start)
        Ipc.send(pid, response)
    }
}

internal class Receipt(
    val peer: Long,
    val ip: Int,
    private val token: Int,
    val sequence: Int,
    private val start: Int,
    val ticket: Int,
    private val lifetime: Int,
) {
    private var response: ByteArray? = null
    var nextPacket: Receipt? = null
    var nextRequest: Receipt? = null

    fun owns(binding: Int, key: Int): Boolean = ticket != 0 && ticket == key && token == binding

    fun reply(net: IpStack, kind: Int, data: ByteArray): ByteArray {
        if (response != null) throw IOException("Already replied")
        val body = ByteArray(data.size + 16)
        Lan.header(body, kind, token)
        Wire.put32(body, 8, sequence)
        Wire.put32(body, 12, start)
        data.copyInto(body, 16)
        // Commit before transmission. A later probe can recover a lost reply.
        val packet = Ipv4.encode(net.address, ip, 253, 1, body)
        response = packet
        return packet
    }

    fun cachedReply(): ByteArray? = response

    fun deadline(now: Long, other: Long): Long {
        val end = now + lifetime - (now.toInt() - start)
        return if (other < 0L || end < other) end else other
    }

    fun expired(now: Int): Boolean = now - start >= lifetime

    fun matches(p: Ipv4Packet, target: Int, id: Int, stamp: Int): Boolean =
        peer == p.peer && ip == p.source && token == target && sequence == id && start == stamp
}

// Only receivers allocate buckets. Both chains point to the same receipt, so
// a local reply commit is immediately visible to duplicate packets and probes.
private class ReceiptIndex {
    private val packets = arrayOfNulls<Receipt>(64)
    private val requests = arrayOfNulls<Receipt>(32)
    private var size = 0
    // Reserve a full IPv4 packet until reply commits, then charge only the cached bytes.
    private val maxReply = 20 + 16 + 4050
    private var replyBytes = 0
    private var expiry = -1L

    // Spread both consecutive senders and consecutive operations from one sender.
    // The bucket alone never identifies an operation.
    private fun bucket(ip: Int, id: Int): Int = (ip * 31 + id) and (packets.size - 1)

    fun find(p: Ipv4Packet, token: Int, id: Int, stamp: Int): Receipt? {
        var current = packets[bucket(p.source, id)]
        while (current != null) {
            if (current.matches(p, token, id, stamp)) return current
            current = current.nextPacket
        }
        return null
    }

    fun commit(net: IpStack, binding: Int, ticket: Int, kind: Int, data: ByteArray): Receipt {
        var current = requests[ticket and (requests.size - 1)]
        while (current != null) {
            if (current.owns(binding, ticket) && !current.expired(Network.tick.toInt())) {
                val packet = current.reply(net, kind, data)
                replyBytes -= maxReply - packet.size
                return current
            }
            current = current.nextRequest
        }
        throw IOException("Expired request")
    }

    fun hasRoom(request: Boolean, now: Long): Boolean {
        if (expiry >= 0L && now >= expiry) expire(now)
        return size < 128 && (!request || replyBytes + maxReply <= 32 * maxReply)
    }

    fun add(r: Receipt, now: Long) {
        val slot = bucket(r.ip, r.sequence)
        r.nextPacket = packets[slot]
        packets[slot] = r
        size++
        expiry = r.deadline(now, expiry)
        if (r.ticket != 0) {
            val key = r.ticket and (requests.size - 1)
            r.nextRequest = requests[key]
            requests[key] = r
            replyBytes += maxReply
        }
    }

    private fun removeRequest(r: Receipt) {
        val key = r.ticket and (requests.size - 1)
        var previous: Receipt? = null
        var current = requests[key]
        while (current != null) {
            if (current === r) {
                if (previous == null) requests[key] = current.nextRequest else previous.nextRequest = current.nextRequest
                replyBytes -= r.cachedReply()?.size ?: maxReply
                return
            }
            previous = current
            current = current.nextRequest
        }
    }

    fun nextExpiry(): Long {
        // One-way receipts do not reserve reply space or need an idle timer.
        if (replyBytes == 0) return -1L
        val now = Network.tick
        if (now >= expiry) expire(now)
        return if (replyBytes == 0) -1L else expiry
    }

    private fun expire(now: Long) {
        expiry = -1L
        for (slot in 0 until packets.size) {
            var previous: Receipt? = null
            var current = packets[slot]
            while (current != null) {
                if (current.expired(now.toInt())) {
                    if (current.ticket != 0) removeRequest(current)
                    if (previous == null) packets[slot] = current.nextPacket else previous.nextPacket = current.nextPacket
                    size--
                } else {
                    expiry = current.deadline(now, expiry)
                    previous = current
                }
                current = current.nextPacket
            }
        }
    }
}

/**
 * Link-local IPv4 protocol 253. CM/version/kind, binding, operation and low 32 bits
 * of the original link tick occupy 16 bytes, leaving 4050 for the application.
 * Both endpoints use the same fleet clock. A new connection must prove continuity before replay.
 */
internal class ReliableMessages(
    private val net: IpStack,
    private val clients: List<Binding>,
    private val cache: LanCache,
    private val counters: LinkCounters,
) {
    private val outgoing = ArrayList<Delivery>()
    private var receipts: ReceiptIndex? = null
    private val generation = Network.generation(net.nic)
    private val epoch = (generation xor (generation ushr 32)).toInt() xor (Process.pid * 65537)
    private var sequence = epoch
    val pendingCount: Int get() = outgoing.size
    val pendingBytes: Int get() = bytes
    private var bytes = 0
    private var nextTicket = 0

    fun commitReply(handle: Int, ticket: Int, kind: Int, data: ByteArray): Receipt {
        if (!Lan.isReply(kind) || data.size > 4050) throw IOException("Invalid reply")
        val index = receipts ?: throw IOException("Expired request")
        return index.commit(net, token(handle), ticket, kind, data)
    }

    fun sendReply(receipt: Receipt) {
        // The handler was just notified of the commit. Yield during this
        // first write so it can issue its next receive. Replays can queue.
        transmit(receipt.peer, receipt.cachedReply()!!, false)
    }

    fun token(handle: Int): Int = ((epoch + handle) and 1073741823) + 1

    // A checkpoint preserves the Guest heap but the native port is new. Only
    // the original peer can confirm admission or authorize retry on this link.
    fun resume(old: ReliableMessages) {
        val now = Network.tick
        for (d in old.outgoing) {
            if (net.mac != old.net.mac || net.address != old.net.address ||
                now < d.start || now >= d.expires) {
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

    private fun deadline(start: Long, now: Long, kind: Int): Long {
        val end = start + Lan.lifetime(net.nic, Lan.isRequest(kind))
        if (start > now || now >= end) throw IOException("Expired message")
        return end
    }

    private fun validate(b: ByteArray, generationOffset: Int) {
        val kind = Wire.get16(b, 11)
        if (kind != Lan.TEXT && kind != Lan.BYTES && !Lan.isRequest(kind) && !Lan.fromChannel(kind)) throw IOException("Invalid message")
        if (Wire.get64(b, generationOffset) != generation) throw IOException("Link changed")
    }

    // One bounded IPC request carries both the service name and the payload.
    // Keep the original frame through discovery, then copy only the user data.
    fun dispatch(pid: Int, request: Int, b: ByteArray, resolver: LanResolver) {
        val lengths = Wire.get32(b, 7)
        val length = lengths and 255
        val extra = lengths ushr 8
        val offset = NetProtocol.HEADER + 8
        if (length !in 1..65 || extra > 65 || b.size - offset - length - extra !in 0..4050) throw IOException("Invalid message")
        validate(b, NetProtocol.HEADER)
        val now = Network.tick
        deadline(NetProtocol.longValue(b), now, Wire.get16(b, 11))
        val name = CharArray(length)
        for (i in 0 until length) name[i] = b[offset + i].toInt().toChar()
        val key = String(name, 0, length)
        if (!Lan.valid(key.substringAfter('/'))) throw IOException("Invalid LAN target")
        // The queued frame needs only the total prefix size. Never forward a hint as data.
        if (extra > 0) Wire.put32(b, 7, length + extra)
        resolver.resolve(ScanRequest(pid, request, this, b), key, now, false)
        if (extra > 0) {
            val hint = CharArray(extra)
            for (i in 0 until extra) hint[i] = b[offset + length + i].toInt().toChar()
            resolver.prefetch(String(hint, 0, extra), now)
        }
    }

    fun submitNamed(pid: Int, request: Int, b: ByteArray, peer: Long, ip: Int, target: Int) {
        enqueue(pid, request, b, peer, ip, target, NetProtocol.HEADER + 8 + Wire.get32(b, 7))
    }

    fun submit(pid: Int, request: Int, b: ByteArray) {
        if (b.size < NetProtocol.HEADER + 16) throw IOException("Invalid message")
        validate(b, NetProtocol.HEADER + 8)
        enqueue(pid, request, b, Wire.get64(b, NetProtocol.HEADER), Wire.get32(b, 13), Wire.get32(b, 7), NetProtocol.HEADER + 16)
    }

    private fun enqueue(pid: Int, request: Int, b: ByteArray, peer: Long, ip: Int, target: Int, offset: Int) {
        if (target <= 0 || !net.onLink(ip) || ip == net.address || ip == 0 || ip == -1) throw IOException("Invalid message")
        val kind = Wire.get16(b, 11)
        if (Lan.fromChannel(kind)) {
            if (b.size < offset + 6) throw IOException("Missing return service")
            val handle = Wire.get32(b, offset)
            val name = Lan.readName(b, offset + 5, b[offset + 4].toInt()) ?: throw IOException("Invalid return service")
            var owned = false
            for (c in clients) {
                if (c.handle == handle && c.owner == pid && c.service == name) owned = true
            }
            if (!owned) throw IOException("Unknown return service")
            Wire.put32(b, offset, token(handle))
        }
        val size = 16 + b.size - offset
        if (full(size)) {
            // Dispatch can run before the end-of-turn sweep.
            reapAndSchedule(-1L)
            if (full(size)) {
                counters.outboxFull++
                throw IOException("Message queue full")
            }
        }
        val start = NetProtocol.longValue(b)
        // A cold lookup consumes the original delivery window.
        val now = Network.tick
        val end = deadline(start, now, kind)
        val body = ByteArray(size)
        b.copyInto(body, 16, offset, b.size)
        sequence++
        Lan.header(body, kind, target)
        Wire.put32(body, 8, sequence)
        Wire.put32(body, 12, start.toInt())
        val packet = Ipv4.encode(net.address, ip, 253, 1, body)
        outgoing.add(Delivery(pid, request, peer, ip, target, sequence, start, end, now, packet, Lan.isRequest(kind)))
        counters.submitted++
        bytes += packet.size
    }

    private fun full(size: Int): Boolean = outgoing.size >= 32 || bytes + size + 20 > 49152

    private fun remove(i: Int) {
        val d: Delivery = outgoing.removeAt(i)
        bytes -= d.packet.size
    }

    fun nextDeadline(other: Long): Long {
        // Reap once when scheduling the next wait, not on every IPC
        // handoff. Admission and reply still validate their own clock.
        val expiry = receipts?.nextExpiry() ?: -1L
        return reapAndSchedule(if (expiry >= 0L && (other < 0L || expiry < other)) expiry else other)
    }

    private fun reapAndSchedule(other: Long): Long {
        var next = other
        var live = -1
        var i = 0
        while (i < outgoing.size) {
            val d = outgoing[i]
            // Adjacent commands often belong to one batch. Never reuse this
            // observation across sweeps or as permission to transmit.
            if (live != d.pid && Process.status(d.pid) != -1) {
                remove(i)
            } else {
                live = d.pid
                if (next < 0L || d.due < next) next = d.due
                i++
            }
        }
        return next
    }

    fun progress() {
        if (outgoing.size == 0) return
        val scan = Network.tick
        var i = 0
        while (i < outgoing.size) {
            val d: Delivery = outgoing[i]
            // Skip pending retries only within the original delivery window.
            // A clock rollback must still take the expiry path below.
            if (scan >= d.start && scan < d.due && scan < d.expires) {
                i++
                continue
            }
            val now = Network.tick
            if (Process.status(d.pid) != -1) {
                remove(i)
            } else if (now < d.start || now >= d.expires) {
                if (d.sent && !d.admitted) cache.feedback(d.peer, d.ip, d.token, d.submitted, now, false)
                counters.expired++
                d.answer(false)
                remove(i)
            } else if (now < d.due) {
                i++
            } else {
                // Yield to inbound frames and IPC between transmissions.
                var retry = now + 12L + (d.sequence and 7)
                val radioCommand = Network.isRadio(net.nic) && !d.wantsReply
                val wiredRequest = !Network.isRadio(net.nic) && d.wantsReply && !d.probing
                if (radioCommand || wiredRequest) {
                    // After a lost receipt spread retries from synchronized callers.
                    val sender = (net.mac xor (net.mac ushr 32)).toInt()
                    val jitter = (sender * 1640531527 + d.sequence + d.retries * 1103515245) ushr 28
                    // Do not fill the shared channel with duplicates while a
                    // busy peer drains earlier commands and their receipts.
                    val delay = if (d.wantsReply) {
                        if (d.retries == 0) 12L else 28L
                    } else {
                        if (d.retries == 0) 24L else 48L
                    }
                    retry = now + delay + jitter
                    d.retries++
                }
                d.due = if (retry < d.expires) retry else d.expires
                net.checkLink()
                if (d.probing) {
                    transmit(d.peer, Ipv4.encode(net.address, d.ip, 253, 1, d.probe(generation)), false)
                } else {
                    // A checkpoint may interrupt the write after emission. Mark
                    // the attempt first, but only a peer receipt or reply can
                    // complete it. Wired admission lets the next command proceed.
                    if (d.sent) counters.retries++
                    d.sent = true
                    transmit(d.peer, d.packet, buffered = true)
                }
                outgoing.removeAt(i)
                outgoing.add(d)
                return
            }
        }
    }

    private fun admit(p: Ipv4Packet, kind: Int, token: Int, id: Int, stamp: Int, now: Long): Boolean {
        // Never evict a live receipt. A full inbox or replay table withholds
        // acceptance, allowing another attempt within the same lifetime.
        // A pending request must always have room for a maximum-size response.
        val index = receipts
        if (index != null && !index.hasRoom(Lan.isRequest(kind), now)) {
            counters.inboxFull++
            return false
        }
        for (c in clients) {
            if (c.service.isEmpty() || token(c.handle) != token) continue
            val data = ByteArray(p.payload.size - 16)
            p.payload.copyInto(data, 0, 16, p.payload.size)
            val ticket = if (!Lan.isRequest(kind)) 0 else if (nextTicket == -1) 1 else nextTicket + 1
            val key = if (ticket != 0) ticket else Lan.token(Process.pid, c.handle)
            val payload = Lan.frame(kind, key, data)
            if (!c.socket.enqueue(Datagram(p.source, Lan.PORT, payload, p.peer))) {
                counters.inboxFull++
                return false
            }
            val receipt = Receipt(p.peer, p.source, token, id, stamp, ticket, Lan.lifetime(net.nic, ticket != 0))
            val table = index ?: ReceiptIndex()
            if (index == null) receipts = table
            table.add(receipt, now)
            if (ticket != 0) {
                nextTicket = ticket
                // A waiting service may start as soon as admission commits,
                // even if the wired receipt queue is full.
                if (!Network.isRadio(net.nic)) c.deliverQueued(counters)
            }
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
        val now = Network.tick
        val age = now.toInt() - stamp
        if (age < 0 || age >= Lan.lifetime(net.nic, Lan.isRequest(kind))) return
        if (Lan.isReply(kind) || (kind == Lan.ACCEPTED && b.size == 16) || (kind == Lan.RETRY && b.size == 24)) {
            for (i in 0 until outgoing.size) {
                val d: Delivery = outgoing[i]
                if (d.peer != p.peer || d.ip != p.source || d.token != token ||
                    d.sequence != id || d.start.toInt() != stamp || now >= d.expires) continue
                if (Lan.isReply(kind) && d.wantsReply && d.sent) {
                    cache.feedback(d.peer, d.ip, d.token, d.submitted, now, true)
                    val data = ByteArray(b.size - 8)
                    Wire.put64(data, 0, d.peer)
                    b.copyInto(data, 8, 16, b.size)
                    remove(i)
                    counters.confirmed++
                    d.finish(NetProtocol.DELIVER, kind, data)
                } else if (kind == Lan.ACCEPTED && d.sent) {
                    if (!d.admitted) cache.feedback(d.peer, d.ip, d.token, d.submitted, now, true)
                    if (d.wantsReply) {
                        // Only ask about the result from now on, never repeat admitted work.
                        d.admitted = true
                        d.probing = true
                    } else {
                        remove(i)
                        counters.confirmed++
                        d.answer(true)
                    }
                } else if (kind == Lan.RETRY && d.probing && !d.admitted && Wire.get64(b, 16) == generation) {
                    d.probing = false
                    d.due = Network.tick
                }
                return
            }
            return
        }
        val probe = kind == Lan.RESUME && b.size == 24
        if (Lan.fromChannel(kind)) {
            if (b.size < 22 || Wire.get32(b, 16) <= 0 || Lan.readName(b, 21, b[20].toInt()) == null) return
        } else if (!probe && kind != Lan.TEXT && kind != Lan.BYTES && !Lan.isRequest(kind)) return
        val receipt = receipts?.find(p, token, id, stamp)
        if (receipt != null) {
            if (receipt.expired(now.toInt())) return
            if (!probe) counters.duplicates++
            val cached = receipt.cachedReply()
            if (cached == null) respond(p, Lan.ACCEPTED, 16) else transmit(p.peer, cached, true)
            return
        }
        if (probe) {
            // A probe never queues data. A replacement service cannot authorize
            // this operation, even if it has exactly the same name and port.
            for (c in clients) {
                if (c.service.isNotEmpty() && token(c.handle) == token) {
                    respond(p, Lan.RETRY, 24)
                    return
                }
            }
        } else if (admit(p, kind, token, id, stamp, now)) {
            respond(p, Lan.ACCEPTED, 16)
        }
    }

    private fun respond(p: Ipv4Packet, kind: Int, size: Int) {
        val reply = ByteArray(size)
        p.payload.copyInto(reply, 0, 0, size)
        reply[3] = kind.toByte()
        transmit(p.peer, Ipv4.encode(net.address, p.source, 253, 1, reply), kind == Lan.ACCEPTED)
    }

    private fun transmit(peer: Long, packet: ByteArray, buffered: Boolean) {
        try {
            if (buffered && !Network.isRadio(net.nic)) Network.enqueue(net.nic, peer, packet)
            else Network.unicast(net.nic, peer, packet)
        } catch (failure: IOException) {
            // The caller can retry within the original window.
        } catch (interrupted: IllegalStateException) {
            // Hibernation settles a blocked native write as unavailable.
            // Finish this worker turn so the coordinator can rebind the link.
            if (Network.generation(net.nic) == generation) throw interrupted
        }
    }

    fun disconnect() {
        for (d in outgoing) d.answer(false)
        outgoing.clear()
        receipts = null
        bytes = 0
    }
}
