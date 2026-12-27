/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.computer

import com.mojang.authlib.GameProfile
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Container
import net.minecraft.world.Containers
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.ServerItemCooldowns
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.level.GameType
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.bus.api.EventPriority
import net.neoforged.neoforge.common.CommonHooks
import net.neoforged.neoforge.common.NeoForge
import net.neoforged.neoforge.common.util.FakePlayer
import net.neoforged.neoforge.event.EventHooks
import net.neoforged.neoforge.event.level.BlockDropsEvent
import ru.lazyhat.compukters.core.drone.ArmClick
import ru.lazyhat.compukters.core.drone.ArmStatus
import ru.lazyhat.compukters.core.drone.CargoHost
import ru.lazyhat.compukters.core.drone.DropFilter
import ru.lazyhat.compukters.core.drone.MiningWork
import ru.lazyhat.compukters.minecraft.computer.ArmDriver
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.computer.ComputerHousingBlockEntity
import ru.lazyhat.compukters.minecraft.computer.DroneBlock
import ru.lazyhat.compukters.minecraft.computer.DroneEquipment
import java.util.UUID

// Keep vanilla cooldown handling, including shared groups and early cancellation.
private class ArmCooldowns(
    player: FakePlayer,
) : ServerItemCooldowns(player) {
    private val active = mutableSetOf<ArmCooldownKey>()
    val idle get() = active.isEmpty()

    override fun onCooldownStarted(
        key: ArmCooldownKey,
        ticks: Int,
    ) {
        active.add(key)
        super.onCooldownStarted(key, ticks)
    }

    override fun onCooldownEnded(key: ArmCooldownKey) {
        active.remove(key)
        super.onCooldownEnded(key)
    }
}

private class ArmPlayer(
    level: ServerLevel,
    profile: GameProfile,
) : FakePlayer(level, profile) {
    override fun createItemCooldowns() = ArmCooldowns(this)

    var capture: ((BlockDropsEvent) -> Unit)? = null

    companion object {
        init {
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, BlockDropsEvent::class.java) { event ->
                (event.breaker as? ArmPlayer)?.capture?.invoke(event)
            }
        }
    }
}

