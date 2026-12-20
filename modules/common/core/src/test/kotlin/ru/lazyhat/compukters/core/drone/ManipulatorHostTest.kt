/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.drone

import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.core.device.runtime.program.programAddonHostOf
import ru.lazyhat.compukters.core.device.runtime.program.programScopedAddonHostOf
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ManipulatorHostTest {
    @Test
    fun `reject invalid actions and direct access to hardware slots before touching the world`() {
        val clicks = mutableListOf<ArmClick?>()
        val host =
            ManipulatorHost {
                clicks += it
                if (it == null) ArmStatus.SUCCESS else ArmStatus.EMPTY
            }

        fun call(
            op: Int,
            vararg values: Int,
        ): HostResponse {
            val request = ProgramAddonRequest(VmHostRequestIdentity(1, 1), host.schema.identity, op, values.map { VmValue.I32(it) }, 1)
            return assertIs<ProgramAddonDispatch.Completed>(host.dispatch(request)).response
        }

        assertIs<HostResponse.Failure>(call(6, 0))
        assertIs<HostResponse.Failure>(call(6, 6, 0))
        assertEquals(HostResponse.IntSuccess(-9), call(6, -1, 123))
        assertIs<HostResponse.Failure>(call(0, 0))
        assertIs<HostResponse.Failure>(call(2, 1))
        assertIs<HostResponse.Failure>(call(1, 1, 0))
        assertIs<HostResponse.Failure>(call(1, 3, 0, -1, 0, 0))
        assertIs<HostResponse.Failure>(call(1, 1, 6, -1, 0, 0))
        assertIs<HostResponse.Failure>(call(1, 1, 0, 0, 0, 0))
        assertIs<HostResponse.Failure>(call(1, 2, 0, 6, 0, 0))
        assertIs<HostResponse.Failure>(call(1, 2, 0, -1, 17, 0))
        assertIs<HostResponse.Failure>(call(1, 2, 0, -1, -1, 0))
        assertIs<HostResponse.Failure>(call(1, 2, 0, -1, 0, 2))
        assertEquals(HostResponse.IntSuccess(0), call(0))
        assertEquals(HostResponse.IntSuccess(8), call(1, 1, 0, -1, 0, 0))
        for (side in 0..5) assertEquals(HostResponse.IntSuccess(8), call(1, 2, side, 5, 16, 1))
        assertEquals(listOf(null, ArmClick(true, 0, -1, 0, false)) + (0..5).map { ArmClick(false, it, 5, 16, true) }, clicks)
    }

    @Test
    fun `ownership survives checkpoint and ends on release stop or reset`() {
        var clicks = 0
        val arm =
            ManipulatorHost {
                if (it != null) clicks++
                ArmStatus.SUCCESS
            }
        val host = programScopedAddonHostOf(listOf(arm)) { programAddonHostOf(emptyList()) }

        fun call(
            pid: Long,
            operation: Int = 1,
        ): HostResponse {
            val args =
                when (operation) {
                    1 -> listOf(1, 0, -1, 0, 0).map { VmValue.I32(it) }
                    6 -> listOf(VmValue.I32(-1), VmValue.I32(0))
                    else -> emptyList()
                }
            val request = ProgramAddonRequest(VmHostRequestIdentity(1, 1), arm.schema.identity, operation, args, pid)
            return assertIs<ProgramAddonDispatch.Completed>(host.dispatch(request)).response
        }
        val ok = HostResponse.IntSuccess(0)
        val busy = HostResponse.IntSuccess(7)
        host.reset()
        host.programStarted(1)
        host.programStarted(2)
        assertEquals(ok, call(2, 0))
        assertEquals(ok, call(1))
        assertEquals(ok, call(1))
        assertEquals(busy, call(2))
        assertEquals(busy, call(2, 2))
        assertEquals(HostResponse.IntSuccess(-7), call(2, 6))
        val checkpoint = host.checkpoint()
        host.reset()
        host.restoreCheckpoint(checkpoint, listOf(0L, 1L, 2L))
        assertEquals(busy, call(2))
        assertEquals(2, clicks)
        assertEquals(ok, call(1, 2))
        assertEquals(ok, call(2))
        host.programStopped(2)
        assertEquals(ok, call(1))
        host.reset()
        assertEquals(ok, call(0))
        host.restoreCheckpoint(checkpoint, listOf(0L))
        assertEquals(ok, call(0))
    }
}
