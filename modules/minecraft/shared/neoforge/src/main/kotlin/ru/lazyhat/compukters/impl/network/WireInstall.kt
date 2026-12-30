/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.common.extensions.IEntityExtension
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.CableStock
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.network.ComputerCableMessages
import ru.lazyhat.compukters.minecraft.network.ComputerEthernetPanel
import ru.lazyhat.compukters.minecraft.network.EthernetPort
import ru.lazyhat.compukters.minecraft.network.EthernetBook
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import ru.lazyhat.compukters.minecraft.network.NetworkSwitchBlock
import ru.lazyhat.compukters.minecraft.network.releasePlug
import ru.lazyhat.compukters.minecraft.network.vec
import java.util.UUID
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry as Parts

internal enum class WireAction { USE, EXTRA, BACK, PARK, WIND, FLIP, FILL, MODE, DROP, WHEEL }

internal class Drawing(
    val start: WireTarget,
    val stock: CableStock,
    val measure: Boolean = false,
    source: ItemStack? = null,
    val startedInOffhand: Boolean = false,
    val parked: EthernetRun? = null,
    val spans: MutableList<CableSpan> = mutableListOf(),
    var extra: Int = 0,
) {
    // Creative inventory sync may rebuild the offhand stack. Match the original
    // components (including winding token), but always consume the live stack.
    private val expected = source?.copy()
    var source = source
        private set

    fun holding(player: ServerPlayer): Boolean {
        val live = player.offhandItem
        if (live.isEmpty || !ItemStack.matches(expected ?: return false, live)) return false
        source = live
        return true
    }

    var lastStep: Vec3? = null
    var locked: WireTarget? = null
    var whole = !stock.reel || (stock.outer == Termination.PLUG && stock.inner == Termination.PLUG)
    val current get() = spans.lastOrNull()?.let { WireTarget(it.points.last()) } ?: start
    var length = spans.sumOf { it.metres }
    val mm get() = (length * 1000).roundToInt()

    fun run(
        id: Long,
        end: CableEnd,
        tail: CableSpan?,
        park: Boolean = false,
    ): EthernetRun {
        val route = if (tail == null) spans.toList() else spans + tail
        val remaining = if (park) stock.mm - (route.sumOf { it.metres } * 1000).roundToInt() else 0
        return EthernetRun(
            id,
            CableEnd(start.point, stock.outer, start.jack),
            end,
            route,
            stock.color,
            remaining,
            park && stock.reel,
            parkedMm = remaining,
        )
    }
}

internal class Installer(
    val level: ServerLevel,
) {
    var pending: WirePlacement? = null
    var automatic = false
    var drawing: Drawing? = null
    val recoveries = mutableMapOf<Long, Long>()
    var lastGrip: Vec3? = null
    var onFloor = false
    var grip: Pair<EthernetRun, Boolean>? = null
        set(value) {
            if (value == null || value.first.id != field?.first?.id || value.second != field?.second) {
                lastGrip = null
                onFloor = false
            }
            field = value
        }
    var sentGrip = 0L
    var sentOnFloor = false

    var lastAction = Long.MIN_VALUE
    var revision = 0L
    var sentRevision = -1L
    var installed = mapOf<Long, EthernetRun>()
    var seen = -1L
    var chunk = Long.MIN_VALUE
}

internal fun ServerPlayer.hint(
    key: String,
    vararg args: Any,
) {
    sendSystemMessage(Component.translatable("message.compukters.wire.$key", *args), true)
}

internal object WireInstall {
    private val sessions = WeakHashMap<ServerPlayer, Installer>()
    private val reserves = intArrayOf(0, 50, 200, 1500)

    private const val SLACK_KEY = "compukters:cable_slack_mm"

    fun savedAllowance(player: ServerPlayer): Int =
        EthernetStorage
            .string((player as IEntityExtension).persistentData, SLACK_KEY)
            .toIntOrNull()
            ?.takeIf { it in 0..reserves.last() && it % 50 == 0 } ?: 0

    internal fun allowance(
        current: Int,
        steps: Int?,
    ): Int =
        if (steps == null) {
            reserves.firstOrNull { it > current } ?: 0
        } else {
            (current + 50 * steps.coerceIn(-30, 30)).coerceIn(0, reserves.last())
        }

