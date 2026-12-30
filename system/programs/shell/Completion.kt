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

package compukter.system.shell

import compukter.filesystem.FileKind
import compukter.filesystem.FileSystem
import compukter.filesystem.FileSystemException
import compukter.filesystem.Path
import compukter.io.use
import compukter.concurrent.Tasks
import compukter.io.IOException
import compukter.process.Ipc
import compukter.process.Process

fun resolvePath(path: String): String = if (path.startsWith("/")) path else "/home/" + path

class ShellCompletion(val line: String, val cursor: Int, val choices: String)

private class Matches(val prefix: String, val width: Int) {
    var common = ""
    var count = 0
    var listing = ""
    private var columns = 0
    private var rows = 1

    fun add(value: String) {
        if (value.isEmpty() || value.length > 256 || !value.startsWith(prefix)) return
        for (c in value) if (c < ' ' || c.code == 127) return
        if (count == 0) {
            common = value
        } else {
            var n = 0
            while (n < common.length && n < value.length && common[n] == value[n]) n++
            if (n > 0 && n < common.length && common[n - 1].code in 55296..56319) n--
            common = common.substring(0, n)
        }
        count++
        // Bound scrollback even for a directory with many matching children.
        if (rows > 6) return
        if (columns > 0 && columns + 2 + value.length >= width) {
            listing += "\n"
            columns = 0
            rows++
        }
        if (rows > 6) {
            listing += "..."
        } else {
            if (columns > 0) {
                listing += "  "
                columns += 2
            }
            val label = if (value.length < width) value else value.substring(0, width - 4) + "..."
            listing += label
            columns += label.length
        }
    }

    fun options(values: String) {
        for (value in values.split(' ')) add(value)
    }

    fun paths(commands: Boolean) {
        var cut = prefix.length
        while (cut > 0 && prefix[cut - 1] != '/') cut--
        val base = prefix.substring(0, cut)
        val leaf = prefix.substring(cut)
        val path = resolvePath(base)
        directory(if (path == "/") path else path.substring(0, path.length - 1), base, leaf, commands)
        if (commands && cut == 0) directory("/bin", "", leaf, true)
    }

    private fun directory(path: String, base: String, leaf: String, commands: Boolean) {
        try {
            FileSystem.openDirectory(Path(path)).use { reader ->
                while (true) {
                    val child = reader.read() ?: break
                    val name = child.name ?: continue
                    if (commands && path == "/bin" && base.isEmpty() && name == "netd") continue
                    if (!name.startsWith(leaf) || (name.startsWith(".") && !leaf.startsWith("."))) continue
                    val info = FileSystem.statOrNull(child) ?: continue
                    if (info.kind == FileKind.DIRECTORY) {
                        if (path != "/bin" || base.isNotEmpty()) add(base + name + "/")
                    } else if (!commands || info.isExecutable) {
                        if (!commands || base.isNotEmpty() || !shellBuiltin(name)) add(base + name)
                    }
                }
            }
        } catch (failure: FileSystemException) {
            // A missing directory or a concurrent rename leaves the draft intact.
        } catch (failure: IllegalArgumentException) {
            // A partially typed path need not be valid yet.
        }
    }
}

private fun shellBuiltin(name: String): Boolean {
    for (word in shellBuiltins().split(' ')) if (name == word) return true
    return false
}

private fun shellBuiltins(): String =
    "cat clear echo help ifconfig ls mkdir mv net ping ps pwd remote rm route service stat"

private fun candidates(m: Matches, args: Array<String>, remote: Boolean) {
    if (args.size == 0) {
        if (remote) m.options("exit get put")
        m.options(shellBuiltins())
        m.paths(true)
        return
    }
    val interfaces = "eth0 eth1 eth2 eth3 eth4 wlan0 wlan1 wlan2 wlan3"
    val n = args.size
    val command = args[0]
    if (remote && (command == "get" || command == "put")) {
        if (n <= 2) m.paths(false)
        return
    }
    when (command) {
        "help" -> if (n == 1) m.options(shellBuiltins() + " cmatrix edit kotlinc vmbench")
        "net" -> {
            if (n == 1) m.options("auto dhcp discover info lookup name off probe radio static stats status")
            else if (n == 2 && args[1] == "radio") m.options("off on wlan0 wlan1 wlan2 wlan3")
            else if (n == 3 && args[1] == "radio" && args[2].startsWith("wlan")) m.options("off on")
            else if (n == 2 && args[1] == "discover") m.options(interfaces)
            else if (args[1] == "probe" || args[1] == "stats") {
                if (n == 2) m.options("--watch -w " + interfaces)
                else if (n == 3 && args[2].startsWith("-")) m.options(interfaces)
            } else if (n == 2) {
                when (args[1]) {
                    "auto", "dhcp", "lookup", "off", "static", "status" -> m.options(interfaces)
                }
            }
        }
        "ping" -> {
            if (n == 1) m.options("--watch -w " + interfaces)
            else if (n == 2 && args[1].startsWith("-")) m.options(interfaces)
        }
        "remote" -> if (n == 1) m.add("serve") else if (n == 2) m.options(interfaces)
        "ifconfig", "route" -> if (n == 1) m.options(interfaces)
        "service" -> {
            if (n == 1) m.options("add disable enable list logs restart start status stop")
            else if (n == 3 && args[1] == "add") m.paths(true)
            else if ((args[1] == "enable" || args[1] == "disable") && n == 2) m.add("--now")
        }
        "vmbench" -> if (n == 1) m.options("cpu redstone")
        "kotlinc" -> if (n == 2) m.add("-o") else if (n == 1 || (n == 3 && args[2] == "-o")) m.paths(false)
        "mkdir" -> {
            if (n == 1 && m.prefix.startsWith("-")) m.add("-p")
            if (n == 1 || (n == 2 && args[1] == "-p")) m.paths(false)
        }
        "ls", "cat", "stat", "edit", "rm" -> if (n == 1) m.paths(false)
        "mv" -> if (n <= 2) m.paths(false)
        "clear", "echo", "ps", "pwd" -> return
        else -> if (!liveChoices(m, args)) m.paths(false)
    }
}

