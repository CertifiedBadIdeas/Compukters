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

package ru.lazyhat.compukters.ide.client.analysis

import ru.lazyhat.compukters.addon.api.AddonGuestApiBundleCodec
import ru.lazyhat.compukters.compiler.project.ProjectSnapshot
import ru.lazyhat.compukters.compiler.project.ProjectSource
import ru.lazyhat.compukters.compiler.worker.protocol.BinaryValue
import ru.lazyhat.compukters.compiler.worker.protocol.Hash256
import ru.lazyhat.compukters.compiler.worker.protocol.TrustedBundleIdentity
import ru.lazyhat.compukters.compiler.worker.protocol.TrustedBundlePayload
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerLimits
import ru.lazyhat.compukters.ide.analysis.AnalysisModuleIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisProfileIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.AnalysisSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.CompletionItem
import ru.lazyhat.compukters.ide.analysis.CompletionKind
import ru.lazyhat.compukters.ide.analysis.DeclarationLocation
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.EditorDiagnostic
import ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity
import ru.lazyhat.compukters.ide.analysis.EditorExpressionInfo
import ru.lazyhat.compukters.ide.analysis.SemanticCategory
import ru.lazyhat.compukters.ide.analysis.SemanticToken
import ru.lazyhat.compukters.ide.analysis.SnapshotPresentation
import ru.lazyhat.compukters.ide.analysis.SourceSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.controller.AdmittedAnalysisSnapshot
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisClientResult
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisRequestCoordinator
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisResultSink
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisScheduledTask
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisTaskScheduler
import ru.lazyhat.compukters.ide.analysis.protocol.AdmittedAnalysisProfile
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisFailureKind
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisLimits
import ru.lazyhat.compukters.ide.client.controller.TEST_PLATFORM_CATALOG
import ru.lazyhat.compukters.ide.client.controller.TEST_TOOLCHAIN
import ru.lazyhat.compukters.ide.client.workspace.IdeBuildInput
import ru.lazyhat.compukters.ide.compiler.profile.TargetCompileProfile
import ru.lazyhat.compukters.ide.editor.EditorChange
import ru.lazyhat.compukters.ide.editor.EditorChangeOrigin
import ru.lazyhat.compukters.ide.editor.EditorDocument
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.ide.highlight.KotlinLexicalKind
import ru.lazyhat.compukters.ide.project.ApiMajor
import ru.lazyhat.compukters.ide.project.ModuleId
import ru.lazyhat.compukters.ide.project.ProjectCatalog
import ru.lazyhat.compukters.ide.project.ProjectHandle
import ru.lazyhat.compukters.ide.project.ResolvedModule
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.platform.bundle.PlatformBundleCodec
import ru.lazyhat.compukters.platform.bundle.PlatformModule
import ru.lazyhat.compukters.platform.bundle.PlatformModuleId
import ru.lazyhat.compukters.platform.bundle.PlatformSource
import ru.lazyhat.compukters.worker.value.ImmutableBytes
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdeAnalysisCoordinatorTest {
    @Test
    fun `project startup spans edits until a current worker response and starts again on reload`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("x", preparationScheduler = scheduler)
        val coordinator = fixture.coordinator
        coordinator.open(fixture.project, path(), fixture.text, 0)
        val started = assertNotNull(coordinator.state().projectAnalysisStarted)
        scheduler.runNext()
        val initial =
            fixture.requests.snapshots
                .single()
                .identity
        coordinator.sourceChanged(fixture.project, path(), "x.", 1, ".")
        assertEquals(started, coordinator.state().projectAnalysisStarted)
        scheduler.runNext()
        val edited =
            fixture.requests.snapshots
                .last()
                .identity

        fun reply(identity: AnalysisSnapshotIdentity) =
            fixture.publish(
                AnalysisClientResult.Success(AnalysisResult.Completion.create(identity, EditorRange(1, 1), emptyList(), 2)),
            )
        reply(initial)
        assertEquals(started, coordinator.state().projectAnalysisStarted)
        reply(edited)
        assertNull(coordinator.state().projectAnalysisStarted)
        coordinator.sourceChanged(fixture.project, path(), "x.y", 2, "y")
        assertNull(coordinator.state().projectAnalysisStarted)
        coordinator.reload()
        assertNotNull(coordinator.state().projectAnalysisStarted)
        scheduler.runNext()
        val reloaded =
            fixture.requests.snapshots
                .last()
                .identity
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    reloaded,
                    SnapshotPresentation.create(
                        reloaded,
                        mapOf(path() to 3),
                    ),
                ),
            ),
        )
        assertNull(coordinator.state().projectAnalysisStarted)
        coordinator.close()
    }

    @Test
    fun `dot and identifier edits prepare completion without waiting for the presentation debounce`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("receiver", preparationScheduler = scheduler)
        fixture.coordinator.open(fixture.project, path(), fixture.text, 0)
        scheduler.runNext()
        fixture.coordinator.sourceChanged(fixture.project, path(), "receiver.", 1, ".")
        assertEquals(0L, scheduler.delays.last())
        scheduler.runNext()
        fixture.coordinator.sourceChanged(fixture.project, path(), "receiver.m", 2, "m")
        assertEquals(0L, scheduler.delays.last())
        scheduler.runNext()
        fixture.coordinator.sourceChanged(fixture.project, path(), "receiver.m ", 3, " ")
        assertTrue(scheduler.delays.last() > 0L)
        fixture.coordinator.close()
    }

    @Test
    fun `target change during preparation discards the old profile`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("a", preparationScheduler = scheduler)
        val target = TargetCompileProfile(TEST_TOOLCHAIN, emptyList(), WorkerLimits())
        fixture.beforeSnapshot = { fixture.coordinator.updateTargetProfile(target) }
        fixture.coordinator.open(fixture.project, path(), "a", 0)
        scheduler.runNext()
        assertEquals(emptyList(), fixture.requests.snapshots)
        scheduler.runNext()
        assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
        assertEquals(1, fixture.requests.snapshots.size)
        fixture.coordinator.close()
    }

    @Test
    fun `closing during preparation prevents publication`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("a", preparationScheduler = scheduler)
        fixture.beforeSnapshot = { fixture.coordinator.close() }
        fixture.coordinator.open(fixture.project, path(), "a", 0)
        scheduler.runNext()
        assertEquals(emptyList(), fixture.requests.snapshots)
        assertIs<IdeAnalysisState.Idle>(fixture.coordinator.state())
    }

    @Test
    fun `burst retains rebased presentation while preparation is pending`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("val answer = 42", preparationScheduler = scheduler)
        fixture.coordinator.open(fixture.project, path(), fixture.text, 0)
        scheduler.runNext()
        val initial = fixture.requests.snapshots.single()
        val token = SemanticToken(path(), EditorRange(4, 10), SemanticCategory.LocalVariable)
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    initial.identity,
                    SnapshotPresentation.create(
                        initial.identity,
                        mapOf(path() to fixture.text.length),
                        semanticTokens = listOf(token),
                    ),
                ),
            ),
        )
        fixture.coordinator.sourceChanged(fixture.project, path(), " val answer = 42", 1, " ", change = insertion(0, 0, 1))
        fixture.coordinator.sourceChanged(fixture.project, path(), "  val answer = 42", 2, " ", change = insertion(0, 1, 2))
        val pending = assertIs<IdeAnalysisState.Loading>(fixture.coordinator.state())
        assertEquals(
            EditorRange(6, 12),
            pending.presentation.semanticTokens
                .single()
                .range,
        )
        scheduler.runNext()
        assertEquals(pending.presentation.semanticTokens, activeState(fixture).presentation.semanticTokens)
        fixture.coordinator.close()
    }

    @Test
    fun `burst prepares only the latest source revision`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("a", preparationScheduler = scheduler)
        fixture.coordinator.open(fixture.project, path(), "a", 0)
        scheduler.runNext()
        val initial = fixture.requests.snapshots.single()
        repeat(50) { index ->
            fixture.coordinator.sourceChanged(fixture.project, path(), "a".repeat(index + 2), index + 1L, "a")
        }
        assertEquals(listOf("a"), fixture.preparedTexts)
        assertEquals(1, scheduler.pendingCount)
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(initial.identity, SnapshotPresentation.create(initial.identity, mapOf(path() to 1))),
            ),
        )
        assertIs<IdeAnalysisState.Loading>(fixture.coordinator.state())
        scheduler.runNext()
        assertEquals(listOf("a", "a".repeat(51)), fixture.preparedTexts)
        assertEquals(50L, activeState(fixture).documentRevision)
        assertEquals(2, fixture.requests.snapshots.size)
        assertEquals(listOf(51), fixture.requests.automaticOffsets)
        fixture.coordinator.close()
    }

    @Test
    fun `edit during preparation discards its obsolete result`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("a", preparationScheduler = scheduler)
        fixture.coordinator.open(fixture.project, path(), "a", 0)
        scheduler.runNext()
        fixture.beforeSnapshot = { text ->
            if (text == "ab") fixture.coordinator.sourceChanged(fixture.project, path(), "abc", 2, "c")
        }
        fixture.coordinator.sourceChanged(fixture.project, path(), "ab", 1, "b")
        scheduler.runNext()
        assertIs<IdeAnalysisState.Loading>(fixture.coordinator.state())
        assertEquals(1, fixture.requests.snapshots.size)
        scheduler.runNext()
        assertEquals(2L, activeState(fixture).documentRevision)
        assertEquals(2, fixture.requests.snapshots.size)
        fixture.coordinator.close()
    }

    @Test
    fun `manual completion and caret movement during preparation use the latest caret`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("abc", preparationScheduler = scheduler)
        fixture.coordinator.open(fixture.project, path(), "abc", 0)
        fixture.beforeSnapshot = {
            fixture.coordinator.caretMoved(1)
            fixture.coordinator.manualCompletion()
        }
        scheduler.runNext()
        assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
        assertEquals(listOf(1), fixture.requests.manualOffsets)
        fixture.coordinator.close()
    }

    @Test
    fun `closing a file removes its queued preparation`() {
        val scheduler = ControlledPreparationScheduler()
        val fixture = AnalysisFixture("a", preparationScheduler = scheduler)
        fixture.coordinator.open(fixture.project, path(), "a", 0)
        fixture.coordinator.closeFile()
        assertEquals(0, scheduler.pendingCount)
        assertEquals(emptyList(), fixture.preparedTexts)
        assertIs<IdeAnalysisState.Idle>(fixture.coordinator.state())
        fixture.coordinator.close()
        assertTrue(scheduler.closed)
    }

    @Test
    fun `input remains responsive while snapshot preparation is blocked`() {
        val fixture = AnalysisFixture("a", preparationScheduler = IdeAnalysisPreparationScheduler())
        val opened = CompletableFuture<Unit>()
        val newest = CompletableFuture<Unit>()
        fixture.requests.onSourceChanged = { snapshot ->
            if (snapshot.sources.sources
                    .single()
                    .content
                    .toByteArray()
                    .decodeToString() == "abc"
            ) {
                newest.complete(Unit)
            } else {
                opened.complete(Unit)
            }
        }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        fixture.beforeSnapshot = { text ->
            if (text == "ab") {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
            }
        }
        try {
            fixture.coordinator.open(fixture.project, path(), "a", 0)
            opened.get(5, TimeUnit.SECONDS)
            fixture.coordinator.sourceChanged(fixture.project, path(), "ab", 1, "b")
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            CompletableFuture
                .runAsync {
                    fixture.coordinator.sourceChanged(fixture.project, path(), "abc", 2, "c")
                }.get(200, TimeUnit.MILLISECONDS)
            release.countDown()
            newest.get(5, TimeUnit.SECONDS)
            assertEquals(2L, activeState(fixture).documentRevision)
        } finally {
            release.countDown()
            fixture.coordinator.close()
        }
    }

    @Test
    fun `invalid manifest prevents analysis requests and repair restores analysis`() {
        val fixture = fixture("fun main() {}")
        val manifest = fixture.project.canonicalPath.resolve("compukter.toml")
        val valid = manifest.readBytes()
        manifest.toFile().writeText("format = 99\nname = \"demo\"\n")

        fixture.coordinator.open(fixture.project, path(), fixture.text, 0)
        assertTrue(assertIs<IdeAnalysisState.Unavailable>(fixture.coordinator.state()).detail.contains("unsupported manifest format"))
        fixture.coordinator.manualCompletion()
        assertTrue(fixture.requests.snapshots.isEmpty())
        assertTrue(fixture.requests.manualOffsets.isEmpty())

        manifest.toFile().writeBytes(valid)
        fixture.coordinator.reload()
        assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
        assertEquals(1, fixture.requests.snapshots.size)
        val completionsAfterRepair = fixture.requests.manualOffsets.toList()

        manifest.toFile().writeText("format = 99\nname = \"demo\"\n")
        fixture.coordinator.reload()
        assertIs<IdeAnalysisState.Unavailable>(fixture.coordinator.state())
        fixture.coordinator.manualCompletion()
        assertEquals(1, fixture.requests.snapshots.size)
        assertEquals(completionsAfterRepair, fixture.requests.manualOffsets)
        fixture.coordinator.close()
    }

    @Test
    fun `autocomplete defers diagnostics retains untouched problems and resumes after empty result or dismissal`() {
        val fixture = AnalysisFixture("bad; ca")
        val initial = fixture.open()
        val diagnostic =
            ru.lazyhat.compukters.ide.analysis.EditorDiagnostic(
                ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity.Error,
                "Previous error",
                path(),
                EditorRange(0, 3),
            )
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    initial.identity,
                    SnapshotPresentation.create(initial.identity, mapOf(path() to fixture.text.length), diagnostics = listOf(diagnostic)),
                ),
            ),
        )
        val start = fixture.text.length
        fixture.text += "n"
        fixture.coordinator.sourceChanged(fixture.project, path(), fixture.text, 1, "n", fixture.text.length, insertion(start, 0, 1))
        assertEquals(false, fixture.requests.diagnosticPolicies.last())
        val latest = fixture.requests.snapshots.last()
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    latest.identity,
                    SnapshotPresentation.create(
                        latest.identity,
                        mapOf(path() to fixture.text.length),
                    ),
                ),
            ),
        )
        assertEquals(listOf(diagnostic), activeState(fixture).presentation.diagnostics)
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    latest.identity,
                    SnapshotPresentation.create(latest.identity, mapOf(path() to fixture.text.length)),
                    false,
                ),
            ),
        )
        assertEquals(listOf(diagnostic), activeState(fixture).presentation.diagnostics)
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(latest.identity, EditorRange(5, 8), emptyList(), fixture.text.length),
            ),
        )
        assertEquals(true, fixture.requests.diagnosticPolicies.last())
        fixture.coordinator.manualCompletion()
        assertEquals(false, fixture.requests.diagnosticPolicies.last())
        fixture.coordinator.dismissCompletion()
        assertEquals(true, fixture.requests.diagnosticPolicies.last())
        fixture.coordinator.close()
    }

    @Test
    fun `typing suppresses caret occurrences across fresh analysis and reload until explicit caret movement`() {
        val fixture = fixture("val answer = 42\nprintln(answer)")
        val initial = fixture.open()
        fixture.coordinator.caretMoved(26)
        val pending = fixture.requests.occurrencesRequests.single()
        val edited = "val answer = 42\nprintln(answer) "
        fixture.coordinator.sourceChanged(fixture.project, path(), edited, 1, " ", caretOffsetUtf16 = 26, change = insertion(31, 0, 1))
        pending.complete(occurrences(initial.identity))
        assertTrue(activeState(fixture).occurrenceRanges.isEmpty())
        assertEquals(1, fixture.requests.occurrencesRequests.size)
        fixture.coordinator.reload()
        val snapshot = fixture.requests.snapshots.last()
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    snapshot.identity,
                    SnapshotPresentation.create(
                        snapshot.identity,
                        mapOf(path() to edited.length),
                    ),
                ),
            ),
        )
        assertTrue(activeState(fixture).occurrenceRanges.isEmpty())
        assertEquals(1, fixture.requests.occurrencesRequests.size)
        fixture.coordinator.caretMoved(26)
        fixture.requests.occurrencesRequests
            .last()
            .complete(occurrences(snapshot.identity))
        assertEquals(listOf(EditorRange(4, 10), EditorRange(24, 30)), activeState(fixture).occurrenceRanges)
    }

    @Test
    fun `method count anchors survive whitespace but not identifier joins or name replacements`() {
        val original = "fun work () = 1"
        val presentation =
            IdeAnalysisPresentation.of(
                emptyList(),
                emptyList(),
                listOf(
                    ru.lazyhat.compukters.ide.analysis
                        .MethodUsageCount(path(), EditorRange(4, 8), 2),
                ),
            )

        fun after(
            range: EditorRange,
            replacement: String,
        ): IdeAnalysisPresentation {
            val document = EditorDocument(original)
            try {
                val edit = assertIs<ru.lazyhat.compukters.ide.editor.EditorEditResult.Applied>(document.replaceRange(range, replacement))
                return presentation.rebase(path(), edit.change, document.materialize())
            } finally {
                document.close()
            }
        }
        assertEquals(2, after(EditorRange(8, 8), " ").methodUsages.single().count)
        assertEquals(2, after(EditorRange(8, 9), "").methodUsages.single().count)
        assertTrue(after(EditorRange(3, 4), "").methodUsages.isEmpty())
        assertTrue(after(EditorRange(4, 8), "renamed").methodUsages.isEmpty())
    }

    @Test
    fun `method counters persist through unrelated pending edits shift anchors and reject stale results`() {
        val fixture = fixture("fun work() = 1")
        val snapshot = fixture.open()
        val value =
            SnapshotPresentation.create(
                snapshot.identity,
                mapOf(path() to 14),
                methodUsages =
                    listOf(
                        ru.lazyhat.compukters.ide.analysis
                            .MethodUsageCount(path(), EditorRange(4, 8), 3),
                    ),
            )
        fixture.publish(AnalysisClientResult.Success(AnalysisResult.Presentation(snapshot.identity, value)))
        assertEquals(
            3,
            activeState(fixture)
                .presentation.methodUsages
                .single()
                .count,
        )
        fixture.coordinator.sourceChanged(fixture.project, path(), "fun work() = 12", 1, null, change = insertion(14, 0, 1))
        fixture.publish(AnalysisClientResult.Success(AnalysisResult.Presentation(snapshot.identity, value)))
        assertEquals(
            3,
            activeState(fixture)
                .presentation.methodUsages
                .single()
                .count,
        )
        fixture.coordinator.sourceChanged(fixture.project, path(), "\nfun work() = 12", 2, null, change = insertion(0, 1, 2))
        val shifted = activeState(fixture).presentation.methodUsages.single()
        assertEquals(EditorRange(5, 9), shifted.range)
        assertEquals(3, shifted.count)
        val fresh = fixture.requests.snapshots.last()
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    fresh.identity,
                    SnapshotPresentation.create(
                        fresh.identity,
                        mapOf(path() to 16),
                        methodUsages = listOf(shifted.copy(count = 1)),
                    ),
                ),
            ),
        )
        assertEquals(
            1,
            activeState(fixture)
                .presentation.methodUsages
                .single()
                .count,
        )
        fixture.coordinator.sourceChanged(fixture.project, path(), "\nfun workx() = 12", 3, null, change = insertion(9, 2, 3))
        assertTrue(activeState(fixture).presentation.methodUsages.isEmpty())
    }

    @Test
    fun `Find Usages retains semantic locations across files with source context and stale rejection`() {
        val other = VirtualSourcePath.kotlin("src/other.kt")
        val fixture =
            AnalysisFixture(
                "val answer = 1\nprintln(answer)",
                extraSources = listOf(ProjectSource(other, BinaryValue.of("println(answer)".encodeToByteArray()))),
            )
        val snapshot = fixture.open()
        val result = fixture.coordinator.findUsages(4, 0)
        fixture.requests.occurrencesRequests.last().complete(
            listOf(
                AnalysisClientResult.Success(
                    AnalysisResult.References.create(
                        snapshot.identity,
                        listOf(
                            DeclarationLocation.Source(DeclarationOrigin.Project, path(), EditorRange(23, 29)),
                            DeclarationLocation.Source(DeclarationOrigin.Project, other, EditorRange(8, 14)),
                        ),
                        mapOf(path() to 30, other to 15),
                    ),
                ),
                AnalysisClientResult.Success(
                    AnalysisResult.Declaration.create(
                        snapshot.identity,
                        listOf(DeclarationLocation.Source(DeclarationOrigin.Project, path(), EditorRange(4, 10))),
                        mapOf(path() to 30, other to 15),
                    ),
                ),
            ),
        )
        val found = assertIs<IdeUsagesOutcome.Found>(result.join()).value
        assertEquals(2, found.total)
        assertEquals(listOf("println(answer)", "println(answer)"), found.rows.map { it.context })
        assertEquals(listOf(1, 0), found.rows.map { it.line })
        val stale = fixture.coordinator.findUsages(4, 0)
        fixture.coordinator.sourceChanged(fixture.project, path(), "val changed = 1", 1, null)
        fixture.requests.occurrencesRequests.last().complete(
            listOf(
                AnalysisClientResult.Success(
                    AnalysisResult.References.create(
                        snapshot.identity,
                        emptyList(),
                        mapOf(path() to 30, other to 15),
                    ),
                ),
            ),
        )
        assertIs<IdeUsagesOutcome.Failed>(stale.join())
    }

    @Test
    fun `unsaved background sources join the active source in every admitted analysis identity`() {
        val background = VirtualSourcePath.kotlin("src/other.kt")
        val fixture =
            AnalysisFixture(
                "val active = old",
                extraSources = listOf(ProjectSource(background, BinaryValue.of("val old = 1".encodeToByteArray()))),
            )
        val disk = fixture.open()
        val overlays = mutableMapOf(background to "val renamed = 1")
        fixture.coordinator.open(fixture.project, path(), "val active = renamed", 1, overlays)
        overlays[background] = "not admitted"
        val current = fixture.requests.snapshots.last()
        assertEquals(
            "val renamed = 1",
            current.sources.sources
                .single { it.path == background }
                .content
                .toByteArray()
                .decodeToString(),
        )
        assertEquals(
            "val active = renamed",
            current.sources.sources
                .single { it.path == path() }
                .content
                .toByteArray()
                .decodeToString(),
        )
        assertTrue(current.identity.source != disk.identity.source)
        assertEquals(SourceSnapshotIdentity.of(current.sources), current.identity.source)
        fixture.coordinator.reload()
        assertEquals(
            "val renamed = 1",
            fixture.requests.snapshots
                .last()
                .sources.sources
                .single { it.path == background }
                .content
                .toByteArray()
                .decodeToString(),
        )
        assertEquals(
            current.identity,
            fixture.requests.snapshots
                .last()
                .identity,
        )
    }

    @Test
    fun `reload replaces supplied background overlays without rearming suppressed caret occurrences`() {
        val background = VirtualSourcePath.kotlin("src/other.kt")
        val fixture =
            AnalysisFixture(
                "val active = 1",
                extraSources = listOf(ProjectSource(background, BinaryValue.of("val disk = 1".encodeToByteArray()))),
            )
        fixture.coordinator.open(fixture.project, path(), fixture.text, 0, mapOf(background to "val unsaved = 2"))
        fixture.coordinator.caretMoved(5, requestOccurrences = false)
        fixture.coordinator.reload(emptyMap())
        val current = fixture.requests.snapshots.last()
        assertEquals(
            "val disk = 1",
            current.sources.sources
                .single { it.path == background }
                .content
                .toByteArray()
                .decodeToString(),
        )
        assertTrue(fixture.requests.occurrencesRequests.isEmpty())
    }

    @Test
    fun `caret position set while input loads starts occurrences when its snapshot is ready`() {
        val fixture = AnalysisFixture("val answer = 42\nprintln(answer)", deferredInput = true)
        fixture.coordinator.open(fixture.project, path(), fixture.text, 0)
        fixture.coordinator.caretMoved(26)
        assertTrue(fixture.requests.occurrencesRequests.isEmpty())
        fixture.completeInput()
        val snapshot = fixture.requests.snapshots.last()
        fixture.requests.occurrencesRequests
            .single()
            .complete(occurrences(snapshot.identity))
        assertEquals(listOf(EditorRange(4, 10), EditorRange(24, 30)), activeState(fixture).occurrenceRanges)
        assertTrue(fixture.requests.hoverRequests.isEmpty())
    }

    @Test
    fun `caret occurrences include declaration and current file references without waiting for hover`() {
        val fixture = fixture("val answer = 42\nprintln(answer)")
        val active = fixture.open()
        fixture.coordinator.caretMoved(26)
        val request = fixture.requests.occurrencesRequests.single()
        fixture.coordinator.caretMoved(27)
        assertEquals(1, fixture.requests.occurrencesRequests.size)
        request.complete(occurrences(active.identity))
        assertEquals(listOf(EditorRange(4, 10), EditorRange(24, 30)), activeState(fixture).occurrenceRanges)
        assertEquals(2, activeState(fixture).occurrenceRanges.size)
        fixture.coordinator.caretMoved(30)
        assertEquals(1, fixture.requests.occurrencesRequests.size)
        fixture.coordinator.pointerMoved(EditorRange(16, 23), 18, false)
        fixture.coordinator.pointerMoved(null, null, false)
        assertEquals(2, activeState(fixture).occurrenceRanges.size)
        fixture.coordinator.focusLost()
        assertTrue(activeState(fixture).occurrenceRanges.isEmpty())
    }

    @Test
    fun `late occurrence results never highlight a different caret token or edited document`() {
        val fixture = fixture("val answer = 42\nprintln(answer)")
        val active = fixture.open()
        fixture.coordinator.caretMoved(6)
        val first = fixture.requests.occurrencesRequests.last()
        fixture.coordinator.caretMoved(18)
        first.complete(occurrences(active.identity))
        assertTrue(activeState(fixture).occurrenceRanges.isEmpty())
        val second = fixture.requests.occurrencesRequests.last()
        fixture.coordinator.sourceChanged(
            fixture.project,
            path(),
            "xval answer = 42\nprintln(answer)",
            1,
            insertedText = "x",
            caretOffsetUtf16 = 1,
            change = insertion(0, 0, 1),
        )
        second.complete(occurrences(active.identity))
        assertTrue(activeState(fixture).occurrenceRanges.isEmpty())
    }

    private fun occurrences(identity: AnalysisSnapshotIdentity): List<AnalysisClientResult> =
        listOf(
            AnalysisClientResult.Success(
                AnalysisResult.References.create(
                    identity,
                    listOf(
                        projectLocation(24, 30),
                        DeclarationLocation.Source(
                            DeclarationOrigin.Project,
                            VirtualSourcePath.kotlin("other.kt"),
                            EditorRange(0, 6),
                        ),
                    ),
                    mapOf(path() to 31, VirtualSourcePath.kotlin("other.kt") to 6),
                ),
            ),
            declaration(identity, projectLocation(4, 10)),
        )

    @Test
    fun `a surrounding symbol result cannot highlight ordinary literal text`() {
        val fixture = fixture("val answer = 42\nprintln(\"answer\")")
        val active = fixture.open()
        fixture.coordinator.caretMoved(26)
        fixture.requests.occurrencesRequests
            .single()
            .complete(occurrences(active.identity))
        assertTrue(activeState(fixture).occurrenceRanges.isEmpty())
    }

    @Test
    fun `hover link and explicit declaration admit only their exact anchors`() {
        val fixture = fixture("val answer = 42\nprintln(answer)")
        val active = fixture.open()
        val token = EditorRange(4, 10)

        fixture.coordinator.pointerMoved(token, offsetUtf16 = 6, controlDown = false)
        fixture.requests.completeHover(expressionInfo(active.identity, token))
        assertIs<IdeSemanticInteraction.Hover>(activeState(fixture).interaction)

        fixture.coordinator.pointerMoved(token, offsetUtf16 = 6, controlDown = true)
        fixture.requests.completeProbe(declaration(active.identity, projectLocation(4, 10)))
        assertIs<IdeSemanticInteraction.Link>(activeState(fixture).interaction)

        fixture.coordinator.pointerMoved(EditorRange(24, 30), offsetUtf16 = 26, controlDown = false)
        val pending = fixture.coordinator.goToDeclaration(token, offsetUtf16 = 6)
        fixture.coordinator.pointerMoved(EditorRange(24, 30), offsetUtf16 = 27, controlDown = true)
        fixture.requests.completeNavigation(declaration(active.identity, projectLocation(0, 3)))

        val outcome = assertIs<IdeDeclarationOutcome.Targets>(pending.join())
        assertEquals(listOf(IdeDeclarationTarget.Project(ProjectPath.file("src/main.kt"), EditorRange(0, 3))), outcome.values)
    }

    @Test
    fun `hover type navigation refuses a dismissed or replaced card`() {
        val fixture = fixture("val answer = 42")
        val active = fixture.open()
        val token = EditorRange(4, 10)
        val link =
            ru.lazyhat.compukters.ide.analysis
                .HoverTypeLink("Int", "class Int", null, projectLocation(4, 10), 12)
        fixture.coordinator.pointerMoved(token, 6, false)
        val info = EditorExpressionInfo(path(), token, "Int", "val answer: Int", DeclarationOrigin.Project, typeLinks = listOf(link))
        fixture.requests.completeHover(
            AnalysisClientResult.Success(AnalysisResult.ExpressionInfo.create(active.identity, info, mapOf(path() to 64))),
        )
        val hover = assertIs<IdeSemanticInteraction.Hover>(activeState(fixture).interaction)
        assertEquals(IdeDeclarationTarget.Project(ProjectPath.file("src/main.kt"), token), fixture.coordinator.hoverTypeTarget(hover, 0))
        fixture.coordinator.pointerMoved(null, null, false)
        assertEquals(null, fixture.coordinator.hoverTypeTarget(hover, 0))
    }

    @Test
    fun `confirmed Ctrl probe is reused for declaration navigation`() {
        val fixture = fixture("val answer = 42")
        val active = fixture.open()
        val token = EditorRange(4, 10)
        fixture.coordinator.pointerMoved(token, offsetUtf16 = 6, controlDown = true)
        fixture.requests.completeProbe(declaration(active.identity, projectLocation(4, 10)))

        val outcome = fixture.coordinator.goToDeclaration(token, offsetUtf16 = 6).join()

        assertIs<IdeDeclarationOutcome.Targets>(outcome)
        assertTrue(fixture.requests.navigationRequests.isEmpty())
    }

    @Test
    fun `edits invalidate semantic interaction and reject late pointer results`() {
        val fixture = fixture("val answer = 42")
        val active = fixture.open()
        fixture.coordinator.pointerMoved(EditorRange(4, 10), offsetUtf16 = 6, controlDown = false)

        fixture.coordinator.sourceChanged(
            fixture.project,
            path(),
            "xval answer = 42",
            documentRevision = 1,
            insertedText = "x",
            caretOffsetUtf16 = 1,
            change = insertion(0, 0, 1),
        )
        fixture.requests.completeHover(expressionInfo(active.identity, EditorRange(4, 10)))

        assertIs<IdeSemanticInteraction.None>(activeState(fixture).interaction)
        assertTrue(fixture.requests.pointerCancelCount > 0)
    }

    @Test
    fun `multiple declarations publish a bounded chooser and selection can be dismissed`() {
        val fixture = fixture("fun one() = Unit\nfun two() = Unit\nval ref = ::one")
        val active = fixture.open()
        val token = EditorRange(46, 49)
        val pending = fixture.coordinator.goToDeclaration(token, offsetUtf16 = 47)
        fixture.requests.completeNavigation(
            AnalysisClientResult.Success(
                AnalysisResult.Declaration.create(
                    active.identity,
                    listOf(projectLocation(4, 7), projectLocation(21, 24)),
                    mapOf(path() to fixture.text.length),
                ),
            ),
        )

        assertIs<IdeDeclarationOutcome.Targets>(pending.join())
        assertEquals(0, assertIs<IdeSemanticInteraction.Chooser>(activeState(fixture).interaction).selectedIndex)
        fixture.coordinator.moveDeclarationChoice(1)
        assertEquals(1, assertIs<IdeSemanticInteraction.Chooser>(activeState(fixture).interaction).selectedIndex)
        assertEquals(
            IdeDeclarationTarget.Project(ProjectPath.file("src/main.kt"), EditorRange(21, 24)),
            fixture.coordinator.acceptDeclarationChoice(),
        )
        assertIs<IdeSemanticInteraction.None>(activeState(fixture).interaction)
    }

    @Test
    fun `unavailable and failed declaration requests produce explicit bounded outcomes`() {
        val fixture = fixture("val answer = 42")
        val active = fixture.open()
        val bundle =
            ru.lazyhat.compukters.ide.analysis
                .AnalysisModuleIdentity("std.core", hash(9))

        val unavailable = fixture.coordinator.goToDeclaration(EditorRange(4, 10), 6)
        fixture.requests.completeNavigation(
            AnalysisClientResult.Success(
                AnalysisResult.Declaration.create(
                    active.identity,
                    listOf(DeclarationLocation.SourceUnavailable(DeclarationOrigin.Platform(bundle))),
                    mapOf(path() to fixture.text.length),
                ),
            ),
        )
        assertEquals(IdeDeclarationOutcome.SourceUnavailable(bundle), unavailable.join())

        val failed = fixture.coordinator.goToDeclaration(EditorRange(4, 10), 6)
        fixture.requests.completeNavigation(AnalysisClientResult.Failure(AnalysisFailureKind.InternalAnalysis, "x".repeat(5_000)))
        assertTrue(assertIs<IdeDeclarationOutcome.Failed>(failed.join()).detail.length <= 4_096)
    }

    @Test
    fun `platform declaration becomes a lightweight target only when exact source was admitted`() {
        val bundle =
            ru.lazyhat.compukters.ide.analysis
                .AnalysisModuleIdentity("std.core", hash(9))
        val sourcePath = VirtualSourcePath.kotlin("compukter/api/Sample.kt")
        val sourceText = "class Sample"
        val catalog = IdeAttachedSourceCatalog.of(mapOf(bundle to mapOf(sourcePath to sourceText)), 1, 1, 64, 64)
        val fixture = fixture("val answer = 42", attachedSources = catalog)
        val active = fixture.open()
        val pending = fixture.coordinator.goToDeclaration(EditorRange(4, 10), 6)

        fixture.requests.completeNavigation(
            AnalysisClientResult.Success(
                AnalysisResult.Declaration.create(
                    active.identity,
                    listOf(
                        DeclarationLocation.Source(
                            DeclarationOrigin.Platform(bundle),
                            sourcePath,
                            EditorRange(6, 12),
                        ),
                    ),
                    mapOf(path() to fixture.text.length),
                    platformSourceLengthsUtf16 = mapOf(bundle to mapOf(sourcePath to sourceText.length)),
                ),
            ),
        )

        val target = assertIs<IdeDeclarationOutcome.Targets>(pending.join()).values.single()
        assertEquals(IdeDeclarationTarget.AttachedSource(bundle, sourcePath, EditorRange(6, 12)), target)
        assertEquals(sourceText, fixture.coordinator.attachedSource(bundle, sourcePath))
    }

    @Test
    fun `platform declaration with no exact catalog entry reports source unavailable`() {
        val bundle =
            ru.lazyhat.compukters.ide.analysis
                .AnalysisModuleIdentity("std.core", hash(9))
        val sourcePath = VirtualSourcePath.kotlin("compukter/api/Sample.kt")
        val fixture = fixture("val answer = 42")
        val active = fixture.open()
        val pending = fixture.coordinator.goToDeclaration(EditorRange(4, 10), 6)

        fixture.requests.completeNavigation(
            AnalysisClientResult.Success(
                AnalysisResult.Declaration.create(
                    active.identity,
                    listOf(DeclarationLocation.Source(DeclarationOrigin.Platform(bundle), sourcePath, EditorRange(6, 12))),
                    mapOf(path() to fixture.text.length),
                    platformSourceLengthsUtf16 = mapOf(bundle to mapOf(sourcePath to 12)),
                ),
            ),
        )

        assertEquals(IdeDeclarationOutcome.SourceUnavailable(bundle), pending.join())
    }

    private fun telemetryTarget(
        sourcePath: VirtualSourcePath,
        sourceText: String,
    ): Pair<TargetCompileProfile, AnalysisModuleIdentity> {
        val moduleId = PlatformModuleId("fixture", "api")
        val bundle =
            AddonGuestApiBundleCodec.assemble(
                addon = "fixture",
                platformAbi = PlatformBundleCodec.SUPPORTED_PLATFORM_ABI,
                module =
                    PlatformModule(
                        moduleId,
                        "1.0.0",
                        emptyList(),
                        ImmutableBytes.of(byteArrayOf(1)),
                        null,
                        listOf(PlatformSource(sourcePath.value, ImmutableBytes.of(sourceText.encodeToByteArray()))),
                        emptyList(),
                        emptyList(),
                    ),
                capabilitySchemas = emptyList(),
                bindings = emptyList(),
            )
        val payloadBytes = AddonGuestApiBundleCodec.encode(bundle)
        val identity =
            AnalysisModuleIdentity(
                bundle.moduleDescriptor.id.toString(),
                Hash256.of(bundle.identity.contentHash.toByteArray()),
            )
        val payload =
            TrustedBundlePayload(
                TrustedBundleIdentity.of(bundle.identity.id, identity.hash),
                BinaryValue.of(payloadBytes),
            )
        val target =
            TargetCompileProfile(
                TEST_TOOLCHAIN,
                listOf(ResolvedModule(ModuleId.parse(identity.name), ApiMajor(1), "1.0.0", identity.hash)),
                WorkerLimits(),
                listOf(payload),
            )
        return target to identity
    }

    @Test
    fun `oversized target preserves packaged navigation and permits a later target`() {
        val path = VirtualSourcePath.kotlin("fixture/telemetry/Telemetry.kt")
        val packaged = AnalysisModuleIdentity("stdlib:core", hash(7))
        val catalog = IdeAttachedSourceCatalog.of(mapOf(packaged to mapOf(path to "x")), 2, 1, 32, 32)
        val fixture = fixture("val answer = 42", attachedSources = catalog)
        fixture.open()
        val (oversized, rejected) = telemetryTarget(path, "x".repeat(33))
        fixture.coordinator.updateTargetProfile(oversized)
        assertNull(fixture.coordinator.attachedSource(rejected, path))
        assertEquals("x", fixture.coordinator.attachedSource(packaged, path))
        val (next, identity) = telemetryTarget(path, "object Telemetry")
        fixture.coordinator.updateTargetProfile(next)
        assertEquals("object Telemetry", fixture.coordinator.attachedSource(identity, path))
        fixture.coordinator.close()
    }

    @Test
    fun `addon declaration navigates when packaged sources exhaust their separate file budget`() {
        val sourcePath = VirtualSourcePath.kotlin("fixture/telemetry/Telemetry.kt")
        val sourceText = "package fixture.telemetry\nobject Telemetry"
        val (target, identity) = telemetryTarget(sourcePath, sourceText)
        val packagedIdentity = AnalysisModuleIdentity("stdlib:core", hash(7))
        val packagedSources = (0 until 64).associate { VirtualSourcePath.kotlin("packaged/Source$it.kt") to "x" }
        val fixture =
            fixture(
                "val answer = 42",
                attachedSources = IdeAttachedSourceCatalog.of(mapOf(packagedIdentity to packagedSources), 2, 64, 128, 128),
            )
        val active = fixture.open()
        fixture.coordinator.updateTargetProfile(target)
        val pending = fixture.coordinator.goToDeclaration(EditorRange(4, 10), 6)

        fixture.requests.completeNavigation(
            AnalysisClientResult.Success(
                AnalysisResult.Declaration.create(
                    active.identity,
                    listOf(
                        DeclarationLocation.Source(
                            DeclarationOrigin.Platform(identity),
                            sourcePath,
                            EditorRange(sourceText.indexOf("Telemetry"), sourceText.length),
                        ),
                    ),
                    mapOf(path() to fixture.text.length),
                    platformSourceLengthsUtf16 = mapOf(identity to mapOf(sourcePath to sourceText.length)),
                ),
            ),
        )

        assertEquals(
            IdeDeclarationTarget.AttachedSource(
                identity,
                sourcePath,
                EditorRange(sourceText.indexOf("Telemetry"), sourceText.length),
            ),
            assertIs<IdeDeclarationOutcome.Targets>(pending.join()).values.single(),
        )
        assertEquals(sourceText, fixture.coordinator.attachedSource(identity, sourcePath))
        assertEquals("x", fixture.coordinator.attachedSource(packagedIdentity, VirtualSourcePath.kotlin("packaged/Source0.kt")))
        fixture.coordinator.updateTargetProfile(null)
        assertNull(fixture.coordinator.attachedSource(identity, sourcePath))
        assertEquals("x", fixture.coordinator.attachedSource(packagedIdentity, VirtualSourcePath.kotlin("packaged/Source0.kt")))
    }

    @Test
    fun `typing at a missing token clears its marker while earlier edits shift it`() {
        val missing = EditorDiagnostic(EditorDiagnosticSeverity.Error, "Expected", path(), EditorRange(4, 4))
        val presentation = IdeAnalysisPresentation.of(listOf(missing), emptyList())
        val shifted = presentation.rebase(path(), insertion(1, 0, 1))
        assertEquals(listOf(missing.copy(range = EditorRange(5, 5))), shifted.diagnostics)
        assertTrue(shifted.rebase(path(), insertion(5, 1, 2)).diagnostics.isEmpty())
    }

    @Test
    fun `edits inside a reported problem preserve the surviving UTF16 range until a fresh diagnostic pass`() {
        val original = EditorDiagnostic(EditorDiagnosticSeverity.Error, "Unresolved", path(), EditorRange(2, 6))
        val presentation = IdeAnalysisPresentation.of(listOf(original), emptyList())
        val inserted = presentation.rebase(path(), insertion(4, 0, 1).copy(insertedCodeUnits = 2))
        assertEquals(listOf(original.copy(range = EditorRange(2, 8))), inserted.diagnostics)
        val partial = insertion(0, 1, 2).copy(oldRange = EditorRange(0, 4), insertedCodeUnits = 0)
        val shortened = inserted.rebase(path(), partial)
        assertEquals(listOf(original.copy(range = EditorRange(0, 4))), shortened.diagnostics)
        assertTrue(shortened.rebase(path(), partial.copy(oldRevision = 2, newRevision = 3)).diagnostics.isEmpty())
    }

    @Test
    fun `presentation rebases compatible semantic tokens and retains untouched diagnostics`() {
        val otherPath = VirtualSourcePath.kotlin("src/other.kt")
        val before = SemanticToken(path(), EditorRange(0, 3), SemanticCategory.Property)
        val intersecting = SemanticToken(path(), EditorRange(9, 11), SemanticCategory.LocalVariable)
        val after = SemanticToken(path(), EditorRange(12, 16), SemanticCategory.Function)
        val other = SemanticToken(otherPath, EditorRange(10, 12), SemanticCategory.Class)
        val diagnostic = EditorDiagnostic(EditorDiagnosticSeverity.Warning, "pending", path(), EditorRange(0, 3))
        val presentation = IdeAnalysisPresentation.of(listOf(diagnostic), listOf(before, intersecting, after, other))
        val change =
            EditorChange(
                oldRevision = 0,
                newRevision = 1,
                oldRange = EditorRange(10, 12),
                insertedCodeUnits = 5,
                oldAffectedLines = 0..0,
                newAffectedLines = 0..0,
                origin = EditorChangeOrigin.User,
            )

        val rebased = presentation.rebase(path(), change)

        assertEquals(listOf(diagnostic), rebased.diagnostics)
        assertEquals(
            listOf(
                before,
                SemanticToken(path(), EditorRange(15, 19), SemanticCategory.Function),
                other,
            ),
            rebased.semanticTokens,
        )
    }

    @Test
    fun `current presentation overrides lexical style and admits diagnostics`() {
        val fixture = fixture("val answer = 42")
        val active = fixture.open()
        val token = SemanticToken(path(), EditorRange(4, 10), SemanticCategory.LocalVariable)
        val diagnostic = EditorDiagnostic(EditorDiagnosticSeverity.Warning, "unused", path(), EditorRange(4, 10))
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    active.identity,
                    SnapshotPresentation.create(
                        active.identity,
                        mapOf(path() to fixture.text.length),
                        diagnostics = listOf(diagnostic),
                        semanticTokens = listOf(token),
                    ),
                ),
            ),
        )

        val state = assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
        assertEquals(listOf(diagnostic), state.presentation.diagnostics)
        assertEquals(
            IdeHighlightStyle.Semantic(SemanticCategory.LocalVariable),
            state.presentation.styleAt(path(), 5, KotlinLexicalKind.Identifier),
        )
        assertEquals(
            IdeHighlightStyle.Lexical(KotlinLexicalKind.Keyword),
            state.presentation.styleAt(path(), 0, KotlinLexicalKind.Keyword),
        )
    }

    @Test
    fun `pending analysis preserves rebased semantic tokens across repeated edits`() {
        val fixture = fixture("val answer = 42")
        val initial = fixture.open()
        val token = SemanticToken(path(), EditorRange(4, 10), SemanticCategory.LocalVariable)
        val diagnostic = EditorDiagnostic(EditorDiagnosticSeverity.Warning, "unused", path(), token.range)
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    initial.identity,
                    SnapshotPresentation.create(
                        initial.identity,
                        mapOf(path() to fixture.text.length),
                        diagnostics = listOf(diagnostic),
                        semanticTokens = listOf(token),
                    ),
                ),
            ),
        )
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    initial.identity,
                    EditorRange(4, 10),
                    listOf(CompletionItem("answer", "answer", CompletionKind.Property)),
                    fixture.text.length,
                ),
            ),
        )

        fixture.coordinator.sourceChanged(
            fixture.project,
            path(),
            "xval answer = 42",
            documentRevision = 1,
            insertedText = "x",
            change = insertion(0, 0, 1),
        )

        val firstPending = assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
        assertEquals(listOf(token.copy(range = EditorRange(5, 11))), firstPending.presentation.semanticTokens)
        assertEquals(listOf(diagnostic.copy(range = EditorRange(5, 11))), firstPending.presentation.diagnostics)
        assertNull(firstPending.completion)

        fixture.coordinator.sourceChanged(
            fixture.project,
            path(),
            "yxval answer = 42",
            documentRevision = 2,
            insertedText = "y",
            change = insertion(0, 1, 2),
        )

        val secondPending = assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
        assertEquals(listOf(token.copy(range = EditorRange(6, 12))), secondPending.presentation.semanticTokens)

        val fresh = fixture.requests.snapshots.last()
        val freshToken = SemanticToken(path(), EditorRange(6, 12), SemanticCategory.Property)
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    fresh.identity,
                    SnapshotPresentation.create(
                        fresh.identity,
                        mapOf(path() to fixture.text.length),
                        semanticTokens = listOf(freshToken),
                    ),
                ),
            ),
        )

        assertEquals(
            listOf(freshToken),
            assertIs<IdeAnalysisState.Active>(fixture.coordinator.state()).presentation.semanticTokens,
        )
    }

    @Test
    fun `stale source and profile results cannot replace current presentation`() {
        val fixture = fixture("val answer = 42")
        val active = fixture.open()
        val staleSource = active.identity.copy(source = SourceSnapshotIdentity.of(source("val stale = 0")))
        val staleProfile = active.identity.copy(profile = AnalysisProfileIdentity(hash(99)))

        listOf(staleSource, staleProfile).forEach { identity ->
            fixture.publish(
                AnalysisClientResult.Success(
                    AnalysisResult.Presentation(
                        identity,
                        SnapshotPresentation.create(identity, mapOf(path() to fixture.text.length)),
                    ),
                ),
            )
        }

        val state = assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
        assertEquals(active.identity, state.identity)
        assertTrue(state.presentation.semanticTokens.isEmpty())
    }

    @Test
    fun `identifier and dot edits trigger automatic completion while manual completion is immediate`() {
        val fixture = fixture("val value = foo")
        fixture.open()

        fixture.coordinator.sourceChanged(fixture.project, path(), "val value = foo.", 1, ".")
        fixture.coordinator.sourceChanged(fixture.project, path(), "val value = foo.b", 2, "b")
        fixture.coordinator.sourceChanged(fixture.project, path(), "val value = foo.b ", 3, " ")
        fixture.coordinator.manualCompletion()

        assertEquals(listOf(16, 17), fixture.requests.automaticOffsets)
        assertEquals(listOf(18), fixture.requests.manualOffsets)

        fixture.coordinator.reload()
        assertEquals(listOf(18), fixture.requests.manualOffsets)
    }

    @Test
    fun `completion closes on focus and file changes while failures preserve lexical fallback`() {
        val fixture = fixture("pr")
        val active = fixture.open()
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    active.identity,
                    EditorRange(0, 2),
                    listOf(CompletionItem("println", "println", CompletionKind.Function)),
                    fixture.text.length,
                ),
            ),
        )
        assertIs<IdeCompletionState>(assertIs<IdeAnalysisState.Active>(fixture.coordinator.state()).completion)

        fixture.coordinator.focusLost()
        assertNull(assertIs<IdeAnalysisState.Active>(fixture.coordinator.state()).completion)

        fixture.publish(AnalysisClientResult.Failure(AnalysisFailureKind.InternalAnalysis, "boom"))
        val unavailable = assertIs<IdeAnalysisState.Unavailable>(fixture.coordinator.state())
        assertEquals("Analysis unavailable", unavailable.status)

        fixture.coordinator.closeFile()
        assertIs<IdeAnalysisState.Idle>(fixture.coordinator.state())
        fixture.publish(AnalysisClientResult.Stale)
        assertIs<IdeAnalysisState.Idle>(fixture.coordinator.state())
    }

    @Test
    fun `an edit made while project input loads becomes the only admitted snapshot`() {
        val fixture = AnalysisFixture("val old = 1", deferredInput = true)
        fixture.coordinator.open(fixture.project, path(), fixture.text, 0)

        fixture.coordinator.sourceChanged(fixture.project, path(), "val newest = 2", 1, "2")
        fixture.completeInput()

        val snapshot = fixture.requests.snapshots.single()
        assertEquals(
            "val newest = 2",
            snapshot.sources.sources
                .single()
                .content
                .toByteArray()
                .decodeToString(),
        )
        assertEquals(listOf("val newest = 2".length), fixture.requests.automaticOffsets)
    }

    @Test
    fun `completion admission rejects a document revision not represented by its snapshot`() {
        val fixture = fixture("pr")
        val active = fixture.open()
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    active.identity,
                    EditorRange(0, 2),
                    listOf(CompletionItem("println", "println", CompletionKind.Function)),
                    fixture.text.length,
                ),
            ),
        )
        val document = EditorDocument("pr")
        document.type("x")

        assertEquals(null, fixture.coordinator.selectCompletion(document, path()))
        assertEquals("xpr", document.materialize())
    }

    @Test
    fun `reload obtains fresh project input without closing the active editor`() {
        val fixture = fixture("val answer = 42")
        fixture.open()

        fixture.coordinator.reload()

        assertEquals(2, fixture.requests.snapshots.size)
        assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
    }

    @Test
    fun `completion selection does not mutate the document before controller acceptance`() {
        val fixture = AnalysisFixture("val old = 1", rejectedText = "val broken =")
        val old = fixture.open()

        fixture.coordinator.sourceChanged(fixture.project, path(), "val broken =", 1, "=")
        assertIs<IdeAnalysisState.Unavailable>(fixture.coordinator.state())
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    old.identity,
                    SnapshotPresentation.create(old.identity, mapOf(path() to "val old = 1".length)),
                ),
            ),
        )

        assertIs<IdeAnalysisState.Unavailable>(fixture.coordinator.state())
    }

    @Test
    fun `automatic completion expectation and fresh results use current document revision`() {
        val latency = RecordingVisibleLatencyTrace()
        val initial = "fun candidate() = Unit\nfun main() { can }"
        val fixture = fixture(initial, latency)
        fixture.open()
        val insertionOffset = initial.indexOf("can }") + "can".length

        fixture.coordinator.sourceChanged(
            fixture.project,
            path(),
            initial.replaceRange(insertionOffset, insertionOffset, "d"),
            documentRevision = 1,
            insertedText = "d",
            caretOffsetUtf16 = insertionOffset + 1,
            change = insertion(insertionOffset, 0, 1),
        )
        assertEquals(listOf(1L), latency.automaticExpected)

        val current = fixture.requests.snapshots.last()
        val token = SemanticToken(path(), EditorRange(4, 13), SemanticCategory.Function)
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    current.identity,
                    SnapshotPresentation.create(
                        current.identity,
                        mapOf(path() to fixture.text.length),
                        semanticTokens = listOf(token),
                    ),
                ),
            ),
        )
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    current.identity,
                    EditorRange(insertionOffset - 3, insertionOffset + 1),
                    listOf(CompletionItem("candidate", "candidate", CompletionKind.Function)),
                    fixture.text.length,
                ),
            ),
        )

        assertEquals(
            listOf(
                IdeVisibleLatencyKind.Presentation to 1L,
                IdeVisibleLatencyKind.AutomaticCompletion to 1L,
            ),
            latency.published.takeLast(2),
        )
    }

    @Test
    fun `rebased provisional and stale results publish no fresh latency event`() {
        val latency = RecordingVisibleLatencyTrace()
        val fixture = fixture("val answer = 42", latency)
        val initial = fixture.open()
        val token = SemanticToken(path(), EditorRange(4, 10), SemanticCategory.LocalVariable)
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    initial.identity,
                    SnapshotPresentation.create(
                        initial.identity,
                        mapOf(path() to fixture.text.length),
                        semanticTokens = listOf(token),
                    ),
                ),
            ),
        )
        latency.published.clear()

        fixture.coordinator.sourceChanged(
            fixture.project,
            path(),
            "xval answer = 42",
            documentRevision = 1,
            insertedText = "x",
            caretOffsetUtf16 = 1,
            change = insertion(0, 0, 1),
        )
        assertTrue(assertIs<IdeAnalysisState.Active>(fixture.coordinator.state()).presentation.semanticTokens.isNotEmpty())
        assertTrue(latency.published.isEmpty())

        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    initial.identity,
                    SnapshotPresentation.create(
                        initial.identity,
                        mapOf(path() to "val answer = 42".length),
                        semanticTokens = listOf(token),
                    ),
                ),
            ),
        )
        assertTrue(latency.published.isEmpty())
    }

    @Test
    fun `accepted completion starts its edit trace before rebuilding analysis`() {
        val latency = RecordingVisibleLatencyTrace()
        val fixture = fixture("pr", latency)
        val active = fixture.open()
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    active.identity,
                    EditorRange(0, 2),
                    listOf(CompletionItem("println", "println", CompletionKind.Function)),
                    fixture.text.length,
                ),
            ),
        )
        latency.events.clear()
        fixture.requests.onSourceChanged = { snapshot ->
            fixture.publish(
                AnalysisClientResult.Success(
                    AnalysisResult.Presentation(
                        snapshot.identity,
                        SnapshotPresentation.create(snapshot.identity, mapOf(path() to "println".length)),
                    ),
                ),
            )
        }

        val document = EditorDocument("pr")
        val selected = checkNotNull(fixture.coordinator.selectCompletion(document, path()))

        assertEquals("println", selected.entry.proposal.insertText)
        assertEquals("pr", document.materialize())
        assertEquals(emptyList(), latency.events)
    }

    @Test
    fun `empty automatic completion terminates its trace without publication`() {
        val latency = RecordingVisibleLatencyTrace()
        val fixture = fixture("pr", latency)
        fixture.open()
        fixture.coordinator.sourceChanged(
            fixture.project,
            path(),
            "pri",
            documentRevision = 1,
            insertedText = "i",
            caretOffsetUtf16 = 3,
            change = insertion(2, 0, 1),
        )
        val current = fixture.requests.snapshots.last()
        fixture.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(current.identity, EditorRange(0, 3), emptyList(), fixture.text.length),
            ),
        )

        assertEquals(listOf(IdeVisibleLatencyKind.AutomaticCompletion to 1L), latency.unavailable)
        assertTrue(IdeVisibleLatencyKind.AutomaticCompletion to 1L !in latency.published)
    }

    @Test
    fun `analysis unavailable terminates matching traces`() {
        val latency = RecordingVisibleLatencyTrace()
        val fixture = fixture("pr", latency)
        fixture.open()
        fixture.coordinator.sourceChanged(
            fixture.project,
            path(),
            "pri",
            documentRevision = 1,
            insertedText = "i",
            caretOffsetUtf16 = 3,
            change = insertion(2, 0, 1),
        )

        fixture.publish(AnalysisClientResult.Failure(AnalysisFailureKind.InternalAnalysis, "boom"))

        assertEquals(
            listOf(
                IdeVisibleLatencyKind.Presentation to 1L,
                IdeVisibleLatencyKind.AutomaticCompletion to 1L,
            ),
            latency.unavailable,
        )
        assertIs<IdeAnalysisState.Unavailable>(fixture.coordinator.state())
    }

    private fun fixture(
        text: String,
        visibleLatency: IdeVisibleLatencyTrace = IdeVisibleLatencyTrace.None,
        attachedSources: IdeAttachedSourceCatalog = IdeAttachedSourceCatalog.empty(),
    ) = AnalysisFixture(text, visibleLatency = visibleLatency, attachedSources = attachedSources)

    private fun source(text: String) =
        ProjectSnapshot.of(listOf(ProjectSource(path(), BinaryValue.of(text.encodeToByteArray()))), ANALYSIS_LIMITS)

    private fun insertion(
        offset: Int,
        oldRevision: Long,
        newRevision: Long,
    ) = EditorChange(
        oldRevision,
        newRevision,
        EditorRange(offset, offset),
        insertedCodeUnits = 1,
        oldAffectedLines = 0..0,
        newAffectedLines = 0..0,
        origin = EditorChangeOrigin.User,
    )

    private fun expressionInfo(
        identity: AnalysisSnapshotIdentity,
        range: EditorRange,
    ) = AnalysisClientResult.Success(
        AnalysisResult.ExpressionInfo.create(
            identity,
            EditorExpressionInfo(path(), range, "kotlin.Int", "val answer: kotlin.Int", DeclarationOrigin.Project),
            mapOf(path() to 64),
        ),
    )

    private fun declaration(
        identity: AnalysisSnapshotIdentity,
        location: DeclarationLocation,
    ) = AnalysisClientResult.Success(
        AnalysisResult.Declaration.create(identity, listOf(location), mapOf(path() to 64)),
    )

    private fun projectLocation(
        start: Int,
        end: Int,
    ) = DeclarationLocation.Source(DeclarationOrigin.Project, path(), EditorRange(start, end))

    private fun activeState(fixture: AnalysisFixture) = assertIs<IdeAnalysisState.Active>(fixture.coordinator.state())
}

