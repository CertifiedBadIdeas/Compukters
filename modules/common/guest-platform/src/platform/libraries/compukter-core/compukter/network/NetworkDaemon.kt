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
    // Only the coordinator writes the tail. A running turn owns the head,
    // even across a suspended frame write.
    private val pending = arrayOfNulls<ByteArray>(8)
    private var head = 0
    private var tail = 0
    private var started = false
    private var busy = false
    private var requested = false
    private var retryWake = -1L
    private var finished = false
    private var readFrame = false
    private val work = ArrayList<ByteArray>()
    private var due = -1L
    private val protocols = LinkProtocols()

    fun enqueue(message: Message, id: Int) {
        if (pending[tail] != null) {
            protocols.counters.busy++
            protocols.problem(message.sender, id, "Network service busy")
            return
        }
        pending[tail] = message.data
        tail = (tail + 1) % pending.size
    }

    // Consume only into an empty batch. Each message belongs to one turn.
    private fun takePending(limit: Int) {
        while (work.size < limit) {
            val message = pending[head] ?: return
            work.add(message)
            pending[head] = null
            head = (head + 1) % pending.size
        }
    }

    private fun rejectPending() {
        takePending(pending.size)
        protocols.dispatch(null, work)
        work.clear()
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

    private fun wiredTurn(net: IpStack, read: Boolean) {
        // A local reply or receive can wake the worker while its port
        // is unwatched. Poll wired input in that turn too, keeping the
        // same limits of eight local calls and eight frames.
        // With one link the same task also routes local IPC. Give it another
        // turn halfway through the 64-tick grace period, even under a
        // continuous stream of frames. Leave unread frames on the NIC.
        val started = Network.tick
        var remaining = pending.size - work.size
        val local = work.size > 0
        if (read && !local) net.pump(0) else net.checkLink()
        protocols.progressLink(net, work)
        work.clear()
        if (read || local) {
            val consumed = if (local) 0 else 1
            for (i in consumed until 8) {
                if (Process.isStopping) break
                while (remaining > 0 && pending[head] != null) {
                    net.checkLink()
                    takePending(remaining)
                    remaining -= work.size
                    protocols.progressLink(net, work)
                    work.clear()
                }
                if (i > 0 && (pending[head] != null || Network.tick - started >= 32L)) break
                if (!net.pump(0, false)) break
                protocols.progressLink(net, work)
            }
        }
        protocols.finishWiredLookups()
    }

    // The coordinator and the worker never enter a turn concurrently.
    private fun turn(read: Boolean) {
        try {
            val net = stack ?: open()
            if (Network.isRadio(nic)) {
                net.checkLink()
                protocols.progressLink(net, work)
                work.clear()
            } else wiredTurn(net, read)
            due = protocols.nextDeadline(net)
        } catch (failure: IOException) {
            val current = Network.generation(nic)
            disconnect(current != 0L && current != generation)
            generation = current
            protocols.dispatch(null, work)
            work.clear()
            // A detached interface must remain watched for its next generation.
            retry = if (current == 0L) -1L else Network.tick + 10L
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
                turn(readFrame)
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

    fun active(): Boolean = busy || generation != 0L || retry >= 0L

    fun schedule(events: NetworkEvents, changed: Boolean, read: Boolean, now: Long, alone: Boolean): Long {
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
            rejectPending()
            // An unread frame during backoff would otherwise wake us continuously.
            if (now < retry) events.unwatch(nic)
            return due
        }
        if (retry >= 0L) {
            retry = -1L
            generation = events.watch(nic)
            if (generation == 0L) {
                disconnect(false)
                rejectPending()
                return -1L
            }
        }
        if (stack == null || read || pending[head] != null || (due >= 0L && due <= now)) {
            takePending(pending.size)
            // A single established link can run in the event loop. Keep it
            // watched across the turn, including a suspended radio write.
            // Address acquisition and concurrent links need separate workers.
            if (alone && stack != null) {
                turn(read)
                if (retry >= 0L) events.unwatch(nic)
                return due
            }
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
        require(nic in 0..8)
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
                // Decide before scheduling any link. A second link may have
                // appeared in the same snapshot as traffic on the first one.
                var active = 0
                for (link in links) {
                    if (link.active() || ready.linkChanged(link.nic)) active++
                }
                val alone = !initial && active == 1
                for (link in links) {
                    val changed = initial || ready.linkChanged(link.nic)
                    val due = link.schedule(events, changed, ready.readable(link.nic), now, alone)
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
