---
layout: default
title: Guest platform and device API support
section: developers
permalink: /GUEST-PLATFORM-SUPPORT/
---

# Guest platform and device API support

[← Guest Kotlin support]({{ '/KOTLIN-SUPPORT/' | relative_url }})

* On this page
{:toc}

This page owns executable platform and device contracts. Kotlin syntax lives in [Guest Kotlin support]({{ '/KOTLIN-SUPPORT/' | relative_url }}); callable declarations are indexed in the [API reference]({{ '/API/' | relative_url }}).

## Drone manipulator

`compukter.drone.Manipulator` exposes the optional installed arm. The
[example and click semantics]({{ '/PERIPHERALS/' | relative_url }}#click-a-block-with-the-manipulator)
cover selection and relative targeting. `ManipulatorHostTest` verifies argument bounds, process exclusion, release and restoration.
`MinimalScriptLoweringTest` (binary computer network programs lower for GameTest)
and `ComputerNetworkGameTestScenario` exercise the missing module, tool selection,
block placement, a single attack, instant item use in air, mining and collecting
loose items with reusable drop filters, and use after moving. Both block and
item `matches` compare complete fields in the tag snapshot directly.
`DropPoliciesTest` covers handle limits, ownership, cancellation and checkpoint restoration.

## Built-in platform and addon admission

The platform internally uses the following modules to build and verify its Guest Kotlin surface. They form one
atomic built-in platform and are not selected individually in `compukter.toml`; there is no ambient Kotlin/JVM
classpath.

| Module | Guest surface |
| --- | --- |
| `kotlin:builtins` | Core language types, arrays, function types, and structural declarations required by K2 |
| `stdlib:core` | Core helpers such as `require`, supported array construction, inline scope functions, indexed `repeat`, ranges, collections and reusable vector/rectangle geometry |
| `compukter:core` | Runtime and environment APIs: terminal and `kotlin.io`, filesystem, compiler, child processes, cooperative `Task` / `Tasks`, redstone, sound and persistent RGB displays |

These module owners do not rename Kotlin packages or imports. Environment-dependent `kotlin.io` functions
belong to `compukter:core`; the rest of the supported standard library belongs to `stdlib:core`. Module
identities and the platform content hash cover this ownership. Addons depending on removed split-module IDs
must rebuild against the new owners; old and new platform identities cannot be mixed.

Ordinary functions in these modules are compiled ahead of Guest projects into relocatable platform fragments.
Only declarations explicitly marked as native external bindings lower to host capability operations; a Guest
declaration cannot become one merely by copying its package, name, and signature.

The built-in modules are packaged with the tooling workers. Addons instead register an `AddonGuestApiBundle`
on the server. Its deterministic identity covers metadata, sources, capability schemas, and exact callable
bindings. An attached IDE receives the admitted data from the server. Completion can propose APIs from
available inactive addons and enable their addon IDs; diagnostics, parameter information, navigation,
compilation, and cache invalidation then use the same selected API identity without adding the addon JAR to
either worker's JVM classpath.

**Evidence:**
[`CompletionQueryTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/ide-analysis-k2/src/test/kotlin/ru/lazyhat/compukters/ide/analysis/k2/query/CompletionQueryTest.kt)
and
[`IdeCompletionPlannerTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/ide-client/src/test/kotlin/ru/lazyhat/compukters/ide/client/analysis/IdeCompletionPlannerTest.kt).
The server compiler derives full platform-module names and hashes from that same target profile; addon
payloads retain their separate addon IDs.

**Evidence:** `NeoForgeCompilerServicesTest`, test `server advertises an admitted addon bundle with its exact
content identity`, which checks both advertised and configured identities for an addon whose ID differs from
its module name. The IDE compile profile includes built-in modules and the project's selected addons only,
even when the server advertises more addons. Each selected external module has its matching payload.

**Evidence:** `CompileProfileResolverTest`, test `a target with two addons includes only project selected
modules and matching payloads` covers no addon, either single addon and both addons for local and
attached-target compilation.

### Structured asynchronous addon results

**Status:** Supported.

One host request can return bounded immutable data/value records with non-null scalar or nested-record fields.
The SDK resolves immutable layouts from actual native stdlib, dependency and addon declarations, generates typed host mirrors and retains the nominal field shape in the
addon ABI. Native admission validates the destination layout; resume copies the response, and normal budgeted
advancement materializes rooted nodes. Constructor invariants use SDK raw replies followed by actual Guest
constructors or metadata-declared factories. Record arguments are flattened by generated transport code;
arrays, nullable fields and cyclic records are unsupported. Ordinary data replies require Runtime ABI 1.13; value replies require 1.20.
Inline value fields avoid Guest record allocations, with staged references rooted across GC and checkpoint restoration.

**Evidence:** `ArtifactValidatorTest`, test `structured host responses require ABI 1 13 while String responses
remain compatible`, `MinimalScriptLoweringTest` test `addon value responses preserve direct nested and managed layouts`
and `testKotlinAddonValueResponsesVmConformance`,
[`session_tests.rs`](https://github.com/CertifiedBadIdeas/Compukter-VM/blob/main/src/execution/session_tests.rs),
tests `inline_records_copy_nested_values_without_snapshot_or_vector_allocations`,
`checkpoint_resumes_inline_record_components_and_staged_references`,
`records_copy_validate_and_publish_only_after_budgeted_materialization`,
`record_admission_requires_runtime_and_exact_nested_layout`,
`record_allocation_failure_is_budgeted_bounded_and_releases_unpublished_storage` and
`other_task_responses_do_not_replace_an_incomplete_record_frame`, plus
[`SableObservationGameTests`](https://github.com/CertifiedBadIdeas/Compukters-Addons/blob/main/sable/src/gameTest/kotlin/ru/lazyhat/compukters/integration/sable/SableObservationGameTests.kt),
scenario `computerAssemblyAndReturn`, compiling and executing the typed Guest API through JNI.

### Program-owned addon resources

**Status:** Supported.

Each live Guest program receives its own addon hosts on first use. Completing a child closes its devices while
a suspended parent retains its hosts. Computer shutdown closes all scopes, and late responses cannot bind to
another program. Native transports require C ABI 20; Guest artifact ABI is unchanged.

**Evidence:** `ScopedProgramAddonHostTest`, `ProgramRuntimeHostTest`, `ProgramRuntimeActorProcessorTest` and
native `computer.rs` process lifetime/request routing tests.

### Creative Thruster control

**Status:** Supported.

The independent Minecraft 1.21.1 Propulsion addon exposes `propulsion.thrusters.CreativeThruster.named(name)`,
normalized Double throttle, saved thrust percentage, `close()` and immutable `CreativeThrusterState` snapshots
in pN. One program owns writes; reading does not claim control. Completion, loss of reachability, removal and Sable
assembly release digital input. Upstream Propulsion retains Float precision and its ordinary startup,
atmosphere and obstruction behavior.

**Evidence:**
[`CreativeThrusterGameTests`](https://github.com/CertifiedBadIdeas/Compukters-Addons/blob/main/propulsion/src/gameTest/kotlin/ru/lazyhat/compukters/integration/propulsion/CreativeThrusterGameTests.kt),
`guestControlLifetime` and `multiblockAssemblyClearsControl` compile and run real Guest programs through JNI.
See the [addon README](https://github.com/CertifiedBadIdeas/Compukters-Addons/blob/main/propulsion/README.md).

### Creative Vector Thruster control

**Status:** Supported.

`CreativeVectorThruster.named(name)` exposes a separate typed handle and `CreativeVectorThrusterState`,
normalized throttle, local X/Y steering and absolute creative thrust in pN. Commands claim one program owner;
close/completion/disconnection/removal return throttle, steering and thrust to ordinary redstone and saved
configuration. Steering retains Float precision, 1/15 steps and ordinary tick smoothing; no extra physics or
VM ticks. Live redstone-link inputs continue updating while owned. Full saves and Sable copies discard program
commands while client packets retain them for rendering.

**Evidence:** `CreativeVectorThrusterGameTests.guestVectorControlLifetime` and `vectorAssemblyClearsControl`
compile and execute real Guest programs through JNI on actual upstream blocks.

### Cosmonautics space observations on Minecraft 1.21.1

The independent Cosmonautics addon exposes `cosmonautics.space.Space.status()`, `planet()`, `orbit()` and
`guidance()`. The latter copies dimension/frame/instance/tick identity with unit prograde, radial-out and orbit-normal
vectors from one Deep Space instance observation. Missing or numerically degenerate state throws
`IllegalStateException`. Separate Sable pose observations are not atomic with it. The addon README owns units,
timing and the pinned upstream world-axis convention; instance orbital motion differs from construction solver motion.

**Evidence:** addon `GuidanceDirectionsTest` and `OrbitObservationTest`, actual-bundle compilation through
`:compiler-k2:compileSpaceTelemetryExample` and `:compiler-k2:compileOrbitalProgradeExample`, and
`testKotlinOrbitalPointingVmConformance` for the shipped example's pure feedback logic. Real world telemetry and
pointing convergence remain a separate manual scenario; orbital insertion is not provided by these examples.
See [Cosmonautics addon](https://github.com/CertifiedBadIdeas/Compukters-Addons/blob/main/cosmonautics/README.md)
and the workspace `examples/orbital-prograde/README.md`.
The pinned upstream coordinate, region-motion and transfer constraints are recorded in
[orbital navigation](orbital-navigation.md); returning to a surface pad requires additional navigation data.

The separate `examples/rocket-landing` project uses existing telemetry and engine APIs for an experimental local
vertical climb/hold/descent and bounded horizontal return to a known pad reference. `testKotlinRocketLandingVmConformance`
exercises the shipped controllers in ideal vertical and coupled translation/rotation plants, including nozzle tween,
frame heading changes, drift recovery and final descent gates; `:compiler-k2:compileRocketLandingExample` compiles its
complete source against actual addon bundles. There is no terrain/contact sensor; the horizontal return corridor is
6 m, with 1 m/s descent-impulse scenarios and faster configurable 200 m profiles; real-world stability remains a manual check. Orbital insertion and return remain future mission stages.

## Compukters Guest APIs

### Typed peripheral providers

**Status:** Supported.

`Peripheral` identifies device wrappers; companion values inheriting `TypedPeripheralProvider<T>` share strict
and optional first selection, typed predicates, filtering, all devices, relative side and named acquisition.
The base owns bounded snapshots and exact-instance handles while addons retain device operations. Core
displays, all five Create devices and both Propulsion creative engine types use this contract.

**Evidence:** `PeripheralSessionTest`, `PeripheralProgramHostTest`,
`testKotlinPeripheralQueriesVmConformance`, `TextDisplayGameTestScenario`, and the addon lifecycle GameTests.
Source and external addon metadata both supply the IDE provider role; expression completion has a `P` badge
and separate color while type references remain ordinary classes.

**Evidence:** `SemanticTokenQueryTest`, `CompletionQueryTest`, `AnalysisProtocolRoundTripTest` and
`IdeRendererStateTest`.

### Create kinetics on Minecraft 1.21.1

**Status:** Supported.

When Create 6.0.10 through 6.0.x is loaded, the optional `create` addon exposes computer-local sides and
persistent names reachable through peripheral networks through `Kinetics`. Programs can read exact `Float`
speed, stress, and capacity values; wait for speed or load changes; and read or set a rotation controller's
target speed. Handles remain bound to the exact acquired block entity and fail rather than rebinding after
replacement.

**Evidence:** `KineticsHostStateTest`, including `named acquisition routes every kinetic type and shares
handles with side acquisition`; `ComputerPeripheralLookupTest`; and neutral addon IDE
diagnostic/completion/parameter-information tests. The standalone addon GameTest
`CreatePeripheralGameTests.namedKineticLifecycle` compiles and executes a Guest program against motor-driven
real gauges and a rotation controller, including unbinding, rebinding, block replacement and configurator
conflicts. See [Create addon]({{ '/CREATE/' | relative_url }}) for setup and [Create
kinetics]({{ '/CREATE-KINETICS/' | relative_url }}) for the API.

### Create Stock Ticker on Minecraft 1.21.1

**Status:** Supported.

The optional `create` addon exposes adjacent or named Stock Tickers through `Logistics`. Programs can capture
bounded stock snapshots, find entries by exact item ID, inspect each variant's display name and count, and
request bounded packaging to a validated address. A request reports Create's acceptance, not delivery.
Snapshots must be closed after use and stale device handles fail.

**Evidence:** `StockTickerHostStateTest`, the independent Create addon `check`, and its packaged Guest API
bundle. See [Create logistics]({{ '/CREATE-LOGISTICS/' | relative_url }}).

### Create steam boiler on Minecraft 1.21.1

**Status:** Supported.

The optional `create` addon exposes adjacent or named active boilers through `Boilers`. Programs read water
supply in mB/t, its 0–18 water level, active heat, effective boiler level, and passive-heating status. Handles
stay bound to the selected Fluid Tank segment and controller.

**Evidence:** `BoilerHostStateTest`, the independent Create addon `check`, and its packaged Guest API bundle.
`CreateBoilerGameTests.namedBoilerLifecycle` executes a Guest program through a real non-controller tank
segment, with water supplied through Create's fluid capability, passive heat, engine/tank changes and peripheral
rebinding. See [Create boilers]({{ '/CREATE-BOILERS/' | relative_url }}).

### Addon Guest API bundles

**Status:** Supported.

A loader integration can register one bounded, versioned Kotlin metadata/source bundle under its addon ID,
with exact capability schemas and intrinsic bindings kept internal. The server is the authority for
availability; compiler and IDE workers accept only the exact advertised bytes and content hash, reject
malformed or shadowing bundles, and never execute addon JVM code. The first producer is the `create`
integration, whose declarations and contract are owned by the Create addon and built against the canonical
base platform.

Addon native interfaces use `@GuestCall` for immediate operations and `@GuestWait` for event-dependent replies.
Boundary records are discovered from signatures without a marker. Every immediate operation gets a typed
command factory; [command lists](kotlin/tasks.md#device-command-lists) support mixed results, identity-based typed
lookup and positional iteration. `NativeGuestContractBuildTest`, `ExternalAddonBuildTest` and
`DeclarativeNativeIntegrationTest` cover compilation, generated hosts and real native execution.

### One-shot sound

**Status:** Supported.

`Sound.beep(note, volume = 100)` emits the vanilla note-block pling from the computer and return whether the
server admitted it. Notes are bounded to `0..24`, with `12` as neutral pitch; volume is bounded to `1..100`
and defaults to `100`. A computer may emit once every four ticks, the server admits at most 64 computer sounds
per tick, and rejected sounds are not queued. The VM validates the scalar request, while the actor carrier
performs the Minecraft call on the server thread before resuming the Guest Boolean.

**Evidence:**
[`MinimalScriptLoweringTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/compiler-k2/src/test/kotlin/ru/lazyhat/compukters/compiler/worker/k2/MinimalScriptLoweringTest.kt),
test `sound beep lowers deterministically to a blocking Boolean capability operation`,
[`computer.rs`](https://github.com/CertifiedBadIdeas/Compukter-VM/blob/main/src/computer.rs), sound request
tests, and
[`ComputerSoundGameTestScenario`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/minecraft/shared/neoforge/src/gameTest/kotlin/ru/lazyhat/compukters/impl/computer/ComputerSoundGameTestScenario.kt).

### In-world display

**Status:** Supported.

`GraphicalDisplay` addresses a persistent RGB canvas assembled from one or more coplanar panels, including holes.
The program selects 16, 32, 64 or 128 pixels per block. Drawing primitives publish immediately; the inline `frame`
extension supports private, exception-safe grouped updates and hibernation. One program holds the writer lease;
release never erases the published pixels. `TextDisplay` retains its character-grid API, with 20 columns per block
across and 10 rows per block down throughout the composite canvas, rasterized at `HIGH` density. Both are typed peripheral providers, and multiple reachable panels discover as one canvas.

**Evidence:** `DisplayCanvasTest`, `DisplayDirectoryTest`, `DisplayClientImageTest`, `DisplayHostStateTest`,
`DisplayPersistenceTest`, `MinimalScriptLoweringTest`, and the real `GraphicalDisplayGameTestScenario`,
`GraphicalDisplayHibernationGameTestScenario` and `TextDisplayGameTestScenario`. `DisplayHostStateTest`, tests
`legacy text reaches the whole composite grid and crosses panel boundaries` and `legacy text keeps single panel bounds`,
cover composite coordinates, row overflow rejection, cell replacement and unchanged single-panel limits.
See [Display]({{ '/DISPLAY/' | relative_url }}).

### Remote Redstone Port

`RedstonePort` is a typed built-in provider exposing six `RedstonePortSide` values with input reads, weak/direct
outputs, edge/exact/threshold waits and `close()`. Port-level `set` defaults to `RedstonePort.Side.ALL` and
updates all faces atomically; a specific enum side selects one output. Per-face facades expose only input readings and waits. All operations suspend for bounded server host I/O.
The additive `compukters:redstone-port` capability is ABI 1.0. Acquisition is process-exclusive through the shared
peripheral registry; output levels and waits are transient. The computer's own GPIO remains a separate API.

Evidence is provided by `RedstonePortHostTest`, `RedstonePortStateTest`, `PeripheralOwnershipTest`, the deterministic
`redstone port program lowers deterministically for GameTest` fixture and `RedstonePortGameTestScenario`.
See [Redstone]({{ '/REDSTONE/' | relative_url }}) and the `examples/redstone-port` project.

### Redstone GPIO

**Status:** Supported.

`Redstone.<side>` exposes immediate `get()`, edge-triggered `await()`, exact `await(level)`, threshold
`awaitAtLeast(level)`, and blocking `set(level, power = Redstone.Power.WEAK)`, with `Redstone.Power.DIRECT`
for direct power. These operations lower through the trusted scalar capability while packed output batching
remains private to the runtime. Rust waiter tests, core batch-commit tests, and the real NeoForge
`compukters:computer_redstone` GameTest cover the complete path.

**Evidence:**
[`MinimalScriptLoweringTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/compiler-k2/src/test/kotlin/ru/lazyhat/compukters/compiler/worker/k2/MinimalScriptLoweringTest.kt),
test `redstone program lowers deterministically for vm conformance`,
[`computer.rs`](https://github.com/CertifiedBadIdeas/Compukter-VM/blob/main/src/computer.rs), redstone tests,
and
[`ComputerRedstoneGameTestScenario`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/minecraft/shared/neoforge/src/gameTest/kotlin/ru/lazyhat/compukters/impl/computer/ComputerRedstoneGameTestScenario.kt).

### Typed terminal events and drawing

**Status:** Supported.

`compukter:core` 7.2.0 replaces the raw public event protocol with `Terminal.readEvent()`.
It blocks until input arrives and returns an owned `TerminalEvent.Text(text)` or
`TerminalEvent.Key(key, action, modifiers)`. `TerminalKey` and `TerminalKeyAction` are enums;
`TerminalModifiers` exposes `shift`, `control`, `alt` and `superKey` Boolean properties.
The facade releases native event ownership before returning, including on decoding failure.
There is no public `awaitEvent` / `event*` / `finishEvent` sequence.

`Terminal.readEvent(submittedLineLimit)` also admits a distinct
`TerminalEvent.SubmittedLine(text)` from host/IDE complete-line submission. The limit is in UTF-16
units (0..4096); zero rejects submission while a line editor has a draft. Ordinary `readEvent()`
does not opt in. Complete lines are atomic: queued/active input, control characters, malformed UTF-16
and oversized lines reject before changing input. The shell enables reception at an empty prompt,
with a 256-unit limit; submitted commands use normal dispatch and session history. Editors and
other raw-input programs remain protected unless they explicitly opt in.

`Terminal.cursor` is a `Position2i`; `Terminal.size` is a `Size2i`. These reuse the standard library's
integer vectors. `setCursor(position)` and `writeAt(position, text)` accept positions, while
`fill(rectangle)` and `fill(rectangle, character)` accept `Rect2i`; an empty rectangle is a no-op.
`setColors(foreground, background)` accepts `TerminalColor` values from the fixed 16-color palette.
Drawing stays bounded by the native grid. Positional drawing does not move the stream cursor.
`write(text)`, `erasePrevious()`, `clear()` and `setCursorVisible(visible)` remain available.
`write` and `writeAt` accept `CharSequence`, `Char` and `CharArray` (whole buffer or explicit
`startIndex`, exclusive `endIndex`). Sequence output uses `toString()`: Strings retain their existing
value and other sequences provide their string representation. Custom sequences should override
`toString()` to return their text. Char and buffer output create no temporary Guest String.
Ranges check `0 <= startIndex <= endIndex <= buffer.size`; invalid ranges throw
`IndexOutOfBoundsException` before drawing. Native preparation copies only selected UTF-16 units,
with existing host quotas and sliced cost accounting; the backing array can be reused immediately
after the call. Surrogate pairs must appear in one text/range call; an isolated surrogate, including
a single Char, renders U+FFFD. Range writes retain ordinary stream controls or positional clipping.
Built-in `cmatrix` draws Char glyphs and `edit` writes its reusable row buffer directly.

```kotlin
import compukter.terminal.*
import kotlin.math.*

fun main() {
    Terminal.setColors(TerminalColor.WHITE, TerminalColor.BLACK)
    Terminal.fill(Rect2i(Vector2i(0, 0), Terminal.size))
    when (val event = Terminal.readEvent()) {
        is TerminalEvent.Text -> Terminal.writeAt(Vector2i(0, 0), event.text)
        is TerminalEvent.Key -> if (event.key == TerminalKey.ENTER) println("Enter")
        is TerminalEvent.SubmittedLine -> println(event.text)
    }
}
```

Ctrl+C is reserved for foreground interruption. At an idle shell it cancels command input; when a
child is running it unwinds that command's process tree and returns status 130 to its parent.
It is forced cancellation, without Guest signal handlers. Ctrl+T is no longer reserved.
Plain C/U text remains normal input; the client maps Ctrl+C and Ctrl+U as key events.
Terminal UI keeps access to the VM-owned history of the last 512 scrolled rows, including after reopening.
Mouse wheel or Shift+PageUp/PageDown browses history; Shift+Home/End jumps to the oldest/live view.
Drag selects a rectangle of cells. Ctrl+C copies a selection; without a selection it retains foreground
termination. Ctrl+Shift+C always stays local, Escape clears a selection, and Ctrl+V delivers ordinary
bounded text input to the running program. Selection does not modify Guest terminal cells. The shell prints a program's complete failure diagnostic and
repeats its first line after a multiline diagnostic to keep the reason visible beneath the stack trace.

**Evidence:**
[`MinimalScriptLoweringTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/compiler-k2/src/test/kotlin/ru/lazyhat/compukters/compiler/worker/k2/MinimalScriptLoweringTest.kt),
tests `terminal output preserves scalar sequence and buffer contracts`
(`testKotlinTerminalOutputVmConformance`, including 100 identical cmatrix frames with lower Guest heap/cost),
`typed terminal facade lowers observations events and rejects removed APIs`,
`checked in shell compiles deterministically` and `checked in editor compiles deterministically`;
[`ProgramRuntimeHostIntegrationTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/core/src/nativeIntegrationTest/kotlin/ru/lazyhat/compukters/core/device/runtime/program/integration/ProgramRuntimeHostIntegrationTest.kt),
tests `builtin shell edits scalar boundaries and restores history drafts`,
`builtin shell bounds session history and retains the current draft`,
`installed boot runs a foreground child and reboot creates a fresh shell`,
`IDE submits a complete command to the builtin shell`, and
`IDE complete lines preserve drafts and reject busy children and queued input`;
native `terminal_observations_read_authoritative_geometry_without_mutating_it`, `ctrl_c_*`,
`submitted_line_event_is_atomic_bounded_and_opt_in` and
`checkpoint_preserves_submitted_line_wait_and_owned_event` tests.

### Filesystem facade

**Status:** Supported within the documented portable API.

`compukter.filesystem.Path` is a pure lexical String-backed value class; the explicitly imported
`compukter.filesystem.toPath` extension converts a String with the same syntax validation and no storage access.
Dot components are retained lexically;
`Path.normalize()` removes them and clamps ascent at root. FileSystem normalizes inputs before native
submission; Rust rejects noncanonical native paths and checks the target mount and permissions independently.
`FileSystem` provides typed metadata and errors, binary I/O, strict UTF-8 text,
immutable read snapshots, sorted directory snapshots, directory operations and atomic replacement drafts.
Transfers are bounded independently of file size. Resources belong to each foreground program and survive
hibernation with their positions and revision guards; terminal program outcomes release them.
Optional separately imported `compukter.io.path` extensions delegate to the same operations.
Eager `FileSystem.readLines` and inline `useLines` expose strict UTF-8 line processing; the latter uses a
scoped single-pass Sequence with bounded per-line storage. `FileReader.lineSequence` leaves lifetime to its
caller. Optional Path extensions delegate to the explicit facade. LF/CRLF/CR, lazy validation, encoded byte
bounds and cleanup on early/exceptional/non-local exits follow the [line-reading contract](filesystem.md#reading-lines).

See [Guest filesystem]({{ '/FILESYSTEM/' | relative_url }}) for limits, cleanup and the 0.6.0 source migration.

**Evidence:**
[`MinimalScriptLoweringTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/compiler-k2/src/test/kotlin/ru/lazyhat/compukters/compiler/worker/k2/MinimalScriptLoweringTest.kt),
tests `portable filesystem API executes binary text snapshots and atomic drafts`,
`lexical Guest paths need no filesystem capability` (including dot normalization/root clamping, constructor validation, nullable/Any/array/list
and hash-key boundaries), `Path value class rejects data class conveniences and reference equality`,
and `Path storage conveniences require explicit extension imports`, and
[`ProgramRuntimeHostIntegrationTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/core/src/nativeIntegrationTest/kotlin/ru/lazyhat/compukters/core/device/runtime/program/integration/ProgramRuntimeHostIntegrationTest.kt),
tests `lexical Guest paths execute without filesystem access`,
`portable Guest filesystem performs bounded atomic IO and typed failures` and
`builtin editor saves its full Unicode buffer without moving the cursor`.
Native lifecycle, quotas, guarded replacements and checkpoint rejection are exercised in
[`computer_filesystem.rs`](https://github.com/CertifiedBadIdeas/Compukter-VM/blob/main/src/computer_filesystem.rs).

**Related work:** [#734](https://github.com/CertifiedBadIdeas/Compukters/issues/734),
[#780](https://github.com/CertifiedBadIdeas/Compukters/issues/780)

### Process facade

**Status:** Supported.

`Process.run(path: Path, args)` normalizes the lexical path and returns typed exited/failed results.
`Process.exit(code)` terminates explicitly. Process argument encoding and diagnostics are task-owned;
path and encoded arguments share a bounded outbound request.

`Process.exec(path: Path, args: Array<String>)` and its no-argument overload replace the current
program and all its cooperative tasks. Success never returns; failure returns a typed
`ProcessResult.Failed` with the same path, argument and diagnostic bounds as `Process.run`.
The current directory model, filesystem and terminal stay with the computer. Replacement does not
add a process level. A parent waiting in `Process.run` receives the replacement's eventual result.
Guest init starts an independent foreground shell. [Process and IPC APIs](filesystem.md#local-processes-and-devices)
support background execution, bounded mailboxes, logs, status, signals and process-owned virtual devices.
The `init isolates service state and IPC from foreground programs` integration test runs the real
shell, a daemon and a client through the native host. Native/host tests
cover root and nested scope replacement, failure rollback, resource cleanup and checkpoint restoration.

**Evidence:**
[`MinimalScriptLoweringTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/compiler-k2/src/test/kotlin/ru/lazyhat/compukters/compiler/worker/k2/MinimalScriptLoweringTest.kt),
test `typed process v2 facade lowers without public capability masks or suspend calls`, and
[`ProgramRuntimeHostIntegrationTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/core/src/nativeIntegrationTest/kotlin/ru/lazyhat/compukters/core/device/runtime/program/integration/ProgramRuntimeHostIntegrationTest.kt),
tests `typed Guest compilation and process paths preserve diagnostics permissions and outputs` and
`installed boot runs a foreground child and reboot creates a fresh shell`.

**Related work:** [#739](https://github.com/CertifiedBadIdeas/Compukters/issues/739),
[#817](https://github.com/CertifiedBadIdeas/Compukters/issues/817)

### Compiler facade

**Status:** Supported.

`Compiler.compile(source: Path, output: Path)` normalizes both paths and returns `CompilationResult.Success`
with a canonical output Path or `CompilationResult.Failed` with a reason and diagnostics from that call.
The source facade has no separate diagnostics query. Rust owns source snapshots, access checks, revision
conflicts and atomic executable installation. The current Guest facade compiles one `.kt` source;
project compilation remains a separate tooling API. See [examples and failure reasons](filesystem.md#compilation-and-process-launch).

**Evidence:**
[`MinimalScriptLoweringTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/compiler-k2/src/test/kotlin/ru/lazyhat/compukters/compiler/worker/k2/MinimalScriptLoweringTest.kt),
tests `typed compiler facade lowers Path results and rejects removed APIs` and `checked in kotlinc compiles deterministically`,
and [`ProgramRuntimeHostIntegrationTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/core/src/nativeIntegrationTest/kotlin/ru/lazyhat/compukters/core/device/runtime/program/integration/ProgramRuntimeHostIntegrationTest.kt),
test `typed Guest compilation and process paths preserve diagnostics permissions and outputs`.
Native paired replies, Unicode bounds and checkpoint restoration are covered in
[`computer.rs`](https://github.com/CertifiedBadIdeas/Compukter-VM/blob/main/src/computer.rs) and
[`checkpoint/computer.rs`](https://github.com/CertifiedBadIdeas/Compukter-VM/blob/main/src/checkpoint/computer.rs).

**Related work:** [#739](https://github.com/CertifiedBadIdeas/Compukters/issues/739)

### Trusted API identity

**Status:** Supported.

A user declaration cannot impersonate a Guest intrinsic merely by copying its name and signature. The
canonical registry keys every external binding by selected platform module, Kotlin callable ID, and exact
canonical signature; lowering also verifies that the declaration came from native platform metadata or the
exact platform source module.

**Evidence:**
[`TrustedIntrinsicContractTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/compiler-k2-engine/src/test/kotlin/ru/lazyhat/compukters/compiler/k2/engine/intrinsic/TrustedIntrinsicContractTest.kt)
and
[`MinimalScriptLoweringTest`](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/modules/common/compiler-k2/src/test/kotlin/ru/lazyhat/compukters/compiler/worker/k2/MinimalScriptLoweringTest.kt),
test `platform callable lookalike remains an ordinary project call`.


## Shell completion

A Guest service can answer Tab for a command without a description file.
For a command named `pump`, register `complete.pump` in a running process.
The following example offers two fixed actions. A service can instead build
its list from live state. Save the source as `suggest.kt`, run
`kotlinc suggest.kt -o suggest`, then `service add suggest /home/suggest` and
`service start suggest`. Type `pump st` and press Tab twice.

```kotlin
import compukter.process.Ipc
import compukter.process.Process

fun main() {
    check(Ipc.bind("complete.pump"))
    while (!Process.isStopping) {
        val message = Ipc.receive() ?: continue
        val fields = message.text().split('\n')
        if (fields.size < 3 || !fields[0].startsWith("COMPLETE/1 ")) continue
        val id = fields[0].substringAfter(' ')
        val choices = if (fields.size == 3) "\nstart\nstop" else ""
        Ipc.sendText(message.sender, "CHOICES/1 " + id + choices)
    }
}
```

The request starts with `COMPLETE/1 ID`, followed by the current prefix,
the command and each preceding argument in order, one field per line.
Fields are unquoted. The reply starts with `CHOICES/1 ID` and gives one
unquoted candidate per line. A header alone means no matches. Use at most
4092 UTF-8 bytes per message. The editor filters by prefix, quotes spaces
and appends a separator. End directory candidates in `/`.

Built-in rules have priority. Other simple command names (up to 55 ASCII
letters, digits, dots, underscores or hyphens) use local IPC. A missing
provider or no reply after six one-tick waits falls back to path completion.
Tab does not run the named command. The registered service can read the
partial argument and previous arguments, so treat it as trusted.
For an approved remote session the server uses its own providers.

## Computer network messages

`compukter:core` 13.6.0 exposes `compukter.network.Network` over capability ABI 3.0.
See [native frames](../contributors/architecture/abi.md#native-fleet-frame-network) for the packet
layout, three interface selectors, deadlines and observation behavior. All higher protocols use
ordinary metered Guest Kotlin and have no access to the operating system network.

NIC 2 (`/dev/net/wlan0`) supports [direct radio](../players/peripherals.md#direct-radio).
Read `Network.radioChannel` and use `Network.tuneRadio(channel)` for raw frames.
Zero turns the radio off. `Network.radioSignal` gives the last signal in 1–100
or zero before reception. `Network.radioBusyTicks` counts local channel deferrals
since the last tuning change. To share the radio, use `net radio on` and
`MessageClient(Sockets(), 2)` instead of reading frames alongside the daemon.

For multiple processes, use the [system network service](../players/peripherals.md#share-a-cable-between-applications).
Each enabled instance owns one stack. The online event loop wakes for incoming frames, local
mail, stop and the nearest protocol deadline. It reaps exited owners before dispatch, drains
up to eight IPC requests and advances pending socket operations. With outstanding bindings
the service also checks for abandoned ports at least every 20 link ticks while running.
The socket client waits for mail or peer exit and reuses the remaining timeout on unrelated mail.

[Named messages](../players/peripherals.md#send-a-message-over-a-cable) share the same
socket owner. Up to eight callers can share a pending discovery scan on one interface.
Replies go directly to the requesting neighbor. The daemon drops the directory on disconnect.
`Messages.ping` and `MessageClient.ping` now time ICMPv4 Echo. The name overload
uses local discovery first. `MessageClient.probe` retains the local UDP service check.
On a standalone stack, `stack.ping(destination, ttl)` accepts a hop limit of 1–255.
Incoming echo requests are answered while the stack pumps frames. ICMP errors for
unbound UDP ports can be read from the standalone stack's raw packet queue.
Rebuild the Guest programs and daemon together for the new IPC operation.

On the native fleet, `Network.readOrMessage(nic, ticks)` reads at most one envelope. It returns
an empty array on timeout, stop or local mail. `Network.awaitMessage(ticks, peerPid)` watches
the process mailbox, optionally waking if a peer exits. Use PID zero to watch only mail and
stop. The result is the remaining computer ticks, -1 on timeout or -2 on stop or peer exit.
Both calls report checkpoint interruption as `IOException` with the original cause. After
restore, the online daemon reacquires the interface. Clients must reopen invalidated sockets.
Neither call consumes mail. Read it with `Ipc.receive(false)` and keep one reader per process.
The single-grant test in `FrameTransportIntegrationTest` verifies two-way delivery and peer
exit without an additional tick.
An unresolved send probes the next hop twice over 40 link ticks while other clients progress.
A link generation change or an expired lease drops all bindings and restarts address acquisition.
Address acquisition can delay IPC. The service acquires a fresh lease on expiry.
`FrameTransportIntegrationTest` exercises the bundled executable with multiple processes on a
native link. `ProgramRuntimeHostIntegrationTest` checks the shell and saved settings.

Use a single `IpStack(nic)` to own each interface and drive its receive loop. An address or
generation change invalidates cached neighbors and buffered datagrams. Reopen or reconfigure the
stack after a link change. The 32-entry ARP table expires mappings after 600 ticks. The local
resolution format carries bytes 8 and 6, operation 1 or 2, and big-endian sender and target IPs.
The frame supplies the actual link sender. Address probes use a zero source and eight ticks of
observation. A simultaneous claimant with the smaller signed hardware address wins. The explicit
`autoConfigure()` call tries up to 16 candidates. Static configuration leaves conflict checks to
the caller. The stateless `Ipv4` helpers use the initial candidate without probing.

IPv4 uses a 20-byte header, header checksum, initial TTL 64 and unfragmented payloads. The router
selects the longest matching connected or static route, decrements TTL and drops expired packets,
broadcasts and link-local traffic. Its table admits 32 static routes. UDP uses the IPv4 zero-checksum
subset. Up to 16 bound sockets on a stack have eight queued datagrams each. The largest UDP payload
is 4058 bytes. Receives service other ports and neighbor requests while waiting.

DHCP and DNS use Compukters-specific UDP payloads. The lease service supports pools of up to
64 addresses, a 200-tick offer reservation and explicit renewal. UDP ports 67 and 68 carry
discover, offer, request and acknowledgment messages. The client probes the offer before installing
its address, prefix, gateway and resolver. The DNS service on port 53 holds up to 64 case-insensitive
ASCII names. Each query has a transaction ID and receives an IPv4 address or zero for a missing
name. There is no recursive resolution or external protocol bridge.

`MinimalScriptLoweringTest` compiles the service, router, client and echo programs for both NeoForge
`computer_network` scenarios. They exercise a switched subnet and a separate routed subnet, passive
reception, a conflicting address, socket demultiplexing, a missing name, successful lookup and a
round trip. See the [network guide]({{ '/PERIPHERALS/' | relative_url }}) for a complete example.

## Interactive control panels

`compukter:core` 7.3.0 provides `GraphicalDisplay.pollClick(): DisplayClick?`. Empty-hand right-click the
front of a panel; `click.position` uses whole-screen pixel coordinates. Polling and rendering share one
exclusive program lease. Input is bounded and transient; restarting, resizing or rebuilding a screen does
not replay commands. Shift-click retains normal block interaction.

`DisplayWidgets` renders buttons (returning a hit result), indicators, gauges and charts over `Rect2i`
bounds. Pass one click to the widgets in each update and keep command execution outside the drawing frame.
`DisplayHistory(2..1024)` stores chronological samples with fixed capacity; `Float.NaN` creates chart gaps.
Widgets neither poll devices nor retain events. Gauges and charts require finite ordered ranges and clamp
readings to their visual range.

See the tracked [Create drive dashboard](https://github.com/CertifiedBadIdeas/Compukters/tree/dev/examples/create-scada)
for live RPM, stress, controller commands, bounded history and connection/load alarms on a 3×3 display.

### Crafts & Additions liquid burners

The independent `createaddition` addon provides `createaddition.boiler.LiquidBurner` with the common typed
peripheral queries. `status()` returns one immutable record containing recoverable liquid amount/capacity in mB,
Create heat ordinal and remaining burning ticks. The adapter reads upstream state on the server thread and never
mutates fuel. Exact-device replacement or connectivity loss invalidates the handle. See the
[boiler SCADA project](https://github.com/CertifiedBadIdeas/Compukters/tree/dev/examples/boiler-scada) for battery-assisted
startup, steam handover and fuel recovery through Redstone Port outputs.

**Evidence:** `LiquidBurnerHostTest`, the actual `LiquidBurnerGameTests.namedBurnerLifecycle` server test and
`compileBoilerScadaExample` against both actual addon bundles. API execution and compilation do not establish the
complete physical pump/charging sequence, which additionally requires the documented client scenario.

### Batched drawing frames

`compukter:core` 8.0.0 supplies a scoped `DisplayFrame` receiver:

```kotlin
screen.frame {
    clear(Colors.BLACK)
    line(0, 0, 100, 100, Colors.CYAN)
    ui.draw(this)
}
```

Drawing is recorded into packets of at most 4096 bytes/128 commands, sent in order and published together.
Exceptions discard the pending frame. Nested frames fail, and using the recorder after block exit throws
`IllegalStateException`. Keep it within the calling task. Device state queries and input polling use `screen`;
immediate scalar drawing remains available on that handle. `DisplayWidgets` and `DisplayUi.draw` now accept
`DisplayFrame`; construct/use widgets inside the frame instead of retaining them across updates. `CanvasScope`
uses the same recorder and retains local clipping. Text/image and frame pixel-work limits are unchanged.

**Evidence:** `testKotlinDisplayUiVmConformance` executes the linked Guest recorder, nested-frame rejection,
escaped-recorder rejection and 50 repeated SCADA-style frames plus two full-history frames. `DisplayHostStateTest`
compares batched drawing pixels with scalar drawing, rejects malformed packets, validates task ownership and
prevents failed packets from publishing partial frames.

### Declarative display UI

`compukter:core` supplies a small persistent widget tree. `displayUi(bounds) { ... }` builds it once;
`bounds` is a screen-space `Rect2i` that can be moved/resized explicitly. `row(spacing)`, `column(spacing)`
and `at(position)` determine fixed pixel layout. Leaf sizes are explicit, containers derive their content
extents, and resizing the viewport clips content rather than rebuilding/reflowing it. Retain returned
`UiText`, `UiButton`, `UiIndicator`, `UiGauge`, `UiChart`, `UiSlider` or `UiCanvas` references to update
properties. Construction blocks on `displayUi`, `row`, `column` and `at` have `EXACTLY_ONCE`
contracts, so nested blocks can initialize non-null local `val` references. Optional nullable widget
configuration blocks have no definite-initialization guarantee; assign the returned widget instead.
Deferred input/drawing handlers have no calls-in-place contract. Visual property setters and chart history
updates invalidate their widget. There is no recomposition, polling or background scheduler.

```kotlin
val rotation: UiSlider
val ui = displayUi(Rect2i(12 xy 12, 168 by 160)) {
    column(spacing = 8) {
        canvas(168 by 132) {
            onDraw = {
                clear(Colors.BLACK)
                // Local pixel coordinates, clipped to the canvas and UI viewport.
                line(0, 0, size.x - 1, size.y - 1, Colors.CYAN)
            }
        }
        rotation = slider(168 by 20, 0f, (PI * 2.0).toFloat())
    }
}
// In the program's update loop:
ui.dispatch(screen.pollPointer())
val angle = rotation.value // Non-null reference initialized during construction.
ui.render(screen, Colors.BLACK) // No frame or host calls while unchanged.
```

`render(screen, background)` owns the UI viewport and opens a frame only when pixels need repainting.
It clears the damaged rectangle, then repaints intersecting widgets in their original order, including overlays.
Equal property assignments do not invalidate; chart history changes do. `UiElement.invalidate()` or
`invalidate(localBounds)` requests repaint for state captured by custom drawing; an animation must call it
explicitly. `ui.invalidate()` repaints the whole viewport after external drawing or a mode change. Changing
bounds clears the previous viewport; rendering to a different display paints the entire new viewport. Use one
render target per retained tree. Rendering failures retain damage for retry, and invalidation during drawing
remains pending for the next pass. The caller still owns input polling and scheduling.

`draw()` never invokes input handlers or publishes a frame. `CanvasScope` supplies local `pixel`, `line`,
`fillRect`, `rect`, `text` and `image` drawing, with clipping to nested viewports; it is also available from
`frame.canvas(bounds)` inside `screen.frame { ... }` for low-level drawing. `UiCanvas.onPointer` receives widget-local pointer positions.
User drawing handlers still execute ordinary Guest code; use them only to draw, keeping device commands
in input handlers or in the surrounding update loop.

`GraphicalDisplay.pollPointer()` independently polls the transient `DisplayPointerEvent` stream:
`DOWN`, `DRAG`, `UP`, `CANCEL`. Hold empty-hand RMB and move the crosshair over the world display;
release ends the gesture, leaving the screen cancels it. After cancellation, release and press again.
Shift-use, GUI focus, disconnect, lost heartbeats and display lifecycle changes cancel input. Host validation
uses server-side aim, reach, front face and exact live canvas identity; the client supplies only held state.

`ui.dispatch(event)` hit-tests once on Down, choosing the last painted leaf. A disabled button or passive
leaf blocks controls below it; container gaps pass through. Buttons activate once on Down. Each gesture
captures its target through Drag/Up/Cancel, so dragging outside a slider still clamps its value to the
range. Up/Cancel release capture before calling handlers; exceptions propagate and drop that gesture.
Up to eight gestures can be captured. Gesture zero with Cancel cancels all captures after queue overflow.
Moving/resizing `ui.bounds` or calling `cancelInput()` also clears capture. Layout coordinates are fixed;
each input event uses current enabled state, and explicit redispatch is an explicit second delivery.
`dispatch(DisplayClick?)` remains useful for click-only programs with explicit queue policy.

Queues contain at most 64 events, adjacent moves coalesce, and gestures are never persisted or replayed.
Applications own draining and admission; process a bounded batch per update, or discard stale input when
reconnecting controls as the SCADA example does.

Evidence: `testKotlinDisplayUiVmConformance` executes layout, viewport boundaries, overlays, disabled/passive
blocking, capture, local coordinates, cancellation and callback failures. It also records raster host calls
for nested enabled/disabled buttons and 50 framed drawing passes of a SCADA-shaped layout with telemetry
widgets, called through a separate dashboard function to exercise its library-call depth. Incremental cases
cover fifty idle passes without a frame, equal and off-screen updates, shorter text erasure, chart revision,
custom subregions, slider changes, failure/retry, invalidation during drawing and viewport movement.
`DisplayPointerTest` covers queue
limits/coalescing, independent players, release/re-entry, expiry and clipping. `DisplayHostStateTest` checks
capability revisions, little-endian input and clipped drawing. The graphical display GameTest exercises
DSL drawing and the Guest Down/Drag/Up host bridge. The [cube example](https://github.com/CertifiedBadIdeas/Compukters/tree/dev/examples/rotating-cube)
uses a clipped canvas and rotation slider; the SCADA example uses explicitly updated widgets and click-only dispatch.

## In-world keyboard capture

`compukter.input.Keyboard.open(setOf(Key.W, Key.SPACE))` requests those keys for the calling computer.
The returned `KeyboardCapture` owns that program's exclusive input request. A player must explicitly
choose Keyboard in the configurator's hold-RMB menu and short-click that computer to activate capture.
The player can put the configurator away and keep looking around. Escape always returns to normal
controls. Other selected keys are withheld from vanilla keyboard handling while capture is active.

Read `capture.snapshot()` once per control step. `KeyboardState` includes server `gameTick`, `connected`,
`isDown`, `wasPressed` and `wasReleased`. Edges coalesce between snapshots: a press and release between
reads can set both flags while `isDown` is false. Multiple repeated transitions of one key are not an
unbounded event history. Both Shift keys share one logical key, as do Control and Alt. Requested keys
use the fixed 64-entry `Key` order; Escape is deliberately absent.

One program can request input for a computer, and one explicitly consenting player can drive it at a
time. A program cannot activate capture by itself. Close/reset/termination removes its request and
returns the player to normal controls. Disconnection, death, context/range loss, opening a GUI, loss of
window focus or more than five missing heartbeat ticks disconnect the player and clear held keys.
A lost player is reported as `connected == false`; flight policy belongs to the Guest program. Call
`close()` in `finally`. Hibernation keeps the program's key request/handle but never consent, physical
keys or pending edges: after restore a player must activate control again.

This is an additive `compukter:core` 9.3.0 API backed by generic host capability `compukters:keyboard` 1.0.
It has its own input state and does not reuse the terminal's text/key queues. See
`examples/keyboard-input` for a minimal observer. Core input-state/host tests cover edge retention,
heartbeat expiry, signed high-bit keys, ownership, stale handles and checkpoint reconnection. A compiler
fixture compiles the public consumer against the actual packaged platform; native client input and HUD
appearance additionally require the bounded in-world scenario.
