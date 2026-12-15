/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket
import net.minecraft.world.entity.HumanoidArm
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
    private var lastCutting = false
    private var caption: Component? = null
    private var world: Any? = null
    private var heldEnd = 0L

    fun register(bus: IEventBus) {
        bus.addListener(WireKeys::register)
        NeoForge.EVENT_BUS.addListener(::tick)
    }

    private fun clear() {
        heldEnd = 0L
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
        if (packet.id == WireSnapshot.GRIP) {
            val old = heldEnd
            heldEnd = packet.heldEnd
            lines[kotlin.math.abs(old)]?.let { meshes[it.id] = WireMesh.build(it, it.color) }
            lines[kotlin.math.abs(heldEnd)]?.let { meshes[it.id] = WireMesh.gripped(it, heldEnd) }
            return
        }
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
        } else if (packet.id > 0 && packet.id == kotlin.math.abs(heldEnd)) {
            meshes[packet.id] = WireMesh.gripped(run, heldEnd)
        } else {
            meshes[packet.id] = WireMesh.build(run, if (packet.id < 0) packet.color else run.color)
        }
        lastTarget = null
    }

    fun laying() = plan != null

    fun usingTool() = laying() || heldEnd != 0L

    fun targetsWire(hit: BlockHitResult): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (plan != null || heldEnd != 0L) return true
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
        val line = lines[kotlin.math.abs(heldEnd)]
        if (line != null) {
            val client = Minecraft.getInstance()
            val player = client.player ?: return out
            val left = (player.mainArm == HumanoidArm.LEFT) != !player.mainHandItem.isEmpty
            val forward = player.lookAngle
            val up = player.getUpVector(1f)
            val side = forward.cross(up).scale(if (left) -1.0 else 1.0)
            val shoulder =
                if (client.options.cameraType.isFirstPerson) {
                    camera.add(forward.scale(.72)).add(side.scale(.36)).subtract(up.scale(.24))
                } else {
                    player.eyePosition
                        .add(forward.scale(.34))
                        .add(side.scale(.35))
                        .add(.0, -.55, .0)
                }
            val axis = side.scale(.48).subtract(forward).subtract(up.scale(.5))
            add(WireMesh.inHand(if (heldEnd > 0) line.end else line.start, line.color, shoulder, axis))
        }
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
            if (client.screen != null || !pressed) continue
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
            val held = lines[kotlin.math.abs(heldEnd)]?.let { if (heldEnd > 0) it.end else it.start }
            val working = held?.kind ?: if (WireParts.finishing(stack)) WireParts.stock(player.offhandItem)?.outer else null
            caption =
                when {
                    working == Termination.STRIPPED -> {
                        Component.translatable("message.compukters.wire.stripped")
                    }

                    working == Termination.CUT || working == Termination.ROUGH -> {
                        Component.translatable("message.compukters.wire.stripper")
                    }

                    held != null && !stack.isEmpty -> {
                        Component.translatable("message.compukters.wire.ready")
                    }

                    held != null -> {
                        Component.translatable(
                            "message.compukters.wire.held",
                            WireKeys.bindings.getValue(WireAction.WIND).translatedKeyMessage,
                        )
                    }

                    WireParts.winding(stack) != null -> {
                        Component.translatable(
                            "message.compukters.wire.step",
                            WireKeys.bindings.getValue(WireAction.WIND).translatedKeyMessage,
                        )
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
        val cutting = WireParts.cutter(stack)
        if (lastTarget == target && lastCutting == cutting && caption != null) return
        lastCutting = cutting
        lastTarget = target
        tail = emptyList()
        val base = if (target != null && target.point.distance(from.point) > .015) WireGeometry.leg(from, target, lines.values) else null
        val used = ((fixed + (base?.metres ?: 0.0)) * 1000).roundToInt()
        val extra =
            when {
                state.to == null -> 0
                state.extra < 0 -> if (cutting) 0 else state.available - used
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
