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
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.compiler.worker.protocol.WorkerLimits
import ru.lazyhat.compukters.ide.analysis.AnalysisModuleIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisProfileIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisResult
import ru.lazyhat.compukters.ide.analysis.AnalysisSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.DeclarationLocation
import ru.lazyhat.compukters.ide.analysis.DeclarationOrigin
import ru.lazyhat.compukters.ide.analysis.EditorExpressionInfo
import ru.lazyhat.compukters.ide.analysis.SemanticCategory
import ru.lazyhat.compukters.ide.analysis.SemanticToken
import ru.lazyhat.compukters.ide.analysis.SnapshotPresentation
import ru.lazyhat.compukters.ide.analysis.SourceSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.controller.AdmittedAnalysisSnapshot
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisClientResult
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisRequestCoordinator
import ru.lazyhat.compukters.ide.analysis.controller.AnalysisResultSink
import ru.lazyhat.compukters.ide.analysis.protocol.AdmittedAnalysisProfile
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisFailureKind
import ru.lazyhat.compukters.ide.analysis.protocol.AnalysisLimits
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisCoordinator
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisInputLoader
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisRequestFactory
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisSnapshotFactory
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState
import ru.lazyhat.compukters.ide.client.analysis.IdeAttachedSourceCatalog
import ru.lazyhat.compukters.ide.client.analysis.IdeDeclarationOutcome
import ru.lazyhat.compukters.ide.client.analysis.IdeSemanticInteraction
import ru.lazyhat.compukters.ide.client.analysis.IdeVisibleLatencyKind
import ru.lazyhat.compukters.ide.client.analysis.IdeVisibleLatencyTrace
import ru.lazyhat.compukters.ide.client.build.IdeBuildCoordinator
import ru.lazyhat.compukters.ide.client.git.IdeGitField
import ru.lazyhat.compukters.ide.client.preferences.IdePreferences
import ru.lazyhat.compukters.ide.client.preferences.IdePreferencesStore
import ru.lazyhat.compukters.ide.client.preferences.IdeProjectEditorState
import ru.lazyhat.compukters.ide.client.state.BoundedIdeEventQueue
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeConflictAction
import ru.lazyhat.compukters.ide.client.state.IdeDialogState
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.client.state.IdeEditorSource
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.client.state.IdeEvent
import ru.lazyhat.compukters.ide.client.state.IdeGitTab
import ru.lazyhat.compukters.ide.client.state.IdePageState
import ru.lazyhat.compukters.ide.client.state.IdeProblemSeverity
import ru.lazyhat.compukters.ide.client.state.IdeToolingState
import ru.lazyhat.compukters.ide.client.state.IdeVerticalDirection
import ru.lazyhat.compukters.ide.client.workspace.IdeBuildInput
import ru.lazyhat.compukters.ide.client.workspace.IdeMutationRequest
import ru.lazyhat.compukters.ide.client.workspace.IdeProjectConfiguration
import ru.lazyhat.compukters.ide.client.workspace.IdeSaveRequest
import ru.lazyhat.compukters.ide.client.workspace.IdeSaveResult
import ru.lazyhat.compukters.ide.client.workspace.IdeWorkspace
import ru.lazyhat.compukters.ide.client.workspace.ProjectFileOpenResult
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.ide.git.GitChange
import ru.lazyhat.compukters.ide.git.GitOperation
import ru.lazyhat.compukters.ide.git.GitResult
import ru.lazyhat.compukters.ide.git.GitStatus
import ru.lazyhat.compukters.ide.project.ProjectCatalog
import ru.lazyhat.compukters.ide.project.ProjectDescriptor
import ru.lazyhat.compukters.ide.project.ProjectHandle
import ru.lazyhat.compukters.ide.project.document.DocumentSaveResult
import ru.lazyhat.compukters.ide.project.document.DocumentSnapshot
import ru.lazyhat.compukters.ide.project.document.FileRevision
import ru.lazyhat.compukters.ide.project.document.ProjectDocumentStore
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.AdmittedProjectDelete
import ru.lazyhat.compukters.ide.project.tree.ProjectImport
import ru.lazyhat.compukters.ide.project.tree.ProjectMutationResult
import ru.lazyhat.compukters.ide.project.tree.ProjectTree
import ru.lazyhat.compukters.ide.project.tree.ProjectTreeStore
import java.util.concurrent.CompletableFuture
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdeClientControllerTest {
    @Test
    fun `copying a folder and selected child duplicates only the subtree and reserves fresh names`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            fixture.startAndTick()
            val paths = setOf(ProjectPath.file("src/main.kt"), ProjectPath.file("src"))
            val paste = IdeCommand.PasteEntries(paths, null, fixture.workspaceView().tree, move = false)
            repeat(2) {
                fixture.controller.dispatch(paste)
                fixture.controller.tick()
            }
            val tree = fixture.workspaceView().tree
            val files = tree.flatten().map { it.path.value }
            assertTrue("src_copy/main.kt" in files)
            assertTrue("src_copy2/main.kt" in files)
            assertTrue("main.kt" !in files)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `copy refuses unsaved contents and cut moves the open draft with its tab`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            fixture.startAndTick()
            val source = ProjectPath.file("src/main.kt")
            val paste = IdeCommand.PasteEntries(setOf(source), null, fixture.workspaceView().tree, move = false)
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("// unsaved")))
            val draft = fixture.textEditor().visibleLines
            fixture.controller.dispatch(paste)
            fixture.controller.tick()
            val view = fixture.workspaceView()
            assertTrue("Save changes" in requireNotNull(view.status).message)
            assertTrue(view.tree.flatten().none { it.path.value == "main.kt" })
            fixture.controller.dispatch(paste.copy(move = true))
            fixture.controller.tick()
            assertEquals(ProjectPath.file("main.kt"), fixture.workspaceView().activeFile)
            assertEquals(draft, fixture.textEditor().visibleLines)
            assertTrue(fixture.textEditor().dirty)
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `a destination conflict blocks the whole group before moving its first file`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            val root = fixture.workspace.descriptor.handle.canonicalPath
            root.resolve("src/other.kt").toFile().writeText("original")
            root.resolve("other.kt").toFile().writeText("existing")
            fixture.startAndTick()
            val sources = linkedSetOf(ProjectPath.file("src/main.kt"), ProjectPath.file("src/other.kt"))
            fixture.controller.dispatch(IdeCommand.PasteEntries(sources, null, fixture.workspaceView().tree, move = true))
            fixture.controller.tick()
            val status = requireNotNull(fixture.workspaceView().status)
            assertTrue("already exists" in status.message)
            assertTrue(root.resolve("src/main.kt").toFile().exists())
            assertEquals("existing", root.resolve("other.kt").toFile().readText())
        } finally {
            fixture.controller.close()
        }
    }

    @Test
    fun `background change removal returns from diff without losing the commit draft`() {
        val f = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            f.startAndTick()
            val path = ProjectPath.file("src/main.kt")
            val status = GitStatus(true, changes = listOf(GitChange(path, null, "modified")))
            f.controller.dispatch(IdeCommand.GitVisible(true))
            f.workspace.completeGit(GitResult(status))
            f.controller.tick()
            f.controller.dispatch(IdeCommand.GitFocusField(IdeGitField.Message))
            f.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type("draft")))
            f.controller.dispatch(IdeCommand.GitPreview(path, showDiff = true))
            f.workspace.inspectEnabled = true
            f.workspace.completeGit(GitResult(status, diff = "preview"))
            f.controller.tick()
            assertEquals(IdeGitTab.Diff, f.workspaceView().git.tab)
            val inspection = f.workspace.inspections.last()
            inspection.complete(GitResult(status.copy(changes = emptyList())))
            f.controller.tick()
            val git = f.workspaceView().git
            assertEquals(IdeGitTab.Changes, git.tab)
            assertEquals(null, git.previewPath)
            assertEquals("draft", git.draft.message.text)
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `cancelled conflict stays dismissed on passive input but explicit save checks again`() {
        val f = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            f.startAndTick()
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("draft")))
            val draft = f.textEditor().visibleLines
            f.workspace.replaceMainExternally("external")
            f.controller.dispatch(IdeCommand.Poll)
            f.controller.tick()
            assertIs<IdeDialogState.FileConflict>(f.controller.viewState().dialog)
            f.controller.dispatch(IdeCommand.ResolveConflict(IdeConflictAction.Cancel))
            f.controller.dispatch(IdeCommand.PointerActivity)
            f.controller.dispatch(IdeCommand.Poll)
            f.controller.tick()
            assertEquals(null, f.controller.viewState().dialog)
            assertEquals(draft, f.textEditor().visibleLines)
            assertTrue(f.textEditor().conflict)
            f.controller.dispatch(IdeCommand.Save)
            assertIs<IdeDialogState.FileConflict>(f.controller.viewState().dialog)
            assertTrue(f.workspace.saveRequests.isEmpty())
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `Git history refresh keeps checkboxes and preview aligned with displayed status`() {
        val f = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            f.startAndTick()
            val path = ProjectPath.file("src/main.kt")
            f.controller.dispatch(IdeCommand.GitVisible(true))
            f.workspace.completeGit(GitResult(GitStatus(true)))
            f.controller.tick()
            f.controller.dispatch(IdeCommand.Git(GitOperation.History))
            val status = GitStatus(true, changes = listOf(GitChange(path, null, "modified")))
            f.workspace.completeGit(GitResult(status))
            f.controller.tick()
            f.controller.dispatch(IdeCommand.GitCheck(path))
            assertEquals(setOf(path), f.workspaceView().git.checkedPaths)
            f.controller.dispatch(IdeCommand.GitPreview(path, showDiff = true))
            assertEquals(path, f.workspaceView().git.previewPath)
            f.controller.dispatch(IdeCommand.GitTab(IdeGitTab.Changes))
            f.workspace.completeGit(GitResult(status, diff = "late"))
            f.controller.tick()
            assertEquals(IdeGitTab.Changes, f.workspaceView().git.tab)
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `return from diff preserves draft and does not start another Git operation`() {
        val f = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            f.startAndTick()
            val path = ProjectPath.file("src/main.kt")
            val status = GitStatus(true, changes = listOf(GitChange(path, null, "modified")))
            f.controller.dispatch(IdeCommand.GitVisible(true))
            f.workspace.completeGit(GitResult(status))
            f.controller.tick()
            f.controller.dispatch(IdeCommand.OpenFind)
            f.controller.dispatch(IdeCommand.GitFocusField(IdeGitField.Message))
            f.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type("draft")))
            assertFalse(f.textEditor().find!!.focused)
            f.controller.dispatch(IdeCommand.GitPreview(path, showDiff = true))
            f.workspace.completeGit(GitResult(status, diff = "+added"))
            f.controller.tick()
            val requests = f.workspace.gitRequests.size
            f.controller.dispatch(IdeCommand.GitTab(IdeGitTab.Changes))
            assertEquals(requests, f.workspace.gitRequests.size)
            val draft = f.workspaceView().git.draft
            assertEquals("draft", draft.message.text)
            val original = f.textEditor().visibleLines
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
            assertTrue(f.textEditor().dirty)
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
            assertEquals(original, f.textEditor().visibleLines)
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `new preview cannot show a previous diff and disappearing changes restore source`() {
        val f = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            f.startAndTick()
            val main = ProjectPath.file("src/main.kt")
            val other = ProjectPath.file("src/other.kt")
            val status = GitStatus(true, changes = listOf(main, other).map { GitChange(it, null, "modified") })
            f.controller.dispatch(IdeCommand.GitVisible(true))
            f.workspace.completeGit(GitResult(status))
            f.controller.tick()
            f.controller.dispatch(IdeCommand.GitPreview(main, showDiff = true))
            f.workspace.completeGit(GitResult(status, diff = "main only"))
            f.controller.tick()
            f.controller.dispatch(IdeCommand.GitPreview(other, showDiff = true))
            val preview = f.workspaceView().git
            assertEquals(null, preview.result?.diff)
            f.workspace.completeGit(GitResult(status.copy(changes = emptyList())))
            f.controller.tick()
            assertEquals(null, f.workspaceView().git.previewPath)
            assertEquals(IdeGitTab.Changes, f.workspaceView().git.tab)
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `poll refreshes a clean background tab without closing it or touching a dirty neighbour`() {
        val f = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            f.startAndTick()
            val main = ProjectPath.file("src/main.kt")
            val other = ProjectPath.file("src/other.kt")
            f.controller.dispatch(IdeCommand.OpenFile(other))
            f.controller.tick()
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("draft")))
            val draft = f.textEditor().visibleLines
            f.workspace.replaceMainExternally("external")
            f.controller.dispatch(IdeCommand.Poll)
            f.controller.tick()
            assertEquals(listOf(main, other), f.workspaceView().openFiles.map { it.path })
            f.controller.dispatch(IdeCommand.SelectFileTab(main))
            f.controller.tick()
            assertEquals(listOf("external"), f.textEditor().visibleLines)
            f.controller.dispatch(IdeCommand.SelectFileTab(other))
            assertEquals(draft, f.textEditor().visibleLines)
            assertTrue(f.textEditor().dirty)
            assertTrue(f.workspace.saveRequests.isEmpty())
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `moving the find caret does not reselect a source match`() {
        val f = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        try {
            f.startAndTick()
            f.controller.dispatch(IdeCommand.OpenFind)
            f.controller.dispatch(IdeCommand.EditFind(IdeEditorInput.Type("main")))
            f.controller.dispatch(IdeCommand.FocusFind(false))
            f.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)))
            f.controller.dispatch(IdeCommand.FocusFind(true))
            f.controller.dispatch(IdeCommand.EditFind(IdeEditorInput.SetCaret(1, false)))
            assertEquals(1, f.textEditor().find!!.queryCaretUtf16)
            assertEquals(0, f.textEditor().caretUtf16)
            assertEquals(null, f.controller.selectedText())
        } finally {
            f.controller.close()
        }
    }

    @Test
    fun `word backspace deletes an empty generated pair or the preceding word`() {
        val fixture = ControllerFixture(preferences("demo", "src/main.kt"))
        fixture.startAndTick()

        fun edit(input: IdeEditorInput) = fixture.controller.dispatch(IdeCommand.Edit(input))
        edit(IdeEditorInput.SelectAll)
        edit(IdeEditorInput.Type("foo"))
        for (opening in listOf("(", "[", "{")) {
            edit(IdeEditorInput.Type(opening))
            edit(IdeEditorInput.DeleteWordBackward)
            assertEquals("foo", fixture.textEditor().visibleLines.single())
        }
        edit(IdeEditorInput.Type("("))
        edit(IdeEditorInput.Type("value"))
        edit(IdeEditorInput.DeleteWordBackward)
        assertEquals("foo()", fixture.textEditor().visibleLines.single())
        edit(IdeEditorInput.DeleteWordBackward)
        assertEquals("foo", fixture.textEditor().visibleLines.single())
        edit(IdeEditorInput.Undo)
        assertEquals("foo()", fixture.textEditor().visibleLines.single())
        fixture.controller.close()
    }

    @Test
    fun `move line command changes source with caret and undo tracking`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("first\nsecond\nthird")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(8, false)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.MoveLines(IdeVerticalDirection.Down)))
        assertEquals("first\nthird\nsecond", fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals(14, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals("first\nsecond\nthird", fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals(8, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Redo))
        assertEquals("first\nthird\nsecond", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.close()
    }

    @Test
    fun `duplicate command edits lines and exact selection as undoable source changes`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("val a = 1\nval b = 2")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(4, false)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Duplicate))
        assertEquals("val a = 1\nval a = 1\nval b = 2", fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals(14, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals("val a = 1\nval b = 2", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, true)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Duplicate))
        assertEquals("val aa = 1\nval b = 2", fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals("a", fixture.controller.selectedText())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals("val a = 1\nval b = 2", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Redo))
        assertEquals("val aa = 1\nval b = 2", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.close()
    }

    @Test
    fun `peripheral selection inserts an undoable dirty constant into active source`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val before = fixture.textEditor().visibleLines.joinToString("\n")
        fixture.controller.dispatch(IdeCommand.InsertPeripheralConstant("drive_speed"))
        val inserted = fixture.textEditor().visibleLines.joinToString("\n")
        assertTrue(inserted.contains("const val DRIVE_SPEED = \"drive_speed\""))
        fixture.controller.dispatch(IdeCommand.InsertPeripheralConstant("drive_speed"))
        assertEquals(inserted, fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals(before, fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.close()
    }

    @Test
    fun `external project removal explicitly confirms forgetting and preserves files`() {
        val external = ProjectCatalog.open(createTempDirectory("compukters-external-ui-")).create("outside")
        val fixture = ControllerFixture()
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.ImportProject(external.handle.canonicalPath.toString()))
        repeat(4) { fixture.controller.tick() }
        val summary = fixture.workspaceView().project
        assertTrue(summary.external)
        assertEquals(external.handle.canonicalPath.toString(), summary.path)
        fixture.controller.dispatch(IdeCommand.RequestRemoveProject(summary.directoryName))
        val confirmation = assertIs<IdeDialogState.Confirmation>(fixture.controller.viewState().dialog)
        assertEquals("Forget external project", confirmation.title)
        assertTrue(confirmation.message.contains("Files will be kept"))
        fixture.controller.dispatch(IdeCommand.ConfirmDialog(confirmation.actionId))
        repeat(4) { fixture.controller.tick() }
        assertTrue(external.handle.isValid())
        assertTrue(
            external.handle.canonicalPath
                .resolve("src/main.kt")
                .toFile()
                .isFile,
        )
        assertTrue(assertIs<IdePageState.Start>(fixture.controller.viewState().page).projects.none { it.external })
        fixture.controller.close()
    }

    @Test
    fun `active project folder rename refreshes handles and deletion requires confirmation`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(2, false)))
        fixture.controller.dispatch(IdeCommand.RenameProject("demo", "renamed"))
        repeat(4) { fixture.controller.tick() }
        assertEquals("renamed", fixture.workspaceView().project.directoryName)
        assertEquals("renamed", fixture.preferences.current()?.lastProjectDirectory)
        assertEquals(2, fixture.textEditor().caretUtf16)
        assertFalse(
            fixture.workspace.descriptor.handle
                .isValid(),
        )
        fixture.controller.dispatch(IdeCommand.RequestRemoveProject("renamed"))
        val first = assertIs<IdeDialogState.Confirmation>(fixture.controller.viewState().dialog)
        fixture.controller.dispatch(IdeCommand.ConfirmDialog(first.actionId + 1))
        assertEquals(first, fixture.controller.viewState().dialog)
        fixture.controller.dispatch(IdeCommand.CancelDialog)
        assertEquals("renamed", fixture.workspaceView().project.directoryName)
        fixture.controller.dispatch(IdeCommand.RequestRemoveProject("renamed"))
        val confirmed = assertIs<IdeDialogState.Confirmation>(fixture.controller.viewState().dialog)
        fixture.controller.dispatch(IdeCommand.ConfirmDialog(confirmed.actionId))
        repeat(4) { fixture.controller.tick() }
        assertTrue(assertIs<IdePageState.Start>(fixture.controller.viewState().page).projects.isEmpty())
        assertEquals(null, fixture.preferences.current()?.lastProjectDirectory)
        fixture.controller.close()
    }

    @Test
    fun `dirty active buffers prevent project rename and removal`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("unsaved")))
        fixture.controller.dispatch(IdeCommand.RenameProject("demo", "renamed"))
        fixture.controller.dispatch(IdeCommand.RequestRemoveProject("demo"))
        assertTrue(
            fixture.workspace.descriptor.handle
                .isValid(),
        )
        assertEquals(null, fixture.controller.viewState().dialog)
        assertEquals("demo", fixture.workspaceView().project.directoryName)
        assertTrue(fixture.textEditor().dirty)
        fixture.controller.close()
    }

    @Test
    fun `Git inspection is read only throttled and rejects old buffer and project results`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"), additionalProject = true)
        fixture.workspace.inspectEnabled = true
        fixture.startAndTick()
        assertEquals(1, fixture.workspace.inspections.size)
        assertTrue(
            fixture.controller
                .viewState()
                .busy
                .isEmpty(),
        )
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("edit")))
        val status =
            GitStatus(
                true,
                changes =
                    listOf(
                        ru.lazyhat.compukters.ide.git
                            .GitChange(ProjectPath.file("src/main.kt"), null, "modified"),
                    ),
            )
        val markers =
            listOf(
                ru.lazyhat.compukters.ide.git
                    .GitLineChange(0, 1, ru.lazyhat.compukters.ide.git.GitLineChangeKind.Modified),
            )
        fixture.workspace.inspections[0].complete(GitResult(status, lineChanges = markers))
        fixture.controller.tick()
        assertEquals(status, fixture.workspaceView().git.status)
        assertTrue(fixture.textEditor().gitLineChanges.isEmpty())
        fixture.clock.now = 1000
        fixture.controller.tick()
        assertEquals(2, fixture.workspace.inspections.size)
        fixture.workspace.inspections[1].complete(GitResult(status, lineChanges = markers))
        fixture.controller.tick()
        assertEquals(markers, fixture.textEditor().gitLineChanges)
        fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.clock.now = 2000
        fixture.controller.tick()
        val beforeForeground = fixture.workspace.inspections.last()
        fixture.controller.dispatch(IdeCommand.GitVisible(true))
        val fresh = status.copy(changes = emptyList())
        fixture.workspace.completeGit(GitResult(fresh))
        fixture.controller.tick()
        beforeForeground.complete(GitResult(status))
        fixture.controller.tick()
        assertEquals(fresh, fixture.workspaceView().git.status)
        val stale = fixture.workspace.inspections.last()
        fixture.controller.dispatch(IdeCommand.OpenProject("other"))
        fixture.controller.tick()
        stale.complete(GitResult(status))
        fixture.controller.tick()
        assertEquals(null, fixture.workspaceView().git.status)
        fixture.controller.close()
    }

    @Test
    fun `background inspection refreshes local history and commit changes without replacing the draft or diff`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val path = ProjectPath.file("src/main.kt")
        val initial =
            GitStatus(
                true,
                branch = "main",
                changes =
                    listOf(
                        ru.lazyhat.compukters.ide.git
                            .GitChange(path, null, "modified"),
                    ),
            )
        fixture.controller.dispatch(IdeCommand.GitVisible(true))
        fixture.workspace.completeGit(GitResult(initial, diff = "keep preview"))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.GitCheck(path))
        fixture.controller.dispatch(IdeCommand.GitFocusField(ru.lazyhat.compukters.ide.client.git.IdeGitField.Message))
        fixture.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type("Keep draft")))
        fixture.controller.dispatch(IdeCommand.BottomTab(ru.lazyhat.compukters.ide.client.state.IdeBottomTab.GitLog))
        fixture.workspace.completeGit(GitResult(initial))
        fixture.controller.tick()
        fixture.workspace.inspectEnabled = true
        fixture.clock.now = 1000
        fixture.controller.tick()
        val commits =
            listOf(
                ru.lazyhat.compukters.ide.git
                    .GitCommit("abcdef", "New local commit", "Player", 1),
            )
        fixture.workspace.inspections
            .last()
            .complete(GitResult(initial.copy(changes = emptyList()), history = commits))
        fixture.controller.tick()
        val view = fixture.workspaceView().git
        assertTrue(view.visible)
        assertEquals(commits, view.history)
        assertEquals(emptyList(), view.result!!.status.changes)
        assertEquals(emptySet(), view.checkedPaths)
        assertEquals("Keep draft", view.draft.message.text)
        assertEquals("keep preview", view.result.diff)
        assertTrue(
            fixture.controller
                .viewState()
                .busy
                .isEmpty(),
        )
        assertTrue(fixture.workspace.gitRequests.none { it.second == GitOperation.Fetch || it.second == GitOperation.Push })
        fixture.controller.close()
    }

    @Test
    fun `bottom history preserves commit preview and draft and resets on project change`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"), additionalProject = true)
        fixture.startAndTick()
        val main = ProjectPath.file("src/main.kt")
        val status =
            GitStatus(
                true,
                branch = "main",
                changes =
                    listOf(
                        ru.lazyhat.compukters.ide.git
                            .GitChange(main, null, "modified"),
                    ),
            )
        fixture.controller.dispatch(IdeCommand.GitVisible(true))
        fixture.workspace.completeGit(GitResult(status, diff = "preview"))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.GitCheck(main))
        fixture.controller.dispatch(IdeCommand.GitFocusField(ru.lazyhat.compukters.ide.client.git.IdeGitField.Message))
        fixture.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type("Keep message")))
        fixture.controller.dispatch(IdeCommand.BottomTab(ru.lazyhat.compukters.ide.client.state.IdeBottomTab.GitLog))
        assertEquals(
            GitOperation.History,
            fixture.workspace.gitRequests
                .last()
                .second,
        )
        val commits =
            listOf(
                ru.lazyhat.compukters.ide.git
                    .GitCommit("12345678", "First", "Tester", 0),
            )
        fixture.workspace.completeGit(GitResult(status, history = commits))
        fixture.controller.tick()
        assertEquals(
            "preview",
            fixture
                .workspaceView()
                .git.result
                ?.diff,
        )
        assertEquals(commits, fixture.workspaceView().git.history)
        assertEquals(setOf(main), fixture.workspaceView().git.checkedPaths)
        assertEquals(
            "Keep message",
            fixture
                .workspaceView()
                .git.draft.message.text,
        )
        fixture.controller.dispatch(IdeCommand.ScrollBottom(50, 3))
        assertEquals(3, fixture.workspaceView().bottom.scroll)
        fixture.controller.dispatch(IdeCommand.BottomTab(ru.lazyhat.compukters.ide.client.state.IdeBottomTab.Problems))
        assertEquals(0, fixture.workspaceView().bottom.scroll)
        assertEquals(commits, fixture.workspaceView().git.history)
        fixture.controller.dispatch(IdeCommand.OpenProject("other"))
        fixture.controller.tick()
        assertTrue(
            fixture
                .workspaceView()
                .git.history
                .isEmpty(),
        )
        fixture.controller.close()
    }

    @Test
    fun `commit author is restored on reopening and explicit edits survive another session`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val name = ru.lazyhat.compukters.ide.client.git.IdeGitField.AuthorName
        val email = ru.lazyhat.compukters.ide.client.git.IdeGitField.AuthorEmail
        for ((field, text) in listOf(name to "Player😀", email to "player@example.invalid")) {
            fixture.controller.dispatch(IdeCommand.GitFocusField(field))
            fixture.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type(text)))
        }
        fixture.controller.close()

        val reopened = ControllerFixture(preferences = fixture.preferences.current())
        reopened.startAndTick()
        assertEquals(
            "Player😀",
            reopened
                .workspaceView()
                .git.draft.authorName.text,
        )
        assertEquals(
            "player@example.invalid",
            reopened
                .workspaceView()
                .git.draft.authorEmail.text,
        )
        assertEquals(
            "",
            reopened
                .workspaceView()
                .git.draft.message.text,
        )
        for ((field, text) in listOf(name to "Other", email to "other@example.invalid")) {
            reopened.controller.dispatch(IdeCommand.GitFocusField(field))
            reopened.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.SelectAll))
            reopened.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type(text)))
        }
        reopened.controller.close()

        val changed = ControllerFixture(preferences = reopened.preferences.current())
        changed.startAndTick()
        assertEquals(
            "Other",
            changed
                .workspaceView()
                .git.draft.authorName.text,
        )
        assertEquals(
            "other@example.invalid",
            changed
                .workspaceView()
                .git.draft.authorEmail.text,
        )
        changed.controller.close()
    }

    @Test
    fun `commit with missing author opens settings and preserves the prepared commit`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val main = ProjectPath.file("src/main.kt")
        fixture.controller.dispatch(IdeCommand.GitVisible(true))
        fixture.workspace.completeGit(
            GitResult(
                GitStatus(
                    true,
                    branch = "main",
                    changes =
                        listOf(
                            ru.lazyhat.compukters.ide.git
                                .GitChange(main, null, "modified"),
                        ),
                ),
            ),
        )
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.GitCheck(main))
        fixture.controller.dispatch(IdeCommand.GitFocusField(ru.lazyhat.compukters.ide.client.git.IdeGitField.Message))
        fixture.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type("Initial program")))
        val requests = fixture.workspace.gitRequests.size
        fixture.controller.dispatch(IdeCommand.GitCommitDraft())
        val view = fixture.workspaceView().git
        assertEquals(ru.lazyhat.compukters.ide.client.state.IdeGitMenu.Settings, view.menu)
        assertEquals(ru.lazyhat.compukters.ide.client.git.IdeGitField.AuthorName, view.draft.focused)
        assertEquals("Initial program", view.draft.message.text)
        assertEquals(setOf(main), view.checkedPaths)
        assertEquals(requests, fixture.workspace.gitRequests.size)
        fixture.controller.close()
    }

    @Test
    fun `checkbox commit preserves draft on failure and pushes only after successful selected commit`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"), additionalProject = true)
        fixture.startAndTick()
        val main = ProjectPath.file("src/main.kt")
        val other = ProjectPath.file("src/other.kt")
        val status =
            GitStatus(
                true,
                branch = "main",
                changes =
                    listOf(
                        ru.lazyhat.compukters.ide.git
                            .GitChange(main, null, "modified"),
                        ru.lazyhat.compukters.ide.git
                            .GitChange(other, "added", null),
                    ),
            )
        fixture.controller.dispatch(IdeCommand.GitVisible(true))
        fixture.workspace.completeGit(GitResult(status))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.GitCheck(main))
        val fields =
            listOf(
                ru.lazyhat.compukters.ide.client.git.IdeGitField.Message to "Keep draft😀",
                ru.lazyhat.compukters.ide.client.git.IdeGitField.AuthorName to "Tester",
                ru.lazyhat.compukters.ide.client.git.IdeGitField.AuthorEmail to "test@example.invalid",
            )
        fields.forEach { (field, value) ->
            fixture.controller.dispatch(IdeCommand.GitFocusField(field))
            fixture.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type(value)))
        }
        fixture.controller.dispatch(IdeCommand.GitCommitDraft(push = true))
        assertEquals("Tester", fixture.preferences.current()?.gitAuthorName)
        assertEquals("test@example.invalid", fixture.preferences.current()?.gitAuthorEmail)
        assertEquals(
            listOf(main),
            (
                fixture.workspace.gitRequests
                    .last()
                    .second as GitOperation.CommitSelected
            ).paths,
        )
        fixture.workspace.failGit("Failed commit")
        fixture.controller.tick()
        assertEquals(
            GitOperation.Status,
            fixture.workspace.gitRequests
                .last()
                .second,
        )
        assertEquals(
            "Keep draft😀",
            fixture
                .workspaceView()
                .git.draft.message.text,
        )
        fixture.workspace.completeGit(GitResult(status))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.GitCommitDraft(push = true))
        fixture.workspace.completeGit(GitResult(status.copy(changes = status.changes.filter { it.path == other })))
        fixture.controller.tick()
        assertEquals(
            GitOperation.Push,
            fixture.workspace.gitRequests
                .last()
                .second,
        )
        assertEquals(
            "",
            fixture
                .workspaceView()
                .git.draft.message.text,
        )
        assertEquals(
            "Tester",
            fixture
                .workspaceView()
                .git.draft.authorName.text,
        )
        assertTrue(
            fixture
                .workspaceView()
                .git.checkedPaths
                .isEmpty(),
        )
        fixture.workspace.completeGit(GitResult(status.copy(changes = emptyList())))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.GitFocusField(ru.lazyhat.compukters.ide.client.git.IdeGitField.Message))
        fixture.controller.dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type("other draft")))
        fixture.controller.dispatch(IdeCommand.OpenProject("second"))
        fixture.controller.tick()
        assertEquals(
            "",
            fixture
                .workspaceView()
                .git.draft.message.text,
        )
        assertTrue(
            fixture
                .workspaceView()
                .git.checkedPaths
                .isEmpty(),
        )
        fixture.controller.close()
    }

    @Test
    fun `failed Git operation refreshes actual status without retrying a failed status forever`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Git(GitOperation.Pull))
        fixture.workspace.failGit("Branches diverged")
        fixture.controller.tick()
        assertEquals(listOf(GitOperation.Pull, GitOperation.Status), fixture.workspace.gitRequests.map { it.second })
        fixture.workspace.failGit("Repository unavailable")
        fixture.controller.tick()
        assertEquals(2, fixture.workspace.gitRequests.size)
        assertEquals("Repository unavailable", ((fixture.controller.viewState().page as IdePageState.Workspace).value.status?.message))
        fixture.controller.close()
    }

    @Test
    fun `Git waits for dirty buffers and blocks edits while the operation owns the working tree`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
        fixture.controller.dispatch(IdeCommand.GitVisible(true))
        assertEquals(0, fixture.workspace.gitRequests.size)
        assertEquals(1, fixture.workspace.saveRequests.size)
        fixture.workspace.completeSave()
        fixture.controller.tick()
        assertEquals(listOf(GitOperation.Status), fixture.workspace.gitRequests.map { it.second })
        val text = fixture.textEditor().visibleLines
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("should-not-enter")))
        assertEquals(text, fixture.textEditor().visibleLines)
        fixture.workspace.completeGit(GitResult(GitStatus(true, branch = "main")))
        fixture.controller.tick()
        assertEquals(
            "main",
            fixture
                .workspaceView()
                .git.result
                ?.status
                ?.branch,
        )
    }

    @Test
    fun `late Git result from a cancelled project never appears in another project`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"), additionalProject = true)
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Git(GitOperation.History))
        fixture.controller.dispatch(IdeCommand.OpenProject("second"))
        fixture.controller.tick()
        fixture.workspace.completeGit(GitResult(GitStatus(true, branch = "old-project")))
        fixture.controller.tick()
        assertEquals("second", fixture.workspaceView().project.displayName)
        assertEquals(null, fixture.workspaceView().git.result)
        assertEquals(
            fixture.workspace.descriptor.handle,
            fixture.workspace.gitRequests
                .single()
                .first,
        )
    }

    @Test
    fun `pull refreshes clean editor buffers and failed clone keeps the current project`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Git(GitOperation.Pull))
        fixture.workspace.replaceMainExternally("fun main() { println(42) }")
        fixture.workspace.completeGit(GitResult(GitStatus(true, branch = "main")))
        repeat(4) { fixture.controller.tick() }
        assertEquals(listOf("fun main() { println(42) }"), fixture.textEditor().visibleLines)
        fixture.controller.dispatch(IdeCommand.CloneProject("broken", "https://example.invalid/broken.git"))
        fixture.controller.tick()
        assertEquals("demo", fixture.workspaceView().project.displayName)
        assertEquals(listOf("fun main() { println(42) }"), fixture.textEditor().visibleLines)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
        assertTrue(fixture.textEditor().dirty)
    }

    @Test
    fun `folder rename rebases active and cached descendant tabs`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        java.nio.file.Files
            .createDirectories(
                fixture.workspace.descriptor.handle.canonicalPath
                    .resolve("src/nested"),
            )
        val first = ProjectPath.file("src/nested/a.kt")
        val second = ProjectPath.file("src/nested/b.kt")
        fixture.workspace.replaceSourceExternally(first, "val a = 1")
        fixture.workspace.replaceSourceExternally(second, "val b = 2")
        fixture.controller.dispatch(IdeCommand.OpenFile(first))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.OpenFile(second))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.Rename(ProjectPath.file("src/nested"), ProjectPath.file("src/moved")))
        fixture.controller.tick()
        assertEquals(ProjectPath.file("src/moved/b.kt"), fixture.workspaceView().activeFile)
        val opens = fixture.workspace.openRequests.size
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("src/moved/a.kt")))
        assertEquals(listOf("val a = 1"), fixture.textEditor().visibleLines)
        assertEquals(opens, fixture.workspace.openRequests.size)
    }

    @Test
    fun `comment command edits Kotlin as one undoable document change`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("    val x = 1\n    val y = 2")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.ToggleLineComment))
        assertEquals("    // val x = 1\n    // val y = 2", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals("    val x = 1\n    val y = 2", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Redo))
        assertEquals("    // val x = 1\n    // val y = 2", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.close()
    }

    @Test
    fun `build diagnostic navigation saves dirty source before opening another file and retains history`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val other = ProjectPath.file("src/other.kt")
        val text = assertIs<ProjectFileOpenResult.Text>(fixture.workspace.openResults[other]).snapshot.text
        val path = VirtualSourcePath.kotlin(other.value)
        val diagnostic =
            ru.lazyhat.compukters.ide.analysis.EditorDiagnostic(
                ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity.Error,
                "Problem",
                path,
                EditorRange(4, 9),
            )
        fixture.eventQueue.offer(
            IdeEvent.BuildStateChanged(
                fixture.controller.viewState().generation,
                0,
                ru.lazyhat.compukters.ide.client.build.IdeBuildState.Diagnostics(
                    Hash256.zero(),
                    ru.lazyhat.compukters.ide.analysis
                        .SourceSnapshotId(Hash256.zero()),
                    listOf(diagnostic),
                    mapOf(path to text),
                ),
            ),
        )
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
        fixture.controller.dispatch(IdeCommand.NavigateDiagnostic())
        assertEquals(ProjectPath.file("src/main.kt"), fixture.workspaceView().activeFile)
        assertEquals(1, fixture.workspace.saveRequests.size)
        fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.controller.tick()
        assertEquals(other, fixture.workspaceView().activeFile)
        assertEquals(4, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.NavigateBack)
        assertEquals(ProjectPath.file("src/main.kt"), fixture.workspaceView().activeFile)
        assertEquals(1, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.NavigateForward)
        val row =
            fixture
                .workspaceView()
                .diagnostics.rows
                .single()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("changed")))
        assertFalse(
            fixture
                .workspaceView()
                .diagnostics.rows
                .single()
                .navigable,
        )
        val caret = fixture.textEditor().caretUtf16
        fixture.controller.dispatch(IdeCommand.OpenDiagnostic(row))
        fixture.controller.dispatch(IdeCommand.NavigateDiagnostic())
        assertEquals(caret, fixture.textEditor().caretUtf16)
        fixture.controller.close()
    }

    @Test
    fun `opening a diagnostic checks the actual disk text before applying its offset`() {
        for (binary in listOf(false, true)) {
            val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
            fixture.startAndTick()
            val other = ProjectPath.file("src/other.kt")
            val text = assertIs<ProjectFileOpenResult.Text>(fixture.workspace.openResults[other]).snapshot.text
            val path = VirtualSourcePath.kotlin(other.value)
            val diagnostic =
                ru.lazyhat.compukters.ide.analysis.EditorDiagnostic(
                    ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity.Error,
                    "Problem",
                    path,
                    EditorRange(4, 9),
                )
            fixture.eventQueue.offer(
                IdeEvent.BuildStateChanged(
                    fixture.controller.viewState().generation,
                    0,
                    ru.lazyhat.compukters.ide.client.build.IdeBuildState.Diagnostics(
                        Hash256.zero(),
                        ru.lazyhat.compukters.ide.analysis
                            .SourceSnapshotId(Hash256.zero()),
                        listOf(diagnostic),
                        mapOf(path to text),
                    ),
                ),
            )
            fixture.controller.tick()
            val row =
                fixture
                    .workspaceView()
                    .diagnostics.rows
                    .single()
            if (binary) {
                fixture.workspace.openResults[other] = ProjectFileOpenResult.Binary(other, 12)
            } else {
                fixture.workspace.replaceSourceExternally(other, "fun changed() = 1")
            }
            fixture.controller.dispatch(IdeCommand.OpenDiagnostic(row))
            fixture.controller.tick()
            assertEquals(ProjectPath.file("src/main.kt"), fixture.workspaceView().activeFile)
            assertEquals(0, fixture.textEditor().caretUtf16)
            assertTrue(
                fixture
                    .workspaceView()
                    .status!!
                    .message
                    .contains("source changed"),
            )
            assertFalse(
                fixture
                    .workspaceView()
                    .diagnostics.rows
                    .single()
                    .navigable,
            )
            val opens = fixture.workspace.openRequests.size
            fixture.controller.dispatch(IdeCommand.NavigateDiagnostic())
            assertEquals(opens, fixture.workspace.openRequests.size)
            fixture.controller.close()
        }
    }

    @Test
    fun `diagnostic clicks and cycling navigate with history and reject rows invalidated by typing`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val diagnostic =
            ru.lazyhat.compukters.ide.analysis.EditorDiagnostic(
                ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity.Error,
                "Problem",
                path,
                EditorRange(4, 5),
            )
        requests.publishFreshPresentation(listOf(diagnostic))
        fixture.controller.tick()
        val row =
            fixture
                .workspaceView()
                .diagnostics.rows
                .single()
        fixture.controller.dispatch(IdeCommand.OpenDiagnostic(row))
        assertEquals(4, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.NavigateBack)
        assertEquals(0, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.NavigateDiagnostic())
        assertEquals(4, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
        val caret = fixture.textEditor().caretUtf16
        fixture.controller.dispatch(IdeCommand.OpenDiagnostic(row))
        assertEquals(caret, fixture.textEditor().caretUtf16)
        assertEquals(
            EditorRange(5, 6),
            fixture
                .workspaceView()
                .diagnostics.rows
                .single()
                .diagnostic.range,
        )
        fixture.controller.close()
    }

    @Test
    fun `typing hides symbol matches until mouse placement or arrow movement even when typing changes no text`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val source = "val answer = 42\nfun main() = answer"
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
        val ranges = listOf(EditorRange(4, 10), EditorRange(source.lastIndexOf("answer"), source.length))
        requests.completeOccurrences(ranges)
        fixture.controller.tick()
        assertEquals(ranges, fixture.textEditor().occurrenceRanges)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("")))
        fixture.controller.tick()
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(
            IdeCommand.Edit(IdeEditorInput.Move(ru.lazyhat.compukters.ide.client.state.IdeMoveDirection.Right, false)),
        )
        requests.completeOccurrences(ranges)
        fixture.controller.tick()
        assertEquals(ranges, fixture.textEditor().occurrenceRanges)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
        fixture.workspace.replaceSourceExternally(ProjectPath.file("src/other.kt"), "fun changed() = 1")
        fixture.controller.dispatch(IdeCommand.Poll)
        fixture.controller.tick()
        requests.publishFreshPresentation()
        fixture.controller.tick()
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
        val updated = listOf(EditorRange(4, 11), EditorRange(source.lastIndexOf("answer") + 1, source.length + 1))
        requests.completeOccurrences(updated)
        fixture.controller.tick()
        assertEquals(updated, fixture.textEditor().occurrenceRanges)
        fixture.controller.close()
    }

    @Test
    fun `second Rename includes unsaved edits in background buffers`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = renameFixture(requests)
        activateNavigation(fixture, requests)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
        fixture.controller.dispatch(IdeCommand.RenameSymbol("renamedLonger"))
        requests.completeRename(renameLocations())
        fixture.controller.tick()
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.RenameSymbol("shorter"))
        requests.completeRename(
            listOf(
                DeclarationLocation.Source(DeclarationOrigin.Project, VirtualSourcePath.kotlin("src/main.kt"), EditorRange(4, 17)),
                DeclarationLocation.Source(DeclarationOrigin.Project, VirtualSourcePath.kotlin("src/other.kt"), EditorRange(12, 25)),
            ),
        )
        fixture.controller.tick()
        fixture.controller.tick()
        assertEquals(listOf("fun shorter() = 1"), fixture.textEditor().visibleLines)
        assertEquals(emptyList(), fixture.workspace.saveRequests)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals(listOf("fun renamedLonger() = 1"), fixture.textEditor().visibleLines)
        switchAndSave(fixture, "src/other.kt")
        assertEquals(listOf("fun use() = renamedLonger()"), fixture.textEditor().visibleLines)
        fixture.controller.close()
    }

    @Test
    fun `semantic rename loads unopened files changes only buffers and undo redo spans every file`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = renameFixture(requests)
        activateNavigation(fixture, requests)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
        fixture.controller.dispatch(IdeCommand.RenameSymbol("renamedLonger"))
        requests.completeRename(renameLocations())
        fixture.controller.tick()
        fixture.controller.tick()
        assertEquals(listOf("fun renamedLonger() = 1"), fixture.textEditor().visibleLines)
        assertTrue(fixture.textEditor().dirty)
        assertEquals(emptyList(), fixture.workspace.saveRequests)
        assertEquals(
            "fun target() = 1",
            fixture.workspace.descriptor.handle.canonicalPath
                .resolve("src/main.kt")
                .toFile()
                .readText(),
        )
        switchAndSave(fixture, "src/other.kt")
        assertEquals(listOf("fun use() = renamedLonger()"), fixture.textEditor().visibleLines)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals(listOf("fun use() = target()"), fixture.textEditor().visibleLines)
        switchAndSave(fixture, "src/main.kt")
        assertEquals(listOf("fun target() = 1"), fixture.textEditor().visibleLines)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Redo))
        assertEquals(listOf("fun renamedLonger() = 1"), fixture.textEditor().visibleLines)
        switchAndSave(fixture, "src/other.kt")
        assertEquals(listOf("fun use() = renamedLonger()"), fixture.textEditor().visibleLines)
        fixture.controller.close()
    }

    @Test
    fun `semantic rename rejects edits made while checking without partial changes`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = renameFixture(requests)
        activateNavigation(fixture, requests)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
        fixture.controller.dispatch(IdeCommand.RenameSymbol("renamed"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
        requests.completeRename(renameLocations())
        fixture.controller.tick()
        assertEquals(listOf("fun txarget() = 1"), fixture.textEditor().visibleLines)
        switchAndSave(fixture, "src/other.kt")
        assertEquals(listOf("fun use() = target()"), fixture.textEditor().visibleLines)
        fixture.controller.close()
    }

    @Test
    fun `semantic rename rejects disk changes and document capacity before applying any edit`() {
        listOf(false, true).forEach { limited ->
            val requests = ControllerRecordingAnalysisRequests()
            val fixture = renameFixture(requests, if (limited) 1 else 128)
            activateNavigation(fixture, requests)
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
            fixture.controller.dispatch(IdeCommand.RenameSymbol("renamed"))
            requests.completeRename(renameLocations())
            if (!limited) fixture.workspace.replaceSourceExternally(ProjectPath.file("src/other.kt"), "fun use() = 2")
            fixture.controller.tick()
            fixture.controller.tick()
            assertEquals(listOf("fun target() = 1"), fixture.textEditor().visibleLines)
            assertEquals(emptyList(), fixture.workspace.saveRequests)
            fixture.controller.close()
        }
    }

    private fun renameFixture(
        requests: ControllerRecordingAnalysisRequests,
        maxDocuments: Int = 128,
    ): ControllerFixture =
        navigationFixture(requests, maxDocuments = maxDocuments).also { fixture ->
            fixture.workspace.includeAllSources = true
            fixture.workspace.replaceMainExternally("fun target() = 1")
            fixture.workspace.replaceSourceExternally(ProjectPath.file("src/other.kt"), "fun use() = target()")
        }

    private fun switchAndSave(
        fixture: ControllerFixture,
        path: String,
    ) {
        val prior = fixture.workspace.saveRequests.size
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file(path)))
        if (fixture.workspace.saveRequests.size > prior) fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.controller.tick()
    }

    private fun renameLocations(): List<DeclarationLocation.Source> =
        listOf(
            DeclarationLocation.Source(DeclarationOrigin.Project, VirtualSourcePath.kotlin("src/main.kt"), EditorRange(4, 10)),
            DeclarationLocation.Source(DeclarationOrigin.Project, VirtualSourcePath.kotlin("src/other.kt"), EditorRange(12, 18)),
        )

    @Test
    fun `external background source changes reload analysis without requiring the file to be opened`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val prior = requests.snapshots.size
        fixture.workspace.descriptor.handle.canonicalPath
            .resolve("src/other.kt")
            .toFile()
            .writeText("fun added() = 1")
        fixture.controller.dispatch(IdeCommand.Poll)
        fixture.controller.tick()
        assertEquals(ProjectPath.file("src/main.kt"), fixture.workspaceView().activeFile)
        assertEquals(prior + 1, requests.snapshots.size)
        fixture.controller.close()
    }

    @Test
    fun `Find Usages opens semantic locations and discards results after edits`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val source = "val answer = 42\nfun main() = answer"
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
        fixture.controller.dispatch(IdeCommand.BottomTab(null))
        fixture.controller.dispatch(IdeCommand.FindUsages)
        requests.completeOccurrences(listOf(EditorRange(4, 10), EditorRange(source.lastIndexOf("answer"), source.length)))
        fixture.controller.tick()
        assertEquals(ru.lazyhat.compukters.ide.client.state.IdeBottomTab.Problems, fixture.workspaceView().bottom.tab)
        assertEquals(1, fixture.workspaceView().usages?.total)
        assertEquals(
            "fun main() = answer",
            fixture
                .workspaceView()
                .usages
                ?.rows
                ?.single()
                ?.context,
        )
        fixture.controller.dispatch(IdeCommand.OpenUsage())
        assertEquals(source.lastIndexOf("answer"), fixture.textEditor().caretUtf16)
        assertEquals(false, fixture.workspaceView().usages?.focused)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))
        assertEquals(null, fixture.workspaceView().usages)
        fixture.controller.close()
    }

    @Test
    fun `resolved caret occurrences follow editor input and remain subordinate to selection and search`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val source = "val answer = 42\nfun main() = answer"
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
        val ranges = listOf(EditorRange(4, 10), EditorRange(source.lastIndexOf("answer"), source.length))
        requests.completeOccurrences(ranges)
        fixture.controller.tick()
        assertEquals(ranges, fixture.textEditor().occurrenceRanges)
        fixture.controller.dispatch(
            IdeCommand.Edit(
                IdeEditorInput.Move(
                    ru.lazyhat.compukters.ide.client.state.IdeMoveDirection.Right,
                    false,
                ),
            ),
        )
        assertEquals(ranges, fixture.textEditor().occurrenceRanges)
        fixture.controller.dispatch(IdeCommand.OpenFind)
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.CloseFind)
        fixture.controller.dispatch(IdeCommand.SourcePointer(null, false))
        assertEquals(ranges, fixture.textEditor().occurrenceRanges)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(4, false)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(6, true)))
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(5, false)))
        fixture.controller.dispatch(IdeCommand.ScrollEditor(1, 0))
        assertEquals(ranges, fixture.textEditor().occurrenceRanges)
        fixture.controller.dispatch(IdeCommand.EditorFocusLost)
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.close()
    }

    @Test
    fun `selection occurrences do not edit source and absent analysis never falls back to text hover`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("val word = word; val s = \"ab ab\"")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)))
        fixture.controller.dispatch(IdeCommand.SourcePointer(5, false))
        val revision = fixture.textEditor().contentRevision
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.OpenFind)
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.CloseFind)
        fixture.controller.dispatch(IdeCommand.SourcePointer(null, false))
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(26, false)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(27, true)))
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(28, true)))
        assertEquals(listOf(EditorRange(29, 31)), fixture.textEditor().occurrenceRanges)
        fixture.controller.dispatch(IdeCommand.OpenFind)
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.CloseFind)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(4, false)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(6, true)))
        assertTrue(fixture.textEditor().occurrenceRanges.isEmpty())
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(8, true)))
        assertEquals(listOf(EditorRange(11, 15)), fixture.textEditor().occurrenceRanges)
        assertEquals(revision, fixture.textEditor().contentRevision)
        fixture.controller.close()
    }

    @Test
    fun `failed background tooling leaves the editor open and reports its state`() {
        val tooling = CompletableFuture<IdeClientTooling>()
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"), tooling = tooling)

        fixture.startAndTick()
        assertEquals(IdeToolingState.Preparing, fixture.controller.viewState().tooling)
        assertIs<IdeEditorView.Text>(fixture.workspaceView().editor)

        tooling.completeExceptionally(IllegalStateException("worker payload is broken"))
        fixture.controller.tick()

        assertEquals(
            IdeToolingState.Unavailable("Kotlin tooling unavailable: worker payload is broken"),
            fixture.controller.viewState().tooling,
        )
        assertEquals(IdeProblemSeverity.Warning, requireNotNull(fixture.workspaceView().status).severity)
        assertIs<IdeEditorView.Text>(fixture.workspaceView().editor)
    }

    @Test
    fun `restoring a remembered project stays on opening page until its tree is ready`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        val catalog = CompletableFuture<List<ProjectDescriptor>>()
        val tree = CompletableFuture<ProjectTree>()
        fixture.workspace.catalogResult = catalog
        fixture.workspace.treeResult = tree
        assertEquals(IdePageState.Opening, fixture.controller.viewState().page)
        fixture.controller.start()
        fixture.controller.tick()
        assertEquals(IdePageState.Opening, fixture.controller.viewState().page)

        catalog.complete(listOf(fixture.workspace.descriptor))
        fixture.controller.tick()
        assertEquals(IdePageState.Opening, fixture.controller.viewState().page)

        tree.complete(ProjectTreeStore(fixture.workspace.descriptor.handle).scan())
        repeat(4) { fixture.controller.tick() }
        assertEquals("demo", fixture.workspaceView().project.directoryName)
        fixture.controller.close()
    }

    @Test
    fun `opening failures reveal the project catalog with the error`() {
        for (failCatalog in listOf(true, false)) {
            val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
            if (failCatalog) {
                fixture.workspace.catalogResult = CompletableFuture.failedFuture(IllegalStateException("catalog unavailable"))
            } else {
                fixture.workspace.treeResult = CompletableFuture.failedFuture(IllegalStateException("project unavailable"))
            }
            fixture.startAndTick()
            val start = assertIs<IdePageState.Start>(fixture.controller.viewState().page)
            assertEquals(if (failCatalog) "catalog unavailable" else "project unavailable", start.error?.message)
            assertTrue(
                fixture.controller
                    .viewState()
                    .busy
                    .isEmpty(),
            )
            fixture.controller.close()
        }
    }

    @Test
    fun `start restores remembered project and file`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))

        fixture.startAndTick()

        val workspace = assertIs<IdePageState.Workspace>(fixture.controller.viewState().page).value
        assertEquals("demo", workspace.project.directoryName)
        assertEquals(ProjectPath.file("src/main.kt"), workspace.activeFile)
        assertIs<IdeEditorView.Text>(workspace.editor)
    }

    @Test
    fun `search reveals only overflow cells and leaves visible hits at the left origin`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val controller = fixture.controller
        controller.updateEditorColumns(32)
        controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        val source =
            "import aeronautics.servo.Servo\n" +
                "x".repeat(27) + "Servo suffix\n" +
                "x".repeat(28) + "Servo\n" +
                "\t😀" + "x".repeat(35) + "Servo"
        controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)))
        controller.dispatch(IdeCommand.OpenFind)
        controller.dispatch(IdeCommand.EditFind(IdeEditorInput.Type("Servo")))

        fun column() = fixture.textEditor().firstVisibleColumn
        assertEquals(0, column())
        controller.dispatch(IdeCommand.NavigateFind(false))
        assertEquals(0, column())
        controller.dispatch(IdeCommand.NavigateFind(false))
        assertEquals(1, column())
        controller.dispatch(IdeCommand.NavigateFind(false))
        assertEquals(13, column())
        controller.updateEditorColumns(48)
        assertEquals(0, column())
        controller.updateEditorColumns(32)
        assertEquals(13, column())
        controller.dispatch(IdeCommand.NavigateFind(false))
        assertEquals(0, column())
        controller.dispatch(IdeCommand.CloseFind)
        controller.dispatch(IdeCommand.ScrollEditor(0, 9))
        controller.tick()
        controller.updateEditorColumns(32)
        assertEquals(9, column())
        controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)))
        assertEquals(0, column())
        controller.close()
    }

    @Test
    fun `find selects and reveals matches without editing source and follows file switches`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("val first = 1\nval second = 2\n")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)))
        val revision = fixture.textEditor().contentRevision
        fixture.controller.dispatch(IdeCommand.OpenFind)
        fixture.controller.dispatch(IdeCommand.EditFind(IdeEditorInput.Type("val")))
        assertEquals(
            2,
            fixture
                .textEditor()
                .find!!
                .matches.size,
        )
        assertEquals(0, fixture.textEditor().find!!.selectedIndex)
        fixture.controller.dispatch(IdeCommand.NavigateFind(false))
        assertEquals(1, fixture.textEditor().find!!.selectedIndex)
        assertEquals(1, fixture.textEditor().firstVisibleLine)
        assertEquals(revision, fixture.textEditor().contentRevision)
        fixture.controller.dispatch(IdeCommand.FocusFind(false))
        assertFalse(fixture.textEditor().find!!.focused)
        fixture.controller.dispatch(IdeCommand.CloseFind)
        assertNull(fixture.textEditor().find)
        fixture.controller.dispatch(IdeCommand.Save)
        fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.OpenFind)
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("notes.txt")))
        fixture.controller.tick()
        assertTrue(
            fixture
                .textEditor()
                .find!!
                .matches
                .isEmpty(),
        )
        assertEquals("val", fixture.textEditor().find!!.query)
        fixture.controller.close()
    }

    @Test
    fun `start falls back to project catalog when remembered project is gone`() {
        val fixture = ControllerFixture(preferences = preferences("missing", "src/main.kt"))

        fixture.startAndTick()

        val start = assertIs<IdePageState.Start>(fixture.controller.viewState().page)
        assertEquals(listOf("demo"), start.projects.map { it.directoryName })
    }

    @Test
    fun `workspace exposes catalog and restores editor state independently per project`() {
        val remembered =
            IdePreferences.admit(
                "demo",
                linkedMapOf(
                    "demo" to IdeProjectEditorState.admit("src/main.kt", 1, 0, 0),
                    "second" to IdeProjectEditorState.admit("src/main.kt", 2, 0, 0),
                ),
                240,
                160,
                true,
            )
        val fixture = ControllerFixture(preferences = remembered, additionalProject = true)

        fixture.startAndTick()
        assertEquals(listOf("demo", "second"), fixture.workspaceView().projects.map { it.directoryName })
        assertEquals(1, fixture.textEditor().caretUtf16)

        fixture.controller.dispatch(IdeCommand.OpenProject("second"))
        fixture.controller.tick()
        fixture.controller.tick()
        assertEquals("second", fixture.workspaceView().project.directoryName)
        assertEquals(2, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(4, extendSelection = false)))

        fixture.controller.dispatch(IdeCommand.OpenProject("demo"))
        fixture.controller.tick()
        fixture.controller.tick()
        assertEquals("demo", fixture.workspaceView().project.directoryName)
        assertEquals(1, fixture.textEditor().caretUtf16)
        assertEquals(
            4,
            fixture.preferences
                .current()!!
                .projectState("second")
                ?.caretUtf16,
        )
    }

    @Test
    fun `dirty project switch saves before leaving and conflict keeps current project`() {
        val saved = ControllerFixture(preferences = preferences("demo", "src/main.kt"), additionalProject = true)
        saved.startAndTick()
        saved.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("local")))
        saved.controller.dispatch(IdeCommand.OpenProject("second"))
        assertEquals("demo", saved.workspaceView().project.directoryName)
        assertEquals(1, saved.workspace.saveRequests.size)

        saved.workspace.completeSave()
        saved.controller.tick()
        saved.controller.tick()
        assertEquals("second", saved.workspaceView().project.directoryName)

        val conflicted = ControllerFixture(preferences = preferences("demo", "src/main.kt"), additionalProject = true)
        conflicted.startAndTick()
        conflicted.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("local")))
        conflicted.controller.dispatch(IdeCommand.OpenProject("second"))
        conflicted.workspace.completeSaveConflict()
        conflicted.controller.tick()

        assertEquals("demo", conflicted.workspaceView().project.directoryName)
        assertIs<IdeDialogState.FileConflict>(conflicted.controller.viewState().dialog)
    }

    @Test
    fun `create project opens its generated main file`() {
        val fixture = ControllerFixture()
        fixture.startAndTick()

        fixture.controller.dispatch(IdeCommand.CreateProject("created"))
        fixture.controller.tick()
        fixture.controller.tick()

        val workspace = fixture.workspaceView()
        assertEquals("created", workspace.project.directoryName)
        assertEquals(ProjectPath.file("src/main.kt"), workspace.activeFile)
        assertIs<IdeEditorView.Text>(workspace.editor)
    }

    @Test
    fun `binary files are shown honestly and cannot be edited`() {
        val fixture = ControllerFixture()
        val binary = ProjectPath.file("asset.bin")
        fixture.workspace.openResults[binary] = ProjectFileOpenResult.Binary(binary, 17)
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.OpenProject("demo"))
        fixture.controller.tick()

        fixture.controller.dispatch(IdeCommand.OpenFile(binary))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("ignored")))

        val editor = fixture.workspaceView().editor
        assertEquals(IdeEditorView.Binary(binary, 17), editor)
        assertTrue(fixture.workspace.saveRequests.isEmpty())
    }

    @Test
    fun `editor commands update bounded immutable view and preserve undo`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val initial = fixture.textEditor().visibleLines.joinToString("\n")

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("one")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(" two")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))

        val editor = fixture.textEditor()
        assertEquals("one", editor.visibleLines.joinToString("\n"))
        assertTrue(editor.dirty)
        assertTrue(initial.isNotEmpty())
    }

    @Test
    fun `editor fundamentals flow through controller state as atomic edits and navigation`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val source = "one two\nthree four\nfive six"

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(source)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectToken(4)))
        assertEquals("two", fixture.controller.selectedText())

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Cut))
        assertEquals("one \nthree four\nfive six", fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Tab))
        assertEquals(source.prependIndent("    "), fixture.textEditor().visibleLines.joinToString("\n"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Outdent))
        assertEquals(source, fixture.textEditor().visibleLines.joinToString("\n"))

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Page(IdeVerticalDirection.Down, 2, false)))
        assertEquals(19, fixture.textEditor().caretUtf16)
        assertEquals(1, fixture.textEditor().firstVisibleLine)
    }

    @Test
    fun `Kotlin smart typing flows through writable editor while plain text stays literal`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("fun main() ")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("{")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Enter))

        assertEquals("fun main() {\n    \n}", fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals("fun main() {\n    ".length, fixture.textEditor().caretUtf16)

        val plain = ControllerFixture(preferences = preferences("demo", "notes.txt"))
        plain.startAndTick()
        plain.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret("notes".length, false)))
        plain.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("(")))

        assertEquals("notes(", plain.textEditor().visibleLines.joinToString("\n"))
    }

    @Test
    fun `clipboard paste uses Kotlin indentation and plain files remain literal`() {
        for (path in listOf("src/main.kt", "notes.txt")) {
            val fixture = ControllerFixture(preferences = preferences("demo", path))
            fixture.startAndTick()
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("    ")))
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Paste("  first\n    second")))
            val expected = if (path.endsWith(".kt")) "    first\n      second" else "      first\n    second"
            assertEquals(expected, fixture.textEditor().visibleLines.joinToString("\n"))
            assertTrue(fixture.textEditor().dirty)
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
            assertEquals("    ", fixture.textEditor().visibleLines.joinToString("\n"))
            assertEquals(4, fixture.textEditor().caretUtf16)
            fixture.controller.close()
        }
    }

    @Test
    fun `save completion marks only submitted editor revision`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("a")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("b")))
        fixture.controller.dispatch(IdeCommand.Save)
        val submittedRevision = fixture.textEditor().contentRevision
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("c")))

        fixture.workspace.completeSave()
        fixture.controller.tick()

        val editor = fixture.textEditor()
        assertEquals("abc", editor.visibleLines.joinToString("\n"))
        assertTrue(editor.dirty)
        assertEquals(submittedRevision, editor.persistedContentRevision)
        assertTrue(editor.contentRevision > editor.persistedContentRevision)
    }

    @Test
    fun `controller rejects calls from another thread`() {
        val fixture = ControllerFixture()
        var failure: Throwable? = null
        Thread {
            failure = runCatching { fixture.controller.viewState() }.exceptionOrNull()
        }.apply {
            start()
            join()
        }

        assertIs<IllegalStateException>(failure)
    }

    @Test
    fun `clean external change reloads while dirty change enters conflict`() {
        val clean = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        clean.startAndTick()
        clean.workspace.replaceMainExternally("changed")
        clean.controller.dispatch(IdeCommand.Poll)
        clean.controller.tick()
        clean.controller.tick()
        assertEquals("changed", clean.textEditor().visibleLines.single())

        val dirty = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        dirty.startAndTick()
        dirty.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("local")))
        dirty.workspace.replaceMainExternally("external")
        dirty.controller.dispatch(IdeCommand.Poll)
        dirty.controller.tick()

        assertTrue(dirty.textEditor().conflict)
        assertIs<IdeDialogState.FileConflict>(dirty.controller.viewState().dialog)
    }

    @Test
    fun `dirty file switch waits for save then opens target`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("local")))

        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("notes.txt")))
        assertEquals(ProjectPath.file("src/main.kt"), fixture.workspaceView().activeFile)
        fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.controller.tick()

        assertEquals(ProjectPath.file("notes.txt"), fixture.workspaceView().activeFile)
        assertEquals("notes", fixture.textEditor().visibleLines.single())
    }

    @Test
    fun `returning to a saved document preserves its undo and editor position without rereading`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val original = fixture.textEditor().visibleLines.joinToString("\n")
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("local")))
        val edited = fixture.textEditor().visibleLines.joinToString("\n")
        val caret = fixture.textEditor().caretUtf16
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("notes.txt")))
        fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.controller.tick()
        val opens = fixture.workspace.openRequests.size
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("src/main.kt")))
        assertEquals(opens, fixture.workspace.openRequests.size)
        assertEquals(edited, fixture.textEditor().visibleLines.joinToString("\n"))
        assertEquals(caret, fixture.textEditor().caretUtf16)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Undo))
        assertEquals(original, fixture.textEditor().visibleLines.joinToString("\n"))
        assertTrue(fixture.textEditor().dirty)
    }

    @Test
    fun `poll invalidates a clean background document before it is activated again`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("notes.txt")))
        fixture.controller.tick()
        fixture.workspace.replaceMainExternally("changed")
        fixture.controller.dispatch(IdeCommand.Poll)
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("src/main.kt")))
        fixture.controller.tick()
        assertEquals("changed", fixture.textEditor().visibleLines.single())
    }

    @Test
    fun `bounded document cache releases closed clean tabs while preserving visible documents`() {
        val fixture =
            ControllerFixture(
                preferences = preferences("demo", "src/main.kt"),
                limits =
                    ru.lazyhat.compukters.ide.client
                        .IdeClientLimits(projectDocuments = 2),
            )
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("notes.txt")))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.CloseFileTab(ProjectPath.file("src/main.kt")))
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("src/other.kt")))
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.CloseFileTab(ProjectPath.file("notes.txt")))
        val opens = fixture.workspace.openRequests.size
        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("src/main.kt")))
        fixture.controller.tick()
        assertEquals(opens + 1, fixture.workspace.openRequests.size)
    }

    @Test
    fun `new project creation drains local changes and never reuses old project buffers`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("local edits")))
        fixture.controller.dispatch(IdeCommand.CreateProject("created"))
        assertEquals("demo", fixture.workspaceView().project.directoryName)
        assertEquals(
            "local edits",
            fixture.workspace.saveRequests
                .single()
                .text,
        )
        fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.controller.tick()
        fixture.controller.tick()
        assertEquals("created", fixture.workspaceView().project.directoryName)
        assertTrue(fixture.textEditor().visibleLines.joinToString("\n") != "local edits")
    }

    @Test
    fun `close conflict offers cancel or explicit discard`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("local")))
        fixture.workspace.replaceMainExternally("external")
        fixture.controller.dispatch(IdeCommand.Poll)
        fixture.controller.tick()
        fixture.controller.dispatch(IdeCommand.CloseRequested)
        assertFalse(fixture.controller.isCloseReady())

        fixture.controller.dispatch(IdeCommand.ResolveConflict(IdeConflictAction.Cancel))
        assertFalse(fixture.controller.isCloseReady())
        fixture.controller.dispatch(IdeCommand.CloseRequested)
        fixture.controller.dispatch(IdeCommand.ResolveConflict(IdeConflictAction.DiscardAndClose))
        assertTrue(fixture.controller.isCloseReady())
    }

    @Test
    fun `rename updates active path only after admitted mutation succeeds`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val renamed = ProjectPath.file("src/renamed.kt")

        fixture.controller.dispatch(IdeCommand.Rename(ProjectPath.file("src/main.kt"), renamed))
        assertEquals(ProjectPath.file("src/main.kt"), fixture.workspaceView().activeFile)
        fixture.controller.tick()

        assertEquals(renamed, fixture.workspaceView().activeFile)
        assertEquals(renamed, fixture.textEditor().path)
    }

    @Test
    fun `delete requires matching confirmation and clears clean active file`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()

        fixture.controller.dispatch(IdeCommand.RequestDelete(ProjectPath.file("src/main.kt")))
        fixture.controller.tick()
        val dialog = assertIs<IdeDialogState.Confirmation>(fixture.controller.viewState().dialog)
        fixture.controller.dispatch(IdeCommand.ConfirmDialog(dialog.actionId + 1))
        assertIs<IdeEditorView.Text>(fixture.workspaceView().editor)
        fixture.controller.dispatch(IdeCommand.ConfirmDialog(dialog.actionId))
        fixture.controller.tick()

        assertEquals(null, fixture.workspaceView().activeFile)
        assertEquals(IdeEditorView.Empty, fixture.workspaceView().editor)
    }

    @Test
    fun `invalidated project root returns to start page`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        fixture.workspace.invalidateProjectRoot()

        fixture.controller.dispatch(IdeCommand.Poll)
        fixture.controller.tick()

        val page = assertIs<IdePageState.Start>(fixture.controller.viewState().page)
        assertTrue(requireNotNull(page.error).message.contains("root"))
    }

    @Test
    fun `applied Kotlin edit starts latency before analysis rebuild and tick observes fresh state`() {
        val latency = ControllerRecordingVisibleLatencyTrace()
        val requests = ControllerRecordingAnalysisRequests()
        val fixture =
            ControllerFixture(
                preferences = preferences("demo", "src/main.kt"),
                visibleLatency = latency,
                analysisCoordinatorFactory = { workspace -> latencyCoordinator(workspace, requests, latency) },
            )
        fixture.startAndTick()
        latency.observed.clear()

        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))

        assertEquals(listOf(1L), latency.edits)
        latency.observed.clear()
        requests.publishFreshPresentation()
        assertTrue(latency.observed.isEmpty())
        fixture.controller.tick()
        assertEquals(listOf(1L), latency.observed)
    }

    @Test
    fun `analysis failure exposes detail once`() {
        val requests = ControllerRecordingAnalysisRequests()
        val failures = mutableListOf<IdeAnalysisFailure>()
        val fixture =
            ControllerFixture(
                preferences = preferences("demo", "src/main.kt"),
                analysisCoordinatorFactory = { workspace ->
                    latencyCoordinator(workspace, requests, IdeVisibleLatencyTrace.None)
                },
                analysisFailureReporter = IdeAnalysisFailureReporter(failures::add),
            )
        fixture.startAndTick()

        requests.publishFailure("completion exploded")
        fixture.controller.tick()

        assertEquals(
            "Analysis unavailable: completion exploded",
            ((fixture.controller.viewState().page as IdePageState.Workspace).value.status?.message),
        )
        assertEquals(
            listOf(IdeAnalysisFailure(VirtualSourcePath.kotlin("src/main.kt"), 0, "completion exploded")),
            failures,
        )

        fixture.controller.tick()
        assertEquals(1, failures.size)
        requests.publishFreshPresentation()
        fixture.controller.tick()
        assertIs<IdeAnalysisState.Active>(fixture.textEditor().analysis)
        assertEquals(null, fixture.workspaceView().status)
    }

    @Test
    fun `file switch and controller close drop unfinished latency`() {
        val latency = ControllerRecordingVisibleLatencyTrace()
        val requests = ControllerRecordingAnalysisRequests()
        val fixture =
            ControllerFixture(
                preferences = preferences("demo", "src/main.kt"),
                visibleLatency = latency,
                analysisCoordinatorFactory = { workspace -> latencyCoordinator(workspace, requests, latency) },
            )
        fixture.startAndTick()
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("x")))

        fixture.controller.dispatch(IdeCommand.OpenFile(ProjectPath.file("notes.txt")))
        fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.controller.tick()

        assertEquals(1, latency.drops)
        fixture.controller.close()
        assertEquals(2, latency.drops)
    }

    @Test
    fun `declaration opens a project target and back restores the exact editor position`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val source = fixture.textEditor().visibleLines.joinToString("\n")
        val token = source.indexOf("main").takeIf { it >= 0 } ?: source.indexOfFirst(Char::isJavaIdentifierPart)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(token + 1, extendSelection = false)))
        fixture.controller.dispatch(IdeCommand.ScrollEditor(lines = 1, columns = 3))
        val origin = fixture.textEditor()

        fixture.controller.dispatch(IdeCommand.GoToDeclaration())
        requests.completeNavigation(
            listOf(
                DeclarationLocation.Source(
                    DeclarationOrigin.Project,
                    VirtualSourcePath.kotlin("src/other.kt"),
                    EditorRange(1, 4),
                ),
            ),
            additionalLengths = mapOf(VirtualSourcePath.kotlin("src/other.kt") to 9),
        )
        fixture.controller.tick()
        fixture.controller.tick()

        assertEquals(ProjectPath.file("src/other.kt"), fixture.workspaceView().activeFile)
        assertEquals(1, fixture.textEditor().caretUtf16)

        fixture.controller.dispatch(IdeCommand.NavigateBack)
        fixture.controller.tick()

        val restored = fixture.textEditor()
        assertEquals(ProjectPath.file("src/main.kt"), fixture.workspaceView().activeFile)
        assertEquals(origin.caretUtf16, restored.caretUtf16)
        assertEquals(origin.firstVisibleLine, restored.firstVisibleLine)
        assertEquals(origin.firstVisibleColumn, restored.firstVisibleColumn)
    }

    @Test
    fun `cross-file declaration waits for dirty source save`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val source = fixture.textEditor().visibleLines.joinToString("\n")
        val token = source.indexOf("main").takeIf { it >= 0 } ?: source.indexOfFirst(Char::isJavaIdentifierPart)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(source.length, extendSelection = false)))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type(" ")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(token + 1, extendSelection = false)))

        fixture.controller.dispatch(IdeCommand.GoToDeclaration())
        requests.completeNavigation(
            listOf(
                DeclarationLocation.Source(
                    DeclarationOrigin.Project,
                    VirtualSourcePath.kotlin("src/other.kt"),
                    EditorRange(1, 4),
                ),
            ),
            additionalLengths = mapOf(VirtualSourcePath.kotlin("src/other.kt") to 9),
        )
        fixture.controller.tick()

        assertEquals(ProjectPath.file("src/main.kt"), fixture.workspaceView().activeFile)
        assertEquals(1, fixture.workspace.saveRequests.size)
        fixture.workspace.completeSave()
        fixture.controller.tick()
        fixture.controller.tick()

        assertEquals(ProjectPath.file("src/other.kt"), fixture.workspaceView().activeFile)
        assertEquals(1, fixture.textEditor().caretUtf16)
    }

    @Test
    fun `resource hover spans separators and survives Control on the same token`() {
        val module = AnalysisModuleIdentity("std.core", Hash256.of(ByteArray(32) { 9 }))
        val path = VirtualSourcePath.kotlin("lib/Ids.kt")
        val text = "val ores = \"#c:ores/iron-rich\""
        val range = EditorRange(text.indexOf('"'), text.length)
        val catalog = IdeAttachedSourceCatalog.of(mapOf(module to mapOf(path to text)), 1, 1, 64, 128)
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests, catalog)
        activateNavigation(fixture, requests)
        fixture.controller.dispatch(IdeCommand.GoToDeclaration(4))
        requests.completeNavigation(
            listOf(DeclarationLocation.Source(DeclarationOrigin.Platform(module), path, EditorRange(4, 8))),
            bundleLengths = mapOf(module to mapOf(path to text.length)),
        )
        fixture.controller.tick()
        requests.publishFreshPresentation()
        fixture.controller.tick()
        requests.hover = EditorExpressionInfo(path, range, "String", null, null)
        for (char in ":#o/-") {
            for (control in listOf(false, true)) {
                fixture.controller.dispatch(IdeCommand.SourcePointer(text.indexOf(char, range.startUtf16), control))
                val active = assertIs<IdeAnalysisState.Active>(fixture.textEditor().analysis)
                assertEquals(range, assertIs<IdeSemanticInteraction.Hover>(active.interaction).anchor.tokenRange)
            }
        }
    }

    @Test
    fun `attached analysis isolates matching paths tracks library origin and restores project diagnostics on back`() {
        val module = AnalysisModuleIdentity("std.core", Hash256.of(ByteArray(32) { 9 }))
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val second = VirtualSourcePath.kotlin("lib/Other.kt")
        val text = "class Sample"
        val range = EditorRange(6, 12)
        val catalog = IdeAttachedSourceCatalog.of(mapOf(module to mapOf(path to text, second to "class Other")), 1, 2, 64, 128)
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests, catalog)
        activateNavigation(fixture, requests)
        val project = fixture.textEditor().visibleLines
        val projectOffset = project.joinToString("\n").indexOf("main").coerceAtLeast(0)
        fixture.controller.dispatch(IdeCommand.GoToDeclaration(projectOffset))
        requests.completeNavigation(
            listOf(DeclarationLocation.Source(DeclarationOrigin.Platform(module), path, range)),
            bundleLengths = mapOf(module to mapOf(path to text.length)),
        )
        fixture.controller.tick()
        assertFalse(requests.diagnosticsEnabled)
        assertEquals(
            text,
            requests.snapshots
                .last()
                .sources.sources
                .single()
                .content
                .toByteArray()
                .decodeToString(),
        )
        val token = SemanticToken(path, range, SemanticCategory.Class)
        val warning =
            ru.lazyhat.compukters.ide.analysis.EditorDiagnostic(
                ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity.Error,
                "hidden",
                path,
                range,
            )
        requests.publishFreshPresentation(diagnostics = listOf(warning), semanticTokens = listOf(token))
        fixture.controller.tick()

        fun active() = assertIs<IdeAnalysisState.Active>(fixture.textEditor().analysis)
        assertEquals(listOf(token), active().presentation.semanticTokens)
        assertTrue(active().presentation.diagnostics.isEmpty())
        val link =
            ru.lazyhat.compukters.ide.analysis
                .HoverTypeLink("Sample", "class Sample", null, DeclarationLocation.Source(DeclarationOrigin.Project, path, range), 6)
        requests.hover = EditorExpressionInfo(path, range, "Sample", "class Sample", DeclarationOrigin.Project, typeLinks = listOf(link))
        fixture.controller.dispatch(IdeCommand.SourcePointer(7, false))
        val hover = assertIs<IdeSemanticInteraction.Hover>(active().interaction)
        assertEquals(DeclarationOrigin.Platform(module), hover.info.origin)
        assertEquals(
            DeclarationOrigin.Platform(module),
            hover.info.typeLinks
                .single()
                .location.origin,
        )
        val snapshotsBeforeJump = requests.snapshots.size
        fixture.controller.dispatch(IdeCommand.GoToDeclaration(7))
        requests.completeNavigation(listOf(DeclarationLocation.Source(DeclarationOrigin.Project, path, range)))
        fixture.controller.tick()
        assertEquals(snapshotsBeforeJump, requests.snapshots.size)
        assertEquals(IdeEditorSource.AttachedApi(module, path), fixture.textEditor().source)
        fixture.controller.dispatch(IdeCommand.GoToDeclaration(7))
        requests.completeNavigation(
            listOf(DeclarationLocation.Source(DeclarationOrigin.Platform(module), second, EditorRange(6, 11))),
            bundleLengths = mapOf(module to mapOf(second to 11)),
        )
        fixture.controller.tick()
        assertEquals(IdeEditorSource.AttachedApi(module, second), fixture.textEditor().source)
        assertTrue(fixture.textEditor().readOnly)
        fixture.controller.dispatch(IdeCommand.NavigateBack)
        assertEquals(IdeEditorSource.AttachedApi(module, path), fixture.textEditor().source)
        fixture.controller.dispatch(IdeCommand.NavigateBack)
        assertEquals(project, fixture.textEditor().visibleLines)
        assertTrue(requests.diagnosticsEnabled)
        assertFalse(fixture.textEditor().readOnly)
        assertTrue(fixture.workspace.saveRequests.isEmpty())
        fixture.controller.close()
    }

    @Test
    fun `attached declaration opens a read-only bundle-qualified preview`() {
        val bundle = AnalysisModuleIdentity("std.core", Hash256.of(ByteArray(32) { 9 }))
        val path = VirtualSourcePath.kotlin("compukter/api/Sample.kt")
        val text = "class Sample"
        val catalog = IdeAttachedSourceCatalog.of(mapOf(bundle to mapOf(path to text)), 1, 1, 64, 64)
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests, catalog)
        activateNavigation(fixture, requests)
        val source = fixture.textEditor().visibleLines.joinToString("\n")
        val token = source.indexOf("main").takeIf { it >= 0 } ?: source.indexOfFirst(Char::isJavaIdentifierPart)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(token + 1, extendSelection = false)))

        fixture.controller.dispatch(IdeCommand.GoToDeclaration())
        requests.completeNavigation(
            listOf(DeclarationLocation.Source(DeclarationOrigin.Platform(bundle), path, EditorRange(6, 12))),
            bundleLengths = mapOf(bundle to mapOf(path to text.length)),
        )
        fixture.controller.tick()

        val preview = fixture.textEditor()
        assertEquals(IdeEditorSource.AttachedApi(bundle, path), preview.source)
        assertTrue(preview.readOnly)
        assertEquals(6, preview.caretUtf16)
        assertTrue(preview.title.contains("std.core"))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("ignored")))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SelectAll))
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.Duplicate))
        assertEquals(text, fixture.textEditor().visibleLines.single())
        assertTrue(requireNotNull(fixture.workspaceView().status).message.contains("read-only"))
    }

    @Test
    fun `unavailable declaration reports status while multiple targets stay in chooser`() {
        val bundle = AnalysisModuleIdentity("missing.api", Hash256.of(ByteArray(32) { 7 }))
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val source = fixture.textEditor().visibleLines.joinToString("\n")
        val token = source.indexOf("main").takeIf { it >= 0 } ?: source.indexOfFirst(Char::isJavaIdentifierPart)
        fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(token + 1, extendSelection = false)))

        fixture.controller.dispatch(IdeCommand.GoToDeclaration())
        requests.completeNavigation(listOf(DeclarationLocation.SourceUnavailable(DeclarationOrigin.Platform(bundle))))
        fixture.controller.tick()
        assertTrue(requireNotNull(fixture.workspaceView().status).message.contains("missing.api"))

        fixture.controller.dispatch(IdeCommand.GoToDeclaration())
        requests.completeNavigation(
            listOf(
                DeclarationLocation.Source(DeclarationOrigin.Project, VirtualSourcePath.kotlin("src/main.kt"), EditorRange(0, 3)),
                DeclarationLocation.Source(DeclarationOrigin.Project, VirtualSourcePath.kotlin("src/main.kt"), EditorRange(4, 8)),
            ),
        )
        fixture.controller.tick()

        assertIs<IdeSemanticInteraction.Chooser>(
            fixture
                .textEditor()
                .analysis
                .let {
                    assertIs<ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState.Active>(it)
                }.interaction,
        )
        fixture.controller.dispatch(IdeCommand.MoveDeclarationChoice(1))
        fixture.controller.dispatch(IdeCommand.AcceptDeclarationChoice)
        assertEquals(4, fixture.textEditor().caretUtf16)
    }

    @Test
    fun `a fully visible declaration leaves the caret and viewport alone while a clipped one navigates`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val token =
            fixture
                .textEditor()
                .visibleLines
                .joinToString("\n")
                .indexOf("main")
        assertTrue(token > 0)
        val target =
            DeclarationLocation.Source(
                DeclarationOrigin.Project,
                VirtualSourcePath.kotlin("src/main.kt"),
                EditorRange(token, token + 4),
            )
        val origin = fixture.textEditor()
        val line = origin.visibleLines.first { "main" in it }
        val endColumn = line.indexOf("main") + 4
        for (width in listOf(endColumn, endColumn - 1)) {
            fixture.controller.updateEditorViewport(width, origin.visibleLines.size)
            fixture.controller.dispatch(IdeCommand.GoToDeclaration(token + 1))
            requests.completeNavigation(listOf(target))
            fixture.controller.tick()
            assertEquals(if (width == endColumn) origin.caretUtf16 else token, fixture.textEditor().caretUtf16)
        }
    }

    @Test
    fun `navigation history exposed by the controller evicts its 129th oldest position`() {
        val requests = ControllerRecordingAnalysisRequests()
        val fixture = navigationFixture(requests)
        activateNavigation(fixture, requests)
        val source = fixture.textEditor().visibleLines.joinToString("\n")
        val token = source.indexOf("main").takeIf { it >= 0 } ?: source.indexOfFirst(Char::isJavaIdentifierPart)

        repeat(129) { index ->
            val target = if (index % 2 == 0) 0 else 4
            fixture.controller.dispatch(IdeCommand.GoToDeclaration(token + 1))
            requests.completeNavigation(
                listOf(
                    DeclarationLocation.Source(
                        DeclarationOrigin.Project,
                        VirtualSourcePath.kotlin("src/main.kt"),
                        EditorRange(target, target + 1),
                    ),
                ),
            )
            fixture.controller.tick()
        }

        repeat(128) { fixture.controller.dispatch(IdeCommand.NavigateBack) }
        val oldestRetained = fixture.textEditor().caretUtf16
        fixture.controller.dispatch(IdeCommand.NavigateBack)

        assertEquals(0, oldestRetained)
        assertEquals(oldestRetained, fixture.textEditor().caretUtf16)
    }

    @Test
    fun `declaration event from an old project generation is ignored`() {
        val fixture = ControllerFixture(preferences = preferences("demo", "src/main.kt"))
        fixture.startAndTick()
        val oldGeneration = fixture.controller.viewState().generation

        fixture.controller.dispatch(IdeCommand.CreateProject("fresh"))
        fixture.eventQueue.offer(
            IdeEvent.DeclarationResolved(
                oldGeneration,
                operationId = 0,
                IdeDeclarationOutcome.Failed("stale declaration must stay hidden"),
            ),
        )
        fixture.controller.tick()

        assertEquals("fresh", fixture.workspaceView().project.directoryName)
        assertEquals(null, fixture.workspaceView().status)
    }

    private fun latencyCoordinator(
        workspace: ControlledWorkspace,
        requests: ControllerRecordingAnalysisRequests,
        latency: IdeVisibleLatencyTrace,
    ) = IdeAnalysisCoordinator(
        IdeAnalysisInputLoader(workspace::buildInput),
        IdeAnalysisSnapshotFactory { input, path, text, _ -> latencyAnalysisSnapshot(input.sources, path, text) },
        IdeAnalysisRequestFactory { sink -> requests.apply { this.sink = sink } },
        latency,
        platformCatalog = TEST_PLATFORM_CATALOG,
        preparationScheduler = ru.lazyhat.compukters.ide.client.analysis.ImmediateAnalysisTaskScheduler,
    )

    private fun navigationFixture(
        requests: ControllerRecordingAnalysisRequests,
        attachedSources: IdeAttachedSourceCatalog = IdeAttachedSourceCatalog.empty(),
        maxDocuments: Int = 128,
    ): ControllerFixture =
        ControllerFixture(
            limits =
                ru.lazyhat.compukters.ide.client
                    .IdeClientLimits(projectDocuments = maxDocuments),
            preferences = preferences("demo", "src/main.kt"),
            analysisCoordinatorFactory = { workspace ->
                IdeAnalysisCoordinator(
                    IdeAnalysisInputLoader(workspace::buildInput),
                    IdeAnalysisSnapshotFactory { input, path, text, _ -> latencyAnalysisSnapshot(input.sources, path, text) },
                    IdeAnalysisRequestFactory { sink -> requests.apply { this.sink = sink } },
                    attachedSources = attachedSources,
                    platformCatalog = TEST_PLATFORM_CATALOG,
                    preparationScheduler = ru.lazyhat.compukters.ide.client.analysis.ImmediateAnalysisTaskScheduler,
                )
            },
        )

    private fun activateNavigation(
        fixture: ControllerFixture,
        requests: ControllerRecordingAnalysisRequests,
    ) {
        fixture.startAndTick()
        requests.publishFreshPresentation()
        fixture.controller.tick()
    }
}

