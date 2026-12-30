/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.network

import net.minecraft.core.BlockPos
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.core.network.CablePoint
import ru.lazyhat.compukters.core.network.CableRouting
import ru.lazyhat.compukters.core.network.CableSpan
import ru.lazyhat.compukters.core.network.EthernetCodec
import ru.lazyhat.compukters.core.network.EthernetJack
import ru.lazyhat.compukters.core.network.EthernetRun
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sign

fun chunkKey(
    x: Int,
    z: Int,
) = (x.toLong() and 0xffffffffL) or (z.toLong() shl 32)

fun CablePoint.vec() = Vec3(x, y, z)

fun Vec3.point() = CablePoint(x, y, z)

fun cableLead(
    a: CablePoint,
    jack: EthernetJack?,
    floorY: Double? = null,
): List<CablePoint> = socketLead(a, jack, insetTopRow = true, floorY = floorY)

private fun socketLead(
    a: CablePoint,
    jack: EthernetJack?,
    insetTopRow: Boolean,
    floorY: Double? = null,
): List<CablePoint> {
    val j = jack ?: return listOf(a)
    val centre = BlockPos.of(j.block)
    val x = a.x - centre.x - .5
    val z = a.z - centre.z - .5
    val d = if (abs(x) > abs(z)) CablePoint(sign(x), 0.0, 0.0) else CablePoint(0.0, 0.0, sign(z))
    // Route the top row through the gap between the two lower plugs.
    val inset = if (insetTopRow && j.switch && j.socket < 2) .10 else .0
    val side = CablePoint(-sign(x) * abs(d.z), .0, -sign(z) * abs(d.x))
    val floor = (a + d * .34 + side * inset).copy(y = floorY ?: (centre.y + CableRouting.RADIUS))
    val boot = a + d * .14
    return listOf(a, boot) +
        (1..10).map {
            val t = it / 10.0
            boot.toward(floor, t).copy(y = boot.y + (floor.y - boot.y) * t * t * (3 - 2 * t))
        }
}

// The final descent is released onto the floor. Keep the removed lead length
// with the same end, so re-seating consumes exactly that much cable.
fun releasePlug(
    line: EthernetRun,
    jack: EthernetJack,
): EthernetRun {
    val span = line.spans.last()
    val drop = cableLead(line.end.point, jack).last()
    var index = span.points.indexOfLast { it.distance(drop) < .00001 }
    if (index < 0 && jack.switch && jack.socket < 2) {
        // Previously both rows shared the lower drop. Preserve that saved length.
        val old = socketLead(line.end.point, jack, insetTopRow = false).last()
        index = span.points.indexOfLast { it.distance(old) < .00001 }
    }
    // A settled span can have many floor contacts and no predefined drop.
    // Keep every point through its last support when the plug comes out.
    val support = minOf(drop.y, cableLead(line.start.point, line.start.jack).last().y)
    if (index < 0) {
        index = span.points.indexOfLast { abs(it.y - support) <= .012 && it.distance(line.end.point) > .18 }
    }
    // An unseated jumper has no floor point. Let it fall from the remaining plug
    // and lay out the rest towards the released socket without changing its length.
    if (index < 0 && line.spans.size == 1 && line.start.jack != null) {
        val lead = cableLead(line.start.point, line.start.jack)
        val floor = minOf(drop.y, lead.last().y)
        val path = mutableListOf(lead.first())
        var remaining = line.mm / 1000.0
        for (next in lead.drop(1) + lead.last().copy(y = floor)) {
            val previous = path.last()
            val distance = previous.distance(next)
            if (distance == .0) continue
            path.add(previous.toward(next, minOf(1.0, remaining / distance)))
            remaining -= distance
            if (remaining <= .0) break
        }
        if (remaining > .0) {
            val horizontal = (line.end.point - line.start.point).copy(y = .0)
            val direction = if (horizontal.norm() > .00001) horizontal else lead[1] - lead.first()
            path.add(path.last() + direction * (remaining / direction.norm()))
        }
        return line.copy(
            end = line.end.copy(point = path.last(), jack = null),
            spans = listOf(CableSpan(path)),
            coilMm = 0,
        )
    }
    // A taut tail from a waypoint may touch the floor only at its first point.
    // Withdraw the sleeve without moving the waypoint or consuming the loose length.
    if (index < 1 && span.points.size > 2) index = span.points.lastIndex - 1
    if (index < 1) return line.copy(end = line.end.copy(jack = null))
    val tip = span.points[index]
    val kept =
        CableSpan(
            span.points.take(index) + if (index < span.points.lastIndex && abs(tip.y - support) <= .012) tip.copy(y = support) else tip,
        )
    val spans = line.spans.dropLast(1) + kept
    return line.copy(
        end = line.end.copy(point = kept.points.last(), jack = null),
        spans = spans,
        coilMm = line.mm - (spans.sumOf { it.metres } * 1000).roundToInt(),
    )
}

