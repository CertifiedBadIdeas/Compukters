/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.codec.StreamDecoder
import net.minecraft.network.codec.StreamEncoder
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.neoforged.neoforge.event.entity.player.PlayerEvent
import net.neoforged.neoforge.event.tick.ServerTickEvent
import net.neoforged.neoforge.network.PacketDistributor
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent
import net.neoforged.neoforge.network.registration.NetworkRegistry
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.EthernetCodec
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.compat.Identifier
import ru.lazyhat.compukters.minecraft.network.ComputerCableMessages
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import ru.lazyhat.compukters.minecraft.network.chunkKey

internal data class WireInput(
    val action: WireAction,
    val steps: Int = 0,
) : CustomPacketPayload {
    override fun type() = TYPE

    companion object {
        val TYPE = CustomPacketPayload.Type<WireInput>(Identifier.fromNamespaceAndPath("compukters", "wire_input"))
        val CODEC: StreamCodec<RegistryFriendlyByteBuf, WireInput> =
            StreamCodec.of(
                StreamEncoder { b, p ->
                    b.writeEnum(p.action)
                    if (p.action == WireAction.WHEEL) b.writeByte(p.steps)
                },
                StreamDecoder { b ->
                    val action = b.readEnum(WireAction::class.java)
                    WireInput(action, if (action == WireAction.WHEEL) b.readByte().toInt() else 0)
                },
            )
    }
}

internal data class WireSnapshot(
    val id: Long,
    val bytes: ByteArray = byteArrayOf(),
    val from: WireTarget? = null,
    val to: WireTarget? = null,
    val available: Int = 0,
    val extra: Int = 0,
    val color: Int = 0,
    val heldEnd: Long = 0L,
    val onFloor: Boolean = false,
    val automatic: Boolean = false,
    val plugged: Boolean = false,
) : CustomPacketPayload {
    override fun type() = TYPE

    companion object {
        const val GRIP = -2L
        const val TRAFFIC = -3L
        val TYPE = CustomPacketPayload.Type<WireSnapshot>(Identifier.fromNamespaceAndPath("compukters", "wire_snapshot"))

        private fun writeTarget(
            b: RegistryFriendlyByteBuf,
            t: WireTarget?,
        ) {
            b.writeBoolean(t != null)
            if (t == null) return
            b.writeDouble(t.point.x)
            b.writeDouble(t.point.y)
            b.writeDouble(t.point.z)
            val jack = t.jack
            b.writeBoolean(jack != null)
            if (jack != null) {
                b.writeLong(jack.block)
                b.writeByte(jack.socket)
                b.writeBoolean(jack.switch)
            }
        }

        private fun readTarget(b: RegistryFriendlyByteBuf): WireTarget? {
            if (!b.readBoolean()) return null
            return WireTarget(
                CablePoint(b.readDouble(), b.readDouble(), b.readDouble()),
                if (b.readBoolean()) EthernetJack(b.readLong(), b.readByte().toInt(), b.readBoolean()) else null,
            )
        }

        val CODEC: StreamCodec<RegistryFriendlyByteBuf, WireSnapshot> =
            StreamCodec.of(
                StreamEncoder { b, p ->
                    b.writeLong(p.id)
                    b.writeByteArray(p.bytes)
                    if (p.id == GRIP) {
                        b.writeLong(p.heldEnd)
                        b.writeBoolean(p.onFloor)
                    }
                    if (p.id == -1L) {
                        writeTarget(b, p.from)
                        writeTarget(b, p.to)
                        b.writeVarInt(p.available)
                        b.writeVarInt(p.extra)
                        b.writeVarInt(p.color)
                        b.writeBoolean(p.automatic)
                        b.writeBoolean(p.plugged)
                    }
                },
                StreamDecoder { b ->
                    val id = b.readLong()
                    val bytes = b.readByteArray(EthernetCodec.MAX_BYTES)
                    if (id == GRIP) {
                        WireSnapshot(id, heldEnd = b.readLong(), onFloor = b.readBoolean())
                    } else if (id == -1L) {
                        WireSnapshot(
                            id,
                            bytes,
                            readTarget(b),
                            readTarget(b),
                            b.readVarInt(),
                            b.readVarInt(),
                            b.readVarInt(),
                            automatic = b.readBoolean(),
                            plugged = b.readBoolean(),
                        )
                    } else {
                        WireSnapshot(id, bytes)
                    }
                },
            )
    }
}

