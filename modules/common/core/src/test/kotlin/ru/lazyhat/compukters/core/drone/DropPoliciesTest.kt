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
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DropPoliciesTest {
    @Test
    fun `item tags use live membership and exclusions always win`() {
        val registry = DropPolicies()
        val key = registry.register(1, "+\n+#c:ores\n+m:stone\n-#m:trash\n-m:dirt")
        val filter = requireNotNull(DropPolicies.restore(registry.save(), setOf(1L), listOf(1L)).lookup(1, key))
        assertFalse(filter.accepts("m:ore"))
        assertTrue(filter.accepts("m:ore") { listOf("c:ores").iterator() })
        assertFalse(filter.accepts("m:dirt") { listOf("c:ores").iterator() })
        assertFalse(filter.accepts("m:ore") { listOf("c:ores", "m:trash").iterator() })
        assertFalse(filter.accepts("m:stone") { listOf("m:trash").iterator() })
        assertTrue(filter.accepts("m:stone"))
        assertEquals(-1, registry.register(1, "*\n-##m:ore"))
        assertEquals(-1, registry.register(1, "+\n+#"))
    }

    @Test
    fun `filters enforce limits precedence and exact process ownership`() {
        val registry = DropPolicies()
        val key = registry.register(1, "+\n+m:stone\n+m:dirt\n-m:dirt")
        val filter = requireNotNull(registry.lookup(1, key))
        assertTrue(filter.accepts("m:stone"))
        assertFalse(filter.accepts("m:dirt"))
        assertFalse(filter.accepts("m:other"))
        assertTrue(requireNotNull(registry.lookup(2, 0)).accepts("m:stone"))
        assertFalse(requireNotNull(registry.lookup(2, Int.MAX_VALUE)).accepts("m:stone"))
        assertEquals(null, registry.lookup(2, key))
        registry.close(2, key)
        assertEquals(filter, registry.lookup(1, key))
        registry.close(1, key)
        registry.close(1, key)
        assertEquals(null, registry.lookup(1, key))
        for (invalid in listOf("", "*\n+a:b", "*\n-id", "+\n+a:b\n+a:b", "+\n+a:B")) {
            assertEquals(-1, registry.register(1, invalid))
        }
        assertEquals(0, registry.register(1, "*".repeat(16385)))
        repeat(16) { assertTrue(registry.register(1, "*") > key) }
        assertEquals(0, registry.register(1, "*"))
        val snapshot = registry.save()
        assertFails { DropPolicies.restore(snapshot + 0.toByte(), setOf(1L), listOf(1L)) }
        assertFails { DropPolicies.restore(snapshot, emptySet(), emptyList()) }
        val restored = DropPolicies.restore(snapshot, setOf(1L), emptyList())
        assertEquals(null, restored.lookup(1, key + 1))
        assertTrue(restored.register(1, "*") > key + 16)
    }

    @Test
    fun `hibernation cancels an unfinished dig exactly once without replaying it on restore`() {
        var cancellations = 0
        var advances = 0
        val arm =
            ManipulatorHost { click ->
                requireNotNull(click?.mining).work =
                    object : MiningWork {
                        override fun advance(): ArmStatus? {
                            advances++
                            return null
                        }

                        override fun cancel() {
                            cancellations++
                        }
                    }
                ArmStatus.SUCCESS
            }
        val host = programScopedAddonHostOf(listOf(arm)) { programAddonHostOf(emptyList()) }
        host.reset()
        host.programStarted(1)
        val request = ProgramAddonRequest(VmHostRequestIdentity(1, 1), arm.schema.identity, 5, listOf(0, 1, 0).map { VmValue.I32(it) }, 1)
        assertEquals(ProgramAddonDispatch.Pending, host.dispatch(request))
        assertTrue(host.poll(1).isEmpty())
        val saved = host.checkpoint()
        host.close()
        assertEquals(1, cancellations)
        host.restoreCheckpoint(saved, listOf(0L, 1L))
        assertEquals(1L, arm.owner)
        assertTrue(host.poll(1).isEmpty())
        host.close()
        assertEquals(1, advances)
        assertEquals(1, cancellations)
    }

    @Test
    fun `checkpoint preserves policy IDs and pending mine ends exactly once or cancels on stop`() {
        var ends = 0
        val arm =
            ManipulatorHost { click ->
                val order = requireNotNull(click?.mining)
                check(!order.filter.accepts("m:dirt"))
                order.work =
                    object : MiningWork {
                        var ready = false

                        override fun advance(): ArmStatus? {
                            if (ready) return ArmStatus.SUCCESS
                            ready = true
                            return null
                        }

                        override fun cancel() {
                            ends++
                        }
                    }
                ArmStatus.SUCCESS
            }
        val host = programScopedAddonHostOf(listOf(arm)) { programAddonHostOf(emptyList()) }
        host.reset()
        host.programStarted(1)
        host.programStarted(2)
        val identity = VmHostRequestIdentity(1, 2)

        fun call(
            pid: Long,
            op: Int,
            vararg args: VmValue,
        ) = host.dispatch(ProgramAddonRequest(identity, arm.schema.identity, op, args.toList(), pid))

        fun mine(pid: Long) = call(pid, 5, VmValue.I32(0), VmValue.I32(1), VmValue.I32(1))

        fun completed(code: Int) = ProgramAddonDispatch.Completed(HostResponse.IntSuccess(code))
        assertEquals(completed(1), call(1, 3, VmValue.StringValue("*\n-m:dirt")))
        val checkpoint = host.checkpoint()
        host.reset()
        host.restoreCheckpoint(checkpoint, listOf(0L, 1L, 2L))
        assertEquals(completed(9), mine(2))
        assertEquals(ProgramAddonDispatch.Pending, mine(1))
        assertEquals(completed(7), mine(2))
        assertTrue(host.poll(1).isEmpty())
        val done = host.poll(1).single()
        assertEquals(identity, done.identity)
        assertEquals(HostResponse.IntSuccess(0), done.response)
        assertTrue(host.poll(1).isEmpty())
        assertEquals(1, ends)
        assertEquals(ProgramAddonDispatch.Pending, mine(1))
        host.programStopped(1)
        assertTrue(host.poll(1).isEmpty())
        assertEquals(2, ends)
        assertEquals(null, arm.owner)
        assertEquals(completed(9), mine(2))
    }
}
