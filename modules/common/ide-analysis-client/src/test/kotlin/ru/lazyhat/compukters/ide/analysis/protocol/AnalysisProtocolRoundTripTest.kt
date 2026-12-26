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

package ru.lazyhat.compukters.ide.analysis.protocol

import ru.lazyhat.compukters.addon.api.AddonGuestApiBundleCodec
import ru.lazyhat.compukters.compiler.project.ProjectSnapshot
import ru.lazyhat.compukters.compiler.project.ProjectSource
import ru.lazyhat.compukters.compiler.worker.protocol.BinaryValue
import ru.lazyhat.compukters.compiler.worker.protocol.Hash256
import ru.lazyhat.compukters.compiler.worker.protocol.RequestId
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerLimits
import ru.lazyhat.compukters.ide.analysis.AnalysisModuleIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisProfileIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisQuery
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.AnalysisSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.CompletionCallablePresentation
import ru.lazyhat.compukters.ide.analysis.CompletionItem
import ru.lazyhat.compukters.ide.analysis.CompletionKind
import ru.lazyhat.compukters.ide.analysis.CompletionSymbol
import ru.lazyhat.compukters.ide.analysis.CompletionTextEdit
import ru.lazyhat.compukters.ide.analysis.CompletionTrigger
import ru.lazyhat.compukters.ide.analysis.DeclarationLocation
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.EditorDiagnostic
import ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity
import ru.lazyhat.compukters.ide.analysis.EditorExpressionInfo
import ru.lazyhat.compukters.ide.analysis.EditorParameterInfo
import ru.lazyhat.compukters.ide.analysis.EditorPresentationLimits
import ru.lazyhat.compukters.ide.analysis.ParameterInfoItem
import ru.lazyhat.compukters.ide.analysis.SemanticCategory
import ru.lazyhat.compukters.ide.analysis.SemanticToken
import ru.lazyhat.compukters.ide.analysis.SnapshotPresentation
import ru.lazyhat.compukters.ide.analysis.SnapshotPresentationAcceptance
import ru.lazyhat.compukters.ide.analysis.SourceLocation
import ru.lazyhat.compukters.ide.analysis.SourceSnapshotIdentity
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.platform.bundle.PlatformBundleCodec
import ru.lazyhat.compukters.platform.bundle.PlatformModule
import ru.lazyhat.compukters.platform.bundle.PlatformModuleId
import ru.lazyhat.compukters.platform.bundle.PlatformSource
import ru.lazyhat.compukters.worker.value.ImmutableBytes
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame

class AnalysisProtocolRoundTripTest {
    @Test
    fun `source edits reuse addon lengths and replacement bundles must validate again`() {
        val factory = AnalysisProtocolContext.Factory()
        val moduleId = PlatformModuleId("fixture", "api")
        val addonPath = VirtualSourcePath.kotlin("fixture/Api.kt")

        fun bundle(text: String): AdmittedAnalysisBundle {
            val module =
                PlatformModule(
                    moduleId,
                    "1.0.0",
                    emptyList(),
                    ImmutableBytes.of(byteArrayOf(1)),
                    null,
                    listOf(PlatformSource(addonPath.value, ImmutableBytes.of(text.encodeToByteArray()))),
                    emptyList(),
                    emptyList(),
                )
            val value =
                AddonGuestApiBundleCodec.assemble(
                    "fixture",
                    PlatformBundleCodec.SUPPORTED_PLATFORM_ABI,
                    module,
                    emptyList(),
                    emptyList(),
                )
            return AdmittedAnalysisBundle(
                AnalysisModuleIdentity("fixture", Hash256.of(value.identity.contentHash.toByteArray())),
                BinaryValue.of(AddonGuestApiBundleCodec.encode(value)),
            )
        }

        fun context(
            text: String,
            payload: AdmittedAnalysisBundle,
        ) = factory.create(
            snapshot(path().value to text),
            AdmittedAnalysisProfile(identity.profile, AdmittedAnalysisPlatform(hash(5), emptyList(), addonBundles = listOf(payload))),
            AnalysisLimits(),
        )
        val old = bundle("package fixture")
        val module = AnalysisModuleIdentity(moduleId.toString(), old.identity.hash)
        val lengths = context("a", old).platformSourceLengthsUtf16.getValue(module)
        val edited = context("abc", old)
        assertSame(lengths, edited.platformSourceLengthsUtf16.getValue(module))
        assertEquals(3, edited.requireSourceLengths().getValue(path()))
        val text = "package fixture\nclass Updated"
        val updated = bundle(text)
        assertFailsWith<IllegalArgumentException> { context("abc", AdmittedAnalysisBundle(old.identity, updated.content)) }
        val fresh = context("abc", updated).platformSourceLengthsUtf16
        assertEquals(setOf(AnalysisModuleIdentity(moduleId.toString(), updated.identity.hash)), fresh.keys)
        assertEquals(text.length, fresh.values.single().getValue(addonPath))
    }

