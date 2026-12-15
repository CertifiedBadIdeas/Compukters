/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.computer

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.gametest.framework.GameTestHelper
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.network.Drawing
import ru.lazyhat.compukters.impl.network.WireAction
import ru.lazyhat.compukters.impl.network.WireInstall
import ru.lazyhat.compukters.impl.network.WireParking
import ru.lazyhat.compukters.impl.network.WireParts
import ru.lazyhat.compukters.impl.network.WireTarget
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.minecraft.network.ComputerCableLinks
import ru.lazyhat.compukters.minecraft.network.ComputerCableMessages
import ru.lazyhat.compukters.minecraft.network.EthernetBook
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import ru.lazyhat.compukters.minecraft.network.point
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.atan2

internal object ComputerCableGameTestScenario {
    fun run(helper: GameTestHelper) {
        val first = BlockPos(2, 2, 2)
        val second = BlockPos(6, 2, 2)
        val level = helper.level
        val player = helper.makeMockServerPlayerInLevel()
        for (x in 1..7)for (z in 1..5)helper.setBlock(BlockPos(x, 1, z), Blocks.STONE)
        for (p in listOf(first, second))helper.setBlock(p, CompuktersRegistry.COMPUTER.get())
        val a = helper.absolutePos(first)
        val b = helper.absolutePos(second)

        fun aim(point: Vec3) {
            val delta = point.subtract(player.eyePosition)
            player.yRot = Math.toDegrees(atan2(-delta.x, delta.z)).toFloat()
            player.xRot = Math.toDegrees(atan2(-delta.y, delta.horizontalDistance())).toFloat()
        }

        fun click(pos: BlockPos) {
            val point = Vec3.atCenterOf(pos).add(.16, -.1, .5)
            player.setPos(point.x, point.y - .4, point.z + 1.6)
            player.gameMode.useItemOn(
                player,
                level,
                player.mainHandItem,
                InteractionHand.MAIN_HAND,
                BlockHitResult(point, Direction.SOUTH, pos, false),
            )
        }
        val book = EthernetStorage.get(level)
        val socket = EthernetJack(a.asLong(), 0, false)

        fun leaveReach() {
            player.setPos(a.x + 12.5, a.y.toDouble(), a.z + 2.0)
            WireParking.tick(player, WireInstall.session(player, level), book)
        }

        var id = 0L
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.REEL.get()))
        helper
            .startSequence()
            .thenExecute { click(a) }
            .thenExecuteAfter(2) {
                helper.assertTrue(book.at(socket) == null && !player.mainHandItem.isEmpty, "untreated cable claimed the port")
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.PATCH.get()))
                click(a)
            }.thenExecuteAfter(2) {
                helper.assertTrue(ComputerCableMessages.segment(level, a) == null, "draft carried traffic")
                click(b)
            }.thenExecuteAfter(2) { click(b) }
            .thenExecuteAfter(2) {
                val run = book.at(socket)
                helper.assertTrue(run?.mm == 8000, "patch cable lost its measured length")
                helper.assertTrue(EthernetBook(book.snapshot()).at(socket) == run, "save/restore changed the run")
                helper.assertTrue(ComputerCableLinks.peer(level, a) == b, "no remote PC")
                helper.assertTrue(
                    ComputerCableMessages.segment(level, a) != null &&
                        ComputerCableMessages.segment(level, a) == ComputerCableMessages.segment(level, b),
                    "link mismatch",
                )
                helper.setBlock(first, Blocks.AIR)
                helper.assertTrue(ComputerCableMessages.segment(level, b) == null, "removed PC still reachable")
                helper.assertTrue(
                    requireNotNull(book[requireNotNull(run).id]).start.point.y < a.y + .05,
                    "removed jack left a hanging plug",
                )
                helper.setBlock(first, CompuktersRegistry.COMPUTER.get())
                helper.assertTrue(book.at(socket) == null, "replacement silently stole old plug")
                id = run.id
                helper.assertTrue(player.mainHandItem.isEmpty, "installed patch remained in inventory")
                player.yRot = 180f
                player.xRot = Math.toDegrees(kotlin.math.atan2(player.eyeHeight.toDouble() - .4, 1.59)).toFloat()
                click(b)
            }.thenExecuteAfter(2) {
                val line = requireNotNull(book[id])
                helper.assertTrue(line.end.jack == null && line.mm == 8000, "unplugging changed the length or kept the port")
                player.setPos(a.x + 2.5, a.y.toDouble(), a.z + 3.2)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.SPOOL.get()))
                aim(line.end.point.vec())
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(book[id]?.mm == 7750, "first winding step should collect exactly 250 mm")
                helper.assertTrue(WireParts.stock(player.mainHandItem) == null, "partial winding can be deployed twice")
            }.thenExecuteAfter(2) {
                player.xRot = -80f
                player.isShiftKeyDown = true
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(book[id]?.mm == 7750, "looking away should pause winding even while sneaking")
                player.isShiftKeyDown = false
                leaveReach()
                val reel = requireNotNull(book[id])
                helper.assertTrue(player.mainHandItem.isEmpty && reel.reel && reel.parkedMm == 250, "partial reel stayed in inventory")
                helper.assertTrue(reel.mm == 8000 && reel.winding == 0L, "reel lost length or kept a stale binding")
                helper.assertTrue(EthernetBook(book.snapshot())[id] == reel, "reel was not persisted")
            }.thenExecuteAfter(2) {
                val line = requireNotNull(book[id])
                player.setPos(a.x + 2.5, a.y.toDouble(), a.z + 3.2)
                aim(line.end.point.vec())
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(WireParts.stock(player.mainHandItem, true)?.mm == 250, "could not resume the parked reel")
            }.thenWaitUntil {
                val line = book[id]
                if (line != null) {
                    // Follow the bends with the crosshair, without taking a single step.
                    val span = line.spans.first()
                    val point = if (span.metres > .35) span.skip(.35).points.first() else span.points.last()
                    aim(point.vec())
                    WireInstall.act(player, WireAction.WIND)
                }
                val held = WireParts.stock(player.mainHandItem, true)
                helper.assertTrue((held?.mm ?: 0) + (book[id]?.mm ?: 0) == 8000, "loss during recovery")
                helper.assertTrue(book[id] == null, "winding pending")
                val patch = requireNotNull(WireParts.stock(player.mainHandItem))
                helper.assertTrue(patch.reel && patch.outer == Termination.PLUG && patch.inner == Termination.PLUG, "lost a plug on reel")
                helper.assertTrue(
                    Drawing(WireTarget(Vec3.atCenterOf(a).point()), patch).whole,
                    "reinstall would automatically cut off a plug",
                )
            }.thenExecuteAfter(2) { WireInstall.act(player, WireAction.FILL) }
            .thenExecuteAfter(2) {
                val loose = WireParts.stock(player.mainHandItem)
                helper.assertTrue(loose == WireParts.stock(ItemStack(CompuktersRegistry.PATCH.get())), "unspooled patch changed")
                WireInstall.act(player, WireAction.FILL)
            }.thenExecuteAfter(2) {
                val reeled = requireNotNull(WireParts.stock(player.mainHandItem))
                helper.assertTrue(reeled.reel && reeled.outer == Termination.PLUG && reeled.inner == Termination.PLUG, "B lost a plug")
            }.thenExecuteAfter(2) {
                player.isShiftKeyDown = false
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.REEL.get()))
                player.inventory.setItem(2, ItemStack(CompuktersRegistry.STRIPPER.get()))
                player.inventory.setItem(3, ItemStack(CompuktersRegistry.CRIMPER.get()))
                player.inventory.setItem(4, ItemStack(CompuktersRegistry.CONNECTOR.get(), 2))
                WireInstall.act(player, WireAction.PREPARE)
            }.thenExecuteAfter(2) { WireInstall.act(player, WireAction.PREPARE) }
            .thenExecuteAfter(2) { click(a) }
            .thenExecuteAfter(2) { click(b) }
            .thenExecuteAfter(2) { WireInstall.act(player, WireAction.EXTRA) }
            .thenExecuteAfter(2) { WireInstall.act(player, WireAction.CUT) }
            .thenExecuteAfter(2) {
                val line = requireNotNull(book.at(socket))
                val stock = requireNotNull(WireParts.stock(player.mainHandItem))
                helper.assertTrue(line.mm + stock.mm == 50000, "measured cut lost material")
                helper.assertTrue(line.end.jack == null && line.end.point.y < b.y + .05, "cut end attached or floating")
                helper.assertTrue(ComputerCableMessages.segment(level, a) == null, "unprepared end carried traffic")
                WireInstall.act(player, WireAction.PREPARE)
            }.thenExecuteAfter(2) { WireInstall.act(player, WireAction.PREPARE) }
            .thenExecuteAfter(2) {
                helper.assertTrue(player.inventory.getItem(4).isEmpty, "each crimp requires one connector")
                player.inventory.setItem(5, player.mainHandItem)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
                click(b)
            }.thenExecuteAfter(2) {
                helper.assertTrue(ComputerCableLinks.peer(level, a) == b, "crimped cable could not be connected")
                book.remove(requireNotNull(book.at(socket)).id)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.PATCH.get()))
                click(a)
            }.thenExecuteAfter(2) {
                val point = Vec3.atCenterOf(a).add(.16, -.5, 2.0)
                player.gameMode.useItemOn(
                    player,
                    level,
                    player.mainHandItem,
                    InteractionHand.MAIN_HAND,
                    BlockHitResult(point, Direction.UP, BlockPos.containing(point).below(), false),
                )
                val draft = requireNotNull(WireInstall.session(player, level).drawing)
                helper.assertTrue(draft.spans.size == 1, "waypoint missing")
                leaveReach()
                val coil = requireNotNull(book.at(socket))
                helper.assertTrue(!coil.reel && coil.parkedMm == 8000 - draft.mm && coil.mm == 8000, "wrong loose coil")
                helper.assertTrue(coil.spans == draft.spans && coil.end.kind == Termination.PLUG, "fixed span or crimp changed")
                helper.assertTrue(player.mainHandItem.isEmpty, "loose cable stayed in inventory")
                helper.assertTrue(EthernetBook(book.snapshot())[coil.id] == coil, "loose coil did not survive reload")
                player.setPos(point.x, point.y, point.z + 1.5)
                aim(coil.end.point.vec())
                id = coil.id
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                val held = requireNotNull(WireParts.stock(player.mainHandItem, true))
                helper.assertTrue(!held.reel && held.mm + requireNotNull(book[id]).mm == 8000, "loose pickup lost length")
                leaveReach()
                helper.assertTrue(player.mainHandItem.isEmpty && requireNotNull(book[id]).parked, "wound coil did not drop")
                book.remove(id)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.REEL.get()))
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.PREPARE)
            }.thenExecuteAfter(2) {
                player.inventory.setItem(4, ItemStack(CompuktersRegistry.CONNECTOR.get()))
                WireInstall.act(player, WireAction.PREPARE)
            }.thenExecuteAfter(2) {
                click(a)
                leaveReach()
                val reel = requireNotNull(book.at(socket))
                helper.assertTrue(reel.mm == 50000 && reel.reel && reel.parkedMm in 49000..49999, "jack-only reel drop failed")
                helper.assertTrue(player.mainHandItem.isEmpty && reel.end.point.y < a.y + .05, "reel left hanging")
                book.remove(reel.id)
            }.thenSucceed()
    }
}
