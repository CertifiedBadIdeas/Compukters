/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.item.ItemStack
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.minecraft.network.EthernetBook
import ru.lazyhat.compukters.minecraft.network.vec
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Only immutable route work runs in the pool. The game thread owns all polling and commits. */
internal class WirePlacement private constructor(
    player: ServerPlayer,
    session: Installer,
    book: EthernetBook,
    private val target: WireTarget,
    private val route: WireGeometry.Route,
    private val length: Double,
    private val commit: (CableSpan) -> Boolean,
) {
    private val solve = WirePreview(pool)
    private val started = System.nanoTime()
    private val revision = session.revision
    private var cables = book.revision
    private val origin = player.chunkPosition()
    private val neighbors = book.near(origin.x, origin.z, 1)

    private fun unchanged(book: EthernetBook): Boolean {
        if (book.revision == cables) return true
        val now = book.near(origin.x, origin.z, 1)
        if (now.size != neighbors.size || now.indices.any { now[it] !== neighbors[it] }) return false
        cables = book.revision
        return true
    }

    private val draft = session.drawing
    private val grip = session.grip
    private val tool = player.mainHandItem.copy()

    fun cancel() = solve.clear()

    fun poll(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
    ) {
        val level = session.level
        val point = target.point.vec()
        val block = target.jack?.let { BlockPos.of(it.block) } ?: BlockPos.containing(point)
        if (session.pending !== this) return
        if (player.level() !== level || !player.isAlive || player.isSpectator || !player.mayBuild() ||
            session.drawing !== draft || session.grip != grip || session.revision != revision ||
            !unchanged(book) || System.nanoTime() - started > TimeUnit.SECONDS.toNanos(5) ||
            !ItemStack.matches(tool, player.mainHandItem) || draft?.holding(player) == false ||
            !level.hasChunkAt(block) || !level.mayInteract(player, block) ||
            point.distanceTo(player.eyePosition) > player.blockInteractionRange() + .35
        ) {
            cancel()
            session.pending = null
            player.hint("retry")
            return
        }
        try {
            if (!solve.ready(route, length)) return
        } catch (_: RejectedExecutionException) {
            session.pending = null
            player.hint("retry")
            return
        } catch (e: ExecutionException) {
            session.pending = null
            com.mojang.logging.LogUtils
                .getLogger()
                .error("Ethernet placement failed", e.cause)
            player.hint("retry")
            return
        }
        session.pending = null
        val span = solve.result
        when {
            !solve.current -> player.hint("retry")
            span == null -> player.hint(if (route.obstruction != null) "blocked" else "slack")
            else -> commit(span)
        }
    }

    companion object {
        private val pool =
            ThreadPoolExecutor(
                1,
                2,
                15,
                TimeUnit.SECONDS,
                ArrayBlockingQueue(32),
                java.util.concurrent.ThreadFactory { task -> Thread(task, "Compukters cable placement").apply { isDaemon = true } },
            ).apply { allowCoreThreadTimeOut(true) }

        fun start(
            player: ServerPlayer,
            session: Installer,
            book: EthernetBook,
            target: WireTarget,
            route: WireGeometry.Route,
            length: Double,
            commit: (CableSpan) -> Boolean,
        ): Boolean {
            val pending = WirePlacement(player, session, book, target, route, length, commit)
            session.pending = pending
            pending.poll(player, session, book)
            return true
        }
    }
}
