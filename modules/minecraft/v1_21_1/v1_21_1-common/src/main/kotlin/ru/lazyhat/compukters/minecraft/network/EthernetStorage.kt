/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.minecraft.network

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.ByteArrayTag
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.saveddata.SavedData

class EthernetStorage(
    val book: EthernetBook = EthernetBook(),
) : SavedData() {
    init {
        book.dirty = { setDirty() }
    }

    override fun save(
        output: CompoundTag,
        registries: HolderLookup.Provider,
    ): CompoundTag {
        val records = ListTag()
        for (bytes in book.snapshot())records.add(ByteArrayTag(bytes))
        output.put("lines", records)
        return output
    }

    companion object {
        fun selected(player: net.minecraft.server.level.ServerPlayer) = player.inventory.selected

        private val factory =
            SavedData.Factory({ EthernetStorage() }, { input, _ ->
                EthernetStorage(EthernetBook(input.getList("lines", Tag.TAG_BYTE_ARRAY.toInt()).map { (it as ByteArrayTag).asByteArray }))
            }, null)

        fun get(level: ServerLevel): EthernetBook = level.dataStorage.computeIfAbsent(factory, "compukters_ethernet").book

        fun string(
            tag: CompoundTag,
            key: String,
        ): String = tag.getString(key)
    }
}
