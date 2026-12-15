/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import ru.lazyhat.compukters.core.network.Termination
import ru.lazyhat.compukters.impl.compat.Identifier

internal fun setReelTip(
    stack: ItemStack,
    outer: Termination?,
) {
    val variant =
        when (outer) {
            null -> "ethernet_reel_attached"
            Termination.STRIPPED -> "ethernet_reel_stripped"
            Termination.PLUG -> "ethernet_reel_plug"
            else -> return
        }
    stack.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath("compukters", variant))
}
