---
layout: default
title: Guest filesystem
description: Portable paths, binary I/O, UTF-8 text and atomic file replacement.
section: developers
permalink: /FILESYSTEM/
---

# Guest filesystem

Guest programs pass `compukter.filesystem.Path` values to `compukter.filesystem.FileSystem`. Path is an
immutable lexical `value class` backed by a String. Constructing it, comparing it, or resolving a child
never accesses storage or submits a native request. FileSystem owns access to the current computer's virtual storage. Rust owns the files,
permissions and persistence. The disk is private persistent storage: `/boot/init` starts the computer, `/bin` contains writable system utilities, and `/home` holds user files.
The API uses its own types and has no JVM filesystem classes, host paths, working directory, symlinks or
platform-dependent separators.

## Paths and ordinary operations

```kotlin
import compukter.filesystem.Path
import compukter.filesystem.FileSystem

fun main() {
    val directory = Path("/home/notes")
    FileSystem.createDirectories(directory)
    val note = directory.resolve("hello.txt")
    FileSystem.writeText(note, "Hello, 世界!\n")
    println(FileSystem.readText(note))
    println(FileSystem.stat(note).sizeBytes)
    for (entry in FileSystem.list(directory)) println(entry.name)
}
```

`String.toPath()` is available with an explicit `import compukter.filesystem.toPath`:

```kotlin
val note = "/home/notes/hello.txt".toPath()
```

It delegates to `Path(this)`, uses the same syntax validation and never accesses storage.
Path equality and hashing compare path values; `toString()` returns the path string. Nullable paths,
`Any`, arrays and collections retain the nominal Path type through managed boxing. Direct typed calls use
the inline value layout. Path has no object identity or generated data-class `copy()` / `component1()` members.

Paths retain their exact absolute spelling, including `.` and `..`. Empty components, trailing slashes
except `/`, NUL and malformed Unicode are rejected with `IllegalArgumentException` by pure Guest syntax
validation. `resolve` accepts a relative path against an explicit base and preserves dot components.
`name` and `parent` are lexical and are null for `/`; equality compares spelling rather than file identity.

`normalize()` removes `.` and cancels a preceding component with `..`, without accessing storage.
Attempts to ascend above `/` stay at `/`, so `/../../home/./notes` normalizes to `/home/notes`.
Names such as `.hidden`, `...` and `..name` remain ordinary names. Normalization does not require any
intermediate directory to exist and is idempotent:

```kotlin
val input = Path("/home/projects/.././config.txt")
val canonical = input.normalize() // /home/config.txt
// input.value is still /home/projects/.././config.txt
FileSystem.writeText(input, "configuration") // operates on /home/config.txt
```

Path values do not carry storage identity, permissions, existence or size limits. Every FileSystem operation
normalizes its input before submitting a native request. Recursive directory creation traverses the normalized
ancestors; directory snapshots return normalized child paths. FileSystem checks the original input's
4096 UTF-16-unit transport bound before normalization, even if cancellation would shorten it. The native
parser additionally enforces limits on the canonical path: 4096 UTF-8 path bytes, 255-byte components and
depth 64 by default. A syntactically valid Path exceeding those limits can still be constructed; a storage
operation on it throws typed `INVALID_PATH`.

### Native and host boundary

Normalization grants no permissions. Rust independently admits only canonical absolute virtual paths;
a direct native request containing `.` or `..` is rejected. Native capability checks compare components
of the normalized target; normalization never broadens the granted capability.
A path such as `/home/../../etc/passwd` normalizes to `/etc/passwd` in the virtual namespace, inside the private computer filesystem. It never addresses the host OS filesystem. Guest names are stored in the virtual tree;
host persistence addresses computer IDs and content objects rather than appending guest path strings
to a host directory. There are no guest symlinks or OS-dependent separators in this contract.

`FileSystem.stat(path)` returns `FileInfo(kind, sizeBytes, revision, isExecutable)`. `FileKind` distinguishes files and
directories; the revision is an opaque token for comparison. `FileSystem.statOrNull(path)` returns null only for a missing
entry. `FileSystem.createDirectory(path)` creates one directory; `FileSystem.createDirectories(path)` creates missing ancestors through
separate atomic operations and succeeds for an existing directory. `FileSystem.delete(path)` removes a file or an empty
directory; `FileSystem.deleteIfExists(path)` returns false only for absence. Neither recursively deletes children.
`FileSystem.move(source, destination)` fails if the destination exists; `FileSystem.move(source, destination, true)` requests replacement.
Native mount and permission restrictions still apply. Source and destination paths are transmitted separately.

