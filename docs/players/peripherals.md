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

## Ethernet cables and switches

A computer has two independent rear Ethernet jacks. Facing the back, the right jack is interface 0
and the left jack is interface 1. A patch cable can connect these two jacks on the same computer. Crossings keep the lines separate.
The Network Switch has four identical RJ45 sockets on its front, arranged in two rows.
Use any socket for a computer or another switch. A cable between switches occupies one socket
on each. No power or configuration is required. Each switch adds one network tick to delivery.
A redundant cable stays connected but carries no traffic while another path completes the loop.
When the active path breaks, the switches can use the spare cable.
On both computers and switches, green indicates a live port and amber marks traffic. A switch learns source addresses, floods
broadcasts and unknown destinations, and forwards known unicast to the destination port.
For separate subnets, use both interfaces on a computer running a router program.

The former `peripheral_cable` block and item have been removed. Back up older worlds before
opening them. Old cable trees have no automatic conversion. Configurator bindings are independent.

### Inspect Ethernet traffic

Hold the Ethernet tester in either hand. Aim at a connected jack or its cable to see both
directions over the last 20 game ticks. Cyan markers follow the cable from its first plug
to its second, gold markers travel back. Red marks queue pressure or losses. The panel
shows bytes per game second, utilization, peak output queue depth in batches and dropped frames.
A tester receives aggregate data for up to 128 nearby active cables every five ticks.

Each direction has its own budget. A computer port supports 1024 bytes per tick and a
switch port supports 2048. The slower end sets the rate, giving 20 KiB/s per direction
for computer links and 40 KiB/s for trunks at 20 TPS. Each frame costs at least 64 bytes
including 18 bytes of framing. Larger batches span ticks. Each switch output queues
up to 64 batches, then drops excess traffic.

### Install a cable

1. Choose a prepared 1, 2, 4 or 8 m cable in Creative, or take a 50 m reel. **V** swaps ends on a loose cable.
   A reel exposes only the outer end. The first end wound onto the hub stays inside until
   the reel is unwound. To prepare a bare end, put
   the cable in your off hand with **F**. Right-click with a stripper, then with a crimper.
   Each crimp uses one RJ45 plug from your inventory.
2. Right-click a jack with the prepared cable in either hand. With the cable in your off hand,
   keep the crimper selected or empty your main hand. You can also start on the floor with
   any end and an empty main hand. A cable started from the main hand moves to your free
   off hand. Changing hotbar slots keeps it there.
   Right-click the floor with an empty main hand to fix the path in steps of 1/16 block.
   Mark a point at least every eight blocks.
   **Backspace** undoes a point or cancels an empty draft. Use the same controls with a tape
   measure and Shift-right-click to read the length.
3. If the second end has a plug, aim at a free jack and right-click with an empty main hand
   to connect the whole cable. The preview places the plug and fits the excess on the last span.
   The preview fits the actual length between the last mark and the jack. The free section
   sags under gravity and spare length can settle in loops on the floor. Earlier marks and
   other cables stay fixed. A 2 m patch fits two stacked computer ports one block apart.
   Plug sleeves and bends need clearance. If placement fails, add a waypoint to guide the
   cable around the obstruction or choose a different length.
4. To cut from a reel, select a stripper, shears or a sword. Aim at a jack or the floor.
   **R** cycles through 5, 20, 150 and 0 cm of extra cable. The dotted guide includes the rise
   to the port. A dashed ring marks the cut. Right-click to cut, then use a stripper and
   crimper to prepare the new end. A sword leaves a rough end. Short ends stay selected
   by the port while you remain within reach. Right-click the jack to connect.
   You can also select a target jack for a bare end before switching to a cutting tool.

To divide an installed cable, keep the off hand free, aim a cutting tool at the exposed jacket
and right-click when the ring appears. The two outer ends retain their plugs. Cutting a live link
disconnects it. To trim a cable during installation, mark a point past the intended cut,
then aim back at the fixed section and cut. The remaining section stays attached to the reel.
Use **Left Alt** to wind it back.

**G** switches between manual placement (default) and laying while walking. Start with a
right-click in either mode. Walking adds marks underfoot about every three quarters of a block.
Right-click to mark a precise turn. Selecting a socket or switching to a tool pauses walking
placement. Changing modes leaves all existing marks intact.

