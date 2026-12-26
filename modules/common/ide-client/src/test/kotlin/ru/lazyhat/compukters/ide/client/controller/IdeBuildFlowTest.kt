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
import ru.lazyhat.compukters.ide.client.build.IdeBuildCoordinator
import ru.lazyhat.compukters.ide.client.build.IdeBuildFailureKind
import ru.lazyhat.compukters.ide.client.build.IdeBuildServices
import ru.lazyhat.compukters.ide.client.build.IdeBuildState
import ru.lazyhat.compukters.ide.client.state.IdeBusyOperation
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeDialogState
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.compiler.ClientBuildResult
import ru.lazyhat.compukters.ide.compiler.ClientBuildSnapshot
import ru.lazyhat.compukters.ide.compiler.ClientCompilationService
import ru.lazyhat.compukters.ide.compiler.profile.CompileProfile
import ru.lazyhat.compukters.ide.compiler.profile.CompileProfileResolver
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

class IdeBuildFlowTest {
    @Test
    fun `cancel forwards once and late compiler success leaves the retry active`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        try {
            fixture.workspace.installLock(canonicalLock())
            fixture.startAndTick()
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Compiling }
            compilation.awaitInput()
            val first = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
            fixture.controller.dispatch(IdeCommand.CancelBuild)
            fixture.controller.dispatch(IdeCommand.CancelBuild)
            compilation.awaitCancellation()
            assertEquals(1, compilation.cancelCalls)
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Compiling }
            compilation.awaitInput()
            val retry = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
            assertTrue(first.operationId != retry.operationId)
            compilation.complete(ClientBuildResult.Success(first.identity, BinaryValue.of(byteArrayOf(1)), buildHash(1), false))
            fixture.controller.tick()
            assertEquals(retry, fixture.workspaceView().build)
            compilation.complete(ClientBuildResult.Success(retry.identity, BinaryValue.of(byteArrayOf(2)), buildHash(2), false))
            fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Succeeded }
            assertEquals(buildHash(2), assertIs<IdeBuildState.Succeeded>(fixture.workspaceView().build).artifactHash)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `build waiting for initial sync is visible and cancellable`() {
        val fixture = fixture(FlowCompilationService())
        try {
            fixture.workspace.configurationBarrier = CompletableFuture()
            fixture.startAndTick()
            fixture.controller.dispatch(IdeCommand.Build)
            assertIs<IdeBuildState.Preparing>(fixture.workspaceView().build)
            assertTrue(IdeBusyOperation.Build in fixture.controller.viewState().busy)
            fixture.controller.dispatch(IdeCommand.CancelBuild)
            fixture.workspace.configurationBarrier!!.completeExceptionally(IllegalStateException("late"))
            fixture.controller.tick()
            assertEquals(IdeBuildFailureKind.Cancelled, assertIs<IdeBuildState.Failed>(fixture.workspaceView().build).kind)
            assertTrue(IdeBusyOperation.Build !in fixture.controller.viewState().busy)
            assertEquals(0, fixture.workspace.buildInputRequests)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `repeated commands cannot replace a build and late failure cannot overwrite retry`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        try {
            fixture.workspace.installLock(canonicalLock())
            fixture.startAndTick()
            fixture.workspace.buildInputBarrier = CompletableFuture()
            val delayed = requireNotNull(fixture.workspace.buildInputBarrier)
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.controller.dispatch(IdeCommand.Resolve)
            assertEquals(1, fixture.workspace.buildInputRequests)
            assertTrue(IdeBusyOperation.Resolve !in fixture.controller.viewState().busy)
            fixture.controller.dispatch(IdeCommand.CancelBuild)
            fixture.workspace.buildInputBarrier = null
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Compiling }
            val retry = fixture.workspaceView().build
            delayed.completeExceptionally(IllegalStateException("late"))
            fixture.controller.tick()
            assertEquals(retry, fixture.workspaceView().build)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `failed input cannot restart on save and explicit retry succeeds`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        try {
            fixture.workspace.installLock(canonicalLock())
            fixture.startAndTick()
            fixture.workspace.buildInputBarrier = CompletableFuture.failedFuture(IllegalStateException("read failed"))
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.controller.tick()
            assertIs<IdeBuildState.Failed>(fixture.workspaceView().build)
            fixture.workspace.buildInputBarrier = null
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("// dirty")))
            fixture.controller.dispatch(IdeCommand.Save)
            fixture.workspace.completeSave()
            fixture.controller.tick()
            assertEquals(1, fixture.workspace.buildInputRequests)
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Compiling }
            val compiling = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
            compilation.awaitInput()
            compilation.complete(ClientBuildResult.Success(compiling.identity, BinaryValue.of(byteArrayOf(1)), buildHash(7), false))
            fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Succeeded }
            fixture.controller.dispatch(IdeCommand.CancelBuild)
            assertIs<IdeBuildState.Succeeded>(fixture.workspaceView().build)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `disk failure aborts build and a later save does not restart it`() {
        val fixture = fixture(FlowCompilationService())
        try {
            fixture.workspace.installLock(canonicalLock())
            fixture.startAndTick()
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("dirty")))
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.workspace.completeSaveFailure()
            fixture.controller.tick()
            assertIs<IdeBuildState.Failed>(fixture.workspaceView().build)
            fixture.controller.dispatch(IdeCommand.Save)
            fixture.workspace.completeSave()
            fixture.controller.tick()
            assertEquals(0, fixture.workspace.buildInputRequests)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `build accepts a compatible lock with comments while forced sync proposes canonical bytes`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        try {
            val annotated = "# project note\n".encodeToByteArray() + canonicalLock()
            fixture.workspace.installLock(annotated)
            fixture.startAndTick()
            fixture.tickUntil { compilation.preparations.isNotEmpty() }
            fixture.controller.dispatch(IdeCommand.Build)
            fixture.tickUntil { compilation.inputs.isNotEmpty() }
            assertContentEquals(annotated, compilation.awaitInput().lockBytes.toByteArray())
            assertEquals(1, fixture.workspace.buildInputRequests)
            fixture.controller.dispatch(IdeCommand.CancelBuild)
            fixture.controller.dispatch(IdeCommand.Resolve)
            fixture.tickUntil { fixture.controller.viewState().dialog is IdeDialogState.LockUpdate }
            assertEquals(1, fixture.workspace.buildInputRequests)
            assertEquals(1, compilation.inputs.size)
            assertContentEquals(
                annotated,
                fixture.workspace.descriptor.handle.canonicalPath
                    .resolve("compukter.lock")
                    .toFile()
                    .readBytes(),
            )
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `editing the manifest suggests sync until the saved configuration is validated`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        try {
            fixture.workspace.installLock(canonicalLock())
            fixture.startAndTick()
            fixture.tickUntil { compilation.preparations.isNotEmpty() }
            fixture.controller.dispatch(
                IdeCommand.OpenFile(
                    ru.lazyhat.compukters.ide.project.fs.ProjectPath
                        .file("compukter.toml"),
                ),
            )
            fixture.controller.tick()
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("# changed\n")))
            assertTrue(fixture.workspaceView().syncHint?.contains("compukter.toml") == true)
            fixture.controller.dispatch(IdeCommand.Resolve)
            val manifest =
                fixture.workspace.descriptor.handle.canonicalPath
                    .resolve("compukter.toml")
            manifest.toFile().writeText(
                fixture.workspace.saveRequests
                    .single()
                    .text,
            )
            fixture.workspace.completeSave()
            fixture.tickUntil { fixture.workspaceView().status?.message == "Dependencies are up to date" }
            assertEquals(null, fixture.workspaceView().syncHint)
            assertEquals(0, fixture.workspace.buildInputRequests)
            assertTrue(compilation.inputs.isEmpty())
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `ten opens with an unchanged lock only prepare libraries`() {
        val workspace = ControlledWorkspace()
        workspace.installLock(canonicalLock())
        val lock =
            workspace.descriptor.handle.canonicalPath
                .resolve("compukter.lock")
                .toFile()
        assertTrue(lock.setLastModified(1000000000000L))
        val stamp = lock.lastModified()
        repeat(10) {
            val compilation = FlowCompilationService()
            val fixture = fixture(compilation, workspace)
            try {
                fixture.startAndTick()
                fixture.tickUntil { compilation.preparations.isNotEmpty() }
                assertEquals(stamp, lock.lastModified())
                assertContentEquals(canonicalLock(), lock.readBytes())
                assertEquals(0, fixture.workspace.buildInputRequests)
                assertEquals(null, fixture.controller.viewState().dialog)
                assertEquals(null, fixture.workspaceView().status)
            } finally {
                fixture.controller.close()
            }
        }
    }

    @Test
    fun `poll recreates a removed lock without build or explicit resolve`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        try {
            fixture.workspace.installLock(canonicalLock())
            fixture.startAndTick()
            fixture.tickUntil { compilation.preparations.isNotEmpty() }
            val lock =
                fixture.workspace.descriptor.handle.canonicalPath
                    .resolve("compukter.lock")
                    .toFile()
            assertTrue(lock.delete())
            fixture.controller.dispatch(IdeCommand.Poll)
            fixture.tickUntil { compilation.preparations.size >= 2 && lock.exists() }
            assertContentEquals(canonicalLock(), lock.readBytes())
            assertEquals(0, fixture.workspace.buildInputRequests)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `invalid lock reports a resolve hint without replacing it or prompting on open`() {
        val fixture = fixture(FlowCompilationService())
        try {
            fixture.workspace.installLock("broken".encodeToByteArray())
            fixture.startAndTick()
            fixture.tickUntil { fixture.workspaceView().syncHint?.contains("Sync Project") == true }
            val lock =
                fixture.workspace.descriptor.handle.canonicalPath
                    .resolve("compukter.lock")
                    .toFile()
            assertEquals("broken", lock.readText())
            assertEquals(null, fixture.controller.viewState().dialog)
            val reads = fixture.workspace.configurationRequests
            repeat(3) {
                fixture.controller.dispatch(IdeCommand.Poll)
                fixture.controller.tick()
            }
            assertEquals(reads, fixture.workspace.configurationRequests)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `late configuration from an earlier preparation is ignored`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.workspace.installLock(canonicalLock())
        val oldRead = CompletableFuture<ru.lazyhat.compukters.ide.client.workspace.IdeProjectConfiguration>()
        fixture.workspace.configurationBarrier = oldRead
        fixture.startAndTick()
        assertTrue(compilation.preparations.isEmpty())
        fixture.workspace.configurationBarrier = null
        fixture.controller.dispatch(IdeCommand.Resolve)
        fixture.tickUntil { compilation.preparations.isNotEmpty() }
        val root = fixture.workspace.descriptor.handle.canonicalPath
        oldRead.complete(
            ru.lazyhat.compukters.ide.client.workspace.IdeProjectConfiguration(
                fixture.workspace.descriptor.handle,
                root.resolve("compukter.toml").toFile().readBytes(),
                canonicalLock(),
            ),
        )
        repeat(5) { fixture.controller.tick() }
        assertEquals(1, compilation.preparations.size)
        assertEquals(0, fixture.workspace.buildInputRequests, "explicit Sync only reads configuration")
        fixture.controller.close()
    }

    @Test
    fun `opening a resolved project prepares libraries without reading sources or changing build state`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.workspace.installLock(canonicalLock())
        fixture.startAndTick()
        fixture.tickUntil { compilation.preparations.isNotEmpty() }
        assertEquals(0, fixture.workspace.buildInputRequests)
        assertTrue(fixture.workspace.configurationRequests > 0)
        assertIs<IdeBuildState.Idle>(fixture.workspaceView().build)
        assertTrue(compilation.inputs.isEmpty())
        fixture.controller.close()
    }

    @Test
    fun `opening an unresolved project prepares local tooling without saving dirty sources`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("// unsaved")))
        fixture.tickUntil { compilation.preparations.isNotEmpty() }
        assertIs<IdeBuildState.Idle>(fixture.workspaceView().build)
        assertEquals(0, fixture.workspace.buildInputRequests)
        assertTrue(fixture.workspace.saveRequests.isEmpty())
        assertTrue(compilation.inputs.isEmpty())
        assertEquals("Created compukter.lock", fixture.workspaceView().status?.message)
        fixture.controller.close()
    }

    @Test
    fun `build requested during local setup uses the newly created lock without a target`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        val configuration = CompletableFuture<ru.lazyhat.compukters.ide.client.workspace.IdeProjectConfiguration>()
        fixture.workspace.configurationBarrier = configuration
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Build)
        assertEquals(0, fixture.workspace.buildInputRequests)
        fixture.workspace.configurationBarrier = null
        val root = fixture.workspace.descriptor.handle.canonicalPath
        configuration.complete(
            ru.lazyhat.compukters.ide.client.workspace.IdeProjectConfiguration(
                fixture.workspace.descriptor.handle,
                root.resolve("compukter.toml").toFile().readBytes(),
                null,
            ),
        )
        fixture.tickUntil { compilation.inputs.isNotEmpty() }
        assertTrue(root.resolve("compukter.lock").toFile().exists())
        assertEquals(1, fixture.workspace.buildInputRequests)
        fixture.controller.close()
    }

    @Test
    fun `build asks before updating an incompatible lock and resumes after confirmation`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        val stale = ProjectLockCodec.encode(ProjectLock.of(toolchain().copy(compilerVersion = "old"), emptyList())).encodeToByteArray()
        fixture.workspace.installLock(stale)
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Build)
        fixture.tickUntil { fixture.controller.viewState().dialog is IdeDialogState.LockUpdate }
        assertContentEquals(
            stale,
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("compukter.lock")
                .toFile()
                .readBytes(),
        )
        assertTrue(compilation.inputs.isEmpty())
        fixture.controller.dispatch(IdeCommand.ConfirmLockUpdate)
        fixture.tickUntil { compilation.inputs.isNotEmpty() }
        assertContentEquals(
            canonicalLock(),
            compilation.inputs
                .single()
                .lockBytes
                .toByteArray(),
        )
        fixture.controller.close()
    }

    @Test
    fun `declining lock update leaves lock intact and does not compile`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        val stale = ProjectLockCodec.encode(ProjectLock.of(toolchain().copy(compilerVersion = "old"), emptyList())).encodeToByteArray()
        fixture.workspace.installLock(stale)
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Build)
        fixture.tickUntil { fixture.controller.viewState().dialog is IdeDialogState.LockUpdate }
        fixture.controller.dispatch(IdeCommand.CancelDialog)
        repeat(10) { fixture.controller.tick() }
        assertContentEquals(
            stale,
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("compukter.lock")
                .toFile()
                .readBytes(),
        )
        assertTrue(compilation.inputs.isEmpty())
        assertTrue(
            fixture.controller
                .viewState()
                .busy
                .isEmpty(),
        )
        fixture.controller.close()
    }

    @Test
    fun `build recreates a removed lock without a separate resolve action`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.workspace.installLock(canonicalLock())
        fixture.startAndTick()
        fixture.tickUntil { compilation.preparations.isNotEmpty() }
        fixture.workspace.descriptor.handle.canonicalPath
            .resolve("compukter.lock")
            .toFile()
            .delete()
        fixture.controller.dispatch(IdeCommand.Build)
        fixture.tickUntil { compilation.inputs.isNotEmpty() }
        assertContentEquals(
            canonicalLock(),
            compilation.inputs
                .single()
                .lockBytes
                .toByteArray(),
        )
        fixture.controller.close()
    }

    @Test
    fun `cancelling build during dependency setup ignores late completion`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.workspace.installLock(canonicalLock())
        fixture.startAndTick()
        fixture.tickUntil { compilation.preparations.isNotEmpty() }
        fixture.controller.dispatch(IdeCommand.Build)
        fixture.controller.dispatch(IdeCommand.CancelBuild)
        repeat(10) { fixture.controller.tick() }
        assertIs<IdeBuildState.Failed>(fixture.workspaceView().build).also {
            assertEquals(IdeBuildFailureKind.Cancelled, it.kind)
        }
        assertTrue(compilation.inputs.isEmpty())
        assertTrue(
            fixture.controller
                .viewState()
                .busy
                .isEmpty(),
        )
        fixture.controller.close()
    }

    @Test
    fun `build saves visible editor revision before loading canonical build input`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.workspace.installLock(canonicalLock())
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("// saved")))

        fixture.controller.dispatch(IdeCommand.Build)
        assertIs<IdeBuildState.Saving>(fixture.workspaceView().build)
        assertEquals(0, fixture.workspace.buildInputRequests)
        assertEquals(1, fixture.workspace.saveRequests.size)

        fixture.workspace.completeSave()
        fixture.controller.tick()
        assertEquals(1, fixture.workspace.buildInputRequests)
        fixture.tickUntil { compilation.inputs.isNotEmpty() }
        assertEquals(1, fixture.workspace.buildInputRequests, "an admitted profile must compile the original snapshot")
        val submitted = compilation.awaitInput()
        fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Compiling }
        val compiling = assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
        assertTrue(
            submitted.sources.sources
                .single()
                .content
                .toByteArray()
                .decodeToString()
                .contains("// saved"),
        )

        compilation.complete(
            ClientBuildResult.Success(compiling.identity, BinaryValue.of(byteArrayOf(1)), buildHash(8), cacheHit = false),
        )
        fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Succeeded }
        assertEquals(buildHash(8), assertIs<IdeBuildState.Succeeded>(fixture.workspaceView().build).artifactHash)
        fixture.controller.close()
    }

    @Test
    fun `save conflict stops build before snapshot and compiler`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.workspace.installLock(canonicalLock())
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("dirty")))
        fixture.controller.dispatch(IdeCommand.Build)

        fixture.workspace.completeSaveConflict()
        fixture.controller.tick()

        val failed = assertIs<IdeBuildState.Failed>(fixture.workspaceView().build)
        assertEquals(IdeBuildFailureKind.Conflict, failed.kind)
        assertEquals(0, fixture.workspace.buildInputRequests)
        assertTrue(compilation.inputs.isEmpty())
        fixture.controller.close()
    }

    @Test
    fun `local preparation creates missing lock and explicit resolve confirms replacement`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.startAndTick()

        fixture.tickUntil {
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("compukter.lock")
                .toFile()
                .exists()
        }
        fixture.tickUntil { fixture.workspaceView().status?.message == "Created compukter.lock" }

        val canonical =
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("compukter.lock")
                .toFile()
                .readBytes()
        val stale = ProjectLockCodec.encode(ProjectLock.of(toolchain().copy(compilerVersion = "old"), emptyList())).encodeToByteArray()
        fixture.workspace.installLock(stale)
        fixture.controller.dispatch(IdeCommand.Resolve)
        fixture.tickUntil { fixture.controller.viewState().dialog is IdeDialogState.LockUpdate }
        assertContentEquals(
            stale,
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("compukter.lock")
                .toFile()
                .readBytes(),
        )

        fixture.controller.dispatch(IdeCommand.ConfirmLockUpdate)
        fixture.tickUntil {
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("compukter.lock")
                .toFile()
                .readBytes()
                .contentEquals(canonical)
        }
        fixture.controller.close()
    }

    @Test
    fun `close cancels active compilation and late result cannot be observed`() {
        val compilation = FlowCompilationService()
        val fixture = fixture(compilation)
        fixture.workspace.installLock(canonicalLock())
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Build)
        fixture.tickUntil { compilation.inputs.isNotEmpty() }
        compilation.awaitInput()
        fixture.tickUntil { fixture.workspaceView().build is IdeBuildState.Compiling }

        fixture.controller.close()

        compilation.awaitCancellation()
        assertEquals(1, compilation.cancelCalls)
        compilation.complete(
            ClientBuildResult.Success(
                assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build).identity,
                BinaryValue.of(byteArrayOf(1)),
                buildHash(7),
                cacheHit = false,
            ),
        )
        assertIs<IdeBuildState.Compiling>(fixture.workspaceView().build)
    }

    private fun fixture(
        compilation: FlowCompilationService,
        workspace: ControlledWorkspace = ControlledWorkspace(),
    ): ControllerFixture =
        ControllerFixture(preferences("demo", "src/main.kt"), workspace = workspace) { _, clock ->
            IdeBuildCoordinator(
                IdeBuildServices(
                    TEST_PROJECT_RESOLUTION,
                    CompileProfileResolver(toolchain(), TEST_PLATFORM_CATALOG, BUILD_LIMITS),
                    { project -> ProjectLockService(project.lockFileWriter()) },
                    compilation,
                ),
                clock,
            )
        }

    private fun ControllerFixture.tickUntil(predicate: () -> Boolean) {
        repeat(500) {
            controller.tick()
            if (predicate()) return
            Thread.sleep(10)
        }
        error("condition was not reached")
    }

    private fun canonicalLock(): ByteArray = ProjectLockCodec.encode(ProjectLock.of(toolchain(), emptyList())).encodeToByteArray()

    companion object {
        private val BUILD_LIMITS = WorkerLimits(sourceFiles = 8, sourceFileBytes = 4096, sourceBytes = 8192)
    }
}