    @Test
    fun `import fix query and bounded edits round trip`() {
        val query = AnalysisQuery.ImportFixes(identity, path(), 5)
        assertEquals(AnalysisQueryRequest(requestId, query), roundTrip(AnalysisQueryRequest(requestId, query), context))
        val item =
            ru.lazyhat.compukters.ide.analysis.ImportQuickFix(
                "sample.Box",
                CompletionTextEdit(EditorRange(0, 0), "import sample.Box\n\n"),
            )
        val value = AnalysisResult.ImportFixes.create(identity, EditorRange(4, 10), listOf(item), sourceLengths().getValue(path()))
        assertEquals(AnalysisQuerySuccess(requestId, value), roundTrip(AnalysisQuerySuccess(requestId, value), context.forQuery(query)))
        assertFailsWith<IllegalArgumentException> {
            AnalysisResult.ImportFixes.create(identity, EditorRange(4, 10), listOf(item, item), 10)
        }
        assertFailsWith<IllegalArgumentException> {
            AnalysisResult.ImportFixes.create(
                identity,
                EditorRange(4, 10),
                listOf(item.copy(edit = CompletionTextEdit(EditorRange(11, 11), "x"))),
                10,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            AnalysisMessageCodec.encode(
                AnalysisQuerySuccess(requestId, value),
                context.forQuery(AnalysisQuery.ExpressionInfo(identity, path(), 5)),
            )
        }
    }

    @Test
    fun `missing token at EOF survives a presentation round trip without inventing a character`() {
        val end = sourceLengths().getValue(path())
        val point = EditorDiagnostic(EditorDiagnosticSeverity.Error, "Missing token", path(), EditorRange(end, end))
        val value = SnapshotPresentation.create(identity, sourceLengths(), diagnostics = listOf(point))
        val message = AnalysisQuerySuccess(requestId, AnalysisResult.Presentation(identity, value))
        val decoded = assertIs<AnalysisQuerySuccess>(roundTrip(message, context.forQuery(AnalysisQuery.Presentation(identity, path()))))
        val presentation = assertIs<AnalysisResult.Presentation>(decoded.result)
        val active = assertIs<SnapshotPresentationAcceptance.Active>(presentation.value.accept(identity))
        assertEquals(point, active.diagnostics.single())
        assertFailsWith<IllegalArgumentException> {
            SnapshotPresentation.create(identity, sourceLengths(), diagnostics = listOf(point.copy(range = EditorRange(end + 1, end + 1))))
        }
    }

    @Test
    fun `diagnostic highlight round trips and rejects unknown kinds`() {
        val query = AnalysisQuery.Presentation(identity, path())
        val correlated = context.forQuery(query)
        for (highlight in ru.lazyhat.compukters.ide.analysis.EditorDiagnosticHighlight.entries) {
            val diagnostic = EditorDiagnostic(EditorDiagnosticSeverity.Error, "unknown symbol", path(), EditorRange(4, 10), highlight)
            val value = SnapshotPresentation.create(identity, sourceLengths(), diagnostics = listOf(diagnostic))
            val message = AnalysisQuerySuccess(requestId, AnalysisResult.Presentation(identity, value))
            val decoded = assertIs<AnalysisQuerySuccess>(roundTrip(message, correlated))
            val active =
                assertIs<SnapshotPresentationAcceptance.Active>(
                    assertIs<AnalysisResult.Presentation>(decoded.result).value.accept(identity),
                )
            assertEquals(diagnostic, active.diagnostics.single())
            val frame = AnalysisMessageCodec.encode(message, correlated)
            val invalid = frame.copy(payload = frame.payload.copyOf().also { it[it.size - 17] = 127 })
            val failure = assertFailsWith<AnalysisProtocolException> { AnalysisMessageCodec.decode(invalid, correlated) }
            assertEquals(AnalysisProtocolError.UnknownEnumValue, failure.error)
        }
        val frame = AnalysisMessageCodec.encode(AnalysisQueryRequest(requestId, query), context)
        val old = AnalysisFrameCodec.encode(frame).also { it[4] = 15 }
        val failure = assertFailsWith<AnalysisProtocolException> { AnalysisFrameCodec.decode(old, ProtocolLimits.MAX_FRAME_PAYLOAD_BYTES) }
        assertEquals(AnalysisProtocolError.WrongVersion, failure.error)
    }

    @Test
    fun `semantic-only presentation policy round trips and rejects mismatched diagnostics`() {
        val query = AnalysisQuery.Presentation(identity, path(), false)
        assertEquals(AnalysisQueryRequest(requestId, query), roundTrip(AnalysisQueryRequest(requestId, query), context))
        val result = AnalysisResult.Presentation(identity, SnapshotPresentation.create(identity, sourceLengths()), false)
        val message = AnalysisQuerySuccess(requestId, result)
        val decoded = assertIs<AnalysisQuerySuccess>(roundTrip(message, context.forQuery(query)))
        assertEquals(false, assertIs<AnalysisResult.Presentation>(decoded.result).diagnosticsIncluded)
        assertEquals(identity, decoded.result.identity)
        assertFailsWith<IllegalArgumentException> {
            AnalysisMessageCodec.encode(message, context.forQuery(query.copy(includeDiagnostics = true)))
        }
    }

    @Test
    fun `rename query and editable locations round trip`() {
        val query = AnalysisQuery.Rename(identity, path(), 5, "renamed")
        assertEquals(AnalysisQueryRequest(requestId, query), roundTrip(AnalysisQueryRequest(requestId, query), context))
        val result =
            AnalysisResult.References.create(
                identity,
                listOf(DeclarationLocation.Source(DeclarationOrigin.Project, path(), EditorRange(4, 10))),
                sourceLengths(),
            )
        assertEquals(AnalysisQuerySuccess(requestId, result), roundTrip(AnalysisQuerySuccess(requestId, result), context.forQuery(query)))
        assertFailsWith<IllegalArgumentException> {
            AnalysisResult.References.create(
                identity,
                listOf(DeclarationLocation.SourceUnavailable(DeclarationOrigin.Platform(AnalysisModuleIdentity("std", hash(3))))),
                sourceLengths(),
            )
        }
        assertFailsWith<IllegalArgumentException> { AnalysisQuery.Rename(identity, path(), 5, "x".repeat(257)) }
        assertFailsWith<IllegalArgumentException> { AnalysisQuery.Rename(identity, path(), 5, "") }
    }

    @Test
    fun `method usage counts round trip and reject another source in correlated presentation`() {
        val value =
            SnapshotPresentation.create(
                identity,
                sourceLengths(),
                methodUsages =
                    listOf(
                        ru.lazyhat.compukters.ide.analysis
                            .MethodUsageCount(path(), EditorRange(4, 10), 3),
                    ),
            )
        val query = AnalysisQuery.Presentation(identity, path())
        val decoded =
            assertIs<AnalysisQuerySuccess>(
                roundTrip(AnalysisQuerySuccess(requestId, AnalysisResult.Presentation(identity, value)), context.forQuery(query)),
            )
        val result = assertIs<AnalysisResult.Presentation>(decoded.result)
        assertEquals(3, assertIs<SnapshotPresentationAcceptance.Active>(result.value.accept(identity)).methodUsages.single().count)
        val another = VirtualSourcePath.kotlin("src/other.kt")
        val input = snapshot("src/main.kt" to "val answer = 42", "src/other.kt" to "fun work() = 1")
        val admittedIdentity = identity.copy(source = SourceSnapshotIdentity.of(input))
        val invalid =
            SnapshotPresentation.create(
                admittedIdentity,
                mapOf(path() to 15, another to 14),
                methodUsages =
                    listOf(
                        ru.lazyhat.compukters.ide.analysis
                            .MethodUsageCount(another, EditorRange(4, 8), 0),
                    ),
            )
        assertFailsWith<IllegalArgumentException> {
            roundTrip(
                AnalysisQuerySuccess(requestId, AnalysisResult.Presentation(admittedIdentity, invalid)),
                AnalysisProtocolContext.of(input).forQuery(AnalysisQuery.Presentation(admittedIdentity, path())),
            )
        }
    }

    @Test
    fun `peripheral facts retain exact source evidence and reject out of source ranges`() {
        val fact =
            ru.lazyhat.compukters.ide.analysis.PeripheralLookup(
                path(),
                EditorRange(4, 10),
                "compukter.display.TextDisplay",
                "panel",
                true,
            )
        val value = SnapshotPresentation.create(identity, sourceLengths(), peripheralLookups = listOf(fact))
        val decoded =
            assertIs<AnalysisQuerySuccess>(
                roundTrip(
                    AnalysisQuerySuccess(requestId, AnalysisResult.Presentation(identity, value)),
                    context.forQuery(AnalysisQuery.Presentation(identity, path())),
                ),
            )
        val active =
            assertIs<SnapshotPresentationAcceptance.Active>(assertIs<AnalysisResult.Presentation>(decoded.result).value.accept(identity))
        assertEquals(listOf(fact), active.peripheralLookups)
        assertFailsWith<IllegalArgumentException> {
            SnapshotPresentation.create(identity, sourceLengths(), peripheralLookups = listOf(fact.copy(range = EditorRange(0, 100))))
        }
        assertFailsWith<IllegalArgumentException> {
            SnapshotPresentation.create(
                identity,
                sourceLengths(),
                peripheralLookups = listOf(fact),
                limits =
                    ru.lazyhat.compukters.ide.analysis
                        .EditorPresentationLimits(maxLocations = 0),
            )
        }
    }

    private val snapshot = snapshot("src/main.kt" to "val answer = 42")
    private val identity = AnalysisSnapshotIdentity(SourceSnapshotIdentity.of(snapshot), AnalysisProfileIdentity(hash(2)))
    private val context = AnalysisProtocolContext.of(snapshot)
    private val requestId = RequestId.of(7uL)

    @Test
    fun `handshake snapshot lifecycle queries cancellation and failure round trip`() {
        val updatedSnapshot = snapshot("src/main.kt" to "val answer = 43")
        val updatedIdentity = AnalysisSnapshotIdentity(SourceSnapshotIdentity.of(updatedSnapshot), identity.profile)
        val changedSources = updatedSnapshot.sources
        val addonModule = AnalysisModuleIdentity("addon:meters", hash(6))
        val profile =
            AdmittedAnalysisProfile(
                identity.profile,
                AdmittedAnalysisPlatform(
                    hash(5),
                    listOf(
                        AdmittedAnalysisModule(addonModule),
                        AdmittedAnalysisModule(AnalysisModuleIdentity("std", hash(3))),
                    ),
                    "/safe/std-sources.jar",
                    listOf(AdmittedAnalysisBundle(addonModule, BinaryValue.of(byteArrayOf(1, 2, 3)))),
                ),
            )
        val messages =
            listOf<AnalysisMessage>(
                AnalysisHandshake(
                    ANALYSIS_PROTOCOL_VERSION,
                    AnalysisWorkerIdentity("2.4.10", "2.4", hash(4), hash(5)),
                    AnalysisFeature.entries.toSet(),
                    AnalysisLimits(),
                ),
                OpenSnapshotRequest(requestId, identity, snapshot, profile, AnalysisLimits()),
                SnapshotReady(requestId, identity),
                UpdateSnapshotRequest(requestId, identity, updatedIdentity, changedSources),
                SnapshotUpdated(requestId, updatedIdentity),
                SnapshotReopenRequired(requestId, updatedIdentity, "workspace mutation failed"),
                AnalysisQueryRequest(requestId, AnalysisQuery.Presentation(identity, path())),
                AnalysisQueryRequest(
                    requestId,
                    AnalysisQuery.Completion(identity, path(), 3, CompletionTrigger.Automatic),
                ),
                AnalysisQueryRequest(requestId, AnalysisQuery.ExpressionInfo(identity, path(), 4)),
                AnalysisQueryRequest(requestId, AnalysisQuery.ParameterInfo(identity, path(), 5)),
                AnalysisQueryRequest(requestId, AnalysisQuery.Declaration(identity, path(), 5)),
                AnalysisQueryRequest(requestId, AnalysisQuery.References(identity, path(), 6)),
                AnalysisQueryRequest(requestId, AnalysisQuery.Format(identity, path(), "fun main(){}", 11)),
                CancelAnalysisRequest(requestId),
                AnalysisCancelled(requestId, identity),
                CloseSnapshotRequest(requestId, identity),
                SnapshotClosed(requestId, identity),
                AnalysisFailure(requestId, identity, AnalysisFailureKind.Timeout, "deadline exceeded"),
            )

        messages.forEach { message -> assertEquals(message, roundTrip(message)) }
    }

    @Test
    fun `snapshot update defensively owns its changed sources`() {
        val changed = mutableListOf(ProjectSource(path(), BinaryValue.of("val answer = 43".encodeToByteArray())))
        val targetSnapshot = snapshot("src/main.kt" to "val answer = 43")
        val targetIdentity = AnalysisSnapshotIdentity(SourceSnapshotIdentity.of(targetSnapshot), identity.profile)
        val request = UpdateSnapshotRequest(requestId, identity, targetIdentity, changed)

        changed.clear()

        assertEquals(targetSnapshot.sources, request.changedSources)
    }

    @Test
    fun `handshake defensively owns its feature set`() {
        val features = mutableSetOf(AnalysisFeature.Presentation)
        val handshake =
            AnalysisHandshake(
                ANALYSIS_PROTOCOL_VERSION,
                AnalysisWorkerIdentity("2.4.10", "2.4", hash(4), hash(5)),
                features,
                AnalysisLimits(),
            )

        features.clear()

        assertEquals(setOf(AnalysisFeature.Presentation), handshake.features)
    }

    @Test
    fun `all stable result variants round trip`() {
        val origin = DeclarationOrigin.Platform(AnalysisModuleIdentity("std", hash(3)))
        val results =
            listOf(
                AnalysisQuery.Completion(identity, path(), 6, CompletionTrigger.Manual) to
                    AnalysisResult.Completion.create(
                        identity,
                        EditorRange(4, 6),
                        listOf(
                            CompletionItem(
                                "answer",
                                "answer",
                                CompletionKind.Property,
                                "kotlin.Int",
                                origin,
                                CompletionSymbol("sample.answer", "sample.answer"),
                                listOf(CompletionTextEdit(EditorRange(0, 0), "import sample.answer\n\n")),
                            ),
                            CompletionItem("TextDisplay", "TextDisplay", CompletionKind.PeripheralProvider),
                            CompletionItem(
                                "run",
                                "run",
                                CompletionKind.Function,
                                callShape =
                                    ru.lazyhat.compukters.ide.analysis
                                        .CompletionCallShape(true, false, true),
                                callablePresentation = CompletionCallablePresentation("T", "kotlin", "Int"),
                                matchedNameRanges = listOf(EditorRange(0, 1), EditorRange(2, 3)),
                            ),
                        ),
                        sourceLengths().getValue(path()),
                    ),
                AnalysisQuery.ExpressionInfo(identity, path(), 6) to
                    AnalysisResult.ExpressionInfo.create(
                        identity,
                        EditorExpressionInfo(
                            path(),
                            EditorRange(4, 10),
                            "kotlin.Int",
                            "val answer: kotlin.Int",
                            origin,
                            "The answer.\n@return 😀",
                            resourceId = "minecraft:furnace",
                            typeLinks =
                                listOf(
                                    ru.lazyhat.compukters.ide.analysis.HoverTypeLink(
                                        "Int",
                                        "class Int",
                                        "Integer",
                                        DeclarationLocation.Source(DeclarationOrigin.Project, path(), EditorRange(4, 10)),
                                        19,
                                    ),
                                ),
                        ),
                        sourceLengths(),
                    ),
                AnalysisQuery.ParameterInfo(identity, path(), 6) to
                    AnalysisResult.ParameterInfo.create(
                        identity,
                        EditorParameterInfo(
                            path(),
                            EditorRange(4, 12),
                            listOf(
                                ParameterInfoItem(
                                    "answer(value: Int): Unit",
                                    EditorRange(7, 17),
                                    true,
                                    "The value with Unicode 😀 and `code`.\nSecond line.",
                                ),
                            ),
                        ),
                        sourceLengths(),
                    ),
                AnalysisQuery.Declaration(identity, path(), 6) to
                    AnalysisResult.Declaration.create(
                        identity,
                        listOf(DeclarationLocation.Source(DeclarationOrigin.Project, path(), EditorRange(4, 10))),
                        sourceLengths(),
                    ),
                AnalysisQuery.References(identity, path(), 6) to
                    AnalysisResult.References.create(
                        identity,
                        listOf(DeclarationLocation.Source(DeclarationOrigin.Project, path(), EditorRange(4, 10))),
                        sourceLengths(),
                    ),
                AnalysisQuery.Format(identity, path(), "fun main(){}", 11) to
                    AnalysisResult.Format.create(identity, "fun main() {\n}\n", 13),
            )

        results.forEach { (query, result) ->
            val message = AnalysisQuerySuccess(requestId, result)
            assertEquals(message, roundTrip(message, context.forQuery(query)))
        }
    }

    @Test
    fun `canonical platform sources have an independent bounded budget`() {
        val sourceArchive = Files.createTempFile("compukters-analysis-budget-", ".jar")
        val limits = AnalysisLimits(sourceFiles = 1, sourceFileBytes = 32, sourceBytes = 32)
        val profile =
            AdmittedAnalysisProfile(
                identity.profile,
                AdmittedAnalysisPlatform(hash(5), emptyList(), sourceArchive.toString()),
            )

        fun archive(count: Int) {
            ZipOutputStream(Files.newOutputStream(sourceArchive)).use { output ->
                repeat(count) { index ->
                    output.putNextEntry(ZipEntry("api/Type$index.kt"))
                    output.write("package api\nclass Type$index".encodeToByteArray())
                    output.closeEntry()
                }
            }
        }
        try {
            archive(65)
            AnalysisProtocolContext.of(snapshot, profile, limits)
            archive(ProtocolLimits.PLATFORM_SOURCE_FILES + 1)
            assertFailsWith<IllegalArgumentException> { AnalysisProtocolContext.of(snapshot, profile, limits) }
            ZipOutputStream(Files.newOutputStream(sourceArchive)).use { output ->
                output.putNextEntry(ZipEntry("api/Large.kt"))
                output.write(ByteArray(ProtocolLimits.PLATFORM_SOURCE_FILE_BYTES + 1) { 32 })
                output.closeEntry()
            }
            assertFailsWith<IllegalArgumentException> { AnalysisProtocolContext.of(snapshot, profile, limits) }
        } finally {
            Files.deleteIfExists(sourceArchive)
        }
    }

    @Test
    fun `attached platform declaration round trips against the admitted source archive`() {
        val sourcePath = VirtualSourcePath.kotlin("api/Terminal.kt")
        val sourceText = "package api\nobject Terminal { fun write(value: String) = Unit }"
        val sourceArchive = Files.createTempFile("compukters-analysis-sources-", ".jar")
        try {
            ZipOutputStream(Files.newOutputStream(sourceArchive)).use { output ->
                output.putNextEntry(ZipEntry(sourcePath.value))
                output.write(sourceText.encodeToByteArray())
                output.closeEntry()
            }
            val bundle = AnalysisModuleIdentity("std", hash(3))
            val profile =
                AdmittedAnalysisProfile(
                    identity.profile,
                    AdmittedAnalysisPlatform(hash(5), listOf(AdmittedAnalysisModule(bundle)), sourceArchive.toString()),
                )
            val protocolContext = AnalysisProtocolContext.of(snapshot, profile).forQuery(AnalysisQuery.Declaration(identity, path(), 6))
            val start = sourceText.indexOf("write")
            val result =
                AnalysisResult.Declaration.create(
                    identity,
                    listOf(
                        DeclarationLocation.Source(
                            DeclarationOrigin.Platform(bundle),
                            sourcePath,
                            EditorRange(start, start + "write".length),
                        ),
                    ),
                    sourceLengths(),
                    platformSourceLengthsUtf16 = mapOf(bundle to mapOf(sourcePath to sourceText.length)),
                )

            assertEquals(AnalysisQuerySuccess(requestId, result), roundTrip(AnalysisQuerySuccess(requestId, result), protocolContext))
        } finally {
            Files.deleteIfExists(sourceArchive)
        }
    }

    @Test
    fun `presentation result round trips without leaking implementation objects`() {
        val presentation =
            SnapshotPresentation.create(
                identity,
                sourceLengths(),
                diagnostics = listOf(EditorDiagnostic(EditorDiagnosticSeverity.Warning, "warning", path(), EditorRange(0, 3))),
                semanticTokens =
                    listOf(
                        SemanticToken(path(), EditorRange(4, 10), SemanticCategory.Property, isMutable = true),
                        SemanticToken(path(), EditorRange(0, 3), SemanticCategory.PeripheralProvider),
                        SemanticToken(path(), EditorRange(3, 4), SemanticCategory.NamedArgument),
                    ),
                locations = listOf(SourceLocation(path(), EditorRange(4, 10))),
                limits = EditorPresentationLimits(),
            )

        val decoded =
            assertIs<AnalysisQuerySuccess>(
                roundTrip(
                    AnalysisQuerySuccess(requestId, AnalysisResult.Presentation(identity, presentation)),
                    context.forQuery(AnalysisQuery.Presentation(identity, path())),
                ),
            )
        val decodedPresentation = assertIs<AnalysisResult.Presentation>(decoded.result).value
        val active = assertIs<SnapshotPresentationAcceptance.Active>(decodedPresentation.accept(identity))

        assertEquals(listOf(EditorDiagnostic(EditorDiagnosticSeverity.Warning, "warning", path(), EditorRange(0, 3))), active.diagnostics)
        assertEquals(
            listOf(
                SemanticToken(path(), EditorRange(4, 10), SemanticCategory.Property, isMutable = true),
                SemanticToken(path(), EditorRange(0, 3), SemanticCategory.PeripheralProvider),
                SemanticToken(path(), EditorRange(3, 4), SemanticCategory.NamedArgument),
            ),
            active.semanticTokens,
        )
        assertEquals(listOf(SourceLocation(path(), EditorRange(4, 10))), active.locations)
    }

    @Test
    fun `presentation query and result stay inside the active source`() {
        val closedPath = VirtualSourcePath.kotlin("src/closed.kt")
        val sources = snapshot(closedPath.value to "val closed = 2", path().value to "val active = 1")
        val scopedIdentity = AnalysisSnapshotIdentity(SourceSnapshotIdentity.of(sources), identity.profile)
        val scopedContext = AnalysisProtocolContext.of(sources)

        assertFailsWith<IllegalArgumentException> {
            scopedContext.forQuery(AnalysisQuery.Presentation(scopedIdentity, VirtualSourcePath.kotlin("src/missing.kt")))
        }

        val presentation =
            SnapshotPresentation.create(
                scopedIdentity,
                mapOf(path() to "val active = 1".length, closedPath to "val closed = 2".length),
                diagnostics = listOf(EditorDiagnostic(EditorDiagnosticSeverity.Warning, "closed", closedPath, EditorRange(0, 3))),
            )
        assertFailsWith<IllegalArgumentException> {
            roundTrip(
                AnalysisQuerySuccess(requestId, AnalysisResult.Presentation(scopedIdentity, presentation)),
                scopedContext.forQuery(AnalysisQuery.Presentation(scopedIdentity, path())),
            )
        }
    }

    @Test
    fun `format query and result stay inside the negotiated source-file limit`() {
        val limited = AnalysisProtocolContext.of(snapshot, AnalysisLimits(sourceFileBytes = 3))
        val query = AnalysisQuery.Format(identity, path(), "1234", 0)

        assertFailsWith<IllegalArgumentException> {
            limited.forQuery(query)
        }

        val acceptedQuery = AnalysisQuery.Format(identity, path(), "123", 0)
        assertFailsWith<IllegalArgumentException> {
            roundTrip(
                AnalysisQuerySuccess(requestId, AnalysisResult.Format.create(identity, "1234", 0)),
                limited.forQuery(acceptedQuery),
            )
        }
    }

    private fun roundTrip(
        message: AnalysisMessage,
        protocolContext: AnalysisProtocolContext = context,
    ): AnalysisMessage {
        val frame = AnalysisMessageCodec.encode(message, protocolContext)
        val bytes = AnalysisFrameCodec.encode(frame)
        return AnalysisMessageCodec.decode(AnalysisFrameCodec.decode(bytes, ProtocolLimits.MAX_FRAME_PAYLOAD_BYTES), protocolContext)
    }

    private fun path() = VirtualSourcePath.kotlin("src/main.kt")

    private fun sourceLengths() = mapOf(path() to "val answer = 42".length)

    private fun hash(value: Int) = Hash256.of(ByteArray(32) { value.toByte() })

    private fun snapshot(vararg sources: Pair<String, String>): ProjectSnapshot =
        ProjectSnapshot.of(
            sources.map { (path, source) ->
                ProjectSource(VirtualSourcePath.kotlin(path), BinaryValue.of(source.encodeToByteArray()))
            },
            WorkerLimits(),
        )
}
