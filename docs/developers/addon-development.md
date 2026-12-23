---
layout: default
title: Addon development
description: Expose a typed Guest Kotlin API from an independent NeoForge mod.
permalink: /ADDON-DEVELOPMENT/
section: developers
---

# Addon development

A Compukters addon is an ordinary, independently installed NeoForge mod. It owns its Minecraft integration, Guest
Kotlin declarations and generated `.cagb` bundle. Compukters reads that data bundle when the addon registers it, but
the base mod never links to or packages the addon implementation.

## SDK versions

The development SDK uses **contract.patch**, starting at **9.0**. Compukters 0.7.0 shipped
the same contract under the original SDK name `0.9.0`. Keep that exact coordinate when
using the published 0.7.0 archive. Gradle resolves each version under its own name.

- Increment the contract and reset the patch to zero for any public change, including an API
  addition. Moving from `9.2` to `10.0` requires a compatibility review and may break existing addons.
- Increment the patch for implementation changes that preserve the contract. For example,
  `9.0` to `9.1` can fix a diagnostic while preserving public JVM and Guest APIs, generated
  bindings, capability ABI, bundle formats and runtime requirements.
- Use positive contract numbers and nonnegative patches, with no leading zeroes or suffixes.
  Set `addon-sdk` in `gradle/libs.versions.toml` once for all SDK artifacts.

The SDK version identifies the developer tools and contracts. The development mod JARs and
the download filename still use the Compukters version. Keep checking the addon's declared
NeoForge dependency range and Guest build locks independently.

All SDK coordinates below share the version in `sdk.properties`.

| Coordinate | Build role |
| --- | --- |
| `ru.lazyhat.compukters:compukters-addon-gradle-plugin` | Public plugin implementation for `ru.lazyhat.compukters.addon` |
| `ru.lazyhat.compukters:compukters-addon-tooling` | Isolated Guest API compiler invoked by the plugin |
| `ru.lazyhat.compukters:compukters-guest-platform` | Canonical base platform bundle with extension `cpb` |
| `ru.lazyhat.compukters:compukters-addon-api` | Minecraft-independent host contracts, result types, and Guest API models |
| `ru.lazyhat.compukters:compukters-addon-neoforge-1.21.1` | Thin compile-only registration adapter for NeoForge 1.21.1 |
| `ru.lazyhat.compukters:compukters-addon-neoforge-26.1.2` | Thin compile-only registration adapter for NeoForge 26.1.2 |

## Start from the template

