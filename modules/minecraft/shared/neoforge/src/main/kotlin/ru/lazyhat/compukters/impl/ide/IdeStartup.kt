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

package ru.lazyhat.compukters.impl.ide

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.TitleScreen
import ru.lazyhat.compukters.core.LOGGER

/** One request per client launch. Never replace a loading screen, a dialog or a playing world. */
internal class IdeStartup(
    private var pending: Boolean = System.getenv("COMPUKTERS_MC_OPEN_IDE") == "1",
) {
    fun tick(minecraft: Minecraft) {
        if (!pending) return
        val ready = minecraft.isGameLoadFinished && minecraft.overlay == null && minecraft.screen is TitleScreen
        if (consume(ready, minecraft.level != null || minecraft.screen is IdeScreen)) {
            IdeClientBootstrap.open(minecraft)
            if (minecraft.screen is IdeScreen) LOGGER.info { "Compukters IDE opened from title screen" }
        }
    }

    internal fun consume(
        ready: Boolean,
        alreadyOpened: Boolean,
    ): Boolean {
        if (alreadyOpened) pending = false
        if (!pending || !ready) return false
        pending = false
        return true
    }
}