With an empty main hand, press the drop key (**Q** by default) to set down the cable. During installation
it parks the remaining stock at the last mark. During recovery it puts the wound portion
back on the floor, still attached to its cable. With an item in your main hand, **Q** drops
that item as usual.

During installation the server reserves the first jack and keeps the material in your inventory
until confirmation. Aim at the floor and press **P** to put down the remaining coil or reel.
Walking more than half a block beyond your interaction range also sets it down at the last
fixed point. A selected destination stays unplugged until you confirm it. Right-click the coil
or reel with both hands empty to take it in your off hand and continue installation. The item shows the remaining
length and stays attached to the line. **Left Alt** picks it up for winding. Right-click while
winding to resume installation. Unconfirmed drafts expire on logout.

### Recover and store a cable

Right-click a plug with an empty hand to hold it. This also disconnects an inserted plug.
Right-click a free socket to reconnect, or press **Left Alt** to start winding the held end.
Moving away lifts the free section from the floor. If the cable goes taut, it releases only
as many marked points as necessary within four blocks of you. If the next point is too far,
the cable is obstructed, or the remaining length runs out, the end slips out of your hand.
A plugged-in far end stays connected. **Backspace** or right-clicking the ground releases the end.
During installation, **Left Alt** and **Backspace** both undo one step.

To wind a laid cable, leave your off hand free and aim at a loose end with an empty main
hand or an empty spool. Partially wound cable stays in the off hand. Press **Left Alt**
once per section, working back through the marked points. Stay within reach of the working end.
Right-click the last plug to disconnect it before taking the final section. You can do this
while holding the recovered cable.

One loose cable fits in one slot up to 10 m. If the next section would exceed that limit, the
collected coil stays on the ground, attached to the rest of the line. Aim at it with an empty
spool and press **Left Alt** to pick it up. Press again to continue. Walking too far also leaves
the coil or reel at the working end. Pick up a parked reel with an empty hand and **Left Alt**.
**B** transfers a cable to or from a spool within the same limits. A reel label shows its accessible end.
A reel with two plugs uses the whole cable by default. Choose a cut with **R** only if you intend
to shorten it. Shift-right-click the floor to store up to four loose
coils totalling 20 m, or a single reel of up to 50 m. Pick up a stored coil with an empty hand.
Keep the route loaded while using the link.

## Send a message over a cable

Connect the first rear jack on each computer with one Ethernet cable. On first boot with an empty `/home` and no
`/etc`, the system enables automatic addressing on the first cable. Give one computer a
name with `net name station`. The name persists in `/etc/hostname`. Without a custom name
the system uses a name derived from the low 32 bits of an attached interface MAC. Run this program on the station.

```kotlin
import compukter.network.Messages

fun main() {
    val door = Messages.open("door")
    try {
        println(door.receive().text())
    } finally {
        door.close()
    }
}
```

On the other computer, use `net info` to see its own name and address, `net discover` to
list nearby computers and services, and `ping station` to time an ICMP Echo round trip in ticks.
The timer starts after name discovery and includes address resolution on the link.
To reach a different subnet, configure routable addresses and use a numeric target such as
`ping eth0 10.0.1.2`. Name discovery stays local. A router can return `Time exceeded`
when the packet runs out of hops or `Destination unreachable` for a missing route.

Use `net probe station` or `net probe eth0 10.0.0.2` to test the local UDP service on port
5353. An IP stack can answer ICMP even when the directory service is absent. If the
name cannot be discovered, try both commands with the computer's IP address.

Use `ping --watch station` or `ping -w 169.254.202.207` to keep checking connectivity.
The first probe runs immediately. Further probes start 20 game ticks after each reply or wired error.
After a radio error, each computer waits an extra 0–39 ticks to spread retries across the channel.
The retry window doubles on consecutive radio errors up to 320 ticks and resets on success.
Names are resolved again on every attempt. Press **Ctrl+C** to stop.

Then run this program. The station should print `open`.

```kotlin
import compukter.network.Messages

fun main() {
    Messages.send("door", "open")
}
```

- Names are case-sensitive and use 1–32 ASCII letters, digits, underscores or hyphens.
  If two neighbors offer `door`, choose one with `Messages.send("station/door", "open")`.
  Ambiguous names in the directory raise `IOException`. Choose unique computer names.
