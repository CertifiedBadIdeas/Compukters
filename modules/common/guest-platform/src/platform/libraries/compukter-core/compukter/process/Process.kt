/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package compukter.process

import compukter.filesystem.Path
import compukter.filesystem.decodeUtf8
import compukter.filesystem.encodeUtf8

public object Process {
    public val pid: Int get() = ProcessBindings.pid()
    public val parentPid: Int get() = ProcessBindings.parent()
    public val isStopping: Boolean get() = ProcessBindings.stopping()
    public fun list(): String = ProcessBindings.processes()

    /** Returns the new PID or a negative launch error. The caller continues running. */
    public fun spawn(path: Path): Int = spawn(path, arrayOf<String>())
    public fun spawn(path: Path, args: Array<String>): Int {
        val name = path.normalize().value
        val encoded = encodeArgs(args, 4096 - name.length) ?: return -7
        return ProcessBindings.spawn(name, encoded)
    }

    /** Only init can attach a new interactive process to the console. */
    public fun foreground(path: Path): Int = ProcessBindings.foreground(path.normalize().value, String(CharArray(2), 0, 2))

    /** -1 running, -2 unknown or expired, 0..255 exit code, higher codes for runtime failures. */
    public fun status(pid: Int): Int = ProcessBindings.status(pid)
    public fun kill(pid: Int): Boolean = ProcessBindings.kill(pid)
    public fun terminate(pid: Int): Boolean = ProcessBindings.terminate(pid)
    public fun log(pid: Int): String = ProcessBindings.log(pid)

    public fun run(path: Path): ProcessResult = run(path, arrayOf<String>())

    public fun run(
        path: Path,
        args: Array<String>,
    ): ProcessResult {
        if (path.value.length > 4096) {
            return ProcessResult.Failed(ProcessFailureReason.INVALID_PATH, "path exceeds the transport limit")
        }
        val canonicalPath = path.normalize().value
        val encodedArgs =
            encodeArgs(args, 4096 - canonicalPath.length)
                ?: return ProcessResult.Failed(ProcessFailureReason.LIMIT_EXCEEDED, "process arguments exceed the transport limit")
        val raw = ProcessBindings.run(canonicalPath, encodedArgs)
        if (raw >= 0) return ProcessResult.Exited(raw)
        return ProcessResult.Failed(failureReason(-raw), ProcessBindings.takeFailureDiagnostic())
    }

    /** Replaces this program and all its tasks. Only a failed launch returns to the caller. */
    public fun exec(path: Path): ProcessResult.Failed = exec(path, arrayOf<String>())

    public fun exec(
        path: Path,
        args: Array<String>,
    ): ProcessResult.Failed {
        if (path.value.length > 4096) {
            return ProcessResult.Failed(ProcessFailureReason.INVALID_PATH, "path exceeds the transport limit")
        }
        val canonicalPath = path.normalize().value
        val encodedArgs =
            encodeArgs(args, 4096 - canonicalPath.length)
                ?: return ProcessResult.Failed(ProcessFailureReason.LIMIT_EXCEEDED, "process arguments exceed the transport limit")
        val raw = ProcessBindings.exec(canonicalPath, encodedArgs)
        return ProcessResult.Failed(failureReason(-raw), ProcessBindings.takeFailureDiagnostic())
    }

    public fun exit(code: Int): Nothing = ProcessBindings.exit(code)
}

public sealed interface ProcessResult {
    public value class Exited(
        val code: Int,
    ) : ProcessResult

    public value class Failed(
        val reason: ProcessFailureReason,
        val diagnostic: String,
    ) : ProcessResult
}

public enum class ProcessFailureReason {
    INVALID_PATH,
    NOT_FOUND,
    ACCESS_DENIED,
    NOT_EXECUTABLE,
    INVALID_PROGRAM,
    INCOMPATIBLE,
    LIMIT_EXCEEDED,
    TRAPPED,
    VM_FAULT,
    HOST_FAILURE,
    IO_FAILURE,
}

private object ProcessBindings {
    external fun spawn(arg0: String, arg1: String): Int
    external fun foreground(arg0: String, arg1: String): Int
    external fun pid(): Int
    external fun status(arg0: Int): Int
    external fun kill(arg0: Int): Boolean
    external fun log(arg0: Int): String
    external fun bind(arg0: String): Boolean
    external fun lookup(arg0: String): Int
    external fun send(arg0: Int, arg1: ByteArray): Boolean
    external fun receive(arg0: Boolean): ByteArray
    external fun parent(): Int
    external fun endpoints(): String
    external fun processes(): String
    external fun terminate(arg0: Int): Boolean
    external fun stopping(): Boolean

