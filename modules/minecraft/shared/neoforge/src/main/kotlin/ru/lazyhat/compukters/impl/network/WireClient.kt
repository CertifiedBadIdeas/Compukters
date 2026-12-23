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
import net.neoforged.neoforge.client.event.InputEvent
import net.neoforged.neoforge.common.NeoForge
import ru.lazyhat.compukters.core.network.EthernetCodec
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.PortTraffic
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.peripheral.ConfiguratorOutlineMesh.Vertex
import ru.lazyhat.compukters.minecraft.network.vec
import kotlin.math.roundToInt
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry as Parts

/** One physical press is either a preset tap or a scroll gesture, including OS key repeats. */
internal class WireAllowanceInput {
    private var held = false
    private var scrolled = false
    private var wheel = 0.0

    fun scroll(delta: Double) {
        scrolled = true
        wheel = (wheel + delta).coerceIn(-30.0, 30.0)
    }

    fun reset() {
        held = false
        scrolled = false
        wheel = .0
    }

    fun poll(
        down: Boolean,
        enabled: Boolean,
        consumeClick: () -> Boolean,
    ): WireInput? {
        // Drain repeats even when the tool is put away. Otherwise queued clicks
        // become fresh taps on successive ticks after release.
        while (consumeClick()) held = true
        if (!enabled) {
            reset()
            return null
        }
        val steps = wheel.toInt()
        wheel -= steps
        val tap = !down && held && !scrolled
        if (!down) reset()
        return when {
            steps != 0 -> WireInput(WireAction.WHEEL, steps)
            tap -> WireInput(WireAction.EXTRA)
            else -> null
        }
    }
}

internal object WireClient {
    private val lines = linkedMapOf<Long, EthernetRun>()
    private var traffic = emptyMap<Long, PortTraffic>()
    private var pulses = emptyList<List<Vertex>>()
    private var sampled = 0

    private val installed = WireBatches()
    private var draft = emptyList<Vertex>()
    private var gripped = emptyList<Vertex>()

    fun batches() = installed.snapshot()

    private var plan: WireSnapshot? = null
    private var fixedRun: EthernetRun? = null
    private var startPlug: WireMesh.StartPlug? = null
    private var fixed = 0.0
    private var tail: WireMesh.Preview? = null
    private var previewLength = 0.0
    private var instruction: Component? = null
    private val preview = WirePreview()
    private var activeRoute: WireGeometry.Route? = null

    private fun invalidatePreview() {
        preview.clear()
        activeRoute = null
        lastTarget = null
        caption = null
    }

    private var lastTarget: WireTarget? = null
    private var lastCutting = false
    private var lastAllowance = 0
    private var lastOuter: Termination? = null
    private var previewCut: Double? = null
    private var obstruction = emptyList<Vertex>()
    private var floorCut = emptyList<Vertex>()
    private var caption: Component? = null
    private var world: Any? = null
    private var heldEnd = 0L
    private var onFloor = false
    private var automatic = false

    fun register(bus: IEventBus) {
        bus.addListener(WireKeys::register)
        NeoForge.EVENT_BUS.addListener(::dropKey)
        NeoForge.EVENT_BUS.addListener(::scroll)
        NeoForge.EVENT_BUS.addListener(::tick)
    }

    private val allowanceInput = WireAllowanceInput()

    private fun canAdjust(client: Minecraft): Boolean {
        val player = client.player ?: return false
        return client.screen == null && plan?.from != null && plan?.color != 5 &&
            WireParts.cutter(player.mainHandItem) && WireParts.stock(player.offhandItem, true) != null
    }

    private fun scroll(event: InputEvent.MouseScrollingEvent) {
        if (event.scrollDeltaY == .0 || !WireKeys.bindings.getValue(WireAction.EXTRA).isDown || !canAdjust(Minecraft.getInstance())) return
        event.isCanceled = true
        allowanceInput.scroll(event.scrollDeltaY)
    }

    private fun clear() {
        allowanceInput.reset()
        heldEnd = 0L
        onFloor = false
        automatic = false
        traffic = emptyMap()
        pulses = emptyList()
        lines.clear()
        installed.clear()
        draft = emptyList()
        gripped = emptyList()
        plan = null
        fixedRun = null
        startPlug = null
        previewCut = null
        obstruction = emptyList()
        floorCut = emptyList()
        tail = null
        invalidatePreview()
        instruction = null
        fixed = 0.0
    }

