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

package ru.lazyhat.compukters.impl.ide

import ru.lazyhat.compukters.compiler.worker.protocol.Hash256
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerLimits
import ru.lazyhat.compukters.ide.analysis.AnalysisModuleIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisProfileIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.CompletionCallablePresentation
import ru.lazyhat.compukters.ide.analysis.CompletionItem
import ru.lazyhat.compukters.ide.analysis.CompletionKind
import ru.lazyhat.compukters.ide.analysis.DeclarationLocation
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.EditorDiagnostic
import ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity
import ru.lazyhat.compukters.ide.analysis.EditorExpressionInfo
import ru.lazyhat.compukters.ide.analysis.ParameterInfoItem
import ru.lazyhat.compukters.ide.analysis.SemanticCategory
import ru.lazyhat.compukters.ide.analysis.SemanticToken
import ru.lazyhat.compukters.ide.analysis.SourceSnapshotId
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisPresentation
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState
import ru.lazyhat.compukters.ide.client.analysis.IdeCompletionAddonRequirement
import ru.lazyhat.compukters.ide.client.analysis.IdeCompletionEntry
import ru.lazyhat.compukters.ide.client.analysis.IdeCompletionState
import ru.lazyhat.compukters.ide.client.analysis.IdeDeclarationTarget
import ru.lazyhat.compukters.ide.client.analysis.IdeParameterInfoState
import ru.lazyhat.compukters.ide.client.analysis.IdeSemanticAnchor
import ru.lazyhat.compukters.ide.client.analysis.IdeSemanticInteraction
import ru.lazyhat.compukters.ide.client.build.IdeBuildFailureKind
import ru.lazyhat.compukters.ide.client.build.IdeBuildState
import ru.lazyhat.compukters.ide.client.build.IdeBuiltArtifact
import ru.lazyhat.compukters.ide.client.files.IdeComputerChildren
import ru.lazyhat.compukters.ide.client.files.IdeComputerNode
import ru.lazyhat.compukters.ide.client.files.IdeComputerTreeState
import ru.lazyhat.compukters.ide.client.search.IdeFindView
import ru.lazyhat.compukters.ide.client.state.IdeBusyOperation
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeDiagnosticRow
import ru.lazyhat.compukters.ide.client.state.IdeDiagnostics
import ru.lazyhat.compukters.ide.client.state.IdeDialogState
import ru.lazyhat.compukters.ide.client.state.IdeEditorSource
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.client.state.IdePageState
import ru.lazyhat.compukters.ide.client.state.IdeProblem
import ru.lazyhat.compukters.ide.client.state.IdeProblemSeverity
import ru.lazyhat.compukters.ide.client.state.IdeProjectSummary
import ru.lazyhat.compukters.ide.client.state.IdeToolingState
import ru.lazyhat.compukters.ide.client.state.IdeViewState
import ru.lazyhat.compukters.ide.client.state.IdeWorkspaceView
import ru.lazyhat.compukters.ide.client.target.IdeAttachedTarget
import ru.lazyhat.compukters.ide.client.target.IdeDeploymentPath
import ru.lazyhat.compukters.ide.client.target.IdeExecutableRevision
import ru.lazyhat.compukters.ide.client.target.IdeTargetCapabilities
import ru.lazyhat.compukters.ide.client.target.IdeTargetFileKind
import ru.lazyhat.compukters.ide.client.target.IdeTargetFileMetadata
import ru.lazyhat.compukters.ide.client.target.IdeTargetId
import ru.lazyhat.compukters.ide.client.target.IdeTargetProfileId
import ru.lazyhat.compukters.ide.client.target.IdeTargetState
import ru.lazyhat.compukters.ide.client.target.IdeTargetVirtualPath
import ru.lazyhat.compukters.ide.compiler.profile.TargetCompileProfile
import ru.lazyhat.compukters.ide.editor.EditorDocument
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.ide.highlight.IncrementalKotlinHighlighter
import ru.lazyhat.compukters.ide.highlight.KotlinLexicalKind
import ru.lazyhat.compukters.ide.project.AddonId
import ru.lazyhat.compukters.ide.project.ModuleId
import ru.lazyhat.compukters.ide.project.ProjectCatalog
import ru.lazyhat.compukters.ide.project.ToolchainLockIdentity
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.ProjectFileKind
import ru.lazyhat.compukters.ide.project.tree.ProjectTreeEntry
import ru.lazyhat.compukters.ide.project.tree.ProjectTreeStore
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeMark

