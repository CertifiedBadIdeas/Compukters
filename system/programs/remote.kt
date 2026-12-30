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
import compukter.filesystem.AtomicFileWriter
import compukter.filesystem.FileReader
import compukter.filesystem.FileSystem
import compukter.filesystem.Path
import compukter.io.IOException
import compukter.network.Datagram
import compukter.network.MessageClient
import compukter.network.Network
import compukter.network.Socket
import compukter.network.Sockets
import compukter.process.Process
import compukter.system.shell.LexResult
import compukter.system.shell.lex
import compukter.system.shell.ShellEditor
import compukter.system.shell.ShellCompletion
import compukter.system.shell.localCompletion
import compukter.system.shell.localTransfer
import compukter.system.shell.remoteChoices
import compukter.system.shell.insertRemote

// One outstanding request. Both peers retain a sequence number and the server
// replays its last reply so a retry never spawns a second process or writes twice.
private const val PORT = 4022
private const val VERSION = 2
private const val HEADER = 12
private const val HELLO = 1
private const val COMMAND = 2
private const val GET = 3
private const val PUT = 4
private const val NEXT = 5
private const val DATA = 6
private const val EXIT = 7
private const val OK = 8
private const val ERROR = 9
private const val COMPLETE = 10
private const val CONFIRM = 11
private const val CHUNK = 4000

private fun number(bytes: ByteArray, offset: Int): Int {
    var value = 0
    for (i in offset until offset + 4) value = (value shl 8) or (bytes[i].toInt() and 255)
    return value
}

private fun packet(session: Int, seq: Int, op: Int, body: ByteArray): ByteArray {
    require(body.size <= 4058 - HEADER)
    val bytes = ByteArray(HEADER + body.size)
    bytes[0] = 82
    bytes[1] = 84
    bytes[2] = VERSION.toByte()
    bytes[3] = op.toByte()
    for (i in 0..3) {
        bytes[7 - i] = (session ushr (8 * i)).toByte()
        bytes[11 - i] = (seq ushr (8 * i)).toByte()
    }
    body.copyInto(bytes, HEADER, 0, body.size)
    return bytes
}

private fun valid(bytes: ByteArray): Boolean =
    bytes.size >= HEADER && bytes[0].toInt() == 82 && bytes[1].toInt() == 84 && bytes[2].toInt() == VERSION

private fun body(bytes: ByteArray): ByteArray {
    val result = ByteArray(bytes.size - HEADER)
    bytes.copyInto(result, 0, HEADER, bytes.size)
    return result
}

// Text fields are UTF-16BE. File data is never converted to text.
private fun textBytes(value: String): ByteArray {
    val text = if (value.length > 2000) "[tail]\n" + value.substring(value.length - 1990) else value
    val result = ByteArray(text.length * 2)
    for (i in 0 until text.length) {
        result[i * 2] = (text[i].code ushr 8).toByte()
        result[i * 2 + 1] = text[i].code.toByte()
    }
    return result
}

private fun text(bytes: ByteArray): String {
    require(bytes.size % 2 == 0)
    val chars = CharArray(bytes.size / 2)
    for (i in 0 until chars.size) {
        chars[i] = (((bytes[2 * i].toInt() and 255) shl 8) or (bytes[2 * i + 1].toInt() and 255)).toChar()
    }
    return String(chars, 0, chars.size)
}

private fun path(name: String): Path {
    require(name.isNotEmpty())
    return Path(if (name.startsWith("/")) name else "/home/" + name).normalize()
}

private fun create(name: String): AtomicFileWriter {
    val dest = path(name)
    if (FileSystem.statOrNull(dest) != null) throw IOException("Destination exists")
    return FileSystem.openWrite(dest)
}

private fun words(line: String): Array<String> {
    when (val parsed = lex(line)) {
        is LexResult.Success -> return parsed.words
        is LexResult.Error -> throw IOException(parsed.message)
    }
}

private fun runLine(line: String): String {
    val args = words(line)
    require(args.size > 0)
    val cmd = args[0]
    val pid = when (cmd) {
        "ps", "pwd", "ls", "cat", "stat", "echo", "mkdir", "rm", "mv", "help" ->
            Process.spawn(Path("/bin/shell"), args)
        "net" -> Process.spawn(Path("/bin/net"), args.copyOfRange(1, args.size))
        "ping", "ifconfig", "route" -> Process.spawn(Path("/bin/net"), args)
        "remote", "shell", "edit", "clear" -> throw IOException("Interactive command unavailable")
        else -> {
            val file = path(cmd)
            val program = if (!cmd.startsWith("/") && FileSystem.statOrNull(file) == null) Path("/bin/" + cmd) else file
            Process.spawn(program, args.copyOfRange(1, args.size))
        }
    }
    if (pid <= 0) throw IOException("Cannot start " + cmd)
    val end = Network.tick + 200
    while (Process.status(pid) == -1) {
        if (Network.tick >= end) {
            Process.kill(pid)
            throw IOException("Command timed out")
        }
        Tasks.sleepTicks(1)
    }
    val status = Process.status(pid)
    val output = Process.log(pid)
    return if (status == 0) output else output + "\nExit " + status
}

