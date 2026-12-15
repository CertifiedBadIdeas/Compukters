/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomModelData
import ru.lazyhat.compukters.core.network.Termination

internal fun hasAttachedModel(stack: ItemStack) = stack.get(DataComponents.CUSTOM_MODEL_DATA)?.value() == 3

internal fun setReelTip(
    stack: ItemStack,
    outer: Termination?,
) {
    val variant =
        when (outer) {
            null -> {
                3
            }

            Termination.STRIPPED -> {
                1
            }

            Termination.PLUG -> {
                2
            }

            else -> {
                stack.remove(DataComponents.CUSTOM_MODEL_DATA)
                return
            }
        }
    stack.set(DataComponents.CUSTOM_MODEL_DATA, CustomModelData(variant))
}
