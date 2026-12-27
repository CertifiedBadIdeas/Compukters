/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.impl.terminal

import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.SimpleMenuProvider
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.neoforge.common.util.FakePlayer
import net.neoforged.neoforge.event.server.ServerStoppingEvent
import net.neoforged.neoforge.event.tick.ServerTickEvent
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent
import net.neoforged.neoforge.network.handling.IPayloadContext
import ru.lazyhat.compukters.core.MOD_ID
import ru.lazyhat.compukters.core.device.runtime.program.ProgramResourceSnapshot
import ru.lazyhat.compukters.impl.network.ServerOperationScope
import ru.lazyhat.compukters.impl.network.awaitServerResult
import ru.lazyhat.compukters.lang.runtime.vm.TerminalUpdate
import ru.lazyhat.compukters.minecraft.computer.ComputerBlockEntity
import java.util.UUID

/** The wire address stays fixed while the authoritative block and interaction distance move. */
internal class TerminalTarget(
    initial: ComputerBlockEntity,
) {
    val address = initial.blockPos
    private val housing = initial.trackHousing()

    fun current(player: ServerPlayer): ComputerBlockEntity? {
        val body = housing() as? ComputerBlockEntity ?: return null
        val level = player.level() as? ServerLevel ?: return null
        val pos = body.blockPos
        if (body.isRemoved || body.level !== level || !withinReach(player, pos)) return null
        return body.takeIf { level.getBlockEntity(pos) === it }
    }

    companion object {
        fun withinReach(
            player: ServerPlayer,
            pos: BlockPos,
        ): Boolean = player.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) <= 64.0
    }
}

@EventBusSubscriber(modid = MOD_ID)
object TerminalNetwork {
    private val viewers = linkedMapOf<UUID, Viewer>()
    private val pendingOpens = mutableMapOf<UUID, Any>()
    private val operations = ServerOperationScope(maximumPending = 256, maximumPendingPerPlayer = 4)
    private val polls = ServerOperationScope(maximumPending = 256, maximumPendingPerPlayer = 1)

    fun register(event: RegisterPayloadHandlersEvent) {
        val registrar = event.registrar("4")
        registrar.playToClient(TerminalFullPayload.TYPE, TerminalFullPayload.STREAM_CODEC, TerminalClientNetwork::handleFull)
        registrar.playToClient(TerminalDeltaPayload.TYPE, TerminalDeltaPayload.STREAM_CODEC, TerminalClientNetwork::handleDelta)
        registrar.playToClient(TerminalResourcePayload.TYPE, TerminalResourcePayload.STREAM_CODEC, TerminalClientNetwork::handleResource)
        registrar.playToServer(TerminalResyncPayload.TYPE, TerminalResyncPayload.STREAM_CODEC, ::handleResync)
        registrar.playToServer(TerminalClosePayload.TYPE, TerminalClosePayload.STREAM_CODEC, ::handleClose)
        registrar.playToServer(TerminalKeyPayload.TYPE, TerminalKeyPayload.STREAM_CODEC, ::handleKey)
        registrar.playToServer(TerminalTextPayload.TYPE, TerminalTextPayload.STREAM_CODEC, ::handleText)
    }

    fun open(
        player: ServerPlayer,
        entity: ComputerBlockEntity,
    ) {
        val target = TerminalTarget(entity)
        val xp = entity.droneExperience
        if (xp != null && player.isShiftKeyDown && player.mainHandItem.isEmpty) {
            if (player is FakePlayer || player.isSpectator || !player.isAlive || target.current(player) !== entity) return
            val level = entity.level as? ServerLevel ?: return
            if (!level.mayInteract(player, entity.blockPos)) return
            val before = player.totalExperience
            val taken = xp.withdraw(Int.MAX_VALUE - before.coerceAtLeast(0))
            if (taken > 0) {
                player.giveExperiencePoints(taken)
                // NeoForge allows other mods to cancel an XP grant.
                if (player.totalExperience == before) xp.deposit(taken)
            }
            return
        }
        openObservation(player, target, openScreen = true)
    }

