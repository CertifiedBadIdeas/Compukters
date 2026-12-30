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
import compukter.io.Stderr
import compukter.io.use
import compukter.process.Process
import compukter.process.Ipc
import compukter.process.ProcessFailureReason
import compukter.process.ProcessResult
import compukter.terminal.Terminal

fun main(args: Array<String>) {
    if (args.size > 0) {
        dispatchWords(args)
        return
    }
    val editor = ShellEditor("> ") { line, cursor, width -> localCompletion(line, cursor, width) }
    while (true) {
        val command = editor.readCommand()
        if (command != null) dispatch(command)
    }
}

private fun dispatch(line: String) {
    when (val result = lex(line)) {
        is LexResult.Error -> Stderr.write(result.message + "\n")
        is LexResult.Success -> dispatchWords(result.words)
    }
}

private fun dispatchWords(words: Array<String>) {
    if (words.size == 0) return
    val command = words[0]
    when (command) {
        "help" -> {
            writeHelp(words)
        }

        "ps" -> {
            println("PID PPID MODE PATH")
            print(Process.list())
        }

        "service" -> service(words)

        "remote", "net", "ping", "ifconfig", "route" -> {
            val path = if (command == "remote") "/bin/remote" else "/bin/net"
            val args = if (command == "net" || command == "remote") words.copyOfRange(1, words.size) else words
            val result = Process.run(Path(path), args)
            if (result is ProcessResult.Failed) {
                Stderr.write(shellProcessDiagnostic(result, path) + "\n")
            }
        }

        "echo" -> {
            for (index in 1 until words.size) {
                if (index > 1) print(" ")
                print(words[index])
            }
            println()
        }

        "clear" -> {
            if (words.size == 1) Terminal.clear() else Stderr.write("usage: clear\n")
        }

        "pwd" -> {
            if (words.size == 1) println("/home") else Stderr.write("usage: pwd\n")
        }

        "ls" -> {
            if (words.size == 1) {
                writeList("/home")
            } else if (words.size == 2 && words[1].isNotEmpty()) {
                writeList(resolvePath(words[1]))
            } else {
                Stderr.write("usage: ls [path]\n")
            }
        }

        "stat" -> {
            if (words.size == 2 && words[1].isNotEmpty()) {
                writeStat(resolvePath(words[1]))
            } else {
                Stderr.write("usage: stat <path>\n")
            }
        }

        "cat", "mkdir", "mv", "rm" -> {
            executeFileCommand(words)
        }

        "" -> {
            Stderr.write("empty command\n")
        }

        else -> {
            executeExternal(words)
        }
    }
}

private fun executeExternal(words: Array<String>) {
    val command = words[0]
    val arguments = words.copyOfRange(1, words.size)
    var path =
        try {
            Path(resolvePath(command))
        } catch (failure: IllegalArgumentException) {
            Stderr.write("invalid path: $command\n")
            return
        }
    var result = Process.run(path, arguments)
    val fallback = shellFallbackPath(command, result)
    if (fallback.isNotEmpty()) {
        path = Path(fallback)
        result = Process.run(path, arguments)
    }
    val diagnostic = shellProcessDiagnostic(result, path.normalize().value)
    if (diagnostic.isNotEmpty()) {
        Stderr.write(diagnostic + "\n")
        // Keep the failure reason visible when a long stack trace scrolls it out of the fixed grid.
        val newline = diagnostic.indexOf('\n')
        if (newline >= 0 && newline < diagnostic.length - 1) {
            Stderr.write(diagnostic.substring(0, newline) + "\n")
        }
    }
}

fun shellFallbackPath(
    command: String,
    result: ProcessResult,
): String {
    if (command.isEmpty() || command.startsWith("/")) return ""
    if (result is ProcessResult.Failed && result.reason == ProcessFailureReason.NOT_FOUND) {
        return "/bin/" + command
    }
    return ""
}

