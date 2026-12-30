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
import compukter.network.NetworkDaemon
import compukter.network.Sockets
import compukter.process.Ipc
import compukter.process.Process

internal fun ip(text: String): Int {
    val parts = text.split('.')
    require(parts.size == 4)
    var result = 0
    for (part in parts) {
        require(part.length in 1..3)
        for (c in part) require(c in '0'..'9')
        val octet = part.toInt()
        require(octet in 0..255)
        result = (result shl 8) or octet
    }
    return result
}

internal fun format(n: Int): String =
    (n ushr 24).toString() + "." + ((n ushr 16) and 255) + "." + ((n ushr 8) and 255) + "." + (n and 255)

private class Settings(val address: Int, val prefix: Int, val gateway: Int, val dns: Int) {
    fun text(): String {
        if (address == 0) return "auto"
        if (address == -1) return "dhcp"
        return "static " + format(address) + "/" + prefix + " " + format(gateway) + " " + format(dns)
    }
}

private fun parse(text: String): Settings {
    if (text == "auto") return Settings(0, 0, 0, 0)
    if (text == "dhcp") return Settings(-1, 0, 0, 0)
    val words = text.split(' ')
    require(words.size in 2..4 && words[0] == "static")
    val parts = words[1].split('/')
    require(parts.size == 2)
    val address = ip(parts[0])
    val prefix = parts[1].toIntOrNull() ?: 0
    val gateway = if (words.size >= 3) ip(words[2]) else 0
    val dns = if (words.size == 4) ip(words[3]) else 0
    require(address != 0 && address != -1 && prefix in 1..32 && dns != -1)
    val mask = -1 shl (32 - prefix)
    require(gateway == 0 || (gateway != address && gateway != -1 && (gateway and mask) == (address and mask)))
    return Settings(address, prefix, gateway, dns)
}

private fun watchFlag(value: String): Boolean = value == "--watch" || value == "-w"

private fun isInterfaceName(word: String): Boolean {
    for (nic in 0..8) if (Network.interfaceName(nic) == word) return true
    return false
}

private fun ping(args: Array<String>) {
    var watch = false
    var nic = -1
    var target = ""
    val probe = args[0] == "net"
    val first = if (probe) 2 else 1
    for (i in first until args.size) {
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

internal fun interfaceNumber(name: String): Int {
    return Network.interfaceIndex("/dev/net/" + name)
}

private fun device(nic: Int): String = Network.interfaceName(nic)

private fun radio(args: Array<String>) {
    val named = args.size > 2 && args[2].startsWith("wlan")
    val nic = if (named) interfaceNumber(args[2]) else 2
    val offset = if (named) 3 else 2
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
    for (i in 2 until args.size) {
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

private fun simple(args: Array<String>) {
    if (args[0] == "ping" || (args.size >= 2 && args[1] == "probe")) {
        ping(args)
        return
    }
    require(args.size >= 2)
    if (args[1] == "stats") {
        stats(args)
    } else if (args[1] == "radio") {
        radio(args)
    } else if (args[1] == "name") {
        require(args.size <= 3)
        if (args.size == 3) Messages.setName(args[2])
        println("name " + Messages.name())
    } else if (args[1] == "info" && args.size == 2) {
        println("name " + Messages.name())
        val nic = Network.defaultInterface()
        val info = Sockets().info(nic)
        println(device(nic) + " " + format(info.address) + "/" + info.prefixLength)
    } else if (args[1] == "discover" && args.size <= 3) {
        val nic = if (args.size == 3) interfaceNumber(args[2]) else Network.defaultInterface()
        val hosts = MessageClient(Sockets(), nic).discover()
        println(device(nic) + " peers: " + hosts.size + " (self excluded)")
        for (peer in hosts) {
            val host = peer.info()
            println(host.name + " " + format(host.address))
            for (service in host.services) println("  " + host.name + "/" + service)
        }
    } else throw IllegalArgumentException("Invalid command")
}

private fun command(args: Array<String>) {
    if (args.size > 0 && args[0] == "remote") {
        remote(args)
        return
    }
    if (args.size > 0 && (args[0] == "ifconfig" || args[0] == "route")) {
        require(args.size <= 2)
        val routes = args[0] == "route"
        if (args.size == 2) inspect(interfaceNumber(args[1]), routes)
        else {
            val mask = Network.installedMask
            for (nic in 0..8) if (mask and (1 shl nic) != 0) inspect(nic, routes)
        }
        return
    }
    if (args.size > 0 && (args[0] == "net" || args[0] == "ping")) {
        simple(args)
        return
    }
    if (args.size == 1 && args[0] == "serve") {
        require(Process.parentPid == 1)
        val daemon = NetworkDaemon()
        val mask = Network.installedMask
        for (index in 0..8) {
            if (mask and (1 shl index) == 0) continue
            val file = Path("/etc/netd" + index + ".conf")
            try {
                val text = if (FileSystem.statOrNull(file) == null) "auto" else FileSystem.readText(file, 256).trim()
                if (text != "off") {
                    val cfg = parse(text)
                    daemon.manage(index, cfg.address, cfg.prefix, cfg.gateway, cfg.dns)
                }
            } catch (failure: Exception) {
                println(device(index) + " invalid settings")
            }
        }
        daemon.run()
        return
    }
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
        println(args[1] + " saved " + if (mode == "off") mode else parse(mode).text())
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
        val config = parse(text)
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
        println("netd status|auto|dhcp|off ethN|wlanN")
        println("netd static ethN IP/PREFIX [GATEWAY [DNS]]")
        println("netd lookup ethN NAME")
        Process.exit(1)
    } catch (failure: Exception) {
        println(failure.message ?: "Network unavailable")
        Process.exit(1)
    }
}