    private fun openObservation(
        player: ServerPlayer,
        target: TerminalTarget,
        openScreen: Boolean,
    ) {
        val initial = target.current(player) ?: return
        val marker = Any()
        val previousMenu = player.containerMenu
        pendingOpens[player.uuid] = marker
        operations.submit(player.uuid) { initial.prepareTerminalAsync().awaitServerResult() }?.whenComplete { state, failure ->
            if (!pendingOpens.remove(player.uuid, marker) || failure != null || state == null) return@whenComplete
            val entity = target.current(player) ?: return@whenComplete
            val machineId = entity.terminalMachineId ?: return@whenComplete
            if (openScreen) {
                val cargo = entity.cargoInventory()
                if (cargo != null) {
                    // A fresh click may replace an orphaned drone menu, never a newer or unrelated container.
                    val menu = player.containerMenu
                    if (menu !== player.inventoryMenu && (menu !is DroneMenu || menu !== previousMenu)) return@whenComplete
                    val provider =
                        SimpleMenuProvider(
                            { id, inventory, _ -> DroneMenu(id, inventory, cargo, target) },
                            Component.translatable("block.compukters.drone"),
                        )
                    if (player.openMenu(provider).isEmpty) return@whenComplete
                }
            }
            viewers[player.uuid] = Viewer(target, machineId, state.revision)
            val deviceId = if (openScreen) entity.computerId().hashCode() else null
            PacketDistributor.sendToPlayer(player, TerminalFullPayload(target.address, machineId, state, deviceId))
        } ?: pendingOpens.remove(player.uuid, marker)
    }

    internal fun viewedComputer(
        player: ServerPlayer,
        position: BlockPos,
        machineId: Long,
    ): ComputerBlockEntity? {
        val viewer = viewers[player.uuid] ?: return null
        if (viewer.position != position || viewer.machineId != machineId) return null
        return viewer.target.current(player)?.takeIf { it.terminalMachineId == machineId }
    }

    @JvmStatic
    @SubscribeEvent
    fun afterServerTick(event: ServerTickEvent.Post) {
        val worldTick = event.server.tickCount.toLong()
        viewers.keys.toList().forEach { playerId ->
            val viewer = viewers[playerId] ?: return@forEach
            val player = event.server.playerList.getPlayer(playerId)
            val entity = player?.let(viewer.target::current)
            if (player == null || entity == null) {
                viewers.remove(playerId)
                return@forEach
            }
            val machineId = entity.terminalMachineId ?: return@forEach
            val includeResources = viewer.resourceSchedule.isDue(worldTick)
            val pending =
                polls.submit(playerId) {
                    val update =
                        if (machineId == viewer.machineId) {
                            entity.terminalChangesSinceAsync(viewer.revision).awaitServerResult()
                        } else {
                            entity.terminalFullStateAsync().awaitServerResult()?.let(TerminalUpdate::Full)
                        }
                    val resources =
                        if (includeResources) {
                            try {
                                viewer.target
                                    .current(player)
                                    ?.resourceSnapshotAsync()
                                    ?.awaitServerResult()
                            } catch (_: Exception) {
                                null
                            }
                        } else {
                            null
                        }
                    PollResult(update, resources)
                } ?: return@forEach
            if (includeResources) viewer.resourceSchedule.submitted(worldTick)
            // Round-robin when the shared limit is full.
            if (viewers[playerId] === viewer) {
                viewers.remove(playerId)
                viewers[playerId] = viewer
            }
            pending.whenComplete { result, failure ->
                if (failure != null || viewers[playerId] !== viewer || result == null) return@whenComplete
                val currentMachine = viewer.target.current(player)?.terminalMachineId ?: return@whenComplete
                if (currentMachine != machineId) return@whenComplete
                publish(player, viewer.position, viewer, currentMachine, result.update)
                if (includeResources) {
                    PacketDistributor.sendToPlayer(
                        player,
                        TerminalResourcePayload(viewer.position, currentMachine, viewer.resourceWindow.accept(result.resources)),
                    )
                }
            }
        }
    }

    @JvmStatic
    @SubscribeEvent
    fun onServerStopping(
        @Suppress("UNUSED_PARAMETER") event: ServerStoppingEvent,
    ) {
        viewers.clear()
        pendingOpens.clear()
    }

    private fun publish(
        player: ServerPlayer,
        position: BlockPos,
        viewer: Viewer,
        machineId: Long,
        update: TerminalUpdate?,
    ) {
        when (update) {
            is TerminalUpdate.Delta -> {
                if (update.baseRevision != viewer.revision || update.targetRevision <= viewer.revision) return
                viewer.revision = update.targetRevision
                PacketDistributor.sendToPlayer(player, TerminalDeltaPayload(position, machineId, update))
            }

            is TerminalUpdate.Full -> {
                if (update.state.revision < viewer.revision && machineId == viewer.machineId) return
                if (viewer.machineId != machineId) viewer.resourceWindow.reset()
                viewer.machineId = machineId
                viewer.revision = update.state.revision
                PacketDistributor.sendToPlayer(player, TerminalFullPayload(position, machineId, update.state, null))
            }

            is TerminalUpdate.Unchanged, null -> {
                return
            }
        }
    }

