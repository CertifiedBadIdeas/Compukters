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

package ru.lazyhat.compukters.api.addon.minecraft

import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ItemLike
import net.minecraft.world.phys.AABB
import ru.lazyhat.compukters.addon.api.AddonGuestApiBundle
import ru.lazyhat.compukters.api.addon.AddonCallResult
import ru.lazyhat.compukters.api.addon.AddonDeviceControl
import ru.lazyhat.compukters.api.addon.ProgramAddonHost
import ru.lazyhat.compukters.api.addon.addonCompleted
import ru.lazyhat.compukters.api.addon.addonFailed
import ru.lazyhat.compukters.core.device.runtime.peripheral.PeripheralFailure
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind
import ru.lazyhat.compukters.minecraft.computer.ComputerAddonCreativeItems
import ru.lazyhat.compukters.minecraft.computer.ComputerAddonHostFactory
import ru.lazyhat.compukters.minecraft.computer.ComputerAddonHosts
import ru.lazyhat.compukters.minecraft.computer.ComputerBlock
import ru.lazyhat.compukters.minecraft.computer.ComputerPeripheralGeometryProvider
import ru.lazyhat.compukters.minecraft.computer.ComputerPeripheralHostFactory
import ru.lazyhat.compukters.minecraft.computer.ComputerPeripheralIdentity
import ru.lazyhat.compukters.minecraft.computer.ComputerPeripheralProvider
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralContract
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralLookup
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralLookupStatus
import ru.lazyhat.compukters.minecraft.peripheral.ComputerPeripheralRuntime
import java.util.function.Supplier

class CompuktersComputerContext internal constructor(
    val level: ServerLevel,
    val position: BlockPos,
    private val facing: Direction,
    private val providerId: String,
    private val peripherals: ComputerPeripheralRuntime? = null,
    private val contracts: Map<CompuktersPeripheralContract<*>, ComputerPeripheralContract<*>> = emptyMap(),
) : AddonDeviceControl {
    private val controls = contracts.values.associateBy { it.id }

    /** Whether this program currently drives a device provided by this addon. */
    val hasDeviceControl: Boolean
        get() = controls.values.any { checkNotNull(peripherals).controls(it) }

    override fun <T> controlled(
        contract: String,
        handle: Int,
        invoke: () -> AddonCallResult<T>,
    ): AddonCallResult<T> {
        val device = controls[contract] ?: return addonFailed(HostFailureKind.OTHER, "Unknown device contract")
        val runtime = checkNotNull(peripherals)
        val acquired =
            try {
                runtime.acquireControl(device, handle)
            } catch (failure: PeripheralFailure) {
                return addonFailed(failure.kind, failure.message)
            } catch (failure: IllegalStateException) {
                return addonFailed(HostFailureKind.UNAVAILABLE, "Device cannot take control")
            }
        var keep = false
        try {
            val result = invoke()
            keep = result is AddonCallResult.Completed
            return result
        } finally {
            // A rejected first command must not strand a claim or drop an existing controller.
            if (acquired && !keep) releaseControl(contract, handle)
        }
    }

    override fun releaseControl(
        contract: String,
        handle: Int,
    ): AddonCallResult<Unit> {
        val device = controls[contract] ?: return addonFailed(HostFailureKind.OTHER, "Unknown device contract")
        return try {
            checkNotNull(peripherals).releaseControl(device, handle)
            addonCompleted(Unit)
        } catch (failure: PeripheralFailure) {
            addonFailed(failure.kind, failure.message)
        }
    }

    fun <T : CompuktersPeripheralEndpoint> peripheral(
        contract: CompuktersPeripheralContract<T>,
        handle: Int,
    ): T = peripheralAccess { checkNotNull(peripherals).endpoint(bound(contract), handle) }

    /** Legacy addon acquisition can share tokens with Guest provider discovery. Zero means absence. */
    fun peripheralAt(
        contract: CompuktersPeripheralContract<*>,
        side: Int,
    ): Int = peripheralAccess { checkNotNull(peripherals).at(bound(contract), side) }

    fun peripheralNamed(
        contract: CompuktersPeripheralContract<*>,
        name: String,
    ): Int = peripheralAccess { checkNotNull(peripherals).named(bound(contract), name) }

    fun <T : CompuktersPeripheralEndpoint> closePeripheral(
        contract: CompuktersPeripheralContract<T>,
        handle: Int,
    ) {
        peripheralAccess { checkNotNull(peripherals).close(bound(contract), handle) }
    }

    private fun <T : CompuktersPeripheralEndpoint> bound(contract: CompuktersPeripheralContract<T>): ComputerPeripheralContract<T> {
        @Suppress("UNCHECKED_CAST")
        return contracts[contract] as? ComputerPeripheralContract<T>
            ?: throw CompuktersPeripheralAccessException(
                ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind.OTHER,
                "Peripheral contract is not registered",
            )
    }

    private inline fun <T> peripheralAccess(operation: () -> T): T =
        try {
            operation()
        } catch (failure: PeripheralFailure) {
            throw CompuktersPeripheralAccessException(failure.kind, failure.message)
        }

    fun adjacentDirection(side: Int): Direction? =
        when (side) {
            0 -> facing
            1 -> facing.opposite
            2 -> facing.counterClockWise
            3 -> facing.clockWise
            4 -> Direction.UP
            5 -> Direction.DOWN
            else -> null
        }

    fun findPeripheral(name: String): CompuktersPeripheralLookup {
        val result = ComputerPeripheralLookup.find(level, position, providerId, name)
        val device = result.identity?.let { identity -> CompuktersPeripheralDevice(identity.anchor, identity.deviceKey) }
        return CompuktersPeripheralLookup(CompuktersPeripheralLookupStatus.valueOf(result.status.name), device)
    }

    fun isPeripheralReachable(device: CompuktersPeripheralDevice): Boolean =
        ComputerPeripheralLookup.isReachable(
            level,
            position,
            ComputerPeripheralIdentity(providerId, device.anchor, device.deviceKey),
        )
}

