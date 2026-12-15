/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.compiler.k2.engine

import org.jetbrains.kotlin.backend.common.LoweringContext
import org.jetbrains.kotlin.backend.common.ir.PreSerializationSymbols
import org.jetbrains.kotlin.backend.common.ir.SharedVariablesManager
import org.jetbrains.kotlin.backend.common.lower.UpgradeCallableReferences
import org.jetbrains.kotlin.cli.common.messages.MessageCollector
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.descriptors.ClassKind
import org.jetbrains.kotlin.ir.IrElement
import org.jetbrains.kotlin.ir.declarations.IrClass
import org.jetbrains.kotlin.ir.declarations.IrFunction
import org.jetbrains.kotlin.ir.declarations.IrSimpleFunction
import org.jetbrains.kotlin.ir.declarations.IrVariable
import org.jetbrains.kotlin.ir.expressions.IrBlock
import org.jetbrains.kotlin.ir.expressions.IrCall
import org.jetbrains.kotlin.ir.expressions.IrConst
import org.jetbrains.kotlin.ir.expressions.IrFunctionExpression
import org.jetbrains.kotlin.ir.expressions.IrFunctionReference
import org.jetbrains.kotlin.ir.expressions.IrReturn
import org.jetbrains.kotlin.ir.expressions.IrReturnableBlock
import org.jetbrains.kotlin.ir.expressions.IrRichFunctionReference
import org.jetbrains.kotlin.ir.expressions.IrSetValue
import org.jetbrains.kotlin.ir.inline.FunctionInlining
import org.jetbrains.kotlin.ir.inline.InlineFunctionResolver
import org.jetbrains.kotlin.ir.symbols.IrFunctionSymbol
import org.jetbrains.kotlin.ir.symbols.UnsafeDuringIrConstructionAPI
import org.jetbrains.kotlin.ir.types.IrType
import org.jetbrains.kotlin.ir.util.dump
import org.jetbrains.kotlin.ir.visitors.IrVisitorVoid
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name
import ru.lazyhat.compukters.compiler.artifact.link.LibraryModuleLinker
import ru.lazyhat.compukters.compiler.artifact.model.Artifact
import ru.lazyhat.compukters.compiler.artifact.model.Instruction
import ru.lazyhat.compukters.compiler.artifact.model.Module
import ru.lazyhat.compukters.compiler.artifact.model.ModuleKind
import ru.lazyhat.compukters.compiler.artifact.model.NominalType
import ru.lazyhat.compukters.compiler.artifact.model.SymbolKind
import ru.lazyhat.compukters.compiler.artifact.model.TypeRef
import ru.lazyhat.compukters.compiler.artifact.model.ValueType
import ru.lazyhat.compukters.compiler.artifact.write.ArtifactWriteResult
import ru.lazyhat.compukters.compiler.artifact.write.ArtifactWriter
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.CanonicalCallableSignature
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.CapabilityOperationHandler
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.IntrinsicBlockingMode
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.PlatformCapabilityId
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.TrustedIntrinsicKey
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.TrustedIntrinsicRegistration
import ru.lazyhat.compukters.compiler.k2.engine.intrinsic.TrustedIntrinsicRegistry
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerDiagnostic
import ru.lazyhat.compukters.platform.bundle.PlatformModuleId
import ru.lazyhat.compukters.platform.bundle.PlatformSource
import ru.lazyhat.compukters.platform.k2.build.CompuktersFirBuildEnvironment
import ru.lazyhat.compukters.worker.value.ImmutableBytes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Exercises the shared Guest normalization pass and production lowering boundary. */
@OptIn(UnsafeDuringIrConstructionAPI::class, CompilerConfiguration.Internals::class)
class GuestInlineIntegrationTest {
    @Test
    fun `dynamic calls preserve mixed scalar inline reference arguments and defaults`() {
        probe(
            """
            fun verify(value: Boolean) { if (!value) { val failed = IntArray(1); val invalid = failed[2] } }
            class Cell(var count: Int)
            value class Payload(val wide: Long, val real: Double, val tag: Int, val cell: Cell)
            interface Combiner {
                fun apply(flag: Boolean, letter: Char, wide: Long, real: Double, value: Payload): Payload
                fun normal(value: Payload): Payload = apply(true, 'Z', 9000000000L, 3.25, value)
                fun fail(value: Int): Int
            }
            open class Base: Combiner {
                override fun apply(flag: Boolean, letter: Char, wide: Long, real: Double, value: Payload): Payload {
                    verify(flag && letter == 'Z' && wide == 9000000000L && real == 3.25)
                    value.cell.count += value.tag
                    return Payload(value.wide + wide, value.real + real, value.tag + 1, value.cell)
                }
                override fun fail(value: Int): Int = 10 / value
            }
            class Inherited: Base()
            class Other: Combiner {
                override fun apply(flag: Boolean, letter: Char, wide: Long, real: Double, value: Payload): Payload {
                    verify(flag && letter == 'Z' && wide == 9000000000L && real == 3.25)
                    value.cell.count += value.tag
                    return Payload(value.wide - wide, value.real - real, value.tag + 2, value.cell)
                }
                override fun fail(value: Int): Int = 20 / value
            }
            fun select(flag: Boolean): Combiner { if (flag) return Inherited(); return Other() }
            fun invoke(target: Combiner, value: Payload): Payload = target.normal(value)
            fun crash(target: Combiner, value: Int): Int = target.fail(value)
            fun main() {
                val cell = Cell(0)
                val value = Payload(7L, 1.5, 4, cell)
                val a = invoke(select(true), value)
                verify(a.wide == 9000000007L && a.real == 4.75 && a.tag == 5 && a.cell === cell)
                val b = invoke(select(false), value)
                verify(b.wide == -8999999993L && b.real == -1.75 && b.tag == 6 && b.cell === cell)
                verify(cell.count == 8)
                var caught = false
                try { crash(select(true), 0) } catch (failure: Throwable) { caught = true }
                verify(caught)
                val saved = { invoke(select(true), value) }
                var index = 0
                while (index < 128) {
                    val garbage = IntArray(4096)
                    garbage[0] = index
                    verify(garbage[0] == index)
                    index += 1
                }
                val c = saved()
                verify(c.cell === cell && cell.count == 12 && c.wide == 9000000007L)
                val completed = IntArray(-1)
            }
            """.trimIndent(),
        ) { _, _, diagnostics, artifact ->
            val linked = LibraryModuleLinker.link(assertNotNull(artifact, diagnostics.toString()), emptyMap<String, Module>())
            val encoded = ArtifactWriter.write(linked)
            assertTrue(encoded is ArtifactWriteResult.Success, encoded.toString())
            System.getProperty("compukter.vm.dynamicTransfersArtifact")?.let { output ->
                val path = Path.of(output)
                Files.createDirectories(path.parent)
                Files.write(path, encoded.bytes)
            }
        }
    }

    @Test
    fun `receiver choices specialize exact branches within the expansion budget`() {
        val source =
            """
            interface Step { fun apply(x: Int): Int }
            class A: Step { override fun apply(x: Int): Int = x + 1 }
            class B: Step { override fun apply(x: Int): Int = x * 2 }
            fun main() {
                val a: Step = A()
                val b: Step = B()
                var v = 1
                var i = 0
                while (i < 10) {
                    val selected = if (i % 2 == 0) a else b
                    v = selected.apply(v xor i)
                    i++
                }
            }
            """.trimIndent()
        var previous: ByteArray? = null
        for (budget in listOf(0L, 65_536L, 65_536L)) {
            probe(source, maximumAutomaticExpansionNodes = budget) { main, _, diagnostics, artifact ->
                assertTrue(diagnostics.isEmpty(), diagnostics.toString())
                val targets = dispatchCalls(main, "apply").map { (it.symbol.owner.parent as IrClass).name.asString() }
                val linked = LibraryModuleLinker.link(assertNotNull(artifact), emptyMap<String, Module>())
                val instructions = linked.modules.flatMap { it.blocks }.flatMap { it.instructions }
                if (budget == 0L) {
                    assertEquals(listOf("Step"), targets)
                    assertTrue(instructions.any { it is Instruction.CallInterface })
                } else {
                    assertEquals(listOf("A", "B"), targets)
                    assertTrue(instructions.none { it is Instruction.CallInterface || it is Instruction.CallVirtual })
                    val encoded = ArtifactWriter.write(linked)
                    assertTrue(encoded is ArtifactWriteResult.Success, encoded.toString())
                    previous?.let { assertTrue(it.contentEquals(encoded.bytes)) }
                    previous = encoded.bytes
                }
            }
        }
    }

