/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.network

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.KeyMapping
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent
import net.neoforged.neoforge.client.settings.KeyConflictContext
import net.neoforged.neoforge.client.settings.KeyModifier
import org.lwjgl.glfw.GLFW

internal object WireKeys {
    private val category =
        KeyMapping.Category(
            net.minecraft.resources.Identifier
                .fromNamespaceAndPath("compukters", "ethernet"),
        )
    val bindings =
        mapOf(
            WireAction.CUT to GLFW.GLFW_KEY_C,
            WireAction.ROUGH to GLFW.GLFW_KEY_X,
            WireAction.EXTRA to GLFW.GLFW_KEY_R,
            WireAction.BACK to GLFW.GLFW_KEY_BACKSPACE,
            WireAction.WIND to GLFW.GLFW_KEY_G,
            WireAction.PARK to GLFW.GLFW_KEY_P,
            WireAction.FLIP to GLFW.GLFW_KEY_V,
            WireAction.FILL to GLFW.GLFW_KEY_B,
            WireAction.PREPARE to GLFW.GLFW_KEY_J,
        ).mapValues { (action, key) ->
            KeyMapping(
                "key.compukters.wire." + action.name.lowercase(),
                KeyConflictContext.IN_GAME,
                KeyModifier.NONE,
                InputConstants.Type.KEYSYM,
                key,
                category,
            )
        }

    fun register(event: RegisterKeyMappingsEvent) {
        event.registerCategory(category)
        bindings.values.forEach { event.register(it) }
    }
}
