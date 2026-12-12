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
        val lines = (caption?.let { listOf(it) } ?: labels).flatMap { font.split(it, minOf(320, width - 32)) }
        if (lines.isEmpty()) return
        val w = lines.maxOf(font::width) + 16
        val step = font.lineHeight + 3
        val h = lines.size * step + if (lines.size > 1) 15 else 9
        val x = if (caption != null) (width - w) / 2 else minOf(width / 2 + 14, width - w - 6)
        val y = if (caption != null) 8 else minOf(height / 2 + 12, height - h - 6).coerceAtLeast(6)
        val panel = IdeRect(x, y, x + w, y + h)
        IdeWindowSurface.paint(canvas, panel, IdeColors.DIALOG)
        if (lines.size > 1) canvas.fill(IdeRect(x + 8, y + step + 7, panel.right - 8, y + step + 8), IdeColors.CONTROL_BORDER)
        lines.forEachIndexed { index, line ->
            val color =
                when (index) {
                    0 -> IdeColors.ACCENT
                    lines.lastIndex -> IdeColors.MUTED
                    else -> IdeColors.TEXT
                }
            text(line, x + 8, y + 6 + step * index + if (index > 0) 6 else 0, color)
        }
    }
}