## Optional Path extensions

Separately imported functions in `compukter.io.path` delegate to FileSystem. They do not change Path's
members or attach a filesystem to its value. For example:

```kotlin
import compukter.filesystem.Path
import compukter.io.path.readText
import compukter.io.path.writeText

fun main() {
    val note = Path("/home/note.txt")
    note.writeText("Explicitly imported I/O convenience")
    println(note.readText())
}
```

The extension package also exposes metadata, directory and resource operations. Its failure, quota,
snapshot and atomicity contracts are exactly those of the corresponding FileSystem operations.

## Binary and text convenience functions

`FileSystem.readBytes(path, maximumBytes = 65536)` reads an entire immutable snapshot into a Guest `ByteArray`.
`FileSystem.writeBytes(path, bytes)` replaces the entire destination atomically, creating it if absent. `FileSystem.readText` and
`FileSystem.writeText` use strict UTF-8: malformed bytes, overlong encodings, surrogate scalars and unpaired source
surrogates produce `FileSystemException` with `INVALID_UTF8`. No charset registry, platform encoding or
newline conversion is involved. U+0000 is valid in file contents.

The read bound is an encoded byte count, independent of UTF-16 text length and Guest heap capacity. Larger
whole-file reads need an explicit bound. These conveniences allocate the complete result and may exhaust
the Guest heap; use a reader for larger files. Ordinary VM memory, execution and cancellation limits remain
in force. The default filesystem allows files up to 8 MiB and 64 MiB of persistent logical data.

## Reading lines

`FileSystem.readLines(path, maximumBytes = 65536)` returns all lines from one immutable snapshot as a
`List<String>`. The byte limit covers the entire encoded file, including delimiters, and is checked before
collecting lines. A result can still exhaust Guest heap capacity.

`FileSystem.useLines(path, maximumLineBytes = 65536) { lines -> … }` processes a lazy `Sequence<String>`.
The reader closes on normal completion, callback failure and non-local return; callback failures take
precedence over cleanup failures, like `Closeable.use`. The inline callback has an `EXACTLY_ONCE` contract.
Both operations also have explicitly imported `compukter.io.path.readLines` / `useLines` conveniences:

```kotlin
import compukter.filesystem.FileSystem
import compukter.filesystem.toPath
import compukter.io.path.useLines
import kotlin.sequences.filter
import kotlin.sequences.take
import kotlin.sequences.toList

fun main() {
    val log = "/home/log.txt".toPath()
    val firstMatches = log.useLines(maximumLineBytes = 4096) { lines ->
        lines.filter { it.startsWith("ERROR") }.take(10).toList()
    }
    for (line in firstMatches) println(line)
}
```

Lines use strict UTF-8, including scalars split across native transfer chunks. LF, CRLF and CR are
recognized and removed; mixed delimiters work in one file. Empty files return no lines. An ending delimiter
terminates its preceding line without adding another empty line; `"\n"` is one empty line and `"\n\n"`
is two. A final unterminated line is returned. BOM and U+0000 are ordinary content.

The streaming limit counts encoded bytes in each line, excluding delimiters; it does not limit the entire
file. Zero permits empty lines. Negative bounds throw `IllegalArgumentException`; an oversized line throws
`FileSystemException(QUOTA_EXCEEDED)`. Invalid consumed UTF-8 throws `INVALID_UTF8`. Decoding is lazy:
`take(1)` can finish before invalid or oversized later lines. Reads may fetch later bytes into one bounded
native-transfer chunk, but do not decode them. The iterator retains that chunk, a reusable bounded line
buffer and at most one prepared line; it never retains the full file or previous lines. Collecting or retaining
strings inside the callback still consumes ordinary Guest heap capacity.

