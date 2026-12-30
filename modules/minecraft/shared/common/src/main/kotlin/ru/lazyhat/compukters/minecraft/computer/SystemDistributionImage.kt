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

import ru.lazyhat.compukters.core.device.runtime.program.SystemImageEncoder
import ru.lazyhat.compukters.lang.runtime.fs.VmSystemImage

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
                SystemProgramImage.net(),
                SystemProgramImage.remote(),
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
        netArtifact: ByteArray,
        remoteArtifact: ByteArray,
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
                "/bin/net" to netArtifact,
                "/bin/remote" to remoteArtifact,
            )
        return SystemImageEncoder.encode(programs)
    }
}
