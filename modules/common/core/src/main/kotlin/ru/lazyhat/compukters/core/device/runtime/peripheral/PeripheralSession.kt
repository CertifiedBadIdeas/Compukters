/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.device.runtime.peripheral

import ru.lazyhat.compukters.api.addon.ResourceCheckpointReader
import ru.lazyhat.compukters.api.addon.ResourceCheckpointWriter
import ru.lazyhat.compukters.lang.runtime.vm.HostFailureKind

/** Optional ownership acquired by retained handles, never by discovery snapshots. */
interface PeripheralHandleLease {
    fun acquire()

    fun release()
}

/** A logical device location. It is not a live handle and never identifies a replacement instance. */
data class PeripheralIdentity<I : Any>(
    val providerId: String,
    val location: I,
    val deviceKey: String,
)

class PeripheralEndpoint<T : Any>(
    val value: T,
    val identity: Any,
    val persistentIdentity: String?,
    private val checkValid: () -> Boolean,
) {
    constructor(value: T, identity: Any, checkValid: () -> Boolean) : this(value, identity, null, checkValid)

    internal var lease: PeripheralHandleLease? = value as? PeripheralHandleLease
        private set

    /** Allow SDK adapters to supply lifecycle callbacks without exposing core interfaces to addons. */
    constructor(
        value: T,
        identity: Any,
        persistentIdentity: String?,
        lease: PeripheralHandleLease,
        checkValid: () -> Boolean,
    ) : this(value, identity, persistentIdentity, checkValid) {
        this.lease = lease
    }

    /** Add a reachability guard while preserving the retained value, instance identity and lifecycle. */
    fun withValidity(checkValid: () -> Boolean): PeripheralEndpoint<T> {
        val guarded = { valid() && checkValid() }
        return lease?.let { PeripheralEndpoint(value, identity, persistentIdentity, it, guarded) }
            ?: PeripheralEndpoint(value, identity, persistentIdentity, guarded)
    }

    private var available = true

    /** Capture does not revalidate a world owner that may already be detached by unload. */
    fun checkpointIdentity(): String? = persistentIdentity.takeIf { available }

    fun valid(): Boolean {
        if (available) available = checkValid()
        return available
    }
}

/** The contract determines the endpoint type; the session checks it before exposing any retained endpoint. */
class PeripheralContract<I : Any, T : Any>(
    val id: String,
    val providerId: String,
    val deviceKey: String,
    val shared: Boolean,
    val resolve: (PeripheralIdentity<I>) -> PeripheralEndpoint<T>?,
) {
    constructor(
        id: String,
        providerId: String,
        deviceKey: String,
        resolve: (PeripheralIdentity<I>) -> PeripheralEndpoint<T>?,
    ) : this(id, providerId, deviceKey, false, resolve)

    init {
        require(id.length <= 128 && Regex("[a-z][a-z0-9_.-]*:[a-z][a-z0-9_.-]*").matches(id)) { "invalid peripheral contract id" }
    }

    internal fun accepts(identity: PeripheralIdentity<I>): Boolean = identity.providerId == providerId && identity.deviceKey == deviceKey
}

class PeripheralFailure(
    val kind: HostFailureKind,
    override val message: String,
) : RuntimeException(message)

/**
 * One program's bounded discovery snapshots and exact-instance handles. World adapters provide deterministic
 * discovery order and reachability checks. No endpoint can become valid again after a failed check.
 */