internal class ControllerFixture(
    preferences: IdePreferences? = null,
    additionalProject: Boolean = false,
    analysisCoordinatorFactory: ((ControlledWorkspace) -> ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisCoordinator)? = null,
    targetCoordinatorFactory: ((MutableClock) -> ru.lazyhat.compukters.ide.client.target.IdeTargetCoordinator)? = null,
    tooling: CompletableFuture<IdeClientTooling>? = null,
    visibleLatency: IdeVisibleLatencyTrace = IdeVisibleLatencyTrace.None,
    analysisFailureReporter: IdeAnalysisFailureReporter = IdeAnalysisFailureReporter.None,
    limits: ru.lazyhat.compukters.ide.client.IdeClientLimits =
        ru.lazyhat.compukters.ide.client
            .IdeClientLimits(),
    val workspace: ControlledWorkspace = ControlledWorkspace(additionalProject),
    buildCoordinatorFactory: ((ControlledWorkspace, MutableClock) -> IdeBuildCoordinator)? = null,
) {
    val clock = MutableClock()
    val preferences = MemoryPreferences(preferences)
    val buildCoordinator = buildCoordinatorFactory?.invoke(workspace, clock)
    val analysisCoordinator = analysisCoordinatorFactory?.invoke(workspace)
    val targetCoordinator = targetCoordinatorFactory?.invoke(clock)
    val eventQueue = BoundedIdeEventQueue(64)
    val controller =
        IdeClientController(
            workspace,
            this.preferences,
            clock,
            eventQueue,
            limits = limits,
            buildCoordinator = buildCoordinator,
            analysisCoordinator = analysisCoordinator,
            targetCoordinator = targetCoordinator,
            tooling = tooling,
            visibleLatency = visibleLatency,
            analysisFailureReporter = analysisFailureReporter,
        )

    fun startAndTick() {
        controller.start()
        controller.tick()
        controller.tick()
        controller.tick()
    }

    fun workspaceView() = assertIs<IdePageState.Workspace>(controller.viewState().page).value

    fun textEditor() = assertIs<IdeEditorView.Text>(workspaceView().editor)
}

