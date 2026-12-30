# Lesson 2. Open a door over radio

Keep the iron door and Nettop from [lesson 1](../door/README.md) at the entrance.
Move the button to a guard post with a second Nettop. Pressing the button sends
one `open` command. The computer at the entrance closes the door about three
seconds later, even if the guard turns off the remote.

The same programs also work [over Ethernet](#connect-over-ethernet).

## Build the guard post

Add a Nettop, a Storage I drive, a generator with coal and two radio adapters
to the first setup. The built-in modem talks to peripherals. The two radio
adapters will carry messages between computers.

For **two adapters**, gather 16 copper ingots, 6 redstone dust, 2 glass blocks,
2 gold ingots and 1 lapis lazuli. The copper includes both lightning rods.

1. Craft two Redstone Transmitters as you did for the Nettop. Pick one up
   to unlock the adapter recipe.
2. Craft Printed Circuit Boards (PCB) twice. Pick up the four boards to
   unlock the Integrated Circuit (IC) recipe.
3. Turn one board into two chips. Craft each radio adapter by stacking
   the three parts vertically. You will have one spare board.

```text
     PCB ×2                IC ×2           Radio adapter ×1

Copper Dust  Copper    Gold Lapis Gold       Transmitter
  ·    Glass   ·       Dust  PCB  Dust            IC
                                                 PCB
```

## Install the adapters

1. Wait for the door to close, press Ctrl+C in the terminal and turn off the Nettop.
2. Place the stone button on the floor to the left of the second computer.
   Start with the computers five blocks apart in clear sight of each other.
   Both front panels face up in this top view.

   ```text
                ↑                        ↑
   [Button] [Remote]  ·   ·   ·   ·   [Gate] [Door]
           [Generator]              [Generator]
   ```

3. Shift + right-click each powered-off case. Insert a radio adapter into
   the expansion slot. Leave Ethernet unplugged. Install the OS on the new
   drive only, following lesson 1. Power on both machines.

## At the entrance

Run these commands one at a time.

```text
net name porch
net radio on 17
edit gate.kt
```

You named the computer `porch` and tuned its radio to channel 17. Check for
`wlan0 channel 17`. Enter the [receiver program](gate/src/main.kt) in the editor.
Save with Ctrl+S and exit with Ctrl+X. Run `kotlinc gate.kt`. When you see
`compiled: /home/gate`, run `gate`.

Once you see `Gate ready`, close the terminal window and leave the program running.

## At the guard post

```text
net radio on 17
edit button.kt
```

Enter the [remote program](button/src/main.kt). Save and exit as before.
Run `kotlinc button.kt`, then `button`. When you see `Button ready`, close
the terminal window and press the stone button once.

Watch the door open, stay open after the button pops back out and close by
itself. Wait until it closes and try again. This time, turn off the remote
while the door is open.

## Follow the command

In `porch/door`, the first part names the computer. The second names the service
the receiver opened with `Messages.open("door")`. The remote waits for input on
its left and calls `Messages.send("porch/door", "open")`. It waits for the button
to pop back out so that a single press sends one command.

When the receiver reads `open`, it powers its right side, waits 60 game ticks
and clears the signal. At 20 TPS this takes three seconds. Commands sent during
that wait can queue up and open the door again.

- `Queued` confirms that the remote service accepted the message into its queue.
  If the door stayed closed, check which side of the case it is on.
- `No confirmation` means the remote received no acknowledgement. The command
  might still have arrived. Check the door, both power supplies, the radio
  channels and the `Gate ready` message. The remote will wait for another press.

To check the connection, stop `button` with Ctrl+C and run `net discover wlan0`.
Look for `porch/door`. Run `clear`, start `button` again and wait for a fresh
`Button ready` message. If several players are trying this
nearby, pick a different name in place of `porch` and change the address in the
remote program to match. Anyone on the channel can send commands. Use a practice
door with nothing valuable behind it.

Wait for the door to close before stopping `gate` with Ctrl+C. Stopping a program
leaves the last output in place. Turning off the case clears it.

## Connect over Ethernet

Keep the button and door in the positions shown above. Skip the radio adapters
and the `net radio` commands. Each Nettop has a built-in `eth0` port.
To try expansion cards, install an Ethernet ×1 card in each powered-off case
and connect the new `eth1` ports.

For the built-in ports, gather seven copper ingots, six iron ingots, seven
planks and two glass blocks. That covers the reel, plugs and both tools.
You’ll have five plugs left after the first cable.

1. Pick up iron and craft an empty spool. Combine it with five copper ingots
   for a 50 m reel. Copper also unlocks the stripper and a batch of eight
   RJ45 plugs. Pick up the plugs to unlock the crimper. It takes one plug
   to craft the crimper and two more to finish the cable.
2. Hold the reel in your off hand. Right-click with the stripper, then the
   crimper. Move the reel to your main hand, empty your off hand and
   right-click the first socket.
3. Walk to the second socket and right-click it with an empty hand to mark
   the end. Right-click with the stripper to cut the cable, then again to
   strip it. Crimp the end and right-click the socket with an empty hand.
4. Power on the computers. Name the receiver `porch` and start `gate` as
   described above. On the remote, run `net discover eth0` or use
   `net discover eth1` for the expansion card. Look for `porch/door`,
   start `button` and press the button. The door should open for about
   three seconds.

[Lesson 3. Count button presses on a display](../counter/README.md)