    fun session(
        player: ServerPlayer,
        level: ServerLevel,
    ): Installer {
        val old = sessions[player]
        if (old != null && old.level === level) return old
        return Installer(level).also { session ->
            sessions[player] = session
            // Restore outstanding partial windings after reconnect, even with another slot selected.
            for (item in sequenceOf(player.offhandItem) + (0..35).asSequence().map(player.inventory::getItem)) {
                // Fresh drafts are transient. Only a saved winding can still be attached after login.
                WireParts.restoreLooseTip(item)
                val key = WireParts.winding(item) ?: continue
                val id = key.substringAfter('w').substringBefore('_').toLongOrNull() ?: continue
                val token = key.substringAfter('_').toLongOrNull() ?: continue
                session.recoveries[id] = token
            }
        }
    }

    fun clear(level: ServerLevel) {
        sessions.values.removeIf { it.level === level }
    }

    fun logout(player: ServerPlayer) {
        sessions.remove(player)?.pending?.cancel()
    }

    fun useTool(event: PlayerInteractEvent.RightClickItem) {
        val player = event.entity
        if (event.hand != InteractionHand.MAIN_HAND || player.isSpectator) return
        val tool = player.mainHandItem
        if (!WireParts.finishing(tool) && !WireParts.cutter(tool)) return
        val level = event.level
        if (level is ServerLevel) {
            val state = session(player as ServerPlayer, level)
            if (state.drawing == null && state.grip == null && WireParts.stock(player.offhandItem) == null &&
                !WireParts.cutter(tool)
            ) {
                return
            }
            if (!act(player, WireAction.USE)) return
        } else if (!WireClient.usingTool() && WireParts.stock(player.offhandItem) == null) {
            return
        }
        event.isCanceled = true
        event.cancellationResult = InteractionResult.CONSUME
    }

    fun click(event: PlayerInteractEvent.RightClickBlock) {
        val player = event.entity
        if (event.hand != InteractionHand.MAIN_HAND || player.isSpectator) return
        val level = event.level
        val stack = player.mainHandItem
        if (!WireParts.tool(stack) && !stack.isEmpty && stack.item !== Parts.SPOOL.get()) {
            if (!WireParts.cutter(stack)) return
            if (level !is ServerLevel && !WireClient.usingTool()) return
        }
        if (level is ServerLevel) {
            if (!act(player as ServerPlayer, WireAction.USE, event.hitVec)) return
        } else if (!WireParts.tool(stack) && !WireClient.targetsWire(event.hitVec)) {
            return
        }
        event.isCanceled = true
        event.cancellationResult = InteractionResult.CONSUME
    }

    fun isHeld(
        line: EthernetRun,
        except: Installer,
    ) = sessions.values.any { it !== except && it.grip?.first === line }

    fun isBeingLaid(line: EthernetRun) = sessions.values.any { it.drawing?.parked === line }

    private fun unoccupied(
        level: ServerLevel,
        jack: EthernetJack,
        except: Installer,
    ): Boolean =
        EthernetStorage.get(level).at(jack).let { it == null || it === except.drawing?.parked } &&
            sessions.values.none { it !== except && it.level === level && it.drawing?.start?.jack == jack && it.drawing?.measure == false }

    private fun socketError(
        session: Installer,
        from: EthernetJack?,
        to: EthernetJack,
    ): String? =
        when {
            from == to -> "same_port"
            !validJack(session.level, to) || !unoccupied(session.level, to, session) -> "busy"
            else -> null
        }