internal class MutableClock(
    var now: Long = 0,
) : IdeControllerClock {
    override fun nowMillis(): Long = now
}

internal class MemoryPreferences(
    private var value: IdePreferences?,
) : IdePreferencesStore {
    override fun load(): IdePreferences? = value

    override fun save(preferences: IdePreferences) {
        value = preferences
    }

    fun current(): IdePreferences? = value
}

internal class ControlledWorkspace(
    additionalProject: Boolean = false,
) : IdeWorkspace {
    private val root = createTempDirectory("compukters-controller-")
    val descriptor = ProjectCatalog.open(root).create("demo")
    private val additionalDescriptor = if (additionalProject) ProjectCatalog.open(root).create("second") else null
    private val main = ProjectPath.file("src/main.kt")
    private val notes = ProjectPath.file("notes.txt")
    private val other = ProjectPath.file("src/other.kt")
    val openResults = mutableMapOf<ProjectPath, ProjectFileOpenResult>()
    val saveRequests = mutableListOf<IdeSaveRequest>()
    var inspectEnabled = false
    val inspections = mutableListOf<CompletableFuture<GitResult?>>()
    var catalogResult: CompletableFuture<List<ProjectDescriptor>>? = null
    var treeResult: CompletableFuture<ProjectTree>? = null

    override fun inspectGit(
        project: ProjectHandle,
        source: GitOperation.SourceChanges?,
        cancellation: ru.lazyhat.compukters.ide.git.GitCancellation,
        includeHistory: Boolean,
    ): CompletableFuture<GitResult?> =
        if (inspectEnabled) CompletableFuture<GitResult?>().also(inspections::add) else CompletableFuture.completedFuture(null)

    val gitRequests = mutableListOf<Pair<ProjectHandle, GitOperation>>()
    private val pendingGitResults = ArrayDeque<CompletableFuture<GitResult>>()

    override fun git(
        project: ProjectHandle,
        operation: GitOperation,
        credentials: ru.lazyhat.compukters.ide.git.GitCredentials?,
        cancellation: ru.lazyhat.compukters.ide.git.GitCancellation,
    ): CompletableFuture<GitResult> {
        gitRequests += project to operation
        return CompletableFuture<GitResult>().also(pendingGitResults::addLast)
    }

    fun failGit(message: String) {
        pendingGitResults.removeFirst().completeExceptionally(IllegalStateException(message))
    }

    fun completeGit(result: GitResult) {
        pendingGitResults.removeFirst().complete(result)
    }

    val openRequests = mutableListOf<ProjectPath>()
    var buildInputBarrier: CompletableFuture<IdeBuildInput>? = null
    var buildInputRequests = 0
    var includeAllSources = false
    private val pendingSaves = ArrayDeque<CompletableFuture<IdeSaveResult>>()

    init {
        descriptor.handle.canonicalPath
            .resolve(notes.value)
            .toFile()
            .writeText("notes")
        descriptor.handle.canonicalPath
            .resolve(other.value)
            .toFile()
            .writeText("val other")
        val store = ProjectDocumentStore(descriptor.handle)
        val manifest = ProjectPath.file("compukter.toml")
        openResults[manifest] = ProjectFileOpenResult.Text(store.open(manifest))
        openResults[main] = ProjectFileOpenResult.Text(store.open(main))
        openResults[notes] = ProjectFileOpenResult.Text(store.open(notes))
        openResults[other] = ProjectFileOpenResult.Text(store.open(other))
    }

    override fun projects(): CompletableFuture<List<ProjectDescriptor>> =
        catalogResult ?: completed(listOfNotNull(descriptor, additionalDescriptor))

    override fun renameProject(
        project: ProjectDescriptor,
        name: String,
    ) = completeCall {
        ProjectCatalog.open(root).rename(project, name)
        ProjectCatalog.open(root).projects()
    }

    override fun removeProject(project: ProjectDescriptor) =
        completeCall {
            ProjectCatalog.open(root).remove(project)
            ProjectCatalog.open(root).projects()
        }

    override fun importProject(root: String) =
        completeCall {
            ProjectCatalog.open(this.root).register(
                java.nio.file.Path
                    .of(root),
            )
        }

    override fun createProject(name: String): CompletableFuture<ProjectDescriptor> = completeCall { ProjectCatalog.open(root).create(name) }

    override fun tree(project: ProjectHandle): CompletableFuture<ProjectTree> =
        treeResult ?: completeCall { ProjectTreeStore(project).scan() }

    override fun open(
        project: ProjectHandle,
        path: ProjectPath,
    ): CompletableFuture<ProjectFileOpenResult> {
        openRequests += path
        return if (project == descriptor.handle) {
            completed(requireNotNull(openResults[path]) { "missing fake result for $path" })
        } else {
            completeCall { ProjectFileOpenResult.Text(ProjectDocumentStore(project).open(path)) }
        }
    }

    override fun save(request: IdeSaveRequest): CompletableFuture<IdeSaveResult> {
        saveRequests += request
        return CompletableFuture<IdeSaveResult>().also(pendingSaves::addLast)
    }

    override fun admitDelete(
        project: ProjectHandle,
        paths: Set<ProjectPath>,
    ): CompletableFuture<AdmittedProjectDelete> = completeCall { ProjectTreeStore(descriptor.handle).admitDelete(paths) }

    fun completeSave() {
        val request = saveRequests.last()
        val snapshot = DocumentSnapshot(request.path, request.text, revision(saveRequests.size + 1))
        pendingSaves.removeFirst().complete(DocumentSaveResult.Saved(snapshot))
    }

    fun completeSaveFailure() {
        pendingSaves.removeFirst().completeExceptionally(java.io.IOException("Test disk failure"))
    }

    fun completeSaveConflict() {
        val request = saveRequests.last()
        pendingSaves.removeFirst().complete(DocumentSaveResult.Conflict(request.expected, FileRevision.Absent))
    }

    fun installLock(bytes: ByteArray) {
        descriptor.handle.canonicalPath
            .resolve("compukter.lock")
            .toFile()
            .writeBytes(bytes)
    }

    fun replaceMainExternally(text: String) {
        descriptor.handle.canonicalPath
            .resolve(main.value)
            .toFile()
            .writeText(text)
        openResults[main] = ProjectFileOpenResult.Text(ProjectDocumentStore(descriptor.handle).open(main))
    }

    fun replaceSourceExternally(
        path: ProjectPath,
        text: String,
    ) {
        descriptor.handle.canonicalPath
            .resolve(path.value)
            .toFile()
            .writeText(text)
        openResults[path] = ProjectFileOpenResult.Text(ProjectDocumentStore(descriptor.handle).open(path))
    }

    fun invalidateProjectRoot() {
        val oldRoot = descriptor.handle.canonicalPath
        val displaced = root.resolve("demo-displaced")
        java.nio.file.Files
            .move(oldRoot, displaced)
        java.nio.file.Files
            .createDirectory(oldRoot)
    }

    override fun mutate(request: IdeMutationRequest): CompletableFuture<ProjectMutationResult> =
        completeCall {
            val store = ProjectTreeStore(descriptor.handle)
            when (request) {
                is IdeMutationRequest.CreateText -> store.createText(request.path)
                is IdeMutationRequest.CreateDirectory -> store.createDirectory(request.path)
                is IdeMutationRequest.Rename -> store.rename(request.source, request.target)
                is IdeMutationRequest.Transfer -> store.transfer(request.source, request.target, request.expected, request.move)
                is IdeMutationRequest.Delete -> store.delete(request.admitted)
            }
        }

    override fun importTree(
        project: ProjectHandle,
        import: ProjectImport,
    ): CompletableFuture<ProjectMutationResult> = completeCall { ProjectTreeStore(project).importTree(import) }

    var configurationRequests = 0
    var configurationBarrier: CompletableFuture<IdeProjectConfiguration>? = null

    override fun projectConfiguration(project: ProjectHandle): CompletableFuture<IdeProjectConfiguration> {
        configurationRequests++
        configurationBarrier?.let { return it }
        val root = project.canonicalPath
        return completed(
            IdeProjectConfiguration(
                project,
                root.resolve("compukter.toml").toFile().readBytes(),
                root
                    .resolve("compukter.lock")
                    .toFile()
                    .takeIf { it.exists() }
                    ?.readBytes(),
            ),
        )
    }

    override fun buildInput(project: ProjectHandle): CompletableFuture<IdeBuildInput> {
        buildInputRequests++
        buildInputBarrier?.let { return it }
        val root = descriptor.handle.canonicalPath
        val source = saveRequests.lastOrNull()?.text ?: assertIs<ProjectFileOpenResult.Text>(openResults.getValue(main)).snapshot.text
        return completed(
            IdeBuildInput(
                descriptor.handle,
                root.resolve("compukter.toml").toFile().readBytes(),
                root
                    .resolve("compukter.lock")
                    .toFile()
                    .takeIf { it.exists() }
                    ?.readBytes(),
                ProjectSnapshot.of(
                    if (includeAllSources) {
                        openResults.filterKeys { it.value.endsWith(".kt") }.map { (path, result) ->
                            ProjectSource(
                                VirtualSourcePath.kotlin(path.value),
                                BinaryValue.of(assertIs<ProjectFileOpenResult.Text>(result).snapshot.text.encodeToByteArray()),
                            )
                        }
                    } else {
                        listOf(ProjectSource(VirtualSourcePath.kotlin(main.value), BinaryValue.of(source.encodeToByteArray())))
                    },
                    WorkerLimits(sourceFiles = 8, sourceFileBytes = 4096, sourceBytes = 8192),
                ),
            ),
        )
    }

    override fun close() = Unit

    private fun <T> completed(value: T) = CompletableFuture.completedFuture(value)

    private fun <T> completeCall(action: () -> T): CompletableFuture<T> =
        runCatching(action).fold(::completed) { failure -> CompletableFuture<T>().also { it.completeExceptionally(failure) } }
}