class IdeRendererStateTest {
    @Test
    fun `tree markers propagate errors to collapsed ancestors and clear with diagnostics`() {
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle)
        val workspace = (state.page as IdePageState.Workspace).value
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val warning = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Warning, "Warning", path))
        val error = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Error, "Error", path))
        val bounds = geometry()

        fun markers(
            diagnostics: List<IdeDiagnosticRow>,
            collapsed: Set<ProjectPath> = emptySet(),
        ): List<Int> {
            val page = IdePageState.Workspace(workspace.copy(diagnostics = IdeDiagnostics(diagnostics)))
            val model = IdeRenderer.extract(state.copy(page = page), bounds, explorerRows = workspace.explorerRows(collapsed))
            return model.fills.filter { it.kind == IdeFillKind.TreeDiagnostic && bounds.tree!!.contains(it.bounds) }.map { it.color }
        }
        assertEquals(List(3) { IdeColors.ERROR }, markers(listOf(error, warning)))
        assertEquals(List(2) { IdeColors.ERROR }, markers(listOf(warning, error), setOf(ProjectPath.file("src"))))
        assertEquals(List(3) { IdeColors.WARNING }, markers(listOf(warning)))
        assertTrue(markers(emptyList()).isEmpty())
    }

    @Test
    fun `missing diff path keeps visible source available to pointer and keyboard`() {
        val editor = semanticEditor("source") { _, _ -> IdeSemanticInteraction.None }
        val state = workspaceState(editor, IdeBuildState.Idle)
        val page = state.page as IdePageState.Workspace
        val git = page.value.git.copy(visible = true, tab = ru.lazyhat.compukters.ide.client.state.IdeGitTab.Diff)
        val view = state.copy(page = IdePageState.Workspace(page.value.copy(git = git)))
        val bounds = geometry()
        val snapshot = IdePresentationSnapshot(view, bounds, IdeRenderer.extract(view, bounds), 0)
        assertEquals(editor, snapshot.pointer.editor)
        assertTrue(!snapshot.focus(IdeFocusArea.Editor).gitDiffVisible)
    }

    @Test
    fun `import popup keeps selected candidate visible and paints controls above its surface`() {
        val source = "fun main() { greet(2) }"
        val editor = semanticEditor(source, caretUtf16 = source.indexOf("greet")) { _, _ -> IdeSemanticInteraction.None }
        val active = editor.analysis as IdeAnalysisState.Active
        val items =
            (0..11).map { index ->
                val name = "sample.package$index.greet"
                ru.lazyhat.compukters.ide.analysis.ImportQuickFix(
                    name,
                    ru.lazyhat.compukters.ide.analysis
                        .CompletionTextEdit(EditorRange(0, 0), "import $name\n\n"),
                )
            }
        val fixes =
            ru.lazyhat.compukters.ide.client.analysis.IdeImportFixState(
                active.identity,
                active.path,
                0,
                0,
                EditorRange(source.indexOf("greet"), source.indexOf("greet") + 5),
                items,
                11,
            )
        val withFixes =
            semanticEditor(source, caretUtf16 = source.indexOf("greet"), importFixes = fixes) { _, _ ->
                IdeSemanticInteraction.None
            }
        val geometry = geometry()
        val model = IdeRenderer.extract(workspaceState(withFixes, IdeBuildState.Idle), geometry)
        val targets = model.hitTargets.filter { it.action == IdeHitAction.ImportFixChoice }
        assertEquals((4..11).toList(), targets.map { it.choiceIndex })
        assertEquals(11, targets.single { it.selected }.choiceIndex)
        assertTrue(targets.all { geometry.editor.contains(it.bounds) })
        val selected = targets.last()
        var pixelColor = 0
        val pointX = selected.bounds.left + 2.0
        val pointY = selected.bounds.top + 2.0
        val canvas =
            object : IdeCanvas {
                override fun fill(
                    bounds: IdeRect,
                    color: Int,
                ) {
                    if (bounds.containsPoint(pointX, pointY)) pixelColor = color
                }

                override fun text(draw: IdeTextDraw) = Unit

                override fun icon(draw: IdeIconDraw) = Unit

                override fun terminal(
                    state: ru.lazyhat.compukters.lang.runtime.vm.TerminalState,
                    geometry: ru.lazyhat.compukters.impl.terminal.TerminalGridGeometry,
                    nowMillis: Long,
                ) = Unit
            }
        IdeFramePainter.paint(
            IdeScreenFrame(
                ru.lazyhat.compukters.impl.ui.CompuktersUiViewport
                    .admitIde(1920, 1080, 2),
                geometry,
                model,
                ru.lazyhat.compukters.impl.ide.target.IdeTargetTerminalState.Closed,
                false,
                false,
            ),
            canvas,
            0,
        )
        assertEquals(IdeColors.SELECTION, pixelColor)
        val narrow = IdeRenderGeometry.compute(640, 360, 120, 80, true, true, IdeCodeFontProfile.DEFAULT)
        val narrowModel = IdeRenderer.extract(workspaceState(withFixes, IdeBuildState.Idle), narrow)
        assertTrue(narrowModel.hitTargets.filter { it.action == IdeHitAction.ImportFixChoice }.all { narrow.editor.contains(it.bounds) })
        assertTrue(narrowModel.text.filter { it.kind == IdeTextKind.ImportFixChoice }.all { it.clip?.let(narrow.editor::contains) == true })
    }

    @Test
    fun `completion takes precedence over argument hints and closing it reveals retained hints`() {
        val source = "send(va)"
        val editor =
            semanticEditor(
                source,
                caretUtf16 = 7,
                completion = { identity, path ->
                    IdeCompletionState.create(
                        identity,
                        path,
                        0,
                        0,
                        EditorRange(5, 7),
                        listOf(IdeCompletionEntry(CompletionItem("value", "value", CompletionKind.LocalVariable), null, null)),
                    )
                },
                parameterInfo = { identity, path ->
                    IdeParameterInfoState(
                        identity,
                        path,
                        0,
                        7,
                        EditorRange(0, 8),
                        listOf(ParameterInfoItem("send(value: Int): Unit", EditorRange(5, 15), true)),
                        32,
                    )
                },
            ) { _, _ -> IdeSemanticInteraction.None }
        val active = editor.analysis as IdeAnalysisState.Active
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        assertEquals(
            "value",
            model.text
                .filter {
                    it.kind in setOf(IdeTextKind.Completion, IdeTextKind.CompletionMatch)
                }.joinToString("") { it.value },
        )
        assertTrue(model.text.none { it.kind == IdeTextKind.ParameterInfo })
        assertTrue(model.fills.none { it.kind == IdeFillKind.ParameterInfoActive })
        val withoutCompletion =
            semanticEditor(source, caretUtf16 = 7, parameterInfo = { _, _ -> active.parameterInfo!! }) { _, _ ->
                IdeSemanticInteraction.None
            }
        val restored = IdeRenderer.extract(workspaceState(withoutCompletion, IdeBuildState.Idle), geometry())
        assertTrue(restored.text.any { it.kind == IdeTextKind.ParameterInfo && it.value.contains("send(") })
        assertTrue(restored.text.none { it.kind == IdeTextKind.Completion })
    }

    @Test
    fun `argument popup shows selected overload documentation and keeps wrapped text inside narrow editor`() {
        val source = "fun main() { send(1) }"
        val items =
            (0..6).map { index ->
                ParameterInfoItem(
                    "send(value$index: Int): Unit",
                    EditorRange(5, 16),
                    index == 0,
                    if (index == 6) "Selected **parameter** with `code`, [links] and 😀. ".repeat(30) else "Other description",
                )
            }
        val editor =
            semanticEditor(source, caretUtf16 = source.indexOf('1'), parameterInfo = { identity, path ->
                IdeParameterInfoState(
                    identity,
                    path,
                    0,
                    source.indexOf('1'),
                    EditorRange(source.indexOf("send"), source.indexOf(')', source.indexOf("send")) + 1),
                    items,
                    32,
                    6,
                )
            }) { _, _ -> IdeSemanticInteraction.None }
        val geometry = IdeRenderGeometry.compute(560, 360, 120, 80, true, false, IdeCodeFontProfile.DEFAULT)
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry)
        val popup = model.panels.single { it.kind == IdePanelKind.Dialog }.bounds
        assertTrue(geometry.editor.contains(popup))
        val text = model.text.filter { it.kind == IdeTextKind.ParameterInfo }
        assertTrue(text.any { it.value.contains("Selected ") })
        assertTrue(text.any { it.value == "parameter" && it.color == IdeColors.ACCENT })
        assertTrue(text.none { it.value.contains("Other description") })
        assertTrue(text.joinToString("") { it.value }.contains("value6: Int"))
        assertTrue(text.any { it.value == "…" })
        assertTrue(
            text.all { run ->
                run.x >= popup.left && run.x + visualColumnsForTest(run.value) * IdeCodeFontProfile.DEFAULT.cellWidth <= popup.right &&
                    run.y - IdeCodeFontProfile.DEFAULT.glyphDrawOffsetY + IdeCodeFontProfile.DEFAULT.cellHeight <= popup.bottom
            },
        )
    }

    @Test
    fun `long argument hints keep the active parameter visible with wrapped source-safe ranges`() {
        val source = "fun main() { send(1) }"
        val signature = "send(" + (0..99).joinToString(", ") { "parameter$it: List<String?>" } + ", selected: Int): Unit"
        val start = signature.indexOf("selected")
        val editor =
            semanticEditor(source, caretUtf16 = source.indexOf('1'), parameterInfo = { identity, path ->
                IdeParameterInfoState(
                    identity,
                    path,
                    0,
                    source.indexOf('1'),
                    EditorRange(source.indexOf("send"), source.indexOf(')', source.indexOf("send")) + 1),
                    listOf(ParameterInfoItem(signature, EditorRange(start, start + "selected: Int".length), true)),
                    32,
                )
            }) { _, _ -> IdeSemanticInteraction.None }
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        val highlighted = model.text.filter { it.kind == IdeTextKind.ParameterInfo && it.color == IdeColors.ACCENT }
        assertTrue(highlighted.joinToString("") { it.value }.contains("selected: Int"))
        assertTrue(model.text.any { it.kind == IdeTextKind.ParameterInfo && it.value == "… " })
        val popup = model.panels.single { it.kind == IdePanelKind.Dialog }.bounds
        assertTrue(geometry().editor.contains(popup))
        assertTrue(model.fills.filter { it.kind == IdeFillKind.ParameterInfoActive }.all { popup.contains(it.bounds) })
        assertTrue(
            model.text.filter { it.kind == IdeTextKind.ParameterInfo }.all { run ->
                run.x >= popup.left && run.x + visualColumnsForTest(run.value) * IdeCodeFontProfile.DEFAULT.cellWidth <= popup.right
            },
        )
    }

    @Test
    fun `informational peripheral diagnostics have hover targets without waves`() {
        val source = "val screen = Screen.namedOrNull(\"screen\")"
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val start = source.indexOf("\"screen\"")
        val row =
            IdeDiagnosticRow(
                EditorDiagnostic(
                    EditorDiagnosticSeverity.Info,
                    "Peripheral is unavailable",
                    path,
                    EditorRange(start, start + 8),
                    ru.lazyhat.compukters.ide.analysis.EditorDiagnosticHighlight.None,
                ),
                source,
            )
        val editor = semanticEditor(source) { _, _ -> IdeSemanticInteraction.None }
        val base = workspaceState(editor, IdeBuildState.Idle)
        val workspace = (base.page as IdePageState.Workspace).value
        val state = base.copy(page = IdePageState.Workspace(workspace.copy(diagnostics = IdeDiagnostics(listOf(row)))))
        val model = IdeRenderer.extract(state, geometry())
        assertTrue(model.fills.none { it.kind == IdeFillKind.DiagnosticUnderline })
        val hit = model.hitTargets.first { it.diagnostic == row && !it.enabled }
        val hovered = IdeRenderer.extract(state, geometry(), pointerX = hit.bounds.left + 1, pointerY = hit.bounds.top + 1)
        assertTrue(hovered.text.any { it.kind == IdeTextKind.Tooltip && it.value == "Peripheral is unavailable" })
    }

    private fun visualColumnsForTest(value: String): Int = value.codePointCount(0, value.length)

    @Test
    fun `diagnostic tokens retain exact styles clipped waves and grouped noninteractive hover`() {
        val source = "\t😀 missingSymbol; other"
        val start = source.indexOf("missingSymbol")
        val range = EditorRange(start, start + "missingSymbol".length)
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val error =
            IdeDiagnosticRow(
                EditorDiagnostic(
                    EditorDiagnosticSeverity.Error,
                    "Unknown symbol",
                    path,
                    range,
                    ru.lazyhat.compukters.ide.analysis.EditorDiagnosticHighlight.UnresolvedReference,
                ),
                source,
            )
        val warning = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Warning, "Second problem", path, range), source)
        val otherStart = source.indexOf("other")
        val other =
            IdeDiagnosticRow(
                EditorDiagnostic(
                    EditorDiagnosticSeverity.Error,
                    "Type mismatch",
                    path,
                    EditorRange(otherStart, source.length),
                ),
                source,
            )
        val stale =
            IdeDiagnosticRow(
                EditorDiagnostic(EditorDiagnosticSeverity.Error, "Old problem", path, range),
                source.replace("missingSymbol", "differentName"),
            )
        val editor = semanticEditor(source, firstVisibleColumn = 8) { _, _ -> IdeSemanticInteraction.None }
        val base = workspaceState(editor, IdeBuildState.Idle)
        val workspace = (base.page as IdePageState.Workspace).value
        val state =
            base.copy(
                page = IdePageState.Workspace(workspace.copy(diagnostics = IdeDiagnostics(listOf(error, warning, other, stale)))),
            )
        val model = IdeRenderer.extract(state, geometry())
        assertEquals(IdeColors.ERROR, model.text.single { it.value == "missingSymbol" }.color)
        assertTrue(model.text.single { it.value == "other" }.color != IdeColors.ERROR)
        val waves = model.fills.filter { it.kind == IdeFillKind.DiagnosticUnderline }
        assertTrue(waves.isNotEmpty())
        val code = IdeSourceGeometry(editor, geometry()).codeBounds
        assertTrue(waves.all { code.contains(it.bounds) })
        val tokenHits = model.hitTargets.filter { it.diagnostic != null && !it.enabled }
        assertTrue(tokenHits.none { it.diagnostic == stale })
        assertTrue(tokenHits.all { code.contains(it.bounds) })
        val hit = tokenHits.first { it.diagnostic == error }
        val hovered = IdeRenderer.extract(state, geometry(), pointerX = hit.bounds.left + 1, pointerY = hit.bounds.top + 1)
        val text = hovered.text.filter { it.kind == IdeTextKind.Tooltip }
        assertTrue(text.any { it.value == "Unknown symbol" })
        assertTrue(text.any { it.value == "Second problem" })
        assertTrue(text.none { it.value == "Old problem" })
        assertTrue(text.all { requireNotNull(it.clip).contains(IdeRect(it.x, it.y, it.x + 1, it.y + 1)) })
    }

    @Test
    fun `horizontal source scrolling keeps text selection and hidden caret out of the gutter`() {
        val text = "val name = \"" + "a".repeat(100) + "\""
        val editor =
            semanticEditor(text, caretUtf16 = 0, firstVisibleColumn = 8, selection = EditorRange(0, 20)) { _, _ ->
                IdeSemanticInteraction.None
            }
        val geometry = geometry()
        val source = IdeSourceGeometry(editor, geometry)
        val output = IdeDrawBuilder(geometry.font)
        IdeEditorRenderer(output, geometry, editor).draw(true, IdeDiagnostics.Empty)
        val model = output.build()
        val runs = model.text.filter { it.kind == IdeTextKind.Source }
        assertTrue(runs.isNotEmpty())
        assertTrue(runs.all { assertNotNull(it.clip).left >= source.codeLeft })
        assertTrue(model.fills.none { it.kind == IdeFillKind.Caret })
        val selection = model.fills.single { it.kind == IdeFillKind.Selection }
        assertEquals(source.codeLeft, selection.bounds.left)
        assertTrue(geometry.editor.contains(selection.bounds))
        val gutter = model.text.single { it.kind == IdeTextKind.LineNumber }
        assertTrue(gutter.x < source.codeLeft)
    }

    @Test
    fun `styled source fragments share tab columns with caret selection and pointer offsets`() {
        val text = "val\tname = \"😀\""
        val editor =
            semanticEditor(
                text,
                caretUtf16 = 4,
                firstVisibleColumn = 2,
                selection = EditorRange(3, 4),
            ) { _, _ -> IdeSemanticInteraction.None }
        val geometry = geometry()
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry)
        val source = model.text.filter { it.kind == IdeTextKind.Source }
        assertEquals("val name = \"😀\"", source.joinToString("") { it.value })
        val layout = IdeSourceGeometry(editor, geometry)
        val caret = model.fills.single { it.kind == IdeFillKind.Caret }
        val selection = model.fills.single { it.kind == IdeFillKind.Selection && geometry.editor.contains(it.bounds) }
        assertEquals(layout.xAt(text, 4), caret.bounds.left)
        assertEquals(caret.bounds.left, selection.bounds.right)
        source.forEach { run ->
            val range = assertNotNull(run.sourceRange)
            assertEquals(layout.xAt(text, range.startUtf16), run.x)
        }
        val commands = mutableListOf<IdeCommand>()
        val input =
            IdeInputAdapter(
                IdeCommandSink(commands::add),
                IdeClipboard { "" },
                ru.lazyhat.compukters.ide.client
                    .IdeClientLimits(),
            )
        input.pointerClicked(caret.bounds.left + 0.5, caret.bounds.top + 0.5, 0, IdePointerContext(geometry, editor = editor))
        assertEquals(
            IdeCommand.Edit(
                ru.lazyhat.compukters.ide.client.state.IdeEditorInput
                    .SetCaret(4, false),
            ),
            commands.first(),
        )
    }

    @Test
    fun `chrome separates text bounds and preserves full status beyond compact labels`() {
        val detail = "Compiler stopped: " + "Detailed failure information 😀 ".repeat(100)
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, IdeProblem(detail, IdeProblemSeverity.Error))
        val workspace = (state.page as IdePageState.Workspace).value
        assertTrue(IdeStatusBar.messages(workspace, state.target, state.tooling, state.busy).contains(detail))
        listOf(960 to 540, 640 to 360, 300 to 200).forEach { (width, height) ->
            val geometry = IdeRenderGeometry.compute(width, height, 96, 64, true, true, IdeCodeFontProfile.DEFAULT)
            val model = IdeRenderer.extract(state, geometry)
            val toolbar = model.hitTargets.filter { it.action in WORKSPACE_ACTIONS }
            toolbar.forEach { assertTrue(geometry.toolbar.contains(it.bounds)) }
            toolbar.zipWithNext().forEach { (left, right) -> assertTrue(left.bounds.right <= right.bounds.left) }
            val labels = model.text.filter { (it.kind == IdeTextKind.Header && it.clip != null) || it.kind == IdeTextKind.Status }
            labels.forEach { label ->
                val clip = assertNotNull(label.clip)
                assertTrue(label.x + label.value.codePointCount(0, label.value.length) * 6 <= clip.right)
                assertTrue(clip.containsPoint(label.x.toDouble(), label.y.toDouble()))
            }
            assertTrue(model.text.none { it.value == detail })
            assertTrue(model.hitTargets.single { it.action == IdeHitAction.StatusDetails }.enabled)
            if (width <= 640) assertTrue(model.text.none { it.kind == IdeTextKind.Toolbar && it.value in listOf("Build", "Run") })
        }
        val details = IdeStatusDetails()
        details.open(workspace.project.directoryName, IdeStatusBar.messages(workspace, state.target, state.tooling, state.busy))
        val model = IdeRenderer.extract(state, geometry(), statusDetails = details.view(geometry().panel))
        assertTrue(model.hitTargets.filter { it.action in WORKSPACE_ACTIONS }.none { it.enabled })
        assertTrue(
            model.hitTargets
                .filter {
                    it.action in listOf(IdeHitAction.ScaleAuto, IdeHitAction.ScaleTwo, IdeHitAction.ScaleThree)
                }.none { it.enabled },
        )
        assertTrue(details.text().contains(detail))
    }

    @Test
    fun `presentation shares admitted Git scrolling between drawing focus and pointer input`() {
        val initial = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle)
        val workspace = (initial.page as IdePageState.Workspace).value
        val state = initial.copy(page = IdePageState.Workspace(workspace.copy(git = workspace.git.copy(visible = true))))
        val geometry = geometry()
        val model = IdeRenderer.extract(state, geometry)
        val snapshot = IdePresentationSnapshot(state, geometry, model, treeFirstRow = 2)
        val focus = snapshot.focus(IdeFocusArea.Git)
        assertEquals(IdeFocusArea.Git, focus.area)
        assertTrue(focus.gitVisible)
        assertEquals(model.gitScrollMaximum, focus.gitScrollMaximum)
        assertEquals(model.gitFieldFocusScroll, focus.gitFieldFocusScroll)
        assertEquals(focus.gitScrollMaximum, snapshot.pointer.gitScrollMaximum)
        assertEquals(model.gitPreviewBounds, snapshot.pointer.gitPreviewBounds)
        assertEquals(model.hitTargets, snapshot.pointer.hitTargets)
        assertEquals(2, snapshot.pointer.treeFirstRow)
    }

    @Test
    fun `tabs render active and dirty state and become inert underneath a modal`() {
        val main = ProjectPath.file("src/main.kt")
        val other = ProjectPath.file("src/other.kt")
        val state = workspaceState(IdeEditorView.Binary(main, 4), IdeBuildState.Idle)
        val page = state.page as IdePageState.Workspace
        val withTabs =
            state.copy(
                page =
                    IdePageState.Workspace(
                        page.value.copy(
                            openFiles =
                                listOf(
                                    ru.lazyhat.compukters.ide.client.state
                                        .IdeFileTab(main, dirty = true),
                                    ru.lazyhat.compukters.ide.client.state
                                        .IdeFileTab(other),
                                ),
                        ),
                    ),
            )
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT, tabsVisible = true)
        val rendered = IdeRenderer.extract(withTabs, geometry)
        assertTrue(rendered.hitTargets.single { it.action == IdeHitAction.FileTab && it.filePath == main }.selected)
        assertTrue(rendered.text.any { it.kind == IdeTextKind.FileTab && it.value == "main.kt •" })
        val modal = IdeRenderer.extract(withTabs.copy(dialog = IdeDialogState.Confirmation("Delete", "Permanent", 7)), geometry)
        assertTrue(
            modal.hitTargets.filter { it.action == IdeHitAction.FileTab || it.action == IdeHitAction.CloseFileTab }.all { !it.enabled },
        )
    }

    @Test
    fun `opening page shows only a neutral background without project actions`() {
        val state = IdeViewState.startPage(emptyList()).copy(page = IdePageState.Opening)
        val model = IdeRenderer.extract(state, geometry())
        assertTrue(model.panels.isEmpty())
        assertTrue(model.text.isEmpty())
        assertTrue(model.icons.isEmpty())
        assertTrue(model.hitTargets.isEmpty())
        assertEquals(listOf(IdeFillKind.Background), model.fills.map { it.kind })
    }

    @Test
    fun `external projects expose remove from list but never folder deletion or rename`() {
        val projects =
            listOf(
                IdeProjectSummary("owned", "Owned", "/tmp/projects/owned"),
                IdeProjectSummary(".registered-external", "Outside", "/tmp/external/project", external = true),
            )
        val model = IdeRenderer.extract(IdeViewState.startPage(projects), geometry())
        assertEquals(listOf(0), model.hitTargets.filter { it.action == IdeHitAction.DeleteProjectFolder }.map { it.choiceIndex })
        assertEquals(listOf(0), model.hitTargets.filter { it.action == IdeHitAction.RenameProjectFolder }.map { it.choiceIndex })
        val forget = model.hitTargets.single { it.action == IdeHitAction.ForgetExternalProject }
        assertEquals(1, forget.choiceIndex)
        assertTrue(forget.tooltip!!.contains("files are kept"))
        assertTrue(model.text.any { it.value == "Remove from list" })
        assertTrue(model.text.any { it.value == "External · Outside" })
        assertTrue(model.text.any { it.value == "/tmp/external/project" })
    }

    @Test
    fun `project actions align across external and local rows and form two equal footer columns`() {
        val projects =
            listOf(
                IdeProjectSummary("demo", "Demo", "/tmp/demo"),
                IdeProjectSummary(".registered-other", "Outside", "/tmp/other", external = true),
            )
        for (width in listOf(300, 640, 960)) {
            val layout = IdeRenderGeometry.compute(width, 360, 140, 80, true, true, IdeCodeFontProfile.DEFAULT)
            val model =
                IdeRenderer.extract(
                    workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, projects = projects),
                    layout,
                    projectSwitcherOpen = true,
                )
            val popup = model.panels.single { it.kind == IdePanelKind.ProjectSwitcher }.bounds
            val controls = model.hitTargets.filter { it.focusGroup == IdeFocusGroup.ProjectSwitcher }
            assertTrue(controls.all { popup.contains(it.bounds) })

            fun bounds(action: IdeHitAction) = controls.single { it.action == action }.bounds
            val delete = bounds(IdeHitAction.DeleteProjectFolder)
            val forget = bounds(IdeHitAction.ForgetExternalProject)
            assertEquals(delete.left, forget.left)
            assertEquals(delete.right, forget.right)
            assertEquals(delete.height, forget.height)
            assertTrue(bounds(IdeHitAction.RenameProjectFolder).right < delete.left)
            val footer = controls.filter { it.choiceIndex == null }.map { it.bounds }
            assertEquals(4, footer.size)
            assertEquals(2, footer.map { it.left }.distinct().size)
            assertEquals(2, footer.map { it.top }.distinct().size)
            assertEquals(1, footer.map { it.width }.distinct().size)
            assertEquals(1, footer.map { it.height }.distinct().size)
        }
    }

    @Test
    fun `project filters combine name and path without changing folder action identities`() {
        val projects =
            listOf(
                IdeProjectSummary("local", "Quarry", "/home/local"),
                IdeProjectSummary(".registered-1", "Quarry", "/home/Шахта/source", external = true),
            )
        val state = IdeViewState.startPage(projects)
        IdeProjectSearch().use { search ->
            search.type("шахТА  QUAR")
            val filtered = search.filtered(state)
            val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
            val model = IdeRenderer.extract(filtered, geometry, projectField = search.view())
            val context = IdePresentationSnapshot(filtered, geometry, model, 0).pointer
            assertEquals(listOf(projects.last()), context.projects)
            val remove = context.hitTargets.single { it.action == IdeHitAction.ForgetExternalProject }
            assertEquals(projects.last(), context.projects[requireNotNull(remove.choiceIndex)])
            assertTrue(context.hitTargets.none { it.action == IdeHitAction.DeleteProjectFolder })
        }
    }

    @Test
    fun `project menu routes folder management controls instead of treating them as outside clicks`() {
        val projects =
            listOf(
                IdeProjectSummary("demo", "Demo", "/tmp/projects/demo"),
                IdeProjectSummary(".registered-outside", "Outside", "/tmp/outside", external = true),
            )
        val geometry = geometry()
        val model =
            IdeRenderer.extract(
                workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, projects = projects),
                geometry,
                projectSwitcherOpen = true,
            )
        val commands = mutableListOf<IdeCommand>()
        val renamed = mutableListOf<String>()
        val input =
            IdeInputAdapter(
                IdeCommandSink { commands += it },
                IdeClipboard { "" },
                ru.lazyhat.compukters.ide.client
                    .IdeClientLimits(),
                projectActions =
                    IdeProjectActionSink { _, project ->
                        renamed += project.directoryName
                        true
                    },
            )
        val context = IdePointerContext(geometry, projects = projects, hitTargets = model.hitTargets)
        for (action in listOf(IdeHitAction.DeleteProjectFolder, IdeHitAction.ForgetExternalProject, IdeHitAction.RenameProjectFolder)) {
            val control = model.hitTargets.single { it.action == action }
            assertTrue(control.isProjectSwitcherControl)
            assertTrue(input.pointerClicked(control.bounds.left + 2.0, control.bounds.top + 2.0, 0, context))
        }
        assertEquals(
            listOf<IdeCommand>(IdeCommand.RequestRemoveProject("demo"), IdeCommand.RequestRemoveProject(".registered-outside")),
            commands,
        )
        assertEquals(listOf("demo"), renamed)
        assertTrue(model.hitTargets.single { it.action == IdeHitAction.ProjectSwitcher }.isProjectSwitcherControl)
        assertFalse(model.hitTargets.single { it.action == IdeHitAction.ScaleAuto }.isProjectSwitcherControl)
    }

    @Test
    fun `project list scroll uses absolute project indexes and stays inside viewport`() {
        val projects = (0 until 40).map { IdeProjectSummary("project$it", "Project $it", "/tmp/project$it") }
        val model = IdeRenderer.extract(IdeViewState.startPage(projects), geometry(), projectFirstRow = 20)
        val choices = model.hitTargets.filter { it.action == IdeHitAction.ProjectChoice }
        assertEquals(20, choices.first().choiceIndex)
        assertTrue(choices.last().choiceIndex!! < 40)
        val selection = model.panels.single { it.kind == IdePanelKind.ProjectSelection }.bounds
        assertTrue(choices.all { selection.contains(it.bounds) })
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, projects = projects)
        val switcher = IdeRenderer.extract(state, geometry(), projectSwitcherOpen = true, projectFirstRow = 20)
        val menu = switcher.panels.single { it.kind == IdePanelKind.ProjectSwitcher }.bounds
        assertTrue(menu.bottom <= geometry().status.top)
        assertEquals(20, switcher.hitTargets.first { it.action == IdeHitAction.ProjectChoice }.choiceIndex)
    }

    @Test
    fun `scale choices remain clickable when the selected scale cannot admit the window`() {
        val geometry = IdeRenderGeometry.compute(426, 240, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val model =
            IdeRenderer.extract(
                IdeViewState.startPage(emptyList()),
                geometry,
                uiScale = IdeUiScale.THREE,
                viewportSupported = false,
            )
        val choices = model.hitTargets.filter { target -> IdeUiScale.entries.any { it.action == target.action } }
        assertEquals(3, choices.size)
        assertTrue(choices.all { it.enabled && geometry.viewport.contains(it.bounds) })
        assertEquals(IdeHitAction.ScaleThree, choices.single { it.selected }.action)
        val auto = choices.single { it.action == IdeHitAction.ScaleAuto }.bounds
        assertEquals(IdeUiScale.AUTO, IdeUiScaleControl.hit(geometry.viewport, auto.left + 1.0, auto.top + 1.0))
        assertTrue(model.text.any { it.value.contains("Window is too small") })
    }

    @Test
    fun `Git gutter marks additions and deletions at both document boundaries`() {
        val geometry = geometry()
        val kinds = ru.lazyhat.compukters.ide.git.GitLineChangeKind.entries
        for (kind in kinds) {
            for (firstLine in if (kind == ru.lazyhat.compukters.ide.git.GitLineChangeKind.Deleted) listOf(0, 1) else listOf(0)) {
                val marker =
                    ru.lazyhat.compukters.ide.git.GitLineChange(
                        firstLine,
                        if (kind ==
                            ru.lazyhat.compukters.ide.git.GitLineChangeKind.Deleted
                        ) {
                            0
                        } else {
                            1
                        },
                        kind,
                    )
                val editor = semanticEditor("val value = 1", gitLineChanges = listOf(marker)) { _, _ -> IdeSemanticInteraction.None }
                val fill =
                    IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry).fills.single {
                        it.kind ==
                            IdeFillKind.GitChange
                    }
                assertTrue(geometry.editor.contains(fill.bounds))
                assertEquals(
                    if (kind ==
                        ru.lazyhat.compukters.ide.git.GitLineChangeKind.Deleted
                    ) {
                        2
                    } else {
                        IdeCodeFontProfile.DEFAULT.cellHeight
                    },
                    fill.bounds.height,
                )
            }
        }
        val invisible =
            ru.lazyhat.compukters.ide.git
                .GitLineChange(3, 1, ru.lazyhat.compukters.ide.git.GitLineChangeKind.Added)
        val editor = semanticEditor("val value = 1", gitLineChanges = listOf(invisible)) { _, _ -> IdeSemanticInteraction.None }
        assertTrue(
            IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry).fills.none { it.kind == IdeFillKind.GitChange },
        )
    }

    @Test
    fun `Git colors survive selected file rows and line markers preserve source styles`() {
        val path = ProjectPath.file("src/main.kt")
        val change =
            ru.lazyhat.compukters.ide.git
                .GitChange(path, null, "modified")
        val marker =
            ru.lazyhat.compukters.ide.git
                .GitLineChange(0, 1, ru.lazyhat.compukters.ide.git.GitLineChangeKind.Modified)
        val editor = semanticEditor("val value = 1", gitLineChanges = listOf(marker)) { _, _ -> IdeSemanticInteraction.None }
        val base = workspaceState(editor, IdeBuildState.Idle)
        val page = base.page as IdePageState.Workspace
        val state =
            base.copy(
                page =
                    IdePageState.Workspace(
                        page.value.copy(
                            git =
                                page.value.git.copy(
                                    status =
                                        ru.lazyhat.compukters.ide.git
                                            .GitStatus(true, changes = listOf(change)),
                                ),
                        ),
                    ),
            )
        val geometry = geometry()
        val model = IdeRenderer.extract(state, geometry, selectedTreePath = path)
        assertEquals(IdeColors.GIT_MODIFIED, model.text.single { it.kind == IdeTextKind.TreeRow && it.value.trim() == "main.kt" }.color)
        assertEquals(IdeColors.GIT_MODIFIED, model.text.single { it.kind == IdeTextKind.Header && it.value == path.value }.color)
        val fill = model.fills.single { it.kind == IdeFillKind.GitChange }
        assertEquals(IdeColors.GIT_MODIFIED, fill.color)
        assertTrue(geometry.editor.contains(fill.bounds))
        val selectedRow = model.fills.single { it.kind == IdeFillKind.Selection && geometry.tree!!.contains(it.bounds) }
        val selectedLabel = model.text.single { it.kind == IdeTextKind.TreeRow && it.value.trim() == "main.kt" }
        assertEquals(geometry.font.centeredCellTop(selectedRow.bounds) + geometry.font.glyphDrawOffsetY, selectedLabel.y)
        assertEquals(IdeMetrics.ROW - 1, selectedRow.bounds.height)
        val scrolled = IdeRenderer.extract(state, geometry, treeFirstRow = 1, selectedTreePath = path)
        val scrolledRow = scrolled.fills.single { it.kind == IdeFillKind.Selection && geometry.tree!!.contains(it.bounds) }
        assertEquals(selectedRow.bounds.top - IdeMetrics.ROW, scrolledRow.bounds.top)
        assertTrue(model.text.any { it.kind == IdeTextKind.Source && it.value == "val" && it.color == IdeColors.KEYWORD })
        val colors =
            IdeGitFileColors(
                ru.lazyhat.compukters.ide.git.GitStatus(
                    true,
                    changes =
                        listOf(
                            change,
                            ru.lazyhat.compukters.ide.git
                                .GitChange(ProjectPath.file("src/new.kt"), "added", "modified"),
                            ru.lazyhat.compukters.ide.git
                                .GitChange(ProjectPath.file("src/untracked.kt"), null, "untracked"),
                            ru.lazyhat.compukters.ide.git
                                .GitChange(ProjectPath.file("src/nested/conflict.kt"), "conflict", "modified"),
                        ),
                ),
            )
        assertEquals(IdeColors.GIT_ADDED, colors.color("src/new.kt"))
        assertEquals(IdeColors.GIT_UNTRACKED, colors.color("src/untracked.kt"))
        assertEquals(IdeColors.GIT_CONFLICT, colors.color("src"))
        assertEquals(IdeColors.TEXT, colors.color("src/clean.kt"))
    }

    @Test
    fun `left tool stripe anchors Git Log at bottom and history leaves source visible`() {
        val editor = semanticEditor("val value = 1") { _, _ -> IdeSemanticInteraction.None }
        val base = workspaceState(editor, IdeBuildState.Idle)
        val page = base.page as IdePageState.Workspace
        val history =
            (0 until 20).map {
                ru.lazyhat.compukters.ide.git
                    .GitCommit("commit$it", "Message $it", "Author", 0)
            }
        val state =
            base.copy(
                page =
                    IdePageState.Workspace(
                        page.value.copy(
                            bottom =
                                ru.lazyhat.compukters.ide.client.state.IdeBottomPanelView(
                                    ru.lazyhat.compukters.ide.client.state.IdeBottomTab.GitLog,
                                    2,
                                ),
                            git = page.value.git.copy(history = history),
                        ),
                    ),
            )
        val geometry = geometry()
        val model = IdeRenderer.extract(state, geometry)
        val log = model.hitTargets.single { it.tooltip == "Git Log" && geometry.toolStripe.contains(it.bounds) }
        assertTrue(log.selected)
        assertEquals(geometry.status.top - 2, log.bounds.bottom)
        assertTrue(model.hitTargets.filter { geometry.toolStripe.contains(it.bounds) }.all { it.bounds.bottom <= log.bounds.bottom })
        assertTrue(model.text.any { it.kind == IdeTextKind.Source && it.value.contains("value") })
        assertTrue(model.text.any { it.kind == IdeTextKind.Diagnostic && it.value.contains("Message 2") })
        assertTrue(
            model.text.filter { it.kind == IdeTextKind.Diagnostic }.all {
                it.clip == null ||
                    geometry.diagnostics!!.contains(it.clip!!)
            },
        )
        assertTrue(model.bottomScrollMaximum > 0)
        assertTrue(model.text.all { it.codeFont === IdeCodeFontProfile.DEFAULT })
        assertTrue(
            model.hitTargets.any {
                it.gitCommand ==
                    IdeCommand.BottomTab(ru.lazyhat.compukters.ide.client.state.IdeBottomTab.Problems)
            },
        )
    }

    @Test
    fun `Commit uses the left tool window with an independent source editor diff and settings`() {
        val initial = workspaceState(semanticEditor("hidden source") { _, _ -> IdeSemanticInteraction.None }, IdeBuildState.Idle)
        val page = initial.page as IdePageState.Workspace
        val git =
            ru.lazyhat.compukters.ide.client.state.IdeGitView(
                visible = true,
                result =
                    ru.lazyhat.compukters.ide.git.GitResult(
                        ru.lazyhat.compukters.ide.git.GitStatus(
                            true,
                            branch = "main",
                            branches = listOf("main", "feature"),
                            changes =
                                listOf(
                                    ru.lazyhat.compukters.ide.git
                                        .GitChange(ProjectPath.file("src/main.kt"), "modified", "modified"),
                                ),
                        ),
                        diff = "--- a/src/main.kt\n+++ b/src/main.kt\n-old\n+new",
                    ),
                checkedPaths = setOf(ProjectPath.file("src/main.kt")),
                previewPath = ProjectPath.file("src/main.kt"),
                draft =
                    ru.lazyhat.compukters.ide.client.git.IdeGitDraftView(
                        message =
                            ru.lazyhat.compukters.ide.client.git
                                .IdeGitFieldView("Change program", 14),
                        authorName =
                            ru.lazyhat.compukters.ide.client.git
                                .IdeGitFieldView("Player", 6),
                        authorEmail =
                            ru.lazyhat.compukters.ide.client.git
                                .IdeGitFieldView("player@example.invalid", 22),
                    ),
            )
        val state = initial.copy(page = IdePageState.Workspace(page.value.copy(git = git)))
        val model = IdeRenderer.extract(state, geometry())
        val checkboxTargets = model.hitTargets.filter { it.gitCommand is IdeCommand.GitCheck }
        assertEquals(2, checkboxTargets.size)
        checkboxTargets.forEach { target ->
            assertTrue(model.fills.any { it.kind == IdeFillKind.CheckboxBorder && target.bounds.contains(it.bounds) })
            assertTrue(model.fills.any { it.kind == IdeFillKind.CheckboxMark && target.bounds.contains(it.bounds) })
        }
        val unchecked =
            IdeRenderer.extract(
                initial.copy(page = IdePageState.Workspace(page.value.copy(git = git.copy(checkedPaths = emptySet())))),
                geometry(),
            )
        assertTrue(unchecked.fills.any { it.kind == IdeFillKind.CheckboxBorder })
        assertTrue(unchecked.fills.none { it.kind == IdeFillKind.CheckboxMark })
        assertTrue(
            model.text
                .filter { it.kind == IdeTextKind.Source }
                .joinToString("") { it.value }
                .contains("hidden source"),
        )
        assertTrue(
            model.hitTargets
                .filter { it.gitCommand is IdeCommand.GitCheck || it.gitCommand is IdeCommand.GitCommitDraft }
                .all { geometry().tree!!.contains(it.bounds) },
        )
        assertTrue(
            model.hitTargets.any {
                it.gitCommand ==
                    ru.lazyhat.compukters.ide.client.state.IdeCommand
                        .GitCheck(ProjectPath.file("src/main.kt"))
            },
        )
        assertTrue(model.hitTargets.any { it.gitCommand is ru.lazyhat.compukters.ide.client.state.IdeCommand.GitCommitDraft && it.enabled })
        val noAuthor =
            IdeRenderer.extract(
                state.copy(
                    page =
                        IdePageState.Workspace(
                            page.value.copy(
                                git =
                                    git.copy(
                                        draft =
                                            git.draft.copy(
                                                authorName =
                                                    ru.lazyhat.compukters.ide.client.git
                                                        .IdeGitFieldView(),
                                                authorEmail =
                                                    ru.lazyhat.compukters.ide.client.git
                                                        .IdeGitFieldView(),
                                            ),
                                    ),
                            ),
                        ),
                ),
                geometry(),
            )
        assertTrue(
            noAuthor.hitTargets.any {
                it.gitCommand is IdeCommand.GitCommitDraft && it.enabled &&
                    it.tooltip?.contains("author") == true
            },
        )

        assertFalse(
            model.hitTargets.any {
                it.gitOperation is ru.lazyhat.compukters.ide.git.GitOperation.Stage ||
                    it.gitOperation is ru.lazyhat.compukters.ide.git.GitOperation.Unstage
            },
        )
        val diff =
            IdeRenderer.extract(
                initial.copy(
                    page =
                        IdePageState.Workspace(
                            page.value.copy(git = git.copy(tab = ru.lazyhat.compukters.ide.client.state.IdeGitTab.Diff)),
                        ),
                ),
                geometry(),
            )
        assertTrue(diff.text.any { it.value == "+new" && it.color == IdeColors.STRING })
        assertTrue(diff.text.any { it.value == "-old" && it.color == IdeColors.ERROR })
        assertNotNull(diff.gitPreviewBounds)
        assertFalse(diff.text.any { it.value.contains("hidden source") })
        val settings =
            IdeRenderer.extract(
                initial.copy(
                    page =
                        IdePageState.Workspace(
                            page.value.copy(git = git.copy(menu = ru.lazyhat.compukters.ide.client.state.IdeGitMenu.Settings)),
                        ),
                ),
                geometry(),
            )
        val window = settings.panels.single { it.kind == IdePanelKind.Dialog }.bounds
        val authorFields =
            settings.hitTargets.filter {
                (it.gitCommand as? IdeCommand.GitFocusField)?.field in
                    setOf(
                        ru.lazyhat.compukters.ide.client.git.IdeGitField.AuthorName,
                        ru.lazyhat.compukters.ide.client.git.IdeGitField.AuthorEmail,
                    )
            }
        assertTrue(authorFields.isNotEmpty())
        assertTrue(authorFields.all { window.contains(it.bounds) && it.zIndex >= IdeDrawLayers.Z_TOOL_WINDOW })
        assertTrue(settings.hitTargets.none { it.enabled && it.gitCommand is IdeCommand.GitCommitDraft })
        val closeSettings = settings.hitTargets.single { it.tooltip == "Close settings" }
        val settingsState =
            initial.copy(
                page =
                    IdePageState.Workspace(
                        page.value.copy(
                            git = git.copy(menu = ru.lazyhat.compukters.ide.client.state.IdeGitMenu.Settings),
                        ),
                    ),
            )
        val hoveredSettings =
            IdeRenderer.extract(
                settingsState,
                geometry(),
                pointerX = closeSettings.bounds.left + 2,
                pointerY = closeSettings.bounds.top + 2,
            )
        assertEquals("Close settings", hoveredSettings.text.single { it.kind == IdeTextKind.Tooltip }.value)
        val tooltipLayer = hoveredSettings.panels.single { it.kind == IdePanelKind.Tooltip }.zIndex
        assertTrue(tooltipLayer > settings.text.maxOf { it.zIndex })
        assertTrue(tooltipLayer < IdeDrawLayers.Z_DIALOG_SCRIM)
        val backgroundSettings = settings.hitTargets.first { !it.enabled && it.tooltip == "Settings…" }
        val backgroundHover =
            IdeRenderer.extract(
                settingsState,
                geometry(),
                pointerX = backgroundSettings.bounds.left + 2,
                pointerY = backgroundSettings.bounds.top + 2,
            )
        assertTrue(backgroundHover.text.none { it.kind == IdeTextKind.Tooltip })
        val fieldBounds = authorFields.first().bounds
        var paintedBorder = 0
        val canvas =
            object : IdeCanvas {
                override fun fill(
                    bounds: IdeRect,
                    color: Int,
                ) {
                    if (bounds.containsPoint((fieldBounds.left + fieldBounds.right) / 2.0, fieldBounds.top.toDouble())) {
                        paintedBorder =
                            color
                    }
                }

                override fun text(draw: IdeTextDraw) = Unit

                override fun icon(draw: IdeIconDraw) = Unit

                override fun terminal(
                    state: ru.lazyhat.compukters.lang.runtime.vm.TerminalState,
                    geometry: ru.lazyhat.compukters.impl.terminal.TerminalGridGeometry,
                    nowMillis: Long,
                ) = Unit
            }
        IdeFramePainter.paint(
            IdeScreenFrame(
                ru.lazyhat.compukters.impl.ui.CompuktersUiViewport
                    .admitIde(1920, 1080, 2),
                geometry(),
                settings,
                ru.lazyhat.compukters.impl.ide.target.IdeTargetTerminalState.Closed,
                false,
                false,
            ),
            canvas,
            0,
        )
        assertEquals(IdeColors.CONTROL_BORDER, paintedBorder)
        for (kind in listOf(IdePromptKind.GitRemoteUrl, IdePromptKind.GitToken("lazyhat"))) {
            val nested =
                IdeRenderer.extract(
                    initial.copy(
                        page =
                            IdePageState.Workspace(
                                page.value.copy(
                                    git = git.copy(menu = ru.lazyhat.compukters.ide.client.state.IdeGitMenu.Settings),
                                ),
                            ),
                    ),
                    geometry(),
                    prompt = IdePromptState(kind, ""),
                )
            assertTrue(nested.panels.any { it.zIndex == IdeDrawLayers.Z_DIALOG })
            assertTrue(nested.hitTargets.filter { it.enabled }.all { it.focusGroup == IdeFocusGroup.Dialog })
            paintedBorder = 0
            IdeFramePainter.paint(
                IdeScreenFrame(
                    ru.lazyhat.compukters.impl.ui.CompuktersUiViewport
                        .admitIde(1920, 1080, 2),
                    geometry(),
                    nested,
                    ru.lazyhat.compukters.impl.ide.target.IdeTargetTerminalState.Closed,
                    false,
                    false,
                ),
                canvas,
                0,
            )
            // The author-field border crosses the child prompt and must be covered by its opaque surface.
            assertEquals(IdeColors.DIALOG, paintedBorder)
            assertTrue(settings.text.all { it.zIndex < IdeDrawLayers.Z_DIALOG_SCRIM })
        }
        val shortGeometry = IdeRenderGeometry.compute(600, 240, 180, 64, true, true, IdeCodeFontProfile.DEFAULT)
        val short = IdeRenderer.extract(state, shortGeometry)
        val reached =
            (0..(short.gitScrollMaximum ?: 0)).map { scroll ->
                IdeRenderer.extract(
                    initial.copy(page = IdePageState.Workspace(page.value.copy(git = git.copy(scroll = scroll)))),
                    shortGeometry,
                )
            }
        assertTrue(reached.any { frame -> frame.hitTargets.any { it.gitCommand is IdeCommand.GitCommitDraft && it.enabled } })
        assertTrue(reached.any { frame -> frame.gitFieldFocusScroll.containsKey(ru.lazyhat.compukters.ide.client.git.IdeGitField.Message) })
        assertTrue(
            reached
                .flatMap { it.hitTargets }
                .filter { it.gitCommand is IdeCommand.GitCommitDraft }
                .all { shortGeometry.tree!!.contains(it.bounds) },
        )
        val branchState =
            initial.copy(
                page =
                    IdePageState.Workspace(
                        page.value.copy(git = git.copy(menu = ru.lazyhat.compukters.ide.client.state.IdeGitMenu.Branches)),
                    ),
            )
        val branches = IdeRenderer.extract(branchState, geometry())
        assertTrue(
            branches.hitTargets.any {
                it.gitCommand ==
                    IdeCommand.Git(
                        ru.lazyhat.compukters.ide.git.GitOperation
                            .SwitchBranch("feature"),
                    ) &&
                    it.enabled
            },
        )
        assertFalse(
            branches.hitTargets.any {
                it.gitCommand is ru.lazyhat.compukters.ide.client.state.IdeCommand.GitCommitDraft &&
                    it.enabled
            },
        )
        val prompt = IdePromptState(IdePromptKind.GitToken("player"), "secret-token")
        val masked = IdeRenderer.extract(state, geometry(), prompt = prompt)
        assertFalse(masked.text.any { it.value.contains("secret-token") })
    }

    @Test
    fun `completion highlights exact name fragments and preserves unicode positions and result alignment`() {
        val source = "tf"
        val proposals =
            listOf(
                CompletionItem(
                    "takeIf { predicate: (T) -> Boolean }",
                    "takeIf",
                    CompletionKind.ExtensionFunction,
                    callablePresentation = CompletionCallablePresentation("T", "kotlin", "String?"),
                    matchedNameRanges = listOf(EditorRange(0, 1), EditorRange(5, 6)),
                ),
                CompletionItem(
                    "😀takeIf()",
                    "😀takeIf",
                    CompletionKind.Function,
                    callablePresentation = CompletionCallablePresentation(null, null, "Int"),
                    matchedNameRanges = listOf(EditorRange(2, 3), EditorRange(7, 8)),
                ),
            )
        val editor =
            semanticEditor(source, caretUtf16 = 2, completion = { identity, path ->
                IdeCompletionState.create(identity, path, 0, 0, EditorRange(0, 2), proposals.map { IdeCompletionEntry(it, null, null) })
            }) { _, _ -> IdeSemanticInteraction.None }
        for (geometry in listOf(geometry(), IdeRenderGeometry.compute(600, 420, 180, 120, true, true, IdeCodeFontProfile.DEFAULT))) {
            val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry)
            val matched = model.text.filter { it.kind == IdeTextKind.CompletionMatch }
            assertEquals(listOf("t", "f", "t", "f"), matched.map { it.value })
            assertTrue(matched.all { it.color == IdeColors.COMPLETION_MATCH })
            val cell = IdeCodeFontProfile.DEFAULT.cellWidth
            assertEquals(5 * cell, matched[1].x - matched[0].x)
            assertEquals(cell, matched[2].x - matched[0].x)
            val results = model.text.filter { it.kind == IdeTextKind.CompletionReturnType }
            assertEquals(1, results.map { requireNotNull(it.clip).right }.distinct().size)
            assertTrue(matched.all { it.x >= requireNotNull(it.clip).left && it.x < requireNotNull(it.clip).right })
        }
    }

    @Test
    fun `return type link opens its own card and back restores the original hover`() {
        val range = EditorRange(0, 7)
        val viewport = IdeHoverViewport()
        val editor =
            semanticEditor("release()") { identity, path ->
                val link =
                    ru.lazyhat.compukters.ide.analysis.HoverTypeLink(
                        "ArmResult",
                        "class ArmResult(error: ArmError?)",
                        "Action result.",
                        DeclarationLocation.Source(DeclarationOrigin.Project, path, range),
                        "fun release(old: ArmResult): ".length,
                    )
                IdeSemanticInteraction
                    .Hover(
                        IdeSemanticAnchor(identity, path, 0, 0, range),
                        EditorExpressionInfo(
                            path,
                            range,
                            "ArmResult",
                            "fun release(old: ArmResult): ArmResult",
                            null,
                            typeLinks =
                                listOf(
                                    link,
                                    link.copy(
                                        name = "ArmError",
                                        signature = "enum class ArmError",
                                        offset = link.signature.indexOf("ArmError"),
                                        owner = 0,
                                    ),
                                ),
                        ),
                    ).also(viewport::admit)
            }

        fun render(
            pointer: IdeRect? = null,
            control: Boolean = false,
        ) = IdeRenderer.extract(
            workspaceState(editor, IdeBuildState.Idle),
            geometry(),
            hoverDocumentation = viewport.documentation,
            pointerX = pointer?.left,
            pointerY = pointer?.top,
            hoverControlDown = control,
        )
        val method = render()
        val target = method.hoverActions.keys.single()
        assertEquals(method.text.last { it.value == "ArmResult" }.x, target.left)
        val underline = target.copy(top = target.bottom - 1)
        val plain = method.text.last { it.value == "ArmResult" }.color
        assertTrue(plain != IdeColors.ACCENT)
        assertFalse(method.fills.any { it.bounds == underline })
        val pointed = render(target)
        assertTrue(pointed.fills.any { it.bounds == underline })
        assertEquals(plain, pointed.text.last { it.value == "ArmResult" }.color)
        assertEquals(IdeColors.ACCENT, render(target, true).text.last { it.value == "ArmResult" }.color)
        assertNotNull(viewport.activate(HoverAction.Type(0), true))
        viewport.move(2)
        viewport.activate(HoverAction.Type(0), false)
        val type = render()
        assertTrue(HoverAction.Back in type.hoverActions.values)
        assertTrue(type.text.any { it.value == "Action result." })
        assertTrue(HoverAction.Type(1) in type.hoverActions.values)
        assertNotNull(viewport.activate(HoverAction.Type(1), true))
        viewport.activate(HoverAction.Type(1), false)
        assertTrue(render().text.any { it.value == "ArmError" })
        viewport.activate(HoverAction.Back, false)
        assertEquals(type.hoverActions, render().hoverActions)
        viewport.activate(HoverAction.Back, false)
        assertEquals(2, viewport.scroll)
        assertEquals(method.hoverActions, render().hoverActions)
        viewport.admit(null)
        assertEquals(null, viewport.activate(HoverAction.Type(0), true))
    }

    @Test
    fun `variable preview shares the Kotlin panel and suppresses unrelated line hints`() {
        val id = "minecraft:furnace"
        val range = EditorRange(4, 11)
        val g = geometry()

        fun render(
            resource: String?,
            source: String,
        ): IdeDrawModel {
            val editor =
                semanticEditor(source) { identity, path ->
                    IdeSemanticInteraction.Hover(
                        IdeSemanticAnchor(identity, path, 0, 4, range),
                        EditorExpressionInfo(path, range, "String", "val furnace: String", null, resourceId = resource),
                    )
                }
            return IdeRenderer.extract(
                workspaceState(editor, IdeBuildState.Idle),
                g,
                pointerX = g.editor.left + 10 * g.font.cellWidth,
                pointerY = g.editor.top + 2,
                blockLookup = { IdeBlock(it, it, { "Example" }, if (it == id) 3.5f else null, true) },
            )
        }
        val declaration = "val furnace = \"$id\""
        val preview = render(id, declaration)
        val bounds = requireNotNull(preview.hoverBounds)
        assertEquals(1, preview.panels.count { it.kind == IdePanelKind.Tooltip })
        assertTrue(preview.text.any { it.kind == IdeTextKind.Hover && it.value.contains("furnace") })
        assertTrue(preview.text.any { it.kind == IdeTextKind.Tooltip && it.value == id })
        assertTrue(bounds.contains(preview.icons.single { it.itemId == id && it.bounds.width == 32 }.bounds))
        val unrelated = render(null, declaration)
        assertFalse(unrelated.text.any { it.kind == IdeTextKind.Tooltip })
        val usage = render("minecraft:stick", "use(furnace)")
        assertTrue(usage.text.any { it.value == "Item" })
        assertTrue(usage.icons.any { it.itemId == "minecraft:stick" })
    }

    @Test
    fun `tag literals use a separate color and show bounded grid in the Kotlin hover`() {
        val id = "#minecraft:logs"
        val source = "\"$id\""
        val range = EditorRange(0, source.length)
        val editor =
            semanticEditor(source) { identity, path ->
                IdeSemanticInteraction.Hover(
                    IdeSemanticAnchor(identity, path, 0, 3, range),
                    EditorExpressionInfo(path, range, "String", null, null, resourceId = id),
                )
            }
        val items =
            (1..18).associate { n ->
                val item = "m:log$n"
                item to IdeBlock(item, item, { item }, null, false, setOf(id))
            }
        val catalog = IdeResourceIndex(emptyMap(), items)
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry(), blockLookup = catalog::lookup)
        val bounds = requireNotNull(model.hoverBounds)
        assertTrue(model.text.any { it.kind == IdeTextKind.Source && it.color == IdeColors.RESOURCE_TAG && id in it.value })
        assertTrue(model.text.any { it.value == "Items · 18" })
        val samples = model.icons.filter { it.bounds.width == 20 && it.itemId in items.keys }
        assertEquals(12, samples.size)
        assertTrue(samples.all { bounds.contains(it.bounds) })
        assertFalse(IdeColors.RESOURCE_TAG in setOf(IdeColors.BLOCK_ID, IdeColors.STRING, IdeColors.KEYWORD))
    }

    @Test
    fun `literal type and preview share one hover panel`() {
        val id = "compukters:drone"
        val source = "\"$id\""
        val range = EditorRange(0, source.length)
        val editor =
            semanticEditor(source) { identity, path ->
                IdeSemanticInteraction.Hover(
                    IdeSemanticAnchor(identity, path, 0, 3, range),
                    EditorExpressionInfo(path, range, "String", null, null, resourceId = id),
                )
            }
        val g = geometry()
        val model =
            IdeRenderer.extract(
                workspaceState(editor, IdeBuildState.Idle),
                g,
                pointerX = g.editor.left + 7 * g.font.cellWidth,
                pointerY = g.editor.top + 2,
                blockLookup = { IdeBlock(it, it, { "Drone" }, 2f, false) },
            )
        val bounds = requireNotNull(model.hoverBounds)
        assertEquals(1, model.panels.count { it.kind == IdePanelKind.Tooltip })
        assertEquals("Type  String", model.text.filter { it.kind == IdeTextKind.Hover }.joinToString("") { it.value })
        assertEquals(1, model.text.count { it.kind == IdeTextKind.Tooltip && it.value == id })
        assertTrue(bounds.contains(model.icons.single { it.itemId == id && it.bounds.width == 32 }.bounds))
    }

    @Test
    fun `inferred type hover fits its content without a fixed minimum width`() {
        val range = EditorRange(0, 1)
        val editor =
            semanticEditor("7") { identity, path ->
                IdeSemanticInteraction.Hover(
                    IdeSemanticAnchor(identity, path, 0, 0, range),
                    EditorExpressionInfo(path, range, "Int", null, null),
                )
            }
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        val spans = model.text.filter { it.kind == IdeTextKind.Hover }
        assertEquals("Type  Int", spans.joinToString("") { it.value })
        assertEquals(9 * geometry().font.cellWidth + 2 * IdeMetrics.TOOLTIP_X, requireNotNull(model.hoverBounds).width)
        assertEquals(IdeColors.TYPE, spans.last().color)
    }

    @Test
    fun `hover documentation wraps unicode paragraphs and bounds long content`() {
        val source = "val answer = sample"
        val range = EditorRange(4, 10)
        val documentation = "Readable KDoc 😀.\n\n@param value " + "Long explanation 😀 ".repeat(500)
        val editor =
            semanticEditor(source) { identity, path ->
                IdeSemanticInteraction.Hover(
                    IdeSemanticAnchor(identity, path, 0, 6, range),
                    EditorExpressionInfo(path, range, "Int", "val answer: Int", DeclarationOrigin.Project, documentation),
                )
            }
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        val lines = model.text.filter { it.kind == IdeTextKind.Hover }
        assertTrue(lines.any { it.value == "Readable KDoc 😀." })
        assertTrue(lines.any { it.value == "Parameters" })
        assertTrue(lines.any { it.value == "  value" })
        assertTrue(lines.last().value.endsWith("Scroll"))
        assertTrue(model.hoverScrollMaximum > 0)
        val scrolled = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry(), hoverScroll = model.hoverScrollMaximum)
        assertTrue(
            scrolled.text
                .filter { it.kind == IdeTextKind.Hover }
                .last()
                .value
                .contains("${model.hoverScrollMaximum + 1}–"),
        )
        assertTrue(lines.map { it.y }.distinct().size <= 20)
        assertTrue(
            lines.all {
                it.y - IdeCodeFontProfile.DEFAULT.glyphDrawOffsetY + IdeCodeFontProfile.DEFAULT.cellHeight <=
                    requireNotNull(it.clip).bottom - 4
            },
        )
        for (line in lines) {
            assertTrue(
                line.value
                    .codePoints()
                    .toArray()
                    .none { it in 0xD800..0xDFFF },
            )
            assertTrue(
                line.value.codePointCount(0, line.value.length) * IdeCodeFontProfile.DEFAULT.cellWidth <= requireNotNull(line.clip).width,
            )
        }
    }

    @Test
    fun `completion separates colored kind badges from context and right aligned return types`() {
        val source = "box.re"
        val proposals =
            listOf(
                CompletionItem(
                    "result()",
                    "result",
                    CompletionKind.MemberFunction,
                    callablePresentation = CompletionCallablePresentation(null, "sample", "Int"),
                ),
                CompletionItem(
                    "read()",
                    "read",
                    CompletionKind.Function,
                    callablePresentation = CompletionCallablePresentation(null, "sample", "String"),
                ),
                CompletionItem(
                    "reduce()",
                    "reduce",
                    CompletionKind.ExtensionFunction,
                    callablePresentation = CompletionCallablePresentation("T", "sample", "Int"),
                ),
                CompletionItem("value", "value", CompletionKind.Property),
                CompletionItem("Box", "Box", CompletionKind.Class),
                CompletionItem("Reader", "Reader", CompletionKind.Interface),
                CompletionItem("TextDisplay", "TextDisplay", CompletionKind.PeripheralProvider),
            )
        val editor = completionEditor(source, proposals, EditorRange(4, 6))
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        val badges = model.text.filter { it.kind == IdeTextKind.CompletionBadge }
        assertEquals(listOf("M", "F", "F", "V", "C", "I", "P"), badges.map { it.value })
        assertEquals(
            listOf(
                IdeColors.COMPLETION_CALLABLE,
                IdeColors.COMPLETION_CALLABLE,
                IdeColors.COMPLETION_CALLABLE,
                IdeColors.COMPLETION_VARIABLE,
                IdeColors.COMPLETION_CLASS,
                IdeColors.COMPLETION_INTERFACE,
                IdeColors.COMPLETION_PROVIDER,
            ),
            badges.map { it.color },
        )
        val rows = model.text.filter { it.kind == IdeTextKind.Completion }
        assertEquals("reduce() (for T) · in sample", rows[2].value)
        assertTrue(rows.none { "function" in it.value || "property" in it.value })
        val results = model.text.filter { it.kind == IdeTextKind.CompletionReturnType }
        assertEquals(listOf("Int", "String", "Int"), results.map { it.value })
        val popup = model.panels.single { it.kind == IdePanelKind.Dialog }.bounds
        for (result in results) {
            assertEquals(popup.right - 4, result.x + result.value.length * IdeCodeFontProfile.DEFAULT.cellWidth)
            assertTrue(rows.single { it.y == result.y }.clip!!.right < result.clip!!.left)
        }
        assertEquals(IdeColors.ACCENT, results.first().color)
        assertEquals(IdeColors.MUTED, results.last().color)
        assertTrue(badges.all { it.x < rows.first().x })
    }

    @Test
    fun `narrow completion popup keeps result column visible without overlapping long context`() {
        val editor =
            completionEditor(
                "box.re",
                listOf(
                    CompletionItem(
                        "reallyLongMethodName(value: SomeVeryLongType)",
                        "result",
                        CompletionKind.MemberFunction,
                        callablePresentation =
                            CompletionCallablePresentation(
                                null,
                                "very.long.package.name",
                                "AnotherExtremelyLongReturnType",
                            ),
                    ),
                ),
                EditorRange(4, 6),
            )
        val bounds = IdeRenderGeometry.compute(360, 280, 180, 64, true, true, IdeCodeFontProfile.DEFAULT)
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), bounds)
        val left = model.text.single { it.kind == IdeTextKind.Completion }
        val right = model.text.single { it.kind == IdeTextKind.CompletionReturnType }
        assertTrue(left.value.endsWith('…'))
        assertTrue(right.value.endsWith('…'))
        assertTrue(left.clip!!.right < right.clip!!.left)
        assertTrue(left.x + left.value.length * IdeCodeFontProfile.DEFAULT.cellWidth <= left.clip!!.right)
        assertEquals(right.clip!!.right, right.x + right.value.length * IdeCodeFontProfile.DEFAULT.cellWidth)
    }

    @Test
    fun `opening completion keeps the existing diagnostic underlines and gutter marker`() {
        val source = "unrelated; box.re"
        val editor = completionEditor(source, listOf(CompletionItem("read()", "read", CompletionKind.MemberFunction)), EditorRange(15, 17))
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val unrelated =
            IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Warning, "Other problem", path, EditorRange(0, 9)), source)
        val local =
            IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Error, "Unfinished reference", path, EditorRange(14, 17)), source)

        fun state(value: IdeEditorView.Text): IdeViewState {
            val base = workspaceState(value, IdeBuildState.Idle)
            val workspace = (base.page as IdePageState.Workspace).value
            return base.copy(page = IdePageState.Workspace(workspace.copy(diagnostics = IdeDiagnostics(listOf(unrelated, local)))))
        }
        val open = IdeRenderer.extract(state(editor), geometry())
        assertEquals(IdeColors.ERROR, open.fills.single { it.kind == IdeFillKind.DiagnosticMarker }.color)
        assertTrue(open.hitTargets.any { it.diagnostic == unrelated })
        assertTrue(open.hitTargets.any { it.diagnostic == local })
        val closed =
            IdeRenderer.extract(
                state(semanticEditor(source, caretUtf16 = source.length) { _, _ -> IdeSemanticInteraction.None }),
                geometry(),
            )
        val underlines = closed.fills.filter { it.kind == IdeFillKind.DiagnosticUnderline }
        assertTrue(underlines.any { it.color == IdeColors.ERROR })
        assertEquals(underlines, open.fills.filter { it.kind == IdeFillKind.DiagnosticUnderline })
        assertEquals(IdeColors.ERROR, closed.fills.single { it.kind == IdeFillKind.DiagnosticMarker }.color)
        assertEquals(
            open.text.filter { it.kind == IdeTextKind.Status && it.value != "Details" }.joinToString(" · ") { it.value },
            closed.text
                .filter {
                    it.kind ==
                        IdeTextKind.Status &&
                        it.value != "Details"
                }.joinToString(" · ") { it.value },
        )
    }

    private fun completionEditor(
        source: String,
        proposals: List<CompletionItem>,
        replacement: EditorRange,
    ): IdeEditorView.Text =
        semanticEditor(
            source,
            caretUtf16 = source.length,
            completion = { identity, path ->
                IdeCompletionState.create(identity, path, 0, 0, replacement, proposals.map { IdeCompletionEntry(it, null, null) })
            },
        ) { _, _ -> IdeSemanticInteraction.None }

    @Test
    fun `problem text cells align with selection and hit rows when selected item scrolls into view`() {
        val source = "fun main() = Unit"
        val editor = semanticEditor(source, caretUtf16 = 4) { _, _ -> IdeSemanticInteraction.None }
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val diagnostics =
            IdeDiagnostics(
                (0..29).map { index ->
                    IdeDiagnosticRow(
                        EditorDiagnostic(
                            EditorDiagnosticSeverity.Error,
                            "Problem $index",
                            if (index == 29) path else VirtualSourcePath.kotlin("src/a.kt"),
                            EditorRange(4, 8),
                        ),
                        source,
                    )
                },
            )
        val base = workspaceState(editor, IdeBuildState.Idle)
        val page = (base.page as IdePageState.Workspace).value
        val geometry = geometry()
        val model = IdeRenderer.extract(base.copy(page = IdePageState.Workspace(page.copy(diagnostics = diagnostics))), geometry)
        val targets =
            model.hitTargets.filter {
                it.action == IdeHitAction.DiagnosticChoice && geometry.diagnostics!!.contains(it.bounds)
            }
        assertTrue(targets.isNotEmpty())
        assertTrue(targets.size < diagnostics.rows.size)
        val labels = model.text.filter { it.kind == IdeTextKind.Diagnostic }
        assertEquals(targets.size, labels.size)
        targets.zip(labels).forEach { (target, label) ->
            assertEquals(target.bounds, label.clip)
            assertEquals(geometry.font.centeredCellTop(target.bounds) + geometry.font.glyphDrawOffsetY, label.y)
            val cellTop = label.y - geometry.font.glyphDrawOffsetY
            assertTrue(cellTop >= target.bounds.top && cellTop + geometry.font.cellHeight <= target.bounds.bottom)
        }
        assertEquals(diagnostics.rows.last(), targets.last().diagnostic)
        val selected =
            model.fills.single {
                it.kind == IdeFillKind.Selection && it.bounds.height == geometry.font.cellHeight &&
                    geometry.diagnostics!!.contains(it.bounds)
            }
        assertEquals(targets.last().bounds, selected.bounds)
    }

    @Test
    fun `named argument label uses its own color without changing the argument expression`() {
        val source = "pixel(position = point)"
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val tokens =
            listOf(
                ru.lazyhat.compukters.ide.analysis.SemanticToken(
                    path,
                    EditorRange(6, 14),
                    ru.lazyhat.compukters.ide.analysis.SemanticCategory.NamedArgument,
                ),
                ru.lazyhat.compukters.ide.analysis.SemanticToken(
                    path,
                    EditorRange(17, 22),
                    ru.lazyhat.compukters.ide.analysis.SemanticCategory.LocalVariable,
                ),
            )
        val editor = semanticEditor(source, semanticTokens = tokens) { _, _ -> IdeSemanticInteraction.None }
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        assertEquals(IdeColors.NAMED_ARGUMENT, model.sourceDraw("position").color)
        assertEquals(IdeColors.LOCAL_VARIABLE, model.sourceDraw("point").color)
        assertTrue(model.sourceDraw("position").color != model.sourceDraw("point").color)
    }

    @Test
    fun `multiline diagnostics render printable problem rows and preserve tooltip lines`() {
        val source = "fun main() = missing()"
        val editor = semanticEditor(source, caretUtf16 = 13) { _, _ -> IdeSemanticInteraction.None }
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val message = "No applicable candidates:\r\n\tfun pixel(position: Point, color: Int)\rDetails\u0000"
        val row = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Error, message, path, EditorRange(13, 20)), source)
        val base = workspaceState(editor, IdeBuildState.Idle)
        val workspace = (base.page as IdePageState.Workspace).value
        val state = base.copy(page = IdePageState.Workspace(workspace.copy(diagnostics = IdeDiagnostics(listOf(row)))))
        val bounds = geometry()
        val model = IdeRenderer.extract(state, bounds)
        val problem = model.text.single { it.kind == IdeTextKind.Diagnostic && it.value.contains("No applicable") }
        assertTrue(problem.value.none { it.isISOControl() }, problem.value)
        assertTrue(problem.value.contains("fun pixel(position: Point, color: Int)"))
        val target = model.hitTargets.first { it.diagnostic == row && bounds.editor.contains(it.bounds) }
        val hovered = IdeRenderer.extract(state, bounds, pointerX = target.bounds.left + 1, pointerY = target.bounds.top + 1)
        val lines = hovered.text.filter { it.kind == IdeTextKind.Tooltip }.map { it.value }
        assertTrue(lines.any { it == "No applicable candidates:" }, lines.toString())
        assertTrue(lines.any { it.startsWith("    fun pixel") }, lines.toString())
        assertTrue(lines.any { it == "Details" }, lines.toString())
        assertTrue(lines.all { line -> line.none { it.isISOControl() } }, lines.toString())
        assertEquals(message, row.diagnostic.message)
    }

    @Test
    fun `missing token has a visible hover target at the end of a line even on an empty line`() {
        for (source in listOf("", "val s = \"😀\"")) {
            val editor = semanticEditor(source) { _, _ -> IdeSemanticInteraction.None }
            val path = VirtualSourcePath.kotlin("src/main.kt")
            val point = EditorRange(source.length, source.length)
            val row = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Error, "Missing token", path, point), source)
            val state = workspaceState(editor, IdeBuildState.Idle)
            val workspace = (state.page as IdePageState.Workspace).value.copy(diagnostics = IdeDiagnostics(listOf(row)))
            val bounds = geometry()
            val model = IdeRenderer.extract(state.copy(page = IdePageState.Workspace(workspace)), bounds)
            val x = IdeSourceGeometry(editor, bounds).xAt(source, source.length)
            assertTrue(model.fills.any { it.kind == IdeFillKind.DiagnosticUnderline && it.bounds.left == x })
            assertTrue(model.hitTargets.any { it.diagnostic == row && it.bounds.left == x && it.bounds.width == bounds.font.cellWidth })
            assertTrue(model.fills.any { it.kind == IdeFillKind.DiagnosticMarker })
        }
    }

    @Test
    fun `diagnostic rows and gutter use exact locations without shifting code and expose counts`() {
        val source = "fun work() = 1\nfun second() = 2"
        val editor = semanticEditor(source) { _, _ -> IdeSemanticInteraction.None }
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val error = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Error, "Bad call", path, EditorRange(4, 8)), source)
        val warning = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Warning, "Warning", path, EditorRange(0, 3)), source)
        val stale = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Error, "Old", path, EditorRange(18, 24)))
        val state = workspaceState(editor, IdeBuildState.Idle)
        val workspace = (state.page as IdePageState.Workspace).value
        val diagnostics = IdeDiagnostics(listOf(error, warning, stale))
        val bounds = geometry()
        val baseline = IdeRenderer.extract(state, bounds)
        val model = IdeRenderer.extract(state.copy(page = IdePageState.Workspace(workspace.copy(diagnostics = diagnostics))), bounds)
        assertEquals(baseline.text.filter { it.kind == IdeTextKind.Source }, model.text.filter { it.kind == IdeTextKind.Source })
        val marker = model.fills.single { it.kind == IdeFillKind.DiagnosticMarker }
        assertEquals(IdeColors.ERROR, marker.color)
        assertEquals(bounds.editor.top, marker.bounds.top - 3)
        assertTrue(
            model.text
                .filter { it.kind == IdeTextKind.Status && it.value != "Details" }
                .joinToString(" · ") { it.value }
                .startsWith("2 errors · 1 warning"),
        )
        val targets = model.hitTargets.filter { it.action == IdeHitAction.DiagnosticChoice }
        val gutter = targets.single { it.enabled && it.bounds.top == bounds.editor.top }
        assertEquals(error, gutter.diagnostic)
        assertFalse(targets.single { it.diagnostic == stale }.enabled)
        val commands = mutableListOf<ru.lazyhat.compukters.ide.client.state.IdeCommand>()
        val adapter =
            IdeInputAdapter(
                commands::add,
                IdeClipboard { "" },
                ru.lazyhat.compukters.ide.client
                    .IdeClientLimits(),
            )
        assertTrue(
            adapter.pointerClicked(
                gutter.bounds.left + 1.0,
                gutter.bounds.top + 1.0,
                0,
                IdePointerContext(bounds, editor = editor, hitTargets = model.hitTargets),
            ),
        )
        assertEquals(
            listOf<ru.lazyhat.compukters.ide.client.state.IdeCommand>(
                ru.lazyhat.compukters.ide.client.state.IdeCommand
                    .OpenDiagnostic(error),
            ),
            commands,
        )
        val row = targets.first { it.enabled && bounds.diagnostics!!.contains(it.bounds) }
        adapter.pointerClicked(
            row.bounds.left + 1.0,
            row.bounds.top + 1.0,
            0,
            IdePointerContext(bounds, editor = editor, hitTargets = model.hitTargets),
        )
        assertEquals(
            ru.lazyhat.compukters.ide.client.state.IdeCommand
                .OpenDiagnostic(row.diagnostic!!),
            commands.last(),
        )
    }

    @Test
    fun `hidden zero count does not shift the clickable index of another method`() {
        val source = "fun unused() = 0; fun work() = 1"
        val counts =
            listOf(
                ru.lazyhat.compukters.ide.analysis
                    .MethodUsageCount(VirtualSourcePath.kotlin("src/main.kt"), EditorRange(4, 10), 0),
                ru.lazyhat.compukters.ide.analysis.MethodUsageCount(
                    VirtualSourcePath.kotlin("src/main.kt"),
                    EditorRange(
                        source.indexOf("work"),
                        source.indexOf("work") + 4,
                    ),
                    2,
                ),
            )
        val editor = semanticEditor(source, methodUsages = counts) { _, _ -> IdeSemanticInteraction.None }
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        assertEquals("2 usages", model.text.single { it.kind == IdeTextKind.MethodUsageCount }.value)
        assertEquals(1, model.hitTargets.single { it.action == IdeHitAction.MethodUsages }.choiceIndex)
    }

    @Test
    fun `zero usage counters draw neither a label nor a clickable target`() {
        val counts =
            listOf(
                ru.lazyhat.compukters.ide.analysis
                    .MethodUsageCount(VirtualSourcePath.kotlin("src/main.kt"), EditorRange(4, 8), 0),
            )
        val editor = semanticEditor("fun work() = 1", methodUsages = counts) { _, _ -> IdeSemanticInteraction.None }
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        assertTrue(model.text.none { it.kind == IdeTextKind.MethodUsageCount })
        assertTrue(model.hitTargets.none { it.action == IdeHitAction.MethodUsages })
    }

    @Test
    fun `method usage counter stays to the right of source without extra rows and opens exact method usages`() {
        val counts =
            listOf(
                ru.lazyhat.compukters.ide.analysis
                    .MethodUsageCount(VirtualSourcePath.kotlin("src/main.kt"), EditorRange(4, 8), 2),
            )
        val editor = semanticEditor("fun work() = 1", methodUsages = counts) { _, _ -> IdeSemanticInteraction.None }
        val bounds = geometry()
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), bounds)
        val label = model.text.single { it.kind == IdeTextKind.MethodUsageCount }
        val target = model.hitTargets.single { it.action == IdeHitAction.MethodUsages }
        assertEquals("2 usages", label.value)
        assertEquals(bounds.editor.top, target.bounds.top)
        assertEquals(IdeCodeFontProfile.DEFAULT.cellHeight, target.bounds.height)
        assertTrue(target.bounds.left >= bounds.editor.left + (4 + "fun work() = 1".length + 2) * IdeCodeFontProfile.DEFAULT.cellWidth)
        val commands = mutableListOf<ru.lazyhat.compukters.ide.client.state.IdeCommand>()
        val input =
            IdeInputAdapter(
                IdeCommandSink { commands += it },
                IdeClipboard { "" },
                ru.lazyhat.compukters.ide.client
                    .IdeClientLimits(),
            )
        assertTrue(
            input.pointerClicked(
                target.bounds.left + 1.0,
                target.bounds.top + 1.0,
                0,
                IdePointerContext(bounds, editor = editor, hitTargets = model.hitTargets),
            ),
        )
        assertEquals(
            listOf<ru.lazyhat.compukters.ide.client.state.IdeCommand>(
                ru.lazyhat.compukters.ide.client.state.IdeCommand
                    .FindUsagesAt(4),
            ),
            commands,
        )
    }

    @Test
    fun `usage rows expose clipped source context and clickable navigation in the lower panel`() {
        val editor = semanticEditor("val answer = answer") { _, _ -> IdeSemanticInteraction.None }
        val base = workspaceState(editor, IdeBuildState.Idle)
        val page = (base.page as IdePageState.Workspace).value
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val results =
            ru.lazyhat.compukters.ide.client.analysis.IdeUsages(
                identity,
                listOf(
                    ru.lazyhat.compukters.ide.client.analysis.IdeUsage(
                        ProjectPath.file("src/main.kt"),
                        EditorRange(13, 19),
                        0,
                        "val answer = answer",
                    ),
                ),
                1,
            )
        val bounds = geometry()
        val model = IdeRenderer.extract(base.copy(page = IdePageState.Workspace(page.copy(usages = results))), bounds)
        val usage = model.hitTargets.single { it.action == IdeHitAction.UsageChoice }
        assertEquals(0, usage.choiceIndex)
        assertTrue(usage.bounds.left >= bounds.diagnostics!!.left && usage.bounds.right <= bounds.diagnostics!!.right)
        assertTrue(usage.bounds.top >= bounds.diagnostics!!.top && usage.bounds.bottom <= bounds.diagnostics!!.bottom)
        val context = model.text.single { it.value.contains("src/main.kt:1") && it.value.contains("val answer = answer") }
        assertEquals(usage.bounds, context.clip)
        assertEquals(bounds.font.centeredCellTop(usage.bounds) + bounds.font.glyphDrawOffsetY, context.y)

        assertTrue(model.hitTargets.any { it.action == IdeHitAction.UsagesClose })
    }

    @Test
    fun `current line spans the editor and remains below occurrence marks`() {
        val editor = semanticEditor("val x = x", occurrences = listOf(EditorRange(8, 9))) { _, _ -> IdeSemanticInteraction.None }
        val bounds = geometry()
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), bounds, caretVisible = false)
        val line = model.fills.single { it.kind == IdeFillKind.CurrentLine }
        assertEquals(IdeColors.CURRENT_LINE, line.color)
        assertEquals(bounds.editor.left, line.bounds.left)
        assertEquals(bounds.editor.right - IDE_SCROLLBAR_SIZE, line.bounds.right)
        assertEquals(bounds.editor.top, line.bounds.top)
        assertTrue(line.zIndex < model.fills.single { it.kind == IdeFillKind.WordOccurrence }.zIndex)
        assertFalse(model.fills.any { it.kind == IdeFillKind.Caret })
    }

    @Test
    fun `word occurrences are subtle backgrounds below source text and search takes priority`() {
        val editor = semanticEditor("val x = x", occurrences = listOf(EditorRange(8, 9))) { _, _ -> IdeSemanticInteraction.None }
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        val highlight = model.fills.single { it.kind == IdeFillKind.WordOccurrence }
        assertEquals(IdeColors.WORD_OCCURRENCE, highlight.color)
        assertTrue(highlight.zIndex < model.text.first { it.kind == IdeTextKind.Source }.zIndex)
        assertTrue(highlight.bounds.left >= geometry().editor.left && highlight.bounds.right <= geometry().editor.right)
        val searching =
            semanticEditor(
                "val x = x",
                find = IdeFindView("missing", 7, null, emptyList(), -1, true),
                occurrences = listOf(EditorRange(8, 9)),
            ) { _, _ -> IdeSemanticInteraction.None }
        val searchModel = IdeRenderer.extract(workspaceState(searching, IdeBuildState.Idle), geometry())
        assertFalse(searchModel.fills.any { it.kind == IdeFillKind.WordOccurrence })
    }

    @Test
    fun `find bar renders a counter and clipped literal highlights without covering code`() {
        val search = IdeFindView("val", 3, null, listOf(EditorRange(0, 3), EditorRange(13, 16)), 0, true)
        val editor = semanticEditor("val one = 1; val two = 2", find = search) { _, _ -> IdeSemanticInteraction.None }
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT, findVisible = true)
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry)
        assertTrue(model.text.any { it.kind == IdeTextKind.Find && it.value == "1/2" })
        assertEquals(2, model.fills.count { it.kind == IdeFillKind.SearchMatch })
        assertTrue(
            model.fills.filter { it.kind == IdeFillKind.SearchMatch }.all {
                it.bounds.top >= geometry.editor.top &&
                    it.bounds.right <= geometry.editor.right
            },
        )
        assertTrue(model.hitTargets.any { it.action == IdeHitAction.FindClose && it.enabled })
        assertTrue(model.text.filter { it.kind == IdeTextKind.Source }.all { it.y >= geometry.findBar!!.bottom })
    }

    @Test
    fun `start page exposes bounded project rows and actions`() {
        val state =
            IdeViewState.startPage(
                listOf(
                    IdeProjectSummary("alpha", "Alpha"),
                    IdeProjectSummary("beta", "Beta"),
                ),
            )

        val model = IdeRenderer.extract(state, geometry())

        assertEquals(
            listOf("Alpha · IDE folder", "Beta · IDE folder"),
            model.text
                .filter {
                    it.kind == IdeTextKind.ProjectChoice &&
                        it.value.isNotBlank()
                }.map { it.value },
        )
        assertTrue(model.hitTargets.any { it.action == IdeHitAction.CreateProject && it.enabled })
        assertTrue(model.hitTargets.any { it.action == IdeHitAction.OpenExisting && it.enabled })
        val selection = model.panels.single { it.kind == IdePanelKind.ProjectSelection }.bounds
        val entryActions =
            model.hitTargets.filter {
                it.action in
                    setOf(IdeHitAction.CreateProject, IdeHitAction.OpenExisting, IdeHitAction.CloneProject, IdeHitAction.GitAuthenticate)
            }
        assertEquals(4, entryActions.size)
        assertTrue(entryActions.all { selection.contains(it.bounds) })
        assertTrue(model.panels.none { it.kind == IdePanelKind.Tree || it.kind == IdePanelKind.Diagnostics })
        val rows = model.hitTargets.filter { it.action == IdeHitAction.ProjectChoice }
        assertTrue(rows.all { selection.contains(it.bounds) && it.bounds.right < entryActions.first().bounds.left })
        assertTrue(model.text.none { it.kind == IdeTextKind.Toolbar })
        assertTrue(model.zOrdered())
    }

    @Test
    fun `project selection stays available with an empty catalog and at minimum supported size`() {
        val actions = setOf(IdeHitAction.CreateProject, IdeHitAction.OpenExisting, IdeHitAction.CloneProject, IdeHitAction.GitAuthenticate)
        for ((width, height) in listOf(960 to 540, 480 to 320, 260 to 184)) {
            val geometry = IdeRenderGeometry.compute(width, height, 180, 120, false, false, IdeCodeFontProfile.DEFAULT)
            for (projects in listOf(emptyList(), listOf(IdeProjectSummary("alpha", "Alpha")))) {
                val model = IdeRenderer.extract(IdeViewState.startPage(projects), geometry)
                val selection = model.panels.single { it.kind == IdePanelKind.ProjectSelection }.bounds
                assertTrue(geometry.content.contains(selection))
                val controls = model.hitTargets.filter { it.action in actions || it.choiceIndex != null }
                assertEquals(4, controls.count { it.action in actions && it.enabled })
                assertEquals(projects.size, controls.count { it.action == IdeHitAction.ProjectChoice })
                assertTrue(controls.all { selection.contains(it.bounds) })
                for ((index, control) in controls.withIndex()) {
                    assertTrue(
                        controls.drop(index + 1).none {
                            control.bounds.left < it.bounds.right && control.bounds.right > it.bounds.left &&
                                control.bounds.top < it.bounds.bottom && control.bounds.bottom > it.bounds.top
                        },
                    )
                }
            }
        }
    }

    @Test
    fun `start page exposes one stable icon terminal tool action`() {
        val local = IdeViewState.startPage(emptyList())
        val capable = IdeViewState.startPage(emptyList()).copy(target = IdeTargetState.Attached(target(terminal = true)))
        val unsupported = IdeViewState.startPage(emptyList()).copy(target = IdeTargetState.Attached(target(terminal = false)))

        val localModel = IdeRenderer.extract(local, geometry())
        val localTerminal = localModel.hitTargets.single { it.action == IdeHitAction.Terminal }
        assertFalse(localTerminal.enabled)
        assertEquals("No target attached", localTerminal.tooltip)

        val capableModel = IdeRenderer.extract(capable, geometry(), terminalVisible = true)
        val terminal = capableModel.hitTargets.single { it.action == IdeHitAction.Terminal }
        assertTrue(terminal.enabled)
        assertTrue(terminal.selected)
        assertEquals(IdeRect(0, 94, 20, 116), terminal.bounds)
        assertEquals(geometry().toolStripe, capableModel.panels.single { it.kind == IdePanelKind.ToolStripe }.bounds)
        assertTrue(capableModel.text.none { it.kind == IdeTextKind.Toolbar && it.value == "Terminal" })
        assertTrue(capableModel.text.none { it.kind == IdeTextKind.ToolStripe })
        assertTrue(capableModel.fills.any { terminal.bounds.contains(it.bounds) && it.color == IdeColors.TEXT })

        val unsupportedModel = IdeRenderer.extract(unsupported, geometry())
        val unsupportedTerminal = unsupportedModel.hitTargets.single { it.action == IdeHitAction.Terminal }
        assertFalse(unsupportedTerminal.enabled)
        assertEquals("Target terminal is unavailable", unsupportedTerminal.tooltip)
    }

    @Test
    fun `workspace project control opens bounded project menu`() {
        val projects =
            listOf(
                IdeProjectSummary("demo", "Demo"),
                IdeProjectSummary("second", "Second"),
            )
        val model =
            IdeRenderer.extract(
                workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, projects = projects),
                geometry(),
                projectSwitcherOpen = true,
            )

        assertTrue(model.hitTargets.single { it.action == IdeHitAction.ProjectSwitcher }.selected)
        val choices = model.hitTargets.filter { it.action == IdeHitAction.ProjectChoice }
        assertEquals(listOf(0, 1), choices.map { it.choiceIndex })
        assertTrue(choices.single { it.choiceIndex == 0 }.selected)
        assertEquals(
            listOf("Demo · IDE folder", "Second · IDE folder"),
            model.text
                .filter {
                    it.kind == IdeTextKind.ProjectChoice &&
                        it.value.isNotBlank()
                }.map { it.value },
        )
        assertTrue(model.hitTargets.any { it.action == IdeHitAction.CreateProject && it.zIndex > choices.first().zIndex - 1 })
        assertTrue(
            model.panels
                .single { it.kind == IdePanelKind.ProjectSwitcher }
                .bounds.bottom <= geometry().status.top,
        )
    }

    @Test
    fun `workspace clips rows and gives semantic spans precedence over lexical spans`() {
        val source = "fun main()\r\nval value = 1\r\nprintln(value)"
        val secondStart = source.indexOf("val value")
        val valueStart = source.indexOf("value")
        val document = EditorDocument(source)
        document.setCaret(valueStart + "value".length)
        val lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() }
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val path = ProjectPath.file("src/main.kt")
        val virtualPath = VirtualSourcePath.kotlin(path.value)
        val presentation =
            IdeAnalysisPresentation.of(
                diagnostics =
                    listOf(
                        EditorDiagnostic(
                            EditorDiagnosticSeverity.Warning,
                            "Example warning",
                            virtualPath,
                            EditorRange(valueStart, valueStart + 5),
                        ),
                    ),
                semanticTokens =
                    listOf(SemanticToken(virtualPath, EditorRange(valueStart, valueStart + 5), SemanticCategory.LocalVariable)),
            )
        val editor =
            IdeEditorView.Text(
                path = path,
                visibleLines = listOf("val value = 1", "println(value)"),
                visibleLineStartsUtf16 = listOf(secondStart, source.indexOf("println")),
                firstVisibleLine = 1,
                firstVisibleColumn = 0,
                totalLines = 3,
                caretUtf16 = document.caretOffset,
                selectionStartUtf16 = valueStart,
                selectionEndUtf16 = valueStart + 5,
                contentRevision = 1,
                persistedContentRevision = 0,
                dirty = true,
                conflict = false,
                lexical = lexical,
                analysis = IdeAnalysisState.Active(identity, virtualPath, 1, presentation, null),
            )
        val geometry = geometry(IdeCodeFontProfile.DEFAULT)
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry)

        assertEquals(listOf("2", "3"), model.text.filter { it.kind == IdeTextKind.LineNumber }.map { it.value.trim() })
        val value = model.text.single { it.sourceRange == EditorRange(valueStart, valueStart + 5) }
        assertEquals(IdeTextStyle.Semantic(SemanticCategory.LocalVariable), value.style)
        val keyword = model.text.single { it.sourceRange == EditorRange(secondStart, secondStart + 3) }
        assertEquals(IdeTextStyle.Lexical(KotlinLexicalKind.Keyword), keyword.style)
        val selection = model.fills.single { it.kind == IdeFillKind.Selection && geometry.editor.contains(it.bounds) }
        assertEquals(geometry.editor.top, selection.bounds.top)
        assertEquals(geometry.editor.top + IdeCodeFontProfile.DEFAULT.cellHeight, selection.bounds.bottom)
        val caret = model.fills.single { it.kind == IdeFillKind.Caret }
        assertEquals(geometry.editor.top, caret.bounds.top)
        assertEquals(geometry.editor.top + IdeCodeFontProfile.DEFAULT.cellHeight, caret.bounds.bottom)
        assertEquals(
            listOf("src/main.kt  Example warning [outdated]"),
            model.text.filter { it.kind == IdeTextKind.Diagnostic }.map { it.value },
        )
        assertTrue(model.scissors.any { it.kind == IdeScissorKind.Editor })
        assertTrue(model.text.filter { it.kind == IdeTextKind.TreeRow }.any { "main.kt" in it.value })
    }

    @Test
    fun `expression metadata does not override lexical code colors`() {
        val source = "var values = intArrayOf(7, 11)"
        val variableStart = source.indexOf("values")
        val initializerStart = source.indexOf("intArrayOf")
        val initializerEnd = source.length
        val functionEnd = initializerStart + "intArrayOf".length
        val document = EditorDocument(source)
        val lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() }
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val path = ProjectPath.file("src/main.kt")
        val virtualPath = VirtualSourcePath.kotlin(path.value)
        val presentation =
            IdeAnalysisPresentation.of(
                diagnostics = emptyList(),
                semanticTokens =
                    listOf(
                        SemanticToken(
                            virtualPath,
                            EditorRange(variableStart, variableStart + "values".length),
                            SemanticCategory.LocalVariable,
                            isMutable = true,
                        ),
                        SemanticToken(virtualPath, EditorRange(initializerStart, initializerEnd), SemanticCategory.InferredExpression),
                        SemanticToken(virtualPath, EditorRange(initializerStart, functionEnd), SemanticCategory.Function),
                    ),
            )
        val editor =
            IdeEditorView.Text(
                path = path,
                visibleLines = listOf(source),
                visibleLineStartsUtf16 = listOf(0),
                firstVisibleLine = 0,
                firstVisibleColumn = 0,
                totalLines = 1,
                caretUtf16 = 0,
                selectionStartUtf16 = null,
                selectionEndUtf16 = null,
                contentRevision = 1,
                persistedContentRevision = 1,
                dirty = false,
                conflict = false,
                lexical = lexical,
                analysis = IdeAnalysisState.Active(identity, virtualPath, 1, presentation, null),
            )

        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry(IdeCodeFontProfile.DEFAULT))

        assertEquals(IdeTextStyle.Semantic(SemanticCategory.Function), model.sourceStyle("intArrayOf"))
        assertEquals(IdeTextStyle.Lexical(KotlinLexicalKind.Operator), model.sourceStyle("("))
        assertEquals(IdeTextStyle.Lexical(KotlinLexicalKind.Number), model.sourceStyle("7"))
        assertEquals(IdeTextStyle.Lexical(KotlinLexicalKind.Operator), model.sourceStyle(")"))
        assertEquals(IdeColors.MUTABLE_UNDERLINE, model.fills.single { it.kind == IdeFillKind.MutableUnderline }.color)
    }

    @Test
    fun `source rendering uses Islands Dark syntax colors`() {
        val source = "val answer: Int = 7; println(\"value: \${answer}\\n\") // note"
        val editor = semanticEditor(source) { _, _ -> IdeSemanticInteraction.None }

        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry(IdeCodeFontProfile.DEFAULT))

        assertEquals(0xFF1B1D22.toInt(), model.panels.single { it.kind == IdePanelKind.Editor }.color)
        assertEquals(0xFF748198.toInt(), model.text.single { it.kind == IdeTextKind.LineNumber }.color)
        assertEquals(0xFFF09465.toInt(), model.sourceDraw("val").color)
        assertEquals(0xFFC6CFF2.toInt(), model.sourceDraw("Int").color)
        assertEquals(0xFF51C1BD.toInt(), model.sourceDraw("7").color)
        assertEquals(0xFF95BE79.toInt(), model.sourceDraw("\"value: ").color)
        assertEquals(0xFFF09465.toInt(), model.sourceDraw("\${").color)
        assertEquals(0xFFF09465.toInt(), model.sourceDraw("}").color)
        assertEquals(0xFFF09465.toInt(), model.sourceDraw("\\n").color)
        assertEquals(0xFF8490A3.toInt(), model.sourceDraw("// note").color)
    }

    @Test
    fun `attached source uses its virtual path for semantic styles and links without a project path`() {
        val module = AnalysisModuleIdentity("stdlib:core", Hash256.zero())
        val range = EditorRange(0, 5)
        val token =
            ru.lazyhat.compukters.ide.analysis.SemanticToken(
                VirtualSourcePath.kotlin("src/main.kt"),
                range,
                SemanticCategory.Function,
            )
        val editor =
            semanticEditor("count", attached = module, semanticTokens = listOf(token)) { identity, path ->
                IdeSemanticInteraction.Link(
                    IdeSemanticAnchor(identity, path, 0, 1, range),
                    listOf(DeclarationLocation.Source(DeclarationOrigin.Platform(module), path, range)),
                )
            }
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        assertEquals(null, editor.path)
        assertTrue(model.text.any { it.kind == IdeTextKind.Status && "Read-only" in it.value })
        assertTrue(model.text.any { it.kind == IdeTextKind.Header && "stdlib:core" in it.value })
        assertEquals(IdeTextStyle.Semantic(SemanticCategory.Function), model.sourceStyle("count"))
        assertEquals(IdeColors.HYPERLINK, model.sourceDraw("count").color)
        assertTrue(model.fills.any { it.kind == IdeFillKind.HyperlinkUnderline })
    }

    @Test
    fun `confirmed declaration link has exact hyperlink draw and clipped underline`() {
        val source = "val answer = sample"
        val range = EditorRange(4, 10)
        val editor =
            semanticEditor(source) { identity, path ->
                IdeSemanticInteraction.Link(
                    IdeSemanticAnchor(identity, path, 0, 6, range),
                    listOf(DeclarationLocation.Source(DeclarationOrigin.Project, path, range)),
                )
            }

        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        val linked = model.text.single { it.sourceRange == range }

        assertEquals(IdeColors.HYPERLINK, linked.color)
        assertTrue(
            model.fills.any {
                it.kind == IdeFillKind.HyperlinkUnderline &&
                    it.bounds.left == linked.x &&
                    it.bounds.right <= geometry().editor.right
            },
        )
    }

    @Test
    fun `hover popup contains signature type and bundle origin below modal dialogs`() {
        val source = "val answer = sample"
        val range = EditorRange(4, 10)
        val bundle = AnalysisModuleIdentity("std.core", Hash256.of(ByteArray(32) { 4 }))
        val editor =
            semanticEditor(source) { identity, path ->
                IdeSemanticInteraction.Hover(
                    IdeSemanticAnchor(identity, path, 0, 6, range),
                    EditorExpressionInfo(path, range, "kotlin.Int", "val answer: kotlin.Int", DeclarationOrigin.Platform(bundle)),
                )
            }
        val state =
            workspaceState(editor, IdeBuildState.Idle).copy(
                dialog = IdeDialogState.Confirmation("Delete", "Permanent", 7),
            )

        val model = IdeRenderer.extract(state, geometry())
        val hover = model.text.filter { it.kind == IdeTextKind.Hover }

        assertEquals("val answer: kotlin.Int", hover.filter { it.y == hover.first().y }.joinToString("") { it.value })
        assertTrue(hover.any { it.value == "val" && it.color == IdeColors.KEYWORD })
        assertTrue(hover.any { it.value == "Int" && it.color == IdeColors.TYPE })
        assertTrue(hover.any { "std.core" in it.value })
        assertTrue(hover.all { it.codeFont === IdeCodeFontProfile.DEFAULT })
        assertTrue(hover.none { it.value.startsWith("Type:") })
        assertEquals(hover.maxOf { it.y }, hover.single { "std.core" in it.value }.y)
        assertEquals(24, hover.last().y - hover.first().y)
        val hoverBounds = requireNotNull(hover.first().clip)
        val popupPanel = model.panels.single { it.bounds == hoverBounds }
        assertEquals(IdeColors.DIALOG, popupPanel.color)
        assertTrue(
            model.fills.any {
                it.kind == IdeFillKind.Border && it.bounds.top in (hover.first().y + 1) until hover.last().y &&
                    it.bounds.left == hover.first().x
            },
        )
        assertTrue(
            model.fills.any { it.kind == IdeFillKind.Shadow && it.zIndex < popupPanel.zIndex && it.bounds.bottom > hoverBounds.bottom },
        )
        assertEquals(3 * IdeCodeFontProfile.DEFAULT.cellHeight + 2 * IdeMetrics.TOOLTIP_Y, hoverBounds.height)
        assertEquals(hoverBounds.top + IdeMetrics.TOOLTIP_Y + IdeCodeFontProfile.DEFAULT.glyphDrawOffsetY, hover.first().y)
        assertTrue(hover.maxOf { it.zIndex } < model.text.filter { it.kind == IdeTextKind.Dialog }.minOf { it.zIndex })
        assertTrue(
            hover.all {
                requireNotNull(it.clip).let { clip ->
                    clip.left >= geometry().editor.left &&
                        clip.right <= geometry().editor.right
                }
            },
        )
    }

    @Test
    fun `declaration chooser renders bounded selected rows with mouse hit metadata`() {
        val source = "val answer = sample"
        val range = EditorRange(4, 10)
        val editor =
            semanticEditor(source) { identity, path ->
                IdeSemanticInteraction.Chooser(
                    IdeSemanticAnchor(identity, path, 0, 6, range),
                    (0 until 12).map { index ->
                        IdeDeclarationTarget.Project(ProjectPath.file("src/Target$index.kt"), EditorRange(0, 3))
                    },
                    selectedIndex = 10,
                    maximumTargets = 64,
                )
            }

        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        val rows = model.text.filter { it.kind == IdeTextKind.DeclarationChoice }

        assertEquals(8, rows.size)
        assertEquals(IdeColors.ACCENT, rows.last().color)
        assertEquals((3..10).toList(), model.hitTargets.filter { it.action == IdeHitAction.DeclarationChoice }.map { it.choiceIndex })
        assertTrue(model.scissors.any { it.kind == IdeScissorKind.SemanticPopup })
    }

    @Test
    fun `editor rows are clipped to derived font geometry`() {
        val source = (1..40).joinToString("\n") { "line$it" }
        val document = EditorDocument(source)
        val lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() }
        val path = ProjectPath.file("src/main.kt")
        val editor =
            IdeEditorView.Text(
                path = path,
                visibleLines = (0 until document.lineCount).map(document::materializeLine),
                visibleLineStartsUtf16 = (0 until document.lineCount).map(document::lineStartOffset),
                firstVisibleLine = 0,
                firstVisibleColumn = 0,
                totalLines = document.lineCount,
                caretUtf16 = 0,
                selectionStartUtf16 = null,
                selectionEndUtf16 = null,
                contentRevision = 0,
                persistedContentRevision = 0,
                dirty = false,
                conflict = false,
                lexical = lexical,
                analysis = IdeAnalysisState.Idle,
            )
        val geometry = geometry()

        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry)

        val lineNumbers = model.text.filter { it.kind == IdeTextKind.LineNumber }
        assertEquals(geometry.codeRows, lineNumbers.size)
        assertEquals(geometry.codeRows.toString(), lineNumbers.last().value.trim())
    }

    @Test
    fun `toolbar reports artifact and leaves target actions visibly disabled`() {
        val editor = IdeEditorView.Binary(ProjectPath.file("image.bin"), 4_096)
        val build = IdeBuildState.Succeeded(Hash256.zero(), IdeBuiltArtifact.of(Hash256.zero(), ByteArray(321)), "demo", true, 42)

        val model = IdeRenderer.extract(workspaceState(editor, build), geometry(IdeCodeFontProfile.DEFAULT))

        assertTrue(model.text.any { it.kind == IdeTextKind.Binary && "4096" in it.value })
        assertTrue(model.text.any { it.kind == IdeTextKind.Status && "321 B" in it.value && "cache" in it.value })
        listOf(IdeHitAction.Verify, IdeHitAction.Deploy, IdeHitAction.Run).forEach { action ->
            val target = model.hitTargets.single { it.action == action }
            assertFalse(target.enabled)
            assertEquals("No target attached", target.tooltip)
        }
    }

    @Test
    fun `scale labels stay complete and the open switcher covers the header tooltip`() {
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle)
        val geometry = geometry()
        val model = IdeRenderer.extract(state, geometry)
        val auto = model.hitTargets.single { it.action == IdeHitAction.ScaleAuto }
        val text = model.text.single { it.clip == auto.bounds }
        assertEquals("Auto", text.value)
        assertTrue(text.x + text.value.length * geometry.font.cellWidth <= auto.bounds.right)
        val project = model.hitTargets.single { it.action == IdeHitAction.ProjectSwitcher }
        val menu =
            IdeRenderer.extract(
                state,
                geometry,
                projectSwitcherOpen = true,
                pointerX = project.bounds.left + 5,
                pointerY = project.bounds.top + 5,
            )
        assertTrue(menu.panels.any { it.kind == IdePanelKind.ProjectSwitcher })
        assertTrue(menu.panels.none { it.kind == IdePanelKind.Tooltip })
    }

    @Test
    fun `project switcher controls paint above popup background and below their labels`() {
        val model = IdeRenderer.extract(workspaceState(IdeEditorView.Empty, IdeBuildState.Idle), geometry(), projectSwitcherOpen = true)
        val popup = model.panels.single { it.kind == IdePanelKind.ProjectSwitcher }
        val controls = model.hitTargets.filter { it.focusGroup == IdeFocusGroup.ProjectSwitcher }
        assertTrue(controls.isNotEmpty())
        for (target in controls) {
            val panel = model.panels.single { it.kind == IdePanelKind.Control && it.bounds == target.bounds }
            assertTrue(panel.zIndex > popup.zIndex)
            assertTrue(panel.zIndex < IdeDrawLayers.Z_PROJECT_SWITCHER_TEXT)
            assertEquals(IdeMetrics.BUTTON_RADIUS, panel.radius)
            val role =
                when {
                    target.action == IdeHitAction.CreateProject -> IdeControlStyle.Primary
                    target.choiceIndex == null -> IdeControlStyle.Neutral
                    else -> IdeControlStyle.Ghost
                }
            assertEquals(if (target.selected) IdeColors.SELECTION else role.idle, panel.color)
            assertEquals(if (target.enabled) role.hover else null, panel.hoverColor)
        }
    }

    @Test
    fun `dialog header and status labels stay centered inside shared controls`() {
        val geometry = geometry()
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle)
        val plain = IdeRenderer.extract(state, geometry)
        val modal = IdeRenderer.extract(state.copy(dialog = IdeDialogState.LockUpdate("demo")), geometry)
        for ((model, action, labelKind) in listOf(
            Triple(plain, IdeHitAction.ProjectSwitcher, IdeTextKind.Header),
            Triple(plain, IdeHitAction.StatusDetails, IdeTextKind.Status),
            Triple(modal, IdeHitAction.Confirm, IdeTextKind.Dialog),
            Triple(modal, IdeHitAction.Dismiss, IdeTextKind.Dialog),
        )) {
            val target = model.hitTargets.single { it.action == action }
            val bounds = target.bounds
            val label =
                model.text.single {
                    it.kind == labelKind && it.x in bounds.left until bounds.right &&
                        it.y in bounds.top until bounds.bottom
                }
            val cellTop = label.y - geometry.font.glyphDrawOffsetY
            assertTrue(cellTop >= bounds.top && cellTop + geometry.font.cellHeight <= bounds.bottom)
            assertTrue(kotlin.math.abs((cellTop - bounds.top) - (bounds.bottom - cellTop - geometry.font.cellHeight)) <= 1)
            val panel = model.panels.single { it.kind == IdePanelKind.Control && it.bounds == bounds }
            val color =
                when (action) {
                    IdeHitAction.Confirm -> IdeColors.PRIMARY
                    IdeHitAction.Dismiss -> IdeColors.CONTROL
                    else -> IdeColors.CLEAR
                }
            assertEquals(color, panel.color)
            assertEquals(IdeMetrics.BUTTON_RADIUS, panel.radius)
        }
        val statusLabels = plain.text.filter { it.kind == IdeTextKind.Status && it.value != "Details" }
        assertTrue(statusLabels.isNotEmpty())
        assertTrue(statusLabels.all { it.y - geometry.font.glyphDrawOffsetY + geometry.font.cellHeight <= geometry.status.bottom })
    }

    @Test
    fun `toolbar centers labels and keeps enabled run green with a distinct hover state`() {
        val geometry = geometry()
        val model =
            IdeRenderer.extract(
                workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, target = IdeTargetState.Attached(target())),
                geometry,
            )
        val run = model.hitTargets.single { it.action == IdeHitAction.Run }
        assertTrue(run.enabled)
        assertEquals(IdeColors.RUN, model.panels.single { it.kind == IdePanelKind.Control && it.bounds == run.bounds }.color)
        for (label in model.text.filter { it.kind == IdeTextKind.Toolbar }) {
            val bounds =
                model.hitTargets
                    .single {
                        it.action ==
                            when (label.value) {
                                "Sync" -> IdeHitAction.SyncProject
                                "Build" -> IdeHitAction.Build
                                "Run" -> IdeHitAction.Run
                                else -> IdeHitAction.QuickOpen
                            }
                    }.bounds
            assertEquals(bounds.top + (bounds.height - geometry.font.cellHeight) / 2 + geometry.font.glyphDrawOffsetY, label.y)
        }
        val hovered =
            IdeRenderer.extract(
                workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, target = IdeTargetState.Attached(target())),
                geometry,
                pointerX = run.bounds.left + 4,
                pointerY = run.bounds.top + 4,
            )
        assertEquals(run.bounds, hovered.hitTargets.single { it.action == IdeHitAction.Run }.bounds)
        assertEquals(IdeColors.RUN_HOVER, hovered.panels.single { it.kind == IdePanelKind.Control && it.bounds == run.bounds }.color)
    }

    @Test
    fun `manifest changes highlight sync without disabling build`() {
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle)
        val page = state.page as IdePageState.Workspace
        val hint = "Sync Project · compukter.toml changed"
        val workspace = page.value.copy(syncHint = hint)
        val model = IdeRenderer.extract(state.copy(page = IdePageState.Workspace(workspace)), geometry())
        val sync = model.hitTargets.single { it.action == IdeHitAction.SyncProject }
        assertTrue(sync.enabled && sync.selected)
        assertEquals(hint, sync.tooltip)
        assertTrue(model.hitTargets.single { it.action == IdeHitAction.Build }.enabled)
        assertTrue(IdeStatusBar.messages(workspace, state.target, state.tooling, state.busy).contains(hint))
    }

    @Test
    fun `workspace toolbar uses fixed icons in bounded action groups`() {
        val model = IdeRenderer.extract(workspaceState(IdeEditorView.Empty, IdeBuildState.Idle), geometry())

        assertEquals(
            listOf(
                IdeIconKind.Format,
                IdeIconKind.Resolve,
                IdeIconKind.Build,
                IdeIconKind.Verify,
                IdeIconKind.Deploy,
                IdeIconKind.Run,
            ),
            model.icons.map { it.kind },
        )
        assertTrue(model.icons.all { icon -> geometry().toolbar.contains(icon.bounds) })
        assertTrue(
            model.text
                .filter { it.kind == IdeTextKind.Toolbar }
                .map { it.value }
                .containsAll(listOf("Build", "Run", "Open file…")),
        )
        assertTrue(geometry().toolbar.contains(model.hitTargets.single { it.action == IdeHitAction.QuickOpen }.bounds))
        assertTrue(model.hitTargets.filter { it.action in WORKSPACE_ACTIONS }.all { it.tooltip != null })
        listOf(500 to 240, 300 to 200).forEach { (width, height) ->
            val constrained = IdeRenderGeometry.compute(width, height, 96, 64, true, true, IdeCodeFontProfile.DEFAULT)
            val constrainedModel = IdeRenderer.extract(workspaceState(IdeEditorView.Empty, IdeBuildState.Idle), constrained)
            assertTrue(constrained.supported)
            val sync = constrainedModel.hitTargets.single { it.action == IdeHitAction.SyncProject }
            val build = constrainedModel.hitTargets.single { it.action == IdeHitAction.Build }
            assertTrue(sync.bounds.right <= build.bounds.left)
            assertTrue(constrainedModel.icons.all { icon -> constrained.toolbar.contains(icon.bounds) })
            assertTrue(
                constrainedModel.hitTargets.filter { it.action == IdeHitAction.QuickOpen }.all { constrained.toolbar.contains(it.bounds) },
            )
        }

        val compiling =
            IdeRenderer.extract(
                workspaceState(
                    IdeEditorView.Empty,
                    IdeBuildState.Compiling(7, Hash256.zero(), SourceSnapshotId(Hash256.zero())),
                ),
                geometry(),
            )
        assertTrue(compiling.icons.any { it.kind == IdeIconKind.Cancel })
        assertTrue(compiling.icons.none { it.kind == IdeIconKind.Build })
        assertEquals("Cancel build", compiling.hitTargets.single { it.action == IdeHitAction.Cancel }.tooltip)
        val preparing = IdeRenderer.extract(workspaceState(IdeEditorView.Empty, IdeBuildState.Preparing(8)), geometry())
        assertEquals("Cancel build", preparing.hitTargets.single { it.action == IdeHitAction.Cancel }.tooltip)
    }

    @Test
    fun `hovered toolbar action renders bounded tooltip below modal precedence`() {
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle)
        val initial = IdeRenderer.extract(state, geometry())
        val build = initial.hitTargets.single { it.action == IdeHitAction.Build }
        val hovered = IdeRenderer.extract(state, geometry(), pointerX = build.bounds.left + 1, pointerY = build.bounds.top + 1)

        val tooltip = assertNotNull(hovered.panels.singleOrNull { it.kind == IdePanelKind.Tooltip })
        assertTrue(geometry().panel.contains(tooltip.bounds))
        assertEquals("Build (Ctrl+F9)", hovered.text.single { it.kind == IdeTextKind.Tooltip }.value)

        val modal =
            IdeRenderer.extract(
                state.copy(dialog = IdeDialogState.LockUpdate("demo")),
                geometry(),
                pointerX = build.bounds.left + 1,
                pointerY = build.bounds.top + 1,
            )
        assertTrue(modal.text.none { it.kind == IdeTextKind.Tooltip })
    }

    @Test
    fun `open details follow the status bar through saving failure and recovery`() {
        val overlays = IdeLocalOverlays({}, { true }, { _, _, _ -> }, { "" }, {})
        overlays.details.open("demo", listOf("Obsolete"))

        fun show(
            build: IdeBuildState,
            expected: String,
        ) {
            val state = workspaceState(IdeEditorView.Empty, build)
            overlays.synchronize(state)
            val model = IdeRenderer.extract(state, geometry(), statusDetails = overlays.details.view(geometry().panel))
            assertTrue(model.text.any { it.kind == IdeTextKind.Status && it.value == expected })
            assertEquals(
                expected,
                overlays.details
                    .text()
                    .lineSequence()
                    .first(),
            )
            assertTrue(model.text.any { it.kind == IdeTextKind.Dialog && it.value == expected })
        }
        show(IdeBuildState.Preparing(1), "Preparing build…")
        show(IdeBuildState.Saving(1), "Saving…")
        show(IdeBuildState.Failed(IdeBuildFailureKind.Cancelled, "Build cancelled"), "Build cancelled")
        show(IdeBuildState.Failed(IdeBuildFailureKind.Platform, "Missing compiler"), "Build failed")
        assertTrue("Missing compiler" in overlays.details.text())
        show(IdeBuildState.Idle, "Ready")
        assertFalse("Missing compiler" in overlays.details.text())
        assertFalse("Obsolete" in overlays.details.text())
    }

    @Test
    fun `compact analysis status appears only after a sustained wait`() {
        val clock = TestTimeSource()
        val editor = semanticEditor("val x = 1", projectAnalysisStarted = clock.markNow()) { _, _ -> IdeSemanticInteraction.None }
        val state = workspaceState(editor, IdeBuildState.Idle)

        fun analyzing() =
            IdeRenderer.extract(state, geometry()).text.any {
                it.kind == IdeTextKind.Status &&
                    it.value == "Analyzing project…"
            }
        clock += 199.milliseconds
        assertFalse(analyzing())
        clock += 1.milliseconds
        assertTrue(analyzing())
    }

    @Test
    fun `preparing tooling keeps editing visible and disables tooling actions`() {
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, tooling = IdeToolingState.Preparing)

        val model = IdeRenderer.extract(state, geometry())

        listOf(
            IdeHitAction.Format,
            IdeHitAction.SyncProject,
            IdeHitAction.Build,
            IdeHitAction.Verify,
            IdeHitAction.Deploy,
            IdeHitAction.Run,
        ).forEach { action ->
            assertFalse(model.hitTargets.single { it.action == action }.enabled)
        }
        assertTrue(
            model.text
                .filter { it.kind == IdeTextKind.Status && it.value != "Details" }
                .joinToString(" · ") { it.value }
                .contains("Kotlin tooling is starting"),
        )
    }

    @Test
    fun `toolbar exposes format for writable Kotlin and reports active formatting`() {
        val editor = semanticEditor("fun main(){}") { _, _ -> IdeSemanticInteraction.None }
        val ready = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())

        val action = ready.hitTargets.single { it.action == IdeHitAction.Format }
        assertTrue(action.enabled)
        assertEquals("Reformat Code (Ctrl+Alt+L)", action.tooltip)

        val formatting =
            IdeRenderer.extract(
                workspaceState(editor, IdeBuildState.Idle, busy = setOf(IdeBusyOperation.Format)),
                geometry(),
            )
        val busyAction = formatting.hitTargets.single { it.action == IdeHitAction.Format }
        assertFalse(busyAction.enabled)
        assertTrue(busyAction.selected)
        assertTrue(
            formatting.text
                .filter { it.kind == IdeTextKind.Status && it.value != "Details" }
                .joinToString(" · ") { it.value }
                .contains("Formatting…"),
        )
    }

    @Test
    fun `attached target enables actions and reports honest submission state`() {
        val target = target()
        val path = IdeDeploymentPath.fromProgramName("demo")
        val state =
            workspaceState(
                IdeEditorView.Empty,
                IdeBuildState.Idle,
                target = IdeTargetState.CommandSubmitted(target, path, IdeExecutableRevision.Present(3)),
            )

        val model = IdeRenderer.extract(state, geometry())

        assertTrue(model.text.any { it.kind == IdeTextKind.Header && "Computer" in it.value })
        listOf(IdeHitAction.Verify, IdeHitAction.Deploy, IdeHitAction.Run).forEach { action ->
            assertTrue(model.hitTargets.single { it.action == action }.enabled)
        }
        assertTrue(model.text.any { it.kind == IdeTextKind.Status && "Command submitted" in it.value })
    }

    @Test
    fun `terminal tool stripe action reflects overlay state`() {
        val capable = IdeTargetState.Attached(target(terminal = true))
        val opening =
            IdeRenderer.extract(
                workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, target = capable),
                geometry(),
                terminalState = IdeTerminalStatus.Opening,
                terminalVisible = true,
            )

        val openingTarget = opening.hitTargets.single { it.action == IdeHitAction.Terminal }
        assertTrue(openingTarget.enabled)
        assertTrue(openingTarget.selected)
        assertEquals("Opening target terminal…", openingTarget.tooltip)

        val failed =
            IdeRenderer.extract(
                workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, target = capable),
                geometry(),
                terminalState = IdeTerminalStatus.Failed("Target stopped", retryable = true),
                terminalVisible = false,
            )
        val failedTarget = failed.hitTargets.single { it.action == IdeHitAction.Terminal }
        assertFalse(failedTarget.selected)
        assertEquals("Target stopped", failedTarget.tooltip)

        val unsupported =
            IdeRenderer.extract(
                workspaceState(IdeEditorView.Empty, IdeBuildState.Idle, target = IdeTargetState.Attached(target())),
                geometry(),
            )
        val unsupportedTarget = unsupported.hitTargets.single { it.action == IdeHitAction.Terminal }
        assertFalse(unsupportedTarget.enabled)
        assertEquals("Target terminal is unavailable", unsupportedTarget.tooltip)
        assertTrue(unsupported.text.none { it.kind == IdeTextKind.Toolbar && it.value == "Terminal" })
    }

    @Test
    fun `status renders an unavailable analysis message only once`() {
        val source = "fun main() = Unit"
        val document = EditorDocument(source)
        val lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() }
        val path = ProjectPath.file("src/main.kt")
        val message = "Analysis unavailable"
        val editor =
            IdeEditorView.Text(
                path = path,
                visibleLines = listOf(source),
                visibleLineStartsUtf16 = listOf(0),
                firstVisibleLine = 0,
                firstVisibleColumn = 0,
                totalLines = 1,
                caretUtf16 = 0,
                selectionStartUtf16 = null,
                selectionEndUtf16 = null,
                contentRevision = 0,
                persistedContentRevision = 0,
                dirty = false,
                conflict = false,
                lexical = lexical,
                analysis = IdeAnalysisState.Unavailable(VirtualSourcePath.kotlin(path.value), 0, message, "worker stopped"),
            )
        val state = workspaceState(editor, IdeBuildState.Idle, IdeProblem(message, IdeProblemSeverity.Warning))

        val status =
            IdeRenderer
                .extract(state, geometry())
                .text
                .filter { it.kind == IdeTextKind.Status && it.value != "Details" }
                .joinToString(" · ") { it.value }

        assertEquals(1, Regex(Regex.escape(message)).findAll(status).count())
    }

    @Test
    fun `completion popup expands for visible overload signatures within editor bounds`() {
        val source = "fun main() { printl }"
        val document = EditorDocument(source)
        document.setCaret(source.indexOf("printl") + "printl".length)
        val lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() }
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val path = ProjectPath.file("src/main.kt")
        val virtualPath = VirtualSourcePath.kotlin(path.value)
        val label = "println(message: SomeVeryLongApplicationSpecificType)"
        val completion =
            IdeCompletionState.create(
                identity,
                virtualPath,
                0,
                0,
                EditorRange(source.indexOf("printl"), document.caretOffset),
                listOf(IdeCompletionEntry(CompletionItem(label, "println", CompletionKind.Function), null, null)),
            )
        val editor =
            IdeEditorView.Text(
                path = path,
                visibleLines = listOf(source),
                visibleLineStartsUtf16 = listOf(0),
                firstVisibleLine = 0,
                firstVisibleColumn = 0,
                totalLines = 1,
                caretUtf16 = document.caretOffset,
                selectionStartUtf16 = null,
                selectionEndUtf16 = null,
                contentRevision = 0,
                persistedContentRevision = 0,
                dirty = false,
                conflict = false,
                lexical = lexical,
                analysis = IdeAnalysisState.Active(identity, virtualPath, 0, IdeAnalysisPresentation.Empty, completion),
            )
        val geometry = geometry()

        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry)
        val popup = model.panels.single { it.kind == IdePanelKind.Dialog }.bounds

        assertTrue(model.text.any { it.kind == IdeTextKind.Completion && it.value == label })
        val row = model.text.single { it.kind == IdeTextKind.Completion }
        assertEquals(IdeCodeFontProfile.DEFAULT, row.codeFont)
        assertEquals(IdeCodeFontProfile.DEFAULT.cellHeight + 8, popup.height)
        assertEquals(popup.top + 4 + IdeCodeFontProfile.DEFAULT.glyphDrawOffsetY, row.y)
        assertTrue(popup.width > 220, popup.toString())
        assertTrue(popup.width <= geometry.editor.width, popup.toString())
    }

    @Test
    fun `parameter info renders at the caret and accents only the active parameter`() {
        val source = "fun main() { println(42) }"
        val document = EditorDocument(source)
        document.setCaret(source.indexOf("42") + 1)
        val lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() }
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val path = ProjectPath.file("src/main.kt")
        val virtualPath = VirtualSourcePath.kotlin(path.value)
        val signature = "println(value: Any?): Unit"
        val parameterInfo =
            IdeParameterInfoState(
                identity,
                virtualPath,
                0,
                document.caretOffset,
                EditorRange(source.indexOf("println"), source.lastIndexOf(')') + 1),
                listOf(ParameterInfoItem(signature, EditorRange(8, 19), true)),
                32,
            )
        val editor =
            IdeEditorView.Text(
                path = path,
                visibleLines = listOf(source),
                visibleLineStartsUtf16 = listOf(0),
                firstVisibleLine = 0,
                firstVisibleColumn = 0,
                totalLines = 1,
                caretUtf16 = document.caretOffset,
                selectionStartUtf16 = null,
                selectionEndUtf16 = null,
                contentRevision = 0,
                persistedContentRevision = 0,
                dirty = false,
                conflict = false,
                lexical = lexical,
                analysis =
                    IdeAnalysisState.Active(
                        identity,
                        virtualPath,
                        0,
                        IdeAnalysisPresentation.Empty,
                        completion = null,
                        parameterInfo = parameterInfo,
                    ),
            )

        val geometry = geometry()
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry)
        val runs = model.text.filter { it.kind == IdeTextKind.ParameterInfo }
        val popup = model.panels.single { it.kind == IdePanelKind.Dialog }.bounds

        assertEquals(listOf("println(", "value: Any?", "): Unit"), runs.map { it.value })
        assertEquals(listOf(IdeColors.TEXT, IdeColors.ACCENT, IdeColors.TEXT), runs.map { it.color })
        assertTrue(geometry.editor.contains(popup))
        assertTrue(model.scissors.any { it.kind == IdeScissorKind.SemanticPopup && it.bounds == popup })
    }

    @Test
    fun `completion popup renders the viewport containing keyboard selection`() {
        val source = "fun main() { item }"
        val document = EditorDocument(source)
        document.setCaret(source.indexOf("item") + "item".length)
        val lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() }
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val path = ProjectPath.file("src/main.kt")
        val virtualPath = VirtualSourcePath.kotlin(path.value)
        val items = (0 until 12).map { IdeCompletionEntry(CompletionItem("item$it", "item$it", CompletionKind.Function), null, null) }
        val completion =
            IdeCompletionState
                .create(
                    identity,
                    virtualPath,
                    0,
                    0,
                    EditorRange(source.indexOf("item"), document.caretOffset),
                    items,
                ).move(8)
        val editor =
            IdeEditorView.Text(
                path = path,
                visibleLines = listOf(source),
                visibleLineStartsUtf16 = listOf(0),
                firstVisibleLine = 0,
                firstVisibleColumn = 0,
                totalLines = 1,
                caretUtf16 = document.caretOffset,
                selectionStartUtf16 = null,
                selectionEndUtf16 = null,
                contentRevision = 0,
                persistedContentRevision = 0,
                dirty = false,
                conflict = false,
                lexical = lexical,
                analysis = IdeAnalysisState.Active(identity, virtualPath, 0, IdeAnalysisPresentation.Empty, completion),
            )

        val completionText =
            IdeRenderer
                .extract(workspaceState(editor, IdeBuildState.Idle), geometry())
                .text
                .filter { it.kind == IdeTextKind.Completion }

        assertEquals((1..8).map { "item$it" }, completionText.map { it.value })
        assertEquals(IdeColors.ACCENT, completionText.last().color)
        assertTrue(completionText.all { it.codeFont === IdeCodeFontProfile.DEFAULT })
        assertTrue(completionText.zipWithNext().all { (first, second) -> second.y - first.y == IdeCodeFontProfile.DEFAULT.cellHeight })
    }

    @Test
    fun `completion popup renders import and module actions`() {
        val source = "Re"
        val document = EditorDocument(source)
        document.setCaret(source.length)
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val path = ProjectPath.file("src/main.kt")
        val virtualPath = VirtualSourcePath.kotlin(path.value)
        val action = "import compukter.redstone.Redstone · enable compukter:core"
        val completion =
            IdeCompletionState.create(
                identity,
                virtualPath,
                0,
                0,
                EditorRange(0, 2),
                listOf(
                    IdeCompletionEntry(
                        CompletionItem("Redstone", "Redstone", CompletionKind.Object),
                        action,
                        IdeCompletionAddonRequirement(
                            AddonId("create"),
                        ),
                    ),
                ),
            )
        val editor =
            IdeEditorView.Text(
                path = path,
                visibleLines = listOf(source),
                visibleLineStartsUtf16 = listOf(0),
                firstVisibleLine = 0,
                firstVisibleColumn = 0,
                totalLines = 1,
                caretUtf16 = document.caretOffset,
                selectionStartUtf16 = null,
                selectionEndUtf16 = null,
                contentRevision = 0,
                persistedContentRevision = 0,
                dirty = false,
                conflict = false,
                lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() },
                analysis = IdeAnalysisState.Active(identity, virtualPath, 0, IdeAnalysisPresentation.Empty, completion),
            )

        val row =
            IdeRenderer
                .extract(workspaceState(editor, IdeBuildState.Idle), geometry())
                .text
                .single { it.kind == IdeTextKind.Completion }

        assertEquals("Redstone · $action", row.value)
        assertEquals(IdeColors.ACCENT, row.color)
    }

    @Test
    fun `local prompt replaces page actions with modal actions`() {
        val state = IdeViewState.startPage(emptyList())

        val model =
            IdeRenderer.extract(
                state,
                geometry(),
                prompt = IdePromptState(IdePromptKind.CreateProject, "demo", "Example error"),
            )

        assertTrue(model.text.any { it.kind == IdeTextKind.Dialog && it.value == "demo" })
        assertTrue(model.text.any { it.kind == IdeTextKind.Dialog && it.value == "Directory name:" })
        assertTrue(model.text.any { it.kind == IdeTextKind.Dialog && it.value == "Example error" })
        assertTrue(model.hitTargets.any { it.action == IdeHitAction.Confirm && it.enabled })
        assertTrue(model.hitTargets.any { it.action == IdeHitAction.Dismiss && it.enabled })
        assertTrue(model.hitTargets.filter { it.focusGroup == IdeFocusGroup.Page }.all { !it.enabled })
    }

    @Test
    fun `prompt field stays visible when empty and keeps long input caret inside its border`() {
        val state = IdeViewState.startPage(emptyList())
        val kinds =
            listOf(
                IdePromptKind.CreateProject,
                IdePromptKind.OpenExisting,
                IdePromptKind.CloneRemote,
                IdePromptKind.CloneName("https://example.com/demo.git"),
                IdePromptKind.GitRemoteUrl,
                IdePromptKind.GitBranch,
                IdePromptKind.GitCommitMessage,
                IdePromptKind.GitCommitName("message"),
                IdePromptKind.GitCommitEmail("message", "author"),
                IdePromptKind.GitServer,
                IdePromptKind.GitUsername(),
                IdePromptKind.GitToken("player"),
                IdePromptKind.CreateText,
                IdePromptKind.CreateDirectory,
                IdePromptKind.Rename(ProjectPath.file("src/main.kt")),
                IdePromptKind.RenameSymbol,
            )
        val small = IdeRenderGeometry.compute(300, 200, 96, 64, true, true, IdeCodeFontProfile.DEFAULT)
        for (kind in kinds) {
            for (value in listOf("", "long😀value".repeat(60))) {
                val prompt = IdePromptState(kind, value)
                val model = IdeRenderer.extract(state, small, prompt = prompt)
                val border = model.fills.single { it.kind == IdeFillKind.Border && it.color == IdeColors.ACCENT }
                val inside = model.fills.single { it.kind == IdeFillKind.Background && border.bounds.contains(it.bounds) }
                val caret = model.fills.single { it.kind == IdeFillKind.Caret && it.zIndex > border.zIndex }
                val input = model.text.single { it.kind == IdeTextKind.Dialog && it.clip == inside.bounds }
                assertTrue(prompt.fieldLabel.isNotBlank())
                assertTrue(model.text.any { it.value == prompt.fieldLabel + ":" })
                assertTrue(inside.bounds.contains(caret.bounds))
                assertTrue(input.x >= inside.bounds.left && input.y >= inside.bounds.top)
                assertTrue(
                    model.panels
                        .single { it.kind == IdePanelKind.Dialog }
                        .bounds
                        .contains(border.bounds),
                )
                if (value.isEmpty()) {
                    assertEquals("", input.value)
                } else if (kind is IdePromptKind.GitToken) {
                    assertFalse(model.text.any { it.value.contains("long") })
                } else {
                    assertTrue(input.value.endsWith("value"))
                    assertTrue(input.value.length < value.length)
                    assertFalse(input.value.first().isLowSurrogate())
                }
            }
        }
    }

    @Test
    fun `rename title retains filename and feedback wraps above modal buttons on small screens`() {
        val state = IdeViewState.startPage(emptyList())
        val name = "LongFolderName/".repeat(4) + "example.kt"
        val error = "Choose a name without slashes and without control characters. ".repeat(3)
        val prompt = IdePromptState(IdePromptKind.Rename(ProjectPath.file(name)), "example.kt", error)
        for (scale in listOf(2, 3)) {
            val geometry = IdeRenderGeometry.compute(840 / scale, 600 / scale, 96, 64, true, true, IdeCodeFontProfile.DEFAULT)
            val model = IdeRenderer.extract(state, geometry, prompt = prompt)
            val panel = model.panels.single { it.kind == IdePanelKind.Dialog }.bounds
            val confirm = model.hitTargets.single { it.action == IdeHitAction.Confirm }
            val title = model.text.single { it.kind == IdeTextKind.Dialog && it.value.startsWith("Rename") }
            assertTrue(title.value.endsWith("example.kt"))
            val feedback = model.text.filter { it.kind == IdeTextKind.Dialog && it.color == IdeColors.ERROR }
            assertEquals(2, feedback.size)
            assertTrue(feedback.last().value.endsWith("…"))
            for (line in feedback + title) {
                assertTrue(line.x + line.value.length * geometry.font.cellWidth <= panel.right - 10)
                assertTrue(line.y + geometry.font.cellHeight <= confirm.bounds.top)
            }
        }
    }

    @Test
    fun `middle ellipsis keeps unicode code points whole on both sides`() {
        assertEquals("a😀…😀b", IdePopupText.middleEllipsis("a😀middle😀b", 5))
        assertEquals("😀", IdePopupText.middleEllipsis("😀", 1))
        assertEquals("", IdePopupText.middleEllipsis("😀", 0))
    }

    @Test
    fun `narrow trees keep deep names visible and reveal clipped paths only outside modals`() {
        val state = workspaceState(IdeEditorView.Empty, IdeBuildState.Idle)
        val path = "a/b/c/d/e/f/g/h/i/j/k/Long File With Shared Prefix And More Than One Word 42.kt"
        val file =
            IdeComputerNode.File(
                IdeTargetVirtualPath.of("/$path"),
                IdeTargetFileMetadata(IdeTargetFileKind.File, 3, 2, false),
            )
        val rows =
            listOf(
                IdeExplorerRow.ProjectEntry(ProjectTreeEntry(ProjectPath.file(path), ProjectFileKind.Text(3), null)),
                IdeExplorerRow.ComputerEntry(file, 12),
            )
        for (scale in listOf(2, 3)) {
            val geometry = IdeRenderGeometry.compute(1086 / scale, 720 / scale, 96, 64, true, true, IdeCodeFontProfile.DEFAULT)
            val tree = requireNotNull(geometry.tree)
            for (index in rows.indices) {
                val x = tree.left + 30
                val y = tree.top + IdeMetrics.TREE_TOP + index * IdeMetrics.ROW + 3
                val model = IdeRenderer.extract(state, geometry, explorerRows = rows, pointerX = x, pointerY = y)
                val labels = model.text.filter { it.kind == IdeTextKind.TreeRow }
                assertEquals(2, labels.size)
                assertTrue(labels[index].value.endsWith("42.kt"))
                assertTrue(labels[index].x + labels[index].value.length * geometry.font.cellWidth <= tree.right)
                val tooltip = model.panels.single { it.kind == IdePanelKind.Tooltip }
                assertTrue(geometry.panel.contains(tooltip.bounds))
                val lines = model.text.filter { it.kind == IdeTextKind.Tooltip }
                assertEquals(if (index == 0) path else "/$path", lines.joinToString("") { it.value })
                val modal =
                    IdeRenderer.extract(
                        state.copy(dialog = IdeDialogState.Confirmation("Delete", path, 1)),
                        geometry,
                        explorerRows = rows,
                        pointerX = x,
                        pointerY = y,
                    )
                assertTrue(modal.panels.none { it.kind == IdePanelKind.Tooltip })
            }
        }
    }

    @Test
    fun `workspace explorer renders project and lazy computer roots with refresh`() {
        val file =
            IdeComputerNode.File(
                IdeTargetVirtualPath.of("/home/readme.txt"),
                IdeTargetFileMetadata(IdeTargetFileKind.File, 3, 2, false),
            )
        val home =
            IdeComputerNode.Directory(
                IdeTargetVirtualPath.of("/home"),
                IdeTargetFileMetadata(IdeTargetFileKind.Directory, 0, 1, false),
                IdeComputerChildren.Loaded(listOf(file)),
            )
        val root =
            IdeComputerNode.Directory(
                IdeTargetVirtualPath.of("/"),
                IdeTargetFileMetadata(IdeTargetFileKind.Directory, 0, 1, false),
                IdeComputerChildren.Loaded(listOf(home)),
            )
        val state =
            workspaceState(
                IdeEditorView.Empty,
                IdeBuildState.Idle,
                computerTree = IdeComputerTreeState.Available(root, setOf(IdeTargetVirtualPath.of("/"), IdeTargetVirtualPath.of("/home"))),
            )

        val model = IdeRenderer.extract(state, geometry())
        val rows = model.text.filter { it.kind == IdeTextKind.TreeRow }

        assertTrue(rows.any { it.value == "▾ Project · Demo" })
        assertTrue(rows.any { it.value == "▾ Computer" })
        assertTrue(rows.any { it.value.contains("home") })
        assertTrue(rows.any { it.value.contains("readme.txt") })
        assertTrue(model.hitTargets.any { it.action == IdeHitAction.RefreshComputer && it.enabled })
        val page = assertIs<IdePageState.Workspace>(state.page)
        val collapsed =
            IdeRenderer.extract(
                state.copy(
                    page =
                        IdePageState.Workspace(
                            page.value.copy(computerTree = IdeComputerTreeState.Available(root, setOf(IdeTargetVirtualPath.of("/")))),
                        ),
                ),
                geometry(),
            )
        assertTrue(collapsed.text.any { it.kind == IdeTextKind.TreeRow && "▸ home" in it.value })
        assertFalse(collapsed.text.any { it.kind == IdeTextKind.TreeRow && "readme.txt" in it.value && it.color == IdeColors.COMPUTER })
    }

    @Test
    fun `source rendering preserves Unicode and uses the dedicated editor font`() {
        val source = "val имя = \"😀\"; // Ж"
        val editor = semanticEditor(source) { _, _ -> IdeSemanticInteraction.None }

        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), geometry())
        val runs = model.text.filter { it.kind == IdeTextKind.Source }

        assertEquals(source, runs.joinToString("") { it.value })
        assertTrue(runs.all { it.codeFont === IdeCodeFontProfile.DEFAULT })
        assertTrue(model.text.filter { it.kind == IdeTextKind.LineNumber }.all { it.codeFont === IdeCodeFontProfile.DEFAULT })
        assertTrue(model.text.all { it.codeFont === IdeCodeFontProfile.DEFAULT })
    }

    private fun workspaceState(
        editor: IdeEditorView,
        build: IdeBuildState,
        status: IdeProblem? = null,
        target: IdeTargetState = IdeTargetState.LocalOnly,
        tooling: IdeToolingState = IdeToolingState.Ready,
        computerTree: IdeComputerTreeState = IdeComputerTreeState.NoTarget,
        busy: Set<IdeBusyOperation> = emptySet(),
        projects: List<IdeProjectSummary> = listOf(IdeProjectSummary("demo", "Demo")),
    ): IdeViewState {
        val root = createTempDirectory("compukters-renderer-tree-")
        val descriptor = ProjectCatalog.open(root).create("demo")
        return try {
            IdeViewState(
                generation = 1,
                page =
                    IdePageState.Workspace(
                        IdeWorkspaceView(
                            project = IdeProjectSummary("demo", "Demo"),
                            tree = ProjectTreeStore(descriptor.handle).scan(),
                            activeFile =
                                when (editor) {
                                    is IdeEditorView.Text -> editor.path
                                    is IdeEditorView.Binary -> editor.path
                                    IdeEditorView.Empty -> null
                                },
                            editor = editor,
                            status = status,
                            build = build,
                            computerTree = computerTree,
                            projects = projects,
                        ),
                    ),
                dialog = null,
                busy = busy,
                target = target,
                tooling = tooling,
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun target(terminal: Boolean = false) =
        IdeAttachedTarget(
            IdeTargetId("computer-1"),
            IdeTargetProfileId(Hash256.zero()),
            TargetCompileProfile(
                ToolchainLockIdentity("2.4.10", "2.4", 1u, 1u, 1u, Hash256.zero(), Hash256.zero()),
                emptyList(),
                WorkerLimits(),
            ),
            IdeTargetCapabilities(writableFileSystem = true, canonicalInput = true, terminal = terminal),
            "Computer",
        )

    @Test
    fun `device inspector follows resolved ranges and displays live observations`() {
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val entry =
            ru.lazyhat.compukters.impl.ide.target
                .IdeNamedPeripheral("wing", "minecraft:stone", lookupTypes = listOf("servo.Servo"))
        val lookup =
            ru.lazyhat.compukters.ide.analysis
                .PeripheralLookup(path, EditorRange(12, 18), "servo.Servo", entry.name, false)
        val editor = semanticEditor("Servo.named(\"wing\")", lookups = listOf(lookup)) { _, _ -> IdeSemanticInteraction.None }
        val view =
            IdePeripheralPickerView(
                listOf(entry),
                selectedIndex = 0,
                observation =
                    ru.lazyhat.compukters.impl.ide.target.IdeTargetReply
                        .NamedPeripherals(listOf(entry)),
            )
        assertEquals(lookup.range, IdePeripheralPicker.nextReference(view, editor))
        assertEquals(null, IdePeripheralPicker.nextReference(view.copy(selectedIndex = null), editor))
        val layout = IdeRenderGeometry.compute(960, 540, 160, 120, false, true, IdeCodeFontProfile.DEFAULT, mode = IdeWorkspaceMode.Devices)
        val model = IdeRenderer.extract(workspaceState(editor, IdeBuildState.Idle), layout, peripheralPicker = view)
        assertTrue(model.hitTargets.single { it.action == IdeHitAction.PeripheralSource }.enabled)
        assertTrue(model.text.any { it.value.contains("Connected") })
        assertTrue(model.fills.any { layout.editor.contains(it.bounds) && it.color == IdeColors.ONLINE })
    }

    @Test
    fun `resource suggestions respect the semantic registry for localized names and fuzzy tags`() {
        val stone = IdeBlock("minecraft:stone", null, { "Камень" }, 1f, true, setOf("#c:ingts"))
        val iron = IdeBlock("minecraft:iron_ingot", null, { "Слиток" }, null, false, setOf("#c:ingots"))
        val index = IdeResourceIndex(mapOf(stone.id to stone), mapOf(iron.id to iron))
        val popup = IdeResourceCompletion { index }

        fun results(
            query: String,
            kind: SemanticCategory,
        ): List<String> {
            val text = "\"$query\""
            val marker = SemanticToken(VirtualSourcePath.kotlin("src/main.kt"), EditorRange(0, 1), kind)
            val editor =
                semanticEditor(text, semanticTokens = listOf(marker), caretUtf16 = text.length - 1) { _, _ -> IdeSemanticInteraction.None }
            assertTrue(popup.request(editor))
            return popup
                .view(editor)
                ?.entries
                .orEmpty()
                .map { it.id }
        }
        assertEquals(listOf(stone.id), results("каме", SemanticCategory.BlockSelector))
        assertTrue(results("каме", SemanticCategory.ItemSelector).isEmpty())
        assertEquals(listOf("#c:ingots"), results("#c:ingts", SemanticCategory.ItemSelector))
        assertEquals(listOf("#c:ingts"), results("#c:ingts", SemanticCategory.BlockSelector))
    }

    @Test
    fun `partial tag preview does not cover the completion list`() {
        val text = "val id = \"#c:gem\""
        val editor = semanticEditor(text, caretUtf16 = text.length - 1) { _, _ -> IdeSemanticInteraction.None }
        val state = workspaceState(editor, IdeBuildState.Idle)
        val index = IdeResourceIndex(emptyMap())
        val icon =
            IdeRenderer
                .extract(state, geometry(), blockLookup = index::lookup)
                .icons
                .first { it.kind == IdeIconKind.Resolve && !geometry().toolbar.contains(it.bounds) }
                .bounds

        fun frame(list: ResourceSuggestions?) =
            IdeRenderer.extract(state, geometry(), pointerX = icon.left, pointerY = icon.top, resources = list, blockLookup = index::lookup)
        assertTrue(frame(null).text.any { it.value == "Unknown tag" })
        val result = frame(ResourceSuggestions(listOf(IdeBlock("#c:gems", null, { "Gems" }, null, false)), 0))
        assertTrue(result.resourceRows.isNotEmpty())
        assertFalse(result.text.any { it.value == "Unknown tag" })
    }

    private fun semanticEditor(
        source: String,
        find: IdeFindView? = null,
        attached: AnalysisModuleIdentity? = null,
        occurrences: List<EditorRange> = emptyList(),
        methodUsages: List<ru.lazyhat.compukters.ide.analysis.MethodUsageCount> = emptyList(),
        semanticTokens: List<ru.lazyhat.compukters.ide.analysis.SemanticToken> = emptyList(),
        caretUtf16: Int = 0,
        completion: ((AnalysisSnapshotIdentity, VirtualSourcePath) -> IdeCompletionState)? = null,
        gitLineChanges: List<ru.lazyhat.compukters.ide.git.GitLineChange> = emptyList(),
        firstVisibleColumn: Int = 0,
        selection: EditorRange? = null,
        parameterInfo: ((AnalysisSnapshotIdentity, VirtualSourcePath) -> IdeParameterInfoState)? = null,
        importFixes: ru.lazyhat.compukters.ide.client.analysis.IdeImportFixState? = null,
        projectAnalysisStarted: TimeMark? = null,
        lookups: List<ru.lazyhat.compukters.ide.analysis.PeripheralLookup> = emptyList(),
        interaction: (AnalysisSnapshotIdentity, VirtualSourcePath) -> IdeSemanticInteraction,
    ): IdeEditorView.Text {
        val document = EditorDocument(source)
        val lexical = IncrementalKotlinHighlighter(document).use { it.snapshot() }
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val path = ProjectPath.file("src/main.kt")
        val virtualPath = VirtualSourcePath.kotlin(path.value)
        return IdeEditorView.Text(
            path = path.takeIf { attached == null },
            source = if (attached != null) IdeEditorSource.AttachedApi(attached, virtualPath) else IdeEditorSource.Project(path),
            readOnly = attached != null,
            visibleLines = listOf(source),
            visibleLineStartsUtf16 = listOf(0),
            firstVisibleLine = 0,
            firstVisibleColumn = firstVisibleColumn,
            totalLines = 1,
            caretUtf16 = caretUtf16,
            selectionStartUtf16 = selection?.startUtf16,
            selectionEndUtf16 = selection?.endUtf16,
            contentRevision = 0,
            persistedContentRevision = 0,
            dirty = false,
            conflict = false,
            lexical = lexical,
            find = find,
            occurrenceRanges = occurrences,
            gitLineChanges = gitLineChanges,
            analysis =
                IdeAnalysisState.Active(
                    identity,
                    virtualPath,
                    0,
                    IdeAnalysisPresentation.of(emptyList(), semanticTokens, methodUsages, lookups),
                    completion = completion?.invoke(identity, virtualPath),
                    parameterInfo = parameterInfo?.invoke(identity, virtualPath),
                    interaction = interaction(identity, virtualPath),
                    importFixes = importFixes,
                    projectAnalysisStarted = projectAnalysisStarted,
                ),
        )
    }

    private fun geometry(font: IdeCodeFontProfile = IdeCodeFontProfile.DEFAULT) =
        IdeRenderGeometry.compute(960, 540, 180, 120, true, true, font)
}

private fun IdeDrawModel.zOrdered(): Boolean {
    val values =
        panels.map { it.zIndex } +
            fills.map { it.zIndex } +
            text.map { it.zIndex } +
            scissors.map { it.zIndex } +
            hitTargets.map { it.zIndex } +
            icons.map { it.zIndex }
    return values.all { it >= 0 }
}

private fun IdeDrawModel.sourceDraw(value: String): IdeTextDraw = text.single { it.kind == IdeTextKind.Source && it.value == value }

private fun IdeDrawModel.sourceStyle(value: String): IdeTextStyle = sourceDraw(value).style

private val WORKSPACE_ACTIONS =
    setOf(
        IdeHitAction.Format,
        IdeHitAction.SyncProject,
        IdeHitAction.Build,
        IdeHitAction.Cancel,
        IdeHitAction.Verify,
        IdeHitAction.Deploy,
        IdeHitAction.Run,
        IdeHitAction.CreateText,
        IdeHitAction.CreateDirectory,
        IdeHitAction.Rename,
        IdeHitAction.Delete,
    )
