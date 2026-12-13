/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConfiguratorNameTest {
    @Test
    fun `unchanged names and occupied device names block submission in both windows`() {
        for (current in listOf("network_1", "port_1")) {
            val name = ConfiguratorName(current, setOf("port_1", "port_2"), false)
            assertEquals(NameStatus.CURRENT, name.status)
            name.edit(" " + current.uppercase() + " ")
            assertNull(name.beginSave())
            name.edit(" PoRT_2 ")
            assertEquals(NameStatus.CONFLICT, name.status)
            assertNull(name.beginSave())
        }
    }

    @Test
    fun `only a valid available name can be submitted and only once until a reply`() {
        val name = ConfiguratorName("", emptySet(), false)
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
    fun `incomplete discovery cannot confirm availability`() {
        val name = ConfiguratorName("", emptySet(), true)
        name.edit("pump")
        assertEquals(NameStatus.LIMIT, name.status)
        assertNull(name.beginSave())
    }
}