- Send a `ByteArray` for binary data. A message carries up to 4050 bytes, including UTF-8
  text. Check `isText` before using `text()`, or read `bytes` directly. A timed call such
  as `door.receive(100)` returns null on timeout. Closing the channel or exiting releases the name.
- `Messages.discover()` lists other computers running the service on this link. A scan
  uses two 16-tick rounds and counts each responding MAC once. Results are shared for up to 60 ticks. Name and service changes
  normally invalidate the cache sooner. Retry if the list changed during a scan.
  A snapshot fits up to 32 neighbors and 4058 encoded bytes. Overflow produces an error.
  Messages use best-effort UDP. Sending does not confirm delivery. Names are unauthenticated.
- For programs also reading local IPC, pass the same `Sockets` instance to
  `MessageClient(sockets, 0)` and use its methods throughout. Pass 1 for the second cable or 2 for direct radio.

## Inspect blocks from a drone

Inside a Kotlin string, type `minecraft:` or `#` for suggestions. Press **Ctrl+Space** inside
the quotes to search by ID or by name in your client's language. Use the arrow keys
and **Tab** or **Enter**, or click a row. **Esc** dismisses the list. Choosing a result
replaces the entire string content with its canonical ID and preserves the quotes.
The IDE narrows suggestions to blocks in `BlockInfo.matches` and to items in
`ItemInfo.matches` and `CollectPolicy.register`, including tags from the corresponding registry.

In a writable Kotlin file press **Ctrl+Shift+B** or click **Resources…**.
Switch between **Blocks**, **Items** and **Tags** by clicking a tab or pressing Tab.
Search by ID, namespace or name in the current client language. Use `#ingots`
to find tags by path or translated name. If nothing matches, the catalog suggests
similar words for terms of four or more characters. Copy and insert always use
the original ID or tag. On the first two tabs, combine an exact tag with
other terms, such as `#minecraft:logs oak` or `create: #c:ingots`. Type `#`
alone to list tags. The same tag name can have different members in each registry.

Hover a result for details. Click a tag to search for it in **Tags**. Click
a member in the details panel to search for its ID in **Blocks** or **Items**.
The wheel scrolls either list one row at a time. Ctrl-click to insert a quoted selector and right-click
to copy it without quotes. A brief **Copied** label marks the exact row in the
list or details panel. Press Esc to return to the editor and Ctrl+V to paste.
Enter inserts the selected result. A double-click
also inserts a block or item. Hover a quoted tag in source for registry counts
and example icons. A tag missing on this server can still be used in source.

IDs appear in light pink and tags in gold, both with a preview icon. Hover the line to see the localized name,
ID, base hardness and tool requirement. On lines with multiple IDs, hover the
specific string or icon. Hover the literal itself to see its Kotlin type and the
preview in one panel. Blocks without an item use a generic icon.
For a declaration like `val furnace = "minecraft:furnace"`, hovering the variable
at its declaration or a use shows the block under the Kotlin signature. This also
works for item IDs like `"minecraft:stick"` and for `const val` IDs that Kotlin can
evaluate at compile time. Mutable variables, custom getters and dynamic expressions keep their ordinary Kotlin hover.

```kotlin
import compukter.drone.Drone
import compukter.peripheral.Side

fun main() {
    val drone = Drone.current
    if (drone.detect(Side.front)) println("Block ahead")
    val below = drone.inspect(Side.bottom) ?: return
    println(below.id)
    if (below.matches("#minecraft:mineable/pickaxe")) println("Use a pickaxe")
    if (below.matches("minecraft:furnace")) println(below.property("lit"))
}
```

Use `Side.front`, `back`, `left`, `right`, `top` or `bottom` relative to the current
facing. Air returns `false` from `detect` and `null` from `inspect`. Fluids count as blocks.
An unavailable drone, an unloaded neighbour or a position beyond the world limits raises
`IllegalStateException`. A probe never requests a chunk load.

The snapshot keeps its original `id`, `hardness`, `requiresCorrectToolForDrops`,
`properties` (strings like `lit=false`) and `tags` (IDs like `minecraft:mineable/pickaxe`)
after the drone moves. `property(name)` returns null for a missing key.
A clear block check alone does not guarantee a successful move. Entities can still occupy the space.

## Fly a drone

Place a **Drone** from the creative tab. Its blue eyes face forward. Open its
terminal and run `net name scout` and `net radio on 17`. On another computer
run `net radio on 17`, then `ping --watch scout`. Run this program on the drone.