    fun receive(packet: WireSnapshot) {
        val level = Minecraft.getInstance().level
        if (world !== level || packet.id == 0L) {
            clear()
            world = level
        }
        if (packet.id == 0L) return
        if (packet.id == WireSnapshot.TRAFFIC) {
            traffic = WireTraffic.decode(packet.bytes)
            sampled = Minecraft.getInstance().player?.tickCount ?: 0
            return
        }
        if (packet.id == WireSnapshot.GRIP) {
            val old = heldEnd
            heldEnd = packet.heldEnd
            onFloor = packet.onFloor
            caption = null
            instruction = null
            lines[kotlin.math.abs(old)]?.let(installed::put)
            gripped = emptyList()
            if (!onFloor) {
                lines[kotlin.math.abs(heldEnd)]?.let {
                    installed.remove(it.id)
                    gripped = WireMesh.gripped(it, heldEnd)
                }
            }
            return
        }
        val run = if (packet.bytes.isEmpty()) null else EthernetCodec.decode(packet.bytes)
        if (packet.id < 0) {
            automatic = packet.automatic
            plan = packet.takeIf { it.from != null }
            fixedRun = run
            startPlug = if (run == null) WireMesh.startPlug(packet.from, packet.color) else null
            fixed = run?.metres ?: 0.0
            previewLength = 0.0
            previewCut = null
            obstruction = emptyList()
            floorCut = emptyList()
            instruction = null
            tail = null
            caption = null
            draft = if (run == null) emptyList() else WireMesh.build(run, packet.color)
        } else {
            val held = !onFloor && packet.id == kotlin.math.abs(heldEnd)
            if (run == null) {
                lines.remove(packet.id)
                installed.remove(packet.id)
                if (held) gripped = emptyList()
            } else {
                lines[packet.id] = run
                if (held) {
                    installed.remove(packet.id)
                    gripped = WireMesh.gripped(run, heldEnd)
                } else {
                    installed.put(run)
                }
            }
        }
        invalidatePreview()
    }

    fun laying() = plan != null

    fun usingTool() = laying() || heldEnd != 0L || floorCut.isNotEmpty()

    fun targetsWire(hit: BlockHitResult): Boolean {
        val player = Minecraft.getInstance().player ?: return false
        if (usingTool() || WireParts.winding(player.offhandItem) != null) return true
        if (WireParts.readyOffhand(player, false) != null && WireGeometry.target(player.level(), hit) != null) return true
        return WireGeometry.nearest(
            lines.values,
            player.eyePosition,
            player.lookAngle,
            player.eyePosition.distanceTo(hit.location) + .18,
        ) != null ||
            (WireGeometry.target(player.level(), hit)?.jack != null && lines.isNotEmpty() && player.isShiftKeyDown)
    }

    fun labels(): List<Component> {
        val player = Minecraft.getInstance().player ?: return emptyList()
        val main = player.mainHandItem
        val mode =
            if (plan?.color != 5 && (plan != null || WireParts.stock(main) != null || WireParts.readyOffhand(player, true) != null)) {
                Component.translatable(
                    if (automatic) "message.compukters.wire.automatic" else "message.compukters.wire.manual",
                    WireKeys.bindings.getValue(WireAction.MODE).translatedKeyMessage,
                )
            } else {
                null
            }
        return listOfNotNull(caption, instruction ?: mode)
    }

    /** Consume the player's actual drop binding before vanilla tosses the selected stack. */
    private fun dropKey(
        @Suppress("UNUSED_PARAMETER") event: ClientTickEvent.Pre,
    ) {
        val client = Minecraft.getInstance()
        val player = client.player ?: return
        if (client.screen != null || player.isSpectator || !player.mayBuild()) return
        val stack = player.mainHandItem
        val attached = plan != null && plan?.color != 5
        if (WireParts.winding(WireParts.windingSource(player)) == null && heldEnd == 0L && !attached) return
        while (client.options.keySwapOffhand.consumeClick()) {
            // Keep the connected stock in its working hand until it is set down.
        }
        if (!stack.isEmpty && WireParts.winding(stack) == null) return
        if (client.options.keyDrop.consumeClick()) {
            while (client.options.keyDrop.consumeClick()) {
                // Extra repeats in this tick belong to the same cable gesture.
            }
            client.connection?.send(ServerboundCustomPayloadPacket(WireInput(WireAction.DROP)))
        }
    }