private class AnalysisFixture(
    initialText: String,
    private val deferredInput: Boolean = false,
    private val rejectedText: String? = null,
    visibleLatency: IdeVisibleLatencyTrace = IdeVisibleLatencyTrace.None,
    attachedSources: IdeAttachedSourceCatalog = IdeAttachedSourceCatalog.empty(),
    private val extraSources: List<ProjectSource> = emptyList(),
    preparationScheduler: AnalysisTaskScheduler = ImmediateAnalysisTaskScheduler,
) {
    var text = initialText
    var beforeSnapshot: (String) -> Unit = {}
    val preparedTexts = mutableListOf<String>()
    val descriptor = ProjectCatalog.open(createTempDirectory("compukters-analysis-")).create("demo")
    val project: ProjectHandle = descriptor.handle
    val requests = RecordingRequests()
    private val profile = AnalysisProfileIdentity(hash(2))
    private val inputFuture = CompletableFuture<IdeBuildInput>()
    val coordinator =
        IdeAnalysisCoordinator(
            inputLoader =
                IdeAnalysisInputLoader {
                    if (deferredInput) inputFuture else CompletableFuture.completedFuture(input())
                },
            snapshotFactory =
                IdeAnalysisSnapshotFactory { input, activePath, activeText, _ ->
                    beforeSnapshot(activeText)
                    preparedTexts += activeText
                    require(activeText != rejectedText) { "rejected analysis source" }
                    snapshot(input, activePath, activeText)
                },
            requestFactory = IdeAnalysisRequestFactory { sink -> requests.apply { this.sink = sink } },
            visibleLatency = visibleLatency,
            attachedSources = attachedSources,
            platformCatalog = TEST_PLATFORM_CATALOG,
            preparationScheduler = preparationScheduler,
        )

    fun open(): AdmittedAnalysisSnapshot {
        coordinator.open(project, path(), text, 0)
        return requests.snapshots.last()
    }

    fun publish(result: AnalysisClientResult) = requests.sink.publish(result)

    fun completeInput() {
        inputFuture.complete(input())
    }

    private fun input(): IdeBuildInput =
        IdeBuildInput(
            project,
            descriptor.handle.canonicalPath
                .resolve("compukter.toml")
                .readBytes(),
            null,
            ProjectSnapshot.of((source(text).sources + extraSources).sortedBy { it.path.value }, ANALYSIS_LIMITS),
        )

    private fun snapshot(
        input: IdeBuildInput,
        activePath: VirtualSourcePath,
        activeText: String,
    ): AdmittedAnalysisSnapshot {
        text = activeText
        val sources =
            ProjectSnapshot.of(
                input.sources.sources.map { source ->
                    if (source.path == activePath) ProjectSource(activePath, BinaryValue.of(activeText.encodeToByteArray())) else source
                },
                ANALYSIS_LIMITS,
            )
        val identity = AnalysisSnapshotIdentity(SourceSnapshotIdentity.of(sources), profile)
        return AdmittedAnalysisSnapshot(
            identity,
            sources,
            AdmittedAnalysisProfile(
                profile,
                ru.lazyhat.compukters.ide.analysis.protocol
                    .AdmittedAnalysisPlatform(Hash256.zero(), emptyList()),
            ),
            AnalysisLimits(),
        )
    }
}