internal fun preferences(
    project: String,
    file: String,
): IdePreferences = IdePreferences.admit(project, file, 0, 0, 0, 240, 160, true)

private fun revision(seed: Int) = FileRevision.Present(Hash256.of(ByteArray(32) { seed.toByte() }))

internal class ControllerRecordingAnalysisRequests : AnalysisRequestCoordinator {
    lateinit var sink: AnalysisResultSink
    val snapshots = mutableListOf<AdmittedAnalysisSnapshot>()
    private val navigation = ArrayDeque<CompletableFuture<AnalysisClientResult>>()
    private val occurrences = ArrayDeque<CompletableFuture<List<AnalysisClientResult>>>()
    private val renames = ArrayDeque<Pair<AdmittedAnalysisSnapshot, CompletableFuture<AnalysisClientResult>>>()

    override fun rename(
        path: VirtualSourcePath,
        offsetUtf16: Int,
        newName: String,
    ): CompletableFuture<AnalysisClientResult> =
        CompletableFuture<AnalysisClientResult>().also {
            renames.addLast(snapshots.last() to it)
        }

    fun completeRename(locations: List<DeclarationLocation.Source>) {
        val (snapshot, future) = renames.removeFirst()
        val lengths =
            snapshot.sources.sources.associate {
                it.path to
                    it.content
                        .toByteArray()
                        .decodeToString()
                        .length
            }
        future.complete(AnalysisClientResult.Success(AnalysisResult.References.create(snapshot.identity, locations, lengths)))
    }

