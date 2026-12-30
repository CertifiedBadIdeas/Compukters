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

import ru.lazyhat.compukters.addon.api.AddonGuestApiBundle
import ru.lazyhat.compukters.addon.api.AddonGuestApiBundleCodec
import ru.lazyhat.compukters.compiler.artifact.model.AbiVersion
import ru.lazyhat.compukters.compiler.artifact.model.ArrayStorage
import ru.lazyhat.compukters.compiler.artifact.model.Block
import ru.lazyhat.compukters.compiler.artifact.model.Constant
import ru.lazyhat.compukters.compiler.artifact.model.Destination
import ru.lazyhat.compukters.compiler.artifact.model.FieldRef
import ru.lazyhat.compukters.compiler.artifact.model.Function
import ru.lazyhat.compukters.compiler.artifact.model.FunctionFlag
import ru.lazyhat.compukters.compiler.artifact.model.FunctionId
import ru.lazyhat.compukters.compiler.artifact.model.FunctionRef
import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.MatrixOperation
import ru.lazyhat.compukters.compiler.artifact.model.ModuleKind
import ru.lazyhat.compukters.compiler.artifact.model.NominalType
import ru.lazyhat.compukters.compiler.artifact.model.ScalarValueType
import ru.lazyhat.compukters.compiler.artifact.model.SemanticFeature
import ru.lazyhat.compukters.compiler.artifact.model.StringValueType
import ru.lazyhat.compukters.compiler.artifact.model.SymbolKind
import ru.lazyhat.compukters.compiler.artifact.model.TypeId
import ru.lazyhat.compukters.compiler.artifact.model.TypeRef
import ru.lazyhat.compukters.compiler.artifact.model.Utf16Literal
import ru.lazyhat.compukters.compiler.artifact.model.ValueType
import ru.lazyhat.compukters.compiler.artifact.read.ArtifactReader
import ru.lazyhat.compukters.compiler.k2.engine.build.AddonAbiLock
import ru.lazyhat.compukters.compiler.k2.engine.build.AddonAuthoringContract
import ru.lazyhat.compukters.compiler.k2.engine.build.AddonContract
import ru.lazyhat.compukters.compiler.k2.engine.build.buildAddonGuestApiBundle
import ru.lazyhat.compukters.compiler.k2.engine.build.resolveAddonContract
import ru.lazyhat.compukters.compiler.project.ProjectSnapshotLoader
import ru.lazyhat.compukters.compiler.project.ProjectSource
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
import ru.lazyhat.compukters.platform.bundle.PlatformModuleId
import ru.lazyhat.compukters.platform.k2.build.PlatformMetadataCompiler
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MinimalScriptLoweringTest {
    @Test
    fun `native addon library prototype executes MFVC methods against the real stdlib`() =
        withAdapter { adapter ->
            val root = createTempDirectory("compukters-guest-library-prototype-")
            try {
                val fixture = repositoryFile("tools/intellij-guest-platform/fixture")
                val librarySource = fixture.resolve("library/prototype/flight/Velocity.kt").readText()
                root.resolve("prototype/flight/Velocity.kt").also { it.parent.createDirectories() }.writeText(librarySource)
                val base = K2CompilerAdapter.loadPackagedPlatform()
                val contract =
                    AddonContract(
                        addon = "prototype",
                        module = PlatformModuleId("prototype", "api"),
                        version = "1.0.0",
                        dependencies = listOf(PlatformModuleId("stdlib", "core")),
                        schemas = emptyList(),
                        bindings = emptyList(),
                    )
                val bundleBytes = buildAddonGuestApiBundle(base, root, contract)
                val addon = AddonGuestApiBundleCodec.decode(bundleBytes)
                assertTrue(addon.bindings.isEmpty())
                assertTrue(addon.capabilitySchemas.isEmpty())
                assertNotNull(addon.moduleDescriptor.libraryFragment)
                val result = adapter.compile(request(fixture.resolve("consumer/main.kt").readText(), addonOverride = addon))
                val artifactBytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                val artifact = ArtifactReader.read(artifactBytes)
                assertTrue(artifact.modules.any { module -> module.types.any { it is NominalType.InlineValue } })
                System.getProperty("compukters.prototype.output")?.let { output ->
                    val target = Path.of(output).also { it.createDirectories() }
                    target.resolve("prototype.cagb").writeBytes(bundleBytes)
                    target.resolve("consumer.cpkt").writeBytes(artifactBytes)
                    val platform = ru.lazyhat.compukters.platform.bundle.PlatformBundleCodec
                    target.resolve("prototype-platform.cpb").writeBytes(
                        platform.encode(
                            platform.assemble(
                                base.identity.languageVersion,
                                base.identity.platformAbi,
                                base.builtins,
                                base.modules + addon.moduleDescriptor,
                            ),
                        ),
                    )
                }
            } finally {
                root.toFile().deleteRecursively()
            }
        }

    @Test
    fun `value class initializer literals are retained without an ordinary constructor body`() =
        withAdapter { adapter ->
            val source =
                """
                value class Checked(val x: Int, val y: Int) {
                    init { if (x < 0) throw IllegalArgumentException("negative vector component") }
                }
                fun main() { check(Checked(1, 2).x == 1) }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
        }

    @Test
    fun `stdlib geometry executes vector aliases arithmetic rectangles and rounding`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/geometry/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            assertEquals(AbiVersion(1u, 18u), artifact.minimumRuntimeAbi)
            assertEquals(
                MatrixOperation.entries.filter { it.runtimeMinor == 17u.toUShort() }.toSet(),
                artifact.modules
                    .flatMap { it.blocks }
                    .flatMap { it.instructions }
                    .filterIsInstance<Instruction.MatrixMath>()
                    .map { it.operation }
                    .toSet(),
            )
            System.getProperty("compukter.vm.geometryArtifact")?.let { output ->
                java.nio.file.Files
                    .write(
                        java.nio.file.Path
                            .of(output),
                        bytes,
                    )
            }
        }

    @Test
    fun `additional matrix shapes lower to typed native kernels`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/matrix-shapes/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            assertEquals(AbiVersion(1u, 19u), artifact.minimumRuntimeAbi)
            assertEquals(
                MatrixOperation.entries.filter { it.runtimeMinor == 19u.toUShort() }.toSet(),
                artifact.modules
                    .flatMap { it.blocks }
                    .flatMap { it.instructions }
                    .filterIsInstance<Instruction.MatrixMath>()
                    .map { it.operation }
                    .toSet(),
            )
            System.getProperty("compukter.vm.matrixShapesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `boiler controller value records execute startup drainage cooldown and interlocks`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "boiler/control/BoilerControl.kt" to repositoryFile("examples/boiler-scada/src/control/BoilerControl.kt").readText(),
                    "main.kt" to
                        repositoryFile(
                            "modules/common/compiler-k2/src/test/resources/kotlin/boiler-control/ControllerScenarios.kt",
                        ).readText(),
                )
            val result = adapter.compile(request(sources, WorkerLimits()))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            System.getProperty("compukter.vm.boilerControlArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `spatial rotations preserve shortest arcs matrices and long chain stability`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/rotations/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            assertEquals(AbiVersion(1u, 19u), ArtifactReader.read(bytes).minimumRuntimeAbi)
            System.getProperty("compukter.vm.rotationsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Double geometry preserves precision normalization and quaternion identity`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/double-geometry/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            System.getProperty("compukter.vm.doubleGeometryArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `random compiles reproducible generators ranges and stateful dispatch`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/random/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            val repeated = adapter.compile(request(source))
            assertContentEquals(bytes, assertNotNull(repeated.artifact, repeated.diagnostics.toString()).toByteArray())
            System.getProperty("compukter.vm.randomArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `function defaults preserve expression evaluation bindings and dispatch`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/function-defaults/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            val repeated = adapter.compile(request(source))
            assertContentEquals(bytes, assertNotNull(repeated.artifact, repeated.diagnostics.toString()).toByteArray())
            System.getProperty("compukter.vm.functionDefaultsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `recursive default expansion publishes a bounded diagnostic`() =
        withAdapter { adapter ->
            val result = adapter.compile(request("fun loop(value: Int = loop()): Int = value\nfun main() { loop() }"))
            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any {
                    it.code == "UNSUPPORTED_IR" && "recursive default argument expansion" in it.message
                },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `default adapted function references preserve invocation defaults and receivers`() =
        withAdapter { adapter ->
            val source =
                repositoryFile(
                    "modules/common/compiler-k2/src/test/resources/kotlin/default-function-references/main.kt",
                ).readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.defaultFunctionReferencesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `unrelated function reference adaptations remain target diagnostics`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "fun value(x: Int = 1): Int = x\nfun main() { val call: () -> Unit = ::value; call() }",
                    "fun value(vararg xs: Int): Int = xs.size\nfun main() { val call: (Int) -> Int = ::value; call(1) }",
                    "fun Int.value(x: Int = 1): Int = this + x\nfun main() { val call: () -> Int = 2::value; call() }",
                    "fun <T> value(x: T, y: T = x): T = y\nfun main() { val call: (Int) -> Int = ::value; call(1) }",
                )
            for (source in sources) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact)
                assertTrue(result.diagnostics.any { it.code == "UNSUPPORTED_IR" }, result.diagnostics.toString())
            }
        }

    @Test
    fun `function fields discover signatures without callable expressions`() =
        withAdapter { adapter ->
            val source = "class Holder(val callback: (Long) -> Double)\nfun main() {}"
            val result = adapter.compile(request(source))
            ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
        }

    @Test
    fun `variant function fields report target diagnostics`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "class Holder(var callback: () -> Any)\nfun main() { val call: () -> Int = { 1 }; val h = Holder { \"x\" }; h.callback = call }",
                    "class Holder(call: () -> Int) { val callback: () -> Any = call }\nfun main() { Holder { 1 } }",
                )
            for (source in sources) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact)
                assertTrue(result.diagnostics.any { it.code == "UNSUPPORTED_IR" }, result.diagnostics.toString())
            }
        }

    @Test
    fun `nullable callbacks preserve safe invocation storage captures and specialization`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/nullable-callbacks/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.nullableCallbacksArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `function fields preserve callback ownership replacement accessors and specialization`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/function-fields/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.functionFieldsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `expanding generic initialization reports bounded target diagnostics`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        class Growing<T>(val value: T) {
                            init { Growing(listOf(value)) }
                        }
                        fun main() { Growing(1) }
                        """.trimIndent(),
                    ),
                )
            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any { it.code == "UNSUPPORTED_IR" && it.message.contains("specialization") },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `generic methods reject virtual references and expanding specialization`() =
        withAdapter { adapter ->
            val cases =
                listOf(
                    "value class Factory(val x: Int) { fun <T> grow(v: T) { grow(listOf(v)) } }\nfun main() { Factory(1).grow(1) }" to
                        "specialization",
                    "interface Factory { fun <T> keep(value: T): T }\nfun main() {}" to "generic virtual",
                    "open class Factory { open fun <T> keep(value: T): T = value }\nfun main() {}" to "generic virtual",
                    """
                    class Factory { fun <T> keep(value: T): T = value }
                    fun main() { val f: (Int) -> Int = Factory()::keep; f(1) }
                    """.trimIndent() to "generic method references",
                    """
                    open class Factory<T> { fun <R> keep(value: R): R = value }
                    class Derived<T> : Factory<List<T>>()
                    fun main() { val f: (Int) -> Int = Derived<String>()::keep; f(1) }
                    """.trimIndent() to "generic method references",
                    """
                    class Factory { fun <T> grow(value: T) { grow(listOf(value)) } }
                    fun main() { Factory().grow(1) }
                    """.trimIndent() to "specialization",
                )
            cases.forEach { (source, message) ->
                val result = adapter.compile(request(source))
                assertNull(result.artifact, source)
                assertTrue(result.diagnostics.any { it.code == "UNSUPPORTED_IR" && message in it.message }, result.diagnostics.toString())
            }
        }

    @Test
    fun `inherited generic methods reuse declaring owner specializations without boxing`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        open class Base<T> {
                            fun <R> keep(seed: R): R = seed
                        }
                        open class Middle<A, B> : Base<B>()
                        class First : Middle<String, Int>()
                        class Second : Base<Int>()
                        fun main() {
                            val first = First()
                            check(first.keep(11) == 11)
                            check(Second().keep(13) == 13)
                            val base: Base<Int> = first
                            check(base.keep(17) == 17)
                        }
                        """.trimIndent(),
                    ),
                )
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            val signatures = artifact.modules.flatMap { it.types }.filterIsInstance<NominalType.Function>()
            assertEquals(
                1,
                signatures.count {
                    it.parameters.size == 2 && it.parameters.last() == ValueType.I32 &&
                        it.result == ValueType.I32
                },
            )
            val allocations =
                artifact.modules.flatMap { module ->
                    module.blocks.flatMap { it.instructions }.filterIsInstance<Instruction.NewObject>().map { allocation ->
                        val name =
                            when (val type = allocation.type) {
                                is TypeRef.Local -> module.types[type.id.value.toInt()].name
                                is TypeRef.Imported -> module.imports[type.id.value.toInt()].targetName
                            }
                        module.strings[name.value.toInt()].toString()
                    }
                }
            // check's failure path allocates its exception; inherited calls introduce no scalar boxes.
            assertEquals(listOf("First", "Second", "kotlin.IllegalStateException"), allocations.sorted())
        }

    @Test
    fun `generic methods keep direct primitive calls unboxed`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request("class Identity { fun <T> keep(value: T): T = value }\nfun main() { Identity().keep(7) }"),
                )
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            assertEquals(
                1,
                artifact.modules
                    .flatMap { it.blocks }
                    .flatMap { it.instructions }
                    .count { it is Instruction.NewObject },
            )
            assertTrue(
                artifact.modules.flatMap { it.types }.filterIsInstance<NominalType.Function>().any {
                    it.parameters.size == 2 && it.parameters.last() == ValueType.I32 && it.result == ValueType.I32
                },
            )
        }

    @Test
    fun `sequences reject non local returns from deferred callbacks`() =
        withAdapter { adapter ->
            for (operation in listOf("map", "mapNotNull", "filter", "filterNot")) {
                val source =
                    """
                    import kotlin.collections.*
                    import kotlin.sequences.*
                    fun probe(): Boolean {
                        listOf(1).asSequence().$operation { return true }
                        return false
                    }
                    fun main() { probe() }
                    """.trimIndent()
                val result = adapter.compile(request(source))
                assertNull(result.artifact)
                assertTrue(result.diagnostics.any { it.code == "RETURN_NOT_ALLOWED" }, result.diagnostics.toString())
            }
        }

    @Test
    fun `covariant interfaces reject changed callback parameter signatures`() =
        withAdapter { adapter ->
            val source =
                """
                interface Selector<out T> { fun accepts(predicate: (T) -> Boolean): Boolean }
                fun widen(value: Selector<Int>): Selector<Any> = value
                fun main() {}
                """.trimIndent()
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any { it.code == "UNSUPPORTED_IR" && "parameter adaptation" in it.message && it.path != null },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `covariant interfaces reject changed callable results`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    """
                    interface Factory<out T> { fun make(): () -> T }
                    fun widen(value: Factory<Int>): Factory<Any> = value
                    fun main() {}
                    """.trimIndent(),
                    """
                    interface Producer<out T> { fun produce(): T }
                    fun widen(value: Producer<() -> Int>): Producer<Any> = value
                    fun main() {}
                    """.trimIndent(),
                )
            for (source in sources) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact)
                assertTrue(
                    result.diagnostics.any { it.code == "UNSUPPORTED_IR" && "result representations" in it.message && it.path != null },
                    result.diagnostics.toString(),
                )
            }
        }

    @Test
    fun `covariant interfaces do not expand unused widening combinations`() =
        withAdapter { adapter ->
            val source =
                """
                interface Wide<out A, out B, out C, out D, out E, out F>
                fun consume(value: Wide<Int, Int, Int, Int, Int, Int>) {}
                fun main() {}
                """.trimIndent()
            val result = adapter.compile(request(source))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `generic sequence helpers specialize retained callback signatures`() =
        withAdapter { adapter ->
            val cases =
                listOf(
                    "filter forward" to
                        "fun <T> helper(source: Sequence<T>, predicate: (T) -> Boolean): Sequence<T> = source.filter(predicate)",
                    "filter capture" to
                        "fun <T> helper(source: Sequence<T>, value: T): Sequence<T> = source.filter { it == value }",
                    "filterNot capture" to
                        "fun <T> helper(source: Sequence<T>, value: T): Sequence<T> = source.filterNot { it != value }",
                    "map capture" to
                        "fun <T, R> helper(source: Sequence<T>, transform: (T) -> R): Sequence<R> = source.map { transform(it) }",
                    "filterNot forward" to
                        "fun <T> helper(source: Sequence<T>, predicate: (T) -> Boolean): Sequence<T> = source.filterNot(predicate)",
                    "map forward" to
                        "fun <T, R> helper(source: Sequence<T>, transform: (T) -> R): Sequence<R> = source.map(transform)",
                )
            val failures = mutableListOf<String>()
            for ((name, helper) in cases) {
                val call =
                    if (name == "filter capture" || name == "filterNot capture") {
                        "helper(listOf(1).asSequence(), 1)"
                    } else {
                        "helper(listOf(1).asSequence()) { it == 1 }"
                    }
                val source = "import kotlin.collections.*\nimport kotlin.sequences.*\n$helper\nfun main() { check($call.count() == 1) }"
                val result = adapter.compile(request(source))
                if (result.artifact == null) failures += "$name: ${result.diagnostics}"
            }
            assertTrue(failures.isEmpty(), failures.joinToString("\n"))
        }

    @Test
    fun `sequences preserve lazy demand iterator state and nullable values`() =
        withAdapter { adapter ->
            for (fixture in listOf("main", "signed", "unsigned")) {
                val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/sequences/$fixture.kt").readText()
                val result = adapter.compile(request(source))
                val bytes = assertNotNull(result.artifact, "$fixture: ${result.diagnostics}").toByteArray()
                val decoded = ArtifactReader.read(bytes)
                val primitives =
                    mapOf(
                        "Int" to ValueType.I32,
                        "Boolean" to ValueType.Bool,
                        "Byte" to ValueType.I32,
                        "Short" to ValueType.I32,
                        "Char" to ValueType.Char,
                        "Long" to ValueType.I64,
                        "Float" to ValueType.F32,
                        "Double" to ValueType.F64,
                        "UByte" to ValueType.I32,
                        "UShort" to ValueType.I32,
                        "UInt" to ValueType.I32,
                        "ULong" to ValueType.I64,
                    )
                val names =
                    when (fixture) {
                        "main" -> listOf("Int")
                        "signed" -> listOf("Boolean", "Byte", "Short", "Char", "Long", "Float")
                        else -> listOf("Double", "UByte", "UShort", "UInt", "ULong")
                    }
                for (name in names) {
                    val (producerModule, producer) =
                        decoded.modules
                            .flatMap { candidate ->
                                candidate.types
                                    .filterIsInstance<NominalType.Class>()
                                    .filter {
                                        candidate.strings[it.name.value.toInt()].toString() == "SingleProducer<$name>"
                                    }.map { candidate to it }
                            }.single()
                    val valueField =
                        producerModule.fields
                            .subList(
                                producer.fieldStart.toInt(),
                                (producer.fieldStart + producer.fieldCount).toInt(),
                            ).single {
                                producerModule.strings[it.name.value.toInt()].toString() == "value"
                            }
                    assertEquals(primitives.getValue(name), valueField.type, "$name producer storage remains scalar")
                    val producerMethods =
                        producerModule.functions
                            .subList(
                                producer.methodStart.toInt(),
                                (
                                    producer.methodStart +
                                        producer.methodCount
                                ).toInt(),
                            ).filter {
                                producerModule.strings[it.name.value.toInt()].toString() == "produce"
                            }
                    val producerResults =
                        producerMethods.map {
                            producerModule.types[(it.signature as TypeRef.Local).id.value.toInt()] as NominalType.Function
                        }
                    assertTrue(producerResults.any { it.result == primitives.getValue(name) }, "$name direct result remains scalar")
                    assertTrue(producerResults.any { (it.result as? ValueType.Ref)?.nullable == false }, "$name Any bridge")
                    assertTrue(producerResults.any { (it.result as? ValueType.Ref)?.nullable == true }, "$name nullable bridge")
                    for ((method, signature) in producerMethods.zip(producerResults)) {
                        val instructions =
                            producerModule.blocks
                                .subList(
                                    method.firstBlock.value.toInt(),
                                    (
                                        method.firstBlock.value +
                                            method.blockCount
                                    ).toInt(),
                                ).flatMap(Block::instructions)
                        if (signature.result is ValueType.Ref) {
                            assertEquals(1, instructions.count { it is Instruction.NewObject }, "$name widened read boxes exactly once")
                        } else {
                            assertTrue(instructions.none { it is Instruction.NewObject }, "$name direct read does not box")
                        }
                    }
                    val (module, cache) =
                        decoded.modules
                            .flatMap { module ->
                                module.types
                                    .filterIsInstance<NominalType.Class>()
                                    .filter {
                                        module.strings[it.name.value.toInt()].toString() == "kotlin.sequences.${name}SequenceCache"
                                    }.map { module to it }
                            }.single()
                    assertEquals(1u, cache.fieldCount)
                    assertEquals(primitives.getValue(name), module.fields[cache.fieldStart.toInt()].type)
                    val methods =
                        module.functions
                            .subList(cache.methodStart.toInt(), (cache.methodStart + cache.methodCount).toInt())
                            .filter { module.strings[it.name.value.toInt()].toString() in setOf("store", "take") }
                    assertEquals(2, methods.size)
                    for (method in methods) {
                        val instructions =
                            module.blocks
                                .subList(
                                    method.firstBlock.value.toInt(),
                                    (method.firstBlock.value + method.blockCount).toInt(),
                                ).flatMap(Block::instructions)
                        assertTrue(instructions.none { it is Instruction.NewObject }, "$name cache must not box values")
                    }
                    for (iteratorName in listOf("FilteringIterator", "NotNullIterator")) {
                        val (iteratorModule, iterator) =
                            decoded.modules
                                .flatMap { candidate ->
                                    candidate.types
                                        .filterIsInstance<NominalType.Class>()
                                        .filter {
                                            candidate.strings[it.name.value.toInt()].toString() == "kotlin.sequences.$iteratorName<$name>"
                                        }.map { candidate to it }
                                }.single()
                        val calculate =
                            iteratorModule.functions
                                .subList(
                                    iterator.methodStart.toInt(),
                                    (iterator.methodStart + iterator.methodCount).toInt(),
                                ).single {
                                    iteratorModule.strings[it.name.value.toInt()].toString() == "calculateNext"
                                }
                        val instructions =
                            iteratorModule.blocks
                                .subList(
                                    calculate.firstBlock.value.toInt(),
                                    (calculate.firstBlock.value + calculate.blockCount).toInt(),
                                ).flatMap(Block::instructions)
                        assertTrue(instructions.none { it is Instruction.NewObject }, "$iteratorName<$name> must not box cached values")
                    }
                }
                if (fixture == "main") {
                    val references =
                        decoded.modules.flatMap { module ->
                            module.types
                                .filterIsInstance<NominalType.Class>()
                                .filter {
                                    module.strings[it.name.value.toInt()].toString().startsWith("kotlin.sequences.ReferenceSequenceCache<")
                                }.map { module to it }
                        }
                    assertTrue(references.isNotEmpty())
                    for ((module, cache) in references) {
                        val field = module.fields[cache.fieldStart.toInt()].type as ValueType.Ref
                        assertTrue(field.nullable)
                        val take =
                            module.functions
                                .subList(cache.methodStart.toInt(), (cache.methodStart + cache.methodCount).toInt())
                                .single { module.strings[it.name.value.toInt()].toString() == "take" }
                        val instructions =
                            module.blocks
                                .subList(
                                    take.firstBlock.value.toInt(),
                                    (take.firstBlock.value + take.blockCount).toInt(),
                                ).flatMap(Block::instructions)
                        assertTrue(instructions.any { it is Instruction.Null })
                        assertTrue(instructions.any { it is Instruction.FieldSet })
                    }
                }
                assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
                System.getProperty("compukter.vm.sequencesArtifact.$fixture")?.let { output ->
                    Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
                }
            }
        }

    @Test
    fun `generic methods preserve concrete owner and method captures`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/generic-methods/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.genericMethodsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `generic initialization captures preserve concrete symbols order and ownership`() =
        withAdapter { adapter ->
            val source =
                repositoryFile(
                    "modules/common/compiler-k2/src/test/resources/kotlin/generic-initializer-captures/main.kt",
                ).readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.genericInitializerCapturesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `generic class captures preserve concrete owners and escaping callbacks`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/generic-class-captures/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.genericClassCapturesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `generic class direct local captures retain scalar signatures without environments`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        class Holder<T>(val seed: T) {
                            fun direct(value: T): T {
                                fun read(): T = value
                                return read()
                            }
                        }
                        fun main() { Holder(1).direct(2) }
                        """.trimIndent(),
                    ),
                )
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            assertEquals(
                1,
                artifact.modules
                    .flatMap { it.blocks }
                    .flatMap { it.instructions }
                    .count { it is Instruction.NewObject },
            )
            assertTrue(
                artifact.modules.flatMap { it.types }.filterIsInstance<NominalType.Function>().any {
                    it.parameters == listOf(ValueType.I32) && it.result == ValueType.I32
                },
            )
        }

    @Test
    fun `expanding generic class local recursion reports bounded target diagnostics`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        class Holder<T>(val value: T) {
                            fun run(): Int {
                                fun <R> grow(value: R): Int = grow(listOf(value))
                                return grow(value)
                            }
                        }
                        fun main() { Holder(1).run() }
                        """.trimIndent(),
                    ),
                )
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.code == "UNSUPPORTED_IR" && "limit" in it.message }, result.diagnostics.toString())
        }

    @Test
    fun `generic local functions preserve concrete lexical captures and escaping references`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/generic-local-functions/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.genericLocalFunctionsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `generic local calls retain scalar signatures without managed allocation`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request("fun main() { val seed = 7; fun <T> read(value: T): T { seed; return value }; read(3); read(4L) }"),
                )
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            assertTrue(
                artifact.modules
                    .flatMap { it.blocks }
                    .flatMap { it.instructions }
                    .none { it is Instruction.NewObject },
            )
        }

    @Test
    fun `generic local references lower without inline normalization`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "fun main() { val seed = 7; fun <T> read(value: T, fallback: Int = seed): T = value\n val call: (Long) -> Long = ::read; call(2L) }",
                    "fun <T> make(value: T): () -> T { fun read(): T = value\n return ::read }\nfun main() { make(1)(); make(2L)() }",
                )
            for (source in sources) {
                val result = adapter.compile(request(source))
                ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            }
        }

    @Test
    fun `expanding generic local recursion reports bounded target diagnostics`() =
        withAdapter { adapter ->
            val source = "fun main() { fun <T> grow(value: T): Int = grow(listOf(value))\n grow(1) }"
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.code == "UNSUPPORTED_IR" && "limit" in it.message }, result.diagnostics.toString())
        }

    @Test
    fun `local functions preserve recursive captures escaping references and defaults`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/local-functions/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.localFunctionsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `direct immutable local captures require no managed environment`() =
        withAdapter { adapter ->
            val result = adapter.compile(request("fun main() { val base = 7; fun add(value: Int): Int = base + value\nadd(5) }"))
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            assertTrue(
                artifact.modules
                    .flatMap { it.blocks }
                    .flatMap { it.instructions }
                    .none { it is Instruction.NewObject },
            )
        }

    @Test
    fun `local references lower without inline normalization`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "fun main() { val seed = 7; fun read(): Int = seed\nval call: () -> Int = ::read; call() }",
                    "fun main() { val seed = 7; fun read(value: Int = seed): Int = value\nval call: () -> Int = ::read; call() }",
                )
            for (source in sources) {
                val result = adapter.compile(request(source))
                ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            }
        }

    @Test
    fun `unsupported local declaration shapes report target diagnostics`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "fun main() { inline fun <T> read(value: T): T = value\nread(1) }",
                    "fun main() { suspend fun read(): Int = 1 }",
                )
            for (source in sources) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact)
                assertTrue(result.diagnostics.any { it.code == "UNSUPPORTED_IR" }, result.diagnostics.toString())
            }
        }

    @Test
    fun `random method references link without direct calls`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.random.Random
                fun main() {
                    val random = Random(0)
                    val draw: (Int) -> Int = random::nextInt
                    check(draw(1) == 0)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
        }

    @Test
    fun `portable math compiles both widths library bodies and callable references`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/math/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            assertEquals(AbiVersion(1u, 18u), artifact.minimumRuntimeAbi)
            val instructions = artifact.modules.flatMap { it.blocks }.flatMap { it.instructions }
            for (type in listOf(ScalarValueType.F32, ScalarValueType.F64)) {
                assertEquals(
                    ru.lazyhat.compukters.compiler.artifact.model.MathUnaryOperation.entries
                        .toSet(),
                    instructions
                        .filterIsInstance<Instruction.MathUnary>()
                        .filter { it.type == type }
                        .map { it.operation }
                        .toSet(),
                )
                assertEquals(
                    ru.lazyhat.compukters.compiler.artifact.model.MathBinaryOperation.entries
                        .toSet(),
                    instructions
                        .filterIsInstance<Instruction.MathBinary>()
                        .filter { it.type == type }
                        .map { it.operation }
                        .toSet(),
                )
            }
            System.getProperty("compukter.vm.mathArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `direct String loops read UTF16 units without an iterator`() =
        withAdapter { adapter ->
            val source =
                """
                fun sum(s: String): Int {
                    var total = 0
                    for (c in s) total += c.code
                    return total
                }
                fun main() { check(sum("abc") == 294) }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(artifact).modules.single { it.kind == ModuleKind.APPLICATION }
            val instructions = application.blocks.flatMap(Block::instructions)
            assertTrue(instructions.any { it is Instruction.StringLength })
            assertTrue(instructions.any { it is Instruction.StringGet })
        }

    @Test
    fun `text stdlib preserves UTF16 cleanup search extraction and transformations`() =
        withAdapter { adapter ->
            val source =
                """
                package example
                import kotlin.collections.*
                import String as RootString

                class String(val value: kotlin.String)
                class Word(val value: kotlin.String)
                fun checkParts(actual: List<kotlin.String>, expected: List<kotlin.String>) {
                    require(actual.size == expected.size)
                    var index = 0
                    while (index < actual.size) {
                        require(actual[index] == expected[index])
                        index += 1
                    }
                }
                fun checkText(text: kotlin.String) {
                    require(text.trim() == "alpha::beta::")
                    require(text.trimStart() == "alpha::beta:: \n")
                    require(text.trimEnd() == "\t alpha::beta::")
                    val clean = text.trim()
                    require(clean.isNotEmpty() && clean.isNotBlank())
                    require(clean.indexOf(':', -10) == 5 && clean.indexOf(':', 99) == -1)
                    require(clean.contains(':') && !clean.contains('z'))
                    require(clean.lastIndexOf(':') == 12 && clean.lastIndexOf(':', 6) == 6)
                    require(clean.lastIndexOf("::") == 11 && clean.lastIndexOf("::", 10) == 5)
                    require(clean.lastIndexOf("::", -1) == -1)
                    require(clean.substringBefore("::") == "alpha")
                    require(clean.substringAfter("::") == "beta::")
                    require(clean.substringBeforeLast("::") == "alpha::beta")
                    require(clean.substringAfterLast("::").isEmpty())
                    require(clean.substringBefore(':') == "alpha")
                    require(clean.substringAfter(':') == ":beta::")
                    require(clean.substringBeforeLast(':') == "alpha::beta:")
                    require(clean.substringAfterLast(':').isEmpty())
                    require(clean.substringBefore("!") == clean && clean.substringAfter('!') == clean)
                    require(clean.substringBefore('!', "fallback") == "fallback")
                    require(clean.substringAfterLast("!", "fallback") == "fallback")
                    require(clean.removePrefix("alpha") == "::beta::")
                    require(clean.removeSuffix("::") == "alpha::beta")
                    require(clean.removePrefix("!") == clean && clean.removeSuffix("") == clean)
                }
                inline fun invalid(action: () -> Unit) {
                    var rejected = false
                    try { action() } catch (failure: IllegalArgumentException) { rejected = true }
                    require(rejected)
                }
                class TextView(val text: kotlin.String) : CharSequence {
                    override val length: Int get() = text.length
                    override fun get(index: Int): Char = text[index]
                    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = text.substring(startIndex, endIndex)
                }
                fun checkSequence(text: CharSequence) {
                    require(text.length == 3 && text[1] == 'b')
                    require(text.subSequence(1, 3).toString() == "bc")
                    require(buildString { append(text) } == "abc")
                    var copy = ""
                    for (unit in text) { copy += unit }
                    require(copy == "abc")
                }
                fun checkSequenceHelpers(text: CharSequence) {
                    require(text.isNotEmpty() && text.isNotBlank())
                    require(text.startsWith(StringBuilder(" a")) && text.endsWith(TextView(" ")))
                    require(text.contains(StringBuilder("::")) && text.contains('b'))
                    require(text.indexOf("abc") == 1 && text.lastIndexOf("abc") == 6)
                    require(text.indexOf('b') == 2 && text.lastIndexOf('b') == 7)
                    require(text.trim().toString() == "abc::abc")
                    require(text.trimStart().trimEnd().toString() == "abc::abc")
                    require(text.take(4).toString() == " abc" && text.drop(6).take(3).toString() == "abc")
                    require(text.takeLast(3).toString() == "\r\n " && text.dropLast(3).toString() == " abc::abc")
                    require(text.removePrefix(StringBuilder(" ")).removeSuffix(TextView("\r\n ")).toString() == "abc::abc")
                    require(text.substring(1, 4) == "abc")
                    checkParts(text.split("::"), listOf(" abc", "abc\r\n "))
                    checkParts(text.split(':'), listOf(" abc", "", "abc\r\n "))
                    checkParts(text.lines(), listOf(" abc::abc", " "))
                    val unit: CharSequence = StringBuilder("x")
                    val repeated: kotlin.String = unit.repeat(3)
                    require(repeated == "xxx" && unit.padStart(3, '_').toString() == "__x")
                    require(unit.padEnd(3, '_').toString() == "x__")
                    invalid { text.take(-1) }
                    invalid { text.padEnd(-1) }
                    require((TextView(" \t") as CharSequence).isBlank())
                    val pair: CharSequence = StringBuilder("\uD83D\uDE00")
                    require(pair.take(1)[0] == '\uD83D' && pair.drop(1)[0] == '\uDE00')
                }
                fun checkCharSequences() {
                    checkSequence("abc")
                    checkSequence(StringBuilder("abc"))
                    checkSequence(TextView("abc"))
                    checkSequenceHelpers(StringBuilder(" abc::abc\r\n "))
                    checkSequenceHelpers(TextView(" abc::abc\r\n "))
                    val stringResult: kotlin.String = " abc ".trim().take(2).padEnd(3).removePrefix(" ")
                    require(stringResult == "ab ")
                    val sliceBuilder = StringBuilder(" abc ")
                    val trimmed: CharSequence = (sliceBuilder as CharSequence).trim()
                    val padded: CharSequence = (sliceBuilder as CharSequence).padEnd(1)
                    sliceBuilder[1] = 'x'
                    require(trimmed.toString() == "abc" && padded.toString() == " abc ")
                    val original: Any = "abc"
                    require(original is CharSequence)
                    val view = original as CharSequence
                    require(view === original && view is kotlin.String)
                    require(view.length == 3 && view[0] == 'a')
                    val absent: CharSequence? = null
                    require(absent?.length == null && absent?.subSequence(0, 0) == null)
                    require(!((42 as Any) is CharSequence) && (42 as Any) as? CharSequence == null)
                    val sequences = arrayOf<CharSequence>("abc", StringBuilder("abc"), TextView("abc"))
                    for (sequence in sequences) { checkSequence(sequence) }
                    val nullable = arrayOf<CharSequence?>("abc", null)
                    require(nullable[0]?.length == 3 && nullable[1] == null)
                    val primitiveIterator: Iterator<Char> = "ab".iterator()
                    require(primitiveIterator.next() == 'a' && primitiveIterator.next() == 'b')
                    val values = listOf<CharSequence>("abc", TextView("abc"))
                    for (value in values) { checkSequence(value) }
                    val builder = StringBuilder("abc")
                    val slice = (builder as CharSequence).subSequence(1, 3)
                    builder[1] = 'x'
                    require(slice.toString() == "bc")
                    val stored = (builder as CharSequence).iterator()
                    require(stored.nextChar() == 'a')
                    builder[1] = 'y'
                    require(stored.nextChar() == 'y' && stored.nextChar() == 'c')
                    val wide: Any = builder
                    require(wide is CharSequence && (wide as CharSequence).length == 3)
                    var rejected = false
                    try { ("x" as CharSequence)[1] } catch (failure: IndexOutOfBoundsException) { rejected = true }
                    require(rejected)
                }
                fun checkBuilding() {
                    val builder = StringBuilder(0)
                    require(builder.length == 0 && builder.capacity() == 0)
                    builder.append('a').append("\uD83D\uDE00")
                    val snapshot = builder.toString()
                    builder[0] = 'b'
                    builder.append(builder)
                    require(snapshot == "a\uD83D\uDE00")
                    require(builder.toString() == "b\uD83D\uDE00b\uD83D\uDE00")
                    val capacity = builder.capacity()
                    builder.clear()
                    require(builder.length == 0 && builder.capacity() == capacity)
                    builder.append('x').append(null as CharSequence?).appendLine(42)
                    require(builder.toString() == "xnull42\n")
                    builder.clear().appendRange(charArrayOf('a', 'b', 'c'), 1, 3)
                    builder.append("abcd", 1, 3)
                    require(builder.toString() == "bcbc")
                    builder.setLength(1)
                    builder.setLength(3)
                    require(builder[0] == 'b' && builder[1] == '\u0000' && builder[2] == '\u0000')
                    require(buildString { append('a'); appendLine("b") } == "ab\n")
                    require(buildString(0) { append(7); append(true); append(null as Any?) } == "7truenull")
                    require(StringBuilder("hello").toString() == "hello")
                    invalid { StringBuilder(-1) }
                    invalid { builder.setLength(-1) }
                    invalid { builder.append("x", -1, 1) }
                    invalid { builder.appendRange(charArrayOf('a'), 0, 2) }
                    var outOfBounds = false
                    try { builder[3] } catch (failure: IndexOutOfBoundsException) { outOfBounds = true }
                    require(outOfBounds)
                    // Reuse the same capacity repeatedly; snapshots must remain independent.
                    var frame = 0
                    while (frame < 100) {
                        builder.clear().append('a').append('b')
                        require(builder.toString() == "ab")
                        frame += 1
                    }
                    var units = 0
                    for (char in "a\uD83D\uDE00") { units += char.code }
                    require(units == 'a'.code + '\uD83D'.code + '\uDE00'.code)
                    val iterator = "x".iterator()
                    require(iterator.hasNext() && iterator.nextChar() == 'x' && !iterator.hasNext())
                    var exhausted = false
                    try { iterator.next() } catch (failure: NoSuchElementException) { exhausted = true }
                    require(exhausted)
                }
                fun source(count: IntArray): kotlin.String {
                    count[0]++
                    return "abc"
                }
                fun firstUnit(text: kotlin.String): Char {
                    for (c in text) return c
                    return '?'
                }
                fun checkStringLoops() {
                    require(firstUnit("abc") == 'a' && firstUnit("") == '?')
                    custom.checkIterator()
                    val count = intArrayOf(0)
                    var visits = 0
                    for (c in source(count)) {
                        try {
                            if (c == 'a') continue
                            if (c == 'c') break
                            require(c == 'b')
                        } finally {
                            visits++
                        }
                    }
                    require(count[0] == 1 && visits == 3)
                    var text = "abc"
                    var sum = 0
                    for (c in text) {
                        text = ""
                        for (d in "xy") sum += c.code
                    }
                    for (c in text) sum++
                    require(sum == 588)
                    val sequence: CharSequence = "abc"
                    for (c in sequence) sum -= c.code
                    require(sum == 294)
                    var length = 0
                    for (c in "ab".repeat(256)) length++
                    require(length == 512)
                }
                fun checkSizing() {
                    require("abc".take(2) == "ab" && "abc".drop(2) == "c")
                    require("abc".takeLast(2) == "bc" && "abc".dropLast(2) == "a")
                    require("abc".take(99) == "abc" && "abc".drop(99) == "")
                    require("abc".takeLast(99) == "abc" && "abc".dropLast(99) == "")
                    require("".take(0) == "" && "".dropLast(0) == "")
                    require("\uD83D\uDE00".take(1) == "\uD83D")
                    require("a".padStart(3) == "  a" && "a".padEnd(3, 'x') == "axx")
                    require("a".padEnd(3) == "a  " && "a".padStart(3, 'x') == "xxa")
                    require("abc".padStart(1) == "abc" && "".padEnd(0) == "")
                    require("ab".repeat(3) == "ababab" && "ab".repeat(0) == "")
                    require("".repeat(Int.MAX_VALUE) == "")
                    invalid { "x".take(-1) }
                    invalid { "x".drop(-1) }
                    invalid { "x".takeLast(-1) }
                    invalid { "x".dropLast(-1) }
                    invalid { "x".padStart(-1) }
                    invalid { "x".padEnd(-1) }
                    invalid { "x".repeat(-1) }
                    invalid { "ab".repeat(Int.MAX_VALUE) }
                }
                fun checkNumbers() {
                    require("-2147483648".toInt() == Int.MIN_VALUE)
                    require("2147483647".toIntOrNull() == Int.MAX_VALUE)
                    require("2147483648".toIntOrNull() == null && "-2147483649".toIntOrNull() == null)
                    require("-9223372036854775808".toLong() == Long.MIN_VALUE)
                    require("9223372036854775807".toLong() == Long.MAX_VALUE)
                    require("9223372036854775808".toLongOrNull() == null)
                    require("-9223372036854775809".toLongOrNull() == null)
                    require("18446744073709551615".toULong() == ULong.MAX_VALUE)
                    require("18446744073709551616".toULongOrNull() == null)
                    require("4294967295".toUInt() == UInt.MAX_VALUE && "4294967296".toUIntOrNull() == null)
                    require("255".toUByte() == UByte.MAX_VALUE && "256".toUByteOrNull() == null)
                    require("65535".toUShort() == UShort.MAX_VALUE && "65536".toUShortOrNull() == null)
                    require("-128".toByte() == Byte.MIN_VALUE && "127".toByte() == Byte.MAX_VALUE)
                    require("-129".toByteOrNull() == null && "128".toByteOrNull() == null)
                    require("-32768".toShort() == Short.MIN_VALUE && "32767".toShort() == Short.MAX_VALUE)
                    require("32768".toShortOrNull() == null && "-32769".toShortOrNull() == null)
                    require("-80000000".toInt(16) == Int.MIN_VALUE)
                    require("7fffffff".toInt(16) == Int.MAX_VALUE)
                    require("FFFFFFFFFFFFFFFF".toULong(16) == ULong.MAX_VALUE)
                    require("+101".toInt(2) == 5 && "Z".toInt(36) == 35)
                    require("+ff".toUInt(16) == 255u && "-0".toUIntOrNull() == null)
                    require("".toIntOrNull() == null && "+".toLongOrNull() == null)
                    require(" 1".toIntOrNull() == null && "1_0".toIntOrNull() == null)
                    require("0xff".toIntOrNull(16) == null && "2".toIntOrNull(2) == null)
                    invalid { "1".toIntOrNull(1) }
                    invalid { "".toULongOrNull(37) }
                    var malformed = false
                    try { "bad".toInt() } catch (failure: NumberFormatException) { malformed = true }
                    require(malformed)
                }
                fun main() {
                    checkCharSequences()
                    checkStringLoops()
                    checkBuilding()
                    checkSizing()
                    checkNumbers()
                    checkText("\t alpha::beta:: \n")
                    require("".isEmpty() && "".isBlank() && !"".isNotBlank())
                    require(" \t\r\n\u00a0\u1680\u2000\u200a\u2028\u2029\u202f\u205f\u3000".isBlank())
                    require(!'\u0085'.isWhitespace() && !'\u180e'.isWhitespace())
                    require(!'\u200b'.isWhitespace() && !'\ufeff'.isWhitespace())
                    require(" \t".trim().isEmpty())
                    require("abc".lastIndexOf("") == 2)
                    require("abc".lastIndexOf("", 99) == 3)
                    require("".lastIndexOf("") == -1 && "".lastIndexOf("", 0) == 0)
                    require("abc".substringBefore("").isEmpty())
                    require("abc".substringAfter("") == "abc")
                    require("abc".substringBeforeLast("") == "ab")
                    require("abc".substringAfterLast("") == "c")
                    val utf16 = "a\uD83D\uDE00a"
                    require(utf16.indexOf('\uDE00') == 2 && utf16.lastIndexOf('a') == 3)
                    require(utf16.lastIndexOf("\uD83D\uDE00") == 1)
                    checkParts("a,,b,".split(','), listOf("a", "", "b", ""))
                    checkParts("a,,b,".split(',', 1), listOf("a,,b,"))
                    checkParts("a,,b,".split(',', 2), listOf("a", ",b,"))
                    checkParts("a,,b,".split(',', 3), listOf("a", "", "b,"))
                    checkParts("a,,b,".split(',', 4), listOf("a", "", "b", ""))
                    checkParts("".split(','), listOf(""))
                    checkParts("plain".split("absent"), listOf("plain"))
                    checkParts("aaaaa".split("aa"), listOf("", "", "a"))
                    checkParts("a::b::".split("::", 2), listOf("a", "b::"))
                    checkParts("ab".split(""), listOf("", "a", "b", ""))
                    checkParts("ab".split("", 1), listOf("ab"))
                    checkParts("ab".split("", 2), listOf("", "ab"))
                    checkParts("ab".split("", 3), listOf("", "a", "b"))
                    checkParts("".split(""), listOf("", ""))
                    checkParts(utf16.split(""), listOf("", "a", "\uD83D", "\uDE00", "a", ""))
                    checkParts("a\r\nb\nc\r".lines(), listOf("a", "b", "c", ""))
                    checkParts("\r\n\n\r".lines(), listOf("", "", "", ""))
                    checkParts("".lines(), listOf(""))
                    checkParts("plain".lines(), listOf("plain"))
                    require("banana".replace('a', 'o') == "bonono")
                    require("banana".replace('a', 'a') == "banana")
                    require("banana".replace('x', 'o') == "banana")
                    require("aaaaa".replace("aa", "b") == "bba")
                    require("banana".replace("ana", "") == "bna")
                    require("ab".replace("", "-") == "-a-b-")
                    require("".replace("", "-") == "-")
                    require("ab".replace("", "") == "ab")
                    require("ab".replace("absent", "!") == "ab")
                    require(utf16.replace("a", "xy") == "xy\uD83D\uDE00xy")
                    require(utf16.replace("", "-") == "-a-\uD83D-\uDE00-a-")
                    require(utf16.replace('\uDE00', 'x') == "a\uD83Dxa")
                    val local = ArrayList<kotlin.String>()
                    local.add("one")
                    local.add("two")
                    checkParts(local, listOf("one", "two"))
                    val mutable = "a,b".split(',') as MutableList<kotlin.String>
                    mutable.add("c")
                    mutable[0] = "z"
                    checkParts(mutable, listOf("z", "b", "c"))
                    checkParts(" a , b ".split(',').map { it.trim() }, listOf("a", "b"))
                    val widened: List<Any> = "a,b".split(',')
                    require(widened[0] == "a" && widened.contains("b"))
                    val widenedIterator = widened.iterator()
                    require(widenedIterator.next() == "a" && widenedIterator.next() == "b")
                    val nullableView: List<kotlin.String?> = "a,b".split(',')
                    require(nullableView[1] == "b" && !nullableView.contains(null))
                    val ints = ArrayList<Int>()
                    ints.add(42)
                    require(ints[0] == 42)
                    val words = ArrayList<Word>()
                    words.add(Word("local variant"))
                    require(words[0].value == "local variant")
                    val namedLikeBuiltin = ArrayList<String>()
                    namedLikeBuiltin.add(String("guest class"))
                    require(namedLikeBuiltin[0].value == "guest class")
                    val rootNamedLikeBuiltin = ArrayList<RootString>()
                    rootNamedLikeBuiltin.add(RootString("root guest class"))
                    require(rootNamedLikeBuiltin[0].value == "root guest class")
                    println("text stdlib ok")
                }
                """.trimIndent()
            val customIterator =
                """
                package custom
                operator fun kotlin.String.iterator(): kotlin.collections.CharIterator {
                    val replacement: CharSequence = "x"
                    return replacement.iterator()
                }
                fun checkIterator() {
                    var sum = 0
                    for (c in "abc") sum += c.code
                    require(sum == 'x'.code)
                }
                """.trimIndent()
            val sources =
                request(
                    "project/RootString.kt" to "class String(val value: kotlin.String)",
                    "project/StringIterator.kt" to customIterator,
                    "project/main.kt" to source,
                )
            val result = adapter.compile(sources)
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val repeated = adapter.compile(sources)
            assertContentEquals(bytes, assertNotNull(repeated.artifact, repeated.diagnostics.joinToString()).toByteArray())
            val parsed = ArtifactReader.read(bytes)
            assertEquals(AbiVersion(1u, 18u), parsed.minimumRuntimeAbi)
            for (name in listOf("kotlin.collections.ArrayList<String>", "kotlin.collections.List<String>")) {
                assertEquals(
                    1,
                    parsed.modules.sumOf { module ->
                        module.types.count { module.strings[it.name.value.toInt()].toString() == name }
                    },
                    "precompiled specialization must retain a single nominal owner: $name",
                )
            }
            assertTrue(
                parsed.modules.single { it.kind == ModuleKind.APPLICATION }.let { module ->
                    listOf(
                        "kotlin.collections.ArrayList<example.Word>",
                        "kotlin.collections.ArrayList<example.String>",
                        "kotlin.collections.ArrayList<<root>.String>",
                    ).all { name ->
                        module.types.any { module.strings[it.name.value.toInt()].toString() == name }
                    }
                },
                "a variant absent from libraries must remain locally specialized",
            )
            System.getProperty("compukter.vm.textStdlibArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
            val failureSource =
                """
                fun main(args: Array<String>) {
                    val mode = args[0]
                    if (mode == "negative-char-limit") { "abc".split(',', -1); return }
                    if (mode == "negative-string-limit") { "abc".split("", -1); return }
                    val size = if (mode == "overflow") 50000 else if (mode == "split-quota") 10000 else 1000
                    val chars = CharArray(size)
                    var index = 0
                    while (index < size) { chars[index] = 'a'; index += 1 }
                    val text = String(chars, 0, chars.size)
                    if (mode == "split-quota") {
                        val parts = text.split("")
                        require(parts.size == size + 2)
                        return
                    }
                    val result = text.replace("a", text)
                    require(result.length == 1000000)
                }
                """.trimIndent()
            val failures = adapter.compile(request(failureSource))
            val failureBytes = assertNotNull(failures.artifact, failures.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.textStdlibArtifact")?.let { output ->
                Path.of("$output.failure.cpkt").writeBytes(failureBytes)
            }
        }

    @Test
    fun `runCatching does not guarantee assignment after a throwing callback`() =
        withAdapter { adapter ->
            val source = "fun main() { val x: Int; runCatching { check(false); x = 1 }; println(x) }"
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.code == "UNINITIALIZED_VARIABLE" }, result.diagnostics.toString())
        }

    @Test
    fun `stdlib scope functions execute with inline receiver and nullable semantics`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*

                class Box(var value: Int)
                fun early(): Int { 3.let { return it + 4 }; return -1 }
                fun earlyReceiver(): Int { Box(9).run { return value }; return -1 }
                fun earlyBlock(): Int { run { return 11 }; return -1 }
                fun earlyEach(): Int { listOf(1, 4, 6).forEach { if (it == 4) return it }; return -1 }
                fun earlyIndexed(): Int {
                    listOf(3, 5, 7).forEachIndexed { index, value -> if (value == 7) return index }
                    return -1
                }
                fun earlyRepeat(): Int { repeat(5) { if (it == 2) return it }; return -1 }
                fun <T> capture(block: () -> T): Result<T> =
                    try { Result.success(block()) } catch (e: Throwable) { Result.failure<T>(e) }

                fun exerciseResultViews() {
                    val nullResult = runCatching { null }
                    val nullable: Result<String?> = nullResult
                    check(nullable.isSuccess && nullable.getOrThrow() == null)
                    val narrow = Result.success(42)
                    val wide: Result<Number> = narrow
                    val any: Result<Any?> = wide
                    check(wide.getOrThrow().toInt() == 42)
                    check(any.getOrNull() == 42)
                    check(any === narrow)
                    check(narrow == Result.success(42))
                    check(any == Result.success<Any?>(42))
                    check(narrow.hashCode() == Result.success<Any?>(42).hashCode())
                    check(narrow != Result.success(41))
                    val none = Result.success<String?>(null)
                    check(none == Result.success<String?>(null))
                    check(none.hashCode() == 0)
                    val error = IllegalStateException("failed")
                    val failed: Result<Int> = Result.failure(error)
                    check(failed.hashCode() == Result.failure<Any>(error).hashCode())
                    check(failed == Result.failure<Int>(error))
                    check(failed != Result.failure<Int>(IllegalStateException("failed")))
                    check(Result.success<Any>(error) != Result.failure<Any>(error))
                    val failure = runCatching { error("fail") }
                    val widenedFailure: Result<String> = failure
                    check(widenedFailure.exceptionOrNull() === failure.exceptionOrNull())
                    check(widenedFailure.getOrNull() == null)
                    val results = HashSet<Result<Any?>>()
                    check(results.add(narrow))
                    check(!results.add(Result.success<Any?>(42)))
                }

                fun exerciseResults() {
                    val number: kotlin.Result<Int> = runCatching { 42 }
                    require(number.getOrThrow() == 42)
                    require(number.exceptionOrNull() == null)
                    require("abc".runCatching { length }.getOrNull() == 3)
                    val empty: Result<String?> = runCatching { null }
                    require(empty.isSuccess && empty.getOrDefault("fallback") == null)
                    var calls = 0
                    val unit = capture { calls += 1 }
                    unit.onSuccess { require(calls == 1) }.onFailure { error("unexpected failure") }
                    require(unit.isSuccess && calls == 1)
                    unit.getOrThrow()
                    runCatching { calls += 1 }.getOrThrow()
                    require(calls == 2)
                    val failure = runCatching { error("boom") }
                    require(failure.isFailure && failure.exceptionOrNull()?.message == "boom")
                    require(failure.getOrElse { 3 } == 3)
                    val cause = IllegalStateException("failure")
                    val failed = Result.failure<Int>(cause)
                    require(failed.getOrNull() == null)
                    require(failed.getOrElse { 7 } == 7)
                    require(failed.fold({ it }, { 9 }) == 9)
                    require(number.map { it + 1 }.getOrThrow() == 43)
                    require(failed.map { it + 1 }.exceptionOrNull() === cause)
                    require(number.mapCatching { error("bad") }.isFailure)
                    require(failed.recover { 5 }.getOrThrow() == 5)
                    require(failed.recoverCatching { error("again") }.exceptionOrNull()?.message == "again")
                    failed.onSuccess { error("unexpected success") }.onFailure { require(it === cause) }
                    number.onSuccess { calls += it }.onFailure { error("unexpected failure") }
                    require(calls == 44)
                    try { failed.getOrThrow(); error("expected failure") }
                    catch (e: IllegalStateException) { require(e === cause) }
                }

                fun main() {
                    exerciseResults()
                    exerciseResultViews()
                    var calls = 0
                    val box = Box(1).apply { value = 2 }.also { it.value += 3 }
                    require(box.value == 5)
                    require(box.run { value + 1 } == 6)
                    require(run { 4 + 5 } == 9)
                    require(with(box) { value + 2 } == 7)
                    require(box.let { it.value } == 5)
                    require(box.takeIf { it.value == 5 } === box)
                    require(box.takeUnless { it.value == 5 } == null)
                    require(box.takeIf { calls += 1; false } == null)
                    require(box.takeUnless { calls += 1; false } === box)
                    require(calls == 2)
                    require(8.takeIf { it > 5 } == 8)
                    require(8.takeUnless { it > 5 } == null)
                    require(8.let { "v" + it } == "v8")
                    val nullable: String? = null
                    require(nullable.let { it == null })
                    require(nullable.run { this == null })
                    require(nullable.takeIf { it == null } == null)
                    val text: String? = "abc"
                    require(text?.let { it.length } == 3)
                    require(early() == 7)
                    require(earlyReceiver() == 9)
                    require(earlyBlock() == 11)
                    var order = 0
                    val values: Iterable<Int> = listOf(1, 2, 3)
                    values.forEach { order = order * 10 + it }
                    emptyList<Int>().forEach { order = -1 }
                    require(order == 123)
                    var indexed = 0
                    listOf(4, 5).forEachIndexed { index, value -> indexed += index * 10 + value }
                    emptyList<Int>().forEachIndexed { _, _ -> indexed = -1 }
                    require(indexed == 19)
                    val references = listOf(box, box)
                    references.forEachIndexed { index, value -> require(index < 2 && value === box) }
                    var repeated = 0
                    repeat(3) { repeated = repeated * 10 + it }
                    repeat(0) { repeated = -1 }
                    repeat(-2) { repeated = -1 }
                    require(repeated == 12)
                    require(earlyEach() == 4)
                    require(earlyIndexed() == 2)
                    require(earlyRepeat() == 2)
                    println("scope ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.scopeArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `source generic inline callbacks eliminate closures through production worker`() =
        withAdapter { adapter ->
            val source =
                """
                inline fun <T, R> transform(value: T, block: (T) -> R): R = block(value)
                fun early(): Int = transform(3) { return 7 }
                fun main() { val result = transform(3) { it + 2 }; val returned = early() }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            assertTrue(
                ArtifactReader
                    .read(bytes)
                    .modules
                    .flatMap { it.blocks }
                    .flatMap { it.instructions }
                    .none { it is Instruction.NewObject },
            )
        }

    @Test
    fun `source inline expansion work limit is a located target diagnostic`() =
        withAdapter { adapter ->
            val source =
                buildString {
                    append("inline fun f0(): Int = 1\n")
                    for (i in 1..20) append("inline fun f$i(): Int = f${i - 1}() + f${i - 1}()\n")
                    append("fun main() { val value = f20() }")
                }
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            val diagnostic = result.diagnostics.single { it.code == "UNSUPPORTED_IR" }
            assertEquals(DiagnosticCategory.TARGET, diagnostic.category)
            assertNotNull(diagnostic.path)
            assertNotNull(diagnostic.startUtf16)
            assertTrue(diagnostic.message.contains("work limit"), diagnostic.toString())
        }

    @Test
    fun `same-named guest calls preserve their resolved targets for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                fun plus(left: Int, right: Int): Int = left * 10 + right
                fun get(value: String, index: Int): Char = 'Z'
                fun equals(left: String, right: String): Boolean = false
                fun less(left: Int, right: Int): Boolean = false
                fun iterator(value: Int): Int = value + 20
                fun next(value: Int): Int = value + 30

                fun main() {
                    println(plus(2, 3))
                    println(get("a", 0))
                    println(equals("a", "a"))
                    println(less(1, 2))
                    println(iterator(4))
                    println(next(5))
                    println(2 + 3)
                    println("a"[0])
                    println("a" == "a")
                    println(1 < 2)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()

            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
            System.getProperty("compukter.vm.namedCallsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `user less function with compareTo argument lowers to a local call`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        fun less(value: Int, limit: Int): Boolean {
                            println(value)
                            return false
                        }

                        fun main() {
                            println(less(1.compareTo(2), 0))
                        }
                        """.trimIndent(),
                    ),
                )
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray())
            val application = artifact.modules.single { it.kind == ModuleKind.APPLICATION }
            val lessId =
                application.functions
                    .withIndex()
                    .single { (_, function) ->
                        application.strings[function.name.value.toInt()].toString() == "less"
                    }.index

            assertTrue(
                application.blocks.flatMap(Block::instructions).any { instruction ->
                    instruction is Instruction.Call && instruction.function == FunctionRef.Local(FunctionId.of(lessId.toUInt()))
                },
            )
        }

    @Test
    fun `nullable callable declarations discover signatures without callable expressions`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "fun main() { var operation: (() -> Unit)? = null; operation = null }",
                    "fun main() { val operation: ((Long) -> Double)? = null }",
                    "fun main() { val operation: (() -> (() -> Int)?)? = null }",
                    "class Holder(val callback: (() -> Int)? = null)\nfun main() { Holder() }",
                )
            for (source in sources) {
                val result = adapter.compile(request(source))
                ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            }
        }

    @Test
    fun `nullable Unit callback results are ordinary nullable references`() =
        withAdapter { adapter ->
            val source =
                """
                fun main() {
                    var call: (() -> Unit)? = null
                    val absent: Unit? = call?.invoke()
                    call = { }
                    val present: Unit? = call?.invoke()
                    check(absent == null && present != null)
                    fun absentUnit(): Unit? = null
                    val nullableResult: (() -> Unit?)? = ::absentUnit
                    check(nullableResult?.invoke() == null)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
        }

    @Test
    fun `nullable and nonnull callbacks share concrete interface identity`() =
        withAdapter { adapter ->
            val source =
                """
                fun required(call: () -> Int): Int = call()
                fun optional(call: (() -> Int)?): Int = call?.invoke() ?: -1
                fun main() { val call: () -> Int = { 3 }; required(call); optional(call); optional(null) }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
            val parameterTypes =
                artifact.modules
                    .flatMap { it.types }
                    .filterIsInstance<NominalType.Function>()
                    .filter { it.result == ValueType.I32 }
                    .mapNotNull { it.parameters.singleOrNull() as? ValueType.Ref }
            assertTrue(
                parameterTypes.any { nullable ->
                    nullable.nullable && parameterTypes.any { !it.nullable && it.type == nullable.type }
                },
            )
        }

    @Test
    fun `nullable function signature variance remains a target diagnostic`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "fun main() { val narrow: (() -> Int)? = { 3 }; val wide: (() -> Any)? = narrow }",
                    "fun main() { val broad: ((Any) -> Int)? = { 3 }; val narrow: ((String) -> Int)? = broad }",
                )
            for (source in sources) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact)
                assertTrue(
                    result.diagnostics.any { it.code == "UNSUPPORTED_IR" && "function-value variance" in it.message },
                    result.diagnostics.toString(),
                )
            }
        }

    @Test
    fun `nullable references lower null comparisons Elvis and reference safe calls`() =
        withAdapter { adapter ->
            val source =
                """
                class Node(val name: String?) {
                    fun read(): String? {
                        println("read")
                        return name
                    }
                }
                class Box<T>(val value: T)

                val global: String? = null
                val globalPresent: String? = "global-present"

                fun choose(node: Node?): String? = node?.read()
                fun empty(): String? = null
                fun prefix(text: String?): String? = text?.substring(0, 2)
                fun unbox(box: Box<String>?): String? = box?.value
                fun fresh(): Node? {
                    println("fresh")
                    return Node("fresh-value")
                }
                fun missingNode(): Node? {
                    println("missing-node")
                    return null
                }

                fun fallback(): String {
                    println("fallback")
                    return "missing"
                }

                fun main() {
                    val absent: Node? = null
                    val present: Node? = Node("ready")
                    println(absent == null)
                    println(present != null)
                    println(choose(absent) ?: fallback())
                    println(choose(present) ?: fallback())
                    println(choose(Node(null)) ?: fallback())
                    val first: String? = "same"
                    val second: String? = "sa" + "me"
                    println(first == second)
                    println(global ?: "global")
                    println(globalPresent ?: "global")
                    println(global == null)
                    println(global != globalPresent)
                    println(empty() ?: "empty")
                    var changing: String? = null
                    changing = "later"
                    println(changing ?: "absent")
                    changing = null
                    println(changing ?: "again")
                    println(prefix(null) ?: "none")
                    println(prefix("ready") ?: "none")
                    println(unbox(null) ?: "none")
                    println(unbox(Box("boxed")) ?: "none")
                    println(fresh()?.read() ?: fallback())
                    println(missingNode()?.read() ?: fallback())
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            val instructions = artifact.modules.flatMap { module -> module.blocks.flatMap(Block::instructions) }

            assertTrue(instructions.any { it is Instruction.Null })
            assertTrue(instructions.any { it is Instruction.RefEqual || it is Instruction.RefNotEqual })
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
            System.getProperty("compukter.vm.nullableReferenceArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `async results preserve typed values captures and repeated task failures`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.concurrent.async
                import compukter.concurrent.awaitAll

                class Box(val value: Int)
                fun sum(vararg values: Int): Int {
                    var total = 0
                    for (value in values) total += value
                    return total
                }
                fun <T> last(vararg values: T): T = values[values.size - 1]
                fun main() {
                    check(sum() == 0 && sum(1, 2, 3) == 6)
                    check(last("first", "last") == "last")
                    var count = 0
                    val first = async { count++; 21 }
                    val second = async { count++; 34 }
                    check(awaitAll(first, second) == listOf(21, 34))
                    check(count == 2 && first.await() == 21 && count == 2)
                    val missing = async<String?> { null }
                    check(missing.await() == null && missing.await() == null)
                    val unit = async<Unit> { count++ }
                    unit.await()
                    check(count == 3)
                    val original = Box(7)
                    val boxed = async { original }
                    check(boxed.await() === original && boxed.await() === original)
                    check(awaitAll(listOf(async { 4 }, async { 5 })) == listOf(4, 5))
                    check(awaitAll<Int>() == emptyList<Int>())
                    val failure = IllegalStateException("retained")
                    val failed = async<Int> { throw failure }
                    val healthy = async { 99 }
                    repeat(2) {
                        try { failed.await(); error("failure was lost") }
                        catch (caught: IllegalStateException) { check(caught === failure) }
                    }
                    try { awaitAll(failed, healthy); error("failure was lost") }
                    catch (caught: IllegalStateException) { check(caught === failure) }
                    check(healthy.await() == 99)
                    println("async ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertTrue(result.diagnostics.none { it.severity == DiagnosticSeverity.ERROR }, result.diagnostics.toString())
            System.getProperty("compukter.vm.asyncArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `primitive Number and Comparable views preserve conversions dispatch and covariance`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/primitive-supertypes.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.primitiveSupertypesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Comparable source arguments and Number membership remain checked`() =
        withAdapter { adapter ->
            for (source in listOf(
                "fun main() { val value: Comparable<Int> = 1; value.compareTo(\"bad\") }",
                "fun main() { val value: Comparable<*> = 1; value.compareTo(2) }",
                "fun main() { val value: Number = 1u }",
            )) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact, source)
                assertTrue(result.diagnostics.any { it.severity == DiagnosticSeverity.ERROR }, source)
            }
        }

    @Test
    fun `command descriptions capture values and batch results remain positional`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.commands.*
                fun main() {
                    check(batch<Unit>(emptyList()).isEmpty())
                    val bytes = byteArrayOf(1, 2)
                    val first = Command.unit("fixture.Binding.write", listOf(CommandArgument.int(7), CommandArgument.double(0.4), CommandArgument.bytes(bytes)))
                    bytes[0] = 99
                    val second = Command.unit("fixture.Binding.missing", emptyList())
                    val commands = listOf(first, second)
                    val results = batch(commands)
                    check(results.size == 2 && results[0].isSuccess && results[1].isFailure)
                    results[0].getOrThrow()
                    val failure = results[1].exceptionOrNull()
                    check(failure != null && failure.kind == CommandFailureKind.UNAVAILABLE)
                    repeat(2) {
                        try { results[1].getOrThrow(); error("failure lost") }
                        catch (caught: CommandException) { check(caught === failure) }
                    }
                    val repeated = batch(commands)
                    check(repeated[0].isSuccess && repeated[1].exceptionOrNull() !== failure)
                    val tooMany = ArrayList<Command<Unit>>()
                    repeat(33) { tooMany.add(first) }
                    try { batch(tooMany); error("oversize list was submitted") }
                    catch (expected: IllegalArgumentException) {}
                    println("commands ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.commandsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `task tick sleep lowers to one asynchronous timer request`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.concurrent.Tasks

                fun main() {
                    Tasks.sleepTicks(12)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            val module = artifact.modules.first()
            val timer =
                artifact.capabilities.single { capability ->
                    module.strings[capability.namespace.value.toInt()].toString() == "compukter" &&
                        module.strings[capability.name.value.toInt()].toString() == "timer"
                }

            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
            assertEquals(AbiVersion(1u, 0u), timer.abi)
            assertEquals(1u, timer.operationCount)
            assertEquals(1, allOpcodes(bytes).count { it == 0xe9 })
            System.getProperty("compukter.vm.timerArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Long arithmetic conversions comparisons and text lower for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                val base = 3_000_000_000L

                fun calculate(value: Int): Long {
                    val arithmetic = ((((value + base) + 0L) - 1L) * 2L / 3) % 7L
                    val bits = (((arithmetic or 8L) xor 1L) and 15L) shl 2
                    return ((bits shr 1) ushr 1).inv().inv()
                }

                fun leftOperand(): Int {
                    println("left")
                    return Int.MAX_VALUE
                }

                fun rightOperand(): Long {
                    println("right")
                    return Long.MAX_VALUE
                }

                fun main() {
                    val result = calculate(5)
                    val ordered = 5 < base && base > 5 && result >= 8L
                    println(result)
                    println("value=" + result)
                    println("${'$'}{-result}:${'$'}ordered:${'$'}{Long.MIN_VALUE}:${'$'}{Long.MAX_VALUE}:${'$'}{result.toInt()}:${'$'}{7.toLong()}")
                    println(Int.MIN_VALUE.compareTo(Int.MAX_VALUE))
                    println(Int.MAX_VALUE.compareTo(Int.MIN_VALUE))
                    println(7.compareTo(7))
                    println(Long.MIN_VALUE.compareTo(Long.MAX_VALUE))
                    println(Long.MAX_VALUE.compareTo(Long.MIN_VALUE))
                    println(7L.compareTo(7L))
                    println(Int.MAX_VALUE.compareTo(Long.MAX_VALUE))
                    println(Long.MIN_VALUE.compareTo(Int.MIN_VALUE))
                    println(7L.compareTo(7))
                    println(leftOperand().compareTo(rightOperand()))
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            val instructions = artifact.modules.flatMap { module -> module.blocks.flatMap(Block::instructions) }

            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            // Integer arithmetic and stdoutInt retain the arithmetic exception factory.
            assertEquals(AbiVersion(1u, 18u), artifact.minimumRuntimeAbi)
            assertTrue(instructions.any { it is Instruction.Add && it.type == ScalarValueType.I64 })
            assertTrue(instructions.any { it is Instruction.Subtract && it.type == ScalarValueType.I64 })
            assertTrue(instructions.any { it is Instruction.Multiply && it.type == ScalarValueType.I64 })
            assertTrue(instructions.any { it is Instruction.Divide && it.type == ScalarValueType.I64 })
            assertTrue(instructions.any { it is Instruction.Remainder && it.type == ScalarValueType.I64 })
            assertTrue(instructions.any { it is Instruction.BitAnd && it.type == ScalarValueType.I64 })
            assertTrue(instructions.any { it is Instruction.ShiftRight && it.type == ScalarValueType.I64 })
            assertTrue(instructions.any { it is Instruction.StringValueOf && it.type == StringValueType.I64 })
            assertTrue(instructions.any { it is Instruction.Convert })
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())

            val numericOnly =
                adapter.compile(
                    request("fun main() { val value = 7.toLong() + 3_000_000_000L; value > 0L }"),
                )
            val numericArtifact =
                ArtifactReader.read(
                    assertNotNull(numericOnly.artifact, numericOnly.diagnostics.joinToString()).toByteArray(),
                )
            assertEquals(AbiVersion(1u, 0u), numericArtifact.minimumRuntimeAbi)

            val consoleOnly = adapter.compile(request("fun main() { println(7L) }"))
            val consoleArtifact =
                ArtifactReader.read(
                    assertNotNull(consoleOnly.artifact, consoleOnly.diagnostics.joinToString()).toByteArray(),
                )
            assertEquals(AbiVersion(1u, 18u), consoleArtifact.minimumRuntimeAbi)

            System.getProperty("compukter.vm.longArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Float arithmetic conversions comparisons and text lower for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                val base = 1.5F

                fun calculate(value: Int): Float {
                    val arithmetic = ((((value + base) - 0.5F) * 2L) / 3) % 7.0F
                    return -arithmetic
                }

                fun floatOperand(): Float {
                    println("float-left")
                    return -0.0F
                }

                fun integerOperand(): Int {
                    println("int-right")
                    return 0
                }

                fun main() {
                    val result = calculate(5)
                    val ordered = 1 < base && base < 2L && result <= -4.0F
                    println(result)
                    println("value=" + result)
                    println("${'$'}ordered:${'$'}{3.toFloat()}:${'$'}{4L.toFloat()}:${'$'}{3.9F.toInt()}:${'$'}{(-3.9F).toLong()}")
                    println("${'$'}{Float.MIN_VALUE}:${'$'}{Float.MAX_VALUE}:${'$'}{Float.POSITIVE_INFINITY}:${'$'}{Float.NEGATIVE_INFINITY}:${'$'}{Float.NaN}:${'$'}{-0.0F}")
                    println(Float.NaN.compareTo(Float.NaN))
                    println(Float.NaN.compareTo(Float.POSITIVE_INFINITY))
                    println(Float.NEGATIVE_INFINITY.compareTo(Float.NaN))
                    println((-0.0F).compareTo(0.0F))
                    println(0.0F.compareTo(-0.0F))
                    println(0.0F.compareTo(0.0F))
                    println(1.5F.compareTo(2))
                    println(2.compareTo(1.5F))
                    println(2L.compareTo(2.0F))
                    println(Float.NaN.compareTo(1L))
                    println(1L.compareTo(Float.NaN))
                    println(0.compareTo(-0.0F))
                    println((-0.0F).compareTo(0L))
                    println(floatOperand().compareTo(integerOperand()))
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            val instructions = artifact.modules.flatMap { module -> module.blocks.flatMap(Block::instructions) }

            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            // Floating division itself is nonthrowing; stdoutInt uses integer division.
            assertEquals(AbiVersion(1u, 18u), artifact.minimumRuntimeAbi)
            assertTrue(instructions.any { it is Instruction.Add && it.type == ScalarValueType.F32 })
            assertTrue(instructions.any { it is Instruction.Subtract && it.type == ScalarValueType.F32 })
            assertTrue(instructions.any { it is Instruction.Multiply && it.type == ScalarValueType.F32 })
            assertTrue(instructions.any { it is Instruction.Divide && it.type == ScalarValueType.F32 })
            assertTrue(instructions.any { it is Instruction.Remainder && it.type == ScalarValueType.F32 })
            assertTrue(instructions.any { it is Instruction.StringValueOf && it.type == StringValueType.F32 })
            assertTrue(instructions.any { it is Instruction.Convert })
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())

            val numericOnly = adapter.compile(request("fun main() { val value = 1.toFloat() + 2L; value > 0.0F }"))
            val numericArtifact =
                ArtifactReader.read(
                    assertNotNull(numericOnly.artifact, numericOnly.diagnostics.joinToString()).toByteArray(),
                )
            assertEquals(AbiVersion(1u, 0u), numericArtifact.minimumRuntimeAbi)

            val consoleOnly = adapter.compile(request("fun main() { println(1.5F) }"))
            val consoleArtifact =
                ArtifactReader.read(
                    assertNotNull(consoleOnly.artifact, consoleOnly.diagnostics.joinToString()).toByteArray(),
                )
            assertEquals(AbiVersion(1u, 18u), consoleArtifact.minimumRuntimeAbi)

            System.getProperty("compukter.vm.floatArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Double arithmetic conversions comparisons boxing and text lower for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                val base = 1.5
                data class Sample(val value: Double)
                fun <T> identity(value: T): T = value
                fun left(): Double { println("left"); return -0.0 }
                fun right(): Float { println("right"); return 0.0F }
                fun main() {
                    val value = -((((5 + base) - 0.5F) * 2L) / 3) % 7.0
                    println(value)
                    println("value=" + value)
                    println(16777217.0 - 16777216.0)
                    println("${'$'}{3.toDouble()}:${'$'}{4L.toDouble()}:${'$'}{1.5F.toDouble()}:${'$'}{3.9.toInt()}:${'$'}{(-3.9).toLong()}:${'$'}{1.5.toFloat()}")
                    println("${'$'}{Double.MIN_VALUE}:${'$'}{Double.MAX_VALUE}:${'$'}{Double.POSITIVE_INFINITY}:${'$'}{Double.NEGATIVE_INFINITY}:${'$'}{Double.NaN}:${'$'}{-0.0}")
                    println("${'$'}{Double.NaN.compareTo(Double.NaN)}:${'$'}{Double.NaN.compareTo(Double.POSITIVE_INFINITY)}:${'$'}{Double.NEGATIVE_INFINITY.compareTo(Double.NaN)}")
                    println("${'$'}{(-0.0).compareTo(0.0)}:${'$'}{0.0.compareTo(-0.0)}:${'$'}{1.5.compareTo(2)}:${'$'}{2L.compareTo(1.5)}:${'$'}{1.5F.compareTo(1.5)}")
                    println(left().compareTo(right()))
                    val nan = Double.NaN
                    println("${'$'}{nan == nan}:${'$'}{-0.0 == 0.0}:${'$'}{nan < 0.0}:${'$'}{nan >= 0.0}")
                    val boxedNaN: Any = nan
                    val otherNaN: Any = Double.NaN
                    val negativeZero: Any = -0.0
                    val positiveZero: Any = 0.0
                    println("${'$'}{boxedNaN == otherNaN}:${'$'}{negativeZero == positiveZero}:${'$'}{boxedNaN}:${'$'}{negativeZero}")
                    println("${'$'}{Sample(nan) == Sample(nan)}:${'$'}{Sample(-0.0) == Sample(0.0)}:${'$'}{Sample(1.5) == Sample(1.5)}")
                    // Both finite values fold to the same 32-bit Double hash.
                    val collision = 1.0000009536743166
                    val a: Any = 1.0
                    val b: Any = collision
                    println("${'$'}{a.hashCode() == b.hashCode()}:${'$'}{a == b}:${'$'}{Sample(1.0) == Sample(collision)}")
                    val nullable: Double? = identity(1.5)
                    val absent: Double? = null
                    println("${'$'}{(nullable ?: 0.0) + 0.5}:${'$'}{absent ?: 2.5}:${'$'}{identity(3.5)}:${'$'}{(a as Double)}")
                    println("${'$'}{nan.hashCode()}:${'$'}{(-0.0).hashCode()}:${'$'}{1.5.hashCode()}")
                    println("${'$'}{Double.NaN.toInt()}:${'$'}{Double.POSITIVE_INFINITY.toLong()}:${'$'}{Double.NEGATIVE_INFINITY.toInt()}")
                    val typed = listOf(1.5, 2.5)
                    val widened: List<Any> = typed
                    val nullableValues: List<Double?> = listOf(null, 3.5)
                    val array: Array<Double?> = arrayOf(null, 4.5)
                    println("${'$'}{typed[0] + typed[1]}:${'$'}{widened[1]}:${'$'}{nullableValues[0]}:${'$'}{array[1]}")
                    val nullableNaN: Double? = nan
                    println("${'$'}{nullableNaN == nan}:${'$'}{absent == null}:${'$'}{absent.hashCode()}:${'$'}{nullableNaN.hashCode()}")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            val artifact = ArtifactReader.read(bytes)
            assertEquals(AbiVersion(1u, 18u), artifact.minimumRuntimeAbi)
            val instructions = artifact.modules.flatMap { it.blocks.flatMap(Block::instructions) }
            assertTrue(instructions.any { it is Instruction.Add && it.type == ScalarValueType.F64 })
            assertTrue(instructions.any { it is Instruction.StringValueOf && it.type == StringValueType.F64 })
            val numericOnly = adapter.compile(request("fun sum(value: Double): Double = value + 1L; fun main() { sum(1.5) > 0.0 }"))
            val numericArtifact =
                ArtifactReader.read(
                    assertNotNull(numericOnly.artifact, numericOnly.diagnostics.joinToString()).toByteArray(),
                )
            assertEquals(AbiVersion(1u, 0u), numericArtifact.minimumRuntimeAbi)
            System.getProperty("compukter.vm.doubleArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `DoubleArray storage copying iteration and failures lower for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                data class Measurement(val values: DoubleArray)
                class Source {
                    var reads = 0
                    fun values(): DoubleArray { reads += 1; return doubleArrayOf(1.5, 2.5, 3.5) }
                    fun next(): Double { reads += 1; return reads.toDouble() }
                }
                fun main() {
                    val source = Source()
                    val values = DoubleArray(3)
                    println("${'$'}{values.size}:${'$'}{values[0]}:${'$'}{values[2]}")
                    values[0] = 16777217.0
                    values[1] = -0.0
                    values[2] = Double.NaN
                    println("${'$'}{values[0] - 16777216.0}:${'$'}{values[1]}:${'$'}{values[2]}")
                    var total = 0.0
                    for (value in source.values()) { total += value }
                    println("${'$'}{source.reads}:${'$'}total")
                    val factorySource = Source()
                    val ordered = doubleArrayOf(factorySource.next(), factorySource.next())
                    println("${'$'}{factorySource.reads}:${'$'}{ordered[0]}:${'$'}{ordered[1]}")
                    var selected = 0.0
                    for (value in doubleArrayOf(1.0, 2.0, 3.0, 4.0)) {
                        if (value == 2.0) continue
                        if (value == 4.0) break
                        selected += value
                    }
                    println(selected)
                    var emptyIterations = 0
                    for (value in doubleArrayOf()) { emptyIterations += 1 }
                    println(emptyIterations)
                    val original = doubleArrayOf(1.0, 2.0, 3.0)
                    val copy = original.copyOf(5)
                    original[0] = 9.0
                    println("${'$'}{copy.size}:${'$'}{copy[0]}:${'$'}{copy[4]}")
                    copy.copyInto(copy, 1, 0, 4)
                    println("${'$'}{copy[0]}:${'$'}{copy[1]}:${'$'}{copy[2]}:${'$'}{copy[3]}:${'$'}{copy[4]}")
                    val same = original.copyOf()
                    println("${'$'}{same[0]}:${'$'}{same.size}:${'$'}{same == original}:${'$'}{original == original}")
                    val shortened = original.copyOf(2)
                    val destination = DoubleArray(4)
                    original.copyInto(destination)
                    println("${'$'}{shortened.size}:${'$'}{shortened[1]}:${'$'}{destination[0]}:${'$'}{destination[2]}:${'$'}{destination[3]}")
                    println(Measurement(doubleArrayOf(1.5, -0.0, Double.NaN)).hashCode())
                    try { DoubleArray(-1) } catch (failure: NegativeArraySizeException) { println("negative") }
                    try { original.copyOf(-1) } catch (failure: NegativeArraySizeException) { println("negative-resize") }
                    try { values[3] } catch (failure: IndexOutOfBoundsException) { println("read-bounds") }
                    try { values[-1] = 2.0 } catch (failure: IndexOutOfBoundsException) { println("write-bounds") }
                    try { copy.copyInto(copy, 4, 0, 3) } catch (failure: IndexOutOfBoundsException) { println("copy-bounds") }
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            assertEquals(AbiVersion(1u, 18u), artifact.minimumRuntimeAbi)
            System.getProperty("compukter.vm.doubleArrayArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `String compareTo and ordering operators lower UTF-16 order for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                fun leftOperand(): String {
                    println("left")
                    return "abc"
                }

                fun rightOperand(): String {
                    println("right")
                    return "abd"
                }

                fun main() {
                    println("".compareTo(""))
                    println("".compareTo("a"))
                    println("ab".compareTo("abcd"))
                    println("abcd".compareTo("ab"))
                    println("c".compareTo("a"))
                    println("abc".compareTo("abc"))
                    println("😀".compareTo("😁"))
                    println("😀".compareTo("🀄"))
                    println(leftOperand().compareTo(rightOperand()))
                    println("a" < "b")
                    println("a" <= "a")
                    println("b" <= "a")
                    println("a" > "b")
                    println("b" >= "b")
                    println("a" >= "b")
                    println("ab" < "abc")
                    println("abc" > "ab")
                    println("😀" < "😁")
                    println("😀" > "🀄")
                    println(leftOperand() < rightOperand())
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            val instructions = artifact.modules.flatMap { module -> module.blocks.flatMap(Block::instructions) }

            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            assertTrue(instructions.any { it is Instruction.StringLength })
            assertTrue(instructions.any { it is Instruction.StringGet })
            assertTrue(instructions.any { it is Instruction.Convert })
            val operatorsOnly = adapter.compile(request("fun main() { println(\"a\" < \"b\") }"))
            assertNotNull(operatorsOnly.artifact, operatorsOnly.diagnostics.joinToString())
            System.getProperty("compukter.vm.stringCompareArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Char and Boolean compareTo preserve scalar ordering for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                fun charLeft(): Char {
                    println("char-left")
                    return 'A'
                }

                fun charRight(): Char {
                    println("char-right")
                    return 'C'
                }

                fun booleanLeft(): Boolean {
                    println("boolean-left")
                    return false
                }

                fun booleanRight(): Boolean {
                    println("boolean-right")
                    return true
                }

                fun main() {
                    println('A'.compareTo('C'))
                    println('C'.compareTo('A'))
                    println('A'.compareTo('A'))
                    println(65535.toChar().compareTo(0.toChar()))
                    println(0.toChar().compareTo(65535.toChar()))
                    println(charLeft().compareTo(charRight()))
                    println('A' < 'C')
                    println(false.compareTo(false))
                    println(false.compareTo(true))
                    println(true.compareTo(false))
                    println(true.compareTo(true))
                    println(booleanLeft().compareTo(booleanRight()))
                    println(false < true)
                    println(false <= false)
                    println(true > false)
                    println(true >= true)
                    println(true < false)
                    println(booleanLeft() < booleanRight())
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            val operatorsOnly = adapter.compile(request("fun main() { println(false < true) }"))
            assertNotNull(operatorsOnly.artifact, operatorsOnly.diagnostics.joinToString())
            System.getProperty("compukter.vm.scalarCompareArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `removed IntChannel is unavailable in the Guest platform`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.concurrent.IntChannel
                        val changes = IntChannel(1)
                        fun main() { changes.receive() }
                        """.trimIndent(),
                    ),
                )
            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any { it.severity.name == "ERROR" && "IntChannel" in it.message },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `direct top level ordinary task lowers to spawn and join`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.concurrent.Tasks
                        import compukter.redstone.Redstone

                        val level = 13

                        fun keepFirst(value: Int, ignored: Int): Int = value

                        interface Reading { fun value(): Int }
                        class ConstantReading(val number: Int): Reading { override fun value(): Int = number }
                        interface TextReading { fun text(): String }
                        class TerminalReading: TextReading { override fun text(): String = readln() }
                        fun terminalSource(flag: Boolean): TextReading {
                            if (flag) return TerminalReading()
                            return TerminalReading()
                        }
                        fun readThroughInterface(source: TextReading): String = source.text()

                        fun reader() {
                            val reading: Reading = ConstantReading(7)
                            // Keep the proven receiver live across a dynamically dispatched blocking call.
                            require(keepFirst(reading.value(), readThroughInterface(terminalSource(true)).length) == reading.value())
                        }

                        fun writer() {
                            Redstone.right.set(level)
                        }

                        fun main() {
                            val readerTask = Tasks.launch(::reader)
                            val writerTask = Tasks.launch(::writer)
                            readerTask.join()
                            writerTask.join()
                        }
                        """.trimIndent(),
                    ),
                )
            val artifactBytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(artifactBytes)
            val opcodes = allOpcodes(artifactBytes)

            assertTrue(0x50 in opcodes, "task launch must lower to task.spawn: $opcodes")
            assertTrue(0xe8 in opcodes, "task join must lower to task.join: $opcodes")
            // Tasks.launch retains IllegalArgumentException's verified factory role through require.
            assertEquals(AbiVersion(1u, 18u), artifact.minimumRuntimeAbi)
            assertEquals(0u, artifact.manifest.maximumChannels)
            assertEquals(0u, artifact.manifest.maximumChannelValues)
            assertFalse(SemanticFeature.CHANNELS in artifact.semanticFeatures)
            assertEquals(64u, artifact.manifest.maximumCoroutines)
            assertTrue(SemanticFeature.COROUTINES in artifact.semanticFeatures)
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
            System.getProperty("compukter.vm.tasksArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifactBytes)
            }
        }

    @Test
    fun `read-only captured vars avoid cells while reassigned vars retain them`() =
        withAdapter { adapter ->
            fun captureCellCount(body: String): Int {
                val result = adapter.compile(request("fun main() { $body }"))
                val application =
                    ArtifactReader
                        .read(assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray())
                        .modules
                        .single { it.kind == ModuleKind.APPLICATION }
                return application.types.filterIsInstance<NominalType.Class>().count { type ->
                    application.strings[type.name.value.toInt()].toString().startsWith("app.<capture-cell-")
                }
            }
            assertEquals(0, captureCellCount("var value = 1; val read: () -> Int = { value }; println(read())"))
            assertEquals(1, captureCellCount("var value = 1; val read: () -> Int = { value }; value = 2; println(read())"))
            assertEquals(
                1,
                captureCellCount("var value = 1; val outer: () -> () -> Int = { { value += 1; value } }; println(outer()())"),
            )
        }

    @Test
    fun `supported function values lower to managed closures and shared capture cells`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.concurrent.Task
                import compukter.concurrent.Tasks

                class Box(val value: Int)
                class Empty { fun value(): Int = 30 }
                class Duo(val first: Int, val second: Int)

                fun make(value: Int): () -> Unit = {
                    println(value)
                }

                fun run(block: () -> Unit) {
                    block()
                }

                fun counter(start: Int): () -> Unit {
                    var value = start
                    return {
                        value = value + 1
                        println(value)
                    }
                }

                class MutableBox(var value: Int)

                fun readOnly(seed: Int): () -> Int {
                    var value = seed
                    return { value }
                }

                fun readOnlyWide(seed: Long): () -> () -> Long {
                    var value = seed
                    return { { value } }
                }

                fun readOnlyNullable(seed: Int?): () -> Int? {
                    var value = seed
                    return { value }
                }

                fun readOnlyReference(box: MutableBox): () -> Int {
                    var reference = box
                    return { reference.value }
                }

                fun spawnAfterReturn(value: Int): Task {
                    val block: () -> Unit = { println(value) }
                    return Tasks.launch(block)
                }

                fun transform(value: Int, operation: (Int) -> Int): Int = operation(value)

                fun multiplier(factor: Int): (Int) -> Int = { it * factor }

                fun accumulator(): (Int) -> Int {
                    var total = 0
                    return {
                        total += it
                        total
                    }
                }

                fun combine(a: Int, b: Int, operation: (Int, Int) -> Int): Int = operation(a, b)

                fun offsetAdder(offset: Int): (Int, Int) -> Int = { a, b -> a + b + offset }

                fun foldThree(operation: (Int, Int, Int) -> Int): Int = operation(1, 2, 3)

                fun foldFour(operation: (Int, Int, Int, Int) -> Int): Int = operation(1, 2, 3, 4)

                fun wide(operation: (${List(23) { "Int" }.joinToString(", ")}) -> Int): Int =
                    operation(${(1..23).joinToString(", ")})

                fun presenter(prefix: String): (Boolean, Int) -> String =
                    { enabled, value -> if (enabled) "${'$'}prefix${'$'}value" else "off" }

                fun render(block: (Boolean, Int) -> String): String = block(true, 8)

                fun applyWith(value: Int, block: ((Int) -> Int, Int) -> Int, transform: (Int) -> Int): Int =
                    block(transform, value)

                fun nested(offset: Int): (Int) -> (Int) -> Int = { x -> { y -> offset + x + y } }

                fun deep(seed: Int): () -> () -> () -> Int = { { { seed } } }

                fun nestedCounter(): () -> () -> Int {
                    var total = 0
                    return { { total += 1; total } }
                }

                fun sibling(): () -> Int {
                    val outer: () -> () -> Int = {
                        var total = 1
                        val first: () -> Int = { total += 1; total }
                        val second: () -> Int = { total += 10; total }
                        second()
                        first
                    }
                    return outer()
                }

                fun doubled(value: Int): Int = value * 2

                fun doubledReference(): (Int) -> Int = ::doubled

                fun announce() { println(19) }

                open class Base {
                    open fun value(): Int = 1
                }

                class Child : Base() {
                    override fun value(): Int = 2
                }

                class Adder(val base: Int) {
                    fun add(value: Int): Int = base + value
                }

                interface Reader {
                    fun read(): Int
                }

                class ReaderImpl(val number: Int) : Reader {
                    override fun read(): Int = number
                }

                fun retain(reader: Reader): () -> Int = reader::read

                fun unbound(): (Adder, Int) -> Int = Adder::add

                fun applyUnbound(operation: (Adder, Int) -> Int, receiver: Adder): Int = operation(receiver, 5)

                fun boxMaker(): (Int) -> Box = ::Box

                fun applyBox(make: (Int) -> Box): Int = make(31).value

                inline fun inlineMarker() {}
                fun main() {
                    val readFirst = readOnly(3)
                    val readSecond = readOnly(4)
                    require(readFirst() == 3 && readSecond() == 4 && readFirst() == 3)
                    val wideRead = readOnlyWide(5000000000L)()
                    require(wideRead() == 5000000000L)
                    require(readOnlyNullable(null)() == null)
                    require(readOnlyNullable(7)() == 7)
                    val mutableBox = MutableBox(1)
                    val readBox = readOnlyReference(mutableBox)
                    mutableBox.value = 2
                    require(readBox() == 2)
                    var reassigned = 1
                    val readReassigned: () -> Int = { reassigned }
                    reassigned = 2
                    require(readReassigned() == 2)
                    val first = make(3)
                    val second = make(4)
                    first()
                    second()

                    val box = Box(9)
                    run {
                        println(box.value)
                    }
                    run {
                        println(11)
                    }

                    val firstCounter = counter(0)
                    val secondCounter = counter(10)
                    firstCounter()
                    secondCounter()
                    firstCounter()

                    var shared = 20
                    val increment: () -> Unit = { shared = shared + 1 }
                    val addTen: () -> Unit = { shared = shared + 10 }
                    increment()
                    addTen()
                    println(shared)

                    spawnAfterReturn(42).join()
                    Tasks.launch(increment).join()
                    println(shared)
                    Tasks.launch { println(7) }.join()

                    inlineMarker()
                    val twice: (Int) -> Int = { it * 2 }
                    val aliased = twice
                    if (aliased !== twice) { val zero = 0; val failure = 1 / zero }
                    println(twice(6))
                    println(transform(5, multiplier(3)))
                    val accumulate = accumulator()
                    println(accumulate(4))
                    println(accumulate(7))
                    val sum: (Int, Int) -> Int = { a, b -> a + b }
                    println(sum(2, 8))
                    println(combine(3, 4, offsetAdder(5)))
                    println(foldThree { a, b, c -> a + b + c })
                    println(foldFour { a, b, c, d -> a + b + c + d })
                    println(wide { ${(1..23).joinToString(", ") { "p$it" }} -> p1 + p23 })
                    val answer: () -> Int = { 42 }
                    println(answer())
                    val textLength: (String) -> Int = { it.length }
                    println(textLength("guest"))
                    println(render(presenter("v")))
                    val boxValue: (Box) -> Int = { it.value }
                    println(boxValue(Box(13)))
                    val nextLong: (Long) -> Long = { it + 1L }
                    println(nextLong(5L))
                    val step: (Int) -> Int = { it + 1 }
                    val runner: ((Int) -> Int, Int) -> Int = { operation, value -> operation(value) * 2 }
                    println(applyWith(4, runner, step))
                    val add = nested(2)(3)
                    println(add(4))
                    println(deep(17)()()())
                    val makeCounter = nestedCounter()
                    val nestedFirst = makeCounter()
                    val nestedSecond = makeCounter()
                    println(nestedFirst())
                    println(nestedSecond())
                    println(sibling()())
                    val storedReference: (Int) -> Int = ::doubled
                    println(storedReference(7))
                    println(transform(5, ::doubled))
                    println(doubledReference()(9))
                    val unitReference: () -> Unit = ::announce
                    unitReference()
                    val inferredReference = ::doubled
                    println(inferredReference(6))
                    Tasks.launch(unitReference).join()
                    val adder = Adder(7)
                    val bound: (Int) -> Int = adder::add
                    println(bound(5))
                    println(transform(5, Adder(11)::add))
                    println(retain(ReaderImpl(23))())
                    var evaluations = 0
                    val supplier: () -> Base = { evaluations += 1; Child() }
                    val virtual = supplier()::value
                    println(evaluations)
                    println(virtual())
                    val unboundAdder = Adder::add
                    println(unboundAdder(Adder(4), 6))
                    println(unbound()(Adder(8), 3))
                    println(applyUnbound(Adder::add, Adder(9)))
                    val unboundVirtual: (Base) -> Int = Base::value
                    println(unboundVirtual(Child()))
                    val unboundInterface: (Reader) -> Int = Reader::read
                    println(unboundInterface(ReaderImpl(29)))
                    val makeEmpty: () -> Empty = ::Empty
                    println(makeEmpty().value())
                    println(applyBox(::Box))
                    println(boxMaker()(32).value)
                    val makeDuo = ::Duo
                    val firstDuo = makeDuo(7, 8)
                    val secondDuo = makeDuo(9, 4)
                    println(firstDuo.first * 10 + secondDuo.second)
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            val instructions =
                artifact.modules
                    .single { it.kind.name == "APPLICATION" }
                    .blocks
                    .flatMap { it.instructions }

            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            assertTrue(instructions.count { it is Instruction.NewObject } >= 4, instructions.toString())
            assertTrue(instructions.any { it is Instruction.FieldSet }, instructions.toString())
            assertTrue(instructions.any { it is Instruction.FieldGet }, instructions.toString())
            assertTrue(instructions.any { it is Instruction.CallInterface }, instructions.toString())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())

            val higherOrderDeclarationOnly =
                adapter.compile(
                    request(
                        """
                        fun run(block: () -> Unit) { block() }
                        fun main() { println(0) }
                        """.trimIndent(),
                    ),
                )
            assertNotNull(higherOrderDeclarationOnly.artifact, higherOrderDeclarationOnly.diagnostics.joinToString())
            val integerFunctionsOnly =
                adapter.compile(
                    request(
                        """
                        fun useOne(block: (Int) -> Int): Int = block(2)
                        fun useTwo(block: (Int, Int) -> Int): Int = block(3, 4)
                        fun main() {
                            println(useOne { it + 1 })
                            println(useTwo { a, b -> a * b })
                        }
                        """.trimIndent(),
                    ),
                )
            assertNotNull(integerFunctionsOnly.artifact, integerFunctionsOnly.diagnostics.joinToString())
            val nestedSignatureOnly =
                adapter.compile(
                    request(
                        """
                        fun use(block: ((Int) -> Int) -> Int): Int = 0
                        fun main() { println(0) }
                        """.trimIndent(),
                    ),
                )
            assertNotNull(nestedSignatureOnly.artifact, nestedSignatureOnly.diagnostics.joinToString())
            System.getProperty("compukter.vm.functionValuesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `nullable callback arguments accept ordinary lambdas`() =
        withAdapter { adapter ->
            val argumentLambda =
                adapter.compile(
                    request(
                        """
                        fun run(block: ((Int) -> Int)?) { println(0) }
                        fun main() { run { it + 1 } }
                        """.trimIndent(),
                    ),
                )
            ArtifactReader.read(assertNotNull(argumentLambda.artifact, argumentLambda.diagnostics.toString()).toByteArray())
        }

    @Test
    fun `function value variance conversion is rejected before artifact publication`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        open class Base
                        class Child : Base()
                        fun make(): (Base) -> Int = { 1 }
                        fun use(block: (Child) -> Int): Int = block(Child())
                        fun main() { println(use(make())) }
                        """.trimIndent(),
                    ),
                )
            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any { it.severity.name == "ERROR" && "function-value variance" in it.message },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `supported constructor references lower to ordinary function values`() =
        withAdapter { adapter ->
            val source =
                """
                class Reader { fun read(): Int = 1 }
                class Pair(val first: Int, val second: Int)
                fun create(): (Int, Int) -> Pair = ::Pair
                fun apply(make: (Int, Int) -> Pair): Pair = make(2, 3)
                fun main() {
                    val make: () -> Reader = ::Reader
                    println(make().read())
                    val inferred = ::Pair
                    println(inferred(4, 5).first)
                    println(apply(create()).second)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
        }

    @Test
    fun `default adapted constructor references lower to managed function values`() =
        withAdapter { adapter ->
            val source =
                """
                fun mark(value: Int): Int { println(value); return value }
                class Box(val first: Int = mark(4), var second: Int = first + mark(5)) {
                    init { println(first * 10 + second) }
                }
                fun provide(): () -> Box = ::Box
                fun call(factory: () -> Box): Box = factory()
                fun main() {
                    val zero = provide()
                    val a = call(zero)
                    val b = call(zero)
                    a.second = 99
                    println(a.second)
                    println(b.second)
                    val one: (Int) -> Box = ::Box
                    println(one(7).second)
                    val full: (Int, Int) -> Box = ::Box
                    println(full(1, 2).second)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.adaptedConstructorsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `task launch accepts direct stored and returned Unit lambdas`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.concurrent.Tasks

                        fun identity(block: () -> Unit): () -> Unit = block

                        fun worker() {}

                        fun main() {
                            var count = 0
                            val stored: () -> Unit = { count += 1 }
                            val direct = Tasks.launch { count += 1 }
                            val fromLocal = Tasks.launch(stored)
                            val returned = Tasks.launch(identity(stored))
                            val static = Tasks.launch(::worker)
                            direct.join()
                            fromLocal.join()
                            returned.join()
                            static.join()
                            println(count)
                        }
                        """.trimIndent(),
                    ),
                )
            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray())
            val instructions =
                artifact.modules
                    .single { it.kind.name == "APPLICATION" }
                    .blocks
                    .flatMap { it.instructions }
            assertEquals(4, instructions.count { it is Instruction.TaskSpawn })
            assertTrue(instructions.any { it is Instruction.CallInterface })
        }

    @Test
    fun `task launch rejects unsupported local and bound references`() =
        withAdapter { adapter ->
            val unsupported =
                listOf(
                    "fun local() {}\n    Tasks.launch(::local)" to
                        "Tasks.launch requires a direct reference to a top-level, zero-argument function",
                    "Tasks.launch(Reader()::read)" to "Tasks.launch does not support bound function references",
                )
            unsupported.forEach { (launch, expectedDiagnostic) ->
                val result =
                    adapter.compile(
                        request(
                            """
                            import compukter.concurrent.Tasks

                            fun reader() {}
                            fun ordinary() {}
                            class Reader { fun read() {} }

                            fun main() {
                                $launch
                            }
                            """.trimIndent(),
                        ),
                    )

                assertNull(result.artifact, launch)
                assertTrue(
                    result.diagnostics.any {
                        it.severity.name == "ERROR" &&
                            it.message.contains(expectedDiagnostic)
                    },
                    "$launch: ${result.diagnostics}",
                )
            }
        }

    @Test
    fun `keyboard capture lowers selected keys and snapshot readers for GameTest`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.input.Keyboard
                import compukter.input.Key
                import compukter.concurrent.Tasks

                fun main() {
                    val input = Keyboard.open(setOf(Key.W, Key.SPACE, Key.PAGE_DOWN))
                    println("KEYBOARD-READY")
                    try {
                        var connected = false
                        for (i in 0 until 200) {
                            val state = input.snapshot()
                            if (state.connected) { connected = true; break }
                            Tasks.sleepTicks(1)
                        }
                        require(connected)
                        println("KEYBOARD-CONNECTED")
                        var down = false
                        for (i in 0 until 200) {
                            val state = input.snapshot()
                            if (state.isDown(Key.W) && state.wasPressed(Key.W) && state.isDown(Key.PAGE_DOWN)) { down = true; break }
                            Tasks.sleepTicks(1)
                        }
                        require(down)
                        println("KEYBOARD-DOWN")
                        var released = false
                        for (i in 0 until 200) {
                            val state = input.snapshot()
                            if (!state.isDown(Key.W) && state.wasReleased(Key.W)) { released = true; break }
                            Tasks.sleepTicks(1)
                        }
                        require(released)
                        println("KEYBOARD-RELEASED")
                        var tapped = false
                        for (i in 0 until 200) {
                            val state = input.snapshot()
                            if (!state.isDown(Key.SPACE) && state.wasPressed(Key.SPACE) && state.wasReleased(Key.SPACE)) { tapped = true; break }
                            Tasks.sleepTicks(1)
                        }
                        require(tapped)
                        println("KEYBOARD-TAPPED")
                        var disconnected = false
                        for (i in 0 until 200) {
                            val state = input.snapshot()
                            if (!state.connected && !state.isDown(Key.SPACE)) { disconnected = true; break }
                            Tasks.sleepTicks(1)
                        }
                        require(disconnected)
                        println("KEYBOARD-DISCONNECTED")
                    } finally { input.close() }
                    println("KEYBOARD-CLOSED")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            assertContentEquals(artifact, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.keyboardArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `sound beep lowers deterministically to a blocking Boolean capability operation`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.sound.Sound

                fun main() {
                    println(Sound.beep(12))
                    println(Sound.beep(24, 50))
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val opcodes = allOpcodes(artifact)

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            assertEquals(1, opcodes.count { it == 0xe9 }, "the shared beep implementation must block on its VM task: $opcodes")
            System.getProperty("compukter.vm.soundArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `removed display acquisition wrappers are unavailable`() =
        withAdapter { adapter ->
            for (source in listOf(
                "import compukter.display.Display; fun main() { Display.open(\"panel\") }",
                "import compukter.display.DisplaySide; fun main() { val side: DisplaySide? = null }",
            )) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact)
                assertTrue(result.diagnostics.any { it.code == "UNRESOLVED_REFERENCE" }, result.diagnostics.joinToString())
            }
        }

    @Test
    fun `isolated frame transport programs lower with a Guest relay`() =
        withAdapter { adapter ->
            val programs =
                mapOf(
                    "source" to
                        """
                        import compukter.network.Network
                        fun main() {
                            val frames = ByteArray(18)
                            frames[0] = 1
                            frames[1] = 2
                            frames[9] = 2
                            frames[10] = 20
                            frames[14] = 40
                            Network.send(frames)
                            frames[10] = 0
                        }
                        """.trimIndent(),
                    "relay" to
                        """
                        import compukter.network.Network
                        fun main() {
                            val frames = Network.receive()
                            require(frames.size == 18 && frames[1].toInt() == 2 && frames[9].toInt() == 1)
                            frames[9] = 3
                            frames[10] = (frames[10].toInt() + 1).toByte()
                            frames[14] = (frames[14].toInt() + 1).toByte()
                            Network.send(frames)
                        }
                        """.trimIndent(),
                    "sink" to
                        """
                        import compukter.network.Network
                        fun main() {
                            val frames = Network.receive()
                            require(frames.size == 18 && frames[1].toInt() == 2 && frames[9].toInt() == 2)
                            require(frames[10].toInt() == 21 && frames[14].toInt() == 41)
                        }
                        """.trimIndent(),
                )
            programs.forEach { (name, source) ->
                val result = adapter.compile(request(source))
                val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                System.getProperty("compukter.vm.frameArtifacts")?.let { Path.of(it, "$name.cpkt").writeBytes(bytes) }
            }
        }

    @Test
    fun `binary computer network programs lower for GameTest`() =
        withAdapter { adapter ->
            val programs =
                mapOf(
                    "drone-tether" to
                        """
                        import compukter.drone.*
                        fun main() {
                            require(Manipulator.currentOrNull == null)
                            require(Drone.current.forward().error == MoveError.ATTACHED)
                            println("TETHER-OK")
                        }
                        """.trimIndent(),
                    "drone-flight" to
                        """
                        import compukter.drone.*
                        import compukter.peripheral.Side
                        fun main() {
                            val drone = Drone.current
                            require(!drone.detect(Side.front) && drone.inspect(Side.front) == null)
                            require(!drone.detect(Side.left) && !drone.detect(Side.right) && !drone.detect(Side.top))
                            require(drone.detect(Side.bottom))
                            val arm = Manipulator.current
                            require(arm.attack(Side.front).error == ArmError.NO_TARGET)
                            arm.select(2)
                            val other = Manipulator.current
                            other.select(16)
                            require(other.use(Side.front).error == ArmError.EMPTY)
                            arm.use(Side.front, Side.top, sneaking = true).getOrThrow()
                            val placed = drone.inspect(Side.front)?.id
                            require(placed == "minecraft:torch" || placed == "minecraft:wall_torch")
                            require(Inventory.current.count(2) == 0)
                            require(arm.use(Side.front).error == ArmError.EMPTY)
                            arm.emptyHand()
                            arm.attack(Side.front).getOrThrow()
                            require(!drone.detect(Side.front))
                            val furnace = drone.inspect(Side.back) ?: error("No furnace")
                            require(furnace.id == "minecraft:furnace" && furnace.property("lit") == "false")
                            require(furnace.hardness > 0f && furnace.requiresCorrectToolForDrops)
                            require("minecraft:mineable/pickaxe" in furnace.tags)
                            require(furnace.matches("#minecraft:mineable/pickaxe") && furnace.matches("minecraft:furnace"))
                            require(!furnace.matches("minecraft:mineable/pickaxe"))
                            val cargo = Inventory.current
                            require(cargo.size == 16 && cargo.count(1) == 0)
                            val loaded = cargo.pull(Side.bottom, 1, 12)
                            require(loaded.completed == 9 && loaded.remaining == 3 && loaded.error == TransferError.EMPTY)
                            require(cargo.item(1) == "minecraft:stone")
                            require(cargo.push(Side.back, 1).error == TransferError.FULL)
                            require(cargo.pull(Side.top, 16).error == TransferError.NO_CONTAINER)
                            require(cargo.count(16) == 0)
                            require(drone.forward(0).getOrThrow() == 0)
                            require(drone.down().error == MoveError.BLOCKED)
                            require(drone.turnRight().isSuccess)
                            require(drone.inspect(Side.right)?.id == "minecraft:furnace" && !drone.detect(Side.back))
                            CollectPolicy.ALL.close()
                            CollectPolicy.NONE.close()
                            val policy = CollectPolicy.register(
                                include = setOf("minecraft:furnace", "#minecraft:logs", "minecraft:torch"),
                                exclude = setOf("minecraft:torch")
                            )
                            arm.select(4)
                            val miner = arm.withCollectPolicy(policy)
                            arm.emptyHand()
                            miner.mine(Side.right).getOrThrow()
                            require(!drone.detect(Side.right) && cargo.item(2) == "minecraft:furnace")
                            arm.select(5)
                            arm.use(Side.right).getOrThrow()
                            require(cargo.count(5) == 0)
                            arm.emptyHand()
                            arm.mine(Side.right, policy).getOrThrow()
                            val log = cargo.inspect(5) ?: error("Filtered log missing")
                            require(log.count == 1 && log.matches("minecraft:oak_log"))
                            require(log.matches("#minecraft:logs") && !log.matches("#minecraft:mineable/axe"))
                            require(!log.matches("#minecraft:log") && !log.matches("#"))
                            require(!log.matches("#minecraft:logs,minecraft:oak_logs"))
                            require(cargo.collect(Side.bottom).getOrThrow() == 0)
                            require(arm.collect(CollectPolicy.NONE).getOrThrow() == 0)
                            val collector = cargo.withCollectPolicy(CollectPolicy.NONE)
                            require(collector.collect(Side.top).getOrThrow() == 0)
                            require(collector.withCollectPolicy(policy) { collect(Side.top) }.getOrThrow() == 2)
                            require(collector.collect().getOrThrow() == 0)
                            require(miner.withCollectPolicy(CollectPolicy.NONE) { collect() }.getOrThrow() == 0)
                            require(miner.collect().getOrThrow() == 3 && cargo.count(5) == 6)
                            require(cargo.collect(Side.top, policy).getOrThrow() == 0)
                            require(cargo.collect(policy).getOrThrow() == 0)
                            arm.select(6)
                            arm.use(Side.top).getOrThrow()
                            require(cargo.count(6) == 0)
                            arm.emptyHand()
                            require(cargo.inspect(16) == null)
                            arm.select(3)
                            arm.use(Side.left, Side.top, sneaking = true).getOrThrow()
                            arm.emptyHand()
                            arm.withCollectPolicy(policy) { mine(Side.left) }.getOrThrow()
                            require(cargo.count(3) == 0 && !drone.detect(Side.left))
                            policy.close()
                            policy.close()
                            require(arm.mine(Side.left, policy).error == ArmError.INVALID_POLICY)
                            require(cargo.withCollectPolicy(policy) { collect() }.error == ArmError.INVALID_POLICY)
                            require(drone.turnLeft().isSuccess)
                            require(drone.up().isSuccess)
                            require(!drone.detect(Side.bottom) && furnace.property("lit") == "false")
                            require(drone.left().isSuccess)
                            require(drone.right().isSuccess)
                            require(drone.back().isSuccess)
                            require(drone.forward().isSuccess)
                            val descent = drone.down(2)
                            require(descent.isFailure && descent.completed == 1 && descent.remaining == 1)
                            descent.onFailure { require(it == MoveError.BLOCKED) }
                            require(drone.forward().isSuccess)
                            require(cargo.count(1) == 9)
                            require(cargo.push(Side.bottom, 1, 6).getOrThrow() == 6)
                            require(cargo.count(1) == 3)
                            arm.use(Side.right).getOrThrow()
                            require(drone.inspect(Side.right)?.property("note") == "1")
                            arm.release().getOrThrow()
                            println("FLIGHT-OK")
                        }
                        """.trimIndent(),
                    "net-client" to
                        """
                        import compukter.network.*
                        import compukter.io.IOException
                        fun main() {
                            val stack = IpStack(0)
                            require(stack.autoConfigure() ushr 16 == 43518)
                            require(!stack.available(0x0a000002))
                            require(Dhcp.acquire(stack) == 0x0a00000a)
                            require(stack.gateway == 0x0a000001 && stack.prefixLength == 24)
                            require(stack.dns == 0x0a000002 && stack.leaseUntil > Network.tick)
                            println("LEASE-OK")
                            require(Dns.lookup(stack, "missing.test") == 0)
                            val host = Dns.lookup(stack, "Echo.Test")
                            require(host == 0x0a000102)
                            println("NAME-OK")
                            try {
                                stack.ping(host, 1)
                                error("TTL was ignored")
                            } catch (e: IOException) { require(e.message == "Time exceeded") }
                            try {
                                stack.ping(0x0a000302, 64)
                                error("missing route")
                            } catch (e: IOException) { require(e.message == "Destination unreachable") }
                            require(stack.ping(host, 64) >= 0L)
                            println("ICMP-OK")
                            val one = stack.bind(2000)
                            val two = stack.bind(2001)
                            try { stack.bind(2000); error("double bind") } catch (e: IOException) { }
                            one.send(host, 3001, byteArrayOf(42))
                            val closed = stack.receive()
                            require(closed.protocol == 1 && closed.source == host)
                            require(closed.payload.size == 36 && closed.payload[0].toInt() == 3 && closed.payload[1].toInt() == 3)
                            one.send(host, 3000, byteArrayOf(42))
                            val answer = two.receive(300) ?: error("No reply")
                            require(answer.source == host && answer.port == 3000 && answer.payload[0].toInt() == 43)
                            val queued = one.receive(0) ?: error("Missing queued packet")
                            require(queued.payload[0].toInt() == 42)
                            require(one.receive(2) == null)
                            one.close()
                            two.close()
                            println("SERVICES-OK")
                        }
                        """.trimIndent(),
                    "net-services" to
                        """
                        import compukter.network.*
                        fun main() {
                            val s = IpStack(0)
                            s.configure(0x0a000002, 24, 0x0a000001, 0)
                            val leases = DhcpServer(s, 0x0a00000a, 8, 0x0a000001, s.address, 2000)
                            val dns = DnsServer(s)
                            dns.put("echo.test", 0x0a000102)
                            println("SERVICES-READY")
                            var replies = 0
                            while (replies < 2) {
                                leases.step(1)
                                if (dns.step(1)) replies++
                            }
                            dns.close()
                            leases.close()
                            println("SERVED-OK")
                        }
                        """.trimIndent(),
                    "net-router" to
                        """
                        import compukter.network.*
                        fun main() {
                            val left = IpStack(0)
                            val right = IpStack(1)
                            require(left.mac != right.mac)
                            left.configure(0x0a000001, 24, 0, 0)
                            right.configure(0x0a000101, 24, 0, 0)
                            val router = Router(left, right)
                            router.route(0x0a000200, 24, 1, 0x0a000102)
                            println("ROUTER-READY")
                            var total = 0
                            while (total < 7) {
                                total += router.step()
                                compukter.concurrent.Tasks.sleepTicks(1)
                            }
                            println("ROUTED-OK")
                        }
                        """.trimIndent(),
                    "net-echo" to
                        """
                        import compukter.network.*
                        fun main() {
                            val s = IpStack(0)
                            s.configure(0x0a000102, 24, 0x0a000101, 0)
                            val socket = s.bind(3000)
                            println("ECHO-READY")
                            val d = socket.receive(4000) ?: error("No echo request")
                            require(d.source == 0x0a00000a && d.port == 2000 && d.payload[0].toInt() == 42)
                            socket.send(d.source, d.port, d.payload)
                            socket.send(d.source, 2001, byteArrayOf(43))
                            socket.close()
                            println("ECHO-OK")
                        }
                        """.trimIndent(),
                    "net-listen" to
                        """
                        import compukter.network.Network
                        fun main() {
                            println("LISTEN-READY")
                            val frame = Network.observe(0, 2000)
                            require(frame.size == 19 && frame[18].toInt() == 54)
                            println("LISTEN-OK")
                        }
                        """.trimIndent(),
                    "net-emit" to
                        """
                        import compukter.network.Network
                        fun main() {
                            Network.unicast(0, 123L, byteArrayOf(54))
                            println("EMIT-OK")
                        }
                        """.trimIndent(),
                    "network-sender" to
                        """
                        import compukter.network.Network
                        import compukter.network.Ipv4
                        fun main() {
                            require(Network.connected)
                            val invalid = ByteArray(20)
                            invalid[0] = 69
                            invalid[3] = 20
                            invalid[8] = 1
                            for (i in 16 until 20) invalid[i] = -1
                            Network.broadcast(invalid)
                            val bytes = ByteArray(256) { it.toByte() }
                            Ipv4.broadcast(253, bytes)
                            bytes[0] = 42
                            val reply = Ipv4.receive()
                            require(reply.destination == Ipv4.address && reply.protocol == 253 && reply.ttl == 64)
                            require(reply.payload.size == 256)
                            for (i in 0 until 256) require(reply.payload[i] == i.toByte())
                            Ipv4.send(reply.source, 254, byteArrayOf())
                            require(Ipv4.receive().protocol == 252)
                            println("NETWORK-SENDER-OK")
                        }
                        """.trimIndent(),
                    "network-receiver" to
                        """
                        import compukter.network.Network
                        import compukter.network.Ipv4
                        fun main() {
                            require(Network.connected)
                            val request = Ipv4.receive()
                            require(request.destination == -1 && request.protocol == 253)
                            require(request.payload.size == 256 && request.source ushr 16 == 43518)
                            for (i in 0 until 256) require(request.payload[i] == i.toByte())
                            Ipv4.sendTo(request.peer, request.source, 253, request.payload)
                            val ack = Ipv4.receive()
                            require(ack.protocol == 254 && ack.destination == Ipv4.address && ack.payload.size == 0)
                            Ipv4.broadcast(252, byteArrayOf())
                            println("NETWORK-RECEIVER-OK")
                        }
                        """.trimIndent(),
                    "network-observer" to
                        """
                        import compukter.network.Ipv4
                        fun main() {
                            require(Ipv4.receive().protocol == 253)
                            require(Ipv4.receive().protocol == 252)
                            println("NETWORK-OBSERVER-OK")
                        }
                        """.trimIndent(),
                    "network-disconnect" to
                        """
                        import compukter.network.Network
                        import compukter.io.IOException
                        fun main() {
                            println("NETWORK-WAITING")
                            try { Network.receive(); error("receive survived cut") }
                            catch (error: IOException) { println("NETWORK-INTERRUPTED") }
                        }
                        """.trimIndent(),
                )
            programs.forEach { (name, source) ->
                val result = adapter.compile(request(source))
                val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                System.getProperty("compukter.vm.networkArtifacts")?.let { directory ->
                    java.nio.file.Files
                        .write(
                            java.nio.file.Path
                                .of(directory, "$name.cpkt"),
                            artifact,
                        )
                }
            }
        }

    @Test
    fun `cube slider example compiles against the canonical Guest platform`() =
        withAdapter { adapter ->
            val source = repositoryFile("examples/rotating-cube/src/main.kt").readText()
            val result = adapter.compile(request(source))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `Create SCADA example compiles against the actual addon bundle`() =
        withAdapter { adapter ->
            val bundle =
                checkNotNull(
                    System.getProperty("compukters.createScadaBundle"),
                ) { "Use compileCreateScadaExample with the actual Create bundle" }
            val source = repositoryFile("examples/create-scada/src/main.kt").readText()
            val result = adapter.compile(request(listOf("project/main.kt" to source), WorkerLimits(), addonPath = Path.of(bundle)))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `boiler SCADA example compiles against the actual addon bundles`() =
        withAdapter { adapter ->
            val create = checkNotNull(System.getProperty("compukters.createScadaBundle"))
            val addition = checkNotNull(System.getProperty("compukters.createadditionScadaBundle"))
            val result = adapter.compile(projectRequest("examples/boiler-scada/src", listOf(create, addition)))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `PID example compiles against the actual addon bundles`() =
        withAdapter { adapter ->
            val sable = checkNotNull(System.getProperty("compukters.sablePidBundle"))
            val propulsion = checkNotNull(System.getProperty("compukters.propulsionPidBundle"))
            val result = adapter.compile(projectRequest("examples/pid-one-thruster/src", listOf(sable, propulsion)))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `orbital prograde example compiles against the actual addon bundles`() =
        withAdapter { adapter ->
            val cosmonautics = checkNotNull(System.getProperty("compukters.cosmonauticsTelemetryBundle"))
            val sable = checkNotNull(System.getProperty("compukters.sablePidBundle"))
            val propulsion = checkNotNull(System.getProperty("compukters.propulsionPidBundle"))
            val result = adapter.compile(projectRequest("examples/orbital-prograde/src", listOf(cosmonautics, sable, propulsion)))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `orbital pointing controller preserves torque signs damping and convergence`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        "project/control.kt" to repositoryFile("examples/orbital-prograde/src/PointingCommand.kt").readText(),
                        "project/main.kt" to
                            repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/orbital-pointing/Scenarios.kt").readText(),
                    ),
                )
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            System.getProperty("compukter.vm.orbitalPointingArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `rocket ascent example compiles against the actual addon bundles`() =
        withAdapter { adapter ->
            val cosmonautics = checkNotNull(System.getProperty("compukters.cosmonauticsTelemetryBundle"))
            val sable = checkNotNull(System.getProperty("compukters.sablePidBundle"))
            val propulsion = checkNotNull(System.getProperty("compukters.propulsionPidBundle"))
            val result = adapter.compile(projectRequest("examples/rocket-ascent/src", listOf(cosmonautics, sable, propulsion)))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `rocket ascent controller bounds feedback and handles space handoff`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        "project/control.kt" to repositoryFile("examples/rocket-ascent/src/AscentCommand.kt").readText(),
                        "project/main.kt" to
                            repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/rocket-ascent/Scenarios.kt").readText(),
                    ),
                )
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            System.getProperty("compukter.vm.rocketAscentArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `rocket landing example compiles against the actual addon bundles`() =
        withAdapter { adapter ->
            val cosmonautics = checkNotNull(System.getProperty("compukters.cosmonauticsTelemetryBundle"))
            val sable = checkNotNull(System.getProperty("compukters.sablePidBundle"))
            val propulsion = checkNotNull(System.getProperty("compukters.propulsionPidBundle"))
            val result = adapter.compile(projectRequest("examples/rocket-landing/src", listOf(cosmonautics, sable, propulsion)))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `rocket landing controller executes bounded launch hold descent and touchdown`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        *repositoryFile("examples/rocket-landing/src/control")
                            .toFile()
                            .walkTopDown()
                            .filter { it.isFile && it.extension == "kt" }
                            .sortedBy { it.name }
                            .map { "project/control/${it.name}" to it.readText() }
                            .toList()
                            .toTypedArray(),
                        "project/horizontal-scenarios.kt" to
                            repositoryFile(
                                "modules/common/compiler-k2/src/test/resources/kotlin/rocket-landing/HorizontalScenarios.kt",
                            ).readText(),
                        "project/main.kt" to
                            repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/rocket-landing/Scenarios.kt").readText(),
                    ),
                )
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            ArtifactReader.read(bytes)
            System.getProperty("compukter.vm.rocketLandingArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `space telemetry example compiles against the actual addon bundle`() =
        withAdapter { adapter ->
            val bundle = checkNotNull(System.getProperty("compukters.cosmonauticsTelemetryBundle"))
            val result = adapter.compile(projectRequest("examples/space-telemetry/src", listOf(bundle)))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `installed addon APIs with repeated device names compile together`() =
        withAdapter { adapter ->
            val bundles =
                listOf("create", "createaddition", "sable", "propulsion", "cosmonautics").map { addon ->
                    checkNotNull(System.getProperty("compukters.combinedBundle.$addon"))
                }
            val result = adapter.compile(projectRequest("examples/space-telemetry/src", bundles))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `contract descriptions emit the same executable instructions as plain functions`() =
        withAdapter { adapter ->
            val description = "contract { returns(true) implies (value is String) }"
            val source =
                """
                @file:OptIn(kotlin.contracts.ExperimentalContracts::class)
                import kotlin.contracts.*
                fun text(value: Any?): Boolean {
                    $description
                    return value is String
                }
                fun main() { check(text("ok")) }
                """.trimIndent()

            fun instructions(input: String): List<Instruction> {
                val result = adapter.compile(request(input))
                return ArtifactReader
                    .read(assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray())
                    .modules
                    .flatMap { it.blocks }
                    .flatMap { it.instructions }
            }
            assertEquals(instructions(source.replace(description, "")), instructions(source))
        }

    @Test
    fun `invalid contract effects and insufficient initialization guarantees are rejected`() =
        withAdapter { adapter ->
            val prelude =
                """
                @file:OptIn(kotlin.contracts.ExperimentalContracts::class)
                import kotlin.contracts.*
                """.trimIndent()
            val cases =
                listOf(
                    "fun wrong(value: Int) { contract { returns() implies (value > 0) } }; fun main() {}",
                    "fun wrong() { contract { returns(42) } }; fun main() {}",
                    "fun wrong() { println(1); contract { returns() } }; fun main() {}",
                    """
                    fun maybe(block: () -> Unit) {
                        contract { callsInPlace(block, InvocationKind.AT_MOST_ONCE) }
                    }
                    fun main() { val value: Int; maybe { value = 1 }; println(value) }
                    """.trimIndent(),
                    """
                    fun many(block: () -> Unit) {
                        contract { callsInPlace(block, InvocationKind.AT_LEAST_ONCE) }
                        block()
                    }
                    fun main() { val value: Int; many { value = 1 }; println(value) }
                    """.trimIndent(),
                    """
                    fun once(block: () -> Unit) {
                        contract { callsInPlace(block, InvocationKind.EXACTLY_ONCE) }
                        block()
                    }
                    fun main() { var value: String? = null; once { value = "ok" }; println(value.length) }
                    """.trimIndent(),
                    "fun wrong(block: () -> Unit) { contract { returnsResultOf(block) } }; fun main() {}",
                )
            for (source in cases) {
                val result = adapter.compile(request("$prelude\n$source"))
                assertNull(result.artifact, source)
                assertTrue(result.diagnostics.any { it.severity.name == "ERROR" }, result.diagnostics.toString())
            }
            val withoutOptIn = adapter.compile(request("import kotlin.contracts.*\nfun wrong() { contract { returns() } }; fun main() {}"))
            assertNull(withoutOptIn.artifact)
        }

    @Test
    fun `classic contracts preserve initialization conditional effects and compile time erasure`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/contracts/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            assertTrue(artifact.modules.none { module -> module.strings.any { it.toString().startsWith("kotlin.contracts.") } })
            System.getProperty("compukter.vm.contractsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `declarative display UI preserves viewport layout capture and callback boundaries`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/display-ui/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.displayUiArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `graphical display API lowers modes RGB images and exception safe frames`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.display.GraphicalDisplay
                import compukter.display.DisplayMode
                import compukter.display.Colors
                import compukter.display.rgb
                import compukter.display.frame
                import compukter.display.DisplayHistory
                import compukter.display.DisplayWidgets
                import compukter.concurrent.Tasks
                import kotlin.math.*

                fun main() {
                    val screen = GraphicalDisplay.named("panel")
                    screen.setOpacity(0.5)
                    screen.setMode(DisplayMode.HIGH)
                    require(screen.width > 0)
                    val dimensions: Any = screen.size
                    require(dimensions is Vector2i && dimensions == Vector2i(screen.width, screen.height))
                    screen.setMode(DisplayMode.NORMAL)
                    screen.setMode(DisplayMode.LOW)
                    screen.setMode(DisplayMode.ULTRA_LOW)
                    screen.clear(rgb(16, 24, 32))
                    screen.pixel(-1 xy 0, Colors.RED)
                    screen.line(0 xy 0, (screen.width - 1) xy (screen.height - 1), Colors.GREEN)
                    screen.fillRect(0 xy 0, 4 by 3, Colors.BLUE)
                    screen.fillRect((0 xy 0) sized (4 by 3), Colors.BLUE)
                    screen.rect(0 xy 0, 6 by 5, Colors.WHITE)
                    screen.rect((0 xy 0) sized (6 by 5), Colors.WHITE)
                    screen.text(0 xy 0, "Ready", scale = 1)
                    screen.image(2 xy 2, 2 by 1, intArrayOf(Colors.RED, Colors.BLUE))
                    screen.frame { pixel(0 xy 0, Colors.YELLOW); image(2 xy 2, 2 by 1, intArrayOf(Colors.RED, Colors.BLUE)) }
                    try { screen.frame { pixel(1, 0, Colors.CYAN); throw IllegalArgumentException("abort") } }
                    catch (error: IllegalArgumentException) { screen.pixel(1, 0, Colors.MAGENTA) }
                    val history = DisplayHistory(3)
                    history.add(1f); history.add(Float.NaN); history.add(2f); history.add(3f)
                    require(history.size == 3 && history[0] != history[0] && history[2] == 3f)
                    screen.frame {
                        val widgets = DisplayWidgets(this)
                        val bounds = (0 xy 8) sized (8 by 8)
                        require(!widgets.button(bounds, "", null))
                        require(widgets.button(bounds, "", compukter.display.DisplayClick(0 xy 8)))
                        require(!widgets.button(bounds, "", compukter.display.DisplayClick(8 xy 8)))
                        require(!widgets.button(bounds, "", compukter.display.DisplayClick(0 xy 8), false))
                        widgets.gauge(bounds, Float.NaN, 0f, 100f)
                        widgets.chart(bounds, history, 0f, 10f)
                    }
                    var actions = 0
                    val ui = compukter.display.displayUi((4 xy 4) sized (20 by 12)) {
                        canvas(30 by 20) {
                            onDraw = {
                                clear(Colors.BLACK)
                                line(-100, 0, 100, 0, Colors.RED)
                                text(0, 0, "Clipped", Colors.WHITE)
                                image(10 xy 2, 2 by 1, intArrayOf(Colors.GREEN, Colors.BLUE))
                            }
                        }
                        button("", 4 by 4) { onClick = { actions++ } }
                    }
                    screen.frame { ui.draw(this) }
                    require(actions == 0)
                    println("CLICK-READY")
                    var click = screen.pollClick()
                    while (click == null) { Tasks.sleepTicks(1); click = screen.pollClick() }
                    require(click.position == Vector2i(35, 18))
                    screen.frame { require(!DisplayWidgets(this).button((0 xy 8) sized (8 by 8), "", click, false)) }
                    screen.pixel(click.position, 0x123456)
                    var pointer = screen.pollPointer()
                    while (pointer == null) { Tasks.sleepTicks(1); pointer = screen.pollPointer() }
                    require(pointer.kind == compukter.display.DisplayPointerKind.DOWN && pointer.position == Vector2i(35, 18))
                    val gesture = pointer.gesture
                    pointer = screen.pollPointer()
                    require(pointer != null && pointer.kind == compukter.display.DisplayPointerKind.DRAG && pointer.gesture == gesture && pointer.position == Vector2i(36, 18))
                    pointer = screen.pollPointer()
                    require(pointer != null && pointer.kind == compukter.display.DisplayPointerKind.UP && pointer.gesture == gesture)
                    screen.pixel(36 xy 18, 0x654321)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertTrue(allOpcodes(artifact).contains(0xe9))
            System.getProperty("compukter.vm.graphicalDisplayArtifact")?.let { output ->
                java.nio.file.Files
                    .write(
                        java.nio.file.Path
                            .of(output),
                        artifact,
                    )
            }
        }

    @Test
    fun `graphical display open frame survives hibernation for GameTest`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.display.GraphicalDisplay
                import compukter.display.DisplayMode
                import compukter.display.frame
                import compukter.concurrent.Tasks
                fun main() {
                    val screen = GraphicalDisplay.named("panel")
                    screen.setMode(DisplayMode.ULTRA_LOW)
                    screen.pixel(0, 0, 0x112233)
                    screen.frame {
                        pixel(0, 0, 0x445566)
                        println("FRAME-PENDING")
                        Tasks.sleepTicks(100)
                        pixel(1, 0, 0x778899)
                    }
                    println("FRAME-COMMITTED")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.graphicalDisplayHibernationArtifact")?.let { output ->
                java.nio.file.Files
                    .write(
                        java.nio.file.Path
                            .of(output),
                        artifact,
                    )
            }
        }

    @Test
    fun `text display API lowers named and adjacent writes to blocking capability operations`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.display.TextDisplay
                import compukter.peripheral.Side
                fun main() {
                    val named = TextDisplay.named("warehouse")
                    named.writeAt(0, 0, "Iron: 128")
                    named.clear()
                    TextDisplay.at(Side.left).writeAt(1, 2, "Ready")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val second = adapter.compile(request(source))

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            assertTrue(allOpcodes(artifact).contains(0xe9), "display writes must suspend for the world host")
        }

    @Test
    fun `text display program lowers deterministically for GameTest`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.concurrent.Tasks
                import compukter.display.TextDisplay
                import compukter.peripheral.Side
                import kotlin.math.xy

                fun main() {
                    val screen = TextDisplay.first()
                    val peripheral: compukter.peripheral.Peripheral = screen
                    require(peripheral == screen)
                    require(peripheral is TextDisplay)
                    require((peripheral as TextDisplay) == screen)
                    require(screen == TextDisplay.named("panel"))
                    require(TextDisplay.all().size == 1)
                    require(TextDisplay.filter { it == screen }.size == 1)
                    require(TextDisplay.firstOrNull { it == screen } == screen)
                    require(TextDisplay.namedOrNull("missing") == null)
                    require(TextDisplay.atOrNull(Side.back) == null)
                    try { TextDisplay.named("missing"); error("missing strict failure") }
                    catch (failure: NoSuchElementException) { require(failure.message == "No peripheral has that name") }
                    try { TextDisplay.first { error("predicate failed") }; error("unreachable") }
                    catch (failure: IllegalStateException) { require(failure.message == "predicate failed") }
                    require(TextDisplay.all().size == 1)
                    screen.writeAt(0 xy 0, "Ready")
                    while (true) {
                        Tasks.sleepTicks(20)
                    }
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val second = adapter.compile(request(source))

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.displayArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `drone dock program lowers deterministically for GameTest`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.drone.DroneDock
                import compukter.drone.DockError

                fun main(args: Array<String>) {
                    if (args.size == 2 && args[0] == "miner") {
                        println("MINER " + args[1])
                        return
                    }
                    val dock = DroneDock.named(if (args.size == 2) "bay-02" else "bay-01")
                    if (args.size == 2 && args[0] == "install") {
                        val id = args[1]
                        check(dock[18].droneId == id)
                        check(dock.launch(1).error == DockError.EMPTY)
                        val missing = dock.launch("missing", "")
                        check(missing.launched && missing.error == DockError.NO_PROGRAM)
                        check(dock.status().outsideId == id)
                        dock.deploy(id, "bay", "miner 42").getOrThrow()
                        check(dock.deploy(id, "bay").error == DockError.EXISTS)
                        check(dock.launch().error == DockError.EMPTY)
                        check(dock.launch("bay", "miner 42").error == DockError.EMPTY)
                        println("INSTALLED")
                        dock.close()
                        return
                    }
                    val status = dock.status()
                    val outside = status.outsideId
                    if (outside != null) {
                        check(dock.deploy(outside, "bay").error == DockError.WRONG_DRONE)
                        dock.recover(outside).getOrThrow()
                    } else {
                        require(status.exitClear)
                        val first = dock[1]
                        check(first.number == 1 && !first.isEmpty && first.droneId == status.idAt(1))
                        check(dock.launch(1, "../bad").error == DockError.INVALID_ARGUMENT)
                        dock.launch(1).getOrThrow()
                        check(dock[1].isEmpty && dock.launch(1).error == DockError.EMPTY)
                        val duplicate = first.launch("bay")
                        check(!duplicate.launched && duplicate.error == DockError.WRONG_DRONE)
                    }
                    dock.close()
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val second = adapter.compile(request(source))
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.droneDockArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `redstone port program lowers deterministically for GameTest`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.redstone.Redstone
                import compukter.redstone.RedstonePort

                fun main() {
                    val port = RedstonePort.named("relay")
                    require(port.front.get() == 15)
                    port.set(3)
                    port.set(7, side = RedstonePort.Side.RIGHT)
                    port.set(12, Redstone.Power.DIRECT, side = RedstonePort.Side.TOP)
                    port.front.await(0)
                    port.set(0, side = RedstonePort.Side.TOP)
                    port.set(9, side = RedstonePort.Side.BACK)
                    port.front.awaitAtLeast(15)
                    port.close()
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val second = adapter.compile(request(source))
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.redstonePortArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `redstone program lowers deterministically for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.redstone.Redstone

                fun main() {
                    Redstone.left.awaitAtLeast(7)
                    Redstone.right.set(15)
                    Redstone.front.await(15)
                    Redstone.top.set(15, Redstone.Power.DIRECT)
                    Redstone.bottom.set(0)
                    var writes = 0
                    while (writes < 80) {
                        Redstone.right.set(15, Redstone.Power.DIRECT)
                        writes = writes + 1
                    }
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.redstoneArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `Float variable equality lowers from the K2 IEEE intrinsic`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        fun main() {
                            val previous = 0.0F
                            val current = 1.0F
                            println(previous != current)
                        }
                        """.trimIndent(),
                    ),
                )

            val artifact = ArtifactReader.read(assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray())
            val instructions = artifact.modules.flatMap { module -> module.blocks.flatMap(Block::instructions) }
            assertTrue(instructions.any { it is Instruction.Equal && it.type == ScalarValueType.F32 })
        }

    @Test
    fun `multi field value classes preserve direct layouts nested calls and managed boundaries`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.concurrent.Tasks
                        import kotlin.collections.ArrayList
                        import kotlin.collections.MutableList
                        import kotlin.collections.listOf
                        import kotlin.collections.map
                        import kotlin.collections.filter
                        interface Position { val x: Double; fun shifted(amount: Double): Vec3 }
                        value class Vec3(override val x: Double, val y: Double, val z: Double) : Position {
                            override fun shifted(amount: Double): Vec3 = Vec3(x + amount, y + amount, z + amount)
                            operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
                        }
                        value class Packet(val point: Vec3, val tag: String, val count: Long, val enabled: Boolean)
                        class Holder(var value: Packet)
                        interface PairSource<T> { fun head(): T; fun reverse(): PairValue<T> }
                        value class PairValue<T>(val first: T, val second: T) : PairSource<T> {
                            fun swapped(): PairValue<T> = PairValue(second, first)
                            operator fun component1(): T = first
                            operator fun component2(): T = second
                            override fun head(): T = first
                            override fun reverse(): PairValue<T> = swapped()
                            override fun toString(): String = "PairValue[${'$'}first, ${'$'}second]"
                        }
                        value class PrimitiveFields(val byte: Byte, val short: Short, val int: Int, val long: Long,
                            val float: Float, val double: Double, val char: Char, val boolean: Boolean,
                            val ubyte: UByte, val ushort: UShort, val uint: UInt, val ulong: ULong)
                        value class NullableFields(val text: String?, val point: Vec3?, val marker: Int) {
                            companion object { val Empty = NullableFields(null, null, 0) }
                        }
                        object InitState { var count = 0 }
                        value class Checked(val point: Vec3, val text: String) {
                            init { check(point.x > 0.0); InitState.count = InitState.count + text.length }
                        }
                        fun <T> identity(value: T): T = value
                        fun relay(point: Vec3): Vec3 = point.shifted(1.0)
                        fun main() {
                            var point = relay(Vec3(1.0, 2.0, 3.0))
                            check(point.x == 2.0 && point.y == 3.0 && point.z == 4.0)
                            point = if (point.x > 0.0) point.shifted(2.0) else Vec3(0.0, 0.0, 0.0)
                            val packet = Packet(point, "tag", 42L, true)
                            check(packet.point.z == 6.0 && packet.tag == "tag" && packet.count == 42L && packet.enabled)
                            val boxed: Any = packet
                            check(boxed is Packet)
                            val restored = boxed as Packet
                            check(restored.point.x == 4.0 && restored.tag == "tag")
                            val absent: Packet? = null
                            check(absent == null)
                            val optional: Packet? = packet
                            check(optional!!.point.y == 5.0)
                            check(packet == Packet(point, "tag", 42L, true))
                            check(packet.hashCode() == Packet(point, "tag", 42L, true).hashCode())
                            check(packet.toString() == "Packet(point=Vec3(x=4.0, y=5.0, z=6.0), tag=tag, count=42, enabled=true)")
                            check(identity(packet).count == 42L)
                            val pair = PairValue(packet, packet)
                            check(pair.first.point.x == 4.0 && pair.second.count == 42L)
                            check(pair.swapped().first.count == 42L)
                            val swap: () -> PairValue<Packet> = pair::swapped
                            check(swap().first.count == 42L)
                            val holder = Holder(packet)
                            check(holder.value.point.y == 5.0)
                            holder.value = Packet(Vec3(8.0, 9.0, 10.0), "next", 43L, false)
                            check(holder.value.count == 43L)
                            val capture: () -> Packet = { packet }
                            check(capture().point.z == 6.0)
                            var captured = packet
                            val update: () -> Unit = { captured = holder.value }
                            update()
                            check(captured.tag == "next")
                            val values = arrayOf(packet, holder.value)
                            check(values[0].count == 42L)
                            values[0] = holder.value
                            check(values[0].count == 43L)
                            val listed = listOf(packet, holder.value).filter { it.enabled }.map { it.point }
                            check(listed[0].x == 4.0)
                            val mutable: MutableList<Packet> = ArrayList<Packet>()
                            mutable.add(packet)
                            mutable.add(holder.value)
                            mutable[0] = holder.value
                            check(mutable.removeAt(1).count == 43L && mutable[0].tag == "next")
                            check((point + Vec3(1.0, 2.0, 3.0)).y == 7.0)
                            val (left, right) = PairValue(packet, holder.value)
                            check(left.count == 42L && right.count == 43L)
                            val position: Position = point
                            check(position.x == 4.0 && position.shifted(1.0).z == 7.0)
                            val first = Tasks.launch { check(packet.tag == "tag" && packet.point.y == 5.0) }
                            val second = Tasks.launch { captured = packet; check(captured.point.z == 6.0) }
                            first.join()
                            second.join()
                            check(captured.count == 42L)
                            val nanPoint = Vec3(Double.NaN, -0.0, 2.0)
                            check(nanPoint == Vec3(Double.NaN, -0.0, 2.0))
                            check(nanPoint != Vec3(Double.NaN, 0.0, 2.0))
                            var order = 0
                            val ordered = Vec3(z = run { order = order * 10 + 1; 3.0 },
                                x = run { order = order * 10 + 2; 1.0 }, y = run { order = order * 10 + 3; 2.0 })
                            check(order == 123 && ordered.z == 3.0)
                            val primitives = PrimitiveFields((-128).toByte(), (-32000).toShort(), -123, -1234567890123L,
                                1.25f, -2.5, 'Z', true, 255.toUByte(), 65535.toUShort(), UInt.MAX_VALUE, ULong.MAX_VALUE)
                            val primitiveBox: Any = primitives
                            check(primitiveBox == primitives && (primitiveBox as PrimitiveFields).byte == (-128).toByte())
                            check(primitives.short == (-32000).toShort() && primitives.int == -123 && primitives.long == -1234567890123L)
                            check(primitives.float == 1.25f && primitives.double == -2.5 && primitives.char == 'Z' && primitives.boolean)
                            check(primitives.ubyte == 255.toUByte() && primitives.ushort == 65535.toUShort())
                            check(primitives.uint == UInt.MAX_VALUE && primitives.ulong == ULong.MAX_VALUE)
                            check(primitives.hashCode() == (primitiveBox as PrimitiveFields).hashCode())
                            check(primitives.toString() == "PrimitiveFields(byte=-128, short=-32000, int=-123, long=-1234567890123, float=1.25, double=-2.5, char=Z, boolean=true, ubyte=255, ushort=65535, uint=4294967295, ulong=18446744073709551615)")
                            check(NullableFields.Empty == NullableFields(null, null, 0))
                            check(NullableFields.Empty.toString() == "NullableFields(text=null, point=null, marker=0)")
                            check(NullableFields("yes", point, 1).point!!.z == 6.0)
                            val source: PairSource<Packet> = pair
                            check(source.head().count == 42L && source.reverse().second.tag == "tag")
                            check(pair.toString() == "PairValue[${'$'}packet, ${'$'}packet]")
                            check(Checked(point, "abc").point.x == 4.0 && InitState.count == 3)
                            try { Checked(Vec3(-1.0, 0.0, 0.0), "bad"); check(false) }
                            catch (failure: IllegalStateException) { check(InitState.count == 3) }
                            val transform: (Vec3) -> Vec3 = { it.shifted(3.0) }
                            check(transform(point).z == 9.0)
                            val bound: (Double) -> Vec3 = point::shifted
                            check(bound(2.0).y == 7.0)
                            val unbound: (Vec3, Double) -> Vec3 = Vec3::shifted
                            check(unbound(point, 4.0).y == 9.0)
                            val pairFactory: (Packet, Packet) -> PairValue<Packet> = ::PairValue
                            check(pairFactory(packet, holder.value).second.count == 43L)
                            val make: (Double, Double, Double) -> Vec3 = ::Vec3
                            check(make(7.0, 8.0, 9.0).y == 8.0)
                            val checkedFactory: (Vec3, String) -> Checked = ::Checked
                            check(checkedFactory(point, "ok").text == "ok" && InitState.count == 5)
                            val fallback = absent ?: packet
                            check(fallback.count == 42L && optional?.point == point && absent?.point == null)
                            var loop = point
                            repeat(3) { loop = loop.shifted(1.0) }
                            check(loop.z == 9.0)
                            val selected = when (packet.count) { 42L -> packet; else -> holder.value }
                            check(selected.point.y == 5.0)
                        }
                        """.trimIndent(),
                    ),
                )
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            assertTrue(artifact.modules.any { module -> module.types.any { it is NominalType.InlineValue } })
            System.getProperty("compukter.vm.mfvcArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `addon value responses preserve direct nested and managed layouts`() =
        withAdapter { adapter ->
            val root = createTempDirectory("compukters-value-reply-")
            try {
                root.resolve("fixturevalues/Records.kt").also { it.parent.createDirectories() }.writeText(
                    """
                    package fixturevalues
                    import kotlin.math.Vector3d
                    value class ScalarReply(val point: Vector3d, val tick: Long)
                    value class Tiny(val number: Int)
                    value class Point(val x: Double, val y: Double)
                    data class Data(val point: Point, val count: Int)
                    value class Reply(val point: Vector3d, val data: Data, val label: String)
                    data class DataReply(val reply: Reply)
                    interface TickReading { fun readTick(): Long }
                    class TickReader(val reply: ScalarReply) : TickReading {
                        override fun readTick(): Long = reply.tick
                    }
                    object Observations {
                        fun reader(reply: ScalarReply): TickReading = TickReader(reply)
                        fun scalar(): ScalarReply = Bindings.scalar()
                        fun mixed(): Reply = Bindings.mixed()
                        fun data(): DataReply = Bindings.data()
                        fun tiny(): Tiny = Bindings.tiny()
                    }
                    private object Bindings {
                        external fun data(): DataReply
                        external fun mixed(): Reply
                        external fun scalar(): ScalarReply
                        external fun tiny(): Tiny
                    }
                    """.trimIndent(),
                )
                val base = K2CompilerAdapter.loadPackagedPlatform()
                val stdlib = base.modules.single { it.id.toString() == "stdlib:core" }
                val trusted =
                    PlatformMetadataCompiler()
                        .compile(stdlib.id, stdlib.sources)
                        .recordCandidates
                        .filter { it.symbol == "kotlin.math.Vector3d" && it.rejection == null }
                val resolved =
                    resolveAddonContract(
                        root,
                        AddonAuthoringContract("fixturevalues", "1.0.0"),
                        AddonAbiLock.empty(),
                        base.modules.map { it.id },
                        trusted,
                    )
                val addon = AddonGuestApiBundleCodec.decode(buildAddonGuestApiBundle(base, root, resolved.contract))
                val result =
                    adapter.compile(
                        request(
                            """
                            import fixturevalues.*
                            fun main() {
                                repeat(100) {
                                    val value = Observations.scalar()
                                    check(value.point.x == 1.0 && value.point.y == 2.0 && value.point.z == 3.0 && value.tick == Long.MIN_VALUE)
                                    check(Observations.reader(value).readTick() == value.tick)
                                }
                                val mixed = Observations.mixed()
                                check(mixed.point.z == 3.0 && mixed.data.point.y == 5.0 && mixed.data.count == 7 && mixed.label == "owned")
                                val boxed: Any = mixed
                                check(boxed is Reply && (boxed as Reply).label == "owned")
                                val data = Observations.data()
                                check(data.reply.data.point.x == 4.0 && data.reply.point.z == 3.0 && data.reply.label == "owned")
                                check(Observations.tiny().number == 42)
                            }
                            """.trimIndent(),
                            addonOverride = addon,
                        ),
                    )
                val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                val artifact = ArtifactReader.read(bytes)
                assertEquals(AbiVersion(1u, 20u), artifact.minimumRuntimeAbi)
                val downgraded =
                    ru.lazyhat.compukters.compiler.artifact.write.ArtifactWriter.write(
                        artifact.copy(minimumRuntimeAbi = AbiVersion(1u, 19u)),
                    )
                assertTrue(downgraded is ru.lazyhat.compukters.compiler.artifact.write.ArtifactWriteResult.Failure)
                assertTrue(downgraded.errors.any { "1.20" in it.detail })
                System.getProperty("compukters.addon.values.artifact")?.let { output ->
                    Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
                }
            } finally {
                root.toFile().deleteRecursively()
            }
        }

    @Test
    fun `multi field value classes reject cyclic layouts and mutable payloads`() =
        withAdapter { adapter ->
            for (source in listOf(
                "value class Invalid(var code: Int, val label: String); fun main() { Invalid(1, \"x\") }",
                "value class First(val second: Second, val code: Int); value class Second(val first: First, val label: String); fun relay(value: First): First = value; fun main() {}",
            )) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact)
                assertTrue(result.diagnostics.any { it.severity.name == "ERROR" }, result.diagnostics.toString())
            }
        }

    @Test
    fun `multi field value classes share canonical layouts across precompiled addon boundaries`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import fixture.kinetics.Geometry
                        import fixture.kinetics.Vec2
                        import fixture.kinetics.Envelope
                        import fixture.kinetics.ReferenceValue
                        import fixture.kinetics.Duo
                        import kotlin.collections.listOf
                        fun main() {
                            val point = Geometry.point()
                            check(point.x == 1.0 && point.y == 2.0)
                            val moved = Geometry.relay(Vec2(4.0, 5.0))
                            check(moved.x == 5.0 && moved.y == 6.0)
                            val shift: (Double) -> Vec2 = point::moved
                            check(shift(3.0).y == 5.0)
                            val factory: (Double, Double) -> Vec2 = ::Vec2
                            check(factory(8.0, 9.0).x == 8.0)
                            val position = Geometry.position(point)
                            check(position.x == 1.0 && position.moved(2.0).y == 4.0)
                            val envelope = Geometry.envelope(point, "consumer")
                            check(envelope.point.y == 2.0 && envelope.label == "consumer")
                            val local: Any = Envelope(Vec2(3.0, 4.0), "library", true)
                            val imported = Geometry.boxedEnvelope()
                            check(imported is Envelope && Geometry.isEnvelope(local))
                            check(imported == local)
                            check((imported as Envelope) == Envelope(Vec2(3.0, 4.0), "library", true))
                            check(Geometry.unpack(local).point.x == 3.0)
                            check(Geometry.optional(1) == null)
                            check(Geometry.optional(local)!!.label == "library")
                            check(Geometry.boxedPoint() == (Vec2(1.0, 2.0) as Any))
                            check(listOf(point, moved)[1].y == 6.0)
                            val duo = Geometry.duo()
                            check(duo.swapped().first.y == 4.0)
                            val localDuo: Any = Duo(Vec2(1.0, 2.0), Vec2(3.0, 4.0))
                            check(Geometry.boxedDuo() == localDuo && (Geometry.boxedDuo() as Duo<Vec2>).second.x == 3.0)
                            val reference = Geometry.reference()
                            check(reference.text == "reference" && reference == ReferenceValue("reference"))
                            check(reference.toString() == "ReferenceValue(text=reference)")
                        }
                        """.trimIndent(),
                        includeAddonFixture = true,
                    ),
                )
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.mfvcArtifact")?.let { output ->
                Path.of("$output.addon.cpkt").also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `value class boxes preserve nominal types nullable collections and iteration`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.listOf
                import kotlin.collections.forEach
                interface Marker
                interface Reading : Marker {
                    val id: Int
                    fun read(): Int
                    val sample: Int
                    fun add(amount: Int): Int
                    fun verify(expected: Int)
                    fun toString(prefix: String): String
                    fun combine(other: Engine): Int
                    fun next(): Engine
                    fun doubled(): Int = read() * 2
                }
                interface Source<T> { fun get(): T }
                value class Engine(override val id: Int) : Reading {
                    override fun read(): Int = id
                    override val sample: Int get() = id + 1
                    override fun add(amount: Int): Int = id + amount
                    override fun verify(expected: Int) { check(id == expected) }
                    override fun toString(prefix: String): String = prefix + id
                    override fun combine(other: Engine): Int = id + other.id
                    override fun next(): Engine = Engine(id + 1)
                }
                value class Counter(val id: Int) : Source<Int> {
                    override fun get(): Int = id
                }
                value class Sensor(val id: Int)
                interface Switch { fun enabled(): Boolean }
                value class Enabled(val flag: Boolean) : Switch { override fun enabled(): Boolean = flag }
                interface Character { fun character(): Char }
                value class Letter(val character: Char) : Character { override fun character(): Char = character }
                value class Custom(val code: Int) {
                    override fun toString(): String = "custom:" + code
                }
                class Cell<T>(val value: T)
                fun main() {
                    val explicit: Reading = Engine(5) as Reading
                    check(explicit.read() == 5)
                    val switch: Switch = Enabled(true)
                    check(switch.enabled())
                    val character: Character = Letter('q')
                    check(character.character() == 'q')
                    val reading: Reading = Engine(7)
                    check(reading.id == 7)
                    check(reading.read() == 7)
                    check(reading.sample == 8)
                    check(reading.add(5) == 12)
                    reading.verify(7)
                    check(reading.toString("reading:") == "reading:7")
                    check(reading.combine(Engine(3)) == 10)
                    check(reading.next().id == 8)
                    check(reading.doubled() == 14)
                    check(Engine(3).doubled() == 6)
                    check(reading is Marker)
                    check((reading as Engine).id == 7)
                    val optionalReading: Reading? = Engine(9)
                    check(optionalReading?.read() == 9)
                    check(reading == Engine(7))
                    check(Engine(7) == reading)
                    check(listOf<Reading>(Engine(2), Engine(4))[1].doubled() == 8)
                    val counter: Source<Int> = Counter(11)
                    check(counter.get() == 11)
                    val engines = listOf(Engine(7), Engine(9))
                    var sum = 0
                    engines.forEach { sum += it.id }
                    for (engine in engines) sum += engine.id
                    check(sum == 32)
                    val broad: kotlin.collections.List<Any> = engines
                    check(broad[0] is Engine)
                    check(!(broad[0] is Int))
                    check(!(broad[0] is Sensor))
                    check((broad[0] as Engine).id == 7)
                    check(broad[0] == Engine(7))
                    check(broad[0] != Engine(8))
                    check(broad[0] != Sensor(7))
                    check(broad[0] != 7)
                    check(broad[0].hashCode() == 7)
                    check(broad[0].toString() == "Engine(id=7)")
                    check(Engine(7).toString() == "Engine(id=7)")
                    check("engine:" + Engine(7) == "engine:Engine(id=7)")
                    check(Engine(7).equals(Engine(7)))
                    check(!Engine(7).equals(Sensor(7)))
                    val custom: Any = Custom(3)
                    check(custom.toString() == "custom:3")
                    check(Custom(3).toString() == "custom:3")
                    check(broad.contains(Engine(9)))
                    check(!broad.contains(Sensor(9)))
                    val nullable = listOf<Engine?>(Engine(7), null)
                    check(nullable[0] == Engine(7))
                    check(nullable[1] == null)
                    check((nullable[0] ?: Engine(0)).id == 7)
                    check((nullable[1] ?: Engine(0)).id == 0)
                    val optional: Engine? = Engine(4)
                    check(optional?.id == 4)
                    val anyNullable: Any? = optional
                    check(anyNullable is Engine?)
                    check((anyNullable as Engine).id == 4)
                    check(Cell<Engine?>(optional).value == Engine(4))
                    val mutable = engines as kotlin.collections.MutableList<Engine>
                    mutable.add(Engine(11))
                    check(mutable.removeAt(0).id == 7)
                    check(engines[0].id == 9)
                    val flags = listOf(Enabled(true), Enabled(false))
                    check(flags[0].flag)
                    check(!flags[1].flag)
                    val letters = listOf(Letter('z'), Letter('a'))
                    check(letters[0].character == 'z')
                    val values = listOf<Any>(Enabled(true), Letter('z'), Engine(7), Sensor(7))
                    check(values[0] == Enabled(true))
                    check(values[0] != true)
                    check(values[1] == Letter('z'))
                    check(values[1] != 'z')
                    check((values[0] as Enabled).flag)
                    check((values[1] as Letter).character == 'z')
                    check(values[2] != values[3])
                    var badCast = false
                    try { values[2] as Sensor } catch (error: ClassCastException) { badCast = true }
                    check(badCast)
                    check((Engine(5) as Engine).id == 5)
                    check((Engine(5) as Engine?)?.id == 5)
                    check((null as Engine?) == null)
                    badCast = false
                    try { Engine(7) as Sensor } catch (error: ClassCastException) { badCast = true }
                    check(badCast)
                    val optionalFlag: Enabled? = Enabled(false)
                    check(!(optionalFlag ?: Enabled(true)).flag)
                    val optionalLetter: Letter? = Letter('a')
                    check((optionalLetter ?: Letter('b')).character == 'a')
                    check(values[0].hashCode() == true.hashCode())
                    check(values[1].hashCode() == 'z'.hashCode())
                    check(values[0].toString() == "Enabled(flag=true)")
                    check(values[1].toString() == "Letter(character=z)")
                    val array = arrayOf(Engine(1), Engine(2))
                    array[0] = Engine(3)
                    check(array[0].id == 3)
                    val slots = arrayOf<Engine?>(null, Engine(4))
                    slots[0] = Engine(5)
                    slots[1] = null
                    check(slots[0] == Engine(5))
                    check(slots[1] == null)
                    var index = 0
                    while (index < 4000) {
                        val box: Any = Engine(index)
                        check((box as Engine).id == index)
                        index += 1
                    }
                    check(broad[0] == Engine(9))
                    println("value boxes ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val repeated = adapter.compile(request(source))
            assertContentEquals(bytes, assertNotNull(repeated.artifact, repeated.diagnostics.joinToString()).toByteArray())
            System.getProperty("compukter.vm.valueClassBoxesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `value class boxes share canonical identity across precompiled addon functions`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import fixture.kinetics.Kinetics
                        import fixture.kinetics.KineticSide
                        import kotlin.collections.listOf
                        fun main() {
                            val front = Kinetics.front
                            val side = Kinetics.sideReading(front)
                            check(side.sideIndex() == 0)
                            check(side.nextIndex() == 1)
                            check(side is KineticSide)
                            check((side as KineticSide) == front)
                            val boxed: Any = front
                            val libraryBox = Kinetics.boxSide(front)
                            check(libraryBox is KineticSide)
                            check(Kinetics.isSide(boxed))
                            check(!Kinetics.isSide(0))
                            check(Kinetics.boxedFront() == boxed)
                            check(libraryBox == boxed)
                            check(libraryBox != 0)
                            check((libraryBox as KineticSide) == front)
                            check(Kinetics.optionalSide(boxed) == front)
                            check(listOf<KineticSide?>(Kinetics.optionalSide(boxed), null)[0] == front)
                            check(boxed.toString() == "KineticSide(index=0)")
                            println("addon boxes ok")
                        }
                        """.trimIndent(),
                        includeAddonFixture = true,
                    ),
                )
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.valueClassBoxesArtifact")?.let { output ->
                Path.of("$output.addon.cpkt").also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `peripheral collections retain platform types introduced by covariant bridges`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.redstone.RedstonePort
                        fun main() {
                            val handles = ArrayList<RedstonePort>()
                            handles.add(RedstonePort.named("output"))
                            for (handle in handles) println(handle.front.get())
                        }
                        """.trimIndent(),
                    ),
                )
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `addon scalar handles support typed lists and forEach`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import fixture.kinetics.Kinetics
                        fun main() {
                            val front = Kinetics.front.rotationController()
                            val back = Kinetics.back.rotationController()
                            val handles = listOf(front, back)
                            check(handles.size == 2)
                            handles.forEach { it.setTargetSpeed(32) }
                            for (handle in handles) println(handle.targetSpeed())
                        }
                        """.trimIndent(),
                        includeAddonFixture = true,
                    ),
                )
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `addon libraries share canonical collection specializations with the base platform`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import fixture.kinetics.Kinetics
                        import kotlin.collections.ArrayList
                        fun main() {
                            val values = ArrayList<Int>()
                            values.add(42)
                            try { check(Kinetics.front.speedometer().speed() == 0f) }
                            catch (error: IllegalStateException) { println(error.message ?: "missing") }
                            println(values[0])
                        }
                        """.trimIndent(),
                        includeAddonFixture = true,
                    ),
                )
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `addon fixture typed API and built in timer lower with their own capability descriptors`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.concurrent.Tasks
                import fixture.kinetics.Kinetics

                fun main() {
                    val speedometer = Kinetics.front.speedometer()
                    println(speedometer.speed())
                    println(speedometer.awaitSpeedChange())
                    val stressometer = Kinetics.left.stressometer()
                    println(stressometer.stress())
                    println(stressometer.capacity())
                    stressometer.awaitChange()
                    val controller = Kinetics.back.rotationController()
                    println(controller.targetSpeed())
                    println(controller.setTargetSpeed(32))
                    Tasks.sleepTicks(1)
                }
                """.trimIndent()
            val first = adapter.compile(request(source, includeAddonFixture = true))
            val second = adapter.compile(request(source, includeAddonFixture = true))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            val opcodes = allOpcodes(bytes)

            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            assertEquals(
                10u,
                artifact.capabilities
                    .single { capability ->
                        val module = artifact.modules.first()
                        module.strings[capability.namespace.value.toInt()].toString() == "fixture" &&
                            module.strings[capability.name.value.toInt()].toString() == "fixture"
                    }.operationCount,
            )
            assertEquals(
                1u,
                artifact.capabilities
                    .single { capability ->
                        val module = artifact.modules.first()
                        module.strings[capability.namespace.value.toInt()].toString() == "compukter" &&
                            module.strings[capability.name.value.toInt()].toString() == "timer"
                    }.operationCount,
            )
            assertEquals(11, opcodes.count { it == 0xe9 }, "every blocking capability access must yield its VM task: $opcodes")
            assertTrue(0x35 !in opcodes, "kinetics value classes must not load fields: $opcodes")
        }

    @Test
    fun `Int for loop supplies its generated increment constant`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.redstone.Redstone

                        fun main() {
                            while (true) {
                                for (i in 0..15) {
                                    Redstone.right.set(i)
                                }
                            }
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `ordinary zero argument Unit main lowers deterministically`() =
        withAdapter { adapter ->
            val first = adapter.compile(request("fun main() {}"))
            val second = adapter.compile(request("fun main() {}"))
            assertContentEquals(assertNotNull(first.artifact).toByteArray(), assertNotNull(second.artifact).toByteArray())
            val application = ArtifactReader.read(first.artifact.toByteArray()).modules.single { it.kind == ModuleKind.APPLICATION }
            assertTrue(application.blocks.any { block -> block.instructions == listOf(Instruction.Return(Destination.Unit)) })
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" })
        }

    @Test
    fun `ordinary platform function is linked from its precompiled fragment`() =
        withAdapter { adapter ->
            val result = adapter.compile(request("fun main() { require(true) }"))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val decoded =
                ru.lazyhat.compukters.compiler.artifact.read.ArtifactReader
                    .read(artifact)

            assertTrue(decoded.modules.count { it.kind == ModuleKind.LIBRARY } >= 2)
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `platform scalar companion constants coexist with factory methods without emitting field getters`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.drone.CollectPolicy

                fun main() {
                    val policy = CollectPolicy.register(include = setOf("minecraft:stone"))
                    policy.close()
                    CollectPolicy.ALL.close()
                    CollectPolicy.NONE.close()
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
        }

    @Test
    fun `platform scalar side property lowers without static state`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.redstone.Redstone

                fun main() {
                    Redstone.left
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val opcodes = allOpcodes(artifact)

            assertTrue(0x38 !in opcodes, "platform scalar constant must not read static state: $opcodes")
        }

    @Test
    fun `redstone side set preserves its bounded Int precondition`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.redstone.Redstone

                fun main() {
                    Redstone.left.set(16)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val opcodes = allOpcodes(artifact)

            assertTrue(0xe4 in opcodes, "platform scalar range failure must throw: $opcodes")
            assertTrue(0x13 !in opcodes, "platform scalar range failure must not masquerade as division: $opcodes")
            assertTrue(0x30 in opcodes, "platform scalar range failure must construct IllegalArgumentException: $opcodes")
            System.getProperty("compukter.vm.platformScalarArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `redstone side get remains an ordinary library call`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.redstone.Redstone

                fun main() {
                    Redstone.left.get()
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()

            assertTrue(0x40 in applicationCodeOpcodes(artifact), "computed getter must call its library implementation")
        }

    @Test
    fun `enum entries from enum-only libraries export executable getters`() =
        withAdapter { adapter ->
            val root = createTempDirectory("compukters-enum-library-")
            try {
                root.resolve("fixtureenums/Modes.kt").also { it.parent.createDirectories() }.writeText(
                    "package fixtureenums\nenum class Mode { FIRST, SECOND }\nenum class Empty",
                )
                val base = K2CompilerAdapter.loadPackagedPlatform()
                val contract =
                    AddonContract(
                        "fixtureenums",
                        PlatformModuleId("fixtureenums", "api"),
                        "1.0.0",
                        base.modules.map { it.id },
                        emptyList(),
                        emptyList(),
                    )
                val addon = AddonGuestApiBundleCodec.decode(buildAddonGuestApiBundle(base, root, contract))
                val result =
                    adapter.compile(
                        request(
                            """
                            import fixtureenums.Mode
                            import fixtureenums.Empty
                            fun main() {
                                check(Mode.entries.size == 2)
                                check(Mode.entries[1] === Mode.SECOND)
                                val generic: Enum<*> = Mode.SECOND
                                check(generic.name == "SECOND" && generic.ordinal == 1)
                                check(Mode.FIRST.name == "FIRST" && Mode.FIRST.ordinal == 0)
                                check(Mode.entries === Mode.entries)
                                check(Empty.entries.isEmpty())
                                println("enum-only-entries-ok")
                            }
                            """.trimIndent(),
                            addonOverride = addon,
                        ),
                    )
                val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                System.getProperty("compukter.vm.enumEntriesArtifact")?.let { output ->
                    Path.of("$output.enum-only.cpkt").also { it.parent.createDirectories() }.writeBytes(bytes)
                }
            } finally {
                root.toFile().deleteRecursively()
            }
        }

    @Test
    fun `platform dependencies do not consume guest class specialization budget`() =
        withAdapter { adapter ->
            val source =
                buildString {
                    appendLine("class Box<T>(val value: T)")
                    repeat(256) { appendLine("class Tag$it") }
                    appendLine("fun main() {")
                    repeat(256) { appendLine("Box(Tag$it())") }
                    appendLine("}")
                }
            val result = adapter.compile(request(source))
            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `platform class specialization has its own bounded budget`() =
        withAdapter { adapter ->
            val source =
                buildString {
                    repeat(257) { appendLine("enum class Choice$it { FIRST, SECOND }") }
                    appendLine("fun main() {")
                    repeat(257) { appendLine("check(Choice$it.entries.size == 2)") }
                    appendLine("}")
                }
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any {
                    it.code == "UNSUPPORTED_IR" && "exceeds 1024 platform class variants" in it.message
                },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `class specialization remains bounded for guest projects`() =
        withAdapter { adapter ->
            val source =
                buildString {
                    appendLine("class Box<T>(val value: T)")
                    repeat(257) { appendLine("class Tag$it") }
                    appendLine("fun main() {")
                    repeat(257) { appendLine("Box(Tag$it())") }
                    appendLine("}")
                }
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.code == "UNSUPPORTED_IR" && "exceeds 256 class variants" in it.message })
        }

    @Test
    fun `enum entries preserve ordered singleton references and collection identity`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.redstone.RedstonePort
                import kotlin.enums.EnumEntries
                import fixture.kinetics.FixtureMode
                import fixture.kinetics.EmptyMode
                import fixture.kinetics.Modes

                enum class Choice { FIRST, SECOND, THIRD }
                enum class Empty
                enum class Duplicate { FIRST }
                fun <E : Enum<E>> describe(value: E): String = value.name
                fun erased(value: Enum<*>): Int = value.ordinal
                fun optional(value: Enum<*>?): String? = value?.name

                fun main() {
                    check(Choice.FIRST.name == "FIRST")
                    check(Choice.THIRD.ordinal == 2)
                    check(Duplicate.FIRST.name == Choice.FIRST.name)
                    check(Duplicate.FIRST.ordinal == 0)
                    check(describe(Choice.SECOND) == "SECOND")
                    val base: Enum<Choice> = Choice.SECOND
                    check(base.name == "SECOND" && base.ordinal == 1)
                    check(erased(Choice.THIRD) == 2)
                    check(optional(Choice.FIRST) == "FIRST")
                    check(optional(null) == null)
                    val opaque: Any = Choice.SECOND
                    check(opaque is Enum<*>)
                    check((opaque as Enum<*>).name == "SECOND")
                    for (value in listOf<Enum<*>>(Choice.FIRST, FixtureMode.RUNNING)) {
                        check(value.name.length > 0)
                    }
                    check(RedstonePort.Side.ALL.name == "ALL")
                    check(RedstonePort.Side.BOTTOM.ordinal == 6)
                    check(FixtureMode.RUNNING.name == "RUNNING")
                    check(erased(FixtureMode.STOPPED) == 2)
                    val entries = Choice.entries
                    check(entries === Choice.entries)
                    check(entries.size == 3)
                    check(entries[0] === Choice.FIRST)
                    check(entries[1] === Choice.SECOND)
                    check(entries[2] === Choice.THIRD)
                    check(Choice.SECOND in entries)
                    var count = 0
                    for (entry in entries) {
                        check(entry === entries[count])
                        check(entry.ordinal == count)
                        count += 1
                    }
                    check(count == 3)
                    check(Empty.entries.isEmpty())
                    check(Empty.entries === Empty.entries)
                    check(entries.indexOf(Choice.SECOND) == 1)
                    check(entries.lastIndexOf(Choice.THIRD) == 2)
                    val read: List<Choice> = entries
                    check(read[1] === Choice.SECOND)
                    val universal: List<Any> = entries
                    check(universal[1] === Choice.SECOND)
                    check("absent" !in universal)
                    check(universal.indexOf("absent") == -1)
                    check(universal.lastIndexOf("absent") == -1)
                    var anyCount = 0
                    for (value in universal) {
                        check(value === entries[anyCount])
                        anyCount += 1
                    }
                    check(anyCount == 3)
                    val nullable: List<Choice?> = entries
                    check(nullable[2] === Choice.THIRD && null !in nullable)
                    val nullableAny: List<Any?> = entries
                    check(nullableAny[0] === Choice.FIRST)
                    check(nullableAny.indexOf(null) == -1)
                    val erased: Any = entries
                    check((erased as? MutableList<Choice>) == null)
                    var badIndex = false
                    try { entries[-1] } catch (error: IndexOutOfBoundsException) { badIndex = true }
                    check(badIndex)
                    badIndex = false
                    try { entries[3] } catch (error: IndexOutOfBoundsException) { badIndex = true }
                    check(badIndex)
                    var exhausted = false
                    try { Empty.entries.iterator().next() } catch (error: NoSuchElementException) { exhausted = true }
                    check(exhausted)
                    val sides: EnumEntries<RedstonePort.Side> = RedstonePort.Side.entries
                    check(sides === RedstonePort.Side.entries)
                    check(sides.size == 7)
                    check(sides[0] === RedstonePort.Side.ALL)
                    check(sides[6] === RedstonePort.Side.BOTTOM)
                    check(FixtureMode.entries === Modes.entries())
                    check(FixtureMode.entries.size == 3)
                    check(FixtureMode.entries[1] === FixtureMode.RUNNING)
                    check(EmptyMode.entries === Modes.emptyEntries())
                    check(EmptyMode.entries.isEmpty())
                    var allocations = 0
                    while (allocations < 256) {
                        val bytes = ByteArray(8192)
                        check(bytes.size == 8192)
                        allocations += 1
                    }
                    check(base.name == "SECOND" && base.ordinal == 1)
                    check(Choice.entries[0].name == "FIRST")
                    check(FixtureMode.RUNNING.name == "RUNNING")
                    println("enum-entries-ok")
                }
                """.trimIndent()
            val first = adapter.compile(request(source, includeAddonFixture = true))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val second = adapter.compile(request(source, includeAddonFixture = true))
            assertContentEquals(artifact, assertNotNull(second.artifact, second.diagnostics.joinToString()).toByteArray())
            System.getProperty("compukter.vm.enumEntriesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `guest object subset lowers sealed results data values enum identity and type branches`() =
        withAdapter { adapter ->
            val source =
                """
                sealed interface Result
                data class Exited(val code: Int) : Result
                data class Failed(val reason: Reason, val diagnostic: String) : Result
                enum class Reason { NOT_FOUND, TRAPPED }

                fun exitCode(value: Result?): Int = (value as? Exited)?.code ?: 0

                fun classify(value: Result): Int = when (value) {
                    is Exited -> value.code
                    is Failed -> if (value.reason == Reason.NOT_FOUND) value.diagnostic.length else -1
                }

                fun main() {
                    check(exitCode(Exited(7)) == 7)
                    check(exitCode(Failed(Reason.TRAPPED, "ignored")) == 0)
                    check(exitCode(null) == 0)
                    println(classify(Exited(7)))
                    println(classify(Failed(Reason.NOT_FOUND, "missing")))
                    println(classify(Failed(Reason.TRAPPED, "ignored")))
                    println(Reason.NOT_FOUND == Reason.TRAPPED)
                }
                """.trimIndent()

            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(artifact).modules.single { it.kind == ModuleKind.APPLICATION }
            val typeTags = indexedSectionRecords(artifact, 0x0101).map { it.first().toInt() and 0xff }
            val opcodes = applicationCodeOpcodes(artifact)

            val reasonTypeIndex =
                application.types.indexOfFirst { type ->
                    type is NominalType.Class && application.strings[type.name.value.toInt()].toString() == "Reason"
                }
            val reasonType = assertNotNull(application.types[reasonTypeIndex] as? NominalType.Class)
            val initializerId = assertNotNull(reasonType.initializer)
            val initializer = application.functions[initializerId.value.toInt()]
            val initializerBlocks =
                application.blocks.subList(
                    initializer.firstBlock.value.toInt(),
                    (initializer.firstBlock.value + initializer.blockCount).toInt(),
                )

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertEquals(TypeRef.Local(TypeId.of(reasonTypeIndex.toUInt())), initializer.owner)
            assertTrue(FunctionFlag.STATIC in initializer.flags)
            assertTrue(initializerBlocks.flatMap(Block::instructions).any { it is Instruction.NewObject })
            assertEquals(2, initializerBlocks.flatMap(Block::instructions).count { it is Instruction.StaticSet })
            assertTrue(
                application.functions
                    .filterIndexed { index, _ -> index != initializerId.value.toInt() }
                    .flatMap { function ->
                        application.blocks.subList(
                            function.firstBlock.value.toInt(),
                            (function.firstBlock.value + function.blockCount).toInt(),
                        )
                    }.flatMap(Block::instructions)
                    .none { it is Instruction.StaticSet },
            )
            assertTrue(typeTags.count { it == 3 } >= 5, "source functions, both data constructors, and enum initializer need signatures")
            assertEquals(3, typeTags.count { it == 0 }, "Exited, Failed and Reason classes")
            assertEquals(1, typeTags.count { it == 1 }, "sealed Result interface")
            assertEquals(5, indexedSectionRecords(artifact, 0x0105).size, "three properties and two enum roots")
            setOf(0x26, 0x30, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x40).forEach { opcode ->
                assertTrue(opcode in opcodes, "missing expected guest object opcode 0x${opcode.toString(16)} in $opcodes")
            }
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.objectArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `mutable constructor properties lower to instance field writes`() =
        withAdapter { adapter ->
            val source =
                """
                class Counter(var value: Int) {
                    fun add(amount: Int) { value = value + amount }
                }
                class Holder(var current: Counter)
                class Probe(var order: Int, val holder: Holder) {
                    fun receiver(): Holder {
                        order = order * 10 + 1
                        return holder
                    }
                    fun next(): Counter {
                        order = order * 10 + 2
                        return Counter(90)
                    }
                }
                fun main() {
                    val first = Counter(1)
                    val alias = first
                    val second = Counter(10)
                    alias.add(4)
                    println(first.value)
                    println(second.value)
                    second.value = 7
                    println(second.value)
                    val holder = Holder(first)
                    holder.current = second
                    println(holder.current.value)
                    val probe = Probe(0, holder)
                    probe.receiver().current = probe.next()
                    println(probe.order)
                    println(holder.current.value)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
            assertTrue(application.blocks.flatMap(Block::instructions).any { it is Instruction.FieldSet })
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.mutableFieldsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `class body properties and init blocks lower in construction order`() =
        withAdapter { adapter ->
            val source =
                """
                open class Base(val seed: Int) {
                    var trace = seed
                    init {
                        println("base")
                        trace = trace * 10 + 1
                    }
                }
                class Child(value: Int) : Base(value) {
                    val before = trace
                    init {
                        println("child")
                        trace = trace * 10 + 2
                    }
                    val after = trace
                }
                class Counter(var value: Int) {
                    fun next(): Int {
                        value = value + 1
                        return value
                    }
                }
                fun main() {
                    val counter = Counter(0)
                    val child = Child(counter.next())
                    println(child.before)
                    println(child.after)
                    println(counter.value)
                    val make: (Int) -> Child = ::Child
                    val other = make(4)
                    println(other.before)
                    println(other.after)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.classInitializationArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `computed and custom class accessors lower with backing fields and override dispatch`() =
        withAdapter { adapter ->
            val source =
                """
                class Meter(start: Int) {
                    var raw = start
                    var measured: Int = 0
                        get() = field + raw
                        set(value) { field = value * 2 }
                    val computed: Int get() = measured + 1
                    var twice: Int
                        get() = raw * 2
                        set(value) { raw = value / 2 }
                }
                open class Base {
                    open val signal: Int get() = 1
                    open var state: Int = 0
                        get() = field + 1
                        set(value) { field = value + 1 }
                }
                class Child : Base() {
                    override val signal: Int get() = 2
                    override var state: Int = 0
                        get() = field + 10
                        set(value) { field = value * 2 }
                }
                open class Ancestor { open val inherited: Int get() = 7 }
                class Descendant : Ancestor()
                open class Plain(open var value: Int)
                class Fancy : Plain(1) {
                    override var value: Int = 2
                        get() = field + 20
                        set(next) { field = next * 3 }
                }
                class Probe {
                    var order = 0
                    val meter = Meter(1)
                    fun receiver(): Meter {
                        order = order * 10 + 1
                        return meter
                    }
                    fun next(): Int {
                        order = order * 10 + 2
                        return 4
                    }
                }
                fun main() {
                    val meter = Meter(3)
                    meter.measured = 4
                    println(meter.measured)
                    println(meter.computed)
                    meter.twice = 10
                    println(meter.twice)
                    val base: Base = Base()
                    base.state = 4
                    println(base.state)
                    val child: Base = Child()
                    child.state = 4
                    println(child.state)
                    println(child.signal)
                    println(Descendant().inherited)
                    val plain: Plain = Fancy()
                    plain.value = 4
                    println(plain.value)
                    val probe = Probe()
                    probe.receiver().measured = probe.next()
                    println(probe.order)
                    println(probe.meter.measured)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.propertyAccessorsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `abstract class and interface properties lower to dispatched accessors without fields`() =
        withAdapter { adapter ->
            val source =
                """
                abstract class Counter {
                    abstract var value: Int
                    abstract val label: Int
                    fun increment() { value = value + 1 }
                }
                class Backed(override var value: Int) : Counter() {
                    override val label: Int get() = value * 10
                }
                interface Reading {
                    val magnitude: Int
                    var stamp: Int
                }
                class Device(var raw: Int) : Reading {
                    override val magnitude: Int get() = raw * 2
                    override var stamp: Int = 0
                }
                class Adapted : Reading {
                    var state = 0
                    override val magnitude: Int get() = state * 3
                    override var stamp: Int
                        get() = state
                        set(value) { state = value + 1 }
                }
                fun main() {
                    val counter: Counter = Backed(2)
                    println(counter.value)
                    counter.increment()
                    println(counter.value)
                    println(counter.label)
                    val reading: Reading = Device(4)
                    println(reading.magnitude)
                    reading.stamp = 7
                    println(reading.stamp)
                    val adapted: Reading = Adapted()
                    adapted.stamp = 5
                    println(adapted.stamp)
                    println(adapted.magnitude)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
            val counter =
                application.types.filterIsInstance<NominalType.Class>().single { type ->
                    application.strings[type.name.value.toInt()].toString() == "Counter"
                }
            val reading =
                application.types.filterIsInstance<NominalType.Interface>().single { type ->
                    application.strings[type.name.value.toInt()].toString() == "Reading"
                }
            assertEquals(0u, counter.fieldCount)
            assertEquals(3u, reading.methodCount)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.abstractPropertiesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `interface defaults lower to methods and computed accessors`() =
        withAdapter { adapter ->
            val source =
                """
                interface Root {
                    fun seed(): Int = 1
                    val amount: Int get() = seed() * 10
                }
                interface Branch : Root {
                    override fun seed(): Int = 2
                }
                class Box : Branch
                class Custom : Branch {
                    override fun seed(): Int = 3
                    override val amount: Int get() = seed() * 100
                }
                interface Sink {
                    var signal: Int
                        get() = 1
                        set(value) { println(value) }
                }
                class Device : Sink
                fun main() {
                    val box: Root = Box()
                    println(box.seed())
                    println(box.amount)
                    val custom: Root = Custom()
                    println(custom.seed())
                    println(custom.amount)
                    val device: Sink = Device()
                    println(device.signal)
                    device.signal = 7
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
            val root =
                application.types.filterIsInstance<NominalType.Interface>().single { type ->
                    application.strings[type.name.value.toInt()].toString() == "Root"
                }
            val sink =
                application.types.filterIsInstance<NominalType.Interface>().single { type ->
                    application.strings[type.name.value.toInt()].toString() == "Sink"
                }
            assertEquals(2u, root.methodCount)
            assertEquals(2u, sink.methodCount)
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.interfaceDefaultsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `qualified interface super calls use direct default bodies`() =
        withAdapter { adapter ->
            val source =
                """
                interface Base {
                    fun base(): Int = 10
                    val value: Int get() = base() + 1
                    var signal: Int
                        get() = 0
                        set(value) { println(value + 100) }
                }
                class Child : Base {
                    override fun base(): Int = super<Base>.base() + 2
                    override val value: Int get() = super<Base>.value + 3
                    override var signal: Int
                        get() = super<Base>.signal + 4
                        set(value) { super<Base>.signal = value + 1 }
                }
                interface Ancestor { fun inherited(): Int = 20 }
                interface Middle : Ancestor
                class Descendant : Middle {
                    override fun inherited(): Int = super<Middle>.inherited() + 1
                }
                fun main() {
                    val child: Base = Child()
                    println(child.base())
                    println(child.value)
                    println(child.signal)
                    child.signal = 5
                    println(Descendant().inherited())
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
            assertTrue(application.blocks.flatMap(Block::instructions).any { it is Instruction.Call })
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.interfaceSuperArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `qualified interface super call requires a concrete body`() =
        withAdapter { adapter ->
            val source =
                """
                interface Base { fun value(): Int }
                class Child : Base {
                    override fun value(): Int = super<Base>.value()
                }
                fun main() { println(Child().value()) }
                """.trimIndent()
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `primary constructor defaults preserve argument order and earlier parameters`() =
        withAdapter { adapter ->
            val source =
                """
                fun mark(value: Int): Int { println(value); return value }
                class Packet(
                    val first: Int = mark(1),
                    val second: Int = first + mark(2),
                    var third: Int = mark(3),
                ) {
                    init { println(first * 100 + second * 10 + third) }
                }
                fun main() {
                    val one = Packet(third = mark(30), first = mark(10))
                    val two = Packet()
                    val factory: (Int, Int, Int) -> Packet = ::Packet
                    factory(4, 5, 6)
                    println(one.second)
                    one.third = 99
                    println(one.third)
                    println(two.third)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.constructorDefaultsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `unsupported omitted constructor default publishes no artifact`() =
        withAdapter { adapter ->
            val source = "class Box(val value: Any = object {})\nfun main() { Box() }"
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.code == "UNSUPPORTED_IR" }, result.diagnostics.toString())
        }

    @Test
    fun `generic identity specializes primitive and reference calls`() =
        withAdapter { adapter ->
            val source =
                """
                fun <T> identity(value: T): T = value
                fun <T> forward(value: T): T = identity(value)
                fun main() {
                    println(forward(42))
                    println(forward<String>("hello"))
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val artifact = ArtifactReader.read(bytes)
            val module = artifact.modules.first()
            val signatures = module.types.filterIsInstance<NominalType.Function>()
            assertTrue(signatures.any { it.parameters == listOf(ValueType.I32) && it.result == ValueType.I32 })
            assertTrue(signatures.any { it.parameters.singleOrNull() is ValueType.Ref && it.result is ValueType.Ref })
            System.getProperty("compukter.vm.genericFunctionsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `generic cell specializes field layout and preserves aliases`() =
        withAdapter { adapter ->
            val source =
                """
                fun <T> identity(value: T): T = Wrapper(value).read()
                class Wrapper<T>(val value: T) {
                    fun read(): T = unwrap(value)
                }
                fun <T> unwrap(value: T): T = Payload(value).value
                class Payload<T>(val value: T)
                class Cell<T>(var value: T) {
                    fun replace(next: T) { value = identity(next) }
                }
                fun main() {
                    val number = Cell(7)
                    val alias = number
                    alias.replace(42)
                    println(number.value)
                    val text = Cell<String>("first")
                    text.value = "before"
                    text.replace("second")
                    println(text.value)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            val artifact = ArtifactReader.read(bytes)
            val fields = artifact.modules.first().fields
            assertTrue(fields.any { it.type == ValueType.I32 })
            assertTrue(fields.any { it.type is ValueType.Ref })
            System.getProperty("compukter.vm.genericCellArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `generic interface dispatch retains concrete Int and reference types`() =
        withAdapter { adapter ->
            val source =
                """
                interface Reader<out T> { fun read(): T }
                class Cell<T>(val value: T) : Reader<T> {
                    override fun read(): T = value
                }
                fun readNumber(reader: Reader<Int>): Int = reader.read()
                fun main() {
                    val number: Reader<Int> = Cell(7)
                    require(number.read() == 7)
                    val text: Reader<String> = Cell("hello")
                    require(text.read() == "hello")
                    println(readNumber(number))
                    println(text.read())
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
            assertTrue(application.blocks.flatMap(Block::instructions).any { it is Instruction.CallInterface })
            System.getProperty("compukter.vm.genericInterfaceArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `read only lists retain typed Int String and guest references`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.emptyList
                import kotlin.collections.listOf

                class Token(val name: String)
                class Counter(var value: Int) {
                    fun next(): Int { value += 1; return value }
                }
                fun main() {
                    val numbers = listOf(7, 9)
                    val alias = numbers
                    println(numbers.size)
                    println(numbers[1])
                    println(alias == numbers)
                    val empty = emptyList<Int>()
                    println(empty.size)
                    println(listOf<Int>().size)
                    val words = listOf("first", "second")
                    println(words[0])
                    val tokens = listOf(Token("red"), Token("blue"))
                    println(tokens[1].name)
                    val counter = Counter(0)
                    val ordered = listOf(counter.next(), counter.next())
                    println(ordered[0])
                    println(ordered[1])
                    println(counter.value)
                    var total = 0
                    for (number in numbers) { total += number }
                    println(total)
                    for (word in words) { println(word) }
                    for (number in empty) { println(number) }
                    val mutableNumbers = numbers as kotlin.collections.MutableList<Int>
                    mutableNumbers.add(4)
                    require(numbers.size == 3 && numbers[2] == 4)
                    val arrayList = numbers as kotlin.collections.ArrayList<Int>
                    arrayList[0] = 10
                    require(numbers[0] == 10)
                    val mutableWords = words as kotlin.collections.MutableList<String>
                    mutableWords.add("third")
                    require(words.size == 3 && words[2] == "third")
                    val mutableTokens = tokens as kotlin.collections.MutableList<Token>
                    val token = Token("green")
                    mutableTokens.add(token)
                    require(tokens[2] === token)
                    val otherEmpty = emptyList<Int>()
                    val mutableEmpty = empty as kotlin.collections.MutableList<Int>
                    mutableEmpty.add(5)
                    require(empty[0] == 5 && otherEmpty.isEmpty())
                    require((listOf<Int>() as kotlin.collections.ArrayList<Int>).isEmpty())
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val decoded = ArtifactReader.read(bytes)
            val application = decoded.modules.single { it.kind == ModuleKind.APPLICATION }
            val intList =
                application.types.filterIsInstance<NominalType.Class>().single { type ->
                    application.strings[type.name.value.toInt()].toString() == "kotlin.collections.ArrayList<Int>"
                }
            val backingType = application.fields[intList.fieldStart.toInt()].type as ValueType.Ref
            val backingImport = application.imports[(backingType.type as TypeRef.Imported).id.value.toInt()]
            assertEquals("kotlin.IntArray", application.strings[backingImport.targetName.value.toInt()].toString())
            val intGet =
                application.functions
                    .subList(intList.methodStart.toInt(), (intList.methodStart + intList.methodCount).toInt())
                    .single { function ->
                        application.strings[function.name.value.toInt()].toString() == "get" &&
                            (application.types[(function.signature as TypeRef.Local).id.value.toInt()] as NominalType.Function).result ==
                            ValueType.I32
                    }
            val intGetSignature = application.types[(intGet.signature as TypeRef.Local).id.value.toInt()] as NominalType.Function
            assertEquals(ValueType.I32, intGetSignature.result)
            val start = intGet.firstBlock.value.toInt()
            val listRead = application.blocks.subList(start, start + intGet.blockCount.toInt()).flatMap(Block::instructions)
            assertTrue(listRead.any { it is Instruction.ArrayLoad })
            assertTrue(listRead.none { it is Instruction.CallInterface })
            System.getProperty("compukter.vm.listArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `list Int covariance to Any preserves the list and boxes reads`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.List
                import kotlin.collections.Collection
                import kotlin.collections.Iterable
                import kotlin.collections.Iterator
                import kotlin.collections.all
                import kotlin.collections.any
                import kotlin.collections.contains
                import kotlin.collections.emptyList
                import kotlin.collections.indexOf
                import kotlin.collections.isNotEmpty
                import kotlin.collections.lastIndexOf
                import kotlin.collections.listOf
                import kotlin.collections.none

                data class Token(val name: String)
                class Custom(val code: Int) {
                    override fun equals(other: Any?): Boolean = other is Custom && code == other.code
                    override fun hashCode(): Int = code
                }
                class SearchProbe(val code: Int) {
                    var calls: Int = 0
                    override fun equals(other: Any?): Boolean {
                        calls = calls + 1
                        return other is SearchProbe && code == other.code
                    }
                    override fun hashCode(): Int = code
                }
                class TwoNumbers : Iterable<Int> {
                    override fun iterator(): Iterator<Int> = TwoNumbersIterator()
                }
                class TwoNumbersIterator : Iterator<Int> {
                    var nextValue: Int = 1
                    override fun hasNext(): Boolean = nextValue <= 2
                    override fun next(): Int {
                        val value = nextValue
                        nextValue += 1
                        return value
                    }
                }
                class TwoNumbersCollection : Collection<Int> {
                    override val size: Int get() = 2
                    override fun isEmpty(): Boolean = false
                    override fun contains(element: Int): Boolean = element == 1 || element == 2
                    override fun iterator(): Iterator<Int> = TwoNumbersIterator()
                }
                class TwoNumbersList : List<Int> {
                    override val size: Int get() = 2
                    override fun isEmpty(): Boolean = false
                    override fun contains(element: Int): Boolean = indexOf(element) >= 0
                    override fun get(index: Int): Int {
                        require(index == 0 || index == 1)
                        return index + 1
                    }
                    override fun indexOf(element: Int): Int =
                        if (element == 1) 0 else if (element == 2) 1 else -1
                    override fun lastIndexOf(element: Int): Int = indexOf(element)
                    override fun iterator(): Iterator<Int> = TwoNumbersIterator()
                }
                fun main() {
                    val numbers: List<Int> = listOf(7, 9)
                    val all: List<Any> = numbers
                    println(all === numbers)
                    println(numbers[0])
                    val first: Any = all[0]
                    println(first is Int)
                    println(first as Int)
                    println(all.size)
                    for (element in all) { println(element as Int) }
                    val words: List<String> = listOf("word")
                    val broad: List<Any> = words
                    println(broad === words)
                    println(broad[0] === words[0])
                    for (element in broad) { println(element === words[0]) }
                    val tokens: List<Token> = listOf(Token("owned"))
                    val objects: List<Any> = tokens
                    println(objects[0] === tokens[0])
                    val word = "mixed"
                    val token = Token("same")
                    val mixed: List<Any> = listOf<Any>(7, word, token)
                    println(mixed.size)
                    println(mixed[0] is Int)
                    println(mixed[0] as Int)
                    println(mixed[0] === mixed[0])
                    println(mixed[1] === word)
                    println(mixed[2] === token)
                    for (element in mixed) { println(element is Int) }
                    println(emptyList<Any>().size)
                    val anotherBox = listOf<Any>(7)[0]
                    val otherBox = listOf<Any>(8)[0]
                    val anotherWord: Any = word.substring(0, 2) + word.substring(2, word.length)
                    val anotherToken: Any = Token("same")
                    val differentToken: Any = Token("different")
                    require(!(mixed[0] === anotherBox))
                    require(!(mixed[1] === anotherWord))
                    require(mixed[0] == anotherBox)
                    require(mixed[0].equals(anotherBox))
                    require(mixed[0] != otherBox)
                    require(mixed[0] == 7)
                    require(7 == mixed[0])
                    require(mixed[1] == anotherWord)
                    require(mixed[0] != mixed[1])
                    require(mixed[2] == token)
                    require(mixed[2] == anotherToken)
                    require(mixed[2] != differentToken)
                    val custom: Any = Custom(4)
                    val matchingCustom: Any = Custom(4)
                    require(custom == matchingCustom)
                    require(Token("same") == Token("same"))
                    require(Token("same") != Token("different"))
                    require(Custom(4) == Custom(4))
                    require(7 in numbers)
                    require(8 !in numbers)
                    require(numbers.indexOf(9) == 1)
                    require(listOf(7, 9, 7).indexOf(7) == 0)
                    require(numbers.indexOf(8) == -1)
                    require(!numbers.isEmpty())
                    require(numbers.isNotEmpty())
                    require(emptyList<Int>().isEmpty())
                    require(!emptyList<Any>().isNotEmpty())
                    require(listOf(7, 9, 7).lastIndexOf(7) == 2)
                    require(numbers.lastIndexOf(8) == -1)
                    require(7 in all)
                    require(all.indexOf(9) == 1)
                    require(all.lastIndexOf(7) == 0)
                    require(all.isNotEmpty())
                    val repeated: List<Any> = listOf<Any>(7, 9, 7)
                    require(repeated.lastIndexOf(7) == 2)
                    require("word" in words)
                    require(words.indexOf("missing") == -1)
                    require(listOf("word", "other", "word").lastIndexOf("word") == 2)
                    require(Token("owned") in tokens)
                    require(objects.indexOf(Token("owned")) == 0)
                    require(mixed.indexOf(Token("same")) == 2)
                    require(mixed.lastIndexOf(Token("same")) == 2)
                    require(Custom(4) in listOf(Custom(4)))
                    require(emptyList<Int>().indexOf(1) == -1)
                    require(emptyList<Int>().lastIndexOf(1) == -1)
                    val storedProbe = SearchProbe(5)
                    val searchedProbe = SearchProbe(5)
                    val probes = listOf(storedProbe)
                    require(probes.indexOf(searchedProbe) == 0)
                    require(searchedProbe in probes)
                    require(searchedProbe.calls == 2)
                    require(storedProbe.calls == 0)
                    val lastStoredProbe = SearchProbe(5)
                    val lastSearchedProbe = SearchProbe(5)
                    require(listOf(storedProbe, lastStoredProbe).lastIndexOf(lastSearchedProbe) == 1)
                    require(lastSearchedProbe.calls == 1)
                    require(lastStoredProbe.calls == 0)
                    var visits = 0
                    require(numbers.any { value -> visits += 1; value == 7 })
                    require(visits == 1)
                    visits = 0
                    require(!numbers.any { value -> visits += 1; value == 8 })
                    require(visits == 2)
                    visits = 0
                    require(!numbers.all { value -> visits += 1; value == 7 })
                    require(visits == 2)
                    visits = 0
                    require(!numbers.none { value -> visits += 1; value == 7 })
                    require(visits == 1)
                    require(numbers.all { value -> value > 0 })
                    require(numbers.none { value -> value < 0 })
                    visits = 0
                    val empty = emptyList<Int>()
                    require(!empty.any { visits += 1; true })
                    require(empty.all { visits += 1; false })
                    require(empty.none { visits += 1; true })
                    require(visits == 0)
                    require(all.all { value -> value is Int })
                    require(mixed.any { value -> value is String })
                    require(!mixed.all { value -> value is Int })
                    require(!mixed.none { value -> value is String })
                    val iterableNumbers: Iterable<Int> = numbers
                    require(iterableNumbers.any { value -> value == 9 })
                    require(iterableNumbers.all { value -> value > 0 })
                    val iterableAll: Iterable<Any> = all
                    require(iterableAll.none { value -> value is String })
                    require(7 in iterableAll)
                    require(iterableAll.indexOf(9) == 1)
                    val customIterable: Iterable<Int> = TwoNumbers()
                    require(customIterable.any { value -> value == 2 })
                    require(customIterable.all { value -> value > 0 })
                    require(customIterable.none { value -> value > 2 })
                    require(2 in customIterable)
                    require(3 !in customIterable)
                    require(customIterable.indexOf(2) == 1)
                    require(customIterable.lastIndexOf(1) == 0)
                    val repeatedIterable: Iterable<Int> = listOf(7, 9, 7)
                    require(repeatedIterable.indexOf(7) == 0)
                    require(repeatedIterable.lastIndexOf(7) == 2)
                    val collectionNumbers: Collection<Int> = numbers
                    require(collectionNumbers.size == 2)
                    require(!collectionNumbers.isEmpty())
                    require(collectionNumbers.isNotEmpty())
                    require(9 in collectionNumbers)
                    val collectionAll: Collection<Any> = collectionNumbers
                    require(7 in collectionAll)
                    require("missing" !in collectionAll)
                    val collectionWords: Collection<Any> = words
                    require("word" in collectionWords)
                    require(7 !in collectionWords)
                    require(emptyList<Int>().isEmpty())
                    val customCollection: Collection<Int> = TwoNumbersCollection()
                    require(customCollection.size == 2)
                    require(!customCollection.isEmpty())
                    require(customCollection.isNotEmpty())
                    require(2 in customCollection)
                    require(customCollection.indexOf(2) == 1)
                    val customList: List<Int> = TwoNumbersList()
                    require(customList.size == 2)
                    require(customList[1] == 2)
                    require(customList.indexOf(2) == 1)
                    require(customList.lastIndexOf(2) == 1)
                    require(customList.indexOf(3) == -1)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.listAnyArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `primitive lists preserve storage mutation nullable and Any views`() =
        withAdapter { adapter ->
            val cases =
                listOf(
                    Triple("Boolean", "true", "false"),
                    Triple("Byte", "(-128).toByte()", "127.toByte()"),
                    Triple("Short", "(-32768).toShort()", "32767.toShort()"),
                    Triple("Char", "'x'", "'y'"),
                    Triple("Int", "-1", "1"),
                    Triple("Long", "-1L", "1L"),
                    Triple("Float", "-1.0f", "1.0f"),
                    Triple("Double", "-1.0", "1.0"),
                    Triple("UByte", "255u.toUByte()", "0u.toUByte()"),
                    Triple("UShort", "65535u.toUShort()", "0u.toUShort()"),
                    Triple("UInt", "4294967295u", "0u"),
                    Triple("ULong", "18446744073709551615uL", "0uL"),
                )
            cases.chunked(3).forEachIndexed { batch, entries ->
                val floating = entries.any { it.first == "Float" }
                val source =
                    buildString {
                        appendLine("import kotlin.collections.*")
                        appendLine(
                            """
                            fun <T> genericEqual(left: T, right: T): Boolean = left == right
                            fun <T> primitiveLists(value: T, other: T) {
                                val list = ArrayList<T>(0)
                                var index = 0
                                while (index < 25) { list.add(value); index++ }
                                val read: List<T> = list
                                val any: List<Any?> = read
                                val nullable: List<T?> = read
                                require(read.size == 25 && genericEqual(read[24], value))
                                require(genericEqual(nullable[0], value) && any[0] == (value as Any?))
                                list.add(1, other)
                                require(genericEqual(list.set(1, value), other))
                                require(list.indexOf(value) == 0 && list.lastIndexOf(value) == 25 && list.contains(value))
                                require(genericEqual(list.removeAt(1), value) && list.remove(value))
                                val iterator = list.iterator()
                                require(genericEqual(iterator.next(), value)); iterator.remove()
                                val readonly = listOf(value, other)
                                require(readonly.size == 2 && genericEqual(readonly[1], other))
                            require(genericEqual(readonly.first(), value))
                            require(genericEqual(readonly.first { genericEqual(it, other) }, other))
                            require(emptyList<T>().firstOrNull() == null)
                            val filtered = readonly.filter { genericEqual(it, value) }
                            require(filtered.size == 1 && genericEqual(filtered[0], value))
                            val mapped = readonly.map { it }
                            require(mapped.size == 2 && genericEqual(mapped[1], other))
                                val nulls = ArrayList<T?>(0)
                                nulls.add(value); nulls.add(null)
                                val nullAny: List<Any?> = nulls
                                require(nullAny[0] == (value as Any?) && nullAny[1] == null && nulls.remove(null))
                                list.clear()
                                require(any.isEmpty() && nullable.isEmpty() && list.isEmpty())
                            }
                            """.trimIndent(),
                        )
                        if (floating) {
                            appendLine(
                                """
                                fun floatingListEquality() {
                                    require(genericEqual(Float.NaN, Float.NaN) && genericEqual(Double.NaN, Double.NaN))
                                    require(!genericEqual(0.0f, -0.0f) && !genericEqual(0.0, -0.0))
                                    val floats = ArrayList<Float>()
                                    floats.add(Float.NaN); floats.add(0.0f); floats.add(-0.0f)
                                    require(floats.indexOf(Float.NaN) == 0 && floats.indexOf(-0.0f) == 2 && floats.indexOf(0.0f) == 1)
                                    require(floats.contains(Float.NaN) && floats.remove(-0.0f) && floats.lastIndexOf(0.0f) == 1)
                                    val doubles = listOf(Double.NaN, 0.0, -0.0)
                                    require(doubles.indexOf(Double.NaN) == 0 && doubles.indexOf(-0.0) == 2)
                                }
                                """.trimIndent(),
                            )
                        }
                        appendLine("fun main() {")
                        entries.forEach { (name, value, other) ->
                            appendLine("primitiveLists<$name>($value, $other)")
                            appendLine("val local$name = ArrayList<$name?>(1)")
                            appendLine("local$name.add($value)")
                            appendLine("require((local$name[0] ?: $other) == $value)")
                            appendLine("local$name[0] = $other")
                            appendLine("require((local$name[0] ?: $value) == $other)")
                        }
                        if (floating) appendLine("floatingListEquality()")
                        appendLine("}")
                    }
                val result = adapter.compile(request(source))
                val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                val decoded = ArtifactReader.read(bytes)
                entries.forEach { (name, _, _) ->
                    val app = decoded.modules.single { it.kind == ModuleKind.APPLICATION }
                    val list =
                        app.types.filterIsInstance<NominalType.Class>().single { type ->
                            app.strings[type.name.value.toInt()].toString() == "kotlin.collections.ArrayList<$name>"
                        }
                    val backing = app.fields[list.fieldStart.toInt()].type as ValueType.Ref
                    val imported = app.imports[(backing.type as TypeRef.Imported).id.value.toInt()]
                    assertEquals("kotlin.${name}Array", app.strings[imported.targetName.value.toInt()].toString())
                }
                System.getProperty("compukter.vm.mutableListArtifact")?.let { output ->
                    Path
                        .of(output)
                        .resolveSibling("primitive-lists-$batch.cpkt")
                        .also { it.parent.createDirectories() }
                        .writeBytes(bytes)
                }
            }
        }

    @Test
    fun `collection value semantics compare specializations entries and live views`() =
        withAdapter { adapter ->
            for (fixture in listOf(
                "main",
                "maps",
                "nested",
                "map-values",
                "set-nested",
                "keys",
                "custom",
                "value-types",
                "self",
                "callbacks",
                "library",
            )) {
                val source =
                    repositoryFile(
                        "modules/common/compiler-k2/src/test/resources/kotlin/collection-semantics/$fixture.kt",
                    ).readText()
                val result = adapter.compile(request(source, includeAddonFixture = fixture == "library"))
                val bytes = assertNotNull(result.artifact, "$fixture: ${result.diagnostics.joinToString()}").toByteArray()
                assertContentEquals(
                    bytes,
                    assertNotNull(adapter.compile(request(source, includeAddonFixture = fixture == "library")).artifact).toByteArray(),
                )
                System.getProperty("compukter.vm.collectionSemanticsArtifact")?.let { output ->
                    val path = Path.of(output)
                    val target = if (fixture == "main") path else path.resolveSibling("collection-$fixture.cpkt")
                    target.also { it.parent.createDirectories() }.writeBytes(bytes)
                }
            }
        }

    @Test
    fun `collection read adapters are absent from source API`() =
        withAdapter { adapter ->
            val result = adapter.compile(request("fun main() { listOf(1).readSize() }"))
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.code == "UNRESOLVED_REFERENCE" }, result.diagnostics.toString())
            val protocol = adapter.compile(request("fun main() { val hidden: kotlin.collections.ListRead? = null }"))
            assertNull(protocol.artifact, "Internal collection read protocols must not be source-visible")
            assertTrue(protocol.diagnostics.isNotEmpty())
        }

    @Test
    fun `collection value semantics preserve all scalar families and floating boxes`() =
        withAdapter { adapter ->
            val cases =
                listOf(
                    Triple("Boolean", "true", "false"),
                    Triple("Byte", "(-128).toByte()", "127.toByte()"),
                    Triple("Short", "(-32768).toShort()", "32767.toShort()"),
                    Triple("Char", "'x'", "'y'"),
                    Triple("Int", "-1", "1"),
                    Triple("Long", "-1L", "1L"),
                    Triple("Float", "Float.NaN", "-0.0f"),
                    Triple("Double", "Double.NaN", "-0.0"),
                    Triple("UByte", "255u.toUByte()", "0u.toUByte()"),
                    Triple("UShort", "65535u.toUShort()", "0u.toUShort()"),
                    Triple("UInt", "4294967295u", "0u"),
                    Triple("ULong", "18446744073709551615uL", "0uL"),
                )
            cases.chunked(2).forEachIndexed { batch, entries ->
                val source =
                    """
                    class GenericEquality<T> { fun same(left: T, right: T): Boolean = left == right }
                    fun <T> verify(first: T, second: T) {
                        val typed = listOf(first, second)
                        val universal = listOf<Any?>(first, second)
                        check(typed == universal && universal == typed)
                        check(typed.hashCode() == universal.hashCode())
                        check(typed.toString() == universal.toString())
                        check(listOf(first, null) == listOf<Any?>(first, null))
                        val typedSet = setOf(first, second)
                        val universalSet = setOf<Any?>(second, first)
                        check(typedSet == universalSet && universalSet == typedSet)
                        check(typedSet.hashCode() == universalSet.hashCode())
                        val typedMap = mapOf(first to second)
                        val universalMap = mapOf<Any?, Any?>(first to second)
                        check(typedMap == universalMap && universalMap == typedMap)
                        check(typedMap.hashCode() == universalMap.hashCode())
                        check(typedMap.toString() == universalMap.toString())
                        check(typedMap.entries == universalMap.entries)
                    }
                    fun main() {
                        ${entries.joinToString("\n") { (type, first, second) -> "verify<$type>($first, $second)" }}
                        ${if (entries.any { it.first == "Float" }) {
                        """
                            check(GenericEquality<Float>().same(Float.NaN, 0f / 0f))
                            check(GenericEquality<Double>().same(Double.NaN, 0.0 / 0.0))
                            check(!GenericEquality<Float>().same(-0.0f, 0.0f))
                            check(!GenericEquality<Double>().same(-0.0, 0.0))
                            val floats = mutableMapOf(Float.NaN to 1)
                            check(floats.put(0f / 0f, 2) == 1 && floats.size == 1)
                            check(floats[Float.NaN] == 2 && floats.remove(0f / 0f) == 2)
                            val doubles = mutableMapOf(Double.NaN to 1)
                            check(doubles.put(0.0 / 0.0, 2) == 1 && doubles.size == 1)
                            check(doubles[Double.NaN] == 2 && doubles.remove(0.0 / 0.0) == 2)
                            check(listOf(Float.NaN) == listOf(Float.NaN))
                            check(listOf(Double.NaN) == listOf(Double.NaN))
                            check(listOf(-0.0f) != listOf(0.0f))
                            check(listOf(-0.0) != listOf(0.0))
                            check(setOf(-0.0f) != setOf(0.0f))
                            check(setOf(-0.0) != setOf(0.0))
                            check(mapOf(Float.NaN to Double.NaN) == mapOf(Float.NaN to Double.NaN))
                            check(mapOf(-0.0f to 1) != mapOf(0.0f to 1))
                        """
                    } else {
                        ""
                    }}
                        println("collection scalars ok")
                    }
                    """.trimIndent()
                val result = adapter.compile(request(source))
                val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                System.getProperty("compukter.vm.collectionSemanticsArtifact")?.let { output ->
                    Path
                        .of(
                            output,
                        ).resolveSibling("collection-scalars-$batch.cpkt")
                        .also { it.parent.createDirectories() }
                        .writeBytes(bytes)
                }
            }
        }

    @Test
    fun `hash maps and sets preserve collisions nulls mutation and live views`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*

                object Calls { var hashes: Int = 0 }
                class Key(val id: Int) {
                    override fun hashCode(): Int {
                        if (id == -1) throw IllegalStateException("hash")
                        Calls.hashes += 1
                        return -1
                    }
                    override fun equals(other: Any?): Boolean {
                        if (id == -2) throw IllegalArgumentException("equals")
                        return other is Key && id == other.id
                    }
                }
                fun <K, V> store(map: MutableMap<K, V>, key: K, value: V) { map[key] = value }
                fun main() {
                    val map = HashMap<Key?, String?>(0)
                    val view: Map<Key?, String?> = map
                    val keys = view.keys
                    val values = view.values
                    val entries = view.entries
                    check(map.isEmpty() && !map.containsKey(null))
                    check(map.put(null, null) == null && map.containsKey(null))
                    check(map.put(null, "null key") == null && map.size == 1)
                    var index = 0
                    while (index < 80) { store(map, Key(index), "v" + index); index += 1 }
                    check(Calls.hashes == 80)
                    val numeric = HashMap<Key, Int>(4)
                    val original = Key(7)
                    store(numeric, original, 1)
                    val live = numeric.entries.iterator().next()
                    val before = Calls.hashes
                    store(numeric, Key(7), 2)
                    check(Calls.hashes == before + 1 && live.key === original && live.value == 2)
                    check(numeric.put(Key(7), 3) == 2 && live.value == 3 && numeric.size == 1)
                    check(map.size == 81 && keys.size == 81 && entries.size == 81)
                    check(map[Key(79)] == "v79" && Key(5) in view)
                    check(map.put(Key(5), "changed") == "v5" && map.size == 81)
                    check(values.contains("changed") && !values.contains("v5"))
                    val snapshot = view.toMap()
                    val more = snapshot.toMutableMap()
                    more.putAll(more)
                    more.clear()
                    more.putAll(snapshot)
                    val valuesCopy = values.toMutableSet()
                    val unique = valuesCopy.toSet()
                    check(!valuesCopy.addAll(valuesCopy))
                    check(valuesCopy.removeAll(valuesCopy) && valuesCopy.isEmpty())
                    check(map.remove(Key(40)) == "v40" && !map.containsKey(Key(40)))
                    check(map.remove(Key(40)) == null)
                    var hashFailed = false
                    try { map.put(Key(-1), "broken") } catch (e: IllegalStateException) { hashFailed = true }
                    var equalsFailed = false
                    try { map.put(Key(-2), "broken") } catch (e: IllegalArgumentException) { equalsFailed = true }
                    check(hashFailed && equalsFailed && map.size == 80)
                    var count = 0
                    for (entry in entries) { check(keys.contains(entry.key)); count += 1 }
                    check(count == 80)
                    count = 0
                    for ((key, value) in view) { check(view.containsKey(key) && view[key] == value); count += 1 }
                    check(view.isNotEmpty() && count == 80)
                    val entry = entries.iterator().next()
                    check(entries.contains(entry))
                    val writableEntry = entry as MutableMap.MutableEntry<Key?, String?>
                    writableEntry.setValue("entry edit")
                    check(map[entry.key] == "entry edit")
                    val iterator = keys.iterator()
                    check(iterator.hasNext())
                    val key = iterator.next()
                    map[key] = "replacement"
                    iterator.next()
                    map.put(Key(100), "new")
                    var invalidated = false
                    try { iterator.next() } catch (e: IllegalStateException) { invalidated = true }
                    check(invalidated)
                    map.clear()
                    check(keys.isEmpty() && values.isEmpty() && entries.isEmpty())
                    check(snapshot.size == 81 && more.size == 81 && more[null] == "null key")
                    check(unique.contains("changed") && snapshot[Key(5)] == "changed")
                    val set = HashSet<Key?>(0)
                    val read: Set<Key?> = set
                    check(set.add(null) && !set.add(null))
                    index = 0
                    while (index < 80) { check(set.add(Key(index))); index += 1 }
                    check(!set.add(Key(10)) && read.size == 81 && Key(10) in read)
                    check(set.remove(Key(10)) && !set.remove(Key(10)))
                    count = 0
                    for (element in read) { count += 1 }
                    check(count == 80)
                    check(read.fold(0) { total, element -> total + if (element == null) 0 else 1 } == 79)
                    val removing = set.iterator()
                    var removed = 0
                    while (removing.hasNext()) { removing.next(); removing.remove(); removed += 1 }
                    check(removed == 80 && set.isEmpty())
                    var invalidRemove = false
                    try { removing.remove() } catch (e: IllegalStateException) { invalidRemove = true }
                    check(invalidRemove)
                    var exhausted = false
                    try { removing.next() } catch (e: NoSuchElementException) { exhausted = true }
                    check(exhausted)
                    val pairs = listOf("a" to 3, "b" to 8, "a" to 5)
                    val combined = pairs.toMap()
                    check(combined.size == 2 && combined["a"] == 5)
                    val wider = HashMap<String, Any?>()
                    wider["keep"] = null
                    check(combined.toMap(wider) === wider && wider["a"] == 5 && wider.containsKey("keep"))
                    val numbers = mutableSetOf(1, 2, 3)
                    check(numbers.retainAll(listOf(2, 3)) && numbers.removeAll(listOf(2)))
                    val wideSet = HashSet<Any?>()
                    check(numbers.toCollection(wideSet) === wideSet && wideSet.contains(3))
                    val records = listOf("abc", "x", "def")
                    val byLength = records.associateBy { it.length }
                    check(byLength.size == 2 && byLength[3] == "def")
                    check(records.associateWith { it.length }["x"] == 1)
                    check(records.associate { it to it.length }["abc"] == 3)
                    check(listOf(2, 1, 2, 3, 1).distinct() == listOf(2, 1, 3))
                    println("hash collections ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output -> Path.of(output).writeBytes(bytes) }
        }

    @Test
    fun `hash collection factories preserve arguments pairs and defaults`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*

                object Calls { var order: Int = 0; var hashes: Int = 0; var defaults: Int = 0; var receivers: Int = 0; var keys: Int = 0 }
                class Key(val id: Int) {
                    override fun hashCode(): Int {
                        check(Calls.order == 123)
                        Calls.hashes += 1
                        return 0
                    }
                    override fun equals(other: Any?): Boolean = other is Key && id == other.id
                }
                fun argumentFailure(): Pair<Key, String> { throw IllegalArgumentException("argument") }
                fun entry(index: Int, id: Int, value: String): Pair<Key, String> {
                    Calls.order = Calls.order * 10 + index
                    check(Calls.hashes == 0)
                    return Key(id) to value
                }
                class Box(val value: Int)
                fun receiver(map: MutableMap<Int, Int>): MutableMap<Int, Int> { Calls.receivers += 1; return map }
                fun key(): Int { Calls.keys += 1; return 4 }
                fun early(map: MutableMap<Int, Int>): Int {
                    map.getOrPut(9) { return 41 }
                    return 0
                }
                fun main() {
                    val map = mapOf(entry(1, 7, "old"), entry(2, 8, "other"), entry(3, 7, "new"))
                    check(map.size == 2 && map[Key(7)] == "new" && Calls.hashes == 4)
                    Calls.order = 0; Calls.hashes = 0
                    var argumentFailed = false
                    try { mapOf(entry(1, 7, "a"), argumentFailure()) }
                    catch (e: IllegalArgumentException) { argumentFailed = true }
                    check(argumentFailed && Calls.order == 1 && Calls.hashes == 0)
                    check(mapOf<Int, Int>().isEmpty())
                    check(mutableMapOf<Int, Int>().isEmpty())
                    check(setOf<Int?>().isEmpty() && mutableSetOf<Int?>().isEmpty())
                    val nullable = mutableMapOf<String?, Int?>(null to null, "a" to 3, "a" to 4)
                    check(nullable.size == 2 && nullable.containsKey(null) && nullable["a"] == 4)
                    check(nullable.getOrPut("a") { Calls.defaults += 1; 99 } == 4 && Calls.defaults == 0)
                    check(nullable.getOrPut(null) { Calls.defaults += 1; 8 } == 8 && nullable[null] == 8)
                    check(nullable.getOrPut("nil") { Calls.defaults += 1; null } == null)
                    check(nullable.getOrPut("nil") { Calls.defaults += 1; null } == null && Calls.defaults == 3)
                    val ints = mutableMapOf(1 to 2)
                    check(early(ints) == 41 && !ints.containsKey(9))
                    check(receiver(ints).getOrPut(key()) { 70 } == 70 && Calls.receivers == 1 && Calls.keys == 1)
                    val fallback: () -> Int = { 77 }
                    check(ints.getOrPut(5, fallback) == 77)
                    check(ints.getOrPut(2) { ints[2] = 50; 60 } == 60 && ints[2] == 60)
                    var failed = false
                    try { ints.getOrPut(3) { throw IllegalArgumentException("default") } }
                    catch (e: IllegalArgumentException) { failed = true }
                    check(failed && !ints.containsKey(3))
                    val box = Box(7)
                    val pair = Pair(5, box)
                    val (number, same) = pair
                    check(number == 5 && same === box)
                    check(pair == (5 to box) && pair.hashCode() == 31 * 5 + box.hashCode())
                    check(pair.copy(first = 8, second = box).first == 8)
                    check((1 to "x").toString() == "(1, x)")
                    val set = mutableSetOf<Int?>(null, 1, 1)
                    check(set.size == 2 && set.contains(null) && set.add(2))
                    println("hash factories ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output ->
                Path.of("$output.factories.cpkt").writeBytes(bytes)
            }
        }

    @Test
    fun `hash collection factories preserve value classes and generic forwarding`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                value class DeviceId(val value: Int)
                value class Point(val x: Int, val label: String)
                class Box(val value: Int)
                fun <K, V> create(key: K, value: V): MutableMap<K, V> = mutableMapOf(key to value)
                fun <T> unique(value: T): Set<T> = setOf(value, value)
                fun main() {
                    val box = Box(7)
                    val valuePair = DeviceId(7) to Point(2, "p")
                    check(valuePair.first == DeviceId(7) && valuePair.second == Point(2, "p"))
                    val devices = mutableMapOf(DeviceId(7) to box, DeviceId(7) to box)
                    check(devices.size == 1 && devices[DeviceId(7)] === box)
                    check(create(DeviceId(8), Point(3, "q"))[DeviceId(8)] == Point(3, "q"))
                    check(unique(DeviceId(7)).size == 1)
                    check(setOf(Point(1, "a"), Point(1, "a")).size == 1)
                    val typed: Any = 7 to "a"
                    val universal: Any = Pair<Any?, Any?>(7, "a")
                    check(typed == universal && universal == typed && typed.hashCode() == universal.hashCode())
                    check(Pair<Int?, String?>(null, null).hashCode() == 0)
                    check(Pair<Int?, String?>(null, null).toString() == "(null, null)")
                    check((Float.NaN to 1) == (Float.NaN to 1))
                    check((0f to 1) != (-0f to 1))
                    val nominal: Any = DeviceId(7) to "a"
                    check(nominal != typed)

                    println("hash factory values ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output ->
                Path.of("$output.factory-values.cpkt").writeBytes(bytes)
            }
        }

    @Test
    fun `hash collection inventory example compiles and executes`() =
        withAdapter { adapter ->
            val sources = ProjectSnapshotLoader.loadSourceSet(repositoryFile("examples/inventory-report"), WorkerLimits())
            val input = sources.sources.map { it.path.value to it.content.toByteArray().decodeToString() }
            val result = adapter.compile(request(input, WorkerLimits()))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output ->
                Path.of("$output.inventory.cpkt").writeBytes(bytes)
            }
        }

    @Test
    fun `hash collection Pair API executes without collection construction`() =
        withAdapter { adapter ->
            val source =
                """
                value class Point(val x: Int, val label: String)
                fun main() {
                    val pair = 7 to Point(2, "p")
                    val (number, point) = pair
                    check(number == 7 && point == Point(2, "p"))
                    check(pair.copy(8, point).first == 8)
                    val typed: Any = 7 to "a"
                    val universal: Any = Pair<Any?, Any?>(7, "a")
                    check(typed == universal && typed.hashCode() == universal.hashCode())
                    check((1 to "x").toString() == "(1, x)")
                    println("pair ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output ->
                Path.of("$output.pair.cpkt").writeBytes(bytes)
            }
        }

    @Test
    fun `hash collections support all twelve primitive families`() =
        withAdapter { adapter ->
            val cases =
                listOf(
                    Triple("Boolean", "false", "true"),
                    Triple("Char", "'a'", "'b'"),
                    Triple("Byte", "1.toByte()", "2.toByte()"),
                    Triple("Short", "1.toShort()", "2.toShort()"),
                    Triple("Int", "1", "2"),
                    Triple("Long", "1L", "2L"),
                    Triple("Float", "1f", "2f"),
                    Triple("Double", "1.0", "2.0"),
                    Triple("UByte", "1u.toUByte()", "2u.toUByte()"),
                    Triple("UShort", "1u.toUShort()", "2u.toUShort()"),
                    Triple("UInt", "1u", "2u"),
                    Triple("ULong", "1uL", "2uL"),
                )
            for ((batch, group) in cases.chunked(2).withIndex()) {
                val statements =
                    group
                        .mapIndexed { index, (type, first, second) ->
                            """
                            val built$index = mutableMapOf($first to $second, $first to $first)
                            check(built$index.size == 1 && built$index[$first] == $first)
                            check(built$index.getOrPut($second) { $second } == $second)
                            check(setOf($first, $first, $second).size == 2)
                            check(mutableSetOf($first, $second).remove($first))
                            val map$index = HashMap<$type, $type>(0)
                            check(map$index.put($first, $second) == null)
                            check(map$index[$first] == $second)
                            check(map$index[$second] != $first)
                            check(map$index.put($first, $first) == $second && map$index.size == 1)
                            check((map$index.put($first, $second) ?: $second) == $first)
                            check((map$index.put($first, $first) ?: $first) == $second)
                            check(map$index.keys.iterator().next() == $first)
                            check(map$index.values.iterator().next() == $first)
                            check(map$index.entries.iterator().next().value == $first)
                            check(map$index.remove($first) == $first && map$index.isEmpty())
                            val set$index = HashSet<$type>(0)
                            check(set$index.add($first) && !set$index.add($first) && set$index.add($second))
                            check(set$index.iterator().next() in set$index)
                            check(set$index.remove($first) && set$index.size == 1)
                            """.trimIndent()
                        }.joinToString("\n")
                val result = adapter.compile(request("import kotlin.collections.*\nfun main() {\n$statements\n}"))
                val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output ->
                    Path.of(output).resolveSibling("hash-scalars-$batch.cpkt").writeBytes(bytes)
                }
            }
        }

    @Test
    fun `primitive collection reads avoid intermediate objects only for proven receivers`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                class Cell(val value: Int)
                fun fast(key: Int): Int {
                    val map = mutableMapOf<Int, Int>()
                    return map[key] ?: 5
                }
                fun aliasAfterWrite(key: Int): Int {
                    val map = mutableMapOf<Int, Int>()
                    val first = map
                    val second = first
                    map[0] = 3
                    return second[key] ?: 5
                }
                fun knownReferences(value: Cell): Cell? {
                    val table = mutableMapOf<Int, Cell>()
                    table[1] = value
                    return table[1]
                }
                fun widened(): Boolean {
                    val items: List<Int?> = listOf(1, 2)
                    return items.contains(null)
                }
                fun unknownWrite(map: MutableMap<Int, Int>, key: Int) { map[key] = 2 }
                fun rebound(other: MutableMap<Int, Int>, change: Boolean) {
                    var table = mutableMapOf<Int, Int>()
                    if (change) table = other
                    table[0] = 7
                }
                fun knownLookup(map: MutableMap<Int, Int>, key: Int): Int = map[key] ?: 5
                fun knownCaller(key: Int): Int {
                    val table = mutableMapOf<Int, Int>()
                    val read = table
                    return knownLookup(read, key)
                }
                fun dynamicCaller(table: MutableMap<Int, Int>): Int = knownLookup(table, 0)
                fun recoveredRead(other: MutableMap<Int, Int>, key: Int): Int {
                    var table = other
                    if (key == 0) table = mutableMapOf<Int, Int>() else table = mutableMapOf<Int, Int>()
                    return knownLookup(table, key)
                }
                fun mixedLoop(other: MutableMap<Int, Int>, count: Int): Int {
                    var table = mutableMapOf<Int, Int>()
                    var n = 0
                    var result = 0
                    while (n < count) {
                        result += table[0] ?: 5
                        table = other
                        n++
                    }
                    return result
                }
                fun linearRead(key: Int): Int {
                    var table = mutableMapOf<Int, Int>()
                    val before = knownLookup(table, key)
                    table = mutableMapOf<Int, Int>()
                    return before + knownLookup(table, key)
                }
                fun branchRead(key: Int): Int {
                    var table = mutableMapOf<Int, Int>()
                    if (key == 0) table = mutableMapOf<Int, Int>()
                    return knownLookup(table, key)
                }
                fun loopRead(key: Int): Int {
                    var table = mutableMapOf<Int, Int>()
                    var n = 0
                    while (n < key) {
                        table = mutableMapOf<Int, Int>()
                        n++
                    }
                    return table[key] ?: 5
                }
                fun stableCaller(key: Int): Int {
                    var table = mutableMapOf<Int, Int>()
                    var view = table
                    var read = view
                    table[0] = 4
                    return knownLookup(read, key)
                }
                fun joinedCaller(key: Int): Int {
                    val left = mutableMapOf<Int, Int>()
                    val right = mutableMapOf<Int, Int>()
                    var table = if (key == 0) left else right
                    return knownLookup(table, key)
                }
                fun mixedCaller(other: MutableMap<Int, Int>, choose: Boolean): Int {
                    val own = mutableMapOf<Int, Int>()
                    var table = if (choose) own else other
                    return table[0] ?: 5
                }
                fun unknown(map: Map<Int, Int>, key: Int): Int = map[key] ?: 5
                fun nullable(map: HashMap<Int, Int?>, key: Int): Int = map[key] ?: 5
                fun read(cell: Cell?): Int = cell?.value ?: 5
                fun replace(map: HashMap<Int, Int>, key: Int): Int = map.put(key, 1) ?: 5
                fun unproven(map: MutableMap<Int, Int>, key: Int): Int = map.put(key, 1) ?: 5
                fun choose(x: Long): Long? = if (x > 0L) x * 3L else null
                fun forward(x: Long): Long? = choose(x)
                fun consume(x: Long): Long = forward(x) ?: -1L
                fun keep(x: Long): Long? = forward(x)
                fun existing(x: Long?): Long? = x
                fun observe(x: Long?): Long = existing(x) ?: -1L
                fun recursive(x: Int): Int? = if (x == 0) 1 else recursive(x - 1)
                fun bounded(x: Int): Int = recursive(x) ?: 0
                fun main() {
                    val numbers = HashMap<Int, Int>()
                    check(replace(numbers, 1) == 5 && unproven(numbers, 1) == 1)
                    check(consume(4L) == 12L && observe(keep(-2L)) == -1L && bounded(2) == 1)
                    val list = ArrayList<Int>()
                    list.add(4)
                    check(list.set(0, fast(2)) == 4)
                    check(aliasAfterWrite(0) == 3 && aliasAfterWrite(1) == 5)
                    check(knownReferences(Cell(4))?.value == 4)
                    check(!widened())
                    unknownWrite(numbers, 3)
                    rebound(numbers, true)
                    check(numbers[0] == 7 && numbers[3] == 2)
                    check(recoveredRead(numbers, 1) == 5 && mixedLoop(numbers, 2) == 12)
                    check(linearRead(1) == 10 && branchRead(1) == 5 && loopRead(1) == 5)
                    check(stableCaller(0) == 4 && joinedCaller(1) == 5)
                    check(mixedCaller(numbers, false) == 7 && dynamicCaller(numbers) == 7)
                    check(knownCaller(0) == 5)
                    val map = HashMap<Int, Int?>()
                    check(list[0] == 5 && read(Cell(3)) == 3 && nullable(map, 1) == 5)
                    check(unknown(mapOf(1 to 2), 1) == 2)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val app = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }

            fun body(name: String): List<Instruction> {
                val function = app.functions.single { app.strings[it.name.value.toInt()].toString() == name }
                val start = function.firstBlock.value.toInt()
                return app.blocks.subList(start, start + function.blockCount.toInt()).flatMap(Block::instructions)
            }
            // The list setter itself reaches the typed array, without dispatching to the storage interface.
            assertTrue(
                app.functions.any { function ->
                    if (app.strings[function.name.value.toInt()].toString() != "set") return@any false
                    val start = function.firstBlock.value.toInt()
                    val code = app.blocks.subList(start, start + function.blockCount.toInt()).flatMap(Block::instructions)
                    code.any { it is Instruction.ArrayStore } && code.none { it is Instruction.CallInterface }
                },
            )
            assertTrue(body("replace").none { it is Instruction.FieldGet && it.field is FieldRef.Imported })
            assertTrue(body("replace").any { it is Instruction.ArrayLoad })
            assertTrue(body("unproven").any { it is Instruction.CallInterface })
            assertTrue(body("consume").none { it is Instruction.Call || it is Instruction.NewObject || it is Instruction.FieldGet })
            assertTrue(body("keep").any { it is Instruction.Call })
            assertTrue(body("observe").any { it is Instruction.Call })
            assertTrue(body("bounded").any { it is Instruction.Call })
            assertTrue(body("fast").none { it is Instruction.CallInterface })
            assertTrue(body("fast").any { it is Instruction.FieldGet && it.field is FieldRef.Local })
            val lookup = body("aliasAfterWrite")
            for (known in listOf(lookup, body("knownReferences"))) {
                assertTrue(known.none { it is Instruction.CallInterface || it is Instruction.IsType })
            }
            assertTrue(body("widened").any { it is Instruction.CallInterface })
            for (unknown in listOf(body("unknownWrite"), body("rebound"))) {
                assertTrue(unknown.any { it is Instruction.IsType })
                assertTrue(unknown.any { it is Instruction.CallInterface })
            }
            assertTrue(lookup.any { it is Instruction.FieldGet && it.field is FieldRef.Local })
            assertTrue(body("knownCaller").none { it is Instruction.CallInterface })
            assertTrue(body("knownCaller").any { it is Instruction.FieldGet && it.field is FieldRef.Local })
            for (name in listOf("stableCaller", "joinedCaller", "linearRead", "branchRead", "loopRead", "recoveredRead")) {
                val instructions = body(name)
                assertTrue(instructions.none { it is Instruction.CallInterface }, name)
                assertTrue(instructions.none { it is Instruction.FieldGet && it.field is FieldRef.Imported }, name)
                assertTrue(instructions.any { it is Instruction.FieldGet && it.field is FieldRef.Local }, name)
            }
            assertTrue(body("mixedLoop").any { it is Instruction.CallInterface })
            assertTrue(body("mixedCaller").any { it is Instruction.CallInterface })
            assertTrue(body("dynamicCaller").any { it is Instruction.Call })
            assertTrue(body("knownLookup").any { it is Instruction.CallInterface })
            assertTrue(body("unknown").any { it is Instruction.CallInterface })
            assertTrue(body("nullable").any { it is Instruction.FieldGet && it.field is FieldRef.Imported })
            assertTrue(body("read").none { it is Instruction.NewObject })
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
        }

    @Test
    fun `hash collections preserve primitive and nullable storage`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                class Probe(var calls: Int) {
                    fun next(): Int { calls += 1; return calls }
                }
                class Cell(val value: Int)
                fun lookupOrReturn(map: HashMap<Int, Int>, key: Int): Int {
                    val number = map[key] ?: return -1
                    return number * 2
                }
                fun select(flag: Boolean, x: Int): Int? {
                    if (!flag) return null
                    return if (x < 0) null else x
                }
                fun forward(flag: Boolean, x: Int): Int? = select(flag, x)
                fun fallback(probe: Probe, flag: Boolean): Int {
                    try {
                        return forward(flag, probe.next()) ?: return -probe.next()
                    } finally {
                        probe.next()
                    }
                }
                fun combine(first: Int, second: Int): Int {
                    val scale = 100
                    return first * scale + second
                }
                fun snapshot(first: Int, probe: Probe): Int? {
                    if (first < 0) return null
                    return combine(first, probe.next())
                }
                fun guarded(probe: Probe): Int? {
                    try { return probe.next() } finally { probe.next() }
                }
                fun lookup(values: MutableMap<Int, Int>, key: Int): Int = values[key] ?: -1
                fun escaping(key: Int): Int? {
                    var table = mutableMapOf<Int, Int>()
                    table[1] = 1234
                    return table[key]
                }
                fun reassignedReads(pick: Boolean) {
                    val left = mutableMapOf<Int, Int>()
                    val right = mutableMapOf<Int, Int>()
                    left[0] = 8
                    right[0] = 12
                    var changing = left
                    val value = changing[if (pick) { changing = right; 0 } else 0] ?: -1
                    check(value == 8 && lookup(changing, 0) == (if (pick) 12 else 8))
                    var current = left
                    val original = current
                    if (pick) current = right
                    check(lookup(current, 0) == (if (pick) 12 else 8))
                    current[0] = 16
                    check(lookup(original, 0) == (if (pick) 8 else 16))
                    var i = 0
                    while (i < 2) {
                        check(lookup(current, 0) == (if (i == 0) 16 else 22))
                        current = left
                        current[0] = 22
                        i++
                    }
                    check(current === original && (current[0] ?: 0) == 22)
                }
                fun stableReads(first: Boolean) {
                    var left = mutableMapOf<Int, Int>()
                    val right = mutableMapOf<Int, Int>()
                    val probe = Probe(0)
                    var table = if (first) left else right
                    var alias = table
                    left[1] = 9
                    right[1] = 11
                    check(lookup(alias, probe.next()) == (if (first) 9 else 11))
                    check((table[1] ?: probe.next()) == (if (first) 9 else 11) && probe.calls == 1)
                    alias[1] = 13
                    check(lookup(table, 1) == 13 && (table[0] ?: probe.next()) == 2)
                    var target = left
                    val replace = { target = right }
                    val old = target
                    replace()
                    check(target === right && old === left)
                    check(lookup(target, 1) == (if (first) 11 else 13))
                    var i = 0
                    while (i < 2) {
                        if (i == 1) target = left
                        check(target === (if (i == 0) right else left))
                        i++
                    }
                }
                fun main() {
                    check(escaping(1) == 1234 && escaping(0) == null)
                    reassignedReads(true)
                    reassignedReads(false)
                    stableReads(true)
                    stableReads(false)
                    val calls = Probe(0)
                    check(fallback(calls, true) == 1 && calls.calls == 2)
                    check(fallback(calls, false) == -4 && calls.calls == 5)
                    check((guarded(calls) ?: 0) == 6 && calls.calls == 7)
                    val updates = mutableMapOf<Int, Int>()
                    check((updates.put(calls.next(), calls.next()) ?: calls.next()) == 10 && calls.calls == 10)
                    check((updates.put(8, calls.next()) ?: calls.next()) == 9 && calls.calls == 11)
                    check((snapshot(calls.calls, calls) ?: -1) == 1112 && calls.calls == 12)
                    check(updates[8] == 11)
                    val probe = Probe(0)
                    val exact = mutableMapOf<Int, Int>()
                    val reader = exact
                    exact[1] = 0
                    check((reader[probe.next()] ?: probe.next()) == 0 && probe.calls == 1)
                    check((exact[probe.next()] ?: probe.next()) == 3 && probe.calls == 3)
                    val collision = HashMap<Int, Int>(4)
                    collision[1] = 10
                    collision[5] = 20
                    check((collision[1] ?: -1) == 10 && (collision[5] ?: -1) == 20)
                    collision.remove(1)
                    check((collision[1] ?: -1) == -1 && (collision[5] ?: -1) == 20)
                    check(lookupOrReturn(collision, 1) == -1 && lookupOrReturn(collision, 5) == 40)
                    val cells = mutableMapOf<Int, Cell>()
                    cells[2] = Cell(40)
                    check((cells[2]?.value ?: probe.next()) == 40 && probe.calls == 3)
                    check((cells[3]?.value ?: probe.next()) == 4 && probe.calls == 4)
                    val ints: MutableMap<Int, Int> = HashMap<Int, Int>(0)
                    check(ints.put(7, 8) == null && ints.put(7, 9) == 8 && ints[7] == 9)
                    check(ints.remove(7) == 9 && ints.isEmpty())
                    val nullable = HashMap<String, Int?>()
                    nullable["a"] = null
                    check(nullable.containsKey("a") && nullable["a"] == null && (nullable["a"] ?: 9) == 9)
                    nullable["a"] = 42
                    check(nullable["a"] == 42)
                    val floats = HashSet<Float>()
                    check(floats.add(Float.NaN)) { "first NaN" }
                    check(!floats.add(0f / 0f)) { "duplicate NaN" }
                    check(floats.add(0f)) { "positive zero" }
                    check(floats.add(-0f)) { "negative zero" }
                    check(floats.size == 3) { "Float set cardinality" }
                    check(emptyMap<Int, Int>().isEmpty() && emptySet<Float>().isEmpty())
                    println("hash primitive storage ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output ->
                Path.of("$output.primitives.cpkt").writeBytes(bytes)
            }
        }

    @Test
    fun `hash collections preserve nominal value class keys`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                value class DeviceId(val value: Int)
                value class Position(val x: Int, val label: String)
                fun main() {
                    val typed = HashMap<DeviceId, String>()
                    typed[DeviceId(7)] = "first"
                    check(typed.put(DeviceId(7), "second") == "first" && typed.size == 1)
                    check(typed[DeviceId(7)] == "second")
                    val positions = HashSet<Position>()
                    check(positions.add(Position(2, "a")))
                    check(!positions.add(Position(2, "a")) && positions.add(Position(2, "b")))
                    val mixed = HashMap<Any?, String>()
                    mixed[DeviceId(7)] = "device"
                    mixed[7] = "int"
                    mixed[Position(2, "a")] = "position"
                    mixed[null] = "null"
                    check(mixed.size == 4 && mixed[DeviceId(7)] == "device" && mixed[7] == "int")
                    check(mixed[Position(2, "a")] == "position" && mixed[null] == "null")
                    val nullable = HashSet<DeviceId?>()
                    check(nullable.add(null) && !nullable.add(null))
                    check(nullable.add(DeviceId(7)) && !nullable.add(DeviceId(7)))
                    check(nullable.remove(DeviceId(7)) && nullable.size == 1)
                    println("hash value classes ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output -> Path.of("$output.values.cpkt").writeBytes(bytes) }
        }

    @Test
    fun `mutable hash collections remain invariant`() =
        withAdapter { adapter ->
            for (source in listOf(
                "val values: MutableSet<Int> = HashSet<Int>(); val invalid: MutableSet<Any> = values",
                "val values: MutableMap<String, Int> = HashMap<String, Int>(); val invalid: MutableMap<String, Any> = values",
            )) {
                val result = adapter.compile(request("import kotlin.collections.*\nfun main() { $source }"))
                assertNull(result.artifact)
                assertTrue(result.diagnostics.any { it.severity.name == "ERROR" })
            }
        }

    @Test
    fun `hash collections retain ordinary heap quota failures`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                fun main(args: Array<String>) {
                    if (args[0] == "negative-map") { HashMap<Int, Int>(-1); return }
                    if (args[0] == "negative-set") { HashSet<Int>(-1); return }
                    if (args[0] == "overflow-capacity") { HashMap<Int, Int>(Int.MAX_VALUE); return }
                    val map = HashMap<Int, Int>(0)
                    var index = 0
                    while (index < 100000) { map[index] = index; index += 1 }
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.hashCollectionsArtifact")?.let { output -> Path.of("$output.failure.cpkt").writeBytes(bytes) }
        }

    @Test
    fun `hash collection unsupported widening reports a target diagnostic`() =
        withAdapter { adapter ->
            for (source in listOf(
                "val values: Set<Int> = HashSet<Int>(); val invalid: Set<Any> = values",
                "val values: Map<String, Int> = HashMap<String, Int>(); val invalid: Map<String, Any> = values",
                "val values = HashSet<Int>(); val invalid: Collection<Any> = values",
            )) {
                val result = adapter.compile(request("import kotlin.collections.*\nfun main() { $source }"))
                assertNull(result.artifact)
                assertTrue(
                    result.diagnostics.any { it.code == "UNSUPPORTED_IR" && "type argument widening" in it.message },
                    result.diagnostics.toString(),
                )
            }
        }

    @Test
    fun `mutable ArrayList preserves growth mutation and read only views`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*

                class Item(val value: Int)
                fun <T> append(list: MutableList<T>, value: T) { list.add(value) }
                fun grow(target: MutableList<Int>): Int {
                    target.add(12)
                    return 17
                }
                fun privateLoop(): Int {
                    val list = ArrayList<Int>(32)
                    list.add(1)
                    list.add(2)
                    var i = 0
                    var sum = 0
                    while (i < list.size) {
                        list[i] = list[i] + 4
                        sum += list[i]
                        i++
                    }
                    return sum
                }
                fun aliasLoop(): Int {
                    val list = ArrayList<Int>(8)
                    list.add(3)
                    list.add(7)
                    val alias = list
                    var i = 0
                    var sum = 0
                    while (i < list.size) {
                        sum += list[i]
                        alias.clear()
                        i++
                    }
                    return sum
                }
                fun mutateLoop(): Int {
                    val list = ArrayList<Int>(1)
                    list.add(3)
                    var i = 0
                    var sum = 0
                    while (i < list.size) {
                        sum += list[i]
                        if (i == 0) list.add(7)
                        i += 1
                    }
                    return sum
                }
                fun scalarNumbers() {
                    val numbers = ArrayList<Int?>(0)
                    numbers.add(Int.MIN_VALUE)
                    numbers.add(3)
                    var calls = 0
                    var i = 0
                    while (i < numbers.size) {
                        numbers[i] = (numbers[i] ?: calls++) + 1
                        i++
                    }
                    require((numbers[0] ?: calls++) == Int.MIN_VALUE + 1)
                    require((numbers.set(1, Int.MAX_VALUE) ?: calls++) == 4)
                    require((numbers.removeAt(1) ?: calls++) == Int.MAX_VALUE && calls == 0)
                }
                fun mixedNumbers() {
                    val numbers = ArrayList<Int?>(0)
                    var i = 0
                    while (i < 3) {
                        numbers.add(if (i == 1) null else if (i == 0) Int.MIN_VALUE else Int.MAX_VALUE)
                        i++
                    }
                    var calls = 0
                    var index = 0
                    require((numbers[index++] ?: calls++) == Int.MIN_VALUE)
                    require((numbers[index++] ?: calls++) == 0)
                    require((numbers[index++] ?: calls++) == Int.MAX_VALUE)
                    require(index == 3 && calls == 1)
                    numbers[0] = null
                    numbers.add(0, -1)
                    require((numbers.set(1, 0) ?: calls++) == 1)
                    require((numbers.removeAt(0) ?: calls++) == -1)
                    require((numbers[0] ?: calls++) == 0 && calls == 2)
                    numbers.clear()
                    var caught = false
                    try { require((numbers[0] ?: calls++) == 0) } catch (e: IllegalArgumentException) { caught = true }
                    require(caught && calls == 2)
                }
                fun readNumber(numbers: ArrayList<Int?>, index: Int): Int = numbers[index] ?: 0
                fun forwardRead(numbers: ArrayList<Int?>, index: Int): Int = readNumber(numbers, index)
                fun writeNumber(numbers: ArrayList<Int?>, index: Int, value: Int) { numbers[index] = value }
                fun forwardWrite(numbers: ArrayList<Int?>, index: Int, value: Int) { writeNumber(numbers, index, value) }
                fun sameList(a: ArrayList<Int?>): ArrayList<Int?> = a
                fun relayList(a: ArrayList<Int?>): ArrayList<Int?> = sameList(a)
                fun returnedList() {
                    val numbers = ArrayList<Int?>(2)
                    val view = relayList(numbers)
                    val copy = sameList(view)
                    numbers.add(3)
                    view.add(7)
                    var i = 0
                    var sum = 0
                    while (i < numbers.size) {
                        copy[i] = 2 * (view[i] ?: 0)
                        sum += numbers[i] ?: 0
                        i++
                    }
                    require(sum == 20)
                }
                fun resizeReturnedList() {
                    val numbers = ArrayList<Int?>(2)
                    val view = sameList(numbers)
                    numbers.add(3)
                    numbers.add(7)
                    var i = 0
                    var sum = 0
                    while (i < numbers.size) {
                        sum += numbers[i] ?: 0
                        view.clear()
                        i++
                    }
                    require(sum == 3 && numbers.size == 0)
                }
                fun clearAndReturn(a: ArrayList<Int?>): ArrayList<Int?> {
                    a.clear()
                    return a
                }
                fun chooseList(a: ArrayList<Int?>): ArrayList<Int?> =
                    if (a.size == 0) ArrayList<Int?>(2) else a
                fun observableReturns() {
                    val a = ArrayList<Int?>(2)
                    val other = chooseList(a)
                    other.add(7)
                    require(a.size == 0 && other.size == 1)
                    val cleared = clearAndReturn(other)
                    require(cleared.size == 0 && other.size == 0)
                    val copy = sameList(a)
                    val capture = { copy.size }
                    a.add(42)
                    require(capture() == 1 && copy === a)
                }
                fun throughCalls() {
                    val numbers = ArrayList<Int?>(0)
                    val view = numbers
                    numbers.add(3)
                    view.add(7)
                    var i = 0
                    var sum = 0
                    while (i < numbers.size) {
                        forwardWrite(view, i, 2 * forwardRead(numbers, i))
                        sum += forwardRead(view, i)
                        i++
                    }
                    require(sum == 20)
                    var n = 0
                    writeNumber(numbers, n++, n++)
                    require(n == 2 && readNumber(numbers, 0) == 1)
                }
                fun incrementPresent(a: ArrayList<Int?>, i: Int): Int {
                    return (a[i] ?: return -7) + 1
                }
                fun helperExits() {
                    val numbers = ArrayList<Int?>(2)
                    numbers.add(null)
                    numbers.add(3)
                    require(incrementPresent(numbers, 0) == -7)
                    require(incrementPresent(numbers, 1) == 4)
                    var next = 0
                    writeNumber(numbers, value = next++, index = next++)
                    require(next == 2 && incrementPresent(numbers, 1) == 1)
                    var caught = false
                    try { writeNumber(numbers, next++, next++) } catch (e: IllegalArgumentException) { caught = true }
                    require(caught && next == 4)
                }
                fun checkSize(a: ArrayList<Int>) {
                    val actual = a.size
                    require(actual == 2)
                }
                fun checkThrough(a: ArrayList<Int>) { checkSize(a) }
                fun checkedLoop() {
                    val list = ArrayList<Int>(2)
                    val view = list
                    list.add(5)
                    list.add(6)
                    var i = 0
                    var sum = 0
                    while (i < list.size) {
                        checkThrough(view)
                        sum += list[i]
                        i++
                    }
                    require(sum == 11)
                }
                fun shrink(a: ArrayList<Int>) { a.clear() }
                fun indirectlyShrink(a: ArrayList<Int>) { shrink(a) }
                fun shrinkingLoop() {
                    val list = ArrayList<Int>(2)
                    list.add(5)
                    list.add(6)
                    var i = 0
                    var sum = 0
                    while (i < list.size) {
                        sum += list[i]
                        indirectlyShrink(list)
                        i++
                    }
                    require(sum == 5 && list.size == 0)
                }
                fun staleIndex() {
                    val list = ArrayList<Int>(2)
                    list.add(5)
                    list.add(6)
                    var i = 0
                    val saved = i
                    var sum = 0
                    while (i < list.size) {
                        sum += list[saved]
                        i++
                    }
                    require(sum == 10)
                }
                fun aliasNumbers() {
                    val numbers = ArrayList<Int?>(0)
                    val first = numbers
                    val reader = first
                    val writer = numbers
                    first.add(2)
                    numbers.add(3)
                    var i = 0
                    var sum = 0
                    while (i < reader.size) {
                        writer[i] = (numbers[i] ?: 0) + 10
                        sum += first[i] ?: 0
                        i++
                    }
                    require(sum == 25)
                }
                fun aliasNulls() {
                    val numbers = ArrayList<Int?>(1)
                    numbers.add(2000)
                    val alias = numbers
                    require((numbers[0] ?: -1) == 2000)
                    alias[0] = null
                    require((numbers[0] ?: -1) == -1)
                }
                fun escapedNumbers() {
                    val numbers = ArrayList<Int?>(1)
                    val first = numbers
                    val alias = first
                    numbers.add(2000)
                    require((alias[0] ?: -1) == 2000)
                    require(first === alias)
                    val saved: Any? = alias[0]
                    require(saved === (numbers[0] as Any?))
                }
                fun reassignedNumbers() {
                    val numbers = ArrayList<Int?>(1)
                    val first = numbers
                    var target = first
                    numbers.add(2000)
                    target[0] = 42
                    target = ArrayList<Int?>(1)
                    target.add(7)
                    require((first[0] ?: -1) == 42 && (target[0] ?: -1) == 7)
                }
                fun conditionalNumbers(replace: Boolean) {
                    val first = ArrayList<Int?>(2)
                    var target = first
                    first.add(2000)
                    if (replace) target = ArrayList<Int?>(1)
                    target.add(7)
                    require(first.size == (if (replace) 1 else 2))
                    require((first[0] ?: -1) == 2000 && (target[target.size - 1] ?: -1) == 7)
                }
                fun sharedNumber(value: Int?) {
                    val numbers = ArrayList<Int?>(1)
                    numbers.add(1000)
                    numbers[0] = value
                    require((numbers[0] ?: -1) == (value ?: -1))
                    require((numbers[0] as Any?) === (value as Any?))
                }
                fun nullableLoop() {
                    val list = ArrayList<Int?>(8)
                    list.add(1000)
                    list.add(null)
                    list.add(3000)
                    val saved = list[0]
                    var i = 0
                    while (i < list.size) {
                        val value = list[i]
                        if (i == 2) list[i] = null else list[i] = value ?: i
                        i++
                    }
                    require(list[0] == 1000 && list[1] == 1 && list[2] == null)
                    list[0] = saved
                    require((list[0] as Any?) === (saved as Any?))
                }
                fun nullableReferenceLoop() {
                    val list = ArrayList<Item?>(2)
                    val item = Item(17)
                    list.add(item)
                    list.add(null)
                    var i = 0
                    while (i < list.size) {
                        list[i] = list[i] ?: item
                        i++
                    }
                    require(list[0] === item && list[1] === item)
                }
                fun resultLoop(): Int {
                    val list = ArrayList<Int>(17)
                    list.add(4)
                    list.add(7)
                    var i = 0
                    var sum = 0
                    while (i < list.size) {
                        sum += list.set(i, list[i] + 1)
                        i += 1
                    }
                    return sum + list[0]
                }
                fun reassignedLoop() {
                    val list = ArrayList<Int>(8)
                    list.add(42)
                    var i = 0
                    if (list.size == 1) i = -1
                    var caught = false
                    try {
                        while (i < list.size) {
                            list[i] = 0
                            i++
                        }
                    } catch (failure: IllegalArgumentException) { caught = true }
                    require(caught && list[0] == 42)
                }
                fun negativeLoop() {
                    val list = ArrayList<Int>(8)
                    list.add(42)
                    var i = -1
                    var caught = false
                    try {
                        while (i < list.size) {
                            list[i] = 0
                            i++
                        }
                    } catch (failure: IllegalArgumentException) { caught = true }
                    require(caught && list[0] == 42)
                }
                fun main() {
                    require(privateLoop() == 11 && aliasLoop() == 3 && mutateLoop() == 10)
                    scalarNumbers()
                    mixedNumbers()
                    returnedList()
                    resizeReturnedList()
                    observableReturns()
                    throughCalls()
                    helperExits()
                    checkedLoop()
                    shrinkingLoop()
                    staleIndex()
                    aliasNumbers()
                    aliasNulls()
                    escapedNumbers()
                    reassignedNumbers()
                    conditionalNumbers(true)
                    conditionalNumbers(false)
                    sharedNumber(2000)
                    sharedNumber(null)
                    nullableLoop()
                    nullableReferenceLoop()
                    require(resultLoop() == 16)
                    reassignedLoop()
                    negativeLoop()
                    val growing = ArrayList<Int>(1)
                    growing.add(5)
                    require(growing.set(0, grow(growing)) == 5)
                    require(growing[0] == 17 && growing[1] == 12 && growing.size == 2)
                    val ints = ArrayList<Int>(0)
                    val mutable: MutableList<Int> = ints
                    var index = 0
                    while (index < 40) { append(mutable, index); index += 1 }
                    require(ints.size == 40 && ints[39] == 39)
                    for (invalid in intArrayOf(-1, Int.MIN_VALUE, ints.size, Int.MAX_VALUE)) {
                        var caught = false
                        try { ints[invalid] } catch (failure: IllegalArgumentException) { caught = true }
                        require(caught)
                        caught = false
                        try { ints[invalid] = 123 } catch (failure: IllegalArgumentException) { caught = true }
                        require(caught && ints.size == 40 && ints[0] == 0 && ints[39] == 39)
                    }
                    val read: List<Int> = mutable
                    val universal: List<Any?> = read
                    mutable.add(0, 100)
                    mutable.add(20, 200)
                    mutable.add(mutable.size, 300)
                    require(read.size == 43 && read[0] == 100 && read[20] == 200 && read[42] == 300)
                    require(mutable.set(0, 101) == 100)
                    require(universal[0] == 101 && universal.contains(200))
                    require(mutable.removeAt(20) == 200)
                    require(mutable.remove(300) && !mutable.remove(999))
                    val iterator = mutable.iterator()
                    require(iterator.next() == 101)
                    iterator.remove()
                    require(iterator.next() == 0)
                    mutable[1] = 700
                    require(iterator.next() == 700)
                    require(mutable.size == 40)
                    require(mutable.fold(0) { total, value -> total + value } == 1479)
                    mutable.clear()
                    require(read.isEmpty() && universal.size == 0)
                    append(mutable, 1000)
                    require(mutable[0] == 1000)
                    val first = Item(1)
                    val refs = ArrayList<Item>(1)
                    refs.add(first)
                    refs.add(Item(2))
                    refs.add(0, Item(3))
                    require(refs.removeAt(1) === first)
                    require(refs.size == 2 && refs[1].value == 2)
                    val refsAny: List<Any> = refs
                    require(refsAny[1] === refs[1])
                    val nullable = ArrayList<Int?>(0)
                    nullable.add(1000)
                    nullable.add(null)
                    nullable.add(2000)
                    val nullableAny: List<Any?> = nullable
                    require(nullableAny[0] === (nullable[0] as Any?))
                    require(nullable[1] == null && nullable.remove(null))
                    require(nullable.set(0, null) == 1000)
                    require(nullable[0] == null && nullable[1] == 2000)
                    val strings = ArrayList<String?>()
                    strings.add("a")
                    strings.add(null)
                    strings.add("b")
                    require(strings.indexOf(null) == 1 && strings.lastIndexOf("b") == 2)
                    val mixed = ArrayList<Any?>()
                    mixed.add(5)
                    mixed.add(first)
                    mixed.add(null)
                    require(mixed[0] == 5 && mixed[1] === first && mixed[2] == null)
                    val slots = arrayOfNulls<Item>(3)
                    require(slots.size == 3 && slots[0] == null && slots[2] == null)
                    slots[1] = first
                    require(slots[1] === first)
                    val intSlots = arrayOfNulls<Int>(2)
                    intSlots[0] = 1000
                    require(intSlots[0] == 1000 && intSlots[1] == null)
                    val input = arrayListOf<Int?>(1, null, 2)
                    val copy = input.toMutableList()
                    require(copy.addAll(copy) && copy.size == 6)
                    require(copy.addAll(1, input) && copy[2] == null && copy.size == 9)
                    require(copy.containsAll(input) && copy.removeAll(listOf<Int?>(null, 2)))
                    require(copy.size == 3 && !copy.retainAll(listOf<Int?>(1)))
                    val frozen = copy.toList()
                    require(copy.removeAll(copy) && copy.isEmpty() && frozen.size == 3)
                    val items = mutableListOf(first, refs[0])
                    require(items.toList()[0] === first)
                    val sparse = mutableListOf<Int>()
                    require(!sparse.addAll(emptyList<Int>()))
                    require(sparse.addAll(listOf(1, 2, 3)) && sparse.retainAll(listOf(2)))
                    require(sparse.size == 1 && sparse[0] == 2)
                    val source = arrayOf("alpha", "beta")
                    val arrayCopy = source.toMutableList()
                    val spread: MutableList<String> = mutableListOf("start", *source)
                    source[0] = "changed"
                    require(arrayCopy[0] == "alpha" && spread[1] == "alpha" && spread.size == 3)
                    require(source.toList()[0] == "changed")
                    require(intSlots.toList()[1] == null)
                    val target = ArrayList<Any?>()
                    require(sparse.toCollection(target) === target && target[0] == 2)
                    require(arrayListOf<Int>().isEmpty())
                    val middle = mutableListOf(1, 2)
                    require(middle.addAll(1, middle) && middle[1] == 1 && middle[2] == 2 && middle.size == 4)
                    var rejected = false
                    try { middle.addAll(-1, emptyList<Int>()) } catch (e: IllegalArgumentException) { rejected = true }
                    require(rejected && middle.size == 4)
                    var visits = 0
                    val squares = MutableList(5) { n -> visits += 1; n * n }
                    require(visits == 5 && squares[4] == 16)
                    require(squares.removeAll { it < 4 } && squares.size == 3)
                    require(squares.retainAll { it == 9 } && squares[0] == 9)
                    require(squares.toCollection(squares) === squares && squares.size == 2)
                    val names = List(3) { n -> if (n == 1) null else "name" }
                    require(names.size == 3 && names[1] == null)
                    var negative = false
                    try { MutableList(-1) { n -> visits += 1; n } } catch (e: IllegalArgumentException) { negative = true }
                    require(negative && visits == 5)
                    println("mutable list ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val app = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }

            fun instructions(name: String): List<Instruction> {
                val function = app.functions.single { app.strings[it.name.value.toInt()].toString() == name }
                val start = function.firstBlock.value.toInt()
                return app.blocks.subList(start, start + function.blockCount.toInt()).flatMap(Block::instructions)
            }

            fun allocationTypes(name: String): List<String> =
                instructions(name)
                    .filterIsInstance<Instruction.NewObject>()
                    .map { allocation ->
                        val type = app.types[(allocation.type as TypeRef.Local).id.value.toInt()] as NominalType.Class
                        app.strings[type.name.value.toInt()].toString()
                    }

            val expectedStorage =
                listOf(
                    "scalarNumbers" to "Int",
                    "mixedNumbers" to "Long",
                    "aliasNumbers" to "Int",
                    "returnedList" to "Int",
                    "throughCalls" to "Int",
                    "aliasNulls" to "Long",
                )
            for ((name, element) in expectedStorage) {
                assertEquals(listOf("kotlin.collections.ArrayList<$element>"), allocationTypes(name), name)
            }
            assertTrue(instructions("returnedList").any { it is Instruction.ArrayLoad })
            assertTrue(instructions("returnedList").any { it is Instruction.ArrayStore })
            assertTrue(instructions("throughCalls").any { it is Instruction.ArrayLoad })
            assertTrue(instructions("throughCalls").any { it is Instruction.ArrayStore })
            assertTrue(instructions("checkedLoop").any { it is Instruction.ArrayLoad })
            assertTrue(instructions("shrinkingLoop").none { it is Instruction.ArrayLoad })
            assertTrue(instructions("staleIndex").none { it is Instruction.ArrayLoad })
            assertTrue(instructions("aliasNumbers").any { it is Instruction.ArrayLoad })
            assertTrue(instructions("aliasNumbers").any { it is Instruction.ArrayStore })
            assertEquals(List(2) { "kotlin.collections.ArrayList<Int>" }, allocationTypes("reassignedNumbers"))
            assertTrue(instructions("conditionalNumbers").count { it is Instruction.NewObject } > 2)
            for (name in listOf("escapedNumbers", "sharedNumber")) {
                assertTrue(instructions(name).count { it is Instruction.NewObject } >= 2, name)
            }
            for (name in listOf("nullableLoop", "nullableReferenceLoop")) {
                assertTrue(instructions(name).any { it is Instruction.ArrayLoad }, name)
                assertTrue(instructions(name).any { it is Instruction.ArrayStore }, name)
            }
            val fast = instructions("privateLoop")
            assertTrue(fast.any { it is Instruction.ArrayLoad })
            assertTrue(fast.any { it is Instruction.ArrayStore })
            for (name in listOf("aliasLoop", "mutateLoop", "negativeLoop", "reassignedLoop")) {
                assertTrue(instructions(name).none { it is Instruction.ArrayLoad || it is Instruction.ArrayStore }, name)
            }
            System.getProperty("compukter.vm.mutableListArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
            val failures =
                """
                import kotlin.collections.*
                fun main(args: Array<String>) {
                    val mode = args[0]
                    if (mode == "negative-capacity") { ArrayList<Int>(-1); return }
                    if (mode == "negative-reference-capacity") { ArrayList<String>(-1); return }
                    if (mode == "negative-array") { arrayOfNulls<Int>(-1); return }
                    if (mode == "quota") {
                        val growing = ArrayList<Int>(0)
                        var index = 0
                        while (index < 100000) { growing.add(index); index += 1 }
                        return
                    }
                    val list = ArrayList<Int>(10)
                    list.add(1)
                    if (mode == "read") { list[1]; return }
                    if (mode == "insert") { list.add(2, 7); return }
                    if (mode == "negative-insert") { list.add(-1, 7); return }
                    if (mode == "set") { list[1] = 7; return }
                    if (mode == "remove") { list.removeAt(1); return }
                    val iterator = list.iterator()
                    if (mode == "remove-before-next") { iterator.remove(); return }
                    iterator.next()
                    if (mode == "double-remove") { iterator.remove(); iterator.remove(); return }
                    if (mode == "exhausted") { iterator.next(); return }
                    list.add(2)
                    iterator.next()
                }
                """.trimIndent()
            val failureResult = adapter.compile(request(failures))
            val failureBytes = assertNotNull(failureResult.artifact, failureResult.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.mutableListArtifact")?.let { output ->
                Path.of("$output.failure.cpkt").writeBytes(failureBytes)
            }
        }

    @Test
    fun `mutable list element types remain invariant`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import kotlin.collections.*
                        fun main() {
                            val ints: MutableList<Int> = ArrayList<Int>()
                            val widened: MutableList<Any> = ints
                            widened.add("invalid")
                        }
                        """.trimIndent(),
                    ),
                )
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.severity.name == "ERROR" })
        }

    @Test
    fun `inline collection literals avoid closures while stored callbacks retain ownership`() =
        withAdapter { adapter ->
            fun closureCount(callback: String): Int {
                val result = adapter.compile(request("import kotlin.collections.*\nfun main() { $callback }"))
                val module =
                    ArtifactReader
                        .read(assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray())
                        .modules
                        .single { it.kind == ModuleKind.APPLICATION }
                return module.types.filterIsInstance<NominalType.Class>().count {
                    module.strings[it.name.value.toInt()].toString().startsWith("app.<lambda-")
                }
            }
            assertEquals(0, closureCount("val result = listOf(1, 2).map { it + 1 }"))
            assertEquals(1, closureCount("val transform: (Int) -> Int = { it + 1 }; val result = listOf(1, 2).map(transform)"))
        }

    @Test
    fun `Iterable filterNotNull narrows boxed Int and reference elements`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                class Item(val value: Int)
                class Values(val values: List<Int?>) : Iterable<Int?> {
                    override fun iterator(): Iterator<Int?> = values.iterator()
                }
                fun <T : Any> present(values: Iterable<T?>): List<T> = values.filterNotNull()
                fun main() {
                    require(emptyList<Int?>().filterNotNull().isEmpty())
                    require(listOf<Int?>(null, null).filterNotNull().isEmpty())
                    val original = listOf<Int?>(null, 1000, null, 2000, 1000, null)
                    val input: Iterable<Int?> = Values(original)
                    val ints: List<Int> = present(input)
                    require(ints.size == 3 && ints[0] == 1000 && ints[1] == 2000 && ints[2] == 1000)
                    require(ints.fold(0) { total, value -> total + value } == 4000)
                    val first = Item(1)
                    val second = Item(2)
                    val objects: List<Item> = listOf<Item?>(null, first, null, second, first).filterNotNull()
                    require(objects.size == 3 && objects[0] === first && objects[1] === second && objects[2] === first)
                    require(objects.map { item -> item.value }.fold(0) { total, value -> total + value } == 4)
                    val strings: List<String> = listOf<String?>(null, "ab", "", null, "c").filterNotNull()
                    require(strings.size == 3 && strings[0] == "ab" && strings[1] == "" && strings[2] == "c")
                    require(strings.map { text -> text.length }.fold(0) { total, value -> total + value } == 3)
                    val mixedSource = listOf<Any?>(null, 1000, first, null, "x")
                    val mixed: List<Any> = present(mixedSource)
                    require(mixed.size == 3 && mixed[0] == 1000 && mixed[1] === first && mixed[2] == "x")
                    require(mixed[0] === mixedSource[1])
                    val universal: List<Any> = ints
                    require(universal[0] == 1000 && universal[1] == 2000)
                    val nonNullable: List<Int> = listOf(1, 2, 3).filterNotNull()
                    require(nonNullable.size == 3 && nonNullable[2] == 3)
                    val widenedInts: List<Int?> = listOf(1, 2, 1)
                    require(widenedInts[0] == 1 && !widenedInts.contains(null))
                    require(widenedInts.indexOf(1) == 0 && widenedInts.lastIndexOf(1) == 2)
                    require(widenedInts.indexOf(null) == -1 && widenedInts.lastIndexOf(null) == -1)
                    require(widenedInts.filterNotNull().fold(0) { total, value -> total + value } == 4)
                    val refs: List<Item> = listOf(first, second)
                    val widenedRefs: List<Item?> = refs
                    require(widenedRefs[0] === first && !widenedRefs.contains(null))
                    require(widenedRefs.indexOf(second) == 1 && widenedRefs.lastIndexOf(first) == 0)
                    require(refs.filterNotNull()[1] === second)
                    val ordinaryTexts: List<String> = listOf("ab", "c")
                    require(ordinaryTexts.filterNotNull().size == 2)
                    val mutableInts = ArrayList<Int>(0)
                    mutableInts.add(1000)
                    mutableInts.add(2000)
                    val nullableView: List<Int?> = mutableInts
                    require(nullableView[0] == 1000 && nullableView.indexOf(null) == -1)
                    require(nullableView.lastIndexOf(2000) == 1 && nullableView.contains(1000))
                    require(mutableInts.filterNotNull()[1] == 2000)
                    val mutableRefs = ArrayList<Item>()
                    mutableRefs.add(first)
                    val nullableRefs: List<Item?> = mutableRefs
                    require(nullableRefs[0] === first && nullableRefs.filterNotNull()[0] === first)
                    val growing = ArrayList<Int?>(0)
                    var index = 0
                    while (index < 100) {
                        growing.add(if (index % 2 == 0) index else null)
                        index += 1
                    }
                    val compact: List<Int> = growing.filterNotNull()
                    require(compact.size == 50 && compact[0] == 0 && compact[49] == 98)
                    require(growing.size == 100 && growing[1] == null)
                    println("filterNotNull ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.filterNotNullArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Iterable filter preserves traversal nullable elements and identity`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                class Item(val value: Int)
                class Values(val values: List<Int>) : Iterable<Int> {
                    override fun iterator(): Iterator<Int> = values.iterator()
                }
                fun <T> select(values: Iterable<T>, predicate: (T) -> Boolean): List<T> = values.filter(predicate)
                fun main() {
                    var calls = 0
                    require(emptyList<Int>().filter { value -> calls += 1; value > 0 }.isEmpty())
                    require(calls == 0)
                    val input: Iterable<Int> = Values(listOf(1, 2, 3, 2))
                    var order = 0
                    val selected = select(input) { value ->
                        calls += 1
                        order = order * 10 + value
                        value == 2
                    }
                    require(calls == 4 && order == 1232)
                    require(selected.size == 2 && selected[0] == 2 && selected[1] == 2)
                    require(input.filter { false }.isEmpty())
                    require(input.filter { true }.size == 4)
                    val first = Item(1)
                    val second = Item(2)
                    val refs = listOf(first, second, first).filter { item -> item.value == 1 }
                    require(refs.size == 2 && refs[0] === first && refs[1] === first)
                    val nullable = listOf<Int?>(1000, null, 2000, null)
                    val boxes: List<Int?> = nullable.filter { value -> value != null }
                    require(boxes.size == 2 && boxes[1] == 2000)
                    require((boxes[0] as Any?) === (nullable[0] as Any?))
                    val nulls = nullable.filter { value -> value == null }
                    require(nulls.size == 2 && nulls[0] == null && nulls[1] == null)
                    val all = nullable.filter { true }
                    require(all.size == 4 && all[1] == null && all[3] == null)
                    val texts = listOf<String?>("ab", null, "", "c").filter { text -> text == null || text.length > 0 }
                    require(texts.size == 3 && texts[0] == "ab" && texts[1] == null && texts[2] == "c")
                    val optional = listOf<Item?>(first, null, second).filter { item -> item == null || item.value == 1 }
                    require(optional.size == 2 && optional[0] === first && optional[1] == null)
                    val mixed = listOf<Any?>(1000, first, null, "x").filter { value -> value is Int || value == null }
                    require(mixed.size == 2 && mixed[0] == 1000 && mixed[1] == null)
                    val universal: List<Any?> = boxes
                    require(universal[0] == 1000)
                    val growing = ArrayList<Int>(0)
                    var index = 0
                    while (index < 100) { growing.add(index); index += 1 }
                    calls = 0
                    val even = growing.filter { value -> calls += 1; value % 2 == 0 }
                    require(calls == 100 && even.size == 50 && even[49] == 98)
                    require(growing.size == 100 && growing[99] == 99)
                    require(even.map { value -> value + 1 }.fold(0) { total, value -> total + value } == 2500)
                    println("filter ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.filterArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Iterable destination operations append preserve types and return identity`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                class Item(var value: Int)
                fun absent(item: Item?): Item? = null
                class Values(val values: List<Int?>) : Iterable<Int?> {
                    override fun iterator(): Iterator<Int?> = values.iterator()
                }
                fun <T, R, C : MutableCollection<in R>> append(
                    source: Iterable<T>, destination: C, transform: (T) -> R
                ): C = source.mapTo(destination, transform)
                fun main() {
                    val source: Iterable<Int?> = Values(listOf(1000, null, 2000))
                    val ints = ArrayList<Int>(0)
                    ints.add(7)
                    var calls = 0
                    var order = 0
                    val mapped: ArrayList<Int> = append(source, ints) { value ->
                        calls += 1
                        order = order * 10 + (value ?: 0) / 1000
                        value ?: 9
                    }
                    require(mapped === ints && calls == 3 && order == 102)
                    require(ints.size == 4 && ints[0] == 7 && ints[1] == 1000 && ints[2] == 9 && ints[3] == 2000)
                    val nullable = ArrayList<Int?>()
                    require(source.mapTo(nullable) { value -> value } === nullable)
                    require(nullable.size == 3 && nullable[1] == null)
                    val first = Item(1)
                    val second = Item(2)
                    val refs = listOf<Item?>(first, null, second, first)
                    val selected = ArrayList<Item?>()
                    selected.add(second)
                    calls = 0
                    require(refs.filterTo(selected) { item -> calls += 1; item !== second } === selected)
                    require(calls == 4 && selected.size == 4 && selected[0] === second)
                    require(selected[1] === first && selected[2] == null && selected[3] === first)
                    val objects = ArrayList<Item>()
                    objects.add(second)
                    calls = 0
                    require(refs.mapNotNullTo(objects) { item -> calls += 1; item } === objects)
                    require(calls == 4 && objects.size == 4 && objects[0] === second && objects[3] === first)
                    val texts = ArrayList<String>()
                    require(source.mapNotNullTo(texts) { value -> if (value == null) null else "v" + value } === texts)
                    require(texts.size == 2 && texts[0] == "v1000" && texts[1] == "v2000")
                    calls = 0
                    require(emptyList<Int>().mapTo(ints) { value -> calls += 1; value } === ints)
                    require(emptyList<Item>().filterTo(objects) { item -> calls += 1; true } === objects)
                    require(emptyList<Item>().mapNotNullTo(objects) { item -> calls += 1; item } === objects)
                    require(refs.mapNotNullTo(objects) { item -> calls += 1; absent(item) } === objects)
                    require(calls == 4 && objects.size == 4 && ints.size == 4)
                    val universal = ArrayList<Any?>()
                    require(source.mapTo(universal) { value -> value } === universal)
                    require(universal[0] == 1000 && universal[1] == null)
                    val destination: MutableCollection<Any?> = universal
                    refs.filterTo(destination) { item -> item != null }
                    require(universal.size == 6 && universal[3] === first && universal[5] === first)
                    val boxes: Iterable<Any?> = nullable
                    val nonNull = ArrayList<Any>()
                    val nonNullDestination: MutableCollection<Any> = nonNull
                    boxes.mapNotNullTo(nonNullDestination) { value -> value }
                    require(nonNull.size == 2)
                    require((nonNull[0] as Any?) === (nullable[0] as Any?))
                    var round = 0
                    while (round < 100) {
                        ints.clear()
                        source.mapNotNullTo(ints) { value -> value }
                        require(ints.size == 2 && ints[0] == 1000 && ints[1] == 2000)
                        round += 1
                    }
                    require(refs[0] === first && refs[1] == null)
                    val pool = ArrayList<Item>()
                    pool.add(first)
                    objects.clear()
                    refs.mapNotNullTo(objects) { item -> if (item === first) pool[0] else null }
                    require(objects.size == 2 && objects[0] === first && objects[1] === first)
                    var active = pool
                    val readActive = { active[0] }
                    require(readActive() === first)
                    val otherPool = ArrayList<Item>()
                    otherPool.add(second)
                    active = otherPool
                    require(readActive() === second)
                    println("destination ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.destinationArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Iterable mapNotNull preserves traversal narrowing and identity`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                class Item(val value: Int)
                class Values(val values: List<Int?>) : Iterable<Int?> {
                    override fun iterator(): Iterator<Int?> = values.iterator()
                }
                fun <T, R : Any> present(values: Iterable<T>, transform: (T) -> R?): List<R> =
                    values.mapNotNull(transform)
                fun main() {
                    var calls = 0
                    require(emptyList<Int>().mapNotNull { value -> calls += 1; value }.isEmpty())
                    require(calls == 0)
                    val input: Iterable<Int?> = Values(listOf(1000, null, 2000, 3000))
                    var order = 0
                    val ints: List<Int> = present(input) { value ->
                        calls += 1
                        order = order * 10 + (value ?: 0) / 1000
                        if (value == 2000) null else value
                    }
                    require(calls == 4 && order == 1023)
                    require(ints.size == 2 && ints[0] == 1000 && ints[1] == 3000)
                    calls = 0
                    require(input.mapNotNull<Int?, Item> { value -> calls += 1; null }.isEmpty())
                    require(calls == 4)
                    val first = Item(1000)
                    val second = Item(2000)
                    val refs = listOf<Item?>(first, null, second, first)
                    val objects: List<Item> = refs.mapNotNull { item -> item }
                    require(objects.size == 3 && objects[0] === first && objects[1] === second)
                    require(objects[2] === first && refs[1] == null)
                    val texts: List<String> = listOf<String?>("ab", null, "", "c").mapNotNull { text -> text }
                    require(texts.size == 3 && texts[0] == "ab" && texts[1] == "" && texts[2] == "c")
                    val changed: List<String> = listOf(1, 2, 3).mapNotNull { value ->
                        if (value == 2) null else "v" + value
                    }
                    require(changed.size == 2 && changed[0] == "v1" && changed[1] == "v3")
                    val nullable = listOf<Int?>(1000, null, 2000)
                    val widened: Iterable<Any?> = nullable
                    val universal: List<Any> = widened.mapNotNull { value -> value }
                    require(universal.size == 2 && universal[0] == 1000 && universal[1] == 2000)
                    require((universal[0] as Any?) === (nullable[0] as Any?))
                    val growing = ArrayList<Int>(0)
                    var index = 0
                    while (index < 100) { growing.add(index); index += 1 }
                    calls = 0
                    val transformed: List<Item> = growing.mapNotNull { value ->
                        calls += 1
                        if (value % 2 == 0) Item(value + 1) else null
                    }
                    require(calls == 100 && transformed.size == 50 && transformed[49].value == 99)
                    require(growing.size == 100 && growing[99] == 99)
                    println("mapNotNull ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.mapNotNullArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Iterable map preserves order independent types and nullable identity`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                class Item(val value: Int)
                class Values(val values: List<Int>) : Iterable<Int> {
                    override fun iterator(): Iterator<Int> = values.iterator()
                }
                fun <T, R> convert(values: Iterable<T>, transform: (T) -> R): List<R> = values.map(transform)
                fun earlyMap(values: List<Int>): Int { values.map { if (it == 2) return it; it }; return -1 }
                fun earlyFilter(values: List<Int>): Int { values.filter { if (it == 2) return it; false }; return -1 }
                fun earlyMapNotNull(values: List<Int>): Int { values.mapNotNull<Int, Int> { if (it == 2) return it; null }; return -1 }
                fun earlyFold(values: List<Int>): Int { values.fold(0) { total, it -> if (it == 2) return total; total + it }; return -1 }
                fun earlyAny(values: List<Int>): Int { values.any { return it }; return -1 }
                fun earlyAll(values: List<Int>): Int { values.all { return it }; return -1 }
                fun earlyNone(values: List<Int>): Int { values.none { return it }; return -1 }
                fun earlyFirst(values: List<Int>): Int { values.firstOrNull { return it }; return -1 }
                fun earlyLast(values: List<Int>): Int { values.lastOrNull { return it }; return -1 }
                fun earlyMapTo(values: List<Int>, destination: ArrayList<Int>): Int {
                    values.mapTo(destination) { if (it == 2) return it; it }; return -1
                }
                fun earlyFilterTo(values: List<Int>, destination: ArrayList<Int>): Int {
                    values.filterTo(destination) { if (it == 2) return it; true }; return -1
                }
                fun earlyMapNotNullTo(values: List<Int>, destination: ArrayList<Int>): Int {
                    values.mapNotNullTo(destination) { if (it == 2) return it; it }; return -1
                }
                fun receiver(values: List<Int>, calls: IntArray): List<Int> { calls[0] += 1; return values }
                class GenericMap<T>(val value: T) {
                    fun repeat(): List<T> = listOf(value).map { it }
                }
                fun main() {
                    var calls = 0
                    val empty = emptyList<Int>().map { value -> calls += 1; value }
                    require(empty.isEmpty() && calls == 0)
                    val input: Iterable<Int> = Values(listOf(1, 2, 3))
                    var order = 0
                    val strings = convert(input) { value ->
                        calls += 1
                        order = order * 10 + value
                        "v" + value
                    }
                    require(calls == 3 && order == 123)
                    require(strings.size == 3 && strings[0] == "v1" && strings[2] == "v3")
                    require(strings.map { text -> text.length }.fold(0) { total, value -> total + value } == 6)
                    val first = Item(1000)
                    val refs = listOf(first, Item(2000))
                    val identities = refs.map { item -> item }
                    require(identities[0] === first && identities[1] === refs[1])
                    val nullable = listOf<Int?>(1000, null, 2000)
                    val boxes = nullable.map { value -> value }
                    require(boxes[1] == null && boxes[2] == 2000)
                    require((boxes[0] as Any?) === (nullable[0] as Any?))
                    require(nullable.map { value -> value ?: 7 }.fold(0) { total, value -> total + value } == 3007)
                    val optional = input.map { value -> if (value == 2) null else value }
                    require(optional[0] == 1 && optional[1] == null && optional[2] == 3)
                    val objects = input.map { value -> Item(value) }
                    require(objects[2].value == 3)
                    val nullableObjects = input.map { value -> if (value == 2) null else first }
                    require(nullableObjects[0] === first && nullableObjects[1] == null)
                    val texts = listOf<String?>("ab", null, "c")
                    require(texts.map { text -> text?.length ?: 0 }.fold(0) { total, value -> total + value } == 3)
                    val universal: List<Any?> = boxes
                    require(universal[0] == 1000 && universal[1] == null)
                    val mixed = input.map<Int, Any?> { value -> if (value == 2) null else value }
                    require(mixed[0] == 1 && mixed[1] == null)
                    val growing = ArrayList<Int>(0)
                    var index = 0
                    while (index < 100) { growing.add(index); index += 1 }
                    calls = 0
                    val mapped = growing.map { value -> calls += 1; value + 1 }
                    require(calls == 100 && mapped.size == 100 && mapped[99] == 100)
                    require(growing[99] == 99 && growing.size == 100)
                    val collection: Collection<Item> = refs
                    calls = 0
                    order = 0
                    val collectionMapped = collection.map { item ->
                        calls += 1
                        order = order * 10 + item.value / 1000
                        item
                    }
                    require(calls == 2 && order == 12)
                    require(collectionMapped[0] === first && collectionMapped[1] === refs[1])
                    val genericCollection: Collection<Int> = growing
                    require(genericCollection.map { value -> value + 2 }[99] == 101)
                    require((emptyList<Item>() as Collection<Item>).map { item -> calls += 1; item }.isEmpty())
                    require(calls == 2)
                    val earlyInput = listOf(1, 2, 3)
                    require(earlyMap(earlyInput) == 2 && earlyFilter(earlyInput) == 2 && earlyMapNotNull(earlyInput) == 2)
                    require(earlyFold(earlyInput) == 1 && earlyAny(earlyInput) == 1 && earlyAll(earlyInput) == 1)
                    require(earlyNone(earlyInput) == 1 && earlyFirst(earlyInput) == 1 && earlyLast(earlyInput) == 3)
                    val destination = ArrayList<Int>()
                    require(earlyMapTo(earlyInput, destination) == 2 && destination.size == 1 && destination[0] == 1)
                    destination.clear()
                    require(earlyFilterTo(earlyInput, destination) == 2 && destination.size == 1 && destination[0] == 1)
                    destination.clear()
                    require(earlyMapNotNullTo(earlyInput, destination) == 2 && destination.size == 1 && destination[0] == 1)
                    require(GenericMap(3).repeat()[0] == 3 && GenericMap(first).repeat()[0] === first)
                    val evaluations = IntArray(1)
                    receiver(earlyInput, evaluations).map { it + 1 }
                    require(evaluations[0] == 1)
                    println("map ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.mapArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `numeric iterable sums preserve types order overflow and selector exits`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                class Fuel(val amount: Int, val thrust: Double)
                class Values(val values: List<Int>) : Iterable<Int> {
                    override fun iterator(): Iterator<Int> = values.iterator()
                }
                fun early(values: Iterable<Int>): Int {
                    values.sumOf { if (it == 2) return 19; it }
                    return -1
                }
                fun forward(values: Iterable<Fuel>, selector: (Fuel) -> Double): Double = values.sumOf(selector)
                fun main() {
                    val ints: Iterable<Int> = Values(listOf(1, 2, 3))
                    val i: Int = ints.sum()
                    val l: Long = listOf(1L, 2L).sum()
                    val f: Float = listOf(1.25f, 2.5f).sum()
                    val d: Double = listOf(1.25, 2.5).sum()
                    require(i == 6 && l == 3L && f == 3.75f && d == 3.75)
                    require(listOf(1.toByte(), 2.toByte()).sum() == 3)
                    require(listOf(1.toShort(), 2.toShort()).sum() == 3)
                    require(listOf(1u, 2u).sum() == 3u)
                    require(listOf(1uL, 2uL).sum() == 3uL)
                    require(listOf(1.toUByte(), 2.toUByte()).sum() == 3u)
                    require(listOf(1.toUShort(), 2.toUShort()).sum() == 3u)
                    require(emptyList<Int>().sum() == 0 && emptyList<Long>().sum() == 0L)
                    require(emptyList<Float>().sum() == 0.0f && emptyList<Double>().sum() == 0.0)
                    require(emptyList<UInt>().sum() == 0u && emptyList<ULong>().sum() == 0uL)
                    require(listOf(Int.MAX_VALUE, 1).sum() == Int.MIN_VALUE)
                    require(listOf(Long.MAX_VALUE, 1L).sum() == Long.MIN_VALUE)
                    require(listOf(UInt.MAX_VALUE, 1u).sum() == 0u)
                    require(listOf(ULong.MAX_VALUE, 1uL).sum() == 0uL)
                    val nan = listOf(Double.NaN, 1.0).sum()
                    require(nan != nan)
                    require(1.0 / emptyList<Double>().sum() == Double.POSITIVE_INFINITY)
                    val fuel = listOf(Fuel(3, 1.25), Fuel(4, 2.5))
                    val amount: Int = fuel.sumOf { it.amount }
                    val thrust: Double = fuel.sumOf { it.thrust }
                    val wide: Long = fuel.sumOf { it.amount.toLong() }
                    val unsigned: UInt = fuel.sumOf { it.amount.toUInt() }
                    val unsignedWide: ULong = fuel.sumOf { it.amount.toULong() }
                    require(amount == 7 && thrust == 3.75 && wide == 7L && unsigned == 7u && unsignedWide == 7uL)
                    require(forward(fuel) { it.thrust } == 3.75)
                    var order = 0
                    var calls = 0
                    require(ints.sumOf { order = order * 10 + it; calls += 1; it } == 6)
                    require(order == 123 && calls == 3)
                    require(emptyList<Int>().sumOf { calls += 1; it } == 0 && calls == 3)
                    require(early(ints) == 19)
                    var interrupted = false
                    calls = 0
                    try { ints.sumOf { calls += 1; if (it == 2) throw IllegalStateException("stop"); it } }
                    catch (failure: IllegalStateException) { interrupted = true }
                    require(interrupted && calls == 2)
                    println("sums ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.sumsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `Iterable fold specializes independent element and accumulator types`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*

                class State(val total: Int)
                class Values(val values: List<Int>) : Iterable<Int> {
                    override fun iterator(): Iterator<Int> = values.iterator()
                }
                fun <T, R> accumulate(values: Iterable<T>, initial: R, operation: (R, T) -> R): R =
                    values.fold(initial, operation)
                fun main() {
                    var calls = 0
                    val initial = State(7)
                    val empty = emptyList<Int>()
                    val unchanged = empty.fold(initial) { state, value -> calls += 1; State(state.total + value) }
                    require(unchanged === initial)
                    require(calls == 0)
                    require(empty.fold<Int, Int?>(null) { sum, value -> (sum ?: 0) + value } == null)
                    val values: Iterable<Int> = Values(listOf(1, 2, 3))
                    calls = 0
                    var order = 0
                    val sum = values.fold(10) { total, value ->
                        calls += 1
                        order = order * 10 + value
                        total + value
                    }
                    require(sum == 16)
                    require(calls == 3 && order == 123)
                    require(values.fold(100) { total, value -> total - value } == 94)
                    require(values.fold(0L) { total, value -> total + value } == 6L)
                    require(values.fold(true) { valid, value -> valid && value > 0 })
                    require(values.fold("") { text, value -> text + value } == "123")
                    val strings: Iterable<String?> = listOf("ab", null, "c")
                    require(strings.fold(0) { count, text -> count + (text?.length ?: 0) } == 3)
                    require(accumulate(strings, 0) { count, text -> count + (text?.length ?: 0) } == 3)
                    val nullable = listOf<Int?>(1, null, 3)
                    require(nullable.fold(0) { total, value -> total + (value ?: 0) } == 4)
                    require(values.fold<Int, Int?>(null) { total, value -> (total ?: 0) + value } == 6)
                    val nullableResult = values.fold<Int, Int?>(7) { total, value ->
                        if (value == 3) null else (total ?: 0) + value
                    }
                    require(nullableResult == null)
                    val state = values.fold(State(0)) { acc, value -> State(acc.total + value) }
                    require(state.total == 6)
                    val nullableState = values.fold<Int, State?>(null) { acc, value -> State((acc?.total ?: 0) + value) }
                    require((nullableState?.total ?: 0) == 6)
                    val mixed: Iterable<Any?> = listOf<Any?>(2, null, 4)
                    require(mixed.fold(0) { total, value -> if (value is Int) total + value else total } == 6)
                    val boxed = listOf<Int?>(1000, null, 2000)
                    val selected: Any? = boxed.fold<Int?, Int?>(null) { _, value -> value }
                    val stored: Any? = boxed[2]
                    require(selected === stored)
                    println("fold ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.foldArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `collection nullable selection preserves traversal values and identity`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*

                class Node(val value: Int)
                class Probe(val values: List<Int>) : Iterable<Int> {
                    var visits: Int = 0
                    override fun iterator(): Iterator<Int> = ProbeIterator(this)
                }
                class ProbeIterator(val probe: Probe) : Iterator<Int> {
                    var index: Int = 0
                    override fun hasNext(): Boolean = index < probe.values.size
                    override fun next(): Int {
                        probe.visits += 1
                        val value = probe.values[index]
                        index += 1
                        return value
                    }
                }
                fun main() {
                    val empty = emptyList<Int>()
                    require(empty.firstOrNull() == null)
                    require(empty.lastOrNull() == null)
                    require(empty.getOrNull(0) == null)
                    require(empty.firstOrNull { true } == null)
                    require(empty.lastOrNull { true } == null)
                    val ints = listOf(1, 2, 3)
                    require(ints.firstOrNull() == 1)
                    require(ints.lastOrNull() == 3)
                    require(ints.getOrNull(1) == 2)
                    require(ints.getOrNull(-1) == null)
                    require(ints.getOrNull(-2147483647 - 1) == null)
                    require(ints.getOrNull(3) == null)
                    require(ints.getOrNull(2147483647) == null)
                    val probe = Probe(ints)
                    require(probe.firstOrNull() == 1)
                    require(probe.visits == 1)
                    probe.visits = 0
                    var order = 0
                    require(probe.firstOrNull { order = order * 10 + it; it == 2 } == 2)
                    require(probe.visits == 2 && order == 12)
                    probe.visits = 0
                    order = 0
                    require(probe.lastOrNull { order = order * 10 + it; it < 3 } == 2)
                    require(probe.visits == 3 && order == 123)
                    probe.visits = 0
                    require(probe.lastOrNull() == 3)
                    require(probe.visits == 3)
                    require(probe.firstOrNull { it == 9 } == null)
                    require(probe.lastOrNull { it == 9 } == null)
                    order = 0
                    require(ints.lastOrNull { order = order * 10 + it; it < 3 } == 2)
                    require(order == 32)
                    val noValues = Probe(empty)
                    require(noValues.firstOrNull() == null)
                    require(noValues.lastOrNull() == null)
                    require(noValues.visits == 0)
                    val nullable = listOf<Int?>(1000, null, 2000, null)
                    var calls = 0
                    require(nullable.firstOrNull { calls += 1; it == null } == null)
                    require(calls == 2)
                    calls = 0
                    require(nullable.lastOrNull { calls += 1; it == null } == null)
                    require(calls == 1)
                    val nullableIterable: Iterable<Int?> = nullable
                    calls = 0
                    require(nullableIterable.lastOrNull { calls += 1; it == null } == null)
                    require(calls == 4)
                    val first: Any? = nullable.firstOrNull()
                    val stored: Any? = nullable[0]
                    require(first === stored)
                    val indexed: Any? = nullable.getOrNull(0)
                    require(indexed === stored)
                    val matched: Any? = nullable.lastOrNull { it != null }
                    val lastStored: Any? = nullable[2]
                    require(matched === lastStored)
                    require(nullable.lastOrNull() == null)
                    val node = Node(7)
                    val nodes = listOf<Node?>(node, null)
                    require(nodes.firstOrNull() === node)
                    require(nodes.lastOrNull() == null)
                    require(nodes.getOrNull(0) === node)
                    val strings: Iterable<String?> = listOf(null, "a", "b")
                    require(strings.firstOrNull() == null)
                    require(strings.firstOrNull { it != null } == "a")
                    require(strings.lastOrNull() == "b")
                    val universal: List<Any?> = nullable
                    require(universal.firstOrNull() === stored)
                    require(universal.lastOrNull { it != null } === lastStored)
                    require(universal.getOrNull(0) === stored)
                    println("selection ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.collectionSelectionArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `nullable Int and collection elements preserve values and nulls`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.listOf
                import kotlin.collections.emptyList

                fun echo(value: Int?): Int? = value
                fun box(value: Int): Int? = value
                class Slot(var value: Int?)
                class Box<T>(val value: T)
                fun <T> single(value: T): kotlin.collections.List<T> = listOf(value)
                fun main() {
                    val missing: Int? = null
                    val first: Int? = 7
                    require(missing == null)
                    require(first != null)
                    require((first ?: 0) == 7)
                    require((missing ?: 9) == 9)
                    require(echo(8) == 8)
                    require(echo(null) == null)
                    require(box(1000) == box(1000))
                    require(box(1000) != box(1001))
                    val text: String? = "seven"
                    val length: Int? = text?.length
                    require((length ?: 0) == 5)
                    val noText: String? = null
                    require(noText?.length == null)
                    require(text!! == "seven")
                    var nullAssertionFailed = false
                    try {
                        val value = noText!!
                        require(value == "unreachable")
                    } catch (expected: NullPointerException) {
                        nullAssertionFailed = true
                    }
                    require(nullAssertionFailed)
                    var changing: Int? = null
                    changing = 7
                    require(changing == first)
                    changing = null
                    require(changing == null)
                    val slot = Slot(7)
                    require(slot.value == first)
                    slot.value = null
                    require(slot.value == null)
                    val broad: Any? = first
                    require(broad is Int)
                    require((broad as Int) == 7)
                    require((7 as Int) == 7)
                    val castBoolean: Any? = true
                    require(castBoolean is Boolean)
                    require((castBoolean as Boolean) == true)
                    val castByte: Any? = 7.toByte()
                    require(castByte is Byte)
                    require((castByte as Byte) == 7.toByte())
                    val castShort: Any? = 7.toShort()
                    require(castShort is Short)
                    require((castShort as Short) == 7.toShort())
                    val castInt: Any? = 7
                    require(castInt is Int)
                    require((castInt as Int) == 7)
                    val castLong: Any? = 7L
                    require(castLong is Long)
                    require((castLong as Long) == 7L)
                    val castFloat: Any? = 7.0f
                    require(castFloat is Float)
                    require((castFloat as Float) == 7.0f)
                    val castDouble: Any? = 7.0
                    require(castDouble is Double)
                    require((castDouble as Double) == 7.0)
                    val castChar: Any? = 'a'
                    require(castChar is Char)
                    require((castChar as Char) == 'a')
                    val castUByte: Any? = 7.toUByte()
                    require(castUByte is UByte)
                    require((castUByte as UByte) == 7.toUByte())
                    val castUShort: Any? = 7.toUShort()
                    require(castUShort is UShort)
                    require((castUShort as UShort) == 7.toUShort())
                    val castUInt: Any? = 7u
                    require(castUInt is UInt)
                    require((castUInt as UInt) == 7u)
                    val castULong: Any? = 7uL
                    require(castULong is ULong)
                    require((castULong as ULong) == 7uL)
                    fun invalidIntCast(value: Any?): Boolean {
                        try { value as Int } catch (expected: ClassCastException) { return true }
                        return false
                    }
                    require(invalidIntCast(7.toByte()))
                    require(invalidIntCast(7.toShort()))
                    require(invalidIntCast(7u))
                    require(invalidIntCast("seven"))
                    var nullCastFailed = false
                    try { echo(null) as Int } catch (expected: NullPointerException) { nullCastFailed = true }
                    require(nullCastFailed)
                    val absent: Any? = missing
                    require(absent == null)
                    require(absent is Int?)
                    require(null is Int?)
                    require((null as Int?) == null)
                    require(broad is Int?)
                    require(broad == box(7))
                    require(broad != absent)
                    val restored: Int? = broad as Int?
                    require(restored == 7)
                    val restoredNull: Int? = absent as Int?
                    require(restoredNull == null)
                    require(Box<Int?>(null).value == null)
                    require((Box<Int?>(4).value ?: 0) == 4)
                    require(single<Int?>(null)[0] == null)
                    require((single<Int?>(4)[0] ?: 0) == 4)
                    val ints = listOf<Int?>(7, null, 9, null)
                    require(ints.size == 4)
                    require((ints[0] ?: 0) == 7)
                    require(ints[1] == null)
                    require(ints.contains(null))
                    require(ints.indexOf(null) == 1)
                    require(ints.lastIndexOf(null) == 3)
                    require(ints.indexOf(9) == 2)
                    var total = 0
                    for (value in ints) total += value ?: 0
                    require(total == 16)
                    val universal: kotlin.collections.List<Any?> = ints
                    require(universal[0] == 7)
                    require(universal[1] == null)
                    require(universal.contains(null))
                    require(universal.indexOf(9) == 2)
                    val scalars: kotlin.collections.List<Any?> = listOf(7, 9)
                    require(scalars[0] == 7)
                    require(!scalars.contains(null))
                    require(emptyList<Int?>().isEmpty())
                    val strings = listOf<String?>("seven", null)
                    require(strings[1] == null)
                    require(strings.contains(null))
                    val equalText: String? = "seven!".substring(0, 5)
                    require(strings.contains(equalText))
                    require(strings.indexOf(equalText) == 0)
                    require(strings.lastIndexOf(equalText) == 0)
                    val broadStrings: kotlin.collections.List<Any?> = strings
                    var stringCount = 0
                    for (value in broadStrings) {
                        if (value == null) stringCount += 1
                        else require(value == "seven")
                    }
                    require(stringCount == 1)
                    val slots = listOf<Slot?>(slot, null)
                    require(slots[0] == slot)
                    require(slots[1] == null)
                    val array = arrayOf<Int?>(null, 4)
                    array[0] = 7
                    require((array[0] ?: 0) == 7)
                    array[1] = null
                    require(array[1] == null)
                    val mixed = listOf<Any?>(1000, null, "seven", slot)
                    require(mixed[0] == 1000)
                    require(mixed[1] == null)
                    require(!(mixed[2] is Int?))
                    require(mixed.contains(null))
                    require(mixed.indexOf(slot) == 3)
                    require((mixed[2] as String) == "seven")
                    require((mixed[3] as Slot) === slot)
                    val mixedArray = arrayOf<Any?>(1000, null, slot)
                    require(mixedArray[0] == 1000)
                    require(mixedArray[1] == null)
                    require(mixedArray[0] === mixedArray[0])
                    require(mixedArray[1] === null)
                    require((7 as Any?) == 7)
                    val textArray = arrayOf<String?>(null, "seven")
                    textArray[1] = null
                    require(textArray[0] == null && textArray[1] == null)
                    val slotArray = arrayOf<Slot?>(slot, null)
                    slotArray[0] = null
                    require(slotArray[0] == null && slotArray[1] == null)
                    var allocations = 0
                    while (allocations < 60000) {
                        box(allocations)
                        allocations += 1
                    }
                    require(universal[0] == 7)
                    require(universal[1] == null)
                    require(mixed[0] == 1000)
                    require(mixed[3] == slot)
                    println("nullable ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.nullableCollectionsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `supported scalars convert to Any without diagnostics`() =
        withAdapter { adapter ->
            listOf(
                "fun main() { val value: Any = true }",
                "fun main() { val value: Any = 1L }",
                "fun main() { val value: Any = 1.0f }",
                "fun main() { val value: Any = 1; println(value == true) }",
            ).forEach { source ->
                val result = adapter.compile(request(source))
                assertNotNull(result.artifact, result.diagnostics.toString())
                assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
            }
        }

    @Test
    fun `list index outside bounds compiles to trapped array access`() =
        withAdapter { adapter ->
            val source = "import kotlin.collections.listOf\nfun main() { val values = listOf(7); values[1] }"
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val decoded = ArtifactReader.read(bytes)
            assertTrue(
                decoded.modules
                    .flatMap { it.blocks }
                    .flatMap(Block::instructions)
                    .any { it is Instruction.ArrayLoad },
            )
            System.getProperty("compukter.vm.listBoundsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `list iterator resumes across quota slices`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.listOf
                fun main() {
                    val numbers = listOf(1, 2, 3)
                    var total = 0
                    for (round in 0 until 100) {
                        for (number in numbers) { total += number }
                    }
                    require(total == 600)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.listQuotaArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `list Any boxes survive quota slices and garbage collection`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.List
                import kotlin.collections.listOf
                fun main() {
                    val numbers: List<Int> = listOf(1, 2, 3)
                    val all: List<Any> = numbers
                    var total = 0
                    for (round in 0 until 1000) {
                        for (element in all) {
                            require(element == 1 || element == 2 || element == 3)
                            total += element as Int
                        }
                    }
                    require(total == 6000)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.listAnyQuotaArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `generic data classes preserve generated methods across specializations`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/generic-data-classes/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            System.getProperty("compukter.vm.genericDataClassesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `spread arguments preserve order copies and typed elements`() =
        withAdapter { adapter ->
            val source = repositoryFile("modules/common/compiler-k2/src/test/resources/kotlin/vararg-spread/main.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            System.getProperty("compukter.vm.varargSpreadArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `unsupported generic forms report source diagnostics without artifacts`() =
        withAdapter { adapter ->
            val unsupported =
                listOf(
                    "inline fun <reified T> keep(value: T): T = value\nfun main() { keep(1) }",
                    "interface Writer<in T> { fun write(value: T) }\nfun main() {}",
                    "class Box<out T>(val value: T)\nfun main() { Box(1) }",
                    "fun <T> erase(value: T): Any = value\nfun main() { erase(1) }",
                )
            unsupported.forEach { source ->
                val result = adapter.compile(request(source))
                assertNull(result.artifact, source)
                assertTrue(
                    result.diagnostics.any { diagnostic ->
                        diagnostic.severity.name == "ERROR" && diagnostic.path != null
                    },
                    result.diagnostics.toString(),
                )
            }
        }

    @Test
    fun `polymorphic recursion stops at specialization limit`() =
        withAdapter { adapter ->
            val source =
                """
                class Wrap<T>(val value: T)
                fun <T> grow(value: T) { grow(Wrap(value)) }
                fun main() { grow(1) }
                """.trimIndent()
            val result = adapter.compile(request(source))
            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any { diagnostic ->
                    diagnostic.code == "UNSUPPORTED_IR" && "exceeds 256" in diagnostic.message && diagnostic.path != null
                },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `guest object subset rejects secondary uninitialized and stateful shapes`() =
        withAdapter { adapter ->
            val unsupported =
                listOf(
                    "class Secondary(val value: Int) { constructor() : this(0) }\nfun main() { Secondary() }",
                    "class Uninitialized { lateinit var value: String }\nfun main() { Uninitialized() }",
                    "enum class Stateful(val code: Int) { ONE(1) }\nfun main() { Stateful.ONE }",
                )

            unsupported.forEach { source ->
                val result = adapter.compile(request(source))
                assertNull(result.artifact, source)
                assertTrue(
                    result.diagnostics.any { it.code == "UNSUPPORTED_IR" },
                    result.diagnostics.toString(),
                )
            }
        }

    @Test
    fun `immutable constructor property assignment remains rejected`() =
        withAdapter { adapter ->
            val result = adapter.compile(request("class Box(val value: Int)\nfun main() { val box = Box(1); box.value = 2 }"))
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `guest instance methods lower with deterministic owners flags and method ranges`() =
        withAdapter { adapter ->
            val source =
                """
                open class Base {
                    open fun value(): Int = 1
                }
                class Child : Base() {
                    override fun value(): Int = 2
                }
                class Inherited : Base()
                interface Reader {
                    fun read(): Int
                }
                class Box : Reader {
                    override fun read(): Int = 3
                }

                fun classValue(value: Base): Int = value.value()
                fun interfaceValue(value: Reader): Int = value.read()

                fun finalClassValue(value: Child): Int = value.value()
                fun finalInterfaceImplementation(value: Box): Int = value.read()
                fun inheritedValue(value: Inherited): Int = value.value()
                fun nullableValue(value: Child?): Int = value?.value() ?: -1
                fun boundFinalValue(value: Child): Int {
                    val read = value::value
                    return read()
                }

                fun unboundFinalValue(value: Child): Int {
                    val read: (Child) -> Int = Child::value
                    return read(value)
                }

                class EarlyReceiver {
                    val result = read()
                    val child = Child()
                    fun read(): Int = finalClassValue(child)
                }
                class EarlyBoundReceiver {
                    val result = read()
                    val child = Child()
                    fun read(): Int = boundFinalValue(child)
                }

                fun main() {
                    val child = Child()
                    val box = Box()
                    check(classValue(child) == 2)
                    check(interfaceValue(box) == 3)
                    check(finalClassValue(child) == 2)
                    check(finalInterfaceImplementation(box) == 3)
                    check(inheritedValue(Inherited()) == 1)
                    check(nullableValue(child) == 2)
                    check(nullableValue(null) == -1)
                    check(boundFinalValue(child) == 2)
                    check(unboundFinalValue(child) == 2)
                    var directNullCaught = false
                    try {
                        EarlyReceiver()
                    } catch (failure: NullPointerException) {
                        directNullCaught = true
                    }
                    check(directNullCaught)
                    var boundNullCaught = false
                    try {
                        EarlyBoundReceiver()
                    } catch (failure: NullPointerException) {
                        boundNullCaught = true
                    }
                    check(boundNullCaught)
                }
                """.trimIndent()

            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
            val namedTypes =
                application.types.withIndex().associateBy(
                    keySelector = { (_, type) -> application.strings[type.name.value.toInt()].toString() },
                    valueTransform = { it },
                )

            fun methods(name: String): List<ru.lazyhat.compukters.compiler.artifact.model.Function> {
                val (_, type) = assertNotNull(namedTypes[name], "missing $name in ${namedTypes.keys}")
                val start =
                    when (type) {
                        is NominalType.Class -> type.methodStart
                        is NominalType.Interface -> type.methodStart
                        else -> error("$name is not nominal")
                    }.toInt()
                val count =
                    when (type) {
                        is NominalType.Class -> type.methodCount
                        is NominalType.Interface -> type.methodCount
                        else -> error("$name is not nominal")
                    }.toInt()
                return application.functions.subList(start, start + count)
            }

            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            assertEquals(setOf(FunctionFlag.VIRTUAL), methods("Base").single().flags)
            assertEquals(setOf(FunctionFlag.VIRTUAL), methods("Child").single().flags)
            assertEquals(setOf(FunctionFlag.ABSTRACT), methods("Reader").single().flags)
            assertEquals(setOf(FunctionFlag.VIRTUAL), methods("Box").single().flags)
            assertTrue(methods("Reader").single().blockCount == 0u)
            assertTrue(listOf("Base", "Child", "Reader", "Box").flatMap(::methods).all { it.owner != null })

            fun body(name: String): List<Instruction> {
                val function = application.functions.single { application.strings[it.name.value.toInt()].toString() == name }
                val first = function.firstBlock.value.toInt()
                return application.blocks.subList(first, first + function.blockCount.toInt()).flatMap(Block::instructions)
            }

            assertTrue(body("finalClassValue").any { it is Instruction.Call })
            assertTrue(body("finalClassValue").none { it is Instruction.CallVirtual })
            assertTrue(body("finalInterfaceImplementation").any { it is Instruction.Call })
            assertTrue(body("finalInterfaceImplementation").none { it is Instruction.CallVirtual || it is Instruction.CallInterface })
            assertTrue(body("classValue").any { it is Instruction.CallVirtual })
            assertTrue(body("interfaceValue").any { it is Instruction.CallInterface })
            assertTrue(body("inheritedValue").any { it is Instruction.CallVirtual })
            val instructions = application.blocks.flatMap(Block::instructions)
            val childMethod = FunctionRef.Local(FunctionId.of(application.functions.indexOf(methods("Child").single()).toUInt()))
            assertTrue(instructions.filterIsInstance<Instruction.Call>().any { it.function == childMethod })
            assertTrue(instructions.filterIsInstance<Instruction.CallVirtual>().none { it.function == childMethod })
            assertTrue(instructions.any { it is Instruction.CallVirtual })
            assertTrue(instructions.any { it is Instruction.CallInterface })
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.dispatchArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `guest instance methods reject unsupported callable shapes`() =
        withAdapter { adapter ->
            val unsupported =
                listOf(
                    "class Worker { suspend fun run() {} }\nfun main() {}" to "suspend functions are unsupported",
                    "open class Box { open fun <T> keep(value: T): T = value }\nfun main() { Box() }" to "generic virtual",
                    "class Scope { fun String.sizeAgain(): Int = length }\nfun main() { Scope() }" to "member extension functions",
                )

            unsupported.forEach { (source, message) ->
                val result = adapter.compile(request(source))

                assertNull(result.artifact, source)
                assertTrue(
                    result.diagnostics.any { it.code == "UNSUPPORTED_IR" && message in it.message },
                    result.diagnostics.toString(),
                )
            }
        }

    @Test
    fun `both legal main forms lower deterministically with an explicit entry contract`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    "fun main() {}" to 0,
                    "fun main(args: Array<String>) {}" to 1,
                )

            sources.forEach { (source, expectedTag) ->
                val first = adapter.compile(request(source))
                val second = adapter.compile(request(source))
                val firstBytes = assertNotNull(first.artifact).toByteArray()
                val secondBytes = assertNotNull(second.artifact).toByteArray()

                assertContentEquals(firstBytes, secondBytes)
                assertEquals(expectedTag, firstBytes[48].toInt() and 0xff)
                assertTrue(first.diagnostics.none { it.severity.name == "ERROR" })
            }
        }

    @Test
    fun `suspend declarations are rejected because Guest tasks suspend transparently`() =
        withAdapter { adapter ->
            val result = adapter.compile(request("suspend fun main() {}"))

            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any {
                    it.code == "UNSUPPORTED_IR" &&
                        "suspend functions are unsupported; Guest tasks suspend transparently" in it.message
                },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `string array entry lowers deterministically for vm argv conformance`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.terminal.*

                fun main(args: Array<String>) {
                    Terminal.write(args[0] + ":" + args[1])
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertEquals(1, artifact[48].toInt() and 0xff)
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.argvArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `entry policy rejects duplicate and invalid main functions`() =
        withAdapter { adapter ->
            val duplicate =
                adapter.compile(
                    request(
                        "a/Main.kt" to "package a\nfun main() {}",
                        "b/Main.kt" to "package b\nfun main() {}",
                    ),
                )
            val invalid =
                listOf(
                    adapter.compile(request("fun main(value: String) {}")),
                    adapter.compile(request("fun main(value: Array<Int>) {}")),
                    adapter.compile(request("fun main(value: Array<String>?) {}")),
                    adapter.compile(request("fun main(): Int = 0")),
                )

            (listOf(duplicate) + invalid).forEach { result ->
                assertNull(result.artifact)
                assertTrue(result.diagnostics.any { it.category == DiagnosticCategory.TARGET && it.code == "INVALID_ENTRY_POINT" })
            }
        }

    @Test
    fun `entry policy rejects a project without main`() =
        withAdapter { adapter ->
            val result = adapter.compile(request("val answer: Int = 42"))

            assertNull(result.artifact)
            assertTrue(
                result.diagnostics.any {
                    it.category == DiagnosticCategory.TARGET && it.code == "INVALID_ENTRY_POINT"
                },
                result.diagnostics.toString(),
            )
        }

    @Test
    fun `string arrays can be constructed read and written`() =
        withAdapter { adapter ->
            val source =
                """
                fun main(args: Array<String>) {
                    val empty = emptyArray<String>()
                    val values = arrayOf(args[0], "")
                    values[1] = args[1]
                    empty.size
                    values[0]
                    values[1]
                }
                """.trimIndent()

            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
        }

    @Test
    fun `reference arrays preserve Guest class elements and aliases`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import kotlin.math.Vector3f
                        class Node(val value: Int)
                        value class Id(val value: Int)
                        value class Label(val value: String)
                        class Box(val text: String)
                        class Cell<T>(val value: T)

                        fun <T> getMaybe(values: Array<T?>): T? = values[0]
                        fun <T> putMaybe(values: Array<T?>, item: T?) { values[0] = item }
                        fun <T> single(value: T): Array<T> = arrayOf(value)
                        fun <T> readFirst(values: Array<T>): T = values[0]
                        fun <T> replaceFirst(values: Array<T>, value: T) { values[0] = value }

                        fun <T> initializedCells(size: Int, init: (Int) -> Cell<T>): Array<Cell<T>> = Array(size, init)
                        fun makeNode(index: Int): Node = Node(index + 10)
                        fun sizeArgument(log: MutableList<String>): Int { log.add("size"); return 3 }
                        fun initializerArgument(log: MutableList<String>): (Int) -> Node {
                            log.add("initializer")
                            return { index -> log.add("${'$'}index"); Node(index) }
                        }

                        fun main() {
                            val rows = Array(2) { row -> Array(3) { col -> row * 10 + col } }
                            val optional = arrayOfNulls<Array<Int>>(3)
                            putMaybe(optional, rows[1])
                            val shared = getMaybe(optional)!!
                            shared[2] = 77
                            require(rows[1][2] == 77 && optional[1] == null)
                            val tree = arrayOf(optional, arrayOfNulls<Array<Int>>(1))
                            require(tree[0] === optional && tree[1][0] == null)
                            val bytes = byteArrayOf(1, 2, 3)
                            val blobs = arrayOfNulls<ByteArray>(3)
                            putMaybe(blobs, bytes)
                            val copy = blobs.copyOf(5)
                            require(copy[0] === bytes && copy[4] == null)
                            putMaybe(blobs, null)
                            require(getMaybe(blobs) == null)
                            val list = ArrayList<ByteArray>()
                            for (i in 0 until 24) list.add(byteArrayOf(i.toByte()))
                            require(list.removeAt(1)[0].toInt() == 1)
                            val stringRows = arrayOfNulls<Array<String>>(2)
                            stringRows[0] = arrayOf("ok")
                            require(stringRows[0]!![0] == "ok")
                            val points2d = Array(2) { arrayOf(Node(it)) }
                            val maybeNodes = arrayOfNulls<Array<Node?>>(1)
                            maybeNodes[0] = arrayOf(points2d[1][0], null)
                            val primitives = arrayOf(intArrayOf(12), intArrayOf(19))
                            require(primitives[1][0] == 19)
                            val first = Node(1)
                            val nodes = arrayOf(first, Node(2))
                            val alias = nodes
                            require(nodes.size == 2)
                            require(alias[0].value == 1)
                            alias[1] = first
                            require(nodes[1].value == 1)
                            val boxes = arrayOf(Box("a"), Box("b"))
                            require(boxes[0].text == "a")
                            require(boxes[1].text == "b")
                            require(emptyArray<Node>().size == 0)
                            val genericNodes = single(Node(5))
                            require(readFirst(genericNodes).value == 5)
                            replaceFirst(genericNodes, Node(6))
                            require(genericNodes[0].value == 6)
                            val genericBoxes = single(Box("c"))
                            require(readFirst(genericBoxes).text == "c")
                            val cells = arrayOf(Cell(7), Cell(8))
                            require(cells[1].value == 8)
                            val mixedNode = Node(9)
                            val mixed = arrayOf<Any>(7, mixedNode, "word")
                            val mixedAlias = mixed
                            require(mixed.size == 3)
                            require(mixed[0] is Int)
                            require((mixed[0] as Int) == 7)
                            require(mixed[0] === mixedAlias[0])
                            require(mixed[1] === mixedNode)
                            mixedAlias[0] = 11
                            mixedAlias[1] = Box("changed")
                            mixedAlias[2] = mixedNode
                            require((mixed[0] as Int) == 11)
                            require(mixed[2] === mixedNode)
                            require(emptyArray<Any>().size == 0)
                            val log = ArrayList<String>()
                            val ordered = Array(sizeArgument(log), initializerArgument(log))
                            require(log.size == 5 && log[0] == "size" && log[1] == "initializer" && log[2] == "0" && log[3] == "1" && log[4] == "2")
                            require(ordered[2].value == 2)
                            var calls = 0
                            val empty = Array<Node>(0) { calls += 1; Node(it) }
                            require(empty.size == 0 && calls == 0)
                            var rejected = false
                            try {
                                Array<Node>(-1) { calls += 1; Node(it) }
                            } catch (error: NegativeArraySizeException) { rejected = true }
                            require(rejected && calls == 0)
                            log.clear()
                            try { Array(-1, initializerArgument(log)) }
                            catch (error: NegativeArraySizeException) { log.add("negative") }
                            require(log.size == 2 && log[0] == "initializer" && log[1] == "negative")
                            var completed = 0
                            var propagated = false
                            try {
                                Array<Node>(4) {
                                    require(it == completed)
                                    completed += 1
                                    if (it == 2) throw IllegalStateException("initializer stopped")
                                    Node(it)
                                }
                            } catch (error: IllegalStateException) {
                                propagated = error.message == "initializer stopped"
                            }
                            require(propagated && completed == 3)
                            val initializedNodes = Array(3, ::makeNode)
                            require(initializedNodes[0].value == 10 && initializedNodes[2].value == 12)
                            val constructor: (Int) -> Node = ::Node
                            val referenced = Array(2, constructor)
                            require(referenced[1].value == 1)
                            val offset = 5
                            val callback: (Int) -> String = { "item${'$'}{it + offset}" }
                            val strings = Array(2, callback)
                            require(strings[0] == "item5" && strings[1] == "item6")
                            val typedCells = Array(2) { Cell("cell${'$'}it") }
                            require(typedCells[1].value == "cell1")
                            val genericCells = initializedCells(2) { Cell("generic") }
                            require(genericCells[1].value == "generic")
                            val nullable = Array<Node?>(2) { if (it == 0) first else null }
                            require(nullable[0] === first && nullable[1] == null)
                            val boxed = Array<Int?>(3) { if (it == 1) null else it }
                            require(boxed[0] == 0 && boxed[1] == null && boxed[2] == 2)
                            require(Array<Boolean?>(1) { true }[0] == true)
                            require(Array<Byte?>(1) { (-7).toByte() }[0] == (-7).toByte())
                            require(Array<Short?>(1) { (-300).toShort() }[0] == (-300).toShort())
                            require(Array<Char?>(1) { 'x' }[0] == 'x')
                            require(Array<Long?>(1) { 4294967296L }[0] == 4294967296L)
                            require(Array<Float?>(1) { 1.5f }[0] == 1.5f)
                            require(Array<Double?>(1) { 2.5 }[0] == 2.5)
                            require(Array<UByte?>(1) { 255u.toUByte() }[0] == 255u.toUByte())
                            require(Array<UShort?>(1) { 65535u.toUShort() }[0] == 65535u.toUShort())
                            require(Array<UInt?>(1) { UInt.MAX_VALUE }[0] == UInt.MAX_VALUE)
                            require(Array<ULong?>(1) { ULong.MAX_VALUE }[0] == ULong.MAX_VALUE)
                            val ids = Array(3) { Id(it) }
                            require(ids[2].value == 2)
                            val labels = Array(2) { Label("label${'$'}it") }
                            require(labels[1].value == "label1")
                            val points = Array(8) { Vector3f(it.toFloat(), 1f, -1f) }
                            require(points[7] == Vector3f(7f, 1f, -1f))
                            points[0] = Vector3f(9f, 8f, 7f)
                            val nullablePoints = Array<Vector3f?>(2) { if (it == 0) points[0] else null }
                            require(nullablePoints[0] == points[0] && nullablePoints[1] == null)
                            val universal = Array<Any>(3) { if (it == 0) 7 else if (it == 1) first else "word" }
                            require((universal[0] as Int) == 7 && universal[1] === first && universal[2] == "word")
                            val gcNodes = Array(32) { index ->
                                var churn = 0
                                while (churn < 2000) { Node(churn); churn += 1 }
                                Node(index)
                            }
                            require(gcNodes[0].value == 0 && gcNodes[31].value == 31)
                            var allocation = 0
                            while (allocation < 60000) {
                                Node(allocation)
                                allocation = allocation + 1
                            }
                            require(tree[0][0]!![2] == 77)
                            require(copy[0]!![1].toInt() == 2 && list[22][0].toInt() == 23)
                            require(maybeNodes[0]!![0]!!.value == 1)
                            require(nodes[0].value == 1)
                            require(points[0] == Vector3f(9f, 8f, 7f) && points[7].x == 7f)
                            require(initializedNodes[2].value == 12 && labels[1].value == "label1")
                            require(boxed[2] == 2 && typedCells[1].value == "cell1")
                            require(boxes[1].text == "b")
                            require((mixed[0] as Int) == 11)
                            require(mixed[2] === mixedNode)
                        }
                        """.trimIndent(),
                    ),
                )

            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.referenceArrayArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `reference array loops preserve specialized elements source identity and cleanup for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.math.Vector3f
                class Node(val value: Int)
                class Cell<T>(val value: T)
                class Source(var calls: Int, var values: Array<Node>)
                value class Id(val value: Int)
                value class Label(val value: String)
                fun selected(source: Source): Array<Node> { source.calls += 1; return source.values }
                fun <T> last(values: Array<T>, fallback: T): T {
                    var result = fallback
                    for (value in values) result = value
                    return result
                }
                fun main() {
                    val first = Node(1)
                    val original = arrayOf(first, Node(2), Node(3))
                    val source = Source(0, original)
                    var sum = 0
                    for (node in selected(source)) {
                        source.values = arrayOf(Node(100))
                        original[1] = Node(7)
                        sum += node.value
                    }
                    check(source.calls == 1 && sum == 11 && original[0] === first)
                    check(last(original, first).value == 3)
                    check(last(emptyArray<Node>(), first) === first)
                    var empty = 0
                    for (node in emptyArray<Node>()) empty += node.value
                    check(empty == 0)

                    var text = ""
                    for (value in arrayOf("a", "b", "c")) text += value
                    check(text == "abc")
                    check(last(arrayOf("a", "b"), "") == "b")
                    var nullableSum = 0
                    for (node in arrayOf<Node?>(first, null, Node(4))) nullableSum += node?.value ?: 0
                    check(nullableSum == 5)
                    for (value in arrayOf<Int?>(2, null, 3)) nullableSum += value ?: 0
                    check(nullableSum == 10)
                    check(last(arrayOf<Int?>(2, null, 9), null) == 9)
                    var doubles = 0.0
                    for (value in arrayOf<Double?>(1.5, null, 2.5)) doubles += value ?: 0.0
                    check(doubles == 4.0)
                    for (cell in arrayOf(Cell("x"), Cell("y"))) text += cell.value
                    check(text == "abcxy")
                    check(last(arrayOf(Cell(6), Cell(7)), Cell(0)).value == 7)

                    var ids = 0
                    for (id in arrayOf(Id(3), Id(4))) ids += id.value
                    check(ids == 7 && last(arrayOf(Id(5)), Id(0)).value == 5)
                    for (id in arrayOf<Id?>(Id(8), null)) ids += id?.value ?: 0
                    check(ids == 15)
                    for (label in arrayOf(Label("z"))) text += label.value
                    check(text == "abcxyz")
                    var x = 0f
                    for (point in Array(4) { Vector3f(it.toFloat(), 1f, -1f) }) x += point.x
                    check(x == 6f)
                    check(last(arrayOf(Vector3f(4f, 5f, 6f)), Vector3f(0f, 0f, 0f)).z == 6f)
                    for (point in arrayOf<Vector3f?>(Vector3f(2f, 0f, 0f), null)) x += point?.x ?: 0f
                    check(x == 8f)

                    var objects = 0
                    for (value in arrayOf<Any>(first, "word", 7, Id(9))) {
                        if (value is Node) { check(value === first); objects += value.value }
                        if (value is String) objects += value.length
                        if (value is Int) objects += value
                        if (value is Id) objects += value.value
                    }
                    check(objects == 21)

                    var visited = 0
                    var cleaned = 0
                    var enclosing = 0
                    try {
                        outer@ for (node in Array(5) { Node(it) }) {
                            do {
                                try {
                                    visited += 1
                                    if (node.value == 1) continue@outer
                                    if (node.value == 3) break@outer
                                    sum += node.value
                                    continue@outer
                                } finally { cleaned += 1 }
                            } while (true)
                        }
                        check(visited == 4 && cleaned == 4 && enclosing == 0 && sum == 13)
                    } finally { enclosing += 1 }
                    check(enclosing == 1)
                    var local = 0
                    for (node in original) {
                        if (node.value == 1) continue
                        local += node.value
                        break
                    }
                    check(local == 7)
                    var skipped = 0
                    target@ for (value in 1..3) {
                        for (node in original) { skipped += node.value; continue@target }
                    }
                    check(skipped == 3)

                    var caught = 0
                    try {
                        for (node in original) {
                            try { error("body") } finally { cleaned += 1 }
                        }
                    } catch (failure: IllegalStateException) { caught += 1 }
                    check(caught == 1 && cleaned == 5)
                    var churn = 0
                    for (node in Array(8) { Node(it) }) {
                        var allocations = 0
                        while (allocations < 3000) { Node(allocations); allocations += 1 }
                        churn += node.value
                    }
                    check(churn == 28 && original[0] === first)
                    var quota = 0
                    for (node in Array(1000) { Node(it) }) { quota += 1 }
                    check(quota == 1000)
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact, second.diagnostics.joinToString()).toByteArray())
            System.getProperty("compukter.vm.referenceArrayArtifact")?.let { output ->
                Path.of("$output.loops.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `primitive generic arrays specialize dense storage and reference boundary copies for vm execution`() =
        withAdapter { adapter ->
            data class Case(
                val name: String,
                val first: String,
                val last: String,
                val scalar: ValueType,
                val storage: ArrayStorage,
            )
            val cases =
                listOf(
                    Case("Boolean", "false", "true", ValueType.Bool, ArrayStorage.NATURAL),
                    Case("Byte", "(-128).toByte()", "127.toByte()", ValueType.I32, ArrayStorage.I8),
                    Case("Short", "(-32768).toShort()", "32767.toShort()", ValueType.I32, ArrayStorage.I16),
                    Case("Char", "'\\u0000'", "'\\uffff'", ValueType.Char, ArrayStorage.NATURAL),
                    Case("Int", "-2147483647 - 1", "2147483647", ValueType.I32, ArrayStorage.NATURAL),
                    Case("Long", "-9223372036854775807L - 1L", "9223372036854775807L", ValueType.I64, ArrayStorage.NATURAL),
                    Case("Float", "-1.25f", "2.5f", ValueType.F32, ArrayStorage.NATURAL),
                    Case("Double", "-1.25", "2.5", ValueType.F64, ArrayStorage.NATURAL),
                    Case("UByte", "0.toUByte()", "255.toUByte()", ValueType.I32, ArrayStorage.U8),
                    Case("UShort", "0.toUShort()", "65535.toUShort()", ValueType.I32, ArrayStorage.U16),
                    Case("UInt", "0u", "4294967295u", ValueType.I32, ArrayStorage.U32),
                    Case("ULong", "0uL", "18446744073709551615uL", ValueType.I64, ArrayStorage.U64),
                )
            val calls =
                cases.joinToString("\n") { case ->
                    """
                    exercise(arrayOf<${case.name}>(${case.first}, ${case.last}, ${case.last}), ${case.first}, ${case.last})
                    var calls${case.name} = 0
                    val initialized${case.name} = Array(3) { index -> calls${case.name} += 1; if (index == 0) ${case.first} else ${case.last} }
                    check(calls${case.name} == 3)
                    exercise(initialized${case.name}, ${case.first}, ${case.last})
                    check(emptyArray<${case.name}>().size == 0)
                    var negative${case.name} = false
                    try { Array(-1) { calls${case.name} += 100; ${case.first} } } catch (e: NegativeArraySizeException) { negative${case.name} = true }
                    check(negative${case.name} && calls${case.name} == 3)
                    """.trimIndent()
                }
            val source =
                """
                class Store<T>(var values: Array<T>) {
                    fun first(): T = values[0]
                }
                fun <T : Any> exercise(values: Array<T>, first: T, last: T) {
                    check(values.size == 3 && values[0] == first && values[2] == last)
                    val store = Store(values)
                    check(store.first() == first)
                    val opaque: Any = values
                    check(opaque === values && (opaque is IntArray) == false)
                    val scalar: Any = values[0] as Any
                    check(scalar == first)
                    val copy = values.copyOf()
                    check(copy !== values && copy[0] == first && copy[2] == last)
                    values.copyInto(copy, 1, 0, 2)
                    check(copy[1] == first && copy[2] == last)
                    copy.copyInto(copy, 0, 1, 3)
                    check(copy[0] == first && copy[1] == last)
                    copy[0] = last
                    check(values[0] == first)
                    var count = 0
                    for (value in values) { check(value == first || value == last); count += 1 }
                    check(count == 3)
                    val nullable = values.copyOf(5)
                    check(nullable.size == 5 && nullable[0] == first && nullable[2] == last && nullable[3] == null && nullable[4] == null)
                    nullable[0] = null
                    values.copyInto(nullable, 1, 0, 3)
                    check(nullable[0] == null && nullable[1] == first && nullable[3] == last)
                    val any = arrayOf<Any>("keep", "keep", "keep", "keep")
                    values.copyInto(any, 1, 0, 3)
                    check(any[0] == "keep" && any[1] == first && any[2] == last && any[3] == last)
                    var failed = false
                    try { values.copyInto(any, 2, 0, 3) } catch (e: IndexOutOfBoundsException) { failed = true }
                    check(failed && any[0] == "keep" && any[1] == first && any[2] == last && any[3] == last)
                    failed = false
                    try { values.copyInto(any, 0, 3, 2) } catch (e: IndexOutOfBoundsException) { failed = true }
                    check(failed)
                    failed = false
                    try { values.copyInto(any, 0, -1, 0) } catch (e: IndexOutOfBoundsException) { failed = true }
                    check(failed)
                    failed = false
                    try { values.copyInto(any, 0, 0, 2147483647) } catch (e: IndexOutOfBoundsException) { failed = true }
                    check(failed && any[0] == "keep" && any[1] == first && any[2] == last && any[3] == last)
                    failed = false
                    try { values.copyInto(any, 2147483647, 0, 1) } catch (e: IndexOutOfBoundsException) { failed = true }
                    check(failed && any[0] == "keep")
                    values.copyInto(any, 4, 3, 3)
                    failed = false
                    try { values.copyInto(any, 5, 3, 3) } catch (e: IndexOutOfBoundsException) { failed = true }
                    check(failed)
                    check(values.copyOf(1)[0] == first && values.copyOf(0).size == 0)
                    failed = false
                    try { values.copyOf(-1) } catch (e: NegativeArraySizeException) { failed = true }
                    check(failed)
                    failed = false
                    try { values[3] } catch (e: IndexOutOfBoundsException) { failed = true }
                    check(failed)
                }
                fun main() {
                    $calls
                    val original = arrayOf(1, 2, 3)
                    val opaque: Any = original
                    val recovered = opaque as Array<Int>
                    recovered[0] = 7
                    check(original[0] == 7)
                    var invalidCast = false
                    try { opaque as IntArray } catch (e: ClassCastException) { invalidCast = true }
                    check(invalidCast)
                    var cleanup = 0
                    outer@ for (value in original) {
                        try { for (other in original) { if (other == 2) continue@outer } }
                        finally { cleanup += 1 }
                    }
                    check(cleanup == 3)
                    var selected = original
                    var sourceCalls = 0
                    val select: () -> Array<Int> = { sourceCalls += 1; selected }
                    var total = 0
                    for (value in select()) { total += value; selected = arrayOf(99); original[2] = 8 }
                    check(sourceCalls == 1 && total == 17)
                    var callbackCalls = 0
                    val init: (Int) -> Int = { index -> callbackCalls += 1; index + 10 }
                    check(Array(2, init)[1] == 11 && callbackCalls == 2)
                    try { Array(3) { if (it == 1) throw IllegalArgumentException("initializer"); callbackCalls += 1; it } }
                    catch (e: IllegalArgumentException) { check(callbackCalls == 3) }
                    val floats = arrayOf(-0.0f, Float.NaN, Float.POSITIVE_INFINITY)
                    val doubles = arrayOf(-0.0, Double.NaN, Double.NEGATIVE_INFINITY)
                    check(1f / floats.copyOf()[0] == Float.NEGATIVE_INFINITY)
                    val nanFloat = floats.copyOf(4)[1]!!
                    check(nanFloat != nanFloat && floats[2] == Float.POSITIVE_INFINITY)
                    check(1.0 / doubles.copyOf()[0] == Double.NEGATIVE_INFINITY)
                    val nanDouble = doubles.copyOf(4)[1]!!
                    check(nanDouble != nanDouble && doubles[2] == Double.NEGATIVE_INFINITY)
                    val retained = Array(4000) { it }
                    for (iteration in 0..15) {
                        val transient = retained.copyOf(4001)
                        check(transient[3999] == 3999 && transient[4000] == null)
                        check(retained[0] == 0 && retained[3999] == 3999)
                    }
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            assertFalse(first.hasErrors, first.diagnostics.joinToString())
            val bytes = requireNotNull(first.artifact).toByteArray()
            assertContentEquals(bytes, requireNotNull(second.artifact).toByteArray())
            val artifact = ArtifactReader.read(bytes)
            val app = artifact.modules.single { it.kind == ModuleKind.APPLICATION }
            for (case in cases) {
                val array =
                    app.types.filterIsInstance<NominalType.Array>().single {
                        app.strings[it.name.value.toInt()].toString() ==
                            "Array<${case.name}>"
                    }
                assertEquals(case.scalar, array.element, case.name)
                assertEquals(case.storage, array.storage, case.name)
            }
            System.getProperty("compukter.vm.referenceArrayArtifact")?.let { output ->
                Path.of("$output.packed.cpkt").writeBytes(bytes)
            }
        }

    @Test
    fun `guest arrays reject stored iterators`() =
        withAdapter { adapter ->
            listOf(
                "fun main() { val iterator = arrayOf(1).iterator(); check(iterator.hasNext()) }",
                "fun main() { val iterator = arrayOf(\"a\").iterator(); check(iterator.hasNext()) }",
            ).forEach { source ->
                val result = adapter.compile(request(source))
                assertNull(result.artifact, source)
                assertTrue(result.hasErrors, result.diagnostics.toString())
            }
        }

    @Test
    fun `native builtins expose only the supported string and array operations`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        fun main(args: Array<String>) {
                            val values = arrayOf(args[0], "")
                            val tail = values.copyOfRange(1, values.size)
                            val chars = CharArray(2)
                            chars[0] = 'o'
                            chars[1] = 'k'
                            val text = chars.concatToString(0, chars.size)
                            if (text.substring(0, 1) == tail[0]) return
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `string arrays support copyOfRange and supported default arguments`() =
        withAdapter { adapter ->
            val source =
                """
                fun select(args: Array<String> = emptyArray()): Array<String> =
                    args.copyOfRange(1, args.size)

                fun main(args: Array<String>) {
                    select()
                    select(arrayOf("prefix", args[0]))[0]
                }
                """.trimIndent()

            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
        }

    @Test
    fun `string array entry supports bounded loop access`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        fun main(args: Array<String>) {
                            var index = 0
                            while (index < args.size) {
                                val value = args[index]
                                index = index + value.length
                            }
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `multi-file terminal program lowers through trusted symbols`() =
        withAdapter { adapter ->
            val request =
                request(
                    "project/greeting.kt" to
                        "fun greeting(name: String): String = \"Hello, \" + name + \"!\"",
                    "project/main.kt" to
                        """
                        import compukter.terminal.*

                        fun main() {
                            Terminal.write(greeting("Ada"))
                            Terminal.readEvent()
                        }
                        """.trimIndent(),
                )
            val result = adapter.compile(request)
            val repeated = adapter.compile(request)

            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
            assertContentEquals(artifact.toByteArray(), assertNotNull(repeated.artifact).toByteArray())
            System.getProperty("compukter.vm.kotlinSubsetArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact.toByteArray())
            }
        }

    @Test
    fun `ordinary main lowers trusted terminal wait as vm blocking`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.terminal.*

                fun main() {
                    val event = Terminal.readEvent()
                    if (event is TerminalEvent.Text) Terminal.write("event")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.blockingCallArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `primitive char array lowers deterministically for exact utf16 materialization`() =
        withAdapter { adapter ->
            val request =
                request(
                    "project/main.kt" to
                        """
                        import compukter.redstone.Redstone
                        import compukter.terminal.*
                        import kotlin.text.contains
                        import kotlin.text.endsWith
                        import kotlin.text.indexOf
                        import kotlin.text.startsWith
                        import kotlin.text.toIntOrNull

                        fun main() {
                            val value = CharArray(5)
                            value[0] = 'A'
                            value[1] = '\uD83D'
                            value[2] = '\uDE00'
                            value[3] = 'Z'
                            value[4] = '!'
                            val last = value[value.size - 1]
                            if (last == '!') Terminal.write(value.concatToString(0, 4))
                            val number = 2
                            val enabled = true
                            val marker = 'x'
                            Terminal.write("${'$'}number/${'$'}enabled/${'$'}marker/${'$'}{Redstone.left}")
                            require("banana".startsWith("ban"))
                            require(!"banana".startsWith("ana"))
                            require(!"ban".startsWith("banana"))
                            require("banana".endsWith("ana"))
                            require(!"banana".endsWith("ban"))
                            require(!"ana".endsWith("banana"))
                            require("banana".startsWith("") && "banana".endsWith(""))
                            require("banana".contains("nan"))
                            require(!"banana".contains("none"))
                            require("banana".indexOf("ana") == 1)
                            require("banana".indexOf("ana", 2) == 3)
                            require("banana".indexOf("ana", -8) == 1)
                            require("banana".indexOf("ana", 99) == -1)
                            require("banana".indexOf("") == 0)
                            require("banana".indexOf("", -8) == 0)
                            require("banana".indexOf("", 99) == 6)
                            require("".indexOf("") == 0)
                            require("".indexOf("x") == -1)
                            require("\uD83D\uDE00".indexOf("\uDE00") == 1)
                            require("0".toIntOrNull() == 0)
                            require("+00123".toIntOrNull() == 123)
                            require("-0".toIntOrNull() == 0)
                            require("2147483647".toIntOrNull() == Int.MAX_VALUE)
                            require("-2147483648".toIntOrNull() == Int.MIN_VALUE)
                            require("".toIntOrNull() == null)
                            require("+".toIntOrNull() == null)
                            require("-".toIntOrNull() == null)
                            require("2147483648".toIntOrNull() == null)
                            require("-2147483649".toIntOrNull() == null)
                            require(" 12".toIntOrNull() == null)
                            require("12 ".toIntOrNull() == null)
                            require("1.2".toIntOrNull() == null)
                            require("\u0661".toIntOrNull() == null)
                        }
                        """.trimIndent(),
                )
            val first = adapter.compile(request)
            val second = adapter.compile(request)

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.kotlinSubsetArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `specialized IntArray lowers to unboxed primitive array instructions`() =
        withAdapter { adapter ->
            val source =
                """
                fun next(value: Int): Int = value + 1
                // The optimizer folds sizes of locally allocated arrays.
                fun length(values: IntArray): Int = values.size

                fun main() {
                    val allocated = IntArray(2)
                    allocated[0] = next(6)
                    val literal = intArrayOf(next(8), next(10))
                    allocated[1] = literal[0] + literal[1] + length(literal)
                    require(allocated.size == 2)
                    require(allocated[0] == 7)
                    require(allocated[1] == 22)
                    IntArray(0)
                    intArrayOf()
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(artifact).modules.single { it.kind == ModuleKind.APPLICATION }
            val instructions = application.blocks.flatMap(Block::instructions)

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            assertTrue(instructions.count { it is Instruction.NewArray } >= 4)
            assertTrue(instructions.any { it is Instruction.ArrayLength })
            assertTrue(instructions.any { it is Instruction.ArrayLoad })
            assertTrue(instructions.any { it is Instruction.ArrayStore })
            assertTrue(instructions.none { it is Instruction.NewObject })
        }

    @Test
    fun `unsupported IntArray forms publish no artifact`() =
        withAdapter { adapter ->
            listOf(
                "fun main() { val values = intArrayOf(1); values.iterator() }",
                "fun main() { val values = intArrayOf(1); values.indices }",
            ).forEach { source ->
                val result = adapter.compile(request(source))

                assertNull(result.artifact, source)
                assertTrue(result.hasErrors, source)
            }
        }

    @Test
    fun `same nominal identity and null comparison retain legacy forms with current runtime library`() =
        withAdapter { adapter ->
            val source =
                """
                class Box
                fun main() {
                    val value = Box()
                    val missing: Box? = null
                    val first = value === value
                    val second = value !== missing
                    val third = missing === null
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertEquals(AbiVersion(1u, 0u), ArtifactReader.read(bytes).minimumRuntimeAbi)
        }

    @Test
    fun `integer facts prune proven guards and preserve uncertain or trapping paths`() =
        withAdapter { adapter ->
            val source =
                """
                fun constant(seed: Int): Int {
                    val a = 10
                    val b = a * 3 + 1
                    return if (b == 31) seed + b else seed / (seed - seed)
                }
                fun masked(seed: Int): Int {
                    val a = IntArray(16)
                    val k = seed and 15
                    return if (k >= 0 && k < a.size) a[k] else -1
                }
                fun edge(k: Int): Int {
                    if (k < 0) return 7
                    if (k >= 16) return 9
                    return if (k >= 0 && k < 16) k else 8
                }
                fun merged(seed: Int, flag: Boolean): Int {
                    val k = if (flag) seed and 7 else (seed and 3) + 10
                    return if (k < 16) k else 99
                }
                fun maybe(seed: Int): Int {
                    val k = seed and 31
                    return if (k < 16) k else -1
                }
                fun wrap(seed: Int): Int {
                    val k = (seed and 31) + 2147483640
                    return if (k < 0) 3 else 4
                }
                fun effect(value: Int): Int {
                    val result = 5 / value
                    val fixed = result and 0
                    return fixed
                }
                fun main() {
                    check(constant(11) == 42 && masked(-1) == 0)
                    check(edge(-1) == 7 && edge(16) == 9 && edge(15) == 15)
                    check(merged(0, true) == 0 && merged(-1, false) == 13)
                    check(maybe(16) == -1 && wrap(0) == 4 && wrap(8) == 3 && effect(1) == 0)
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val app = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }

            fun code(name: String): List<Instruction> {
                val function = app.functions.single { app.strings[it.name.value.toInt()].toString() == name }
                val start = function.firstBlock.value.toInt()
                return app.blocks.subList(start, start + function.blockCount.toInt()).flatMap(Block::instructions)
            }
            assertTrue(code("constant").none { it is Instruction.Multiply || it is Instruction.Divide || it is Instruction.Branch })
            assertTrue(code("masked").none { it is Instruction.ArrayLength || it is Instruction.Branch })
            assertTrue(code("masked").any { it is Instruction.ArrayLoad })
            assertEquals(2, code("edge").count { it is Instruction.Branch })
            assertEquals(1, code("merged").count { it is Instruction.Branch })
            for (name in listOf("maybe", "wrap")) assertTrue(code(name).any { it is Instruction.Branch }, name)
            assertTrue(code("effect").any { it is Instruction.Divide })
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
        }

    @Test
    fun `specialized IntArray lowers deterministically for vm conformance`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.terminal.*

                fun booleanArrayCopies() {
                    val original = BooleanArray(3) { true }
                    val grown = original.copyOf(5)
                    require(grown[2] == true && grown[3] == false)
                    require(original.copyOf()[0] == true && original.copyOf(0).size == 0)
                    grown[1] = false
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == true && grown[2] == false && grown[3] == true)
                    val destination = BooleanArray(4)
                    original.copyInto(destination)
                    require(destination[2] == true && destination[3] == false)
                    var calls = 0
                    try { BooleanArray(-1) { calls++; true }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = false; require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun byteArrayCopies() {
                    val original = ByteArray(3) { (-1).toByte() }
                    val grown = original.copyOf(5)
                    require(grown[2] == (-1).toByte() && grown[3] == 0.toByte())
                    require(original.copyOf()[0] == (-1).toByte() && original.copyOf(0).size == 0)
                    grown[1] = 0.toByte()
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == (-1).toByte() && grown[2] == 0.toByte() && grown[3] == (-1).toByte())
                    val destination = ByteArray(4)
                    original.copyInto(destination)
                    require(destination[2] == (-1).toByte() && destination[3] == 0.toByte())
                    var calls = 0
                    try { ByteArray(-1) { calls++; (-1).toByte() }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0.toByte(); require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun shortArrayCopies() {
                    val original = ShortArray(3) { (-1).toShort() }
                    val grown = original.copyOf(5)
                    require(grown[2] == (-1).toShort() && grown[3] == 0.toShort())
                    require(original.copyOf()[0] == (-1).toShort() && original.copyOf(0).size == 0)
                    grown[1] = 0.toShort()
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == (-1).toShort() && grown[2] == 0.toShort() && grown[3] == (-1).toShort())
                    val destination = ShortArray(4)
                    original.copyInto(destination)
                    require(destination[2] == (-1).toShort() && destination[3] == 0.toShort())
                    var calls = 0
                    try { ShortArray(-1) { calls++; (-1).toShort() }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0.toShort(); require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun charArrayCopies() {
                    val original = CharArray(3) { 'x' }
                    val grown = original.copyOf(5)
                    require(grown[2] == 'x' && grown[3] == '\u0000')
                    require(original.copyOf()[0] == 'x' && original.copyOf(0).size == 0)
                    grown[1] = '\u0000'
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == 'x' && grown[2] == '\u0000' && grown[3] == 'x')
                    val destination = CharArray(4)
                    original.copyInto(destination)
                    require(destination[2] == 'x' && destination[3] == '\u0000')
                    var calls = 0
                    try { CharArray(-1) { calls++; 'x' }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = '\u0000'; require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun intArrayCopies() {
                    val original = IntArray(3) { -1 }
                    val grown = original.copyOf(5)
                    require(grown[2] == -1 && grown[3] == 0)
                    require(original.copyOf()[0] == -1 && original.copyOf(0).size == 0)
                    grown[1] = 0
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == -1 && grown[2] == 0 && grown[3] == -1)
                    val destination = IntArray(4)
                    original.copyInto(destination)
                    require(destination[2] == -1 && destination[3] == 0)
                    var calls = 0
                    try { IntArray(-1) { calls++; -1 }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0; require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun longArrayCopies() {
                    val original = LongArray(3) { -1L }
                    val grown = original.copyOf(5)
                    require(grown[2] == -1L && grown[3] == 0L)
                    require(original.copyOf()[0] == -1L && original.copyOf(0).size == 0)
                    grown[1] = 0L
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == -1L && grown[2] == 0L && grown[3] == -1L)
                    val destination = LongArray(4)
                    original.copyInto(destination)
                    require(destination[2] == -1L && destination[3] == 0L)
                    var calls = 0
                    try { LongArray(-1) { calls++; -1L }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0L; require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun floatArrayCopies() {
                    val original = FloatArray(3) { -1.0f }
                    val grown = original.copyOf(5)
                    require(grown[2] == -1.0f && grown[3] == 0.0f)
                    require(original.copyOf()[0] == -1.0f && original.copyOf(0).size == 0)
                    grown[1] = 0.0f
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == -1.0f && grown[2] == 0.0f && grown[3] == -1.0f)
                    val destination = FloatArray(4)
                    original.copyInto(destination)
                    require(destination[2] == -1.0f && destination[3] == 0.0f)
                    var calls = 0
                    try { FloatArray(-1) { calls++; -1.0f }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0.0f; require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun doubleArrayCopies() {
                    val original = DoubleArray(3) { -1.0 }
                    val grown = original.copyOf(5)
                    require(grown[2] == -1.0 && grown[3] == 0.0)
                    require(original.copyOf()[0] == -1.0 && original.copyOf(0).size == 0)
                    grown[1] = 0.0
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == -1.0 && grown[2] == 0.0 && grown[3] == -1.0)
                    val destination = DoubleArray(4)
                    original.copyInto(destination)
                    require(destination[2] == -1.0 && destination[3] == 0.0)
                    var calls = 0
                    try { DoubleArray(-1) { calls++; -1.0 }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0.0; require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun ubyteArrayCopies() {
                    val original = UByteArray(3) { 255u.toUByte() }
                    val grown = original.copyOf(5)
                    require(grown[2] == 255u.toUByte() && grown[3] == 0u.toUByte())
                    require(original.copyOf()[0] == 255u.toUByte() && original.copyOf(0).size == 0)
                    grown[1] = 0u.toUByte()
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == 255u.toUByte() && grown[2] == 0u.toUByte() && grown[3] == 255u.toUByte())
                    val destination = UByteArray(4)
                    original.copyInto(destination)
                    require(destination[2] == 255u.toUByte() && destination[3] == 0u.toUByte())
                    var calls = 0
                    try { UByteArray(-1) { calls++; 255u.toUByte() }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0u.toUByte(); require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun ushortArrayCopies() {
                    val original = UShortArray(3) { 65535u.toUShort() }
                    val grown = original.copyOf(5)
                    require(grown[2] == 65535u.toUShort() && grown[3] == 0u.toUShort())
                    require(original.copyOf()[0] == 65535u.toUShort() && original.copyOf(0).size == 0)
                    grown[1] = 0u.toUShort()
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == 65535u.toUShort() && grown[2] == 0u.toUShort() && grown[3] == 65535u.toUShort())
                    val destination = UShortArray(4)
                    original.copyInto(destination)
                    require(destination[2] == 65535u.toUShort() && destination[3] == 0u.toUShort())
                    var calls = 0
                    try { UShortArray(-1) { calls++; 65535u.toUShort() }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0u.toUShort(); require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun uintArrayCopies() {
                    val original = UIntArray(3) { 4294967295u }
                    val grown = original.copyOf(5)
                    require(grown[2] == 4294967295u && grown[3] == 0u)
                    require(original.copyOf()[0] == 4294967295u && original.copyOf(0).size == 0)
                    grown[1] = 0u
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == 4294967295u && grown[2] == 0u && grown[3] == 4294967295u)
                    val destination = UIntArray(4)
                    original.copyInto(destination)
                    require(destination[2] == 4294967295u && destination[3] == 0u)
                    var calls = 0
                    try { UIntArray(-1) { calls++; 4294967295u }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0u; require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                fun ulongArrayCopies() {
                    val original = ULongArray(3) { 18446744073709551615uL }
                    val grown = original.copyOf(5)
                    require(grown[2] == 18446744073709551615uL && grown[3] == 0uL)
                    require(original.copyOf()[0] == 18446744073709551615uL && original.copyOf(0).size == 0)
                    grown[1] = 0uL
                    val returned = grown.copyInto(grown, 1, 0, 3)
                    require(returned === grown && grown[1] == 18446744073709551615uL && grown[2] == 0uL && grown[3] == 18446744073709551615uL)
                    val destination = ULongArray(4)
                    original.copyInto(destination)
                    require(destination[2] == 18446744073709551615uL && destination[3] == 0uL)
                    var calls = 0
                    try { ULongArray(-1) { calls++; 18446744073709551615uL }; require(false) } catch (failure: NegativeArraySizeException) {}
                    require(calls == 0)
                    try { original[3]; require(false) } catch (failure: IndexOutOfBoundsException) {}
                    try { original[-1] = 0uL; require(false) } catch (failure: IndexOutOfBoundsException) {}
                }
                class CopyItem(val value: Int)
                class AnyHolder(val value: Any)
                fun eraseArray(value: Any): Any = value
                fun isIntArray(value: Any): Boolean = value is IntArray
                fun isCharArray(value: Any): Boolean = value is CharArray
                fun <T> retain(value: T): T = value
                fun copySource(copyReceiverCalls: IntArray): IntArray {
                    copyReceiverCalls[0] += 1
                    return intArrayOf(5, 6, 7)
                }
                fun <T> copyGeneric(values: Array<T>): Array<T> = values.copyOf()
                fun identityOperand(values: IntArray, steps: IntArray, expected: Int): IntArray {
                    require(steps[0] == expected)
                    steps[0] += 1
                    return values
                }
                class Reading(var value: Int)
                fun changeReading(item: Reading, n: Int) { item.value = n }
                fun readAfterWrite(item: Reading, alias: Reading, values: IntArray, other: IntArray, flag: Boolean) {
                    item.value = 11
                    val original = item.value
                    if (flag) alias.value = 23
                    val observed = item.value
                    changeReading(alias, 29)
                    require(original == 11 && observed == (if (flag) 23 else 11) && item.value == 29)
                    values[1] = 31
                    val first = values[1]
                    other[1] = 37
                    require(first == 31 && values[1] == 37)
                    val before = values[1]
                    other.copyInto(values, 1, 0, 1)
                    require(before == 37 && values[1] == 41)
                }
                fun verifyForwarding() {
                    val item = Reading(0)
                    val values = intArrayOf(41, 0)
                    readAfterWrite(item, item, values, values, true)
                    readAfterWrite(item, item, values, values, false)
                    var index = 0
                    var sum = 0
                    while (index < values.size) {
                        val x = values[index]
                        sum += x + values[index]
                        index++
                    }
                    require(sum == 164)
                }
                fun verifyBulkCopy() {
                    val original = IntArray(700)
                    var index = 0
                    while (index < original.size) { original[index] = index; index += 1 }
                    val grown = original.copyOf(710)
                    require(grown !== original && original === original)
                    val originalAlias = original
                    require(originalAlias === original && originalAlias !== original.copyOf())
                    val erased: Any = original
                    val nullableErased: Any? = original
                    require(erased === original && nullableErased === original)
                    require((erased as IntArray) === original)
                    require((eraseArray(original) as IntArray) === original)
                    require((AnyHolder(original).value as IntArray) === original)
                    require((retain<Any>(original) as IntArray) === original)
                    require(isIntArray(erased) && isCharArray(erased) == false)
                    (eraseArray(original) as IntArray)[0] = 42
                    require(original[0] == 42)
                    original[0] = 0
                    val identitySteps = intArrayOf(0)
                    require(identityOperand(original, identitySteps, 0) === identityOperand(originalAlias, identitySteps, 1))
                    require(identitySteps[0] == 2)
                    require(grown[699] == 699 && grown[700] == 0)
                    grown[0] = -1
                    require(original[0] == 0)
                    grown[0] = 0
                    require(original.copyOf()[699] == 699 && original.copyOf(2)[1] == 1)
                    require(original.copyOf(0).size == 0)
                    val returned = grown.copyInto(grown, destinationOffset = 1, endIndex = 700)
                    require(returned === grown)
                    returned[0] = -1
                    require(grown[0] == -1)
                    grown[0] = 0
                    require(grown[1] == 0 && grown[700] == 699)
                    grown.copyInto(grown, startIndex = 1, endIndex = 701)
                    require(grown[0] == 0 && grown[699] == 699)
                    val destination = IntArray(3)
                    val copyReceiverCalls = intArrayOf(0)
                    copySource(copyReceiverCalls).copyInto(destination)
                    require(copyReceiverCalls[0] == 1 && destination[2] == 7)
                    original.copyInto(destination, endIndex = 0)

                    val chars = CharArray(2)
                    val erasedChars = eraseArray(chars)
                    require(isCharArray(erasedChars) && isIntArray(erasedChars) == false)
                    require((erasedChars as CharArray) === chars)
                    chars[0] = 'A'; chars[1] = '\uD800'
                    val moreChars = chars.copyOf(3)
                    require(moreChars !== chars && chars === chars)
                    require(moreChars[0] == 'A' && moreChars[1] == '\uD800' && moreChars[2] == '\u0000')
                    chars.copyInto(moreChars, 1)
                    require(moreChars[2] == '\uD800' && chars.copyOf()[0] == 'A')

                    val first = CopyItem(1)
                    val nullableItem: CopyItem? = first
                    val missingItem: CopyItem? = null
                    require(nullableItem === first && nullableItem !== missingItem && missingItem === null)
                    val second = CopyItem(2)
                    val objects = arrayOf(first, second)
                    require((eraseArray(objects) as Array<CopyItem>) === objects)
                    val strings = arrayOf("first", "second")
                    require((eraseArray(strings) as Array<String>) === strings)
                    require(copyGeneric(objects)[0] === first)
                    val nullable = objects.copyOf(3)
                    require(nullable !== objects && objects === objects)
                    require(nullable[0] === first && nullable[2] == null)
                    objects.copyInto(nullable, 1)
                    require(nullable[1] === first && nullable[2] === second)
                    nullable.copyInto(nullable, 1, 0, 2)
                    require(nullable[2] === first)
                    val anyValues = arrayOfNulls<Any>(3)
                    objects.copyInto(anyValues)
                    require(anyValues[0] === first && anyValues[1] === second)
                    anyValues[2] = original
                    require((anyValues[2] as IntArray) === original)
                    val boxes = arrayOfNulls<Int>(2)
                    boxes[0] = 42
                    val copiedBoxes = boxes.copyOf(3)
                    require(copiedBoxes[0] == 42 && copiedBoxes[1] == null && copiedBoxes[2] == null)
                    require(arrayOf("a", "b").copyOfRange(1, 2)[0] == "b")

                    val ints = ArrayList<Int>()
                    val references = ArrayList<CopyItem?>()
                    index = 0
                    while (index < 100) { ints.add(index); references.add(first); index += 1 }
                    require(ints[99] == 99 && references[99] === first)
                }

                fun marked(value: Int): Int {
                    Terminal.write("${'$'}value")
                    return value
                }

                fun verify(actual: Int, expected: Int) {
                    if (actual != expected) {
                        val zero = actual - actual
                        1 / zero
                    }
                }

                fun guardedIndex(seed: Int, flag: Boolean): Int {
                    val a = IntArray(16)
                    val k = if (flag) seed and 15 else (seed and 3) + 10
                    a[k] = seed
                    return if (k >= 0 && k < a.size) a[k] else -1
                }
                fun intervalLoop(count: Int): Int {
                    val a = IntArray(16)
                    var i = 0
                    var total = 0
                    while (i < count) {
                        if (i >= 0 && i < a.size) {
                            a[i] = i
                            total += a[i]
                        }
                        i++
                    }
                    return total
                }
                fun overflow(seed: Int): Int {
                    val value = (seed and 31) + 2147483640
                    return if (value < 0) 3 else 4
                }
                fun trapping(divisor: Int): Int = (42 / divisor) and 0
                fun verifyRanges() {
                    require(guardedIndex(123, true) == 123 && guardedIndex(-5, false) == -5)
                    require(intervalLoop(0) == 0 && intervalLoop(17) == 120)
                    require(overflow(0) == 4 && overflow(8) == 3)
                    var caught = false
                    try { trapping(0) } catch (failure: ArithmeticException) { caught = true }
                    require(caught)
                }
                fun main() {
                    verifyRanges()
                    val mode = Terminal.cursor.x
                    if (mode == 0) {
                        booleanArrayCopies()
                        byteArrayCopies()
                        shortArrayCopies()
                        charArrayCopies()
                        intArrayCopies()
                        longArrayCopies()
                        floatArrayCopies()
                        doubleArrayCopies()
                        ubyteArrayCopies()
                        ushortArrayCopies()
                        uintArrayCopies()
                        ulongArrayCopies()

                        verifyForwarding()
                        verifyBulkCopy()
                        val empty = IntArray(0)
                        val emptyLiteral = intArrayOf()
                        verify(empty.size, 0)
                        verify(emptyLiteral.size, 0)
                        var emptyVisits = 0
                        for (value in empty) emptyVisits = emptyVisits + value + 1
                        verify(emptyVisits, 0)

                        val values = intArrayOf(marked(7), marked(11), marked(13))
                        verify(values.size, 3)
                        verify(values[0], 7)
                        values[1] = values[1] + values[2]
                        verify(values[1], 24)

                        var selected = values
                        var traversed = 0
                        for (value in selected) {
                            if (value == 7) {
                                selected = intArrayOf(100)
                                values[1] = 25
                                continue
                            }
                            if (value == 13) break
                            traversed = traversed + value
                        }
                        verify(traversed, 25)
                        verify(selected[0], 100)

                        var nested = 0
                        for (outer in intArrayOf(1, 2)) {
                            for (inner in values) nested = nested + outer * inner
                        }
                        verify(nested, 135)

                        val filled = IntArray(256)
                        var index = 0
                        while (index < filled.size) {
                            filled[index] = index
                            index = index + 1
                        }
                        verify(filled[255], 255)
                        var checksum = 0
                        for (value in filled) checksum = checksum + value
                        verify(checksum, 32640)
                    } else if (mode == 1) {
                        IntArray(-1)
                    } else if (mode == 2) {
                        IntArray(Int.MAX_VALUE)
                    } else if (mode == 3) {
                        intArrayOf(1)[1]
                    } else if (mode == 4) {
                        val values = IntArray(1)
                        values[1] = 1
                    } else if (mode == 5) {
                        intArrayOf(1).copyOf(-1)
                    } else if (mode == 6) {
                        intArrayOf(1).copyInto(IntArray(1), destinationOffset = -1)
                    } else if (mode == 7) {
                        intArrayOf(1).copyInto(IntArray(1), startIndex = 1, endIndex = 0)
                    } else {
                        intArrayOf(1, 2).copyInto(IntArray(1))
                    }
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            val decoded = ArtifactReader.read(artifact)
            // Output formatting retains the native arithmetic exception factory.
            assertEquals(AbiVersion(1u, 18u), decoded.minimumRuntimeAbi)
            assertTrue(SemanticFeature.ARRAY_COPY in decoded.semanticFeatures)
            System.getProperty("compukter.vm.intArrayArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `ordinary project call resumes transparently across host blocking`() =
        withAdapter { adapter ->
            val request =
                request(
                    "project/main.kt" to
                        """
                        import compukter.terminal.*

                        import kotlin.collections.*

                        inline fun invoke(block: () -> Int): Int = block()
                        fun readKey(): Int {
                            val event = Terminal.readEvent()
                            return if (event is TerminalEvent.Key && event.key == TerminalKey.ENTER) 13 else 0
                        }

                        fun main() {
                            Terminal.write(if (invoke { kotlin.collections.listOf(1).map { readKey() }[0] } == 13) "enter" else "other")
                        }
                        """.trimIndent(),
                )
            val first = adapter.compile(request)
            val second = adapter.compile(request)

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.transparentCallArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `explicit exception preserves class and message for vm execution`() =
        withAdapter { adapter ->
            val source = "fun fail() { throw IllegalArgumentException(\"bad argument\") }; fun main() { fail() }"
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertEquals(AbiVersion(1u, 18u), ArtifactReader.read(artifact).minimumRuntimeAbi)
            System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `require exception diagnostic preserves messages through catch and finally for vm execution`() =
        withAdapter { adapter ->
            val cases =
                mapOf(
                    "plain" to "require(false) { \"require detail\" }",
                    "host-cleanup" to "try { require(false) { \"require detail\" } } finally { releaseEngine() }",
                    "cleanup-caught" to
                        "try { require(false) { \"require detail\" } } finally { try { throw IllegalStateException(\"cleanup\") } catch (_: Exception) {} }",
                    "gc-rethrow" to
                        "try { require(false) { \"require detail ${'$'}count\" } } catch (failure: Exception) { var n = 0; while (n < 1000) { IntArray(1024); n++; }; throw failure }",
                    "rethrow" to "try { require(false) { \"require detail\" } } catch (failure: Exception) { throw failure }",
                    "finally" to "try { require(false) { \"require detail\" } } finally { val marker = 1 }",
                    "cause" to
                        "try { require(false) { \"require detail\" } } catch (failure: Exception) { throw IllegalStateException(\"outer detail\", failure) }",
                )
            for ((name, body) in cases) {
                val source =
                    "fun releaseEngine() { try { readln() } catch (_: Exception) {}; try { readln() } catch (_: Exception) {} }; " +
                        "fun fail(count: Int) { $body }; fun main() { fail(42) }"
                val result = adapter.compile(request(source))
                val artifact = assertNotNull(result.artifact, "$name: ${result.diagnostics}").toByteArray()
                System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                    Path.of("$output.require-$name.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
                }
            }
        }

    @Test
    fun `rocket landing require diagnostic survives asynchronous finally cleanup for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.math.Vector3d
                import kotlin.math.Rotation3d
                fun releaseEngine() {
                    try { readln() } catch (_: Exception) {}
                    try { readln() } catch (_: Exception) {}
                }
                fun main() {
                    try {
                        flightCommand(
                            FlightState(FlightPhase.ASCENT, 0.0, 0.0),
                            0.0, 0.0, 0.0,
                            Vector3d(0.0, 0.0, 0.0), Rotation3d.identity(), Vector3d(0.0, 0.0, 0.0),
                            40.0, -4.0, 55.0, 110.0, 0.05,
                            profile = FlightProfile(20.0, 15.0, 1.0, 1.0),
                        )
                    } finally { releaseEngine() }
                }
                """.trimIndent()
            val result =
                adapter.compile(
                    request(
                        *repositoryFile("examples/rocket-landing/src/control")
                            .toFile()
                            .walkTopDown()
                            .filter { it.isFile && it.extension == "kt" }
                            .sortedBy { it.name }
                            .map { "project/control/${it.name}" to it.readText() }
                            .toList()
                            .toTypedArray(),
                        "project/main.kt" to source,
                    ),
                )
            val artifact = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                Path.of("$output.require-rocket.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `caught exception preserves identity hierarchy cause and expression result for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.io.IOException
                class Problem(message: String?, cause: Throwable?) : RuntimeException(message, cause)
                class State { var order: Int = 0 }
                open class InputProblem(message: String?, cause: Throwable? = null) : IOException(message, cause)
                class DetailedProblem(state: State, message: String?, cause: Throwable?) : InputProblem(message, cause) {
                    val detail: String? = message
                    init { state.order = state.order * 10 + 3 }
                }
                fun message(state: State): String { state.order = state.order * 10 + 2; return "input" }
                fun cause(state: State, error: Throwable): Throwable { state.order = state.order * 10 + 1; return error }
                fun fail(error: Throwable) { throw error }
                fun main() {
                    val cause = IllegalArgumentException("root")
                    val error = Problem("detail", cause)
                    var matched = false
                    val value = try {
                        fail(error)
                        0
                    } catch (wrong: IllegalArgumentException) {
                        -1
                    } catch (caught: RuntimeException) {
                        require(caught === error)
                        require(caught.message == "detail")
                        require(caught.cause === cause)
                        matched = true
                        42
                    }
                    require(matched && value == 42)
                    try {
                        try { fail(error) } catch (caught: Exception) { throw caught }
                    } catch (caught: Throwable) {
                        require(caught === error)
                    }
                    val state = State()
                    val input = DetailedProblem(cause = cause(state, cause), message = message(state), state = state)
                    require(state.order == 123 && input.detail == "input")
                    try { fail(input) } catch (caught: IOException) {
                        require(caught === input && caught.message == "input" && caught.cause === cause)
                    }
                    val plain = InputProblem("plain")
                    require(plain.message == "plain" && plain.cause == null)
                    val direct = IOException(cause = cause, message = "direct")
                    require(direct.message == "direct" && direct.cause === cause)
                    require(IOException("no cause").cause == null)
                    require(NoWhenBranchMatchedException().message == null)
                    println("exceptions ok")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(ArtifactReader.read(artifact).modules.any { it.exceptions.isNotEmpty() })
            System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                Path.of("$output.caught.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `finally preserves normal exceptional and nonlocal exits for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                class State { var log: Int = 0 }
                fun mark(state: State, digit: Int) { state.log = state.log * 10 + digit }
                fun nestedReturn(state: State): Int {
                    try { try { return 7 } finally { mark(state, 1) } }
                    finally { mark(state, 2) }
                }
                fun replaceReturn(): Int { try { return 1 } finally { return 2 } }
                fun snapshotReturn(): Int {
                    var value = 1
                    try { return value } finally { value = 2 }
                }
                inline fun invoke(block: () -> Int): Int = block()
                fun inlineReturn(state: State): Int {
                    try { invoke { return 3 } } finally { mark(state, 4) }
                    return 0
                }
                fun main() {
                    val state = State()
                    require(nestedReturn(state) == 7 && state.log == 12)
                    require(replaceReturn() == 2)
                    require(snapshotReturn() == 1)
                    state.log = 0
                    require(inlineReturn(state) == 3 && state.log == 4)
                    state.log = 0
                    val value = try { 42 } finally { mark(state, 1) }
                    require(value == 42 && state.log == 1)
                    require((try { 1 } catch (ignored: Throwable) { 2 }) == 1)
                    state.log = 0
                    var index = 0
                    while (index < 3) {
                        index = index + 1
                        try {
                            if (index == 1) continue
                            if (index == 2) break
                        } finally { mark(state, index) }
                    }
                    require(state.log == 12)
                    state.log = 0
                    try {
                        while (true) { break }
                        val local = invoke { return@invoke 5 }
                        require(local == 5)
                        mark(state, 1)
                    } finally { mark(state, 2) }
                    require(state.log == 12)
                    val original = RuntimeException(null, null)
                    val replacement = Exception("replacement", original)
                    state.log = 0
                    try {
                        try { throw original }
                        catch (caught: RuntimeException) { mark(state, 1); throw caught }
                        finally { mark(state, 2) }
                    } catch (caught: Throwable) {
                        require(caught === original && state.log == 12)
                    }
                    try {
                        try { throw original } finally { throw replacement }
                    } catch (caught: Throwable) { require(caught === replacement) }
                    println("finally ok")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                Path.of("$output.finally.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `assertions and exhaustive reference when share exceptions for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                enum class Choice { FIRST, SECOND }
                fun text(value: Boolean): String = when (value) { true -> "yes"; false -> "no" }
                fun text(value: Choice): String = when (value) { Choice.FIRST -> "first"; Choice.SECOND -> "second" }
                fun main() {
                    check(text(true) == "yes" && text(false) == "no")
                    check(text(Choice.FIRST) == "first" && text(Choice.SECOND) == "second")
                    var evaluated = false
                    require(true) { evaluated = true; "unused" }
                    check(!evaluated)
                    check(true) { evaluated = true; "unused" }
                    require(!evaluated)
                    try { require(false) { "custom requirement" } }
                    catch (caught: IllegalArgumentException) { check(caught.message == "custom requirement") }
                    try { check(false) }
                    catch (caught: IllegalStateException) { require(caught.message == "Check failed.") }
                    try { check(false) { "custom check" } }
                    catch (caught: IllegalStateException) { require(caught.message == "custom check") }
                    try { error("boom") }
                    catch (caught: IllegalStateException) { require(caught.message == "boom") }
                    println("assertions ok")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                Path.of("$output.stdlib.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `exceptions preserve failed task joins and cleanup across suspension for vm execution`() =
        withAdapter { adapter ->
            val sources =
                mapOf(
                    "tasks" to
                        """
                        import compukter.concurrent.Tasks
                        fun fail() { throw RuntimeException("task failure") }
                        fun main() {
                            val task = Tasks.launch(::fail)
                            var original: Throwable? = null
                            var cleanups = 0
                            try { task.join() }
                            catch (caught: RuntimeException) {
                                require(caught.message == "task failure")
                                original = caught
                            } finally { cleanups = cleanups + 1 }
                            require(original != null)
                            try { task.join() }
                            catch (caught: RuntimeException) { require(caught === original) }
                            finally { cleanups = cleanups + 1 }
                            require(cleanups == 2)
                            Tasks.launch(::fail)
                            val healthy = Tasks.launch { }
                            healthy.join()
                            println("tasks ok")
                        }
                        """.trimIndent(),
                    "suspend" to
                        """
                        fun main() {
                            try {
                                require(readln() == "resume")
                                println("resumed")
                            } finally { println("finally") }
                        }
                        """.trimIndent(),
                )
            for ((name, source) in sources) {
                val first = adapter.compile(request(source))
                val second = adapter.compile(request(source))
                val artifact = assertNotNull(first.artifact, "$name: ${first.diagnostics}").toByteArray()
                assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
                System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                    Path.of("$output.$name.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
                }
            }
        }

    @Test
    fun `integer arithmetic errors are catchable across calls and preserve finally for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                fun quotient(value: Int, divisor: Int): Int = value / divisor
                fun remainder(value: Long, divisor: Long): Long = value % divisor
                fun main() {
                    var cleanups = 0
                    require(quotient(8, 2) == 4)
                    try { quotient(1, 0); error("division did not throw") }
                    catch (caught: ArithmeticException) {
                        require(caught.message == "/ by zero")
                        require(caught.cause == null)
                    } finally { cleanups = cleanups + 1 }
                    try { remainder(1L, 0L); error("remainder did not throw") }
                    catch (caught: RuntimeException) { require(caught is ArithmeticException) }
                    finally { cleanups = cleanups + 1 }
                    require(cleanups == 2)
                    println("arithmetic ok")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.toString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            assertEquals(AbiVersion(1u, 18u), ArtifactReader.read(bytes).minimumRuntimeAbi)
            System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                Path.of("$output.arithmetic.cpkt").also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `array string null and cast errors are catchable with cleanup for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                class Box(val value: Int)
                fun read(values: IntArray, index: Int): Int = values[index]
                fun allocate(size: Int): IntArray = IntArray(size)
                fun cast(value: Any): Box = value as Box
                fun nonnull(value: String?): String = value as String
                fun main() {
                    val values = intArrayOf(7)
                    var cleanups = 0
                    try { read(values, 1); error("bounds did not throw") }
                    catch (caught: IndexOutOfBoundsException) {
                        require(caught.message == "Index out of bounds")
                        require(caught.cause == null)
                    } finally { cleanups = cleanups + 1 }
                    try { allocate(-1); error("size did not throw") }
                    catch (caught: NegativeArraySizeException) { require(caught.message != null) }
                    finally { cleanups = cleanups + 1 }
                    try { cast("not a box"); error("cast did not throw") }
                    catch (caught: ClassCastException) { require(caught.message == "Invalid cast") }
                    finally { cleanups = cleanups + 1 }
                    try { nonnull(null); error("null did not throw") }
                    catch (caught: NullPointerException) { require(caught.message == "Null reference") }
                    finally { cleanups = cleanups + 1 }
                    try { "text"[4]; error("string bounds did not throw") }
                    catch (caught: IndexOutOfBoundsException) { require(caught.cause == null) }
                    finally { cleanups = cleanups + 1 }
                    try { "text".substring(2, 1); error("substring bounds did not throw") }
                    catch (caught: RuntimeException) { require(caught is IndexOutOfBoundsException) }
                    finally { cleanups = cleanups + 1 }
                    require(cleanups == 6)
                    require(read(values, 0) == 7)
                    println("operations ok")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val bytes = assertNotNull(first.artifact, first.diagnostics.toString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            assertEquals(AbiVersion(1u, 18u), ArtifactReader.read(bytes).minimumRuntimeAbi)
            System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                Path.of("$output.operations.cpkt").also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `host failures preserve task identity call sites and cleanup for vm execution`() =
        withAdapter { adapter ->
            val sources =
                mapOf(
                    "host-tasks" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.io.IOException
                        class State(var completed: Int)
                        fun readTask(name: String, state: State) {
                            try { readln(); error("read must fail") }
                            catch (caught: IOException) {
                                require(caught.message == name)
                                require(caught.cause == null)
                                state.completed = state.completed + 1
                            } finally { state.completed = state.completed + 10 }
                        }
                        fun main() {
                            val state = State(0)
                            val first = Tasks.launch { readTask("first", state) }
                            val second = Tasks.launch { readTask("second", state) }
                            first.join()
                            second.join()
                            require(state.completed == 22)
                            println("host ok")
                        }
                        """.trimIndent(),
                    "host-state" to
                        """
                        fun write() { println("request") }
                        fun main() {
                            var cleanup = false
                            try { write(); error("write must fail") }
                            catch (caught: IllegalStateException) { require(caught.message == "unavailable") }
                            finally { cleanup = true }
                            require(cleanup)
                            println("state ok")
                        }
                        """.trimIndent(),
                    "host-filesystem" to
                        """
                        import compukter.filesystem.Path
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.FileSystemException
                        import compukter.filesystem.FileSystemError
                        import compukter.io.IOException
                        fun readFile(): String = FileSystem.readText(Path("/home/missing"))
                        fun main() {
                            var cleanup = false
                            try { readFile(); error("read must fail") }
                            catch (caught: IOException) {
                                if (caught is FileSystemException) {
                                    require(caught.reason == FileSystemError.NOT_FOUND)
                                    require(caught.path == "/home/missing")
                                    require(caught.operation == "openRead")
                                    require(caught.message == "openRead: not found: /home/missing")
                                } else { error("expected a typed filesystem error") }
                                require(caught.cause == null)
                            } finally { cleanup = true }
                            require(cleanup)
                            println("filesystem ok")
                        }
                        """.trimIndent(),
                )
            for ((name, source) in sources) {
                val first = adapter.compile(request(source))
                val second = adapter.compile(request(source))
                val bytes = assertNotNull(first.artifact, "$name: ${first.diagnostics}").toByteArray()
                assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
                // The lexical Path wrapper uses inline values, introduced by runtime ABI 1.15.
                assertEquals(AbiVersion(1u, 18u), ArtifactReader.read(bytes).minimumRuntimeAbi)
                System.getProperty("compukter.vm.exceptionsArtifact")?.let { output ->
                    Path.of("$output.$name.cpkt").also { it.parent.createDirectories() }.writeBytes(bytes)
                }
            }
        }

    @Test
    fun `bounded when lowers deterministically for vm execution`() =
        withAdapter { adapter ->
            val request =
                request(
                    "project/main.kt" to
                        """
                        import compukter.terminal.*

                        fun key(): Int {
                            val event = Terminal.readEvent()
                            return if (event is TerminalEvent.Key && event.key == TerminalKey.ENTER) 13 else 0
                        }

                        fun main() {
                            val text = when (key()) {
                                13 -> "enter"
                                27 -> "escape"
                                else -> "other"
                            }
                            Terminal.write(text)
                        }
                        """.trimIndent(),
                )
            val first = adapter.compile(request)
            val second = adapter.compile(request)

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.whenArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `bounded when forms compile for admitted scalar types`() =
        withAdapter { adapter ->
            listOf(
                "fun classify(value: Int): String = when (value) { 1 -> \"one\"; else -> \"other\" }; fun main() { classify(1) }",
                "fun classify(value: Char): Int = when (value) { 'x' -> 1; else -> 0 }; fun main() { classify('x') }",
                "fun classify(value: Boolean): String = when (value) { true -> \"yes\"; else -> \"no\" }; fun main() { classify(true) }",
                "fun classify(value: String): Int = when (value) { \"run\" -> 1; else -> 0 }; fun main() { classify(\"run\") }",
                "fun classify(value: Int): String = when { value == 1 -> \"one\"; else -> \"other\" }; fun main() { classify(1) }",
                "fun main() { var value = 0; when (1) { 1 -> value = 1; else -> value = 2 }; when { value == 1 -> value = 3; else -> value = 4 } }",
            ).forEach { source ->
                val result = adapter.compile(request(source))

                assertNotNull(result.artifact, "$source\n${result.diagnostics.joinToString()}")
                assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, "$source\n${result.diagnostics}")
            }
        }

    @Test
    fun `when range and alternative branches accept Unit statements`() =
        withAdapter { adapter ->
            listOf(
                "fun main() { when (2) { in 1..3 -> Unit; else -> Unit } }",
                "fun main() { when (2) { 1, 2 -> Unit; else -> Unit } }",
            ).forEach { source ->
                val result = adapter.compile(request(source))

                assertNotNull(result.artifact, "$source\n${result.diagnostics}")
                assertTrue(!result.hasErrors, "$source\n${result.diagnostics}")
            }
        }

    @Test
    fun `same-named char array helper remains an ordinary project call`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        fun CharArray.concatToString(startIndex: Int, endIndex: Int): String = "guest"

                        fun main() {
                            val value = CharArray(1)
                            value.concatToString(0, 1)
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `terminal output preserves scalar sequence and buffer contracts`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.terminal.*
                import kotlin.math.*
                class OutputView : CharSequence {
                    override val length: Int get() = 1
                    override fun get(index: Int): Char = 'X'
                    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = "X"
                    override fun toString(): String = "C"
                }
                fun main() {
                    Terminal.clear()
                    Terminal.setColors(TerminalColor.LIGHT_GREEN, TerminalColor.BLUE)
                    Terminal.setCursor(Vector2i(2, 1))
                    Terminal.write('A')
                    val buffer = charArrayOf('!', '\uD83D', '\uDE00', 'Z', '!')
                    Terminal.write(buffer, 1, 4)
                    Terminal.write(StringBuilder("B"))
                    Terminal.write(OutputView())
                    require(Terminal.cursor == Vector2i(7, 1))
                    Terminal.writeAt(Vector2i(50, 3), buffer, 1, 4)
                    Terminal.writeAt(Vector2i(0, 4), '\uD83D')
                    Terminal.writeAt(Vector2i(1, 4), charArrayOf('D'))
                    Terminal.writeAt(Vector2i(2, 4), StringBuilder("E"))
                    Terminal.writeAt(Vector2i(4, 4), OutputView())
                    Terminal.write(charArrayOf())
                    Terminal.writeAt(Vector2i(3, 4), buffer, 4, 4)
                    var rejected = 0
                    try { Terminal.write(buffer, -1, 2) } catch (failure: IndexOutOfBoundsException) { rejected += 1 }
                    try { Terminal.writeAt(Vector2i(0, 5), buffer, 3, 2) } catch (failure: IndexOutOfBoundsException) { rejected += 1 }
                    try { Terminal.write(buffer, 0, 6) } catch (failure: IndexOutOfBoundsException) { rejected += 1 }
                    require(rejected == 3 && Terminal.cursor == Vector2i(7, 1))
                    buffer[1] = 'x'
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukters.terminal.output.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `typed terminal facade lowers observations events and rejects removed APIs`() =
        withAdapter { adapter ->
            val bodies =
                listOf(
                    "Terminal.setColors(TerminalColor.WHITE, TerminalColor.BLACK)",
                    "Terminal.fill(kotlin.math.Rect2i(kotlin.math.Vector2i(0, 0), Terminal.size))",
                    "val event = Terminal.readEvent(); if (event is TerminalEvent.Key) { val modifiers = event.modifiers; if (modifiers.control) println(1) }",
                    "Terminal.setCursor(Terminal.cursor); println(Terminal.size.x)",
                    "val event = Terminal.readEvent(256); if (event is TerminalEvent.SubmittedLine) println(event.text)",
                )
            for (body in bodies) {
                val result = adapter.compile(request("import compukter.terminal.*\nfun main() { $body }"))
                val bytes = assertNotNull(result.artifact, "$body: ${result.diagnostics}").toByteArray()
                val decoded = ArtifactReader.read(bytes)
                val strings = decoded.modules.first().strings
                val terminal = decoded.capabilities.single { strings[it.name.value.toInt()].toString() == "terminal" }
                assertEquals(AbiVersion(2u, 3u), terminal.abi)
                assertEquals(23u, terminal.operationCount)
            }
            for (body in listOf(
                "Terminal.awaitEvent()",
                "Terminal.finishEvent()",
                "Terminal.setCursor(1, 2)",
                "Terminal.setColors(15, 0)",
            )) {
                val result = adapter.compile(request("import compukter.terminal.Terminal\nfun main() { $body }"))
                assertNull(result.artifact, body)
                assertTrue(result.diagnostics.any { it.severity.name == "ERROR" }, body)
            }
        }

    @Test
    fun `positional terminal facade lowers through exact trusted signatures`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.terminal.*

                        fun main() {
                            Terminal.setCursor(kotlin.math.Vector2i(1, 2))
                            Terminal.setCursorVisible(false)
                            Terminal.setColors(TerminalColor.WHITE, TerminalColor.BLACK)
                            Terminal.writeAt(kotlin.math.Vector2i(1, 2), "text")
                            Terminal.fill(kotlin.math.Rect2i(kotlin.math.Vector2i(0, 3), kotlin.math.Vector2i(51, 1)), ' ')
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `typed redstone side API lowers deterministically to scalar capability operations`() =
        withAdapter { adapter ->
            val sources =
                listOf(
                    """
                    import compukter.redstone.Redstone

                    fun main() {
                        val current = Redstone.left.get()
                        Redstone.left.await()
                        Redstone.left.await(current)
                        Redstone.left.awaitAtLeast(7)
                    }
                    """.trimIndent(),
                    """
                    import compukter.redstone.Redstone

                    fun main() {
                        Redstone.bottom.set(0)
                        Redstone.top.set(15, Redstone.Power.DIRECT)
                    }
                    """.trimIndent(),
                )
            val artifacts =
                sources.map { source ->
                    val first = adapter.compile(request(source))
                    val second = adapter.compile(request(source))
                    val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()

                    assertContentEquals(
                        artifact,
                        assertNotNull(second.artifact, second.diagnostics.joinToString()).toByteArray(),
                    )
                    artifact
                }
            val opcodes = artifacts.flatMap(::allOpcodes)

            assertEquals(1, opcodes.count { it == 0x51 }, "get must be a synchronous scalar call: $opcodes")
            assertEquals(4, opcodes.count { it == 0xe9 }, "await overloads and set must be VM-task-blocking: $opcodes")
            assertTrue(0x35 !in opcodes, "redstone value classes must not load fields: $opcodes")
            assertTrue(0x17 in opcodes, "redstone output packing must retain scalar or: $opcodes")
        }

    @Test
    fun `ordinary Kotlin standard streams lower to stdio capability operations`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.io.Stderr

                        fun main() {
                            print("name: ")
                            val name = readln()
                            println()
                            println(name)
                            println(7)
                            println(true)
                            println('x')
                            Stderr.write("done\n")
                        }
                        """.trimIndent(),
                    ),
                )

            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val opcodes = allOpcodes(artifact)

            assertEquals(1, opcodes.count { it == 0xe9 }, "readln must be the only async capability call")
            assertTrue(0x51 in opcodes, "standard output must lower through a sync capability call")
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())

            listOf(
                "fun main() { print(7) }",
                "import compukter.io.Stderr\nfun main() { Stderr.write(\"error\") }",
            ).forEach { source ->
                val endpoint = adapter.compile(request(source))
                val endpointArtifact = assertNotNull(endpoint.artifact, endpoint.diagnostics.joinToString()).toByteArray()
                val endpointOpcodes = allOpcodes(endpointArtifact)
                assertTrue(0x51 in endpointOpcodes, "$source: $endpointOpcodes")
                assertTrue(endpoint.diagnostics.none { it.severity.name == "ERROR" }, endpoint.diagnostics.toString())
            }
        }

    @Test
    fun `string templates lower scalar platform and Unit parts to canonical strings`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.redstone.Redstone

                        fun sideEffect(): Unit {}

                        fun main() {
                            val number = 2
                            val enabled = true
                            val marker = 'x'
                            println("${'$'}number")
                            println("value=${'$'}number/${'$'}enabled/${'$'}marker")
                            println("${'$'}{Redstone.left}")
                            println("${'$'}{sideEffect()}")
                        }
                        """.trimIndent(),
                    ),
                )

            val artifactBytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val decoded = ArtifactReader.read(artifactBytes)
            val application = decoded.modules.single { it.kind == ModuleKind.APPLICATION }
            val entry =
                application.functions[
                    decoded.entry.function.value
                        .toInt(),
                ]
            val conversions =
                application.blocks
                    .subList(entry.firstBlock.value.toInt(), (entry.firstBlock.value + entry.blockCount).toInt())
                    .flatMap(Block::instructions)
                    .filterIsInstance<Instruction.StringValueOf>()

            assertEquals(
                // RedstoneSide uses its nominal managed wrapper's toString rather than scalar conversion.
                listOf(StringValueType.I32, StringValueType.I32, StringValueType.BOOL, StringValueType.CHAR),
                conversions.map(Instruction.StringValueOf::type),
            )
            assertTrue(ArtifactReader.read(artifactBytes).modules.any { Utf16Literal.fromString("kotlin.Unit") in it.utf16Literals })
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `virtual equals handles libraries data values nullable references and effects for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                class State(var calls: Int)
                open class Key(val n: Int, val state: State) {
                    override fun equals(other: Any?): Boolean { state.calls = state.calls + 1; return other is Key && n == other.n }
                    override fun hashCode(): Int = n
                }
                class Child(n: Int, state: State): Key(n, state)
                class Super(n: Int, state: State): Key(n, state) { override fun equals(other: Any?): Boolean = super.equals(other) }
                class Identity { override fun equals(other: Any?): Boolean = super.equals(other) }
                class Never { override fun equals(other: Any?): Boolean = false }
                class AcceptsNull { override fun equals(other: Any?): Boolean = other == null; override fun hashCode(): Int = 0 }
                class Broken { override fun equals(other: Any?): Boolean { throw IllegalStateException("equals") } }
                data class Nested(val n: Int)
                data class Record(val nested: Nested?, val key: Key, val text: String?, val number: Float, val array: IntArray) { var ignored: Int = 0 }
                fun left(state: State): Any? { state.calls = state.calls * 10 + 1; return "abc" }
                fun right(state: State): Any? { state.calls = state.calls * 10 + 2; return "abc" }
                fun main() {
                    val state = State(0)
                    val a: Any = Child(7, state)
                    val b: Any = Child(7, state)
                    check(a == b && state.calls == 1) { "equality check 1" }
                    check(a.equals(b) && state.calls == 2) { "equality check 2" }
                    check(Super(7, state) == b && state.calls == 3) { "equality check 3" }
                    check(a != null && !(null == a) && state.calls == 3) { "equality check 4" }
                    check(!a.equals(null) && state.calls == 4) { "equality check 5" }
                    val absent: Any? = null
                    check(absent == null && absent != a && !(absent == a)) { "equality check 6" }
                    val acceptsNull = AcceptsNull()
                    check(!(acceptsNull == null) && acceptsNull.equals(null) && acceptsNull == absent) { "literal null versus equals call" }
                    val order = State(0)
                    check(left(order) == right(order) && order.calls == 12) { "equality check 7" }
                    val identity = Identity()
                    check(identity == identity && identity != Identity()) { "equality check 8" }
                    val never = Never()
                    check(!(never == never) && !never.equals(never)) { "equality check 9" }
                    var caught = false
                    try { val broken: Any = Broken(); broken == a }
                    catch (e: IllegalStateException) { caught = e.message == "equals" }
                    check(caught) { "equality check 10" }
                    check(7.equals(7) && !7.equals(7L)) { "equality check 11" }
                    check("abc".equals("abc") && !"abc".equals(null)) { "equality check 12" }
                    check(Unit.equals(Unit) && !Unit.equals(null)) { "equality check 13" }
                    val nan: Any = Float.NaN
                    check(nan == (0f / 0f) && nan.equals(Float.NaN)) { "equality check 14" }
                    val plus: Any = 0f
                    val minus: Any = -0f
                    check(plus != minus && plus.hashCode() != minus.hashCode()) { "equality check 15" }
                    val list = listOf(1, 2)
                    val listView: Any = list
                    check(list == list && list.equals(listView)) { "interface equality" }
                    check(list.hashCode() == listView.hashCode() && list.toString() == listView.toString()) { "interface root methods" }
                    val zero = 0f
                    val negativeZero = -0f
                    check(zero == negativeZero) { "equality check 16" }
                    val array = intArrayOf(1, 2)
                    val first = Record(Nested(1), Child(7, state), "abc", Float.NaN, array)
                    val second = Record(Nested(1), Child(7, state), "abc", 0f / 0f, array)
                    second.ignored = 99
                    check(first == second && first.equals(second)) { "equality check 17" }
                    val x: Any = first
                    val y: Any = second
                    check(x == y && x.hashCode() == y.hashCode()) { "equality check 18" }
                    check(first != Record(Nested(1), Child(7, state), "abc", Float.NaN, intArrayOf(1, 2))) { "equality check 19" }
                    check(array == array && array != intArrayOf(1, 2)) { "equality check 20" }
                    check(array === array && first !== second) { "equality check 21" }
                    val empty = Record(null, Child(7, state), null, 0f, array)
                    check(empty == Record(null, Child(7, state), null, 0f, array)) { "equality check 22" }
                    check(empty != Record(null, Child(7, state), null, -0f, array)) { "equality check 23" }
                    var i = 0
                    while (i < 2000) { Identity().toString(); i = i + 1 }
                    check(x == y && x.hashCode() == y.hashCode()) { "equality check 24" }
                    println("equals ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            System.getProperty("compukter.vm.equalsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `scalar hashCode uses typed instructions without boxing`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request("fun main() { 7.hashCode(); 1L.hashCode(); 1f.hashCode(); true.hashCode(); 'x'.hashCode() }"),
                )
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            val instructions =
                ArtifactReader
                    .read(
                        bytes,
                    ).modules
                    .single { it.kind == ModuleKind.APPLICATION }
                    .blocks
                    .flatMap(Block::instructions)
            assertEquals(5, instructions.filterIsInstance<Instruction.ValueHash>().size)
            assertTrue(instructions.none { it is Instruction.NewObject })
        }

    @Test
    fun `hashCode values and virtual dispatch preserve equality and effects for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                class State(var calls: Int)
                open class Message(val state: State) {
                    override fun hashCode(): Int { state.calls = state.calls + 1; return 42 }
                }
                class Child(state: State): Message(state)
                class Super(state: State): Message(state) { override fun hashCode(): Int = super.hashCode() + 1 }
                class Plain
                class Broken { override fun hashCode(): Int { throw IllegalStateException("hash") } }
                data class Record(val n: Int, val wide: Long, val yes: Boolean, val letter: Char, val text: String) { var ignored: Int = 0 }
                fun hashCode(value: Int): Int = 333
                fun Plain?.hashCode(): Int = 444
                fun asAny(value: Any): Any = value
                fun produce(state: State): Any { state.calls = state.calls + 1; return Child(state) }
                fun main() {
                    check(hashCode(1) == 333)
                    val extension: Plain? = null
                    check(extension.hashCode() == 444)
                    check(42.hashCode() == 42 && (-7).hashCode() == -7)
                    check((-1L).hashCode() == 0 && 4294967296L.hashCode() == 1)
                    check(1.5f.hashCode() == 1069547520)
                    check(Float.NaN.hashCode() == 2143289344)
                    check((0f / 0f).hashCode() == Float.NaN.hashCode())
                    check(0f.hashCode() == 0 && (-0f).hashCode() == -2147483648)
                    check(true.hashCode() == 1231 && false.hashCode() == 1237)
                    check('Ж'.hashCode() == 1046 && '\uD800'.hashCode() == 55296)
                    check("abc".hashCode() == 96354 && "".hashCode() == 0)
                    check("\uD800".hashCode() == 55296)
                    check(asAny(42).hashCode() == 42 && asAny(-1L).hashCode() == 0)
                    check(asAny(1.5f).hashCode() == 1069547520 && asAny(true).hashCode() == 1231)
                    check(asAny('Ж').hashCode() == 1046 && asAny("abc").hashCode() == 96354)
                    check(asAny(Float.NaN) == asAny(Float.NaN))
                    check(asAny(Float.NaN).hashCode() == asAny(Float.NaN).hashCode())
                    val absent: Any? = null
                    check(absent.hashCode() == 0)
                    val nullableString: String? = "abc"
                    check(nullableString.hashCode() == 96354)
                    val nullableInt: Int? = 42
                    check(nullableInt.hashCode() == 42)
                    val absentInt: Int? = null
                    check(absentInt.hashCode() == 0)
                    val state = State(0)
                    val value: Any = Child(state)
                    check(value.hashCode() == 42 && state.calls == 1)
                    check(produce(state).hashCode() == 42 && state.calls == 3)
                    check(Super(state).hashCode() == 43 && state.calls == 4)
                    var caught = false
                    try { asAny(Broken()).hashCode() }
                    catch (e: IllegalStateException) { check(e.message == "hash"); caught = true }
                    check(caught)
                    val plain = Plain()
                    val identity = plain.hashCode()
                    check(asAny(plain).hashCode() == identity)
                    val array = intArrayOf(1, 2)
                    val arrayHash = array.hashCode()
                    var allocations = 0
                    while (allocations < 2000) { Plain().toString(); allocations = allocations + 1 }
                    check(plain.hashCode() == identity && array.hashCode() == arrayHash)
                    array[0] = 8
                    check(array.hashCode() == arrayHash && asAny(array).hashCode() == arrayHash)
                    val refs = arrayOf("a")
                    check(refs.hashCode() == asAny(refs).hashCode())
                    check(Unit.hashCode() == asAny(Unit).hashCode())
                    val first = Record(7, -1L, true, 'A', "abc")
                    val second = Record(7, -1L, true, 'A', "abc")
                    second.ignored = 99
                    check(asAny(first) == asAny(second))
                    check(first.hashCode() == second.hashCode() && asAny(first).hashCode() == first.hashCode())
                    check(first.hashCode() == ((((7 * 31 + 0) * 31 + 1231) * 31 + 65) * 31 + 96354))
                    val chars = CharArray(200)
                    var i = 0
                    var expected = 0
                    while (i < chars.size) { chars[i] = 'a'; expected = expected * 31 + 97; i = i + 1 }
                    val longText = chars.concatToString(0, chars.size)
                    check(asAny(longText).hashCode() == expected && longText.hashCode() == expected)
                    println("hashCode ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            assertEquals(AbiVersion(1u, 18u), ArtifactReader.read(bytes).minimumRuntimeAbi)
            System.getProperty("compukter.vm.hashCodeArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
            val arrays =
                adapter.compile(
                    request(
                        """
                            data class WithArrays(val ints: IntArray, val chars: CharArray, val strings: Array<String?>, val optional: String?)
                            data class ArrayRecord(val value: IntArray)
                            fun main() {
                                val letters = CharArray(1)
                                letters[0] = 'A'
                                val withArrays = WithArrays(intArrayOf(1, 2), letters, arrayOf("abc", null), null)
                                check(withArrays.hashCode() == (((994 * 31 + 96) * 31 + 2987935) * 31))
                        check(ArrayRecord(IntArray(0)).hashCode() == 1)
                        var expected = 1
                        var i = 0
                        while (i < 300) { expected = expected * 31; i = i + 1 }
                        check(ArrayRecord(IntArray(300)).hashCode() == expected)
                                println("array hashes ok")
                            }
                        """.trimIndent(),
                    ),
                )
            val arrayBytes = assertNotNull(arrays.artifact, arrays.diagnostics.toString()).toByteArray()
            System.getProperty("compukter.vm.hashCodeArrayArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(arrayBytes)
            }
        }

    @Test
    fun `toString dispatch and lazy Any messages preserve values and effects for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                class State(var calls: Int)
                open class Message(val state: State) {
                    override fun toString(): String { state.calls = state.calls + 1; return "custom" }
                }
                class Child(state: State): Message(state)
                class Plain
                class Broken { override fun toString(): String { throw IllegalStateException("conversion") } }
                class Ordered(val state: State, val index: Int) {
                    override fun toString(): String { state.calls = state.calls * 10 + index; return index.toString() }
                }
                fun ordered(state: State, index: Int): Ordered {
                    state.calls = state.calls * 10 + index
                    return Ordered(state, index)
                }
                fun toString(value: Int): String = "helper"
                fun Plain?.toString(): String = "extension"
                fun asAny(value: Any): Any = value
                fun main() {
                    check(toString(42) == "helper")
                    val customNullable: Plain? = null
                    check(customNullable.toString() == "extension")
                    val sequence = State(0)
                    check("${'$'}{ordered(sequence, 1)}${'$'}{ordered(sequence, 2)}" == "12")
                    check(sequence.calls == 1122)
                    check(42.toString() == "42")
                    check((-9L).toString() == "-9")
                    check(1.5f.toString() == "1.5")
                    check(true.toString() == "true")
                    check('Ж'.toString() == "Ж")
                    check("text".toString() == "text")
                    check(Unit.toString() == "kotlin.Unit")
                    check(asAny(42).toString() == "42")
                    check(asAny(-9L).toString() == "-9")
                    check(asAny(1.5f).toString() == "1.5")
                    check(asAny(true).toString() == "true")
                    check(asAny('Ж').toString() == "Ж")
                    check(asAny(Unit).toString() == "kotlin.Unit")
                    check(asAny(Unit) is Unit)
                    check(asAny(true) == asAny(true) && asAny(true) != asAny(false))
                    check(asAny(-9L) == asAny(-9L) && asAny(-9L) != asAny(9L))
                    check(asAny('Ж') == asAny('Ж') && asAny('Ж') != asAny('A'))
                    check(asAny(1.5f) == asAny(1.5f))
                    check(asAny(Float.NaN) == asAny(Float.NaN))
                    check(asAny(0f) != asAny(-0f))
                    check(asAny("text").toString() == "text")
                    val identityString = "text"
                    check(asAny(identityString).toString() === identityString)
                    val mixed = arrayOf<Any>(true, 7L, 1.5f, 'Ж', Unit)
                    check(mixed[0].toString() == "true" && mixed[1].toString() == "7")
                    mixed[0] = 'A'
                    check(mixed[0].toString() == "A")
                    val list = kotlin.collections.listOf<Any>(true, 7L, 1.5f, 'Ж', Unit)
                    check(list[0].toString() == "true" && list[2].toString() == "1.5")
                    check(asAny(true) is Boolean && (asAny(true) as Boolean))
                    check(asAny(-9L) is Long && (asAny(-9L) as Long) == -9L)
                    check(asAny(1.5f) is Float && (asAny(1.5f) as Float) == 1.5f)
                    check(asAny('Ж') is Char && (asAny('Ж') as Char) == 'Ж')
                    val absent: Any? = null
                    check(absent.toString() == "null")
                    check("" + absent == "null")
                    check("" + Unit == "kotlin.Unit")
                    check("${'$'}absent" == "null")
                    val nullable: String? = "present"
                    check(nullable.toString() == "present")
                    val state = State(0)
                    val message: Any = Child(state)
                    check(message.toString() == "custom" && state.calls == 1)
                    check("${'$'}message/${'$'}message" == "custom/custom" && state.calls == 3)
                    check("value=" + message == "value=custom" && state.calls == 4)
                    val plain = Plain()
                    val defaultText = plain.toString()
                    check(defaultText.startsWith("Plain@"))
                    check(plain.toString() == defaultText)
                    check(Plain().toString() != defaultText)
                    var allocations = 0
                    while (allocations < 2000) { Plain().toString(); allocations = allocations + 1 }
                    check(plain.toString() == defaultText)
                    check(intArrayOf(1).toString().startsWith("kotlin.IntArray@"))
                    check(arrayOf("x").toString().startsWith("kotlin.Array@"))
                    require(true) { state.calls = state.calls + 100; message }
                    check(true) { state.calls = state.calls + 100; message }
                    check(state.calls == 4)
                    try { require(false) { state.calls = state.calls + 1; message } }
                    catch (e: IllegalArgumentException) { check(e.message == "custom" && state.calls == 6) }
                    try { check(false) { 73 } }
                    catch (e: IllegalStateException) { check(e.message == "73") }
                    try { require(false) { true } }
                    catch (e: IllegalArgumentException) { check(e.message == "true") }
                    try { check(false) { Unit } }
                    catch (e: IllegalStateException) { check(e.message == "kotlin.Unit") }
                    try { require(false) { throw IllegalStateException("body") } }
                    catch (e: IllegalStateException) { check(e.message == "body") }
                    try { check(false) { Broken() } }
                    catch (e: IllegalStateException) { check(e.message == "conversion") }
                    println("toString ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.toString()).toByteArray()
            assertEquals(AbiVersion(1u, 18u), ArtifactReader.read(bytes).minimumRuntimeAbi)
            System.getProperty("compukter.vm.toStringArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `unbounded terminal loop compiles without executing guest code`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.terminal.*

                        fun main() {
                            while (true) {
                                Terminal.write("yes")
                            }
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `do while loops preserve post test order jumps cleanup and exceptions for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                class State(var bodies: Int, var conditions: Int, var cleanup: Int)
                fun condition(state: State, limit: Int): Boolean {
                    state.conditions += 1
                    return state.bodies < limit
                }
                fun cleanupCondition(state: State, limit: Int): Boolean {
                    check(state.cleanup == state.bodies)
                    return condition(state, limit)
                }
                fun earlyReturn(state: State): Int {
                    do {
                        try {
                            return 7
                        } finally {
                            state.cleanup += 1
                        }
                    } while (condition(state, 4))
                    return 0
                }
                fun main() {
                    val once = State(0, 0, 0)
                    do { once.bodies += 1 } while (condition(once, 0))
                    check(once.bodies == 1 && once.conditions == 1)

                    val continued = State(0, 0, 0)
                    var sum = 0
                    do {
                        try {
                            continued.bodies += 1
                            if (continued.bodies < 3) continue
                            sum += continued.bodies
                        } finally {
                            continued.cleanup += 1
                        }
                    } while (cleanupCondition(continued, 4))
                    check(continued.bodies == 4 && continued.conditions == 4 && continued.cleanup == 4 && sum == 7)

                    val broken = State(0, 0, 0)
                    do {
                        try {
                            broken.bodies += 1
                            break
                        } finally {
                            broken.cleanup += 1
                        }
                    } while (condition(broken, 4))
                    check(broken.bodies == 1 && broken.conditions == 0 && broken.cleanup == 1)
                    check(earlyReturn(broken) == 7 && broken.conditions == 0 && broken.cleanup == 2)

                    var enclosingCleanup = 0
                    var outer = 0
                    var total = 0
                    try {
                        do {
                            outer += 1
                            var inner = 0
                            do {
                                inner += 1
                                if (inner == 2) continue
                                if (inner == 4) break
                                total += inner
                            } while (inner < 10)
                        } while (outer < 3)
                    } finally {
                        enclosingCleanup += 1
                    }
                    check(total == 12 && enclosingCleanup == 1)

                    var caught = 0
                    var cleanup = 0
                    try {
                        do {
                            try { throw IllegalArgumentException("body") } finally { cleanup += 1 }
                        } while (true)
                    } catch (failure: IllegalArgumentException) { caught += 1 }
                    try {
                        do { total += 1 } while (error("condition"))
                    } catch (failure: IllegalStateException) { caught += 1 }
                    check(caught == 2 && cleanup == 1 && total == 13)

                    var bypassed = 0
                    do {
                        bypassed += 1
                        if (bypassed == 1) break
                    } while (error("skipped condition"))
                    check(bypassed == 1)
                    do {} while (false)

                    var mixed = 0
                    while (mixed < 2) {
                        do {
                            mixed += 1
                            break
                        } while (true)
                    }
                    check(mixed == 2)

                    var scoped = 0
                    do {
                        val again = scoped < 2
                        scoped += 1
                    } while (again)
                    check(scoped == 3)
                    var iterations = 0
                    do { iterations += 1 } while (iterations < 1000)
                    check(iterations == 1000)
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact, second.diagnostics.joinToString()).toByteArray())
            System.getProperty("compukter.vm.intLoopsArtifact")?.let { output ->
                Path.of("$output.do-while.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `while loop jumps lower locally`() =
        withAdapter { adapter ->
            val local =
                adapter.compile(
                    request(
                        """
                        fun main() {
                            var outer = 0
                            var sum = 0
                            while (outer < 4) {
                                outer = outer + 1
                                var inner = 0
                                while (inner < 5) {
                                    inner = inner + 1
                                    if (inner == 2) continue
                                    if (inner == 4) break
                                    sum = sum + inner
                                }
                            }
                            require(sum == 16)
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(local.artifact, local.diagnostics.joinToString())
            assertTrue(local.diagnostics.none { it.severity.name == "ERROR" }, local.diagnostics.toString())
        }

    @Test
    fun `labeled loop jumps preserve target advancement and cleanup for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                class State(var cleanup: Int)
                fun overrideReturn(state: State): Int {
                    outer@ while (true) {
                        while (true) {
                            try { break@outer } finally {
                                state.cleanup += 1
                                return 9
                            }
                        }
                    }
                    return 0
                }
                fun main() {
                    var count = 0
                    var order = 0
                    var enclosing = 0
                    try {
                        outer@ while (count < 4) {
                            count += 1
                            while (true) {
                                try {
                                    try {
                                        if (count < 3) continue@outer
                                        break@outer
                                    } finally { order = order * 10 + 1 }
                                } finally { order = order * 10 + 2 }
                            }
                        }
                        check(count == 3 && order == 121212 && enclosing == 0)
                    } finally { enclosing += 1 }
                    check(enclosing == 1)

                    var bodies = 0
                    var conditions = 0
                    post@ do {
                        bodies += 1
                        while (true) {
                            if (bodies == 4) break@post
                            continue@post
                        }
                    } while (runCondition(++conditions, bodies))
                    check(bodies == 4 && conditions == 3)

                    var sum = 0
                    numbers@ for (value in 1..9 step 2) {
                        do {
                            if (value == 3) continue@numbers
                            if (value == 7) break@numbers
                            sum += value
                            continue@numbers
                        } while (true)
                    }
                    check(sum == 6)
                    sum = 0
                    array@ for (value in intArrayOf(1, 2, 3, 4)) {
                        for (inner in 1..2) {
                            if (value == 2) continue@array
                            if (value == 4) break@array
                            sum += value
                            continue@array
                        }
                    }
                    check(sum == 4)
                    sum = 0
                    val values: Iterable<Int> = listOf(1, 2, 3, 4)
                    items@ for (value in values) {
                        do {
                            if (value == 2) continue@items
                            if (value == 4) break@items
                            sum += value
                            continue@items
                        } while (true)
                    }
                    check(sum == 4)

                    var abandoned = 0
                    stopped@ for (value in 1..3) {
                        for (element in intArrayOf(1, 2)) {
                            abandoned += element
                            continue@stopped
                        }
                    }
                    check(abandoned == 3)
                    stopped@ while (true) {
                        for (element in intArrayOf(1, 2)) {
                            abandoned += element
                            break@stopped
                        }
                    }
                    check(abandoned == 4)

                    var retained = 0
                    var crossed = 0
                    var iterations = 0
                    outer@ while (iterations < 3) {
                        iterations += 1
                        try {
                            middle@ while (true) {
                                while (true) {
                                    try { break@middle } finally { crossed += 1 }
                                }
                            }
                            check(retained == iterations - 1)
                        } finally { retained += 1 }
                    }
                    check(retained == 3 && crossed == 3)

                    var replaced = 0
                    replacement@ for (value in 1..3) {
                        while (true) {
                            try { break@replacement } finally {
                                replaced += value
                                continue@replacement
                            }
                        }
                    }
                    check(replaced == 6)
                    replaced = 0
                    replacement@ while (true) {
                        while (true) {
                            try { continue@replacement } finally {
                                replaced += 1
                                break@replacement
                            }
                        }
                    }
                    check(replaced == 1)
                    val state = State(0)
                    check(overrideReturn(state) == 9 && state.cleanup == 1)
                    var caught = 0
                    try {
                        thrown@ while (true) {
                            while (true) {
                                try { break@thrown } finally { error("cleanup") }
                            }
                        }
                    } catch (failure: IllegalStateException) { caught += 1 }
                    check(caught == 1)

                    var shadowed = 0
                    same@ while (shadowed < 2) {
                        same@ while (true) { shadowed += 1; break@same }
                    }
                    check(shadowed == 2)
                    var quota = 0
                    sliced@ for (value in 1..1000) {
                        while (true) { quota += 1; continue@sliced }
                    }
                    check(quota == 1000)
                }
                fun runCondition(conditions: Int, bodies: Int): Boolean {
                    check(conditions == bodies)
                    return bodies < 10
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact, second.diagnostics.joinToString()).toByteArray())
            System.getProperty("compukter.vm.intLoopsArtifact")?.let { output ->
                Path.of("$output.labeled-loops.cpkt").also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `invalid loop labels publish no artifact`() =
        withAdapter { adapter ->
            for (source in listOf(
                "fun main() { while (true) break@missing }",
                "fun main() { label@ run { break@label } }",
                "fun main() { outer@ while (true) { fun jump() { break@outer }; jump() } }",
            )) {
                val result = adapter.compile(request(source))
                assertNull(result.artifact, source)
                assertTrue(result.hasErrors, result.diagnostics.toString())
            }
        }

    @Test
    fun `inclusive Int for loops lower without range or iterator allocation`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        fun main() {
                            var sum = 0
                            for (value in 1..4) {
                                sum = sum + value
                            }
                            require(sum == 10)

                            var empty = 0
                            for (value in 4..1) {
                                empty = empty + value
                            }
                            require(empty == 0)

                            var singleton = 0
                            for (value in 7..7) {
                                singleton = singleton + value
                            }
                            require(singleton == 7)

                            var maximum = 0
                            for (value in Int.MAX_VALUE..Int.MAX_VALUE) {
                                maximum = maximum + 1
                            }
                            require(maximum == 1)

                            var filtered = 0
                            for (value in 0..10) {
                                if (value == 2) continue
                                if (value == 5) break
                                filtered = filtered + value
                            }
                            require(filtered == 8)
                        }
                        """.trimIndent(),
                    ),
                )
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(artifact).modules.single { it.kind == ModuleKind.APPLICATION }
            val instructions = application.blocks.flatMap(Block::instructions)

            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
            assertTrue(instructions.none { it is Instruction.NewObject || it is Instruction.NewArray })
            assertTrue(instructions.any { it is Instruction.Add })
            assertTrue(application.blocks.any(Block::loopHeaderSafepoint))
        }

    @Test
    fun `exclusive Int for loops lower without range or iterator allocation`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        fun main() {
                            var untilSum = 0
                            for (value in 0 until 5) {
                                untilSum = untilSum + value
                            }
                            require(untilSum == 10)

                            var rangeUntilSum = 0
                            for (value in 0..<5) {
                                rangeUntilSum = rangeUntilSum + value
                            }
                            require(rangeUntilSum == 10)

                            var empty = 0
                            for (value in Int.MIN_VALUE until Int.MIN_VALUE) {
                                empty = empty + 1
                            }
                            require(empty == 0)

                            var nearMaximum = 0
                            for (value in (Int.MAX_VALUE - 2) until Int.MAX_VALUE) {
                                nearMaximum = nearMaximum + 1
                            }
                            require(nearMaximum == 2)
                        }
                        """.trimIndent(),
                    ),
                )
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val application = ArtifactReader.read(artifact).modules.single { it.kind == ModuleKind.APPLICATION }
            val instructions = application.blocks.flatMap(Block::instructions)

            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
            assertTrue(instructions.none { it is Instruction.NewObject || it is Instruction.NewArray })
            assertTrue(instructions.any { it is Instruction.Add })
            assertTrue(application.blocks.any(Block::loopHeaderSafepoint))
        }

    @Test
    fun `direct integral membership lowers to scalar comparisons without range calls`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.ranges.*

                fun closed(x: Int, low: Int, high: Int): Boolean = x in low..high
                fun open(x: Long): Boolean = x !in -1L..<20L
                fun narrow(x: Int): Boolean = x in 1.toByte() until 4.toShort()
                fun unsigned(x: UInt): Boolean = x in 0u..10u
                fun wide(x: ULong): Boolean = x in 0u..<10uL
                fun letter(x: Char): Boolean = x in 'a'..'z'
                fun main() {
                    require(closed(2, 1, 2) && open(20L) && narrow(2))
                    require(unsigned(5u) && wide(1uL) && letter('a'))
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            val app = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
            for (name in listOf("closed", "open", "narrow", "unsigned", "wide", "letter")) {
                val function = app.functions.single { app.strings[it.name.value.toInt()].toString() == name }
                val start = function.firstBlock.value.toInt()
                val code = app.blocks.subList(start, start + function.blockCount.toInt()).flatMap(Block::instructions)
                assertTrue(code.any { it is Instruction.LessOrEqual }, "$name: $code")
                val calls = code.filter { it is Instruction.Call || it is Instruction.CallVirtual || it is Instruction.NewObject }
                assertTrue(calls.isEmpty(), "$name: $calls")
            }
        }

    @Test
    fun `primitive ranges preserve bounds steps termination and floating membership`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.ranges.*
                import kotlin.experimental.*

                fun longs() {
                    var count = 0
                    for (value in (Long.MAX_VALUE - 2L)..Long.MAX_VALUE) { count++; require(value >= Long.MAX_VALUE - 2L) }
                    require(count == 3)
                    count = 0
                    for (value in Long.MIN_VALUE downTo Long.MIN_VALUE) { require(value == Long.MIN_VALUE); count++ }
                    require(count == 1)
                    count = 0
                    for (value in Long.MIN_VALUE..Long.MAX_VALUE step Long.MAX_VALUE) {
                        require(value == if (count == 0) Long.MIN_VALUE else if (count == 1) -1L else Long.MAX_VALUE - 1L)
                        count++
                    }
                    require(count == 3)
                    count = 0
                    for (value in Long.MAX_VALUE downTo Long.MIN_VALUE step Long.MAX_VALUE) {
                        require(value == if (count == 0) Long.MAX_VALUE else if (count == 1) 0L else -Long.MAX_VALUE)
                        count++
                    }
                    require(count == 3)
                    for (value in 0L until Long.MIN_VALUE) require(false)
                    var sum = 0L
                    for (value in 1L..<6L step 2L) { if (value == 3L) continue; sum += value }
                    require(sum == 6L)
                    val range = 1L..4L
                    require(2L in range && !(5L in range))
                    val closedView: ClosedRange<Long> = range
                    val openView: OpenEndRange<Long> = range
                    require(closedView.start == 1L && closedView.endInclusive == 4L && 3L in closedView)
                    require(openView.endExclusive == 5L && !openView.isEmpty())
                    try { (1L..Long.MAX_VALUE).endExclusive; require(false) } catch (failure: IllegalStateException) {}
                    val iterator = (1L..1L).iterator()
                    require(iterator.next() == 1L && !iterator.hasNext())
                    try { iterator.next(); require(false) } catch (failure: NoSuchElementException) {}
                }
                fun unsigned() {
                    var count = 0
                    for (value in (UInt.MAX_VALUE - 2u)..UInt.MAX_VALUE) { count++; require(value >= UInt.MAX_VALUE - 2u) }
                    require(count == 3)
                    count = 0
                    for (value in 0u..UInt.MAX_VALUE step Int.MAX_VALUE) {
                        require(value == if (count == 0) 0u else if (count == 1) 2147483647u else UInt.MAX_VALUE - 1u)
                        count++
                    }
                    require(count == 3)
                    count = 0
                    for (value in UInt.MAX_VALUE downTo 0u step Int.MAX_VALUE) { count++ }
                    require(count == 3)
                    count = 0
                    for (value in (ULong.MAX_VALUE - 2uL)..ULong.MAX_VALUE) { count++; require(value >= ULong.MAX_VALUE - 2uL) }
                    require(count == 3)
                    count = 0
                    for (value in 0uL..ULong.MAX_VALUE step Long.MAX_VALUE) {
                        require(value == if (count == 0) 0uL else if (count == 1) 9223372036854775807uL else ULong.MAX_VALUE - 1uL)
                        count++
                    }
                    require(count == 3)
                    count = 0
                    for (value in 0uL downTo 0uL) { require(value == 0uL); count++ }
                    require(count == 1)
                    for (value in 1u until 0u) require(false)
                    for (value in 1uL..<0uL) require(false)
                    require(UInt.MAX_VALUE in (0u..UInt.MAX_VALUE))
                    require(ULong.MAX_VALUE in (0uL..ULong.MAX_VALUE))
                }
                fun charactersAndNarrow() {
                    var count = 0
                    for (value in (Char.MAX_VALUE - 2)..Char.MAX_VALUE) { count++ }
                    require(count == 3)
                    count = 0
                    for (value in Char.MIN_VALUE..Char.MAX_VALUE step 32767) { count++ }
                    require(count == 3)
                    for (value in 'a' until Char.MIN_VALUE) require(false)
                    var text = ""
                    for (value in 'd' downTo 'a' step 2) text += value
                    require(text == "db")
                    var sum = 0
                    for (value in 1.toByte()..3.toShort()) sum += value
                    require(sum == 6)
                    var wide = 0L
                    for (value in 1.toShort()..3L) wide += value
                    require(wide == 6L)
                    var narrowUnsigned = 0u
                    for (value in 1u.toUByte()..3u.toUShort()) narrowUnsigned += value
                    require(narrowUnsigned == 6u)
                    require('b' in ('a'..'c'))
                    require(127.toByte().inv() == (-128).toByte())
                    require((240.toByte() and 15.toByte()) == 0.toByte())
                    require((1.toShort() or 2.toShort()) == 3.toShort())
                    require((3.toShort() xor 1.toShort()) == 2.toShort())
                }
                fun storedAndFloating() {
                    val stored = (10..20 step 4) step 3
                    require(stored.first == 10 && stored.last == 16 && stored.step == 3)
                    var count = 0
                    for (value in stored) count++
                    require(count == 3)
                    val backwards = 3 downTo 1
                    var sum = 0
                    for (value in backwards) sum += value
                    require(sum == 6)
                    try { (1L..3L) step 0L; require(false) } catch (failure: IllegalArgumentException) {}
                    try { (0u..3u) step -1; require(false) } catch (failure: IllegalArgumentException) {}
                    try { LongProgression(0L, 1L, Long.MIN_VALUE); require(false) } catch (failure: IllegalArgumentException) {}
                    val booleans = false..true
                    require(false in booleans && true in booleans && !(true in (false..<true)))
                    require((true..false).isEmpty() && (true..<true).isEmpty())
                    val closed = 0.0..1.0
                    require(0.5 in closed && 1.0 in closed && !(Double.NaN in closed))
                    require((Double.NaN..1.0).isEmpty())
                    val open = 0.0f..<1.0f
                    require(0.5f in open && !(1.0f in open) && !(Float.NaN in open))
                    require((-0.0f..0.0f).contains(0.0f))
                }
                class Tracker {
                    var order = 0
                    fun mark(value: Int): Int {
                        order = order * 10 + value
                        return value
                    }
                }
                class Custom {
                    operator fun rangeTo(other: Custom): IntRange = 7..9
                    operator fun contains(value: Int): Boolean = value == 12
                }
                fun membership() {
                    val tracker = Tracker()
                    require(tracker.mark(2) in tracker.mark(1)..tracker.mark(3))
                    require(tracker.order == 132)
                    tracker.order = 0
                    require(tracker.mark(4) !in tracker.mark(3)..<tracker.mark(1))
                    require(tracker.order == 314)
                    var low = 1
                    require(1 in low..low++)
                    require(low == 2)
                    require(Int.MAX_VALUE in Int.MAX_VALUE..Int.MAX_VALUE)
                    require(Int.MIN_VALUE !in Int.MIN_VALUE until Int.MIN_VALUE)
                    require(0 !in 3..1)
                    require(0L in (-1).toByte()..<Long.MAX_VALUE)
                    require(Long.MIN_VALUE !in Long.MIN_VALUE..<Long.MIN_VALUE)
                    require(UInt.MAX_VALUE !in 0u until UInt.MAX_VALUE)
                    require(0uL !in 0uL..<0uL)
                    require(ULong.MAX_VALUE in 1u..ULong.MAX_VALUE)
                    require(Char.MAX_VALUE in Char.MIN_VALUE..Char.MAX_VALUE)
                    require('a' !in 'a' until 'a')
                    val stored = 1..3
                    require(2 in stored && 4 !in stored)
                    require(8 in Custom()..Custom() && 12 in Custom())
                }
                fun main() { longs(); unsigned(); charactersAndNarrow(); storedAndFloating(); membership() }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.intLoopsArtifact")?.let { output ->
                Path.of("$output.ranges.cpkt").also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `allocation free Int loops lower deterministically for vm execution`() =
        withAdapter { adapter ->
            val source =
                """
                fun verify(actual: Int, expected: Int) {
                    if (actual == expected) {
                        actual + expected
                    } else {
                        val zero = actual - actual
                        1 / zero
                    }
                }

                fun main(args: Array<String>) {
                    var inclusive = 0
                    for (value in -2..2) {
                        inclusive = inclusive + value
                    }
                    verify(inclusive, 0)

                    var reversed = 0
                    for (value in 2..-2) {
                        reversed = reversed + 1
                    }
                    verify(reversed, 0)

                    var maximum = 0
                    for (value in Int.MAX_VALUE..Int.MAX_VALUE) {
                        maximum = maximum + 1
                    }
                    verify(maximum, 1)

                    var start = 1
                    var end = 3
                    var snapshot = 0
                    for (value in start..end) {
                        start = 100
                        end = 0
                        snapshot = snapshot + value
                    }
                    verify(snapshot, 6)

                    var exclusive = 0
                    for (value in 0 until 5) {
                        exclusive = exclusive + value
                    }
                    verify(exclusive, 10)

                    var rangeUntil = 0
                    for (value in 0..<5) {
                        rangeUntil = rangeUntil + value
                    }
                    verify(rangeUntil, 10)

                    var nested = 0
                    for (outer in 0 until 4) {
                        for (inner in 0..5) {
                            if (inner == 2) continue
                            if (inner == 4) break
                            nested = nested + outer + inner
                        }
                    }
                    verify(nested, 34)

                    var quota = 0
                    for (value in 0 until 1024) {
                        quota = quota + 1
                    }
                    verify(quota, 1024)

                    var descending = 0
                    for (value in 5 downTo -5 step 3) {
                        descending = descending + value
                    }
                    verify(descending, 2)

                    var ascendingStep = 0
                    for (value in 1..8 step 3) {
                        ascendingStep = ascendingStep + value
                    }
                    verify(ascendingStep, 12)

                    var exclusiveStep = 0
                    for (value in 1 until 8 step 3) {
                        exclusiveStep = exclusiveStep + value
                    }
                    verify(exclusiveStep, 12)

                    var stride = 2
                    var snapshotStep = 0
                    for (value in 1..5 step stride) {
                        stride = 5
                        snapshotStep = snapshotStep + value
                    }
                    verify(snapshotStep, 9)

                    var descendingJumps = 0
                    for (value in 5 downTo 1) {
                        if (value == 4) continue
                        if (value == 2) break
                        descendingJumps = descendingJumps + value
                    }
                    verify(descendingJumps, 8)

                    var descendingEmpty = 0
                    for (value in 1 downTo 3) descendingEmpty = descendingEmpty + 1
                    verify(descendingEmpty, 0)

                    var descendingMinimum = 0
                    for (value in Int.MIN_VALUE downTo Int.MIN_VALUE step 2) descendingMinimum = descendingMinimum + 1
                    verify(descendingMinimum, 1)

                    var ascendingMaximum = 0
                    for (value in (Int.MAX_VALUE - 1)..Int.MAX_VALUE step 2) ascendingMaximum = ascendingMaximum + 1
                    verify(ascendingMaximum, 1)

                    if (args.size > 0) {
                        val invalidStep = args.size - args.size
                        for (value in 1..3 step invalidStep) verify(value, 0)
                    }
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukter.vm.intLoopsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `Path storage conveniences require explicit extension imports`() =
        withAdapter { adapter ->
            val result = adapter.compile(request("import compukter.filesystem.Path\nfun main() { Path(\"/home/note\").readText() }"))
            assertNull(result.artifact)
            assertTrue(result.diagnostics.any { it.code == "UNRESOLVED_REFERENCE" }, result.diagnostics.toString())
        }

    @Test
    fun `Path value class rejects data class conveniences and reference equality`() =
        withAdapter { adapter ->
            for (expression in listOf("path.copy()", "path.component1()", "path === Path(\"/home\")")) {
                val result =
                    adapter.compile(
                        request("import compukter.filesystem.Path\nfun main() { val path = Path(\"/home\"); $expression }"),
                    )
                assertNull(result.artifact, expression)
                assertTrue(result.diagnostics.isNotEmpty(), expression)
            }
        }

    @Test
    fun `lexical Guest paths need no filesystem capability`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.filesystem.Path
                import compukter.filesystem.toPath

                fun invalid(value: String) {
                    try { value.toPath(); error("invalid syntax accepted") }
                    catch (failure: IllegalArgumentException) { }
                    val construct: (String) -> Path = ::Path
                    try { construct(value); error("constructor reference skipped validation") }
                    catch (failure: IllegalArgumentException) { }
                }

                fun normalized(raw: String, expected: String) {
                    val path = raw.toPath()
                    require(path.value == raw)
                    val canonical = path.normalize()
                    require(canonical == Path(expected))
                    require(canonical.normalize() == canonical)
                }

                fun main() {
                    normalized("/", "/")
                    normalized("/.", "/")
                    normalized("/..", "/")
                    normalized("/../../home/./notes", "/home/notes")
                    normalized("/home/projects/.././config.txt", "/home/config.txt")
                    normalized("/home/a/b/../../c", "/home/c")
                    normalized("/home/a/../../..", "/")
                    normalized("/home/a/../b/../c", "/home/c")
                    normalized("/home/.hidden/.../..name", "/home/.hidden/.../..name")
                    normalized("/home/😀/../λ/./漢", "/home/λ/漢")
                    require(Path("/home/./notes") != Path("/home/notes"))
                    require(Path("/home/..").parent == Path("/home"))
                    require(Path("/home").resolve("../bin").value == "/home/../bin")
                    require(Path("/home").resolve("../bin").normalize() == Path("/bin"))
                    val home = "/home".toPath()
                    require(home == Path("/home"))
                    val construct: (String) -> Path = ::Path
                    require(construct("/home") == home)
                    require(home.toString() == "/home")
                    require(home.hashCode() == Path("/home").hashCode())
                    val boxed: Any = home
                    require(boxed is Path && boxed == Path("/home"))
                    require(boxed != "/home")
                    require((boxed as Path).resolve("note").value == "/home/note")
                    val nullable: Path? = home.parent
                    require(nullable == Path("/"))
                    require(nullable?.value == "/")
                    val absent: Path? = Path("/").parent
                    require(absent == null)
                    val paths = arrayOf(home, Path("/bin"))
                    require(paths[0] == home && paths[1].value == "/bin")
                    val list = listOf(home, Path("/bin"))
                    require(list[0] == home && list[1].value == "/bin")
                    val keys = mutableMapOf<Path, String>()
                    keys[home] = "found"
                    require(keys[Path("/home")] == "found")
                    require("/".toPath() == Path("/"))
                    require("/home/absent/😀".toPath() == home.resolve("absent/😀"))
                    val missing = home.resolve("absent/😀")
                    require(missing.value == "/home/absent/😀")
                    require(missing.name == "😀" && missing.parent == Path("/home/absent"))
                    require(Path("/").name == null && Path("/").parent == null)
                    require(home.resolve("") == home)
                    val long = String(CharArray(5000) { 'a' }, 0, 5000)
                    require(home.resolve(long).name == long)
                    require(("/home/" + long).toPath() == home.resolve(long))
                    invalid("")
                    invalid("relative")
                    invalid("/home/")
                    invalid("/home//a")
                    invalid("/home/\u0000")
                    invalid("/home/\uD800")
                    invalid("/home/\uDC00")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertTrue(ArtifactReader.read(artifact).capabilities.isEmpty())
            System.getProperty("compukters.lexicalPath.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `portable filesystem API executes binary text snapshots and atomic drafts`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.filesystem.Path
                import compukter.filesystem.FileSystem
                import compukter.filesystem.FileKind
                import compukter.filesystem.FileSystemError
                import compukter.filesystem.FileSystemException
                import compukter.io.Closeable
                import compukter.io.use
                import compukter.io.path.readText
                import compukter.io.path.writeText
                import compukter.io.path.readLines
                import compukter.io.path.useLines
                import kotlin.sequences.*


                object InlineLines {
                    var log = ""
                    fun receiver(): InlineLines { log += "r"; return this }
                    fun argument(): Int { log += "a"; return 3 }
                    inline fun <T, R> map(value: T, block: (T) -> R): R = block(value)
                    inline fun increment(value: Int = 2): Int = map(value) { it + 1 }
                }
                class InlineCompanion {
                    companion object {
                        inline fun <T> identity(value: T): T = InlineLines.map(value) { it }
                    }
                }
                fun objectInlineChecks() {
                    require(InlineLines.receiver().map(InlineLines.argument()) {
                        InlineLines.log += "b"
                        it + 2
                    } == 5)
                    require(InlineLines.log == "rab")
                    require(InlineLines.increment() == 3)
                    require(InlineCompanion.identity("companion") == "companion")
                    val alias = InlineLines
                    require(alias.map(4L) { it + 1L } == 5L)
                    val stored: (Int) -> Int = alias::increment
                    require(stored(8) == 9)
                }

                fun firstLine(path: Path): String {
                    FileSystem.useLines(path) { return it.firstOrNull() ?: "empty" }
                    error("nonlocal return must leave the block")
                }

                fun invalidLine(file: Path, bytes: ByteArray) {
                    FileSystem.writeBytes(file, bytes)
                    expect(FileSystemError.INVALID_UTF8) { FileSystem.useLines(file) { it.toList() } }
                }

                fun checkLines(actual: List<String>, expected: List<String>) {
                    require(actual.size == expected.size) { "line count: " + actual.size + " expected: " + expected.size }
                    for (index in 0 until expected.size) {
                        require(actual[index] == expected[index]) { "line " + index + ": " + actual[index] }
                    }
                }

                fun lineChecks() {
                    val file = Path("/home/lines.txt")
                    FileSystem.writeText(file, "a\r\nb\rc\n\nlast")
                    val mixed = FileSystem.readLines(file)
                    checkLines(mixed, listOf("a", "b", "c", "", "last"))
                    checkLines(file.readLines(), listOf("a", "b", "c", "", "last"))
                    val first: String
                    FileSystem.useLines(file) { first = it.firstOrNull() ?: "empty" }
                    require(first == "a")
                    checkLines(file.useLines { it.filter { line -> line.isNotEmpty() }.take(2).toList() }, listOf("a", "b"))
                    for (text in listOf("", "\n", "\r", "\r\n", "x\n", "x\r", "x\r\n", "\n\n")) {
                        FileSystem.writeText(file, text)
                        val expected = if (text.isEmpty()) emptyList<String>() else if (text == "\n\n") listOf("", "") else listOf(if (text.startsWith("x")) "x" else "")
                        checkLines(FileSystem.readLines(file), expected)
                    }
                    FileSystem.writeText(file, "\n\r\n")
                    checkLines(FileSystem.useLines(file, 0) { it.toList() }, listOf("", ""))
                    checkLines(FileSystem.readLines(file, 3), listOf("", ""))
                    expect(FileSystemError.QUOTA_EXCEEDED) { FileSystem.readLines(file, 2) }
                    FileSystem.writeText(file, "")
                    require(FileSystem.readLines(file, 0).isEmpty())
                    expectArgument { FileSystem.readLines(file, -1) }
                    expectArgument { FileSystem.useLines(file, -1) { error("invalid bound must skip callback") } }
                    FileSystem.writeText(file, "é\n")
                    checkLines(FileSystem.useLines(file, 2) { it.toList() }, listOf("é"))
                    expect(FileSystemError.QUOTA_EXCEEDED) { FileSystem.useLines(file, 1) { it.toList() } }
                    expect(FileSystemError.QUOTA_EXCEEDED) { FileSystem.useLines(file, 0) { it.toList() } }
                    for (padding in listOf(4092, 4093, 4094)) {
                        val prefix = "x".repeat(padding)
                        FileSystem.writeText(file, prefix + "😀漢é\r\nnext")
                        checkLines(FileSystem.useLines(file) { it.toList() }, listOf(prefix + "😀漢é", "next"))
                    }
                    FileSystem.writeText(file, "\uFEFFa\u0000\nb")
                    checkLines(FileSystem.readLines(file), listOf("\uFEFFa\u0000", "b"))
                    FileSystem.openRead(file).use { reader ->
                        require(reader.read(3).size == 3)
                        checkLines(reader.lineSequence().toList(), listOf("a\u0000", "b"))
                    }
                    FileSystem.writeText(file, "a\nlong")
                    require(FileSystem.useLines(file, 1) { it.firstOrNull() } == "a")
                    expect(FileSystemError.QUOTA_EXCEEDED) { FileSystem.useLines(file, 1) { it.toList() } }
                    val crPrefix = "x".repeat(4094)
                    FileSystem.writeText(file, crPrefix + "\r\nnext")
                    checkLines(FileSystem.readLines(file), listOf(crPrefix, "next"))
                    val chunk = ByteArray(1000)
                    for (index in 0 until chunk.size) {
                        chunk[index] = when (index % 5) { 0 -> 119; 1 -> 111; 2 -> 114; 3 -> 100; else -> 10 }.toByte()
                    }
                    FileSystem.openWrite(file).use { writer ->
                        repeat(70) { writer.write(chunk) }
                        writer.commit()
                    }
                    expect(FileSystemError.QUOTA_EXCEEDED) { FileSystem.readLines(file) }
                    checkLines(FileSystem.useLines(file, 4) { it.take(3).toList() }, listOf("word", "word", "word"))
                    var count = 0
                    FileSystem.useLines(file, 4) { for (line in it) { require(line == "word"); count++ } }
                    require(count == 14000)
                    FileSystem.writeText(file, "old\nsecond")
                    FileSystem.openRead(file).use { reader ->
                        val lines = reader.lineSequence()
                        FileSystem.writeText(file, "new")
                        checkLines(lines.toList(), listOf("old", "second"))
                        var repeated = false
                        try { lines.iterator() }
                        catch (failure: IllegalStateException) { repeated = true }
                        require(repeated)
                    }
                    invalidLine(file, byteArrayOf(0xC0.toByte(), 0xAF.toByte()))
                    invalidLine(file, byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()))
                    invalidLine(file, byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()))
                    invalidLine(file, byteArrayOf(0xE2.toByte(), 0x82.toByte()))
                    invalidLine(file, byteArrayOf(0x80.toByte()))
                    invalidLine(file, byteArrayOf(97, 98, 99, 10, 0xE2.toByte(), 0x82.toByte()))
                    FileSystem.writeBytes(file, byteArrayOf(111, 107, 10, 0xFF.toByte()))
                    require(FileSystem.useLines(file) { it.firstOrNull() } == "ok")
                    expect(FileSystemError.INVALID_UTF8) { FileSystem.readLines(file) }
                    var escaped: Sequence<String>? = null
                    var cached: Iterator<String>? = null
                    FileSystem.writeText(file, "a\nb")
                    FileSystem.useLines(file) {
                        escaped = it
                        val iterator = it.iterator()
                        require(iterator.hasNext())
                        require(iterator.hasNext())
                        cached = iterator
                    }
                    expect(FileSystemError.CLOSED) { escaped!!.iterator() }
                    expect(FileSystemError.CLOSED) { cached!!.hasNext() }
                    expect(FileSystemError.CLOSED) { cached!!.next() }
                    repeat(270) {
                        require(firstLine(file) == "a")
                        try { FileSystem.useLines(file) { throw IllegalArgumentException("body") } }
                        catch (failure: IllegalArgumentException) { require(failure.message == "body") }
                    }
                    FileSystem.openRead(file).use { reader ->
                        checkLines(reader.lineSequence().take(1).toList(), listOf("a"))
                    }
                }


                class FailingCloseable : Closeable {
                    var closed = false
                    override fun close() { closed = true; throw IllegalStateException("cleanup") }
                }

                fun expect(reason: FileSystemError, block: () -> Unit) {
                    try { block(); error("operation must fail") }
                    catch (failure: FileSystemException) {
                        if (failure.reason != reason) error("expected ${'$'}reason, got ${'$'}{failure.reason}: ${'$'}{failure.path}")
                    }
                }

                fun expectArgument(block: () -> Unit) {
                    try { block(); error("invalid syntax must fail") }
                    catch (failure: IllegalArgumentException) { }
                }

                fun main() {
                    val home = Path("/home")
                    require(home.name == "home" && home.parent == Path("/"))
                    require(Path("/").parent == null && Path("/").name == null)
                    expectArgument { Path("relative") }
                    expectArgument { home.resolve("/absolute") }
                    val tooLong = home.resolve(String(CharArray(5000) { 'a' }, 0, 5000))
                    expect(FileSystemError.INVALID_PATH) { FileSystem.stat(tooLong) }
                    val tooWide = home.resolve(String(CharArray(256) { 'a' }, 0, 256))
                    expect(FileSystemError.INVALID_PATH) { FileSystem.stat(tooWide) }
                    val convenience = home.resolve("extension.txt")
                    convenience.writeText("optional extensions")
                    require(convenience.readText() == FileSystem.readText(convenience))
                    FileSystem.delete(convenience)
                    val directory = home.resolve("fs-check/nested")
                    FileSystem.createDirectories(directory)
                    require(FileSystem.stat(directory).kind == FileKind.DIRECTORY)
                    val file = directory.resolve("data")
                    require(FileSystem.statOrNull(file) == null)
                    val binary = ByteArray(12000) { (it % 256).toByte() }
                    FileSystem.writeBytes(file, binary)
                    require(FileSystem.stat(file).sizeBytes == 12000L)
                    val copied = FileSystem.readBytes(file, 12000)
                    for (index in 0 until binary.size) require(binary[index] == copied[index])
                    expect(FileSystemError.QUOTA_EXCEEDED) { FileSystem.readBytes(file, 11999) }
                    val old = FileSystem.openRead(file)
                    FileSystem.writeText(file, "changed")
                    require(old.read(1)[0] == binary[0])
                    old.close(); old.close()
                    expect(FileSystemError.CLOSED) { old.read() }
                    val chars = CharArray(5100) { index ->
                        when (index % 3) { 0 -> '\uD83D'; 1 -> '\uDE00'; else -> '漢' }
                    }
                    val text = String(chars, 0, chars.size) + "\u0000tail"
                    FileSystem.writeText(file, text)
                    require(FileSystem.readText(file) == text)
                    val revision = FileSystem.stat(file).revision
                    val draft = FileSystem.openWrite(file)
                    draft.write(byteArrayOf(65, 66))
                    require(FileSystem.stat(file).revision == revision && FileSystem.readText(file) == text)
                    draft.close()
                    require(FileSystem.readText(file) == text)
                    val conflicting = FileSystem.openWrite(file)
                    conflicting.write(byteArrayOf(67))
                    FileSystem.writeText(file, "other")
                    expect(FileSystemError.BUSY) { conflicting.commit() }
                    conflicting.close()
                    require(FileSystem.readText(file) == "other")
                    expect(FileSystemError.INVALID_UTF8) { FileSystem.writeText(file, "\uD800") }
                    require(FileSystem.readText(file) == "other")
                    FileSystem.writeBytes(file, byteArrayOf(-64, -128))
                    expect(FileSystemError.INVALID_UTF8) { FileSystem.readText(file) }
                    FileSystem.writeBytes(file, byteArrayOf(-19, -96, -128))
                    expect(FileSystemError.INVALID_UTF8) { FileSystem.readText(file) }
                    FileSystem.writeBytes(file, byteArrayOf(-12, -112, -128, -128))
                    expect(FileSystemError.INVALID_UTF8) { FileSystem.readText(file) }
                    val other = directory.resolve("a")
                    FileSystem.writeText(other, "a")
                    val listing = FileSystem.openDirectory(directory)
                    FileSystem.writeText(directory.resolve("later"), "later")
                    require(listing.read() == other && listing.read() == file && listing.read() == null)
                    listing.close()
                    expect(FileSystemError.QUOTA_EXCEEDED) { FileSystem.list(directory, 1) }
                    val target = directory.resolve("moved")
                    FileSystem.move(file, target)
                    require(FileSystem.statOrNull(file) == null && FileSystem.stat(target).kind == FileKind.FILE)
                    expect(FileSystemError.ALREADY_EXISTS) { FileSystem.move(target, other) }
                    FileSystem.move(target, other, true)
                    expect(FileSystemError.NOT_EMPTY) { FileSystem.delete(directory) }
                    require(!FileSystem.deleteIfExists(file))
                    require(FileSystem.deleteIfExists(other))
                    FileSystem.delete(directory.resolve("later"))
                    FileSystem.delete(directory)
                    FileSystem.delete(home.resolve("fs-check"))
                    expect(FileSystemError.NOT_FOUND) { FileSystem.readBytes(file) }
                    expect(FileSystemError.PERMISSION_DENIED) { FileSystem.writeBytes(Path("/bin/readonly"), byteArrayOf(1)) }
                    val navigation = Path("/home/fs-nav")
                    FileSystem.createDirectory(navigation)
                    FileSystem.createDirectory(navigation.resolve("missing/../made"))
                    FileSystem.createDirectories(navigation.resolve("ignored/../made/deep"))
                    require(FileSystem.statOrNull(navigation.resolve("missing")) == null)
                    require(FileSystem.statOrNull(navigation.resolve("ignored")) == null)
                    val alias = navigation.resolve("./made/../data")
                    alias.writeText("dot navigation")
                    val canonical = navigation.resolve("data")
                    require(FileSystem.readText(canonical) == "dot navigation")
                    require(FileSystem.stat(alias).revision == FileSystem.stat(canonical).revision)
                    val aliasDraft = FileSystem.openWrite(alias)
                    aliasDraft.write(byteArrayOf(65))
                    FileSystem.writeText(canonical, "new revision")
                    expect(FileSystemError.BUSY) { aliasDraft.commit() }
                    aliasDraft.close()
                    require(alias.readText() == "new revision")
                    val snapshot = FileSystem.openDirectory(navigation.resolve("made/.."))
                    require(snapshot.read() == canonical)
                    require(snapshot.read() == navigation.resolve("made"))
                    require(snapshot.read() == null)
                    snapshot.close()
                    require(FileSystem.list(navigation.resolve(".")).size == 2)
                    val destination = navigation.resolve("made/../moved")
                    FileSystem.move(alias, destination)
                    require(FileSystem.statOrNull(canonical) == null)
                    require(FileSystem.readText(destination) == "new revision")
                    expect(FileSystemError.PERMISSION_DENIED) { FileSystem.writeBytes(Path("/home/../bin/forbidden"), byteArrayOf(1)) }
                    expect(FileSystemError.PERMISSION_DENIED) { FileSystem.createDirectories(Path("/home/../bin/forbidden/deep")) }
                    expect(FileSystemError.PERMISSION_DENIED) { FileSystem.move(destination, Path("/home/../bin/moved")) }
                    require(FileSystem.readText(destination) == "new revision")
                    expect(FileSystemError.PERMISSION_DENIED) { FileSystem.readBytes(Path("/home/../../etc/passwd")) }
                    expect(FileSystemError.PERMISSION_DENIED) { FileSystem.writeBytes(Path("/home/../../tmp/outside"), byteArrayOf(1)) }
                    val rawOverLimit = Path("/home/" + String(CharArray(5000) { 'a' }, 0, 5000) + "/../fs-nav/moved")
                    require(rawOverLimit.normalize() == destination.normalize())
                    expect(FileSystemError.INVALID_PATH) { FileSystem.stat(rawOverLimit) }
                    require(FileSystem.deleteIfExists(navigation.resolve("../../home/fs-nav/./moved")))
                    require(!FileSystem.deleteIfExists(destination))
                    FileSystem.delete(navigation.resolve("made/./deep"))
                    FileSystem.delete(navigation.resolve("made/../made"))
                    FileSystem.delete(navigation.resolve("../fs-nav"))
                    val resource = FailingCloseable()
                    val original = IllegalArgumentException("body")
                    try { resource.use { throw original } }
                    catch (failure: IllegalArgumentException) { require(failure === original) }
                    require(resource.closed)
                    val resource2 = FailingCloseable()
                    try { resource2.use { 42 }; error("close must fail") }
                    catch (failure: IllegalStateException) { require(failure.message == "cleanup") }
                    objectInlineChecks()
                    lineChecks()
                    println("filesystem API ok")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact, second.diagnostics.joinToString()).toByteArray())
            val decoded = ArtifactReader.read(artifact)
            val strings = decoded.modules.first().strings
            val filesystem =
                decoded.capabilities.single {
                    strings[it.namespace.value.toInt()].toString() == "compukter" &&
                        strings[it.name.value.toInt()].toString() == "filesystem"
                }
            assertEquals(AbiVersion(2u, 0u), filesystem.abi)
            assertEquals(15u, filesystem.operationCount)
            System.getProperty("compukters.filesystem.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `filesystem text facade lowers through exact trusted signatures`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.filesystem.Path
                        import compukter.filesystem.FileSystem

                        fun main() {
                            val contents = FileSystem.readText(Path("/home/notes.txt"))
                            FileSystem.writeText(Path("/home/copy.txt"), contents)
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `typed compiler facade lowers Path results and rejects removed APIs`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.compiler.CompilationFailureReason
                import compukter.compiler.CompilationResult
                import compukter.compiler.Compiler
                import compukter.concurrent.Tasks
                import compukter.filesystem.FileSystem
                import compukter.filesystem.Path
                import compukter.process.Process
                import compukter.process.ProcessFailureReason
                import compukter.process.ProcessResult

                fun failure(result: CompilationResult): CompilationResult.Failed {
                    if (result is CompilationResult.Failed) return result
                    throw IllegalStateException("expected compilation failure")
                }
                fun success(result: CompilationResult): CompilationResult.Success {
                    if (result is CompilationResult.Success) return result
                    throw IllegalStateException("expected compilation success")
                }
                fun main() {
                    val source = Path("/home/./main.kt")
                    FileSystem.writeText(source, "fun main() { println(42) }")
                    FileSystem.writeText(Path("/home/bad.kt"), "fun main() { missingSymbol() }")
                    val first = Tasks.launch {
                        val result = failure(Compiler.compile(Path("/home/bad.kt"), Path("/home/bad")))
                        require(result.reason == CompilationFailureReason.REJECTED)
                        require(result.diagnostics.contains("missingSymbol"))
                    }
                    val second = Tasks.launch {
                        val result = failure(Compiler.compile(source, Path("/home/../bin/forbidden")))
                        require(result.reason == CompilationFailureReason.REJECTED)
                        require(result.diagnostics == "output is not writable")
                    }
                    first.join()
                    second.join()
                    val compiled = success(Compiler.compile(source, Path("/home/dir/../main")))
                    require(compiled.output == Path("/home/main"))
                    val result = Process.run(Path("/../../home/./dir/../main"))
                    require(result is ProcessResult.Exited && result.code == 0)
                    val overwritten = failure(Compiler.compile(Path("/home/bad.kt"), compiled.output))
                    require(overwritten.diagnostics.contains("missingSymbol"))
                    val preserved = Process.run(compiled.output)
                    require(preserved is ProcessResult.Exited && preserved.code == 0)
                    val same = failure(Compiler.compile(source, Path("/home/dir/../main.kt")))
                    require(same.reason == CompilationFailureReason.REJECTED)
                    val missing = failure(Compiler.compile(Path("/home/missing.kt"), Path("/home/missing")))
                    require(missing.diagnostics == "source is not readable")
                    val absentExec = Process.exec(Path("/home/./absent"))
                    require(absentExec.reason == ProcessFailureReason.NOT_FOUND)
                    require(absentExec.diagnostic.isNotEmpty())
                    FileSystem.writeText(Path("/home/replace.kt"), "import compukter.filesystem.Path\nimport compukter.process.Process\nfun main() { Process.exec(Path(\"/home/main\")); println(\"replacement returned\") }")
                    val launcher = success(Compiler.compile(Path("/home/replace.kt"), Path("/home/replace")))
                    val replaced = Process.run(launcher.output)
                    require(replaced is ProcessResult.Exited && replaced.code == 0)
                    val absent = Process.run(Path("/home/./absent"))
                    require(absent is ProcessResult.Failed && absent.reason == ProcessFailureReason.NOT_FOUND)
                    val units = CharArray(4097)
                    var index = 0
                    while (index < units.size) { units[index] = 'a'; index++ }
                    val longPath = Path("/home/" + String(units, 0, units.size))
                    require(failure(Compiler.compile(longPath, compiled.output)).reason == CompilationFailureReason.INVALID_PATH)
                    val longProcess = Process.run(longPath)
                    require(longProcess is ProcessResult.Failed && longProcess.reason == ProcessFailureReason.INVALID_PATH)
                    require(Process.exec(longPath).reason == ProcessFailureReason.INVALID_PATH)
                    require(Process.exec(compiled.output, arrayOf(String(units, 0, units.size))).reason == ProcessFailureReason.LIMIT_EXCEEDED)
                    val longArgs = Process.run(compiled.output, arrayOf(String(units, 0, units.size)))
                    require(longArgs is ProcessResult.Failed && longArgs.reason == ProcessFailureReason.LIMIT_EXCEEDED)
                    val combined = Path("/home/" + String(units, 0, 2050))
                    require(failure(Compiler.compile(combined, combined)).reason == CompilationFailureReason.LIMIT_EXCEEDED)
                    println("compiler and process Path API ok")
                }
                """.trimIndent()
            val first = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            val decoded = ArtifactReader.read(artifact)
            val strings = decoded.modules.first().strings
            val capability = decoded.capabilities.single { strings[it.name.value.toInt()].toString() == "compiler" }
            assertEquals(AbiVersion(2u, 0u), capability.abi)
            assertEquals(1u, capability.operationCount)
            System.getProperty("compukters.compilation.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
            listOf(
                "import compukter.compiler.Compiler\nfun main() { Compiler.compile(\"/home/a.kt\", \"/home/a\") }",
                "import compukter.compiler.Compiler\nfun main() { Compiler.diagnostics() }",
                "import compukter.compiler.CompilerBindings\nfun main() { CompilerBindings.compile(\"/home/a.kt\", \"/home/a\") }",
            ).forEach { forbidden ->
                val result = adapter.compile(request(forbidden))
                assertNull(result.artifact, forbidden)
                assertTrue(result.hasErrors, forbidden)
            }
        }

    @Test
    fun `typed process v2 facade lowers without public capability masks or suspend calls`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.process.Process
                import compukter.process.ProcessFailureReason
                import compukter.process.ProcessResult

                fun main() {
                    when (val result = Process.run(compukter.filesystem.Path("/bin/tool"), arrayOf("a", ""))) {
                        is ProcessResult.Exited -> if (result.code != 0) Process.exit(result.code)
                        is ProcessResult.Failed -> if (result.reason == ProcessFailureReason.NOT_FOUND) {
                            Process.exit(2)
                        } else if (result.diagnostic != "") {
                            Process.exit(1)
                        }
                    }
                }
                """.trimIndent()

            val first = adapter.compile(request(source))
            val second = adapter.compile(request(source))
            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()

            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            val decoded = ArtifactReader.read(artifact)
            val owners = decoded.modules.flatMap { module -> module.types.map { module to it } }
            listOf("ProcessResult", "ProcessResult.Exited", "ProcessResult.Failed", "ProcessFailureReason").forEach { name ->
                assertEquals(
                    1,
                    owners.count { (module, type) ->
                        module.strings[type.name.value.toInt()].toString() == "compukter.process.$name"
                    },
                    "one nominal owner for $name",
                )
            }
            listOf("Exited" to 1u, "Failed" to 2u).forEach { (name, fields) ->
                val (_, type) =
                    owners.single { (module, type) ->
                        type is NominalType.Class &&
                            module.strings[type.name.value.toInt()].toString() == "compukter.process.ProcessResult.$name"
                    }
                assertEquals(fields, (type as NominalType.Class).fieldCount)
            }
            assertTrue(
                decoded.modules.any { module ->
                    module.fields.any { field -> field.static && module.strings[field.name.value.toInt()].toString() == "NOT_FOUND" }
                },
            )

            listOf(
                "import compukter.process.Process\nfun main() { Process.run(\"/bin/tool\") }",
                "import compukter.process.Process\nfun main() { Process.run(\"/bin/tool\", 1) }",
                "import compukter.process.Process\nfun main() { Process.commandLine() }",
                "import compukter.process.ProcessBindings\nfun main() { ProcessBindings.takeFailureDiagnostic() }",
            ).forEach { forbiddenSource ->
                val forbidden = adapter.compile(request(forbiddenSource))
                assertNull(forbidden.artifact, forbiddenSource)
                assertTrue(forbidden.hasErrors, forbiddenSource)
            }
        }

    @Test
    fun `shell language subset lowers control flow scalars strings and raw terminal calls`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        import compukter.terminal.*

                        fun main() {
                            var line = ""
                            var running = true
                            var index = 0
                            Terminal.write("> ")
                            while (running) {
                                val event = Terminal.readEvent()
                                if (event is TerminalEvent.Text) {
                                    val text = event.text
                                    while (index < text.length) {
                                        val character = text[index]
                                        if (character >= ' ' && character != '\u007f' && line.length < 256) {
                                            val next = text.substring(index, index + 1)
                                            line = line + next
                                            Terminal.write(next)
                                        }
                                        index = index + 1
                                    }
                                } else if (event is TerminalEvent.Key && event.key == TerminalKey.ENTER && event.action == TerminalKeyAction.PRESS) {
                                    Terminal.write("\n")
                                    if (line == "clear") Terminal.clear() else Terminal.write(line)
                                    line = ""
                                } else if (event is TerminalEvent.Key && event.key == TerminalKey.BACKSPACE) {
                                    if (line.length > 0) {
                                        line = line.substring(0, line.length - 1)
                                        Terminal.erasePrevious()
                                    }
                                }
                            }
                        }
                        """.trimIndent(),
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `checked in shell compiles deterministically`() =
        withAdapter { adapter ->
            val source = repositoryFile("system/programs/shell.kt").readText()
            val lexer = repositoryFile("system/programs/shell/Lexer.kt").readText()
            val editor = repositoryFile("system/programs/shell/ShellEditor.kt").readText()
            val sources =
                arrayOf(
                    "system/programs/shell.kt" to source,
                    "system/programs/shell/Completion.kt" to repositoryFile("system/programs/shell/Completion.kt").readText(),
                    "system/programs/shell/Lexer.kt" to lexer,
                    "system/programs/shell/ShellEditor.kt" to editor,
                )
            val first = adapter.compile(request(*sources))
            val second = adapter.compile(request(*sources))

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertOrdinaryEntry(artifact)
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            // Bare VM sessions start with zero entry arguments. The OS passes argv to /bin/shell.
            System.getProperty("compukters.shell.standalone")?.let { output ->
                val entry = "fun main(args: Array<String>)"
                check(entry in source)
                val standalone = source.replace(entry, "fun runShell(args: Array<String>)") + "\nfun main() = runShell(arrayOf<String>())\n"
                val inputs = sources.copyOf()
                inputs[0] = inputs[0].first to standalone
                val result = adapter.compile(request(*inputs))
                val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
            System.getProperty("compukters.shell.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `checked in hello example compiles with standard input and interpolation`() =
        withAdapter { adapter ->
            val greeting = repositoryFile("examples/hello/greeting.kt").readText()
            val main = repositoryFile("examples/hello/main.kt").readText()
            val first = adapter.compile(request("examples/hello/greeting.kt" to greeting, "examples/hello/main.kt" to main))
            val second = adapter.compile(request("examples/hello/greeting.kt" to greeting, "examples/hello/main.kt" to main))
            val bytes = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(second.artifact).toByteArray())
            assertOrdinaryEntry(bytes)
        }

    @Test
    fun `checked in network programs compile deterministically`() =
        withAdapter { adapter ->
            val settings = listOf("NetworkSettings")
            val console = listOf("shell/Completion", "shell/Lexer", "shell/ShellEditor")
            for ((name, helpers) in listOf("netd" to settings, "net" to settings, "remote" to console)) {
                val sources =
                    (listOf(name, "NetworkAddress") + helpers).sorted().map {
                        val path = "system/programs/$it.kt"
                        path to repositoryFile(path).readText()
                    }
                val request = request(*sources.toTypedArray())
                val first = adapter.compile(request)
                val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
                assertContentEquals(artifact, assertNotNull(adapter.compile(request).artifact).toByteArray())
                assertOrdinaryEntry(artifact)
                System.getProperty("compukters.$name.artifact")?.let { output ->
                    Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
                }
            }
        }

    @Test
    fun `checked in boot compiles deterministically with process intrinsic`() =
        withAdapter { adapter ->
            val source = repositoryFile("system/programs/boot.kt").readText()
            val first = adapter.compile(request("system/programs/boot.kt" to source))
            val second = adapter.compile(request("system/programs/boot.kt" to source))

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertOrdinaryEntry(artifact)
            val decoded = ArtifactReader.read(artifact)
            val strings = decoded.modules.first().strings
            val process = decoded.capabilities.single { strings[it.name.value.toInt()].toString() == "process" }
            assertEquals(AbiVersion(4u, 0u), process.abi)
            assertEquals(19u, process.operationCount)
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukters.boot.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    private fun coldLookup(mixed: Boolean): String =
        """
        import compukter.concurrent.Tasks
        import compukter.filesystem.FileSystem
        import compukter.filesystem.Path
        import compukter.io.IOException
        import compukter.network.Messages
        import compukter.network.Network
        import compukter.process.Ipc
        import compukter.process.Process

        fun main() {
            val id = Network.mac(0).toInt()
            FileSystem.createDirectories(Path("/etc"))
            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
            val mixed = $mixed
            val station = if (mixed) 3 else 1
            if (id < station) Messages.setName("twin")
            if (id == station) Messages.setName("station")
            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
            check(daemon > 0)
            while (Ipc.lookup("system.netd") != daemon) {
                check(Process.status(daemon) == -1)
                Tasks.sleepTicks(1)
            }
            if (id <= station) {
                if (mixed && id == 1) check(Messages.open("jobs").receive(175) == null)
                else Tasks.sleepTicks(175)
            } else {
                val delay = 80L - Network.tick
                if (delay > 0L) Tasks.sleepTicks(delay.toInt())
                if (!mixed || id % 2 == 0) {
                    check(Messages.resolveHost("station") == 0x0a000000 + station)
                } else {
                    check(Messages.resolveService("twin/jobs").service == "jobs")
                }
            }
            check(Process.terminate(daemon))
            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
            check(Process.status(daemon) == 0)
        }
        """.trimIndent()

    private fun networkClient(body: String): String =
        """
        import compukter.concurrent.Tasks
        import compukter.filesystem.FileSystem
        import compukter.filesystem.Path
        import compukter.network.*
        import compukter.process.Ipc
        import compukter.process.Process

        fun main() {
            val nic = if (Network.generation(0) == 0L) 2 else 0
            if (nic == 2) Network.tuneRadio(7)
            val id = Network.mac(nic).toInt()
            FileSystem.createDirectories(Path("/etc"))
            FileSystem.writeText(Path("/etc/netd" + nic + ".conf"), "static 10.0.0." + id + "/24")
            Messages.setName("node-" + id)
            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
            check(daemon > 0)
            while (Ipc.lookup("system.netd") != daemon) {
                check(Process.status(daemon) == -1)
                Tasks.sleepTicks(1)
            }
        ${body.trimIndent().prependIndent("            ")}
            check(Process.terminate(daemon))
            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
            check(Process.status(daemon) == 0)
        }
        """.trimIndent()

    private fun fullInbox(large: Boolean): String =
        """
        import compukter.concurrent.Tasks
        import compukter.filesystem.FileSystem
        import compukter.filesystem.Path
        import compukter.io.IOException
        import compukter.network.Messages
        import compukter.network.Network
        import compukter.process.Ipc
        import compukter.process.Process

        fun main() {
            val nic = if (Network.generation(0) == 0L) 2 else 0
            if (nic == 2) Network.tuneRadio(7)
            val id = Network.mac(nic).toInt()
            FileSystem.createDirectories(Path("/etc"))
            FileSystem.writeText(Path("/etc/netd" + nic + ".conf"), "static 10.0.0." + id + "/24")
            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
            check(daemon > 0)
            while (Ipc.lookup("system.netd") != daemon) {
                check(Process.status(daemon) == -1)
                Tasks.sleepTicks(1)
            }

            val large = $large
            val count = if (large) 8 else 32
            val size = if (large) 4050 else 1
            if (id == 1) {
                Tasks.sleepTicks(20)
                for (i in 0 until count) {
                    val data = ByteArray(size)
                    data[0] = i.toByte()
                    Messages.send("door", data)
                }
                try {
                    Messages.send("door", "overflow")
                    error("admission to full inbox")
                } catch (failure: IOException) {
                    check(failure.message == "Message delivery unknown: No receipt")
                }
                val stats = compukter.network.Sockets().stats(nic)
                check(stats.expired == 1L && stats.retries > 0L)
                check(stats.confirmed == count.toLong() && stats.submitted == stats.confirmed + 1L)
                check(stats.cacheHits > 0L && stats.cacheMisses > 0L)
                check(stats.outgoing == 0 && stats.outgoingBytes == 0)
                check(Messages.request("gate", "drain").text() == "done")
                Messages.send("door", "close")
            } else {
                val door = Messages.open("door")
                val gate = Messages.open("gate")
                val drain = gate.receive(900)!!
                val stats = compukter.network.Sockets().stats(nic)
                check(stats.inboxFull > 0L && stats.queuedBytes > 0 && stats.sockets == 2)
                // Keep the receiver's IPC inbox full during a nonblocking
                // RECEIVE on the first binding (door). The first command must
                // remain at the head and the rest must still arrive in order.
                for (i in 0 until 8) check(Ipc.send(Process.pid, byteArrayOf(i.toByte())))
                val poll = ByteArray(25)
                poll[0] = 78
                poll[1] = (1 or (nic shl 4)).toByte()
                poll[2] = 3
                poll[10] = 1
                check(Ipc.send(daemon, poll))
                Tasks.sleepTicks(5)
                for (i in 0 until 8) check(Ipc.receive(false)!!.payload()[0].toInt() == i)
                val blocked = compukter.network.Sockets().stats(nic)
                check(blocked.blockedReads == 1L && blocked.queuedBytes == stats.queuedBytes)
                for (i in 0 until count) {
                    val data = door.receive(10)!!.bytes
                    check(data.size == size && data[0].toInt() == i)
                }
                drain.reply("done")
                check(door.receive(220)!!.text() == "close")
                gate.close()
                door.close()
            }
            check(Process.terminate(daemon))
            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
            check(Process.status(daemon) == 0)
        }
        """.trimIndent()

    private fun batchCommands(mixed: Boolean): String =
        """
        import compukter.concurrent.Tasks
        import compukter.filesystem.FileSystem
        import compukter.filesystem.Path
        import compukter.network.*
        import compukter.process.Ipc
        import compukter.process.Process

        fun main() {
            val nic = if (Network.generation(0) == 0L) 2 else 0
            if (nic == 2) Network.tuneRadio(7)
            val id = Network.mac(nic).toInt()
            if ($mixed && id == 4) {
                // A second computer with the same hostname but no service.
                // A hostname alone cannot satisfy the qualified lookup.
                val stack = IpStack(nic)
                stack.configure(0x0a000004, 24, 0, 0)
                val control = stack.bind(5353)
                // The first entry addresses node-2. A broken final entry
                // must invalidate the entire query before any reply is sent.
                Tasks.sleepTicks(40)
                val probe = byteArrayOf(
                    67, 77, 1, 21, 0, 0, 0, 2, 4, 106, 111, 98, 115, // jobs
                    0, 0, 0, 71, 6, 110, 111, 100, 101, 45, 50, // node-2
                    0, 0, 0, 72, 1, 33 // invalid hostname
                )
                control.send(-1, 5353, probe)
                control.send(-1, 5353, probe.copyOf(29))
                probe[29] = 97
                control.send(-1, 5353, probe.copyOf(31))
                probe[7] = 9
                control.send(-1, 5353, probe)
                probe[7] = 2
                probe[16] = 73
                control.send(-1, 5353, probe)
                var verified = false
                var missing = 0
                var duplicate = 0
                var packedDuplicate = false
                var late = 0
                var lastId = -1
                while (true) {
                    val packet = control.receive(180) ?: break
                    val data = packet.payload
                    if (data.size <= 8) continue
                    val op = data[3].toInt()
                    if (nic == 2 && op == 10 && data.size == 17 && data[8].toInt() == 108) {
                        // The service opens just after the second answer.
                        // The final probe must keep the original transaction.
                        if (late == 0) lastId = data[7].toInt()
                        check(data[7].toInt() == lastId)
                        late++
                        val found = ByteArray(if (late <= 2) 13 else 24)
                        data.copyInto(found, 0, 0, 8)
                        found[3] = 11
                        found[8] = 4
                        data.copyInto(found, 9, 8, 12)
                        if (late > 2) {
                            found[13] = 4
                            data.copyInto(found, 14, 13, 17)
                            found[18] = 35
                            found[19] = 40
                            found[23] = 1
                        }
                        control.send(-1, 5353, found)
                        if (late == 2) {
                            val changed = data.copyOf(8)
                            changed[3] = 7
                            control.send(-1, 5353, changed)
                        }
                        continue
                    }
                    if (op == 11) {
                        check(data[7].toInt() == 73 && !verified)
                        check(data.size == 26 && data[8].toInt() == 6 && data[15].toInt() == 4)
                        check(data[9].toInt() == 110 && data[16].toInt() == 106)
                        verified = true
                        continue
                    }
                    var transaction = -1
                    var name = -1
                    if (op == 21) {
                        // Entries can start on different ticks and become due
                        // separately in the second round.
                        val count = data[7].toInt()
                        check(count in 2..3 && data[8].toInt() == 4)
                        var pos = 13
                        for (i in 0 until count) {
                            val size = data[pos + 4].toInt()
                            if (size == 7) missing++ // missing
                            if (size == 9) { // duplicate
                                transaction = pos
                                name = pos + 5
                            }
                            pos += 5 + size
                        }
                        check(pos == data.size)
                        if (transaction < 0) continue
                        packedDuplicate = true
                    } else if (op == 10) {
                        if (data.size == 20 && data[8].toInt() == 109) missing++ // missing/jobs
                        if (data.size != 22 || data[8].toInt() != 100) continue // duplicate/jobs
                        transaction = 4
                        name = 8
                    } else continue
                    if (duplicate == 0) check(missing < 2)
                    duplicate++
                    if (duplicate == 1) {
                        val found = ByteArray(18)
                        data.copyInto(found, 0, 0, 3)
                        found[3] = 11
                        data.copyInto(found, 4, transaction, transaction + 4)
                        found[8] = 9
                        data.copyInto(found, 9, name, name + 9)
                        control.send(-1, 5353, found)
                    }
                }
                check(verified)
                check(packedDuplicate)
                check(missing == 2)
                check(duplicate == 1)
                if (nic == 2) check(late == 3)
                return
            }
            FileSystem.createDirectories(Path("/etc"))
            FileSystem.writeText(Path("/etc/netd" + nic + ".conf"), "static 10.0.0." + id + "/24")
            Messages.setName(if ($mixed && id >= 3) "duplicate" else "node-" + id)
            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
            check(daemon > 0)
            while (Ipc.lookup("system.netd") != daemon) {
                check(Process.status(daemon) == -1)
                Tasks.sleepTicks(1)
            }
            if (id == 1) {
                Tasks.sleepTicks(80)
                if ($mixed) {
                    // A malformed named request and an obsolete link generation must
                    // both be rejected before the daemon can start discovery.
                    val invalid = ByteArray(34)
                    invalid[0] = 78
                    invalid[1] = (1 or (nic shl 4)).toByte()
                    invalid[2] = 14
                    invalid[10] = 2
                    invalid[12] = 5
                    invalid[33] = 97
                    check(Ipc.send(daemon, invalid))
                    check(Network.awaitMessage(16, daemon) >= 0)
                    val rejected = Ipc.receive(false)!!
                    check(rejected.sender == daemon && rejected.payload()[2].toInt() == 6)
                    check(rejected.payload()[10].toInt() == 0 && rejected.text().endsWith("Invalid message"))
                    invalid[10] = 1
                    invalid[9] = 1 // Only one byte left for both names.
                    check(Ipc.send(daemon, invalid))
                    check(Network.awaitMessage(16, daemon) >= 0)
                    check(Ipc.receive(false)!!.text().endsWith("Invalid message"))
                    invalid[9] = 0
                    invalid[25] = 1
                    check(Ipc.send(daemon, invalid))
                    check(Network.awaitMessage(16, daemon) >= 0)
                    val stale = Ipc.receive(false)!!
                    check(stale.sender == daemon && stale.payload()[2].toInt() == 6)
                    check(stale.payload()[10].toInt() == 0 && stale.text().endsWith("Link changed"))
                    val sockets = Sockets()
                    val client = MessageClient(sockets, nic)
                    check(client.sendAll(emptyList()).size == 0)
                    check(Ipc.sendText(Process.pid, "unrelated"))
                    val data = byteArrayOf(42)
                    val commands = ArrayList<LanCommand>()
                    commands.add(LanCommand.bytes("node-2/jobs", data))
                    commands.add(LanCommand.text("node-2/jobs", "second"))
                    // The duplicate is outside the active window. Both transports
                    // must probe it before the current lookups finish.
                    val duplicate = 8
                    for (i in 2 until duplicate) commands.add(LanCommand.text("missing/jobs", "never"))
                    commands.add(LanCommand.text("duplicate/jobs", "selected"))
                    commands.add(LanCommand.text("bad/name/jobs", "never"))
                    commands.add(LanCommand.bytes("node-2/jobs", ByteArray(4051)))
                    data[0] = 0
                    val results = client.sendAll(commands)
                    check(results.size == duplicate + 3)
                    check(results[0].isSuccess && results[1].isSuccess)
                    for (i in 2 until duplicate) check(results[i].exceptionOrNull()?.message == "Computer not found")
                    check(results[duplicate].isSuccess)
                    check(results[duplicate + 1].isFailure && results[duplicate + 2].isFailure)
                    check(sockets.receiveMessage(false)!!.text() == "unrelated")
                    // With an 11-byte name, 4048 bytes fill a 4092-byte IPC
                    // request exactly. Only the larger command needs a second pass.
                    val exact = ByteArray(4048)
                    exact[4047] = 42
                    val large = ByteArray(4050)
                    large[4049] = 43
                    val boundary = client.sendAll(listOf(
                        LanCommand.bytes("node-2/jobs", exact),
                        LanCommand.bytes("node-2/jobs", large)
                    ))
                    check(boundary.size == 2 && boundary[0].isSuccess && boundary[1].isSuccess)
                    client.send("node-2/jobs", "after")
                    if (nic == 2) {
                        // Issue RESOLVE alone to inspect the binding without
                        // sending a command to the raw probe responder.
                        val lookup = ByteArray(34)
                        lookup[0] = 78
                        lookup[1] = (1 or (nic shl 4)).toByte()
                        lookup[2] = 11
                        lookup[6] = 75
                        val key = "late/jobs"
                        for (i in 0 until key.length) lookup[25 + i] = key[i].code.toByte()
                        check(Ipc.send(daemon, lookup))
                        check(Network.awaitMessage(96, daemon) >= 0)
                        val answer = Ipc.receive(false)!!
                        check(answer.sender == daemon && answer.payload()[2].toInt() == 11)
                        val record = answer.payload()
                        check(record.size == 41 && record[25].toInt() == 4 && record[30].toInt() == 4)
                        check(record[35].toInt() == 35 && record[36].toInt() == 40 && record[40].toInt() == 1)
                    }
                } else {
                    val commands = ArrayList<LanCommand>()
                    for (miner in 2..129) {
                        val target = "node-" + miner + "/jobs"
                        if (miner <= 9) {
                            val data = ByteArray(4050)
                            data[4049] = miner.toByte()
                            commands.add(LanCommand.bytes(target, data))
                        } else commands.add(LanCommand.text(target, "section-" + miner))
                    }
                    val results = Messages.sendAll(commands)
                    check(results.size == 128)
                    for (result in results) result.getOrThrow()
                }
            } else {
                val jobs = Messages.open("jobs")
                if ($mixed) {
                    if (id == 2) {
                        val first = jobs.receive(300)!!
                        val second = jobs.receive(300)!!
                        val text = if (first.isText) first else second
                        val binary = if (first.isText) second else first
                        check(text.text() == "second" && !binary.isText && binary.bytes.size == 1 && binary.bytes[0].toInt() == 42)
                        val a = jobs.receive(300)!!.bytes
                        val b = jobs.receive(300)!!.bytes
                        val exact = if (a.size == 4048) a else b
                        val large = if (a.size == 4050) a else b
                        check(exact.size == 4048 && exact[4047].toInt() == 42)
                        check(large.size == 4050 && large[4049].toInt() == 43)
                        check(jobs.receive(300)!!.text() == "after")
                    } else check(jobs.receive(300)!!.text() == "selected")
                    check(jobs.receive(250) == null)
                } else {
                    val job = jobs.receive(1300)!!
                    if (id <= 9) check(!job.isText && job.bytes.size == 4050 && job.bytes[4049].toInt() == id)
                    else check(job.text() == "section-" + id)
                    check(jobs.receive(10) == null)
                }
                jobs.close()
            }
            check(Process.terminate(daemon))
            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
            check(Process.status(daemon) == 0)
            if ($mixed && id == 1) {
                val offline = Messages.sendAll(listOf(LanCommand.text("node-2/jobs", "never")))
                check(offline[0].exceptionOrNull()?.message == "Network service unavailable")
            }
        }
        """.trimIndent()

    private fun jobRequests(
        miners: Int,
        burst: Boolean,
        hold: Boolean = false,
        retry: Boolean = true,
    ): String =
        """
        import compukter.concurrent.Tasks
        import compukter.filesystem.FileSystem
        import compukter.filesystem.Path
        import compukter.io.IOException
        import compukter.network.Messages
        import compukter.network.Network
        import compukter.process.Ipc
        import compukter.process.Process

        fun waitForSlot(tick: Long) {
            val left = tick - Network.tick
            if (left > 0L) Tasks.sleepTicks(left.toInt())
        }

        fun requestJob(id: Int) {
            val reply = Messages.request("station/jobs", "ready-" + id)
            check(reply.source == 0x0a000001 && reply.text() == "section-" + id)
        }

        fun main() {
            val miners = $miners
            val burst = $burst
            val hold = $hold
            val retry = $retry
            val id = Network.mac(0).toInt()
            FileSystem.createDirectories(Path("/etc"))
            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
            if (id == 1) Messages.setName("station")
            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
            check(daemon > 0)
            while (Ipc.lookup("system.netd") != daemon) {
                check(Process.status(daemon) == -1)
                Tasks.sleepTicks(1)
            }
            val first = if (burst) 288L else 80L
            if (id == 1) {
                val jobs = Messages.open("jobs")
                val assigned = ByteArray(miners + 2)
                var count = 0
                val end = if (hold) 350L else first + ((miners - 1) / 4) * 48L + 150L
                while (true) {
                    val left = end - Network.tick
                    if (left <= 0L) break
                    val request = jobs.receive(if (hold && count >= 4) 20 else left.toInt()) ?: break
                    if (burst && count == 0) check(Network.tick < first)
                    val miner = request.source - 0x0a000000
                    check(request.isRequest && miner in 2..(miners + 1))
                    check(request.text() == "ready-" + miner)
                    // A retry is a new operation. Reuse the assignment even if the first reply expired.
                    if (assigned[miner].toInt() == 0) {
                        assigned[miner] = miner.toByte()
                        count++
                    } else check(burst && !hold && Network.tick >= first)
                    // Hold the handler after four short replies. The remaining requests
                    // can use space released by the short replies while the handler sleeps.
                    if (hold && count == 33) break
                    if (hold && count > 4) continue
                    try {
                        request.reply("section-" + (assigned[miner].toInt() and 255))
                    } catch (failure: IOException) {
                        if (!burst || hold || failure.message != "Expired request") throw failure
                    }
                    if (!retry && count == miners) break
                    if (hold && count == 4) Tasks.sleepTicks(300)
                }
                if (hold && count < 33) error("Only " + count + " requests admitted")
                if (!hold) check(count == miners)
                jobs.close()
            } else {
                var done = false
                if (burst) {
                    waitForSlot(if (hold) 80L + (id - 2) * 2L else 80L)
                    try {
                        requestJob(id)
                        done = true
                    } catch (failure: IOException) {
                        if (!retry) throw failure
                        // This handler is idempotent for a given miner.
                    }
                }
                if (!done && !hold) {
                    val start = first + ((id - 2) / 4) * 48L
                    waitForSlot(start)
                    requestJob(id)
                }
            }
            check(Process.terminate(daemon))
            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
            check(Process.status(daemon) == 0)
        }
        """.trimIndent()

    @Test
    fun `service and virtual device client run as independent processes`() =
        withAdapter { adapter ->
            val programs =
                mapOf(
                    "netd-replies" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.io.IOException
                        import compukter.network.MessageClient
                        import compukter.network.Messages
                        import compukter.network.Network
                        import compukter.network.Sockets
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                Tasks.sleepTicks(20)
                                val result = Messages.request("door", "open")
                                check(result.text() == "signal set" && !result.isRequest)
                                try {
                                    result.reply("wrong")
                                    error("reply to answer")
                                } catch (failure: IOException) {
                                    check(failure.message == "Not a request")
                                }
                                val client = MessageClient(Sockets(), 0)
                                val data = ByteArray(4050)
                                data[4049] = 45
                                val response = client.request("echo", data)
                                check(!response.isText && response.bytes.size == 4050 && response.bytes[4049].toInt() == 46)
                                client.send("echo", "ordinary")
                                val start = Network.tick
                                try {
                                    client.request("echo", "silent")
                                    error("queue receipt completed a request")
                                } catch (failure: IOException) {
                                    check(Network.tick - start >= 128L)
                                    check(failure.message == "Request outcome unknown: Admitted but no application reply")
                                }
                            } else {
                                val door = Messages.open("door")
                                val echo = Messages.open("echo")
                                val open = door.receive(140)!!
                                check(open.isRequest && open.text() == "open")
                                // Same sender, service, tick and payload, different operation.
                                // Leave the second unanswered so only the first can replay its reply.
                                val other = door.receive(40)!!
                                check(other.isRequest && other.text() == "open")
                                open.reply("signal set")
                                try {
                                    open.reply("other")
                                    error("second reply")
                                } catch (failure: IOException) {
                                    check(failure.message == "Already replied")
                                }
                                door.close()
                                val binary = echo.receive(180)!!
                                check(binary.isRequest && !binary.isText && binary.bytes[4049].toInt() == 45)
                                binary.bytes[4049] = 46
                                binary.reply(binary.bytes)
                                val ordinary = echo.receive(90)!!
                                check(!ordinary.isRequest && ordinary.text() == "ordinary")
                                try {
                                    ordinary.reply("wrong")
                                    error("reply to send")
                                } catch (failure: IOException) {
                                    check(failure.message == "Not a request")
                                }
                                val silent = echo.receive(90)!!
                                check(silent.isRequest && silent.text() == "silent")
                                check(echo.receive(135) == null)
                                try {
                                    silent.reply("late")
                                    error("expired reply")
                                } catch (failure: IOException) {
                                    check(failure.message == "Expired request")
                                }
                                echo.close()
                            }
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-reply-relay" to
                        """
                        import compukter.network.Network
                        import compukter.network.NetworkEvents

                        fun main() {
                            val events = NetworkEvents()
                            events.watch(0)
                            events.watch(1)
                            var requests = 0
                            var replies = 0
                            var probe = false
                            var dropReceipt = false
                            val end = Network.tick + 340
                            while (Network.tick < end) {
                                val ready = events.awaitUntil(end)
                                for (nic in 0..1) {
                                    if (!ready.readable(nic)) continue
                                    val frame = Network.read(nic, 0)
                                    if (frame.size <= 10) continue
                                    val ip = ByteArray(frame.size - 10)
                                    frame.copyInto(ip, 0, 10, frame.size)
                                    if (ip.size >= 36 && (ip[9].toInt() and 255) == 253) {
                                        val kind = ip[23].toInt()
                                        if (nic == 0 && kind == 15) {
                                            requests++
                                            if (requests == 1) {
                                                Network.flood(1, ip)
                                                // Keep the low sequence byte identical to exercise a bucket collision.
                                                ip[30] = (ip[30].toInt() xor 1).toByte()
                                            }
                                        }
                                        if (nic == 0 && kind == 16) dropReceipt = true
                                        if (nic == 1 && kind == 12 && dropReceipt) {
                                            dropReceipt = false
                                            continue
                                        }
                                        if (nic == 0 && kind == 13 && requests == 1) probe = true
                                        if (nic == 1 && kind == 17) {
                                            replies++
                                            // Drop the first answer. Then offer an unrelated reply before the real one.
                                            if (replies == 1) continue
                                            if (replies == 2) {
                                                check(probe)
                                                ip[31] = (ip[31].toInt() xor 1).toByte()
                                                ip[36] = 0
                                            }
                                        }
                                    }
                                    Network.flood(1 - nic, ip)
                                }
                            }
                            check(requests == 2 && replies >= 3)
                        }
                        """.trimIndent(),
                    "netd-lookup" to coldLookup(false),
                    "netd-mixed" to coldLookup(true),
                    "netd-hold" to jobRequests(48, burst = true, hold = true),
                    "netd-wave" to jobRequests(16, burst = true, retry = false),
                    "netd-burst" to jobRequests(128, true),
                    "netd-paced" to jobRequests(128, false),
                    "netd-abandon" to
                        """
                        import compukter.network.*

                        fun main() {
                            val batch = ArrayList<LanCommand>()
                            for (i in 0 until 7) batch.add(LanCommand.bytes("slow", ByteArray(4050)))
                            batch.add(LanCommand.text("signal", "pending"))
                            Messages.sendAll(batch)
                            error("The parent should stop this sender while the inbox is full")
                        }
                        """.trimIndent(),
                    "netd-reclaim" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.network.*
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                val control = Messages.open("control")
                                Tasks.sleepTicks(40)
                                // Fill the inbox and warm the same route for both senders.
                                for (i in 0 until 8) Messages.send("slow", ByteArray(4050))
                                val child = Process.spawn(Path("/bin/abandon"))
                                check(child > 0)
                                check(control.receive(150)!!.text() == "stop")
                                check(Process.kill(child))
                                while (Process.status(child) == -1) Tasks.sleepTicks(1)
                                Messages.send("signal", "stopped")
                                // Seven abandoned packets plus eight new ones exceed 49152 bytes.
                                val batch = ArrayList<LanCommand>()
                                for (i in 0 until 8) batch.add(LanCommand.bytes("slow", ByteArray(4049)))
                                for (result in Messages.sendAll(batch)) result.getOrThrow()
                                Messages.send("signal", "done")
                                control.close()
                            } else {
                                val slow = Messages.open("slow")
                                val signal = Messages.open("signal")
                                check(signal.receive(300)!!.text() == "pending")
                                Messages.send("control", "stop")
                                check(signal.receive(100)!!.text() == "stopped")
                                Tasks.sleepTicks(10)
                                for (i in 0 until 8) check(slow.receive(100)!!.bytes.size == 4050)
                                for (i in 0 until 8) check(slow.receive(100)!!.bytes.size == 4049)
                                check(signal.receive(100)!!.text() == "done")
                                check(slow.receive(30) == null)
                                signal.close()
                                slow.close()
                            }
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-sliding" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.network.*
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                Tasks.sleepTicks(40)
                                for (i in 0 until 32) Messages.send("slow", "fill")
                                Messages.send("fast-service", "ready")
                                val commands = ArrayList<LanCommand>()
                                commands.add(LanCommand.text("slow", "last"))
                                for (i in 0 until 7) commands.add(LanCommand.text("fast-service", "next"))
                                commands.add(LanCommand.bytes("fast-service", ByteArray(4050)))
                                commands.add(LanCommand.text("bad/name/jobs", "never"))
                                commands.add(LanCommand.text("fast-service", "next"))
                                val results = Messages.sendAll(commands)
                                check(results.size == 11)
                                for (i in 0 until 11) {
                                    if (i == 9) check(results[i].isFailure) else results[i].getOrThrow()
                                }
                                // The slow queue is full again. Only its entry should expire.
                                val blocked = Messages.sendAll(listOf(
                                    LanCommand.text("slow", "never"),
                                    LanCommand.text("fast-service", "ok")
                                ))
                                check(blocked[0].exceptionOrNull()?.message == "Message delivery unknown: No receipt")
                                blocked[1].getOrThrow()
                                Messages.send("fast-service", "done")
                            } else {
                                val slow = Messages.open("slow")
                                val fast = Messages.open("fast-service")
                                check(fast.receive(450)!!.text() == "ready")
                                // The first command cannot finish until the ninth arrives.
                                var large = 0
                                for (i in 0 until 9) {
                                    val next = fast.receive(100)!!
                                    if (next.isText) check(next.text() == "next") else {
                                        check(next.bytes.size == 4050)
                                        large++
                                    }
                                }
                                check(large == 1)
                                check(slow.receive(100)!!.text() == "fill")
                                check(fast.receive(100)!!.text() == "ok")
                                check(fast.receive(220)!!.text() == "done")
                                for (i in 0 until 31) check(slow.receive(100)!!.text() == "fill")
                                check(slow.receive(100)!!.text() == "last")
                                check(slow.receive(10) == null && fast.receive(10) == null)
                                fast.close()
                                slow.close()
                            }
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-batch" to batchCommands(false),
                    "netd-batch-errors" to batchCommands(true),
                    "netd-dispatch" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.network.Messages
                        import compukter.network.Network
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            Messages.setName(if (id == 1) "station" else "miner-" + id)
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                Tasks.sleepTicks(70)
                                for (miner in 2..33) {
                                    val target = "miner-" + miner + "/jobs"
                                    Messages.send(target, "section-" + miner)
                                    val status = Messages.request(target, "status")
                                    check(status.source == 0x0a000000 + miner)
                                    check(!status.isRequest && status.text() == "section-" + miner)
                                }
                            } else {
                                val jobs = Messages.open("jobs")
                                val task = jobs.receive(2100)!!
                                check(!task.isRequest && task.text() == "section-" + id)
                                val query = jobs.receive(160)!!
                                check(query.isRequest && query.text() == "status")
                                query.reply(task.text())
                                check(jobs.receive(10) == null)
                                jobs.close()
                            }
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-checkpoint" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.io.IOException
                        import compukter.network.Messages
                        import compukter.network.Network
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val mac = Network.mac(0).toInt()
                            val mode = mac % 10
                            FileSystem.createDirectories(Path("/etc"))
                            val ip = if (mac < 10) 1 else 2
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + ip + "/24")
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (mac < 10) {
                                Tasks.sleepTicks(20)
                                val start = Network.tick
                                if (mode == 7) {
                                    check(Messages.request("door", "open").text() == "signal set")
                                    check(Network.tick >= 90L)
                                } else try {
                                    Messages.send("door", "open")
                                    check(mode <= 2 && Network.tick >= 90L)
                                } catch (failure: IOException) {
                                    if (mode < 3) error(failure.message ?: "Missing receipt")
                                    check(failure.message!!.startsWith("Message delivery unknown"))
                                    if (mode != 5) check(Network.tick - start >= 128L)
                                }
                            } else {
                                val door = Messages.open("door")
                                if (mode == 1 || mode == 3 || mode == 5 || mode == 7) {
                                    val message = door.receive(75)!!
                                    check(message.text() == "open")
                                    if (mode == 7) message.reply("signal set")
                                    door.close()
                                    // The old receipt must work even after the one-shot channel closes.
                                    if (mode != 5) check(Messages.open("door").receive(240) == null)
                                } else if (mode == 2) {
                                    check(door.receive(190)!!.text() == "open")
                                    check(door.receive(80) == null)
                                } else if (mode == 4) {
                                    Tasks.sleepTicks(68)
                                    door.close()
                                    check(Messages.open("door").receive(190) == null)
                                } else check(door.receive(190) == null)
                            }
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-checkpoint-relay" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.io.IOException
                        import compukter.network.Network

                        fun main() {
                            val mode = Network.mac(0).toInt() - 20
                            var probe = false
                            var first = false
                            var receipt = false
                            var answer = false
                            while (Network.tick < 250L) {
                                for (nic in 0..1) {
                                    if (Network.generation(nic) == 0L) continue
                                    val frame = Network.read(nic, 0)
                                    if (frame.size <= 10) continue
                                    val ip = ByteArray(frame.size - 10)
                                    frame.copyInto(ip, 0, 10, frame.size)
                                    if (ip.size >= 36 && (ip[9].toInt() and 255) == 253) {
                                        val kind = ip[23].toInt()
                                        if (nic == 0 && kind == 13) {
                                            check(mode != 3 && Network.tick >= 90L)
                                            probe = true
                                        } else if (nic == 0) {
                                            check(kind == (if (mode == 7) 15 else 5) && mode != 6)
                                            if (Network.tick >= 90L) check(probe && mode == 2)
                                            first = true
                                            if (!probe && (mode == 2 || mode == 4)) continue
                                        } else if (kind == 17 && mode == 7 && !probe) {
                                            answer = true
                                            continue
                                        } else if (kind == 12) {
                                            receipt = true
                                            if (!probe) continue
                                        }
                                    }
                                    try {
                                        if (Network.generation(1 - nic) != 0L) Network.flood(1 - nic, ip)
                                    } catch (failure: IOException) {
                                        // Detaching the sender can interrupt a pending relay write.
                                        if (failure.message != "Detached frame port") throw failure
                                    }
                                }
                                if (mode == 5 && receipt) return
                                Tasks.sleepTicks(1)
                            }
                            if (mode != 6) check(first)
                            if (mode == 7) check(answer && probe)
                            if (mode == 1 || mode == 2 || mode == 4) check(probe)
                            if (mode == 1 || mode == 2 || mode == 3 || mode == 5) check(receipt)
                        }
                        """.trimIndent(),
                    "netd-relay" to
                        """
                        import compukter.network.Network
                        import compukter.network.NetworkEvents

                        fun main() {
                            val events = NetworkEvents()
                            events.watch(0)
                            events.watch(1)
                            var data = 0
                            var acks = 0
                            var replay = ByteArray(0)
                            val end = Network.tick + 330
                            while (Network.tick < end) {
                                val ready = events.awaitUntil(end)
                                for (nic in 0..1) {
                                    if (!ready.readable(nic)) continue
                                    val frame = Network.read(nic, 0)
                                    if (frame.size <= 10) continue
                                    val ip = ByteArray(frame.size - 10)
                                    frame.copyInto(ip, 0, 10, frame.size)
                                    if (ip.size >= 36 && (ip[9].toInt() and 255) == 253) {
                                        if (nic == 0) {
                                            data++
                                            if (data == 1) continue
                                            replay = ip
                                        } else {
                                            check(ip[23].toInt() == 12)
                                            acks++
                                            // Drop the first receipt and all receipts for the next command.
                                            if (acks == 3) {
                                                // A receipt for a different operation must not satisfy this send.
                                                ip[31] = (ip[31].toInt() xor 1).toByte()
                                            } else if (acks != 2) continue
                                        }
                                    }
                                    Network.flood(1 - nic, ip)
                                }
                            }
                            check(data >= 5 && acks >= 4)
                            // The last DATA has now expired even if its receipt was reclaimed.
                            replay[31] = (replay[31].toInt() xor 1).toByte()
                            Network.flood(1, replay)
                        }
                        """.trimIndent(),
                    "netd-reliable" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.io.IOException
                        import compukter.network.Messages
                        import compukter.network.Network
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                Tasks.sleepTicks(20)
                                Messages.send("door", "open")
                                val start = Network.tick
                                try {
                                    Messages.send("gate", "close")
                                    error("all receipts were dropped")
                                } catch (failure: IOException) {
                                    check(failure.message == "Message delivery unknown: No receipt")
                                    check(Network.tick - start in 128L..155L)
                                }
                            } else {
                                val door = Messages.open("door")
                                val gate = Messages.open("gate")
                                check(door.receive(150)!!.text() == "open")
                                door.close()
                                val replacement = Messages.open("door")
                                check(gate.receive(150)!!.text() == "close")
                                check(gate.receive(270) == null)
                                check(replacement.receive(0) == null)
                            }
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-contact" to
                        networkClient(
                            """
                            if (id == 1) {
                                while (Network.tick < 90L) Tasks.sleepTicks(1)
                                val base = Messages.resolveService("node-2/landing-yard")
                                check(Messages.request(base, "warm").text() == "warm")
                                while (Network.tick < 190L) Tasks.sleepTicks(1)
                                // Even a confirmed cached binding cannot prove current contact.
                                check(!Messages.awaitContact(base, 30))
                                while (Network.tick < 280L) Tasks.sleepTicks(1)
                                check(!Messages.awaitContact(base, 24))
                                val missed = Network.tick
                                check(runCatching { Messages.send(base, "wrong") }.isFailure)
                                // Re-probe the pinned MAC before committing to a full delivery timeout.
                                check(Network.tick - missed < 64L)
                                check(Messages.awaitContact(base, timeout = 400, interval = 3))
                                check(Messages.request(base, "flyby").text() == "back")
                                while (Network.tick < 810L) Tasks.sleepTicks(1)
                                val bytes = ByteArray(4050)
                                bytes[4049] = 37
                                check(Messages.request(base, bytes).bytes[0].toInt() == 37)
                            } else if (id == 2) {
                                val first = Messages.open("landing-yard")
                                val warm = first.receive(170)!!
                                warm.reply(warm.text())
                                while (Network.tick < 250L) Tasks.sleepTicks(1)
                                first.close()
                                Messages.setName("moved")
                                val next = Messages.open("landing-yard")
                                val request = next.receive(420)!!
                                check(request.text() == "flyby")
                                request.reply("back")
                                val binary = next.receive(420)!!
                                binary.reply(byteArrayOf(binary.bytes[4049]))
                                Tasks.sleepTicks(24)
                                next.close()
                            } else {
                                while (Network.tick < 235L) Tasks.sleepTicks(1)
                                Messages.setName("node-2")
                                val decoy = Messages.open("landing-yard")
                                check(decoy.receive(640) == null)
                                decoy.close()
                            }
                            """,
                        ),
                    "netd-radio-scan" to
                        networkClient(
                            """
                            if (id == 1) {
                                while (Network.tick < 80L) Tasks.sleepTicks(1)
                                val client = MessageClient(Sockets(), 2)
                                for (invalid in listOf(0, 65536)) {
                                    try {
                                        client.discover(invalid)
                                        error("invalid scan window")
                                    } catch (expected: IllegalArgumentException) {
                                        // Invalid windows must not send a query.
                                    }
                                }
                                client.discover(1)
                                // A short snapshot cannot satisfy a longer request.
                                val start = Network.tick
                                val peers = client.discover(24)
                                check(Network.tick - start in 24L..31L)
                                check(peers.size == 2 && peers[0] != peers[1])
                                for (peer in peers) check(peer.info().name == "twin")
                                val cached = Network.tick
                                check(client.discover().size == 2)
                                check(Network.tick - cached < 20L)
                            } else {
                                Messages.setName("twin")
                                Tasks.sleepTicks(160)
                            }
                            """,
                        ),
                    "netd-peers" to
                        networkClient(
                            """
                            val client = MessageClient(Sockets(), nic)
                            if (id == 1) {
                                val yard = client.open("yard")
                                val ping = client.open("ping")
                                val join = yard.receive(200)!!
                                check(join.text() == "JOIN")
                                val jobs = join.sourceService!!
                                check(jobs.peer == join.sender && jobs.name == "jobs")
                                val restored = client.decodeService(jobs.encode())
                                val batch = listOf(jobs.command("CUT"), restored.command(byteArrayOf(42)))
                                for (result in client.sendAll(batch)) result.getOrThrow()
                                val request = ping.receive(120)!!
                                check(request.sender == join.sender && request.sourceService == null)
                                request.reply("ok")
                                check(yard.receive(100)!!.text() == "changed")
                                check(runCatching { yard.send(jobs, "stale") }.isFailure)
                                check(client.sendAll(listOf(jobs.command("stale")))[0].isFailure)
                                check(join.sender.info(refresh = true).name == "renamed")
                                join.sender.service("jobs").send("fresh")
                                Tasks.sleepTicks(10)
                                ping.close()
                                yard.close()
                            } else {
                                val jobs = client.open("jobs")
                                while (Network.tick < 80L) Tasks.sleepTicks(1)
                                val base = client.resolve("node-1")
                                val info = base.info()
                                check(info.address == 0x0a000001 && info.name == "node-1")
                                check("yard" in info.services && "ping" in info.services)
                                val seen = HashMap<Peer, Int>()
                                seen[base] = 1
                                jobs.send(base.service("yard"), "JOIN")
                                val first = jobs.receive(120)!!
                                val next = jobs.receive(120)!!
                                check(seen[first.sender] == 1 && next.sender == base)
                                check(first.sourceService == null && next.sourceService == null)
                                check((if (first.isText) first else next).text() == "CUT")
                                check((if (first.isText) next else first).bytes[0].toInt() == 42)
                                val reply = base.service("ping").request("hello")
                                check(reply.sender == base && reply.text() == "ok")
                                jobs.close()
                                Messages.setName("renamed")
                                val replacement = client.open("jobs")
                                base.send("yard", "changed")
                                check(replacement.receive(640)!!.text() == "fresh")
                                Tasks.sleepTicks(10)
                                replacement.close()
                            }
                            """,
                        ),
                    "netd-radio-first" to
                        networkClient(
                            """
                            if (id == 1) {
                                val echo = Messages.open("echo")
                                repeat(2) {
                                    val request = echo.receive(180)!!
                                    request.reply(request.text())
                                }
                                Tasks.sleepTicks(20)
                                echo.close()
                            } else {
                                val client = MessageClient(Sockets(), 2)
                                for (start in listOf(100L, 150L)) {
                                    while (Network.tick < start) Tasks.sleepTicks(1)
                                    val sent = Network.tick
                                    check(client.request("node-1/echo", "test").text() == "test")
                                    // Even the cold request finishes before the retry timer.
                                    check(Network.tick - sent < 16L)
                                }
                            }
                            """,
                        ),
                    "netd-radio-lookup" to
                        networkClient(
                            """
                            if (id == 1) {
                                val yard = Messages.open("yard")
                                val first = yard.receive(300)!!.text()
                                val second = yard.receive(100)!!.text()
                                check((first == "2" && second == "3") || (first == "3" && second == "2"))
                                check(yard.receive(40) == null)
                                yard.close()
                            } else {
                                while (Network.tick < 100L) Tasks.sleepTicks(1)
                                Messages.send("node-1/yard", id.toString())
                            }
                            """,
                        ),
                    "netd-radio-recovery" to
                        networkClient(
                            """
                            if (id == 1) {
                                Tasks.sleepTicks(90)
                                Messages.send("node-2/jobs", "warm")
                                while (Network.tick < 220L) Tasks.sleepTicks(1)
                                val results = Messages.sendAll(listOf(
                                    LanCommand.text("node-2/jobs", "first"),
                                    LanCommand.text("node-2/jobs", "second")
                                ))
                                check(results.size == 2)
                                for (result in results) result.getOrThrow()
                            } else {
                                val jobs = Messages.open("jobs")
                                check(jobs.receive(200)!!.text() == "warm")
                                check(jobs.receive(200)!!.text() == "first")
                                check(jobs.receive(300)!!.text() == "second")
                                check(jobs.receive(90) == null)
                                jobs.close()
                            }
                            """,
                        ),
                    "netd-discovery-timer" to
                        networkClient(
                            """
                            val idle = MessageClient(Sockets(), nic).open("idle")
                            val startAt = if (nic == 2) 90L else 110L
                            while (Network.tick < startAt) Tasks.sleepTicks(1)
                            val start = Network.tick
                            check(idle.receive(80) == null)
                            check(Network.tick - start >= 80L)
                            check(idle.receive(0) == null)
                            idle.close()
                            """,
                        ),
                    "netd-discovery-queries" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.network.IpStack
                        import compukter.network.Network

                        fun main() {
                            val nic = if (Network.generation(0) == 0L) 2 else 0
                            if (nic == 2) Network.tuneRadio(7)
                            val link = IpStack(nic)
                            link.configure(0x0a000002, 24, 0, 0)
                            val directory = link.bind(5353)
                            while (Network.tick < 100L) Tasks.sleepTicks(1)
                            // A burst of discovery requests unrelated to the waiting socket.
                            for (i in 1..16) {
                                directory.send(-1, 5353, byteArrayOf(67, 77, 1, 1, 0, 0, 0, i.toByte()))
                            }
                            Tasks.sleepTicks(200)
                            directory.close()
                        }
                        """.trimIndent(),
                    "netd-slow-sender" to
                        networkClient(
                            """
                            if (id == 1) {
                                while (Network.tick < 90L) Tasks.sleepTicks(1)
                                val commands = ArrayList<LanCommand>()
                                for (i in 2..9) {
                                    if (i == 5) commands.add(LanCommand.text("bad/", "invalid"))
                                    commands.add(LanCommand.text("node-" + i + "/jobs", "job-" + i))
                                }
                                val results = Messages.sendAll(commands)
                                check(results.size == 9)
                                for (i in 0 until results.size) {
                                    if (i == 3) check(results[i].exceptionOrNull()?.message == "Invalid LAN command")
                                    else results[i].getOrThrow()
                                }
                            } else {
                                val jobs = Messages.open("jobs")
                                check(jobs.receive(900)!!.text() == "job-" + id)
                                check(jobs.receive(180) == null)
                                jobs.close()
                            }
                            """,
                        ),
                    "netd-radio-window" to
                        networkClient(
                            """
                            if (id == 1) {
                                Tasks.sleepTicks(90)
                                val commands = ArrayList<LanCommand>()
                                for (i in 2..25) commands.add(LanCommand.text("node-" + i + "/jobs", "job-" + i))
                                commands.add(LanCommand.text("absent/jobs", "never"))
                                val results = Messages.sendAll(commands)
                                check(results.size == 25)
                                for (i in 0 until 24) results[i].getOrThrow()
                                check(results[24].exceptionOrNull()?.message == "Computer not found")
                                // Refill the same window on established bindings while
                                // receipts from other radios share the channel.
                                val followUp = ArrayList<LanCommand>()
                                for (i in 2..25) followUp.add(LanCommand.text("node-" + i + "/jobs", "next-" + i))
                                val confirmed = Messages.sendAll(followUp)
                                check(confirmed.size == 24)
                                for (result in confirmed) result.getOrThrow()
                            } else {
                                val jobs = Messages.open("jobs")
                                check(jobs.receive(500)!!.text() == "job-" + id)
                                check(jobs.receive(400)!!.text() == "next-" + id)
                                check(jobs.receive(180) == null)
                                jobs.close()
                            }
                            """,
                        ),
                    "netd-full" to fullInbox(false),
                    "netd-large" to fullInbox(true),
                    "netd-contender" to
                        """
                        import compukter.network.Sockets
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main(args: Array<String>) {
                            val nic = args[0].toInt()
                            val port = args[1].toInt()
                            val api = Sockets()
                            check(Ipc.sendText(Process.parentPid, "ready"))
                            check(Ipc.receive()!!.text() == "go")
                            // Processes deliberately start with the same IPC sequence.
                            // The port and the subsequent close both require the right reply.
                            for (i in 0 until 8) {
                                val socket = api.bind(nic, port)
                                check(socket.port == port)
                                if (i == 0) {
                                    check(Ipc.sendText(Process.parentPid, "bound"))
                                    check(Ipc.receive()!!.text() == "run")
                                }
                                check(api.stats(nic).sockets > 0)
                                check(api.info(nic).sockets > 0)
                                socket.close()
                            }
                        }
                        """.trimIndent(),
                    "netd-stats" to
                        networkClient(
                            """
                            val api = Sockets()
                            val before = api.stats()
                            check(before.sockets == 0 && before.calls == 0L)
                            val children = ArrayList<Int>()
                            for (i in 0 until 5) {
                                val args = arrayOf(nic.toString(), (9000 + i).toString())
                                val child = Process.spawn(Path("/bin/contender"), args)
                                check(child > 0)
                                children.add(child)
                            }
                            for (child in children) check(Ipc.receive()!!.text() == "ready")
                            for (child in children) check(Ipc.sendText(child, "go"))
                            for (child in children) check(Ipc.receive()!!.text() == "bound")
                            check(api.stats(nic).sockets == children.size)
                            for (child in children) check(Ipc.sendText(child, "run"))
                            for (i in 0 until 16) check(api.info(nic).address == 0x0a000000 + id)
                            for (child in children) {
                                while (Process.status(child) == -1) Tasks.sleepTicks(1)
                                check(Process.status(child) == 0)
                            }
                            val after = api.stats(nic)
                            check(after.calls == 136L && after.sockets == 0)
                            check(after.outgoing == 0 && after.queuedBytes == 0)
                            check(after.peakBatch in 1..8 && after.busy == 0L)
                            check(before.calls == 0L && api.stats(nic).calls == after.calls)
                            val name = if (nic == 2) "wlan0" else "eth0"
                            val cli = Process.spawn(Path("/bin/net"), arrayOf("stats", name))
                            check(cli > 0)
                            while (Process.status(cli) == -1) Tasks.sleepTicks(1)
                            check(Process.status(cli) == 0)
                            val output = Process.log(cli)
                            check(output.contains(name) && output.contains(after.calls.toString()))
                            check(output.contains("Channel 7") == (nic == 2))
                            // Saturate the VM mailbox with ignored wakeups. Refusals
                            // here precede routing and must not increment link busy.
                            val wake = byteArrayOf(0)
                            var sent = 0
                            while (sent < 64 && Ipc.send(daemon, wake)) sent++
                            check(sent < 64)
                            Tasks.sleepTicks(5)
                            check(api.info(nic).sockets == 0)
                            check(api.stats(nic).busy == 0L)
                            // A diagnostics request has an empty payload. Reject
                            // a trailing byte without poisoning the next call.
                            val malformed = ByteArray(26)
                            malformed[0] = 78
                            malformed[1] = (1 or (nic shl 4)).toByte()
                            malformed[2] = 15
                            check(Ipc.send(daemon, malformed))
                            // A child exit can wake receive() without a message.
                            check(Network.awaitMessage(64, daemon) >= 0)
                            val rejected = Ipc.receive(false)!!
                            check(rejected.sender == daemon && rejected.payload()[2].toInt() == 6)
                            check(api.stats(nic).calls == after.calls + 1L)
                            """,
                        ),
                    "netd-cache-client" to
                        """
                        import compukter.network.Messages

                        fun main() {
                            check(Messages.resolveHost("station") == 0x0a000002)
                        }
                        """.trimIndent(),
                    "netd-cache" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.network.Messages
                        import compukter.network.Network
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            if (id == 2) Messages.setName("station")
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                Tasks.sleepTicks(15)
                                val child = Process.spawn(Path("/bin/cache-client"))
                                check(child > 0)
                                check(Messages.resolveHost("station") == 0x0a000002)
                                while (Process.status(child) == -1) Tasks.sleepTicks(1)
                                check(Process.status(child) == 0)
                                check(Messages.resolveHost("station") == 0x0a000002)
                                Tasks.sleepTicks(180)
                                val warm = Network.tick
                                check(Messages.resolveHost("station") == 0x0a000002)
                                check(Network.tick - warm < 32)
                                // A hit must not restart the original 200-tick lifetime.
                                Tasks.sleepTicks(25)
                                val cold = Network.tick
                                check(Messages.resolveHost("station") == 0x0a000002)
                                check(Network.tick - cold in 1L..31L)
                            } else Tasks.sleepTicks(360)
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-confirmed" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.network.Messages
                        import compukter.network.Network
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            if (id == 2) Messages.setName("station")
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                Tasks.sleepTicks(30)
                                check(Messages.resolveHost("station") == 0x0a000002)
                                Messages.send("station/jobs", "first")
                                check(Messages.request("status", "ready").text() == "yes")
                                Tasks.sleepTicks(205)
                                val warm = Network.tick
                                Messages.send("station/jobs", "second")
                                check(Messages.request("status", "ready").text() == "yes")
                                check(Network.tick - warm < 32)
                                // Service receipts cannot renew an address-only lookup on the same peer.
                                val cold = Network.tick
                                check(Messages.resolveHost("station") == 0x0a000002)
                                check(Network.tick - cold in 1L..31L)
                                Messages.send("station/jobs", "close")
                            } else {
                                val jobs = Messages.open("jobs")
                                val status = Messages.open("status")
                                check(jobs.receive(180)!!.text() == "first")
                                status.receive(100)!!.reply("yes")
                                check(jobs.receive(340)!!.text() == "second")
                                status.receive(100)!!.reply("yes")
                                check(jobs.receive(100)!!.text() == "close")
                                Tasks.sleepTicks(10)
                                status.close()
                                jobs.close()
                            }
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-resolve" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.io.IOException
                        import compukter.network.Messages
                        import compukter.network.Network
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            Messages.setName(if (id == 65) "warehouse" else if (id == 2 || id == 3) "twin" else "miner-" + id)
                            val daemon = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(daemon > 0)
                            while (Ipc.lookup("system.netd") != daemon) {
                                check(Process.status(daemon) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                Tasks.sleepTicks(55)
                                check(Messages.resolveHost("warehouse") == 0x0a000041)
                                val hit = Network.tick
                                check(Messages.resolveHost("warehouse") == 0x0a000041)
                                check(Network.tick - hit < 32)
                                Messages.send("twin/private", "selected")
                                try {
                                    Messages.send("storage", ByteArray(4051))
                                    error("oversized message")
                                } catch (expected: IllegalArgumentException) {
                                    // Reject before resolution or submission.
                                }
                                val payload = ByteArray(4050)
                                payload[4049] = 42
                                Messages.send("storage", payload)
                                val warm = Network.tick
                                Messages.send("storage", "second")
                                check(Network.tick - warm < 32)
                                Tasks.sleepTicks(12)
                                Messages.send("storage", "rebound")
                                Tasks.sleepTicks(205)
                                try {
                                    Messages.resolveHost("warehouse")
                                    error("expired host")
                                } catch (expected: IOException) {
                                    check(expected.message == "Computer not found")
                                }
                            } else if (id == 65) {
                                val first = Messages.open("storage")
                                val payload = first.receive(280)!!.bytes
                                check(payload.size == 4050 && payload[4049].toInt() == 42)
                                check(first.receive(80)!!.text() == "second")
                                first.close()
                                val next = Messages.open("storage")
                                check(next.receive(110)!!.text() == "rebound")
                                next.close()
                            } else {
                                if (id == 2) check(Messages.open("private").receive(240)!!.text() == "selected")
                                Tasks.sleepTicks(320)
                            }
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                        }
                        """.trimIndent(),
                    "netd-lan" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.io.IOException
                        import compukter.network.Messages
                        import compukter.network.Network
                        import compukter.network.Sockets
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            Messages.setName("pc-" + id)
                            val pid = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(pid > 0)
                            while (Ipc.lookup("system.netd") != pid) {
                                check(Process.status(pid) == -1)
                                Tasks.sleepTicks(1)
                            }
                            if (id == 1) {
                                val inbox = Messages.open("reply")
                                Tasks.sleepTicks(25)
                                val scan = Network.tick
                                check(Messages.discover().size == 2)
                                check(Network.tick - scan in 20L..31L)
                                val first = Messages.request("door", "first")
                                check(first.text() == "ready")
                                // Let the other provider's reply arrive before using the cache.
                                Tasks.sleepTicks(10)
                                val next = Messages.request("door", "next")
                                check(next.source == first.source && next.text() == "same")
                                check(Messages.ping("pc-2") >= 0L)
                                Messages.send("pc-2/door", "открыть")
                                val response = inbox.receive(100)!!
                                check(!response.isText && response.bytes[0].toInt() == 42)
                                Messages.send("station/gate", "confirm")
                                check(inbox.receive(100)!!.text() == "done")
                                // A targeted send no longer populates the full snapshot.
                                // Keep the station alive until the scan has actually completed.
                                check(Messages.discover().size == 2)
                                Messages.send("station/gate", "retire")
                                Tasks.sleepTicks(5)
                                check(Messages.discover().size == 2)
                                Tasks.sleepTicks(70)
                                val start = Network.tick
                                check(Messages.discover(140).size == 1)
                                check(Network.tick - start >= 140L)
                                Messages.send("door", "stop")
                                inbox.close()
                                try {
                                    Messages.send("missing", "ignored")
                                    error("missing service")
                                } catch (expected: IOException) {
                                    check(expected.message == "Service not found")
                                }
                            } else {
                                val door = Messages.open("door")
                                try {
                                    Messages.open("door")
                                    error("duplicate local registration")
                                } catch (expected: IOException) {
                                    check(Sockets().info(0).sockets == 1)
                                }
                                var request = door.receive(600)!!
                                if (request.text() == "first") {
                                    request.reply("ready")
                                    val next = door.receive(100)!!
                                    check(next.text() == "next")
                                    next.reply("same")
                                    request = door.receive(450)!!
                                }
                                check(request.isText)
                                door.close()
                                if (id == 2) {
                                    check(request.text() == "открыть")
                                    val reply = ByteArray(1)
                                    reply[0] = 42
                                    Messages.setName("station")
                                    val gate = Messages.open("gate")
                                    Messages.send("reply", reply)
                                    check(gate.receive(160)!!.text() == "confirm")
                                    Messages.send("reply", "done")
                                    check(gate.receive(160)!!.text() == "retire")
                                    // Leave without explicitly withdrawing gate to test expiry.
                                } else check(request.text() == "stop")
                            }
                            check(Process.terminate(pid))
                            while (Process.status(pid) == -1) Tasks.sleepTicks(1)
                            check(Process.status(pid) == 0)
                        }
                        """.trimIndent(),
                    "netd-credits" to
                        """
                        import compukter.network.Network

                        fun main() {
                            repeat(129) { check(Network.mac(0) == 1L) }
                        }
                        """.trimIndent(),
                    "netd-pressure" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.network.IpStack
                        import compukter.network.Network
                        import compukter.network.Sockets
                        import compukter.process.Ipc
                        import compukter.process.Process

                        private fun waitUntil(tick: Long) {
                            val left = tick - Network.tick
                            if (left > 0L) Tasks.sleepTicks(left.toInt())
                        }

                        fun main() {
                            val id = Network.mac(0).toInt()
                            if (id == 1) {
                                FileSystem.createDirectories(Path("/etc"))
                                FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0.1/24")
                                val pid = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                                check(pid > 0)
                                while (Ipc.lookup("system.netd") != pid) {
                                    check(Process.status(pid) == -1)
                                    Tasks.sleepTicks(1)
                                }
                                val socket = Sockets().bind(0, 7171)
                                check(Network.tick < 80L)
                                val packet = socket.receive(250) ?: error("No datagram after ARP burst")
                                check(packet.source == 0x0a000002 && packet.payload[0].toInt() == 77)
                                check(Process.terminate(pid))
                                while (Process.status(pid) == -1) Tasks.sleepTicks(1)
                                check(Process.status(pid) == 0)
                            } else {
                                // Fill the copy allowance while the reply to the first probe is pending.
                                if (id <= 34) {
                                    waitUntil(if (id == 2) 80L else 81L)
                                    Network.flood(0, byteArrayOf(8, 6, 1, 10, 0, 0, id.toByte(), 10, 0, 0, 1))
                                }
                                waitUntil(150L)
                                if (id == 2) {
                                    val peer = IpStack(0)
                                    peer.configure(0x0a000002, 24, 0, 0)
                                    peer.bind(7172).send(-1, 7171, byteArrayOf(77))
                                }
                            }
                        }
                        """.trimIndent(),
                    "netd-interrupt" to
                        """
                        import compukter.io.IOException
                        import compukter.network.Network

                        fun main() {
                            var interrupted = 0
                            try {
                                Network.readOrMessage(0, 100)
                            } catch (failure: IOException) {
                                check(failure.message == "detached" && failure.cause is IllegalStateException)
                                interrupted++
                            }
                            try {
                                Network.awaitMessage(100, 0)
                            } catch (failure: IOException) {
                                check(failure.message == "detached" && failure.cause is IllegalStateException)
                                interrupted++
                            }
                            try {
                                compukter.network.NetworkEvents().await()
                            } catch (failure: IOException) {
                                check(failure.message == "detached" && failure.cause is IllegalStateException)
                                interrupted++
                            }
                            check(interrupted == 3)
                        }
                        """.trimIndent(),
                    "netd-hotplug" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.network.Network
                        import compukter.network.Sockets
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            FileSystem.writeText(Path("/etc/netd1.conf"), "static 10.1.0." + id + "/24")
                            val pid = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(pid > 0)
                            while (Ipc.lookup("system.netd") != pid) {
                                check(Process.status(pid) == -1)
                                Tasks.sleepTicks(1)
                            }
                            val api = Sockets()
                            val primary = api.bind(0, 9001)
                            check(Network.generation(1) == 0L)
                            // Keep a pending receive across each topology change.
                            check(primary.receive(80) == null)
                            check(Network.generation(1) != 0L)
                            val secondary = api.bind(1, 9001)
                            check(secondary.receive(2) == null)
                            check(primary.receive(80) == null)
                            check(Network.generation(1) == 0L)
                            if (id == 1) {
                                while (Network.tick < 220L) Tasks.sleepTicks(1)
                                primary.send(0x0a000002, 9001, byteArrayOf(42))
                                check(primary.receive(100)!!.payload[0].toInt() == 43)
                            } else {
                                val packet = primary.receive(160)!!
                                check(packet.payload[0].toInt() == 42)
                                primary.send(packet.source, packet.port, byteArrayOf(43))
                            }
                            primary.close()
                            check(Process.terminate(pid))
                            while (Process.status(pid) == -1) Tasks.sleepTicks(1)
                            check(Process.status(pid) == 0)
                        }
                        """.trimIndent(),
                    "netd-multi" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.io.IOException
                        import compukter.network.Network
                        import compukter.network.Sockets
                        import compukter.process.Ipc
                        import compukter.process.Process

                        private fun start(): Int {
                            val pid = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(pid > 0)
                            while (Ipc.lookup("system.netd") != pid) {
                                check(Process.status(pid) == -1)
                                Tasks.sleepTicks(1)
                            }
                            return pid
                        }

                        private fun stop(pid: Int) {
                            check(Process.terminate(pid))
                            while (Process.status(pid) == -1) Tasks.sleepTicks(1)
                            check(Process.status(pid) == 0)
                        }

                        fun main() {
                            val id = Network.mac(0).toInt()
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0." + id + "/24")
                            FileSystem.writeText(Path("/etc/netd1.conf"), "dhcp")
                            val api = Sockets()
                            val first = start()
                            val before = Network.tick
                            val live = api.bind(0, 9001)
                            check(live.receive(3) == null)
                            check(Network.tick >= before + 3 && Network.tick < before + 80)
                            stop(first)
                            check(Network.tick < before + 100)
                            FileSystem.writeText(Path("/etc/netd1.conf"), "static 10.1.0." + id + "/24")
                            val second = start()
                            val a = api.bind(0, 9001)
                            val b = api.bind(1, 9001)
                            check(api.info(0).address == 0x0a000000 + id)
                            check(api.info(1).address == 0x0a010000 + id)
                            for (i in 0 until 64) {
                                check(api.info(i % 2).sockets == 1)
                            }
                            a.close()
                            check(api.info(0).sockets == 0 && api.info(1).sockets == 1)
                            check(api.stats(0).sockets == 0 && api.stats(1).sockets == 1)
                            b.close()
                            stop(second)
                            FileSystem.writeText(Path("/etc/netd1.conf"), "off")
                            val third = start()
                            try {
                                api.info(1)
                                error("disabled interface acquired")
                            } catch (expected: IOException) {
                                check(expected.message == "Interface offline")
                            }
                            check(api.info(0).address == 0x0a000000 + id)
                            stop(third)
                        }
                        """.trimIndent(),
                    "netd-indexed" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.network.Network
                        import compukter.network.NetworkEvents
                        import compukter.network.Sockets
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            val wire = Network.interfaceIndex("/dev/net/eth4")
                            val radio = Network.interfaceIndex("/dev/net/wlan3")
                            check(wire == 5 && radio == 8 && Network.installedMask == 289)
                            check(Network.interfaceName(radio) == "wlan3")
                            val events = NetworkEvents()
                            check(events.watch(wire) != 0L && events.watch(radio) == 0L)
                            Network.tuneRadio(radio, 12)
                            check(events.awaitUntil(0).linkChanged(radio))
                            check(Network.radioChannel(radio) == 12 && events.watch(radio) != 0L)
                            val id = Network.mac(0).toInt()
                            if (id == 1) {
                                val ready = events.awaitUntil(Network.tick + 100)
                                check(ready.readable(wire) && !ready.readable(radio))
                                check(Network.read(wire, 0)[10].toInt() == 42)
                            } else {
                                Network.flood(wire, byteArrayOf(42))
                            }
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd5.conf"), "static 10.1.0." + id + "/24")
                            FileSystem.writeText(Path("/etc/netd8.conf"), "static 10.2.0." + id + "/24")
                            val pid = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            while (Ipc.lookup("system.netd") != pid) {
                                check(Process.status(pid) == -1)
                                Tasks.sleepTicks(1)
                            }
                            val api = Sockets()
                            val a = api.bind(wire, 9001)
                            val b = api.bind(radio, 9001)
                            check(api.info(wire).address == 0x0a010000 + id)
                            check(api.info(radio).address == 0x0a020000 + id)
                            a.close()
                            check(api.stats(wire).sockets == 0 && api.stats(radio).sockets == 1)
                            b.close()
                            check(Process.terminate(pid))
                            while (Process.status(pid) == -1) Tasks.sleepTicks(1)
                            check(Process.status(pid) == 0)
                        }
                        """.trimIndent(),
                    "netd-events" to
                        """
                        import compukter.network.Network
                        import compukter.network.NetworkEvents

                        fun main() {
                            val events = NetworkEvents()
                            check(events.watch(0) != 0L)
                            check(events.watch(1) != 0L)
                            check(events.watch(2) == 0L)
                            if (Network.mac(0) == 1L) {
                                val ready = events.awaitUntil(Network.tick + 200)
                                check(ready.readable(1) && !ready.readable(0))
                                check(events.awaitUntil(0).readable(1))
                                check(Network.read(1, 0)[10].toInt() == 42)
                                val deadline = Network.tick + 3
                                check(events.awaitUntil(deadline).timedOut)
                                check(Network.tick >= deadline)
                            } else {
                                Network.flood(1, byteArrayOf(42))
                            }
                        }
                        """.trimIndent(),
                    "netd-turn" to
                        """
                        import compukter.filesystem.Path
                        import compukter.network.Network
                        import compukter.process.Ipc
                        import compukter.process.Process

                        fun main() {
                            if (Process.pid == 1) {
                                check(Network.awaitMessage(0, 0) == -1)
                                val child = Process.spawn(Path("/bin/turn"))
                                check(child > 1)
                                check(Network.awaitMessage(50, child) == 50)
                                check(Ipc.receive(false)!!.text() == "ready")
                                check(Ipc.sendText(child, "ping"))
                                check(Network.awaitMessage(50, child) == 50)
                                check(Ipc.receive(false)!!.text() == "pong")
                                check(Ipc.sendText(child, "finish"))
                                check(Network.awaitMessage(50, child) == -2)
                                check(Process.status(child) == 0)
                            } else {
                                check(Ipc.sendText(1, "ready"))
                                val events = compukter.network.NetworkEvents()
                                check(events.watch(0) != 0L)
                                events.watch(1)
                                events.watch(2)
                                events.unwatch(2)
                                val ready = events.awaitUntil(Network.tick + 50)
                                check(ready.ipc && !ready.stopping && !ready.timedOut)
                                check(!ready.readable(0) && !ready.linkChanged(1))
                                check(events.awaitUntil(0).ipc)
                                check(Ipc.receive(false)!!.text() == "ping")
                                check(events.awaitUntil(0).timedOut)
                                check(Ipc.sendText(1, "pong"))
                                check(Network.readOrMessage(0, 50).size == 0)
                                check(Ipc.receive(false)!!.text() == "finish")
                            }
                        }
                        """.trimIndent(),
                    "netd-peer" to
                        """
                        import compukter.network.DhcpServer
                        import compukter.network.DnsServer
                        import compukter.network.IpStack

                        fun main() {
                            val stack = IpStack(0)
                            stack.configure(0x0a000002, 24, 0, 0)
                            val leases = DhcpServer(stack, 0x0a000001, 1, 0, 0x0a000002, 1000)
                            check(leases.step(300))
                            check(leases.step(300))
                            val dns = DnsServer(stack)
                            dns.put("station", 0x0a000002)
                            val socket = stack.bind(9000)
                            check(dns.step(300))
                            for (i in 0 until 2) {
                                val d = socket.receive(300)!!
                                socket.send(d.source, d.port, d.payload)
                            }
                        }
                        """.trimIndent(),
                    "netd-client" to
                        """
                        import compukter.network.Sockets
                        import compukter.process.Process
                        import compukter.process.Ipc
                        import compukter.io.IOException

                        fun main() {
                            val api = Sockets()
                            check(Ipc.sendText(Process.parentPid, "unrelated"))
                            // Even the first socket's exact handle cannot be closed by another PID.
                            val close = ByteArray(25)
                            close[0] = 78
                            close[1] = 1
                            close[2] = 4
                            close[10] = 1
                            check(Ipc.send(Ipc.lookup("system.netd"), close))
                            check(Ipc.receive()!!.payload()[2].toInt() == 6)
                            try {
                                api.bind(0, 9001)
                                error("duplicate bind accepted")
                            } catch (expected: IOException) {
                                check(expected.message == "UDP port in use")
                            }
                            val socket = api.bind(0, 9002)
                            check(socket.receive(0) == null)
                            try {
                                socket.send(0x0a000063, 9000, ByteArray(0))
                                error("unreachable neighbor accepted")
                            } catch (expected: IOException) {
                                check(expected.message == "Neighbor did not answer")
                            }
                            socket.send(0x0a000002, 9000, ByteArray(0))
                            check(socket.receive(100)!!.payload.size == 0)
                            // Exit with a live socket. The service must reclaim the port.
                        }
                        """.trimIndent(),
                    "netd-parent" to
                        """
                        import compukter.concurrent.Tasks
                        import compukter.filesystem.FileSystem
                        import compukter.filesystem.Path
                        import compukter.io.IOException
                        import compukter.network.Network
                        import compukter.network.Sockets
                        import compukter.process.Ipc
                        import compukter.process.Process

                        private fun start(): Int {
                            val pid = Process.spawn(Path("/bin/netd"), arrayOf("serve"))
                            check(pid > 0)
                            while (Ipc.lookup("system.netd") != pid) {
                                check(Process.status(pid) == -1)
                                Tasks.sleepTicks(1)
                            }
                            return pid
                        }

                        fun main() {
                            check(Network.awaitMessage(2, 0) == -1)
                            FileSystem.createDirectories(Path("/etc"))
                            FileSystem.writeText(Path("/etc/netd0.conf"), "dhcp")
                            val daemon = start()
                            val api = Sockets()
                            val lease = api.info(0)
                            check(lease.address == 0x0a000001 && lease.leaseUntil > 0L)
                            val socket = api.bind(0, 9001)
                            val child = Process.spawn(Path("/bin/client"))
                            check(child > 0)
                            val peer = api.lookup(0, "station")
                            check(peer == 0x0a000002)
                            val payload = ByteArray(4058)
                            payload[4057] = 123
                            socket.send(peer, 9000, payload)
                            val reply = socket.receive(100)!!
                            check(reply.port == 9000 && reply.source == peer && reply.peer == 2L)
                            check(reply.payload.size == 4058 && reply.payload[4057].toInt() == 123)
                            check(Process.status(child) == -1)
                            while (Process.status(child) == -1) Tasks.sleepTicks(1)
                            check(Process.status(child) == 0)
                            check(api.receiveMessage(false)!!.text() == "unrelated")
                            check(socket.receive(2) == null)
                            api.bind(0, 9002).close()
                            check(api.info(0).sockets == 1)
                            check(Process.terminate(daemon))
                            while (Process.status(daemon) == -1) Tasks.sleepTicks(1)
                            check(Process.status(daemon) == 0)
                            FileSystem.writeText(Path("/etc/netd0.conf"), "static 10.0.0.1/24")
                            val next = start()
                            val fresh = api.bind(0, 9001)
                            try {
                                socket.close()
                                error("stale descriptor accepted")
                            } catch (expected: IOException) {
                                check(api.info(0).sockets == 1)
                            }
                            fresh.close()
                            check(Process.terminate(next))
                            while (Process.status(next) == -1) Tasks.sleepTicks(1)
                            check(Process.status(next) == 0)
                        }
                        """.trimIndent(),
                    "completion" to
                        """
                        import compukter.process.Ipc
                        import compukter.process.Process
                        fun main() {
                            check(Ipc.bind("complete.probe"))
                            while (!Process.isStopping) {
                                val message = Ipc.receive() ?: continue
                                val fields = message.text().split('\n')
                                val id = fields[0].substringAfter(' ')
                                if (fields[1] == "silent") continue
                                Ipc.sendText(message.sender, "CHOICES/1 wrong\ninvalid")
                                if (fields.size == 3 && fields[2] == "probe") {
                                    Ipc.sendText(message.sender, "CHOICES/1 " + id + "\nopen\nclose")
                                } else if (fields.size == 4 && fields[3] == "open") {
                                    Ipc.sendText(message.sender, "CHOICES/1 " + id + "\nloading bay")
                                }
                            }
                        }
                        """.trimIndent(),
                    "echo" to
                        """
                        import compukter.process.Ipc
                        import compukter.process.Process
                        import compukter.process.VirtualDevice
                        fun main() {
                            check(VirtualDevice.register("echo"))
                            println("ready")
                            while (!Process.isStopping) {
                                val message = Ipc.receive()
                                if (message != null) check(Ipc.send(message.sender, message.payload()))
                            }
                        }
                        """.trimIndent(),
                    "probe" to
                        """
                        import compukter.process.Ipc
                        import compukter.process.VirtualDevice
                        fun main() {
                            val device = VirtualDevice.open("/dev/virtual/echo")
                            val buffer = byteArrayOf(42, -1, 0)
                            check(device.write(buffer))
                            buffer[0] = 0
                            val response = Ipc.receive()!!
                            check(response.sender == device.pid && response.payload()[0].toInt() == 42)
                            println("received exact echo")
                        }
                        """.trimIndent(),
                )
            for ((name, source) in programs) {
                val result = adapter.compile(request(source))
                val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
                System.getProperty("compukters.services.directory")?.let { output ->
                    val directory = Path.of(output)
                    directory.createDirectories()
                    directory.resolve("$name.cpkt").writeBytes(bytes)
                }
            }
        }

    @Test
    fun `checked in kotlinc compiles deterministically`() =
        withAdapter { adapter ->
            val source = repositoryFile("system/programs/kotlinc.kt").readText()
            val first = adapter.compile(request("system/programs/kotlinc.kt" to source))
            val second = adapter.compile(request("system/programs/kotlinc.kt" to source))

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertOrdinaryEntry(artifact)
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukters.kotlinc.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "compukter.bench.sequencesOutput", matches = ".+")
    fun `sequence eager and lazy benchmark artifacts compile`() =
        withAdapter { adapter ->
            val output = Path.of(checkNotNull(System.getProperty("compukter.bench.sequencesOutput"))).createDirectories()
            val manifest = mutableListOf("id\trepresentation\tworkload\tcount\trounds\tchecksum\tartifact_bytes\ttypes\tfunctions")
            sequenceBenchmarkCases().forEach { case ->
                val source = case.source()
                val result = adapter.compile(request(source))
                val bytes = collectionBenchmarkArtifact(assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray())
                val module = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
                output.resolve("${case.id}.cpkt").writeBytes(bytes)
                output.resolve("${case.id}.kt").writeText(source)
                manifest +=
                    listOf(
                        case.id,
                        case.representation,
                        case.workload,
                        case.count,
                        case.rounds,
                        case.checksum(),
                        bytes.size,
                        module.types.size,
                        module.functions.size,
                    ).joinToString("\t")
            }
            output.resolve("manifest.tsv").writeText(manifest.joinToString("\n", postfix = "\n"))
        }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "compukter.bench.collectionsOutput", matches = ".+")
    fun `collection representation benchmark artifacts compile`() =
        withAdapter { adapter ->
            val output = Path.of(checkNotNull(System.getProperty("compukter.bench.collectionsOutput"))).createDirectories()
            val manifest = mutableListOf("id\trepresentation\tworkload\tcount\trounds\tchecksum\tartifact_bytes\ttypes\tfunctions")
            collectionBenchmarkCases().forEach { case ->
                val source = case.source()
                val result = adapter.compile(request(source))
                val bytes = collectionBenchmarkArtifact(assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray())
                val module = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
                output.resolve("${case.id}.cpkt").writeBytes(bytes)
                output.resolve("${case.id}.kt").writeText(source)
                manifest +=
                    listOf(
                        case.id,
                        case.representation,
                        case.workload,
                        case.count,
                        case.rounds,
                        case.checksum(),
                        bytes.size,
                        module.types.size,
                        module.functions.size,
                    ).joinToString("\t")
            }
            output.resolve("manifest.tsv").writeText(manifest.joinToString("\n", postfix = "\n"))
        }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "compukter.bench.objectArraysOutput", matches = ".+")
    fun `object array heap benchmark artifacts compile`() =
        withAdapter { adapter ->
            val output = Path.of(checkNotNull(System.getProperty("compukter.bench.objectArraysOutput"))).createDirectories()
            val manifest = mutableListOf("id\trepresentation\tworkload\tcount\tfields\trounds\tchecksum\tartifact_bytes\ttypes\tfunctions")
            objectArrayBenchmarkCases().forEach { case ->
                val source = case.source()
                val result = adapter.compile(request(source))
                val bytes = collectionBenchmarkArtifact(assertNotNull(result.artifact, "${case.id}: ${result.diagnostics}").toByteArray())
                val module = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
                output.resolve("${case.id}.cpkt").writeBytes(bytes)
                output.resolve("${case.id}.kt").writeText(source)
                manifest +=
                    listOf(
                        case.id,
                        case.representation,
                        case.workload,
                        case.count,
                        case.fields,
                        case.rounds,
                        case.checksum(),
                        bytes.size,
                        module.types.size,
                        module.functions.size,
                    ).joinToString("\t")
            }
            output.resolve("manifest.tsv").writeText(manifest.joinToString("\n", postfix = "\n"))
        }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "compukter.bench.transientOutput", matches = ".+")
    fun `transient allocation benchmark artifacts compile`() =
        withAdapter { adapter ->
            val output = Path.of(checkNotNull(System.getProperty("compukter.bench.transientOutput"))).createDirectories()
            val manifest = mutableListOf("id\trepresentation\tworkload\tcount\tfields\trounds\tchecksum\tartifact_bytes\ttypes\tfunctions")
            transientAllocationBenchmarkCases().forEach { case ->
                val source = case.source()
                val result = adapter.compile(request(source))
                val bytes = collectionBenchmarkArtifact(assertNotNull(result.artifact, "${case.id}: ${result.diagnostics}").toByteArray())
                val module = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
                output.resolve("${case.id}.cpkt").writeBytes(bytes)
                output.resolve("${case.id}.kt").writeText(source)
                manifest +=
                    listOf(
                        case.id,
                        "scalar-list",
                        case.workload,
                        case.count,
                        1,
                        case.rounds,
                        case.checksum(),
                        bytes.size,
                        module.types.size,
                        module.functions.size,
                    ).joinToString("\t")
            }
            output.resolve("manifest.tsv").writeText(manifest.joinToString("\n", postfix = "\n"))
        }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "compukter.bench.objectCollectionsOutput", matches = ".+")
    fun `object collection heap benchmark artifacts compile`() =
        withAdapter { adapter ->
            val output = Path.of(checkNotNull(System.getProperty("compukter.bench.objectCollectionsOutput"))).createDirectories()
            val manifest = mutableListOf("id\trepresentation\tworkload\tcount\tfields\trounds\tchecksum\tartifact_bytes\ttypes\tfunctions")
            objectCollectionBenchmarkCases().forEach { case ->
                val source = case.source()
                val result = adapter.compile(request(source))
                val bytes = collectionBenchmarkArtifact(assertNotNull(result.artifact, "${case.id}: ${result.diagnostics}").toByteArray())
                val module = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
                output.resolve("${case.id}.cpkt").writeBytes(bytes)
                output.resolve("${case.id}.kt").writeText(source)
                manifest +=
                    listOf(
                        case.id,
                        "list-${case.storage}",
                        case.workload,
                        case.count,
                        2,
                        1,
                        case.checksum(),
                        bytes.size,
                        module.types.size,
                        module.functions.size,
                    ).joinToString("\t")
            }
            output.resolve("manifest.tsv").writeText(manifest.joinToString("\n", postfix = "\n"))
        }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "compukter.bench.collectionReuseOutput", matches = ".+")
    fun `collection reuse heap benchmark artifacts compile`() =
        withAdapter { adapter ->
            val output = Path.of(checkNotNull(System.getProperty("compukter.bench.collectionReuseOutput"))).createDirectories()
            val manifest = mutableListOf("id\trepresentation\tworkload\tcount\tfields\trounds\tchecksum\tartifact_bytes\ttypes\tfunctions")
            val count = System.getProperty("compukter.bench.collectionReuseCount", "1024").toInt()
            require(count > 0 && count % 2 == 0)
            collectionReuseBenchmarkCases(count).forEach { case ->
                val source = case.source()
                val result = adapter.compile(request(source))
                val bytes = collectionBenchmarkArtifact(assertNotNull(result.artifact, "${case.id}: ${result.diagnostics}").toByteArray())
                val module = ArtifactReader.read(bytes).modules.single { it.kind == ModuleKind.APPLICATION }
                output.resolve("${case.id}.cpkt").writeBytes(bytes)
                output.resolve("${case.id}.kt").writeText(source)
                manifest +=
                    listOf(
                        case.id,
                        case.storage,
                        case.workload,
                        case.count,
                        2,
                        case.rounds,
                        case.checksum(),
                        bytes.size,
                        module.types.size,
                        module.functions.size,
                    ).joinToString("\t")
            }
            output.resolve("manifest.tsv").writeText(manifest.joinToString("\n", postfix = "\n"))
        }

    @Test
    fun `checked in vm benchmark compiles deterministically`() =
        withAdapter { adapter ->
            val source = repositoryFile("system/programs/vmbench.kt").readText()
            val workload = repositoryFile("system/programs/vmbench-workload.kt").readText()
            val first = adapter.compile(request("system/programs/vmbench-workload.kt" to workload, "system/programs/vmbench.kt" to source))
            val second = adapter.compile(request("system/programs/vmbench-workload.kt" to workload, "system/programs/vmbench.kt" to source))

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertOrdinaryEntry(artifact)
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukters.vmbench.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `checked in vm benchmark agent compiles deterministically`() =
        withAdapter { adapter ->
            val source = repositoryFile("system/programs/vmbench-agent.kt").readText()
            val workload = repositoryFile("system/programs/vmbench-workload.kt").readText()
            val first =
                adapter.compile(
                    request("system/programs/vmbench-agent.kt" to source, "system/programs/vmbench-workload.kt" to workload),
                )
            val second =
                adapter.compile(
                    request("system/programs/vmbench-agent.kt" to source, "system/programs/vmbench-workload.kt" to workload),
                )

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertOrdinaryEntry(artifact)
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukters.vmbenchAgent.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `checked in editor compiles deterministically`() =
        withAdapter { adapter ->
            val source = repositoryFile("system/programs/edit.kt").readText()
            val first = adapter.compile(request("system/programs/edit.kt" to source))
            val second = adapter.compile(request("system/programs/edit.kt" to source))

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertOrdinaryEntry(artifact)
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukters.edit.artifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(artifact)
            }
        }

    @Test
    fun `checked in cmatrix program compiles deterministically`() =
        withAdapter { adapter ->
            val source = repositoryFile("system/programs/cmatrix.kt").readText()
            val first = adapter.compile(request("system/programs/cmatrix.kt" to source))
            val second = adapter.compile(request("system/programs/cmatrix.kt" to source))

            val artifact = assertNotNull(first.artifact, first.diagnostics.joinToString()).toByteArray()
            assertContentEquals(artifact, assertNotNull(second.artifact).toByteArray())
            assertOrdinaryEntry(artifact)
            assertTrue(first.diagnostics.none { it.severity.name == "ERROR" }, first.diagnostics.toString())
            System.getProperty("compukters.cmatrix.artifact")?.let { output ->
                val path = Path.of(output).also { it.parent.createDirectories() }
                path.writeBytes(artifact)
                val baselineSource = source.replace("glyphs[column])", "glyphs[column].toString())")
                require(baselineSource != source)
                val baseline = adapter.compile(request("system/programs/cmatrix.kt" to baselineSource))
                path
                    .resolveSibling(path.fileName.toString() + ".strings.cpkt")
                    .writeBytes(assertNotNull(baseline.artifact, baseline.diagnostics.joinToString()).toByteArray())
            }
        }

    @Test
    fun `same-named guest function remains an ordinary project call`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        "project/main.kt" to
                            "import compukter.terminal.*\nfun main() { Terminal.write(readln(\"guest\")); Terminal.readEvent() }",
                        "project/read.kt" to "fun readln(value: String): String = value",
                    ),
                )

            assertNotNull(result.artifact, result.diagnostics.joinToString())
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `platform callable lookalike remains an ordinary project call`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        """
                        package kotlin.io

                        fun readln(): String = "guest"

                        fun main() {
                            readln().length
                        }
                        """.trimIndent(),
                    ),
                )

            val artifact = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()

            assertTrue(0xe9 !in allOpcodes(artifact), "player lookalike must not become an async capability call")
            assertTrue(result.diagnostics.none { it.severity.name == "ERROR" }, result.diagnostics.toString())
        }

    @Test
    fun `all primitive scalar types and nullable signatures compile through the canonical platform`() =
        withAdapter { adapter ->
            val values =
                mapOf(
                    "Byte" to "42",
                    "Short" to "42",
                    "Int" to "42",
                    "Long" to "42L",
                    "Float" to "42F",
                    "Double" to "42.0",
                    "Boolean" to "true",
                    "Char" to "'x'",
                    "UByte" to "42u",
                    "UShort" to "42u",
                    "UInt" to "42u",
                    "ULong" to "42uL",
                )
            for ((type, value) in values) {
                val source =
                    """
                    class Box<T>(val value: T)
                    fun echo(value: $type?): Any? = Box(value).value
                    fun main() { val answer: $type = $value; val boxed = echo(answer); val restored = boxed as $type }
                    """.trimIndent()
                val result = adapter.compile(request(source))
                val bytes = assertNotNull(result.artifact, "$type: ${result.diagnostics}").toByteArray()
                assertFalse(result.hasErrors, "$type: ${result.diagnostics}")
                ArtifactReader.read(bytes)
            }
        }

    @Test
    fun `artifact writer failure becomes a bounded internal diagnostic`() =
        withAdapter { adapter ->
            val result =
                adapter.compile(
                    request(
                        source = "fun main() { val answer: Int = 42 }",
                        limits = WorkerLimits(artifactBytes = 1, diagnostics = 1, diagnosticTextBytes = 32),
                    ),
                )

            assertNull(result.artifact)
            assertEquals(1, result.diagnostics.size)
            val diagnostic = result.diagnostics.single()
            assertEquals(DiagnosticCategory.INTERNAL, diagnostic.category)
            assertTrue(diagnostic.code?.startsWith("ARTIFACT_WRITE_") == true)
            assertTrue(diagnostic.message.encodeToByteArray().size <= 32)
        }

    @Test
    fun `generic interface selection defaults preserve inherited typed callbacks`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                interface Sensor { fun value(): Int }
                class Speedometer(val amount: Int) : Sensor { override fun value(): Int = amount }
                class Stressometer(val amount: Int) : Sensor { override fun value(): Int = amount }
                interface Provider<T> {
                    fun all(): List<T>
                    fun firstOrNull(): T? = all().firstOrNull()
                    fun firstOrNull(predicate: (T) -> Boolean): T? = all().firstOrNull(predicate)
                    fun first(): T = firstOrNull() ?: throw IllegalStateException("missing")
                    fun first(predicate: (T) -> Boolean): T = firstOrNull(predicate) ?: throw IllegalStateException("missing")
                    fun filter(predicate: (T) -> Boolean): List<T> = all().filter(predicate)
                }
                interface Child<T> : Provider<T>
                class Sensors : Child<Sensor> {
                    override fun all(): List<Sensor> = listOf(Speedometer(7), Stressometer(9))
                }
                fun main() {
                    val devices = Sensors()
                    require(devices.first().value() == 7)
                    var visits = 0
                    val selected = devices.firstOrNull { visits += 1; it.value() > 7 }
                    require(selected?.value() == 9 && visits == 2)
                    require(devices.firstOrNull { it.value() > 99 } == null)
                    require(devices.filter { it.value() > 7 }.size == 1)
                    val provider: Provider<Sensor> = devices
                    require(provider.first { it.value() == 7 }.value() == 7)
                    var stopped = 0
                    provider.first { stopped += 1; true }
                    require(stopped == 1)
                    try {
                        devices.first { it.value() > 99 }
                        throw IllegalArgumentException("missing failure")
                    } catch (error: IllegalStateException) {
                        require(error.message == "missing")
                    }
                    println("provider defaults ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.providerDefaultsArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `canonical peripheral companion specializes shared typed queries`() =
        withAdapter { adapter ->
            val source =
                """
                import compukter.peripheral.*
                value class Meter(private val handle: Int) : Peripheral {
                    fun value(): Int = handle
                    companion object : TypedPeripheralProvider<Meter>("test:meter") {
                        override fun wrap(handle: Int): Meter = Meter(handle)
                    }
                }
                fun main() {
                    val provider: PeripheralProvider<Meter> = Meter
                    require(Meter === Meter.Companion)
                    require(provider.first().value() == 3)
                    val device: Peripheral = provider.first()
                    require(device is Meter)
                    require(provider.first { it.value() > 3 }.value() == 7)
                    require(provider.firstOrNull { it.value() > 9 } == null)
                    require(provider.filter { it.value() > 3 }.size == 1)
                    require(provider.all().size == 2)
                    require(provider.at(Side.front).value() == 3)
                    val typedIterator = provider.all().iterator()
                    val peripheralIterator: Iterator<Peripheral> = typedIterator
                    val nullableIterator: Iterator<Peripheral?> = typedIterator
                    require(typedIterator === peripheralIterator && typedIterator === nullableIterator)
                    val firstPeripheral = peripheralIterator.next()
                    require(firstPeripheral is Meter && firstPeripheral.value() == 3)
                    val secondPeripheral = nullableIterator.next()
                    require(secondPeripheral is Meter && secondPeripheral.value() == 7)
                    require(!typedIterator.hasNext())
                    require(provider.atOrNull(Side.back) == null)
                    require(provider.named("front").value() == 3)
                    require(provider.open("/dev/by-name/front").value() == 3)
                    require(provider.open("/dev/by-side/front").value() == 3)
                    require(provider.namedOrNull("missing") == null)
                    var visits = 0
                    provider.first { visits += 1; true }
                    require(visits == 1)
                    try { provider.first { it.value() > 9 }; error("no missing failure") }
                    catch (failure: NoSuchElementException) { require(failure.message == "No peripheral matches the predicate") }
                    try { provider.first { error("predicate failed") }; error("unreachable") }
                    catch (failure: IllegalStateException) { require(failure.message == "predicate failed") }
                    require(provider.all().size == 2)
                    println("peripheral queries ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.peripheralQueriesArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `collection first preserves nullable values and throws only on absence`() =
        withAdapter { adapter ->
            val source =
                """
                import kotlin.collections.*
                fun nonLocal(): Int {
                    listOf(3, 7).first { if (it == 7) return it; false }
                    return 0
                }
                fun main() {
                    require(listOf<Int?>(null, 7).first() == null)
                    require(listOf<Int?>(null, 7).first { it == null } == null)
                    require(listOf(3, 7).find { it > 3 } == 7)
                    require(nonLocal() == 7)
                    var visits = 0
                    require(listOf(3, 7).first { visits += 1; true } == 3)
                    require(visits == 1)
                    try { emptyList<Int>().first(); error("missing empty failure") }
                    catch (failure: NoSuchElementException) { require(failure is RuntimeException); require(failure.message == "Collection is empty") }
                    try { listOf(3, 7).first { it > 9 }; error("missing predicate failure") }
                    catch (failure: NoSuchElementException) { require(failure.message == "No element matches the predicate") }
                    println("strict first ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.strictFirstArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `singleton companions retain identity state and generic provider dispatch`() =
        withAdapter { adapter ->
            val source =
                """
                interface Provider<T> {
                    fun next(): T
                    fun firstOrNull(predicate: (T) -> Boolean): T? {
                        val item = next()
                        return if (predicate(item)) item else null
                    }
                }
                class Meter(val value: Int) {
                    companion object : Provider<Meter> {
                        var calls: Int = 0
                        override fun next(): Meter { calls += 1; return Meter(calls) }
                    }
                }
                object Other : Provider<Meter> {
                    override fun next(): Meter = Meter(99)
                }
                fun main() {
                    val provider: Provider<Meter> = Meter
                    require(Meter === Meter.Companion)
                    require(Meter.calls == 0)
                    require(Meter.next().value == 1)
                    require(provider.firstOrNull { it.value > 1 }?.value == 2)
                    require(Meter.calls == 2)
                    require(provider.firstOrNull { false } == null)
                    require(Meter.calls == 3)
                    require(Other.next().value == 99)
                    require(Other === Other)
                    val alias: Any = Other
                    require(alias is Other)
                    println("singleton providers ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            assertContentEquals(bytes, assertNotNull(adapter.compile(request(source)).artifact).toByteArray())
            System.getProperty("compukter.vm.singletonProvidersArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    fun `addon companion provider imports one singleton and inherited generic methods`() =
        withAdapter { adapter ->
            val source =
                """
                import fixture.kinetics.FixtureProvider
                import fixture.kinetics.ProbeDevice
                fun main() {
                    val unrelated: (Int) -> Int = { it + 1 }
                    require(unrelated(1) == 2)
                    val provider: FixtureProvider<ProbeDevice> = ProbeDevice
                    require(ProbeDevice === ProbeDevice.Companion)
                    require(ProbeDevice.next().value == 7)
                    require(ProbeDevice.firstOrNull { it.value == 7 }?.value == 7)
                    require(provider.firstOrNull { it.value > 7 } == null)
                    println("addon providers ok")
                }
                """.trimIndent()
            val result = adapter.compile(request(source, includeAddonFixture = true))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            System.getProperty("compukter.vm.addonProvidersArtifact")?.let { output ->
                Path.of(output).also { it.parent.createDirectories() }.writeBytes(bytes)
            }
        }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "compukter.bench.executionOutput", matches = ".+")
    fun `typed execution benchmark artifacts compile`() =
        withAdapter { adapter ->
            val output = Path.of(checkNotNull(System.getProperty("compukter.bench.executionOutput"))).createDirectories()
            val manifest = mutableListOf("id\tchecksum\tartifact_bytes")
            executionBenchmarkCases().forEach { case ->
                val result = adapter.compile(request(case.source))
                val bytes = assertNotNull(result.artifact, "${case.id}: ${result.diagnostics}").toByteArray()
                ArtifactReader.read(bytes)
                output.resolve("${case.id}.cpkt").writeBytes(bytes)
                output.resolve("${case.id}.kt").writeText(case.source)
                manifest += listOf(case.id, case.checksum, bytes.size).joinToString("\t")
            }
            output.resolve("manifest.tsv").writeText(manifest.joinToString("\n", postfix = "\n"))
        }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "compukter.bench.fleetOutput", matches = ".+")
    fun `collection fleet benchmark artifact compiles`() =
        withAdapter { adapter ->
            val source = repositoryFile("tools/benchmarks/guest/fleet-collections.kt").readText()
            val result = adapter.compile(request(source))
            val bytes = assertNotNull(result.artifact, result.diagnostics.joinToString()).toByteArray()
            ArtifactReader.read(bytes)
            val output = Path.of(checkNotNull(System.getProperty("compukter.bench.fleetOutput"))).createDirectories()
            output.resolve("fleet-collections.cpkt").writeBytes(bytes)
            output.resolve("fleet-collections.kt").writeText(source)
            output.resolve("manifest.tsv").writeText("id\tchecksum\tartifact_bytes\nfleet-collections\t-1947596288\t${bytes.size}\n")
        }

    private fun withAdapter(block: (K2CompilerAdapter) -> Unit) {
        val root = createTempDirectory("compukters-minimal-lowering-test-")
        try {
            K2CompilerAdapter(
                K2CompilerInputs(
                    temporaryRoot = root,
                    workerJar = Path.of(checkNotNull(System.getProperty("compukters.worker.jar"))),
                    expectedIdentity = identity(),
                ),
            ).use(block)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun repositoryFile(relativePath: String): Path =
        Path.of(checkNotNull(System.getProperty("compukters.repository.root"))).resolve(relativePath)

    private fun projectRequest(
        rootPath: String,
        bundlePaths: List<String>,
    ): CompileRequest {
        val root = repositoryFile(rootPath).toFile()
        val sources =
            root
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .sortedBy { it.relativeTo(root).path }
                .map { "project/" + it.relativeTo(root).invariantSeparatorsPath to it.readText() }
                .toList()
        val addons =
            bundlePaths.map { path ->
                AddonGuestApiBundleCodec.decode(
                    java.nio.file.Files
                        .readAllBytes(Path.of(path)),
                )
            }
        val base = request(sources, WorkerLimits())
        val modules =
            addons.map { addon ->
                TrustedBundleIdentity.of(addon.moduleDescriptor.id.toString(), Hash256.of(addon.identity.contentHash.toByteArray()))
            }
        val payloads =
            addons.map { addon ->
                TrustedBundlePayload(
                    TrustedBundleIdentity.of(addon.identity.id, Hash256.of(addon.identity.contentHash.toByteArray())),
                    BinaryValue.of(AddonGuestApiBundleCodec.encode(addon)),
                )
            }
        return base.copy(platformModules = base.platformModules + modules, addonBundles = payloads)
    }

    private fun request(
        source: String,
        limits: WorkerLimits = WorkerLimits(),
        includeAddonFixture: Boolean = false,
        addonOverride: AddonGuestApiBundle? = null,
    ): CompileRequest = request(listOf("project/main.kt" to source), limits, includeAddonFixture, addonOverride = addonOverride)

    private fun request(vararg sources: Pair<String, String>): CompileRequest = request(sources.toList(), WorkerLimits(), false)

    private fun request(
        sources: List<Pair<String, String>>,
        limits: WorkerLimits,
        includeAddonFixture: Boolean = false,
        addonPath: Path? = null,
        addonOverride: AddonGuestApiBundle? = null,
    ): CompileRequest {
        val addon =
            addonOverride ?: if (addonPath != null) {
                AddonGuestApiBundleCodec.decode(
                    java.nio.file.Files
                        .readAllBytes(addonPath),
                )
            } else if (includeAddonFixture) {
                AddonGuestApiBundleCodec.decode(
                    java.nio.file.Files
                        .readAllBytes(Path.of(checkNotNull(System.getProperty("compukters.addonGuestApiFixture")))),
                )
            } else {
                null
            }

        val addonModuleIdentity =
            addon?.let {
                TrustedBundleIdentity.of(it.moduleDescriptor.id.toString(), Hash256.of(it.identity.contentHash.toByteArray()))
            }
        return CompileRequest(
            RequestId.of(1u),
            sources.map { (path, source) ->
                ProjectSource(VirtualSourcePath.kotlin(path), BinaryValue.of(source.encodeToByteArray()))
            },
            TargetSettings.KOTLIN_2_4_JVM_17,
            identity(),
            limits,
            K2CompilerAdapter.loadPackagedPlatform().modules.map { module ->
                TrustedBundleIdentity.of(
                    module.id.toString(),
                    Hash256.of(
                        ru.lazyhat.compukters.platform.bundle.PlatformBundleCodec
                            .moduleContentHash(module)
                            .toByteArray(),
                    ),
                )
            } + listOfNotNull(addonModuleIdentity),
            addon?.let { bundle ->
                listOf(
                    TrustedBundlePayload(
                        TrustedBundleIdentity.of(bundle.identity.id, requireNotNull(addonModuleIdentity).hash),
                        BinaryValue.of(AddonGuestApiBundleCodec.encode(bundle)),
                    ),
                )
            } ?: emptyList(),
        )
    }

    private fun identity() =
        WorkerIdentity(
            "2.4.10",
            "2.4",
            1u,
            1u,
            Hash256.zero(),
            Hash256.of(
                K2CompilerAdapter
                    .loadPackagedPlatform()
                    .identity.contentHash
                    .toByteArray(),
            ),
        )

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}

private fun applicationCodeOpcodes(artifact: ByteArray): List<Int> =
    indexedSectionRecords(artifact, 0x0108).flatMap { record ->
        buildList {
            var cursor = 0
            while (cursor < record.size) {
                add(record[cursor].toInt() and 0xff)
                val length = record.u16(cursor + 2)
                require(length >= 4 && cursor + length <= record.size)
                cursor += length
            }
        }
    }

private fun allOpcodes(artifact: ByteArray): List<Int> {
    val sectionCount = artifact.u32(16)
    return (0 until sectionCount)
        .map { 64 + it * 32 }
        .filter { offset -> artifact.u16(offset) == 0x0108 }
        .flatMap { entry ->
            val sectionOffset = artifact.u64(entry + 8)
            val sectionLength = artifact.u64(entry + 16)
            val payload = artifact.copyOfRange(sectionOffset, sectionOffset + sectionLength)
            indexedPayloadRecords(payload).flatMap { record ->
                buildList {
                    var cursor = 0
                    while (cursor < record.size) {
                        add(record[cursor].toInt() and 0xff)
                        val length = record.u16(cursor + 2)
                        require(length >= 4 && cursor + length <= record.size)
                        cursor += length
                    }
                }
            }
        }
}

private fun assertOrdinaryEntry(artifact: ByteArray) {
    val entryFunction = artifact.u32(44)
    val flags = indexedSectionRecords(artifact, 0x0106)[entryFunction].u32(12)
    assertEquals(0, flags and 1, "checked-in program entry must be an ordinary Kotlin function")
}

private fun indexedSectionRecords(
    artifact: ByteArray,
    kind: Int,
): List<ByteArray> {
    val sectionCount = artifact.u32(16)
    val entry =
        (0 until sectionCount)
            .map { 64 + it * 32 }
            .single { offset -> artifact.u16(offset) == kind && artifact.u32(offset + 4) == 1 }
    val sectionOffset = artifact.u64(entry + 8)
    val sectionLength = artifact.u64(entry + 16)
    return indexedPayloadRecords(artifact.copyOfRange(sectionOffset, sectionOffset + sectionLength))
}

private fun indexedPayloadRecords(payload: ByteArray): List<ByteArray> {
    val count = payload.u32(0)
    val dataStart = align8(16 + (count + 1) * 4)
    return (0 until count).map { index ->
        val start = payload.u32(16 + index * 4)
        val end = payload.u32(16 + (index + 1) * 4)
        payload.copyOfRange(dataStart + start, dataStart + end)
    }
}

private fun ByteArray.u16(offset: Int): Int = (this[offset].toInt() and 0xff) or ((this[offset + 1].toInt() and 0xff) shl 8)

private fun ByteArray.u32(offset: Int): Int =
    (0 until 4).fold(0) { value, byte -> value or ((this[offset + byte].toInt() and 0xff) shl (byte * 8)) }

private fun ByteArray.u64(offset: Int): Int {
    val value = (0 until 8).fold(0L) { result, byte -> result or ((this[offset + byte].toLong() and 0xffL) shl (byte * 8)) }
    require(value in 0..Int.MAX_VALUE)
    return value.toInt()
}

private fun align8(value: Int): Int = (value + 7) and -8
