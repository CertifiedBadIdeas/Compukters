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

import compukter.concurrent.Tasks
import compukter.filesystem.FileSystem
import compukter.filesystem.Path
import compukter.io.IOException
import compukter.network.MessageClient
import compukter.network.Messages
import compukter.network.Network
import compukter.network.Sockets
import compukter.process.Ipc
import compukter.process.Process

private fun watchFlag(value: String): Boolean = value == "--watch" || value == "-w"

private fun isInterfaceName(word: String): Boolean {
    for (nic in 0..8) if (Network.interfaceName(nic) == word) return true
    return false
}

private fun ping(args: Array<String>) {
    var watch = false
    var nic = -1
    var target = ""
    val probe = args[0] == "probe"
    for (i in 1 until args.size) {
        val word = args[i]
        if (watchFlag(word)) {
            require(!watch)
            watch = true
        } else if (i < args.size - 1 && isInterfaceName(word)) {
            require(nic < 0)
            nic = interfaceNumber(word)
        } else {
            require(target.isEmpty())
            target = word
        }
    }
    require(target.isNotEmpty() && !watchFlag(target))
    val numeric = target.indexOf('.') >= 0
    val address = if (numeric) ip(target) else 0
    if (watch) println("Watching " + target + " (Ctrl+C to stop)")
    // Keep request IDs distinct when a timed-out reply arrives during the next attempt.
    val sockets = Sockets()
    var window = 0
    while (true) {
        var delay = 20
        var active = nic
        try {
            if (active < 0) active = Network.defaultInterface()
            val client = MessageClient(sockets, active)
            val ticks = if (probe) {
                if (numeric) client.probe(address) else client.probe(target)
            } else if (numeric) client.ping(address) else client.ping(target)
            window = 0
            println((if (probe) "service reply from " else "reply from ") + target + " in " + ticks + " ticks")
        } catch (failure: IOException) {
            if (!watch) throw failure
            if (active == 2 && !probe) {
                // Spread retries from simultaneous watchers across the shared channel.
                if (window < 320) window = if (window == 0) 40 else window * 2
                val seed = Network.generation(active).toInt()
                delay += ((seed xor Network.tick.toInt()) and 0x7fffffff) % window
            }
            println(failure.message ?: "Network unavailable")
        }
        if (!watch) return
        Tasks.sleepTicks(delay)
    }
}

private fun device(nic: Int): String = Network.interfaceName(nic)

private fun radio(args: Array<String>) {
    val named = args.size > 1 && args[1].startsWith("wlan")
    val nic = if (named) interfaceNumber(args[1]) else 2
    val offset = if (named) 2 else 1
    if (args.size > offset) {
        val enable = args[offset] == "on"
        require((enable && args.size <= offset + 2) || (args[offset] == "off" && args.size == offset + 1))
        val channel = if (args.size == offset + 2) args[offset + 1].toIntOrNull() ?: 0 else 1
        require(channel in 1..255)
        if (enable && Ipc.lookup("system.netd") == 0) {
            if (Ipc.lookup("system.init") != 1 || !Ipc.sendText(1, "start\nnetd")) {
                throw IOException("init unavailable or busy")
            }
            while (true) {
                val reply = Ipc.receive()
                if (reply != null && reply.sender == 1) {
                    val status = reply.text()
                    if (!status.startsWith("netd running")) throw IOException(status)
                    break
                }
            }
        }
        Network.tuneRadio(nic, if (enable) channel else 0)
    }
    val current = Network.radioChannel(nic)
    println(device(nic) + if (current == 0) " off" else " channel " + current)
    if (current != 0 && args.size == offset) {
        val signal = Network.radioSignal(nic)
        println(if (signal == 0) "Last RX: none" else "Last RX: " + signal + "/100")
        println("Busy ticks: " + Network.radioBusyTicks(nic))
    }
}

private fun macText(address: Long): String {
    val digits = "0123456789abcdef"
    var text = ""
    var shift = 56
    while (shift >= 0) {
        val octet = ((address ushr shift) and 255L).toInt()
        if (shift < 56) text += ":"
        text += digits[octet ushr 4]
        text += digits[octet and 15]
        shift -= 8
    }
    return text
}

private fun inspect(nic: Int, routes: Boolean) {
    val name = device(nic)
    if (!routes) {
        if (Network.generation(nic) == 0L) println(name + " DOWN")
        else println(name + " UP mac " + macText(Network.mac(nic)))
    }
    try {
        val info = Sockets().info(nic)
        if (routes) {
            val mask = if (info.prefixLength == 0) 0 else -1 shl (32 - info.prefixLength)
            println(format(info.address and mask) + "/" + info.prefixLength + " dev " + name + " src " + format(info.address))
            if (info.gateway != 0 && (info.address ushr 16) != 43518) {
                println("default via " + format(info.gateway) + " dev " + name)
            }
        } else {
            println("  inet " + format(info.address) + "/" + info.prefixLength)
            if (info.gateway != 0) println("  gateway " + format(info.gateway))
            if (info.dns != 0) println("  dns " + format(info.dns))
            if (info.leaseUntil != 0L) println("  lease until tick " + info.leaseUntil)
            println("  sockets " + info.sockets)
        }
    } catch (failure: IOException) {
        println(name + " " + (failure.message ?: "Network unavailable"))
    }
}

