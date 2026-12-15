/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import ru.lazyhat.compukters.core.network.CableStock
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.minecraft.network.EthernetBook
import ru.lazyhat.compukters.minecraft.network.vec
import java.util.UUID
import kotlin.math.min
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry as Parts

internal object WireRecovery {
    fun spool(
        player: ServerPlayer,
        stock: CableStock?,
    ) {
        val source = player.mainHandItem
        val current = stock ?: WireParts.stock(source, true) ?: return
        val empty = (0..35).map(player.inventory::getItem).firstOrNull { it.item === Parts.SPOOL.get() }
        if (!current.reel && empty == null) {
            player.hint("spool")
            return
        }
        if (!WireParts.replace(player, source, current.copy(reel = !current.reel), binding = WireParts.winding(source))) {
            player.hint("slots")
            return
        }
        if (current.reel) WireInstall.give(player, ItemStack(Parts.SPOOL.get())) else empty!!.shrink(1)
    }

    fun advance(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
        hit: Pair<EthernetRun, Boolean>?,
        reach: Double,
    ) {
        if (session.drawing != null) return
        val stack = player.mainHandItem
        val binding = WireParts.winding(stack)
        val spool = stack.item === Parts.SPOOL.get()
        if (binding == null && !spool && !stack.isEmpty) return
        val line: EthernetRun
        val token: Long
        val held = WireParts.stock(stack, true)
        if (binding != null) {
            if (held == null) return
            val id = binding.substringAfter('w').substringBefore('_').toLongOrNull() ?: return
            token = binding.substringAfter('_').toLongOrNull() ?: return
            line = book[id]?.takeIf { it.winding == token } ?: return
        } else {
            val pick = hit ?: return
            line = if (pick.second) pick.first.reversed() else pick.first
            if (line.spans.isEmpty() || line.winding != 0L || WireInstall.isBeingLaid(pick.first)) return
            if (line.parked && (!pick.second || spool)) return
            token = UUID.randomUUID().mostSignificantBits
        }
        val point = line.start.point.vec()
        val level = session.level
        if (player.eyePosition.distanceTo(
                point,
            ) > player.blockInteractionRange() || !level.mayInteract(player, BlockPos.containing(point)) || !book.loaded(level, line.id)
        ) {
            player.hint("closer")
            return
        }
        if (binding == null && line.start.jack != null) {
            player.hint("disconnect")
            return
        }
        // Grasp the loose end once. Subsequent requests may only take cable up to the crosshair.
        val amount =
            if (binding == null) {
                if (line.parkedMm > 0) line.parkedMm else min(line.mm, 250)
            } else {
                val aimed = WireGeometry.cursorMm(line, player.eyePosition, player.lookAngle, reach)
                if (aimed <= 0) return
                min(aimed, 250)
            }
        val done = amount == line.mm
        if (done && line.end.jack != null) {
            player.hint("disconnect")
            return
        }
        val total = (held?.mm ?: 0) + amount
        if (total > 50000) return
        // Winding never cuts a conductor. Keep the two real terminations, including on partial stacks.
        // Leave the plug accessible when the player starts at the only prepared end.
        val firstOutside = line.start.kind == Termination.PLUG && line.end.kind != Termination.PLUG
        val stock =
            CableStock(
                total,
                if (firstOutside) line.start.kind else line.end.kind,
                if (firstOutside) line.end.kind else line.start.kind,
                held?.reel ?: (spool || line.reel),
                line.color,
            )
        val remaining =
            if (done) {
                null
            } else if (line.coilMm >= amount) {
                line.copy(coilMm = line.coilMm - amount, winding = token, parkedMm = 0, reel = false)
            } else {
                line.copy(coilMm = 0, winding = token, parkedMm = 0, reel = false).wind(amount - line.coilMm)
            }
        if (!WireParts.replace(player, stack.takeUnless { it.isEmpty }, stock, spool, if (done) null else "w${line.id}_$token")) {
            player.hint("slots")
            return
        }
        if (remaining == null) {
            session.recoveries.remove(line.id)
            book.remove(line.id)
        } else {
            session.recoveries[line.id] = token
            book.put(remaining)
        }
        session.selected = null
        player.hint("wind", metres(total), metres(line.mm - amount))
    }
}
