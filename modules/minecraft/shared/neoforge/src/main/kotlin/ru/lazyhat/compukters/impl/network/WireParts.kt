/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.component.DataComponents
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.server.level.ServerPlayer
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import ru.lazyhat.compukters.core.network.CableStock
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry as Items

internal fun metres(mm: Int) = "${mm / 1000}.${(mm % 1000).toString().padStart(3,'0')} m"

internal fun CableStock.endsLabel(): Component {
    fun label(end: Termination) = Component.translatable("message.compukters.wire." + end.name.lowercase() + "_end")
    return if (reel) {
        Component.translatable("message.compukters.wire.outer", label(outer))
    } else {
        label(outer).append(" / ").append(label(inner))
    }
}

internal object WireParts {
    private const val KEY = "compukters_cable"

    fun finishing(stack: ItemStack) = stack.item === Items.STRIPPER.get() || stack.item === Items.CRIMPER.get()

    fun cutter(stack: ItemStack) =
        stack.item === Items.STRIPPER.get() || stack.item === net.minecraft.world.item.Items.SHEARS || stack.`is`(ItemTags.SWORDS)

    fun tool(stack: ItemStack) =
        stack.item in listOf(Items.REEL, Items.PATCH, Items.TAPE, Items.STRIPPER, Items.CRIMPER, Items.TESTER).map { it.get() }

    private fun tag(stack: ItemStack): String =
        stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.let { EthernetStorage.string(it, KEY) } ?: ""

    fun winding(stack: ItemStack) = tag(stack).substringAfterLast(':').takeIf { it.startsWith("w") }

    fun windingSource(player: Player): ItemStack = player.offhandItem.takeIf { winding(it) != null } ?: player.mainHandItem

    /** The main-hand click also starts a cable prepared without swapping hands. */
    fun readyOffhand(
        player: Player,
        atJack: Boolean,
    ): ItemStack? {
        val main = player.mainHandItem
        if (!main.isEmpty && (!atJack || main.item !== Items.CRIMPER.get())) return null
        val source = player.offhandItem
        val stock = stock(source) ?: return null
        return source.takeIf { main.isEmpty || stock.outer == Termination.PLUG }
    }

    fun equip(
        player: ServerPlayer,
        source: ItemStack,
    ): Boolean {
        if (!player.offhandItem.isEmpty || source !== player.mainHandItem || source.isEmpty) return false
        player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY)
        player.setItemInHand(InteractionHand.OFF_HAND, source)
        return true
    }

    private fun freeSlot(player: ServerPlayer) =
        EthernetStorage.selected(player).takeIf { player.inventory.getItem(it).isEmpty }
            ?: (0..35).firstOrNull { player.inventory.getItem(it).isEmpty }

    fun restoreLooseTip(stack: ItemStack) {
        if (stack.item !== Items.REEL.get() || !hasAttachedModel(stack)) return
        stock(stack)?.let { setReelTip(stack, it.outer) }
    }

    fun stow(
        player: ServerPlayer,
        source: ItemStack,
    ): Boolean {
        if (source !== player.offhandItem || source.isEmpty) return false
        val slot = freeSlot(player) ?: return false
        player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY)
        restoreLooseTip(source)
        player.inventory.setItem(slot, source)
        player.inventory.setChanged()
        return true
    }

    private fun patch(mm: Int) = CableStock(mm, Termination.PLUG, Termination.PLUG, false, 1)

    fun patchCables() = listOf(1000, 2000, 4000, 8000).map { stack(patch(it), "-") }

    fun stock(
        stack: ItemStack,
        attached: Boolean = false,
    ): CableStock? {
        if (!attached && winding(stack) != null) return null
        val reel = stack.item === Items.REEL.get()
        if (!reel && stack.item !== Items.PATCH.get()) return null
        val value = tag(stack)
        if (value.isEmpty()) return if (reel) CableStock(50000) else patch(8000)
        val fields = value.split(':')
        if (fields.size != 6 || fields[4] != "0") return null
        return runCatching {
            CableStock(fields[0].toInt(), Termination.valueOf(fields[1]), Termination.valueOf(fields[2]), reel, fields[3].toInt())
        }.getOrNull()
    }

    private fun stack(
        stock: CableStock,
        key: String,
    ): ItemStack {
        val item = if (stock.reel) Items.REEL else Items.PATCH
        val stack = ItemStack(item.get())
        val attached = key.startsWith("w")
        if (stock.reel) setReelTip(stack, stock.outer.takeUnless { attached })
        val content = listOf(stock.mm, stock.outer, stock.inner, stock.color, 0, key).joinToString(":")
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putString(KEY, content) }))
        val label = Component.translatable(if (stock.reel) "item.compukters.ethernet_reel" else "item.compukters.ethernet_cable")
        val ends = if (attached) Component.translatable("message.compukters.wire.attached") else stock.endsLabel()
        label.append(" · " + metres(stock.mm) + " · ").append(ends)
        stack.set(DataComponents.CUSTOM_NAME, label)
        return stack
    }

    /** A cable has one authoritative stack. Old continuation markers never contain usable stock. */
    fun replace(
        player: ServerPlayer,
        source: ItemStack?,
        next: CableStock?,
        consumeSpool: Boolean = false,
        binding: String? = null,
        stow: Boolean = false,
    ): Boolean {
        if (next != null && !next.fitsInventory) return false
        if (source != null && source === player.offhandItem) {
            if (stock(source, true) == null || consumeSpool) return false
            val replacement = if (next == null) ItemStack.EMPTY else stack(next, binding ?: "-")
            if (stow && next != null) {
                val slot = freeSlot(player) ?: return false
                player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY)
                player.inventory.setItem(slot, replacement)
                player.inventory.setChanged()
            } else {
                player.setItemInHand(InteractionHand.OFF_HAND, replacement)
            }
            return true
        }
        val inv = player.inventory
        val slot =
            if (source == null) {
                freeSlot(player) ?: return false
            } else {
                if (consumeSpool) {
                    if (source.item !== Items.SPOOL.get()) return false
                } else if (stock(source, true) == null) {
                    return false
                }
                (0..35).firstOrNull { inv.getItem(it) === source } ?: return false
            }
        val replacement = if (next == null) ItemStack.EMPTY else stack(next, binding ?: "-")
        if (source != null && stock(source, true)?.fitsInventory == false) {
            // Retire only matching legacy markers when the old head is put down or transferred to a reel.
            val head = tag(source)
            val group = head.substringAfterLast(':')
            if (group.isNotEmpty() && group != "-") {
                val prefix = head.substringBeforeLast(':').substringBeforeLast(':')
                for (i in 0..35) {
                    val part = inv.getItem(i)
                    if (part.item !== Items.PATCH.get()) continue
                    val value = tag(part)
                    val index = value.substringBeforeLast(':').substringAfterLast(':').toIntOrNull() ?: continue
                    if (index in 1..4 && value == "$prefix:$index:$group") inv.setItem(i, ItemStack.EMPTY)
                }
            }
        }
        inv.setItem(slot, replacement)
        inv.setChanged()
        return true
    }
}