    fun act(
        player: ServerPlayer,
        action: WireAction,
        request: BlockHitResult? = null,
        steps: Int = 0,
    ): Boolean {
        val level = player.level() as? ServerLevel ?: return false
        if (!player.isAlive || player.isSpectator || !player.mayBuild()) return false
        val session = session(player, level)
        if (session.lastAction == level.gameTime) return false
        session.pending?.cancel()
        session.pending = null
        val hit = request ?: player.pick(5.0, 1f, false) as? BlockHitResult
        val valid =
            hit?.takeIf {
                it.type == HitResult.Type.BLOCK && level.hasChunkAt(it.blockPos) && level.mayInteract(player, it.blockPos) &&
                    player.eyePosition.distanceTo(it.location) <= player.blockInteractionRange() + .25
            }
        if (request != null && valid == null) return false
        val target = valid?.let { WireGeometry.target(level, it) }
        if (target?.jack?.switch == true) ComputerCableMessages.fabric(level)
        val book = EthernetStorage.get(level)
        WireParking.tick(player, session, book)
        val draft = session.drawing
        val binding = WireParts.winding(WireParts.windingSource(player))
        val canStart = draft == null && binding == null && session.grip == null
        val offhand =
            when {
                !canStart -> null
                action == WireAction.MODE -> WireParts.readyOffhand(player, true)
                action == WireAction.USE && target != null -> WireParts.readyOffhand(player, target.jack != null)
                else -> null
            }
        val stack = offhand ?: player.mainHandItem
        val stock = WireParts.stock(stack)
        val pos = player.chunkPosition()
        val nearby = book.near(pos.x, pos.z, 1)
        val reach =
            min(
                player.blockInteractionRange(),
                hit?.location?.distanceTo(player.eyePosition)?.plus(.12) ?: player.blockInteractionRange(),
            )
        val closest = WireGeometry.nearest(nearby, player.eyePosition, player.lookAngle, reach)
        if (action == WireAction.USE && stack.isEmpty && draft == null && closest == null && session.grip == null &&
            binding == null
        ) {
            return false
        }
        session.lastAction = level.gameTime

        fun fail(key: String): Boolean {
            player.hint(key)
            return true
        }
        if (action == WireAction.USE && canStart && WireParts.cutter(stack) && WireParts.stock(player.offhandItem, true) == null) {
            val cut = WireCut.aim(player, nearby)
            if (cut != null) {
                val line = cut.line
                if (isHeld(line, session) || isBeingLaid(line) || !book.loaded(level, line.id)) return fail("busy")
                val at = BlockPos.containing(cut.point)
                if (!level.worldBorder.isWithinBounds(at) || !level.mayInteract(player, at)) return fail("blocked")
                val (first, second) = cut.split(book.nextId, stack.`is`(ItemTags.SWORDS))
                book.put(first)
                book.put(second)
                player.hint("split", metres(first.mm), metres(second.mm))
                return true
            }
            if (!WireParts.finishing(stack)) return false
        }
        if (action == WireAction.MODE) {
            if (draft?.measure == true || (draft == null && stock == null)) return false
            session.automatic = !session.automatic
            draft?.lastStep = player.position()
            session.revision++
            return true
        }
        if (action == WireAction.DROP) {
            if (!stack.isEmpty && WireParts.winding(stack) == null) return false
            when {
                session.grip != null -> WireTension.drop(player, session, book)
                draft != null && !draft.measure -> WireParking.setDown(player, session, book, draft)
                binding != null -> WireParking.leaveRecovery(player, session, book)
                else -> return false
            }
            return true
        }
        if (action == WireAction.WIND && draft?.parked != null && draft.locked == null &&
            draft.spans.size == draft.parked.spans.size && draft.holding(player)
        ) {
            session.drawing = null
            session.chunk = Long.MIN_VALUE
            session.revision++
            WireRecovery.advance(player, session, book, null)
            return true
        }
        if (action == WireAction.WIND && draft == null) {
            WireRecovery.advance(player, session, book, session.grip ?: closest)
            return true
        }
        if (action == WireAction.BACK || action == WireAction.WIND) {
            if (draft == null) {
                WireTension.drop(player, session, book)
                return true
            }
            draft.lastStep = player.position()
            when {
                draft.locked != null -> {
                    draft.locked = null
                }

                draft.spans.size > (draft.parked?.spans?.size ?: 0) -> {
                    draft.length -= draft.spans.removeLast().metres
                }

                else -> {
                    if (draft.parked == null && !draft.measure) {
                        if (!draft.holding(player)) return fail("resume")
                        if (draft.startedInOffhand) {
                            WireParts.restoreLooseTip(player.offhandItem)
                        } else if (!WireParts.stow(player, player.offhandItem)) {
                            return fail("slots")
                        }
                    }
                    session.drawing = null
                    session.chunk = Long.MIN_VALUE
                }
            }
            session.revision++
            return true
        }
        if (draft == null && session.grip == null && action == WireAction.USE && WireParts.finishing(stack)) {
            val source = player.offhandItem
            val cable = WireParts.stock(source)
            if (cable != null) {
                val crimp = stack.item === Parts.CRIMPER.get()
                val next = cable.prepare(crimp) ?: return fail(toolHint(cable.outer))
                if (!prepareTools(player, crimp, false)) return true
                if (!WireParts.replace(player, source, next)) return fail("slots")
                prepareTools(player, crimp, true)
                return fail(toolHint(next.outer))
            }
        }
        if (action == WireAction.FLIP && draft == null && stock != null) {
            if (stock.reel) return fail("outer_only")
            if (!WireParts.replace(player, stack, stock.copy(outer = stock.inner, inner = stock.outer))) return fail("slots")
            return true
        }
        if (action == WireAction.FILL && draft == null) {
            WireRecovery.spool(player)
            return true
        }
        if (draft == null && binding != null) {
            if (!stack.isEmpty && WireParts.winding(stack) == null) return false
            val jack = target?.jack
            val line = jack?.let(book::at)
            if (action == WireAction.USE && line != null && binding == "w${line.id}_${line.winding}") {
                val end = line.end.jack == jack
                return interact(player, session, book, line to end, target, action, nearby)
            }
            if (action == WireAction.USE && WireRecovery.resume(player, session, book)) return fail("lay")
            return fail("bound")
        }
        if (draft == null &&
            (
                stack.isEmpty || WireParts.finishing(stack) ||
                    stack.item === Parts.TESTER.get() ||
                    stack.item === Parts.SPOOL.get()
            )
        ) {
            if (session.grip != null && stack.isEmpty && action == WireAction.USE && target?.jack == null) {
                WireTension.drop(player, session, book)
                return true
            }
            val otherJack = target?.jack?.let(book::at)
            val pick =
                if (stack.isEmpty && otherJack != null && otherJack === session.grip?.first) {
                    otherJack to (otherJack.end.jack == target.jack)
                } else {
                    session.grip ?: closest
                }
            if (pick == null) return false
            return interact(player, session, book, pick, target, action, nearby)
        }
        val tape = stack.item === Parts.TAPE.get()
        if (draft == null) {
            if (action != WireAction.USE || target == null) return false
            if (!tape && stock == null) return fail("group")
            if (!tape && target.jack != null) {
                if (stock?.outer != Termination.PLUG) return fail("plug")
                if (!unoccupied(level, target.jack, session)) return fail("busy")
            }
            if (!tape && player.isShiftKeyDown && target.jack == null) {
                val item = stock ?: return false
                val block = BlockPos.containing(target.point.vec())
                val here = nearby.filter { it.parked && BlockPos.containing(it.end.point.vec()) == block }
                if (here.any { it.reel } ||
                    if (item.reel) here.isNotEmpty() else here.size >= 4 || here.sumOf { it.parkedMm } + item.mm > 20000
                ) {
                    return fail("full")
                }
                val p = CablePoint(block.x + .5, block.y + .06 + here.size * .16, block.z + .5)
                val run =
                    EthernetRun(book.nextId, CableEnd(p, item.outer), CableEnd(p, item.inner), emptyList(), item.color, item.mm, item.reel)
                if (!WireParts.replace(player, stack, null)) return fail("group")
                book.put(run)
                return true
            }
            if (!tape && offhand == null && !WireParts.equip(player, stack)) return fail("offhand")
            if (stock?.reel == true) setReelTip(stack, null)
            session.drawing =
                Drawing(
                    target,
                    stock ?: CableStock(50000),
                    tape,
                    source = stack.takeUnless { tape },
                    startedInOffhand = offhand != null,
                    extra = if (tape) 0 else savedAllowance(player),
                )
            session.drawing?.lastStep = player.position()
            session.grip = null
            session.revision++
            return fail("lay")
        }
        val cutting = !draft.measure && action == WireAction.USE && WireParts.cutter(stack)
        val parked = draft.parked
        if (parked != null) {
            if (book[parked.id] !== parked) {
                session.drawing = null
                session.revision++
                return fail("busy")
            }
        }
        if (draft.measure) {
            if (!tape) return fail("resume")
        } else {
            if (!draft.holding(player)) return fail("resume")
            if (action == WireAction.USE && !cutting && !stack.isEmpty) return false
        }
        if (cutting && draft.locked == null && draft.spans.isNotEmpty() && target?.jack == null) {
            val laid = draft.run(parked?.id ?: book.nextId, CableEnd(draft.current.point, draft.stock.inner), null)
            val cut = WireCut.aim(player, listOf(laid))
            if (cut != null) {
                val at = BlockPos.containing(cut.point)
                if (!level.worldBorder.isWithinBounds(at) || !level.mayInteract(player, at)) return fail("blocked")
                val first = draft.start.jack
                if (first != null && (!validJack(level, first) || !unoccupied(level, first, session))) return fail("busy")
                val nextId = if (parked == null) book.nextId + 1 else book.nextId
                val (fixed, loose) = cut.split(nextId, stack.`is`(ItemTags.SWORDS))
                val left = draft.stock.mm - laid.mm
                val token = if (left > 0) UUID.randomUUID().mostSignificantBits else 0L
                val rest = if (left > 0) draft.stock.copy(mm = left, outer = loose.start.kind) else null
                val key = if (left > 0) "w${nextId}_$token" else null
                if (!WireParts.replace(player, draft.source, rest, binding = key)) return fail("slots")
                if (parked != null) session.recoveries.remove(parked.id)
                session.drawing = null
                session.revision++
                session.chunk = Long.MIN_VALUE
                book.put(fixed)
                if (left > 0) {
                    // The reel stays at the last mark. Alt winds back towards the new cut.
                    book.put(loose.reversed().copy(winding = token))
                    session.recoveries[nextId] = token
                } else {
                    book.put(loose)
                    if (draft.stock.reel) give(player, ItemStack(Parts.SPOOL.get()))
                }
                player.hint("split", metres(fixed.mm), metres(loose.mm + left))
                return true
            }
        }
        if (action == WireAction.EXTRA || action == WireAction.WHEEL) {
            if (draft.measure || !WireParts.cutter(stack)) return false
            val selected = allowance(draft.extra, if (action == WireAction.WHEEL) steps else null)
            if (selected == draft.extra) return true
            draft.whole = false
            draft.extra = selected
            session.revision++
            (player as IEntityExtension).persistentData.putString(SLACK_KEY, draft.extra.toString())
            player.hint("extra", metres(draft.extra))
            return true
        }
        if (action == WireAction.FILL) {
            draft.whole = true
            draft.extra = 0
            session.revision++
            return fail("whole")
        }
        val dest = draft.locked ?: target ?: if (cutting && draft.spans.isNotEmpty()) draft.current else return fail("floor")
        if (dest.point.vec().distanceTo(player.eyePosition) > player.blockInteractionRange() + .3) return fail("closer")
        val endJack = dest.jack
        if (!tape && endJack != null) {
            socketError(session, draft.start.jack, endJack)?.let { return fail(it) }
        }
        val from = draft.current
        val last = dest.point.distance(from.point) < .015
        val obstacles = if (parked == null) nearby else nearby.filterNot { it === parked }
        val route = if (last) null else WireGeometry.Route(from, dest, obstacles, level, draft.spans)
        val connect = !draft.measure && !cutting && endJack != null && draft.stock.inner == Termination.PLUG
        val segment = if (connect) null else route?.measured
        if (!connect && !last && segment == null) return fail("blocked")
        val total = draft.length + (segment?.metres ?: 0.0)
        val base = (total * 1000).roundToInt()
        if (base > draft.stock.mm) return fail("short")
        if (action == WireAction.USE && draft.locked == null && !cutting && !connect && !player.isShiftKeyDown) {
            if (last) return true
            if (endJack != null) {
                draft.locked = dest
                if (draft.measure) player.hint("measure", metres(base)) else player.hint("port_selected")
            } else {
                if (segment == null || !mayPlace(level, player, segment) || draft.spans.size >= 255 ||
                    draft.spans.sumOf { it.points.size } + segment.points.size > 3800
                ) {
                    return fail("blocked")
                }
                draft.spans += segment
                draft.length = total
                draft.lastStep = player.position()
                player.hint("fixed", metres(base), metres(draft.stock.mm - base))
            }
            session.revision++
            return true
        }
        if (action != WireAction.USE && action != WireAction.PARK) return false
        if (tape) {
            player.hint("measure", metres(base))
            session.drawing = null
            session.revision++
            return true
        }
        if (!connect && base < 100) return fail("short")
        val park = action == WireAction.PARK
        if (park) {
            if (endJack != null || base == draft.stock.mm) return fail("floor")
            val block = BlockPos.containing(dest.point.vec())
            if (nearby.any { it !== parked && it.parked && BlockPos.containing(it.end.point.vec()) == block }) return fail("full")
        }
        val required =
            when {
                park -> base
                connect || (draft.whole && !cutting) -> draft.stock.mm
                cutting -> base + WireGeometry.cutAllowance(dest, draft.extra, player.isShiftKeyDown)
                else -> base
            }
        if (required > draft.stock.mm) return fail("short")

        fun commit(tail: CableSpan?): Boolean {
            if (!draft.holding(player)) return fail("resume")
            if (endJack != null) socketError(session, draft.start.jack, endJack)?.let { return fail(it) }
            if ((1000 * (draft.length + (tail?.metres ?: 0.0))).roundToInt() != required) return fail("slack")
            if (tail != null && !mayPlace(level, player, tail)) return fail("blocked")
            val (wire, rest) = draft.stock.cut(required, stack.`is`(ItemTags.SWORDS))
            if (rest != null && !park && !cutting) return fail("cutters")
            val first = draft.start.jack
            if (first != null && (!validJack(level, first) || !unoccupied(level, first, session))) return fail("busy")
            val second = if (park) draft.stock.inner else wire.inner
            val end = CableEnd(tail?.points?.last() ?: from.point, second, endJack.takeIf { second == Termination.PLUG })
            if (draft.spans.sumOf { it.points.size } + (tail?.points?.size ?: 0) > 4096) return fail("blocked")
            var run = draft.run(parked?.id ?: book.nextId, end, tail, park)
            if (endJack != null && second != Termination.PLUG) run = releasePlug(run, endJack)
            if (!WireParts.replace(player, draft.source, if (park) null else rest, stow = true)) return fail("slots")
            if (parked != null) session.recoveries.remove(parked.id)
            if (!park && rest == null && draft.stock.reel) give(player, ItemStack(Parts.SPOOL.get()))
            book.put(run)
            session.drawing = null
            session.revision++
            if (!park && second != Termination.PLUG) {
                session.grip = run to true
                if (endJack != null) {
                    WireTension.selectMeasuredEnd(player, session, run)
                }
            }
            player.hint(
                when {
                    session.onFloor -> "cut_floor"
                    second == Termination.PLUG -> "done"
                    else -> "cut"
                },
                metres(required),
            )
            return true
        }
        if (!connect && required == base) return commit(segment)
        if (route == null) return fail("slack")
        val length = required / 1000.0 - draft.length
        if (route.tooShort(length)) return fail("short")
        return WirePlacement.start(player, session, book, dest, route, length, ::commit)
    }