```kotlin
import compukter.drone.Drone

fun main() {
    val drone = Drone.current
    val flight = drone.forward(10)
    flight.onFailure { println("Stopped after ${flight.completed} steps ($it)") }
    if (flight.isFailure) return
    drone.turnRight().getOrThrow()
    drone.up().getOrThrow()
}
```

`forward()`, `back()`, `left()`, `right()`, `up()` and `down()` move one block.
`turnLeft()` and `turnRight()` rotate a quarter turn in place. A successful
command waits four ticks. The program and radio keep running after each step.
Reception still depends on distance and terrain.

Check the result before continuing. Clear solid blocks or fluids (`BLOCKED`)
and colliding entities (`OCCUPIED`). The drive will not load chunks (`UNLOADED`)
or cross the world border or height limit (`OUT_OF_WORLD`). Disconnect cables
and end position-bound peripheral sessions before flight (`ATTACHED`).
`UNAVAILABLE` includes a busy drive. Calling `Drone.current` on a stationary
computer throws `IllegalStateException`.

Each command accepts a nonnegative step count (default 1). The first failure
stops the command. Read `completed`, `remaining` and `error` to decide whether
to reroute or retry later. Two drones facing one another will both return
control to their programs. `getOrThrow()` returns the completed count on success.
Use `Drone.currentOrNull` or `Inventory.currentOrNull` to probe for hardware.
Replace the earlier `Drone.current()` with `Drone.current` and comparisons to
`MoveResult.SUCCESS` with `.isSuccess`.

### Carry items

Right-click a drone to open the terminal alongside its 4×4 cargo grid and your
inventory. Shift-click to move a stack between them. Slots 1 through 16 travel with the drone,
survive saves and drop their contents when the drone is broken.

The four **Modules** slots beside the cargo grid accept drone hardware. Find the
**Drone Manipulator** in the creative tab or use `/give @s compukters:manipulator`.
Shift-click it in your inventory to install it. A folded gripper appears between the runners.
Shift-click the installed arm to remove it. Only one arm can be fitted. A second one goes
into cargo if there is space. Modules travel and drop with the drone. The Guest inventory
still addresses cargo slots 1 through 16 only.

### Click a block with the manipulator

Put a torch in cargo slot 2. Leave the space directly in front of the drone empty,
with a solid block under that space. Run this program with the manipulator installed.

```kotlin
import compukter.drone.Manipulator
import compukter.peripheral.Side

fun main() {
    val arm = Manipulator.currentOrNull ?: return
    arm.select(2)
    arm.use(Side.front, Side.top, sneaking = true).getOrThrow()
    arm.emptyHand()
    arm.attack(Side.front).getOrThrow()
    arm.release().getOrThrow()
}
```

Each call to `Manipulator.current` returns a new empty-handed handle. Keep the
handle to reuse its selection. Different handles can select different slots
without affecting each other. The cargo itself is shared, so the item in the
selected slot can change before a click. A drone accepts one click per tick.

The first successful click claims the physical arm for the calling process.
Other processes receive `ArmError.BUSY` immediately, even on later ticks.
Reading `current` or selecting a slot does not claim the arm. All handles in
the owning process share the claim. Call `arm.release()` before handing work
to another program. Exiting the program also releases the arm. A release
does not grant a second click in the same tick.

`select(1)` through `select(16)` refer to the current contents of a cargo slot.
An empty selected slot reports `EMPTY`. Use `emptyHand()` to press a button or
toggle a lever with `arm.use(Side.front)`. Removing the module makes existing
handles report `UNAVAILABLE`. The `current` getter throws if the module is absent.

The side selects a neighbour in the drone's current orientation. By default the
click hits the centre of the face towards the drone. The second side selects an
explicit face. Use `sneaking = true` for secondary use. Block items can target
an empty adjacent cell. When that cell is air, other items receive a single
use in the selected direction. For example, select a stack of snowballs and
call `arm.use(Side.top)` to throw one upwards. A single attack can break a torch. Harder blocks only
receive the initial hit. Drops appear in the world. The returned `ArmResult`
describes the click, so inspect the block to check its new state.

