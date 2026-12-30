# Lesson 3. Count button presses on a display

Reuse the Nettop with its installed OS, the fueled generator and the stone
button from [lesson 1](../door/README.md). Replace the door with a display.
First put it next to the computer, then move it to a wall and address it by
name. The built-in peripheral modem handles both setups.

## Craft the display and configurator

Gather 3 copper ingots, 3 iron ingots, 4 glass blocks and 2 redstone dust.
Craft a pair of printed circuit boards (PCBs). Pick them up to unlock both
devices in the recipe book.

```text
      PCB ×2               Display           Configurator

Copper Dust  Copper    Glass Glass Glass        Copper
  ·    Glass   ·       Iron   PCB  Iron          PCB
                         ·   Dust   ·           Iron
```

## Show the count on a neighboring block

This top view has the front of the Nettop facing north. The program uses
the computer's right side, which faces east here.

```text
              ↑
[Button]  [Nettop]  [Display]
         [Generator]
```

1. Place the button on the floor and the display against the side of the
   computer at the same height. Stop any previous program with Ctrl+C.
2. Run `edit counter.kt`, paste the [counter source](src/main.kt),
   save with Ctrl+S and exit with Ctrl+X.
3. Run `kotlinc counter.kt`, then `counter`. Wait for `Counter ready` in the
   terminal and a zero on the display.
4. Close the terminal window. Press the button twice, letting it pop back
   up between presses. The display should show 2.

`TextDisplay.at(Side.right)` selects the neighboring display.
After each press, `Redstone.left.await(0)` waits for the signal to drop
so that a single press only counts once.

## Move the display

1. Stop the counter with Ctrl+C. Move the display three blocks east of the
   Nettop, leaving two empty blocks in between.
2. Hold right-click in the air with the configurator. Point at **Network** and
   release the button. The overlay should read **Configurator · Network binding**.
   Right-click the Nettop, then the display.
3. Switch to **Names**, right-click the display and save the name `panel`.
4. Run `counter panel`. The same program now calls `TextDisplay.named("panel")`.
   The count starts at zero again. Try two more presses.

If the screen stays blank, check the direction the Nettop faces. For the
second setup, right-click the Nettop in **Names** mode and look for `panel`
in its device list.