private fun stats(args: Array<String>) {
    var nic = -1
    var watch = false
    for (i in 1 until args.size) {
        if (watchFlag(args[i])) {
            require(!watch)
            watch = true
        } else {
            require(nic < 0)
            nic = interfaceNumber(args[i])
        }
    }
    if (nic < 0) nic = Network.defaultInterface()
    val sockets = Sockets()
    while (!Process.isStopping) {
        val s = sockets.stats(nic)
        println(device(nic) + " netd  tick " + Network.tick)
        println("IPC calls " + s.calls + "  busy " + s.busy + "  peak batch " + s.peakBatch)
        println("IPC blocked reads " + s.blockedReads)
        println("Sockets " + s.sockets + "  queued " + s.queuedBytes + " B")
        println("Lookup pending " + s.resolving + "  timeouts " + s.lookupTimeouts)
        println("Cache hits " + s.cacheHits + "  misses " + s.cacheMisses)
        println("Outbox " + s.outgoing + "  bytes " + s.outgoingBytes)
        println("Submitted " + s.submitted + "  confirmed " + s.confirmed)
        println("Retries " + s.retries + "  expired " + s.expired)
        println("Duplicates " + s.duplicates)
        println("Full inbox " + s.inboxFull + "  outbox " + s.outboxFull)
        if (Network.isRadio(nic)) {
            println("Channel " + Network.radioChannel(nic) + "  busy ticks " + Network.radioBusyTicks(nic))
            val signal = Network.radioSignal(nic)
            println(if (signal == 0) "Last RX: none" else "Last RX: " + signal + "/100")
        }
        if (!watch) return
        Tasks.sleepTicks(20)
    }
}

private fun command(args: Array<String>) {
    require(args.size > 0)
    val action = args[0]
    if (action == "ifconfig" || action == "route") {
        require(args.size <= 2)
        val routes = args[0] == "route"
        if (args.size == 2) inspect(interfaceNumber(args[1]), routes)
        else {
            val mask = Network.installedMask
            for (nic in 0..8) if (mask and (1 shl nic) != 0) inspect(nic, routes)
        }
        return
    }
    if (action == "ping" || action == "probe") {
        ping(args)
    } else if (action == "stats") {
        stats(args)
    } else if (action == "radio") {
        radio(args)
    } else if (action == "name") {
        require(args.size <= 2)
        if (args.size == 2) Messages.setName(args[1])
        println("name " + Messages.name())
    } else if (action == "info" && args.size == 1) {
        println("name " + Messages.name())
        val nic = Network.defaultInterface()
        val info = Sockets().info(nic)
        println(device(nic) + " " + format(info.address) + "/" + info.prefixLength)
    } else if (action == "discover" && args.size <= 2) {
        val nic = if (args.size == 2) interfaceNumber(args[1]) else Network.defaultInterface()
        val hosts = MessageClient(Sockets(), nic).discover()
        println(device(nic) + " peers: " + hosts.size + " (self excluded)")
        for (peer in hosts) {
            val host = peer.info()
            println(host.name + " " + format(host.address))
            for (service in host.services) println("  " + host.name + "/" + service)
        }
    } else {
        configure(args)
    }
}

private fun configure(args: Array<String>) {
    require(args.size >= 2)
    val nic = interfaceNumber(args[1])
    val path = Path("/etc/netd" + nic + ".conf")
    val action = args[0]
    if (action == "off") {
        require(args.size == 2)
        FileSystem.writeText(path, "off\n")
        println("apply with service restart netd")
    } else if (action == "status") {
        require(args.size == 2)
        val mode = if (FileSystem.statOrNull(path) == null) "auto" else FileSystem.readText(path, 256).trim()
        println(args[1] + " saved " + if (mode == "off") mode else parseSettings(mode).text())
        val info = Sockets().info(nic)
        println("active " + format(info.address) + "/" + info.prefixLength + " sockets " + info.sockets)
        println("gateway " + format(info.gateway) + " dns " + format(info.dns))
        if (info.leaseUntil != 0L) println("lease until tick " + info.leaseUntil)
    } else if (action == "lookup") {
        require(args.size == 3)
        val value = Sockets().lookup(nic, args[2])
        println(if (value == 0) "not found" else format(value))
    } else {
        require((action == "static" && args.size in 3..5) ||
            ((action == "auto" || action == "dhcp") && args.size == 2))
        var text = action
        for (i in 2 until args.size) text += " " + args[i]
        val config = parseSettings(text)
        FileSystem.writeText(path, config.text() + "\n")
        println("saved " + args[1] + " " + config.text())
        println("apply with service restart netd")
    }
}

fun main(args: Array<String>) {
    try {
        command(args)
    } catch (failure: IllegalArgumentException) {
        println("invalid settings or arguments")
        println("net info | net name [NAME] | net discover [ethN|wlanN]\nnet radio [wlanN] [on [1-255]|off]\nnet probe [-w] [IFACE] HOST|IP\nnet stats [-w|--watch] [IFACE]")
        println("ifconfig [ethN|wlanN] | route [ethN|wlanN]")
        println("ping [-w|--watch] [IFACE] HOST|IP")
        println("net status|auto|dhcp|off ethN|wlanN")
        println("net static ethN IP/PREFIX [GATEWAY [DNS]]")
        println("net lookup ethN NAME")
        Process.exit(1)
    } catch (failure: Exception) {
        println(failure.message ?: "Network unavailable")
        Process.exit(1)
    }
}