    /** At most one floor sample per step. No client path packets or retroactive routing. */
    fun walk(
        player: ServerPlayer,
        session: Installer,
        book: EthernetBook,
    ) {
        val draft = session.drawing ?: return
        if (session.pending != null || !session.automatic || draft.measure || draft.locked != null ||
            !player.isAlive || player.isSpectator ||
            !player.mayBuild() || player.isShiftKeyDown || session.lastAction == session.level.gameTime
        ) {
            return
        }
        val feet = player.position()
        val previous = draft.lastStep
        if (previous == null) {
            draft.lastStep = feet
            return
        }
        if (feet.distanceToSqr(previous) < .75 * .75 && abs(feet.y - previous.y) < .1) return
        // A jump can cross the sampling threshold before the player lands.
        val target = WireParking.ground(player) ?: return
        draft.lastStep = feet
        if (WireParts.cutter(player.mainHandItem) || WireParts.finishing(player.mainHandItem)) return
        val original = draft.parked
        if (!draft.holding(player) || (original != null && book[original.id] !== original)) return
        val from = draft.current
        if (from.point.distance(target.point) < .1) return
        val pos = player.chunkPosition()
        val segment =
            WireGeometry
                .Route(
                    from,
                    target,
                    book.near(pos.x, pos.z, 1).filterNot { it === original },
                    session.level,
                    draft.spans,
                ).minimum
        val blocked =
            segment == null || !mayPlace(session.level, player, segment) ||
                draft.spans.size >= 255 || draft.spans.sumOf { it.points.size } + segment.points.size > 3800
        if (blocked || ((draft.length + segment.metres) * 1000).roundToInt() >= draft.stock.mm) {
            player.hint(if (blocked) "blocked" else "short")
            return
        }
        draft.spans += segment
        draft.length += segment.metres
        session.revision++
    }