Use [Compukers-addon-template](https://github.com/CertifiedBadIdeas/Compukers-addon-template) for a minimal NeoForge
1.21.1 addon. It includes a Guest greeting API, generated host handler, ABI lock, wrapper and a sample IDE project.
Gradle runs on JDK 25; the addon targets Java 21.

Tagged Compukters releases starting with 0.5.1 include `compukters-addon-development-X.Y.Z.zip` on GitHub Releases.
The template downloads this exact archive and verifies it against the release's `checksums.sha256`; no GitHub token
is needed for public assets. The archive contains a local file Maven repository, so the public SDK coordinates and
plugin DSL remain unchanged. There is no separate hosted Maven repository for Compukters dependencies.
Kotlin, NeoForge and other upstream build dependencies still use their normal repositories.

Use SDK 9.0 for the development examples below. For a template targeting an earlier SDK, migrate its
handwritten Guest sources using the contract layout below. To develop against local sources, select source mode explicitly:

```shell
# In the Compukters checkout:
./gradlew stageAddonDevelopmentDependencies
# In the template checkout:
./gradlew build -PcompuktersWorkspace=../Compukters
```

Workspace mode uses the staged plugin and builds the current local APIs, compiler, platform and development mod
through a composite build. It never silently switches to downloaded dependencies. An already unpacked SDK can
instead be selected with `-PcompuktersSdkDirectory=/path/to/sdk`; this mode requires no Compukters source checkout.
For existing local first-party builds, `:addon-gradle-plugin:publishAddonSdkToMavenLocal` remains available.

The common API and target adapters are compile-only dependencies and carry the SDK version. Isolated TestKit
verification creates its own temporary Maven layout directly from the built SDK artifacts.

## Build an official addon independently

A standalone checkout of Create, Crafts & Additions, Connected, Sable, Propulsion, Aeronautics,
Cosmonautics or Orbitalis uses the published SDK selected by `compuktersRelease` (currently
Compukters 0.7.0). Run `./gradlew build` in the addon repository. Gradle checks the archive against
the release checksums. The Orbitalis integration also needs a named Orbitalis development JAR
with the 0.2.0 ship APIs. Pass `-PorbitalisDevJar=/path/to/orbitalis-development-mod.jar` or
point `-PorbitalisCheckout` to an Orbitalis source checkout.

To test a new SDK before publication, unpack its development ZIP and use the directory
containing `sdk.properties`. For example, from a standalone Create checkout:

```shell
./gradlew clean build -PcompuktersSdkDirectory=/path/to/unpacked-sdk
```

Inside `Compukters/addons`, stage the local SDK first with `./gradlew stageAddonDevelopmentDependencies`
in the core checkout. Nested addon builds select the local workspace automatically. For a separate
source checkout use `-PcompuktersWorkspace=/path/to/Compukters`. An explicit SDK directory
selects the unpacked SDK even inside the workspace. Use `-PcompuktersDependencyMode=release`
to select a published SDK in a nested build. A missing workspace SDK stops the build.

The Cosmonautics addon exposes world, vessel and orbit observations through generated records. Guest programs derive
values such as apsides from those records. Native addons may also define ordinary supported Guest helpers alongside their server operations.

## First-party addon versions

Create, Crafts & Additions, Sable, Propulsion and Cosmonautics use `x.y` versions. `x` identifies the addon's public API compatibility line; increment it
and reset `y` to zero for an incompatible public API change. Increment `y` for backward-compatible updates, including
fixes and additions. The number is independent of the Compukters version and is not three-part SemVer. Moving to a new
Compukters target line does not reset the addon version or require an API-line bump by itself.

The production archive also names the Compukters target line:

```text
compukters-create-1.21.1-neoforge-0.5-2.0.jar
```

Here `0.5` is the target Compukters major/minor line and `2.0` is the Create addon's own API/update version. The
`addonVersion` property in each first-party addon's `gradle.properties` owns its `x.y` value. Each repository owns
`gradle/addon-versioning.gradle.kts`, which derives the target line from the selected SDK and expands
the required base-mod dependency. The lower bound is the workspace version used to build the addon; the upper bound
is the next minor line. A build against Compukters `0.5.0` therefore requires `[0.5.0,0.6.0)`. A build against `0.5.3`
requires `[0.5.3,0.6.0)` even though its filename still contains `0.5`; use the declared dependency for the exact minimum.

An addon depending on another addon's API line 1 can declare a NeoForge dependency range `[1.0,2.0)`, or `[1.2,2.0)` if
it needs functionality introduced in update 1.2. This accepts later compatible updates while rejecting API line 2.
Keep capability ABI versions and ABI locks explicit; changing a release number does not automatically migrate them.
Guest build locks still identify exact addon bundle versions and content hashes and may require re-resolution/rebuild
when an addon is updated. A loader dependency range does not make previously compiled Guest artifacts interchangeable.

This policy covers the five first-party addons. Independent SDK users can retain their own mod versioning policy.
Stable development archive names and supported GameTest archive names are retained for the workspace's included-build composition. Each addon
`check` verifies its production filename, packaged version and Compukters dependency range through
`verifyAddonVersioning`.

## Apply the plugin

Keep the normal Kotlin, Loom and NeoForge setup of your mod. The template's
`gradle/compukters-sdk.settings.gradle.kts` resolves the SDK and configures plugin management. Existing builds can
use the same file and select the SDK explicitly. Point dependency resolution at the archive's `repository/` directory
as well; reserve the Compukters groups for that file repository so missing SDK artifacts fail at their source.
Then apply the matching Compukters plugin version:

```kotlin
// build.gradle.kts
plugins {
    kotlin("jvm") version "2.4.10"
    id("ru.lazyhat.compukters.addon") version "9.0"
    // Apply and configure Loom/NeoForge as usual for the target mod.
}

compuktersAddon {
    register("example")
}
```

The Guest API version defaults to the Gradle project's `version`; pass `version = "..."` only when those versions
intentionally differ. One registered addon produces one atomic Guest API bundle. Its packages can still be organized
freely beneath the addon namespace, while base-platform dependencies and capability wiring remain SDK internals.

The plugin adds the Minecraft-independent API and the NeoForge 1.21.1 adapter belonging to the selected SDK release as
`compileOnly`. A build targeting another supported version can set `adapterApiCoordinate` to the matching coordinate.
Do not shade or Jar-in-Jar either artifact into the addon: the separately installed Compukters mod supplies those
classes. Declare Compukters as a required dependency in the addon's `neoforge.mods.toml`, and add an ordinary
Compukters development mod with its own product version to the run configuration used by your Loom setup.

## Declare the Guest API

SDK 0.9 compiles `src/contract/kotlin` as native Guest Kotlin against the actual Guest stdlib, without a JVM
classpath. Package paths must belong to the addon namespace. Top-level annotated interfaces describe server operations;
those operations have explicit types and no bodies. Ordinary supported Guest functions, interface defaults and
value-class methods can live alongside them and execute in the VM. Boundary layouts still require immutable,
non-null constructor fields; generic boundary types, mutable stored state and operation defaults are rejected.

```kotlin
// src/contract/kotlin/example/sensors/Sensors.kt
package example.sensors

import ru.lazyhat.compukters.api.contracts.GuestCall
import ru.lazyhat.compukters.api.contracts.GuestService

@GuestService
interface Sensors {
    @GuestCall
    fun temperature(): Float
}
```

`@GuestDevice("example:sensor")` retains the interface and generates its internal handle implementation and typed discovery provider.
`@GuestResource` describes a host-owned handle returned by another method, such as a stock snapshot, without discovery.
Use `@GuestCall` for every immediate server operation, including observations, mutations and calls returning values.
Each gets a local `methodCommand(...)` factory returning `Command<T>`. `@GuestWait` is reserved for operations
allowed to retain a pending continuation and never gets a batch factory. A command failure is retained in its
individual batch result and does not roll back or stop remaining commands. `batch(commands)` returns `BatchResults<T>`:
iterate it to check every position, or use `results[command]` to retain that command's result type. Repeated objects
execute at every position and use `results.getAll(command)`; the singular accessor rejects ambiguous matches.

Boundary record types are discovered structurally from operation signatures, including nested stdlib and dependency
types; no record marker is required. Records keep the same constructor/factory checks and ABI lock validation.
When migrating older contracts, replace `@GuestRead` and `@GuestCommand` with `@GuestCall` and remove `@GuestRecord`.
Recompile Guest programs using batches: this SDK uses command capability ABI 2 and does not retain the old wire format.

The operation annotations have an optional `binding` parameter. Omit it for new methods: the SDK derives a name
from the class and method, so `LiquidThruster.setThrottle` becomes `liquidThrusterSetThrottle`. The class prefix
keeps methods such as `close()` distinct in the shared host handler. Set `binding` explicitly only when you need
a different ABI name, for example `@GuestCall(binding = "liquidSetThrottle")` to retain an existing lock entry
when migrating or renaming a method. Existing explicit names do not need to change.

`@Finite`, `@DoubleRange`, `@IntRange` and `@MaxLength` on parameters generate both Guest prechecks and authoritative
host validation. Generated hosts derive batch eligibility from the declarations; handlers do not maintain command-name sets.
Only methods marked `@GuestWait` may retain a pending continuation.

The build derives operation signatures, selectors, bindings, schemas, argument decoding and command factories.
`generateCompuktersGuestSources` writes the actual compiler input to `build/generated/sources/compuktersGuest/kotlin`.
Inspect those files to understand a wrapper. They are generated artifacts: handwritten Guest API files in the former
`src/compuktersAddon/kotlin` directory are rejected. The executable `.cagb` and its attached source archive contain
those same generated files. `compuktersGuestSourcesJar` and the consumable `compuktersGuestSources` configuration
expose them separately. `assembleCompuktersAddon` performs native analysis and compilation; no JVM classes or
`compileContractKotlin` task are created for this source directory. Host Kotlin compilation, `check` and
`assemble` depend on the compiled bundle. The Gradle configuration block remains `compuktersAddon { ... }`.

Use `compuktersGuestDependencies` for compiled Guest dependencies, for example
`add("compuktersGuestDependencies", project(":shared"))`. The outgoing `compuktersAddonBundle` variant supplies
the native artifact and its transitive Guest dependencies independently of host JVM dependencies.
Model discovery reports source paths, selected platform and dependency artifacts without running compilation or
updating the checked-in ABI lock. Only the explicit `updateCompuktersAddonAbiLock` task allocates or changes selectors.

**Evidence:** `ExternalAddonBuildTest` builds a standalone addon with a separate Guest dependency, executes the
generated host tests, packages the bundle and replays the build with configuration cache.
`DeclarativeNativeIntegrationTest.generatedValuesAndCommandsCrossTheRealNativeBoundary` compiles a consumer and
executes interface defaults, MFVC helpers, typed requests and partial batch failures through the pinned native VM.

## Implement and register the host

`assembleCompuktersAddon` generates a typed contract in the addon package. For the example above it provides
`ExampleCapabilityHandler` and `ExampleAddonContract`:

```kotlin
CompuktersAddonRegistry.register(ExampleAddonContract.guestApi(MyAddon::class.java)) { computer ->
    ExampleAddonContract.host(
        object : ExampleCapabilityHandler {
            override fun sensorsTemperature(): AddonCallResult<Float> =
                addonCompleted(readTemperature(computer.level, computer.position))
        },
    )
}
```

`CompuktersComputerContext` exposes the server level, computer position, and `adjacentDirection(side)` mapping without
requiring the addon to link against Compukters block implementation classes.

An addon can expose logical devices through block faces. Pass a
`CompuktersPeripheralProvider` as the third registration argument. It receives the loaded server level, contacted
block position, and the contacted face, then returns a canonical anchor and an optional
bounded provider key:

```kotlin
CompuktersAddonRegistry.register(
    ExampleAddonContract.guestApi(MyAddon::class.java),
    CompuktersAddonHostFactory { computer -> createExampleHost(computer) },
    CompuktersPeripheralProvider { contact ->
        resolveExampleMultiblock(contact)?.let { device ->
            CompuktersPeripheralDevice(device.controllerPosition, device.portKey)
        }
    },
)
```

Return the same canonical identity for every supported part of one multiblock. Compukters supplies the addon ID,
dimension, and lifecycle checks around that identity; the provider key should distinguish logical devices sharing one
anchor and must contain at most 128 printable ASCII characters. Existing addons may keep the two-argument
registration call and side-based discovery unchanged.

SDK 0.5.0 uses platform ABI 3 and standalone module format 5. Rebuild addon bundles against its base platform;
older encoded bundles are rejected. The SDK retains `CompuktersComputerContext.isPeripheralReachable(device)` for validating retained handles against the
computer's direct contacts and accessible network members. The check uses the canonical provider identity rather than the device name,
so renaming the same reachable device does not redirect or invalidate its handle. Addons should latch the first
`false` result when a handle must never revive after disconnection.

SDK 0.5.0 adds a fourth registration argument, `List<CompuktersPeripheralContract<*>>`, for typed providers.
Each contract has a unique namespaced id, a logical device key, and a resolver returning a
`CompuktersPeripheralEndpoint`. Its `identity` must be the pinned physical instance; `valid()` must reject
removal, replacement and unloading. The resolver receives a `CompuktersPeripheralLocation` with the canonical
anchor and a latching `isReachable()` check. One logical device may expose several contracts.

SDK 0.6.0 adds optional `CompuktersLeasedPeripheralEndpoint` callbacks. `acquire()` runs when an exact-instance
handle is retained, never during discovery. `release()` runs once on handle close, program disposal or invalidation,
including lost connectivity detected by the server tick. Several contracts may retain the same device in one
program: actuator implementations must keep it active until their final lease releases. Callbacks run on the
server thread and must tolerate device removal/replacement without modifying the replacement. Existing endpoints
and constructor signatures remain compatible; this does not change the VM, peripheral capability or checkpoint ABI.

`CompuktersAddonRegistry.registerCreativeItems("create") { listOf(PUMP_ITEM.get(), CLUTCH_ITEM.get()) }`
registers a lazy item group in the shared Compukters creative tab. Call it once during addon registration with a
unique lowercase addon ID; suppliers run only when tab contents are requested, after item registration. Base items
come first, then addon groups sorted by ID, preserving each supplier's order and suppressing duplicate items.
Addons without items need no registration and create no extra tabs.

For the IDE's **Copy lookup** action, optionally register the canonical Guest wrapper's fully qualified type:
`CompuktersPeripheralContract("create:speedometer", "speedometer", "create.kinetics.Speedometer") { location -> ... }`.
The wrapper must expose the typed provider's `named` lookup. The IDE lists each registered type for the logical
provider/device key and copies `create.kinetics.Speedometer.named("speedometer_1")`; it does not infer types from
block ids or contract names. Type metadata is bounded to 256 characters and must be a qualified identifier.
Existing constructors remain available. Addons that omit this metadata retain constant insertion and rename,
but cannot offer typed lookup copying. This host metadata does not change the Guest module or platform ABI.

The SDK generates device wrappers implementing `compukter.peripheral.Peripheral`; their companions inherit
`TypedPeripheralProvider<Wrapper>("addon:contract")`. The base implements typed `first`, `firstOrNull`, `filter`, `all`,
`at`, `atOrNull`, `named`, and `namedOrNull`. It owns bounded snapshots and exact-instance handles, with cleanup after
early return or predicate failure. Addon capabilities accept the retained base handle as an `Int`; authors do not
write the Guest handle plumbing.

In a host handler, use `computer.peripheral(contract, handle)` with the same descriptor object used at registration.
Forward `CompuktersPeripheralAccessException.kind` and `.message` through `addonFailed` rather than converting
stale or wrong-type handles into optional absence. Pending operations must revalidate access while polling.
The base checks descriptor identity, expected contract and latched reachability before exposing a typed endpoint.
Use `computer.peripheralAt(contract, side)` and `peripheralNamed(contract, name)` when adapting legacy
acquisition operations: they issue the same tokens as provider discovery and return zero only for absence.
`closePeripheral(contract, handle)` invalidates every alias of that token; a later acquisition receives a fresh token.
Release any addon-owned control lease when closing or resetting your host.
Provider roles are inferred from the interface in both source and admitted addon metadata, so no annotation is needed.
Value classes retain scalar direct-call signatures and use canonical managed wrappers in interface, nullable and
collection contexts. Implementing `Peripheral` does not require converting a device to an ordinary class.
Acquire Create and Propulsion devices through typed companion providers and `compukter.peripheral.Side`; their
earlier acquisition helpers and separate side types have been removed.
Changing a published wrapper's scalar/reference representation is a binary API change: increment the addon's `x`
compatibility line and rebuild dependents. Exact Guest bundle hashes still require re-resolution after an update.

Legacy registration overloads remain available for addons using their existing discovery helpers.

Handlers execute through the bounded server-side addon boundary. Return `addonCompleted(value)` for an immediate
result, `addonFailed(kind, detail)` for a descriptive Guest failure, or `addonPending { ... }` for a `@GuestWait` operation when the world operation
must wait. The generated host validates and decodes requests and routes completions back to the exact suspended Guest
task.

Call registration from your own NeoForge mod initialization. The generated `guestApi(...)` loader reads the bundle
from the addon's JAR; the plugin automatically packages it as `META-INF/compukters/addons/<addon>.cagb`.

## Preserve the ABI lock

Operation selectors are an artifact/runtime ABI even though addon authors never choose their numbers. Check in
`src/contract/addon.lock`. Create it, or update it after an intentional Guest API change, with:

```shell
./gradlew updateCompuktersAddonAbiLock
```

Review lock changes like a public API change. Reordering declarations preserves selectors, removed operations remain
as tombstones, and new operations append after all existing selectors. Ordinary builds run
`assembleCompuktersAddon` and fail when the checked-in lock is missing or stale.

The project's ordinary `jar`, `check` and Kotlin compilation tasks depend on the generated bundle and host contract.
The consumable `compuktersAddonBundle` configuration is also available to custom packaging or verification tasks.

## Joint development runs

[`addons/dev`](https://github.com/CertifiedBadIdeas/Compukters/tree/dev/addons/dev) composes the main mod and the
independent Create, Crafts & Additions, Sable, Propulsion and Cosmonautics builds, with Aeronautics 1.3.3 (including Simulated/Offroad) and Propulsion: Simulated 2.1
and Cosmonautics 26.12.310 on the runtime classpath. From that directory, run `./gradlew-sandbox-dev-parallel-summary verifyAddons`
for all five addon checks, or `./gradlew-sandbox-dev-parallel runGameTestServer` for their shared real NeoForge scenarios.
`runClient` and `runServer` use the same upstream dependency pins and ordinary development archives. Cosmonautics and
its addon are excluded from the GameTest composition because its Deep Space dimension is required on ticks and
is absent in vanilla GameTest worlds. This build
produces no distributable umbrella mod; adding another addon does not introduce a dependency between existing addons.


## Structured host results

Declare immutable data/value classes using non-null `val` fields containing Int, Long, Float, Double,
Boolean, Char, String or supported nested records. Methods do not affect their wire layout. Mutable stored fields,
constructor defaults, arrays, cycles and generic or nullable field types are rejected. The SDK resolves layouts from
the actual Guest declarations and handles
nested serialization. Record arguments are flattened into ordered scalar wire arguments, with a limit of 32 including
the SDK-owned device handle.

Use `value class` for immutable snapshots that should retain inline field representation. A native
`data class` has ordinary Guest object semantics; the SDK preserves the author's chosen representation.

Import Guest stdlib types directly, for example `kotlin.math.Vector3d` or `Rotation3d`. Types from declared
Guest dependencies follow the same structural validation as addon-owned types; there is no selected math-type list.
The SDK generates immutable JVM DTOs in each addon's namespace from those resolved layouts. Host handlers retain
typed arguments; flattening belongs to generated transport code. Guest method bodies are not copied to JVM DTOs.

Classes with constructor invariants use a raw response DTO and invoke the actual Guest constructor on return.
Private constructors require `kotlin.annotation.RecordConstructor` metadata naming a public companion factory.
An optional `normalize` field describes homogeneous floating components for generated host normalization.
Stdlib rotations use this metadata to cross as quaternion components and reconstruct through `fromQuaternion`;
this retains validation and normalization for nested rotations without a rotation-specific SDK rule.

The SDK generates a JVM mirror DTO, an ordered nominal schema and its typed response encoder. Authors return the
mirror through `AddonCallResult`; no reflection, handwritten operation numbers or Guest constructors are involved.
The ABI lock records the complete nested shape, so changing field order, name or type requires a reviewed ABI update.
Record bundles use CAGB 3 / lock format 2; scalar-only contracts retain their earlier encoding. Programs returning
ordinary data records require Runtime ABI 1.13. Value record responses require Runtime ABI 1.20;
current runtime transports use C ABI 23.

Limits are 8 nesting levels, 32 record/String nodes, 64 expanded fields, 4096 aggregate UTF-16 code units and a 64 KiB
response. The native boundary validates and copies caller-owned responses. Normal VM advancement allocates rooted
Strings and ordinary data objects in slices, then publishes the root atomically. Inline value roots and
nested inline fields create no Guest record objects; Strings and data fields still use managed storage.
Passing a value into Any, nullable or other reference contexts uses the ordinary value box. The host does not execute Guest construction code.
See [the Sable addon](https://github.com/CertifiedBadIdeas/Compukters-Addons/tree/main/sable) for a complete nested record
API and its real assembly/return GameTest.

Addon hosts are created separately for each live Guest program when it first calls an addon. A suspended parent
retains its host and devices while a child runs. Returning or failing from the child closes only the child's hosts;
stopping or removing the computer closes every host. Request IDs are unique for the lifetime of the native computer,
so a late completion cannot bind to a newer program. Host factories must return fresh instances and tolerate `close()`
without prior requests. The main mod delivers these lifecycle transitions on the server thread.
