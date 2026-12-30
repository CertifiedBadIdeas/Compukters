/*
 * The Compukters Developers
 *
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ru.lazyhat.compukters.lang.runtime.vm

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class JniNativeEntryPointIntegrationTest {
    @Test
    fun `advance preserves bounded output and errors across reused native buffers`() {
        val bridge = JniBridge.open(Path.of(requiredProperty("compukter.jni.library")))
        val artifact = Path.of(requiredProperty("compukters.shell.artifact")).readBytes()
        val created = bridge.create(artifact, byteArrayOf(1, 0))
        assertEquals(0, created[0].toInt())
        val handle = ByteBuffer.wrap(created, 1, 8).order(ByteOrder.LITTLE_ENDIAN).long
        val maximum = JniNative.maximumOutcomeBytes().toInt()
        val output = ByteArray(maximum) { 0x55 }
        val written = LongArray(1)
        val retired = LongArray(1)
        try {
            val small = byteArrayOf(0x55)
            assertEquals(10, JniNative.advance(handle, 128, 64, Int.MAX_VALUE, small, written))
            assertEquals(maximum.toLong(), written[0])
            assertContentEquals(byteArrayOf(0x55), small)

            assertTrue(JniNative.advance(0, 128, 64, Int.MAX_VALUE, output, written) != 0)
            assertTrue(output.all { it == 0x55.toByte() })
            assertEquals(0, JniNative.advanceWithRetirementLimit(handle, 128, 64, Int.MAX_VALUE, 0, output, written, retired))
            assertEquals(1L, written[0])
            assertEquals(0L, retired[0])
            assertEquals(0, output[0].toInt())
            assertTrue(output.drop(1).all { it == 0x55.toByte() })
        } finally {
            bridge.close(handle)
        }
    }

    @Test
    fun `JNI preserves uncaught exception class message and source stack`() {
        val bridge = JniBridge.open(Path.of(requiredProperty("compukter.jni.library")))
        val artifact = Path.of(requiredProperty("compukters.exceptions.artifact")).readBytes()
        VmSession.open(artifact, bridge).use { session ->
            var outcome: VmOutcome = VmOutcome.SliceExhausted
            repeat(1000) {
                if (outcome == VmOutcome.SliceExhausted) outcome = session.advance(64, 64, Int.MAX_VALUE)
            }
            val failure = assertIs<VmOutcome.UncaughtException>(outcome)
            assertTrue("kotlin.IllegalArgumentException: bad argument" in failure.diagnostic, failure.diagnostic)
            assertTrue("fail" in failure.diagnostic && "main" in failure.diagnostic, failure.diagnostic)
            assertEquals(failure, session.advance(64, 64, Int.MAX_VALUE))
        }
    }

    @Test
    fun `every Java 21 JNI entry point resolves against ABI v23 adapter`() {
        JniBridge.open(Path.of(requiredProperty("compukter.jni.library")))
        val bytes = ByteArray(0)
        val output = ByteArray(1)
        val id = ByteArray(16)
        val invalidLimits = byteArrayOf(0xff.toByte())
        val written = LongArray(1)
        val candidate = LongArray(1)
        val capabilitySchemas = byteArrayOf(1, 0)

        assertEquals(31, JniNative.abiVersion())
        assertTrue(JniNative.maximumOutcomeBytes() > 0)
        assertTrue(JniNative.maximumCreateBytes() > 0)
        statuses(
            JniNative.verifyArtifact(bytes),
            JniNative.storeOpen(bytes, invalidLimits, output, written),
            JniNative.storeHealth(0, output, written),
            JniNative.storeDurableGeneration(0, id, output, written),
            JniNative.storeFlush(0, id, 0),
            JniNative.storeTombstone(0, id),
            JniNative.storeRecover(0, id),
            JniNative.storeSelectRoot(0, id, id),
            JniNative.storeClose(0),
            JniNative.checkpointSave(0, 0, id, bytes),
            JniNative.checkpointSaveGroup(0, bytes),
            JniNative.checkpointRestoreWithRam(0, id, bytes, capabilitySchemas, 256 * 1024, output, written),
            JniNative.checkpointDiscard(0, id),
            JniNative.checkpointHostSize(0, written),
            JniNative.checkpointHostCopy(0, output, written),
            JniNative.createWithRam(bytes, capabilitySchemas, 256 * 1024, output, written),
            JniNative.createInStoreWithRam(0, id, bytes, bytes, capabilitySchemas, 256 * 1024, output, written),
            JniNative.createBootInStoreWithRam(0, id, bytes, capabilitySchemas, 256 * 1024, output, written),
            JniNative.close(0),
            JniNative.submitRedstoneInput(0, 0),
            JniNative.confirmRedstoneOutput(0, 0),
            JniNative.verifyForDeploy(0, bytes, candidate),
            JniNative.deploymentCandidateClose(0),
            JniNative.executableRevision(0, bytes, output, written),
            JniNative.deploy(0, 0, bytes, 0, 0, output, written),
            JniNative.submitCanonicalLine(0, charArrayOf()),
            JniNative.filesystemGeneration(0, output, written),
            JniNative.resourceSnapshot(0, output, written),
            JniNative.filesystemStat(0, bytes, output, written),
            JniNative.filesystemList(0, bytes, bytes, 1, output, written),
            JniNative.filesystemRead(0, bytes, 0, 1, 0, output, written),
            JniNative.advance(0, 1, 1, 1, output, written),
            JniNative.advanceWithRetirementLimit(0, 1, 1, 1, 1, output, written, LongArray(1)),
            JniNative.compilationRequestSize(0, 0, written),
            JniNative.compilationRequestCopy(0, 0, output, written),
            JniNative.compilationComplete(0, 0, 0, bytes),
            JniNative.resumeUnit(0, 1, 0),
            JniNative.resumeInt(0, 1, 0, Int.MIN_VALUE),
            JniNative.resumeFloatBits(0, 1, 0, (-0.0f).toBits()),
            JniNative.resumeBool(0, 1, 0, false),
            JniNative.resumeString(0, 1, 0, charArrayOf()),
            JniNative.resumeValue(0, 1, 0, byteArrayOf(1, 2, 0, 0, 0, 0, 0, 0, 0, 0)),
            JniNative.resumeFailure(0, 1, 0, 0, byteArrayOf(1)),
            JniNative.terminalCommit(0),
            JniNative.terminalFullState(0, output, written),
            JniNative.terminalChangesSince(0, 0, output, written),
            JniNative.terminalKey(0, 0, 0, 0),
            JniNative.terminalText(0, intArrayOf()),
        )
    }

    private fun statuses(vararg values: Int) {
        values.forEach { assertTrue(it in 0..42, "unexpected FFI status $it") }
    }

    private fun requiredProperty(name: String): String = requireNotNull(System.getProperty(name)) { "missing $name test property" }
}