Use `mine` for sustained block breaking. Entity combat and held item use are
not supported. The drone acts through a survival-mode fake player
named `Drone-<device ID>`. Its profile UUID stays stable across movement.
Protection mods can deny interactions. The drone does not inherit an operator’s
permissions.

Open a drone or computer terminal to see its unsigned decimal device ID.
Click the title to copy the number. The drone title matches the actor name
shown in interaction logs. The number is a short label derived from the permanent
identity. Use the full profile UUID for permissions since short labels can collide.

### Pick up loose items

Install a manipulator. Call `Inventory.current.collect()` to search the 3×3×3
cube centred on the drone or `collect(Side.front)` to target one adjacent cell.
A stack counts if its hitbox intersects the search area, even when its centre
lies outside. Pickup delays, reserved drops and server pickup rules apply.

Both cargo and arm handles accept the same filters. Pass a policy directly,
keep a configured handle, or use a scoped receiver. An explicit policy overrides
the handle's filter for that call. The original handle keeps its filter.

```kotlin
val cargo = Inventory.current
val policy = CollectPolicy.register(include = setOf("#c:gems", "#c:raw_materials"))
try {
    cargo.collect(Side.front, policy).getOrThrow()
    val collector = cargo.withCollectPolicy(policy)
    collector.collect().getOrThrow()
    cargo.withCollectPolicy(policy) {
        collect(Side.bottom).getOrThrow()
        collect().getOrThrow()
    }
} finally {
    policy.close()
    Manipulator.current.release()
}
```

The default policy accepts all items. `CollectResult.count` counts individual
items moved into cargo. Zero means nothing was picked up. A full inventory
leaves the remainder in place. Check `CollectResult.error` for failures such
as `BUSY`. All forms share the manipulator's process lock and click budget.

### Mine blocks and choose which drops to keep

Install a manipulator and put a pickaxe in cargo slot 1. This example mines
the block ahead and the block above. It leaves dirt and cobblestone in the world.

```kotlin
import compukter.drone.*
import compukter.peripheral.Side

fun main() {
    val arm = Manipulator.current
    val policy = CollectPolicy.register(
        exclude = setOf("minecraft:dirt", "minecraft:cobblestone")
    )
    try {
        arm.select(1)
        val miner = arm.withCollectPolicy(policy)
        miner.mine(Side.front).getOrThrow()
        arm.mine(Side.top, policy).getOrThrow()
    } finally {
        arm.release()
        policy.close()
    }
}
```

`mine` waits for the block to break over game ticks. Tool choice affects speed,
wear and drops. Check the returned `ArmResult` before moving. A changed target,
tool or housing can interrupt mining. Replacing a container with an identical
one returns `INTERRUPTED` and leaves the new inventory untouched. Removing
the arm stops the action.
Stopping the process releases the arm and clears the breaking animation.

The default `CollectPolicy.ALL` collects eligible drops. `CollectPolicy.NONE` leaves
every drop in the world. Items that do not fit stay beside the broken block.
Filters accept item IDs and item tags prefixed with `#`. For example,
`include = setOf("#c:ores", "#c:raw_materials", "#c:gems", "minecraft:ancient_debris")`
matches any listed item or tag. A mined ore can drop raw material, so filtering
only on `#c:ores` may miss it. Each collection checks the current item tags,
including changes from data pack reloads. Unknown tags match nothing.
`BlockInfo.matches` uses the same syntax with the inspected block's ID and block
tags from the snapshot. Its `tags` list still contains IDs without `#`.

Use `val stack = Inventory.current.inspect(1) ?: return` to read an occupied
slot in one call. The snapshot contains `id`, `count` and item `tags` without
the prefix. Both `stack.matches("minecraft:oak_log")` and
`stack.matches("#minecraft:logs")` run locally. Inspect again to refresh the
snapshot after a transfer or a tag reload. An empty slot returns null.

Omit `include` to allow every item. An empty include set
accepts nothing. Exclusions win if both lists contain the same ID.

Register a policy once and reuse it across tasks in one process. A configured
arm copies the selected slot. Changing that copy leaves the original selection
alone. The scoped form `arm.withCollectPolicy(policy) { mine(Side.front) }` reuses
the same policy and does not close it. Close it once finished. Closing twice
is safe. New calls with a stale policy return `INVALID_POLICY`. Exit cleans up
all registrations. Policies survive hibernation for restored processes.

### Transfer cargo

