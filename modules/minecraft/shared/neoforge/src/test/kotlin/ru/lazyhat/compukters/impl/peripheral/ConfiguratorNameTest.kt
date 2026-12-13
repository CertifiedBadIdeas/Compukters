/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import ru.lazyhat.compukters.minecraft.peripheral.PeripheralConfiguratorMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConfiguratorNameTest {
    @Test
    fun `device names are reserved only when renaming a device`() {
        val members = setOf("port_1", "port_2")
        val network = ConfiguratorName(PeripheralConfiguratorMode.INSPECT_NETWORK, "network_1", members, false)
        val device = ConfiguratorName(PeripheralConfiguratorMode.EDIT_DEVICE, "port_1", members, false)
        for (name in listOf(network, device)) {
            assertEquals(NameStatus.CURRENT, name.status)
            name.edit(" " + name.value.uppercase() + " ")
            assertNull(name.beginSave())
            name.edit("0invalid")
            assertEquals(NameStatus.INVALID, name.status)
            assertNull(name.beginSave())
            name.edit(" PoRT_2 ")
        }
        assertEquals(NameStatus.CONFLICT, device.status)
        assertNull(device.beginSave())
        assertEquals(NameStatus.FREE, network.status)
        assertEquals("port_2", network.beginSave())
        assertNull(network.beginSave())
    }

    @Test
    fun `only a valid available name can be submitted and only once until a reply`() {
        val name = ConfiguratorName(PeripheralConfiguratorMode.EDIT_DEVICE, "", emptySet(), false)
        assertEquals(NameStatus.EMPTY, name.status)
        for (input in listOf("  ", "_ab", "0ab", "a b", "a.b", "a".repeat(33))) {
            name.edit(input)
            assertNull(name.beginSave())
        }
        name.edit("A".repeat(32))
        assertEquals(NameStatus.FREE, name.status)
        name.edit(" Pump-A_1 ")
        assertEquals("pump-a_1", name.beginSave())
        assertEquals(NameStatus.SAVING, name.status)
        assertNull(name.beginSave())
        name.edit("other")
        assertNull(name.beginSave())
        name.failed(conflict = true)
        assertEquals(NameStatus.FREE, name.status)
        name.edit("pump-A_1")
        assertEquals(NameStatus.CONFLICT, name.status)
        assertNull(name.beginSave())
        name.edit("fresh")
        assertEquals("fresh", name.beginSave())
    }

    @Test
    fun `only device names require complete discovery`() {
        val name = ConfiguratorName(PeripheralConfiguratorMode.EDIT_DEVICE, "", emptySet(), true)
        val network = ConfiguratorName(PeripheralConfiguratorMode.INSPECT_NETWORK, "network_1", emptySet(), true)
        network.edit("pump")
        assertEquals("pump", network.beginSave())
        name.edit("pump")
        assertEquals(NameStatus.LIMIT, name.status)
        assertNull(name.beginSave())
    }
}
