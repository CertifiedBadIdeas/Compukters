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

package ru.lazyhat.compukters.minecraft.peripheral

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals

class PeripheralInspectionTest {
    @Test
    fun `assignment distinguishes invalid free owned and conflicting names`() {
        val target = device("create", "controller", 1)
        val occupied = device("create", "speedometer", 2)
        val directory = PeripheralDeviceDirectory(listOf(PeripheralDeviceName(target, "motor"), PeripheralDeviceName(occupied, "input")))
        val devices = setOf(target, occupied)

        assertEquals(PeripheralCandidateStatus.INVALID, assignPeripheralName(directory, devices, target, "not a name"))
        assertEquals(PeripheralCandidateStatus.TARGET, assignPeripheralName(directory, devices, target, "MOTOR"))
        assertEquals(PeripheralCandidateStatus.CONFLICT, assignPeripheralName(directory, devices, target, "input"))
        assertEquals("motor", directory.nameOf(target))
        assertEquals(PeripheralCandidateStatus.TARGET, assignPeripheralName(directory, devices, target, "output"))
        assertEquals("output", directory.nameOf(target))
    }

    private fun device(
        provider: String,
        key: String,
        x: Int,
    ) = PeripheralDeviceIdentity(provider, "minecraft:overworld", BlockPos(x, 64, 0), key)
}
