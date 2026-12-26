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

package ru.lazyhat.compukters.ide.analysis.k2.query

import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.ide.analysis.AnalysisQuery
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.DeclarationLocation
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.editor.EditorRange
import java.nio.file.Path
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class DeclarationQueryTest {
    @Test
    fun `editor navigation accepts the caret at the end of a name`() {
        val source = "// 😀\r\n\r\nfun target() = 1\r\nfun use() = target()"
        K2QueryFixture.source("main.kt" to source).use { fixture ->
            val path = VirtualSourcePath.kotlin("main.kt")
            for (offset in listOf(source.indexOf('('), source.lastIndexOf('('))) {
                val query = AnalysisQuery.Declaration(fixture.identity, path, offset)
                val result = fixture.execute(query) as AnalysisResult.Declaration
                assertEquals(listOf(sourceLocation("main.kt", source.indexOf("target"), "target")), result.locations)
            }
            val space = AnalysisQuery.Declaration(fixture.identity, path, source.indexOf("= 1"))
            assertEquals(emptyList(), (fixture.execute(space) as AnalysisResult.Declaration).locations)
        }
    }

    @Test
    fun `literal words and comments do not link to enclosing calls but interpolated references navigate`() {
        val source =
            listOf(
                "class Item(val field: Int)",
                "fun show(value: Any?) {}",
                "fun run(item: Item) {",
                "    show(\"plain \$item \${item.field}\")",
                "    show(\"\"\"raw words\"\"\")",
                "    show(/* comment */ null)",
                "    show(true)",
                "    show(false)",
                "    show(123)",
                "}",
            ).joinToString("\n")
        K2QueryFixture.source("main.kt" to source).use { fixture ->
            fun locations(word: String): List<DeclarationLocation> {
                val query = AnalysisQuery.Declaration(fixture.identity, VirtualSourcePath.kotlin("main.kt"), source.lastIndexOf(word) + 1)
                return (fixture.execute(query) as AnalysisResult.Declaration).locations
            }
            for (word in listOf("plain", "words", "comment", "null", "true", "false", "123")) {
                assertEquals(emptyList(), locations(word), word)
            }
            assertEquals(listOf(sourceLocation("main.kt", source.indexOf("item:"), "item")), locations("\$item"))
            assertEquals(listOf(sourceLocation("main.kt", source.indexOf("field"), "field")), locations("field"))
        }
    }

    @Test
    fun `navigation inside function types enum branches and named arguments`() {
        val source =
            """
            import compukter.drone.*
            import compukter.drone.MoveError.ATTACHED
            fun visit(handler: (MoveError) -> MoveResult, nested: ((Cargo?) -> Unit) -> TransferResult?) {
                val move = Drone.current.forward(steps = 3)
                when (move.error) {
                    ATTACHED -> return
                    MoveError.OCCUPIED -> return
                    else -> return
                }
            }
            """.trimIndent()
        val names = listOf("MoveError", "MoveResult", "Cargo", "Unit", "TransferResult", "ATTACHED", "OCCUPIED", "steps")
        K2QueryFixture.sourceWithGuestApi(true, "main.kt" to source).use { fixture ->
            for (name in names) {
                fixture.assertNavigation(name, source.indexOf(name, source.indexOf("fun visit")))
            }
        }
    }

    @Test
    fun `navigation within the attached drone source itself`() {
        val path = "compukters-platform/sources/libraries/compukter-core/compukter/drone/Drone.kt"
        val guestApi = Path.of(requireNotNull(System.getProperty("compukters.test.guestApi")))
        val source =
            ZipFile(guestApi.toFile()).use { archive ->
                archive.getInputStream(requireNotNull(archive.getEntry(path))).reader().readText()
            }
        K2QueryFixture.sourceWithGuestApi(true, path to source).use { fixture ->
            for ((name, after) in listOf(
                "MoveError" to "handler:",
                "Unit" to "handler:",
                "MoveResult" to "handler:",
                "BLOCKED" to "when (result)",
                "OCCUPIED" to "when (result)",
                "Int" to "fun forward(",
                "MoveResult" to "fun forward(",
            )) {
                fixture.assertNavigation(name, source.indexOf(name, source.indexOf(after)))
            }
            fixture.assertNavigation("IllegalStateException", source.lastIndexOf("IllegalStateException"))
            val message = "This computer has no drone drive"
            val start = source.indexOf(message)
            require(start >= 0)
            for (word in Regex("[a-zA-Z]+").findAll(message)) {
                val query = AnalysisQuery.Declaration(fixture.identity, VirtualSourcePath.kotlin(path), start + word.range.first)
                assertEquals(emptyList(), (fixture.execute(query) as AnalysisResult.Declaration).locations, word.value)
            }
            val constructor = source.indexOf("DroneController(0)")
            require(constructor >= 0)
            fixture.assertNavigation("DroneController", constructor)
            for (literal in Regex("""\b(null|[0-9]+)\b""").findAll(source)) {
                val result =
                    fixture.execute(
                        AnalysisQuery.Declaration(fixture.identity, VirtualSourcePath.kotlin(path), literal.range.first),
                    ) as AnalysisResult.Declaration
                assertEquals(emptyList(), result.locations)
            }
        }
    }

    @Test
    fun `member properties and enum constants navigate across project files`() {
        val declarations =
            """
            package demo
            enum class Status { WAIT, READY }
            class Flight(val remaining: Int) {
                val status: Status get() = Status.READY
            }
            """.trimIndent()
        val usage =
            """
            package demo
            fun main() {
                val flight = Flight(2)
                val count = flight.remaining
                val ready = flight.status == Status.READY
            }
            """.trimIndent()
        K2QueryFixture.source("declarations.kt" to declarations, "main.kt" to usage).use { fixture ->
            for (name in listOf("Flight", "remaining", "status", "Status", "READY")) {
                val result =
                    fixture.execute(
                        AnalysisQuery.Declaration(fixture.identity, VirtualSourcePath.kotlin("main.kt"), usage.lastIndexOf(name) + 1),
                    ) as AnalysisResult.Declaration
                assertEquals(listOf(sourceLocation("declarations.kt", declarations.indexOf(name), name)), result.locations, name)
            }
        }
    }

    @Test
    fun `drone and inventory members navigate to their exact library identifiers`() {
        val source =
            """
            import compukter.drone.*
            import compukter.terminal.*
            import kotlin.math.Vector2i
            import compukter.peripheral.Side
            fun main() {
                val drone = Drone.current
                val result = drone.forward(2)
                val left = result.remaining
                val done = result.completed
                val ok = result.isSuccess
                val blocked = result.error == MoveError.BLOCKED
                val hold = Inventory.current
                val size = hold.size
                val loaded = hold.pull(Side.bottom, 1)
                val rest = loaded.remaining
                val full = loaded.error == TransferError.FULL
                val action = TerminalKeyAction.PRESS
                val value = TerminalEvent.Text("ok").text
                val point = Vector2i(1, 2).x
            }
            """.trimIndent()
        val cases =
            listOf(
                "Drone" to "Drone.kt",
                "current" to "Drone.kt",
                "forward" to "Drone.kt",
                "remaining" to "Drone.kt",
                "completed" to "Drone.kt",
                "isSuccess" to "Drone.kt",
                "error" to "Drone.kt",
                "MoveError" to "Drone.kt",
                "BLOCKED" to "Drone.kt",
                "size" to "Inventory.kt",
                "pull" to "Inventory.kt",
                "bottom" to "Peripherals.kt",
                "remaining" to "Inventory.kt",
                "FULL" to "Inventory.kt",
                "PRESS" to "Terminal.kt",
                "text" to "Terminal.kt",
                "x" to "Vectors.kt",
            )
        K2QueryFixture.sourceWithGuestApi(true, "main.kt" to source).use { fixture ->
            for ((name, file) in cases) {
                val offset = if (file == "Inventory.kt" || name == "x") source.lastIndexOf(name) else source.indexOf(name)
                fixture.assertNavigation(name, offset, file)
            }
        }
    }

    private fun K2QueryFixture.assertNavigation(
        name: String,
        offset: Int,
        file: String? = null,
    ) {
        val path = sources.keys.single()
        assertEquals(name, sources.getValue(path).substring(offset, offset + name.length))
        val query = AnalysisQuery.Declaration(identity, path, offset + name.length / 2)
        val result = execute(query) as AnalysisResult.Declaration
        val location = assertIs<DeclarationLocation.Source>(result.locations.singleOrNull(), "$name at $offset")
        if (file != null) assertEquals(file, location.path.value.substringAfterLast('/'), name)
        val text = sources[location.path] ?: snapshot.platformSourceFiles.getValue(location.path).text
        assertEquals(name, text.substring(location.range.startUtf16, location.range.endUtf16), "$name at $offset")
    }

    @Test
    fun `navigation resolves every link styled declaration kind`() {
        val source =
            """
            class Box(val property: Int) {
                fun member(parameter: Int) {
                    val local = parameter
                    println(local)
                }
            }
            fun top() = Box(1)
            fun use() {
                top()
                Box(2).property
                Box(3).member(4)
            }
            """.trimIndent()
        val usages =
            listOf(
                "class" to source.lastIndexOf("Box(2)") + 1,
                "top-level function" to source.lastIndexOf("top()") + 1,
                "member function" to source.lastIndexOf("member(4)") + 1,
                "property" to source.lastIndexOf("property") + 1,
                "local variable" to source.lastIndexOf("local") + 1,
                "parameter" to source.indexOf("parameter", source.indexOf("val local")) + 1,
            )
        K2QueryFixture.source("main.kt" to source).use { fixture ->
            usages.forEach { (kind, offset) ->
                val result =
                    fixture.execute(
                        AnalysisQuery.Declaration(
                            fixture.identity,
                            VirtualSourcePath.kotlin("main.kt"),
                            offset,
                        ),
                    ) as AnalysisResult.Declaration

                assertEquals(1, result.locations.size, kind)
                assertIs<DeclarationOrigin.Project>(result.locations.single().origin, kind)
            }
        }
    }

    @Test
    fun `navigation resolves local top level member and extension declarations`() {
        val declarations =
            """
            package sample

            fun top() = Unit
            class Box { fun member() = Unit }
            fun String.extension() = Unit
            """.trimIndent()
        val usage =
            """
            package sample

            fun use(box: Box) {
                val local = 1
                println(local)
                top()
                box.member()
                "value".extension()
            }
            """.trimIndent()
        K2QueryFixture.source("declarations.kt" to declarations, "usage.kt" to usage).use { fixture ->
            val expectations =
                listOf(
                    "local" to sourceLocation("usage.kt", usage.indexOf("local ="), "local"),
                    "top()" to sourceLocation("declarations.kt", declarations.indexOf("top"), "top"),
                    "member()" to sourceLocation("declarations.kt", declarations.indexOf("member"), "member"),
                    "extension()" to sourceLocation("declarations.kt", declarations.indexOf("extension"), "extension"),
                )

            expectations.forEach { (usageText, expected) ->
                val offset = usage.lastIndexOf(usageText) + 1
                val result =
                    fixture.execute(
                        AnalysisQuery.Declaration(fixture.identity, VirtualSourcePath.kotlin("usage.kt"), offset),
                    ) as AnalysisResult.Declaration

                assertEquals(listOf(expected), result.locations, usageText)
            }
        }
    }

    @Test
    fun `navigation keeps UTF-16 declaration ranges`() {
        val source = "fun привет() = Unit\nval 😀 = ::привет"
        K2QueryFixture.source("unicode.kt" to source).use { fixture ->
            val result =
                fixture.execute(
                    AnalysisQuery.Declaration(
                        fixture.identity,
                        VirtualSourcePath.kotlin("unicode.kt"),
                        source.lastIndexOf("привет") + 1,
                    ),
                ) as AnalysisResult.Declaration

            assertEquals(
                listOf(sourceLocation("unicode.kt", source.indexOf("привет"), "привет")),
                result.locations,
            )
        }
    }

    @Test
    fun `navigation returns every declaration candidate for an ambiguous overload reference`() {
        val source =
            """
            fun choose(value: Int) = value
            fun choose(value: String) = value
            val unresolved = ::choose
            """.trimIndent()
        K2QueryFixture.source("overloads.kt" to source).use { fixture ->
            val result =
                fixture.execute(
                    AnalysisQuery.Declaration(
                        fixture.identity,
                        VirtualSourcePath.kotlin("overloads.kt"),
                        source.lastIndexOf("choose") + 1,
                    ),
                ) as AnalysisResult.Declaration

            assertEquals(
                listOf(
                    sourceLocation("overloads.kt", source.indexOf("choose"), "choose"),
                    sourceLocation("overloads.kt", source.indexOf("choose", source.indexOf("choose") + 1), "choose"),
                ),
                result.locations,
            )
        }
    }

    @Test
    fun `navigation reports binary only Guest API source as unavailable`() {
        val source = "import compukter.terminal.Terminal\nfun main() = Terminal.write(\"ok\")"
        K2QueryFixture.sourceWithGuestApi(false, "main.kt" to source).use { fixture ->
            val result =
                fixture.execute(
                    AnalysisQuery.Declaration(
                        fixture.identity,
                        VirtualSourcePath.kotlin("main.kt"),
                        source.indexOf("write") + 1,
                    ),
                ) as AnalysisResult.Declaration

            val unavailable = assertIs<DeclarationLocation.SourceUnavailable>(result.locations.single())
            val bundle = assertIs<DeclarationOrigin.Platform>(unavailable.origin)
            assertEquals("compukter:core", bundle.identity.name)
        }
    }

    @Test
    fun `navigation maps an attached Guest API declaration to its source`() {
        val source = "import compukter.terminal.Terminal\nfun main() = Terminal.write(\"ok\")"
        val sourcePath = "compukters-platform/sources/libraries/compukter-core/compukter/terminal/Terminal.kt"
        val guestApi = Path.of(requireNotNull(System.getProperty("compukters.test.guestApi")))
        val guestSource =
            ZipFile(guestApi.toFile()).use { archive ->
                archive.getInputStream(requireNotNull(archive.getEntry(sourcePath))).reader().readText()
            }
        K2QueryFixture.sourceWithGuestApi(true, "main.kt" to source).use { fixture ->
            val result =
                fixture.execute(
                    AnalysisQuery.Declaration(
                        fixture.identity,
                        VirtualSourcePath.kotlin("main.kt"),
                        source.indexOf("write") + 1,
                    ),
                ) as AnalysisResult.Declaration

            assertEquals(
                listOf(
                    DeclarationLocation.Source(
                        DeclarationOrigin.Platform(
                            fixture.snapshot.moduleIdentities.values
                                .single { it.name == "compukter:core" },
                        ),
                        VirtualSourcePath.kotlin(sourcePath),
                        EditorRange(
                            guestSource.indexOf("write(text"),
                            guestSource.indexOf("write(text") + "write".length,
                        ),
                    ),
                ),
                result.locations,
            )
        }
    }

    @Test
    fun `navigation maps an overloaded platform println to its exact source`() {
        val source = "fun main() { println(7) }"
        val sourcePath = "compukters-platform/sources/libraries/compukter-core/kotlin/io/Console.kt"
        val guestApi = Path.of(requireNotNull(System.getProperty("compukters.test.guestApi")))
        val guestSource =
            ZipFile(guestApi.toFile()).use { archive ->
                archive.getInputStream(requireNotNull(archive.getEntry(sourcePath))).reader().readText()
            }
        K2QueryFixture.sourceWithGuestApi(true, "main.kt" to source).use { fixture ->
            val result =
                fixture.execute(
                    AnalysisQuery.Declaration(
                        fixture.identity,
                        VirtualSourcePath.kotlin("main.kt"),
                        source.indexOf("println") + 1,
                    ),
                ) as AnalysisResult.Declaration
            val declarationStart = guestSource.indexOf("println(value: Int)")

            assertEquals(
                listOf(
                    DeclarationLocation.Source(
                        DeclarationOrigin.Platform(
                            fixture.snapshot.moduleIdentities.values
                                .single { it.name == "compukter:core" },
                        ),
                        VirtualSourcePath.kotlin(sourcePath),
                        EditorRange(declarationStart, declarationStart + "println".length),
                    ),
                ),
                result.locations,
            )
        }
    }

    @Test
    fun `navigation maps int array factory to its platform source`() {
        val source = "fun main() { val values = intArrayOf(7, 11) }"
        val sourcePath = "compukters-platform/sources/builtins/kotlin/Arrays.kt"
        val guestApi = Path.of(requireNotNull(System.getProperty("compukters.test.guestApi")))
        val guestSource =
            ZipFile(guestApi.toFile()).use { archive ->
                archive.getInputStream(requireNotNull(archive.getEntry(sourcePath))).reader().readText()
            }
        K2QueryFixture.sourceWithGuestApi(true, "main.kt" to source).use { fixture ->
            val result =
                fixture.execute(
                    AnalysisQuery.Declaration(
                        fixture.identity,
                        VirtualSourcePath.kotlin("main.kt"),
                        source.indexOf("intArrayOf") + 1,
                    ),
                ) as AnalysisResult.Declaration
            val declarationStart = guestSource.indexOf("intArrayOf(vararg")

            assertEquals(
                listOf(
                    DeclarationLocation.Source(
                        DeclarationOrigin.Platform(
                            fixture.snapshot.moduleIdentities.values
                                .single { it.name == "kotlin:builtins" },
                        ),
                        VirtualSourcePath.kotlin(sourcePath),
                        EditorRange(declarationStart, declarationStart + "intArrayOf".length),
                    ),
                ),
                result.locations,
            )
        }
    }

    private fun sourceLocation(
        path: String,
        start: Int,
        name: String,
    ) = DeclarationLocation.Source(
        DeclarationOrigin.Project,
        VirtualSourcePath.kotlin(path),
        EditorRange(start, start + name.length),
    )
}
