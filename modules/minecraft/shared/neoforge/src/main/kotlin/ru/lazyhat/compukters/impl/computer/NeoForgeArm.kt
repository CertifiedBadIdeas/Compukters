/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.computer

import com.mojang.authlib.GameProfile
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Container
import net.minecraft.world.Containers
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.ServerItemCooldowns
import net.minecraft.world.level.GameType
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.neoforged.neoforge.common.CommonHooks
import net.neoforged.neoforge.common.util.FakePlayer
import ru.lazyhat.compukters.core.drone.ArmClick
import ru.lazyhat.compukters.core.drone.ArmStatus
import ru.lazyhat.compukters.core.drone.CargoHost
import ru.lazyhat.compukters.minecraft.computer.ArmDriver
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.computer.ComputerHousingBlockEntity
import ru.lazyhat.compukters.minecraft.computer.DroneBlock
import java.util.UUID

// Keep vanilla cooldown handling, including shared groups and early cancellation.
private class ArmCooldowns(player: FakePlayer) : ServerItemCooldowns(player) {
    private val active = mutableSetOf<ArmCooldownKey>()
    val idle get() = active.isEmpty()

    override fun onCooldownStarted(key: ArmCooldownKey, ticks: Int) {
        active.add(key)
        super.onCooldownStarted(key, ticks)
    }

    override fun onCooldownEnded(key: ArmCooldownKey) {
        active.remove(key)
        super.onCooldownEnded(key)
    }
}

private class ArmPlayer(level: ServerLevel, profile: GameProfile) : FakePlayer(level, profile) {
    override fun createItemCooldowns() = ArmCooldowns(this)
}

internal class NeoForgeArm(
    private val housing: () -> ComputerHousingBlockEntity,
) : ArmDriver {
    private val hand = InteractionHand.MAIN_HAND

    private val body get() = housing()
    private val id = body.computerId()
    private var cached: FakePlayer? = null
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

    private fun borrow(level: ServerLevel): FakePlayer {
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
        if (state.isAir && (action.attack || stack.item !is BlockItem)) return ArmStatus.NO_TARGET
        val placement = if (state.canBeReplaced()) target else target.relative(face)
        if (!action.attack && stack.item is BlockItem) {
            if (level.isOutsideBuildHeight(placement) || !level.worldBorder.isWithinBounds(placement)) return ArmStatus.OUT_OF_WORLD
            if (!level.hasChunkAt(placement)) return ArmStatus.UNLOADED
        }

        val player = borrow(level)
        if (player.gameMode.gameModeForPlayer != GameType.SURVIVAL) player.gameMode.changeGameModeForPlayer(GameType.SURVIVAL)
        if (player.gameMode.gameModeForPlayer != GameType.SURVIVAL) return ArmStatus.DENIED
        val origin = body.blockPos
        val direction = Direction.entries.firstOrNull { origin.relative(it) == target } ?: return ArmStatus.NO_TARGET
        player.setShiftKeyDown(action.sneaking)
        player.setPos(origin.x + 0.5, origin.y + 0.5 - player.eyeHeight, origin.z + 0.5)
        player.yRot = (if (direction.axis.isVertical) body.blockState.getValue(ComputerBlock.FACING) else direction).toYRot()
        player.xRot = -90f * direction.stepY
        if (!level.mayInteract(player, target) || !player.mayBuild()) return ArmStatus.DENIED
        if (!action.attack && stack.item is BlockItem && !level.mayInteract(player, placement)) return ArmStatus.DENIED

        // Transfer ownership only for this synchronous server call. Never leave a stack in the fake player.
        cached = null
        if (index >= 0) player.setItemInHand(hand, cargo.removeItemNoUpdate(index))
        try {
            if (action.attack) {
                val event = CommonHooks.onLeftClickBlock(player, target, face, ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK)
                if (event.isCanceled || event.useBlock.isFalse || event.useItem.isFalse ||
                    player.blockActionRestricted(level, target, GameType.SURVIVAL)
                ) {
                    return ArmStatus.DENIED
                }
                state.attack(level, target, player)
                if (level.getBlockState(target) == state && state.getDestroyProgress(player, level, target) >= 1f &&
                    !player.gameMode.destroyBlock(target)
                ) {
                    return ArmStatus.DENIED
                }
                return ArmStatus.SUCCESS
            }
            val hit = BlockHitResult(Vec3.atCenterOf(target).relative(face, 0.5), face, target, false)
            val result = player.gameMode.useItemOn(player, level, player.mainHandItem, hand, hit)
            return when {
                result.consumesAction() -> ArmStatus.SUCCESS
                result == InteractionResult.FAIL -> ArmStatus.DENIED
                else -> ArmStatus.NO_ACTION
            }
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
