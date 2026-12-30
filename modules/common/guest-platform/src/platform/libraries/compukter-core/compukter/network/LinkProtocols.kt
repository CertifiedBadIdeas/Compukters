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

import compukter.filesystem.decodeUtf8
import compukter.filesystem.encodeUtf8
import compukter.io.IOException
import compukter.process.Ipc
import compukter.process.Message
import compukter.process.Process

internal class Binding(val owner: Int, val handle: Int, val socket: UdpSocket, val service: String) {
    var waiting = false
    var request = 0
    var deadline = 0L
    var destination = 0
    var outbound: ByteArray? = null
    var probeAt = 0L

    fun deliverQueued(counters: LinkCounters): Boolean {
        if (!waiting || outbound != null) return false
        val d = socket.peek() ?: return false
        val reply = NetProtocol.packet(NetProtocol.RECEIVE, request, handle, d.port, d.source, d.payload)
        NetProtocol.putLong(reply, d.peer)
        if (Ipc.send(owner, reply)) socket.poll() else counters.blockedReads++
        waiting = false
        return true
    }
}

/** Per-interface UDP bindings, ICMP transactions and LAN discovery. */
internal class LinkProtocols {
    val counters = LinkCounters()
    private val clients = ArrayList<Binding>()
    private var directory: LanDirectory? = null
    private var suspended: ReliableMessages? = null
    private var nextHandle = 1
    private var ephemeral = 49152

    fun problem(pid: Int, id: Int, text: String) {
        Ipc.send(pid, NetProtocol.packet(NetProtocol.ERROR, id, 0, 0, 0, encodeUtf8(text, "netd")))
    }

    fun connect(net: IpStack) {
        val fresh = LanDirectory(net, clients, counters)
        val old = suspended
        if (old != null) fresh.delivery.resume(old)
        suspended = null
        directory = fresh
    }

    private fun release(index: Int) {
        val c = clients.removeAt(index)
        c.socket.close()
        if (c.service.isNotEmpty()) directory?.invalidatePeers(registering = false)
        if (c.waiting) problem(c.owner, c.request, "Socket disconnected")
    }

    private fun freePort(): Int {
        for (i in 0 until 17) {
            val port = ephemeral
            ephemeral = if (port == 65535) 49152 else port + 1
            var free = true
            for (c in clients) if (c.socket.port == port) free = false
            if (free) return port
        }
        throw IOException("No free UDP port")
    }