private class Transfer {
    private var reader: FileReader? = null
    private var writer: AtomicFileWriter? = null

    fun close() {
        reader?.close()
        reader = null
        writer?.close()
        writer = null
    }

    fun handle(op: Int, payload: ByteArray): ByteArray {
        if (op != NEXT && op != DATA) close()
        when (op) {
            COMPLETE -> {
                if (payload.size !in 4..516) return ByteArray(0)
                val header = number(payload, 0)
                return textBytes(remoteChoices(text(payload).substring(2), header and 65535, header ushr 16))
            }
            COMMAND -> return textBytes(runLine(text(payload)))
            GET -> reader = FileSystem.openRead(path(text(payload)))
            PUT -> writer = create(text(payload))
            NEXT -> {
                val chunk = (reader ?: throw IOException("No download")).read(CHUNK)
                if (chunk.size == 0) close()
                return chunk
            }
            DATA -> {
                val file = writer ?: throw IOException("No upload")
                if (payload.size == 0) {
                    file.commit()
                    writer = null
                } else file.write(payload)
            }
            EXIT -> return ByteArray(0)
            else -> throw IOException("Invalid operation")
        }
        return ByteArray(0)
    }
}

private fun isHello(d: Datagram): Boolean {
    val b = d.payload
    return b.size == HEADER && valid(b) && b[3].toInt() == HELLO && number(b, 8) == 0
}

private fun sameSession(a: Datagram, b: Datagram): Boolean =
    a.source == b.source && a.peer == b.peer && a.port == b.port && number(a.payload, 4) == number(b.payload, 4)

// Do not let a delayed retry put a superseded request back on screen.
private class Requests(initial: Datagram) {
    var current = initial
    private val retired = ArrayList<Datagram>()

    fun replace(d: Datagram): Boolean {
        if (!isHello(d) || d.source != current.source || d.peer != current.peer || sameSession(current, d)) return false
        for (old in retired) if (sameSession(old, d)) return false
        if (retired.size == 16) retired.removeAt(0)
        retired.add(current)
        current = d
        return true
    }
}

// Keep receiving while the operator compares the numbers. A line started for
// one request must never authorize its replacement, even on the same machine.
private fun approve(socket: Socket, requests: Requests): Datagram? {
    while (true) {
        val shown = requests.current
        val token = number(shown.payload, 4)
        println("Client " + format(shown.source) + " #" + token)
        println("Full control, no encryption. Allow? Type yes")
        var reading = true
        val monitor = Tasks.launch {
            while (reading) {
                val d = socket.receive(10) ?: continue
                if (requests.replace(d)) {
                    println("Request changed to #" + number(d.payload, 4) + ". Press Enter to review.")
                }
            }
        }
        val answer = try {
            readln()
        } finally {
            reading = false
            monitor.join()
        }
        if (requests.current !== shown) {
            println("Check the new number before approving.")
            continue
        }
        if (answer != "yes") {
            socket.send(shown.source, shown.port, packet(token, 0, ERROR, textBytes("Access denied")))
            return null
        }
        return shown
    }
}

private fun serve(socket: Socket) {
    println("Waiting for one client (Ctrl+C stops)")
    var first: Datagram
    while (true) {
        first = socket.receive(600) ?: throw IOException("No connection")
        if (isHello(first)) break
    }
    val requests = Requests(first)
    while (true) {
        val hello = approve(socket, requests) ?: return
        val token = number(hello.payload, 4)
        val accepted = packet(token, 0, OK, ByteArray(0))
        socket.send(hello.source, hello.port, accepted)
        // The client may have left while the operator was reading the prompt.
        // Require a round trip before granting access or starting the idle timer.
        val until = Network.tick + 600
        while (true) {
            val left = (until - Network.tick).toInt()
            if (left <= 0) throw IOException("Client did not confirm")
            val next = socket.receive(left) ?: throw IOException("Client did not confirm")
            val b = next.payload
            if (b.size != HEADER || !valid(b)) continue
            if (!sameSession(hello, next)) {
                if (requests.replace(next)) {
                    println("Request changed. Check the new number.")
                    break
                }
                continue
            }
            if (isHello(next)) socket.send(hello.source, hello.port, accepted)
            if (b[3].toInt() == CONFIRM && number(b, 8) == 1) {
                session(socket, hello)
                return
            }
        }
    }
}