    @Test
    fun `concrete immutable receiver aliases retain effects state and captured identity`() {
        probe(
            """
            fun verify(value: Boolean) { if (!value) { val failed = IntArray(1); val invalid = failed[2] } }
            interface Source {
                fun read(): Int
                fun add(value: Int = 2): Int
                fun fail(value: Int): Int = value
            }
            class Counter(var value: Int): Source {
                override fun read(): Int = value
                override fun add(value: Int): Int { this.value += value; return this.value }
                override fun fail(value: Int): Int = 10 / value
            }
            fun next(counter: Counter): Int { counter.value += 1; return counter.value }
            fun exactReceiver(counter: Counter): Counter { counter.value += 1; return counter }
            fun unknown(source: Source): Int = source.read()
            class Other(val value: Int): Source {
                override fun read(): Int = value
                override fun add(value: Int): Int = this.value + value
            }
            open class Parent: Source {
                override fun read(): Int = 40
                override fun add(value: Int): Int = 40 + value
            }
            class Inherited: Parent()
            fun choose(): Boolean = true
            fun factory(): Source = Other(30)
            fun selectedAdd(first: Source, second: Source, pick: Boolean): Int {
                val selected = if (pick) first else second
                return selected.add(1)
            }
            fun branchEffects() {
                val counter = Counter(0)
                val first: Source = counter
                val second: Source = Other(20)
                val selected = if (next(counter) == 1) first else second
                val value = selected.add(next(counter))
                verify(value == 4 && counter.value == 4)
                val alternate = if (next(counter) == 0) first else second
                val result = alternate.add(next(counter))
                verify(result == 26 && counter.value == 6)
                verify(selectedAdd(first, second, false) == 21)
                var left: Source = Counter(7)
                var right: Source = Counter(19)
                var choice = if (next(counter) == 7) left else right
                var view = choice
                verify(view.add(3) == 10 && choice.read() == 10 && counter.value == 7)
                verify(left.read() == 10 && right.read() == 19)
            }
            fun versions(pick: Boolean) {
                val effects = Counter(0)
                var watched: Source = Counter(2)
                val watch = { watched.read() }
                verify(watch() == 2)
                watched = Other(6)
                verify(watch() == 6)
                var current: Source = Counter(next(effects))
                val snapshot = current
                current = Other(current.read() + next(effects))
                verify(snapshot.read() == 1 && current.read() == 3 && effects.value == 2)
                if (pick) current = Counter(next(effects)) else current = Counter(10 + next(effects))
                verify(current.add(1) == (if (pick) 4 else 14) && effects.value == 3)
                var i = 0
                while (i < 2) {
                    verify(current.read() == (if (i == 0) (if (pick) 4 else 14) else 7))
                    current = Other(7)
                    i++
                }
                verify(current.read() == 7)
                current = Counter(8)
                try {
                    current = Other(9)
                    if (pick) effects.fail(0)
                    current = Counter(11)
                } catch (failure: Throwable) {
                    verify(current.read() == 9)
                }
                verify(current.read() == (if (pick) 9 else 11))
                current = Counter(23)
                verify(current.read() == 23)
            }
            fun fallbackScopes() {
                var mutable: Source = Counter(1)
                val snapshot = mutable
                val capture = { mutable.read() }
                mutable = Other(20)
                verify(snapshot.read() == 1 && mutable.read() == 20 && capture() == 20)
                var captured: Source = Counter(9)
                val replace = { captured = Other(17) }
                val original = captured
                replace()
                verify(captured.read() == 17 && original.read() == 9)
                val merged: Source = if (choose()) Counter(5) else Other(6)
                verify(merged.read() == 5 && factory().read() == 30)
                val inherited: Source = Inherited()
                verify(inherited.read() == 40 && inherited.add() == 42)
                val nullable: Source? = null
                verify(nullable?.read() == null)
                var caught = false
                try { nullable!!.read() } catch (failure: Throwable) { caught = true }
                verify(caught)
                val effects = Counter(0)
                caught = false
                try { (factory() as Counter).add(next(effects)) } catch (failure: Throwable) { caught = true }
                verify(caught && effects.value == 0)
            }
            interface Read<out T> { fun read(): T }
            class Box<T>(val value: T): Read<T> { override fun read(): T = value }
            fun genericViews() {
                val box = Box(7)
                val exact: Read<Int> = box
                val widened: Read<Any> = box
                verify(exact.read() == 7 && (widened.read() as Int) == 7)
            }
            fun main() {
                val counter = Counter(3)
                val alias: Source = counter
                val retained = alias
                verify(retained.read() == 3)
                verify(retained.add(next(counter)) == 8 && counter.value == 8)
                verify(alias.add() == 10)
                val capture = { retained.read() }
                counter.value = 11
                verify(capture() == 11 && unknown(alias) == 11)
                val reference = alias::read
                verify(reference() == 11)
                var caught = false
                try { retained.fail(0) } catch (failure: Throwable) { caught = true }
                verify(caught && counter.value == 11)
                verify((exactReceiver(counter) as Source).add(next(counter)) == 26 && counter.value == 26)
                branchEffects()
                versions(true)
                versions(false)
                fallbackScopes()
                genericViews()
                var allocation = 0
                while (allocation < 128) {
                    val garbage = IntArray(4096)
                    garbage[0] = allocation
                    verify(garbage[0] == allocation)
                    allocation += 1
                }
                verify(capture() == 26 && reference() == 26)
                val completed = IntArray(-1)
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val reads = dispatchCalls(main, "read")
            assertTrue(reads.isNotEmpty())
            assertTrue(
                reads.all { (it.symbol.owner.parent as? IrClass)?.name?.asString() == "Counter" },
            )
            assertEquals(
                "Counter",
                (
                    dispatchCalls(main, "fail")
                        .single()
                        .symbol.owner.parent as IrClass
                ).name.asString(),
            )
            val linked = LibraryModuleLinker.link(assertNotNull(artifact), emptyMap<String, Module>())
            val encoded = ArtifactWriter.write(linked)
            assertTrue(encoded is ArtifactWriteResult.Success, encoded.toString())
            System.getProperty("compukter.vm.concreteReceiversArtifact")?.let { output ->
                val path = Path.of(output)
                Files.createDirectories(path.parent)
                Files.write(path, encoded.bytes)
            }
        }
    }

    @Test
    fun `receiver proof leaves mutable merged unknown and inherited implementations dispatched`() {
        probe(
            """
            interface Source { fun read(): Int }
            class First: Source { override fun read(): Int = 1 }
            class Second: Source { override fun read(): Int = 2 }
            open class Parent: Source { override fun read(): Int = 3 }
            class Inherited: Parent()
            fun choose(): Boolean = true
            fun factory(): Source = First()
            fun unknown(source: Source): Int = source.read()
            fun main() {
                var mutable: Source = First()
                val replace = { mutable = Second() }
                replace()
                val first = mutable.read()
                val merged: Source = if (choose()) First() else Second()
                val second = merged.read()
                val third = factory().read()
                val inherited: Source = Inherited()
                val fourth = inherited.read()
                val a: Source = First()
                val b: Source = Second()
                val external = factory()
                val uncertain = if (choose()) a else external
                val fifth = uncertain.read()
                val reused = if (choose()) a else b
                val sixth = reused.read()
                val capture = { reused.read() }
                val last = capture()
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val reads = dispatchCalls(main, "read")
            assertTrue(
                reads.all {
                    it.symbol.owner.isFakeOverride ||
                        (it.symbol.owner.parent as? IrClass)?.kind == ClassKind.INTERFACE
                },
                reads
                    .map {
                        it.symbol.owner.name
                            .toString() + ":" + it.symbol.owner.parent
                    }.toString(),
            )
            val operations = assertNotNull(artifact).modules.flatMap { it.blocks }.flatMap { it.instructions }
            assertTrue(operations.any { it is Instruction.CallInterface })
        }
    }

    @Test
    fun `stable var receivers share a concrete implementation across join and alias reads`() {
        probe(
            """
            interface Source { fun read(): Int }
            class Counter(var n: Int): Source { override fun read(): Int = n }
            fun flag(): Boolean = false
            fun main() {
                var a: Source = Counter(3)
                var b: Source = Counter(5)
                var selected: Source = if (flag()) a else b
                var alias = selected
                val first = alias.read()
                val second = selected.read()
                val third = b.read()
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertEquals(
                listOf("Counter", "Counter", "Counter"),
                dispatchCalls(main, "read").map { (it.symbol.owner.parent as IrClass).name.asString() },
            )
            assertNotNull(artifact)
        }
    }

    @Test
    fun `receiver versions distinguish assignments branch joins and loop carried values`() {
        probe(
            """
            interface Source { fun read(): Int }
            class First(val x: Int): Source { override fun read(): Int = x }
            class Second: Source { override fun read(): Int = 9 }
            fun flag(): Boolean = false
            fun main() {
                var current: Source = First(1)
                val before = current.read()
                current = Second()
                val after = current.read()
                if (flag()) current = First(2) else current = First(3)
                val both = current.read()
                if (flag()) current = Second()
                val mixed = current.read()
                current = First(4)
                val recovered = current.read()
                while (flag()) {
                    val head = current.read()
                    current = Second()
                }
                val exit = current.read()
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertNotNull(artifact)
            assertEquals(
                listOf("First", "Second", "First", "Source", "First", "Source", "Source"),
                dispatchCalls(main, "read").map { (it.symbol.owner.parent as IrClass).name.asString() },
            )
        }
    }

    @Test
    fun `straight line object versions can be replaced independently`() {
        probe(
            """
            class Point(var x: Int)
            fun main() {
                var p = Point(4)
                val old = p
                p = Point(p.x + 5)
                p.x += old.x
                val result = p.x + old.x
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { _, _, diagnostics, artifact ->
            val linked = LibraryModuleLinker.link(assertNotNull(artifact, diagnostics.toString()), emptyMap<String, Module>())
            assertTrue("Point" !in allocatedTypes(linked.modules.single { it.kind == ModuleKind.APPLICATION }))
        }
    }

    private fun allocatedTypes(app: Module): List<String> =
        app.blocks
            .flatMap { it.instructions }
            .filterIsInstance<Instruction.NewObject>()
            .mapNotNull { (it.type as? TypeRef.Local)?.id?.value?.toInt() }
            .map { app.types[it].name }
            .map { app.strings[it.value.toInt()].toString() }

    @Test
    fun `scalar replacement distinguishes a stable var from an escaping reference`() {
        probe(
            """
            class Point(var x: Int, val y: Int)
            fun main() {
                var escaped = Point(0, 1)
                val read = { escaped.x }
                var point = Point(4, 5)
                var alias = point
                alias.x += point.y
                val sum = point.x + alias.y + read()
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val linked = LibraryModuleLinker.link(assertNotNull(artifact), emptyMap<String, Module>())
            val app = linked.modules.single { it.kind == ModuleKind.APPLICATION }
            assertEquals(1, allocatedTypes(app).count { it == "Point" })
        }
    }

    @Test
    fun `concrete generic receivers preserve covariant boxed views`() {
        probe(
            """
            interface Read<out T> { fun read(): T }
            class Box<T>(val value: T): Read<T> { override fun read(): T = value }
            fun main() {
                val box = Box(7)
                val exact: Read<Int> = box
                val first = exact.read()
                val widened: Read<Any> = box
                val second = widened.read()
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val reads = dispatchCalls(main, "read")
            assertEquals(
                listOf("Box", "Read"),
                reads.map {
                    (it.symbol.owner.parent as? IrClass)?.name?.asString()
                },
            )
            assertNotNull(artifact)
        }
    }

    private fun dispatchCalls(
        function: IrSimpleFunction,
        name: String,
    ): List<IrCall> {
        val calls = mutableListOf<IrCall>()
        function.accept(
            object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) = element.acceptChildren(this, null)

                override fun visitRichFunctionReference(expression: IrRichFunctionReference) {
                    expression.boundValues.forEach { it.accept(this, null) }
                }

                override fun visitCall(expression: IrCall) {
                    if (expression.symbol.owner.name
                            .asString() == name
                    ) {
                        calls += expression
                    }
                    super.visitCall(expression)
                }
            },
            null,
        )
        return calls
    }

    @Test
    fun `scalar replacement removes a local allocation and preserves its argument snapshots`() {
        val source =
            """
            class Point(var x: Int, var y: Int) {
                fun square(): Int = x * x + y * y
            }
            fun main() {
                var value = 5
                var i = 0
                while (i < 10) {
                    val point = Point(value xor i, 2)
                    val first = point
                    val second = first
                    value += second.square() + first.x + point.y
                    i++
                }
            }
            """.trimIndent()
        var previous: ByteArray? = null
        for (budget in listOf(0L, 65_536L, 65_536L)) {
            probe(source, maximumAutomaticExpansionNodes = budget) { main, _, diagnostics, artifact ->
                assertTrue(diagnostics.isEmpty(), diagnostics.toString())
                val linked = LibraryModuleLinker.link(assertNotNull(artifact), emptyMap<String, Module>())
                val instructions = linked.modules.flatMap { it.blocks }.flatMap { it.instructions }
                assertEquals(budget == 0L, instructions.any { it is Instruction.NewObject })
                assertEquals(budget == 0L, "square" in callNames(main))
                val encoded = ArtifactWriter.write(linked)
                assertTrue(encoded is ArtifactWriteResult.Success, encoded.toString())
                if (budget > 0) {
                    previous?.let { assertTrue(it.contentEquals(encoded.bytes)) }
                    previous = encoded.bytes
                }
            }
        }
    }

    @Test
    fun `reference summaries expose scalar reads across project calls within budget`() {
        val helpers =
            """
            class Cell(val x: Int)
            fun load(cell: Cell): Int = cell.x
            fun forward(cell: Cell): Int = load(cell)
            """.trimIndent()
        for (limit in listOf(0L, 1L, 65_536L)) {
            probe(
                source = "fun main() { val cell = Cell(9); val copy = cell; val value = forward(copy) }",
                additionalSource = helpers,
                maximumAutomaticExpansionNodes = limit,
            ) { main, _, diagnostics, artifact ->
                val app = assertNotNull(artifact, diagnostics.toString()).modules.single { it.kind == ModuleKind.APPLICATION }
                val optimized = limit == 65_536L
                assertEquals(!optimized, "forward" in callNames(main))
                assertEquals(!optimized, app.blocks.flatMap { it.instructions }.any { it is Instruction.NewObject })
            }
        }
    }

    @Test
    fun `pure reference returns expose local field reads within budget`() {
        val helpers =
            """
            class Cell(val x: Int)
            fun same(cell: Cell): Cell = cell
            fun forward(cell: Cell): Cell {
                val local = cell
                return same(local)
            }
            """.trimIndent()
        for (limit in listOf(0L, 1L, 65_536L)) {
            probe(
                source = "fun main() { val cell = Cell(9); val copy = forward(cell); val value = copy.x }",
                additionalSource = helpers,
                maximumAutomaticExpansionNodes = limit,
            ) { main, _, diagnostics, artifact ->
                val app = assertNotNull(artifact, diagnostics.toString()).modules.single { it.kind == ModuleKind.APPLICATION }
                val optimized = limit == 65_536L
                assertEquals(!optimized, "forward" in callNames(main))
                assertEquals(!optimized, app.blocks.flatMap { it.instructions }.any { it is Instruction.NewObject })
            }
        }
    }

    @Test
    fun `escaping returns capture store and recursion keep references materialized`() {
        probe(
            """
            class Cell(val x: Int)
            object Sink { var held: Cell? = null }
            fun store(cell: Cell) { Sink.held = cell }
            fun returnIt(cell: Cell): Cell = cell
            fun retain(cell: Cell): Cell {
                Sink.held = cell
                return cell
            }
            fun capture(cell: Cell): () -> Int = { cell.x }
            fun cycle(cell: Cell, n: Int): Int = if (n == 0) cell.x else cycle(cell, n - 1)
            fun main() {
                val a = Cell(1)
                val b = Cell(2)
                val c = Cell(3)
                val d = Cell(4)
                store(a)
                val e = Cell(5)
                val held = retain(e)
                val other = returnIt(b)
                store(other)
                val later = capture(c)
                val sum = cycle(d, 1) + other.x + later() + held.x
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { main, _, diagnostics, artifact ->
            val app = assertNotNull(artifact, diagnostics.toString()).modules.single { it.kind == ModuleKind.APPLICATION }
            assertTrue(callNames(main).containsAll(listOf("store", "returnIt", "retain", "capture", "cycle")))
            val allocations = app.blocks.flatMap { it.instructions }.filterIsInstance<Instruction.NewObject>()
            assertEquals(
                5,
                allocations.count {
                    val type = it.type as? TypeRef.Local ?: return@count false
                    app.strings[
                        app.types[type.id.value.toInt()]
                            .name.value
                            .toInt(),
                    ].toString() == "Cell"
                },
            )
        }
    }

    @Test
    fun `branch conditions route short circuit operands directly to their destinations`() {
        probe(
            """
            fun choose(x: Int): Int {
                if (!(x > 0 && 100 / x > 2 || x < -5)) return 3
                return 4
            }
            fun scan(x: Int): Int {
                var i = 0
                while (true) {
                    if (i >= x || i > 5) break
                    i++
                }
                return i
            }
            fun countdown(x: Int): Int {
                var i = x
                while (i != 0) i--
                return i
            }
            fun main() { val result = choose(0) + scan(8) + countdown(5) }
            """.trimIndent(),
        ) { _, _, diagnostics, artifact ->
            val app = assertNotNull(artifact, diagnostics.toString()).modules.single { it.kind == ModuleKind.APPLICATION }

            fun decisions(name: String): Int {
                val fn = app.functions.single { app.strings[it.name.value.toInt()].toString() == name }
                if (name == "choose") assertTrue(fn.blockCount.toInt() <= 5, "unexpected Boolean joins")
                return app.blocks
                    .drop(fn.firstBlock.value.toInt())
                    .take(fn.blockCount.toInt())
                    .count { it.instructions.last() is Instruction.Branch }
            }
            assertEquals(3, decisions("choose"))
            assertEquals(2, decisions("scan"))
            val loop = app.functions.single { app.strings[it.name.value.toInt()].toString() == "countdown" }
            val guard =
                app.blocks
                    .drop(loop.firstBlock.value.toInt())
                    .take(loop.blockCount.toInt())
                    .mapNotNull { it.instructions.last() as? Instruction.Branch }
                    .single()
            assertTrue(app.blocks[guard.trueTarget.value.toInt()].instructions.last() is Instruction.Jump)
        }
    }

    @Test
    fun `nested records share mutable children and honor the expansion budget`() {
        for (limit in listOf(0L, 1L, 65_536L)) {
            probe(
                """
                class Cell(var x: Int)
                class Box(val cell: Cell)
                class Root(val box: Box)
                fun main() {
                    val child = Cell(1)
                    val a = Box(child)
                    val b = Root(Box(child))
                    val c = Root(Box(Cell(3)))
                    a.cell.x = c.box.cell.x
                    val sum = b.box.cell.x + child.x
                }
                """.trimIndent(),
                maximumAutomaticExpansionNodes = limit,
            ) { _, _, diagnostics, artifact ->
                val app = assertNotNull(artifact, diagnostics.toString()).modules.single { it.kind == ModuleKind.APPLICATION }
                val code = app.blocks.flatMap { it.instructions }
                assertEquals(if (limit < 2) 7 else 0, code.count { it is Instruction.NewObject })
            }
        }
    }

    @Test
    fun `conditional escape materializes once inside the publishing branch only`() {
        val publish = "if (x > 0) { Sink.value = p; Sink.value.x = 9; result = p.x }"
        val cases =
            listOf(
                "$publish else result = p.x + 1" to true,
                "$publish else result = p.x + 1; result += p.x" to false,
                "$publish else Sink.value = p" to false,
                "while (result < 2) { if (x > 0) Sink.value = p; result++ }" to false,
            )
        for ((body, moved) in cases) {
            probe(
                """
                class Cell(var x: Int)
                object Sink { var value = Cell(0) }
                fun run(x: Int): Int {
                    val p = Cell(x)
                    p.x = p.x + 7
                    var result = 0
                    $body
                    return result
                }
                fun main() { val result = run(1) + run(-1) }
                """.trimIndent(),
            ) { _, _, diagnostics, artifact ->
                val app = assertNotNull(artifact, diagnostics.toString()).modules.single { it.kind == ModuleKind.APPLICATION }
                val run = app.functions.single { app.strings[it.name.value.toInt()].toString() == "run" }
                val blocks = app.blocks.drop(run.firstBlock.value.toInt()).take(run.blockCount.toInt())
                assertEquals(1, blocks.flatMap { it.instructions }.count { it is Instruction.NewObject })
                // Allocations can have their own basic block. Follow the
                // unconditional prefix to the decision instead of relying on block order.
                val prefix =
                    generateSequence(blocks.first()) { block ->
                        val jump = block.instructions.last() as? Instruction.Jump
                        jump?.let { app.blocks[it.target.value.toInt()] }
                    }.take(blocks.size).toList()
                assertTrue(prefix.last().instructions.last() is Instruction.Branch)
                assertEquals(!moved, prefix.any { block -> block.instructions.any { it is Instruction.NewObject } })
            }
        }
    }

    @Test
    fun `borrowed mutable records scalarize across branches and helpers within budget`() {
        val helpers =
            """
            class PairOfInts(var x: Int, var y: Int)
            fun update(p: PairOfInts, n: Int): Int {
                val old = p.x
                if (n < 0) p.x += p.y else p.y = n + old
                return old + p.y
            }
            fun forward(p: PairOfInts, n: Int): Int = update(p, n)
            """.trimIndent()
        for (limit in listOf(0L, 1L, 65_536L)) {
            probe(
                source =
                    """
                    fun main() {
                        val point = PairOfInts(7, 11)
                        val alias = point
                        val old = point.x
                        alias.x += point.y + 1
                        val result = forward(alias, old)
                        val value = result + point.x + point.y
                    }
                    """.trimIndent(),
                additionalSource = helpers,
                maximumAutomaticExpansionNodes = limit,
            ) { main, _, diagnostics, artifact ->
                val app = assertNotNull(artifact, diagnostics.toString()).modules.single { it.kind == ModuleKind.APPLICATION }
                val optimized = limit == 65_536L
                assertEquals(!optimized, app.blocks.flatMap { it.instructions }.any { it is Instruction.NewObject })
                assertEquals(!optimized, "forward" in callNames(main))
                assertTrue(
                    ArtifactWriter.write(LibraryModuleLinker.link(artifact, emptyMap<String, Module>())) is ArtifactWriteResult.Success,
                )
            }
        }
    }

    @Test
    fun `scalar replacement retains objects with identity captures or initialization effects`() {
        probe(
            """
            class Point(var x: Int)
            class WithInit(val x: Int) { init { if (x == 0) { val failed = IntArray(-1) } } }
            class Custom(val x: Int) { val doubled: Int get() = x + x }
            fun consume(p: Point) = p.x
            fun main() {
                val escaped = Point(1)
                val result = consume(escaped)
                val captured = Point(2)
                val alias = captured
                val read = { alias.x }
                val mutable = Point(3)
                val writer = mutable
                writer.x = result
                val initialized = WithInit(read())
                val custom = Custom(4)
                val observed = Point(5)
                val other = observed
                val same = other === escaped
                val sum = mutable.x + initialized.x + custom.doubled + observed.x
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { _, _, diagnostics, artifact ->
            val linked = LibraryModuleLinker.link(assertNotNull(artifact, diagnostics.toString()), emptyMap<String, Module>())
            val app = linked.modules.single { it.kind == ModuleKind.APPLICATION }
            val types = allocatedTypes(app)
            assertEquals(3, types.count { it == "Point" })
            assertTrue("WithInit" in types && "Custom" in types)
        }
    }

    @Test
    fun `automatic leaf inlining preserves argument effects exceptions references and value results`() {
        probe(
            """
            fun verify(value: Boolean) { if (!value) { val failed = IntArray(1); val invalid = failed[2] } }
            class Counter(var value: Int)
            fun next(counter: Counter): Int { counter.value += 1; return counter.value }
            class Point(var x: Int, val y: Int) {
                fun square(): Int = x * x + y * y
            }
            fun combine(p: Point, amount: Int, unused: Int): Int = p.x + amount + amount
            fun adjust(p: Point, delta: Int): Int {
                val previous = p.x
                if (delta < 0) p.x += p.y else p.x = delta
                return previous + p.x
            }
            class Box(val child: Point)
            class PairBox(val a: Box, val b: Box)
            class MutableBox(var child: Point)
            object Sink { var value = Point(0, 0) }
            fun publish(counter: Counter, flag: Boolean): Int {
                val point = Point(y = next(counter), x = next(counter))
                point.x += 10
                if (flag) {
                    Sink.value = point
                    verify(Sink.value.x == 14 && Sink.value.y == 3)
                    Sink.value.x = 17
                    verify(point === Sink.value)
                    return point.x
                } else return point.x + point.y
            }
            fun choose(flag: Boolean): Point {
                val p = Point(2, 3)
                p.x += 5
                return if (flag) p else Point(p.y, p.x)
            }
            fun checkBranches() {
                val count = Counter(0)
                if (!(next(count) == 1 && (next(count) == 2 || next(count) == 9))) verify(false)
                verify(count.value == 2)
                var n = 0
                while (n < 4 && next(count) <= 6) {
                    n++
                    if (n == 2) continue
                }
                verify(n == 4 && count.value == 6)
                do { n-- } while (n > 0 && next(count) < 20)
                verify(n == 0 && count.value == 9)
                var caught = false
                try {
                    if (n > 0 && 5 / n > 1) verify(false)
                    if (n == 0 || 5 / n > 1) n++
                } catch (failure: Throwable) { caught = true }
                verify(!caught && n == 1)
                try {
                    while (true) {
                        if (n > 0 && 5 / (n - 1) > 0) break
                        break
                    }
                } catch (failure: Throwable) { caught = true }
                verify(caught)
            }
            fun graphValues() {
                val child = Point(2, 3)
                val root = PairBox(Box(child), Box(child))
                root.a.child.x = 9
                verify(root.b.child.x == 9 && child.x == 9)
                val box = MutableBox(child)
                val previous = box.child
                box.child = Point(4, 5)
                verify(previous === child && box.child !== previous && previous.x == 9)
                val counter = Counter(0)
                verify(publish(counter, false) == 13 && counter.value == 2 && Sink.value.x == 0)
                verify(publish(counter, true) == 17 && counter.value == 4 && Sink.value.x == 17)
                verify(choose(true).x == 7 && choose(false).y == 7)
            }
            fun scalarValues() {
                val counter = Counter(0)
                val p = Point(y = next(counter), x = next(counter))
                val first = p
                val second = first
                verify(counter.value == 2 && p.x == 2 && first.y == 1 && second.square() == 5)
                val q = Point(counter.value, next(counter))
                verify(q.x == 2 && q.y == 3 && q.square() == 13)
                val r = Point(next(counter), next(counter))
                verify(r.x == 4 && counter.value == 5)
                val wide = Point(50000, 1)
                verify(wide.square() == -1794967295)
                var failed = false
                try {
                    val invalid = Point(next(counter), 10 / (counter.value - 6))
                    verify(invalid.x == 6)
                } catch (failure: Throwable) { failed = true }
                verify(failed && counter.value == 6)
                verify(combine(p, next(counter), next(counter)) == 16 && counter.value == 8)
                verify(first.x + adjust(second, -1) + p.x == 10)
                verify(p.x == 3 && second.square() == 10)
                failed = false
                try { first.x = 1 / (counter.value - 8) } catch (failure: Throwable) { failed = true }
                verify(failed && p.x == 3)
                verify(adjust(first, 9) == 12 && second.x == 9)
            }
            fun twice(value: Int): Int = value + value
            fun first(value: Int, ignored: Int): Int = value
            fun digits(first: Int, second: Int): Int = first * 10 + second
            fun divide(first: Int, second: Int): Int = first / second
            value class PairValue(val x: Double, val y: Double) {
                operator fun plus(other: PairValue): PairValue = PairValue(x + other.x, y + other.y)
            }
            open class Base { open fun value(): Int = 1 }
            class Child: Base() { override fun value(): Int = 2 }
            object Initialized { var count = 3; fun value(): Int = count }
            fun main() {
                val counter = Counter(0)
                scalarValues()
                graphValues()
                checkBranches()
                verify(twice(next(counter)) == 2 && counter.value == 1)
                verify(first(next(counter), next(counter)) == 2 && counter.value == 3)
                verify(digits(second = next(counter), first = next(counter)) == 54 && counter.value == 5)
                val retained = ::twice
                verify(retained(6) == 12)
                val pair = PairValue(1.0, 2.0) + PairValue(3.0, 4.0)
                verify(pair.x == 4.0 && pair.y == 6.0)
                val base: Base = Child()
                verify(base.value() == 2 && Initialized.value() == 3)
                var caught = false
                try { divide(next(counter), 0) } catch (failure: Throwable) { caught = true }
                verify(caught && counter.value == 6)
                val completed = IntArray(-1)
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val names = callNames(main)
            assertTrue(names.none { it in setOf("twice", "first", "digits", "divide") }, names.toString())
            assertTrue("value" in names, "dispatch and object initialization must remain calls")
            val linked = LibraryModuleLinker.link(assertNotNull(artifact), emptyMap<String, Module>())
            val encoded = ArtifactWriter.write(linked)
            assertTrue(encoded is ArtifactWriteResult.Success, encoded.toString())
            System.getProperty("compukter.vm.smallInliningArtifact")?.let { output ->
                val path = Path.of(output)
                Files.createDirectories(path.parent)
                Files.write(path, encoded.bytes)
            }
        }
    }

    @Test
    fun `automatic inlining budget falls back without rejecting recursion defaults or generic functions`() {
        probe(
            """
            fun twice(value: Int): Int = value + value
            fun recursive(value: Int): Int = if (value == 0) 0 else recursive(value - 1)
            fun defaulted(value: Int = 3): Int = value + value
            fun <T> identity(value: T): T = value
            fun main() { val result = twice(identity(defaulted())) + recursive(2) }
            """.trimIndent(),
            maximumAutomaticExpansionNodes = 0,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertTrue(callNames(main).containsAll(listOf("twice", "recursive", "defaulted", "identity")))
            assertNotNull(artifact)
        }
    }

    private fun callNames(function: IrSimpleFunction): List<String> {
        val names = mutableListOf<String>()
        function.accept(
            object : IrVisitorVoid() {
                override fun visitElement(element: IrElement) {
                    element.acceptChildren(this, null)
                }

                override fun visitCall(expression: IrCall) {
                    names +=
                        expression.symbol.owner.name
                            .asString()
                    super.visitCall(expression)
                }
            },
            null,
        )
        return names
    }

    @Test
    fun `automatic inlining retains source coordinates across project files`() {
        probe(
            source = "fun main() { val value = doubled(7) }",
            additionalSource = "fun doubled(value: Int): Int = value + value",
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertTrue("doubled" !in callNames(main))
            val application = assertNotNull(artifact).modules.single { it.kind == ModuleKind.APPLICATION }
            val mainId = application.functions.indexOfFirst { application.strings[it.name.value.toInt()].toString() == "main" }
            val entries = application.debug.filter { it.function.value.toInt() == mainId }
            assertTrue(entries.any { it.sourcePath.toString() == "project/Other.kt" && it.sourceLine == 1u })
            assertTrue(entries.any { it.sourcePath.toString() == "project/Main.kt" && it.sourceLine == 1u })
        }
    }

    @Test
    fun `automatic inlining skips excess candidates within a shared expansion budget`() {
        probe(
            source =
                """
                fun first(value: Int): Int = value + value
                fun second(value: Int): Int = value + value
                fun main() { val result = first(1) + first(2) + second(3) }
                """.trimIndent(),
            maximumAutomaticExpansionNodes = 60,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertTrue("first" !in callNames(main))
            assertTrue("second" in callNames(main))
            assertNotNull(artifact)
        }
    }

    @Test
    fun `automatic inlining preserves canonical handlers even with admitted platform source`() {
        probe(
            source = "import probe.identity\nfun main() { val value = identity(3) }",
            librarySource = "package probe\nfun identity(value: Int): Int = value + 99",
            trustedLibrary = true,
            admitTrustedSourceBodies = true,
            canonicalIdentity = true,
        ) { main, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertTrue("identity" in callNames(main))
            assertTrue(
                assertNotNull(
                    artifact,
                ).modules.flatMap { it.blocks }.flatMap { it.instructions }.any { it is Instruction.CapabilityCallSync },
            )
        }
    }

    @Test
    fun `all primitive operators preserve narrow signed unsigned and nominal semantics`() {
        probe(
            """
            fun check(value: Boolean) { if (!value) { val failed = IntArray(-1) } }
            fun <T> identity(value: T): T = value
            fun uintValue(): UInt = 4294967295u
            fun ulongValue(): ULong = 18446744073709551615uL
            class Counter(var effects: Int)
            fun effect(counter: Counter, value: Boolean): Boolean { counter.effects++; return value }
            fun signedNarrow() {
                var byte: Byte = 127
                byte++
                check(byte == (-128).toByte())
                byte--
                check(byte == 127.toByte())
            }
            fun shortArithmetic() {
                val byte: Byte = 127
                var short: Short = 32767
                short++
                check(short == (-32768).toShort())
                check(+byte == 127 && -short == 32768)
                check((byte + short).toLong() == -32641L)
            }
            fun conversions() {
                val maxByte: UByte = 255u
                val maxShort: UShort = 65535u
                check(maxByte.toInt() == 255 && maxShort.toInt() == 65535)
                check(255.toUByte().toInt() == 255)
                check((-1).toUShort().toInt() == 65535)
                check(65536.toShort().toInt() == 0)
                check(uintValue().toLong() == 4294967295L)
                check((-1).toULong() == ulongValue())
            }
            fun unsignedArithmetic() {
                check(uintValue() / 2u == 2147483647u)
                check(ulongValue() / 2uL == 9223372036854775807uL)
            }
            fun unsignedOrdering() {
                check(uintValue() > 0u)
                check(ulongValue() > uintValue())
                check(uintValue().compareTo(ulongValue()) == -1)
                check((uintValue() shr 31) == 1u)
                check((ulongValue() shr 63) == 1uL)
            }
            fun characterAndBoolean() {
                check(0u.toUByte().inv() == 255u.toUByte())
                var narrow = 255u.toUByte()
                narrow++
                check(narrow == 0u.toUByte())
                var char = 'a'
                check(char.code == 97)
                check(char + 2 == 'c' && char - 1 == '`' && 'c' - char == 2)
                char++
                check(char == 'b')
                val counter = Counter(0)
                check((effect(counter, false) and effect(counter, true)) == false)
                check(counter.effects == 2)
                check((true or false) && (true xor false) && !(true xor true))
            }
            fun nominalAndText() {
                val boxedByte: Any = identity(127.toByte())
                val boxedUInt: Any = identity(uintValue())
                check(boxedByte is Byte && (boxedByte is Int) == false)
                check(boxedUInt is UInt && (boxedUInt is Int) == false)
                check((boxedUInt as UInt).toLong() == 4294967295L)
                check("${'$'}{uintValue()}" == "4294967295")
                check("${'$'}{ulongValue()}" == "18446744073709551615")
            }
            fun nullableFloating() {
                val float: Float? = Float.NaN
                val double: Double? = Double.NaN
                check((float == float) == false)
                check((double == double) == false)
                val boxedFloat: Any = Float.NaN
                val boxedDouble: Any = Double.NaN
                check(boxedFloat.equals(Float.NaN))
                check(boxedDouble.equals(Double.NaN))
            }
            fun booleanArrays() {
                val empty = BooleanArray(2)
                check(empty.size == 2 && empty[0] == false)
                var calls = 0
                val array = BooleanArray(3) { index -> check(index == calls); calls++; index == 1 }
                check(calls == 3 && array[1] == true)
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = true
                check(array[0] == true)
                val factory = booleanArrayOf(true, false)
                check(factory.size == 2 && factory[0] == true && factory[1] == false)
            }
            fun byteArrays() {
                val empty = ByteArray(2)
                check(empty.size == 2 && empty[0] == 0.toByte())
                var calls = 0
                val array = ByteArray(3) { index -> check(index == calls); calls++; (index - 2).toByte() }
                check(calls == 3 && array[1] == (-1).toByte())
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = (-1).toByte()
                check(array[0] == (-1).toByte())
                val factory = byteArrayOf((-1).toByte(), 0.toByte())
                check(factory.size == 2 && factory[0] == (-1).toByte() && factory[1] == 0.toByte())
            }
            fun shortArrays() {
                val empty = ShortArray(2)
                check(empty.size == 2 && empty[0] == 0.toShort())
                var calls = 0
                val array = ShortArray(3) { index -> check(index == calls); calls++; (index - 2).toShort() }
                check(calls == 3 && array[1] == (-1).toShort())
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = (-1).toShort()
                check(array[0] == (-1).toShort())
                val factory = shortArrayOf((-1).toShort(), 0.toShort())
                check(factory.size == 2 && factory[0] == (-1).toShort() && factory[1] == 0.toShort())
            }
            fun charArrays() {
                val empty = CharArray(2)
                check(empty.size == 2 && empty[0] == '\u0000')
                var calls = 0
                val array = CharArray(3) { index -> check(index == calls); calls++; 'a' + index }
                check(calls == 3 && array[1] == 'b')
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = 'b'
                check(array[0] == 'b')
                val factory = charArrayOf('b', '\u0000')
                check(factory.size == 2 && factory[0] == 'b' && factory[1] == '\u0000')
            }
            fun intArrays() {
                val empty = IntArray(2)
                check(empty.size == 2 && empty[0] == 0)
                var calls = 0
                val array = IntArray(3) { index -> check(index == calls); calls++; index - 2 }
                check(calls == 3 && array[1] == -1)
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = -1
                check(array[0] == -1)
                val factory = intArrayOf(-1, 0)
                check(factory.size == 2 && factory[0] == -1 && factory[1] == 0)
            }
            fun longArrays() {
                val empty = LongArray(2)
                check(empty.size == 2 && empty[0] == 0L)
                var calls = 0
                val array = LongArray(3) { index -> check(index == calls); calls++; index.toLong() - 2L }
                check(calls == 3 && array[1] == -1L)
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = -1L
                check(array[0] == -1L)
                val factory = longArrayOf(-1L, 0L)
                check(factory.size == 2 && factory[0] == -1L && factory[1] == 0L)
            }
            fun floatArrays() {
                val empty = FloatArray(2)
                check(empty.size == 2 && empty[0] == 0.0f)
                var calls = 0
                val array = FloatArray(3) { index -> check(index == calls); calls++; index.toFloat() - 2.0f }
                check(calls == 3 && array[1] == -1.0f)
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = -1.0f
                check(array[0] == -1.0f)
                val factory = floatArrayOf(-1.0f, 0.0f)
                check(factory.size == 2 && factory[0] == -1.0f && factory[1] == 0.0f)
            }
            fun doubleArrays() {
                val empty = DoubleArray(2)
                check(empty.size == 2 && empty[0] == 0.0)
                var calls = 0
                val array = DoubleArray(3) { index -> check(index == calls); calls++; index.toDouble() - 2.0 }
                check(calls == 3 && array[1] == -1.0)
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = -1.0
                check(array[0] == -1.0)
                val factory = doubleArrayOf(-1.0, 0.0)
                check(factory.size == 2 && factory[0] == -1.0 && factory[1] == 0.0)
            }
            fun ubyteArrays() {
                val empty = UByteArray(2)
                check(empty.size == 2 && empty[0] == 0u.toUByte())
                var calls = 0
                val array = UByteArray(3) { index -> check(index == calls); calls++; (index + 254).toUByte() }
                check(calls == 3 && array[1] == 255u.toUByte())
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = 255u.toUByte()
                check(array[0] == 255u.toUByte())
                val factory = ubyteArrayOf(255u.toUByte(), 0u.toUByte())
                check(factory.size == 2 && factory[0] == 255u.toUByte() && factory[1] == 0u.toUByte())
            }
            fun ushortArrays() {
                val empty = UShortArray(2)
                check(empty.size == 2 && empty[0] == 0u.toUShort())
                var calls = 0
                val array = UShortArray(3) { index -> check(index == calls); calls++; (index + 65534).toUShort() }
                check(calls == 3 && array[1] == 65535u.toUShort())
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = 65535u.toUShort()
                check(array[0] == 65535u.toUShort())
                val factory = ushortArrayOf(65535u.toUShort(), 0u.toUShort())
                check(factory.size == 2 && factory[0] == 65535u.toUShort() && factory[1] == 0u.toUShort())
            }
            fun uintArrays() {
                val empty = UIntArray(2)
                check(empty.size == 2 && empty[0] == 0u)
                var calls = 0
                val array = UIntArray(3) { index -> check(index == calls); calls++; index.toUInt() + 4294967294u }
                check(calls == 3 && array[1] == 4294967295u)
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = 4294967295u
                check(array[0] == 4294967295u)
                val factory = uintArrayOf(4294967295u, 0u)
                check(factory.size == 2 && factory[0] == 4294967295u && factory[1] == 0u)
            }
            fun ulongArrays() {
                val empty = ULongArray(2)
                check(empty.size == 2 && empty[0] == 0uL)
                var calls = 0
                val array = ULongArray(3) { index -> check(index == calls); calls++; index.toULong() + 18446744073709551614uL }
                check(calls == 3 && array[1] == 18446744073709551615uL)
                var visited = 0
                for (value in array) { check(value == array[visited]); visited++ }
                check(visited == 3)
                array[0] = 18446744073709551615uL
                check(array[0] == 18446744073709551615uL)
                val factory = ulongArrayOf(18446744073709551615uL, 0uL)
                check(factory.size == 2 && factory[0] == 18446744073709551615uL && factory[1] == 0uL)
            }
            fun main() {
                booleanArrays()
                byteArrays()
                shortArrays()
                charArrays()
                intArrays()
                longArrays()
                floatArrays()
                doubleArrays()
                ubyteArrays()
                ushortArrays()
                uintArrays()
                ulongArrays()
                nullableFloating()
                signedNarrow()
                shortArithmetic()
                conversions()
                unsignedArithmetic()
                unsignedOrdering()
                characterAndBoolean()
                nominalAndText()
            }
            """.trimIndent(),
        ) { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val admitted = assertNotNull(artifact)
            val instructions = admitted.modules.flatMap { it.blocks }.flatMap { it.instructions }
            assertTrue(
                instructions.any {
                    it is Instruction.Divide &&
                        it.type == ru.lazyhat.compukters.compiler.artifact.model.ScalarValueType.U32
                },
            )
            assertTrue(
                instructions.any {
                    it is Instruction.Divide &&
                        it.type == ru.lazyhat.compukters.compiler.artifact.model.ScalarValueType.U64
                },
            )
            assertTrue(
                instructions.any {
                    it is Instruction.StringValueOf &&
                        it.type == ru.lazyhat.compukters.compiler.artifact.model.StringValueType.U64
                },
            )
            val linked = LibraryModuleLinker.link(admitted, emptyMap<String, Module>())
            val encoded = ArtifactWriter.write(linked)
            assertTrue(encoded is ArtifactWriteResult.Success, encoded.toString())
            System.getProperty("compukter.vm.primitivesArtifact")?.let { output ->
                val bytes = encoded.bytes
                Path.of(output).also { Files.createDirectories(it.parent) }.let { Files.write(it, bytes) }
            }
        }
    }

    @Test
    fun `runtime import slots and signatures match the canonical exports`() {
        probe("fun main() { val answer = 42 }") { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val modules = assertNotNull(artifact).modules
            val app = modules.single { it.kind == ModuleKind.APPLICATION }
            val runtime = modules.single { it.kind == ModuleKind.LIBRARY }
            val exports = runtime.exports.associateBy { runtime.strings[it.name.value.toInt()].toString() }
            val expected = requireNotNull(javaClass.getResource("/runtime-imports.txt")).readText().lines().filter { it.isNotBlank() }
            val actual = app.imports.map { "${it.kind} ${app.strings[it.targetName.value.toInt()]}" }
            assertEquals(expected, actual)

            fun exportedType(ref: TypeRef): TypeRef {
                val imported = app.imports[(ref as TypeRef.Imported).id.value.toInt()]
                val name = app.strings[imported.targetName.value.toInt()].toString()
                val target = exports.getValue(name)
                assertEquals(SymbolKind.TYPE, target.kind, name)
                return target.signature
            }

            fun relocate(value: ValueType): ValueType = if (value is ValueType.Ref) value.copy(type = exportedType(value.type)) else value

            for (record in app.imports) {
                val name = app.strings[record.targetName.value.toInt()].toString()
                val target = exports.getValue(name)
                assertEquals(modules.indexOf(runtime), record.targetModule.value.toInt(), name)
                assertEquals(target.kind, record.kind, name)
                val index = target.localSymbol.toInt()
                when (target.kind) {
                    SymbolKind.TYPE -> {
                        assertEquals(
                            name,
                            runtime.strings[
                                runtime.types[index]
                                    .name.value
                                    .toInt(),
                            ].toString(),
                        )
                    }

                    SymbolKind.FIELD -> {
                        val field = runtime.fields[index]
                        assertEquals(target.signature, field.owner, name)
                        assertEquals(name, runtime.strings[field.name.value.toInt()].toString())
                    }

                    SymbolKind.FUNCTION -> {
                        val function = runtime.functions[index]
                        val owner = runtime.types[(function.owner as TypeRef.Local).id.value.toInt()]
                        assertEquals(target.signature, function.signature, name)
                        assertEquals(name, "${runtime.strings[owner.name.value.toInt()]}.${runtime.strings[function.name.value.toInt()]}")
                    }
                }
                when (val signature = record.expectedSignature) {
                    is TypeRef.Imported -> {
                        assertEquals(target.signature, exportedType(signature), name)
                    }

                    is TypeRef.Local -> {
                        val required = app.types[signature.id.value.toInt()] as NominalType.Function
                        val provided = runtime.types[(target.signature as TypeRef.Local).id.value.toInt()] as NominalType.Function
                        assertEquals(provided.suspending, required.suspending, name)
                        assertEquals(provided.parameters, required.parameters.map(::relocate), name)
                        assertEquals(provided.result, relocate(required.result), name)
                    }
                }
            }
        }
    }

    @Test
    fun `primitive nullable signatures preserve nominal boxes for every scalar register kind`() {
        probe(
            """
            fun boxedBoolean(value: Boolean?): Any? = value
            fun boxedLong(value: Long?): Any? = value
            fun boxedFloat(value: Float?): Any? = value
            fun boxedDouble(value: Double?): Any? = value
            fun boxedChar(value: Char?): Any? = value
            fun boxedInt(value: Int?): Any? = value
            fun main() {
                val boolean = boxedBoolean(true) as Boolean
                val long = boxedLong(1L) as Long
                val float = boxedFloat(1.0F) as Float
                val double = boxedDouble(1.0) as Double
                val char = boxedChar('x') as Char
                val int = boxedInt(1) as Int
            }
            """.trimIndent(),
        ) { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val runtime = assertNotNull(artifact).modules.single { it.kind == ModuleKind.LIBRARY }
            val boxNames =
                runtime.fields
                    .filter {
                        !it.static &&
                            runtime.strings[it.name.value.toInt()].toString().endsWith(".<boxed-value>")
                    }.map { runtime.strings[it.name.value.toInt()].toString().substringBefore(".<boxed-value>") }
                    .toSet()
            assertEquals(GuestPrimitive.entries.map { it.qualifiedName }.toSet(), boxNames)
            for (primitive in GuestPrimitive.entries) {
                val array =
                    runtime.types[
                        primitive.array.local.id.value
                            .toInt(),
                    ] as ru.lazyhat.compukters.compiler.artifact.model.NominalType.Array
                assertEquals(primitive.scalar, array.element)
                assertEquals(primitive.arrayStorage, array.storage)
                val box =
                    runtime.types[
                        primitive.box.local.id.value
                            .toInt(),
                    ] as ru.lazyhat.compukters.compiler.artifact.model.NominalType.Class
                assertEquals(primitive.payload.local.id.value, box.fieldStart)
            }
        }
    }

    @Test
    fun `source maps distinguish user callers across project files`() {
        probe(
            source = "fun main() { outer() }\nfun outer() { Worker().allocate() }",
            additionalSource = "class Worker {\n    fun allocate() { val values = IntArray(100000) }\n}",
        ) { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val entries = assertNotNull(artifact).modules.flatMap { it.debug }
            assertTrue(entries.any { it.sourcePath.toString() == "project/Main.kt" && it.sourceLine == 1u })
            assertTrue(entries.any { it.sourcePath.toString() == "project/Main.kt" && it.sourceLine == 2u })
            assertTrue(entries.any { it.sourcePath.toString() == "project/Other.kt" && it.sourceLine == 2u })
        }
    }

    @Test
    fun `debug boundaries preserve nested call sites and source library coordinates`() {
        probe(
            source = "import probe.helper\nfun main() { helper(1 + 2) }",
            librarySource = "package probe\nfun helper(value: Int): Int { return value + 1 }",
            maximumAutomaticExpansionNodes = 0,
        ) { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val mapped =
                assertNotNull(artifact).modules.flatMap { module ->
                    module.debug.map { entry -> module to entry }
                }
            val call =
                mapped
                    .single { (module, entry) ->
                        entry.sourcePath.toString() == "project/Main.kt" &&
                            module.blocks[entry.block.value.toInt()].instructions[entry.instruction.toInt()] is Instruction.Call
                    }.second
            assertEquals(2u, call.sourceLine)
            assertEquals(14u, call.sourceColumn)
            assertTrue(
                mapped.any { (_, entry) ->
                    entry.sourcePath.toString() == "platform/probe/library/Library.kt" &&
                        entry.sourceLine == 2u
                },
            )
        }
    }

    @Test
    fun `common inliner expands direct and generic callbacks using Guest builtins`() {
        probe(
            """
            inline fun apply(value: Int, block: (Int) -> Int): Int = block(value)
            inline fun <T, R> transform(value: T, block: (T) -> R): R = block(value)
            fun main() {
                val first = apply(3) { it + 2 }
                val second = transform(first) { it * 2 }
                val third = transform(5000000000L) { it + 2L }
                val fourth = transform(true) { !it }
            }
            """.trimIndent(),
        ) { _, facts, diagnostics, artifact ->
            assertEquals(0, facts.lambdas)
            assertEquals(0, facts.richReferences)
            assertEquals(0, facts.inlineCalls)
            assertTrue(facts.blocks.isNotEmpty())
            assertTrue(!facts.erasedGenericValue, "specialized inline inputs must retain concrete types")
            val application = assertNotNull(artifact).modules.single { it.kind == ModuleKind.APPLICATION }
            val mainBlocks =
                application.blocks.filter { block ->
                    val function = application.functions[block.owner.value.toInt()]
                    application.strings[function.name.value.toInt()].toString() == "main"
                }
            assertTrue(mainBlocks.isNotEmpty())
            assertEquals(
                0,
                mainBlocks.flatMap { it.instructions }.count { it is Instruction.NewObject },
                "inlined scalar callbacks in main must not allocate boxes or closures",
            )
            assertTrue(facts.returns.any { it.returnTargetSymbol.owner is IrReturnableBlock })
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertNotNull(artifact)
        }
    }

    @Test
    fun `common inliner preserves local and non-local return targets and mutable captures`() {
        probe(
            """
            inline fun apply(value: Int, block: (Int) -> Int): Int = block(value)
            fun early(): Int {
                return apply(3) { return 7 }
            }
            fun main() {
                var bias = 1
                val first = apply(3) { value -> bias = bias + value; bias }
                val second = apply(first) label@{ value -> if (value > 0) return@label 9; 0 }
                val third = early()
            }
            """.trimIndent(),
        ) { _, facts, diagnostics, artifact ->
            assertEquals(0, facts.lambdas)
            assertEquals(0, facts.richReferences)
            assertEquals(0, facts.inlineCalls)
            assertTrue(facts.returns.any { it.returnTargetSymbol.owner is IrReturnableBlock })
            assertTrue(facts.biasWrites > 0, "inlining must preserve captured local writes")
            assertTrue(facts.nonLocalReturn, "return 7 must still target early(), not an inline block")
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertNotNull(artifact)
        }
    }

    @Test
    fun `common inliner resolves source-library bodies and preserves array loop origins`() {
        probe(
            source =
                """
                import probe.foldAll
                fun main() {
                    val result = foldAll(intArrayOf(1, 2), 0) { sum, value -> sum + value }
                }
                """.trimIndent(),
            librarySource =
                """
                package probe
                inline fun <T> identity(value: T, block: (T) -> T): T = block(value)
                inline fun <T> foldAll(values: IntArray, initial: T, operation: (T, Int) -> T): T {
                    var result = identity(initial) { it }
                    for (value in values) result = operation(result, value)
                    return result
                }
                """.trimIndent(),
        ) { _, facts, diagnostics, artifact ->
            assertEquals(0, facts.lambdas)
            assertEquals(0, facts.richReferences)
            assertEquals(0, facts.inlineCalls)
            assertEquals(1, facts.forLoops)
            assertTrue(facts.blocks.isNotEmpty())
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertNotNull(artifact)
        }
    }

    @Test
    fun `inline blocks emit executable nested local non-local Unit and wide results`() {
        probe(
            """
            class Box(var value: Int)
            fun next(box: Box): Int { box.value += 1; return box.value }
            fun verify(value: Boolean) {
                if (!value) { val zero = 0; val failure = 1 / zero }
            }
            inline fun apply(value: Int, block: (Int) -> Int): Int = block(value)
            inline fun <T, R> transform(value: T, block: (T) -> R): R = block(value)
            inline fun <T, R> forward(value: T, block: (T) -> R): R = transform(value, block)
            inline fun keep(noinline block: () -> Int): () -> Int = block
            inline fun <T> genericWrap(crossinline block: () -> T): () -> T = { block() }
            inline fun wrap(crossinline block: () -> Int): () -> Int = { block() + 1 }
            fun independent(initial: Int): () -> Int { var count = initial; return { count += 1; count } }
            fun addOne(value: Int): Int = value + 1
            inline fun decide(block: () -> Boolean): Boolean = block()
            fun statementCondition(): Int { if (decide { return 7 }) return 1; return 0 }
            fun valueCondition(): Int { val value = if (decide { return 8 }) 1 else 0; return value }
            fun laterCondition(first: Boolean): Int = when {
                first -> 3
                decide { return 7 } -> 2
                else -> 0
            }
            fun loopCondition(): Int { while (decide { return 9 }) {} ; return 0 }
            inline fun Int.scale(block: (Int) -> Int): Int = block(this)
            inline fun defaultCall(value: Int = 3, block: (Int) -> Int = { it + 1 }): Int = block(value)
            inline fun callable(value: Int): Int = apply(value) { if (it > 0) return 7; 0 }
            class Initialized(val seed: Int) { val value = transform(seed) { it + 1 } }
            inline fun effect(block: () -> Unit) { block() }
            inline fun terminal(block: () -> Nothing): Nothing = block()
            inline fun wide(value: Long, block: (Long) -> Long): Long = block(value)
            inline fun reference(value: Box, block: (Box) -> Box): Box = block(value)
            inline fun nullable(block: () -> Int?): Int? = block()
            inline fun fold(values: IntArray, initial: Int, block: (Int, Int) -> Int): Int {
                var result = initial
                for (value in values) result = block(result, value)
                return result
            }
            fun early(): Int {
                val value = forward(2) { if (it > 0) return 9; 3 }
                return value + 100
            }
            fun both(flag: Boolean): Int = apply(2) { if (flag) return 11 else return 12 }
            fun fromNothing(): Int { terminal { return 17 } }
            fun genericNothing(): Int { forward(2) { return 23 } }
            fun nestedBoth(flag: Boolean): Int =
                if (flag) apply(2) { return 21 } else apply(3) { return 22 }
            fun nested(): Int = apply(1) outer@{ first ->
                val second = apply(2) { if (it > 0) return@outer 7; 5 }
                first + second
            }
            fun main() {
                val counter = Box(0)
                verify(apply(next(counter)) { it + it } == 2)
                verify(counter.value == 1)
                verify(transform(3) { it + 2 } == 5)
                verify(forward(5000000000L) { it + 2L } == 5000000002L)
                verify(forward(true) { !it } == false)
                verify(forward<Int?, Int?>(null) { it } == null)
                verify(forward<Int?, Int?>(4) { it } == 4)
                verify(forward(counter) { it } === counter)
                verify(forward(3) label@{ if (it > 0) return@label 8; 0 } == 8)
                var bias = 1
                verify(apply(3) { bias += it; bias } == 4)
                verify(bias == 4)
                verify(apply(3) label@{ if (it == 3) return@label 7; 9 } == 7)
                verify(early() == 9)
                verify(both(true) == 11)
                verify(both(false) == 12)
                verify(nested() == 7)
                verify(nestedBoth(true) == 21)
                verify(nestedBoth(false) == 22)
                verify(fromNothing() == 17)
                verify(genericNothing() == 23)
                effect { bias += 1; return@effect }
                verify(bias == 5)
                effect { bias += 1 }
                effect { if (bias > 0) return@effect; bias = 99 }
                verify(bias == 6)
                forward(2) { bias += it }
                verify(bias == 8)
                verify(wide(5000000000L) { it + 2L } == 5000000002L)
                val box = Box(1)
                val returned = reference(box) { it.value = 8; it }
                verify(returned === box && box.value == 8)
                verify(nullable { null } == null)
                verify(nullable { 4 } == 4)
                verify(fold(intArrayOf(1, 2, 3), 0) { sum, value -> sum + value } == 6)
                verify(fold(intArrayOf(), 17) { sum, value -> sum + value } == 17)
                var state = 1
                val stored = { state += 1; state }
                val alias = stored
                verify(alias === stored)
                verify(apply(0) { stored() } == 2)
                val retained = keep { state += 2; state }
                val escaped = wrap { state += 3; state }
                verify(retained() == 4)
                verify(escaped() == 8)
                verify(state == 7)
                val genericEscaped = genericWrap { state += 1; state }
                verify(genericEscaped() == 8)
                verify(stored() == 9)
                val firstCounter = independent(10)
                val secondCounter = independent(20)
                verify(firstCounter() == 11)
                verify(secondCounter() == 21)
                verify(firstCounter() == 12)
                val nested = keep {
                    val local = 2
                    val inner = { argument: Int -> local + argument + state }
                    inner(3)
                }
                verify(nested() == 14)
                val function = ::addOne
                verify(transform(4, function) == 5)
                verify(next(counter).scale { it + it } == 4)
                verify(counter.value == 2)
                verify(statementCondition() == 7 && valueCondition() == 8 && loopCondition() == 9)
                verify(laterCondition(true) == 3 && laterCondition(false) == 7)
                verify(defaultCall() == 4)
                verify(defaultCall(block = { it + 2 }) == 5)
                verify(Initialized(3).value == 4)
                val callableReference = ::callable
                verify(callableReference(3) == 7)
                // Rust expects this distinct trap only after every preceding assertion has executed.
                val completion = IntArray(-1)
            }
            """.trimIndent(),
            throughSharedEntry = true,
        ) { _, facts, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertTrue(facts.richReferences >= 7, "stored and escaping callbacks must remain managed")
            assertEquals(0, facts.inlineCalls)
            val linked = LibraryModuleLinker.link(assertNotNull(artifact), emptyMap<String, Module>())
            val encoded = ArtifactWriter.write(linked)
            assertTrue(encoded is ArtifactWriteResult.Success, encoded.toString())
            System.getProperty("compukter.vm.inlineBlocksArtifact")?.let { output ->
                val path = Path.of(output)
                Files.createDirectories(path.parent)
                Files.write(path, encoded.bytes)
            }
        }
    }

    @Test
    fun `unknown inline return targets produce located diagnostics`() {
        probe(
            source =
                """
                inline fun apply(block: () -> Int): Int = block()
                fun main() { val result = apply { 7 } }
                """.trimIndent(),
            invalidReturnTarget = true,
        ) { _, _, diagnostics, artifact ->
            assertEquals(null, artifact)
            assertTrue(diagnostics.single().message.contains("return target is outside"), diagnostics.toString())
        }
    }

    @Test
    fun `generic specialization reuses a concrete variant within the limit`() {
        probe(
            """
            inline fun <T> identity(value: T): T { var result = value; result = value; return result }
            fun main() { val a = identity(1); val b = identity(2) }
            """.trimIndent(),
            maximumVariants = 1,
        ) { _, facts, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertTrue(!facts.erasedGenericValue)
            assertEquals(0, facts.inlineCalls)
            assertNotNull(artifact)
        }
    }

    @Test
    fun `object and companion inline methods preserve typed receivers and discard templates`() {
        val source =
            """
            object Owner {
                var state = 1
                inline fun <T, R> transform(value: T, block: (T) -> R): R = block(value)
                inline fun bump(value: Int = state): Int = transform(value) { it + 1 }
                fun ordinary(): Int = transform(state) { it + 2 }
            }
            class Container {
                companion object {
                    inline fun <T> forward(value: T): T = Owner.transform(value) { it }
                }
            }
            fun main() {
                val alias = Owner
                val a = alias.bump()
                val b = Container.forward(2L)
                val c = Owner.ordinary()
                val retained: (Int) -> Int = alias::bump
                val d = retained(3)
            }
            """.trimIndent()
        for (shared in listOf(false, true)) {
            probe(source, throughSharedEntry = shared) { _, facts, diagnostics, artifact ->
                assertTrue(diagnostics.isEmpty(), diagnostics.toString())
                assertEquals(0, facts.inlineCalls)
                assertTrue(!facts.erasedGenericValue)
                assertNotNull(artifact)
            }
        }
    }

    @Test
    fun `trusted stateless object inline methods retain erased platform receivers`() {
        probe(
            source = "import probe.Owner\nfun main() { val result = Owner.apply(3) { it + 1 } }",
            librarySource = "package probe\nobject Owner { inline fun <T, R> apply(value: T, block: (T) -> R): R = block(value) }",
            throughSharedEntry = true,
            trustedLibrary = true,
            admitTrustedSourceBodies = true,
        ) { _, facts, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertEquals(0, facts.inlineCalls)
            assertNotNull(artifact)
        }
    }

    @Test
    fun `generic specialization rejects variant and nesting limits explicitly`() {
        val variants =
            assertFailsWith<IllegalArgumentException> {
                probe(
                    """
                    inline fun <T> identity(value: T): T = value
                    fun main() { val a = identity(1); val b = identity(2L) }
                    """.trimIndent(),
                    maximumVariants = 1,
                ) { _, _, _, _ -> error("limit must fail before emission") }
            }
        assertTrue(variants.message.orEmpty().contains("variant limit"))
        val depth =
            assertFailsWith<IllegalArgumentException> {
                probe(
                    """
                    inline fun <T> identity(value: T): T = value
                    inline fun <T> forward(value: T): T = identity(value)
                    fun main() { val a = forward(1) }
                    """.trimIndent(),
                    maximumDepth = 1,
                ) { _, _, _, _ -> error("limit must fail before emission") }
            }
        assertTrue(depth.message.orEmpty().contains("depth limit"))
    }

    @Test
    fun `inline preflight rejects generic recursive expansion explicitly`() {
        val recursion =
            assertFailsWith<IllegalArgumentException> {
                probe(
                    """
                    inline fun <T> recursive(value: T): T = recursive(value)
                    fun main() { val a = recursive(1) }
                    """.trimIndent(),
                ) { _, _, _, _ -> error("recursion must fail before emission") }
            }
        assertTrue(recursion.message.orEmpty().contains("recursive inline expansion"))
    }

    @Test
    fun `generic specialization rejects reified and member templates explicitly`() {
        val reified =
            assertFailsWith<IllegalArgumentException> {
                probe(
                    """
                    inline fun <reified T> identity(value: T): T = value
                    fun main() { val a = identity(1) }
                    """.trimIndent(),
                ) { _, _, _, _ -> error("unsupported shape must fail before emission") }
            }
        assertTrue(reified.message.orEmpty().contains("reified inline"))
        val member =
            assertFailsWith<IllegalArgumentException> {
                probe(
                    """
                    class Owner { inline fun <T> identity(value: T): T = value }
                    fun main() { val a = Owner().identity(1) }
                    """.trimIndent(),
                ) { _, _, _, _ -> error("unsupported shape must fail before emission") }
            }
        assertTrue(member.message.orEmpty().contains("top-level or object declaration"))
    }

    @Test
    fun `common inliner preserves stored noinline and escaping crossinline callbacks`() {
        probe(
            """
            inline fun apply(block: () -> Int): Int = block()
            inline fun keep(noinline block: () -> Int): () -> Int = block
            inline fun wrap(crossinline block: () -> Int): () -> Int = { block() + 1 }
            fun main() {
                var state = 1
                val stored = { state += 1; state }
                val first = apply(stored)
                val retained = keep { state += 2; state }
                val escaped = wrap { state += 3; state }
                val second = retained()
                val third = escaped()
            }
            """.trimIndent(),
        ) { _, facts, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            val instructions = assertNotNull(artifact).modules.flatMap { it.blocks }.flatMap { it.instructions }
            assertTrue(instructions.count { it is Instruction.NewObject } >= 3)
            assertTrue(facts.richReferences >= 3, "retained callbacks must remain managed function values")
        }
    }

    @Test
    fun `inline preflight rejects cycles exponential copies and cumulative call sites`() {
        val cycle =
            assertFailsWith<IllegalArgumentException> {
                probe(
                    """
                    inline fun first(): Int = second()
                    inline fun second(): Int = first()
                    fun main() { val value = first() }
                    """.trimIndent(),
                ) { _, _, _, _ -> error("cycle must fail before emission") }
            }
        assertTrue(cycle.message.orEmpty().contains("recursive inline expansion"))
        val expanding =
            buildString {
                append("inline fun f0(): Int = 1\n")
                for (i in 1..20) append("inline fun f$i(): Int = f${i - 1}() + f${i - 1}()\n")
                append("fun main() { val value = f20() }")
            }
        val work =
            assertFailsWith<IllegalArgumentException> {
                probe(expanding, maximumExpansionWork = 10_000) { _, _, _, _ -> error("work limit must fail before emission") }
            }
        assertTrue(work.message.orEmpty().contains("work limit"))
        val depth =
            assertFailsWith<IllegalArgumentException> {
                probe(
                    """
                    inline fun first(): Int = 1
                    inline fun second(): Int = first()
                    fun main() { val value = second() }
                    """.trimIndent(),
                    maximumExpansionDepth = 1,
                ) { _, _, _, _ -> error("depth must fail before emission") }
            }
        assertTrue(depth.message.orEmpty().contains("depth limit"))
        val repeated =
            "inline fun leaf(): Int = 1\nfun main() { " +
                (1..20).joinToString("; ") { "val a$it = leaf()" } + " }"
        val cumulative =
            assertFailsWith<IllegalArgumentException> {
                probe(repeated, maximumExpansionWork = 100) { _, _, _, _ -> error("cumulative limit must fail before emission") }
            }
        assertTrue(cumulative.message.orEmpty().contains("work limit"))
    }

    @Test
    fun `common inliner preserves generic escaping callbacks`() {
        probe(
            """
            inline fun <T> wrap(crossinline block: () -> T): () -> T = { block() }
            fun main() { var value = 1; val escaped = wrap { value += 1; value }; val result = escaped() }
            """.trimIndent(),
        ) { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertNotNull(artifact)
        }
    }

    @Test
    fun `inline preflight checks default expression dependencies before copying`() {
        val failure =
            assertFailsWith<IllegalArgumentException> {
                probe(
                    """
                    inline fun first(): Int = second()
                    inline fun second(value: Int = first()): Int = value
                    fun main() { val value = first() }
                    """.trimIndent(),
                ) { _, _, _, _ -> error("default cycle must fail before emission") }
            }
        assertTrue(failure.message.orEmpty().contains("recursive inline expansion"))
    }

    @Test
    fun `runtime references to generic inline templates retain signature rejection`() {
        probe(
            """
            inline fun <T> identity(value: T): T = value
            fun main() { val reference: (Int) -> Int = ::identity; val value = reference(3) }
            """.trimIndent(),
        ) { _, _, diagnostics, artifact ->
            assertEquals(null, artifact)
            assertTrue(diagnostics.any { it.message.contains("function reference signature") }, diagnostics.toString())
        }
    }

    @Test
    fun `production boundary rejects unavailable and unadmitted inline bodies with located diagnostics`() {
        probe(
            "inline fun apply(value: Int): Int = value\nfun main() { val result = apply(3) }",
            throughSharedEntry = true,
            bodyUnavailable = true,
        ) { _, _, diagnostics, artifact ->
            assertEquals(null, artifact)
            assertTrue(diagnostics.single().message.contains("unavailable"), diagnostics.toString())
            assertEquals(VirtualSourcePath.of("project/Main.kt"), diagnostics.single().path)
            assertNotNull(diagnostics.single().startUtf16)
        }
        probe(
            "import probe.identity\nfun main() { val result = identity(3) }",
            librarySource = "package probe\ninline fun identity(value: Int): Int = value + 99",
            throughSharedEntry = true,
            libraryAdmission = false,
        ) { _, _, diagnostics, artifact ->
            assertEquals(null, artifact)
            assertTrue(diagnostics.single().message.contains("admitted Guest source"), diagnostics.toString())
            assertEquals(VirtualSourcePath.of("project/Main.kt"), diagnostics.single().path)
        }
    }

    @Test
    fun `expanded library diagnostics retain original source ownership`() {
        probe(
            "import probe.identity\nfun main() { val result = identity(3) }",
            librarySource = "package probe\ninline fun identity(value: Int): Int { val unsupported = object {}; return value }",
            throughSharedEntry = true,
        ) { _, _, diagnostics, artifact ->
            assertEquals(null, artifact)
            assertEquals(VirtualSourcePath.of("platform/probe/library/Library.kt"), diagnostics.single().path)
            assertNotNull(diagnostics.single().startUtf16)
        }
    }

    @Test
    fun `source inline wrappers preserve canonical intrinsic symbols without blessing same named player functions`() {
        probe(
            "import probe.identity\ninline fun apply(value: Int): Int = identity(value)\nfun main() { val result = apply(3) }",
            librarySource = "package probe\ninline fun identity(value: Int): Int = value + 99",
            throughSharedEntry = true,
            trustedLibrary = true,
            canonicalIdentity = true,
        ) { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertTrue(
                assertNotNull(
                    artifact,
                ).modules.flatMap { it.blocks }.flatMap { it.instructions }.any { it is Instruction.CapabilityCallSync },
            )
        }
        probe(
            "package probe\ninline fun identity(value: Int): Int = value + 99\nfun main() { val result = identity(3) }",
            throughSharedEntry = true,
            canonicalIdentity = true,
        ) { _, _, diagnostics, artifact ->
            assertTrue(diagnostics.isEmpty(), diagnostics.toString())
            assertTrue(
                assertNotNull(artifact).modules.flatMap { it.blocks }.flatMap { it.instructions }.none {
                    it is Instruction.CapabilityCallSync ||
                        it is Instruction.CapabilityCallAsync
                },
            )
        }
    }

    private fun probe(
        source: String,
        librarySource: String? = null,
        additionalSource: String? = null,
        invalidReturnTarget: Boolean = false,
        throughSharedEntry: Boolean = false,
        libraryAdmission: Boolean = true,
        trustedLibrary: Boolean = false,
        admitTrustedSourceBodies: Boolean = false,
        canonicalIdentity: Boolean = false,
        bodyUnavailable: Boolean = false,
        maximumVariants: Int = 256,
        maximumDepth: Int = 64,
        maximumExpansionWork: Long = 1_000_000,
        maximumExpansionDepth: Int = 64,
        maximumAutomaticExpansionNodes: Long = 65_536,
        check: (IrSimpleFunction, InlineFacts, List<WorkerDiagnostic>, Artifact?) -> Unit,
    ) {
        val builtinsRoot = Path.of(checkNotNull(System.getProperty("compukters.guest.builtins")))
        val builtinsSources =
            Files.walk(builtinsRoot).use { paths ->
                paths
                    .filter { it.toString().endsWith(".kt") }
                    .sorted()
                    .map { path ->
                        PlatformSource(builtinsRoot.relativize(path).toString(), ImmutableBytes.of(Files.readAllBytes(path)))
                    }.toList()
            }
        CompuktersFirBuildEnvironment.create().use { environment ->
            val builtins = environment.compile(PlatformModuleId("kotlin", "builtins"), builtinsSources, emptyList())
            val library =
                librarySource?.let {
                    environment.compile(
                        PlatformModuleId("probe", "library"),
                        listOf(PlatformSource("Library.kt", ImmutableBytes.of(it.encodeToByteArray()))),
                        listOf(builtins),
                    )
                }
            val dependencies = listOfNotNull(builtins, library)
            val project =
                environment.compile(
                    PlatformModuleId("probe", "inline"),
                    listOfNotNull(
                        PlatformSource("Main.kt", ImmutableBytes.of(source.encodeToByteArray())),
                        additionalSource?.let { PlatformSource("Other.kt", ImmutableBytes.of(it.encodeToByteArray())) },
                    ),
                    dependencies,
                )
            val converted = CompuktersFir2IrPipeline.convert(dependencies + project)
            val file = converted.irModuleFragment.files.single { it.fileEntry.name.endsWith("Main.kt") }
            val before = InlineFacts(converted.pluginContext.irBuiltIns.anyNType).also { file.accept(it, null) }
            val foreign = file.declarations.filterIsInstance<IrSimpleFunction>().firstOrNull { it.name.asString() == "apply" }
            val diagnostics = mutableListOf<WorkerDiagnostic>()
            val identityModule = PlatformModuleId("probe", "library")
            val capability = PlatformCapabilityId("test", "inline", 1)
            val registry =
                if (canonicalIdentity) {
                    TrustedIntrinsicRegistry.create(
                        listOf(
                            TrustedIntrinsicRegistration(
                                TrustedIntrinsicKey(
                                    identityModule,
                                    CallableId(FqName("probe"), Name.identifier("identity")),
                                    CanonicalCallableSignature("fun(Int):Int"),
                                ),
                                CapabilityOperationHandler(capability, 0u, IntrinsicBlockingMode.NONE),
                            ),
                        ),
                    )
                } else {
                    null
                }
            val session =
                CompilationSession(
                    irSink = { _, _ -> },
                    diagnosticSink = { diagnostics += it },
                    sourcePaths =
                        converted.irModuleFragment.files
                            .filter {
                                it.fileEntry.name.endsWith("Main.kt") || it.fileEntry.name.endsWith("Other.kt") ||
                                    (libraryAdmission && it.fileEntry.name.endsWith("Library.kt"))
                            }.associate {
                                it.fileEntry.name to
                                    VirtualSourcePath.of(
                                        when {
                                            it === file -> "project/Main.kt"
                                            it.fileEntry.name.endsWith("Other.kt") -> "project/Other.kt"
                                            else -> "platform/probe/library/Library.kt"
                                        },
                                    )
                            },
                    trustedPlatformSourceModules =
                        if (trustedLibrary) {
                            converted.irModuleFragment.files.filter { it.fileEntry.name.endsWith("Library.kt") }.associate {
                                it.fileEntry.name to
                                    identityModule
                            }
                        } else {
                            emptyMap()
                        },
                    sourcePlatformPaths =
                        if (admitTrustedSourceBodies) setOf(VirtualSourcePath.of("platform/probe/library/Library.kt")) else emptySet(),
                    canonicalIntrinsicRegistry = registry,
                    selectedPlatformModules = if (canonicalIdentity) setOf(identityModule) else emptySet(),
                    capabilityShapes = if (canonicalIdentity) mapOf(capability to PlatformCapabilityShape(0, 1u)) else emptyMap(),
                )
            converted.irModuleFragment.files.removeAll {
                !it.fileEntry.name.endsWith(
                    "Main.kt",
                ) && !it.fileEntry.name.endsWith("Library.kt") && !it.fileEntry.name.endsWith("Other.kt")
            }
            if (bodyUnavailable) {
                file.declarations
                    .filterIsInstance<IrSimpleFunction>()
                    .first { it.isInline }
                    .body = null
            }
            if (!throughSharedEntry) {
                GuestInlineNormalization.lower(
                    converted.irModuleFragment,
                    converted.pluginContext,
                    session,
                    maximumVariants,
                    maximumDepth,
                    maximumExpansionWork,
                    maximumExpansionDepth,
                    maximumAutomaticExpansionNodes,
                )
            }
            val main = file.declarations.filterIsInstance<IrSimpleFunction>().single { it.name.asString() == "main" }

            fun collectFacts() =
                InlineFacts(converted.pluginContext.irBuiltIns.anyNType).also { facts ->
                    file.declarations
                        .filterIsInstance<IrSimpleFunction>()
                        .filterNot { it.isInline }
                        .forEach { it.accept(facts, null) }
                }
            if (invalidReturnTarget) {
                collectFacts().returns.first { it.returnTargetSymbol.owner is IrReturnableBlock }.returnTargetSymbol =
                    requireNotNull(foreign).symbol
            }
            val artifact = MinimalScriptLowering.lower(converted.irModuleFragment, converted.pluginContext, session)
            val facts = collectFacts()
            assertTrue(diagnostics.all { it.code == "UNSUPPORTED_IR" && it.path != null }, diagnostics.toString())
            check(main, facts, diagnostics, artifact)
            println(
                "inline probe: original nodes=${before.nodes}, executable expanded nodes=${facts.nodes}, " +
                    "blocks=${facts.blocks.size}, richReferences=${facts.richReferences}, diagnostics=$diagnostics",
            )
        }
    }
}

@OptIn(UnsafeDuringIrConstructionAPI::class)
private class InlineFacts(
    private val anyNullableType: IrType,
) : IrVisitorVoid() {
    val blocks = mutableListOf<IrReturnableBlock>()
    val returns = mutableListOf<IrReturn>()
    var nodes = 0
    var richReferences = 0
    var lambdas = 0
    var inlineCalls = 0
    var nonLocalReturn = false
    var erasedGenericValue = false
    var biasWrites = 0
    var forLoops = 0

    override fun visitElement(element: IrElement) {
        nodes += 1
        element.acceptChildren(this, null)
    }

    override fun visitVariable(declaration: IrVariable) {
        if (declaration.type == anyNullableType) erasedGenericValue = true
        super.visitVariable(declaration)
    }

    override fun visitSetValue(expression: IrSetValue) {
        if (expression.symbol.owner.name
                .asString() == "bias"
        ) {
            biasWrites += 1
        }
        super.visitSetValue(expression)
    }

    override fun visitBlock(expression: IrBlock) {
        if (expression.origin?.toString() == "FOR_LOOP") forLoops += 1
        super.visitBlock(expression)
    }

    override fun visitReturnableBlock(expression: IrReturnableBlock) {
        blocks += expression
        super.visitReturnableBlock(expression)
    }

    override fun visitReturn(expression: IrReturn) {
        returns += expression
        if ((expression.returnTargetSymbol.owner as? IrSimpleFunction)?.name?.asString() == "early" &&
            (expression.value as? IrConst)?.value == 7
        ) {
            nonLocalReturn = true
        }
        super.visitReturn(expression)
    }

    override fun visitRichFunctionReference(expression: IrRichFunctionReference) {
        richReferences += 1
        super.visitRichFunctionReference(expression)
    }

    override fun visitFunctionExpression(expression: IrFunctionExpression) {
        lambdas += 1
        super.visitFunctionExpression(expression)
    }

    override fun visitCall(expression: IrCall) {
        if (expression.symbol.owner.isInline) inlineCalls += 1
        super.visitCall(expression)
    }
}