    fun validJack(
        level: ServerLevel,
        jack: EthernetJack,
    ): Boolean {
        val pos = BlockPos.of(jack.block)
        if (!level.hasChunkAt(pos)) return false
        val block = level.getBlockState(pos).block
        if (jack.switch) return block is NetworkSwitchBlock
        if (block is ComputerBlock) return jack.socket in EthernetPort.COMPUTER.indices
        return (level.getBlockEntity(pos) as? ComputerEthernetPanel)?.ethernetCentre(jack.socket) != null
    }

    private fun mayPlace(
        level: ServerLevel,
        player: ServerPlayer,
        span: CableSpan,
    ): Boolean {
        for ((a, b) in span.points.zipWithNext()) {
            val count = ceil(a.distance(b) * 16).toInt().coerceAtLeast(1)
            for (i in 0..count) {
                val pos = BlockPos.containing(a.toward(b, i.toDouble() / count).vec())
                if (!level.hasChunkAt(pos) || !level.mayInteract(player, pos) || !level.worldBorder.isWithinBounds(pos)) return false
            }
        }
        return true
    }

    fun give(
        player: ServerPlayer,
        stack: ItemStack,
    ) {
        if (!player.inventory.add(stack)) player.drop(stack, false)
    }

    private fun find(
        player: ServerPlayer,
        item: Item,
    ) = (0..35).map(player.inventory::getItem).firstOrNull { it.item === item }

