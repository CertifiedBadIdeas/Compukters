/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import com.mojang.blaze3d.vertex.ByteBufferBuilder
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CableEnd
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetRun
import ru.lazyhat.compukters.core.network.Termination
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WireBatchesTest {
    private fun cable(
        id: Long,
        x: Double,
    ): EthernetRun {
        val a = CablePoint(x, 64.0, .0)
        val b = CablePoint(x + 32, 64.0, .0)
        return EthernetRun(id, CableEnd(a, Termination.PLUG), CableEnd(b, Termination.PLUG), listOf(CableSpan(listOf(a, b))))
    }

    @Test
    fun fullDetailPreservesFittingsAndCoordinatesAtWorldEdge() {
        val run = cable(1, 29999000.0)
        val batch = WireBatches.Batch(listOf(run))
        val expected = WireMesh.build(run, run.color)
        ByteBufferBuilder(4096).use { raw ->
            requireNotNull(batch.build(raw, 8)).use { mesh ->
                val data = mesh.vertexBuffer()
                assertEquals(expected.size * 16, data.remaining())
                for (vertex in expected) {
                    val point = batch.origin.add(data.float.toDouble(), data.float.toDouble(), data.float.toDouble())
                    assertTrue(point.distanceTo(vertex.point) < .00001)
                    for (shift in listOf(16, 8, 0, 24)) assertEquals((vertex.color shr shift).toByte(), data.get())
                }
            }
            var count = expected.size
            for (sides in listOf(6, 4)) {
                requireNotNull(batch.build(raw, sides)).use { mesh ->
                    val reduced = mesh.drawState().vertexCount()
                    assertTrue(reduced in 1 until count)
                    assertEquals(0, reduced % 4)
                    count = reduced
                }
            }
        }
    }

    @Test
    fun uploadsOnlyVisibleChangedBatchesAndRetiresEachBufferOnce() {
        val scene = WireBatches()
        scene.put(cable(1, .0))
        scene.put(cable(2, 80.0))
        val cache = WireBuffers<AutoCloseable>()
        val uploads = mutableListOf<Int>()
        var closes = 0

        fun frame(z: Double) {
            cache.draw(
                scene.snapshot(),
                Vec3(32.0, 64.0, z),
                { it.minX < 50.0 },
                { _, sides ->
                    uploads.add(sides)
                    AutoCloseable { closes++ }
                },
            ) { _, _ -> }
        }
        frame(.0)
        val before = scene.snapshot()
        scene.remove(2)
        assertEquals(2, before.size)
        frame(11.0)
        frame(14.0)
        frame(12.0)
        frame(40.0)
        assertEquals(listOf(8, 6, 4), uploads)
        assertEquals(2, closes)
        scene.put(cable(1, 1.0))
        frame(40.0)
        assertEquals(4, uploads.size)
        assertEquals(3, closes)
        scene.clear()
        frame(.0)
        cache.close()
        assertEquals(4, closes)
    }
}
