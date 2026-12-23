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
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.CableStock
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.network.Drawing
import ru.lazyhat.compukters.impl.network.WireAction
import ru.lazyhat.compukters.impl.network.WireGeometry
import ru.lazyhat.compukters.impl.network.WireInstall
import ru.lazyhat.compukters.impl.network.WireParking
import ru.lazyhat.compukters.impl.network.WireParts
import ru.lazyhat.compukters.impl.network.WireTarget
import ru.lazyhat.compukters.impl.network.hasAttachedModel
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry
import ru.lazyhat.compukters.minecraft.network.ComputerCableMessages
import ru.lazyhat.compukters.minecraft.network.EthernetBook
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import ru.lazyhat.compukters.minecraft.network.NetworkSwitchBlock
import ru.lazyhat.compukters.minecraft.network.cableLead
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

        // The socket has a cabinet below it, but the landing column is open down to the floor.
        val upper = a.above()
        val outlet = WireTarget(Vec3.atCenterOf(upper).add(.16, .16, .5).point(), EthernetJack(upper.asLong(), 0, true))
        val ground = outlet.point.copy(y = a.y + CableRouting.RADIUS, z = a.z + 2.5)
        val mark = WireTarget(ground)
        for ((start, end) in listOf(outlet to mark, mark to outlet)) {
            val span = WireGeometry.Route(start, end, emptyList(), level).minimum
            helper.assertTrue(span?.points?.first() == start.point && span.points.last() == end.point, "stacked panel missed floor")
        }

        // A settled coil can be slightly above the support. Its centre cannot stand in for terrain.
        val across = ground.copy(x = ground.x - .5, y = ground.y + .006)
        val far = across.copy(x = ground.x + .5)
        val coil =
            EthernetRun(
                901,
                CableEnd(across, Termination.CUT),
                CableEnd(far, Termination.CUT),
                listOf(CableSpan(listOf(across, far))),
            )
        val over = requireNotNull(WireGeometry.Route(outlet, mark, listOf(coil), level).minimum)
        val raised = over.points.last()
        helper.assertTrue(raised.y >= across.y + 2 * CableRouting.RADIUS, "mark entered a coil")
        val nextMark = WireTarget(ground.copy(z = ground.z + 1.0))
        val next = WireGeometry.Route(WireTarget(raised), nextMark, listOf(coil), level, listOf(over)).minimum
        helper.assertTrue(next?.points?.first() == raised && next.points.last() == nextMark.point, "could not leave the coil")

        fun aim(point: Vec3) {
            val delta = point.subtract(player.eyePosition)
            player.yRot = Math.toDegrees(atan2(-delta.x, delta.z)).toFloat()
            player.xRot = Math.toDegrees(atan2(-delta.y, delta.horizontalDistance())).toFloat()
        }

        fun click(
            pos: BlockPos,
            left: Boolean = false,
        ) {
            val point = Vec3.atCenterOf(pos).add(if (left) -.16 else .16, -.1, .5)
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

        // The mock player is outside the server player list, so drive its placement poll explicitly.
        fun awaitPlacement() {
            val session = WireInstall.session(player, level)
            session.pending?.poll(player, session, book)
            helper.assertTrue(session.pending == null, "waiting for cable placement")
        }

        fun leaveReach() {
            player.setPos(a.x + 12.5, a.y.toDouble(), a.z + 2.0)
            WireParking.tick(player, WireInstall.session(player, level), book)
        }

        fun tool(crimp: Boolean = false) {
            val item = if (crimp) CompuktersRegistry.CRIMPER else CompuktersRegistry.STRIPPER
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(item.get()))
            click(b)
        }

        fun takeReel() {
            player.setItemInHand(InteractionHand.MAIN_HAND, player.offhandItem)
            player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY)
        }

        var id = 0L
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.REEL.get()))
        helper
            .startSequence()
            .thenExecute { click(a) }
            .thenExecuteAfter(2) {
                helper.assertTrue(book.at(socket) == null && !player.mainHandItem.isEmpty, "untreated cable claimed the port")
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.PATCH.get()))
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack(Blocks.STONE))
                click(a)
                helper.assertTrue(
                    player.offhandItem.item === Blocks.STONE.asItem() && player.mainHandItem.item === CompuktersRegistry.PATCH.get() &&
                        WireInstall.session(player, level).drawing == null,
                    "occupied off hand changed",
                )
            }.thenExecuteAfter(2) {
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY)
                click(a)
                helper.assertTrue(
                    player.mainHandItem.isEmpty && player.offhandItem.item === CompuktersRegistry.PATCH.get(),
                    "cable was not moved into the off hand",
                )
            }.thenExecuteAfter(2) {
                helper.assertTrue(ComputerCableMessages.segment(level, a) == null, "draft carried traffic")
                click(b)
                val session = WireInstall.session(player, level)
                val pending = requireNotNull(session.pending)
                val cable = player.offhandItem
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack(Blocks.STONE))
                pending.poll(player, session, book)
                helper.assertTrue(session.pending == null && book.at(socket) == null && !cable.isEmpty, "stale solve consumed stock")
                player.setItemInHand(InteractionHand.OFF_HAND, cable)
            }.thenExecuteAfter(2) {
                click(b)
            }.thenWaitUntil { awaitPlacement() }
            .thenExecuteAfter(2) {
                val run = book.at(socket)
                helper.assertTrue(run?.mm == 8000, "patch cable lost its measured length")
                helper.assertTrue(EthernetBook(book.snapshot()).at(socket) == run, "save/restore changed the run")
                helper.assertTrue(book.at(socket)?.end?.jack == EthernetJack(b.asLong(), 0, false), "no remote PC")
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
                helper.assertTrue(player.mainHandItem.isEmpty && player.offhandItem.isEmpty, "installed patch remained in inventory")
                player.yRot = 180f
                player.xRot = Math.toDegrees(kotlin.math.atan2(player.eyeHeight.toDouble() - .4, 1.59)).toFloat()
                click(b)
            }.thenExecuteAfter(2) {
                val line = requireNotNull(book[id])
                helper.assertTrue(line.end.jack == null && line.mm == 8000, "unplugging changed the length or kept the port")
                helper.assertTrue(WireInstall.session(player, level).grip?.first === line, "unplug did not grab the connector")
                player.xRot = -80f
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(
                    book[id] == null,
                    "one marked section should wind without aiming again (loaded=${book.loaded(
                        level,
                        id,
                    )}, start=${line.start}, end=${line.end})",
                )
                player.inventory.setItem(6, ItemStack(CompuktersRegistry.SPOOL.get()))
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.FILL)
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
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack(CompuktersRegistry.REEL.get()))
                player.inventory.setItem(4, ItemStack(CompuktersRegistry.CONNECTOR.get(), 2))
                tool()
            }.thenExecuteAfter(2) { tool(true) }
            .thenExecuteAfter(2) {
                takeReel()
                WireInstall.act(player, WireAction.FLIP)
            }.thenExecuteAfter(2) {
                val reel = requireNotNull(WireParts.stock(player.mainHandItem))
                helper.assertTrue(reel.outer == Termination.PLUG && reel.inner == Termination.CUT, "V exposed the reel hub")
                click(a)
                helper.assertTrue(hasAttachedModel(player.offhandItem), "plug duplicated on attached reel")
                player.setItemInHand(InteractionHand.OFF_HAND, player.offhandItem.copy())
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.BACK)
                helper.assertTrue(
                    !hasAttachedModel(player.mainHandItem) && WireParts.stock(player.mainHandItem)?.outer == Termination.PLUG,
                    "cancelling failed to restore the reel tip",
                )
            }.thenExecuteAfter(2) { click(a) }
            .thenExecuteAfter(2) { click(b) }
            .thenExecuteAfter(2) {
                helper.assertTrue(!WireInstall.act(player, WireAction.EXTRA), "empty hand changed cut allowance")
            }.thenExecuteAfter(2) {
                click(b)
                helper.assertTrue(book.at(socket) == null, "reel cut without holding a tool")
            }.thenExecuteAfter(2) {
                helper.assertTrue(
                    player.offhandItem.item === CompuktersRegistry.REEL.get() && player.mainHandItem.isEmpty,
                    "laying did not free the main hand",
                )
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.STRIPPER.get()))
                helper.assertTrue(WireInstall.act(player, WireAction.EXTRA), "stripper could not select allowance")
            }.thenExecuteAfter(2) { tool() }
            .thenWaitUntil { awaitPlacement() }
            .thenExecuteAfter(2) {
                val line = requireNotNull(book.at(socket))
                val stock = (0..35).mapNotNull { WireParts.stock(player.inventory.getItem(it)) }.single { it.reel }
                helper.assertTrue(
                    player.mainHandItem.item === CompuktersRegistry.STRIPPER.get() && player.offhandItem.isEmpty,
                    "cut displaced the tool or kept the reel",
                )
                helper.assertTrue(
                    WireInstall.session(player, level).grip?.first === line && stock.reel,
                    "cut did not leave the end in hand",
                )
                helper.assertTrue(line.mm + stock.mm == 50000, "measured cut lost material")
                helper.assertTrue(line.end.jack == null && line.end.point.y < b.y + .05, "cut end attached or floating")
                helper.assertTrue(ComputerCableMessages.segment(level, a) == null, "unprepared end carried traffic")
                tool()
            }.thenExecuteAfter(2) { tool(true) }
            .thenExecuteAfter(2) {
                helper.assertTrue(player.inventory.getItem(4).isEmpty, "each crimp requires one connector")
                helper.assertTrue(
                    WireInstall
                        .session(player, level)
                        .grip
                        ?.first
                        ?.end
                        ?.kind == Termination.PLUG,
                    "grip lost during crimp",
                )
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
                click(b)
            }.thenWaitUntil { awaitPlacement() }
            .thenExecuteAfter(2) {
                helper.assertTrue(
                    book.at(socket)?.end?.jack == EthernetJack(b.asLong(), 0, false),
                    "crimped cable could not be connected",
                )
                book.remove(requireNotNull(book.at(socket)).id)
                WireInstall.logout(player)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.PATCH.get()))
                click(a)
                helper.assertTrue(WireInstall.session(player, level).drawing?.extra == 50, "lost allowance after cut and session reset")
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
                helper.assertTrue(player.mainHandItem.isEmpty && player.offhandItem.isEmpty, "loose cable stayed in inventory")
                helper.assertTrue(EthernetBook(book.snapshot())[coil.id] == coil, "loose coil did not survive reload")
                player.setPos(point.x, point.y, point.z + 1.5)
                aim(coil.end.point.vec())
                id = coil.id
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                val held = requireNotNull(WireParts.stock(player.offhandItem, true))
                helper.assertTrue(!held.reel && held.mm + requireNotNull(book[id]).mm == 8000, "loose pickup lost length")
                leaveReach()
                helper.assertTrue(
                    player.mainHandItem.isEmpty && player.offhandItem.isEmpty && requireNotNull(book[id]).parked,
                    "wound coil did not drop",
                )
                book.remove(id)
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack(CompuktersRegistry.REEL.get()))
            }.thenExecuteAfter(2) {
                tool()
            }.thenExecuteAfter(2) {
                player.inventory.setItem(4, ItemStack(CompuktersRegistry.CONNECTOR.get()))
                tool(true)
            }.thenExecuteAfter(2) {
                val source = player.offhandItem
                click(a)
                helper.assertTrue(
                    WireInstall.session(player, level).drawing?.source === source &&
                        player.offhandItem === source && player.mainHandItem.item === CompuktersRegistry.CRIMPER.get(),
                    "could not start from the off hand immediately after crimping",
                )
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.BACK)
                helper.assertTrue(
                    WireParts.stock(player.offhandItem)?.outer == Termination.PLUG && !hasAttachedModel(player.offhandItem) &&
                        player.mainHandItem.item === CompuktersRegistry.CRIMPER.get(),
                    "cancellation moved the off-hand reel or lost the plug",
                )
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
            }.thenExecuteAfter(2) {
                click(a)
                helper.assertTrue(
                    WireInstall.session(player, level).drawing?.source === player.offhandItem && hasAttachedModel(player.offhandItem),
                    "empty main hand did not start the off-hand reel",
                )
                leaveReach()
                val reel = requireNotNull(book.at(socket))
                helper.assertTrue(reel.mm == 50000 && reel.reel && reel.parkedMm in 49000..49999, "jack-only reel drop failed")
                helper.assertTrue(
                    player.mainHandItem.isEmpty && player.offhandItem.isEmpty && reel.end.point.y < a.y + .05,
                    "reel left hanging",
                )
                book.remove(reel.id)
                val origin = Vec3.atLowerCornerOf(a).add(.5, .026, 1.5)
                val points =
                    listOf(
                        origin,
                        origin.add(3.0, .0, .0),
                        origin.add(3.0, .0, 3.0),
                        origin.add(-1.0, .0, 3.0),
                        origin.add(-1.0, .0, 1.0),
                    ).map {
                        it.point()
                    }
                id = book.nextId
                book.put(
                    EthernetRun(
                        id,
                        CableEnd(points.first(), Termination.PLUG),
                        CableEnd(points.last(), Termination.PLUG),
                        points.zipWithNext { x, y -> CableSpan(listOf(x, y)) },
                    ),
                )
                player.setPos(a.x + 1.5, a.y.toDouble(), a.z + 3.0)
                aim(origin)
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(book[id]?.mm == 9000 && WireParts.stock(player.offhandItem, true)?.mm == 3000, "first point skipped")
                helper.assertTrue(WireParts.stock(player.offhandItem) == null, "partial cable could be deployed")
                player.xRot = -80f
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(book[id]?.mm == 6000, "second step depended on cursor or walking")
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(
                    book[id]?.mm == 2000 && WireParts.stock(player.offhandItem, true)?.mm == 10000,
                    "10 m limit not inclusive",
                )
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                val parked = requireNotNull(book[id])
                helper.assertTrue(parked.mm == 12000 && parked.parkedMm == 10000 && !parked.reel, "overflow split or lost the cable")
                helper.assertTrue(
                    player.mainHandItem.isEmpty && player.offhandItem.isEmpty &&
                        (0..35).none {
                            player.inventory.getItem(it).item === CompuktersRegistry.PATCH.get()
                        },
                    "extra cable in inventory",
                )
                helper.assertTrue(EthernetBook(book.snapshot())[id] == parked, "parked length did not survive reload")
                aim(parked.end.point.vec())
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(
                    player.mainHandItem.isEmpty && player.offhandItem.isEmpty && book[id]?.parkedMm == 10000,
                    "oversize recovery should wait for a spool",
                )
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.SPOOL.get()))
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                val partial = requireNotNull(WireParts.stock(player.offhandItem, true))
                helper.assertTrue(player.mainHandItem.isEmpty, "empty spool not transferred")
                helper.assertTrue(partial.reel && partial.mm == 10000, "could not transfer parked coil to empty spool")
                leaveReach()
                val reel = requireNotNull(book[id])
                helper.assertTrue(
                    player.mainHandItem.isEmpty && player.offhandItem.isEmpty && reel.reel && reel.mm == 12000,
                    "reel failed to drop",
                )
                player.setPos(a.x + 1.5, a.y.toDouble(), a.z + 3.0)
                aim(reel.end.point.vec())
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(WireParts.stock(player.offhandItem, true)?.mm == 10000, "could not resume dropped reel")
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.DROP)
                val parked = requireNotNull(book[id])
                helper.assertTrue(
                    parked.reel && parked.parkedMm == 10000 && parked.mm == 12000 && player.mainHandItem.isEmpty,
                    "Q detached a partial reel",
                )
                aim(parked.end.point.vec())
            }.thenExecuteAfter(2) {
                val parked = requireNotNull(book[id])
                val point =
                    parked.end.point
                        .vec()
                        .add(.0, -.026, .0)
                player.gameMode.useItemOn(
                    player,
                    level,
                    player.mainHandItem,
                    InteractionHand.MAIN_HAND,
                    BlockHitResult(point, Direction.UP, BlockPos.containing(point).below(), false),
                )
                val resumed = requireNotNull(WireInstall.session(player, level).drawing)
                val held = requireNotNull(WireParts.stock(player.offhandItem, true))
                helper.assertTrue(
                    resumed.source === player.offhandItem && held.reel && held.mm == 10000 && WireParts.stock(player.offhandItem) == null,
                    "right-click did not equip a bound reel",
                )
                helper.assertTrue(requireNotNull(book[id]).mm + held.mm == 12000, "resuming a reel duplicated its contents")
            }.thenExecuteAfter(2) {
                val draft = requireNotNull(WireInstall.session(player, level).drawing)
                val point =
                    draft.current.point
                        .vec()
                        .add(1.0, -.026, .0)
                val before = draft.mm
                val bound = player.offhandItem.copy()
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack(CompuktersRegistry.REEL.get()))
                helper.assertTrue(!draft.holding(player), "unbound reel replaced a winding in progress")
                player.setItemInHand(InteractionHand.OFF_HAND, bound)
                WireInstall.act(player, WireAction.USE, BlockHitResult(point, Direction.UP, BlockPos.containing(point).below(), false))
                helper.assertTrue(draft.mm - before == 1000, "extension crossed over its own endpoint")
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.BACK)
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                val whole = requireNotNull(WireParts.stock(player.mainHandItem))
                helper.assertTrue(
                    book[id] == null && whole.mm == 12000 && whole.reel && whole.outer == Termination.PLUG &&
                        whole.inner == Termination.PLUG,
                    "reel lost length or plugs",
                )
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.FILL)
                helper.assertTrue(WireParts.stock(player.mainHandItem)?.reel == true, "oversize cable left reel")
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
                val tip = Vec3.atCenterOf(a).add(.16, -.1, .51).point()
                val middle = Vec3.atCenterOf(a).add(.16, -.474, 1.5).point()
                val free = middle.copy(x = middle.x + 1.0)
                id = book.nextId
                book.put(
                    EthernetRun(
                        id,
                        CableEnd(free, Termination.PLUG),
                        CableEnd(tip, Termination.PLUG, socket),
                        listOf(CableSpan(listOf(free, middle)), CableSpan(listOf(middle, tip))),
                    ),
                )
                aim(free.vec())
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(WireParts.stock(player.offhandItem, true)?.mm == 1000, "first section did not wind")
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(book.at(socket) != null, "attached plug came out without a click")
            }.thenExecuteAfter(2) {
                click(a)
                helper.assertTrue(book.at(socket) == null && book[id] != null, "cannot unplug while holding partial winding")
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                helper.assertTrue(
                    book[id] == null && WireParts.stock(player.mainHandItem)?.outer == Termination.PLUG,
                    "could not take last section",
                )
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
                val origin = Vec3.atCenterOf(a).add(.16, -.1, .51).point()
                val lead = cableLead(origin, socket)
                val mark = lead.last().copy(z = a.z + 3.0)
                val end = mark.copy(x = mark.x + .25)
                id = book.nextId
                val installed =
                    EthernetRun(
                        id,
                        CableEnd(origin, Termination.PLUG, socket),
                        CableEnd(end, Termination.CUT),
                        listOf(CableSpan(lead + mark), CableSpan(listOf(mark, end))),
                    )
                book.put(installed)
                val session = WireInstall.session(player, level)
                session.grip = installed to true
                player.setPos(a.x + .5, a.y.toDouble(), a.z + 2.6)
                aim(mark.vec())
                WireParking.tick(player, session, book)
                helper.assertTrue(
                    session.grip?.first === installed && !session.onFloor && book[id] === installed,
                    "short tail pulled out a mark within arm reach",
                )
                player.setPos(a.x + 1.9, a.y.toDouble(), a.z + 2.6)
                WireParking.tick(player, session, book)
                val pulled = requireNotNull(book[id])
                helper.assertTrue(
                    session.grip != null && pulled.spans.size == 1 && pulled.mm == installed.mm,
                    "tension did not free the last nearby mark",
                )
                player.setPos(a.x + .5, a.y.toDouble(), a.z + 5.0)
                WireParking.tick(player, session, book)
                val dropped = requireNotNull(book.at(socket))
                helper.assertTrue(
                    session.grip == null && dropped.mm == installed.mm && dropped.end.point.y < a.y + .05,
                    "tension detached a jack, lost cable or left a hanging end",
                )
                helper.assertTrue(EthernetBook(book.snapshot()).at(socket) == dropped, "reloading restored a released mark")
                book.remove(id)
                val free = mark.copy(x = mark.x + 1.5)
                book.put(
                    EthernetRun(
                        id,
                        CableEnd(mark, Termination.PLUG),
                        CableEnd(free, Termination.CUT),
                        listOf(CableSpan(listOf(mark, free))),
                    ),
                )
                player.setPos(a.x + 2.0, a.y.toDouble(), a.z + 3.0)
                aim(mark.vec())
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.SPOOL.get()))
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                val reel = requireNotNull(WireParts.stock(player.mainHandItem))
                helper.assertTrue(
                    reel.reel && reel.outer == Termination.CUT && reel.inner == Termination.PLUG,
                    "winding moved the inside plug to the outside",
                )
                helper.assertTrue(
                    WireParts.replace(player, player.mainHandItem, CableStock(3037, Termination.PLUG, Termination.PLUG, false)),
                    "could not prepare local patch",
                )
            }.thenExecuteAfter(2) { click(a) }
            .thenExecuteAfter(2) {
                click(a)
                helper.assertTrue(WireInstall.session(player, level).drawing?.locked == null, "same jack accepted twice")
            }.thenExecuteAfter(2) { click(a, true) }
            .thenWaitUntil { awaitPlacement() }
            .thenExecuteAfter(2) {
                val loop = requireNotNull(book.at(socket))
                helper.assertTrue(loop.mm == 3037 && loop.spans.size == 1, "adjacent ports needed extra marks or lost length")
                helper.assertTrue(book.at(socket.copy(socket = 1)) === loop, "second jack on same computer rejected")
                val ports = ComputerCableMessages.interfaces(level, a)
                helper.assertTrue(
                    ports.size == 2 && ports[0] != null && ports[0]?.segment == ports[1]?.segment,
                    "local ports on different segments",
                )
                helper.assertTrue(EthernetBook(book.snapshot()).at(socket.copy(socket = 1)) == loop, "local cable failed to reload")
                val tip = loop.end.point.vec()
                aim(tip)
                click(a, true)
                helper.assertTrue(book.at(socket) != null && book.at(socket.copy(socket = 1)) == null, "unplug released the wrong port")
            }.thenExecuteAfter(2) {
                click(a, true)
            }.thenWaitUntil { awaitPlacement() }
            .thenExecuteAfter(2) {
                helper.assertTrue(book.at(socket.copy(socket = 1)) != null, "could not reconnect local loop")
                book.remove(requireNotNull(book.at(socket)).id)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.PATCH.get()))
                val stock = CableStock(10000, Termination.PLUG, Termination.PLUG, false)
                helper.assertTrue(WireParts.replace(player, player.mainHandItem, stock), "prepare cable for elevation changes")
                val session = WireInstall.session(player, level)
                helper.assertTrue(!session.automatic, "expected manual mode initially")
            }.thenExecuteAfter(2) { click(a) }
            .thenExecuteAfter(2) {
                val session = WireInstall.session(player, level)
                player.setPos(a.x + 1.5, a.y.toDouble(), a.z + 2.6)
                WireInstall.walk(player, session, book)
                helper.assertTrue(session.drawing?.spans?.isEmpty() == true, "walking placed a mark in manual mode")
                WireInstall.act(player, WireAction.MODE)
            }.thenExecuteAfter(2) {
                val session = WireInstall.session(player, level)
                player.setItemInHand(InteractionHand.OFF_HAND, player.offhandItem.copy())
                val held = player.offhandItem
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(Blocks.STONE))
                player.setPos(a.x + 2.5, a.y.toDouble(), a.z + 2.6)
                WireInstall.walk(player, session, book)
                WireInstall.walk(player, session, book)
                helper.assertTrue(
                    session.drawing?.spans?.size == 1 && held === player.offhandItem,
                    "walking missed a step or lost the off hand after switching items",
                )
                val drawing = requireNotNull(session.drawing)
                val original = drawing.spans.single()
                helper.setBlock(first.offset(3, 0, 2), Blocks.STONE)
                helper.setBlock(first.offset(3, 1, 2), Blocks.STONE)
                player.setPos(a.x + 3.5, a.y + 2.25, a.z + 2.6)
                WireInstall.walk(player, session, book)
                helper.assertTrue(drawing.spans.size == 1, "jump committed a floating mark")
                player.setPos(a.x + 3.5, a.y + 2.0, a.z + 2.6)
                WireInstall.walk(player, session, book)
                helper.assertTrue(drawing.spans.size == 2 && drawing.spans.last().metres > 2.9, "missed two-block step")
                player.setPos(a.x + 2.5, a.y.toDouble(), a.z + 2.6)
                WireInstall.walk(player, session, book)
                helper.assertTrue(drawing.spans.size == 3 && drawing.spans.first() === original, "descent changed previous marks")
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
                WireInstall.act(player, WireAction.MODE)
            }.thenExecuteAfter(2) {
                val session = WireInstall.session(player, level)
                val drawing = requireNotNull(session.drawing)
                player.setPos(a.x + 2.5, a.y + 2.0, a.z + 2.6)
                WireInstall.walk(player, session, book)
                helper.assertTrue(drawing.spans.size == 3, "switching to manual changed the route")
                WireInstall.act(player, WireAction.BACK)
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.BACK)
            }.thenExecuteAfter(2) {
                val session = WireInstall.session(player, level)
                val top = a.offset(3, 1, 2)
                val hit = BlockHitResult(Vec3.atCenterOf(top).add(.0, .5, .0), Direction.UP, top, false)
                WireInstall.act(player, WireAction.USE, hit)
                helper.assertTrue(
                    session.drawing
                        ?.spans
                        ?.last()
                        ?.metres
                        ?.let { it > 2.9 } == true,
                    "manual top-face click missed wall",
                )
            }.thenExecuteAfter(2) {
                val session = WireInstall.session(player, level)
                WireInstall.act(player, WireAction.DROP)
                helper.setBlock(first.offset(3, 1, 2), Blocks.AIR)
                helper.setBlock(first.offset(3, 0, 2), Blocks.AIR)
                val parked = requireNotNull(book.at(socket))
                helper.assertTrue(
                    parked.mm == 10000 && parked.parked && session.drawing == null && player.mainHandItem.isEmpty,
                    "Q failed to park the same cable",
                )
                book.remove(parked.id)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.REEL.get()))
            }.thenExecuteAfter(2) {
                val next = book.nextId
                WireInstall.act(player, WireAction.DROP)
                helper.assertTrue(
                    book[next] == null && WireParts.stock(player.mainHandItem)?.mm == 50000,
                    "standalone reel drop must be left to vanilla",
                )
                helper.assertTrue(
                    WireParts.replace(player, player.mainHandItem, CableStock(23500, Termination.PLUG)),
                    "reel for measured cut",
                )
                player.inventory.setItem(4, ItemStack(CompuktersRegistry.CONNECTOR.get()))
            }.thenExecuteAfter(2) { click(a) }
            .thenExecuteAfter(2) { click(a, true) }
            .thenExecuteAfter(2) {
                val session = WireInstall.session(player, level)
                helper.assertTrue(
                    session.drawing
                        ?.locked
                        ?.jack
                        ?.socket == 1,
                    "measuring did not select the second socket",
                )
                player.setPos(a.x + 1.7, a.y.toDouble(), a.z + 4.2)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.STRIPPER.get()))
                helper.assertTrue(session.drawing?.extra == 50, "missing cut allowance")
                helper.assertTrue(WireInstall.act(player, WireAction.WHEEL, steps = 2), "could not fine tune slack")
                helper.assertTrue(session.drawing?.extra == 150, "wheel did not start at saved allowance")
            }.thenExecuteAfter(2) {
                player.isShiftKeyDown = true
                aim(Vec3.atCenterOf(a).add(-.16, -.1, .5))
                helper.assertTrue(WireInstall.act(player, WireAction.USE), "exact cut was ignored")
                player.isShiftKeyDown = false
            }.thenExecuteAfter(2) {
                val session = WireInstall.session(player, level)
                WireParking.tick(player, session, book)
                val line = requireNotNull(book.at(socket))
                helper.assertTrue(WireInstall.savedAllowance(player) == 150, "exact cut reset saved allowance")
                helper.assertTrue(line.mm == 758 && line.end.jack == null && line.end.kind == Termination.CUT, "wrong cut")
                helper.assertTrue(line.end.point.y < a.y + .05 && book.at(socket.copy(socket = 1)) == null, "bare end in socket")
                helper.assertTrue(session.onFloor && session.grip?.first === line, "short end lost after cutting to socket")
                player.setPos(a.x + .5, a.y.toDouble(), a.z + 2.4)
                aim(line.end.point.vec())
                WireParking.tick(player, session, book)
                helper.assertTrue(!session.onFloor && session.lastGrip != null, "selected end did not lift when approached")
                WireInstall.act(player, WireAction.USE)
            }.thenExecuteAfter(2) {
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.CRIMPER.get()))
                WireInstall.act(player, WireAction.USE)
            }.thenExecuteAfter(2) {
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
                click(a, true)
                val joined = requireNotNull(book.at(socket.copy(socket = 1)))
                helper.assertTrue(joined.mm == 758 && joined.start.jack == socket, "measured cut did not fit after crimping")
            }.thenExecuteAfter(2) {
                aim(requireNotNull(book.at(socket)).end.point.vec())
                click(a, true)
            }.thenExecuteAfter(2) {
                val released = requireNotNull(book.at(socket))
                helper.assertTrue(released.end.jack == null && released.mm == 758, "short jumper could not be unplugged")
                val session = WireInstall.session(player, level)
                WireParking.tick(player, session, book)
                helper.assertTrue(
                    session.grip?.first === released && !session.onFloor && session.lastGrip != null,
                    "nearby short jumper stayed on the floor",
                )
                click(a, true)
                helper.assertTrue(book.at(socket.copy(socket = 1))?.mm == 758, "short jumper could not be reconnected")
                book.remove(released.id)
                val start = Vec3.atLowerCornerOf(a).add(.66, .4, 1.01).point()
                val finish = Vec3.atLowerCornerOf(b).add(.66, .4, 1.01).point()
                val other = EthernetJack(b.asLong(), 0, false)
                val span = CableSpan(cableLead(start, socket) + cableLead(finish, other).asReversed())
                id = book.nextId
                book.put(
                    EthernetRun(id, CableEnd(start, Termination.PLUG, socket), CableEnd(finish, Termination.PLUG, other), listOf(span)),
                )
                player.setPos(a.x + 2.5, a.y.toDouble(), a.z + 3.25)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.STRIPPER.get()))
                aim(Vec3.atLowerCornerOf(a).add(2.5, .026, 1.35))
            }.thenExecuteAfter(2) {
                val total = requireNotNull(book[id]).mm
                WireInstall.act(player, WireAction.USE)
                val one = requireNotNull(book.at(socket))
                val two = requireNotNull(book.at(EthernetJack(b.asLong(), 0, false)))
                helper.assertTrue(one.id != two.id && one.mm + two.mm == total, "installed cable did not split")
                helper.assertTrue(ComputerCableMessages.segment(level, a) == null && one.end.jack == null, "split did not break link")
                book.remove(one.id)
                book.remove(two.id)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.REEL.get()))
                helper.assertTrue(WireParts.replace(player, player.mainHandItem, CableStock(50000, Termination.PLUG)), "new reel")
            }.thenExecuteAfter(2) { click(a) }
            .thenExecuteAfter(2) {
                val session = WireInstall.session(player, level)
                val draft = requireNotNull(session.drawing)
                val lead = cableLead(draft.start.point, socket)
                val mark = lead.last().copy(x = a.x + 3.0)
                draft.spans += CableSpan(lead + mark)
                draft.length = draft.spans.single().metres
                player.setPos(a.x + 2.5, a.y.toDouble(), a.z + 3.25)
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.STRIPPER.get()))
                aim(mark.copy(x = a.x + 2.0).vec())
                WireInstall.act(player, WireAction.USE)
                val fixed = requireNotNull(book.at(socket))
                id = fixed.id
                helper.assertTrue(session.drawing == null && session.recoveries.size == 1, "tail detached from reel")
                helper.assertTrue(fixed.end.kind == Termination.CUT && fixed.end.point.x < a.x + 2.0, "wrong place cut")
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
            }.thenExecuteAfter(2) {
                WireInstall.act(player, WireAction.WIND)
                val wound = requireNotNull(WireParts.stock(player.mainHandItem))
                helper.assertTrue(
                    wound.reel && wound.outer == Termination.CUT && wound.mm + requireNotNull(book[id]).mm == 50000,
                    "lost cut tail",
                )
                book.remove(id)
                for (face in listOf(Direction.NORTH, Direction.EAST, Direction.WEST, Direction.SOUTH)) {
                    helper.setBlock(
                        second,
                        CompuktersRegistry.NETWORK_SWITCH
                            .get()
                            .defaultBlockState()
                            .setValue(NetworkSwitchBlock.FACING, face),
                    )
                    val centre = Vec3.atCenterOf(b)
                    for (i in 0..3) {
                        val side = if (i % 2 == 0) -.16 else .16
                        val hit =
                            centre.add(
                                face.stepX * .5 + face.clockWise.stepX * side,
                                if (i < 2) .16 else -.16,
                                face.stepZ * .5 + face.clockWise.stepZ * side,
                            )
                        val target = WireGeometry.target(level, BlockHitResult(hit, face, b, false))
                        helper.assertTrue(target?.jack == EthernetJack(b.asLong(), i, true), "missed $face socket $i")
                    }
                    val back = BlockHitResult(centre, face.opposite, b, false)
                    helper.assertTrue(WireGeometry.target(level, back) == null, "socket on back of switch")
                }
                player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack(CompuktersRegistry.PATCH.get()))
            }.thenExecuteAfter(2) { click(a) }
            .thenExecuteAfter(2) { click(b) }
            .thenWaitUntil { awaitPlacement() }
            .thenExecuteAfter(2) {
                val south = EthernetJack(b.asLong(), 2, true)
                val run = requireNotNull(book.at(socket))
                helper.assertTrue(run.end.jack == south, "patch missed the south switch socket")
                val port = ComputerCableMessages.interfaces(level, a).first()
                helper.assertTrue(port?.branch == 3, "patch did not reach the south switch port")
                helper.setBlock(second, Blocks.AIR)
                helper.assertTrue(book.at(south) == null && book.at(socket)?.end?.jack == null, "removed switch retained a plug")
                helper.assertTrue(ComputerCableMessages.segment(level, a) == null, "removed switch still connected")
                book.remove(run.id)
            }.thenExecuteAfter(2) {
                val patches = WireParts.patchCables()
                val stock = patches.map { requireNotNull(WireParts.stock(it)) }
                helper.assertTrue(stock.map { it.mm } == listOf(1000, 2000, 4000, 8000), "wrong patch lengths")
                helper.assertTrue(stock.all { it.outer == Termination.PLUG && it.inner == Termination.PLUG }, "missing plug")
                helper.setBlock(first.above(), CompuktersRegistry.COMPUTER.get())
                player.setItemInHand(InteractionHand.MAIN_HAND, patches[1])
                click(a)
            }.thenExecuteAfter(2) { click(a.above()) }
            .thenWaitUntil { awaitPlacement() }
            .thenExecuteAfter(2) {
                val vertical = requireNotNull(book.at(socket))
                helper.assertTrue(vertical.mm == 2000 && vertical.end.jack?.block == a.above().asLong(), "vertical patch failed")
                book.remove(vertical.id)
                helper.setBlock(first.above(2), CompuktersRegistry.COMPUTER.get())
                val lower = WireTarget(Vec3.atLowerCornerOf(a).add(.66, .4, 1.01).point(), socket)
                val upper = WireTarget(lower.point.copy(y = lower.point.y + 2), socket.copy(block = a.above(2).asLong()))
                // A raised pair must sag past the equipment base until there is an actual shelf.
                val high = WireTarget(lower.point.copy(y = lower.point.y + 1), socket.copy(block = a.above().asLong()))
                val beside = WireTarget(high.point.copy(x = high.point.x + 1), socket.copy(block = a.above().east().asLong()))
                helper.setBlock(first.above().east(), CompuktersRegistry.COMPUTER.get())

                fun hanging() = requireNotNull(WireGeometry.Route(high, beside, emptyList(), level).fit(2.0))
                val free = hanging()
                helper.assertTrue(free.mm == 2000 && free.points.minOf { it.y } < a.y + .98, "floating on a false floor")
                for (x in 0..1) level.setBlock(a.south().east(x), Blocks.STONE.defaultBlockState(), 3)
                val supported = hanging()
                helper.assertTrue(supported.points.minOf { it.y } >= a.y + 1.025, "cable went through shelf")
                for (x in 0..1) level.setBlock(a.south().east(x), Blocks.AIR.defaultBlockState(), 3)
                val open = WireGeometry.Route(lower, upper, emptyList(), level)
                helper.assertTrue(open.fit(4.0)?.mm == 4000, "stacked ports not reachable")
                level.setBlock(a.south().above(), Blocks.STONE.defaultBlockState(), 3)
                val blocked = WireGeometry.Route(lower, upper, emptyList(), level)
                helper.assertTrue(blocked.minimum == null && blocked.obstruction != null, "jumper passed through stone")
                level.setBlock(a.south().above(), Blocks.AIR.defaultBlockState(), 3)
            }.thenSucceed()
    }
}
