/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.network

import com.mojang.serialization.Codec
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.util.datafix.DataFixTypes
import net.minecraft.world.level.saveddata.SavedData
import net.minecraft.world.level.saveddata.SavedDataType
import java.nio.ByteBuffer
import java.util.function.Supplier

class EthernetStorage(
    val book: EthernetBook = EthernetBook(),
) : SavedData() {
    init {
        book.dirty = { setDirty() }
    }

    companion object {
        fun selected(player: net.minecraft.server.level.ServerPlayer) = player.inventory.selectedSlot

        private val type =
            SavedDataType(
                Identifier.fromNamespaceAndPath("compukters", "ethernet"),
                Supplier { EthernetStorage() },
                Codec.BYTE_BUFFER.listOf().fieldOf("lines").codec().xmap(
                    { records ->
                        EthernetStorage(
                            EthernetBook(
                                records.map { b ->
                                    ByteArray(b.remaining()).also { b.duplicate().get(it) }
                                },
                            ),
                        )
                    },
                    { storage: EthernetStorage -> storage.book.snapshot().map { ByteBuffer.wrap(it) } },
                ),
                DataFixTypes.LEVEL,
            )

        fun get(level: ServerLevel): EthernetBook = level.dataStorage.computeIfAbsent(type).book

        fun string(
            tag: CompoundTag,
            key: String,
        ): String = tag.getStringOr(key, "")
    }
}
