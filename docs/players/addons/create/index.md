---
layout: default
title: Create addon
description: Connect Compukters programs to Create kinetics, Stock Tickers, and steam boilers.
permalink: /CREATE/
section: players
---

# Create addon

The optional, separately installed Create addon connects Compukters programs to Create machinery on **Minecraft
1.21.1**. Install Compukters, the Create addon, and Create **6.0.10 through 6.0.x** on both client and server. The base
Compukters mod works without Create; the addon is unavailable on Minecraft 26.1.2.

Addon releases use `x.y`: an API compatibility line and a compatible update number. For example,
`compukters-create-1.21.1-neoforge-0.5-2.0.jar` targets the Compukters 0.5 line and is addon version 2.0. The loader
metadata enforces the exact minimum base-mod version. See [addon versioning]({{ '/ADDON-DEVELOPMENT/' | relative_url }}#first-party-addon-versions).

The [Create API reference]({{ '/guest-api/create/' | relative_url }}) lists the addon declarations and their source
files. Its Kotlin types link to the [Compukters Core API reference]({{ '/guest-api/guest/' | relative_url }}).

## What programs can do

| Area | Supported devices | Program actions |
| --- | --- | --- |
| [Kinetics]({{ '/CREATE-KINETICS/' | relative_url }}) | Speedometer, Stressometer, Rotation Speed Controller, programmable Pump and Clutch | Read speed, stress, and capacity; wait for changes; set a target speed, reverse pump flow or connect a load. |
| [Logistics]({{ '/CREATE-LOGISTICS/' | relative_url }}) | Stock Ticker | Find stock by item ID, inspect exact variants and counts, and request packaging to an address. |
| [Tanks]({{ '/CREATE-TANKS/' | relative_url }}) | Ordinary Create fluid tanks and compatible subclasses | Read native fluid, amount, capacity and multiblock size through any segment. |
| [Boilers]({{ '/CREATE-BOILERS/' | relative_url }}) | Active steam boiler through any Fluid Tank segment | Read incoming water supply, water and heat gauge levels, effective boiler level, and passive heating. |
| Railways | Train Station | Read track connection, station name, and the name and UUID of a present or approaching train. |
| Display output | Display Link attached to the computer | Publish a line of Guest text to the selected target. |

<figure class="showcase">
  <img src="{{ '/assets/images/boiler_showcase.png' | relative_url }}" alt="A Compukters text display showing live water, heat, and level readings beside a Create steam boiler">
  <figcaption>The boiler readings on this screen come from the Create addon; the <a href="{{ '/DISPLAY/' | relative_url }}">Text Display</a> belongs to the base mod.</figcaption>
</figure>

## Control loading for one train

Bind the Train Station as `platform` and a programmable clutch driving the loading belt as `loader`.
`create.trains.TrainStation.named("platform").state()` reads one native observation. It reports
`stationName`, `trackConnected`, `gameTick`, `approaching`, `present`, `trainId` and `trainName`.
An unlinked station or clear platform returns empty train fields. Compare the UUID only while
`present` is true to enable the belt. The name can change and different trains can share it.

The Create addon's `examples/station-loading` Guest project displays the platform state via
Display Link and prints train UUIDs in the terminal. Run it without arguments to identify the cargo
train, then restart it with that UUID as its argument to enable loading.

## Show shaft speed and stress on a Create Display Board

Power the board with a kinetic drive. Select it as the target of a Display Link, then place the link on the
computer. In the link settings select **Computer text** and the destination row. Bind a Speedometer and
Stressometer to the computer and name them `drive_speed` and `drive_stress`. Enable `create` in the project.

```kotlin
import compukter.concurrent.Tasks
import create.display.DisplayLink
import create.kinetics.Speedometer
import create.kinetics.Stressometer

fun main() {
    val shaft = Speedometer.named("drive_speed")
    val load = Stressometer.named("drive_stress")
    while (true) {
        DisplayLink.setText("${shaft.speed()} RPM  ${load.stress()} SU")
        Tasks.sleepTicks(20)
    }
}
```

All links using this source on the same computer read its last published line. The line survives program exit
and world reload. Use `DisplayLink.setText("")` to clear it. A line accepts up to 256 characters and excludes
line breaks and control characters. Each link refreshes every 20 game ticks while enabled. Create controls
the available board width and the destination row.

## Enable the addon in a project

With a computer attached in the IDE, accepting a completion for a Create device such as `Pump`, `Clutch`, `Speedometer`, `StockTicker`, or `Boiler` enables the
addon for the project. You can also add it to `compukter.toml`:

```toml
format = 3
name = "create-monitor"

addons = ["create"]
```

The IDE records the exact addon version in `compukter.lock`. A project can use the addon only when its attached server
provides a compatible installation.

## Connect and name devices

Programs can reach a supported device on one of the computer's six adjacent sides. For a more distant device, place
Peripheral Cables between it and the computer. Cables can branch and loop, and discovery stays within loaded chunks;
there is no controller block to configure.

Use a Peripheral Configurator on a supported device to assign a name, then acquire it by that name in a program. Names
contain 1–32 lowercase letters, digits, underscores, or hyphens and begin with a letter. Shift-use clears a name.
The name stays with the device across rewiring and world reloads. Names must be unique among devices reachable from a
computer; a duplicate name causes acquisition to fail instead of selecting one device. The configurator can also show
the devices reachable through a cable.

Handles refer to the exact acquired device. If it is removed, replaced, unloaded, or disconnected from the computer,
the handle expires. Reconnect and acquire a new handle to continue. Devices and cables never force chunks to load.

Start with the [kinetics guide]({{ '/CREATE-KINETICS/' | relative_url }}),
[Stock Ticker guide]({{ '/CREATE-LOGISTICS/' | relative_url }}), or
[boiler guide]({{ '/CREATE-BOILERS/' | relative_url }}) for code examples and operation limits.

## Development verification

The standalone addon has its own Minecraft 1.21.1 GameTest server with Compukters, Create 6.0.10 and the addon loaded.
Run it independently from the base mod's GameTest server:

```sh
cd addons/create
./gradlew-sandbox-dev-parallel-summary check
./gradlew-sandbox-dev-parallel runGameTestServer
```

The tests build real devices, bind computers and devices to peripheral networks with the server configurator, and
compile and execute addon-enabled Guest Kotlin programs on placed computers. They cover motor-driven gauges,
controller writes, network removal and reconnection, block replacement, duplicate-name rejection, and expired handles.
Replacement scenarios remove the old unavailable member through the network inspector before binding and naming its
replacement. The boiler scenario contacts a non-controller tank segment, supplies water through Create's fluid
capability, and checks passive heat, engine removal and restoration, tank replacement, and network disconnection.
Test classes are excluded from ordinary client/server runs and production archives. The base Compukters GameTests continue to run without Create.

For the visual check, launch `./gradlew-sandbox-dev-parallel runClient` from the addon directory in a disposable world.
Bind a computer, Speedometer, Stressometer, Rotation Speed Controller and four-block Fluid Tank boiler to one network
with the Peripheral Configurator. Name each device and inspect the network members; attempt a duplicate name and
verify the conflict is visible. Remove and rebind a member and confirm the displayed availability changes. Compare a
program's boiler readings with Engineer's Goggles, then remove/rebuild its engine and replace a tank segment; old program handles must fail before reacquisition. Record a screenshot or short recording.
This client observation is separate from automated server verification.