    private fun toolHint(kind: Termination) =
        when (kind) {
            Termination.PLUG -> "ready"
            Termination.STRIPPED -> "stripped"
            else -> "stripper"
        }

    private fun prepareTools(
        player: ServerPlayer,
        crimp: Boolean,
        consume: Boolean,
    ): Boolean {
        if (player.mainHandItem.item !== (if (crimp) Parts.CRIMPER.get() else Parts.STRIPPER.get())) {
            player.hint(if (crimp) "crimper" else "stripper")
            return false
        }
        if (crimp) {
            val cap = find(player, Parts.CONNECTOR.get()) ?: player.offhandItem.takeIf { it.item === Parts.CONNECTOR.get() }
            if (cap == null) {
                player.hint("connector")
                return false
            }
            if (consume) cap.shrink(1)
        }
        return true
    }

    private fun interact(
        player: ServerPlayer,
        s: Installer,
        book: EthernetBook,
        pick: Pair<EthernetRun, Boolean>,
        target: WireTarget?,
        action: WireAction,
        nearby: Collection<EthernetRun>,
    ): Boolean {
        val stack = player.mainHandItem
        val original = pick.first
        val run = if (pick.second) original else original.reversed()
        val end = run.end

        fun fail(key: String): Boolean {
            player.hint(key)
            return true
        }
        if ((s.grip != pick && end.point.vec().distanceTo(player.eyePosition) > player.blockInteractionRange() + .35) ||
            !s.level.mayInteract(player, BlockPos.containing(end.point.vec()))
        ) {
            return fail("closer")
        }

        fun store(value: EthernetRun) {
            book.put(if (pick.second) value else value.reversed())
        }
        if (stack.item === Parts.TESTER.get()) {
            player.hint("status", metres(run.mm), run.start.kind.name, end.kind.name)
            return true
        }
        if (isHeld(original, s)) return fail("busy")
        val sameLine = original.winding != 0L && WireParts.winding(WireParts.windingSource(player)) == "w${original.id}_${original.winding}"
        if (stack.isEmpty && !player.offhandItem.isEmpty && !sameLine && original.spans.isNotEmpty()) return fail("offhand")
        if (end.jack != null && (stack.isEmpty || sameLine) && action == WireAction.USE) {
            val released = releasePlug(run, end.jack!!)
            val placed = if (pick.second) released else released.reversed()
            book.put(placed)
            if (stack.isEmpty && !placed.parked && placed.winding == 0L) {
                s.grip = placed to (s.grip?.second ?: pick.second)
                if (run.start.jack?.block == end.jack?.block && run.spans.size == 1) {
                    WireTension.selectMeasuredEnd(player, s, released)
                }
            } else {
                s.grip = null
            }
            return fail("unplug")
        }
        if (original.winding != 0L) return fail("resume")
        if (original.spans.isEmpty()) {
            if (!stack.isEmpty && stack.item !== Parts.SPOOL.get()) return false
            val onto = stack.item === Parts.SPOOL.get() && !original.reel
            if (!stack.isEmpty && !onto) return false
            if (!onto && !original.stock().fitsInventory) return fail("limit")
            if (!WireParts.replace(
                    player,
                    stack.takeIf { onto },
                    original.stock().copy(reel = original.reel || onto),
                    onto,
                )
            ) {
                return fail("slots")
            }
            book.remove(original.id)
            return true
        }
        if (original.parked) {
            if (!pick.second) return fail("closer")
            if (!stack.isEmpty) return false
            if (isBeingLaid(original)) return fail("busy")
            WireRecovery.advance(player, s, book, pick)
            if (!WireRecovery.resume(player, s, book)) return true
            return fail("lay")
        }
        val heldPlug = s.grip != null && end.kind == Termination.PLUG
        if (action == WireAction.USE && WireParts.finishing(stack) && !heldPlug) {
            val crimp = stack.item === Parts.CRIMPER.get()
            val next = CableStock(1, end.kind).prepare(crimp) ?: return fail(toolHint(end.kind))
            if (!prepareTools(player, crimp, true)) return true
            store(run.copy(end = end.copy(kind = next.outer)))
            s.grip = requireNotNull(book[run.id]) to pick.second
            return fail(toolHint(next.outer))
        }
        if (!stack.isEmpty && !heldPlug) return false
        if (end.kind != Termination.PLUG) {
            s.grip = pick
            return fail("plug")
        }
        val jack = target?.jack
        if (s.grip == null || jack == null) {
            s.grip = pick
            return fail("select")
        }
        socketError(s, run.start.jack, jack)?.let { return fail(it) }
        val prefix = run.spans.dropLast(1)
        val start = if (prefix.isEmpty()) WireTarget(run.start.point, run.start.jack) else WireTarget(prefix.last().points.last())
        val obstacles = nearby.filterNot { it.id == run.id }
        val route = WireGeometry.Route(start, target, obstacles, s.level, prefix)
        val length = run.mm / 1000.0 - prefix.sumOf { it.metres }
        if (route.tooShort(length)) return fail("short")

        fun commit(span: CableSpan): Boolean {
            if (book[original.id] !== original || isHeld(original, s)) return fail("busy")
            socketError(s, run.start.jack, jack)?.let { return fail(it) }
            if (!mayPlace(s.level, player, span)) return fail("blocked")
            if (prefix.sumOf { it.points.size } + span.points.size > 4096) return fail("blocked")
            val joined = run.copy(end = CableEnd(target.point, Termination.PLUG, jack), spans = prefix + span, coilMm = 0)
            if (joined.mm != run.mm) return fail("short")
            store(joined)
            s.grip = null
            player.hint("done", metres(run.mm))
            return true
        }
        return WirePlacement.start(player, s, book, target, route, length, ::commit)
    }
}