private fun shellQuote(value: String, quoted: Boolean, close: Boolean): String {
    var needsQuotes = quoted
    for (c in value) if (c == ' ' || c == '"' || c == '\'' || c == '\\') needsQuotes = true
    if (!needsQuotes) return value
    var result = "\""
    for (c in value) {
        if (c == '"' || c == '\\') result += "\\"
        result += c
    }
    return if (close) result + "\"" else result
}

// A provider only returns candidate words. It cannot replace a command line.
private object Requests {
    var next = 0
}

private fun liveChoices(m: Matches, args: Array<String>): Boolean {
    val name = args[0]
    if (name.isEmpty() || name.length > 55) return false
    for (c in name) {
        if (c !in '0'..'9' && c !in 'a'..'z' && c !in 'A'..'Z' && c != '-' && c != '_' && c != '.') return false
    }
    val pid = Ipc.lookup("complete." + name)
    if (pid <= 1 || pid == Process.pid) return false
    val id = Requests.next++
    var request = "COMPLETE/1 " + id + "\n" + m.prefix
    for (arg in args) request += "\n" + arg
    try {
        if (!Ipc.sendText(pid, request)) return false
        for (tick in 0..6) {
            for (i in 0 until 8) {
                val response = Ipc.receive(false) ?: break
                if (response.sender != pid) continue
                val lines = response.text().split('\n')
                if (lines[0] != "CHOICES/1 " + id) continue
                for (j in 1 until lines.size) m.add(lines[j])
                return true
            }
            if (tick < 6) Tasks.sleepTicks(1)
        }
    } catch (failure: IOException) {
        return false
    }
    return false
}

fun localCompletion(line: String, cursor: Int, width: Int): ShellCompletion? {
    val word = ShellWord(cursor)
    val parsed = scanWords(line, word)
    if (parsed !is LexResult.Success) return null
    val m = Matches(word.prefix, width)
    candidates(m, parsed.words, false)
    return insertMatch(line, word, m)
}

// A remote prompt owns both ends of a copy. Never ask the server to complete a local path.
fun localTransfer(line: String, cursor: Int): Boolean {
    val parsed = scanWords(line, ShellWord(cursor))
    if (parsed !is LexResult.Success) return false
    val args = parsed.words
    return (args.size == 1 && args[0] == "put") || (args.size == 2 && args[0] == "get")
}

fun remoteChoices(line: String, cursor: Int, width: Int): String {
    if (line.length > 256 || cursor !in 0..line.length || width !in 8..256) return ""
    for (c in line) if (c < ' ') return ""
    val word = ShellWord(cursor)
    val parsed = scanWords(line, word)
    if (parsed !is LexResult.Success) return ""
    val m = Matches(word.prefix, width)
    candidates(m, parsed.words, true)
    if (m.count == 0) return ""
    return m.common + "\n" + (if (m.count > 1) m.listing else "")
}

fun insertRemote(line: String, cursor: Int, width: Int, response: String): ShellCompletion? {
    val sep = response.indexOf('\n')
    if (sep !in 0..256) return null
    for (c in response) if ((c < ' ' && c != '\n') || c.code == 127) return null
    val word = ShellWord(cursor)
    if (scanWords(line, word) !is LexResult.Success) return null
    val m = Matches(word.prefix, width)
    m.common = response.substring(0, sep)
    if (!m.common.startsWith(word.prefix)) return null
    m.listing = response.substring(sep + 1)
    m.count = if (m.listing.isEmpty()) 1 else 2
    return insertMatch(line, word, m)
}

private fun insertMatch(line: String, word: ShellWord, m: Matches): ShellCompletion? {
    val cursor = word.cursor
    if (m.count == 0) return null
    val choices = if (m.count > 1) m.listing else ""
    if (m.count > 1 && m.common == word.prefix) return ShellCompletion(line, cursor, choices)
    val quoted = word.start < line.length && (line[word.start] == '"' || line[word.start] == '\'')
    val finish = m.count == 1 && !m.common.endsWith("/")
    val close = finish || m.count == 1 || word.end < line.length
    var value = shellQuote(m.common, quoted, close)
    if (finish && word.end == line.length && word.start + value.length < 256) value += " "
    val updated = line.substring(0, word.start) + value + line.substring(word.end)
    if (updated.length > 256) return null
    var next = word.start + value.length
    if (!finish && close && value.endsWith("\"")) next--
    return ShellCompletion(updated, next, choices)
}
