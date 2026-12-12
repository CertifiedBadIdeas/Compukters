/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import net.minecraft.client.gui.Font
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import ru.lazyhat.compukters.impl.ide.IdeColors
import ru.lazyhat.compukters.impl.ide.IdeFillCanvas
import ru.lazyhat.compukters.impl.ide.IdeRect
import ru.lazyhat.compukters.impl.ide.IdeWindowSurface

internal object ConfiguratorHud {
    fun draw(
        width: Int,
        height: Int,
        font: Font,
        caption: Component?,
        labels: List<Component>,
        canvas: IdeFillCanvas,
        text: (FormattedCharSequence, Int, Int, Int) -> Unit,
    ) {
        if (caption != null) {
            val lines = font.split(caption, minOf(320, width - 32))
            if (lines.isEmpty()) return
            val w = lines.maxOf(font::width) + 16
            val step = font.lineHeight + 3
            val x = (width - w) / 2
            IdeWindowSurface.paint(canvas, IdeRect(x, 8, x + w, 17 + lines.size * step), IdeColors.DIALOG)
            lines.forEachIndexed { index, line -> text(line, x + 8, 14 + step * index, IdeColors.ACCENT) }
            return
        }
        val lines = labels.flatMap { font.split(it, minOf(320, width - 24)) }
        if (lines.isEmpty()) return
        val w = lines.maxOf(font::width)
        val x = minOf(width / 2 + 14, width - w - 12).coerceAtLeast(12)
        val y = minOf(height / 2 + 12, height - lines.size * 12 - 12).coerceAtLeast(12)
        val bottom = y + lines.size * 12
        canvas.fill(IdeRect(x - 6, y - 5, x + w + 6, bottom), 0xBB101820.toInt())
        canvas.fill(IdeRect(x - 6, y - 5, x - 4, bottom), 0xFF6CDBFF.toInt())
        lines.forEachIndexed { index, line -> text(line, x, y + index * 12, 0xFFE0F3FF.toInt()) }
    }
}
