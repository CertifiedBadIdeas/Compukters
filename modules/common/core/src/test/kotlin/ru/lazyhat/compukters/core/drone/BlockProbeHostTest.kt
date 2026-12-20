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

class BlockProbeHostTest {
    @Test
    fun `only validated side and operation pairs reach the world`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        val probe =
            BlockProbeHost { side, details ->
                calls += side to details
                if (details) "!unloaded" else ""
            }

        fun call(
            op: Int,
            vararg args: VmValue,
        ): HostResponse {
            val request = ProgramAddonRequest(VmHostRequestIdentity(1, 1), probe.schema.identity, op, args.toList(), 1)
            return probe.dispatch(request).response
        }

        assertIs<HostResponse.Failure>(call(2, VmValue.I32(0)))
        assertIs<HostResponse.Failure>(call(0))
        assertIs<HostResponse.Failure>(call(1, VmValue.I64(1)))
        assertIs<HostResponse.Failure>(call(0, VmValue.I32(6)))
        assertIs<HostResponse.Failure>(call(1, VmValue.I32(-1)))
        assertIs<HostResponse.Failure>(call(0, VmValue.I32(0), VmValue.I32(1)))
        assertEquals(HostResponse.StringSuccess(""), call(0, VmValue.I32(0)))
        assertEquals(HostResponse.StringSuccess("!unloaded"), call(1, VmValue.I32(5)))
        assertEquals(listOf(0 to false, 5 to true), calls)
    }
}
