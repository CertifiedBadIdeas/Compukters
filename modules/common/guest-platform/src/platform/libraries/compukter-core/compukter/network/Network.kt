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
import compukter.process.Ipc

/** Frame interfaces for cables and direct radio. Addresses are opaque 64-bit values, independent of IP. */
public object Network {
    public fun interfaceIndex(path: String): Int = when (path) {
        "/dev/net/eth0" -> 0
        "/dev/net/eth1" -> 1
        "/dev/net/wlan0" -> 2
        else -> throw IllegalArgumentException("Invalid network device")
    }
    /** Channel zero powers down the radio. Reading the channel never enables it. */
    public val radioChannel: Int get() = NetworkBindings.radio(-1)
    public val radioSignal: Int get() = NetworkBindings.radio(-2)
    public val radioBusyTicks: Int get() = NetworkBindings.radio(-3)

    public fun tuneRadio(channel: Int) {
        require(channel in 0..255)
        NetworkBindings.radio(channel)
    }

    public fun defaultInterface(): Int =
        if (Ipc.lookup(NetProtocol.name(2)) > 0 && generation(0) == 0L && generation(2) != 0L) 2 else 0

    public val connected: Boolean get() = NetworkBindings.connected()
    public val address: Long get() = NetworkBindings.address()

    /** Submit a raw envelope with up to 16 equal-sized frames. Success means admission only. */
    public fun send(envelope: ByteArray) { NetworkBindings.send(envelope) }

    /** Returns a raw envelope with the physical source in bytes 2 through 9. */
    public fun receive(): ByteArray = NetworkBindings.receive()

    public fun sendTo(peer: Long, payload: ByteArray) {
        send(envelope(1, peer, payload))
    }

    public fun broadcast(payload: ByteArray) {
        send(envelope(2, 0L, payload))
    }

    public fun source(envelope: ByteArray): Long {
        require(envelope.size >= 10)
        var value = 0L
        for (i in 2 until 10) value = (value shl 8) or (envelope[i].toInt() and 255).toLong()
        return value
    }

    /** Monotonic link ticks for protocol deadlines. */
    public val tick: Long get() = NetworkBindings.tick()

    public fun mac(nic: Int): Long = NetworkBindings.mac(nic)

    /** Changes on reconnect. Zero means link down. An enabled radio can listen alone. */
    public fun generation(nic: Int): Long = NetworkBindings.generation(nic)

    /** Zero ticks polls once. An empty array indicates timeout. */
    public fun read(nic: Int, ticks: Int): ByteArray = NetworkBindings.read(nic, ticks, false)

    /** A frame, or an empty array on timeout, local mail or stop. Leaves IPC queued. */
    public fun readOrMessage(nic: Int, ticks: Int): ByteArray {
        require(nic in 0..2 && ticks in 0..65535)
        try {
            return NetworkBindings.readOrMessage(nic, ticks)
        } catch (unavailable: IllegalStateException) {
            // Checkpoint settlement interrupts transient waits before restoring Guest code.
            throw IOException(unavailable.message, unavailable)
        }
    }

    /**
     * Wait for any local mail without consuming it. A positive peer PID also watches
     * that process for exit. Returns remaining ticks, -1 on timeout or -2 on stop
     * or peer loss. A queued reply takes priority over its sender's exit.
     */
    public fun awaitMessage(ticks: Int, peerPid: Int): Int {
        require(ticks >= 0 && peerPid >= 0)
        try {
            return NetworkBindings.awaitMessage(ticks, peerPid)
        } catch (unavailable: IllegalStateException) {
            // Checkpoint settlement interrupts transient waits before restoring Guest code.
            throw IOException(unavailable.message, unavailable)
        }
    }

    /** Observe the next emission on this cable. Source at 2, destination at 10, payload at 18. */
    public fun observe(nic: Int, ticks: Int): ByteArray = NetworkBindings.read(nic, ticks, true)

    public fun unicast(nic: Int, peer: Long, payload: ByteArray) {
        NetworkBindings.write(nic, envelope(1, peer, payload))
    }

    public fun flood(nic: Int, payload: ByteArray) {
        NetworkBindings.write(nic, envelope(2, 0L, payload))
    }

    private fun envelope(kind: Int, peer: Long, payload: ByteArray): ByteArray {
        require(payload.size <= 4086)
        val frame = ByteArray(10 + payload.size)
        frame[0] = kind.toByte()
        frame[1] = 1
        for (i in 0 until 8) frame[9 - i] = (peer ushr (8 * i)).toByte()
        payload.copyInto(frame, 10)
        return frame
    }
}

private object NetworkBindings {
    external fun radio(channel: Int): Int
    external fun connected(): Boolean
    external fun send(message: ByteArray)
    external fun receive(): ByteArray
    external fun address(): Long
    external fun read(nic: Int, ticks: Int, monitor: Boolean): ByteArray
    external fun mac(nic: Int): Long
    external fun tick(): Long
    external fun generation(nic: Int): Long
    external fun write(nic: Int, envelope: ByteArray)
    external fun readOrMessage(nic: Int, ticks: Int): ByteArray
    external fun awaitMessage(ticks: Int, peerPid: Int): Int
}