class EthernetBook(
    records: List<ByteArray> = emptyList(),
) {
    private val lines = linkedMapOf<Long, EthernetRun>()
    private val bridges = mutableMapOf<Long, EthernetRun>()
    val trunks: Collection<EthernetRun> get() = bridges.values
    private val sockets = mutableMapOf<EthernetJack, Long>()
    private val byChunk = mutableMapOf<Long, MutableSet<Long>>()
    private val chunks = mutableMapOf<Long, Set<Long>>()
    private val encoded = mutableMapOf<Long, ByteArray>()
    var revision = 0L
        private set
    var nextId = 1L
        private set
    var dirty: () -> Unit = {}
    var onChange: (EthernetRun) -> Unit = {}

    init {
        records.forEach { put(EthernetCodec.decode(it)) }
    }

    fun snapshot() = lines.keys.map { bytes(it) }

    fun bytes(id: Long) = encoded.getOrPut(id) { EthernetCodec.encode(lines.getValue(id)) }

    operator fun get(id: Long) = lines[id]

    internal val attached get() = sockets.keys

    fun at(jack: EthernetJack) = sockets[jack]?.let(lines::get)

    fun loaded(
        level: ServerLevel,
        id: Long,
    ) = chunks[id]?.all { level.hasChunk(ChunkPos.getX(it), ChunkPos.getZ(it)) } == true

    fun near(
        x: Int,
        z: Int,
        radius: Int,
    ): List<EthernetRun> {
        val ids = linkedSetOf<Long>()
        for (cx in x - radius..x + radius)for (cz in z - radius..z + radius)byChunk[chunkKey(cx, cz)]?.let(ids::addAll)
        return ids.mapNotNull(lines::get)
    }

    fun remove(id: Long) {
        val line = lines.remove(id) ?: return
        for (j in listOfNotNull(line.start.jack, line.end.jack))sockets.remove(j)
        for (c in chunks.remove(id).orEmpty()) {
            val bucket = byChunk[c] ?: continue
            bucket.remove(id)
            if (bucket.isEmpty()) byChunk.remove(c)
        }
        bridges.remove(id)
        encoded.remove(id)
        revision++
        dirty()
        onChange(line)
    }

    fun put(line: EthernetRun) {
        val ends = listOfNotNull(line.start.jack, line.end.jack)
        require(ends.all { sockets[it] == null || sockets[it] == line.id })
        val occupied = mutableSetOf<Long>()

        fun add(p: CablePoint) {
            occupied += chunkKey(floor(p.x).toInt() shr 4, floor(p.z).toInt() shr 4)
        }
        add(line.start.point)
        for (span in line.spans) {
            for ((a, b) in span.points.zipWithNext()) {
                val n =
                    kotlin.math
                        .ceil(a.distance(b) * 2)
                        .toInt()
                        .coerceAtLeast(1)
                for (i in 1..n)add(a.toward(b, i.toDouble() / n))
            }
        }
        for (j in ends)occupied += BlockPos.of(j.block).let { chunkKey(it.x shr 4, it.z shr 4) }
        remove(line.id)
        nextId = maxOf(nextId, line.id + 1)
        lines[line.id] = line
        if (ends.size == 2 && ends.all { it.switch }) bridges[line.id] = line
        chunks[line.id] = occupied
        for (chunk in occupied)byChunk.getOrPut(chunk) { mutableSetOf() }.add(line.id)
        for (j in ends)sockets[j] = line.id
        revision++
        dirty()
        onChange(line)
    }

    fun detach(jack: EthernetJack) {
        val run = at(jack) ?: return
        put(if (run.start.jack == jack) releasePlug(run.reversed(), jack).reversed() else releasePlug(run, jack))
    }

    fun detach(pos: BlockPos) {
        for (i in EthernetJack.COMPUTER_SOCKETS) detach(EthernetJack(pos.asLong(), i, false))
        for (i in EthernetJack.SWITCH_SOCKETS) detach(EthernetJack(pos.asLong(), i, true))
    }
}