internal object WireNetwork {
    fun register(event: RegisterPayloadHandlersEvent) {
        val registrar = event.registrar("1")
        registrar.playToServer(WireInput.TYPE, WireInput.CODEC) { payload, context ->
            val player = context.player() as? ServerPlayer ?: return@playToServer
            if (payload.action != WireAction.USE) WireInstall.act(player, payload.action, steps = payload.steps)
        }
        registrar.playToClient(WireSnapshot.TYPE, WireSnapshot.CODEC) { payload, _ -> WireClient.receive(payload) }
    }

    fun logout(event: PlayerEvent.PlayerLoggedOutEvent) {
        (event.entity as? ServerPlayer)?.let(WireInstall::logout)
    }

    fun tick(event: ServerTickEvent.Post) {
        for (player in event.server.playerList.players) {
            val level = player.level() as? ServerLevel ?: continue
            val s = WireInstall.session(player, level)
            val book = EthernetStorage.get(level)
            WireParking.tick(player, s, book)
            s.pending?.poll(player, s, book)
            WireInstall.walk(player, s, book)
            if (player.tickCount % 5 == 0 && WireTraffic.enabled(player) &&
                NetworkRegistry.hasChannel(player.connection, WireSnapshot.TYPE.id())
            ) {
                val data =
                    WireTraffic.encode(
                        s.installed.keys.asSequence().mapNotNull { id ->
                            ComputerCableMessages.traffic(level, id)?.let { id to it }
                        },
                    )
                if (data.isNotEmpty()) PacketDistributor.sendToPlayer(player, WireSnapshot(WireSnapshot.TRAFFIC, data))
            }
            val pos = player.chunkPosition()
            val key = chunkKey(pos.x, pos.z)
            // Signed line ID identifies the held end. The installed geometry remains authoritative.
            val heldEnd = s.grip?.let { (line, end) -> if (end) line.id else -line.id } ?: 0L
            val gripChanged = s.sentGrip != heldEnd || s.sentOnFloor != s.onFloor
            if (s.seen == book.revision && s.chunk == key && s.revision == s.sentRevision && !gripChanged) continue
            if (!NetworkRegistry.hasChannel(player.connection, WireSnapshot.TYPE.id())) continue

            fun send(packet: WireSnapshot) = PacketDistributor.sendToPlayer(player, packet)
            if (s.seen < 0) send(WireSnapshot(0))
            if (gripChanged) {
                send(WireSnapshot(WireSnapshot.GRIP, heldEnd = heldEnd, onFloor = s.onFloor))
                s.sentOnFloor = s.onFloor
                s.sentGrip = heldEnd
            }
            if (s.revision != s.sentRevision) {
                val draft = s.drawing
                val packet =
                    if (draft == null) {
                        WireSnapshot(-1, automatic = s.automatic)
                    } else {
                        val bytes =
                            if (draft.spans.isEmpty()) {
                                byteArrayOf()
                            } else {
                                val tip = if (!draft.measure && draft.mm == draft.stock.mm) draft.stock.inner else Termination.CUT
                                EthernetCodec.encode(draft.run(1, CableEnd(draft.current.point, tip), null))
                            }
                        WireSnapshot(
                            -1,
                            bytes,
                            draft.current,
                            draft.locked,
                            draft.stock.mm,
                            if (draft.whole) -1 else draft.extra,
                            if (draft.measure) 5 else draft.stock.color,
                            automatic = s.automatic,
                            plugged = draft.stock.inner == Termination.PLUG,
                        )
                    }
                send(packet)
                s.sentRevision = s.revision
            }
            if (s.seen == book.revision && s.chunk == key) continue
            val nearby = book.near(pos.x, pos.z, 3).filterNot { it === s.drawing?.parked }.associateBy { it.id }
            val sent = s.installed.toMutableMap()
            var budget = 256 * 1024
            for (id in s.installed.keys) {
                if (id !in nearby) {
                    send(WireSnapshot(id))
                    sent.remove(id)
                }
            }
            for ((id, run) in nearby) {
                if (sent[id] === run) continue
                val data = book.bytes(id)
                if (data.size > budget) break
                send(WireSnapshot(id, data))
                budget -= data.size
                sent[id] = run
            }
            s.installed = sent
            if (nearby.all { (id, line) -> sent[id] === line }) {
                s.chunk = key
                s.seen = book.revision
            }
        }
    }
}
