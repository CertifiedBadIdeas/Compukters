/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import com.mojang.blaze3d.buffers.GpuBuffer
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.RenderPipelines
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.neoforged.neoforge.client.event.RenderGuiEvent
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.neoforge.common.NeoForge
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f
import ru.lazyhat.compukters.impl.compat.Identifier
import ru.lazyhat.compukters.impl.network.WireBatches
import ru.lazyhat.compukters.impl.network.WireBuffers
import ru.lazyhat.compukters.impl.network.WireClient
import java.util.OptionalDouble
import java.util.OptionalInt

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
        NeoForge.EVENT_BUS.addListener(::extract)
        NeoForge.EVENT_BUS.addListener(::submit)
        NeoForge.EVENT_BUS.addListener(::drawInstalled)
    }

    private val key =
        net.minecraft.util.context
            .ContextKey<List<ConfiguratorOutlineMesh.Vertex>>(Identifier.fromNamespaceAndPath("compukters", "configurator_overlay"))

    private val staticKey =
        net.minecraft.util.context
            .ContextKey<List<WireBatches.Batch>>(Identifier.fromNamespaceAndPath("compukters", "installed_cables"))

    private class Geometry(
        val vertices: GpuBuffer,
        val count: Int,
    ) : AutoCloseable {
        override fun close() {
            vertices.close()
        }
    }

    private val installed = WireBuffers<Geometry>()

    private fun drawInstalled(event: RenderLevelStageEvent.AfterOpaqueFeatures) {
        val camera = event.levelRenderState.cameraRenderState
        val target = Minecraft.getInstance().mainRenderTarget
        installed.draw(
            event.levelRenderState.getRenderData(staticKey).orEmpty(),
            camera.pos,
            { camera.cullFrustum?.isVisible(it) != false },
            { batch, sides ->
                ByteBufferBuilder(65536).use { raw ->
                    batch.build(raw, sides)?.use { mesh ->
                        val vertices = RenderSystem.getDevice().createBuffer({ "Ethernet" }, GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer())
                        Geometry(vertices, mesh.drawState().indexCount())
                    }
                }
            },
        ) { geometry, offset ->
            val vertices = geometry.vertices
            val view = Matrix4f(event.modelViewMatrix).translate(offset.x.toFloat(), offset.y.toFloat(), offset.z.toFloat())
            val transform = RenderSystem.getDynamicUniforms().writeTransform(view, Vector4f(1f), Vector3f(), Matrix4f())
            val indices = RenderSystem.getSequentialBuffer(VertexFormat.Mode.QUADS)
            val indexBuffer = indices.getBuffer(geometry.count)
            RenderSystem
                .getDevice()
                .createCommandEncoder()
                .createRenderPass(
                    { "Ethernet" },
                    requireNotNull(target.colorTextureView),
                    OptionalInt.empty(),
                    target.depthTextureView,
                    OptionalDouble.empty(),
                ).use { pass ->
                    pass.setPipeline(RenderPipelines.DEBUG_QUADS)
                    RenderSystem.bindDefaultUniforms(pass)
                    pass.setUniform("DynamicTransforms", transform)
                    pass.setVertexBuffer(0, vertices)
                    pass.setIndexBuffer(indexBuffer, indices.type())
                    pass.drawIndexed(0, 0, geometry.count, 1)
                }
        }
    }

    private val wireKey =
        net.minecraft.util.context.ContextKey<List<List<ConfiguratorOutlineMesh.Vertex>>>(
            Identifier.fromNamespaceAndPath("compukters", "ethernet"),
        )

    private fun extract(event: net.neoforged.neoforge.client.event.ExtractLevelRenderStateEvent) {
        event.renderState.setRenderData(staticKey, WireClient.batches())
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
            WireClient.frame(event.renderState.cameraRenderState.pos),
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
