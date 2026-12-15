/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.bus.api.IEventBus
import net.neoforged.neoforge.client.event.ClientTickEvent
import net.neoforged.neoforge.common.NeoForge
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.EthernetCodec
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.peripheral.ConfiguratorOutlineMesh.Vertex
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.roundToInt
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry as Parts

internal object WireClient {
    private val lines = linkedMapOf<Long, EthernetRun>()
    private val meshes = linkedMapOf<Long, List<Vertex>>()
    private var plan: WireSnapshot? = null
    private var fixed = 0.0
    private var tail = emptyList<Vertex>()
    private var lastTarget: WireTarget? = null
    private var caption: Component? = null
    private var world: Any? = null

    fun register(bus: IEventBus) {
        bus.addListener(WireKeys::register)
        NeoForge.EVENT_BUS.addListener(::tick)
    }

    private fun clear() {
        lines.clear()
        meshes.clear()
        plan = null
        tail = emptyList()
        lastTarget = null
        caption = null
        fixed = 0.0
    }

    fun receive(packet: WireSnapshot) {
        val level = Minecraft.getInstance().level
        if (world !== level || packet.id == 0L) {
            clear()
            world = level
        }
        if (packet.id == 0L) return
        val run = if (packet.bytes.isEmpty()) null else EthernetCodec.decode(packet.bytes)
        if (packet.id < 0) {
            plan = packet.takeIf { it.from != null }
            fixed = run?.metres ?: 0.0
            tail = emptyList()
            caption = null
        } else if (run != null) {
            lines[packet.id] = run
        } else {
            lines.remove(packet.id)
        }
        if (run == null) {
            meshes.remove(
                packet.id,
            )
        } else {
            meshes[packet.id] = WireMesh.build(run, if (packet.id < 0) packet.color else run.color)
        }
        lastTarget = null
    }

    fun targetsWire(hit: BlockHitResult): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (plan != null) return true
        return WireGeometry.nearest(
            lines.values,
            player.eyePosition,
            player.lookAngle,
            player.eyePosition.distanceTo(hit.location) + .18,
        ) != null ||
            (WireGeometry.target(player.level(), hit)?.jack != null && lines.isNotEmpty() && player.isShiftKeyDown)
    }

    fun labels(): List<Component> = listOfNotNull(caption)

    fun frame(camera: Vec3): List<Vertex> {
        if (meshes.isEmpty() && tail.isEmpty()) return emptyList()
        val out = ArrayList<Vertex>()

        fun add(vertices: List<Vertex>) {
            if (vertices.isEmpty() || vertices.first().point.distanceToSqr(camera) > 128.0 * 128.0) return
            for (v in vertices)out += v.copy(point = v.point.subtract(camera))
        }
        meshes.values.forEach(::add)
        add(tail)
        return out
    }

    private fun tick(
        @Suppress("UNUSED_PARAMETER")event: ClientTickEvent.Post,
    ) {
        val client = Minecraft.getInstance()
        if (client.level !== world) {
            clear()
            world = client.level
        }
        val player = client.player ?: return
        val stack = player.mainHandItem
        for ((action, key)in WireKeys.bindings) {
            val pressed = key.consumeClick()
            if (client.screen != null || (!pressed && !(action == WireAction.WIND && key.isDown))) continue
            if (plan == null &&
                !WireParts.tool(
                    stack,
                ) && stack.item !== Parts.SPOOL.get() && !(stack.isEmpty && lines.isNotEmpty())
            ) {
                continue
            }
            client.connection?.send(ServerboundCustomPayloadPacket(WireInput(action)))
        }
        val state = plan
        val from = state?.from
        if (state == null || from == null) {
            val stock = WireParts.stock(stack)
            caption =
                when {
                    WireParts.winding(stack) != null -> {
                        Component.translatable("message.compukters.wire.aim")
                    }

                    stock != null -> {
                        Component.translatable(
                            if (stock.outer == Termination.PLUG) "message.compukters.wire.stock" else "message.compukters.wire.prepare",
                            metres(stock.mm),
                            stock.endsLabel(),
                        )
                    }

                    stack.item === Parts.TAPE.get() -> {
                        Component.translatable("message.compukters.wire.tape")
                    }

                    else -> {
                        null
                    }
                }
            return
        }
        val hit = client.hitResult as? BlockHitResult
        val target = state.to ?: hit?.let { WireGeometry.target(player.level(), it) }
        if (lastTarget == target && caption != null) return
        lastTarget = target
        tail = emptyList()
        val base = if (target != null && target.point.distance(from.point) > .015) WireGeometry.leg(from, target, lines.values) else null
        val used = ((fixed + (base?.metres ?: 0.0)) * 1000).roundToInt()
        val extra =
            when {
                state.to == null -> 0
                state.extra < 0 -> state.available - used
                else -> state.extra
            }
        val span = base?.let { CableRouting.slack(it, extra / 1000.0) }
        val invalid = used + maxOf(0, extra) > state.available || (base != null && span == null)
        if (base != null) tail = WireMesh.span(span ?: base, state.color, invalid)
        caption =
            when {
                invalid -> {
                    Component.translatable("message.compukters.wire.slack")
                }

                state.to != null -> {
                    Component.translatable(
                        "message.compukters.wire.lock",
                        metres(used),
                        metres(extra),
                        metres(state.available - used - extra),
                    )
                }

                else -> {
                    Component.translatable("message.compukters.wire.route", metres(used), metres(state.available - used))
                }
            }
    }
}
