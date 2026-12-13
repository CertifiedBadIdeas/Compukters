/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import ru.lazyhat.compukters.impl.ide.IDE_SCROLLBAR_SIZE
import ru.lazyhat.compukters.impl.ide.IdeRect
import ru.lazyhat.compukters.impl.ide.IdeScrollTarget
import ru.lazyhat.compukters.impl.ide.IdeScrollbar

/** Geometry shared by native widgets, painting and member selection. */
internal class ConfiguratorLayout(
    width: Int,
    height: Int,
    entries: Int,
    offset: Int,
) {
    private val w = (width - 16).coerceIn(220, 382)
    private val capacity = ((height - 16 - FIXED) / ROW).coerceIn(1, 10)
    val rows = entries.coerceIn(1, capacity)
    val first = offset.coerceIn(0, (entries - rows).coerceAtLeast(0))
    val end = minOf(first + rows, entries)
    private val h = FIXED + rows * ROW
    private val x = (width - w) / 2
    private val y = (height - h) / 2
    val panel = IdeRect(x, y, x + w, y + h)
    val left = x + 12
    val right = x + w - 12
    val field = IdeRect(left, y + 42, right, y + 64)
    val list = IdeRect(left, y + 99, right, y + 99 + rows * ROW)
    val scrollbar =
        if (entries > rows) {
            val track = IdeRect(right - IDE_SCROLLBAR_SIZE - 2, list.top + 3, right - 2, list.bottom - 3)
            IdeScrollbar(IdeScrollTarget.ListRows, track, first, entries - rows, rows)
        } else {
            null
        }
    private val rowRight = scrollbar?.track?.left ?: right
    val done = IdeRect(right - 76, panel.bottom - 30, right, panel.bottom - 10)
    val cancel = IdeRect(done.left - 82, done.top, done.left - 6, done.bottom)

    fun row(index: Int): IdeRect {
        require(index in first until end)
        val top = list.top + (index - first) * ROW
        return IdeRect(left, top, rowRight, top + ROW)
    }

    fun remove(index: Int): IdeRect {
        val top = row(index).top + 5
        return IdeRect(rowRight - 24, top, rowRight - 6, top + 18)
    }

    private companion object {
        const val ROW = 28
        const val FIXED = 139
    }
}