internal class NeoForgeArm(
    private val housing: () -> ComputerHousingBlockEntity,
) : ArmDriver {
    private val hand = InteractionHand.MAIN_HAND

    private val body get() = housing()
    private val id = body.computerId()
    private var cached: ArmPlayer? = null
    private var ticksLeft = 0

    override fun tick() {
        val player = cached ?: return
        val cooldowns = player.cooldowns as ArmCooldowns
        cooldowns.tick()
        if (ticksLeft > 0) ticksLeft--
        if (!body.blockState.getValue(DroneBlock.MANIPULATOR) || (ticksLeft == 0 && cooldowns.idle)) {
            cached = null
        }
    }

    private fun borrow(level: ServerLevel): ArmPlayer {
        val player = cached
        if (player != null && player.level() === level && player.isAlive) return player
        val uuid = UUID.nameUUIDFromBytes(("compukters:arm:" + id.highBits + ":" + id.lowBits).toByteArray())
        return ArmPlayer(level, GameProfile(uuid, "Drone-${id.hashCode().toUInt()}"))
    }

    override fun click(
        target: BlockPos,
        face: Direction,
        action: ArmClick,
    ): ArmStatus {
        val level = body.level as? ServerLevel ?: return ArmStatus.UNAVAILABLE
        val cargo = body.cargoInventory() ?: return ArmStatus.UNAVAILABLE
        val state = level.getBlockState(target)
        val index = action.slot - 1
        val stack = if (index < 0) ItemStack.EMPTY else cargo.getItem(index)
        if (action.pickup == null && state.isAir && (action.attack || stack.isEmpty)) return ArmStatus.NO_TARGET
        val placement = if (state.canBeReplaced()) target else target.relative(face)
        if (!action.attack && stack.item is BlockItem) {
            if (level.isOutsideBuildHeight(placement) || !level.worldBorder.isWithinBounds(placement)) return ArmStatus.OUT_OF_WORLD
            if (!level.hasChunkAt(placement)) return ArmStatus.UNLOADED
        }

        val player = borrow(level)
        if (player.gameMode.gameModeForPlayer != GameType.SURVIVAL) player.gameMode.changeGameModeForPlayer(GameType.SURVIVAL)
        if (player.gameMode.gameModeForPlayer != GameType.SURVIVAL) return ArmStatus.DENIED
        val origin = body.blockPos
        val direction =
            if (origin == target && action.pickup != null) {
                body.blockState.getValue(ComputerBlock.FACING)
            } else {
                Direction.entries.firstOrNull { origin.relative(it) == target } ?: return ArmStatus.NO_TARGET
            }
        player.setShiftKeyDown(action.sneaking)
        player.setPos(origin.x + 0.5, origin.y + 0.5 - player.eyeHeight, origin.z + 0.5)
        player.yRot = (if (direction.axis.isVertical) body.blockState.getValue(ComputerBlock.FACING) else direction).toYRot()
        player.xRot = -90f * direction.stepY
        if (!level.mayInteract(player, target) || !player.mayBuild()) return ArmStatus.DENIED
        if (!action.attack && stack.item is BlockItem && !level.mayInteract(player, placement)) return ArmStatus.DENIED

        val pickup = action.pickup
        if (pickup != null) {
            return withHand(level, cargo, player, -1) {
                val area = if (target == origin) AABB(origin).inflate(1.0) else AABB(target)
                val drops = level.getEntitiesOfClass(ItemEntity::class.java, area)
                for (drop in drops) {
                    val pos = drop.blockPosition()
                    if (!drop.isAlive || !pickup.filter.accepts(drop.item)) continue
                    if (!level.hasChunkAt(pos) || !level.worldBorder.isWithinBounds(pos) || !level.mayInteract(player, pos)) continue
                    val permission = EventHooks.fireItemPickupPre(drop, player).canPickup()
                    if (permission.isFalse || !drop.isAlive || body.isRemoved || body.cargoInventory() !== cargo) continue
                    if (!permission.isTrue && (drop.hasPickUpDelay() || (drop.target != null && drop.target != player.uuid))) continue
                    val original = drop.item.copy()
                    if (!pickup.filter.accepts(original)) continue
                    val moved = insertDrop(cargo, drop, original)
                    if (moved == 0) continue
                    pickup.count += moved
                    EventHooks.fireItemPickupPost(drop, player, original)
                }
                ArmStatus.SUCCESS
            }
        }

        val mining = action.mining
        if (mining != null) {
            // The arm is braced against the chassis, even when the drone is hovering.
            player.setOnGround(true)
            val job = Dig(level, target, face, player, action, stack.copy())
            val result = job.advance()
            if (result != null) {
                job.cancel()
                return result
            }
            mining.work = job
            return ArmStatus.SUCCESS
        }

        // Transfer ownership only for this synchronous server call. Never leave a stack in the fake player.
        return withHand(level, cargo, player, index) {
            if (action.attack) {
                val event = CommonHooks.onLeftClickBlock(player, target, face, ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK)
                if (event.isCanceled || event.useBlock.isFalse || event.useItem.isFalse ||
                    player.blockActionRestricted(level, target, GameType.SURVIVAL)
                ) {
                    return ArmStatus.DENIED
                }
                state.attack(level, target, player)
                if (level.getBlockState(target) == state && state.getDestroyProgress(player, level, target) >= 1f &&
                    !destroy(level, target, player, null)
                ) {
                    return ArmStatus.DENIED
                }
                return ArmStatus.SUCCESS
            }
            val result =
                if (state.isAir && stack.item !is BlockItem) {
                    player.gameMode.useItem(player, level, player.mainHandItem, hand)
                } else {
                    val hit = BlockHitResult(Vec3.atCenterOf(target).relative(face, 0.5), face, target, false)
                    player.gameMode.useItemOn(player, level, player.mainHandItem, hand, hit)
                }
            when {
                result.consumesAction() -> ArmStatus.SUCCESS
                result == InteractionResult.FAIL -> ArmStatus.DENIED
                else -> ArmStatus.NO_ACTION
            }
        }
    }

    // Capture only this break. Keep the final event until destruction returns so
    // a later cancellation cannot grant XP. Never sweep nearby players' orbs.
    private fun destroy(
        level: ServerLevel,
        target: BlockPos,
        player: ArmPlayer,
        drops: MutableList<ItemEntity>?,
    ): Boolean {
        val source = body
        val balance = requireNotNull(source.droneExperience)
        val state = level.getBlockState(target)
        var captured: BlockDropsEvent? = null
        var points = 0
        player.capture = { event ->
            if (event.level === level && event.pos == target && !event.isCanceled) {
                drops?.addAll(event.drops)
                if (captured == null && event.droppedExperience > 0 && !level.restoringBlockSnapshots && level.blockDropsEnabled()) {
                    captured = event
                    points = event.droppedExperience
                    event.droppedExperience = 0
                }
            }
        }
        val destroyed =
            try {
                player.gameMode.destroyBlock(target)
            } finally {
                player.capture = null
            }
        if (destroyed && captured?.isCanceled == false) {
            val excess =
                if (source !== body || source.isRemoved) {
                    points
                } else {
                    balance.deposit(mend(level, player.mainHandItem, points))
                }
            if (excess > 0) state.block.popExperience(level, target, excess)
        }
        return destroyed
    }

    // Same repair effect, modded tool ratio and proportional cost as ExperienceOrb.
    private fun mend(
        level: ServerLevel,
        tool: ItemStack,
        points: Int,
    ): Int {
        if (!tool.isDamaged || !EnchantmentHelper.has(tool, EnchantmentEffectComponents.REPAIR_WITH_XP)) return points
        val available = EnchantmentHelper.modifyDurabilityToRepairFromXp(level, tool, (points * tool.xpRepairRatio).toInt())
        if (available <= 0) return points
        val repaired = minOf(tool.damageValue, available)
        tool.damageValue -= repaired
        return points - (repaired.toLong() * points / available).toInt()
    }

    private inline fun <T> withHand(
        level: ServerLevel,
        cargo: Container,
        player: ArmPlayer,
        index: Int,
        block: () -> T,
    ): T {
        cached = null
        if (index >= 0) player.setItemInHand(hand, cargo.removeItemNoUpdate(index))
        try {
            return block()
        } finally {
            player.stopUsingItem()
            player.setShiftKeyDown(false)
            if (player.containerMenu !== player.inventoryMenu) player.closeContainer()
            val held = player.mainHandItem
            player.setItemInHand(hand, ItemStack.EMPTY)
            restore(level, cargo, held, index)
            for (slot in 0 until player.inventory.containerSize) {
                val extra = player.inventory.removeItemNoUpdate(slot)
                if (!extra.isEmpty) restore(level, cargo, extra, -1)
            }
            if (!body.isRemoved && player.isAlive && player.activeEffects.isEmpty() && player.inventory.isEmpty) {
                cached = player
                ticksLeft = 100
            }
        }
    }

    private inner class Dig(
        private val level: ServerLevel,
        private val target: BlockPos,
        private val face: Direction,
        private val player: ArmPlayer,
        private val action: ArmClick,
        private val tool: ItemStack,
    ) : MiningWork {
        private val source = body
        private val facing = source.blockState.getValue(ComputerBlock.FACING)
        private val state = level.getBlockState(target)
        private val targetEntity = if (state.hasBlockEntity()) level.getBlockEntity(target) else null
        private val index = action.slot - 1
        private var lastTick = Long.MIN_VALUE
        private var progress = 0f
        private var stage = -1

        // An identical replacement can own a completely different inventory.
        private fun sameTarget(): Boolean =
            level.getBlockState(target) == state && (!state.hasBlockEntity() || level.getBlockEntity(target) === targetEntity)

        override fun advance(): ArmStatus? {
            if (lastTick == level.gameTime) return null
            lastTick = level.gameTime
            if (source !== body || source.isRemoved || source.blockState.getValue(ComputerBlock.FACING) != facing) {
                return ArmStatus.INTERRUPTED
            }
            val cargo = source.cargoInventory() ?: return ArmStatus.UNAVAILABLE
            if (!DroneEquipment.hasManipulator(cargo)) return ArmStatus.UNAVAILABLE
            if (!level.hasChunkAt(target)) return ArmStatus.UNLOADED
            if (!sameTarget() || (index >= 0 && !ItemStack.matches(tool, cargo.getItem(index)))) {
                return ArmStatus.INTERRUPTED
            }
            if (!level.worldBorder.isWithinBounds(target) || !level.mayInteract(player, target) || !player.mayBuild() ||
                player.gameMode.gameModeForPlayer != GameType.SURVIVAL
            ) {
                return ArmStatus.DENIED
            }

            val drops = mutableListOf<ItemEntity>()
            val result =
                withHand(level, cargo, player, index) {
                    if (progress == 0f) {
                        val event =
                            CommonHooks.onLeftClickBlock(
                                player,
                                target,
                                face,
                                ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                            )
                        if (event.isCanceled || event.useBlock.isFalse || event.useItem.isFalse ||
                            player.blockActionRestricted(level, target, GameType.SURVIVAL)
                        ) {
                            return ArmStatus.DENIED
                        }
                        if (!sameTarget()) return ArmStatus.INTERRUPTED
                        state.attack(level, target, player)
                        if (!sameTarget()) return ArmStatus.INTERRUPTED
                    }
                    val delta = state.getDestroyProgress(player, level, target)
                    if (!(delta > 0f)) return ArmStatus.UNBREAKABLE
                    progress += delta
                    if (progress < 1f) {
                        val next = (progress * 10).toInt()
                        if (next != stage) level.destroyBlockProgress(player.id, target, next)
                        stage = next
                        return null
                    }
                    if (!sameTarget()) return ArmStatus.INTERRUPTED
                    destroy(level, target, player, drops)
                }
            if (!result) return ArmStatus.DENIED
            if (body === source && !source.isRemoved) {
                val filter = requireNotNull(action.mining).filter
                for (drop in drops) {
                    if (drop.isRemoved || !drop.isAddedToLevel || drop.level() !== level) continue
                    if (filter.accepts(drop.item)) insertDrop(cargo, drop, drop.item)
                }
            }
            return ArmStatus.SUCCESS
        }

        override fun cancel() {
            if (stage >= 0) level.destroyBlockProgress(player.id, target, -1)
            stage = -1
        }
    }

    private fun DropFilter.accepts(stack: ItemStack): Boolean {
        val item = BuiltInRegistries.ITEM.getKey(stack.item).toString()
        val holder = stack.item.builtInRegistryHolder()
        return accepts(item) { holder.tags().map { it.location().toString() }.iterator() }
    }

    private fun insertDrop(
        cargo: Container,
        drop: ItemEntity,
        original: ItemStack,
    ): Int {
        val remaining = original.copy()
        returnArmItems(cargo, remaining)
        val moved = original.count - remaining.count
        if (moved > 0) {
            drop.item = remaining
            if (remaining.isEmpty) drop.discard()
        }
        return moved
    }

    private fun restore(
        level: ServerLevel,
        cargo: Container,
        stack: ItemStack,
        index: Int,
    ) {
        if (!body.isRemoved && body.cargoInventory() === cargo) {
            returnArmItems(cargo, stack, index)
            if (index >= 0) cargo.setChanged()
        }
        val pos = body.blockPos
        if (!stack.isEmpty) Containers.dropItemStack(level, pos.x + 0.5, pos.y + 0.5, pos.z + 0.5, stack)
    }
}

/** Put the held item back first, then merge compatible stacks before using empty cargo slots. */
fun returnArmItems(
    cargo: Container,
    stack: ItemStack,
    preferred: Int = -1,
) {
    if (stack.isEmpty) return

    fun insert(slot: Int) {
        val stored = cargo.getItem(slot)
        if (!stored.isEmpty && !ItemStack.isSameItemSameComponents(stored, stack)) return
        val space = minOf(cargo.getMaxStackSize(stack), stack.maxStackSize) - stored.count
        if (space <= 0 || !cargo.canPlaceItem(slot, stack)) return
        val count = minOf(space, stack.count)
        cargo.setItem(slot, stack.copyWithCount(stored.count + count))
        stack.shrink(count)
    }

    if (preferred in 0 until CargoHost.SIZE) insert(preferred)
    for (empty in listOf(false, true)) {
        for (slot in 0 until CargoHost.SIZE) {
            if (stack.isEmpty) return
            if (cargo.getItem(slot).isEmpty == empty) insert(slot)
        }
    }
}
