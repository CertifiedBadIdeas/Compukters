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

package ru.lazyhat.compukters.ide.client.controller

import ru.lazyhat.compukters.compiler.worker.protocol.BinaryValue
import ru.lazyhat.compukters.compiler.worker.protocol.Hash256
import ru.lazyhat.compukters.compiler.worker.protocol.LibraryPreparationResult
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerLimits
import ru.lazyhat.compukters.ide.client.analysis.presentationOrNull
import ru.lazyhat.compukters.ide.client.build.IdeBuildCoordinator
import ru.lazyhat.compukters.ide.client.build.IdeBuildServices
import ru.lazyhat.compukters.ide.client.build.IdeBuildState
import ru.lazyhat.compukters.ide.client.files.IdeComputerTransferState
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeDialogState
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.client.state.IdeEditorSource
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.client.target.IdeAttachResult
import ru.lazyhat.compukters.ide.client.target.IdeAttachedTarget
import ru.lazyhat.compukters.ide.client.target.IdeDeployResult
import ru.lazyhat.compukters.ide.client.target.IdeDeploymentPath
import ru.lazyhat.compukters.ide.client.target.IdeExecutableRevision
import ru.lazyhat.compukters.ide.client.target.IdeFileListResult
import ru.lazyhat.compukters.ide.client.target.IdeFileReadResult
import ru.lazyhat.compukters.ide.client.target.IdeFileStatResult
import ru.lazyhat.compukters.ide.client.target.IdeHeartbeatResult
import ru.lazyhat.compukters.ide.client.target.IdeRevisionResult
import ru.lazyhat.compukters.ide.client.target.IdeSubmissionResult
import ru.lazyhat.compukters.ide.client.target.IdeTargetArtifact
import ru.lazyhat.compukters.ide.client.target.IdeTargetCapabilities
import ru.lazyhat.compukters.ide.client.target.IdeTargetClaim
import ru.lazyhat.compukters.ide.client.target.IdeTargetCoordinator
import ru.lazyhat.compukters.ide.client.target.IdeTargetDirectoryEntry
import ru.lazyhat.compukters.ide.client.target.IdeTargetDirectoryListing
import ru.lazyhat.compukters.ide.client.target.IdeTargetFailure
import ru.lazyhat.compukters.ide.client.target.IdeTargetFailureKind
import ru.lazyhat.compukters.ide.client.target.IdeTargetFileChunk
import ru.lazyhat.compukters.ide.client.target.IdeTargetFileKind
import ru.lazyhat.compukters.ide.client.target.IdeTargetFileMetadata
import ru.lazyhat.compukters.ide.client.target.IdeTargetFileStat
import ru.lazyhat.compukters.ide.client.target.IdeTargetId
import ru.lazyhat.compukters.ide.client.target.IdeTargetPort
import ru.lazyhat.compukters.ide.client.target.IdeTargetProfileId
import ru.lazyhat.compukters.ide.client.target.IdeTargetState
import ru.lazyhat.compukters.ide.client.target.IdeTargetVirtualPath
import ru.lazyhat.compukters.ide.client.target.IdeVerificationTicket
import ru.lazyhat.compukters.ide.client.target.IdeVerifyResult
import ru.lazyhat.compukters.ide.compiler.ClientBuildResult
import ru.lazyhat.compukters.ide.compiler.ClientBuildSnapshot
import ru.lazyhat.compukters.ide.compiler.ClientCompilationService
import ru.lazyhat.compukters.ide.compiler.profile.CompileProfile
import ru.lazyhat.compukters.ide.compiler.profile.CompileProfileResolver
import ru.lazyhat.compukters.ide.compiler.profile.TargetCompileProfile
import ru.lazyhat.compukters.ide.project.ProjectLock
import ru.lazyhat.compukters.ide.project.ProjectLockCodec
import ru.lazyhat.compukters.ide.project.ProjectLockService
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class IdeTargetFlowTest {
    @Test
    fun `opening on a computer creates a missing lock and prepares the target without a build`() {
        val fixture = fixture()
        try {
            fixture.controller.start()
            fixture.controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
            fixture.tickUntil { fixture.controller.viewState().target is IdeTargetState.Attached }
            fixture.controller.dispatch(IdeCommand.OpenProject("demo"))
            fixture.tickUntil { fixture.workspace.configurationRequests > 0 }
            fixture.tickUntil { fixture.compilation.preparations.any { it.limits == TARGET_LIMITS } }
            val lock =
                fixture.workspace.descriptor.handle.canonicalPath
                    .resolve("compukter.lock")
            assertEquals(ProjectLockCodec.encode(ProjectLock.of(toolchain(), emptyList())), lock.toFile().readText())
            assertEquals(0, fixture.workspace.buildInputRequests)
            assertTrue(fixture.workspace.saveRequests.isEmpty())
            assertEquals(null, fixture.controller.viewState().dialog)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `failed project open preserves the previous computer association`() {
        val id = java.util.UUID(0, 6)
        val port = TargetPort()
        port.attachment = CompletableFuture.completedFuture(IdeAttachResult.Attached(target().copy(computerId = id)))
        val fixture =
            ControllerFixture(
                preferences = preferences("demo", "src/main.kt").rememberComputer(id, "demo"),
                additionalProject = true,
                targetCoordinatorFactory = { IdeTargetCoordinator(port, it) },
            )
        fixture.controller.start()
        fixture.controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
        repeat(4) { fixture.controller.tick() }
        fixture.workspace.treeResult = CompletableFuture.failedFuture(IllegalStateException("unavailable"))
        fixture.controller.dispatch(IdeCommand.OpenProject("second"))
        repeat(3) { fixture.controller.tick() }
        assertEquals("demo", fixture.preferences.current()!!.computerProjects[id])
        fixture.controller.close()
    }

    @Test
    fun `each computer restores its project independently of the lease and remembers switches`() {
        val first = java.util.UUID(0, 1)
        val second = java.util.UUID(0, 2)
        var saved =
            preferences("demo", "src/main.kt")
                .remember("second", "src/main.kt", 2, 0, 0)
                .rememberComputer(first, "demo")
                .rememberComputer(second, "second")
        for ((id, expected) in listOf(first to "demo", second to "second", first to "demo")) {
            val port = TargetPort()
            port.attachment =
                CompletableFuture.completedFuture(
                    IdeAttachResult.Attached(
                        target().copy(
                            id =
                                IdeTargetId(
                                    java.util.UUID
                                        .randomUUID()
                                        .toString(),
                                ),
                            computerId = id,
                        ),
                    ),
                )
            val fixture =
                ControllerFixture(
                    preferences = saved,
                    additionalProject = true,
                    targetCoordinatorFactory = { IdeTargetCoordinator(port, it) },
                )
            fixture.controller.start()
            fixture.controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
            repeat(4) { fixture.controller.tick() }
            assertEquals(expected, fixture.workspaceView().project.directoryName)
            assertEquals("src/main.kt", fixture.workspaceView().activeFile?.value)
            if (id == second) {
                fixture.controller.dispatch(IdeCommand.OpenProject("demo"))
                repeat(3) { fixture.controller.tick() }
                assertEquals("demo", fixture.preferences.current()!!.computerProjects[second])
            }
            fixture.controller.close()
            saved = fixture.preferences.current()!!
            assertEquals("demo", saved.computerProjects[first])
        }
        assertEquals("demo", saved.computerProjects[second])
    }

    @Test
    fun `computer restoration waits for both catalog and attachment in either order`() {
        val id = java.util.UUID(0, 3)
        for (catalogFirst in listOf(true, false)) {
            val port = TargetPort()
            val attach = CompletableFuture<IdeAttachResult>()
            port.attachment = attach
            val fixture =
                ControllerFixture(
                    preferences = preferences("demo", "src/main.kt").rememberComputer(id, "second"),
                    additionalProject = true,
                    targetCoordinatorFactory = { IdeTargetCoordinator(port, it) },
                )
            val catalog = CompletableFuture<List<ru.lazyhat.compukters.ide.project.ProjectDescriptor>>()
            val projects = fixture.workspace.projects().join()
            fixture.workspace.catalogResult = catalog
            fixture.controller.start()
            fixture.controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
            if (catalogFirst) catalog.complete(projects) else attach.complete(IdeAttachResult.Attached(target().copy(computerId = id)))
            repeat(3) { fixture.controller.tick() }
            kotlin.test.assertFalse(fixture.controller.viewState().page is ru.lazyhat.compukters.ide.client.state.IdePageState.Workspace)
            if (catalogFirst) attach.complete(IdeAttachResult.Attached(target().copy(computerId = id))) else catalog.complete(projects)
            repeat(4) { fixture.controller.tick() }
            assertEquals("second", fixture.workspaceView().project.directoryName)
            fixture.controller.close()
        }
    }

    @Test
    fun `new computer missing project and rejected attachment show catalog instead of global last project`() {
        val id = java.util.UUID(0, 4)
        for (mode in listOf("new", "missing", "rejected")) {
            val port = TargetPort()
            port.attachment =
                CompletableFuture.completedFuture(
                    if (mode == "rejected") {
                        IdeAttachResult.Rejected(IdeTargetFailure(IdeTargetFailureKind.TargetLost, "gone"))
                    } else {
                        IdeAttachResult.Attached(target().copy(computerId = id))
                    },
                )
            var saved = preferences("demo", "src/main.kt")
            if (mode == "missing") saved = saved.rememberComputer(id, "missing")
            val fixture = ControllerFixture(preferences = saved, targetCoordinatorFactory = { IdeTargetCoordinator(port, it) })
            fixture.controller.start()
            fixture.controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
            repeat(4) { fixture.controller.tick() }
            assertIs<ru.lazyhat.compukters.ide.client.state.IdePageState.Start>(fixture.controller.viewState().page)
            if (mode != "rejected") {
                fixture.controller.dispatch(IdeCommand.OpenProject("demo"))
                repeat(3) { fixture.controller.tick() }
                assertEquals("demo", fixture.preferences.current()!!.computerProjects[id])
            }
            fixture.controller.close()
        }
    }

    @Test
    fun `attaching another computer saves dirty documents before restoring its project`() {
        val id = java.util.UUID(0, 5)
        val port = TargetPort()
        port.attachment = CompletableFuture.completedFuture(IdeAttachResult.Attached(target().copy(computerId = id)))
        val fixture =
            ControllerFixture(
                preferences = preferences("demo", "src/main.kt").rememberComputer(id, "second"),
                additionalProject = true,
                targetCoordinatorFactory = { IdeTargetCoordinator(port, it) },
            )
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("// unsaved")))
        fixture.controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
        fixture.controller.tick()
        assertEquals("demo", fixture.workspaceView().project.directoryName)
        assertEquals("second", fixture.preferences.current()!!.computerProjects[id])
        fixture.workspace.completeSave()
        repeat(4) { fixture.controller.tick() }
        assertEquals("second", fixture.workspaceView().project.directoryName)
        fixture.controller.close()
    }

    @Test
    fun `live network observations merge with compiler diagnostics across pending edits and disappear on detach`() {
        val scheduler =
            ru.lazyhat.compukters.ide.client.analysis
                .ControlledPreparationScheduler()
        val requests = ControllerRecordingAnalysisRequests()
        val fixture =
            ControllerFixture(
                preferences = preferences("demo", "src/main.kt"),
                targetCoordinatorFactory = { clock -> IdeTargetCoordinator(TargetPort(), clock) },
                analysisCoordinatorFactory = { workspace ->
                    ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisCoordinator(
                        ru.lazyhat.compukters.ide.client.analysis
                            .IdeAnalysisInputLoader(workspace::buildInput),
                        ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisSnapshotFactory {
                            input,
                            path,
                            text,
                            _,
                            ->
                            latencyAnalysisSnapshot(input.sources, path, text)
                        },
                        ru.lazyhat.compukters.ide.client.analysis
                            .IdeAnalysisRequestFactory { sink -> requests.apply { this.sink = sink } },
                        platformCatalog = TEST_PLATFORM_CATALOG,
                        preparationScheduler = scheduler,
                    )
                },
            )
        fixture.workspace.installLock(ProjectLockCodec.encode(ProjectLock.of(toolchain(), emptyList())).encodeToByteArray())
        fixture.startAndTick()
        fixture.controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
        fixture.controller.tick()
        scheduler.runNext()
        val path =
            ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
                .kotlin("src/main.kt")
        val fact =
            ru.lazyhat.compukters.ide.analysis.PeripheralLookup(
                path,
                ru.lazyhat.compukters.ide.editor
                    .EditorRange(0, 1),
                "compukter.display.TextDisplay",
                "screen",
                false,
            )
        val diagnostic =
            ru.lazyhat.compukters.ide.analysis.EditorDiagnostic(
                ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity.Error,
                "Compiler error",
                path,
                ru.lazyhat.compukters.ide.editor
                    .EditorRange(2, 3),
            )
        requests.publishFreshPresentation(listOf(diagnostic), listOf(fact))
        fixture.controller.tick()
        fixture.controller.observePeripherals(target(), emptyList(), true)
        assertEquals(
            2,
            fixture
                .workspaceView()
                .diagnostics.rows.size,
        )
        assertEquals(1, fixture.workspaceView().diagnostics.warnings)
        val presentation =
            assertIs<ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState.Active>(
                fixture.textEditor().analysis,
            ).presentation
        assertEquals(2, presentation.diagnostics.size)
        fixture.controller.observePeripherals(
            target(),
            listOf(
                ru.lazyhat.compukters.ide.analysis
                    .PeripheralObservation("screen", listOf(fact.type)),
            ),
            true,
        )
        assertEquals(
            1,
            fixture
                .workspaceView()
                .diagnostics.rows.size,
        )
        fixture.controller.observePeripherals(target(), emptyList(), true)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))

        fun checkProblems() {
            val problems = fixture.workspaceView().diagnostics
            assertEquals(1, problems.warnings)
            assertEquals(1, problems.errors)
            assertEquals(listOf(1, 3), problems.rows.map { it.diagnostic.range!!.startUtf16 })
            assertTrue(problems.rows.all { it.navigable })
            assertEquals(
                problems.rows.map { it.diagnostic }.toSet(),
                fixture
                    .textEditor()
                    .analysis
                    .presentationOrNull()!!
                    .diagnostics
                    .toSet(),
            )
        }
        checkProblems()
        scheduler.runNext()
        fixture.controller.tick()
        checkProblems()
        requests.publishFreshPresentation()
        fixture.controller.tick()
        checkProblems()
        fixture.controller.observePeripherals(
            target(),
            listOf(
                ru.lazyhat.compukters.ide.analysis
                    .PeripheralObservation("screen", listOf(fact.type)),
            ),
            true,
        )
        assertEquals(0, fixture.workspaceView().diagnostics.warnings)
        fixture.controller.observePeripherals(target(), emptyList(), true)
        checkProblems()
        fixture.controller.dispatch(IdeCommand.DismissCompletion)
        requests.publishFreshPresentation()
        fixture.controller.tick()
        assertTrue(
            fixture
                .workspaceView()
                .diagnostics.rows
                .isEmpty(),
        )
        requests.publishFreshPresentation(listOf(diagnostic), listOf(fact))
        fixture.controller.tick()
        assertEquals(1, fixture.workspaceView().diagnostics.warnings)
        fixture.controller.detachTarget()
        assertEquals(0, fixture.workspaceView().diagnostics.warnings)
    }

    @Test
    fun `computer preview is read only and closes with its target`() {
        val fixture = fixture()
        fixture.startAttached()

        fixture.controller.dispatch(IdeCommand.OpenComputerFile(IdeTargetVirtualPath.of("/home/hello.kt")))
        fixture.controller.tick()

        val preview = assertIs<IdeEditorView.Text>(fixture.workspaceView().editor)
        assertIs<IdeEditorSource.Computer>(preview.source)
        assertEquals("Computer · /home/hello.kt · Read-only", preview.title)
        assertEquals(true, preview.readOnly)
        assertEquals("fun main() = Unit", preview.visibleLines.single())

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
        assertEquals("fun main() = Unit", assertIs<IdeEditorView.Text>(fixture.workspaceView().editor).visibleLines.single())
        assertEquals(0, fixture.workspace.saveRequests.size)

        fixture.controller.detachTarget()
        assertIs<IdeEditorSource.Project>(assertIs<IdeEditorView.Text>(fixture.workspaceView().editor).source)
    }

    @Test
    fun `verify builds against captured target profile and publishes target state`() {
        val fixture = fixture()
        fixture.startAttached()

        fixture.controller.dispatch(IdeCommand.Verify)
        val input = fixture.compilation.awaitInput { fixture.controller.tick() }
        assertEquals(TARGET_LIMITS, input.profile.limits)
        val compiling = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
        fixture.compilation.complete(
            ClientBuildResult.Success(compiling.identity, BinaryValue.of(byteArrayOf(7, 8)), hash(8), cacheHit = false),
        )
        fixture.tickUntil { fixture.port.verifications.size == 1 }
        assertContentEquals(
            byteArrayOf(7, 8),
            fixture.port.verifications
                .single()
                .artifact
                .bytes(),
        )
        fixture.port.verifications.single().future.complete(
            IdeVerifyResult.Verified(
                ticket(
                    fixture.port.verifications
                        .single()
                        .artifact,
                ),
            ),
        )
        fixture.controller.tick()

        assertIs<IdeTargetState.Verified>(fixture.controller.viewState().target)
    }

    @Test
    fun `run saves builds deploys manifest program and submits canonical line`() {
        val fixture = fixture()
        fixture.startAttached()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("// dirty")))

        fixture.controller.dispatch(IdeCommand.Run)
        assertEquals(1, fixture.workspace.saveRequests.size)
        fixture.workspace.completeSave()
        fixture.controller.tick()
        val input = fixture.compilation.awaitInput { fixture.controller.tick() }
        val compiling = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
        fixture.compilation.complete(
            ClientBuildResult.Success(compiling.identity, BinaryValue.of(byteArrayOf(3)), hash(3), cacheHit = false),
        )
        fixture.tickUntil { fixture.port.verifications.size == 1 }
        val artifact =
            fixture.port.verifications
                .single()
                .artifact
        fixture.port.verifications
            .single()
            .future
            .complete(IdeVerifyResult.Verified(ticket(artifact)))
        fixture.controller.tick()
        fixture.port.revisions
            .single()
            .future
            .complete(IdeRevisionResult.Observed(IdeExecutableRevision.Absent))
        fixture.controller.tick()
        assertEquals(
            "/home/demo",
            fixture.port.deployments
                .single()
                .path.value,
        )
        fixture.port.deployments
            .single()
            .future
            .complete(IdeDeployResult.Deployed(IdeExecutableRevision.Present(1)))
        fixture.controller.tick()
        assertEquals(
            "/home/demo",
            fixture.port.submissions
                .single()
                .line
                .concatToString(),
        )
        fixture.port.submissions
            .single()
            .future
            .complete(IdeSubmissionResult.Submitted)
        fixture.controller.tick()

        assertIs<IdeTargetState.CommandSubmitted>(fixture.controller.viewState().target)
        input.sources.sources.single()
    }

    @Test
    fun `target loss during build preserves project and suppresses artifact delivery`() {
        val fixture = fixture()
        fixture.startAttached()
        fixture.controller.dispatch(IdeCommand.Deploy)
        fixture.compilation.awaitInput { fixture.controller.tick() }
        val compiling = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)

        fixture.controller.detachTarget()
        fixture.compilation.complete(
            ClientBuildResult.Success(compiling.identity, BinaryValue.of(byteArrayOf(1)), hash(1), cacheHit = false),
        )
        fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Succeeded }

        assertEquals(IdeTargetState.LocalOnly, fixture.controller.viewState().target)
        assertEquals("demo", fixture.workspaceView().project.directoryName)
        assertEquals(0, fixture.port.verifications.size)
    }

    @Test
    fun `overwrite confirmation can be cancelled without losing attachment`() {
        val fixture = fixture()
        fixture.startAttached()
        fixture.controller.dispatch(IdeCommand.Deploy)
        fixture.compilation.awaitInput { fixture.controller.tick() }
        val compiling = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
        fixture.compilation.complete(
            ClientBuildResult.Success(compiling.identity, BinaryValue.of(byteArrayOf(1)), hash(1), cacheHit = false),
        )
        fixture.tickUntil { fixture.port.verifications.size == 1 }
        val artifact =
            fixture.port.verifications
                .single()
                .artifact
        fixture.port.verifications
            .single()
            .future
            .complete(IdeVerifyResult.Verified(ticket(artifact)))
        fixture.controller.tick()
        fixture.port.revisions.single().future.complete(
            IdeRevisionResult.Observed(IdeExecutableRevision.Present(2)),
        )
        fixture.controller.tick()
        assertIs<IdeDialogState.TargetOverwrite>(fixture.controller.viewState().dialog)

        fixture.controller.dispatch(IdeCommand.CancelTargetDeployment)

        assertEquals(null, fixture.controller.viewState().dialog)
        assertIs<IdeTargetState.Attached>(fixture.controller.viewState().target)
    }

    @Test
    fun `target file import is atomic and an existing destination requires confirmation`() {
        val fixture = fixture()
        fixture.startAttached()

        fixture.controller.dispatch(
            IdeCommand.DropComputerEntry(
                IdeTargetVirtualPath.of("/home/hello.kt"),
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src"),
            ),
        )
        fixture.tickUntil {
            fixture
                .workspaceView()
                .tree
                .flatten()
                .any { it.path.value == "src/hello.kt" }
        }
        assertEquals(IdeComputerTransferState.Idle, fixture.workspaceView().computerTransfer)
        assertContentEquals(
            "fun main() = Unit".encodeToByteArray(),
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("src/hello.kt")
                .toFile()
                .readBytes(),
        )

        fixture.controller.dispatch(
            IdeCommand.DropComputerEntry(
                IdeTargetVirtualPath.of("/home/hello.kt"),
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src"),
            ),
        )
        fixture.tickUntil { fixture.controller.viewState().dialog is IdeDialogState.ComputerImport }
        assertIs<IdeComputerTransferState.ConfirmationRequired>(fixture.workspaceView().computerTransfer)
        fixture.controller.dispatch(IdeCommand.CancelComputerImport)
        assertEquals(IdeComputerTransferState.Idle, fixture.workspaceView().computerTransfer)
        assertEquals(null, fixture.controller.viewState().dialog)
    }

    @Test
    fun `switching projects abandons pending run without detaching the computer`() {
        val fixture = fixture(additionalProject = true)
        try {
            fixture.startAttached()
            fixture.controller.dispatch(IdeCommand.Run)
            fixture.compilation.awaitInput { fixture.controller.tick() }
            val compiling = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
            fixture.compilation.complete(
                ClientBuildResult.Success(compiling.identity, BinaryValue.of(byteArrayOf(3)), hash(3), cacheHit = false),
            )
            fixture.tickUntil { fixture.port.verifications.size == 1 }
            val verification = fixture.port.verifications.single()
            fixture.controller.dispatch(IdeCommand.OpenProject("second"))
            verification.future.complete(IdeVerifyResult.Verified(ticket(verification.artifact)))
            repeat(4) { fixture.controller.tick() }
            assertEquals("second", fixture.workspaceView().project.directoryName)
            assertTrue(fixture.port.revisions.isEmpty())
            assertIs<IdeTargetState.Attached>(fixture.controller.viewState().target)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `target loss before run input arrives stops compilation`() {
        val fixture = fixture()
        try {
            fixture.startAttached()
            fixture.controller.dispatch(IdeCommand.Run)
            fixture.controller.detachTarget()
            fixture.controller.tick()
            assertIs<IdeBuildState.Failed>(fixture.workspaceView().build)
            assertTrue(fixture.port.verifications.isEmpty())
        } finally {
            fixture.controller.close()
        }
    }

    private fun fixture(additionalProject: Boolean = false): TargetFixture {
        val port = TargetPort()
        val compilation = TargetCompilation()
        val fixture =
            ControllerFixture(
                preferences = preferences("demo", "src/main.kt"),
                additionalProject = additionalProject,
                buildCoordinatorFactory = { _, clock -> buildCoordinator(compilation, clock) },
                targetCoordinatorFactory = { clock -> IdeTargetCoordinator(port, clock) },
            )
        return TargetFixture(fixture, port, compilation)
    }
}

private class TargetFixture(
    private val fixture: ControllerFixture,
    val port: TargetPort,
    val compilation: TargetCompilation,
) {
    val controller get() = fixture.controller
    val workspace get() = fixture.workspace

    fun workspaceView() = fixture.workspaceView()

    fun startAttached() {
        fixture.workspace.installLock(ProjectLockCodec.encode(ProjectLock.of(toolchain(), emptyList())).encodeToByteArray())
        fixture.startAndTick()
        controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
        controller.tick()
        assertIs<IdeTargetState.Attached>(controller.viewState().target)
    }

    fun tickUntil(predicate: () -> Boolean) {
        repeat(500) {
            controller.tick()
            if (predicate()) return
            Thread.sleep(5)
        }
        error("condition was not reached")
    }
}

private class TargetCompilation : ClientCompilationService {
    val preparations = LinkedBlockingQueue<CompileProfile>()
    private val submitted = LinkedBlockingQueue<ClientBuildSnapshot>()
    private val futures = LinkedBlockingQueue<CompletableFuture<ClientBuildResult>>()

    override fun prepareLibraries(profile: CompileProfile): CompletableFuture<LibraryPreparationResult> =
        CompletableFuture
            .completedFuture<LibraryPreparationResult>(
                ru.lazyhat.compukters.compiler.worker.protocol.LibrariesPrepared(
                    ru.lazyhat.compukters.compiler.worker.protocol.RequestId
                        .of(1uL),
                    ru.lazyhat.compukters.compiler.worker.protocol
                        .CompilationMetrics(1uL, 2uL, 3uL),
                ),
            ).also { preparations.add(profile) }

    override fun build(input: ClientBuildSnapshot): CompletableFuture<ClientBuildResult> =
        CompletableFuture<ClientBuildResult>().also { future ->
            futures.add(future)
            submitted.add(input)
        }

    fun awaitInput(tick: () -> Unit): ClientBuildSnapshot {
        repeat(500) {
            tick()
            submitted.poll()?.let { input ->
                // Observe the started-state event after the background build publishes its input.
                tick()
                return input
            }
            Thread.sleep(5)
        }
        error("compilation input was not submitted")
    }

    fun complete(result: ClientBuildResult) {
        futures.remove().complete(result)
    }

    override fun cancel(future: CompletableFuture<ClientBuildResult>): Boolean = true

    override fun close() = Unit
}

private class TargetPort : IdeTargetPort {
    var attachment: CompletableFuture<IdeAttachResult> = CompletableFuture.completedFuture(IdeAttachResult.Attached(target()))
    private val previewText = "fun main() = Unit".encodeToByteArray()
    val verifications = mutableListOf<Verification>()
    val revisions = mutableListOf<Revision>()
    val deployments = mutableListOf<Deployment>()
    val submissions = mutableListOf<Submission>()

    override fun attach(claim: IdeTargetClaim): CompletableFuture<IdeAttachResult> = attachment

    override fun verify(
        target: IdeAttachedTarget,
        artifact: IdeTargetArtifact,
    ) = CompletableFuture<IdeVerifyResult>().also { verifications += Verification(artifact, it) }

    override fun fileStat(
        target: IdeAttachedTarget,
        path: IdeTargetVirtualPath,
    ): CompletableFuture<IdeFileStatResult> {
        val metadata =
            when (path.value) {
                "/" -> IdeTargetFileMetadata(IdeTargetFileKind.Directory, 0, 1, false)
                "/home/hello.kt" -> IdeTargetFileMetadata(IdeTargetFileKind.File, previewText.size.toLong(), 2, false)
                else -> IdeTargetFileMetadata(IdeTargetFileKind.Directory, 0, 3, false)
            }
        return CompletableFuture.completedFuture(IdeFileStatResult.Observed(IdeTargetFileStat(metadata.generation, metadata)))
    }

    override fun fileList(
        target: IdeAttachedTarget,
        path: IdeTargetVirtualPath,
        startAfter: String?,
        maximumEntries: Int,
    ): CompletableFuture<IdeFileListResult> {
        val entries =
            if (path.value == "/") {
                listOf(IdeTargetDirectoryEntry("home", IdeTargetFileMetadata(IdeTargetFileKind.Directory, 0, 3, false)))
            } else {
                listOf(
                    IdeTargetDirectoryEntry(
                        "hello.kt",
                        IdeTargetFileMetadata(IdeTargetFileKind.File, previewText.size.toLong(), 2, false),
                    ),
                )
            }
        val generation = if (path.value == "/") 1L else 3L
        return CompletableFuture.completedFuture(
            IdeFileListResult.Listed(IdeTargetDirectoryListing(generation, generation, true, entries)),
        )
    }

    override fun fileRead(
        target: IdeAttachedTarget,
        path: IdeTargetVirtualPath,
        offset: Long,
        maximumBytes: Int,
        expectedGeneration: Long,
    ): CompletableFuture<IdeFileReadResult> {
        val start = offset.toInt()
        val end = minOf(previewText.size, start + maximumBytes)
        return CompletableFuture.completedFuture(
            IdeFileReadResult.Read(
                IdeTargetFileChunk(expectedGeneration, end.toLong(), end == previewText.size, previewText.copyOfRange(start, end)),
            ),
        )
    }

    override fun executableRevision(
        target: IdeAttachedTarget,
        path: IdeDeploymentPath,
    ) = CompletableFuture<IdeRevisionResult>().also { revisions += Revision(path, it) }

    override fun deploy(
        target: IdeAttachedTarget,
        ticket: IdeVerificationTicket,
        path: IdeDeploymentPath,
        expected: IdeExecutableRevision,
    ) = CompletableFuture<IdeDeployResult>().also { deployments += Deployment(path, it) }

    override fun submitCanonicalLine(
        target: IdeAttachedTarget,
        line: CharArray,
    ) = CompletableFuture<IdeSubmissionResult>().also { submissions += Submission(line.copyOf(), it) }

    override fun heartbeat(target: IdeAttachedTarget) = CompletableFuture.completedFuture<IdeHeartbeatResult>(IdeHeartbeatResult.Alive)

    override fun detach(target: IdeAttachedTarget) = CompletableFuture.completedFuture(Unit)

    data class Verification(
        val artifact: IdeTargetArtifact,
        val future: CompletableFuture<IdeVerifyResult>,
    )

    data class Revision(
        val path: IdeDeploymentPath,
        val future: CompletableFuture<IdeRevisionResult>,
    )

    data class Deployment(
        val path: IdeDeploymentPath,
        val future: CompletableFuture<IdeDeployResult>,
    )

    data class Submission(
        val line: CharArray,
        val future: CompletableFuture<IdeSubmissionResult>,
    )
}

private fun buildCoordinator(
    compilation: TargetCompilation,
    clock: IdeControllerClock,
): IdeBuildCoordinator =
    IdeBuildCoordinator(
        IdeBuildServices(
            TEST_PROJECT_RESOLUTION,
            CompileProfileResolver(toolchain(), TEST_PLATFORM_CATALOG, LOCAL_LIMITS),
            { project -> ProjectLockService(project.lockFileWriter()) },
            compilation,
        ),
        clock,
    )

private fun target() =
    IdeAttachedTarget(
        IdeTargetId("computer-1"),
        IdeTargetProfileId(hash(7)),
        TargetCompileProfile(toolchain(), TEST_PLATFORM_CATALOG.entries.map { it.identity }, TARGET_LIMITS),
        IdeTargetCapabilities(
            writableFileSystem = true,
            canonicalInput = true,
            terminal = false,
            readableFileSystem = true,
        ),
        "Computer",
    )

private fun ticket(artifact: IdeTargetArtifact) = IdeVerificationTicket.of(byteArrayOf(4), target(), artifact)

private fun toolchain() = TEST_TOOLCHAIN

private fun hash(seed: Int) = Hash256.of(ByteArray(32) { seed.toByte() })

private val LOCAL_LIMITS = WorkerLimits(sourceFiles = 8, sourceFileBytes = 4096, sourceBytes = 8192)
private val TARGET_LIMITS = LOCAL_LIMITS.copy(artifactBytes = LOCAL_LIMITS.artifactBytes + 1)
