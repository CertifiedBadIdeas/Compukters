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

package ru.lazyhat.compukters.minecraft.computer

import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import ru.lazyhat.compukters.lang.runtime.vm.RadioPosition
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class RadioAntennaTest {
    @Test
    fun `project the live block center and suppress unavailable positions`() {
        val plot = BlockPos(20481032, 128, 20481032)
        var projected: Vec3? = null
        val antenna =
            RadioAntenna(5, plot) {
                assertEquals(Vec3.atCenterOf(plot), it)
                projected
            }
        assertNull(antenna.sample())
        projected = Vec3(-0.01, 42.999, -64.0)
        val first = antenna.sample()
        assertEquals(RadioPosition(5, -1, 42, -64), first)
        projected = Vec3(-0.99, 42.0, -63.01)
        assertSame(first, antenna.sample())
        projected = null
        assertNull(antenna.sample())
        projected = Vec3(0.0, 43.0, -64.01)
        assertEquals(RadioPosition(5, 0, 43, -65), antenna.sample())
    }

    @Test
    fun `a ground drone moves across negative cell boundaries`() {
        val antenna = RadioAntenna(4, BlockPos(1, 3, 5)) { it }
        assertEquals(RadioPosition(4, 1, 3, 5), antenna.sample())
        antenna.move(BlockPos(-65, -1, -3))
        assertEquals(RadioPosition(4, -65, -1, -3), antenna.sample())
    }
}
