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

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import ru.lazyhat.compukters.addon.api.AddonCapabilitySchema
import ru.lazyhat.compukters.addon.api.AddonCapabilityValueType
import ru.lazyhat.compukters.addon.api.AddonGuestApiBundle
import ru.lazyhat.compukters.addon.api.AddonGuestApiCatalog
import ru.lazyhat.compukters.addon.api.AddonRecordSchema
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.core.device.runtime.peripheral.PeripheralProgramHost
import ru.lazyhat.compukters.core.device.runtime.program.programAddonHostOf
import ru.lazyhat.compukters.core.device.runtime.program.programScopedAddonHostOf
import ru.lazyhat.compukters.core.device.runtime.program.withCommandBatches
import ru.lazyhat.compukters.core.drone.BlockProbeHost
import ru.lazyhat.compukters.core.drone.CargoHost
import ru.lazyhat.compukters.core.drone.DriveHost
import ru.lazyhat.compukters.core.drone.ManipulatorHost
import ru.lazyhat.compukters.core.network.WiredNetworkHost
import ru.lazyhat.compukters.lang.runtime.capability.HostCapabilitySchema
import ru.lazyhat.compukters.lang.runtime.capability.HostRecordField
import ru.lazyhat.compukters.lang.runtime.capability.HostRecordSchema
import ru.lazyhat.compukters.lang.runtime.capability.HostValueType
import ru.lazyhat.compukters.minecraft.network.ComputerCableMessages
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralContract
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralRuntime
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralWorldPositions
import java.util.concurrent.CopyOnWriteArrayList

fun interface ComputerAddonHostFactory {
    fun create(
        level: ServerLevel,
        position: BlockPos,
        state: BlockState,
    ): ProgramAddonHost?
}

fun interface ComputerPeripheralHostFactory {
    fun create(
        level: ServerLevel,
        position: BlockPos,
        state: BlockState,
        peripherals: ComputerPeripheralRuntime,
    ): ProgramAddonHost?
}

data class ComputerPeripheralIdentity(
    val providerId: String,
    val anchor: BlockPos,
    val deviceKey: String,
)

fun interface ComputerPeripheralProvider {
    fun resolve(
        level: ServerLevel,
        position: BlockPos,
        contactedFace: Direction,
    ): ComputerPeripheralIdentity?
}

/** Optional presentation geometry, separate from canonical peripheral identity. */
interface ComputerPeripheralGeometryProvider : ComputerPeripheralProvider {
    fun bounds(
        level: ServerLevel,
        position: BlockPos,
        contactedFace: Direction,
    ): AABB?
}

internal data class ComputerPeripheralGeometry(
    val identity: ComputerPeripheralIdentity,
    val bounds: AABB?,
)

object ComputerAddonHosts {
    private val registrations = CopyOnWriteArrayList<Registration>()
    private var guestApiCatalog = AddonGuestApiCatalog.empty()

    @Synchronized
    fun register(
        factory: ComputerAddonHostFactory,
        guestApiBundles: List<AddonGuestApiBundle> = emptyList(),
        registrationIdentity: Any = factory,
        peripheralProvider: ComputerPeripheralProvider? = null,
    ) {
        require(registrations.none { it.identity == registrationIdentity }) {
            "computer addon host factory is already registered"
        }
        val updatedCatalog = AddonGuestApiCatalog.of(guestApiCatalog.bundles + guestApiBundles)
        registrations +=
            Registration(
                ComputerPeripheralHostFactory { level, position, state, _ -> factory.create(level, position, state) },
                guestApiBundles,
                registrationIdentity,
                peripheralProvider,
                emptyList(),
            )
        guestApiCatalog = updatedCatalog
    }

    @Synchronized
    fun registerPeripheral(
        factory: ComputerPeripheralHostFactory,
        guestApiBundles: List<AddonGuestApiBundle> = emptyList(),
        registrationIdentity: Any = factory,
        peripheralProvider: ComputerPeripheralProvider,
        contracts: List<ComputerPeripheralContract<*>>,
    ) {
        require(registrations.none { it.identity == registrationIdentity }) { "computer addon host factory is already registered" }
        val ids = registrations.flatMap { it.contracts }.map { it.id } + contracts.map { it.id }
        require(ids.distinct().size == ids.size) { "peripheral contract id is already registered" }
        val updatedCatalog = AddonGuestApiCatalog.of(guestApiCatalog.bundles + guestApiBundles)
        registrations += Registration(factory, guestApiBundles, registrationIdentity, peripheralProvider, contracts.toList())
        guestApiCatalog = updatedCatalog
    }