private class RecordingRequests : AnalysisRequestCoordinator {
    val diagnosticPolicies = mutableListOf<Boolean>()

    override fun setDiagnosticsEnabled(
        enabled: Boolean,
        activePath: VirtualSourcePath,
    ) {
        diagnosticPolicies += enabled
    }

    lateinit var sink: AnalysisResultSink
    val snapshots = mutableListOf<AdmittedAnalysisSnapshot>()
    val automaticOffsets = mutableListOf<Int>()
    val manualOffsets = mutableListOf<Int>()
    val hoverRequests = mutableListOf<CompletableFuture<AnalysisClientResult>>()
    val occurrencesRequests = mutableListOf<CompletableFuture<List<AnalysisClientResult>>>()
    val probeRequests = mutableListOf<CompletableFuture<AnalysisClientResult>>()
    val navigationRequests = mutableListOf<CompletableFuture<AnalysisClientResult>>()
    var pointerCancelCount = 0
    var onSourceChanged: ((AdmittedAnalysisSnapshot) -> Unit)? = null

    override fun sourceChanged(
        snapshot: AdmittedAnalysisSnapshot,
        activePath: VirtualSourcePath,
    ) {
        snapshots += snapshot
        onSourceChanged?.invoke(snapshot)
    }

    override fun automaticCompletion(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ) {
        automaticOffsets += offsetUtf16
    }

