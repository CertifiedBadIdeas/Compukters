/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.admin

import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.codec.StreamDecoder
import net.minecraft.network.codec.StreamEncoder
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerPlayer
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent
import ru.lazyhat.compukters.core.LOGGER
import ru.lazyhat.compukters.core.MOD_ID
import ru.lazyhat.compukters.core.device.runtime.actor.VmCapacityGovernor
import ru.lazyhat.compukters.core.device.runtime.actor.VmCapacityGovernorConfig
import ru.lazyhat.compukters.impl.benchmark.hasGameMasterPermission
import ru.lazyhat.compukters.impl.compat.Identifier
import ru.lazyhat.compukters.impl.compat.compuktersServer
import ru.lazyhat.compukters.impl.computer.NeoForgeVmActorServices
import ru.lazyhat.compukters.impl.config.CompuktersServerConfig
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture

internal enum class AdminReply { OPEN, SAMPLE, APPLIED, CONFLICT, FAILED }

internal data class AdminRequest(
    val expectedMicros: Int,
    val newMicros: Int,
) : CustomPacketPayload {
    override fun type() = TYPE

    companion object {
        const val REFRESH = -1
        val TYPE = CustomPacketPayload.Type<AdminRequest>(Identifier.fromNamespaceAndPath(MOD_ID, "vm_admin_request"))
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, AdminRequest> =
            StreamCodec.of(
                StreamEncoder { buffer, request ->
                    buffer.writeInt(request.expectedMicros)
                    buffer.writeInt(request.newMicros)
                },
                StreamDecoder { AdminRequest(it.readInt(), it.readInt()) },
            )
    }
}

internal data class AdminSnapshot(
    val reply: AdminReply,
    val tick: Int,
    val mspt: Double,
    val actors: Int,
    val maximum: Int,
    val runnable: Int,
    val waiting: Int,
    val workers: Int,
    val micros: Int,
    val overrideMicros: Int,
    val instructions: Int,
    val fuel: Int,
    val estimate: Long,
    val retired: Long,
    val consumed: Long,
    val timeHits: Long,
    val fuelHits: Long,
) : CustomPacketPayload {
    override fun type() = TYPE

    companion object {
        val TYPE = CustomPacketPayload.Type<AdminSnapshot>(Identifier.fromNamespaceAndPath(MOD_ID, "vm_admin_snapshot"))
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, AdminSnapshot> =
            StreamCodec.of(
                StreamEncoder { b, value ->
                    b.writeEnum(value.reply)
                    b.writeInt(value.tick)
                    b.writeDouble(value.mspt)
                    b.writeInt(value.actors)
                    b.writeInt(value.maximum)
                    b.writeInt(value.runnable)
                    b.writeInt(value.waiting)
                    b.writeInt(value.workers)
                    b.writeInt(value.micros)
                    b.writeInt(value.overrideMicros)
                    b.writeInt(value.instructions)
                    b.writeInt(value.fuel)
                    b.writeLong(value.estimate)
                    b.writeLong(value.retired)
                    b.writeLong(value.consumed)
                    b.writeLong(value.timeHits)
                    b.writeLong(value.fuelHits)
                },
                StreamDecoder { b ->
                    AdminSnapshot(
                        b.readEnum(AdminReply::class.java),
                        b.readInt(),
                        b.readDouble(),
                        b.readInt(),
                        b.readInt(),
                        b.readInt(),
                        b.readInt(),
                        b.readInt(),
                        b.readInt(),
                        b.readInt(),
                        b.readInt(),
                        b.readInt(),
                        b.readLong(),
                        b.readLong(),
                        b.readLong(),
                        b.readLong(),
                        b.readLong(),
                    )
                },
            )
    }
}

/** Server-thread gate. Recheck access and the value the operator actually edited on each request. */
internal class AdminAccess {
    private var lastSample: Int? = null
    private var lastEdit: Int? = null

    fun admit(
        authorized: Boolean,
        tick: Int,
        request: AdminRequest,
        current: () -> Int,
    ): AdminReply? {
        if (!authorized) return null
        if (request.newMicros == AdminRequest.REFRESH) {
            if (lastSample?.let { tick - it < 5 } == true) return null
            lastSample = tick
            return AdminReply.SAMPLE
        }
        if (request.newMicros !in 0..VmCapacityGovernorConfig.MAX_WORKER_MICROS || lastEdit == tick) return null
        lastEdit = tick
        return if (request.expectedMicros == current()) AdminReply.APPLIED else AdminReply.CONFLICT
    }
}

