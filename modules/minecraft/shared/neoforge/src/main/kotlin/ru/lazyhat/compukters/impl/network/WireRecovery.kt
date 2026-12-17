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
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry as Parts

internal object WireRecovery {
    fun spool(player: ServerPlayer) {
        val source = WireParts.windingSource(player)
        val current = WireParts.stock(source, true) ?: return
        if (current.reel && current.mm > CableStock.HAND_LIMIT_MM) {
            player.hint("limit")
            return
        }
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

    /** Both pickup gestures use the same bound inventory item and the same saved line. */
    fun resume(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
    ): Boolean {
        val stack = WireParts.windingSource(player)
        val binding = WireParts.winding(stack) ?: return false
        val id = binding.substringAfter('w').substringBefore('_').toLongOrNull() ?: return false
        val line = book[id] ?: return false
        val held = WireParts.stock(stack, true) ?: return false
        if (line.winding == 0L || binding != "w${line.id}_${line.winding}" ||
            held.mm + line.mm > 50000 || held.color != line.color || !book.loaded(session.level, id) ||
            line.start.point
                .vec()
                .distanceTo(player.eyePosition) > player.blockInteractionRange() + .5
        ) {
            return false
        }
        if (stack !== player.offhandItem && !WireParts.equip(player, stack)) {
            player.hint("offhand")
            return false
        }
        val laid = line.reversed()
        session.drawing =
            Drawing(
                WireTarget(laid.start.point, laid.start.jack),
                laid.stock().copy(mm = line.mm + held.mm, reel = held.reel),
                source = stack,
                parked = line,
                extra = WireInstall.savedAllowance(player),
                spans = laid.spans.toMutableList(),
            ).also { it.lastStep = player.position() }
        session.grip = null
        session.chunk = Long.MIN_VALUE
        session.revision++
        return true
    }

    fun advance(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
        hit: Pair<EthernetRun, Boolean>?,
    ) {
        if (session.drawing != null) return
        val stack = WireParts.windingSource(player)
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
            if (WireInstall.isHeld(pick.first, session)) return
            line = if (pick.second) pick.first.reversed() else pick.first
            if (line.winding != 0L || WireInstall.isBeingLaid(pick.first)) return
            if (line.parked && line.spans.isNotEmpty() && !pick.second) return
            if (line.reel && spool) return
            token = UUID.randomUUID().mostSignificantBits
        }
        val point = line.start.point.vec()
        val level = session.level
        val heldEnd = binding == null && session.grip != null && session.grip == hit
        if ((!heldEnd && player.eyePosition.distanceTo(point) > player.blockInteractionRange()) ||
            !level.mayInteract(player, BlockPos.containing(point)) ||
            !book.loaded(level, line.id)
        ) {
            player.hint("closer")
            return
        }
        if (binding == null && line.start.jack != null) {
            player.hint("disconnect")
            return
        }
        val remaining = line.afterRecoveryStep(token)
        val done = remaining == null
        if (!done && stack !== player.offhandItem && !player.offhandItem.isEmpty) {
            player.hint("offhand")
            return
        }
        if (done && line.end.jack != null) {
            player.hint("disconnect")
            return
        }
        val total = (held?.mm ?: 0) + line.mm - (remaining?.mm ?: 0)
        if (total !in 1..50000) return
        val reel = held?.reel ?: (spool || line.reel)
        val parkedWithoutRoom =
            !reel && line.parked && remaining != null &&
                line.mm - (remaining.afterRecoveryStep(token)?.mm ?: 0) > CableStock.HAND_LIMIT_MM
        if (!reel && (total > CableStock.HAND_LIMIT_MM || parkedWithoutRoom)) {
            // Leave the last confirmed span intact. The same cable can continue on a spool later.
            if (held != null) {
                val parked = line.parkRecovery(held)
                if (!WireParts.replace(player, stack, null)) return
                book.put(parked)
                session.recoveries.remove(line.id)
            }
            session.grip = null
            player.hint("limit")
            return
        }
        // Winding never cuts a conductor. Keep the two real terminations, including on partial stacks.
        // The end wound first sits at the hub. A stored reel with no spans already has an outer end.
        val firstOutside =
            if (reel) {
                line.spans.isEmpty() && hit?.second == false
            } else {
                line.start.kind == Termination.PLUG && line.end.kind != Termination.PLUG
            }
        val stock =
            CableStock(
                total,
                if (firstOutside) line.start.kind else line.end.kind,
                if (firstOutside) line.end.kind else line.start.kind,
                reel,
                line.color,
            )
        if (!WireParts.replace(
                player,
                stack.takeUnless { it.isEmpty },
                stock,
                spool,
                if (done) null else "w${line.id}_$token",
                stow = done,
            )
        ) {
            player.hint("slots")
            return
        }
        if (remaining == null) {
            session.recoveries.remove(line.id)
            book.remove(line.id)
        } else {
            if (player.offhandItem.isEmpty) {
                WireParts.equip(player, player.mainHandItem)
            }
            session.recoveries[line.id] = token
            book.put(remaining)
        }
        session.grip = null
        player.hint("wind", metres(total), metres(remaining?.mm ?: 0))
    }
}
