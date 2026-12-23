/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.MeshData
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.EthernetRun
import kotlin.math.floor

/** A section owns each run once. Its culling bounds include every section crossed by the run. */
internal class WireBatches {
    private data class Key(
        val x: Int,
        val y: Int,
        val z: Int,
        val page: Long,
    )

    private val keys = mutableMapOf<Long, Key>()
    private val groups = mutableMapOf<Key, MutableMap<Long, EthernetRun>>()
    private val published = mutableMapOf<Key, Batch>()
    private var frame: List<Batch>? = null

    fun clear() {
        keys.clear()
        groups.clear()
        published.clear()
        frame = null
    }

    fun remove(id: Long) {
        val key = keys.remove(id) ?: return
        val group = groups.getValue(key)
        group.remove(id)
        if (group.isEmpty()) groups.remove(key)
        published.remove(key)
        frame = null
    }

    fun put(run: EthernetRun) {
        remove(run.id)
        val p = run.start.point
        // Bound the amount of geometry rebuilt by one connection change in a dense rack.
        val key = Key(floor(p.x / 16).toInt(), floor(p.y / 16).toInt(), floor(p.z / 16).toInt(), run.id / 16)
        keys[run.id] = key
        groups.getOrPut(key) { linkedMapOf() }[run.id] = run
        published.remove(key)
        frame = null
    }

    // Deferred renderers may still be using an older snapshot.
    fun snapshot(): List<Batch> =
        frame ?: groups
            .map { (key, group) ->
                published.getOrPut(key) { Batch(group.values.toList()) }
            }.also { frame = it }

    class Batch(
        private val runs: List<EthernetRun>,
    ) {
        val bounds: AABB
        val origin: Vec3

        init {
            val p = runs.first().start.point
            var minX = p.x
            var minY = p.y
            var minZ = p.z
            var maxX = p.x
            var maxY = p.y
            var maxZ = p.z

            fun include(point: CablePoint) {
                minX = minOf(minX, point.x)
                minY = minOf(minY, point.y)
                minZ = minOf(minZ, point.z)
                maxX = maxOf(maxX, point.x)
                maxY = maxOf(maxY, point.y)
                maxZ = maxOf(maxZ, point.z)
            }

            for (run in runs) {
                include(run.start.point)
                for (span in run.spans) for (point in span.points) include(point)
            }
            val box = AABB(minX, minY, minZ, maxX, maxY, maxZ)
            // Include loose coils, the plug and the socket bend outside the centreline.
            bounds = box.inflate(.75)
            origin = box.center
        }

        fun build(
            raw: ByteBufferBuilder,
            sides: Int,
        ): MeshData? {
            val sink = BufferBuilder(raw, VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR)
            for (run in runs) WireMesh.emit(run, sides, origin, sink)
            return sink.build()
        }
    }
}

/** Render-thread ownership. Only one detail level per batch is resident at a time. */
internal class WireBuffers<T : AutoCloseable> : AutoCloseable {
    private class Entry<T>(
        val sides: Int,
        val buffer: T?,
    )

    private var active: List<WireBatches.Batch>? = null
    private val buffers = mutableMapOf<WireBatches.Batch, Entry<T>>()

    fun draw(
        batches: List<WireBatches.Batch>,
        camera: Vec3,
        visible: (AABB) -> Boolean,
        upload: (WireBatches.Batch, Int) -> T?,
        render: (T, Vec3) -> Unit,
    ) {
        if (active !== batches) {
            val keep = batches.toHashSet()
            buffers.keys.removeIf {
                if (it in keep) return@removeIf false
                buffers.getValue(it).buffer?.close()
                true
            }
            active = batches
        }
        var changedDetail = false
        for (batch in batches) {
            val distance = batch.bounds.distanceToSqr(camera)
            if (distance > 128.0 * 128.0 || !visible(batch.bounds)) continue
            val old = buffers[batch]
            // Separate enter and exit thresholds avoid repeated uploads at the boundary.
            val near = if (old?.sides == 8) 12 else 10
            val middle = if (old?.sides == 4) 26 else 30
            val sides =
                when {
                    distance < near * near -> 8
                    distance < middle * middle -> 6
                    else -> 4
                }
            // Crossing a threshold in a large rack must not rebuild every existing buffer at once.
            val entry =
                if (old != null && (old.sides == sides || changedDetail)) {
                    old
                } else {
                    if (old != null) changedDetail = true
                    val next = Entry(sides, upload(batch, sides))
                    buffers[batch] = next
                    old?.buffer?.close()
                    next
                }
            entry.buffer?.let { render(it, batch.origin.subtract(camera)) }
        }
    }

    override fun close() {
        buffers.values.forEach { it.buffer?.close() }
        buffers.clear()
        active = null
    }
}
