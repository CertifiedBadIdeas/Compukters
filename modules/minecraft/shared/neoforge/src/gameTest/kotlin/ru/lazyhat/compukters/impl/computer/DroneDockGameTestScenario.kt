/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.computer

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.network.chat.Component
import net.minecraft.world.Container
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.ExperienceOrb
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.level.GameType
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.device.computer.ProgramComputerState
import ru.lazyhat.compukters.core.drone.DockOutcome
import ru.lazyhat.compukters.impl.assembly.Part
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.impl.terminal.hasShellPrompt
import ru.lazyhat.compukters.lang.runtime.fs.VmVirtualPath
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKey
import ru.lazyhat.compukters.lang.runtime.vm.TerminalKeyAction
import ru.lazyhat.compukters.lang.runtime.vm.TerminalState
import ru.lazyhat.compukters.minecraft.computer.ComputerBlockEntity
import ru.lazyhat.compukters.minecraft.computer.ComputerPeripheralIdentity
import ru.lazyhat.compukters.minecraft.computer.DroneDockBlockEntity
import ru.lazyhat.compukters.minecraft.computer.DroneDockMenu
import ru.lazyhat.compukters.minecraft.computer.DroneEquipment
import ru.lazyhat.compukters.minecraft.computer.DroneSocket
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralNames
import java.util.UUID
import java.util.concurrent.CompletableFuture

