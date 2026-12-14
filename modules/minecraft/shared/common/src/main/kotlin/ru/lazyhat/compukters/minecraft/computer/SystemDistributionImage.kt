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

package ru.lazyhat.compukters.minecraft.computer

import ru.lazyhat.compukters.lang.runtime.fs.VmSystemImage
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal object SystemDistributionImage {
    fun packaged(): VmSystemImage = packagedImage

    private val packagedImage: VmSystemImage by lazy {
        VmSystemImage.of(
            encodePrograms(
                SystemProgramImage.boot(),
                SystemProgramImage.shell(),
                SystemProgramImage.kotlinc(),
                SystemProgramImage.edit(),
                SystemProgramImage.vmbench(),
                SystemProgramImage.cmatrix(),
                SystemProgramImage.netd(),
            ),
        )
    }

    fun encodePrograms(
        bootArtifact: ByteArray,
        shellArtifact: ByteArray,
        kotlincArtifact: ByteArray,
        editArtifact: ByteArray,
        vmbenchArtifact: ByteArray,
        cmatrixArtifact: ByteArray,
        netdArtifact: ByteArray,
    ): ByteArray {
        val programs =
            listOf(
                "/boot/init" to bootArtifact,
                "/bin/shell" to shellArtifact,
                "/bin/kotlinc" to kotlincArtifact,
                "/bin/edit" to editArtifact,
                "/bin/vmbench" to vmbenchArtifact,
                "/bin/cmatrix" to cmatrixArtifact,
                "/bin/netd" to netdArtifact,
            ).sortedBy { it.first }
        programs.forEach { (path, artifact) ->
            require(artifact.isNotEmpty()) { "system program $path must not be empty" }
            require(artifact.size <= MAXIMUM_PROGRAM_BYTES) {
                "system program $path exceeds $MAXIMUM_PROGRAM_BYTES bytes"
            }
        }
        val payloadSize =
            programs.fold(HEADER_BYTES) { size, (path, artifact) ->
                Math.addExact(size, ENTRY_FIXED_BYTES + path.encodeToByteArray().size + artifact.size)
            }
        val buffer = ByteBuffer.allocate(payloadSize).order(ByteOrder.LITTLE_ENDIAN)
        buffer
            .put(MAGIC)
            .putShort(VERSION)
            .putShort(0)
            .putInt(programs.size)
        programs.forEach { (pathText, artifact) ->
            val path = pathText.encodeToByteArray()
            buffer
                .putInt(path.size)
                .put(path)
                .put(FILE_KIND)
                .put(EXECUTABLE_FLAG)
                .putShort(0)
                .putLong(artifact.size.toLong())
                .put(artifact)
        }
        val payload = buffer.array()
        return payload + MessageDigest.getInstance("SHA-256").digest(payload)
    }

    private val MAGIC = "CPKTSYS\u0000".encodeToByteArray()
    private const val VERSION: Short = 1
    private const val FILE_KIND: Byte = 2
    private const val EXECUTABLE_FLAG: Byte = 1
    private const val HEADER_BYTES = 16
    private const val ENTRY_FIXED_BYTES = 16
    private const val MAXIMUM_PROGRAM_BYTES = 16 * 1024 * 1024
}