    private fun handleResync(
        payload: TerminalResyncPayload,
        context: IPayloadContext,
    ) {
        val player = context.player() as? ServerPlayer ?: return
        val viewer = viewers[player.uuid]
        when (terminalObservationAction(viewer?.position, payload.position)) {
            TerminalObservationAction.REOPEN -> {
                // Returning from the IDE after the drone has left the original block.
                val menu = player.containerMenu as? DroneMenu
                val target =
                    if (menu != null) {
                        menu.terminal?.takeIf { it.address == payload.position } ?: return
                    } else {
                        if (!TerminalTarget.withinReach(player, payload.position)) return
                        val entity = player.level().getBlockEntity(payload.position) as? ComputerBlockEntity ?: return
                        if (entity.cargoInventory() != null) return
                        TerminalTarget(entity)
                    }
                openObservation(player, target, openScreen = false)
                return
            }

            TerminalObservationAction.REJECT -> {
                return
            }

            TerminalObservationAction.RESYNC -> {
                Unit
            }
        }
        val activeViewer = checkNotNull(viewer)
        val entity = activeViewer.target.current(player) ?: return
        operations
            .submit(player.uuid) {
                val machineId = entity.terminalMachineId ?: return@submit null
                val update =
                    if (machineId == payload.machineId) {
                        entity.terminalChangesSinceAsync(payload.revision).awaitServerResult()
                    } else {
                        null
                    }
                machineId to (update ?: entity.terminalFullStateAsync().awaitServerResult()?.let(TerminalUpdate::Full))
            }?.whenComplete { result, failure ->
                if (failure != null || result == null || viewers[player.uuid] !== activeViewer) return@whenComplete
                if (activeViewer.target.current(player)?.terminalMachineId != result.first) return@whenComplete
                publish(player, activeViewer.position, activeViewer, result.first, result.second)
            }
    }

    private fun handleClose(
        payload: TerminalClosePayload,
        context: IPayloadContext,
    ) {
        val player = context.player() as? ServerPlayer ?: return
        pendingOpens.remove(player.uuid)
        val viewer = viewers[player.uuid] ?: return
        if (viewer.position == payload.position && viewer.machineId == payload.machineId) viewers.remove(player.uuid)
    }

    private fun handleKey(
        payload: TerminalKeyPayload,
        context: IPayloadContext,
    ) {
        withInputTarget(payload.position, payload.machineId, context) {
            it.submitTerminalKeyAsync(payload.key, payload.action, payload.modifiers).awaitServerResult()
        }
    }

    private fun handleText(
        payload: TerminalTextPayload,
        context: IPayloadContext,
    ) {
        withInputTarget(payload.position, payload.machineId, context) {
            it.submitTerminalTextAsync(payload.text).awaitServerResult()
        }
    }

    private fun withInputTarget(
        position: BlockPos,
        machineId: Long,
        context: IPayloadContext,
        input: suspend (ComputerBlockEntity) -> Unit,
    ) {
        val player = context.player() as? ServerPlayer ?: return
        val entity = viewedComputer(player, position, machineId) ?: return
        if (!TerminalInputAdmission.accept(
                player.uuid,
                (player.level() as? ServerLevel)?.server?.tickCount?.toLong() ?: return,
            )
        ) {
            return
        }
        operations.submit(player.uuid) { input(entity) }
    }

    private class Viewer(
        val target: TerminalTarget,
        var machineId: Long,
        var revision: Long,
    ) {
        val position get() = target.address
        val resourceSchedule = TerminalResourcePollSchedule()
        val resourceWindow = TerminalResourceGaugeWindow()
    }

    private data class PollResult(
        val update: TerminalUpdate?,
        val resources: ProgramResourceSnapshot?,
    )
}

internal enum class TerminalObservationAction {
    REOPEN,
    RESYNC,
    REJECT,
}

internal fun terminalObservationAction(
    viewerPosition: BlockPos?,
    requestedPosition: BlockPos,
): TerminalObservationAction =
    when (viewerPosition) {
        null -> TerminalObservationAction.REOPEN
        requestedPosition -> TerminalObservationAction.RESYNC
        else -> TerminalObservationAction.REJECT
    }
