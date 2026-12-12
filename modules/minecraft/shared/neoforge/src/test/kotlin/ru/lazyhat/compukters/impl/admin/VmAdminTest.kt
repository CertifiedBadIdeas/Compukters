/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.admin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VmAdminTest {
    @Test
    fun `access is rechecked on reads and writes with bounded edits and optimistic concurrency`() {
        val gate = AdminAccess()
        val refresh = AdminRequest(0, AdminRequest.REFRESH)
        val edit = AdminRequest(2500, 40_000)
        assertNull(gate.admit(false, 1, refresh) { error("no read") })
        assertNull(gate.admit(false, 1, edit) { error("no write") })
        assertNull(gate.admit(true, 1, edit.copy(newMicros = 50_001)) { error("out of range") })
        assertNull(gate.admit(true, 1, edit.copy(newMicros = -2)) { error("out of range") })
        assertEquals(AdminReply.SAMPLE, gate.admit(true, 1, refresh) { error("sample") })
        assertNull(gate.admit(true, 2, refresh) { error("rate limit") })
        assertEquals(AdminReply.APPLIED, gate.admit(true, 2, edit) { 2500 })
        assertNull(gate.admit(true, 2, edit) { error("duplicate") })
        assertEquals(AdminReply.CONFLICT, gate.admit(true, 3, edit) { 40_000 })
        assertEquals(AdminReply.APPLIED, gate.admit(true, 4, AdminRequest(40_000, 0)) { 40_000 })
        assertEquals(AdminReply.SAMPLE, gate.admit(true, 6, refresh) { error("sample") })
    }

    @Test
    fun `samples keep pending edits but conflicting operator changes refresh the draft`() {
        val initial = AdminSnapshot(AdminReply.OPEN, 10, 5.0, 2, 100, 1, 1, 4, 2500, 2500, 65536, 65536, 0, 10, 20, 0, 0)
        val model = AdminModel(initial)
        model.adjust(500)
        val sample = initial.copy(reply = AdminReply.SAMPLE, tick = 30, retired = 110, consumed = 220)
        model.receive(sample)
        assertEquals(5L, model.instructionsPerTick)
        assertEquals(10L, model.fuelPerTick)
        assertTrue(model.changed)
        assertEquals(3000, model.draft)
        model.receive(sample.copy(micros = 4000))
        assertEquals(AdminReply.CONFLICT, model.notice)
        assertFalse(model.changed)
        assertEquals(4000, model.draft)
        model.adjust(-500)
        model.receive(sample.copy(reply = AdminReply.APPLIED, micros = 3500))
        assertEquals(AdminReply.APPLIED, model.notice)
        assertFalse(model.changed)
    }

    @Test
    fun `saving compares the stored override and reset writes zero even if a percentage has the same value`() {
        val sample = AdminSnapshot(AdminReply.OPEN, 1, 0.0, 0, 100, 0, 0, 4, 2500, 0, 65536, 65536, 0, 0, 0, 0, 0)
        val model = AdminModel(sample)
        model.adjust(500)
        assertEquals(AdminRequest(0, 3000), model.submit(false))
        model.receive(sample.copy(reply = AdminReply.SAMPLE))
        assertTrue(model.saving)
        model.receive(sample.copy(reply = AdminReply.FAILED))
        assertFalse(model.saving)
        assertEquals(AdminReply.FAILED, model.notice)
        assertEquals(2500, model.draft)
        model.receive(sample.copy(reply = AdminReply.APPLIED, overrideMicros = 2500))
        assertEquals(AdminRequest(2500, 0), model.submit(true))
        model.receive(sample.copy(reply = AdminReply.APPLIED))
        assertFalse(model.saving)
        assertEquals(0, model.sample.overrideMicros)
    }
}