enum class CompuktersPeripheralLookupStatus {
    FOUND,
    MISSING,
    AMBIGUOUS,
    INVALID_NAME,
    TOPOLOGY_LIMIT_EXCEEDED,
}

data class CompuktersPeripheralLookup internal constructor(
    val status: CompuktersPeripheralLookupStatus,
    val device: CompuktersPeripheralDevice?,
)

fun interface CompuktersAddonHostFactory {
    fun create(context: CompuktersComputerContext): ProgramAddonHost?
}

class CompuktersPeripheralContact internal constructor(
    val level: ServerLevel,
    val position: BlockPos,
    val contactedFace: Direction,
)

data class CompuktersPeripheralDevice(
    val anchor: BlockPos,
    val deviceKey: String = "",
) {
    init {
        require(deviceKey.length <= 128) {
            "peripheral device key exceeds 128 characters"
        }
        require(deviceKey.all { it.code in 0x20..0x7e }) {
            "peripheral device key must contain printable ASCII characters only"
        }
    }
}

fun interface CompuktersPeripheralProvider {
    fun resolve(contact: CompuktersPeripheralContact): CompuktersPeripheralDevice?
}

/** Opt-in whole-device outline geometry. It never participates in device identity or network persistence.
 * Return block-aligned bounds containing both the controller and the contacted block, at most 64 blocks per axis.
 * Existing single-block providers need not implement this interface.
 */
interface CompuktersPeripheralGeometryProvider : CompuktersPeripheralProvider {
    fun bounds(contact: CompuktersPeripheralContact): AABB?
}

object CompuktersAddonRegistry {
    /** Adds one lazy group to the shared Compukters tab, ordered by addon ID after base items. */
    @JvmStatic
    fun registerCreativeItems(
        addonId: String,
        items: Supplier<List<ItemLike>>,
    ) = ComputerAddonCreativeItems.register(addonId, items)

    @JvmStatic
    fun register(
        guestApi: AddonGuestApiBundle,
        factory: CompuktersAddonHostFactory,
    ) = registerInternal(guestApi, factory, null)

    @JvmStatic
    fun register(
        guestApi: AddonGuestApiBundle,
        factory: CompuktersAddonHostFactory,
        peripheralProvider: CompuktersPeripheralProvider,
    ) = registerInternal(guestApi, factory, peripheralProvider)

    @JvmStatic
    fun register(
        guestApi: AddonGuestApiBundle,
        factory: CompuktersAddonHostFactory,
        peripheralProvider: CompuktersPeripheralProvider,
        contracts: List<CompuktersPeripheralContract<*>>,
    ) = registerDevices(guestApi, factory, peripheralProvider, contracts, false)

    /**
     * Share device references between programs. Generated hosts must receive the computer
     * context to arbitrate @Controlled operations. Unmarked operations can run for any reader.
     */
    @JvmStatic
    fun registerShared(
        guestApi: AddonGuestApiBundle,
        factory: CompuktersAddonHostFactory,
        peripheralProvider: CompuktersPeripheralProvider,
        contracts: List<CompuktersPeripheralContract<*>>,
    ) = registerDevices(guestApi, factory, peripheralProvider, contracts, true)

    private fun registerDevices(
        guestApi: AddonGuestApiBundle,
        factory: CompuktersAddonHostFactory,
        peripheralProvider: CompuktersPeripheralProvider,
        contracts: List<CompuktersPeripheralContract<*>>,
        shared: Boolean,
    ) {
        val providerId = guestApi.identity.id
        val bound = contracts.associateWith { it.bind(providerId).also { descriptor -> if (shared) descriptor.withSharedAccess() } }
        require(bound.size == contracts.size) { "duplicate peripheral contract descriptor" }
        ComputerAddonHosts.registerPeripheral(
            ComputerPeripheralHostFactory { level, position, state, peripherals ->
                factory.create(
                    CompuktersComputerContext(level, position, state.getValue(ComputerBlock.FACING), providerId, peripherals, bound),
                )
            },
            listOf(guestApi),
            factory,
            bindProvider(providerId, peripheralProvider),
            bound.values.toList(),
        )
    }

    private fun bindProvider(
        providerId: String,
        provider: CompuktersPeripheralProvider,
    ): ComputerPeripheralProvider =
        object : ComputerPeripheralGeometryProvider {
            override fun resolve(
                level: ServerLevel,
                position: BlockPos,
                contactedFace: Direction,
            ): ComputerPeripheralIdentity? =
                provider.resolve(CompuktersPeripheralContact(level, position, contactedFace))?.let { device ->
                    ComputerPeripheralIdentity(providerId, device.anchor.immutable(), device.deviceKey)
                }

            override fun bounds(
                level: ServerLevel,
                position: BlockPos,
                contactedFace: Direction,
            ): AABB? =
                (provider as? CompuktersPeripheralGeometryProvider)?.bounds(CompuktersPeripheralContact(level, position, contactedFace))
        }

    private fun registerInternal(
        guestApi: AddonGuestApiBundle,
        factory: CompuktersAddonHostFactory,
        peripheralProvider: CompuktersPeripheralProvider?,
    ) {
        val providerId = guestApi.identity.id
        ComputerAddonHosts.register(
            ComputerAddonHostFactory { level, position, state ->
                factory.create(CompuktersComputerContext(level, position, state.getValue(ComputerBlock.FACING), providerId))
            },
            listOf(guestApi),
            factory,
            peripheralProvider?.let { bindProvider(providerId, it) },
        )
    }
}
