/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.input

import org.lwjgl.glfw.GLFW
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KeyboardCaptureEscapeTest {
    @Test
    fun `escape releases capture once and consumes the entire key press`() {
        val escape = KeyboardCaptureEscape()
        var releases = 0
        val release = { ++releases == 1 }

        assertTrue(escape.consume(GLFW.GLFW_PRESS, release))
        repeat(3) { assertTrue(escape.consume(GLFW.GLFW_REPEAT, release)) }
        assertTrue(escape.consume(GLFW.GLFW_RELEASE, release))
        assertEquals(1, releases)

        assertFalse(escape.consume(GLFW.GLFW_PRESS, release))
        assertFalse(escape.consume(GLFW.GLFW_REPEAT, release))
        assertFalse(escape.consume(GLFW.GLFW_RELEASE, release))
    }

    @Test
    fun `fresh escape press clears suppression if the previous release was lost`() {
        val escape = KeyboardCaptureEscape()
        assertTrue(escape.consume(GLFW.GLFW_PRESS) { true })
        assertFalse(escape.consume(GLFW.GLFW_PRESS) { false })
        assertFalse(escape.consume(GLFW.GLFW_RELEASE) { error("Release must not affect capture") })
    }
}