    override fun manualCompletion(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> {
        manualOffsets += offsetUtf16
        return CompletableFuture()
    }

    override fun hoverInfo(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> = CompletableFuture<AnalysisClientResult>().also(hoverRequests::add)

    override fun symbolOccurrences(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<List<AnalysisClientResult>> = CompletableFuture<List<AnalysisClientResult>>().also(occurrencesRequests::add)

    override fun declarationProbe(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> = CompletableFuture<AnalysisClientResult>().also(probeRequests::add)

    override fun declaration(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> = CompletableFuture<AnalysisClientResult>().also(navigationRequests::add)

    override fun cancelPointerInteraction() {
        pointerCancelCount++
    }

    fun completeHover(result: AnalysisClientResult) {
        hoverRequests.last().complete(result)
    }

    fun completeProbe(result: AnalysisClientResult) {
        probeRequests.last().complete(result)
    }

    fun completeNavigation(result: AnalysisClientResult) {
        navigationRequests.last().complete(result)
    }

    override fun close() = Unit
}

private class RecordingVisibleLatencyTrace : IdeVisibleLatencyTrace {
    val edits = mutableListOf<Long>()
    val automaticExpected = mutableListOf<Long>()
    val published = mutableListOf<Pair<IdeVisibleLatencyKind, Long>>()
    val observed = mutableListOf<Long>()
    val unavailable = mutableListOf<Pair<IdeVisibleLatencyKind, Long>>()
    val events = mutableListOf<VisibleLatencyEvent>()
    var drops = 0

    override fun editApplied(documentRevision: Long) {
        edits += documentRevision
        events += VisibleLatencyEvent.EditApplied(documentRevision)
    }

    override fun automaticCompletionExpected(documentRevision: Long) {
        automaticExpected += documentRevision
    }

    override fun analysisPublished(
        kind: IdeVisibleLatencyKind,
        documentRevision: Long,
    ) {
        published += kind to documentRevision
        events += VisibleLatencyEvent.AnalysisPublished(kind, documentRevision)
    }

    override fun controllerObserved(documentRevision: Long) {
        observed += documentRevision
    }

    override fun frameExtracted(
        documentRevision: Long,
        presentationVisible: Boolean,
        completionVisible: Boolean,
    ) = Unit

    override fun resultUnavailable(
        kind: IdeVisibleLatencyKind,
        documentRevision: Long,
    ) {
        unavailable += kind to documentRevision
    }

    override fun dropActive() {
        drops++
    }
}

private sealed interface VisibleLatencyEvent {
    data class EditApplied(
        val documentRevision: Long,
    ) : VisibleLatencyEvent

    data class AnalysisPublished(
        val kind: IdeVisibleLatencyKind,
        val documentRevision: Long,
    ) : VisibleLatencyEvent
}

private fun path() = VirtualSourcePath.kotlin("src/main.kt")

private fun source(text: String) =
    ProjectSnapshot.of(
        listOf(ProjectSource(path(), BinaryValue.of(text.encodeToByteArray()))),
        ANALYSIS_LIMITS,
    )

private fun hash(seed: Int) = Hash256.of(ByteArray(32) { seed.toByte() })

private val ANALYSIS_LIMITS = WorkerLimits(sourceFiles = 8, sourceFileBytes = 4096, sourceBytes = 8192)

internal class ControlledPreparationScheduler : AnalysisTaskScheduler {
    val delays = mutableListOf<Long>()
    private val tasks = mutableListOf<() -> Unit>()
    var closed = false
    val pendingCount: Int get() = tasks.size

    override fun schedule(
        delayNanos: Long,
        action: () -> Unit,
    ): AnalysisScheduledTask {
        check(!closed)
        delays += delayNanos
        tasks += action
        return AnalysisScheduledTask { tasks.remove(action) }
    }

    fun runNext() {
        tasks.removeAt(0).invoke()
    }

    override fun close() {
        closed = true
        tasks.clear()
    }
}