internal object VmAdminNetwork {
    private val operators = WeakHashMap<ServerPlayer, AdminAccess>()
    private val saving = WeakHashMap<MinecraftServer, Boolean>()

    fun register(event: RegisterPayloadHandlersEvent) {
        val registrar = event.registrar("1")
        registrar.playToClient(AdminSnapshot.TYPE, AdminSnapshot.CODEC) { packet, _ -> VmAdminClient.receive(packet) }
        registrar.playToServer(AdminRequest.TYPE, AdminRequest.CODEC) { request, context ->
            val player = context.player() as? ServerPlayer ?: return@playToServer
            val access = operators[player] ?: return@playToServer
            val server = player.compuktersServer()
            val authorized = hasGameMasterPermission(player.createCommandSourceStack())
            if (!authorized) operators.remove(player)
            val reply =
                access.admit(authorized, server.tickCount, request) {
                    CompuktersServerConfig.capacityGovernorConfig().workerTimeBudgetMicros
                } ?: return@playToServer
            if (reply != AdminReply.APPLIED) {
                context.reply(snapshot(server, reply))
            } else if (saving.put(server, true) != null) {
                context.reply(snapshot(server, AdminReply.CONFLICT))
            } else {
                save(server, player, access, request.newMicros)
            }
        }
    }

    private fun save(
        server: MinecraftServer,
        player: ServerPlayer,
        access: AdminAccess,
        micros: Int,
    ) {
        val write =
            try {
                CompuktersServerConfig.saveWorkerTime(micros)
            } catch (error: Exception) {
                CompletableFuture.failedFuture(error)
            }
        write.whenCompleteAsync({ _, failure ->
            saving.remove(server)
            CompuktersServerConfig.refreshWorkerTime()
            val result =
                if (failure != null) {
                    LOGGER.warn(failure) { "Could not save VM worker time" }
                    AdminReply.FAILED
                } else if (CompuktersServerConfig.capacityGovernorConfig().workerTimeBudgetMicros != micros) {
                    AdminReply.CONFLICT
                } else {
                    if (NeoForgeVmActorServices.metrics(server) != null) {
                        NeoForgeVmActorServices.service(server).setWorkerTimeMicros(configuredMicros())
                    }
                    AdminReply.APPLIED
                }
            if (operators[player] === access && hasGameMasterPermission(player.createCommandSourceStack())) {
                PacketDistributor.sendToPlayer(player, snapshot(server, result))
            }
        }, server)
    }

    fun open(player: ServerPlayer): Int {
        if (!hasGameMasterPermission(player.createCommandSourceStack())) return 0
        operators[player] = AdminAccess()
        PacketDistributor.sendToPlayer(player, snapshot(player.compuktersServer(), AdminReply.OPEN))
        return 1
    }

    private fun configuredMicros(): Int {
        val governor = VmCapacityGovernor(CompuktersServerConfig.capacityGovernorConfig())
        return (governor.configuredTimeNanos / 1_000).toInt()
    }

    private fun snapshot(
        server: MinecraftServer,
        reply: AdminReply,
    ): AdminSnapshot {
        // Opening a dashboard on an idle server must not allocate a worker pool.
        val m = NeoForgeVmActorServices.metrics(server)
        val defaults = CompuktersServerConfig.capacityGovernorConfig()
        return AdminSnapshot(
            reply,
            server.tickCount,
            server.averageTickTimeNanos / 1_000_000.0,
            m?.nativeActors ?: 0,
            m?.nativeMaximumActors ?: CompuktersServerConfig.maximumActors(),
            m?.runnableComputersLastFrame ?: 0,
            m?.waitingComputersLastFrame ?: 0,
            m?.workerCount ?: CompuktersServerConfig.schedulerConfig().workerCount,
            m?.workerTimeMicros ?: configuredMicros(),
            defaults.workerTimeBudgetMicros,
            m?.instructionsPerComputer
                ?: minOf(CompuktersServerConfig.instructionsPerComputerPerTick(), defaults.nominalInstructionsPerComputerPerTick),
            m?.fuelPerComputer ?: defaults.fuelPerComputerPerTick,
            m?.calibratedInstructionCapacity ?: 0,
            m?.retiredInstructionsTotal ?: 0,
            m?.fuelConsumedTotal ?: 0,
            m?.workerTimeExhaustionsTotal ?: 0,
            m?.fuelExhaustionsTotal ?: 0,
        )
    }
}
