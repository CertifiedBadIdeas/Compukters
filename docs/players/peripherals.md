---
layout: default
title: Peripherals and networks
description: Connect computers to adjacent or named devices and understand device lifetime.
section: players
permalink: /PERIPHERALS/
---

# Peripherals and networks

A computer can reach devices directly on its six faces or through a remotely bound peripheral network. A device API belongs to
the integration that provides it: displays and Redstone Ports are built into Compukters, while Create and Propulsion devices need their
corresponding addons.

## Connect a device

For a directly adjacent device, use `Device.at(Side.front)` or the API's existing side helper. Sides are relative to the computer's
front face: `front`, `back`, `left`, `right`, `top` and `bottom`.

For a remote connection, use the Peripheral Configurator:

1. Hold RMB, point at **Network binding** in the radial menu, then release RMB. A short click performs the selected action; Escape or the center of the menu cancels mode selection.
2. Click an unbound computer or device to create a network. Clicking an already bound member selects its network.
3. Click other computers and devices to join them to the selected network. The selected configurator glows.
   Unnamed devices receive a name such as `display_1` or `speedometer_1`. The first free number is selected within
   this network; existing names are preserved. Names use the technical device kind and are independent of game language.
4. Hold RMB and select **Naming** to return to naming mode. Click a peripheral to give it a name, or click a computer to
   inspect its network. The inspector shows unavailable devices and lets you remove members.
   Click **Edit** beside the network name to rename it.
   The network name appears in the crosshair panel to help you tell networks apart. It can match a device name.
   Click **Save** beside the field or press Enter to apply a new name. **Close** discards your edit.
   Scroll long lists with the mouse wheel, drag the scrollbar or click above or below the thumb
   to move one page. Your name edit stays in place.

Shift-use in the air clears the selected network. In network mode, Shift-click a member to unbind it;
in naming mode, Shift-click a peripheral to clear its name. A member belongs to one network at a time;
unbind it before joining a different network. Device names must be unique within the network.

The network persists independently of its computers. After replacing a computer, select the existing network by
clicking one of its peripherals, then bind the new computer. Other members keep their bindings and names. A replacement
peripheral does not normally inherit the removed block's membership. A matching display panel placed inside an
existing screen automatically rejoins that screen and its network; see [Display]({{ '/DISPLAY/' | relative_url }}).

Each computer can reach loaded peripherals in the same dimension within 64 blocks of itself, measured in three dimensions.
The server can configure this through `peripherals.access_radius` (1–1,024 blocks). Joining a distant member is allowed:
a network can extend arbitrarily far, but each computer has its own accessible subset. No chunks are force-loaded.
With [Compukters: Sable]({{ '/SABLE/' | relative_url }}), distance follows the current construction position, rotation
and scale. The same network can connect devices on shore and on separate constructions. Assembly and return retain
bindings and names; no special Guest API is needed.

Computer Cables form a shared network. Connect computers with a continuous line and add branches to
reach more computers. Each computer takes one adjacent cable. Lines may turn and run vertically.
Loops and connections to an occupied port are rejected without consuming the item. Keep the whole
cable tree and neighboring chunks loaded. One segment supports up to 4096 cable blocks and 1024 computers.

Cables do not participate in peripheral discovery. Bind peripherals with the configurator; old cable connections are
not migrated automatically. Direct adjacent access still works without binding.

For example, open a named display:

```kotlin
import compukter.display.TextDisplay

fun main() {
    val screen = TextDisplay.named("panel")
    screen.writeAt(0, 0, "Connected")
}
```

The published image remains visible after the program exits. An adjacent display can instead be opened with `TextDisplay.at(Side.front)`. Follow the
[display guide]({{ '/DISPLAY/' | relative_url }}) for bounds and output ownership.

## Send messages between computers

Connect two powered computers by cable. Start this listener on one computer. It replies directly to
the sender of the first IPv4 datagram.

```kotlin
import compukter.network.Ipv4

fun main() {
    val request = Ipv4.receive()
    Ipv4.sendTo(request.peer, request.source, request.protocol, request.payload)
}
```

On the other computer, send a broadcast with experimental protocol number 253.

```kotlin
import compukter.network.Ipv4

fun main() {
    Ipv4.broadcast(253, byteArrayOf(0, -128, -1))
    val reply = Ipv4.receive()
    println(reply.payload.size)
}
```

The sender prints `3`. A third computer on a branch can receive the broadcast too. The direct reply
goes only to the sender's interface under normal address filtering. A shared cable provides no
confidentiality. Peripheral access still requires proximity or a separate binding.

Each computer derives a stable 169.254.x.y address from its interface. No DHCP service is needed.
`Ipv4.send(destination, protocol, payload)` works with an IP address alone by broadcasting on the
cable and checking the destination in Guest code. `sendTo` also takes the 64-bit next-hop address.
This initial local stack supports payloads up to 4066 bytes. It has no address conflict negotiation,
routing, fragmentation or delivery acknowledgments. Use one receiver per interface.

