---
layout: default
title: Propulsion addon
description: Control liquid, Creative and Creative Vector Thrusters from Guest Kotlin.
section: players
permalink: /PROPULSION/
---

# Propulsion addon

Control standard liquid, Creative and Creative Vector Thrusters from Kotlin. Use normalized throttle, steer vector nozzles,
and read typed engine state. Install [Compukters: Sable]({{ '/SABLE/' | relative_url }}) separately if your program also
needs construction pose and velocity.

The device classes also support shared typed discovery: `first`, `firstOrNull`, `filter`, `all`,
`at`/`atOrNull`, and `named`/`namedOrNull`. See [typed peripheral discovery]({{ '/PERIPHERALS/' | relative_url }}).
Use these typed providers for every device lookup.

## Install

Install Compukters: Propulsion, the base mod and its upstream runtime on client and server:

| Component | Target |
| --- | --- |
| Minecraft | 1.21.1 |
| NeoForge | 21.1.252 or newer |
| Create | 6.0.10 through 6.0.x |
| Sable | 2.0.7 |
| Propulsion: Simulated | 2.1 (Modrinth wejNGLcX) |
| Simulated | 1.3.3, supplied by the Aeronautics 1.3.3 bundle |

The Compukters addon does not require Compukters: Create or Compukters: Sable. Its upstream mods still require the
runtime above, including Simulated even though upstream Propulsion metadata omits that dependency.

Addon releases use independent `x.y` versions. For example, `compukters-propulsion-1.21.1-neoforge-0.5-2.0.jar` is
addon 2.0 for the Compukters 0.5 line. Loader metadata enforces the exact minimum; see the
[addon overview]({{ '/ADDONS/' | relative_url }}) for compatibility and project selection.

## Guest API

**Breaking change in addon 4.0.** Install Compukters 0.7.0 and Propulsion 2.1 together.
Earlier addon versions and compiled programs are incompatible. Replace thrust suffixes from
`Kn` to `Pn` and rebuild. Thrust follows the pN units in the goggles and server settings.

### Command lists (addon API 4.0, Compukters 0.7.0)

Each engine has `setThrottleCommand(throttle)` alongside the immediate `setThrottle` call.
Creative engines also have `setThrustPercentCommand`; creative vector engines have
`setVectorCommand`, `setThrustPnCommand` and `clearThrustOverrideCommand`. These methods return
`compukter.commands.Command<Unit>` and appear in ordinary member completion. Creating a description
validates and captures arguments without sending a request or claiming control.

```kotlin
import compukter.commands.batch
import compukter.concurrent.async
import propulsion.thrusters.LiquidThruster

fun main() {
    val left = LiquidThruster.named("left")
    val right = LiquidThruster.named("right")
    val commands = listOf(left.setThrottleCommand(0.4), right.setThrottleCommand(0.4))
    val pending = async { batch(commands) }
    for (result in pending.await()) result.getOrThrow()
    readln()
    for (result in batch(listOf(left.setThrottleCommand(0.0), right.setThrottleCommand(0.0)))) {
        result.getOrThrow()
    }
}
```

One batch applies all positions in order in one server-thread delivery. A disconnected, closed or
unavailable engine produces a failed result at its position while the remaining commands still run.
Earlier effects are not rolled back. Descriptions can be reused; each submission executes them again.
The protocol allows up to 32 commands/4096 encoded bytes, also bounded by the full per-tick host-request
allowance (16 by default). See [device command lists]({{ '/KOTLIN-SUPPORT/tasks/#device-command-lists' | relative_url }})
for results, quotas and task lifetime.

### Immediate calls and observations

Select `addons = ["propulsion"]` in `compukter.toml` (format 3). Place the engine against any face of the computer or
bind both to the same peripheral network, and name the engine with the Peripheral Configurator. Ordinary Creative Thruster
multiblock contacts resolve to their controller.

For an independent standard **Liquid Thruster** (`createpropulsion:thruster`, addon API 4.0):