private fun writeHelp(words: Array<String>) {
    if (words.size == 1) {
        println("help echo clear pwd ls stat cat mkdir mv rm")
        println("kotlinc edit vmbench cmatrix")
        println("service ps net ping ifconfig route remote")
        println("help <command> for usage")
        println("Relative paths start at /home; quote spaces.")
        println("Tab: complete, twice: list matches")
        println("Arrows: edit/history; Ctrl+U: clear line")
        println("Ctrl+C: cancel input or stop program")
        return
    }
    if (words.size != 2) {
        Stderr.write("usage: help [command]\n")
        return
    }
    val usage = commandUsage(words[1])
    if (usage.isEmpty()) {
        Stderr.write("no help for command: ${words[1]}\n")
    } else {
        println(usage)
    }
}

private fun commandUsage(command: String): String =
    when (command) {
        "help" -> "help [command]"
        "ps" -> "ps"
        "net" -> "net info | net name [NAME] | net discover [ethN|wlanN]\nnet radio [wlanN] [on [1-255]|off]\nnet probe [-w] [IFACE] HOST|IP\nnet stats [-w|--watch] [IFACE]\nnet status|auto|dhcp|off ethN|wlanN\nnet static ethN IP/PREFIX [GATEWAY [DNS]]\nnet lookup ethN NAME"
        "ifconfig" -> "ifconfig [ethN|wlanN]"
        "route" -> "route [ethN|wlanN]"
        "ping" -> "ping [-w|--watch] [IFACE] HOST|IP (Ctrl+C stops watch)"
        "remote" -> "remote serve [IFACE] | remote HOST [IFACE]\nTrusted networks only. Session: get put exit"
        "service" -> "service list | add NAME /path | start|stop|restart|status|logs NAME | enable|disable [--now] NAME"
        "echo" -> "echo [words...]"
        "clear" -> "clear"
        "pwd" -> "pwd"
        "ls" -> "ls [path]"
        "stat" -> "stat <path>"
        "cat" -> "cat <path> (UTF-8, at most 65536 bytes)"
        "mkdir" -> "mkdir [-p] <path>"
        "mv" -> "mv <source> <destination> (no overwrite)"
        "rm" -> "rm <path> (file or empty directory)"
        "kotlinc" -> "kotlinc <source.kt> [-o output]"
        "edit" -> "edit <path>"
        "cmatrix" -> "cmatrix [delay 1..20 ticks] (Ctrl+C exits)"
        "vmbench" -> "vmbench <cpu|redstone> <rounds 1..1000000>"
        else -> ""
    }

// A slash inserted by Tab denotes a directory, even if the entry changes before Enter.
private fun shellFile(path: String): Path {
    if (path == "/" || !path.endsWith("/")) return Path(path)
    val directory = Path(path.substring(0, path.length - 1))
    require(FileSystem.stat(directory).kind == FileKind.DIRECTORY)
    return directory
}

private fun executeFileCommand(words: Array<String>) {
    val command = words[0]
    val parents = command == "mkdir" && words.size > 1 && words[1] == "-p"
    val required = if (command == "mv" || parents) 3 else 2
    if (words.size != required || words[1].isEmpty() || (required == 3 && words[2].isEmpty())) {
        Stderr.write("usage: ${commandUsage(command)}\n")
        return
    }
    try {
        val path = shellFile(resolvePath(if (parents) words[2] else words[1]))
        when (command) {
            "cat" -> {
                val text = FileSystem.readText(path, 65536)
                var start = 0
                while (start < text.length) {
                    var end = if (text.length - start > 256) start + 256 else text.length
                    // Keep each stdout request bounded without splitting a Unicode scalar.
                    if (end < text.length && text[end - 1].code in 55296..56319) end--
                    print(text.substring(start, end))
                    start = end
                }
            }

            "mkdir" -> {
                if (parents) FileSystem.createDirectories(path) else FileSystem.createDirectory(path)
            }

            "mv" -> {
                FileSystem.move(path, Path(resolvePath(words[2])))
            }

            "rm" -> {
                FileSystem.delete(path)
            }
        }
    } catch (failure: FileSystemException) {
        Stderr.write("$command: ${failure.message ?: "filesystem error"}\n")
    } catch (failure: IllegalArgumentException) {
        Stderr.write("$command: invalid path\n")
    }
}