    fun frame(camera: Vec3): List<List<Vertex>> {
        if (lines.isEmpty() && draft.isEmpty() && tail == null && plan == null) return emptyList()
        val out = ArrayList<List<Vertex>>(pulses.size + 6)

        fun add(vertices: List<Vertex>) {
            if (vertices.isEmpty() || vertices.first().point.distanceToSqr(camera) > 128.0 * 128.0) return
            // Meshes are immutable once published. Keep only the batch references
            // and subtract the camera while streaming vertices to the GPU.
            out.add(vertices)
        }
        add(draft)
        add(gripped)
        pulses.forEach(::add)
        startPlug?.let { add(it.vertices) }
        var pending = tail
        add(floorCut)
        add(obstruction)
        val line = lines[kotlin.math.abs(heldEnd)]
        val client = Minecraft.getInstance()
        val player = client.player ?: return out
        if (line != null && !onFloor) {
            val hand = WireTension.hand(player, if (client.options.cameraType.isFirstPerson) camera else player.eyePosition)
            add(WireMesh.inHand(line, heldEnd > 0, WireTension.reach(line, heldEnd > 0, hand)))
        } else if (client.options.cameraType.isFirstPerson && !client.options.hideGui) {
            val stack = if (plan != null) player.offhandItem else WireParts.windingSource(player)
            val stock = WireParts.stock(stack, true)
            if (stock != null) {
                val state = plan
                val key = WireParts.winding(stack)
                val winding =
                    key
                        ?.substringAfter('w')
                        ?.substringBefore('_')
                        ?.toLongOrNull()
                        ?.let(lines::get)
                        ?.takeIf { key == "w${it.id}_${it.winding}" }
                val preview = pending?.feed?.takeIf { state != null && previewLength > 0 }
                val from = preview ?: state?.from?.point?.vec() ?: winding?.start?.point?.vec()
                if (from != null && state?.color != 5) {
                    val forward = player.lookAngle
                    val up = player.getUpVector(1f)
                    val left = (player.mainArm == HumanoidArm.LEFT) != (stack === player.offhandItem)
                    val side = forward.cross(up).scale(if (left) -1.0 else 1.0)
                    val spool = camera.add(forward.scale(.68)).add(side.scale(.57)).subtract(up.scale(.34))
                    val remaining = if (state == null) stock.mm / 1000.0 else remainingLength(state) - previewLength
                    val origin = from
                    val feed = if (preview == null) startPlug?.boot ?: origin else origin
                    val first = stock.outer.takeIf { state != null && fixedRun == null && startPlug == null && preview == null }
                    val last = if (state != null) stock.inner else winding?.start?.kind
                    val available = remaining - origin.distanceTo(feed)
                    val lead =
                        pending?.takeIf {
                            preview != null && previewCut == null && available > .0 &&
                                available < feed.distanceTo(spool) &&
                                (!lastCutting || it.toCut == .0) && it.floorPath.size >= 2
                        }
                    if (lead != null) pending = null
                    add(WireMesh.feed(feed, spool, stock.color, available, previewCut, first, last, lead))
                }
            }
        }
        pending?.let { add(it.vertices) }
        return out
    }

