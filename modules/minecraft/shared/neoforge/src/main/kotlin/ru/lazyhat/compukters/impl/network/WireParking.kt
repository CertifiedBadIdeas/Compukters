/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.HitResult
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.minecraft.network.EthernetBook
import ru.lazyhat.compukters.minecraft.network.cableLead
import ru.lazyhat.compukters.minecraft.network.vec

/** Only compare the player's reach with active endpoints. Never search the world's cable paths. */
internal object WireParking {
    fun tick(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
    ) {
        val draft = session.drawing
        if (session.grip == null && (draft == null || draft.measure) && session.recoveries.isEmpty()) return
        val reach = player.blockInteractionRange() + .5
        val eye = player.eyePosition

        fun distant(p: CablePoint) = eye.distanceToSqr(p.vec()) > reach * reach

        WireTension.tick(player, session, book)
        if (draft != null && !draft.measure && distant(draft.current.point)) {
            leaveDraft(player, session, book, draft)
        }
        val iterator = session.recoveries.iterator()
        while (iterator.hasNext()) {
            val (id, token) = iterator.next()
            val run = book[id]
            if (run == null || run.winding != token) {
                iterator.remove()
                continue
            }
            if (session.drawing?.parked === run || !distant(run.start.point)) continue
            val key = "w${id}_$token"
            val source =
                (sequenceOf(player.offhandItem) + (0..35).asSequence().map(player.inventory::getItem)).firstOrNull {
                    WireParts.winding(it) == key && WireParts.stock(it, true) != null
                }
            if (source == null) {
                iterator.remove()
                continue
            }
            if (parkWinding(player, book, source, run)) iterator.remove()
        }
    }

    fun ground(player: net.minecraft.world.entity.player.Player): WireTarget? {
        val feet = player.position()
        val level = player.level()
        val hit =
            level.clip(
                ClipContext(feet.add(.0, .25, .0), feet.add(.0, -.05, .0), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player),
            )
        if (hit.type != HitResult.Type.BLOCK || hit.direction != Direction.UP || !level.mayInteract(player, hit.blockPos)) return null
        return WireGeometry.target(level, hit)?.takeIf { it.jack == null }
    }

    fun setDown(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
        draft: Drawing,
    ) {
        val old = draft.parked
        val line = atAnchor(draft, old?.id ?: book.nextId)
        val point = BlockPos.containing(line.end.point.vec())
        val here = book.near(point.x shr 4, point.z shr 4, 0)
        if (here.any { it !== old && it.parked && BlockPos.containing(it.end.point.vec()) == point }) {
            player.hint("full")
            return
        }
        leaveDraft(player, session, book, draft)
    }

    fun leaveRecovery(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
    ) {
        val source = WireParts.windingSource(player)
        val key = WireParts.winding(source) ?: return
        val id = key.substringAfter('w').substringBefore('_').toLongOrNull() ?: return
        val line = book[id] ?: return
        if (key != "w${id}_${line.winding}" || line.winding == 0L) return
        if (parkWinding(player, book, source, line)) session.recoveries.remove(id)
    }

    private fun parkWinding(
        player: ServerPlayer,
        book: EthernetBook,
        source: ItemStack,
        line: EthernetRun,
    ): Boolean {
        val stock = WireParts.stock(source, true) ?: return false
        if (stock.mm + line.mm > 50000 || stock.color != line.color) return false
        val parked = line.parkRecovery(stock)
        if (!WireParts.replace(player, source, null)) return false
        book.put(parked)
        player.hint(if (stock.reel) "left_reel" else "left_coil")
        return true
    }

    private fun leaveDraft(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
        draft: Drawing,
    ) {
        val old = draft.parked
        session.drawing = null
        session.grip = null
        session.chunk = Long.MIN_VALUE
        session.revision++
        if (old != null && book[old.id] !== old) return
        draft.holding(player)
        val source = draft.source
        if (old == null && (source == null || WireParts.stock(source) != draft.stock)) return
        val line = atAnchor(draft, old?.id ?: book.nextId)
        val jack = line.start.jack
        val parked =
            if (jack != null && (book.at(jack) !== old || !WireInstall.validJack(session.level, jack))) {
                line.copy(start = line.start.copy(jack = null))
            } else {
                line
            }
        if (source != null && !WireParts.replace(player, source, null)) {
            player.hint("group")
            return
        }
        book.put(parked)
        if (old != null) session.recoveries.remove(old.id)
        player.hint(if (parked.reel) "left_reel" else "left_coil")
    }

    private fun atAnchor(
        draft: Drawing,
        id: Long,
    ): EthernetRun {
        val item = draft.stock
        if (draft.spans.isNotEmpty()) {
            return draft.run(id, CableEnd(draft.current.point, item.inner), null, park = true)
        }
        // A jack can be the only confirmed point. Account for the descent to the floor.
        val start = draft.start
        val path = cableLead(start.point, start.jack)
        val floor = path.last()
        if (start.jack != null) {
            val lead = CableSpan(path)
            if (lead.mm <= item.mm) return draft.run(id, CableEnd(floor, item.inner), lead, park = true)
        }
        return EthernetRun(id, CableEnd(floor, item.outer), CableEnd(floor, item.inner), emptyList(), item.color, item.mm, item.reel)
    }
}