```kotlin
import propulsion.thrusters.LiquidThruster

fun main() {
    val engine = LiquidThruster.named("main-engine")
    val state = engine.state()
    check(state.usableFuel)
    println("Fuel: ${state.fuelAmountMb} / ${state.fuelCapacityMb} mB")
    println("Nominal thrust: ${state.nominalThrustPn} pN")
    println("Up axis: ${engine.mount().forceY}")
    engine.setThrottle(0.375)
    readln()
    engine.setThrottle(0.0)
    engine.close()
}
```

`state()` samples `gameTick`, native throttle/effective throttle, `nominalThrustPn`, `currentThrustPn`,
fuel registry ID, remaining/capacity mB, `usableFuel`, startup progress, activity and unobstructed blocks.
Nominal thrust includes native fuel/atmosphere factors but excludes startup, throttle and obstruction;
current native thrust is authoritative. Reads do not advance an engine or consume fuel. A dry engine
reports zero usable nominal thrust. The Guest controller must monitor depletion and choose a response.
`mount()` returns the same computer-relative, construction-axis geometry as Creative Vector engines.

`setThrottle(0.0..1.0)` uses exclusive program control and native engine cadence. Exact zero clears
commands inside upstream's deadband. Close, cancellation and invalidation restore native redstone;
powered redstone can therefore restart the engine. Native payload copies preserve fuel and discard
unowned digital commands. Checkpoints preserve program control through normal identity checks.
This contract excludes solid, ion, liquid vector and multiblock engines, and offers no thrust override.

For **Creative Vector Thruster** (`createpropulsion:creative_vector_thruster`):

```kotlin
import propulsion.thrusters.CreativeVectorThruster

fun main() {
    val engine = CreativeVectorThruster.named("main-engine")
    engine.setThrustPn(120.0)
    engine.setVector(0.6, -0.4)
    engine.setThrottle(0.75)
    println(engine.state().currentThrustPn)
    readln()
    engine.close()
}
```

`setVector(x, y)` uses local nozzle coordinates −1..1, not world coordinates or degrees. Fractional targets retain upstream Float precision without
redstone-level rounding; ordinary nozzle smoothing still applies. Digital steering overrides the target while live redstone-link
inputs keep updating; release restores the latest link inputs. `setThrustPn` temporarily overrides the base creative
thrust before throttle and atmosphere, within `state().maxThrustPn`. It does not change the saved scroll-wheel setting.
`clearThrustOverride()` returns that setting while keeping ownership. Close, program completion, loss of access and
computer removal release throttle, steering and custom thrust together. Saves and Sable copies preserve redstone
signals and saved configuration without carrying program commands; client update packets retain visual state.

`mount()` returns `CreativeVectorThrusterMount` without claiming control: `constructionId`, integer
`offsetX/offsetY/offsetZ` from the calling computer's block to the engine's block, and `forceX/forceY/forceZ`
for the neutral (zero-steering) force direction. On a Sable construction these use plot axes, so offsets and
corner assignments survive world translation/rotation. In the ordinary world the ID is empty and axes are world axes.
The engine must share the computer's construction (or both be outside constructions); a different construction
throws IllegalStateException. Reachability, replacement and handle validity use the same checks as `state()`.
Neutral direction describes mounting, not current smoothed nozzle steering; it is a unit axis vector.
Use offsets to assign roll/pitch torque signs instead of treating peripheral names as geometric labels.

`CreativeVectorThrusterState` includes `gameTick`, requested/effective throttle, `thrustPn`, `maxThrustPn`,
`customThrust`, `currentThrustPn`, target/current X/Y coordinates, `startupProgress` and `active`. Both thrust fields
use pN; current output and current vector represent the upstream tick, which may lag commands. Finite input/range
checks apply on both sides; exceeding the server-configured thrust limit throws IllegalStateException.

For the ordinary **Creative Thruster** (`createpropulsion:creative_thruster`):

```kotlin
import propulsion.thrusters.CreativeThruster

fun main() {
    val engine = CreativeThruster.named("main-engine")
    engine.setThrustPercent(50)
    engine.setThrottle(0.75)
    val state = engine.state()
    println(state.configuredThrustPn)
    println(state.currentThrustPn)
    readln() // Keep the program alive while it controls the engine.
    engine.close()
}
```