    private fun remainingLength(state: WireSnapshot) = if (fixedRun?.mm == state.available) .0 else state.available / 1000.0 - fixed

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
        val tester = WireTraffic.enabled(player)
        if (!tester || player.tickCount - sampled > 6) traffic = emptyMap()
        pulses =
            traffic.mapNotNull { (id, t) ->
                lines[id]?.let { WireMesh.traffic(it, player.tickCount, t.received > 0, t.sent > 0, t.dropped > 0 || t.queued > 0) }
            }
        for ((action, key)in WireKeys.bindings) {
            if (action == WireAction.EXTRA) {
                val input = allowanceInput.poll(key.isDown, canAdjust(client), key::consumeClick) ?: continue
                client.connection?.send(ServerboundCustomPayloadPacket(input))
                continue
            }
            val pressed = key.consumeClick()
            if (client.screen != null || !pressed) continue
            if (plan == null && WireParts.winding(player.offhandItem) == null && heldEnd == 0L &&
                !(action == WireAction.MODE && WireParts.readyOffhand(player, true) != null) &&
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
            obstruction = emptyList()
            floorCut = emptyList()
            if (tester && heldEnd == 0L) {
                val jack = (client.hitResult as? BlockHitResult)?.let { WireGeometry.target(player.level(), it)?.jack }
                val line =
                    if (jack == null) {
                        WireCut.aim(player, lines.values)?.line
                    } else {
                        lines.values.firstOrNull { it.start.jack == jack || it.end.jack == jack }
                    }
                if (line?.start?.jack != null && line.end.jack != null) {
                    val t = traffic[line.id]
                    val capacity = if (line.start.jack?.switch == true && line.end.jack?.switch == true) 40960 else 20480

                    fun rate(
                        arrow: String,
                        n: Int,
                        color: Int,
                    ) = Component.literal("$arrow $n (" + (n * 100.0 / capacity).roundToInt() + "%)").withStyle { it.withColor(color) }
                    caption =
                        Component.translatable(
                            "message.compukters.wire.traffic",
                            rate("→", t?.received ?: 0, 0x45fff2),
                            rate("←", t?.sent ?: 0, 0xffcb43),
                        )
                    instruction =
                        Component.translatable("message.compukters.wire.pressure", capacity / 1024, t?.queued ?: 0, t?.dropped ?: 0)
                    return
                }
            }
            if (heldEnd == 0L && WireParts.cutter(stack) && WireParts.stock(player.offhandItem, true) == null) {
                val cut = WireCut.aim(player, lines.values)
                if (cut != null) {
                    floorCut = WireMesh.cutRing(cut.point, cut.axis)
                    caption = Component.translatable("message.compukters.wire.split", metres(cut.firstMm), metres(cut.secondMm))
                    instruction = Component.translatable("message.compukters.wire.cut_here")
                    return
                }
            }
            instruction = null
            val stock = WireParts.stock(stack)
            val held = lines[kotlin.math.abs(heldEnd)]?.let { if (heldEnd > 0) it.end else it.start }
            val working =
                held?.kind ?: if (stack.isEmpty || WireParts.finishing(stack)) WireParts.stock(player.offhandItem)?.outer else null
            caption =
                when {
                    held != null && onFloor -> {
                        Component.translatable("message.compukters.wire.selected_floor")
                    }

                    working == Termination.STRIPPED -> {
                        Component.translatable("message.compukters.wire.stripped")
                    }

                    working == Termination.CUT || working == Termination.ROUGH -> {
                        Component.translatable("message.compukters.wire.stripper")
                    }

                    working == Termination.PLUG && (held == null || !stack.isEmpty) -> {
                        Component.translatable("message.compukters.wire.ready")
                    }

                    held != null -> {
                        Component.translatable(
                            "message.compukters.wire.held",
                            WireKeys.bindings.getValue(WireAction.WIND).translatedKeyMessage,
                        )
                    }

                    WireParts.winding(WireParts.windingSource(player)) != null -> {
                        Component.translatable(
                            "message.compukters.wire.step",
                            WireKeys.bindings.getValue(WireAction.WIND).translatedKeyMessage,
                        )
                    }

                    stock?.reel == true -> {
                        Component.literal(metres(stock.mm) + " · ").append(stock.endsLabel())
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
        val aimed = state.to ?: hit?.let { WireGeometry.target(player.level(), it) }
        val stock = if (state.color == 5) null else WireParts.stock(player.offhandItem, true)
        val cutting = WireParts.cutter(stack) && stock != null
        val outer = stock?.outer?.takeIf { fixedRun == null && from.jack == null }
        val walking =
            automatic && state.color != 5 && !cutting && !WireParts.finishing(stack) && !player.isShiftKeyDown && aimed?.jack == null
        val target = if (walking) WireParking.ground(player) else aimed
        val laid = fixedRun
        if (cutting && laid != null && state.to == null && aimed?.jack == null) {
            val cut = WireCut.aim(player, listOf(laid))
            if (cut != null) {
                invalidatePreview()
                tail = null
                previewLength = .0
                previewCut = null
                floorCut = WireMesh.cutRing(cut.point, cut.axis)
                caption =
                    Component.translatable("message.compukters.wire.split", metres(cut.firstMm), metres(state.available - cut.firstMm))
                instruction = Component.translatable("message.compukters.wire.cut_here")
                return
            }
        }
        val extra = if (cutting) WireGeometry.cutAllowance(target, state.extra, player.isShiftKeyDown) else 0
        val changed =
            floorCut.isNotEmpty() || lastTarget != target || lastCutting != cutting || lastOuter != outer || lastAllowance != extra
        lastAllowance = extra
        if (!changed && caption != null) {
            if (player.tickCount % 5 != 0 || preview.current) return
            invalidatePreview()
        }
        if (changed) invalidatePreview()
        obstruction = emptyList()
        floorCut = emptyList()
        lastCutting = cutting
        lastOuter = outer
        lastTarget = target
        tail = null
        previewLength = .0
        previewCut = null
        instruction = null
        val jack = target?.jack
        val same = jack != null && (jack == from.jack || jack == fixedRun?.start?.jack)
        val busy = jack != null && lines.values.any { it.start.jack == jack || it.end.jack == jack }
        if (same || busy) {
            caption = Component.translatable(if (same) "message.compukters.wire.same_port" else "message.compukters.wire.busy")
            return
        }
        val routePlan =
            activeRoute ?: target?.takeIf { it.point.distance(from.point) > .015 }?.let {
                WireGeometry.Route(from, it, lines.values, player.level(), laid?.spans.orEmpty()).also { route -> activeRoute = route }
            }
        val connecting = jack != null && state.color != 5 && !cutting && state.plugged
        val available = state.available / 1000.0 - fixed
        val short = connecting && routePlan?.tooShort(available) == true
        val fitStock = connecting && !short && routePlan != null
        val measured = if (fitStock) null else routePlan?.measured
        val used = if (fitStock) state.available else ((fixed + (measured?.metres ?: 0.0)) * 1000).roundToInt()
        val fitExtra = extra > 0 && measured != null && used + extra <= state.available
        if (routePlan != null && (fitStock || fitExtra)) {
            val length = if (fitStock) available else (used + extra) / 1000.0 - fixed
            if (!preview.ready(routePlan, length)) return
        }
        val base = if (fitStock) preview.result else measured
        val span = if (fitExtra) preview.result else base
        val error =
            when {
                short || used + extra > state.available -> "short"
                target != null && target.point.distance(from.point) > .015 && base == null -> "blocked"
                base != null && span == null -> if (routePlan?.obstruction != null) "blocked" else "slack"
                else -> null
            }
        if (error == "blocked") {
            obstruction = routePlan?.obstruction?.let { WireMesh.obstruction(it.vec()) }.orEmpty()
        }
        val canCut = cutting && error == null && used >= 100 && used + extra < state.available
        val remaining = remainingLength(state)
        if (base != null && remaining > .0 && used > state.available) {
            tail = WireMesh.shortPreview(base, state.color, from.jack, remaining, outer, stock?.inner)
            previewLength = remaining
        } else if (base != null && target != null && remaining > .0 && error == null) {
            val route = span ?: base
            val exhausted = jack == null && used + extra == state.available
            val inner = if (exhausted) stock?.inner else null
            val preview = WireMesh.preview(route, target, state.color, false, from.jack, canCut, connecting, outer, inner)
            tail = preview
            previewLength = if (connecting || exhausted) remaining else route.metres - preview.toCut
            if (canCut && jack == null) previewCut = preview.toCut
        } else if (canCut && extra == 0) {
            previewCut = .0
        }
        caption =
            when {
                error != null -> {
                    Component.translatable("message.compukters.wire.$error")
                }

                state.color == 5 -> {
                    Component.translatable("message.compukters.wire.measure", metres(used))
                }

                canCut -> {
                    instruction =
                        Component.translatable(
                            when {
                                jack == null -> "message.compukters.wire.cut_here"
                                extra == 0 -> "message.compukters.wire.cut_port"
                                else -> "message.compukters.wire.cut_extra"
                            },
                        )
                    Component.translatable(
                        "message.compukters.wire.lock",
                        metres(used + extra),
                        WireKeys.bindings.getValue(WireAction.EXTRA).translatedKeyMessage,
                        metres(extra),
                    )
                }

                connecting || (cutting && jack != null && state.plugged && used == state.available) -> {
                    Component.translatable("message.compukters.wire.connect_here")
                }

                jack != null -> {
                    Component.translatable("message.compukters.wire.plug")
                }

                else -> {
                    Component.translatable("message.compukters.wire.route", metres(used), metres(state.available - used))
                }
            }
    }
}
