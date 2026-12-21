---
layout: default
title: Getting started
description: Install Compukters and run your first Kotlin program from the terminal or the in-game IDE.
section: players
permalink: /GETTING-STARTED/
---

# Getting started

This guide takes you from a clean installation to a Kotlin program running inside a Minecraft computer. The primary
authoring path is the project-based client IDE; a small editor and compiler inside each computer provide an autonomous
terminal workflow. Both produce the same verified Compukter executable format.

## Requirements

| Component | Supported baseline |
|---|---|
| Minecraft: Java Edition | Exactly **26.1.2** or **1.21.1** |
| NeoForge | **26.1.2.97+** for Minecraft 26.1.2; **21.1.250+** for Minecraft 1.21.1 |
| Java | **JDK 25** for 26.1.2; **Java 21** for 1.21.1 |
| Packaged native runtime | **Linux x86_64** or **Windows x86_64** |

The independently distributed [Create addon]({{ '/CREATE/' | relative_url }}) is optional on Minecraft 1.21.1. To use
it, install both the addon and Create 6.0.10 through 6.0.x on client and server. It supports kinetic devices, Stock
Ticker logistics, and steam boiler monitoring.

Additional [Sable and Propulsion integrations]({{ '/ADDONS/' | relative_url }}) are available on Minecraft 1.21.1.

The mod is required on both the client and server. macOS and ARM builds are not part of the current published
artifacts.

## Install Compukters