class PeripheralSession<I : Any>(
    contracts: List<PeripheralContract<I, *>>,
    private val discover: () -> List<PeripheralIdentity<I>>,
    private val side: (Int) -> List<PeripheralIdentity<I>>,
    private val lookupName: (String, String) -> PeripheralIdentity<I>?,
    private val maximumHandles: Int = 1_024,
    private val maximumSnapshots: Int = 4,
    private val maximumSnapshotEntries: Int = 1_024,
    private val encodeLocation: (I) -> ByteArray = { error("Peripheral location encoding is unavailable") },
    private val decodeLocation: (ByteArray) -> I = { error("Peripheral location decoding is unavailable") },
    private val ownership: PeripheralOwnership = PeripheralOwnership(),
) {
    /** Preserve the constructor ABI used by compiled integrations. */
    constructor(
        contracts: List<PeripheralContract<I, *>>,
        discover: () -> List<PeripheralIdentity<I>>,
        side: (Int) -> List<PeripheralIdentity<I>>,
        lookupName: (String, String) -> PeripheralIdentity<I>?,
        maximumHandles: Int = 1_024,
        maximumSnapshots: Int = 4,
        maximumSnapshotEntries: Int = 1_024,
        encodeLocation: (I) -> ByteArray = { error("Peripheral location encoding is unavailable") },
        decodeLocation: (ByteArray) -> I = { error("Peripheral location decoding is unavailable") },
    ) : this(
        contracts,
        discover,
        side,
        lookupName,
        maximumHandles,
        maximumSnapshots,
        maximumSnapshotEntries,
        encodeLocation,
        decodeLocation,
        PeripheralOwnership(),
    )

    private val owner = Any()
    private val contracts = contracts.associateBy { it.id }
    private val handles = linkedMapOf<Int, Retained<I>>()
    private val snapshots = linkedMapOf<Int, List<Retained<I>>>()
    private var nextHandle = 1
    private var nextSnapshot = 1

    init {
        require(this.contracts.size == contracts.size) { "duplicate peripheral contract id" }
        require(maximumHandles > 0 && maximumSnapshots > 0 && maximumSnapshotEntries > 0)
    }

    fun openSnapshot(contractId: String): Int {
        val contract = contract(contractId)
        if (snapshots.size >= maximumSnapshots) unavailable("Peripheral snapshot limit reached")
        val identities = discover().distinct()
        if (identities.size > maximumSnapshotEntries) unavailable("Peripheral discovery limit exceeded")
        // Resolve exact instances now, without allocating device handles. Later reads cannot bind replacements.
        val instances = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        val entries =
            identities
                .filter(contract::accepts)
                .mapNotNull { resolve(contract, it) }
                .filter { instances.add(it.endpoint.identity) }
        val id = nextId(nextSnapshot, "snapshot")
        nextSnapshot += 1
        snapshots[id] = entries
        return id
    }

    fun snapshotSize(snapshot: Int): Int = snapshot(snapshot).size

    fun snapshotGet(
        snapshot: Int,
        index: Int,
    ): Int {
        val entries = snapshot(snapshot)
        if (index !in entries.indices) invalid("Peripheral snapshot index is out of range")
        return retain(entries[index])
    }

    fun closeSnapshot(snapshot: Int) {
        if (snapshots.remove(snapshot) == null) invalid("Unknown peripheral snapshot")
    }

    /** Zero means absence; invalid inputs, wrong types and capacity failures remain errors. */
    fun at(
        contractId: String,
        sideIndex: Int,
    ): Int {
        val contract = contract(contractId)
        if (sideIndex !in 0..5) invalid("Invalid peripheral side")
        val matches = side(sideIndex).distinct().filter(contract::accepts)
        if (matches.size > 1) invalid("More than one peripheral satisfies the contract at that side")
        return matches.singleOrNull()?.let { resolve(contract, it) }?.let(::retain) ?: 0
    }

    fun named(
        contractId: String,
        name: String,
    ): Int {
        val contract = contract(contractId)
        val identity = lookupName(contract.providerId, name) ?: return 0
        if (!contract.accepts(identity)) invalid("Named peripheral does not satisfy the requested contract")
        return resolve(contract, identity)?.let(::retain) ?: 0
    }

    fun <T : Any> endpoint(
        contract: PeripheralContract<I, T>,
        handle: Int,
    ): T {
        if (contracts[contract.id] !== contract) invalid("Peripheral contract is not registered in this program")
        val retained = handles[handle] ?: stale("Unknown or expired peripheral handle")
        if (retained.contract !== contract) invalid("Peripheral handle belongs to a different contract")
        if (!retained.endpoint.valid()) {
            handles.remove(handle)
            retained.release()
            stale("Peripheral was removed, replaced, disconnected, or unloaded")
        }
        // Contract identity was checked above; only its typed resolver can create the endpoint.
        @Suppress("UNCHECKED_CAST")
        return retained.endpoint.value as T
    }

    /** Checkpoint policies can inspect existing claims without probing a detaching world. */
    fun controls(contract: PeripheralContract<I, *>): Boolean = handles.values.any { it.contract === contract && it.acquired }

    /** Returns true only for the first command in this control session. */
    fun acquireControl(
        contract: PeripheralContract<I, *>,
        handle: Int,
    ): Boolean {
        endpoint(contract, handle)
        val retained = handles.getValue(handle)
        if (retained.acquired) return false
        retained.acquire()
        return true
    }

    /** Keep the reference usable for telemetry and subsequent control. */
    fun releaseControl(
        contract: PeripheralContract<I, *>,
        handle: Int,
    ) {
        endpoint(contract, handle)
        if (!contract.shared) invalid("Exclusive handles must be closed")
        handles.getValue(handle).release()
    }

    fun <T : Any> close(
        contract: PeripheralContract<I, T>,
        handle: Int,
    ) {
        endpoint(contract, handle)
        handles.remove(handle)?.release()
    }

    fun checkpoint(): ByteArray {
        val writer = ResourceCheckpointWriter()
        writer.int(3)
        writer.int(nextHandle)
        writer.int(nextSnapshot)

        fun retained(value: Retained<I>) {
            writer.text(value.contract.id, 128)
            writer.bytes(encodeLocation(value.identity.location), 256)
            writer.text(value.endpoint.checkpointIdentity().orEmpty(), 128)
        }
        writer.int(handles.size)
        handles.forEach { (id, value) ->
            writer.int(id)
            retained(value)
            writer.int(if (value.acquired) 1 else 0)
        }
        writer.int(snapshots.size)
        snapshots.forEach { (id, entries) ->
            writer.int(id)
            writer.int(entries.size)
            entries.forEach(::retained)
        }
        return writer.finish()
    }

    fun restoreCheckpoint(state: ByteArray) {
        val reader = ResourceCheckpointReader(state)
        val version = reader.int()
        require(version in 2..3)
        val handleCursor = reader.int()
        val snapshotCursor = reader.int()
        require(handleCursor > 0 && snapshotCursor > 0)

        fun retained(): Retained<I> {
            val contract = contracts[reader.text(128)] ?: throw IllegalArgumentException("Peripheral contract changed")
            val location = decodeLocation(reader.bytes(256))
            val stamp = reader.text(128)
            val identity = PeripheralIdentity(contract.providerId, location, contract.deviceKey)
            val candidate = if (stamp.isEmpty()) null else resolve(contract, identity)
            val endpoint =
                candidate?.endpoint?.takeIf { it.persistentIdentity == stamp }
                    ?: PeripheralEndpoint(Unit, Any()) { false }
            return Retained(contract, identity, endpoint, ownership, owner)
        }
        val controlled = mutableSetOf<Int>()
        val restoredHandles = linkedMapOf<Int, Retained<I>>()
        repeat(reader.count(maximumHandles)) {
            val id = reader.int()
            require(id in 1 until handleCursor && id !in restoredHandles)
            val value = retained()
            restoredHandles[id] = value
            // Old snapshots only contained exclusive handles. Never grant a new shared contract implicit control.
            val active = if (version == 2) !value.contract.shared else reader.count(1) == 1
            if (active || !value.contract.shared) controlled.add(id)
        }
        val restoredSnapshots = linkedMapOf<Int, List<Retained<I>>>()
        repeat(reader.count(maximumSnapshots)) {
            val id = reader.int()
            require(id in 1 until snapshotCursor && id !in restoredSnapshots)
            restoredSnapshots[id] = List(reader.count(maximumSnapshotEntries)) { retained() }
        }
        reader.finish()
        reset()
        nextHandle = handleCursor
        nextSnapshot = snapshotCursor
        try {
            restoredHandles.forEach { (id, retained) ->
                if (id in controlled && retained.endpoint.valid()) retained.acquire()
                handles[id] = retained
            }
        } catch (failure: Throwable) {
            reset()
            throw failure
        }
        snapshots.putAll(restoredSnapshots)
    }

    fun reset() {
        snapshots.clear()
        handles.values.forEach { it.release() }
        handles.clear()
        // Do not reuse issued tokens even when a host resets within the same program.
    }

    /** Release unavailable devices even when Guest code is not making device calls. */
    fun expire() {
        val iterator = handles.iterator()
        while (iterator.hasNext()) {
            val retained = iterator.next().value
            if (!retained.endpoint.valid()) {
                iterator.remove()
                retained.release()
            }
        }
    }

    private fun contract(id: String): PeripheralContract<I, *> = contracts[id] ?: unavailable("Peripheral contract is not installed")

    private fun resolve(
        contract: PeripheralContract<I, *>,
        identity: PeripheralIdentity<I>,
    ): Retained<I>? = contract.resolve(identity)?.takeIf { it.valid() }?.let { Retained(contract, identity, it, ownership, owner) }

    private fun retain(retained: Retained<I>): Int {
        if (!retained.endpoint.valid()) stale("Peripheral snapshot device is no longer available")
        expire()
        handles.entries
            .firstOrNull { (_, existing) ->
                existing.contract === retained.contract && existing.endpoint.identity === retained.endpoint.identity
            }?.let { return it.key }
        if (handles.size >= maximumHandles) unavailable("Peripheral handle limit reached")
        val id = nextId(nextHandle, "handle")
        if (!retained.contract.shared) retained.acquire()
        nextHandle += 1
        handles[id] = retained
        return id
    }

    private fun snapshot(id: Int): List<Retained<I>> = snapshots[id] ?: invalid("Unknown peripheral snapshot")

    private fun nextId(
        value: Int,
        kind: String,
    ): Int {
        if (value <= 0 || value == Int.MAX_VALUE) unavailable("Peripheral $kind identifiers exhausted")
        return value
    }

    private class Retained<I : Any>(
        val contract: PeripheralContract<I, *>,
        val identity: PeripheralIdentity<I>,
        val endpoint: PeripheralEndpoint<*>,
        private val ownership: PeripheralOwnership,
        private val owner: Any,
    ) {
        var acquired = false
            private set

        fun acquire() {
            check(!acquired)
            ownership.acquire(endpoint.identity, owner, this, endpoint::valid, ::release)
            try {
                endpoint.lease?.acquire()
                acquired = true
            } catch (failure: Throwable) {
                ownership.release(endpoint.identity, this)
                throw failure
            }
        }

        fun release() {
            if (!acquired) return
            acquired = false
            try {
                endpoint.lease?.release()
            } finally {
                ownership.release(endpoint.identity, this)
            }
        }
    }

    private fun invalid(detail: String): Nothing = throw PeripheralFailure(HostFailureKind.OTHER, detail)

    private fun unavailable(detail: String): Nothing = throw PeripheralFailure(HostFailureKind.UNAVAILABLE, detail)

    private fun stale(detail: String): Nothing = throw PeripheralFailure(HostFailureKind.INPUT_OUTPUT, detail)
}
