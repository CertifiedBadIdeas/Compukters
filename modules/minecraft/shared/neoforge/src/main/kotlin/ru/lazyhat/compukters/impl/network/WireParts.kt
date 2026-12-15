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
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import ru.lazyhat.compukters.core.network.CableStock
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.minecraft.network.EthernetStorage
import java.util.UUID
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry as Items

internal fun metres(mm: Int) = "${mm / 1000}.${(mm % 1000).toString().padStart(3,'0')} m"

internal fun CableStock.endsLabel(): Component {
    fun label(end: Termination) = Component.translatable("message.compukters.wire." + end.name.lowercase() + "_end")
    return label(outer).append(" / ").append(label(inner))
}

internal object WireParts {
    private const val KEY = "compukters_cable"

    fun tool(stack: ItemStack) =
        stack.item in listOf(Items.REEL, Items.PATCH, Items.TAPE, Items.STRIPPER, Items.CRIMPER, Items.TESTER).map { it.get() }

    private fun tag(stack: ItemStack): String =
        stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.let { EthernetStorage.string(it, KEY) } ?: ""

    fun winding(stack: ItemStack) = tag(stack).substringAfterLast(':').takeIf { it.startsWith("w") }

    fun stock(
        stack: ItemStack,
        attached: Boolean = false,
    ): CableStock? {
        if (!attached && winding(stack) != null) return null
        val reel = stack.item === Items.REEL.get()
        if (!reel && stack.item !== Items.PATCH.get()) return null
        val value = tag(stack)
        if (value.isEmpty()) return if (reel) CableStock(50000) else CableStock(8000, Termination.PLUG, Termination.PLUG, false, 1)
        val fields = value.split(':')
        if (fields.size != 6 || fields[4] != "0") return null
        return runCatching {
            CableStock(fields[0].toInt(), Termination.valueOf(fields[1]), Termination.valueOf(fields[2]), reel, fields[3].toInt())
        }.getOrNull()
    }

    private fun stack(
        stock: CableStock,
        part: Int,
        key: String,
    ): ItemStack {
        val item = if (stock.reel) Items.REEL else Items.PATCH
        val stack = ItemStack(item.get())
        val content = listOf(stock.mm, stock.outer, stock.inner, stock.color, part, key).joinToString(":")
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(CompoundTag().apply { putString(KEY, content) }))
        val label = Component.translatable(if (stock.reel) "item.compukters.ethernet_reel" else "item.compukters.ethernet_cable")
        label.append(" · " + metres(stock.mm) + " · ").append(stock.endsLabel())
        if (stock.slots > 1) label.append(" [${part + 1}/${stock.slots}]")
        stack.set(DataComponents.CUSTOM_NAME, label)
        return stack
    }

    /** Secondary slots carry only a group token. No part is separately deployable. */
    fun members(
        player: ServerPlayer,
        source: ItemStack,
    ): List<Int>? {
        val stock = stock(source, true) ?: return null
        val inventory = player.inventory
        val head = (0..35).firstOrNull { inventory.getItem(it) === source } ?: return null
        if (stock.slots == 1) return listOf(head)
        val key = tag(source).substringAfterLast(':')
        val result = mutableListOf(head)
        for (i in 1 until stock.slots) {
            val expected = tag(stack(stock, i, key))
            result += (0..35).firstOrNull { tag(inventory.getItem(it)) == expected } ?: return null
        }
        return result
    }

    /** Reserve all required slots before modifying any stack. */
    fun replace(
        player: ServerPlayer,
        source: ItemStack?,
        next: CableStock?,
        consumeSpool: Boolean = false,
        binding: String? = null,
    ): Boolean {
        val inv = player.inventory
        val slots =
            when {
                source == null -> listOf(EthernetStorage.selected(player)).filter { inv.getItem(it).isEmpty }
                consumeSpool -> listOf((0..35).firstOrNull { inv.getItem(it) === source } ?: return false)
                else -> members(player, source) ?: return false
            }.toMutableList()
        val required = next?.slots ?: 0
        if (slots.size < required) slots.addAll((0..35).filter { it !in slots && inv.getItem(it).isEmpty }.take(required - slots.size))
        if (slots.size < required) return false
        val token = binding ?: if (required > 1) UUID.randomUUID().toString() else "-"
        for ((i, slot) in slots.withIndex()) {
            inv.setItem(slot, if (next != null && i < required) stack(next, i, token) else ItemStack.EMPTY)
        }
        inv.setChanged()
        return true
    }
}
