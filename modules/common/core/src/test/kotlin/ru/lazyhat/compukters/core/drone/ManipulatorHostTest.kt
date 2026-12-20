/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.drone

import ru.lazyhat.compukters.api.addon.ProgramAddonDispatch
import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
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
            return host.dispatch(request).response
        }

        assertIs<HostResponse.Failure>(call(0, 0))
        assertIs<HostResponse.Failure>(call(2))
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
}
