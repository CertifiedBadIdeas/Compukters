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
import compukter.filesystem.encodeUtf8
import compukter.io.IOException
import compukter.process.Ipc
import compukter.process.Process

internal class Binding(val owner: Int, val handle: Int, val socket: UdpSocket, val service: String) {
    var waiting = false
    var request = 0
    var deadline = 0L
    var destination = 0
    var outbound: ByteArray? = null
    var probeAt = 0L
}

/** A single Guest process owns one NIC. Each client socket has one pending operation. */
public class NetworkDaemon(private val nic: Int) {
    private val clients = ArrayList<Binding>()
    private var directory: LanDirectory? = null
    private var nextHandle = 1
    private var ephemeral = 49152

    private fun problem(pid: Int, id: Int, text: String) {
        Ipc.send(pid, NetProtocol.packet(NetProtocol.ERROR, id, 0, 0, 0, encodeUtf8(text, "netd")))
    }

    private fun release(index: Int) {
        val c = clients.removeAt(index)
        c.socket.close()
        if (c.service.isNotEmpty()) directory?.invalidatePeers()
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
        if (op == NetProtocol.DISCOVER) {
            directory!!.discover(pid, id)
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
            val token = nextHandle++
            if (Ipc.send(pid, NetProtocol.packet(op, id, token, local, 0, empty))) {
                clients.add(Binding(pid, token, socket, service))
                if (service.isNotEmpty()) directory?.invalidatePeers()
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
                val now = Network.tick
                if (op == NetProtocol.SEND) {
                    if (port == 0) throw IOException("Invalid UDP port")
                    c.destination = Wire.get32(b, 13)
                    c.outbound = c.socket.encode(port, NetProtocol.payload(b))
                    c.deadline = now + 40
                    c.probeAt = now
                } else if (op == NetProtocol.RECEIVE) {
                    c.outbound = null
                    c.deadline = now + port
                } else throw IOException("Invalid operation")
                c.request = id
                c.waiting = true
                return
            }
        }
        throw IOException("Unknown socket")
    }

    private fun dispatch(net: IpStack?) {
        for (i in 0 until 8) {
            val message = Ipc.receive(false) ?: return
            val b = message.payload()
            if (!NetProtocol.valid(b)) continue
            val pid = message.sender
            val id = Wire.get32(b, 3)
            if (b[2].toInt() == NetProtocol.RENAMED) {
                directory?.invalidatePeers()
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

    private fun progress(net: IpStack, c: Binding, now: Long) {
        val out = c.outbound
        if (out != null) {
            if (now >= c.deadline) throw IOException("Neighbor did not answer")
            val probe = now >= c.probeAt
            if (probe) c.probeAt = now + 20
            if (!net.trySend(c.destination, 17, out, probe, 64)) return
            Ipc.send(c.owner, NetProtocol.packet(NetProtocol.SEND, c.request, c.handle, 0, 0, ByteArray(0)))
        } else {
            val d = c.socket.poll()
            if (d != null) {
                val reply = NetProtocol.packet(NetProtocol.RECEIVE, c.request, c.handle, d.port, d.source, d.payload)
                NetProtocol.putLong(reply, d.peer)
                Ipc.send(c.owner, reply)
            } else if (now >= c.deadline) {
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

    private fun nextWait(net: IpStack): Int {
        // With no bindings only a frame, mail, lease expiry or a stop matters.
        // Reap abandoned ports periodically, and before dispatch on every wake.
        var first = directory!!.deadline
        for (echo in net.echoes) {
            if (first < 0L || echo.next < first) first = echo.next
        }
        if (clients.size == 0 && first < 0L) return 65535
        for (c in clients) {
            if (!c.waiting) continue
            val due = if (c.outbound != null && c.probeAt < c.deadline) c.probeAt else c.deadline
            if (first < 0L || due < first) first = due
        }
        if (first < 0L) return 20
        val remaining = first - Network.tick
        if (remaining <= 0L) return 0
        return if (remaining < 20L) remaining.toInt() else 20
    }

    private fun serve(net: IpStack) {
        directory = LanDirectory(net, clients)
        while (true) {
            net.pump(nextWait(net), true)
            if (Process.isStopping) return
            var i = 0
            while (i < clients.size) {
                if (Process.status(clients[i].owner) != -1) release(i) else i++
            }
            directory!!.progress()
            dispatch(net)
            progressEchoes(net)
            directory!!.announce()
            for (c in clients) {
                if (c.waiting) {
                    try {
                        progress(net, c, Network.tick)
                    } catch (failure: IOException) {
                        c.waiting = false
                        c.outbound = null
                        problem(c.owner, c.request, failure.message ?: "Network error")
                    }
                }
            }
        }
    }

    /** Address zero selects link-local probing, -1 selects DHCP. */
    public fun run(address: Int, prefix: Int, gateway: Int, dns: Int) {
        if (!Ipc.bind(NetProtocol.name(nic))) throw IOException("Interface already managed")
        try {
            while (!Process.isStopping) {
                try {
                    if (Network.generation(nic) != 0L) {
                        val net = IpStack(nic)
                        net.udpOnly = true
                        if (address == 0) net.autoConfigure()
                        else if (address == -1) Dhcp.acquire(net)
                        else net.configure(address, prefix, gateway, dns)
                        try {
                            serve(net)
                        } finally {
                            for (echo in net.echoes) problem(echo.owner, echo.request, "Interface offline")
                        }
                    }
                } catch (failure: IOException) {
                    println(failure.message ?: "Network offline")
                } finally {
                    directory?.disconnect()
                    directory = null
                    while (clients.size > 0) release(clients.size - 1)
                }
                if (!Process.isStopping) {
                    dispatch(null)
                    // Park while unplugged, but still answer status calls and stop promptly.
                    try {
                        Network.awaitMessage(10, 0)
                    } catch (failure: IOException) {
                        Tasks.sleepTicks(1)
                    }
                }
            }
        } finally {
            Ipc.unbind()
        }
    }
}
