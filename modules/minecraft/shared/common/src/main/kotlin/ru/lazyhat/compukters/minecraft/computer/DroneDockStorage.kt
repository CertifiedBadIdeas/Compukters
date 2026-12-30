/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.NonNullList
import net.minecraft.nbt.CompoundTag
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.Container
import net.minecraft.world.ContainerHelper
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.entity.BlockEntityType
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.drone.DockOutcome
import ru.lazyhat.compukters.core.drone.DroneDockEndpoint
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralBlockTransfers
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralWorldPositions
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** Dormant drone items. The VM checkpoint and filesystem stay with their existing world store. */
abstract class DroneDockStorage(
    type: BlockEntityType<*>,
    position: BlockPos,
    state: BlockState,
    private val drone: DroneBlock,
) : BlockEntity(type, position, state),
    DroneDockEndpoint,
    Container {
    protected val drones: NonNullList<ItemStack> = NonNullList.withSize(SIZE, ItemStack.EMPTY)
    private val closing = arrayOfNulls<CompletableFuture<Void>>(SIZE)

    protected abstract fun storedId(tag: CompoundTag): UUID?

    protected abstract fun facing(tag: CompoundTag): String

    private val exit get() = blockPos.above()
    private var transferring = false
    private var released = java.lang.ref.WeakReference<ComputerBlockEntity>(null)

    /** Visiting drones, replacement housings and reloaded chunks never inherit commissioning access. */
    internal fun releasedDrone(expected: UUID): ComputerBlockEntity? {
        val world = world() ?: return null
        if (transferring || PeripheralBlockTransfers.blocksComputer(world, blockPos) ||
            PeripheralBlockTransfers.blocksComputer(world, exit)
        ) {
            return null
        }
        val body = released.get() ?: return null
        return body.takeIf { !it.isRemoved && it === outside(world) && id(it) == expected }
    }

    private fun world(): ServerLevel? {
        val world = level as? ServerLevel ?: return null
        check(world.server.isSameThread)
        if (isRemoved || !world.hasChunkAt(blockPos) || world.getBlockEntity(blockPos) !== this) return null
        val point = Vec3.atCenterOf(blockPos)
        if (PeripheralWorldPositions.project(world, point) != point) return null
        if (world.isOutsideBuildHeight(exit) || !world.worldBorder.isWithinBounds(exit)) return null
        return world
    }

    private fun outside(world: ServerLevel): ComputerBlockEntity? =
        if (world.getBlockState(exit).block === drone) world.getBlockEntity(exit) as? ComputerBlockEntity else null

    private fun clear(world: ServerLevel) = world.getBlockState(exit).isAir && world.noCollision(AABB(exit))

    private fun id(body: ComputerBlockEntity) = body.computerId().let { UUID(it.highBits, it.lowBits) }

    private fun itemId(stack: ItemStack) = DroneItemState.data(stack)?.let(::storedId)

    fun occupant(slot: Int): UUID? = itemId(drones[slot])

    override fun status(): String {
        val world = world()
        val outside = world?.let(::outside)?.let(::id)
        val free = if (world != null && clear(world)) 1 else 0
        val slots = drones.joinToString("|") { itemId(it)?.toString() ?: "" }
        return "$slots|${outside ?: ""}|$free"
    }

    override fun getContainerSize() = SIZE

    override fun getMaxStackSize() = 1

    override fun isEmpty() = drones.all { it.isEmpty }

    override fun getItem(slot: Int): ItemStack = drones[slot]

    override fun stillValid(player: Player) = Container.stillValidBlockEntity(this, player)

    fun accessible(slot: Int): Boolean {
        val pending = closing[slot]
        return !transferring && !isRemoved && (pending == null || (pending.isDone && !pending.isCompletedExceptionally))
    }

    override fun canTakeItem(
        target: Container,
        slot: Int,
        stack: ItemStack,
    ) = accessible(slot)

    override fun canPlaceItem(
        slot: Int,
        stack: ItemStack,
    ): Boolean {
        if (!accessible(slot) || stack.item !== drone.asItem() || stack.count != 1) return false
        val data = DroneItemState.data(stack) ?: return true
        val id = storedId(data) ?: return false
        return direction(data) != null && drones.indices.none { it != slot && occupant(it) == id }
    }

    override fun setItem(
        slot: Int,
        stack: ItemStack,
    ) {
        if (!accessible(slot)) return
        if (!stack.isEmpty) {
            if (!canPlaceItem(slot, stack)) return
            DroneItemState.initialize(stack)
        }
        drones[slot] = stack
        closing[slot] = null
        setChanged()
    }

    override fun removeItem(
        slot: Int,
        count: Int,
    ): ItemStack {
        if (!accessible(slot)) return ItemStack.EMPTY
        return ContainerHelper.removeItem(drones, slot, count).also { if (!it.isEmpty) setChanged() }
    }

    override fun removeItemNoUpdate(slot: Int): ItemStack =
        if (accessible(slot)) ContainerHelper.takeItem(drones, slot) else ItemStack.EMPTY

    override fun clearContent() {
        drones.clear()
        closing.fill(null)
        setChanged()
    }

    override fun setChanged() {
        super.setChanged()
        val world = level as? ServerLevel ?: return
        if (isRemoved || world.getBlockEntity(blockPos) !== this || world.getBlockState(blockPos).block !is DroneDockBlock) return
        if (blockState.getValue(DroneDockBlock.OCCUPIED) == isEmpty()) {
            world.setBlock(blockPos, blockState.setValue(DroneDockBlock.OCCUPIED, !isEmpty()), Block.UPDATE_CLIENTS)
        }
    }

    private inline fun change(operation: (ServerLevel) -> DockOutcome): DockOutcome {
        val world = world() ?: return DockOutcome.UNAVAILABLE
        if (transferring) return DockOutcome.BUSY
        if (PeripheralBlockTransfers.blocksComputer(world, blockPos) || PeripheralBlockTransfers.blocksComputer(world, exit)) {
            return DockOutcome.ATTACHED
        }
        transferring = true
        try {
            val result = operation(world)
            if (result == DockOutcome.SUCCESS) {
                setChanged()
                world.updateNeighborsAt(exit, drone)
            }
            return result
        } finally {
            transferring = false
        }
    }

    override fun recover(expected: UUID): DockOutcome =
        change { world ->
            val body = outside(world) ?: return@change DockOutcome.NO_DRONE
            if (id(body) != expected) return@change DockOutcome.WRONG_DRONE
            val slot = drones.indexOfFirst { it.isEmpty }
            if (slot < 0 || drones.any { itemId(it) == expected }) return@change DockOutcome.FULL
            if (ComputerWorldBinding.wired(world, exit) || body.computer.binding?.pinned == true) return@change DockOutcome.ATTACHED
            if (body.computer.carrier?.restoring == true) return@change DockOutcome.BUSY
            val item = DroneItemState.pack(body, includeCargo = true)
            if (DroneItemState.data(item)?.let(::storedId) != expected) return@change DockOutcome.UNAVAILABLE
            // Only the removal inside this transaction suppresses normal cargo and XP drops.
            body.enteringDock = true
            try {
                if (!world.setBlock(exit, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS)) return@change DockOutcome.BLOCKED
            } finally {
                body.enteringDock = false
            }
            released.clear()
            drones[slot] = item
            closing[slot] = body.computer.closeCarrier(hibernate = false)
            DockOutcome.SUCCESS
        }

    private fun direction(tag: CompoundTag): Direction? {
        val name = facing(tag)
        return Direction.entries.firstOrNull { it.axis.isHorizontal && it.serializedName == name }
    }

    override fun launch(
        expected: UUID,
        slot: Int?,
    ): DockOutcome =
        change { world ->
            if (isEmpty()) return@change DockOutcome.EMPTY
            val index = slot ?: drones.indexOfFirst { itemId(it) == expected }
            if (index !in drones.indices || itemId(drones[index]) != expected) return@change DockOutcome.WRONG_DRONE
            val pending = closing[index]
            if (pending != null && !pending.isDone) return@change DockOutcome.BUSY
            if (pending?.isCompletedExceptionally == true) return@change DockOutcome.UNAVAILABLE
            val saved = drones[index]
            val tag = DroneItemState.data(saved) ?: return@change DockOutcome.UNAVAILABLE
            if (!clear(world)) return@change DockOutcome.BLOCKED
            val facing = direction(tag) ?: return@change DockOutcome.UNAVAILABLE
            val state = drone.defaultBlockState().setValue(ComputerBlock.FACING, facing)
            if (!world.setBlock(exit, state, Block.UPDATE_CLIENTS)) return@change DockOutcome.BLOCKED
            val body = outside(world)
            if (body == null) {
                if (world.getBlockState(exit).block === drone) world.removeBlock(exit, false)
                return@change DockOutcome.UNAVAILABLE
            }
            DroneItemState.restore(world, body, saved)
            released = java.lang.ref.WeakReference(body)
            drones[index] = ItemStack.EMPTY
            closing[index] = null
            DockOutcome.SUCCESS
        }

    fun breakDock(world: ServerLevel) {
        if (PeripheralBlockTransfers.blocksComputer(world, blockPos)) return
        for (i in drones.indices) {
            val item = ContainerHelper.takeItem(drones, i)
            if (!item.isEmpty) Block.popResource(world, blockPos, item)
        }
    }

    companion object {
        const val SIZE = 18
    }
}
