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

package ru.lazyhat.compukters.minecraft.peripheral

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import ru.lazyhat.compukters.minecraft.computer.ComputerAddonHosts
import ru.lazyhat.compukters.minecraft.computer.ComputerPeripheralIdentity

internal object PeripheralDeviceNames {
    fun hasContact(
        level: ServerLevel,
        position: BlockPos,
        face: Direction,
        expected: PeripheralDeviceIdentity,
    ): Boolean {
        check(level.server.isSameThread) { "peripheral names must be changed on the server thread" }
        if (expected.dimension != level.dimension().toString()) return false
        if (ru.lazyhat.compukters.minecraft.display.AttachedDisplaySurfaces
                .at(level, position, face) != null
        ) {
            return expected.providerId == "compukters-display" && expected.anchor == position && expected.deviceKey == "text"
        }
        return ComputerAddonHosts.hasPeripheralContact(
            level,
            position,
            face,
            ComputerPeripheralIdentity(expected.providerId, expected.anchor, expected.deviceKey),
        )
    }

    fun resolveContact(
        level: ServerLevel,
        position: BlockPos,
        contactedFace: Direction,
    ): List<PeripheralDeviceIdentity> {
        check(level.server.isSameThread) { "peripheral names must be changed on the server thread" }
        val dimension = level.dimension().toString()
        ru.lazyhat.compukters.minecraft.display.AttachedDisplaySurfaces.at(level, position, contactedFace)?.let {
            return listOf(PeripheralDeviceIdentity("compukters-display", dimension, position.immutable(), "text"))
        }
        return ComputerAddonHosts.resolvePeripheralContact(level, position, contactedFace).map { device ->
            PeripheralDeviceIdentity(device.providerId, dimension, device.anchor.immutable(), device.deviceKey)
        }
    }

    fun setName(
        level: ServerLevel,
        identity: PeripheralDeviceIdentity,
        name: String,
    ): String {
        val screen =
            ru.lazyhat.compukters.minecraft.display.DisplayNames
                .surface(level, identity)
        if (screen != null) {
            val normalized = normalizePeripheralName(name)
            ru.lazyhat.compukters.minecraft.display.DisplayNames
                .rename(level, screen.id, normalized)
            return normalized
        }
        val member = PeripheralNetworkAccess.member(level, identity)
        if (member == null) return PeripheralDeviceNameStorage.get(level).setName(identity, name)
        val normalized = normalizePeripheralName(name)
        val storage = PeripheralNetworkStorage.get(level)
        storage.directory.setName(member.instance, identity, normalized)
        storage.setDirty()
        return normalized
    }

    fun clearName(
        level: ServerLevel,
        identity: PeripheralDeviceIdentity,
    ): String? {
        val screen =
            ru.lazyhat.compukters.minecraft.display.DisplayNames
                .surface(level, identity)
        if (screen != null) {
            val old = screen.name
            ru.lazyhat.compukters.minecraft.display.DisplayNames
                .rename(level, screen.id, null)
            return old
        }
        val member = PeripheralNetworkAccess.member(level, identity)
        if (member == null) return PeripheralDeviceNameStorage.get(level).clearName(identity)
        val storage = PeripheralNetworkStorage.get(level)
        storage.directory.setName(member.instance, identity, null)
        storage.setDirty()
        return member.name
    }
}

enum class ComputerPeripheralLookupStatus {
    FOUND,
    MISSING,
    AMBIGUOUS,
    INVALID_NAME,
    TOPOLOGY_LIMIT_EXCEEDED,
}

data class ComputerPeripheralLookupResult(
    val status: ComputerPeripheralLookupStatus,
    val identity: ComputerPeripheralIdentity? = null,
) {
    init {
        require((status == ComputerPeripheralLookupStatus.FOUND) == (identity != null)) {
            "only a found peripheral lookup may carry an identity"
        }
    }
}

object ComputerPeripheralLookup {
    @JvmStatic
    fun find(
        level: ServerLevel,
        computerPosition: BlockPos,
        providerId: String,
        requestedName: String,
    ): ComputerPeripheralLookupResult {
        val discovery = PeripheralWorldDiscovery.discover(level, computerPosition)
        if (providerId == "compukters-display" && discovery is PeripheralDiscovery.Complete) {
            return runCatching {
                ru.lazyhat.compukters.minecraft.display.DisplayNames
                    .lookup(level, requestedName, discovery.contacts)
            }.getOrElse { ComputerPeripheralLookupResult(ComputerPeripheralLookupStatus.INVALID_NAME) }
        }
        return lookupComputerPeripheral(
            providerId,
            requestedName,
            discovery,
            PeripheralNetworkAccess.names(level, (discovery as? PeripheralDiscovery.Complete)?.contacts.orEmpty()),
        )
    }