private fun session(socket: Socket, hello: Datagram) {
    val token = number(hello.payload, 4)
    var seq = 1
    var reply = packet(token, seq, OK, ByteArray(0))
    socket.send(hello.source, hello.port, reply)
    println("Remote session active (Ctrl+C stops)")
    val transfer = Transfer()
    var deadline = Network.tick + 2400
    try {
        while (Network.tick < deadline) {
            val left = (deadline - Network.tick).toInt()
            if (left <= 0) break
            val d = socket.receive(left) ?: break
            val b = d.payload
            if (!valid(b) || !sameSession(hello, d)) continue
            val id = number(b, 8)
            val op = b[3].toInt()
            if (id == seq + 1) {
                seq = id
                reply = try {
                    packet(token, seq, OK, transfer.handle(op, body(b)))
                } catch (failure: Exception) {
                    transfer.close()
                    packet(token, seq, ERROR, textBytes(failure.message ?: "Remote error"))
                }
                deadline = Network.tick + 2400
            }
            if (id == seq) {
                socket.send(hello.source, hello.port, reply)
                if (op == EXIT) return
            }
        }
        println("Session expired")
    } finally {
        transfer.close()
    }
}

private class Client(private val socket: Socket, private val address: Int) {
    val token = Network.tick.toInt() xor (Process.pid shl 16)
    private var seq = 0

    fun request(op: Int, payload: ByteArray): ByteArray {
        val id = seq++
        val bytes = packet(token, id, op, payload)
        for (attempt in 0..3) {
            socket.send(address, PORT, bytes)
            val deadline = Network.tick + (if (op == HELLO || op == COMMAND) 240 else 40)
            while (true) {
                val left = (deadline - Network.tick).toInt()
                if (left <= 0) break
                val d = socket.receive(left) ?: break
                val b = d.payload
                if (d.source != address || d.port != PORT || !valid(b)) continue
                if (number(b, 4) != token || number(b, 8) != id) continue
                if (b[3].toInt() == OK) return body(b)
                if (b[3].toInt() == ERROR) throw IOException(text(body(b)))
            }
        }
        throw IllegalStateException("Remote timeout, check the last operation")
    }

    fun copy(args: Array<String>) {
        if (args.size !in 2..3) throw IOException("get/put SOURCE [DEST]")
        val source = args[1]
        val dest = if (args.size == 3) args[2] else path(source).name ?: throw IOException("Missing name")
        var count = 0
        if (args[0] == "put") {
            val input = FileSystem.openRead(path(source))
            try {
                request(PUT, textBytes(dest))
                while (true) {
                    val chunk = input.read(CHUNK)
                    request(DATA, chunk)
                    if (chunk.size == 0) break
                    count += chunk.size
                }
            } finally {
                input.close()
            }
        } else {
            val output = create(dest)
            try {
                request(GET, textBytes(source))
                while (true) {
                    val chunk = request(NEXT, ByteArray(0))
                    if (chunk.size == 0) break
                    output.write(chunk)
                    count += chunk.size
                }
                output.commit()
            } finally {
                output.close()
            }
        }
        println("Copied " + count + " bytes")
    }

    private fun complete(line: String, cursor: Int, width: Int): ShellCompletion? {
        if (localTransfer(line, cursor)) return localCompletion(line, cursor, width)
        val query = textBytes("  " + line)
        query[0] = (width ushr 8).toByte()
        query[1] = width.toByte()
        query[2] = (cursor ushr 8).toByte()
        query[3] = cursor.toByte()
        return try {
            insertRemote(line, cursor, width, text(request(COMPLETE, query)))
        } catch (failure: IOException) {
            null
        }
    }

    fun run() {
        println("Waiting for approval #" + token)
        request(HELLO, ByteArray(0))
        request(CONFIRM, ByteArray(0))
        println("Connected. get put exit or command")
        val editor = ShellEditor("remote> ") { line, cursor, width -> complete(line, cursor, width) }
        while (true) {
            val line = editor.readCommand() ?: continue
            try {
                val args = words(line)
                if (args.size == 0) continue
                when (args[0]) {
                    "exit" -> {
                        request(EXIT, ByteArray(0))
                        return
                    }
                    "get", "put" -> copy(args)
                    else -> println(text(request(COMMAND, textBytes(line))))
                }
            } catch (failure: IOException) {
                println(failure.message ?: "Command failed")
            }
        }
    }
}

fun main(args: Array<String>) {
    try {
        remote(args)
    } catch (failure: IllegalArgumentException) {
        println("invalid settings or arguments")
        Process.exit(1)
    } catch (failure: Exception) {
        println(failure.message ?: "Network unavailable")
        Process.exit(1)
    }
}

private fun remote(args: Array<String>) {
    if (args.size !in 1..2) {
        println("remote serve [IFACE] | remote HOST [IFACE]")
        return
    }
    val nic = if (args.size == 2) interfaceNumber(args[1]) else Network.defaultInterface()
    val sockets = Sockets()
    val target = args[0]
    val server = target == "serve"
    val address = if (server) 0 else if (target.indexOf('.') >= 0) ip(target)
        else MessageClient(sockets, nic).resolveHost(target)
    val socket = sockets.bind(nic, if (server) PORT else 0)
    try {
        if (server) serve(socket) else Client(socket, address).run()
    } finally {
        socket.close()
    }
}