`setThrustPercent(1..100)` changes the saved engine setting (upstream index 0..99). At full throttle, configured thrust
is this percentage of the server-configured maximum for the current single-block/2x2x2/3x3x3 engine. This setting
persists after the program exits. `setThrottle(Double 0..1)` changes the live normalized digital input; Propulsion
stores Float precision and ignores input changes no greater than 1e-4. The adapter preserves its ordinary startup,
fade, atmosphere and obstruction behavior; requests do not advance physics or add VM turns.

A modifying command claims exclusive program ownership. Acquisition and `state()` are read-only and do not claim it.
The shared peripheral registry may reject another program already at lookup while the endpoint is owned.
An attached ComputerCraft peripheral prevents a new Compukters writer. Concurrent takeover by other mods is outside
the exclusive Compukters lease contract; cleanup does not overwrite an attached ComputerCraft controller.

Program completion/stop, computer removal, and observed loss of access release the digital input and restore normal
redstone. Reachability validation runs on server ticks only for owned engines, including while the program waits for input.
Release also clears the program's stored shutdown envelope before restoring engine settings and immediately
recalculates Creative thrust. Liquid release only invalidates the native thrust cache, without advancing fuel consumption. Unpowered redstone produces no residual program thrust or handoff spike.
Powered redstone may immediately request thrust. `close()` releases control early and invalidates the handle.
Stale/disconnected/replaced/unloaded handles throw IllegalStateException; reacquire by name after reconnecting.
Aliases acquired by the same program for the same engine share one handle, so closing one closes all its aliases.
NaN, infinities, values outside 0..1, and percentages outside 1..100 throw IllegalArgumentException before a command.
The computer admits at most 1,024 live typed peripheral handles across all integrations; handle IDs are not reused.

## Hibernation

Running programs preserve their variables, target position, PID state and engine handles across computer reload,
construction unload/reload and orderly world shutdown. Owned ordinary/vector engines regain saved throttle,
steering and custom thrust commands before the program continues. Engine UUIDs distinguish the same device from a
replacement: a missing, disconnected or replaced engine leaves its old handle stale. Another program or an attached
ComputerCraft controller is never overwritten; a control conflict abandons saved execution and cold boots the
computer with `/home` retained.

Thrust can lapse while the computer is unloaded or restoring. Aeronautics/Sable physics continues; this is not an
uninterrupted-flight guarantee. Nozzle smoothing and startup remain Propulsion-owned. The installed Create addon
allows hibernation when unused; active unsupported Create resources still cause a fresh boot. Moving/splitting a
construction does not automatically relocate old peripheral handles.

## State and units

`state()` returns an immutable `CreativeThrusterState` from one server-thread request. It includes world `gameTick`,
requested `throttle`, `effectiveThrottle`, `thrustPercent`, `configuredThrustPn`, `currentThrustPn`, `startupProgress`,
`active`, `startingUp`, `fadingOut`, multiblock `width`, and `unobstructedBlocks`.
Configured and current thrust are pN; current output converts Propulsion units using the server's conversion
factor. Current thrust is the last output
computed by Propulsion's ordinary tick, so a command and immediate observation need not report the new physical output.
Snapshots retain their values after later engine changes.

Other thruster types are not exposed by this addon. See the [Propulsion API reference]({{ '/guest-api/propulsion/' | relative_url }})
for exact signatures. Build commands, serialization behavior and test coverage live in
[Maintain first-party addons]({{ '/ADDON-CONTRIBUTING/' | relative_url }}#propulsion).

## Auxiliary liquid burners

The addon includes read-only `propulsion.heat.LiquidBurner`. `state()` returns native tick, fuel ID,
finite buffer amount/capacity in mB and burning status. Include these buffers when calculating
a whole ship's stock. Native burners and Stirling engines own heat, consumption and mechanical
startup; this API does not supply fuel or override heat. Bind devices and handle stale observations
through the same exact-device peripheral contract as thrusters.
