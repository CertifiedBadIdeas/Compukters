/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import net.minecraft.client.Minecraft
import net.neoforged.neoforge.client.event.RenderGuiEvent
import net.neoforged.neoforge.common.NeoForge
import ru.lazyhat.compukters.impl.compat.Identifier

internal object ConfiguratorOverlayBootstrap {
    private val texture = Identifier.fromNamespaceAndPath("compukters", "textures/misc/configurator_outline.png")

    fun register() {
        NeoForge.EVENT_BUS.addListener(ConfiguratorOverlayClient::tick)
        NeoForge.EVENT_BUS.addListener(ConfiguratorRadialClient::tick)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.input.KeyboardInputClient::tick)
        NeoForge.EVENT_BUS.addListener(ConfiguratorRadialClient::mouse)
        NeoForge.EVENT_BUS.addListener(::hud)
        NeoForge.EVENT_BUS.addListener(::extract)
        NeoForge.EVENT_BUS.addListener(::submit)
    }

    private val key =
        net.minecraft.util.context
            .ContextKey<List<ConfiguratorOutlineMesh.Vertex>>(Identifier.fromNamespaceAndPath("compukters", "configurator_overlay"))

    private val wireKey =
        net.minecraft.util.context.ContextKey<List<List<ConfiguratorOutlineMesh.Vertex>>>(
            Identifier.fromNamespaceAndPath("compukters", "ethernet"),
        )

    private fun extract(event: net.neoforged.neoforge.client.event.ExtractLevelRenderStateEvent) {
        val partialTick = event.deltaTracker.getGameTimeDeltaPartialTick(true)
        event.renderState.setRenderData(
            key,
            ConfiguratorOutlineMesh.frame(
                ConfiguratorOverlayClient.outlines(),
                event.renderTick + partialTick.toDouble(),
                event.renderState.cameraRenderState.pos,
            ) {
                ru.lazyhat.compukters.minecraft.peripheral.PeripheralWorldPositions
                    .projectForRender(event.level, it, partialTick)
            },
        )
        event.renderState.setRenderData(
            wireKey,
            ru.lazyhat.compukters.impl.network.WireClient
                .frame(event.renderState.cameraRenderState.pos),
        )
    }

    private fun submit(event: net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent) {
        val wires = event.levelRenderState.getRenderData(wireKey)
        if (!wires.isNullOrEmpty()) {
            val camera = event.levelRenderState.cameraRenderState.pos
            event.submitNodeCollector.submitCustomGeometry(
                event.poseStack,
                net.minecraft.client.renderer.rendertype.RenderTypes
                    .entitySolid(texture),
            ) { saved, vertices ->
                for (batch in wires) ConfiguratorOutlineMesh.draw(saved, vertices, batch, camera)
            }
        }
        val frame = event.levelRenderState.getRenderData(key) ?: return
        if (frame.isEmpty()) return
        val pose = event.poseStack
        pose.pushPose()
        event.submitNodeCollector.submitCustomGeometry(
            pose,
            net.minecraft.client.renderer.rendertype.RenderTypes
                .entityTranslucentEmissive(texture),
        ) { saved, vertices ->
            ConfiguratorOutlineMesh.draw(saved, vertices, frame)
        }
        pose.popPose()
    }

    private fun hud(event: RenderGuiEvent.Post) {
        val minecraft = Minecraft.getInstance()
        if (minecraft.screen != null || minecraft.options.hideGui) return
        val graphics = event.guiGraphics
        ConfiguratorHud.draw(
            graphics.guiWidth(),
            graphics.guiHeight(),
            minecraft.font,
            ru.lazyhat.compukters.impl.input.KeyboardInputClient
                .caption(),
            ConfiguratorOverlayClient.labels() +
                ru.lazyhat.compukters.impl.network.WireClient
                    .labels(),
            ru.lazyhat.compukters.impl.ide
                .IdeFillCanvas { r, color -> graphics.fill(r.left, r.top, r.right, r.bottom, color) },
        ) { line, x, y, color -> graphics.text(minecraft.font, line, x, y, color, true) }
    }
}
