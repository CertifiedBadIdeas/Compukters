/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.VertexBuffer
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.RenderGuiEvent
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.neoforge.common.NeoForge
import org.joml.Matrix4f
import ru.lazyhat.compukters.impl.compat.Identifier
import ru.lazyhat.compukters.impl.network.WireBuffers
import ru.lazyhat.compukters.impl.network.WireClient

internal object ConfiguratorOverlayBootstrap {
    private val texture = Identifier.fromNamespaceAndPath("compukters", "textures/misc/configurator_outline.png")

    private fun logout(
        @Suppress("UNUSED_PARAMETER") event: ClientPlayerNetworkEvent.LoggingOut,
    ) {
        installed.close()
    }

    fun register() {
        NeoForge.EVENT_BUS.addListener(ConfiguratorOverlayClient::tick)
        NeoForge.EVENT_BUS.addListener(ConfiguratorRadialClient::tick)
        NeoForge.EVENT_BUS.addListener(ru.lazyhat.compukters.impl.input.KeyboardInputClient::tick)
        NeoForge.EVENT_BUS.addListener(ConfiguratorRadialClient::mouse)
        NeoForge.EVENT_BUS.addListener(::hud)
        NeoForge.EVENT_BUS.addListener(::logout)
        NeoForge.EVENT_BUS.addListener(::render)
    }

    private val installed = WireBuffers<VertexBuffer>()

    private fun render(event: RenderLevelStageEvent) {
        // Chunk-layer stages provide an empty pose; this stage retains the world camera transform.
        if (event.stage != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return
        val outlines = ConfiguratorOverlayClient.outlines()
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return
        val partialTick = event.partialTick.getGameTimeDeltaPartialTick(true)
        val camera = event.camera.position
        installed.draw(
            WireClient.batches(),
            camera,
            event.frustum::isVisible,
            { batch, sides ->
                ByteBufferBuilder(65536).use { raw ->
                    batch.build(raw, sides)?.let { mesh ->
                        val buffer = VertexBuffer(VertexBuffer.Usage.STATIC)
                        try {
                            buffer.bind()
                            buffer.upload(mesh)
                            buffer
                        } catch (failure: Throwable) {
                            buffer.close()
                            throw failure
                        } finally {
                            VertexBuffer.unbind()
                        }
                    }
                }
            },
        ) { buffer, offset ->
            val shader = GameRenderer.getPositionColorShader() ?: return@draw
            val view = Matrix4f(event.modelViewMatrix).translate(offset.x.toFloat(), offset.y.toFloat(), offset.z.toFloat())
            buffer.bind()
            try {
                buffer.drawWithShader(view, event.projectionMatrix, shader)
            } finally {
                VertexBuffer.unbind()
            }
        }
        val cables = WireClient.frame(camera)
        if (cables.isEmpty() && outlines.isEmpty()) return
        val pose = event.poseStack
        pose.pushPose()
        val buffers = minecraft.renderBuffers().bufferSource()
        if (cables.isNotEmpty()) {
            val solid =
                net.minecraft.client.renderer.RenderType
                    .entitySolid(texture)
            val sink = buffers.getBuffer(solid)
            for (batch in cables) ConfiguratorOutlineMesh.draw(pose.last(), sink, batch, camera)
            buffers.endBatch(solid)
        }
        val type =
            net.minecraft.client.renderer.RenderType
                .entityTranslucentEmissive(texture)
        ConfiguratorOutlineMesh.draw(
            pose.last(),
            buffers.getBuffer(type),
            ConfiguratorOutlineMesh.frame(outlines, event.renderTick + partialTick.toDouble(), camera) {
                ru.lazyhat.compukters.minecraft.peripheral.PeripheralWorldPositions
                    .projectForRender(level, it, partialTick)
            },
        )
        pose.popPose()
        buffers.endBatch(type)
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
        ) { line, x, y, color -> graphics.drawString(minecraft.font, line, x, y, color, true) }
    }
}