Place a barrel of stone below the drone and an empty barrel one block ahead at
the same level as the first barrel. Leave the flight path clear.

```kotlin
import compukter.drone.Drone
import compukter.drone.Inventory
import compukter.peripheral.Side

fun main() {
    val hold = Inventory.current
    if (hold.count(1) != 0) return
    val loaded = hold.pull(Side.bottom, 1, 16)
    if (loaded.completed == 0) return
    println(hold.item(1))
    Drone.current.forward().getOrThrow()
    hold.push(Side.bottom, 1, loaded.completed).getOrThrow()
}
```

`pull` fills the specified drone slot from an adjacent block inventory.
`push` unloads that slot. Sides rotate with the drone. The accessed face
controls which items can pass. Request 1–99 items (default 1). Partial transfers
keep their progress. Inspect `completed`, `remaining` and `error` before retrying.
Failures include `EMPTY`, `FULL`, `NO_CONTAINER`, `UNLOADED` and `UNAVAILABLE`.
`item(slot)` returns a registry name or an empty string.

## Direct radio

Each computer has a built-in `wlan0` interface. Radio starts off. To connect two
running computers within 64 blocks of each other in the same dimension, run
`net radio on` on both. This starts `netd2` on channel 1. On the first computer
run `net name station`. On the second run `net discover`, then `ping station`.
Try the [door programs](#send-a-message-over-a-cable) above on these two computers.
With the first cable unplugged, both programs use the radio without code changes.

- `net radio` shows the current channel. `net radio on 17` selects channel 17.
  Channels 1–255 are shared. Anyone in range can join the same channel.
- `net radio off` stops the service and switches the radio off. Tuning is local
  to the current session. After a reload, turn the radio on again.
- Two built-in radios reach 64 blocks in open air, measured centre to centre
  in three dimensions. Each direction depends on the sender's power and the
  listener's sensitivity. Hearing a transmission alone does not guarantee
  a reply will reach the sender. Computers do not relay frames.
  Both endpoints must run. Unloaded terrain between them contributes no loss.
- Run `ping wlan0 station`, then `net radio`. **Last RX** shows the last received
  signal on this interface, from any sender. It stays at that reading until
  another frame arrives or you retune. A reading of 1 still works.
- At 32 blocks the signal starts at 25/100. Each opaque block costs 12 points,
  fluid costs 18 and other non-air blocks cost 3. At zero the frame is lost.
  After changing a wall, send another ping to measure the new signal.
- **Busy ticks** counts ticks spent waiting for nearby transmitters since tuning.
  A transmitter waits if it can hear an earlier transmission on its channel.
  Walls affect reception only. Distant transmitters can reuse the channel.
  If the counter grows rapidly, try another channel on both computers.
- Channel numbers are public. Use a separate cable network for physical isolation.
- With an active first cable, select radio explicitly with `net discover wlan0`,
  `ping wlan0 station` or `ping -w wlan0 station`. Otherwise the default switches
  to the enabled radio. Check its address with `ifconfig wlan0`.
  Each automatic `ping --watch` attempt selects the current default interface again.

## Run commands on another computer

Use a trusted in-game network. An approved client can run programs, read files
and modify the Guest filesystem with the same permissions as the owner. The
protocol sends plain datagrams. The displayed number helps identify a request,
but it cannot authenticate either computer. A public radio channel is a poor
choice for private files.

1. On the destination computer run `net name station`, then `remote serve`.
2. On the client run `remote station`. You can also use its IPv4 address.
3. Check the client address and compare the number on both screens. Enter
   `yes` on the destination to allow this one session. Any other answer denies it.
4. At the client's `remote>` prompt, try the following commands. The first
   reads the destination's name. The next two copy a local file there and back.

```text
cat /etc/hostname
put "pump control.kt" pump.kt
get pump.kt "pump backup.kt"
exit
```

Retries keep the same number. If you interrupt the client and reconnect from
the same address and computer, the server shows `Request changed`. Press Enter
to discard the old prompt, compare the new numbers and type `yes` again.
The server waits for the client to confirm before showing an active session.
Both computers need the updated remote protocol (version 2).

Press Tab at `remote>` to complete on the destination computer. This sends your
draft to the approved peer before you press Enter. For `put`, the source path
completes locally and the destination remotely. For `get`, the source completes
remotely and the destination locally. Tab on a local path stays on your computer.
A second Tab lists the cached matches.

Append an interface on either side to override automatic selection, for example
`remote serve eth1` and `remote station eth0`. Both sides need a working return
path. The server listens on UDP port 4022 for one connection. It stops after
the session ends. Ctrl+C on the server stops remote access. The idle timeout is
2400 network ticks.

- Paths without a leading slash start in `/home` on the corresponding computer.
  Omit the destination to use the source's file name. Existing files are refused.
- Copies preserve bytes, including binary data. They do not install executables.
  Each side commits the destination only after the final block. A lost final
  reply can leave the sender uncertain, so check the destination after a timeout.
- Commands run as Guest background processes. The client sees the tail of the
  process log after completion. Long-running commands are stopped after 200
  network ticks. Programs needing keyboard input or a full-screen display
  require the local console.

## Diagnose a cable

- Run `ifconfig` to check all interfaces or `ifconfig eth1` for one port. The first
  line shows link state and, on an active link, the 64-bit MAC. A link can be up while its service
  is stopped. A running service reports its IP and prefix, socket count and any configured
  gateway, DNS server or lease expiry.
- Run `route` or `route eth0` to see the connected subnet and any usable default gateway
  for each managed interface. Each interface has its own IP stack. This command does
  not inspect static routes inside standalone router programs.
- Run `net discover` on the first interface or `net discover eth1` on the second.
  Start the second service with `service start netd1` if needed. On a cache miss the
  service broadcasts a query to 255.255.255.255 on UDP port 5353. Peers reply directly
  with their names and published services. The query stays on the local link.

## Share a cable between applications

`netd0` manages `eth0` and `netd1` manages `eth1`. The second service is opt-in. Existing
installations keep their service choices. Use `service enable --now netd0` to turn on
automatic startup and start the service. Before using a standalone stack or raw frames,
run `service disable --now netd0`. Choose one owner per interface. UDP port 5353 belongs
to the discovery service on managed interfaces.

Use these commands on a managed sender to reach the echo program below.

```text
netd static eth0 10.0.0.1/24
service restart netd0
netd status eth0
```

The service reads `/etc/netd0.conf` at startup. The default `netd auto eth0` probes for a free
link-local address. Use `netd dhcp eth0` with a DHCP server or give a static address with optional
gateway and DNS server, e.g. `netd static eth0 10.0.0.1/24 10.0.0.254 10.0.0.53`. Use `0.0.0.0`
for an absent gateway. Pick a unique static address on each computer.

- Apply a saved change with `service restart netd0`. This invalidates open sockets.
- Use `service start netd0` or `service stop netd0` for this boot. Use `service disable --now netd0`
  to stop the service and clear autostart.
- `service status netd0` shows process state. `netd status eth0` prints saved settings, then live
  addressing and socket count when ready. Check `service logs netd0` for acquisition failures.
- `netd lookup eth0 station` queries the configured in-game DNS server.

```kotlin
import compukter.network.Sockets

fun main() {
    val net = Sockets()
    val socket = net.bind(0, 0)
    try {
        socket.send(0x0a000002, 3000, byteArrayOf(42))
        val reply = socket.receive(100)
        if (reply != null) println(reply.payload.size)
    } finally {
        socket.close()
    }
}
```

Create one `Sockets()` per process. Port zero selects a free port, while a fixed port belongs
to one process until close or exit. Use `net.info(0)` for the live address and `net.lookup(0, "station")`
for name resolution. A missing DNS record returns zero. Each UDP datagram carries up to 4058 bytes.
Each interface supports 16 ports with eight queued datagrams per port and a shared 48 KiB
receive payload limit. Excess datagrams are dropped.
A receive deadline starts when the service handles the request. Zero checks the queue once.
Timeout returns null. A local reply can wake a waiting client in the same tick when the
computer has quota left. A poll still requires an IPC round trip.

Use `net.receiveMessage(false)` for unrelated IPC in the same process. Keep a single reader
and one outstanding socket call. Reopen sockets after a service restart, link change or lease
expiry. A disconnected interface, full mailbox or unavailable service can raise `IOException`.


## UDP on a local cable

Run one `IpStack` per active interface and share its sockets within the program. The stack handles
incoming frames while your program calls `pump`, receives data or resolves an address. Keep a server
running to answer requests. A plain cable has no built-in DHCP or DNS service.

On the receiver, bind UDP port 3000 and echo the first datagram.

```kotlin
import compukter.network.IpStack

fun main() {
    val net = IpStack(0)
    net.configure(0x0a000002, 24, 0, 0)
    val socket = net.bind(3000)
    val request = socket.receive(1200)
    if (request != null) socket.send(request.source, request.port, request.payload)
    socket.close()
}
```

On the sender, use a different local address on the same subnet.

```kotlin
import compukter.network.IpStack

fun main() {
    val net = IpStack(0)
    net.configure(0x0a000001, 24, 0, 0)
    val socket = net.bind(2000)
    socket.send(0x0a000002, 3000, byteArrayOf(42))
    val answer = socket.receive(100)
    if (answer != null) println(answer.payload[0])
    socket.close()
}
```

The example uses 10.0.0.1 and 10.0.0.2 with a 24-bit prefix. Zero gateway and DNS values disable
those services. A static configuration assumes an unused address. Call `net.available(ip)` to
probe first, or `net.autoConfigure()` to probe link-local candidates in 169.254/16. Link-local packets
stay on their cable. Addresses are signed Int bit patterns. Catch `compukter.io.IOException` on
disconnect and reopen the interface after checking its new wiring.

## Routing, address leases and names

Set up two subnets using four computers. Call the router’s rear interfaces 0 and 1 west and east, respectively. Connect the client, the service computer and the west port to a
switch. Connect the east port directly to the echo server by a separate cable.

| Computer | Address | Gateway |
|---|---|---|
| Router, west | 10.0.0.1/24 | — |
| Router, east | 10.0.1.1/24 | — |
| Service computer | 10.0.0.2/24 | 10.0.0.1 |
| Echo server | 10.0.1.2/24 | 10.0.1.1 |
| Client | DHCP pool starting at 10.0.0.10 | supplied by DHCP |

On the router, keep both interfaces running.

```kotlin
import compukter.network.IpStack
import compukter.network.Router
import compukter.concurrent.Tasks

fun main() {
    val west = IpStack(0)
    val east = IpStack(1)
    west.configure(0x0a000001, 24, 0, 0)
    east.configure(0x0a000101, 24, 0, 0)
    val router = Router(west, east)
    while (true) {
        router.step()
        Tasks.sleepTicks(1)
    }
}
```

On the service computer, offer eight addresses for 2000 link ticks and publish an IPv4 name.

```kotlin
import compukter.network.*

fun main() {
    val net = IpStack(0)
    net.configure(0x0a000002, 24, 0x0a000001, 0)
    val leases = DhcpServer(net, 0x0a00000a, 8, net.gateway, net.address, 2000)
    val dns = DnsServer(net)
    dns.put("echo.test", 0x0a000102)
    while (true) {
        leases.step(1)
        dns.step(1)
    }
}
```

On the echo server, use the local receiver example with
`net.configure(0x0a000102, 24, 0x0a000101, 0)`. On the client, request a lease before binding a socket.

```kotlin
import compukter.network.*

fun main() {
    val net = IpStack(0)
    Dhcp.acquire(net)
    val target = Dns.lookup(net, "echo.test")
    if (target == 0) return
    val socket = net.bind(2000)
    socket.send(target, 3000, byteArrayOf(42))
    val answer = socket.receive(300)
    if (answer != null) println(answer.payload[0])
    socket.close()
}
```

Call `Dhcp.acquire(net)` again before `net.leaseUntil` to renew. Applying a configuration clears
receive queues. DNS is local and authoritative. A missing record returns zero. Timeouts use
link ticks. Addresses and records live in the Guest service program. These protocols operate only
inside Compukters and never contact host services.

## Raw frames

`Network.broadcast(bytes)` and `Network.sendTo(peer, bytes)` send on interface 0.
`Network.flood(nic, bytes)` and `Network.unicast(nic, peer, bytes)` select the interface.
`Network.read(nic, ticks)` returns a raw envelope with the sender at offset 2 and data at 10.
`Network.observe(nic, ticks)` waits for a new emission on that cable. Its envelope contains the
sender at 2, the destination at 10 and data at 18. Empty results indicate a timeout. A monitor does
not drain the normal inbox. Envelopes fit 4096 bytes. Observation supports up to 4078 bytes of
payload. Do not mix independent readers on a single interface. Recompile programs for network ABI 3.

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