internal object DroneDockGameTestScenario {
    fun run(helper: GameTestHelper) {
        val controller = BlockPos(2, 2, 2)
        val bay = BlockPos(5, 2, 2)
        val exit = bay.above()
        val level = helper.level
        val at = helper.absolutePos(bay)
        helper.setBlock(controller, CompuktersRegistry.COMPUTER.get())
        helper.setBlock(bay, CompuktersRegistry.DRONE_DOCK.get())
        PeripheralNetworkGameTestFixtures.bind(helper, controller, bay)
        ComputerPeripheralNames.setName(level, ComputerPeripheralIdentity("compukters-dock", at, "drone_dock"), "bay-01")
        helper.setBlock(exit, CompuktersRegistry.DRONE.get())
        val computer = helper.compuktersComputerBlockEntity(controller)
        val drone = helper.compuktersComputerBlockEntity(exit)
        val id = drone.computerId().let { UUID(it.highBits, it.lowBits) }
        val cargo = requireNotNull(drone.cargoInventory())
        helper.assertTrue(cargo.containerSize == 18 && DroneEquipment.FIRST == 16, "expected 16 cargo and two expansion slots")
        cargo.setItem(0, ItemStack(Items.STONE, 23))
        cargo.setItem(15, ItemStack(Items.IRON_PICKAXE))
        val disk = ItemStack(Part.STORAGE_I.item)
        disk.set(DataComponents.CUSTOM_NAME, Component.literal("Bay drive"))
        val hardware = requireNotNull(drone.droneHardware)
        helper.assertTrue(runCatching { hardware[DroneSocket.CPU] = disk }.isFailure, "drive accepted as CPU")
        helper.assertTrue(runCatching { hardware[DroneSocket.STORAGE] = disk.copyWithCount(2) }.isFailure, "stacked drives accepted")
        hardware[DroneSocket.STORAGE] = disk
        hardware[DroneSocket.CPU] = ItemStack(Part.CPU_BASIC.item)
        hardware[DroneSocket.RAM] = ItemStack(Part.RAM.item)
        hardware[DroneSocket.COOLER] = ItemStack(Part.COOLER.item)

        fun checkParts(body: ComputerBlockEntity) {
            val parts = requireNotNull(body.droneHardware)
            helper.assertTrue(ItemStack.matches(parts[DroneSocket.STORAGE], disk), "lost drive metadata")
            helper.assertTrue(Part.CPU_BASIC.matches(parts[DroneSocket.CPU]), "lost CPU")
            helper.assertTrue(Part.RAM.matches(parts[DroneSocket.RAM]), "lost RAM")
            helper.assertTrue(Part.COOLER.matches(parts[DroneSocket.COOLER]), "lost cooler")
            helper.assertTrue(parts[DroneSocket.BATTERY].isEmpty, "unexpected battery")
            val right = requireNotNull(body.cargoInventory()).getItem(DroneEquipment.END - 1)
            helper.assertTrue(right.item === CompuktersRegistry.MANIPULATOR.get(), "manipulator changed slots")
        }

        cargo.setItem(DroneEquipment.END - 1, ItemStack(CompuktersRegistry.MANIPULATOR.get()))
        requireNotNull(drone.droneExperience).deposit(57)
        var dock = level.getBlockEntity(at) as DroneDockBlockEntity
        val artifact = requireNotNull(javaClass.getResourceAsStream("/fixtures/drone-dock.cpkt")).use { it.readAllBytes() }
        val prompts = ShellPromptProbe(helper, computer, drone)
        val controllerPrompt = ShellPromptProbe(helper, computer)
        val sequence = helper.startSequence()

        fun deploy(body: ComputerBlockEntity) =
            body.verifyForDeployAsync(artifact).thenCompose { candidate ->
                body.executableRevisionAsync("/home/bay").thenCompose { revision ->
                    body.deployAsync("/home/bay", requireNotNull(revision), requireNotNull(candidate))
                }
            }

        fun await(action: () -> CompletableFuture<*>) {
            lateinit var future: CompletableFuture<*>
            sequence.thenExecute { future = action() }
            sequence.thenWaitUntil {
                ComputerGameTestFixtures.paceWorkerWait(helper)
                helper.assertTrue(future.isDone, "dock VM request pending")
                future.join()
            }
        }

        fun expectOutput(
            body: () -> ComputerBlockEntity,
            expected: String,
        ) {
            var pending: CompletableFuture<TerminalState?>? = null
            sequence.thenWaitUntil {
                ComputerGameTestFixtures.paceWorkerWait(helper)
                val future = pending ?: body().terminalFullStateAsync().also { pending = it }
                val state = ComputerGameTestFixtures.awaitObservation(helper, future) { pending = null }
                pending = null
                val text = state?.let { buildString { for (cell in it.cells) appendCodePoint(cell.codePoint) } }
                helper.assertTrue(text?.contains(expected) == true, "waiting for $expected: $text")
            }
        }

        fun command() =
            await {
                computer
                    .submitTerminalTextAsync("bay")
                    .thenCompose {
                        check(it)
                        computer.submitTerminalKeyAsync(TerminalKey.ENTER, TerminalKeyAction.PRESS)
                    }.thenAccept { check(it) }
            }

        sequence
            .thenExecute {
                computer.prepareTerminalAsync()
                drone.prepareTerminalAsync()
                val player = helper.makeMockServerPlayerInLevel()
                player.setPos(at.x + 3.0, at.y + 1.0, at.z + 0.5)
                val menu = DroneDockMenu(1, player.inventory, dock)
                val item = ItemStack(CompuktersRegistry.DRONE_ITEM.get())
                helper.assertTrue(item.maxStackSize == 1 && dock.containerSize == 18, "expected 18 single-drone slots")
                player.inventory.setItem(9, ItemStack(Items.STONE))
                helper.assertTrue(menu.quickMoveStack(player, 18).isEmpty && dock.isEmpty, "cargo entered bay")
                player.inventory.setItem(9, item)
                helper.assertTrue(!menu.quickMoveStack(player, 18).isEmpty, "could not load a new drone")
                val other = requireNotNull(dock.occupant(0))
                helper.assertTrue(dock.recover(other) == DockOutcome.WRONG_DRONE, "stale recovery accepted")
                for (slot in 1 until 18) dock.setItem(slot, ItemStack(CompuktersRegistry.DRONE_ITEM.get()))
                helper.assertTrue(dock.recover(id) == DockOutcome.FULL && !drone.isRemoved, "full dock lost outside drone")
                helper.assertTrue(!menu.quickMoveStack(player, 0).isEmpty, "could not extract a drone")
                helper.assertTrue(dock.occupant(0) == null, "extraction retained a drone")
            }.thenWaitUntil { helper.assertTrue(prompts.ready(), "shells are starting") }
        await { deploy(computer) }
        await { deploy(drone) }
        await { drone.submitTerminalTextAsync("dock-marker").thenAccept { check(it) } }
        expectOutput({ drone }, "dock-marker")
        command()
        sequence
            .thenWaitUntil {
                ComputerGameTestFixtures.paceWorkerWait(helper)
                helper.assertTrue(dock.occupant(0) == id && dock.accessible(0), "Guest recovery pending: ${dock.status()}")
                helper.assertTrue(controllerPrompt.ready(), "Guest recovery has not exited")
            }.thenExecute {
                helper.assertTrue(
                    drone.runtimeState == ProgramComputerState.Closed && level.isEmptyBlock(at.above()),
                    "drone still running",
                )
                val area = AABB(at).inflate(2.0)
                helper.assertTrue(level.getEntitiesOfClass(ItemEntity::class.java, area).isEmpty(), "recovery dropped items")
                helper.assertTrue(level.getEntitiesOfClass(ExperienceOrb::class.java, area).isEmpty(), "recovery dropped XP")
                val data = dock.saveWithFullMetadata(level.registryAccess())
                level.removeBlockEntity(at)
                dock = BlockEntity.loadStatic(at, level.getBlockState(at), data, level.registryAccess()) as DroneDockBlockEntity
                level.setBlockEntity(dock)
                helper.assertTrue(
                    (0 until 18)
                        .map { dock.occupant(it) }
                        .filterNotNull()
                        .toSet()
                        .size == 18,
                    "lost IDs on load",
                )
                helper.assertTrue(dock.launch(id, 1) == DockOutcome.WRONG_DRONE && dock.occupant(0) == id, "launched from another slot")
                helper.assertTrue(dock.launch(UUID.randomUUID()) == DockOutcome.WRONG_DRONE, "wrong ID accepted")
                helper.setBlock(exit, Blocks.STONE)
                helper.assertTrue(dock.launch(id) == DockOutcome.BLOCKED && dock.occupant(0) == id, "blocked launch lost drone")
                helper.setBlock(exit, Blocks.AIR)
            }
        command()
        lateinit var launched: ComputerBlockEntity
        var snapshot: CompletableFuture<TerminalState?>? = null
        sequence
            .thenWaitUntil {
                ComputerGameTestFixtures.paceWorkerWait(helper)
                helper.assertTrue(dock.occupant(0) == null, "Guest launch pending")
            }.thenExecute {
                launched = helper.compuktersComputerBlockEntity(exit)
                helper.assertTrue(launched.computerId() == drone.computerId(), "changed computer ID")
                helper.assertTrue(dock.launch(id) == DockOutcome.WRONG_DRONE, "duplicate launch")
                val restored = requireNotNull(launched.cargoInventory())
                helper.assertTrue(restored.getItem(0).count == 23 && DroneEquipment.hasManipulator(restored), "lost cargo or arm")
                helper.assertTrue(launched.droneExperience?.points == 57, "lost XP")
                checkParts(launched)
                launched.prepareTerminalAsync()
            }.thenWaitUntil {
                ComputerGameTestFixtures.paceWorkerWait(helper)
                if (snapshot == null) snapshot = launched.terminalFullStateAsync()
                val state = ComputerGameTestFixtures.awaitObservation(helper, requireNotNull(snapshot)) { snapshot = null }
                snapshot = null
                val text = state?.let { buildString { for (cell in it.cells) appendCodePoint(cell.codePoint) } }
                check(text?.contains("dock-marker") != true) { "dock resumed the old terminal: $text" }
                helper.assertTrue(state?.hasShellPrompt() == true, "waiting for a fresh shell: $text")
            }
        await { launched.fileStatAsync(VmVirtualPath.of("/home/bay")).thenAccept { check(it != null) } }
        lateinit var placed: ComputerBlockEntity
        var placedPrompt: ShellPromptProbe? = null
        sequence.thenExecute {
            val other = requireNotNull(dock.occupant(17))
            val stack = dock.removeItem(17, 1)
            dock.setItem(0, stack)
            helper.assertTrue(dock.occupant(0) == other && dock.launch(other) == DockOutcome.BLOCKED, "wrong shared exit")
            val player = helper.makeMockServerPlayerInLevel()
            player.setGameMode(GameType.SURVIVAL)
            helper.assertTrue(!player.hasInfiniteMaterials(), "test player must consume placed blocks")
            player.setPos(at.x + 2.5, at.y + 1.0, at.z + 0.5)
            for (slot in 0 until 36) player.inventory.setItem(slot, ItemStack(Items.COBBLESTONE, 64))
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(Items.DIAMOND_PICKAXE))
            helper.assertTrue(player.gameMode.destroyBlock(at.above()), "survival harvest failed")
            val area = AABB(at.above()).inflate(1.0)
            val drops = level.getEntitiesOfClass(ItemEntity::class.java, area)
            val assembled = drops.single { it.item.item === CompuktersRegistry.DRONE_ITEM.get() }
            helper.assertTrue(drops.filter { it.item.item === Items.STONE }.sumOf { it.item.count } == 23, "wrong stone count")
            helper.assertTrue(drops.count { it.item.item === Items.IRON_PICKAXE } == 1, "wrong tool count")
            helper.assertTrue(
                drops.all { it === assembled || it.item.item === Items.STONE || it.item.item === Items.IRON_PICKAXE },
                "installed parts dropped separately",
            )
            val points = level.getEntitiesOfClass(ExperienceOrb::class.java, area).sumOf { it.value }
            helper.assertTrue(points == 57, "expected 57 XP, got $points")
            player.setItemInHand(InteractionHand.MAIN_HAND, assembled.item.copy())
            assembled.discard()
            val landing = BlockPos(3, 2, 4)
            helper.setBlock(landing, Blocks.STONE)
            val floor = helper.absolutePos(landing)
            player.setPos(floor.x + 2.5, floor.y + 1.0, floor.z + 0.5)
            val hit = BlockHitResult(Vec3.atCenterOf(floor).add(0.0, 0.5, 0.0), Direction.UP, floor, false)
            helper.assertTrue(level.isEmptyBlock(floor.above()) && level.noCollision(AABB(floor.above())), "landing site is blocked")
            val result = player.mainHandItem.useOn(UseOnContext(player, InteractionHand.MAIN_HAND, hit))
            helper.assertTrue(player.mainHandItem.isEmpty, "placement did not consume the drone: $result")
            placed = helper.compuktersComputerBlockEntity(landing.above())
            helper.assertTrue(placed.computerId() == drone.computerId(), "pickup lost drone ID")
            val hold = requireNotNull(placed.cargoInventory())
            helper.assertTrue((0 until DroneEquipment.FIRST).all { hold.getItem(it).isEmpty }, "duplicated cargo")
            helper.assertTrue(DroneEquipment.hasManipulator(hold) && placed.droneExperience?.points == 0, "lost arm or duplicated XP")
            checkParts(placed)
            placed.prepareTerminalAsync()
            placedPrompt = ShellPromptProbe(helper, placed)
        }
        sequence.thenWaitUntil {
            ComputerGameTestFixtures.paceWorkerWait(helper)
            helper.assertTrue(placedPrompt?.ready() == true, "waiting for the placed drone to start")
        }
        await { placed.fileStatAsync(VmVirtualPath.of("/home/bay")).thenAccept { check(it != null) } }
        sequence.thenExecute {
            helper.setBlock(bay, Blocks.AIR)
            val items = level.getEntitiesOfClass(ItemEntity::class.java, AABB(at).inflate(2.0))
            helper.assertTrue(items.count { it.item.item == CompuktersRegistry.DRONE_ITEM.get() } == 17, "dock drops duplicated or lost")
        }
        // A never-placed item has no filesystem yet. It should boot unaided and accept a first deployment.
        val pad = BlockPos(5, 2, 6)
        lateinit var fresh: ComputerBlockEntity
        lateinit var second: DroneDockBlockEntity
        lateinit var freshId: UUID
        sequence
            .thenExecute {
                helper.setBlock(pad, CompuktersRegistry.DRONE_DOCK.get())
                second = level.getBlockEntity(helper.absolutePos(pad)) as DroneDockBlockEntity
                second.setItem(17, ItemStack(CompuktersRegistry.DRONE_ITEM.get()))
                freshId = requireNotNull(second.occupant(17))
                PeripheralNetworkGameTestFixtures.bind(helper, controller, pad)
                ComputerPeripheralNames.setName(
                    level,
                    ComputerPeripheralIdentity("compukters-dock", helper.absolutePos(pad), "drone_dock"),
                    "bay-02",
                )
            }
        await { computer.submitCanonicalLineAsync("bay install $freshId".toCharArray()).thenAccept { check(it) } }
        expectOutput({ computer }, "INSTALLED")
        sequence.thenExecute {
            helper.assertTrue(second.isEmpty, "fresh launch failed")
            fresh = helper.compuktersComputerBlockEntity(pad.above())
        }
        expectOutput({ fresh }, "MINER 42")
        await { fresh.fileStatAsync(VmVirtualPath.of("/etc/autostart/netd")).thenAccept { check(it != null) } }
        await { fresh.fileStatAsync(VmVirtualPath.of("/home/bay")).thenAccept { check(it != null) } }
        sequence
            .thenExecute {
                helper.assertTrue(second.recover(freshId) == DockOutcome.SUCCESS, "new drone did not keep its ID")
                helper.setBlock(pad.below(), Blocks.HOPPER)
            }.thenWaitUntil {
                ComputerGameTestFixtures.paceWorkerWait(helper)
                val hopper = level.getBlockEntity(helper.absolutePos(pad.below())) as Container
                helper.assertTrue(
                    second.isEmpty && hopper.getItem(0).item === CompuktersRegistry.DRONE_ITEM.get(),
                    "hopper did not take drone",
                )
            }.thenSucceed()
    }
}
