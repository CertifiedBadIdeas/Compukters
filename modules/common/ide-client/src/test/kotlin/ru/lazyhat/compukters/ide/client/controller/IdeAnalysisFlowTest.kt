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

import ru.lazyhat.compukters.compiler.project.ProjectSnapshot
import ru.lazyhat.compukters.compiler.project.ProjectSource
import ru.lazyhat.compukters.compiler.worker.protocol.BinaryValue
import ru.lazyhat.compukters.compiler.worker.protocol.Hash256
import ru.lazyhat.compukters.compiler.worker.protocol.LibraryPreparationResult
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerLimits
import ru.lazyhat.compukters.ide.analysis.AnalysisModuleIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisProfileIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.AnalysisSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.CompletionItem
import ru.lazyhat.compukters.ide.analysis.CompletionKind
import ru.lazyhat.compukters.ide.analysis.CompletionSymbol
import ru.lazyhat.compukters.ide.analysis.CompletionTextEdit
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.EditorParameterInfo
import ru.lazyhat.compukters.ide.analysis.ParameterInfoItem
import ru.lazyhat.compukters.ide.analysis.SourceSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.controller.AdmittedAnalysisSnapshot
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisClientResult
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisRequestCoordinator
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisResultSink
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisTaskScheduler
import ru.lazyhat.compukters.ide.analysis.protocol.AdmittedAnalysisProfile
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisFailureKind
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisLimits
import ru.lazyhat.compukters.ide.client.analysis.ControlledPreparationScheduler
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisCoordinator
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisInputLoader
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisRequestFactory
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisSnapshotFactory
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState
import ru.lazyhat.compukters.ide.client.analysis.ImmediateAnalysisTaskScheduler
import ru.lazyhat.compukters.ide.client.build.IdeBuildCoordinator
import ru.lazyhat.compukters.ide.client.build.IdeBuildServices
import ru.lazyhat.compukters.ide.client.state.IdeBusyOperation
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.compiler.ClientBuildResult
import ru.lazyhat.compukters.ide.compiler.ClientBuildSnapshot
import ru.lazyhat.compukters.ide.compiler.ClientCompilationService
import ru.lazyhat.compukters.ide.compiler.profile.CompileProfile
import ru.lazyhat.compukters.ide.compiler.profile.CompileProfileResolver
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.ide.project.ModuleId
import ru.lazyhat.compukters.ide.project.ProjectLock
import ru.lazyhat.compukters.ide.project.ProjectLockCodec
import ru.lazyhat.compukters.ide.project.ProjectLockService
import ru.lazyhat.compukters.ide.project.ProjectManifestCodec
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdeAnalysisFlowTest {
    @Test
    fun `a late dot import cannot change newer text and competing names require a choice`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()

        fun edit(input: IdeEditorInput) = fixture.controller.dispatch(IdeCommand.Edit(input))
        val source = "fun main() { Messages. }"
        val caret = source.indexOf('.') + 1

        fun emptyCompletion(end: Int) {
            val active = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
            requests.publish(
                AnalysisClientResult.Success(
                    AnalysisResult.Completion.create(active.identity, EditorRange(caret, end), emptyList(), source.length + end - caret),
                ),
            )
        }
        edit(IdeEditorInput.SelectAll)
        edit(IdeEditorInput.Type(source.replace(".", "")))
        edit(IdeEditorInput.SetCaret(caret - 1, false))
        edit(IdeEditorInput.Type("."))
        emptyCompletion(caret)
        edit(IdeEditorInput.Type("s"))
        val typed = source.replace(".", ".s")
        requests.completeImportFixes(0, source, "Messages", listOf("a.Messages"))
        fixture.controller.tick()
        assertEquals(typed, fixture.textEditor().visibleLines.single())
        emptyCompletion(caret + 1)
        requests.completeImportFixes(1, typed, "Messages", listOf("a.Messages", "b.Messages"))
        fixture.controller.tick()
        assertEquals(typed, fixture.textEditor().visibleLines.single())
        fixture.controller.dispatch(IdeCommand.AcceptImportFix(1))
        assertEquals("import b.Messages\n\n$typed", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.close()
    }

    @Test
    fun `typing a dot without a popup imports an exact object and resumes member completion`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()

        fun edit(input: IdeEditorInput) = fixture.controller.dispatch(IdeCommand.Edit(input))
        val source = "fun main() { Messages. }"
        val caret = source.indexOf('.') + 1
        edit(IdeEditorInput.SelectAll)
        edit(IdeEditorInput.Type(source.replace(".", "")))
        edit(IdeEditorInput.SetCaret(caret - 1, false))
        edit(IdeEditorInput.Type("."))
        val active = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
        requests.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(active.identity, EditorRange(caret, caret), emptyList(), source.length),
            ),
        )
        requests.completeImportFixes(0, source, "Messages", listOf("compukter.network.Messages"))
        fixture.controller.tick()
        val insertion = "import compukter.network.Messages\n\n"
        assertEquals(insertion + source, fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals(caret + insertion.length, fixture.textEditor().caretUtf16)
        assertEquals(caret + insertion.length, requests.manualOffsets.last())
        edit(IdeEditorInput.Undo)
        assertEquals(source, fixture.textEditor().visibleLines.single())
        fixture.controller.close()
    }

    @Test
    fun `explicit save during format waits for the formatted text`() {
        val requests = FlowAnalysisRequests()
        val f =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        try {
            f.startAndTick()
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main(){}")))
            f.controller.dispatch(IdeCommand.Format)
            f.controller.dispatch(IdeCommand.Save)
            assertTrue(f.workspace.saveRequests.isEmpty())
            val formatted = "fun main() {\n}\n"
            requests.completeFormat(formatted, 14)
            f.controller.tick()
            val save = f.workspace.saveRequests.single()
            assertEquals(formatted, save.text)
            f.workspace.completeSave()
            f.controller.tick()
            assertTrue(!f.textEditor().dirty)
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `closing IDE after switching tabs during format still saves the original tab`() {
        val requests = FlowAnalysisRequests()
        val f =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        try {
            f.startAndTick()
            val main = ProjectPath.file("src/main.kt")
            val other = ProjectPath.file("src/other.kt")
            f.controller.dispatch(IdeCommand.OpenFile(other))
            repeat(2) { f.controller.tick() }
            f.controller.dispatch(IdeCommand.SelectFileTab(main))
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main(){}")))
            f.controller.dispatch(IdeCommand.Format)
            f.controller.dispatch(IdeCommand.SelectFileTab(other))
            val before = f.textEditor().visibleLines
            f.controller.dispatch(IdeCommand.CloseRequested)
            requests.completeFormat("fun main() {\n}\n", 14)
            f.controller.tick()
            assertEquals(before, f.textEditor().visibleLines)
            val save = f.workspace.saveRequests.single()
            assertEquals(main, save.path)
            assertEquals("fun main(){}", save.text)
            f.workspace.completeSave()
            f.controller.tick()
            assertTrue(f.controller.isCloseReady())
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `import choice preserves the call and caret through one undo and redo`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(
                preferences("demo", "src/main.kt"),
                analysisCoordinatorFactory = { workspace -> coordinator(workspace, requests) },
            )
        fixture.startAndTick()
        val source = "fun main() { greet(2) }"
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        val caret = source.indexOf("greet") + 5
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(caret, false)))
        fixture.controller.dispatch(IdeCommand.ShowImportFixes)
        requests.completeImportFixes(0, source)
        fixture.controller.tick()
        assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).importFixes)
        fixture.controller.dispatch(IdeCommand.MoveImportFix(1))
        fixture.controller.dispatch(IdeCommand.AcceptImportFix())
        val insertion = "import b.greet\n\n"
        assertEquals(insertion + source, fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals(caret + insertion.length, fixture.textEditor().caretUtf16)
        assertTrue(fixture.workspace.saveRequests.isEmpty())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals(source, fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals(caret, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Redo))
        assertEquals(insertion + source, fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals(caret + insertion.length, fixture.textEditor().caretUtf16)
        fixture.controller.close()
    }

    @Test
    fun `typing dismissing changing caret and closing reject pending import proposals`() {
        for (action in listOf<IdeCommand>(
            IdeCommand.Edit(IdeEditorInput.Type("x")),
            IdeCommand.DismissImportFixes,
            IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)),
            IdeCommand.EditorFocusLost,
        )) {
            val requests = FlowAnalysisRequests()
            val fixture =
                ControllerFixture(
                    preferences("demo", "src/main.kt"),
                    analysisCoordinatorFactory = { workspace -> coordinator(workspace, requests) },
                )
            fixture.startAndTick()
            val source = "fun main() { greet(2) }"
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(source.indexOf("greet"), false)))
            fixture.controller.dispatch(IdeCommand.ShowImportFixes)
            fixture.controller.dispatch(action)
            requests.completeImportFixes(0, source)
            fixture.controller.tick()
            val view = fixture.textEditor()
            assertNull((view.analysis as? IdeAnalysisState.Active)?.importFixes)
            fixture.controller.dispatch(IdeCommand.AcceptImportFix())
            assertEquals(view.visibleLines, fixture.textEditor().visibleLines)
            fixture.controller.close()
        }
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(
                preferences("demo", "src/main.kt"),
                analysisCoordinatorFactory = { workspace -> coordinator(workspace, requests) },
            )
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.ShowImportFixes)
        fixture.controller.close()
        requests.completeImportFixes(0, "fun main() { greet(2) }")
    }

    @Test
    fun `typing a call opening requests argument hints while strings and comments do not`() {
        fun fixture(requests: FlowAnalysisRequests) =
            ControllerFixture(
                preferences("demo", "src/main.kt"),
                analysisCoordinatorFactory = { workspace -> coordinator(workspace, requests) },
            ).also { it.startAndTick() }
        val requests = FlowAnalysisRequests()
        val fixture = fixture(requests)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main() { println")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("(")))
        assertEquals(1, requests.parameterInfoRequests.size)
        val source = fixture.textEditor().visibleLines.joinToString("\n")
        requests.completeParameterInfo(0, source)
        fixture.controller.tick()
        assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        fixture.controller.dispatch(IdeCommand.DismissParameterInfo)
        assertNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(",")))
        assertEquals(2, requests.parameterInfoRequests.size)
        fixture.controller.close()
        for (prefix in listOf("val text = \"", "// text ", "/* text ")) {
            val excludedRequests = FlowAnalysisRequests()
            val excluded = fixture(excludedRequests)
            excluded.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
            excluded.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(prefix)))
            excluded.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("(")))
            assertTrue(excludedRequests.parameterInfoRequests.isEmpty(), prefix)
            excluded.controller.close()
        }
    }

    @Test
    fun `local lock creation restores analysis without reopening or attaching a computer`() {
        val requests = FlowAnalysisRequests()
        val configuration = CompletableFuture<ru.lazyhat.compukters.ide.client.workspace.IdeProjectConfiguration>()
        val fixture =
            ControllerFixture(
                preferences("demo", "src/main.kt"),
                analysisCoordinatorFactory = { workspace ->
                    IdeAnalysisCoordinator(
                        IdeAnalysisInputLoader(workspace::buildInput),
                        IdeAnalysisSnapshotFactory { input, path, text, _ ->
                            checkNotNull(input.lockBytes) { "resolve compukter.lock before analysis" }
                            analysisSnapshot(input.sources, path, text)
                        },
                        IdeAnalysisRequestFactory { sink -> requests.apply { this.sink = sink } },
                        platformCatalog = TEST_PLATFORM_CATALOG,
                        preparationScheduler = ru.lazyhat.compukters.ide.client.analysis.ImmediateAnalysisTaskScheduler,
                    )
                },
                buildCoordinatorFactory = { _, clock ->
                    IdeBuildCoordinator(
                        IdeBuildServices(
                            TEST_PROJECT_RESOLUTION,
                            CompileProfileResolver(TEST_TOOLCHAIN, TEST_PLATFORM_CATALOG, WorkerLimits()),
                            { project -> ProjectLockService(project.lockFileWriter()) },
                            NoopCompilationService,
                        ),
                        clock,
                    )
                },
            )
        fixture.workspace.configurationBarrier = configuration
        fixture.startAndTick()
        assertIs<IdeAnalysisState.Unavailable>(fixture.textEditor().analysis)
        fixture.workspace.configurationBarrier = null
        val root = fixture.workspace.descriptor.handle.canonicalPath
        configuration.complete(
            ru.lazyhat.compukters.ide.client.workspace.IdeProjectConfiguration(
                fixture.workspace.descriptor.handle,
                root.resolve("compukter.toml").toFile().readBytes(),
                null,
            ),
        )
        fixture.tickUntil { fixture.textEditor().analysis is IdeAnalysisState.Active }
        assertTrue(root.resolve("compukter.lock").toFile().exists())
        assertTrue(fixture.workspace.saveRequests.isEmpty())
        fixture.controller.close()
    }

    @Test
    fun `polling manifest changes disables and restores analysis without reopening the project`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        assertIs<IdeAnalysisState.Active>(fixture.textEditor().analysis)
        val manifest =
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("compukter.toml")
                .toFile()
        val valid = manifest.readBytes()
        val before = fixture.workspace.buildInputRequests
        manifest.writeText("format = 99\nname = \"demo\"\n")
        fixture.controller.dispatch(IdeCommand.Poll)
        fixture.controller.tick()
        assertIs<IdeAnalysisState.Unavailable>(fixture.textEditor().analysis)
        assertTrue(fixture.workspace.buildInputRequests > before)

        manifest.writeBytes(valid)
        fixture.controller.dispatch(IdeCommand.Poll)
        fixture.controller.tick()
        assertIs<IdeAnalysisState.Active>(fixture.textEditor().analysis)
        fixture.controller.close()
    }

    @Test
    fun `parameter info follows the caret rejects stale results and dismisses explicitly`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        val source = "fun main() { println(\"x\") }"
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(source.indexOf("x") + 1, false)))

        fixture.controller.dispatch(IdeCommand.ShowParameterInfo)
        fixture.controller.dispatch(
            IdeCommand.Edit(
                IdeEditorInput.Move(ru.lazyhat.compukters.ide.client.state.IdeMoveDirection.Left, false),
            ),
        )

        assertEquals(2, requests.parameterInfoRequests.size)
        requests.completeParameterInfo(0, source)
        fixture.controller.tick()
        assertNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)

        requests.completeParameterInfo(1, source)
        fixture.controller.tick()
        val info = assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        assertEquals(source.indexOf("x"), info.caretOffsetUtf16)
        assertEquals("value: Any?", info.items.single().activeText())

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("y")))
        val edited = source.replace("\"x\"", "\"yx\"")
        assertEquals(3, requests.parameterInfoRequests.size)
        assertEquals(listOf(source.indexOf("x") + 1), requests.automaticOffsets)
        requests.completeParameterInfo(2, edited)
        fixture.controller.tick()
        assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)))
        assertEquals(4, requests.parameterInfoRequests.size)
        requests.completeNoParameterInfo(3, edited)
        fixture.controller.tick()
        assertNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)

        fixture.controller.dispatch(IdeCommand.ShowParameterInfo)
        fixture.controller.dispatch(IdeCommand.DismissParameterInfo)
        assertNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        fixture.controller.close()
    }

    @Test
    fun `argument hints remain available while edits and manual requests offer completion`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        val source = "fun main() { println(va) }"
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(source.indexOf("va") + 2, false)))
        fixture.controller.dispatch(IdeCommand.ShowParameterInfo)
        requests.completeParameterInfo(0, source)
        fixture.controller.tick()
        assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("l")))
        val edited = source.replace("va)", "val)")
        val caret = edited.indexOf("val") + 3
        assertEquals(listOf(caret), requests.automaticOffsets)
        requests.completeParameterInfo(1, edited)
        val active = fixture.analysisCoordinator!!.state() as IdeAnalysisState.Active
        requests.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    active.identity,
                    EditorRange(caret - 3, caret),
                    listOf(CompletionItem("value", "value", CompletionKind.LocalVariable)),
                    edited.length,
                ),
            ),
        )
        fixture.controller.tick()
        val both = fixture.textEditor().analysis as IdeAnalysisState.Active
        assertNotNull(both.parameterInfo)
        assertNotNull(both.completion)
        fixture.controller.dispatch(IdeCommand.DismissCompletion)
        fixture.controller.tick()
        assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        fixture.controller.dispatch(IdeCommand.ManualCompletion)
        fixture.controller.tick()
        assertEquals(listOf(caret), requests.manualOffsets)
        assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        fixture.controller.close()
    }

    @Test
    fun `overload choice cycles without editing preserves refresh and resets after dismissal`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        val source = "fun main() { println(\"x\") }"
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(source.indexOf("x"), false)))
        fixture.controller.dispatch(IdeCommand.ShowParameterInfo)
        val items =
            listOf(
                ParameterInfoItem("println(value: Any?): Unit", EditorRange(8, 19), true, "any value"),
                ParameterInfoItem("println(value: String): Unit", EditorRange(8, 21), false, "text value"),
            )
        requests.completeParameterInfo(0, source, items)
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.SelectParameterInfo(-1))
        val chosen = assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        assertEquals(1, chosen.selectedIndex)
        assertEquals("text value", chosen.selectedItem.activeParameterDocumentation)
        assertEquals(source.indexOf("x"), chosen.caretOffsetUtf16)
        assertEquals(source, fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("y")))
        val edited = source.replace("x", "yx")
        requests.completeParameterInfo(1, edited, items.asReversed())
        fixture.controller.tick()
        val refreshed = assertNotNull((fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo)
        assertEquals(0, refreshed.selectedIndex)
        assertEquals("text value", refreshed.selectedItem.activeParameterDocumentation)
        fixture.controller.dispatch(IdeCommand.DismissParameterInfo)
        fixture.controller.dispatch(IdeCommand.ShowParameterInfo)
        requests.completeParameterInfo(2, edited, items)
        fixture.controller.tick()
        assertEquals(0, (fixture.textEditor().analysis as IdeAnalysisState.Active).parameterInfo?.selectedIndex)
        fixture.controller.close()
    }

    @Test
    fun `explicit format changes Kotlin atomically and leaves saving separate`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        val source = "fun main(){println(1)}"
        val formatted = "fun main() {\n    println(1)\n}\n"
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(source.indexOf("println"), false)))

        fixture.controller.dispatch(IdeCommand.Format)

        assertTrue(fixture.workspace.saveRequests.isEmpty())
        assertTrue(IdeBusyOperation.Format in fixture.controller.viewState().busy)
        assertEquals(source, requests.formatRequests.single().source)
        assertEquals(source.indexOf("println"), requests.formatRequests.single().caretOffsetUtf16)
        fixture.clock.now = 1_000
        requests.completeFormat(formatted, formatted.indexOf("println"))
        fixture.controller.tick()

        assertEquals(listOf("fun main() {", "    println(1)", "}", ""), fixture.textEditor().visibleLines)
        assertEquals(formatted.indexOf("println"), fixture.textEditor().caretUtf16)
        assertTrue(fixture.textEditor().dirty)
        assertTrue(fixture.workspace.saveRequests.isEmpty())

        fixture.controller.dispatch(IdeCommand.Save)
        assertEquals(
            formatted,
            fixture.workspace.saveRequests
                .single()
                .text,
        )
        fixture.workspace.completeSave()
        fixture.controller.tick()
        assertTrue(!fixture.textEditor().dirty)
        fixture.controller.close()
    }

    @Test
    fun `stale format result never overwrites or saves newer typing`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main(){}")))
        fixture.controller.dispatch(IdeCommand.Format)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(" // newer")))

        requests.completeFormat("fun main() {\n}\n", 13)
        fixture.controller.tick()

        assertEquals("fun main(){} // newer", fixture.textEditor().visibleLines.single())
        assertTrue(fixture.workspace.saveRequests.isEmpty())
        fixture.controller.close()
    }

    @Test
    fun `format failure warns without saving the unformatted Kotlin source`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main(){}")))
        fixture.controller.dispatch(IdeCommand.Format)

        requests.failFormat("syntactically incomplete")
        fixture.controller.tick()

        assertTrue(fixture.workspace.saveRequests.isEmpty())
        assertTrue(
            fixture
                .workspaceView()
                .status
                ?.message
                .orEmpty()
                .contains("Kotlin formatting failed"),
        )
        fixture.controller.close()
    }

    @Test
    fun `format command leaves non-Kotlin text untouched and unsaved`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "notes.txt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(" unformatted")))

        fixture.controller.dispatch(IdeCommand.Format)

        assertTrue(requests.formatRequests.isEmpty())
        assertTrue(fixture.workspace.saveRequests.isEmpty())
        assertEquals(" unformattednotes", fixture.textEditor().visibleLines.single())
        fixture.controller.close()
    }

    @Test
    fun `explicit save bypasses the asynchronous formatter`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main(){}")))

        fixture.controller.dispatch(IdeCommand.Save)

        assertTrue(requests.formatRequests.isEmpty())
        assertEquals(
            "fun main(){}",
            fixture.workspace.saveRequests
                .single()
                .text,
        )
        fixture.controller.close()
    }

    @Test
    fun `close waits for formatting and then saves its result`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main(){}")))
        fixture.controller.dispatch(IdeCommand.Format)

        fixture.controller.dispatch(IdeCommand.CloseRequested)

        assertTrue(!fixture.controller.isCloseReady())
        assertTrue(fixture.workspace.saveRequests.isEmpty())
        requests.completeFormat("fun main() {\n}\n", 14)
        fixture.controller.tick()
        assertEquals(
            "fun main() {\n}\n",
            fixture.workspace.saveRequests
                .single()
                .text,
        )
        assertTrue(!fixture.controller.isCloseReady())

        fixture.workspace.completeSave()
        fixture.controller.tick()
        assertTrue(fixture.controller.isCloseReady())
        fixture.controller.close()
    }

    @Test
    fun `completion Tab is atomic while Tab without popup indents and manual has priority`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("pr")))

        val active = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
        assertEquals(listOf(2), requests.automaticOffsets)
        requests.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    active.identity,
                    EditorRange(0, 2),
                    listOf(CompletionItem("println", "println", CompletionKind.Function)),
                    2,
                ),
            ),
        )
        fixture.controller.tick()
        assertTrue(assertIs<IdeAnalysisState.Active>(fixture.textEditor().analysis).completion != null)

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Tab))
        assertEquals("println", fixture.textEditor().visibleLines.single())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals("pr", fixture.textEditor().visibleLines.single())

        fixture.controller.dispatch(IdeCommand.ManualCompletion)
        assertEquals(listOf(2), requests.manualOffsets)
        fixture.controller.dispatch(IdeCommand.EditorFocusLost)
        assertNull((fixture.textEditor().analysis as? IdeAnalysisState.Active)?.completion)

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Tab))
        assertEquals("pr  ", fixture.textEditor().visibleLines.single())
        fixture.controller.close()
    }

    @Test
    fun `typing and erasing a prefix retains the selected overload before completion replies`() {
        val requests = FlowAnalysisRequests()
        val scheduler = ControlledPreparationScheduler()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests, scheduler)
            })
        fixture.startAndTick()

        fun edit(input: IdeEditorInput) = fixture.controller.dispatch(IdeCommand.Edit(input))
        edit(IdeEditorInput.SelectAll)
        edit(IdeEditorInput.Type("p"))
        scheduler.runNext()
        val active = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
        val first = CompletionItem("print()", "print", CompletionKind.Function)
        val second = CompletionItem("print(value: Int)", "print", CompletionKind.Function, detail = "Int overload")
        val third = CompletionItem("process", "process", CompletionKind.Property)

        fun reply(
            identity: AnalysisSnapshotIdentity,
            end: Int,
            entries: List<CompletionItem>,
        ) {
            requests.publish(AnalysisClientResult.Success(AnalysisResult.Completion.create(identity, EditorRange(0, end), entries, end)))
            fixture.controller.tick()
        }
        reply(active.identity, 1, listOf(first, second, third))
        edit(IdeEditorInput.Move(ru.lazyhat.compukters.ide.client.state.IdeMoveDirection.Down, false))
        edit(IdeEditorInput.Type("r"))
        edit(IdeEditorInput.Type("i"))
        val filtered = assertNotNull(fixture.textEditor().analysis.completion)
        assertEquals(listOf(first.label, second.label), filtered.entries.map { it.proposal.label })
        assertEquals(second.label, filtered.selectedEntry.proposal.label)
        assertEquals(listOf(1), requests.automaticOffsets)
        scheduler.runNext()
        val refined = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
        reply(refined.identity, 3, listOf(second, first))
        assertEquals(
            second.label,
            fixture
                .textEditor()
                .analysis.completion
                ?.selectedEntry
                ?.proposal
                ?.label,
        )
        edit(IdeEditorInput.Backspace)
        val restored = assertNotNull(fixture.textEditor().analysis.completion)
        assertTrue(restored.entries.any { it.proposal == third.withNameMatches(listOf(EditorRange(0, 2))) })
        assertEquals(second.label, restored.selectedEntry.proposal.label)
        edit(IdeEditorInput.Type("zzz"))
        assertNull(fixture.textEditor().analysis.completion)
        repeat(3) { edit(IdeEditorInput.Backspace) }
        assertEquals(
            second.label,
            fixture
                .textEditor()
                .analysis.completion
                ?.selectedEntry
                ?.proposal
                ?.label,
        )
        edit(IdeEditorInput.Enter)
        assertEquals("print", fixture.textEditor().visibleLines.single())
        assertNull(fixture.textEditor().analysis.completion)
        edit(IdeEditorInput.SelectAll)
        edit(IdeEditorInput.Type("tank."))
        scheduler.runNext()
        val tank = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
        val state = CompletionItem("state()", "state", CompletionKind.Function)

        fun memberReply(identity: AnalysisSnapshotIdentity) {
            requests.publish(AnalysisClientResult.Success(AnalysisResult.Completion.create(identity, EditorRange(5, 5), listOf(state), 5)))
            fixture.controller.tick()
        }
        memberReply(tank.identity)
        edit(IdeEditorInput.SelectAll)
        edit(IdeEditorInput.Type("pump."))
        scheduler.runNext()
        memberReply(tank.identity)
        assertNull(fixture.textEditor().analysis.completion)
        fixture.controller.close()
    }

    @Test
    fun `named argument completion places caret after equals and is one undoable edit`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        val source = "fun main() { send(po) }"
        val start = source.indexOf("po")
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(start + 2, false)))
        val active = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
        requests.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    active.identity,
                    EditorRange(start, start + 2),
                    listOf(CompletionItem("position =", "position = ", CompletionKind.Parameter, "Int")),
                    source.length,
                ),
            ),
        )
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Tab))
        val completed = "fun main() { send(position = ) }"
        assertEquals(completed, fixture.textEditor().visibleLines.single())
        assertEquals(completed.lastIndexOf(')'), fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals(source, fixture.textEditor().visibleLines.single())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Redo))
        assertEquals(completed, fixture.textEditor().visibleLines.single())
        fixture.controller.close()
    }

    @Test
    fun `import completion applies one undoable compound editor change`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(preferences("demo", "src/main.kt"), analysisCoordinatorFactory = { workspace ->
                coordinator(workspace, requests)
            })
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main() { Re }")))
        val active = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
        val start = "fun main() { ".length
        requests.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    active.identity,
                    EditorRange(start, start + 2),
                    listOf(
                        CompletionItem(
                            "Redstone",
                            "Redstone",
                            CompletionKind.Object,
                            symbol = CompletionSymbol("compukter.redstone.Redstone", "compukter.redstone.Redstone"),
                            additionalEdits = listOf(CompletionTextEdit(EditorRange(0, 0), "import compukter.redstone.Redstone\n\n")),
                        ),
                    ),
                    "fun main() { Re }".length,
                ),
            ),
        )
        fixture.controller.tick()

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Tab))

        assertEquals("import compukter.redstone.Redstone\n\nfun main() { Redstone }", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals("fun main() { Re }", fixture.textEditor().visibleLines.single())
        fixture.controller.close()
    }

    @Test
    fun `built-in completion applies source without publishing dependencies`() {
        val requests = FlowAnalysisRequests()
        val fixture =
            ControllerFixture(
                preferences("demo", "src/main.kt"),
                analysisCoordinatorFactory = { workspace -> coordinator(workspace, requests) },
                buildCoordinatorFactory = { _, clock ->
                    IdeBuildCoordinator(
                        IdeBuildServices(
                            TEST_PROJECT_RESOLUTION,
                            CompileProfileResolver(TEST_TOOLCHAIN, TEST_PLATFORM_CATALOG, WorkerLimits()),
                            { project -> ProjectLockService(project.lockFileWriter()) },
                            NoopCompilationService,
                        ),
                        clock,
                    )
                },
            )
        val lock = ProjectLockCodec.encode(ProjectLock.of(TEST_TOOLCHAIN, emptyList())).encodeToByteArray()
        fixture.workspace.installLock(lock)
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main() { Re }")))
        val active = assertIs<IdeAnalysisState.Active>(fixture.analysisCoordinator?.state())
        val module = TEST_PLATFORM_CATALOG.entries.single { it.identity.id == ModuleId.parse("compukter:core") }
        val start = "fun main() { ".length
        requests.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Completion.create(
                    active.identity,
                    EditorRange(start, start + 2),
                    listOf(
                        CompletionItem(
                            "Redstone",
                            "Redstone",
                            CompletionKind.Object,
                            origin =
                                DeclarationOrigin.Platform(
                                    AnalysisModuleIdentity(module.identity.id.value, module.identity.contentHash),
                                ),
                            symbol = CompletionSymbol("compukter.redstone.Redstone", "compukter.redstone.Redstone"),
                            additionalEdits = listOf(CompletionTextEdit(EditorRange(0, 0), "import compukter.redstone.Redstone\n\n")),
                        ),
                    ),
                    "fun main() { Re }".length,
                ),
            ),
        )
        fixture.controller.tick()

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Tab))

        assertEquals("import compukter.redstone.Redstone\n\nfun main() { Redstone }", fixture.textEditor().visibleLines.joinToString("\n"))
        val manifest =
            ProjectManifestCodec.decode(
                fixture.workspace.descriptor.handle.canonicalPath
                    .resolve("compukter.toml")
                    .toFile()
                    .readText(),
            )
        assertTrue(manifest.addons.isEmpty())
        kotlin.test.assertContentEquals(
            lock,
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("compukter.lock")
                .toFile()
                .readBytes(),
        )
        fixture.controller.close()
    }

    private fun ControllerFixture.tickUntil(predicate: () -> Boolean) {
        repeat(500) {
            controller.tick()
            if (predicate()) return
            Thread.sleep(5)
        }
        error("condition was not reached")
    }

    private fun coordinator(
        workspace: ControlledWorkspace,
        requests: FlowAnalysisRequests,
        scheduler: AnalysisTaskScheduler = ImmediateAnalysisTaskScheduler,
    ) = IdeAnalysisCoordinator(
        IdeAnalysisInputLoader(workspace::buildInput),
        IdeAnalysisSnapshotFactory { input, path, text, _ -> analysisSnapshot(input.sources, path, text) },
        IdeAnalysisRequestFactory { sink -> requests.apply { this.sink = sink } },
        platformCatalog = TEST_PLATFORM_CATALOG,
        preparationScheduler = scheduler,
    )
}