    @Synchronized
    fun availableGuestApiCatalog(): AddonGuestApiCatalog = guestApiCatalog

    internal fun peripheralLookupTypes(
        providerId: String,
        deviceKey: String,
    ): List<String> =
        registrations
            .flatMap { it.contracts }
            .filter { it.providerId == providerId && it.deviceKey == deviceKey }
            .mapNotNull { it.guestLookupType }
            .distinct()
            .take(8)

    internal fun resolvePeripheralContact(
        level: ServerLevel,
        position: BlockPos,
        contactedFace: Direction,
    ): List<ComputerPeripheralIdentity> {
        check(level.server.isSameThread) { "peripheral contacts must be resolved on the server thread" }
        return registrations.mapNotNull { registration ->
            val provider = registration.peripheralProvider ?: return@mapNotNull null
            try {
                provider.resolve(level, position, contactedFace)
            } catch (_: Exception) {
                null
            }
        }
    }

    internal fun hasPeripheralContact(
        level: ServerLevel,
        position: BlockPos,
        contactedFace: Direction,
        expected: ComputerPeripheralIdentity,
    ): Boolean {
        check(level.server.isSameThread) { "peripheral contacts must be resolved on the server thread" }
        var found = false
        for (registration in registrations) {
            val provider = registration.peripheralProvider ?: continue
            val identity =
                try {
                    provider.resolve(level, position, contactedFace)
                } catch (_: Exception) {
                    null
                }
            if (identity == expected) found = true
        }
        return found
    }

    internal fun resolvePeripheralGeometry(
        level: ServerLevel,
        position: BlockPos,
        contactedFace: Direction,
    ): List<ComputerPeripheralGeometry> {
        check(level.server.isSameThread) { "peripheral geometry must be resolved on the server thread" }
        return registrations.mapNotNull { registration ->
            val provider = registration.peripheralProvider ?: return@mapNotNull null
            val identity = runCatching { provider.resolve(level, position, contactedFace) }.getOrNull() ?: return@mapNotNull null
            val bounds =
                runCatching {
                    (provider as? ComputerPeripheralGeometryProvider)?.bounds(
                        level,
                        position,
                        contactedFace,
                    )
                }.getOrNull()
            ComputerPeripheralGeometry(identity, bounds)
        }
    }

    internal fun create(binding: ComputerWorldBinding): WiredNetworkHost {
        val level = binding.level
        // Capture registrations for this computer; each program owns fresh host state for the same context.
        val factories = registrations.toList()
        val delegate =
            programScopedAddonHostOf(
                listOf(
                    DriveHost(DroneDrive(binding)::execute),
                    BlockProbeHost(DroneProbe(binding)::read),
                    ManipulatorHost(DroneManipulator(binding)::execute),
                    CargoHost {
                        check(level.server.isSameThread)
                        val body = level.getBlockEntity(binding.position) as? ComputerBlockEntity
                        body?.computer?.takeIf { it.binding === binding }?.cargo
                    },
                ),
            ) {
                val position = binding.position
                val state = binding.state
                val peripherals =
                    ComputerPeripheralRuntime(level, position, state.getValue(ComputerBlock.FACING), factories.flatMap { it.contracts })
                val hosts =
                    mutableListOf<ProgramAddonHost>(
                        PeripheralProgramHost(peripherals.session),
                        ru.lazyhat.compukters.core.input.KeyboardProgramHost(
                            ru.lazyhat.compukters.minecraft.input.ComputerKeyboard.endpoint(
                                level.getBlockEntity(position) as ComputerBlockEntity,
                            ),
                        ),
                    )
                try {
                    factories.forEach { registration ->
                        registration.factory.create(level, position, state, peripherals)?.let { host ->
                            hosts += host
                            requireAddonCapabilitySchemas(registration.guestApiBundles, host.capabilitySchemas)
                        }
                    }
                    binding.track(withCommandBatches(programAddonHostOf(hosts)))
                } catch (failure: Throwable) {
                    hosts.asReversed().forEach { host -> runCatching(host::close).onFailure(failure::addSuppressed) }
                    throw failure
                }
            }
        // Release the schema probe. Only processes that actually use a world host pin the housing.
        delegate.reset()
        return WiredNetworkHost(
            delegate,
            ComputerCableMessages.fabric(level),
            binding.antenna::sample,
            { ComputerCableMessages.interfaceRevision(level, binding.position) },
            { ComputerCableMessages.interfaces(level, binding.position) },
        )
    }

