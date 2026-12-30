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
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState
import net.minecraft.client.renderer.feature.ModelFeatureRenderer
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.core.Direction
import net.minecraft.world.level.block.state.properties.BlockStateProperties
import net.minecraft.world.phys.Vec3

class PanelRenderState : BlockEntityRenderState() {
    var facing = Direction.NORTH
    var tick = 0L
    var powered = false
    var alarm = false
    var signals = PanelSignals()
    var ports = emptyList<PanelSocket>()
    var target: PanelSocket? = null
}

class PanelRenderer : BlockEntityRenderer<AssemblyEntity, PanelRenderState> {
    override fun createRenderState() = PanelRenderState()

    override fun extractRenderState(
        entity: AssemblyEntity,
        state: PanelRenderState,
        partialTick: Float,
        cameraPosition: Vec3,
        crumblingOverlay: ModelFeatureRenderer.CrumblingOverlay?,
    ) {
        super.extractRenderState(entity, state, partialTick, cameraPosition, crumblingOverlay)
        state.facing = entity.blockState.getValue(BlockStateProperties.HORIZONTAL_FACING)
        state.tick = entity.level?.gameTime ?: 0L
        state.powered = entity.powered
        state.alarm = entity.celsius >= CpuHeat.THROTTLE && (entity.powered || entity.overheated)
        state.signals = entity.indicators
        state.ports = entity.ports
        state.target = PanelGeometry.target()
    }

    override fun submit(
        state: PanelRenderState,
        pose: PoseStack,
        collector: SubmitNodeCollector,
        camera: CameraRenderState,
    ) {
        PanelGeometry.front(pose, state.facing)
        collector.submitCustomGeometry(pose, RenderTypes.entityTranslucentEmissive(PanelGeometry.texture)) { saved, vertices ->
            PanelGeometry.lights(saved, vertices, state.signals, state.tick, state.alarm, state.powered)
        }
        pose.popPose()
        for (socket in state.ports) {
            val bit = 1 shl socket.index
            PanelGeometry.position(socket, pose)
            collector.submitCustomGeometry(pose, RenderTypes.entityCutout(PanelGeometry.texture)) { saved, vertices ->
                PanelGeometry.socket(
                    socket,
                    state.target,
                    saved,
                    vertices,
                    state.lightCoords,
                    state.signals.linkLit(bit),
                    state.signals.trafficLit(bit, state.tick),
                )
            }
            pose.popPose()
        }
    }
}
