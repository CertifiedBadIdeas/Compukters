/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.computer

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.GameRules

internal fun ServerLevel.blockDropsEnabled(): Boolean = gameRules.getBoolean(GameRules.RULE_DOBLOCKDROPS)
