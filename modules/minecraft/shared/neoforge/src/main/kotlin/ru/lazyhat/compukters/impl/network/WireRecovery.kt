/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CableStock
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.minecraft.network.EthernetBook
import ru.lazyhat.compukters.minecraft.network.vec
import java.util.UUID
import kotlin.math.min
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry as Parts

internal class Winding(
    val token: Long,
    var last: Vec3,
    var tick: Long,
    var credit: Double = 0.0,
)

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
            val pick = hit ?: session.selected?.let { (id, e) -> book[id]?.let { it to e } } ?: return
            line = if (pick.second) pick.first.reversed() else pick.first
            if (line.spans.isEmpty() || line.winding != 0L || line.reel) return
            token = UUID.randomUUID().mostSignificantBits
        }
        val point = line.start.point.vec()
        val level = session.level
        if (player.eyePosition.distanceTo(
                point,
            ) > 3.2 || !level.mayInteract(player, BlockPos.containing(point)) || !book.loaded(level, line.id)
        ) {
            player.hint("closer")
            session.winding = null
            return
        }
        if (binding == null && line.start.jack != null) {
            player.hint("disconnect")
            return
        }
        val now = level.gameTime
        val state =
            session.winding?.takeIf { it.token == token }
                ?: Winding(token, player.position(), now, if (binding == null) .25 else 0.0).also { session.winding = it }
        val move = player.position().subtract(state.last)
        val direction =
            line.spans
                .first()
                .points[1]
                .vec()
                .subtract(point)
                .multiply(1.0, 0.0, 1.0)
        if (now - state.tick in 1..5 && move.length() <= 1.5) {
            val along =
                when {
                    player.isShiftKeyDown -> .05
                    direction.length() < .001 -> move.horizontalDistance()
                    else -> move.dot(direction.normalize())
                }
            state.credit = (state.credit + along).coerceIn(0.0, .6)
        }
        state.tick = now
        state.last = player.position()
        val amount = min(line.mm, 250)
        if (state.credit * 1000 < amount) return
        val done = amount == line.mm
        if (done && line.end.jack != null) {
            player.hint("disconnect")
            return
        }
        val total = (held?.mm ?: 0) + amount
        if (total > 50000) return
        val stock =
            CableStock(total, if (done) line.end.kind else Termination.CUT, held?.inner ?: line.start.kind, held?.reel ?: spool, line.color)
        val remaining =
            if (done) {
                null
            } else if (line.coilMm >= amount) {
                line.copy(coilMm = line.coilMm - amount, winding = token)
            } else {
                line.copy(coilMm = 0, winding = token).wind(amount - line.coilMm)
            }
        if (!WireParts.replace(player, stack.takeUnless { it.isEmpty }, stock, spool, if (done) null else "w${line.id}_$token")) {
            player.hint("slots")
            return
        }
        state.credit -= amount / 1000.0
        if (remaining == null) book.remove(line.id) else book.put(remaining)
        session.selected = null
        player.hint("wind", metres(total), metres(line.mm - amount))
    }
}
