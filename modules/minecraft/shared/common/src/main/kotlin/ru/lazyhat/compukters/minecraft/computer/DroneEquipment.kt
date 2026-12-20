/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.world.Container
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import ru.lazyhat.compukters.core.drone.CargoHost

class ManipulatorItem(
    properties: Item.Properties,
) : Item(properties)

/** Keep the original cargo indices stable in saves and in Guest calls. */
object DroneEquipment {
    const val FIRST = CargoHost.SIZE
    const val END = FIRST + 4

    fun hasManipulator(storage: Container): Boolean = (FIRST until END).any { storage.getItem(it).item is ManipulatorItem }

    fun accepts(
        storage: Container,
        stack: ItemStack,
    ): Boolean = stack.item is ManipulatorItem && !hasManipulator(storage)
}