private object NoopCompilationService : ClientCompilationService {
    override fun prepareLibraries(profile: CompileProfile): CompletableFuture<LibraryPreparationResult> =
        CompletableFuture.failedFuture(IllegalStateException("unexpected preparation"))

    override fun build(input: ClientBuildSnapshot): CompletableFuture<ClientBuildResult> =
        CompletableFuture.failedFuture(UnsupportedOperationException("not used"))

    override fun cancel(future: CompletableFuture<ClientBuildResult>): Boolean = false

    override fun close() = Unit
}

private class FlowAnalysisRequests : AnalysisRequestCoordinator {
    lateinit var sink: AnalysisResultSink
    val automaticOffsets = mutableListOf<Int>()
    val manualOffsets = mutableListOf<Int>()
    val formatRequests = mutableListOf<FlowFormatRequest>()
    val parameterInfoRequests = mutableListOf<FlowParameterInfoRequest>()
    val importFixRequests = mutableListOf<FlowParameterInfoRequest>()
    private var snapshot: AdmittedAnalysisSnapshot? = null
    private var formatFuture: CompletableFuture<AnalysisClientResult>? = null

    fun publish(result: AnalysisClientResult) = sink.publish(result)

    override fun sourceChanged(
        snapshot: AdmittedAnalysisSnapshot,
        activePath: VirtualSourcePath,
    ) {
        this.snapshot = snapshot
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

    override fun format(
        path: VirtualSourcePath,
        source: String,
        caretOffsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> {
        val identity = checkNotNull(snapshot).identity
        formatRequests += FlowFormatRequest(identity, path, source, caretOffsetUtf16)
        return CompletableFuture<AnalysisClientResult>().also { formatFuture = it }
    }

    override fun importFixes(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> {
        val future = CompletableFuture<AnalysisClientResult>()
        importFixRequests += FlowParameterInfoRequest(checkNotNull(snapshot).identity, path, offsetUtf16, future)
        return future
    }

    fun completeImportFixes(
        index: Int,
        source: String,
        name: String = "greet",
        names: List<String> = listOf("a.greet", "b.greet"),
    ) {
        val request = importFixRequests[index]
        val reference = source.indexOf(name)
        val items =
            names.map {
                ru.lazyhat.compukters.ide.analysis
                    .ImportQuickFix(it, CompletionTextEdit(EditorRange(0, 0), "import $it\n\n"))
            }
        request.future.complete(
            AnalysisClientResult.Success(
                AnalysisResult.ImportFixes.create(
                    request.identity,
                    EditorRange(reference, reference + name.length),
                    items,
                    source.length,
                ),
            ),
        )
    }

    override fun parameterInfo(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> {
        val future = CompletableFuture<AnalysisClientResult>()
        parameterInfoRequests += FlowParameterInfoRequest(checkNotNull(snapshot).identity, path, offsetUtf16, future)
        return future
    }

    fun completeParameterInfo(
        index: Int,
        source: String,
        items: List<ParameterInfoItem>? = null,
    ) {
        val request = parameterInfoRequests[index]
        val callStart = source.indexOf("println")
        val callEnd = source.indexOf(')', callStart) + 1
        val signature = "println(value: Any?): Unit"
        request.future.complete(
            AnalysisClientResult.Success(
                AnalysisResult.ParameterInfo.create(
                    request.identity,
                    EditorParameterInfo(
                        request.path,
                        EditorRange(callStart, callEnd),
                        items ?: listOf(ParameterInfoItem(signature, EditorRange(8, 19), true)),
                    ),
                    mapOf(request.path to source.length),
                ),
            ),
        )
    }

    fun completeNoParameterInfo(
        index: Int,
        source: String,
        items: List<ParameterInfoItem>? = null,
    ) {
        val request = parameterInfoRequests[index]
        request.future.complete(
            AnalysisClientResult.Success(
                AnalysisResult.ParameterInfo.create(request.identity, null, mapOf(request.path to source.length)),
            ),
        )
    }

    fun completeFormat(
        source: String,
        caretOffsetUtf16: Int,
    ) {
        val request = formatRequests.last()
        checkNotNull(formatFuture).complete(
            AnalysisClientResult.Success(AnalysisResult.Format.create(request.identity, source, caretOffsetUtf16)),
        )
    }

    fun failFormat(detail: String) {
        checkNotNull(formatFuture).complete(AnalysisClientResult.Failure(AnalysisFailureKind.InternalAnalysis, detail))
    }

    override fun close() = Unit
}

private data class FlowFormatRequest(
    val identity: AnalysisSnapshotIdentity,
    val path: VirtualSourcePath,
    val source: String,
    val caretOffsetUtf16: Int,
)

private data class FlowParameterInfoRequest(
    val identity: AnalysisSnapshotIdentity,
    val path: VirtualSourcePath,
    val offsetUtf16: Int,
    val future: CompletableFuture<AnalysisClientResult>,
)

private fun ParameterInfoItem.activeText(): String? =
    activeParameter?.let { range -> signature.substring(range.startUtf16, range.endUtf16) }

private fun analysisSnapshot(
    original: ProjectSnapshot,
    path: VirtualSourcePath,
    text: String,
): AdmittedAnalysisSnapshot {
    val limits = WorkerLimits(sourceFiles = 8, sourceFileBytes = 4096, sourceBytes = 8192)
    val sources =
        ProjectSnapshot.of(
            original.sources.map { source ->
                if (source.path == path) ProjectSource(path, BinaryValue.of(text.encodeToByteArray())) else source
            },
            limits,
        )
    val profile = AnalysisProfileIdentity(Hash256.of(ByteArray(32) { 3 }))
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
