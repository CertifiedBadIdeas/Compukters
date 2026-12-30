# Open an iron door with a Nettop

[По-русски](README.ru.md)

Pick up redstone dust to unlock the generator and component recipes. Craft three pairs of
memory chips. Use two for the Nettop and four for Storage I. The computer needs no extra cards.

## Place the blocks

Stand behind the Nettop looking in the direction its front panel faces. The computer's left
and right now match yours. Place a stone button on the floor immediately to its left, an
iron door to its right and a generator directly behind it. Leave out redstone wiring.

```text
             ↑ front
[Button] [Nettop] [Door]
        [Generator]
```

Press the button. The door should stay closed. If it opens, look for another power source.

## Run the program

1. Right-click the generator and place coal in the top slot. When the buffer starts
   filling, close the window. Shift + right-click the computer, put Storage I
   below the CPU and memory, then choose **Install OS** and confirm.
2. Close the assembly screen and right-click the case away from its power button.
   At the `>` prompt, type `edit door.kt` and enter [the program](src/main.kt).
3. Press Ctrl+S to save and Ctrl+X to exit. Run `kotlinc door.kt`. Once you see
   `compiled: /home/door`, type `door` and press Enter.
4. When you see `Door ready`, close the terminal. Press the button twice, letting it
   release each time. The door should open and close on each press.

The loop waits for any input on the left, sets the right output to 15, waits for the input
to fall to zero, then clears the output. To stop the loop, wait for the door to close and
press Ctrl+C in the terminal. Stopping the program leaves the last output in place.
Turning off the computer clears it. Run `door` again after powering back on.

## Move the door controller to Compact

Keep the button, door, generator and Storage I drive. Craft another Redstone
Transmitter for the case.
For a Compact with a Basic CPU and 512 KiB of RAM, craft three batches of
printed circuit boards (PCBs) and three batches of integrated circuits (ICs).
The ICs use three of the six boards. Pick up an IC to unlock the case and CPU
recipes in the recipe book.

Starting from raw materials, the upgrade including the second generator costs
7 iron ingots, 21 copper ingots, 6 gold ingots, 13 redstone dust, 4 lapis lazuli,
3 glass blocks and 8 cobblestone. You will have one IC left over.

1. Craft a Compact case, Basic CPU, 512 KiB RAM and passive heat sink.
   Prepare a second generator and fuel. Basic draws up to 8 FE/t. Each
   generator supplies 4 FE/t with the default settings.
2. Wait for the door to close. Shift + right-click the Nettop, select
   **Power off** and shift-click the drive to remove it.
3. Replace the Nettop with the Compact facing the same way. Place the second
   generator on top. Fuel both generators.
4. Install the CPU, the heat sink on top of it, the RAM and your original drive.
   Select **Power on**. The drive already contains the OS.
5. Run `door` at the prompt. When you see `Door ready`, press the button.
   The door should open and close without recompiling the program.

## Move the program to Desktop

If you need a second drive, move the controller to Desktop. Reuse both
generators, the Basic CPU, the RAM and the system drive from Compact.

1. Pick up an IC to unlock the air cooler and Storage II and III (12 and
   16 MiB). Craft two advanced ICs. Pick them up to unlock Desktop and
   Storage IV (20 MiB).
2. Craft the case and air cooler at a regular crafting table. The case uses
   both advanced ICs. Storage IV takes one more.
3. Wait for the door to close and power off Compact. Remove the heat sink
   first, then the CPU, RAM and drive. Replace the case with Desktop facing
   the same way. Keep both generators connected.
4. Install the CPU, the air cooler on top of it and the RAM. Put the original
   system drive in the first drive slot. An optional second drive stores data
   under `/mnt/data`.
5. Power on, run `door` and try the button. If you see an OS installation
   prompt, check the drive order before confirming.

## Next

[Lesson 2. Open a door over radio](../remote-door/README.md).
Keep the door in place and move the button to a second Nettop.