    private fun handle(net: IpStack, pid: Int, b: ByteArray) {
        val id = Wire.get32(b, 3)
        val op = b[2].toInt()
        val handle = Wire.get32(b, 7)
        val port = Wire.get16(b, 11)
        val empty = ByteArray(0)
        if (op == NetProtocol.STATS) {
            if (b.size != NetProtocol.HEADER) throw IOException("Invalid stats request")
            val data = counters.snapshot(clients.size, net.queuedBytes, directory!!)
            Ipc.send(pid, NetProtocol.packet(op, id, 0, 0, 0, data))
            return
        }
        counters.calls++
        if (op == NetProtocol.INFO) {
            val data = ByteArray(8)
            Wire.put32(data, 0, net.gateway)
            Wire.put32(data, 4, net.dns)
            val reply = NetProtocol.packet(op, id, clients.size, net.prefixLength, net.address, data)
            NetProtocol.putLong(reply, net.leaseUntil)
            Ipc.send(pid, reply)
            return
        }
        if (op == NetProtocol.ECHO) {
            val deadline = NetProtocol.longValue(b)
            if (deadline > 0L && Network.tick >= deadline) return
            net.beginEcho(Wire.get32(b, 13), 64, pid, id)
            return
        }
        if (op == NetProtocol.DELIVER) {
            directory!!.delivery.submit(pid, id, b)
            return
        }
        if (op == NetProtocol.DISPATCH) {
            val lan = directory!!
            lan.delivery.dispatch(pid, id, b, lan.resolver)
            return
        }
        if (op == NetProtocol.RESOLVE) {
            if (b.size !in (NetProtocol.HEADER + 1)..(NetProtocol.HEADER + 65)) throw IOException("Invalid LAN target")
            val resolver = directory!!.resolver
            val key = decodeUtf8(NetProtocol.payload(b), "LAN")
            if (port > 0) {
                resolver.contact(ScanRequest(pid, id), key, Network.tick, NetProtocol.longValue(b), port, true)
            } else {
                val pin = if (handle == 1) resolver.cache else null
                resolver.resolve(ScanRequest(pid, id, pin = pin, service = key.substringAfter('/')), key, Network.tick, handle == 2)
            }
            return
        }
        if (op == NetProtocol.DISCOVER) {
            directory!!.discover(pid, id, if (port == 0) 20 else port)
            return
        }
        if (op == NetProtocol.BIND) {
            val service = decodeUtf8(NetProtocol.payload(b), "service")
            if (service.isNotEmpty()) {
                if (port != 0 || !Lan.valid(service)) throw IOException("Invalid service name")
                for (other in clients) if (other.service == service) throw IOException("Service already open")
            }
            val local = if (port == 0) freePort() else port
            val socket = net.bind(local)
            socket.managedService = service.isNotEmpty()
            val token = nextHandle++
            if (Ipc.send(pid, NetProtocol.packet(op, id, token, local, 0, empty))) {
                clients.add(Binding(pid, token, socket, service))
                if (service.isNotEmpty()) directory?.invalidatePeers(registering = true)
            } else socket.close()
            return
        }
        for (i in 0 until clients.size) {
            val c = clients[i]
            if (c.owner == pid && c.handle == handle) {
                if (op == NetProtocol.CLOSE) {
                    release(i)
                    Ipc.send(pid, NetProtocol.packet(op, id, handle, 0, 0, empty))
                    return
                }
                if (c.waiting) throw IOException("Socket busy")
                if (op == NetProtocol.REPLY) {
                    if (c.service.isEmpty()) throw IOException("Not a service")
                    val delivery = directory!!.delivery
                    val receipt = delivery.commitReply(handle, Wire.get32(b, 13), port, NetProtocol.payload(b))
                    // reply() promises a local commit. The handler can start
                    // its next receive while the cached reply is in flight.
                    val committed = NetProtocol.packet(op, id, handle, 0, 0, empty)
                    if (!Network.isRadio(net.nic)) Ipc.send(pid, committed)
                    delivery.sendReply(receipt)
                    if (Network.isRadio(net.nic)) Ipc.send(pid, committed)
                    return
                }
                if (op == NetProtocol.SEND) {
                    val now = Network.tick
                    if (port == 0) throw IOException("Invalid UDP port")
                    c.destination = Wire.get32(b, 13)
                    c.outbound = c.socket.encode(port, NetProtocol.payload(b))
                    c.deadline = now + 40
                    c.probeAt = now
                } else if (op == NetProtocol.RECEIVE) {
                    c.outbound = null
                    // A queued datagram wins even a zero-duration poll. Never let a
                    // supplied deadline extend the requested interval.
                    c.deadline = if (port == 0 || c.socket.peek() != null) 0L else {
                        val limit = Network.tick + port
                        val until = NetProtocol.longValue(b)
                        if (until > 0L && until < limit) until else limit
                    }
                } else throw IOException("Invalid operation")
                c.request = id
                c.waiting = true
                return
            }
        }
        throw IOException("Unknown socket")
    }

    fun dispatch(net: IpStack?, batch: ArrayList<ByteArray>) {
        if (batch.size > counters.peakBatch) counters.peakBatch = batch.size
        for (index in 0 until batch.size) {
            val message = Message(batch[index])
            val b = message.payload()
            val pid = message.sender
            val id = Wire.get32(b, 3)
            if (b[2].toInt() == NetProtocol.RENAMED) {
                directory?.invalidatePeers(registering = false)
                continue
            }
            if (net == null) {
                problem(pid, id, "Interface offline")
            } else {
                try {
                    handle(net, pid, b)
                } catch (failure: IOException) {
                    problem(pid, id, failure.message ?: "Network error")
                }
            }
        }
    }

    private fun progress(net: IpStack, c: Binding) {
        val out = c.outbound
        if (out != null) {
            val now = Network.tick
            if (now >= c.deadline) throw IOException("Neighbor did not answer")
            val probe = now >= c.probeAt
            if (probe) c.probeAt = now + 20
            if (!net.trySend(c.destination, 17, out, probe, 64)) return
            Ipc.send(c.owner, NetProtocol.packet(NetProtocol.SEND, c.request, c.handle, 0, 0, ByteArray(0)))
        } else {
            if (c.deliverQueued(counters)) return
            if (Network.tick >= c.deadline) {
                Ipc.send(c.owner, NetProtocol.packet(NetProtocol.TIMEOUT, c.request, c.handle, 0, 0, ByteArray(0)))
            } else return
        }
        c.waiting = false
        c.outbound = null
    }

