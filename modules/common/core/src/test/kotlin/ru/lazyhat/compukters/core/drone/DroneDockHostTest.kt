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
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DroneDockHostTest {
    @Test
    fun `validate handles and UUIDs before resolving a dock and preserve expected identity`() {
        val id = UUID.randomUUID()
        val calls = mutableListOf<String>()
        val endpoint =
            object : DroneDockEndpoint {
                override fun status() = "slots"

                override fun launch(expected: UUID): DockOutcome {
                    calls += "launch $expected"
                    return DockOutcome.BLOCKED
                }

                override fun recover(expected: UUID): DockOutcome {
                    calls += "recover $expected"
                    return DockOutcome.BUSY
                }
            }
        val host =
            DroneDockHost({
                calls += "resolve $it"
                endpoint
            }, { calls += "close $it" })

        fun call(
            op: Int,
            vararg args: VmValue,
        ): HostResponse =
            host.dispatch(ProgramAddonRequest(VmHostRequestIdentity(1, 1), DroneDockHost.SCHEMA.identity, op, args.toList(), 1)).response

        val handle = VmValue.I32(7)
        val uuid = VmValue.StringValue(id.toString())
        assertIs<HostResponse.Failure>(call(0, VmValue.I32(0)))
        assertIs<HostResponse.Failure>(call(1, handle))
        assertIs<HostResponse.Failure>(call(2, handle, VmValue.StringValue("0-0-0-0-1")))
        assertIs<HostResponse.Failure>(call(1, handle, VmValue.StringValue("z".repeat(36))))
        assertIs<HostResponse.Failure>(call(3, handle, uuid))
        assertIs<HostResponse.Failure>(call(4, handle))
        assertEquals(emptyList(), calls)
        assertEquals(HostResponse.StringSuccess("slots"), call(0, handle))
        assertEquals(HostResponse.IntSuccess(3), call(1, handle, uuid))
        assertEquals(HostResponse.IntSuccess(7), call(2, handle, uuid))
        assertEquals(HostResponse.UnitSuccess, call(3, handle))
        assertEquals(listOf("resolve 7", "resolve 7", "launch $id", "resolve 7", "recover $id", "close 7"), calls)
    }
}
