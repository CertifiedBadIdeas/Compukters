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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DroneExperienceTest {
    @Test
    fun `overflow remains available to drop and only real transfers mark the housing dirty`() {
        var changes = 0
        val xp = DroneExperience { changes++ }
        xp.load(DroneExperience.CAPACITY - 2)
        assertEquals(Int.MAX_VALUE - 2, xp.deposit(Int.MAX_VALUE))
        assertEquals(7, xp.deposit(7))
        assertEquals(DroneExperience.CAPACITY, xp.points)
        assertEquals(1, changes)
        assertEquals(4, xp.withdraw(4))
        assertEquals(DroneExperience.CAPACITY - 4, xp.withdraw(Int.MAX_VALUE))
        assertEquals(0, xp.withdraw(Int.MAX_VALUE))
        assertEquals(0, xp.points)
        assertEquals(3, changes)
    }

    @Test
    fun `invalid balances are bounded and negative transfers are rejected`() {
        val xp = DroneExperience { error("unexpected mutation") }
        xp.load(Int.MIN_VALUE)
        assertEquals(0, xp.points)
        xp.load(Int.MAX_VALUE)
        assertEquals(DroneExperience.CAPACITY, xp.points)
        assertFailsWith<IllegalArgumentException> { xp.withdraw(-1) }
        assertFailsWith<IllegalArgumentException> { xp.deposit(-1) }
    }
}
