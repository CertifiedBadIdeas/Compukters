/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.server.level.ServerPlayer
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

        session.grip?.let { (line, end) ->
            val tip = if (end) line.end else line.start
            if (book[line.id] !== line ||
                (!player.mainHandItem.isEmpty && !WireParts.finishing(player.mainHandItem) && !WireParts.cutter(player.mainHandItem)) ||
                !player.isAlive ||
                distant(tip.point)
            ) {
                session.grip = null
            }
        }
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
            if (!distant(run.start.point)) continue
            val key = "w${id}_$token"
            val source =
                (0..35).asSequence().map(player.inventory::getItem).firstOrNull {
                    WireParts.winding(it) == key && WireParts.stock(it, true) != null
                }
            if (source == null) {
                iterator.remove()
                continue
            }
            val stock = WireParts.stock(source, true) ?: continue
            if (stock.mm + run.mm > 50000 || stock.color != run.color) continue
            val parked = run.parkRecovery(stock)
            if (!WireParts.replace(player, source, null)) continue
            book.put(parked)
            iterator.remove()
            player.hint(if (stock.reel) "left_reel" else "left_coil")
        }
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
