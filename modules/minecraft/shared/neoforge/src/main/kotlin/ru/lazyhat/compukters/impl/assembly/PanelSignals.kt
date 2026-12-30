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

data class PanelSignals(
    val storage: Boolean = false,
    val links: Int = 0,
    val traffic: Int = 0,
) {
    val bits get() = (if (storage) 1 else 0) or (links shl 1) or (traffic shl 6)

    fun diskLit(tick: Long) = storage && tick % 8 < 4

    fun linkLit(port: Int) = links and port != 0

    fun trafficLit(
        port: Int,
        tick: Long,
    ) = traffic and port != 0 && (tick + port) % 6 < 3

    companion object {
        const val ONBOARD = 1
        private const val PORTS = 31 // Onboard plus four expansion positions.
        val TEST = PanelSignals(true, PORTS, PORTS)

        fun fromBits(bits: Int) = PanelSignals(bits and 1 != 0, bits shr 1 and PORTS, bits shr 6 and PORTS)
    }
}
