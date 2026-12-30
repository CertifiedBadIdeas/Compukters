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

package ru.lazyhat.compukters.impl.assembly

enum class Kind { CPU, COOLER, RAM, STORAGE, BAY }

data class Socket(
    val kind: Kind,
    val index: Int = 0,
    val row: Int = 0,
) {
    companion object {
        val CPU = Socket(Kind.CPU)
        val COOLER = Socket(Kind.COOLER)
        val RAM = Socket(Kind.RAM)
        val STORAGE = Socket(Kind.STORAGE)
        val LEFT = Socket(Kind.BAY)
        val RIGHT = Socket(Kind.BAY, 1)
    }
}

data class Area(
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
) {
    fun contains(
        px: Int,
        py: Int,
    ) = px in x until x + w && py in y until y + h

    fun overlaps(other: Area) =
        x < other.x + other.w && other.x < x + w &&
            y < other.y + other.h && other.y < y + h
}

data class Dimensions(
    val width: Int,
    val depth: Int,
    val height: Int,
) {
    fun fits(space: Dimensions) = width <= space.width && depth <= space.depth && height <= space.height

    override fun toString() = "$width×$depth×$height"
}

data class Processor(
    val area: Area,
    val clearance: Dimensions = Dimensions(4, 4, 2),
    val mount: Area = area,
    val fixedCpu: Boolean = false,
    val fixedCooler: Boolean = false,
)

class AssemblyLayout(
    val processors: List<Processor>,
    val memory: List<Area>,
    val drives: List<Area>,
    val bays: Map<Socket, Area>,
    val fixedMemory: Area? = null,
    val onboardLan: Area = Area(154, 47, 32, 31),
    val peripheralModem: Area = Area(108, 6, 18, 14),
    val denseBoard: Boolean = false,
    val board: Area = Area(11, 23, 120, 120),
) {
    // Preserve the saved slot order of the original Nettop and Compact.
    val areas =
        buildMap {
            processors.forEachIndexed { i, cpu -> if (!cpu.fixedCpu) put(Socket(Kind.CPU, i), cpu.area) }
            memory.forEachIndexed { i, area -> put(Socket(Kind.RAM, i), area) }
            drives.forEachIndexed { i, area -> put(Socket(Kind.STORAGE, i), area) }
            putAll(bays)
            processors.forEachIndexed { i, cpu -> if (!cpu.fixedCooler) put(Socket(Kind.COOLER, i), cpu.area) }
        }
    val sockets = areas.keys.toList()

    init {
        require(processors.none { it.fixedCooler && !it.fixedCpu })
        require(bays.keys.all { it.kind == Kind.BAY })
        val parts = processors.map { it.mount } + memory + drives + listOfNotNull(fixedMemory)
        require(parts.all { board.contains(it.x, it.y) && board.contains(it.x + it.w - 1, it.y + it.h - 1) })
        val regions = parts + bays.values + listOf(onboardLan, peripheralModem)
        require(regions.indices.all { i -> (0 until i).none { j -> regions[i].overlaps(regions[j]) } })
    }

    // One anchor stores the card. Only contiguous, existing cells can form its footprint.
    fun footprint(
        anchor: Socket,
        plate: Faceplate,
    ): List<Socket> =
        buildList {
            for (dy in 0 until plate.rows) {
                for (dx in 0 until plate.columns) {
                    add(Socket(Kind.BAY, anchor.index + dx, anchor.row + dy))
                }
            }
        }

    fun bounds(
        anchor: Socket,
        plate: Faceplate,
    ): Area {
        val start = areas.getValue(anchor)
        if (plate.columns == 1 && plate.rows == 1) return start
        val end = bays.getValue(Socket(Kind.BAY, anchor.index + plate.columns - 1, anchor.row + plate.rows - 1))
        return Area(start.x, start.y, end.x + end.w - start.x, end.y + end.h - start.y)
    }

    companion object {
        fun grid(
            columns: Int,
            rows: Int,
            cell: Area,
            gapX: Int,
            gapY: Int,
        ) = buildMap {
            for (row in 0 until rows) {
                for (col in 0 until columns) {
                    put(Socket(Kind.BAY, col, row), cell.copy(x = cell.x + col * (cell.w + gapX), y = cell.y + row * (cell.h + gapY)))
                }
            }
        }

        val nettop =
            AssemblyLayout(
                processors = listOf(Processor(Area(18, 54, 51, 51), fixedCpu = true, fixedCooler = true)),
                memory = emptyList(),
                fixedMemory = Area(69, 54, 56, 51),
                drives = listOf(Area(18, 116, 107, 22)),
                bays = mapOf(Socket.RIGHT to Area(232, 37, 68, 51)),
                onboardLan = Area(174, 47, 32, 31),
            )
        val compact =
            AssemblyLayout(
                processors = listOf(Processor(Area(18, 54, 51, 51))),
                memory = listOf(Area(82, 54, 43, 51)),
                drives = listOf(Area(18, 116, 107, 22)),
                bays = grid(2, 1, Area(196, 37, 50, 51), 5, 0),
            )
        val desktop =
            AssemblyLayout(
                denseBoard = true,
                onboardLan = Area(154, 63, 32, 31),
                processors = listOf(Processor(Area(26, 38, 51, 51), Dimensions(6, 6, 5), Area(14, 26, 75, 75))),
                memory = listOf(Area(91, 26, 18, 75), Area(110, 26, 18, 75)),
                drives = listOf(Area(18, 103, 107, 18), Area(18, 122, 107, 18)),
                bays = grid(2, 2, Area(196, 23, 50, 34), 5, 4),
            )
    }
}