    @JvmStatic
    fun isReachable(
        level: ServerLevel,
        computerPosition: BlockPos,
        identity: ComputerPeripheralIdentity,
    ): Boolean {
        check(level.server.isSameThread)
        val expected =
            PeripheralDeviceIdentity(identity.providerId, level.dimension().toString(), identity.anchor.immutable(), identity.deviceKey)
        val direct =
            Direction.entries.any { direction ->
                val adjacent = computerPosition.relative(direction)
                level.hasChunkAt(adjacent) && PeripheralDeviceNames.hasContact(level, adjacent, direction.opposite, expected)
            }
        if (direct) return true
        return PeripheralNetworkAccess.network(level, computerPosition)?.members.orEmpty().any { member ->
            // A display member represents a surface and may resolve to any of its panels.
            // Other members always resolve to their exact stored identity.
            val candidate =
                if (expected.providerId == "compukters-display") {
                    member.identity.providerId == expected.providerId
                } else {
                    member.identity == expected
                }
            candidate && PeripheralNetworkAccess.reachableIdentity(level, computerPosition, member, expected.anchor) == expected
        }
    }
}

object ComputerPeripheralNames {
    @JvmStatic
    fun setName(
        level: ServerLevel,
        identity: ComputerPeripheralIdentity,
        requestedName: String,
    ): String =
        PeripheralDeviceNames.setName(
            level,
            PeripheralDeviceIdentity(
                identity.providerId,
                level.dimension().toString(),
                identity.anchor.immutable(),
                identity.deviceKey,
            ),
            requestedName,
        )
}

internal fun lookupComputerPeripheral(
    providerId: String,
    requestedName: String,
    discovery: PeripheralDiscovery,
    directory: PeripheralDeviceDirectory,
): ComputerPeripheralLookupResult {
    val reachable =
        when (discovery) {
            PeripheralDiscovery.LimitExceeded -> {
                return ComputerPeripheralLookupResult(ComputerPeripheralLookupStatus.TOPOLOGY_LIMIT_EXCEEDED)
            }

            is PeripheralDiscovery.Complete -> {
                discovery.contacts.filter { identity -> identity.providerId == providerId }
            }
        }
    val lookup =
        try {
            directory.lookup(requestedName, reachable)
        } catch (_: IllegalArgumentException) {
            return ComputerPeripheralLookupResult(ComputerPeripheralLookupStatus.INVALID_NAME)
        }
    return when (lookup) {
        PeripheralNameLookup.Missing -> {
            ComputerPeripheralLookupResult(ComputerPeripheralLookupStatus.MISSING)
        }

        is PeripheralNameLookup.Ambiguous -> {
            ComputerPeripheralLookupResult(ComputerPeripheralLookupStatus.AMBIGUOUS)
        }

        is PeripheralNameLookup.Found -> {
            ComputerPeripheralLookupResult(
                ComputerPeripheralLookupStatus.FOUND,
                ComputerPeripheralIdentity(
                    lookup.identity.providerId,
                    lookup.identity.anchor,
                    lookup.identity.deviceKey,
                ),
            )
        }
    }
}

internal sealed interface PeripheralDiscovery {
    data class Complete(
        val contacts: Set<PeripheralDeviceIdentity>,
    ) : PeripheralDiscovery

    data object LimitExceeded : PeripheralDiscovery
}

internal object PeripheralWorldDiscovery {
    private const val MAX_CONTACTS = 1024

    fun discover(
        level: ServerLevel,
        computerPosition: BlockPos,
    ): PeripheralDiscovery {
        check(level.server.isSameThread) { "peripheral discovery must run on the server thread" }
        val contacts = linkedSetOf<PeripheralDeviceIdentity>()
        for (direction in Direction.entries) {
            val position = computerPosition.relative(direction)
            if (!level.hasChunkAt(position)) continue
            contacts.addAll(PeripheralDeviceNames.resolveContact(level, position, direction.opposite))
            if (contacts.size > MAX_CONTACTS) return PeripheralDiscovery.LimitExceeded
        }
        val network = PeripheralNetworkAccess.network(level, computerPosition)
        for (member in network?.members.orEmpty()) {
            val identity = PeripheralNetworkAccess.reachableIdentity(level, computerPosition, member) ?: continue
            contacts.add(identity)
            if (contacts.size > MAX_CONTACTS) return PeripheralDiscovery.LimitExceeded
        }
        return PeripheralDiscovery.Complete(contacts)
    }

    fun discoverFromDevice(
        level: ServerLevel,
        contactedPosition: BlockPos,
    ): Set<PeripheralDeviceIdentity> {
        check(level.server.isSameThread) { "peripheral discovery must run on the server thread" }
        return PeripheralNetworkAccess
            .network(level, contactedPosition)
            ?.members
            .orEmpty()
            .filterNot { it.isComputer }
            .mapTo(linkedSetOf()) { it.identity }
    }
}
