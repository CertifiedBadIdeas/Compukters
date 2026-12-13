/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.input

import org.lwjgl.glfw.GLFW

internal class KeyboardCaptureEscape {
    private var consumed = false

    fun consume(
        action: Int,
        releaseCapture: () -> Boolean,
    ): Boolean =
        when (action) {
            GLFW.GLFW_PRESS -> {
                consumed = releaseCapture()
                consumed
            }

            GLFW.GLFW_REPEAT -> {
                consumed
            }

            GLFW.GLFW_RELEASE -> {
                val handled = consumed
                consumed = false
                handled
            }

            else -> {
                false
            }
        }
}