private class FlowCompilationService : ClientCompilationService {
    val preparations = LinkedBlockingQueue<CompileProfile>()
    val inputs = mutableListOf<ClientBuildSnapshot>()
    private val submitted = LinkedBlockingQueue<ClientBuildSnapshot>()
    private val futures = LinkedBlockingQueue<CompletableFuture<ClientBuildResult>>()
    private val cancelled = CompletableFuture<Unit>()
    var cancelCalls = 0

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

    override fun build(input: ClientBuildSnapshot): CompletableFuture<ClientBuildResult> {
        synchronized(inputs) { inputs += input }
        val future = CompletableFuture<ClientBuildResult>()
        futures.add(future)
        submitted.add(input)
        return future
    }

    fun awaitInput(): ClientBuildSnapshot = requireNotNull(submitted.poll(5, TimeUnit.SECONDS))

    fun awaitCancellation() = cancelled.get(5, TimeUnit.SECONDS)

    fun complete(result: ClientBuildResult) {
        futures.remove().complete(result)
    }

    override fun cancel(future: CompletableFuture<ClientBuildResult>): Boolean {
        cancelCalls++
        cancelled.complete(Unit)
        return true
    }

    override fun close() = Unit
}

private fun toolchain() = TEST_TOOLCHAIN

private fun buildHash(seed: Int) = Hash256.of(ByteArray(32) { seed.toByte() })
