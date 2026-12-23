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
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class DriveHostTest {
    @Test
    fun `drive never opens a world session and rejects malformed actions before world access`() {
        var sessions = 0
        val calls = mutableListOf<DriveAction>()
        val drive =
            DriveHost {
                calls += it
                DriveResult.ATTACHED
            }
        val host =
            programScopedAddonHostOf(listOf(drive)) {
                sessions++
                programAddonHostOf(emptyList())
            }
        host.reset()
        host.programStarted(1)

        fun call(
            op: Int,
            vararg args: VmValue,
        ): HostResponse {
            val request = ProgramAddonRequest(VmHostRequestIdentity(1, 1), DriveHost.SCHEMA.identity, op, args.toList(), 1)
            return assertIs<ProgramAddonDispatch.Completed>(host.dispatch(request)).response
        }
        assertIs<HostResponse.Failure>(call(1, VmValue.I32(0)))
        assertIs<HostResponse.Failure>(call(0))
        assertIs<HostResponse.Failure>(call(0, VmValue.I64(1)))
        assertIs<HostResponse.Failure>(call(0, VmValue.I32(9)))
        assertIs<HostResponse.Failure>(call(0, VmValue.I32(-1)))
        assertIs<HostResponse.Failure>(call(0, VmValue.I32(0), VmValue.I32(1)))
        assertEquals(HostResponse.IntSuccess(5), call(0, VmValue.I32(1)))
        host.programStopped(1)
        assertFailsWith<IllegalArgumentException> { call(0, VmValue.I32(1)) }
        assertEquals(listOf(DriveAction.FORWARD), calls)
        assertEquals(1, sessions)
    }
}
