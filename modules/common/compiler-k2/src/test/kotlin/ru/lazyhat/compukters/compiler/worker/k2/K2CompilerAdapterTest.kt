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

package ru.lazyhat.compukters.compiler.worker.k2

import org.jetbrains.kotlin.cli.common.messages.CompilerMessageLocation
import org.jetbrains.kotlin.cli.common.messages.CompilerMessageSeverity
import ru.lazyhat.compukters.addon.api.AddonCapabilityIdentity
import ru.lazyhat.compukters.addon.api.AddonCapabilityOperation
import ru.lazyhat.compukters.addon.api.AddonCapabilitySchema
import ru.lazyhat.compukters.addon.api.AddonCapabilityValueType
import ru.lazyhat.compukters.addon.api.AddonGuestApiBinding
import ru.lazyhat.compukters.addon.api.AddonGuestApiBundle
import ru.lazyhat.compukters.addon.api.AddonGuestApiBundleCodec
import ru.lazyhat.compukters.compiler.artifact.read.ArtifactReader
import ru.lazyhat.compukters.compiler.k2.engine.build.PlatformBundleBuilder
import ru.lazyhat.compukters.compiler.project.ProjectSource
import ru.lazyhat.compukters.compiler.worker.controller.TemporaryBudgetException
import ru.lazyhat.compukters.compiler.worker.protocol.BinaryValue
import ru.lazyhat.compukters.compiler.worker.protocol.CompileRequest
import ru.lazyhat.compukters.compiler.worker.protocol.DiagnosticCategory
import ru.lazyhat.compukters.compiler.worker.protocol.DiagnosticSeverity
import ru.lazyhat.compukters.compiler.worker.protocol.Hash256
import ru.lazyhat.compukters.compiler.worker.protocol.RequestId
import ru.lazyhat.compukters.compiler.worker.protocol.TargetSettings
import ru.lazyhat.compukters.compiler.worker.protocol.TrustedBundleIdentity
import ru.lazyhat.compukters.compiler.worker.protocol.TrustedBundlePayload
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerIdentity
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerLimits
import ru.lazyhat.compukters.platform.bundle.PlatformBundle
import ru.lazyhat.compukters.platform.bundle.PlatformBundleCodec
import ru.lazyhat.compukters.platform.bundle.PlatformDefaultArgument
import ru.lazyhat.compukters.platform.bundle.PlatformMetadataCodec
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class K2CompilerAdapterTest {
    @Test
    fun `reused library frontend isolates changed project declarations and generic specializations`() {
        val modules =
            K2CompilerAdapter.loadPackagedPlatform().modules.map {
                TrustedBundleIdentity.of(it.id.toString(), Hash256.of(PlatformBundleCodec.moduleContentHash(it).toByteArray()))
            }
        val projects =
            listOf(
                """
                fun calculate(): Int = ArrayList<Int>().apply { add(1); add(2) }.map { it + 1 }.let { it[0] }
                fun main() { require(calculate() == 2) }
                """.trimIndent(),
                """
                fun calculate(): String = ArrayList<String>().apply { add("one"); add("two") }.map { it + "!" }.let { it[0] }
                fun main() { require(calculate() == "one!") }
                """.trimIndent(),
                """
                class Value(val number: Int)
                fun calculate(): Int = ArrayList<Value>().apply { add(Value(3)) }.map { it.number }.let { it[0] }
                fun main() { require(calculate() == 3) }
                """.trimIndent(),
                """
                class Value(val text: String)
                fun calculate(): String = ArrayList<Value>().apply { add(Value("three")) }.map { it.text }.let { it[0] }
                fun main() { require(calculate() == "three") }
                """.trimIndent(),
            )
        val expected =
            projects.map { project ->
                var bytes: ByteArray? = null
                withAdapter { adapter, _ ->
                    val result = adapter.compile(request(project, platformModules = modules))
                    assertFalse(result.hasErrors, result.diagnostics.toString())
                    bytes = assertNotNull(result.artifact).toByteArray()
                }
                assertNotNull(bytes)
            }
        withAdapter { adapter, _ ->
            repeat(3) {
                projects.forEachIndexed { index, project ->
                    val result = adapter.compile(request(project, platformModules = modules))
                    assertFalse(result.hasErrors, result.diagnostics.toString())
                    assertContentEquals(expected[index], assertNotNull(result.artifact).toByteArray())
                }
                val invalid = adapter.compile(request("fun main() { calculate() }", platformModules = modules))
                assertTrue(invalid.hasErrors)
                assertNull(invalid.artifact)
            }
        }
    }

    @Test
    fun `source library generic functions and classes specialize in consumer`() {
        val sourceRoot =
            Path
                .of(
                    checkNotNull(System.getProperty("compukters.repository.root")),
                ).resolve("modules/common/guest-platform/src/platform")
        val root = createTempDirectory("compukters-generic-library-")
        var adapterResource: K2CompilerAdapter? = null
        try {
            Files.walk(sourceRoot).use { paths ->
                paths.filter(Files::isRegularFile).forEach { source ->
                    root.resolve(sourceRoot.relativize(source)).also { target ->
                        target.parent.createDirectories()
                        Files.copy(source, target)
                    }
                }
            }
            root.resolve("libraries/defaults/Defaults.kt").apply {
                parent.createDirectories()
                writeText(
                    """
                    package sample
                    object Options {
                        fun limit(base: Int = 6, max: Int = base * 2): Int = max
                    }
                    private fun nextPort(port: Int): Int = port + 1
                    class Endpoint(
                        val host: String,
                        val port: Int = 80,
                        val address: String = "${'$'}host:${'$'}port",
                    ) {
                        fun describe(label: String = address, count: Int = nextPort(port)): String = "${'$'}label/${'$'}count"
                    }
                    class Trace {
                        var order: Int = 0
                        fun mark(x: Int): Int { order = order * 10 + x; return x }
                    }
                    fun calculate(trace: Trace, a: Int = trace.mark(1), b: Int = a + trace.mark(2),
                                  c: Int = trace.mark(3), copy: Int = b): Int = a * 1000 + b * 100 + c * 10 + copy
                    fun unused(x: Int = nextPort(41)): Int = x
                    fun generated(x: Int = nextPort(8)): Int = x
                    fun sameModule(): String = Endpoint("local").describe()
                    fun Int.shift(by: Int = this + 2): Int = this + by
                    private fun fail(trace: Trace): Int { trace.mark(2); throw IllegalArgumentException("default") }
                    fun throwing(trace: Trace, a: Int = trace.mark(1), b: Int = fail(trace), c: Int = trace.mark(3)): Int = a + b + c
                    class Pairing(val a: Int, val b: Int = a, val c: Int = b + 1) {
                        fun total(): Int = a + b + c
                    }
                    open class Parent(val seed: Int) { open fun number(x: Int = seed + 2): Int = x }
                    class Child : Parent(5) { override fun number(x: Int): Int = x + 1 }
                    """.trimIndent(),
                )
            }
            root.resolve("libraries/generic/Identity.kt").apply {
                parent.createDirectories()
                writeText(
                    """
                    package sample

                    open class LibraryMessage() { override fun toString(): String = "library"; override fun hashCode(): Int = 27; override fun equals(other: Any?): Boolean = other is LibraryMessage }
                    fun message(): Any = LibraryMessage()
                    interface LibraryProducer<out T> { fun produce(): T }
                    class LibrarySingle<T>(private val value: T): LibraryProducer<T> {
                        override fun produce(): T = value
                    }
                    @Suppress("NOTHING_TO_INLINE")
                    inline fun scalarInline(): Int = 3
                    fun inlineCaller(): Int = scalarInline()
                    data class LibraryRecord<T>(val value: T)
                    fun record(): LibraryRecord<Int> = LibraryRecord(19)
                    fun producer(): LibraryProducer<Int> = LibrarySingle<Int>(42)
                    fun <T> identity(value: T): T = value
                    inline fun <T, R> transform(value: T, block: (T) -> R): R = block(value)

                    private fun label(size: Int): String {
                        require(size >= 0)
                        return "length=" + size
                    }

                    class LibraryReader internal constructor(val size: Int)
                    fun flag(enabled: Boolean = false, invert: Boolean = true): Boolean = enabled != invert
                    fun linkedDefault(): Int = generated()
                    fun applyDefault(x: Int, block: (Int) -> Int = { it + x }): Int = block(3)
                    fun <T> fallback(x: T, other: T = x): T = other
                    class Settings(
                        val label: String = "orbit\n★",
                        val delay: Long = 4_294_967_301L,
                        val gain: Float = -2.25f,
                        val scale: Double = 2.5e-1,
                    ) {
                        fun matches(name: String = "ready", timeout: Long = 37): Boolean = name == "ready" && timeout == 37L
                    }
                    fun ratio(gain: Float = 3.75f, scale: Double = 1.5): Double = gain.toDouble() * scale
                    class Probe(val enabled: Boolean = true) {
                        fun info(refresh: Boolean = false): Boolean = enabled && refresh
                    }
                    private class LibraryCounter { fun read(reader: LibraryReader): Int = reader.size }
                    private interface Measured { fun size(): Int }
                    private class MeasuredValue<T>(val value: T, count: Int): Measured {
                        private val reader = LibraryReader(count)
                        private val counter = LibraryCounter()
                        override fun size(): Int = counter.read(reader)
                    }
                    fun <T> describe(value: T, measure: (T) -> Int): String = label(MeasuredValue(value, measure(value)).size())

                    fun describeSize(size: Int): String = label(size)
                    internal fun internalLabel(size: Int): String = label(size)

                    fun <T> nullableIdentity(value: T): T { val nullable: T? = value; return nullable!! }
                    fun <T> bad(value: T): T { val unsupported = object {}; return value }
                    """.trimIndent(),
                )
            }
            root.resolve("libraries/generic-class/Cell.kt").apply {
                parent.createDirectories()
                writeText(
                    """
                    package sample
                    open class Cell<T>(var value: T) {
                        fun replace(next: T) { value = next }
                        fun <R> keep(seed: R, token: Int = 0): R = seed
                    }
                    open class LibraryDerived<T>(value: T) : Cell<T>(value)
                    """.trimIndent(),
                )
            }
            root.resolve("libraries/generic/FirstCollision.kt").writeText(
                "package sample.one\nfun collision(value: Int): Int = value + 1\n",
            )
            root.resolve("libraries/generic/SecondCollision.kt").writeText(
                "package sample.two\nfun collision(value: Int): Int = value + 2\n",
            )
            root.resolve("libraries/generic-class-only/Holder.kt").apply {
                parent.createDirectories()
                writeText("package sample\nclass Holder<T>(val value: T)\n")
            }
            root.resolve("modules.toml").writeText(
                sourceRoot.resolve("modules.toml").readText() + "\n" +
                    """
                    [[module]]
                    id = "test:defaults"
                    version = "1.0.0"
                    dependencies = ["stdlib:core"]
                    sources = ["libraries/defaults/**/*.kt"]

                    [[module]]
                    id = "test:generic"
                    version = "1.0.0"
                    dependencies = ["stdlib:core", "test:defaults"]
                    sources = ["libraries/generic/**/*.kt"]

                    [[module]]
                    id = "test:generic-class"
                    version = "1.0.0"
                    dependencies = ["kotlin:builtins"]
                    sources = ["libraries/generic-class/**/*.kt"]

                    [[module]]
                    id = "test:generic-class-only"
                    version = "1.0.0"
                    dependencies = ["kotlin:builtins"]
                    sources = ["libraries/generic-class-only/**/*.kt"]
                    """.trimIndent(),
            )
            val platform = PlatformBundleBuilder().build(root, root.resolve("modules.toml"))
            val library = platform.modules.single { it.id.toString() == "test:generic" }
            val classLibrary = platform.modules.single { it.id.toString() == "test:generic-class" }
            val classOnlyLibrary = platform.modules.single { it.id.toString() == "test:generic-class-only" }
            assertNotNull(library.libraryFragment)
            val defaultsLibrary = platform.modules.single { it.id.toString() == "test:defaults" }
            assertNotNull(defaultsLibrary.libraryFragment)
            assertTrue(defaultsLibrary.sourceDeclarations.isEmpty())
            val decoded = PlatformMetadataCodec.decode(defaultsLibrary.metadata)
            assertEquals(defaultsLibrary.declarations, decoded.declarations)
            val defaults = decoded.declarations.single { it.symbol == "sample.calculate" }.defaultArguments
            assertEquals(PlatformDefaultArgument.Parameter(2), defaults[4])
            assertEquals(listOf(0, 1), (defaults[2] as PlatformDefaultArgument.Computed).inputs)
            val unused =
                decoded.declarations
                    .single { it.symbol == "sample.unused" }
                    .defaultArguments
                    .single() as PlatformDefaultArgument.Computed
            assertTrue(defaultsLibrary.completionDeclarations.none { "\$default\$" in it.symbol })
            assertNull(classLibrary.libraryFragment)
            assertNull(classOnlyLibrary.libraryFragment)
            assertTrue(library.sourceDeclarations.any { it.symbol == "sample.describe" })
            assertTrue(library.sourceDeclarations.none { it.symbol == "sample.describeSize" || it.symbol == "sample.label" })
            assertTrue(library.sourceDeclarations.any { it.symbol == "sample.inlineCaller" })
            assertTrue(classLibrary.sourceDeclarations.isNotEmpty())
            assertTrue(classOnlyLibrary.sourceDeclarations.isNotEmpty())
            val core = platform.modules.single { it.id.toString() == "stdlib:core" }
            assertNotNull(core.libraryFragment)
            assertTrue(core.sourceDeclarations.any { it.symbol == "kotlin.let" })
            assertTrue(core.sourceDeclarations.any { it.symbol == "kotlin.collections.ArrayList" })
            assertTrue(core.declarations.any { it.symbol == "kotlin.ranges.IntRange" })
            assertTrue(core.declarations.none { it.symbol.startsWith("compukter.") })
            val runtime = platform.modules.single { it.id.toString() == "compukter:core" }
            assertNotNull(runtime.libraryFragment)
            val runtimeSymbols = runtime.declarations.mapTo(mutableSetOf()) { it.symbol }
            assertTrue(
                runtimeSymbols.containsAll(
                    setOf(
                        "compukter.compiler.Compiler",
                        "compukter.process.Process",
                        "compukter.redstone.Redstone",
                        "compukter.sound.Sound",
                        "compukter.display.TextDisplay",
                        "compukter.terminal.Terminal",
                        "compukter.filesystem.Path",
                        "compukter.filesystem.FileSystem",
                        "compukter.filesystem.FileInfo",
                        "compukter.filesystem.FileSystemException",
                        "compukter.io.Closeable",
                        "compukter.concurrent.Task",
                        "compukter.concurrent.Tasks",
                        "kotlin.io.println",
                    ),
                ),
            )
            assertTrue(runtimeSymbols.none { it.startsWith("compukter.concurrent.IntChannel") })
            val workerIdentity = identity(platform)
            val selected =
                listOf(
                    platform.modules.single { it.id.toString() == "stdlib:core" },
                    platform.modules.single { it.id.toString() == "compukter:core" },
                    defaultsLibrary,
                    library,
                    classLibrary,
                    classOnlyLibrary,
                ).map { module ->
                    TrustedBundleIdentity.of(
                        module.id.toString(),
                        Hash256.of(PlatformBundleCodec.moduleContentHash(module).toByteArray()),
                    )
                }
            val adapter =
                K2CompilerAdapter(
                    K2CompilerInputs(
                        temporaryRoot = root.resolve("requests").also { it.createDirectories() },
                        workerJar = Path.of(checkNotNull(System.getProperty("compukters.worker.jar"))),
                        expectedIdentity = workerIdentity,
                    ),
                    platform,
                ).also { adapterResource = it }
            val source =
                source(
                    "project/Main.kt",
                    """
                    import sample.Cell
                    import sample.shift
                    import sample.LibraryMessage
                    import sample.message
                    import sample.Holder
                    import sample.describe
                    import sample.describeSize
                    import sample.identity
                    import sample.transform
                    import sample.nullableIdentity

                    class InheritedMessage: LibraryMessage()
                    class InheritedCell<T>(value: T): sample.LibraryDerived<T>(value)
                    class OverrideMessage: LibraryMessage() {
                        override fun toString(): String = super.toString() + "/child"
                        override fun hashCode(): Int = super.hashCode()
                        override fun equals(other: Any?): Boolean = super.equals(other)
                    }
                    fun checkDefaults() {
                        val endpoint = sample.Endpoint("earth")
                        require(endpoint.describe() == "earth:80/81")
                        require(sample.Endpoint("moon", port = 5).describe(count = 0) == "moon:5/0")
                        val trace = sample.Trace()
                        require(sample.calculate(trace, c = trace.mark(9), a = trace.mark(4)) == 4696)
                        require(trace.order == 942)
                        require(sample.calculate(trace) == 1333)
                        require(trace.order == 942123)
                        checkFailure(trace)
                    }
                    fun checkReceivers() {
                        require(sample.unused(7) == 7)
                        require(sample.generated() == 9)
                        require(sample.linkedDefault() == 9)
                        require(sample.Options.limit() == 12)
                        require(sample.applyDefault(5) == 8)
                        require(sample.sameModule() == "local:80/81")
                        require(5.shift() == 12)
                        require(sample.fallback(42) == 42)
                        require(sample.Pairing(4).total() == 13)
                        val child = sample.Child()
                        require(child.number() == 8)
                        val parent: sample.Parent = child
                        require(parent.number() == 8)
                    }
                    fun checkFailure(trace: sample.Trace) {
                        trace.order = 0
                        try { sample.throwing(trace); error("missing default exception") }
                        catch (failure: IllegalArgumentException) { require(failure.message == "default") }
                        require(trace.order == 12)
                    }
                    fun main() {
                        checkDefaults()
                        checkReceivers()
                        require(sample.flag() && !sample.flag(invert = false))
                        val settings = sample.Settings()
                        require(settings.label.length == 7 && settings.label.endsWith("★"))
                        require(settings.delay - 5L == 4294967296L)
                        require(settings.gain * 2f == -4.5f && settings.scale * 4.0 == 1.0)
                        require(settings.matches() && !settings.matches(timeout = 0L))
                        require(sample.Settings(label = "manual").label == "manual")
                        require(sample.ratio() == 5.625 && sample.ratio(scale = 2.0) == 7.5)
                        val probe = sample.Probe()
                        require(probe.enabled && !probe.info() && probe.info(refresh = true))
                        require(!sample.Probe(enabled = false).info(true))
                        val derived = InheritedCell(7)
                        require(derived.keep(11L) == 11L && derived.value == 7)
                        derived.replace(9)
                        require(derived.value == 9)
                        val cellAlias: Cell<Int> = derived
                        require(cellAlias === derived && cellAlias.keep(13L) == 13L)
                        require(sample.inlineCaller() == 3)
                        val produced = sample.producer()
                        val producedNullable: sample.LibraryProducer<Int?> = produced
                        val producedObjects: sample.LibraryProducer<Any> = produced
                        require(produced === producedNullable && produced === producedObjects)
                        require(produced.produce() == 42 && producedNullable.produce() == 42 && producedObjects.produce() == 42)
                        require(message().toString() == "library")
                        require(message().hashCode() == 27)
                        val inherited: Any = InheritedMessage()
                        require(inherited.toString() == "library")
                        require(inherited.hashCode() == 27)
                        val overridden: Any = OverrideMessage()
                        require(overridden.toString() == "library/child")
                        require(overridden.hashCode() == 27)
                        require(message() == inherited && inherited == overridden && overridden.equals(message()))
                        require(!overridden.equals(null))
                        require("${'$'}overridden" == "library/child")
                        try { require(false) { inherited } }
                        catch (e: IllegalArgumentException) { require(e.message == "library") }
                        require(describe("hello") { it.length } == "length=5")
                        require(describe(42) { it } == "length=42")
                        require(describeSize(7) == "length=7")
                        require(sample.one.collision(1) == 2)
                        require(sample.two.collision(1) == 3)
                        require(nullableIdentity(1) == 1 && nullableIdentity("text") == "text")
                        require(transform(3) { it + 2 } == 5)
                        require(transform("abc") { it.length } == 3)
                        println(identity(42))
                        println(identity("hello"))
                        val number = Cell(7)
                        val numberAlias = number
                        numberAlias.replace(12)
                        require(number.value == 12)
                        val text = Cell("first")
                        text.replace("second")
                        require(text.value == "second")
                        val copied = sample.record().copy()
                        require(copied.equals(sample.LibraryRecord<Int?>(19)))
                        require(copied.toString() == "LibraryRecord(value=19)")
                        require(Holder(19).value == 19)
                        require(Holder("held").value == "held")
                    }
                    """.trimIndent(),
                )
            val result =
                adapter.compile(
                    CompileRequest(
                        RequestId.of(1u),
                        listOf(source),
                        TargetSettings.KOTLIN_2_4_JVM_17,
                        workerIdentity,
                        WorkerLimits(),
                        selected,
                        emptyList(),
                    ),
                )
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray())
            val names =
                artifact.modules
                    .first()
                    .strings
                    .map { it.toString() }
            assertTrue("sample.identity<Int>" in names, names.toString())
            assertTrue("sample.identity<String>" in names, names.toString())
            assertTrue(unused.exportName !in names)
            assertTrue("sample.Cell<Int>" in names, names.toString())
            assertTrue("sample.Cell<String>" in names, names.toString())
            assertTrue("sample.Holder<Int>" in names, names.toString())
            assertTrue("sample.Holder<String>" in names, names.toString())
            val emittedFunctions =
                artifact.modules.flatMap { module ->
                    module.functions.map { module.strings[it.name.value.toInt()].toString() }
                }
            val producerOwners =
                artifact.modules.flatMap { module ->
                    module.types.filterIsInstance<ru.lazyhat.compukters.compiler.artifact.model.NominalType.Class>().map {
                        module.strings[it.name.value.toInt()].toString()
                    }
                }
            assertEquals(1, producerOwners.count { it == "sample.LibrarySingle<Int>" }, producerOwners.toString())
            assertEquals(1, emittedFunctions.count { it == "label" }, emittedFunctions.toString())
            assertEquals(1, emittedFunctions.count { it == "describeSize" }, emittedFunctions.toString())
            assertEquals(1, emittedFunctions.count { it == "require" }, emittedFunctions.toString())
            val privateAccess =
                adapter.compile(
                    CompileRequest(
                        RequestId.of(4u),
                        listOf(source("project/Private.kt", "fun main() { sample.label(1) }")),
                        TargetSettings.KOTLIN_2_4_JVM_17,
                        workerIdentity,
                        WorkerLimits(),
                        selected,
                        emptyList(),
                    ),
                )
            assertNull(privateAccess.artifact)
            assertTrue(privateAccess.diagnostics.any { it.code == "INVISIBLE_REFERENCE" }, privateAccess.diagnostics.toString())
            val internalConstructor =
                adapter.compile(
                    CompileRequest(
                        RequestId.of(40u),
                        listOf(source("project/Constructor.kt", "fun main() { sample.LibraryReader(1) }")),
                        TargetSettings.KOTLIN_2_4_JVM_17,
                        workerIdentity,
                        WorkerLimits(),
                        selected,
                        emptyList(),
                    ),
                )
            assertNull(internalConstructor.artifact)
            assertTrue(internalConstructor.diagnostics.any { it.code == "INVISIBLE_REFERENCE" }, internalConstructor.diagnostics.toString())
            val internalAccess =
                adapter.compile(
                    CompileRequest(
                        RequestId.of(5u),
                        listOf(source("project/Internal.kt", "fun main() { sample.internalLabel(1) }")),
                        TargetSettings.KOTLIN_2_4_JVM_17,
                        workerIdentity,
                        WorkerLimits(),
                        selected,
                        emptyList(),
                    ),
                )
            assertNull(internalAccess.artifact)
            assertTrue(internalAccess.diagnostics.any { it.code == "INVISIBLE_REFERENCE" }, internalAccess.diagnostics.toString())
            val wrongCoreVersion =
                TrustedBundleIdentity.of(
                    core.id.toString(),
                    Hash256.of(PlatformBundleCodec.moduleContentHash(core.copy(version = "9.9.9")).toByteArray()),
                )
            val mismatch =
                assertFailsWith<IllegalArgumentException> {
                    adapter.compile(
                        CompileRequest(
                            RequestId.of(3u),
                            listOf(source("project/WrongVersion.kt", "fun main() {}")),
                            TargetSettings.KOTLIN_2_4_JVM_17,
                            workerIdentity,
                            WorkerLimits(),
                            selected.map { if (it.name == core.id.toString()) wrongCoreVersion else it },
                            emptyList(),
                        ),
                    )
                }
            assertTrue(mismatch.message.orEmpty().contains("content hash mismatch"), mismatch.message)
            System.getProperty("compukter.vm.genericLibraryArtifact")?.let { output ->
                val path = Path.of(output)
                path.parent.createDirectories()
                Files.write(path, assertNotNull(result.artifact).toByteArray())
            }
            val unsupported =
                adapter.compile(
                    CompileRequest(
                        RequestId.of(2u),
                        listOf(source("project/Bad.kt", "import sample.bad\nfun main() { bad(1) }")),
                        TargetSettings.KOTLIN_2_4_JVM_17,
                        workerIdentity,
                        WorkerLimits(),
                        selected,
                        emptyList(),
                    ),
                )
            assertNull(unsupported.artifact)
            assertTrue(
                unsupported.diagnostics.any { diagnostic ->
                    diagnostic.code == "UNSUPPORTED_IR" && diagnostic.path?.value?.startsWith("platform/") == true
                },
                unsupported.diagnostics.toString(),
            )
        } finally {
            adapterResource?.close()
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `worker packages one compiled platform bundle instead of trusted source inputs`() {
        assertTrue(K2CompilerAdapter.loadPackagedPlatform().modules.isNotEmpty())
        assertNull(
            K2CompilerAdapter::class.java.getResourceAsStream(
                "/compukters-platform/sources/libraries/compukter-core/compukter/terminal/Terminal.kt",
            ),
        )
    }

    @Test
    fun `prepared libraries preserve artifacts across reordered and changed selections`() {
        val packaged = K2CompilerAdapter.loadPackagedPlatform()
        val selected =
            packaged.modules.map { module ->
                TrustedBundleIdentity.of(module.id.toString(), Hash256.of(PlatformBundleCodec.moduleContentHash(module).toByteArray()))
            }
        withAdapter(packaged) { adapter, _ ->
            val source = "fun main() { println(42) }"
            val first = adapter.compile(request(source, platformModules = selected))
            val repeated = adapter.compile(request(source, platformModules = selected.reversed()))
            assertContentEquals(assertNotNull(first.artifact).toByteArray(), assertNotNull(repeated.artifact).toByteArray())

            val unselected = adapter.compile(request(source))
            assertNull(unselected.artifact)
            assertTrue(unselected.hasErrors, unselected.diagnostics.toString())

            val restored = adapter.compile(request(source, platformModules = selected))
            assertContentEquals(assertNotNull(first.artifact).toByteArray(), assertNotNull(restored.artifact).toByteArray())
        }
    }

    @Test
    fun `independent compiler instances produce identical program bytes`() {
        val source = "fun main() { val values = intArrayOf(2, 3, 5); println(values[0] + values[1] + values[2]) }"
        val packaged = K2CompilerAdapter.loadPackagedPlatform()
        val selected =
            packaged.modules.map { module ->
                TrustedBundleIdentity.of(module.id.toString(), Hash256.of(PlatformBundleCodec.moduleContentHash(module).toByteArray()))
            }
        val results = mutableListOf<ByteArray>()
        repeat(2) {
            withAdapter(packaged) { adapter, _ ->
                val result = adapter.compile(request(source, platformModules = selected))
                results += assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            }
        }
        assertContentEquals(results[0], results[1])
    }

    @Test
    fun `prepared libraries still enforce each requests artifact and temporary limits`() {
        val packaged = K2CompilerAdapter.loadPackagedPlatform()
        val selected =
            packaged.modules.map { module ->
                TrustedBundleIdentity.of(module.id.toString(), Hash256.of(PlatformBundleCodec.moduleContentHash(module).toByteArray()))
            }
        withAdapter(packaged) { adapter, root ->
            val source = "fun main() { val answer: Int = 42 }"
            val first = adapter.compile(request(source, platformModules = selected))
            assertNotNull(first.artifact, first.diagnostics.toString())

            val limited = adapter.compile(request(source, WorkerLimits(artifactBytes = 1), selected))
            assertNull(limited.artifact)
            assertTrue(limited.hasErrors)
            assertTrue(limited.diagnostics.any { it.code?.startsWith("ARTIFACT_WRITE_") == true }, limited.diagnostics.toString())
            assertFailsWith<TemporaryBudgetException> {
                adapter.compile(request(source, WorkerLimits(temporaryBytes = 0), selected))
            }
            Files.list(root).use { assertEquals(0, it.count()) }

            val restored = adapter.compile(request(source, platformModules = selected))
            assertContentEquals(first.artifact.toByteArray(), assertNotNull(restored.artifact).toByteArray())
        }
    }

    @Test
    fun `valid Kotlin source reaches IR and request files are removed`() =
        withAdapter { adapter, root ->
            val result = adapter.compile(request("fun main() { val answer: Int = 42 }"))
            assertTrue(result.reachedIr)
            assertFalse(result.hasErrors)
            assertNotNull(result.artifact)
            Files.list(root).use { assertEquals(0, it.count()) }
        }

    @Test
    fun `syntax and type diagnostics use virtual paths and UTF-16 offsets`() =
        withAdapter { adapter, _ ->
            val syntax = adapter.compile(request("fun main() { if ( }"))
            val syntaxError =
                assertNotNull(
                    syntax.diagnostics.firstOrNull {
                        it.severity == DiagnosticSeverity.ERROR && it.category == DiagnosticCategory.SYNTAX
                    },
                    syntax.diagnostics.toString(),
                )
            assertEquals(DiagnosticCategory.SYNTAX, syntaxError.category, syntax.diagnostics.toString())
            assertEquals("project/virtual.kt", syntaxError.path?.value)
            assertTrue(syntaxError.startUtf16 != null)
            assertNull(syntax.artifact)

            for (source in listOf("fun main() { println(1)", "fun main() { while (true) { println(1) // truncated")) {
                val truncated = adapter.compile(request(source))
                assertNull(truncated.artifact, truncated.diagnostics.toString())
                assertFalse(truncated.reachedIr)
                assertTrue(
                    truncated.diagnostics.any { it.severity == DiagnosticSeverity.ERROR && it.category == DiagnosticCategory.SYNTAX },
                )
            }

            val type = adapter.compile(request("val answer: MissingType = 42"))
            assertTrue(type.diagnostics.any { it.category == DiagnosticCategory.TYPE && it.severity == DiagnosticSeverity.ERROR })
            assertNull(type.artifact)
        }

    @Test
    fun `Guest JVM value classes are rejected before FIR`() =
        withAdapter { adapter, _ ->
            val result = adapter.compile(request("@JvmInline value class Guest(val value: Int)"))

            assertFalse(result.reachedIr)
            assertTrue(result.diagnostics.any { it.code == "JVM_INLINE" })
            assertNull(result.artifact)
        }

    @Test
    fun `dependency refinement and mod imports cannot expand compiler inputs`() =
        withAdapter { adapter, _ ->
            val dependency = adapter.compile(request("@file:DependsOn(\"evil:payload:1\")\nval answer = 42"))
            assertFalse(dependency.reachedIr)
            assertTrue(dependency.diagnostics.any { it.category == DiagnosticCategory.TARGET })

            val modImport = adapter.compile(request("import ru.lazyhat.compukters.Compukters\nval answer = Compukters"))
            assertFalse(modImport.reachedIr)
            assertTrue(modImport.diagnostics.any { it.category == DiagnosticCategory.TYPE })
        }

    @Test
    fun `cross-file reference participates in one K2 session before bounded lowering`() =
        withAdapter { adapter, _ ->
            val result =
                adapter.compile(
                    request(
                        listOf(
                            source("project/Helper.kt", "package project\nfun shared() = 41"),
                            source("project/Main.kt", "package project\nfun main() { shared() + 1 }"),
                        ),
                    ),
                )

            assertTrue(result.reachedIr)
            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertFalse(result.hasErrors, result.diagnostics.toString())
            assertFalse(result.diagnostics.any { it.message.contains("unresolved reference", ignoreCase = true) })
        }

    @Test
    fun `admitted addon metadata type checks and lowers while guest spoof is rejected`() {
        val packaged = K2CompilerAdapter.loadPackagedPlatform()
        val addon =
            AddonGuestApiBundleCodec.decode(
                Files.readAllBytes(Path.of(checkNotNull(System.getProperty("compukters.addonGuestApiFixture")))),
            )
        val fixtureModule = addon.moduleDescriptor

        withAdapter(packaged) { adapter, _ ->
            val selected =
                fixtureModule.dependencies.map { dependency ->
                    val module = packaged.modules.single { it.id == dependency }
                    TrustedBundleIdentity.of(
                        module.id.toString(),
                        Hash256.of(PlatformBundleCodec.moduleContentHash(module).toByteArray()),
                    )
                } +
                    TrustedBundleIdentity.of(
                        addon.moduleDescriptor.id.toString(),
                        Hash256.of(addon.identity.contentHash.toByteArray()),
                    )
            val payload =
                TrustedBundlePayload(
                    TrustedBundleIdentity.of(addon.identity.id, selected.last().hash),
                    BinaryValue.of(AddonGuestApiBundleCodec.encode(addon)),
                )
            val admitted =
                adapter.compile(
                    request(
                        "import fixture.kinetics.Kinetics\nfun main() { val speed = Kinetics.front.speedometer().speed() }",
                        platformModules = selected,
                        addonBundles = listOf(payload),
                    ),
                )
            val artifact = ArtifactReader.read(assertNotNull(admitted.artifact, admitted.diagnostics.joinToString()).toByteArray())
            val repeated =
                adapter.compile(
                    request(
                        "import fixture.kinetics.Kinetics\nfun main() { val speed = Kinetics.front.speedometer().speed() }",
                        platformModules = selected,
                        addonBundles = listOf(payload),
                    ),
                )
            assertContentEquals(admitted.artifact.toByteArray(), assertNotNull(repeated.artifact).toByteArray())
            assertFailsWith<IllegalArgumentException> {
                adapter.compile(
                    request(
                        "fun main() {}",
                        platformModules = selected,
                        addonBundles = listOf(TrustedBundlePayload(payload.identity, BinaryValue.of(byteArrayOf()))),
                    ),
                )
            }
            assertTrue(
                artifact.capabilities.any { capability ->
                    val strings = artifact.modules.first().strings
                    strings[capability.namespace.value.toInt()].toString() == "fixture" &&
                        strings[capability.name.value.toInt()].toString() == "fixture"
                },
            )

            // A same-named ordinary guest implementation is valid, but cannot acquire host authority.
            val ordinary =
                adapter.compile(
                    request(
                        "package fixture.kinetics\nprivate object KineticsBindings { fun speed(handle: Int): Float = handle.toFloat() }\nfun main() { val speed = KineticsBindings.speed(1) }",
                    ),
                )
            val ordinaryArtifact = ArtifactReader.read(assertNotNull(ordinary.artifact, ordinary.diagnostics.joinToString()).toByteArray())
            assertTrue(ordinaryArtifact.capabilities.isEmpty())

            val spoof =
                adapter.compile(
                    request(
                        "package fixture.kinetics\nprivate object KineticsBindings { external fun speed(handle: Int): Float }\nfun main() { val speed = KineticsBindings.speed(1) }",
                    ),
                )
            assertNull(spoof.artifact)
            assertTrue(spoof.diagnostics.any { it.category == DiagnosticCategory.TARGET })
        }
    }

    @Test
    fun `diagnostic count text and physical paths are bounded`() {
        val physical = Path.of("private/request/source/main.kt")
        val collector =
            CompilerDiagnosticCollector(
                "val x = 1",
                physical,
                VirtualSourcePath.kotlin("project/main.kt"),
                WorkerLimits(diagnostics = 1, diagnosticTextBytes = 8),
            )
        repeat(3) {
            collector.report(
                CompilerMessageSeverity.ERROR,
                "$physical diagnostic text that is too long",
                CompilerMessageLocation.create(physical.toString(), 1, 5, "val x = 1"),
            )
        }

        assertEquals(1, collector.diagnostics.size)
        assertTrue(
            collector.diagnostics
                .single()
                .message
                .encodeToByteArray()
                .size <= 8,
        )
        assertFalse(
            collector.diagnostics
                .single()
                .message
                .contains("private/request"),
        )
        assertTrue(collector.hasErrors())
    }

    @Test
    fun `request temporary storage budget is enforced and cleaned`() =
        withAdapter { adapter, root ->
            assertFailsWith<TemporaryBudgetException> {
                adapter.compile(request("val answer: Int = 42", WorkerLimits(temporaryBytes = 0)))
            }
            Files.list(root).use { assertEquals(0, it.count()) }
        }

    @Test
    fun `source footprint is rejected before temporary materialization`() {
        val source = "val answer: Int = 42"
        listOf(
            WorkerLimits(temporaryBytes = source.encodeToByteArray().size.toLong() - 1),
            WorkerLimits(temporaryFiles = 0),
        ).forEach { limits ->
            withAdapter { adapter, root ->
                root.fileSystem.newWatchService().use { watcher ->
                    root.register(watcher, StandardWatchEventKinds.ENTRY_CREATE)

                    assertFailsWith<TemporaryBudgetException> { adapter.compile(request(source, limits)) }

                    assertNull(watcher.poll(), "temporary storage was created before rejecting $limits")
                }
            }
        }
    }

    @Test
    fun `IR compilation writes no temporary output beyond its exact source footprint`() =
        withAdapter { adapter, root ->
            val source = "fun main() { val answer: Int = 42 }"
            val result =
                adapter.compile(
                    request(
                        source,
                        WorkerLimits(
                            temporaryBytes = source.encodeToByteArray().size.toLong(),
                            // source/, source/project/, and the user source.
                            temporaryFiles = 3,
                        ),
                    ),
                )

            assertTrue(result.reachedIr)
            assertFalse(result.hasErrors)
            assertNotNull(result.artifact)
            Files.list(root).use { assertEquals(0, it.count()) }
        }

    private fun withAdapter(
        platform: PlatformBundle = K2CompilerAdapter.loadPackagedPlatform(),
        block: (K2CompilerAdapter, Path) -> Unit,
    ) {
        val root = createTempDirectory("compukters-k2-adapter-test-")
        try {
            val adapter =
                K2CompilerAdapter(
                    K2CompilerInputs(
                        temporaryRoot = root,
                        workerJar = Path.of(checkNotNull(System.getProperty("compukters.worker.jar"))),
                        expectedIdentity = identity(),
                    ),
                    platform,
                )
            adapter.use { block(it, root) }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun request(
        source: String,
        limits: WorkerLimits = WorkerLimits(),
        platformModules: List<TrustedBundleIdentity> = emptyList(),
        addonBundles: List<TrustedBundlePayload> = emptyList(),
    ): CompileRequest = request(listOf(source("project/virtual.kt", source)), limits, platformModules, addonBundles)

    private fun request(
        sources: List<ProjectSource>,
        limits: WorkerLimits = WorkerLimits(),
        platformModules: List<TrustedBundleIdentity> = emptyList(),
        addonBundles: List<TrustedBundlePayload> = emptyList(),
    ): CompileRequest =
        CompileRequest(
            RequestId.of(1u),
            sources,
            TargetSettings.KOTLIN_2_4_JVM_17,
            identity(),
            limits,
            platformModules,
            addonBundles,
        )

    private fun source(
        path: String,
        content: String,
    ) = ProjectSource(VirtualSourcePath.kotlin(path), BinaryValue.of(content.encodeToByteArray()))

    private fun identity(platform: PlatformBundle = K2CompilerAdapter.loadPackagedPlatform()) =
        WorkerIdentity(
            "2.4.10",
            "2.4",
            1u,
            1u,
            Hash256.zero(),
            Hash256.of(platform.identity.contentHash.toByteArray()),
        )
}
