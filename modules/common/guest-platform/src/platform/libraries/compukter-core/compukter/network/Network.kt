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
        "/dev/net/eth2" -> 3
        "/dev/net/eth3" -> 4
        "/dev/net/eth4" -> 5
        "/dev/net/wlan1" -> 6
        "/dev/net/wlan2" -> 7
        "/dev/net/wlan3" -> 8
        else -> throw IllegalArgumentException("Invalid network device")
    }

    /** Installed hardware, including disconnected jacks and disabled radios. Bit n selects interface n. */
    public val installedMask: Int get() = NetworkBindings.installedMask()

    public fun isRadio(nic: Int): Boolean = nic == 2 || nic in 6..8

    public fun interfaceName(nic: Int): String = when (nic) {
        0 -> "eth0"
        1 -> "eth1"
        2 -> "wlan0"
        3 -> "eth2"
        4 -> "eth3"
        5 -> "eth4"
        6 -> "wlan1"
        7 -> "wlan2"
        8 -> "wlan3"
        else -> throw IllegalArgumentException("Invalid interface")
    }
    /** Channel zero powers down the radio. Reading the channel never enables it. */
    public val radioChannel: Int get() = NetworkBindings.radio(-1)
    public val radioSignal: Int get() = NetworkBindings.radio(-2)
    public val radioBusyTicks: Int get() = NetworkBindings.radio(-3)

    public fun tuneRadio(channel: Int) {
        require(channel in 0..255)
        NetworkBindings.radio(channel)
    }

    public fun radioChannel(nic: Int): Int = NetworkBindings.radioAt(nic, -1)
    public fun radioSignal(nic: Int): Int = NetworkBindings.radioAt(nic, -2)
    public fun radioBusyTicks(nic: Int): Int = NetworkBindings.radioAt(nic, -3)

    public fun tuneRadio(nic: Int, channel: Int) {
        require(isRadio(nic) && channel in 0..255)
        NetworkBindings.radioAt(nic, channel)
    }

    public fun defaultInterface(): Int {
        if (Ipc.lookup(NetProtocol.name(0)) == 0 || generation(0) != 0L) return 0
        val mask = installedMask
        for (nic in 1..8) {
            if (mask and (1 shl nic) != 0 && generation(nic) != 0L) return nic
        }
        return 0
    }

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
        require(nic in 0..8 && ticks in 0..65535)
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

    // Admission may suspend at capacity. Success is local to this interface.
    internal fun enqueue(nic: Int, peer: Long, payload: ByteArray) {
        NetworkBindings.enqueue(nic, envelope(1, peer, payload))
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

/**
 * Reusable set of interfaces for one event loop. IPC and process stop are always watched.
 * After [NetworkReady.linkChanged], refresh that interface with [watch] before waiting again.
 * A wait only observes readiness. Read frames and IPC separately, using nonblocking calls.
 */
public class NetworkEvents {
    private var mask = 0
    private var primary = 0L
    private var secondary = 0L
    private var radio = 0L
    private var extended: ByteArray? = null

    /** Start watching [nic] or acknowledge its current connection. Returns the sampled generation. */
    public fun watch(nic: Int): Long {
        require(nic in 0..8)
        val generation = Network.generation(nic)
        when (nic) {
            0 -> primary = generation
            1 -> secondary = generation
            2 -> radio = generation
            else -> {
                val tokens = extended ?: ByteArray(72)
                Wire.put64(tokens, nic * 8, generation)
                extended = tokens
            }
        }
        mask = mask or (1 shl nic)
        return generation
    }

    /** Stop watching [nic] without closing it or discarding frames. */
    public fun unwatch(nic: Int) {
        require(nic in 0..8)
        mask = mask and (1 shl nic).inv()
    }

    /** Wait without a deadline. An empty set still watches local mail and stop. */
    public fun await(): NetworkReady = waitForEvents(-1L)

    /** Wait until an absolute [Network.tick] deadline. Zero polls once. */
    public fun awaitUntil(deadline: Long): NetworkReady {
        require(deadline >= 0L)
        return waitForEvents(deadline)
    }

    private fun waitForEvents(deadline: Long): NetworkReady {
        try {
            if (mask > 7) {
                val tokens = extended ?: throw IllegalStateException("Missing link generations")
                Wire.put64(tokens, 0, primary)
                Wire.put64(tokens, 8, secondary)
                Wire.put64(tokens, 16, radio)
                return NetworkReady(NetworkBindings.awaitInterfaces(mask, deadline, tokens))
            }
            return NetworkReady(NetworkBindings.awaitEvents(mask, deadline, primary, secondary, radio))
        } catch (unavailable: IllegalStateException) {
            throw IOException(unavailable.message, unavailable)
        }
    }
}

/** Snapshot of the events that woke one [NetworkEvents] wait. */
public value class NetworkReady internal constructor(private val flags: Int) {
    /** True when the deadline elapsed without a ready event. */
    public val timedOut: Boolean get() = flags == 0

    /** Local mail can be read from the process mailbox. */
    public val ipc: Boolean get() = flags and 64 != 0

    /** The process is stopping. Queued mail takes precedence over stop. */
    public val stopping: Boolean get() = flags and 128 != 0

    /** True if a frame was queued for [nic] on the watched connection. */
    public fun readable(nic: Int): Boolean {
        require(nic in 0..8)
        return flags and (1 shl (if (nic < 3) nic else nic + 5)) != 0
    }

    /** True if [nic] joined, left or changed connection since the last watch. */
    public fun linkChanged(nic: Int): Boolean {
        require(nic in 0..8)
        return flags and (1 shl (if (nic < 3) nic + 3 else nic + 11)) != 0
    }
}

private object NetworkBindings {
    external fun installedMask(): Int
    external fun radioAt(nic: Int, channel: Int): Int
    external fun awaitInterfaces(mask: Int, deadline: Long, tokens: ByteArray): Int
    external fun awaitEvents(mask: Int, deadline: Long, primary: Long, secondary: Long, radio: Long): Int
    external fun radio(channel: Int): Int
    external fun connected(): Boolean
    external fun send(message: ByteArray)
    external fun receive(): ByteArray
    external fun address(): Long
    external fun read(nic: Int, ticks: Int, monitor: Boolean): ByteArray
    external fun mac(nic: Int): Long
    external fun tick(): Long
    external fun generation(nic: Int): Long
    external fun enqueue(nic: Int, envelope: ByteArray)
    external fun write(nic: Int, envelope: ByteArray)
    external fun readOrMessage(nic: Int, ticks: Int): ByteArray
    external fun awaitMessage(ticks: Int, peerPid: Int): Int
}
