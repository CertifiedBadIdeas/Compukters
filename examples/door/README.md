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

## Next

[Lesson 2. Open a door over radio](../remote-door/README.md).
Keep the door in place and move the button to a second Nettop.
