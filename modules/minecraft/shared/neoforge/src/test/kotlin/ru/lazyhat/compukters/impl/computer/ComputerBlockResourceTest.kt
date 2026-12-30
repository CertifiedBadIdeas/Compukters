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

package ru.lazyhat.compukters.impl.computer

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import ru.lazyhat.compukters.impl.assembly.Chassis
import ru.lazyhat.compukters.impl.assembly.Part
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class ComputerBlockResourceTest {
    @Test
    fun `modular cases resolve every faceplate and component without the stand`() {
        val root = "/assets/compukters"
        val names = listOf("en_us", "ru_ru").map { resourceJson("$root/lang/$it.json") }
        val models = mutableSetOf<String>()
        for (case in Chassis.entries) {
            val name = case.name.lowercase()
            for (lang in names) assertNotNull(lang["block.compukters.$name"])
            val parts = resourceJson("$root/blockstates/$name.json").getAsJsonArray("multipart")
            for (part in parts) {
                val model = part.asJsonObject.getAsJsonObject("apply")["model"].asString
                models.add(model.removePrefix("compukters:"))
            }
            val parent = resourceJson("$root/models/item/$name.json")["parent"].asString
            models.add(parent.removePrefix("compukters:"))
            resourceJson("/data/compukters/loot_table/blocks/$name.json")
        }
        for (part in Part.entries) {
            val name = "desktop_${part.registryKey}"
            for (lang in names) assertNotNull(lang["item.compukters.$name"])
            models.add("item/$name")
        }
        for (id in models) {
            val model = resourceJson("$root/models/$id.json")
            for ((_, value) in model.getAsJsonObject("textures").entrySet()) {
                val texture = value.asString
                if (texture.startsWith("#")) continue
                resourceBytes("$root/textures/" + texture.removePrefix("compukters:") + ".png")
            }
        }
        for (sprite in listOf("components", "desktop", "industrial", "rotor")) {
            resourceBytes("$root/textures/gui/$sprite.png")
        }
        resourceBytes("$root/textures/misc/indicator.png")
    }

    @Test
    fun `shared textures for the drone and switch retain their original pixels`() {
        EXPECTED_TEXTURE_HASHES.forEach { (name, expectedHash) ->
            val bytes = resourceBytes("/assets/compukters/textures/block/compukter/$name.png")
            val image = assertNotNull(ImageIO.read(ByteArrayInputStream(bytes)))

            assertEquals(16, image.width, name)
            assertEquals(16, image.height, name)
            assertEquals(expectedHash, bytes.sha256(), name)
        }
    }

    @Test
    fun `creative computer retains its ports and has no survival drop`() {
        val model = resourceJson("/assets/compukters/models/block/compukter.json")
        val textures = model.getAsJsonObject("textures")
        assertEquals(0, resourceJson("/data/compukters/loot_table/blocks/compukter.json").getAsJsonArray("pools").size())
        for (face in listOf("front", "back", "side")) {
            assertEquals("compukters:block/creative_$face", textures[face].asString)
            checkSprite("block/creative_$face")
        }

        val faces = model.getAsJsonArray("elements")[0].asJsonObject.getAsJsonObject("faces")
        assertEquals("#front", faces.textureFor("north"))
        assertEquals("#back", faces.textureFor("south"))
        listOf("east", "west", "up", "down").forEach { face ->
            assertEquals("#side", faces.textureFor(face), face)
        }
    }

    @Test
    fun `blockstate rotates the front for every horizontal facing`() {
        for ((block, count) in mapOf("compukter" to 2, "network_switch" to 4)) {
            val parts = resourceJson("/assets/compukters/blockstates/$block.json").getAsJsonArray("multipart")
            for ((i, face) in listOf("north", "east", "south", "west").withIndex()) {
                val panel = parts.map { it.asJsonObject }.filter { it.getAsJsonObject("when")["facing"].asString == face }
                assertEquals(1 + count * 2, panel.size)
                assertEquals("compukters:block/$block", panel.first().getAsJsonObject("apply")["model"].asString)
                for (part in panel) {
                    val model = part.getAsJsonObject("apply")
                    assertEquals(i * 90, model["y"].asInt)
                    resourceJson("/assets/compukters/models/" + model["model"].asString.substringAfter(':') + ".json")
                }
                for (socket in 0 until count) {
                    val lit = panel.mapNotNull { it.getAsJsonObject("when")["port$socket"]?.asString }
                    assertEquals(listOf("1", "2"), lit)
                }
            }
        }
    }

    @Test
    fun `each RJ45 has two light windows inside the upper rim`() {
        for ((block, prefix) in mapOf("compukter" to "pc", "network_switch" to "switch")) {
            fun elements(name: String) =
                resourceJson("/assets/compukters/models/block/$name.json")
                    .getAsJsonArray("elements")
                    .map { it.asJsonObject }
            val rims = elements(block).filter { it.getAsJsonObject("faces").textureFor("north") == "#steel" }
            assertEquals(if (prefix == "pc") 2 else 4, rims.size)
            for ((index, rim) in rims.withIndex()) {
                val lights = elements("ethernet_$prefix${index}_1")
                assertEquals(2, lights.size)
                for (light in lights) {
                    for (axis in 0..1) {
                        val low = rim.getAsJsonArray("from")[axis].asDouble
                        val high = rim.getAsJsonArray("to")[axis].asDouble
                        val start = light.getAsJsonArray("from")[axis].asDouble
                        val end = light.getAsJsonArray("to")[axis].asDouble
                        kotlin.test.assertTrue(start >= low && end <= high && (axis == 0 || start > high - 1))
                    }
                }
            }
        }
    }

    @Test
    fun `creative tab has a localized title`() {
        val translations = resourceJson("/assets/compukters/lang/en_us.json")

        assertEquals("Compukters", translations["itemGroup.compukters"].asString)
    }

    @Test
    fun `installation tools replace the old cable block`() {
        val translations = resourceJson("/assets/compukters/lang/en_us.json")
        for (item in listOf(
            "ethernet_reel",
            "ethernet_cable",
            "cable_stripper",
            "cable_crimper",
            "rj45",
            "cable_tape",
            "cable_tester",
            "empty_spool",
        )) {
            assertNotNull(translations["item.compukters.$item"])
            assertNotNull(resourceJson("/assets/compukters/models/item/$item.json")["elements"])
        }
        assertEquals(null, javaClass.getResource("/assets/compukters/blockstates/peripheral_cable.json"))
    }

    @Test
    fun `display covers the full face and has its own enclosure`() {
        val model = resourceJson("/assets/compukters/models/block/display.json")
        assertEquals("minecraft:block/cube", model["parent"].asString)
        val textures = model.getAsJsonObject("textures")
        val faces = mapOf("north" to "front", "south" to "back", "west" to "side", "east" to "side", "up" to "lid", "down" to "lid")
        for ((face, sprite) in faces) {
            assertEquals("compukters:block/display_$sprite", textures[face].asString)
            checkSprite("block/display_$sprite")
        }
    }

    private fun checkSprite(name: String) {
        val bytes = resourceBytes("/assets/compukters/textures/$name.png")
        val image = assertNotNull(ImageIO.read(ByteArrayInputStream(bytes)), name)
        assertEquals(32, image.width, name)
        assertEquals(32, image.height, name)
    }

    @Test
    fun `peripheral configurator has an item model and instructions`() {
        checkSprite("item/peripheral_configurator")
        val model = resourceJson("/assets/compukters/models/item/peripheral_configurator.json")
        assertEquals("minecraft:item/generated", model["parent"].asString)
        assertEquals("compukters:item/peripheral_configurator", model.getAsJsonObject("textures")["layer0"].asString)

        val translations = resourceJson("/assets/compukters/lang/en_us.json")
        assertEquals("Peripheral Configurator", translations["item.compukters.peripheral_configurator"].asString)
        assertNotNull(translations["screen.compukters.peripheral_configurator.name"])
        assertNotNull(translations["item.compukters.peripheral_configurator.cleared"])
    }

    private fun resourceBytes(path: String): ByteArray = assertNotNull(javaClass.getResourceAsStream(path), path).use { it.readAllBytes() }

    private fun resourceJson(path: String): JsonObject =
        resourceBytes(path).inputStream().reader(Charsets.UTF_8).use { JsonParser.parseReader(it).asJsonObject }

    private fun ByteArray.sha256(): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(this)
            .joinToString("") { byte -> "%02x".format(byte) }

    private fun JsonObject.textureFor(face: String): String = getAsJsonObject(face)["texture"].asString

    private fun JsonObject.bounds(): Pair<List<Int>, List<Int>> =
        getAsJsonArray("from").map { it.asInt } to getAsJsonArray("to").map { it.asInt }

    companion object {
        private val EXPECTED_TEXTURE_HASHES =
            mapOf(
                "front" to "5c3f69e98125aef9809647c73ae59d1fb25e8891c94cd0e366881519b37785a0",
                "side" to "0881e37bb6164825e7355b5b1304cb2837762fa7b9c45340bbf3b927369b7c49",
                "back" to "8d4d20e411022ead50de036fcf15f59cc1661e10fdcd889a5d487cc5279e6fc2",
            )
    }
}
