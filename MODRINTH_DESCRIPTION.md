# Compukters

[Website](https://certifiedbadideas.github.io/Compukters-Website/) · [Downloads](https://certifiedbadideas.github.io/Compukters-Website/#downloads) · [Addon catalog](https://certifiedbadideas.github.io/Compukters-Website/#addons)

**Program computers in Minecraft with Kotlin, right in the game.**

Compukters lets you write Kotlin projects in an in-game IDE, run them on computers, automate redstone, and show text on
displays in the world.

![A Compukters text display showing live water, heat, and level readings beside a Create steam boiler](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/assets/images/boiler_showcase.png)

> **Compukters is experimental and under active development.**
>
> Kotlin support and in-game features are still growing. Projects may need changes between releases.

## Write Kotlin in the integrated IDE

Create projects with multiple Kotlin files without leaving Minecraft. The IDE provides:

- syntax highlighting, diagnostics, completion, hover information, and parameter information;
- declaration navigation, Kotlin-aware formatting, smart typing, and editor history;
- a project explorer and remembered workspaces;
- build, deploy, and run actions for an attached computer;
- previews and imports from the attached computer's files;
- an attached terminal for interacting with the target computer directly.

## Run programs on computers

Every computer starts with an interactive shell and keeps its own files across world restarts. For quick edits, you can
also write and run a program from the computer's terminal:

```text
edit hello.kt
kotlinc hello.kt
hello
```

Programs can start other programs, wait for terminal input, and play computer sounds.

## Show program output in the world

The base mod includes a one-block text display with a 20-column, 10-row grid. Place it beside a computer or bind
it with the Peripheral Configurator. Programs can write text at any grid position, and the screen clears when the
computer stops or disconnects. The display shows text but does not receive player input.

## Automate with redstone

Programs can read and control redstone on all six sides of a computer. They can:

- immediate redstone input reads;
- wait for a change, an exact level, or a minimum level;
- output levels from `0` to `15`;
- persistent weak and direct power modes.

## Integrate with Create on Minecraft 1.21.1

Install the separately distributed Create addon alongside Create 6.0.x to connect programs to Create machinery.
Read speedometers and stressometers, control Rotation Speed Controllers, search Stock Ticker inventory and request
packages, or show a steam boiler's water, heat, and level on a display. Place devices next to the computer or bind them with
the Peripheral Configurator. The base mod works without Create.

## Compatibility

- **Minecraft 1.21.1** — NeoForge 21.1.250 or newer, Java 21
- **Minecraft 26.1.2** — NeoForge 26.1.2.97 or newer, Java 25
- **Operating systems:** Linux x86_64 and Windows x86_64

Choose the download that matches your Minecraft version.

## Links

- [Documentation and getting started](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/)
- [Guest Kotlin support matrix](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/KOTLIN-SUPPORT/)
- [Redstone API and behavior](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/REDSTONE/)
- [Text display API](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/DISPLAY/)
- [Create addon guide](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/CREATE/)
- [Create kinetics API](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/CREATE-KINETICS/)
- [Create logistics API](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/CREATE-LOGISTICS/)
- [Create boiler monitoring](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/CREATE-BOILERS/)
- [Changelog](https://certifiedbadideas.github.io/Compukters-Website/docs/nightly/CHANGELOG/)
- [Source code](https://github.com/CertifiedBadIdeas/Compukters)
- [Development blog](https://t.me/lazyhatdev) — in Russian
- [Software license](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/LICENSE.md) — Apache-2.0
- [Media licenses and credits](https://github.com/CertifiedBadIdeas/Compukters/blob/dev/MEDIA-LICENSES.md)