    private data class Registration(
        val factory: ComputerPeripheralHostFactory,
        val guestApiBundles: List<AddonGuestApiBundle>,
        val identity: Any,
        val peripheralProvider: ComputerPeripheralProvider?,
        val contracts: List<ComputerPeripheralContract<*>>,
    )
}

internal fun requireAddonCapabilitySchemas(
    bundles: List<AddonGuestApiBundle>,
    schemas: List<HostCapabilitySchema>,
) {
    val actual = schemas.associateBy(::capabilityKey)
    bundles.flatMap(AddonGuestApiBundle::capabilitySchemas).forEach { expected ->
        require(actual[capabilityKey(expected)] == expected.toHostSchema()) {
            "addon host does not provide registered capability ${expected.identity.namespace}:${expected.identity.name}"
        }
    }
}

private fun capabilityKey(schema: HostCapabilitySchema) = Triple(schema.identity.namespace, schema.identity.name, schema.identity.abiMajor)

private fun capabilityKey(schema: AddonCapabilitySchema) = Triple(schema.identity.namespace, schema.identity.name, schema.identity.abiMajor)

private fun AddonCapabilitySchema.toHostSchema(): HostCapabilitySchema =
    HostCapabilitySchema(
        ru.lazyhat.compukters.lang.runtime.vm.CapabilityIdentity(
            identity.namespace,
            identity.name,
            identity.abiMajor,
            identity.abiMinor,
        ),
        operations.map { operation ->
            ru.lazyhat.compukters.lang.runtime.capability.HostOperationSchema(
                operation.arguments.map { argument -> argument.toHostValueType() },
                operation.result.toHostValueType(),
                operation.asynchronous,
                operation.resultRecord?.toHostRecordSchema(),
            )
        },
    )

private fun AddonCapabilityValueType.toHostValueType(): HostValueType = HostValueType.valueOf(name)

private fun AddonRecordSchema.toHostRecordSchema(): HostRecordSchema =
    HostRecordSchema(
        typeName,
        fields.map { field ->
            HostRecordField(
                field.name,
                field.type.toHostValueType(),
                field.record?.toHostRecordSchema(),
            )
        },
    )

internal class ComputerWorldBinding(
    val level: ServerLevel,
    position: BlockPos,
    state: BlockState,
) {
    var position = position.immutable()
        private set
    var state = state
        private set
    private var sessions = 0
    val pinned get() = sessions != 0
    val antenna = RadioAntenna(ComputerCableMessages.radioWorld(level), position) { PeripheralWorldPositions.project(level, it) }
    val host = ComputerAddonHosts.create(this)

    fun move(
        position: BlockPos,
        state: BlockState,
    ) {
        this.position = position.immutable()
        this.state = state
        antenna.move(position)
    }

    fun track(delegate: ProgramAddonHost): ProgramAddonHost {
        sessions++
        return object : ProgramAddonHost by delegate {
            private var released = false

            override fun close() {
                if (released) return
                released = true
                delegate.close()
                sessions--
            }
        }
    }

    companion object {
        fun wired(
            level: ServerLevel,
            position: BlockPos,
        ): Boolean {
            val book =
                ru.lazyhat.compukters.minecraft.network.EthernetStorage
                    .get(level)
            return (0..1).any { socket ->
                book.at(
                    ru.lazyhat.compukters.core.network
                        .EthernetJack(position.asLong(), socket, false),
                ) != null
            }
        }
    }
}
