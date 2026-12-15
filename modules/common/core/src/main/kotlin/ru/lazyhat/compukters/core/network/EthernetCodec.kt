/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.core.network

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** A bounded record per cable. Used by saved data and client replication. */
object EthernetCodec {
    const val MAX_BYTES = 102400

    private fun DataOutputStream.point(p: CablePoint) {
        writeDouble(p.x)
        writeDouble(p.y)
        writeDouble(p.z)
    }

    private fun DataInputStream.point() = CablePoint(readDouble(), readDouble(), readDouble())

    fun encode(run: EthernetRun): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(2)
            out.writeLong(run.id)
            out.writeByte(run.color)
            out.writeShort(run.coilMm)
            out.writeBoolean(run.reel)
            out.writeLong(run.winding)
            out.writeShort(run.parkedMm)
            for (e in listOf(run.start, run.end)) {
                out.point(e.point)
                out.writeByte(e.kind.ordinal)
                out.writeBoolean(e.jack != null)
                e.jack?.let {
                    out.writeLong(it.block)
                    out.writeByte(it.socket)
                    out.writeBoolean(it.switch)
                }
            }
            out.writeShort(run.spans.size)
            for (span in run.spans) {
                out.writeShort(span.points.size)
                span.points.forEach { out.point(it) }
            }
        }
        return bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
    }

    fun decode(bytes: ByteArray): EthernetRun {
        require(bytes.size <= MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(bytes)).use { b ->
            val version = b.readUnsignedByte()
            require(version in 1..2)
            val id = b.readLong()
            val color = b.readUnsignedByte()
            val coil = b.readUnsignedShort()
            val reel = b.readBoolean()
            val winding = b.readLong()
            val parked = if (version >= 2) b.readUnsignedShort() else null

            fun end(): CableEnd {
                val p = b.point()
                val kind = Termination.entries[b.readUnsignedByte()]
                val jack = if (b.readBoolean()) EthernetJack(b.readLong(), b.readUnsignedByte(), b.readBoolean()) else null
                return CableEnd(p, kind, jack)
            }
            val first = end()
            val last = end()
            val spans =
                List(b.readUnsignedShort().also { require(it <= 256) }) {
                    CableSpan(List(b.readUnsignedShort().also { require(it in 2..384) }) { b.point() })
                }
            require(b.available() == 0)
            EthernetRun(id, first, last, spans, color, coil, reel, winding, parked ?: if (reel || spans.isEmpty()) coil else 0)
        }
    }
}