    private fun progressEchoes(net: IpStack) {
        var i = 0
        while (i < net.echoes.size) {
            val echo = net.echoes[i]
            if (Process.status(echo.owner) == -1) {
                try {
                    echo.progress(net)
                    if (!echo.done) {
                        i++
                        continue
                    }
                    if (echo.failure.isNotEmpty()) throw IOException(echo.failure)
                    val reply = NetProtocol.packet(NetProtocol.ECHO, echo.request, 0, 0, echo.target, ByteArray(0))
                    NetProtocol.putLong(reply, Network.tick - echo.start)
                    Ipc.send(echo.owner, reply)
                } catch (failure: IOException) {
                    problem(echo.owner, echo.request, failure.message ?: "Ping failed")
                }
            }
            net.echoes.removeAt(i)
        }
    }

    fun finishWiredLookups() {
        directory!!.resolver.progress()
    }

    fun nextDeadline(net: IpStack): Long {
        // With no bindings only a frame, mail, lease expiry or a stop matters.
        // Reap abandoned ports periodically, and before dispatch on every wake.
        var first = directory!!.deadline
        for (echo in net.echoes) {
            if (first < 0L || echo.next < first) first = echo.next
        }
        if (net.leaseUntil > 0L && (first < 0L || net.leaseUntil < first)) first = net.leaseUntil
        for (c in clients) {
            if (!c.waiting) continue
            val due = if (c.outbound != null && c.probeAt < c.deadline) c.probeAt else c.deadline
            if (first < 0L || due < first) first = due
        }
        if (clients.size > 0) {
            val reap = Network.tick + 20L
            if (first < 0L || reap < first) first = reap
        }
        return first
    }

    private fun progressReceivers(net: IpStack, now: Long): Long {
        var next = -1L
        for (c in clients) {
            if (!c.waiting || c.outbound != null) continue
            if (c.deadline <= now || c.socket.peek() != null) progress(net, c)
            else if (next < 0L || c.deadline < next) next = c.deadline
        }
        return next
    }

    fun progressLink(net: IpStack, batch: ArrayList<ByteArray>) {
        var i = 0
        while (i < clients.size) {
            if (Process.status(clients[i].owner) != -1) release(i) else i++
        }
        val lan = directory!!
        if (Network.isRadio(net.nic)) {
            // Arm local receives before reading frames. A call may already
            // have waited behind the previous turn's radio transmission.
            dispatch(net, batch)
            batch.clear()
            // Leave room in the 64-tick IPC grace period for local work.
            // Keep draining discovery replies between timer checks: ending
            // the turn early also advances retries for still-queued replies.
            val start = if (clients.size == 0) -1L else Network.tick
            var due = if (start < 0L) -1L else progressReceivers(net, start)
            for (i in 0 until 8) {
                val read = !Process.isStopping && net.pump(0, false)
                if (read) lan.receive()
                if (start >= 0L && (read || due >= 0L)) {
                    val now = Network.tick
                    if (due >= 0L && now >= due) due = progressReceivers(net, now)
                    if (now - start >= 48L) break
                }
                if (!read) break
            }
        } else lan.receive()
        lan.progress()
        if (!Network.isRadio(net.nic)) {
            dispatch(net, batch)
        } else {
            // Outgoing probes and retries may suspend until radio emission.
            if (clients.size > 0) progressReceivers(net, Network.tick)
            lan.resolver.progress()
        }
        lan.delivery.progress()
        progressEchoes(net)
        lan.announce(force = false)
        for (c in clients) {
            // Recheck receives too. A suspended transmission can cross
            // their deadline before the next drain even starts.
            if (c.waiting) {
                try {
                    progress(net, c)
                } catch (failure: IOException) {
                    c.waiting = false
                    c.outbound = null
                    problem(c.owner, c.request, failure.message ?: "Network error")
                }
            }
        }
    }

    fun disconnect(net: IpStack?, reconnect: Boolean) {
        val delivery = directory?.delivery
        if (reconnect && delivery != null) {
            suspended = delivery
        } else {
            delivery?.disconnect()
            suspended?.disconnect()
            suspended = null
        }
        if (net != null) {
            for (echo in net.echoes) problem(echo.owner, echo.request, "Interface offline")
        }
        directory?.disconnect()
        directory = null
        while (clients.size > 0) release(clients.size - 1)
    }
}
