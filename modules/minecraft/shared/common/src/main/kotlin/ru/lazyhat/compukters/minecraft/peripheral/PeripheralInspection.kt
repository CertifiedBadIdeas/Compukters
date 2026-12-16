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

internal enum class PeripheralCandidateStatus {
    INVALID,
    TARGET,
    CONFLICT,
}

internal fun assignPeripheralName(
    directory: PeripheralDeviceDirectory,
    reachable: Set<PeripheralDeviceIdentity>,
    target: PeripheralDeviceIdentity,
    requestedName: String,
): PeripheralCandidateStatus {
    val normalized = runCatching { normalizePeripheralName(requestedName) }.getOrNull() ?: return PeripheralCandidateStatus.INVALID
    if (reachable.any { identity -> identity != target && directory.nameOf(identity) == normalized }) {
        return PeripheralCandidateStatus.CONFLICT
    }
    directory.setName(target, normalized)
    return PeripheralCandidateStatus.TARGET
}