private fun writeList(path: String) {
    try {
        val entry = shellFile(path)
        if (FileSystem.stat(entry).kind == FileKind.FILE) {
            println(path)
        } else {
            FileSystem.openDirectory(entry).use { directory ->
                while (true) {
                    val child = directory.read() ?: break
                    println(child.name ?: "")
                }
            }
        }
    } catch (failure: FileSystemException) {
        Stderr.write((failure.message ?: "filesystem error") + "\n")
    } catch (failure: IllegalArgumentException) {
        Stderr.write("invalid path: $path\n")
    }
}

private fun writeStat(path: String) {
    try {
        val info = FileSystem.stat(shellFile(path))
        println(if (info.kind == FileKind.FILE) "file: $path" else "directory: $path")
    } catch (failure: FileSystemException) {
        Stderr.write((failure.message ?: "filesystem error") + "\n")
    } catch (failure: IllegalArgumentException) {
        Stderr.write("invalid path: $path\n")
    }
}

fun shellProcessDiagnostic(
    result: ProcessResult,
    path: String,
): String {
    if (result is ProcessResult.Exited) {
        if (result.code == 0) return ""
        if (result.code == 130) return "^C"
        return path + ": exited with an error"
    }
    if (result is ProcessResult.Failed) {
        if (result.diagnostic != "") return result.diagnostic
        if (result.reason == ProcessFailureReason.INVALID_PATH) return "invalid path: " + path
        if (result.reason == ProcessFailureReason.NOT_FOUND) return "command not found: " + path
        if (result.reason == ProcessFailureReason.ACCESS_DENIED) return "permission denied: " + path
        if (result.reason == ProcessFailureReason.NOT_EXECUTABLE) return "not executable: " + path
        if (result.reason == ProcessFailureReason.INVALID_PROGRAM) return "invalid executable: " + path
        if (result.reason == ProcessFailureReason.INCOMPATIBLE) return "incompatible program: " + path
        if (result.reason == ProcessFailureReason.LIMIT_EXCEEDED) return "process limit exceeded"
        if (result.reason == ProcessFailureReason.TRAPPED) return "program trapped: " + path
        if (result.reason == ProcessFailureReason.VM_FAULT) return "virtual machine fault"
        if (result.reason == ProcessFailureReason.HOST_FAILURE) return "host capability failed"
        return "I/O error: " + path
    }
    return "process failed"
}

private fun service(words: Array<String>) {
    val action = if (words.size > 1) words[1] else "list"
    val toggle = action == "enable" || action == "disable"
    val simple = action == "start" || action == "stop" || action == "restart" || action == "status" || action == "logs"
    val request =
        when {
            action == "list" && words.size <= 2 -> "list"
            (simple || toggle) && words.size == 3 -> action + "\n" + words[2]
            toggle && words.size == 4 && words[2] == "--now" -> action + "\n" + words[3] + "\n--now"
            toggle && words.size == 4 && words[3] == "--now" -> action + "\n" + words[2] + "\n--now"
            action == "add" && words.size == 4 -> "add\n" + words[2] + "\n" + words[3]
            else -> {
                println(commandUsage("service"))
                return
            }
        }
    if (Ipc.lookup("system.init") != 1 || !Ipc.sendText(1, request)) {
        println("init unavailable or busy")
        return
    }
    while (true) {
        val response = Ipc.receive()
        if (response != null && response.sender == 1) {
            println(response.text())
            return
        }
    }
}