1. Install the Java, Minecraft, and NeoForge versions from one matching baseline above.
2. Download the matching `compukters-<minecraft>-neoforge-<version>.jar` asset from the
   [latest Compukters release](https://github.com/CertifiedBadIdeas/Compukters/releases/latest).
3. Put the JAR in the `mods` directory of the client and, for multiplayer, the server.
4. Start the game with the matching NeoForge profile. Compukters has no Architectury runtime dependency.

Use a disposable world while learning the current development release. Back up worlds before moving them between mod
versions.

## Place and open a computer

Compukters does not currently provide a survival recipe. In a creative world, open the **Compukters** creative tab and
take a **Compukter**, or run:

```text
/give @s compukters:compukter
```

Place the block and use it with an empty hand. Its terminal opens and the built-in shell displays a `>` prompt after the
computer boots. Run `help` to see the currently available shell commands.

Press **Tab** to complete the word at the cursor. For example, type `net di` and press Tab
to get `net discover `. A unique command or file gets a trailing space and a directory gets
`/`. The shell quotes paths with spaces. If several choices match, Tab inserts their common
prefix. Press Tab again to list matches and continue editing the same line. Try
`net discover e` followed by Tab twice to see `eth0` and `eth1`.

Completion uses local commands, executables in `/home` and `/bin`, paths and known options.
A running [completion service](../developers/guest-platform-support.md#shell-completion)
can also suggest arguments for a program. Tab never launches the program.
Only use trusted services because they receive the arguments you have typed.
The shell does not send discovery requests. Run `net discover` to look up computer names.

Use Left/Right, Home/End and Delete/Backspace to edit commands. Up/Down recall the last 32 commands;
Down past the newest entry restores your unfinished draft and its cursor. History is bounded and belongs to the
running shell session. Long commands scroll horizontally while editing; input is limited to 256 UTF-16 units.
Ctrl+U clears the line. Ctrl+C cancels input at the prompt or stops the foreground program and its nested work,
returning to the shell. Files already saved remain intact; interruption does not save an editor's unsaved buffer.

The terminal retains the last **512 scrolled rows**, available when you reopen it. Scroll with the mouse
wheel or **Shift+PageUp/PageDown**; **Shift+Home/End** jumps to the oldest output or the live screen.
Drag with the left mouse button to select any rectangular area, then press **Ctrl+C** to copy it.
**Escape** clears the selection. Without a selection, Ctrl+C still stops the running program;
**Ctrl+Shift+C** is always a local copy shortcut. **Ctrl+V** pastes into program input and returns to
the live screen. The same controls work in the IDE target terminal. Screen clear preserves history;
reboot starts a fresh terminal.

Run `cmatrix` for green terminal rain, or `cmatrix 1` for a shorter delay between animation frames.
The optional delay is 1–20 server ticks (default 2), in addition to time spent drawing under the VM budget.
Press **Ctrl+C** to stop the animation and return to the shell. `help cmatrix` shows the command usage.

Use `help <command>` for usage. Relative paths start at `/home`; quote names containing spaces. For example:

```text
mkdir -p "notes folder/archive"
edit "notes folder/message.txt"
cat "notes folder/message.txt"
mv "notes folder/message.txt" "notes folder/archive/message.txt"
rm "notes folder/archive/message.txt"
```

`cat` prints strict UTF-8 text up to 65,536 encoded bytes, preserving the file's line endings without adding a newline.
`mv` takes the complete destination path and refuses to replace an existing entry. `rm` removes a file or an empty
directory; it does not delete a directory tree. Paths may contain `.` and `..`; filesystem access normalizes them,
including paths in the writable system directories. Executable paths also normalize before the shell starts a child program.

## Background services

The bundled `/boot/init` stays alive as PID 1 and starts the shell. Run `ps` to see the process tree as a table.
The `service` command sends requests to init. Closing the terminal leaves the computer running.
Existing computers need a [system update](#explicit-system-update-and-recovery) to install the new boot program and shell.

Deploy a long-running program as `/home/telemetry`, then try these shell commands.

```text
service add telemetry /home/telemetry
service enable --now telemetry
service list
service status telemetry
service logs telemetry
service restart telemetry
service stop telemetry
service disable telemetry
```

`start` and `stop` affect the current session. `enable` and `disable` persist the cold-start choice.
Add `--now` to do both. A stopped enabled service stays stopped across a successful chunk restore.
A reboot starts it again. Ctrl+C targets the foreground program. To stop a service, use its name.

`service add` writes a small file under `/etc/services`. You can edit it with
`edit /etc/services/telemetry.toml`. A minimal definition contains only the executable path.

```toml
exec = "/home/telemetry"
args = ["station"]
restart = "on-failure"
restart_delay = 100
```

This is a restricted configuration format. Use one setting per line, double quotes for strings,
simple comma-separated arrays of strings and whole-line comments beginning with `#`.
Embedded commas, escapes, nested tables and multiline strings are unsupported.
Omit `args` for programs with a no-argument entry point.
Optional `requires` starts listed services first. `after` orders services enabled at boot.
Starting a process does not guarantee its endpoint is ready. Restart a service to reload its definition.

Restart policies are `never` (default), `on-failure` and `always`. Init allows three automatic retries
per manual start, delayed by 1 through 12000 active computer ticks (default 100). A manual stop cancels
retries and allows three ticks for cooperative shutdown before forced termination.
Autostart markers live under `/etc/autostart`. The catalog holds 32 names. Definitions are limited to
2048 bytes. The default VM allows eight simultaneous processes including init and the shell.
Background launches leave one slot for foreground work. Service logs are bounded and temporary.

Use `ls /dev` and `ls /dev/virtual` for [device paths and local messaging](../developers/filesystem.md#local-processes-and-devices).

## Unload, resume and restart

Running computers hibernate when their carrier unloads and during orderly server shutdown. Loading them again continues
the saved program, including unsaved editor text, terminal state and nested foreground programs. Timer waits retain their
remaining ticks. A cleanly halted or shut-down computer stays off.

If a saved execution snapshot is corrupt or incompatible, the computer logs the failure and boots again from the installed `/boot/init`,
retaining its identity and all saved files. An operator can request a fresh boot with `/compukters reboot x y z` for a
loaded computer. This discards execution and unsaved edits,
but retains the computer identity and all saved files. Physics on Sable constructions keeps running while the computer
restores. Restoration time depends on the saved execution, storage and server load.

The base runtime, Sable observation addon and Propulsion engine controls support hibernation. Propulsion restores
owned throttle, steering and thrust commands before the program continues. Missing or replaced engines leave their
old handles stale; a control conflict triggers a fresh boot without overwriting another controller. Thrust can lapse
during unload or restoration while construction physics keeps running.

Installing Create does not prevent hibernation when its Guest resources are unused. Active Create resources do not
support capture yet; capture failure is logged and the computer starts fresh on its next load.

## Monitor the server

Players with Game Master permission can open `/compukters admin`. The panel refreshes while the
world runs. It shows resident computers, the numbers running and waiting, average server tick time,
and the configured Rust worker count. Opening it on an idle server does not start the VM pool.

The **Instructions** and **Fuel** columns show a limit per computer and average fleet use per
game tick between samples. Fuel includes work such as allocating an array. The instruction estimate
comes from calibration. A dash means no estimate or rate is available yet. The fuel and time
limit counters are cumulative since the VM service started. Watch how quickly they rise under load.

Use **−** and **+** to adjust the pending time per worker in 0.5 ms steps. **Apply** saves
`vm.worker_time_budget_us` to the active NeoForge server configuration and updates the running
service. **Reset** saves zero to restore the percentage configured in `vm.host_share_percent`.
Both changes survive a restart. NeoForge uses the server file for the current world if it has
an override, otherwise the shared server file. A shared file also affects other worlds that use it.
Wait for **Saved** before leaving. If another operator changed the setting, check the refreshed
value before applying a new edit. Press Escape or × to close the panel.

A setting of 10000 gives each worker 10 ms per game tick. Zero uses the configured percentage
of 50 ms. The time setting leaves the instruction and fuel limits unchanged. Raising it allows
more CPU work and can increase contention with the rest of the server.

## Path 1: build and run a project in the IDE

The IDE stores projects on the client under `<game directory>/compukters/ide/projects`. A project can contain multiple
Kotlin files and can be deployed to the computer you opened it from.

Type in the project list to search by name or folder path. Use spaces to combine terms.
Press ↑ or ↓ to select a result and Enter to open it. On the start screen Esc clears
the search. In an open project, click its name in the header to search other projects
and press Esc to return to the editor.

1. Click **IDE** in the computer terminal or press **Ctrl+I**. Opening the IDE from the terminal automatically attaches
   that computer as the target. You can also look directly at a computer and press Ctrl+I.
2. Choose **Create**, enter `hello`, and confirm. The IDE creates `compukter.toml` and opens `src/main.kt`.
3. The new project already contains this Hello World program, with comments explaining the entry point, terminal
   output and IDE build/run actions. You can run it as is or change the greeting:

```kotlin
fun main() {
    println("Hello from Compukters!")
}
```

4. Use **Build** or press **Ctrl+F9**. The IDE saves changed files and resolves dependencies before compiling.
   Confirm an update if an existing `compukter.lock` needs to change, then wait for a successful build.
5. Use **Deploy** to install `/home/hello` on the attached computer. Confirm the overwrite dialog if that path already
   exists.
6. Open the **Terminal** tool on the right and run `hello` at the shell prompt.

The triangular **Run** action is the shortcut for the final sequence: it saves, builds, deploys the manifest program,
and submits its installed path to the attached computer.

The [IDE projects and Git guide]({{ '/IDE/' | relative_url }}) covers opening existing directories, cloning HTTPS
repositories, staging/committing changes, fast-forward pulls and file/folder rename.

## Path 2: write directly inside the computer

The computer also carries a compact terminal editor and compiler. At the shell prompt, open a source file with
`edit hello.kt`, enter the program above, press **Ctrl+S**, and then **Ctrl+X**. Compile it with:

```text
kotlinc hello.kt
```

The terminal editor holds up to 16384 UTF-16 code units. Saving preserves the cursor position. Pasted tabs expand
to four spaces and newlines inherit the current indentation; if the expanded paste does not fit, the editor
shows `Buffer full` and leaves the document unchanged.
Saving transfers UTF-8 bytes in bounded chunks and replaces the file atomically, including a completely full
buffer. A failed save keeps the previous published file and leaves the document open with an error message.

Without `-o`, `kotlinc` writes an extensionless executable with the source basename. Run it from the shell:

```text
hello
```

The terminal should print:

```text
Hello from Compukters!
```

The source and executable live in this computer's writable `/home` filesystem. The built-in `edit`, `kotlinc`, and
`shell` programs live in writable `/bin`; the boot program is `/boot/init`. `/home` survives ordinary saves and world reloads; breaking a
computer removes its active filesystem and moves the data to a recoverable tombstone rather than treating the dropped
block as a portable disk.

### Explicit system update and recovery

A new computer installs the bundled system once. Updating the mod or restarting a computer does not replace
its installed system files. You can edit, move or delete them just like user files.

An operator can run `/compukters system-update x y z` for a loaded computer. This closes its running programs,
reinstalls the bundled system files atomically, and starts `/boot/init`. It also works when the installed boot
or shell is missing. `/home` and files absent from the package are retained. A directory in place of a packaged
file causes the update to fail without replacing any files; move or remove the conflicting directory first.
The command uses the same Game Master permission as explicit reboot.

Identical program binaries copied to several computers share their stored contents automatically. Compiling
identical build inputs also reuses results and storage. Each computer keeps its own filenames and attributes;
editing or deleting one copy does not change another computer or a running program.

### Useful IDE shortcuts

| Shortcut | Action |
|---|---|
| Ctrl+I | Open the IDE |
| Ctrl+S | Save the active source |
| Ctrl+F9 | Build the project |
| Ctrl+Space | Request completion |
| Ctrl+P | Show parameters for the call at the caret |
| Ctrl+B | Go to declaration |
| Ctrl+Alt+L | Reformat the active Kotlin source |
| Alt+Left / Alt+Right | Navigate backward / forward |

Hover a call such as `arm.release()` and move the pointer over a parameter or return type.
An underline marks the type under the pointer. Click to inspect it, then follow constructor parameters
such as `ArmResult` → `ArmError`. **Back** restores the previous card and scroll position.
Holding Ctrl turns the hovered link blue. Ctrl-click to open its declaration.
Links appear when the analyzer can locate the source in the project or an attached library.

## Current boundaries

Compukters intentionally supports a focused Kotlin subset. Do not assume arbitrary Kotlin/JVM libraries, Java
interop, reflection, host threads or ordinary coroutine libraries are available. Collections and exceptions have defined
supported subsets; check the matrices below for their exact boundaries.
The [Guest Kotlin support matrix]({{ '/KOTLIN-SUPPORT/' | relative_url }}) indexes language features and links to the separate Guest API and
IDE support pages. The [stdlib support matrix]({{ '/STDLIB-SUPPORT/' | relative_url }}) lists callable Kotlin APIs.
The [Guest API reference]({{ '/guest-api/' | relative_url }}) lets you search declarations by name or package and
follow source links from their signatures.

Programs execute in a deterministic managed VM rather than a general JVM. CPU work, memory, filesystem access, terminal
I/O, processes, and redstone are admitted through bounded runtime contracts.

## Next steps

- Connect a program to the world with [Redstone GPIO]({{ '/REDSTONE/' | relative_url }}).
- Put program output on an in-world [Display]({{ '/DISPLAY/' | relative_url }}).
- Explore kinetics, Stock Tickers, and boilers in the [Create addon guide]({{ '/CREATE/' | relative_url }}).
- Check exact language support in the [Guest Kotlin support matrix]({{ '/KOTLIN-SUPPORT/' | relative_url }}).
- Contributors can continue with [Architecture]({{ '/ARCHITECTURE/' | relative_url }}) and [Verification]({{ '/VERIFICATION/' | relative_url }}).
- Report a reproducible problem through [GitHub Issues](https://github.com/CertifiedBadIdeas/Compukters/issues).
