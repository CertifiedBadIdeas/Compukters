/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.drone

import ru.lazyhat.compukters.api.addon.ProgramAddonRequest
import ru.lazyhat.compukters.lang.runtime.capability.HostResponse
import ru.lazyhat.compukters.lang.runtime.vm.VmHostRequestIdentity
import ru.lazyhat.compukters.lang.runtime.vm.VmValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CargoHostTest {
    @Test
    fun `invalid requests never resolve a housing and a stationary computer has no hold`() {
        var probes = 0
        val host =
            CargoHost {
                probes++
                null
            }

        fun call(
            op: Int,
            vararg args: Int,
        ): HostResponse {
            val request = ProgramAddonRequest(VmHostRequestIdentity(1, 1), CargoHost.SCHEMA.identity, op, args.map { VmValue.I32(it) }, 1)
            return host.dispatch(request).response
        }
        assertIs<HostResponse.Failure>(call(3))
        assertIs<HostResponse.Failure>(call(0, 17))
        assertIs<HostResponse.Failure>(call(1, 0))
        assertIs<HostResponse.Failure>(call(2, 0, 0, 1))
        assertIs<HostResponse.Failure>(call(2, 0, 6, 1, 1))
        assertIs<HostResponse.Failure>(call(2, 1, 5, 0, 1))
        assertIs<HostResponse.Failure>(call(2, 1, 5, 16, 100))
        assertEquals(0, probes)
        assertEquals(HostResponse.IntSuccess(0), call(0, 0))
        assertEquals(HostResponse.IntSuccess(500), call(2, 1, 5, 16, 99))
    }
}