    override fun cancelSymbolOccurrences() {
        occurrences.clear()
    }

    var hover: EditorExpressionInfo? = null
    var diagnosticsEnabled = true

    override fun setDiagnosticsEnabled(
        enabled: Boolean,
        activePath: VirtualSourcePath,
    ) {
        diagnosticsEnabled = enabled
    }

    override fun hoverInfo(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> =
        CompletableFuture.completedFuture(
            AnalysisClientResult.Success(
                AnalysisResult.ExpressionInfo.create(
                    snapshots.last().identity,
                    hover,
                    mapOf(path to (hover?.range?.endUtf16 ?: 0)),
                ),
            ),
        )

    override fun symbolOccurrences(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<List<AnalysisClientResult>> = CompletableFuture<List<AnalysisClientResult>>().also(occurrences::addLast)

    fun completeOccurrences(ranges: List<EditorRange>) {
        val snapshot = snapshots.last()
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val lengths =
            snapshot.sources.sources.associate {
                it.path to
                    it.content
                        .toByteArray()
                        .decodeToString()
                        .length
            }
        val locations = ranges.map { DeclarationLocation.Source(DeclarationOrigin.Project, path, it) }
        occurrences.removeFirst().complete(
            listOf(
                AnalysisClientResult.Success(AnalysisResult.References.create(snapshot.identity, locations.drop(1), lengths)),
                AnalysisClientResult.Success(AnalysisResult.Declaration.create(snapshot.identity, locations.take(1), lengths)),
            ),
        )
    }

    override fun sourceChanged(
        snapshot: AdmittedAnalysisSnapshot,
        activePath: VirtualSourcePath,
    ) {
        snapshots += snapshot
    }

    override fun automaticCompletion(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ) = Unit

    override fun manualCompletion(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> = CompletableFuture()

    override fun declaration(
        path: VirtualSourcePath,
        offsetUtf16: Int,
    ): CompletableFuture<AnalysisClientResult> = CompletableFuture<AnalysisClientResult>().also(navigation::addLast)

    override fun close() = Unit

    fun publishFreshPresentation(
        diagnostics: List<ru.lazyhat.compukters.ide.analysis.EditorDiagnostic> = emptyList(),
        peripheralLookups: List<ru.lazyhat.compukters.ide.analysis.PeripheralLookup> = emptyList(),
        semanticTokens: List<SemanticToken> = emptyList(),
    ) {
        val snapshot = snapshots.last()
        val lengths =
            snapshot.sources.sources.associate {
                it.path to
                    it.content
                        .toByteArray()
                        .decodeToString()
                        .length
            }
        sink.publish(
            AnalysisClientResult.Success(
                AnalysisResult.Presentation(
                    snapshot.identity,
                    SnapshotPresentation.create(
                        snapshot.identity,
                        lengths,
                        diagnostics = diagnostics,
                        semanticTokens = semanticTokens,
                        peripheralLookups = peripheralLookups,
                    ),
                ),
            ),
        )
    }

    fun publishFailure(detail: String) {
        sink.publish(AnalysisClientResult.Failure(AnalysisFailureKind.InternalAnalysis, detail))
    }

    fun completeNavigation(
        locations: List<DeclarationLocation>,
        additionalLengths: Map<VirtualSourcePath, Int> = emptyMap(),
        bundleLengths: Map<AnalysisModuleIdentity, Map<VirtualSourcePath, Int>> = emptyMap(),
    ) {
        val snapshot = snapshots.last()
        val lengths =
            snapshot.sources.sources.associate {
                it.path to
                    it.content
                        .toByteArray()
                        .decodeToString()
                        .length
            } + additionalLengths
        navigation.removeFirst().complete(
            AnalysisClientResult.Success(
                AnalysisResult.Declaration.create(
                    snapshot.identity,
                    locations,
                    lengths,
                    platformSourceLengthsUtf16 = bundleLengths,
                ),
            ),
        )
    }
}

private class ControllerRecordingVisibleLatencyTrace : IdeVisibleLatencyTrace {
    val edits = mutableListOf<Long>()
    val observed = mutableListOf<Long>()
    var drops = 0

    override fun editApplied(documentRevision: Long) {
        edits += documentRevision
    }

    override fun automaticCompletionExpected(documentRevision: Long) = Unit

    override fun analysisPublished(
        kind: IdeVisibleLatencyKind,
        documentRevision: Long,
    ) = Unit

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
    ) = Unit

    override fun dropActive() {
        drops++
    }
}

internal fun latencyAnalysisSnapshot(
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
    val profile = AnalysisProfileIdentity(Hash256.of(ByteArray(32) { 5 }))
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
