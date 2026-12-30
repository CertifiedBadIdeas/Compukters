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

/** ICMPv4 over the fixed IPv4 header used by this stack. */
internal object Icmp {
    fun checksum(data: ByteArray): Int {
        var sum = 0
        var i = 0
        while (i + 1 < data.size) {
            sum += Wire.get16(data, i)
            i += 2
        }
        if (i < data.size) sum += (data[i].toInt() and 255) shl 8
        while (sum > 65535) sum = (sum and 65535) + (sum ushr 16)
        return 65535 - sum
    }

    private fun seal(data: ByteArray): ByteArray {
        Wire.put16(data, 2, 0)
        Wire.put16(data, 2, checksum(data))
        return data
    }

    fun request(token: Int): ByteArray {
        val data = ByteArray(8)
        data[0] = 8
        Wire.put32(data, 4, token)
        return seal(data)
    }

    // Return to the immediate sender (including a forwarding router). Never
    // enter blocking ARP resolution while the NIC is handling another packet.
    private fun reply(net: IpStack, p: Ipv4Packet, data: ByteArray) {
        if (net.address == 0 || p.source == 0 || p.source == -1 || p.destination == -1 ||
            (p.source ushr 28) >= 14 || (p.destination ushr 28) >= 14) return
        try {
            Network.unicast(net.nic, p.peer, Ipv4.encode(net.address, p.source, 1, 64, seal(data)))
        } catch (failure: IOException) {
            // A dropped response must not tear down the receiver.
        }
    }

    fun error(net: IpStack, p: Ipv4Packet, type: Int, code: Int) {
        if (p.protocol == 1 && (p.payload.size < 8 || p.payload[0].toInt() != 8 || checksum(p.payload) != 0)) return
        val data = ByteArray(8 + p.quote.size)
        data[0] = type.toByte()
        data[1] = code.toByte()
        p.quote.copyInto(data, 8)
        reply(net, p, data)
    }

    fun accept(net: IpStack, p: Ipv4Packet, pending: List<Echo>): Boolean {
        val b = p.payload
        if (b.size < 8 || checksum(b) != 0) return true
        val type = b[0].toInt()
        val code = b[1].toInt()
        if (type == 8 && code == 0) {
            b[0] = 0
            reply(net, p, b)
            return true
        }
        val token: Int
        val target: Int
        var error = ""
        if (type == 0 && code == 0 && b.size == 8) {
            target = p.source
            token = Wire.get32(b, 4)
        } else if ((type == 3 || (type == 11 && code == 0)) && b.size >= 36) {
            // Match the quoted original header and echo, including both addresses.
            if (b[8].toInt() != 69 || b[17].toInt() != 1 || Wire.get32(b, 20) != net.address ||
                Wire.get16(b, 10) != 28 || Wire.get16(b, 28) != 2048) return false
            target = Wire.get32(b, 24)
            token = Wire.get32(b, 32)
            error = if (type == 11) "Time exceeded" else if (code == 3) "Port unreachable" else "Destination unreachable"
        } else return false
        for (echo in pending) {
            if (echo.sent && echo.target == target && echo.token == token && !echo.done) {
                echo.done = true
                echo.failure = error
                return true
            }
        }
        return false
    }
}

internal class Echo(val target: Int, val token: Int, val ttl: Int, val owner: Int, val request: Int) {
    val start = Network.tick
    var sent = false
    var done = false
    var failure = ""
    var next = start

    private var resolving = false

    fun progress(net: IpStack) {
        val now = Network.tick
        if (done) return
        if (now >= start + 80) throw IOException("Ping timeout")
        if (sent) return
        if (Network.isRadio(net.nic)) {
            // A radio broadcast competes with the replies for the same airtime.
            // Send one probe and resume on ARP reception, even before the deadline.
            if (resolving && !net.hasNeighbor(target)) {
                if (now >= next) throw IOException("Neighbor did not answer")
                return
            }
            sent = net.trySend(target, 1, Icmp.request(token), !resolving, ttl)
            resolving = !sent
            // Admission itself can suspend the caller. Keep the overall ping bound.
            val admitted = Network.tick
            next = if (sent || admitted >= start + 40) start + 80 else admitted + 40
            return
        }
        if (now < next) return
        if (now >= start + 40) throw IOException("Neighbor did not answer")
        sent = net.trySend(target, 1, Icmp.request(token), true, ttl)
        next = if (sent) start + 80 else now + 20
    }
}