`FileReader.lineSequence(maximumLineBytes = 65536)` exposes the same iteration for callers managing a reader
with `use`. It starts at the current snapshot cursor and does not close the reader automatically. Each
sequence can be traversed only once; a second traversal throws `IllegalStateException`. Do not interleave
binary reads or multiple line sequences on one reader, because a line iterator owns read-ahead bytes.
Closed-reader access throws typed `CLOSED`, including through an escaped sequence or an iterator that has
already prepared a line. Do all scoped processing inside `useLines`; returning its lazy sequence does not
extend the resource lifetime. File replacement after open does not affect the captured snapshot.

## Sequential reads and atomic writes

```kotlin
import compukter.filesystem.Path
import compukter.filesystem.FileSystem
import compukter.io.use

fun main() {
    FileSystem.openRead(Path("/home/source.bin")).use { reader ->
        FileSystem.openWrite(Path("/home/copy.bin")).use { writer ->
            while (true) {
                val bytes = reader.read()
                if (bytes.size == 0) break
                writer.write(bytes)
            }
            writer.commit()
        }
    }
}
```

`FileReader` pins the content observed at open time. Replacement, rename, deletion or path reuse never
redirect it to another file. Its `sizeBytes` describes that snapshot. `read(maximumBytes = 4095)` advances
sequentially and accepts 1..4095 bytes; an empty array means EOF. Calls remain bounded even when the file
is larger than a host message. There is no implicit seek or live view.

`AtomicFileWriter` owns an append-only private draft. `write` divides supplied arrays into bounded transfers;
`commit` performs one guarded native replacement and consumes the writer. Opening, writing, closing,
hibernating and exiting a program do not publish a draft. If the destination changes after open, commit
fails with `BUSY`; reopening starts with the current revision. This guard covers open-to-commit; it does not
automatically compare against a stat or read performed before opening the writer. Any failed native append poisons the draft,
so catching that failure and calling commit cannot publish a prefix. Close it and open a new writer to retry.
Writes create ordinary non-executable files; executable installation stays behind compiler/deployment APIs.
Atomicity describes publication in the virtual filesystem. Disk durability follows the world store
[flush/save lifecycle]({{ '/ARCHITECTURE/persistence/' | relative_url }}); commit is not a Guest fsync control.

Readers, writers and directory readers implement `compukter.io.Closeable`. `close()` is idempotent; other
operations on a closed resource throw `CLOSED`. `use` closes after success or failure. If both the body and
cleanup throw, the body exception wins; Guest `Throwable` does not currently expose suppressed exceptions.
A successful writer commit counts as close, so the surrounding `use` does not publish or commit twice.

## Directory snapshots and lifetime

`FileSystem.openDirectory(path)` captures sorted child names. `DirectoryReader.read()` returns a child `Path` or null at
the end; later mutations do not alter that snapshot. The returned paths can independently become absent.
`FileSystem.list(path, maximumEntries = 256)` collects a bounded list from this same contract. Use `FileSystem.openDirectory(path).use`
when visiting a larger directory without collecting every Path in the Guest heap.

Resources belong to the foreground program and can be shared by its cooperative tasks. A suspended parent
keeps its resources; child completion releases only the child's resources. Root completion, traps and
shutdown also release resources, aborting unpublished drafts. Resource IDs cannot alias closed resources.
The default native bounds allow at most 256 transfer resources across all live programs and 64 MiB of
retained snapshot/draft storage, independently of the persistent logical quota. Transfer capacity is included
in resource observations. Smaller filesystem configuration limits still apply.

Hibernation preserves snapshot content, read/directory positions, private draft bytes, poisoned state and
revision guards. Restoration validates the resources before executing Guest instructions. Cold boot and
explicit reboot release them and retain only published files. This contract uses filesystem capability ABI 2,
`compukter:core` 4.0.0, native ABI 23 and logical checkpoint schema 3. Checkpoints from native ABI 22 or
earlier cold boot retaining `/home`.

## Errors and migration from the old facade

`FileSystemException` extends `compukter.io.IOException` and exposes `reason`, `path`, and `operation`.
`FileSystemError` distinguishes invalid paths, absence, collisions, directory errors, permissions/read-only
storage, stale or closed resources, quota exhaustion, busy/conflicting entries, storage faults and invalid UTF-8.
Invalid API arguments such as negative collection bounds or an out-of-range read chunk throw
`IllegalArgumentException`. VM quota exhaustion and cancellation are not filesystem-domain errors.

