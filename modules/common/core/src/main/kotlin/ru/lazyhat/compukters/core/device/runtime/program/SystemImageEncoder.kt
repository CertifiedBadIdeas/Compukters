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

package ru.lazyhat.compukters.core.device.runtime.program

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Encodes the writable OS distribution for installation by the VM. */
object SystemImageEncoder {
    fun encode(
        programs: List<Pair<String, ByteArray>>,
        autostartNetd: Boolean = true,
    ): ByteArray {
        val entries = mutableListOf<Entry>()
        programs.forEach { (path, artifact) ->
            require(artifact.isNotEmpty()) { "system program $path must not be empty" }
            require(artifact.size <= MAXIMUM_PROGRAM_BYTES) {
                "system program $path exceeds $MAXIMUM_PROGRAM_BYTES bytes"
            }
            entries.add(Entry(path, FILE_KIND, EXECUTABLE_FLAG, artifact))
        }
        if (programs.any { it.first == "/boot/init" } && programs.any { it.first == "/bin/netd" }) {
            entries.add(Entry("/etc", DIRECTORY_KIND, INITIAL_ONLY))
            entries.add(Entry("/etc/services", DIRECTORY_KIND, INITIAL_ONLY))
            entries.add(Entry("/etc/autostart", DIRECTORY_KIND, INITIAL_ONLY))
            entries.add(Entry("/etc/services/netd.toml", FILE_KIND, INITIAL_ONLY, NETD_SERVICE))
            if (autostartNetd) entries.add(Entry("/etc/autostart/netd", FILE_KIND, INITIAL_ONLY))
        }
        entries.sortBy { it.path }
        val payloadSize =
            entries.fold(HEADER_BYTES) { size, (path, _, _, artifact) ->
                Math.addExact(size, ENTRY_FIXED_BYTES + path.encodeToByteArray().size + artifact.size)
            }
        val buffer = ByteBuffer.allocate(payloadSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer
            .put(MAGIC)
            .putShort(VERSION)
            .putShort(0)
            .putInt(entries.size)
        entries.forEach { (pathText, kind, flags, artifact) ->
            val path = pathText.encodeToByteArray()
            buffer
                .putInt(path.size)
                .put(path)
                .put(kind)
                .put(flags)
                .putShort(0)
                .putLong(artifact.size.toLong())
                .put(artifact)
        }
        val payload = buffer.array()
        return payload + MessageDigest.getInstance("SHA-256").digest(payload)
    }

    private data class Entry(
        val path: String,
        val kind: Byte,
        val flags: Byte,
        val content: ByteArray = byteArrayOf(),
    )

    private val NETD_SERVICE = "exec = \"/bin/netd\"\nargs = [\"serve\"]\n".encodeToByteArray()
    private const val INITIAL_ONLY: Byte = 2
    private const val DIRECTORY_KIND: Byte = 1
    private val MAGIC = "CPKTSYS\u0000".encodeToByteArray()
    private const val VERSION: Short = 1
    private const val FILE_KIND: Byte = 2
    private const val EXECUTABLE_FLAG: Byte = 1
    private const val HEADER_BYTES = 16
    private const val ENTRY_FIXED_BYTES = 16
    private const val MAXIMUM_PROGRAM_BYTES = 16 * 1024 * 1024
}
