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

package ru.lazyhat.compukters.lang.runtime.vm

/** Installed logical memory shared by every process on one computer. */
data class VmGuestRam(
    val bytes: Int,
) {
    init {
        require(bytes in 32..MAX_BYTES && bytes % 16 == 0) {
            "Guest RAM must be 32..$MAX_BYTES bytes in multiples of 16"
        }
    }

    companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        val DEFAULT = VmGuestRam(256 * 1024)
    }
}
