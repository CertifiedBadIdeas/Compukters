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

/** A local IPv4 datagram. The link sender may differ from the IP source. */
public class Ipv4Packet internal constructor(
    public val peer: Long,
    public val source: Int,
    public val destination: Int,
    public val protocol: Int,
    public val ttl: Int,
    public val payload: ByteArray,
    /** Original IPv4 header and up to eight payload bytes for ICMP errors. */
    public val quote: ByteArray,
)

/** One IPv4 receiver owns the interface. Supports unfragmented packets with a fixed 20-byte header. */
public object Ipv4 {
    /** Stable 169.254.x.y candidate. No DHCP server or router is required. */
    public val address: Int get() {
        val suffix = (Network.address and 65535L).toInt()
        return (169 shl 24) or (254 shl 16) or (256 + suffix % 65024)
    }

    public fun broadcast(protocol: Int, payload: ByteArray) {
        Network.broadcast(encode(address, -1, protocol, 64, payload))
    }

    /** Resolve a neighbor on the primary link before sending. */
    public fun send(destination: Int, protocol: Int, payload: ByteArray) {
        IpStack(0).send(destination, protocol, payload)
    }

    public fun sendTo(peer: Long, destination: Int, protocol: Int, payload: ByteArray) {
        Network.sendTo(peer, encode(address, destination, protocol, 64, payload))
    }

    public fun receive(): Ipv4Packet = IpStack(0).receive()

    internal fun decode(frame: ByteArray): Ipv4Packet? {
        if (frame.size < 30 || frame[1].toInt() != 1 || frame[10].toInt() != 69) return null
        if (word(frame, 12) != frame.size - 10 || (word(frame, 16) and 49151) != 0) return null
        val ttl = frame[18].toInt() and 255
        if (ttl == 0 || checksum(frame, 10) != 0) return null
        val payload = ByteArray(frame.size - 30)
        frame.copyInto(payload, 0, 30, frame.size)
        val quote = ByteArray(if (payload.size < 8) 20 + payload.size else 28)
        frame.copyInto(quote, 0, 10, 10 + quote.size)
        return Ipv4Packet(Network.source(frame), readAddress(frame, 22), readAddress(frame, 26), frame[19].toInt() and 255, ttl, payload, quote)
    }

    internal fun encode(local: Int, destination: Int, protocol: Int, ttl: Int, payload: ByteArray): ByteArray {
        require(protocol in 0..255 && payload.size <= 4066)
        val packet = ByteArray(20 + payload.size)
        packet[0] = 69
        packet[2] = (packet.size ushr 8).toByte()
        packet[3] = packet.size.toByte()
        packet[6] = 64
        packet[8] = ttl.toByte()
        packet[9] = protocol.toByte()
        for (i in 0 until 4) {
            packet[15 - i] = (local ushr (8 * i)).toByte()
            packet[19 - i] = (destination ushr (8 * i)).toByte()
        }
        val sum = checksum(packet, 0)
        packet[10] = (sum ushr 8).toByte()
        packet[11] = sum.toByte()
        payload.copyInto(packet, 20)
        return packet
    }

    private fun word(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 255) shl 8) or (bytes[offset + 1].toInt() and 255)

    private fun readAddress(bytes: ByteArray, offset: Int): Int =
        (word(bytes, offset) shl 16) or word(bytes, offset + 2)

    private fun checksum(bytes: ByteArray, offset: Int): Int {
        var sum = 0
        for (i in 0 until 10) sum += word(bytes, offset + i * 2)
        while (sum > 65535) sum = (sum and 65535) + (sum ushr 16)
        return 65535 - sum
    }
}
