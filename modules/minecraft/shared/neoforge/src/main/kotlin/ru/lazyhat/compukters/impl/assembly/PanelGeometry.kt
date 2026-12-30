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
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.math.Axis
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.core.Direction
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.BlockHitResult
import ru.lazyhat.compukters.impl.compat.Identifier
import ru.lazyhat.compukters.impl.registry.CompuktersRegistry

internal object PanelGeometry {
    val texture = Identifier.fromNamespaceAndPath(MOD, "textures/misc/indicator.png")

    private fun cable(stack: ItemStack) = stack.item === CompuktersRegistry.PATCH.get() || stack.item === CompuktersRegistry.REEL.get()

    fun target(): PanelSocket? {
        val client = Minecraft.getInstance()
        val player = client.player ?: return null
        val hit = client.hitResult as? BlockHitResult ?: return null
        val panel = client.level?.getBlockEntity(hit.blockPos) as? EthernetPanel ?: return null
        if (!cable(player.mainHandItem) && !cable(player.offhandItem)) return null
        return panel.socketAt(hit)
    }

    fun position(
        socket: PanelSocket,
        pose: PoseStack,
    ) {
        val p = socket.centre
        val owner = socket.owner
        pose.pushPose()
        pose.translate(p.x - owner.x, p.y - owner.y, p.z - owner.z)
        pose.mulPose(Axis.YP.rotationDegrees(-socket.face.toYRot()))
        pose.scale(1f / 48, 1f / 48, 1f / 48)
    }

    fun socket(
        socket: PanelSocket,
        target: PanelSocket?,
        matrix: PoseStack.Pose,
        vertices: VertexConsumer,
        light: Int,
        link: Boolean,
        traffic: Boolean,
    ) {
        fun point(
            x: Float,
            y: Float,
            z: Float,
            color: Int,
            brightness: Int,
        ) {
            vertices
                .addVertex(matrix, x, y, z)
                .setColor(color or 0xff000000.toInt())
                .setUv(.5f, .5f)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(brightness)
                .setNormal(matrix, 0f, 0f, 1f)
        }

        fun face(
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            z: Float,
            color: Int,
            lit: Boolean = false,
        ) {
            val brightness = if (lit) 0xf000f0 else light
            point(x, y, z, color, brightness)
            point(x + w, y, z, color, brightness)
            point(x + w, y + h, z, color, brightness)
            point(x, y + h, z, color, brightness)
        }

        fun wall(
            x: Float,
            y: Float,
            dx: Float,
            dy: Float,
            color: Int,
        ) {
            point(x, y, .06f, color, light)
            point(x + dx, y + dy, .06f, color, light)
            point(x + dx, y + dy, 1.1f, color, light)
            point(x, y, 1.1f, color, light)
        }

        // Raised steel surround and recessed opening, with a notch between the two LEDs.
        face(-7f, -6f, 14f, 12f, .06f, 0x11151c)
        for (sign in listOf(-1f, 1f)) {
            wall(sign * 6.4f, -6f, 0f, 12f, 0x545e68)
            wall(-6.4f, sign * 6f, 12.8f, 0f, 0x778490)
            wall(sign * 5.3f, -5f, 0f, 8.5f, 0x343b44)
        }
        wall(-5.3f, -5f, 10.6f, 0f, 0x535966)
        wall(-5.3f, 3.5f, 10.6f, 0f, 0x242934)
        face(-6.4f, -6f, 12.8f, 1f, 1.1f, 0x89969f)
        face(-6.4f, -5f, 1.1f, 8.5f, 1.1f, 0xb9c4cb)
        face(5.3f, -5f, 1.1f, 8.5f, 1.1f, 0x95a3af)
        face(-6.4f, 3.5f, 12.8f, 2.5f, 1.1f, 0xc3cdd0)
        face(-1.9f, 3.4f, 3.8f, 1.8f, 1.13f, 0x10151c)
        face(-3.8f, -2.7f, 7.6f, .85f, .16f, 0xf4a134)
        face(-6f, 3.75f, 3.7f, 1.75f, 1.2f, if (link) 0x53ffcd else 0x344047, link)
        face(2.3f, 3.75f, 3.7f, 1.75f, 1.2f, if (traffic) 0xffc444 else 0x344047, traffic)
        if (socket == target) {
            for (y in listOf(-6f, 5.4f)) face(-6.4f, y, 12.8f, .6f, 1.3f, 0x68ffdc, true)
        }
    }

    fun front(
        pose: PoseStack,
        facing: Direction,
    ) {
        pose.pushPose()
        pose.translate(0.5, 0.0, 0.5)
        pose.mulPose(Axis.YP.rotationDegrees(-facing.toYRot()))
        pose.scale(1f / 32, 1f / 32, 1f / 32)
    }

    fun lights(
        saved: PoseStack.Pose,
        vertices: VertexConsumer,
        signals: PanelSignals,
        tick: Long,
        alarm: Boolean,
        powered: Boolean,
    ) {
        // Coordinates in 32px texture units, measured from the bottom of each face.
        fun rect(
            x: Float,
            y: Float,
            w: Float,
            h: Float,
            z: Float,
            color: Int,
        ) {
            fun vertex(
                u: Float,
                v: Float,
            ) {
                vertices
                    .addVertex(saved, u - 16, v, z)
                    .setColor(color or 0xff000000.toInt())
                    .setUv(0.5f, 0.5f)
                    .setOverlay(OverlayTexture.NO_OVERLAY)
                    .setLight(0xf000f0)
                    .setNormal(saved, 0f, 0f, 1f)
            }
            vertex(x, y)
            vertex(x + w, y)
            vertex(x + w, y + h)
            vertex(x, y + h)
        }

        val power =
            when {
                alarm && tick % 10 < 5 -> 0xff3930
                powered -> 0xffb54d
                else -> 0x844729
            }
        val dark = 0x223342
        val green = 0x53ffcd
        val amber = 0xffc444
        rect(9f, 5f, 1f, 3f, 16.03f, power)
        rect(13f, 5f, 1f, 3f, 16.03f, power)
        rect(10f, 4f, 3f, 1f, 16.03f, power)
        rect(11f, 6f, 1f, 3f, 16.03f, power)
        rect(17f, 2f, 3f, 2f, 16.03f, if (powered) green else dark)
        rect(22f, 2f, 3f, 2f, 16.03f, if (signals.diskLit(tick)) amber else dark)
    }
}
