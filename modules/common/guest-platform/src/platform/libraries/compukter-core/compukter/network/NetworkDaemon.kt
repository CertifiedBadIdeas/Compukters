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
import compukter.filesystem.encodeUtf8
import compukter.io.IOException
import compukter.process.Ipc
import compukter.process.Message
import compukter.process.Process

/** A link has a private address, directory, ports, handle sequence and protocol timers. */
private class ManagedLink(val nic: Int, val address: Int, val prefix: Int, val gateway: Int, val dns: Int) {
    private var stack: IpStack? = null
    private var generation = 0L
    private var retry = -1L
    private var pending = ArrayList<ByteArray>()
    private var started = false
    private var busy = false
    private var requested = false
    private var retryWake = -1L
    private var finished = false
    private var readFrame = false
    private var work = ArrayList<ByteArray>()
    private var due = -1L
    private val protocols = LinkProtocols()

    fun enqueue(message: Message, id: Int) {
        if (pending.size < 8) pending.add(message.data)
        else protocols.problem(message.sender, id, "Network service busy")
    }

    private fun disconnect(reconnect: Boolean) {
        protocols.disconnect(stack, reconnect)
        stack = null
        due = -1L
    }

    private fun open(): IpStack {
        val net = IpStack(nic)
        net.managed = true
        if (address == 0) net.autoConfigure()
        else if (address == -1) Dhcp.acquire(net)
        else net.configure(address, prefix, gateway, dns)
        net.checkLink()
        protocols.connect(net)
        stack = net
        return net
    }

    // Only this task can read or mutate the active stack. Blocking transmission
    // and address acquisition suspend this link independently of other links.
    private fun turn(batch: ArrayList<ByteArray>, read: Boolean) {
        try {
            val net = stack ?: open()
            // Dispatch local calls (especially a handler's reply) before a blocking
            // write for another incoming request. Still read at least one ready frame.
            val local = batch.size > 0
            if (read && !local) net.pump(0) else net.checkLink()
            protocols.progressLink(net, batch)
            // Drain a bounded burst without a coordinator handoff per frame.
            // Never replay the IPC batch or keep queued local work waiting.
            if (read) {
                batch.clear()
                val consumed = if (local) 0 else 1
                for (i in consumed until 8) {
                    if (i > 0 && pending.size != 0) break
                    if (Process.isStopping || !net.pump(0, false)) break
                    // Yield after one additional reliable frame so the handler
                    // can drain the inbox even when the link is saturated.
                    val reliable = net.message != null
                    protocols.progressLink(net, batch)
                    if (reliable) break
                }
            }
            due = protocols.nextDeadline(net)
        } catch (failure: IOException) {
            val current = Network.generation(nic)
            disconnect(current != 0L && current != generation)
            generation = current
            protocols.dispatch(null, batch)
            retry = Network.tick + 10L
            due = retry
            if (!Process.isStopping) println(failure.message ?: "Network offline")
        }
    }

    // Completed Guest tasks retain their join handles for the process lifetime.
    // Keep a single worker and use the shared mailbox as a wakeup, never as the
    // source of truth for a handoff. Only the coordinator consumes messages.
    private fun workLoop() {
        val wake = NetworkEvents()
        while (!Process.isStopping) {
            if (requested) {
                requested = false
                turn(work, readFrame)
                work.clear()
                finished = true
                Ipc.send(Process.pid, byteArrayOf(0))
            } else {
                try {
                    wake.await()
                } catch (failure: IOException) {
                    Tasks.sleepTicks(1)
                }
                // Yield if another link or our own completion woke this worker.
                if (!requested) Tasks.sleepTicks(1)
            }
        }
    }

    private fun notifyWorker(now: Long): Long {
        Ipc.send(Process.pid, byteArrayOf(0))
        retryWake = now + 1L
        return retryWake
    }

    fun schedule(events: NetworkEvents, changed: Boolean, read: Boolean, now: Long): Long {
        if (busy && !finished) {
            // Mail may have been drained before the worker entered await().
            if (requested) return if (now >= retryWake) notifyWorker(now) else retryWake
            return -1L
        }
        if (busy || changed) {
            busy = false
            val token = events.watch(nic)
            if (generation != token) {
                disconnect(token != 0L)
                generation = token
                retry = -1L
            }
        }
        if (generation == 0L || now < retry) {
            protocols.dispatch(null, pending)
            pending.clear()
            // An unread frame during backoff would otherwise wake us continuously.
            if (now < retry) events.unwatch(nic)
            return due
        }
        if (retry >= 0L) {
            retry = -1L
            generation = events.watch(nic)
            if (generation == 0L) {
                disconnect(false)
                protocols.dispatch(null, pending)
                pending.clear()
                return -1L
            }
        }
        if (stack == null || read || pending.size > 0 || (due >= 0L && due <= now)) {
            val empty = work
            work = pending
            pending = empty
            events.unwatch(nic)
            readFrame = read
            finished = false
            busy = true
            requested = true
            if (!started) {
                started = true
                Tasks.launch { workLoop() }
            }
            return notifyWorker(now)
        }
        return due
    }
}

/** One IPC owner for all configured interfaces. */
public class NetworkDaemon {
    private val links = ArrayList<ManagedLink>()

    /** Address zero selects link-local probing, -1 selects DHCP. */
    public fun manage(nic: Int, address: Int, prefix: Int, gateway: Int, dns: Int) {
        require(nic in 0..2)
        for (link in links) require(link.nic != nic)
        links.add(ManagedLink(nic, address, prefix, gateway, dns))
    }

    private fun route() {
        for (i in 0 until 8) {
            val message = Ipc.receive(false) ?: return
            val b = message.payload()
            if (!NetProtocol.valid(b)) continue
            val nic = NetProtocol.takeRoute(b)
            val id = Wire.get32(b, 3)
            var found = false
            for (link in links) {
                if (link.nic == nic) {
                    link.enqueue(message, id)
                    found = true
                }
            }
            if (!found && b[2].toInt() != NetProtocol.RENAMED) {
                Ipc.send(message.sender, NetProtocol.packet(NetProtocol.ERROR, id, 0, 0, 0, encodeUtf8("Interface offline", "netd")))
            }
        }
    }

    public fun run() {
        if (!Ipc.bind(NetProtocol.name(0))) throw IOException("Network already managed")
        val events = NetworkEvents()
        try {
            var initial = true
            var ready = NetworkReady(0)
            while (!Process.isStopping) {
                if (ready.ipc) route()
                val now = Network.tick
                var deadline = -1L
                for (link in links) {
                    val due = link.schedule(events, initial || ready.linkChanged(link.nic), ready.readable(link.nic), now)
                    if (due >= 0L && (deadline < 0L || due < deadline)) deadline = due
                }
                initial = false
                try {
                    ready = if (deadline < 0L) events.await() else events.awaitUntil(deadline)
                } catch (failure: IOException) {
                    Tasks.sleepTicks(1)
                    initial = true
                    ready = NetworkReady(64)
                }
            }
        } finally {
            Ipc.unbind()
        }
    }
}
