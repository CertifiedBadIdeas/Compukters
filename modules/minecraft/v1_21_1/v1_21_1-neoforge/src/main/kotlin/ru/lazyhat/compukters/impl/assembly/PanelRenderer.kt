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

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.client.renderer.RenderType
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer
import net.minecraft.world.level.block.state.properties.BlockStateProperties

object SocketRenderer {
    private val metal = RenderType.entityCutoutNoCull(PanelGeometry.texture)

    fun target(): PanelSocket? = PanelGeometry.target()

    fun draw(
        socket: PanelSocket,
        target: PanelSocket?,
        pose: PoseStack,
        buffers: MultiBufferSource,
        light: Int,
        link: Boolean = false,
        traffic: Boolean = false,
    ) {
        PanelGeometry.position(socket, pose)
        PanelGeometry.socket(socket, target, pose.last(), buffers.getBuffer(metal), light, link, traffic)
        pose.popPose()
    }
}

class PanelRenderer : BlockEntityRenderer<AssemblyEntity> {
    private val light = RenderType.entityTranslucentEmissive(PanelGeometry.texture)

    override fun render(
        entity: AssemblyEntity,
        partialTick: Float,
        pose: PoseStack,
        buffers: MultiBufferSource,
        packedLight: Int,
        packedOverlay: Int,
    ) {
        val state = entity.blockState
        val tick = entity.level?.gameTime ?: return
        val signals = entity.indicators
        val vertices = buffers.getBuffer(light)
        PanelGeometry.front(pose, state.getValue(BlockStateProperties.HORIZONTAL_FACING))
        val alarm = entity.celsius >= CpuHeat.THROTTLE && (entity.powered || entity.overheated)
        PanelGeometry.lights(pose.last(), vertices, signals, tick, alarm, entity.powered)
        pose.popPose()
        val target = SocketRenderer.target()
        for (socket in entity.ports) {
            val bit = 1 shl socket.index
            SocketRenderer.draw(socket, target, pose, buffers, packedLight, signals.linkLit(bit), signals.trafficLit(bit, tick))
        }
    }
}