    external fun run(
        path: String,
        encodedArgs: String,
    ): Int

    external fun exec(
        path: String,
        encodedArgs: String,
    ): Int

    external fun takeFailureDiagnostic(): String

    external fun exit(code: Int): Nothing
}

private fun failureReason(code: Int): ProcessFailureReason =
    when (code) {
        1 -> ProcessFailureReason.INVALID_PATH
        2 -> ProcessFailureReason.NOT_FOUND
        3 -> ProcessFailureReason.ACCESS_DENIED
        4 -> ProcessFailureReason.NOT_EXECUTABLE
        5 -> ProcessFailureReason.INVALID_PROGRAM
        6 -> ProcessFailureReason.INCOMPATIBLE
        7 -> ProcessFailureReason.LIMIT_EXCEEDED
        8 -> ProcessFailureReason.TRAPPED
        9 -> ProcessFailureReason.VM_FAULT
        10 -> ProcessFailureReason.HOST_FAILURE
        11 -> ProcessFailureReason.IO_FAILURE
        else -> ProcessBindings.exit(-1)
    }

private fun encodeArgs(
    args: Array<String>,
    maximumUnits: Int,
): String? {
    if (maximumUnits < 2) return null
    var size = 2
    var index = 0
    while (index < args.size) {
        val length = args[index].length
        if (length > maximumUnits - size - 2) return null
        size = size + 2 + length
        index = index + 1
    }

    val encoded = CharArray(size)
    encoded[0] = (args.size % 65536).toChar()
    encoded[1] = (args.size / 65536).toChar()
    var output = 2
    index = 0
    while (index < args.size) {
        val argument = args[index]
        encoded[output] = (argument.length % 65536).toChar()
        encoded[output + 1] = (argument.length / 65536).toChar()
        output = output + 2
        var input = 0
        while (input < argument.length) {
            encoded[output] = argument[input]
            output = output + 1
            input = input + 1
        }
        index = index + 1
    }
    return String(encoded, 0, encoded.size)
}

/** A single bounded mailbox per process. Names resolve to stable process identities. */
public object Ipc {
    public fun bind(name: String): Boolean = ProcessBindings.bind(name)
    public fun unbind() { ProcessBindings.bind("") }
    public fun lookup(name: String): Int = ProcessBindings.lookup(name)
    public fun endpoints(): String = ProcessBindings.endpoints()
    public fun send(pid: Int, bytes: ByteArray): Boolean {
        if (bytes.size == 0 || bytes.size > 4092) return false
        return ProcessBindings.send(pid, bytes)
    }

    public fun sendText(pid: Int, text: String): Boolean {
        if (text.length > 4092) return false
        return send(pid, encodeUtf8(text, "ipc"))
    }

    /** Returns null on an empty poll, a child exit, a second reader or a stop request. */
    public fun receive(): Message? = receive(true)
    public fun receive(block: Boolean): Message? {
        val data = ProcessBindings.receive(block)
        if (data.size < 4) return null
        return Message(data)
    }
}

public class Message internal constructor(public val data: ByteArray) {
    public val sender: Int get() {
        var result = 0
        for (i in 0 until 4) result = result * 256 + (data[i].toInt() and 255)
        return result
    }

    public fun payload(): ByteArray {
        val bytes = ByteArray(data.size - 4)
        data.copyInto(bytes, 0, 4, data.size)
        return bytes
    }

    public fun text(): String = decodeUtf8(payload(), "ipc")
}

/** Resolve once. A replacement process cannot silently inherit a client's descriptor. */
public class VirtualDevice private constructor(public val pid: Int, private val endpoint: String) {
    public fun write(bytes: ByteArray): Boolean = Ipc.lookup(endpoint) == pid && Ipc.send(pid, bytes)

    public companion object {
        public fun register(name: String): Boolean {
            if (name.length == 0 || name.length > 60) return false
            val c = name[0]
            if (c !in '0'..'9' && c !in 'a'..'z' && c !in 'A'..'Z') return false
            return Ipc.bind("dev." + name)
        }

        public fun open(path: String): VirtualDevice {
            require(path.startsWith("/dev/virtual/"))
            val endpoint = "dev." + path.removePrefix("/dev/virtual/")
            val pid = Ipc.lookup(endpoint)
            if (pid == 0) throw NoSuchElementException("Missing virtual device")
            return VirtualDevice(pid, endpoint)
        }
    }
}