The 0.6.0 source API deliberately removes `FileSystem.stat/list/readText/writeText(String, ...)` without
compatibility wrappers. Pass Path values to FileSystem, inspect FileInfo instead of integer kind/status
codes, and iterate child Paths instead of splitting a NUL-delimited string. Writes return Unit and throw typed
errors. Path has no storage methods; optional separately imported extensions delegate to FileSystem.
Existing native filesystem ABI 1 remains admitted for historical executable artifacts; new Guest
source and libraries emit ABI 2. Dependent platform/addon inputs must rebuild against the new module identity.

Executable support and automated evidence are recorded in
[Guest platform support]({{ '/GUEST-PLATFORM-SUPPORT/#filesystem-facade' | relative_url }}).

## Design lessons from File and NIO.2

The [JSR-203 rationale](https://jcp.org/en/jsr/detail?id=203) and
[Oracle's legacy File guide](https://docs.oracle.com/javase/tutorial/essential/io/legacy.html) identify
ambiguous errors, inconsistent path/rename behavior, inefficient metadata access and directory scalability
as reasons for a new filesystem API. This API applies those lessons to bounded Guest storage:

| Design concern | Guest contract |
| --- | --- |
| Path versus storage | Pure Path values; explicit FileSystem operations; separately imported conveniences. |
| Ambiguous failure values | Typed exceptions; statOrNull returns null only for NOT_FOUND, and deleteIfExists returns false only for absence. |
| Multiple metadata requests | One typed FileInfo response; metadata describes an observation, not a future guarantee. |
| Large files and directories | Bounded whole-file/collection convenience, closeable readers and directory cursors; native directory snapshots still allocate bounded storage. |
| Check-then-act races | Native operations check permissions and limits at action time; snapshots pin content and write commit checks its revision guard. |
| Partial destructive writes | Private atomic drafts, explicit commit, close aborts; createDirectories is explicitly a sequence of separate atomic operations. |
| Platform-specific behavior | One documented separator and strict UTF-8; no implicit host working directory or OS-dependent path/charset rules. |

NIO.2 remains a reference rather than a complete template. Its
[Path](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/Path.html) is associated
with a filesystem provider and has some storage operations. Its
[Files.exists](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/Files.html#exists(java.nio.file.Path,java.nio.file.LinkOption...))
can return false for indeterminate access, and prechecks can become stale immediately. Its
[DirectoryStream](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/nio/file/DirectoryStream.html)
is unordered and weakly consistent; Guest directory cursors instead enumerate a sorted name snapshot.
No provider SPI, symbolic links, watchers or asynchronous I/O are implied by this API.

## Compilation and process launch

Compiler and Process accept the same lexical Path values. Each facade normalizes dot components before
native validation and checks the original input length. Permissions still apply to the normalized target.

```kotlin
import compukter.compiler.CompilationResult
import compukter.compiler.Compiler
import compukter.filesystem.toPath
import compukter.process.Process
import compukter.process.ProcessResult

fun main() {
    when (val compilation = Compiler.compile("/home/./demo.kt".toPath(), "/home/tmp/../demo".toPath())) {
        is CompilationResult.Success -> when (val process = Process.run(compilation.output)) {
            is ProcessResult.Exited -> println("exit: ${process.code}")
            is ProcessResult.Failed -> println(process.diagnostic)
        }
        is CompilationResult.Failed -> println(compilation.diagnostics)
    }
}
```

`CompilationResult.Success.output` contains the canonical installed path. Failure reasons are `INVALID_PATH`
(original input exceeds the path transport limit), `LIMIT_EXCEEDED` (the combined canonical paths exceed
4096 UTF-16 units), `REJECTED` (invalid source/output, access denial or source compilation errors), `STALE`
(source or output changed during compilation), `INVALID_ARTIFACT` (the compiler output failed native validation),
and `IO_FAILURE` (executable installation failed). Diagnostics belong to that result and remain usable after
later compilations. Failed compilation preserves any previously installed executable.

`Process.run(path)` and `Process.run(path, args)` return ProcessResult and accept no String overload.
The canonical path and encoded arguments share a 4096-unit outbound limit; exceeding it returns
`ProcessFailureReason.LIMIT_EXCEEDED`. An oversized original path returns `INVALID_PATH` even when dot
normalization would shorten it. Path syntax errors happen when constructing a Path, before either operation.
Neither operation maps a virtual path to an operating-system path. System files follow the same capability and quota checks as other paths.


Use `Process.exec` when the caller should be replaced, for example a boot launcher:

```kotlin
fun main() {
    val failure = Process.exec("/bin/shell".toPath())
    println("shell could not start: ${failure.diagnostic}")
}
```

Only failed launch returns `ProcessResult.Failed`. A successful replacement releases every task and
process-owned resource of the caller, keeps its filesystem and terminal, and runs at the same process
depth. Its eventual completion reaches any parent waiting in `Process.run`. A failed replacement leaves
the caller running. Path/argument bounds match `Process.run`; the lifetime process-start limit still applies.

## Local processes and devices

`Process.spawn(Path, args)` returns a positive PID or a negative launch error. Use `Process.status(pid)`
to distinguish running (-1), unknown (-2), exit codes (0 through 255), and VM failures (above 255).
`Process.pid` and `Process.parentPid` identify the caller and its launcher. Use `Process.terminate(pid)`
to request shutdown and `Process.kill(pid)` to force it. Init and the launcher control independent children.
`Process.isStopping` exposes the request to the program. Blocking IPC wakes on shutdown. A program
waiting on another device should use bounded waits if it needs time to clean up.

Each process has an isolated heap and one local mailbox. `Ipc.bind(name)` publishes an endpoint,
`Ipc.lookup(name)` resolves its PID or returns zero, and `Ipc.unbind()` removes the name.
`Ipc.send(pid, bytes)` copies 1 through 4092 bytes. False indicates an absent or terminating target,
invalid size or a full queue. The receiver can queue eight messages and at most 16384 bytes including
four bytes of VM-supplied sender metadata per message. `Ipc.receive()` waits and `Ipc.receive(false)`
polls. A null result can signal a child exit, a stop request, an empty poll or another active reader.
Use one reader per process. Check `message.sender` and read `message.payload()` or access the payload
directly from offset four in `message.data`. Delivery is local to this computer.

The [network client](../players/peripherals.md#share-a-cable-between-applications) consumes the
same mailbox. Share one `Sockets()` instance per process and read unrelated messages through
`receiveMessage(block)`. During an RPC it defers up to eight messages in FIFO order.
Drain them before issuing more requests. A full inbox can prevent reply delivery.

The following service publishes `/dev/virtual/echo`. It can be installed with the
[shell service command](../players/getting-started.md#background-services).

```kotlin
import compukter.process.Ipc
import compukter.process.Process
import compukter.process.VirtualDevice

fun main() {
    check(VirtualDevice.register("echo"))
    while (!Process.isStopping) {
        val message = Ipc.receive()
        if (message != null) Ipc.send(message.sender, message.payload())
    }
}
```

A client can call `VirtualDevice.open("/dev/virtual/echo")` and `write(byteArrayOf(42))`, then receive
the reply through its own mailbox. A replacement process gets another PID. Reopen the descriptor after
a restart. Successful hibernation preserves queues, ownership and endpoint names.

The Guest filesystem mounts a read-only device directory at `/dev`. Listing a directory takes a snapshot.
Reading a leaf returns metadata without consuming input. Use typed operations for actual I/O.

| Path | Access |
| --- | --- |
| `/dev/tty0` | Foreground terminal |
| `/dev/redstone` | Local redstone API |
| `/dev/net/eth0`, `/dev/net/eth1` | Interface slots via `Network.interfaceIndex(path)`. Check link state separately. |
| `/dev/by-side/front` and the other relative sides | Typed peripheral lookup using the `compukter.peripheral.open` extension |
| `/dev/by-name/panel` | Lookup by configured name, for example `TextDisplay.open("/dev/by-name/panel")`. This directory does not enumerate world names. |
| `/dev/virtual/NAME` | Live service endpoints registered through `VirtualDevice` |

Opening a typed peripheral still uses provider checks, range limits and exclusive leases.
Access to the shared filesystem and local messaging assumes cooperating programs on one computer.
