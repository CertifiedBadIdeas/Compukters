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

import net.minecraft.core.component.DataComponents
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import ru.lazyhat.compukters.lang.runtime.fs.InstalledDrive
import ru.lazyhat.compukters.lang.runtime.fs.InstalledDrives
import ru.lazyhat.compukters.lang.runtime.fs.VolumeId
import java.util.UUID

private const val VOLUME = "CompuktersVolume"

private fun ItemStack.volume(initialize: Boolean): VolumeId? {
    val data = get(DataComponents.CUSTOM_DATA)?.copyTag()
    val id =
        if (data != null && data.contains(VOLUME)) {
            val value = volumeText(data, VOLUME)
            runCatching { UUID.fromString(value) }.getOrNull()?.takeIf { it.toString() == value } ?: return null
        } else {
            if (!initialize) return null
            UUID.randomUUID().also { id ->
                CustomData.update(DataComponents.CUSTOM_DATA, this) { it.putString(VOLUME, id.toString()) }
            }
        }
    if (id.mostSignificantBits == 0L && id.leastSignificantBits == 0L) return null
    return VolumeId.fromLongs(id.mostSignificantBits, id.leastSignificantBits)
}

// Inspect only item metadata while the menu is open. An ID is not proof of a bootable OS.
internal fun AssemblyStorage.driveNotice(): BootNotice {
    var first = true
    var fresh = false
    var previous: VolumeId? = null
    for (index in model.layout.drives.indices) {
        val stack = model.stack(chassis, Socket(Kind.STORAGE, index))
        if (stack.isEmpty) continue
        if (stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.contains(VOLUME) == true) {
            val volume = stack.volume(false) ?: return BootNotice.INVALID_DISK
            if (volume == previous) return BootNotice.INVALID_DISK
            previous = volume
        } else if (first) {
            fresh = true
        }
        first = false
    }
    return if (fresh) BootNotice.NEW_DISK else BootNotice.READY
}

internal fun AssemblyStorage.drives(initialize: Boolean = false): InstalledDrives? {
    val installed = mutableListOf<InstalledDrive>()
    for (index in model.layout.drives.indices) {
        val stack = model.stack(chassis, Socket(Kind.STORAGE, index))
        if (stack.isEmpty) continue
        val part = Part.of(stack) ?: return null
        if (part.kind != Kind.STORAGE || stack.count != 1) return null
        val volume = stack.volume(initialize) ?: return null
        if (installed.any { it.volume == volume }) return null
        installed += InstalledDrive(volume, part.storageMiB)
    }
    return InstalledDrives(installed.firstOrNull() ?: return null, installed.getOrNull(1))
}

// Include empty sockets as well as part types so rearranging identical-capacity drives invalidates resume.
internal fun AssemblyStorage.configuration(drives: InstalledDrives): String =
    model.name + "|" + model.sockets.joinToString(",") { Part.of(model.stack(chassis, it))?.registryKey.orEmpty() } +
        "|" + listOfNotNull(drives.root, drives.data).joinToString(",") { UUID(it.volume.highBits, it.volume.lowBits).toString() }
