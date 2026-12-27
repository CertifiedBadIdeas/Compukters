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

                override fun launch(
                    expected: UUID,
                    slot: Int?,
                ): DockOutcome {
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
            assertIs<ProgramAddonDispatch.Completed>(
                host.dispatch(ProgramAddonRequest(VmHostRequestIdentity(1, 1), DroneDockHost.SCHEMA.identity, op, args.toList(), 1)),
            ).response

        val handle = VmValue.I32(7)
        val uuid = VmValue.StringValue(id.toString())
        assertIs<HostResponse.Failure>(call(0, VmValue.I32(0)))
        assertIs<HostResponse.Failure>(call(1, handle))
        assertIs<HostResponse.Failure>(call(2, handle, VmValue.StringValue("0-0-0-0-1")))
        assertIs<HostResponse.Failure>(call(1, handle, VmValue.StringValue("z".repeat(36))))
        assertIs<HostResponse.Failure>(call(3, handle, uuid))
        assertIs<HostResponse.Failure>(call(4, handle))
        assertIs<HostResponse.Failure>(call(5, handle, uuid, VmValue.I32(0)))
        assertIs<HostResponse.Failure>(call(5, handle, uuid, VmValue.I32(19)))
        for (invalid in listOf("", "../bad", "/home/pit", "a".repeat(64))) {
            assertIs<HostResponse.Failure>(call(4, handle, uuid, VmValue.StringValue(invalid), VmValue.StringValue("")))
        }
        for (invalid in listOf("a\nb", "a;b", "a".repeat(385))) {
            assertIs<HostResponse.Failure>(call(4, handle, uuid, VmValue.StringValue("pit"), VmValue.StringValue(invalid)))
        }
        assertEquals(emptyList(), calls)
        assertEquals(HostResponse.StringSuccess("slots"), call(0, handle))
        assertEquals(HostResponse.IntSuccess(3), call(1, handle, uuid))
        assertEquals(HostResponse.IntSuccess(7), call(2, handle, uuid))
        assertEquals(HostResponse.UnitSuccess, call(3, handle))
        assertEquals(listOf("resolve 7", "resolve 7", "launch $id", "resolve 7", "recover $id", "close 7"), calls)
    }

    @Test
    fun `installation is exclusive and never resumes on another dock or replays from a checkpoint`() {
        val uuid = UUID.randomUUID()

        fun endpoint() =
            object : DroneDockEndpoint {
                override fun status() = ""

                override fun launch(
                    expected: UUID,
                    slot: Int?,
                ) = error("unexpected launch")

                override fun recover(expected: UUID) = error("unexpected recovery")
            }
        var dock = endpoint()
        var opens = 0
        var closes = 0
        val host =
            DroneDockHost({ dock }, {}) { _, id, program, args ->
                assertEquals(uuid, id)
                assertEquals("pit", program)
                assertEquals("miner 1", args)
                opens++
                object : DockDeployment {
                    var ready = false

                    override fun poll(): DockOutcome? {
                        if (ready) return DockOutcome.SUCCESS
                        ready = true
                        return null
                    }

                    override fun close() {
                        closes++
                    }
                }
            }
        val request =
            ProgramAddonRequest(
                VmHostRequestIdentity(3, 5),
                DroneDockHost.SCHEMA.identity,
                4,
                listOf(VmValue.I32(1), VmValue.StringValue(uuid.toString()), VmValue.StringValue("pit"), VmValue.StringValue("miner 1")),
                1,
            )
        assertIs<ProgramAddonDispatch.Pending>(host.dispatch(request))
        assertEquals(
            HostResponse.IntSuccess(DockOutcome.BUSY.code),
            assertIs<ProgramAddonDispatch.Completed>(host.dispatch(request)).response,
        )
        assertEquals(emptyList(), host.poll(1))
        val saved = host.checkpoint()
        dock = endpoint()
        assertEquals(HostResponse.IntSuccess(DockOutcome.UNAVAILABLE.code), host.poll(1).single().response)
        assertEquals(1, closes)
        host.restoreCheckpoint(saved)
        val restored = host.poll(1).single()
        assertEquals(request.identity, restored.identity)
        assertEquals(HostResponse.IntSuccess(DockOutcome.UNAVAILABLE.code), restored.response)
        assertEquals(1, opens)
        assertIs<ProgramAddonDispatch.Pending>(host.dispatch(request))
        assertEquals(emptyList(), host.poll(1))
        assertEquals(HostResponse.IntSuccess(DockOutcome.SUCCESS.code), host.poll(1).single().response)
        assertEquals(2, closes)
        assertEquals(emptyList(), host.poll(1))
    }
}
