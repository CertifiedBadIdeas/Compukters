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

package ru.lazyhat.compukters.core.network

import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostOperationSchema
import ru.lazyhat.compukters.lang.runtime.capability.HostValueType
import ru.lazyhat.compukters.lang.runtime.vm.CapabilityIdentity
import ru.lazyhat.compukters.lang.runtime.vm.FleetTrunk
import ru.lazyhat.compukters.lang.runtime.vm.RadioPosition
import ru.lazyhat.compukters.lang.runtime.vm.RadioTerrain

/** The server samples the loaded segment. Only the native worker handles network operations. */
class WiredNetworkHost(
    delegate: ProgramAddonHost,
    val fabric: WiredFabric,
    private val antenna: () -> RadioPosition? = { null },
    val interfaceRevision: () -> Long = { fabric.revision },
    val interfaces: () -> List<WiredAttachment?>,
) : ProgramAddonHost by delegate {
    /** Sampled once on the server thread before terrain and frame processing. */
    val radio: RadioPosition? get() = antenna()

    override val capabilitySchemas = delegate.capabilitySchemas + SCHEMA

    companion object {
        val SCHEMA =
            HostCapabilitySchema(
                CapabilityIdentity("compukters", "network", 3, 0),
                listOf(
                    HostOperationSchema(emptyList(), HostValueType.BOOL, true),
                    HostOperationSchema(listOf(HostValueType.BYTE_ARRAY), HostValueType.UNIT, true),
                    HostOperationSchema(emptyList(), HostValueType.BYTE_ARRAY, true),
                    HostOperationSchema(emptyList(), HostValueType.I64, true),
                    HostOperationSchema(
                        listOf(HostValueType.I32, HostValueType.I32, HostValueType.BOOL),
                        HostValueType.BYTE_ARRAY,
                        true,
                    ),
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.I64, true),
                    HostOperationSchema(emptyList(), HostValueType.I64, true),
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.I64, true),
                    HostOperationSchema(listOf(HostValueType.I32, HostValueType.BYTE_ARRAY), HostValueType.UNIT, true),
                    HostOperationSchema(listOf(HostValueType.I32, HostValueType.I32), HostValueType.BYTE_ARRAY, true),
                    HostOperationSchema(listOf(HostValueType.I32, HostValueType.I32), HostValueType.I32, true),
                    HostOperationSchema(listOf(HostValueType.I32), HostValueType.I32, true),
                    HostOperationSchema(
                        listOf(HostValueType.I32, HostValueType.I64, HostValueType.I64, HostValueType.I64, HostValueType.I64),
                        HostValueType.I32,
                        true,
                    ),
                    HostOperationSchema(listOf(HostValueType.I32, HostValueType.BYTE_ARRAY), HostValueType.UNIT, true),
                    HostOperationSchema(emptyList(), HostValueType.I32, true),
                    HostOperationSchema(listOf(HostValueType.I32, HostValueType.I32), HostValueType.I32, true),
                    HostOperationSchema(listOf(HostValueType.I32, HostValueType.I64, HostValueType.BYTE_ARRAY), HostValueType.I32, true),
                ),
            )
    }
}

interface WiredFabric : RadioTerrain {
    val revision: Long

    fun trunks(): Collection<FleetTrunk>

    fun traffic(
        segment: Long,
        socket: Int,
        sample: PortTraffic,
    ) {}

    fun lights(
        segment: Long,
        links: Int,
        activity: Int,
    )
}

data class PortTraffic(
    val received: Int,
    val sent: Int,
    val queued: Int,
    val dropped: Int,
) {
    companion object {
        fun decode(word: Long): PortTraffic {
            fun field(shift: Int) = (word ushr shift).toInt() and 65535
            return PortTraffic(field(0), field(16), field(32), field(48))
        }
    }
}

data class WiredAttachment(
    val segment: Long,
    val branch: Int,
    val directStart: Boolean = false,
    val indicator: (Int) -> Unit,
)