The raw `Network.send` and `Network.receive` methods now use frame envelopes. For plain bytes use
`Network.broadcast(bytes)` or `Network.sendTo(peer, bytes)`. Recompile old programs for network ABI 2.
Reads suspend while the inbox is empty. A cable change can interrupt a pending operation with
`compukter.io.IOException`. Reacquire peers after reconnecting. Inboxes are volatile and hold 16 frames.
Slow readers may lose packets. Cable repair, chunk unloading and hibernation do not preserve old queues.

## Typed discovery

Device classes also act as providers. For example, `TextDisplay`, `RedstonePort`, Create's `Speedometer`, `Stressometer`,
`RotationController`, `Pump`, `Clutch`, `StockTicker` and `Boiler`, and Propulsion's `CreativeThruster` and
`CreativeVectorThruster` share these methods:

| Method | Result |
| --- | --- |
| `first()` / `first { predicate }` | First matching device; throws `NoSuchElementException` if absent |
| `firstOrNull()` / `firstOrNull { predicate }` | First matching device, or null |
| `all()` / `filter { predicate }` | List of reachable devices, optionally filtered |
| `at(Side.front)` / `atOrNull(Side.front)` | One device on that relative computer face |
| `named("name")` / `namedOrNull("name")` | One uniquely named reachable device |

```kotlin
import create.kinetics.Speedometer
import compukter.peripheral.Side

fun main() {
    val moving = Speedometer.firstOrNull { it.speed() != 0f }
    println(moving?.speed())
    for (gauge in Speedometer.filter { it.speed() > 64f }) {
        println(gauge.speed())
    }
    println(Speedometer.atOrNull(Side.top)?.speed())
}
```

Discovery follows a deterministic order by device anchor coordinates, addon id and logical device key.
`first` and `firstOrNull` stop as soon as the predicate matches. A predicate receives the typed device and may call
its operations. Snapshot resources are released after a normal return, an early match or a thrown predicate.
Optional methods return null for absence; invalid names, ambiguous names, wrong device types and resource limits
remain errors. Missing strict side/name selections throw `NoSuchElementException`.

The computer retains at most 1,024 typed handles across all integrations, with at most four open discovery snapshots
and 1,024 entries per snapshot. Discovery stays in loaded chunks. In the IDE, provider values have a dedicated color
and a **P** completion badge; the same name used as a device type keeps ordinary class presentation.
Device wrappers are value classes implementing `Peripheral`: direct device calls
use scalar handles, while nullable values, interface references and collections use typed managed wrappers.
The old `Display`, `Kinetics`, `Boilers`, `Logistics`, `Thrusters` helpers and their separate side types are removed.
Use typed providers and the common `Side` instead. Create uses addon API `2.1`; Propulsion uses API `2.0`.
Rebuild dependent Guest bundles and programs against the updated
platform; exact bundle versions and hashes still govern compiled artifacts.

## One program owns a device

Acquiring a typed device reserves it exclusively for that running program, including read-only use. Another
program receives `compukter.io.IOException` while it is busy, even on the same computer. VM tasks inside one
program share its handles; a child process has its own ownership and cannot borrow its suspended parent's device.

Discovery snapshots do not reserve unread devices. Selecting entries, including entries passed to predicates,
acquires handles. The program retains these handles until its device API closes them, the program exits, or
connectivity is lost. A second typed view of the same device does not bypass ownership. After hibernation,
restoring a persistent handle requires the device to be reachable and available again.

## Device handles have a lifetime

A handle refers to the device you acquired, not whichever block later occupies its position. Removing, replacing,
unloading or disconnecting a device can invalidate it. Reconnect and acquire a new handle instead of assuming an old
one will retarget. An expired typed handle fails with `compukter.io.IOException`; it never revives after reconnection. Control-release behavior depends on the device API. Hibernation can rebind a retained handle when the
provider supplies a persistent instance identity and the same device is reachable on wake. Previously observed
stale handles remain stale; an address alone never identifies a replacement device.

| Device | Guide |
| --- | --- |
| Redstone Port | [Redstone]({{ '/REDSTONE/' | relative_url }}) |
| Text display | [Display]({{ '/DISPLAY/' | relative_url }}) |
| Create gauges and rotation controller | [Kinetics]({{ '/CREATE-KINETICS/' | relative_url }}) |
| Create Stock Ticker | [Logistics]({{ '/CREATE-LOGISTICS/' | relative_url }}) |
| Create steam boiler | [Boilers]({{ '/CREATE-BOILERS/' | relative_url }}) |
| Propulsion creative engines | [Propulsion]({{ '/PROPULSION/' | relative_url }}) |

While holding the configurator in either hand, nearby configurable devices receive softly pulsing outlines. Members
of a bound network share a color; hovering a member or selecting the network emphasizes the whole nearby group.
Outlines are hidden behind blocks. The crosshair panel shows the current mode, target name, network and action hints.
Use the item in the air to cycle modes, or shift-use it in the air to clear the selection. Display assembly also
shows screen boundaries, holes and unjoined replacement panels; see [Display]({{ '/DISPLAY/' | relative_url }}).
