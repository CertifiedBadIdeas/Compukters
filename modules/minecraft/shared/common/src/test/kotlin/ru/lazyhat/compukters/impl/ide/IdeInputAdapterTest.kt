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
 */

package ru.lazyhat.compukters.impl.ide

import ru.lazyhat.compukters.compiler.worker.protocol.Hash256
import ru.lazyhat.compukters.compiler.worker.protocol.VirtualSourcePath
import ru.lazyhat.compukters.ide.analysis.AnalysisProfileIdentity
import ru.lazyhat.compukters.ide.analysis.AnalysisSnapshotIdentity
import ru.lazyhat.compukters.ide.analysis.EditorDiagnostic
import ru.lazyhat.compukters.ide.analysis.EditorDiagnosticSeverity
import ru.lazyhat.compukters.ide.analysis.SourceSnapshotId
import ru.lazyhat.compukters.ide.client.IdeClientLimits
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisPresentation
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState
import ru.lazyhat.compukters.ide.client.analysis.IdeDeclarationTarget
import ru.lazyhat.compukters.ide.client.analysis.IdeSemanticAnchor
import ru.lazyhat.compukters.ide.client.analysis.IdeSemanticInteraction
import ru.lazyhat.compukters.ide.client.files.IdeComputerNode
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeDiagnosticRow
import ru.lazyhat.compukters.ide.client.state.IdeDialogState
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.client.state.IdeHorizontalDirection
import ru.lazyhat.compukters.ide.client.state.IdeMoveDirection
import ru.lazyhat.compukters.ide.client.state.IdeProjectSummary
import ru.lazyhat.compukters.ide.client.state.IdeVerticalDirection
import ru.lazyhat.compukters.ide.client.target.IdeDeploymentPath
import ru.lazyhat.compukters.ide.client.target.IdeExecutableRevision
import ru.lazyhat.compukters.ide.client.target.IdeTargetFileKind
import ru.lazyhat.compukters.ide.client.target.IdeTargetFileMetadata
import ru.lazyhat.compukters.ide.client.target.IdeTargetVirtualPath
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.ide.highlight.KotlinLexicalSnapshot
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.ProjectFileKind
import ru.lazyhat.compukters.ide.project.tree.ProjectTreeEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IdeInputAdapterTest {
    @Test
    fun `range selection follows visible order and ctrl toggles individual paths`() {
        val selection = IdeExplorerSelection()
        val paths = listOf("src/a.kt", "src/b.kt", "src/c.kt", "src/d.kt").map(ProjectPath::file)
        val rows = paths.map { IdeExplorerRow.ProjectEntry(ProjectTreeEntry(it, ProjectFileKind.Text(1), null)) }
        selection.select(paths[2])
        selection.extend(paths[0], rows, range = true, additive = false)
        assertEquals(paths.take(3).toSet(), selection.paths)
        selection.extend(paths[1], rows, range = true, additive = false)
        assertEquals(setOf(paths[1], paths[2]), selection.paths)
        selection.extend(paths[1], rows, range = false, additive = true)
        assertEquals(setOf(paths[2]), selection.paths)
        selection.extend(paths[3], rows, range = false, additive = true)
        selection.context(paths[2])
        assertEquals(setOf(paths[2], paths[3]), selection.paths)
        selection.context(paths[0])
        assertEquals(setOf(paths[0]), selection.paths)
    }

    @Test
    fun `find clipboard shortcuts only affect selected query text`() {
        val commands = mutableListOf<IdeCommand>()
        val writes = mutableListOf<String>()
        val adapter =
            IdeInputAdapter(commands::add, IdeClipboard { "next" }, IdeClientLimits(), clipboardWriter = IdeClipboardWriter(writes::add))
        val focus = IdeFocusState.Editor.copy(findVisible = true, findFocused = true, findSelectedText = "😀")
        adapter.keyPressed(key(IdeKeyCode.X, IdeModifier.CONTROL), focus)
        adapter.keyPressed(key(IdeKeyCode.X, IdeModifier.CONTROL), focus.copy(findSelectedText = null))
        adapter.keyPressed(key(IdeKeyCode.V, IdeModifier.CONTROL), focus)
        assertEquals(listOf("😀"), writes)
        assertEquals(
            listOf<IdeCommand>(IdeCommand.EditFind(IdeEditorInput.Cut), IdeCommand.EditFind(IdeEditorInput.Paste("next"))),
            commands,
        )
    }

    @Test
    fun `Alt arrows move source lines before completion and declaration choices but respect other focus`() {
        val fixture = fixture()
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.UP, IdeModifier.ALT), IdeFocusState.Editor))
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.DOWN, IdeModifier.ALT), IdeFocusState.Editor.copy(completionVisible = true)))
        assertTrue(
            fixture.adapter.keyPressed(key(IdeKeyCode.UP, IdeModifier.ALT), IdeFocusState.Editor.copy(declarationChooserVisible = true)),
        )
        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.Edit(IdeEditorInput.MoveLines(IdeVerticalDirection.Up)),
                IdeCommand.DismissCompletion,
                IdeCommand.Edit(IdeEditorInput.MoveLines(IdeVerticalDirection.Down)),
                IdeCommand.DismissSemanticInteraction,
                IdeCommand.Edit(IdeEditorInput.MoveLines(IdeVerticalDirection.Up)),
            ),
            fixture.commands,
        )
        val count = fixture.commands.size
        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.UP, IdeModifier.ALT), IdeFocusState(IdeFocusArea.Terminal)))
        fixture.adapter.keyPressed(key(IdeKeyCode.UP, IdeModifier.ALT), IdeFocusState.Editor.copy(findVisible = true, findFocused = true))
        fixture.adapter.keyPressed(key(IdeKeyCode.UP, IdeModifier.ALT), IdeFocusState(IdeFocusArea.Git).copy(gitVisible = true))
        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.UP, IdeModifier.ALT or IdeModifier.SHIFT), IdeFocusState.Editor))
        assertTrue(fixture.commands.drop(count).none { it is IdeCommand.Edit })
    }

    @Test
    fun `Ctrl D duplicates only in source editor focus`() {
        val fixture = fixture(clipboard = "unchanged")
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.D, IdeModifier.CONTROL), IdeFocusState.Editor))
        assertEquals(listOf<IdeCommand>(IdeCommand.Edit(IdeEditorInput.Duplicate)), fixture.commands)
        for (modifiers in listOf(0, IdeModifier.CONTROL or IdeModifier.SHIFT, IdeModifier.CONTROL or IdeModifier.ALT)) {
            assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.D, modifiers), IdeFocusState.Editor))
        }
        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.D, IdeModifier.CONTROL), IdeFocusState(IdeFocusArea.Terminal)))
        fixture.adapter.keyPressed(
            key(IdeKeyCode.D, IdeModifier.CONTROL),
            IdeFocusState.Editor.copy(findVisible = true, findFocused = true),
        )
        fixture.adapter.keyPressed(key(IdeKeyCode.D, IdeModifier.CONTROL), IdeFocusState(IdeFocusArea.Git).copy(gitVisible = true))
        assertEquals(listOf<IdeCommand>(IdeCommand.Edit(IdeEditorInput.Duplicate)), fixture.commands)
    }

    @Test
    fun `project sync and build dispatch separate commands`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        for (action in listOf(IdeHitAction.SyncProject, IdeHitAction.Build)) {
            val target = IdeHitTarget(action, IdeRect(20, 20, 60, 38), true, null, IdeFocusGroup.Page, 70)
            assertTrue(fixture.adapter.pointerClicked(30.0, 30.0, 0, IdePointerContext(geometry, hitTargets = listOf(target))))
        }
        assertEquals(listOf(IdeCommand.Resolve, IdeCommand.Build), fixture.commands.filterNot { it == IdeCommand.PointerActivity })
    }

    @Test
    fun `import candidate click chooses the explicit row`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val bounds = IdeRect(geometry.editor.left + 20, geometry.editor.top + 30, geometry.editor.left + 160, geometry.editor.top + 50)
        val target =
            IdeHitTarget(
                IdeHitAction.ImportFixChoice,
                bounds,
                enabled = true,
                tooltip = null,
                focusGroup = IdeFocusGroup.Page,
                zIndex = IdeDrawLayers.Z_POPUP_TARGET,
                choiceIndex = 2,
            )
        assertTrue(
            fixture.adapter.pointerClicked(
                bounds.left + 2.0,
                bounds.top + 2.0,
                0,
                IdePointerContext(geometry, hitTargets = listOf(target)),
            ),
        )
        assertEquals(IdeCommand.AcceptImportFix(2), fixture.commands.first())
    }

    @Test
    fun `Alt Enter opens import fixes and chooser keys leave the caret untouched`() {
        val fixture = fixture()
        fixture.adapter.keyPressed(key(IdeKeyCode.ENTER, IdeModifier.ALT), IdeFocusState.Editor)
        assertEquals(listOf<IdeCommand>(IdeCommand.ShowImportFixes), fixture.commands)
        fixture.commands.clear()
        val focus = IdeFocusState.Editor.copy(importFixesVisible = true)
        for (key in listOf(IdeKeyCode.DOWN, IdeKeyCode.UP, IdeKeyCode.PAGE_DOWN, IdeKeyCode.ENTER, IdeKeyCode.ESCAPE)) {
            assertTrue(fixture.adapter.keyPressed(key(key), focus))
        }
        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.MoveImportFix(1),
                IdeCommand.MoveImportFix(-1),
                IdeCommand.MoveImportFix(8),
                IdeCommand.AcceptImportFix(),
                IdeCommand.DismissImportFixes,
            ),
            fixture.commands,
        )
        fixture.commands.clear()
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.LEFT), focus))
        assertEquals(IdeCommand.DismissImportFixes, fixture.commands.first())
        assertTrue(fixture.commands.last() is IdeCommand.Edit)
        fixture.commands.clear()
        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.ENTER, IdeModifier.ALT), IdeFocusState.Tree))
        assertTrue(fixture.commands.isEmpty())
        fixture.adapter.keyPressed(key(IdeKeyCode.ENTER, IdeModifier.ALT), focus.copy(findVisible = true, findFocused = true))
        assertTrue(fixture.commands.none { it == IdeCommand.ShowImportFixes })
    }

    @Test
    fun `domain dialog blocks search semantic navigation and editor shortcuts`() {
        val fixture = fixture()
        val focus =
            IdeFocusState.Editor.copy(
                dialog = IdeDialogState.Confirmation("Delete", "Sure?", 1),
                findVisible = true,
                findFocused = true,
                declarationChooserVisible = true,
                parameterInfoVisible = true,
                completionVisible = true,
                importFixesVisible = true,
            )
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.S, IdeModifier.CONTROL), focus))
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.DOWN), focus))
        assertFalse(fixture.adapter.charTyped(IdeCharacterInput("😀"), focus))
        assertTrue(fixture.commands.isEmpty())
        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), focus)
        assertEquals(listOf<IdeCommand>(IdeCommand.CancelDialog), fixture.commands)
    }

    @Test
    fun `focused search owns clipboard and shortcuts before every editor popup then returns to source`() {
        val fixture = fixture(clipboard = "😀text")
        val focus =
            IdeFocusState.Editor.copy(
                findVisible = true,
                findFocused = true,
                declarationChooserVisible = true,
                parameterInfoVisible = true,
                completionVisible = true,
                importFixesVisible = true,
            )
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.S, IdeModifier.CONTROL), focus))
        assertTrue(fixture.commands.isEmpty())
        fixture.adapter.keyPressed(IdeKeyInput(IdeKeyCode.V, IdeModifier.CONTROL, paste = true), focus)
        fixture.adapter.charTyped(IdeCharacterInput("λ"), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.TAB), focus)
        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.EditFind(IdeEditorInput.Paste("😀text")),
                IdeCommand.EditFind(IdeEditorInput.Type("λ")),
                IdeCommand.FocusFind(false),
            ),
            fixture.commands,
        )
        fixture.commands.clear()
        fixture.adapter.charTyped(IdeCharacterInput("λ"), focus.copy(findFocused = false))
        assertEquals(listOf<IdeCommand>(IdeCommand.Edit(IdeEditorInput.Type("λ"))), fixture.commands)
    }

    @Test
    fun `scrolling project list opens the displayed project using its absolute index`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val projects = (0 until 40).map { IdeProjectSummary("project$it", "Project $it", "/tmp/project$it") }
        val state =
            ru.lazyhat.compukters.ide.client.state.IdeViewState
                .startPage(projects)
        val first = IdeRenderer.extract(state, geometry)
        val row = first.hitTargets.first { it.action == IdeHitAction.ProjectChoice }.bounds
        assertTrue(
            fixture.adapter.scroll(
                row.left + 2.0,
                row.top + 2.0,
                0.0,
                -1.0,
                IdePointerContext(geometry, projects = projects, hitTargets = first.hitTargets),
            ),
        )
        assertEquals(1, fixture.adapter.projectFirstRow)
        val scrolled = IdeRenderer.extract(state, geometry, projectFirstRow = fixture.adapter.projectFirstRow)
        val selected = scrolled.hitTargets.first { it.action == IdeHitAction.ProjectChoice }
        assertTrue(
            fixture.adapter.pointerClicked(
                selected.bounds.left + 2.0,
                selected.bounds.top + 2.0,
                0,
                IdePointerContext(geometry, projects = projects, hitTargets = scrolled.hitTargets),
            ),
        )
        assertEquals(
            projects[selected.choiceIndex!!].directoryName,
            fixture.commands
                .filterIsInstance<IdeCommand.OpenProject>()
                .single()
                .directoryName,
        )
    }

    @Test
    fun `external projects cannot be routed through folder deletion even with a stale target`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val external = IdeProjectSummary(".registered-outside", "Outside", "/tmp/outside", external = true)

        fun target(action: IdeHitAction) =
            IdeHitTarget(action, IdeRect(20, 20, 180, 38), true, null, IdeFocusGroup.Page, 70, choiceIndex = 0)
        assertFalse(
            fixture.adapter.pointerClicked(
                30.0,
                30.0,
                0,
                IdePointerContext(geometry, projects = listOf(external), hitTargets = listOf(target(IdeHitAction.DeleteProjectFolder))),
            ),
        )
        assertTrue(fixture.commands.isEmpty())
        assertTrue(
            fixture.adapter.pointerClicked(
                30.0,
                30.0,
                0,
                IdePointerContext(geometry, projects = listOf(external), hitTargets = listOf(target(IdeHitAction.ForgetExternalProject))),
            ),
        )
        assertEquals(IdeCommand.RequestRemoveProject(external.directoryName), fixture.commands.first())
    }

    @Test
    fun `bottom history scrolling does not scroll editor or Commit`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val context =
            IdePointerContext(geometry, bottomTab = ru.lazyhat.compukters.ide.client.state.IdeBottomTab.GitLog, bottomScrollMaximum = 7)
        assertTrue(fixture.adapter.scroll(geometry.diagnostics!!.left + 10.0, geometry.diagnostics!!.top + 30.0, 0.0, -1.0, context))
        assertEquals(listOf<IdeCommand>(IdeCommand.ScrollBottom(3, 7)), fixture.commands)
    }

    @Test
    fun `displayed diff consumes source edits and scrolls its own preview`() {
        val fixture = fixture()
        val focus = IdeFocusState.Editor.copy(gitVisible = true, gitDiffVisible = true, gitPreviewScrollMaximum = 10)
        fixture.adapter.charTyped(IdeCharacterInput("must not edit source"), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.D, IdeModifier.CONTROL), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.DOWN), focus)
        assertEquals(
            listOf<IdeCommand>(IdeCommand.ScrollGit(1, 10, ru.lazyhat.compukters.ide.client.state.IdeGitScrollArea.Preview)),
            fixture.commands,
        )
    }

    @Test
    fun `source input stays editable alongside Commit while Git focus edits only the draft`() {
        val fixture = fixture()
        val draft =
            ru.lazyhat.compukters.ide.client.git
                .IdeGitDraftView(focused = ru.lazyhat.compukters.ide.client.git.IdeGitField.Message)
        val source = IdeFocusState.Editor.copy(gitVisible = true, gitDraft = draft)
        fixture.adapter.charTyped(IdeCharacterInput("source"), source)
        fixture.adapter.charTyped(IdeCharacterInput("draft"), source.copy(area = IdeFocusArea.Git))
        assertEquals(
            listOf(IdeCommand.Edit(IdeEditorInput.Type("source")), IdeCommand.EditGitDraft(IdeEditorInput.Type("draft"))),
            fixture.commands,
        )
    }

    @Test
    fun `Git draft routes typing editing clipboard cursor clicks and commit shortcuts separately from source`() {
        val fixture = fixture()
        val message = ru.lazyhat.compukters.ide.client.git.IdeGitField.Message
        val draft =
            ru.lazyhat.compukters.ide.client.git.IdeGitDraftView(
                message =
                    ru.lazyhat.compukters.ide.client.git
                        .IdeGitFieldView("a😀b", 4),
                focused = message,
            )
        val focus = IdeFocusState(IdeFocusArea.Git).copy(gitVisible = true, gitDraft = draft)
        fixture.adapter.charTyped(IdeCharacterInput("message"), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.LEFT), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.A, IdeModifier.CONTROL), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.ENTER, IdeModifier.CONTROL), focus)
        assertEquals(
            listOf(
                IdeCommand.EditGitDraft(IdeEditorInput.Type("message")),
                IdeCommand.EditGitDraft(IdeEditorInput.Move(IdeMoveDirection.Left, false)),
                IdeCommand.EditGitDraft(IdeEditorInput.SelectAll),
                IdeCommand.GitCommitDraft(),
            ),
            fixture.commands,
        )
        val geometry = IdeRenderGeometry.compute(1000, 700, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val rect = IdeRect(geometry.editor.left + 10, geometry.editor.top + 10, geometry.editor.left + 130, geometry.editor.top + 22)
        val target =
            IdeHitTarget(
                IdeHitAction.GitOperation,
                rect,
                true,
                null,
                IdeFocusGroup.Page,
                40,
                gitCommand = IdeCommand.GitFocusField(message),
                gitTextRange = EditorRange(0, 4),
            )
        fixture.adapter.pointerClicked(
            (rect.left + 2 * geometry.font.cellWidth).toDouble(),
            rect.top.toDouble(),
            0,
            IdePointerContext(geometry, hitTargets = listOf(target), gitVisible = true, gitDraft = draft),
        )
        assertEquals(
            IdeCommand.EditGitDraft(IdeEditorInput.SetCaret(3, false)),
            fixture.commands.filterIsInstance<IdeCommand.EditGitDraft>().last(),
        )
        val menu = focus.copy(gitMenu = ru.lazyhat.compukters.ide.client.state.IdeGitMenu.Branches)
        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), menu)
        assertEquals(IdeCommand.GitMenu(null), fixture.commands.last())
    }

    @Test
    fun `Git view consumes typing and routes scroll keys and operation buttons`() {
        val fixture = fixture()
        val focus = IdeFocusState(IdeFocusArea.Git).copy(gitVisible = true)
        assertTrue(fixture.adapter.charTyped(IdeCharacterInput("x"), focus))
        fixture.adapter.keyPressed(key(IdeKeyCode.DOWN), focus)
        assertEquals(listOf<IdeCommand>(IdeCommand.ScrollGit(1)), fixture.commands)
        val geometry = IdeRenderGeometry.compute(1000, 700, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val bounds = IdeRect(geometry.editor.left + 5, geometry.editor.top + 5, geometry.editor.left + 65, geometry.editor.top + 25)
        val target =
            IdeHitTarget(
                IdeHitAction.GitOperation,
                bounds,
                true,
                null,
                IdeFocusGroup.Page,
                10,
                gitOperation = ru.lazyhat.compukters.ide.git.GitOperation.Pull,
            )
        fixture.adapter.pointerClicked(
            bounds.left + 1.0,
            bounds.top + 1.0,
            0,
            IdePointerContext(geometry, hitTargets = listOf(target), gitVisible = true),
        )
        assertEquals(IdeCommand.Git(ru.lazyhat.compukters.ide.git.GitOperation.Pull), fixture.commands.last())
    }

    @Test
    fun `Ctrl slash toggles line comments only in editor focus`() {
        val fixture = fixture()
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.SLASH, IdeModifier.CONTROL), IdeFocusState.Editor))
        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.SLASH), IdeFocusState.Editor))
        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.SLASH, IdeModifier.CONTROL), IdeFocusState(IdeFocusArea.Terminal)))
        assertEquals(listOf<IdeCommand>(IdeCommand.Edit(IdeEditorInput.ToggleLineComment)), fixture.commands)
    }

    @Test
    fun `F2 navigates problems without stealing find dialog or terminal input`() {
        val fixture = fixture()
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.F2), IdeFocusState.Editor))
        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.F2, IdeModifier.SHIFT), IdeFocusState.Editor))
        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.F2, IdeModifier.CONTROL), IdeFocusState.Editor))
        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.F2), IdeFocusState(IdeFocusArea.Terminal)))
        fixture.adapter.keyPressed(key(IdeKeyCode.F2), IdeFocusState.Editor.copy(findVisible = true, findFocused = true))
        fixture.adapter.keyPressed(
            key(IdeKeyCode.F2),
            IdeFocusState.Editor.copy(dialog = IdeDialogState.Confirmation("Delete", "Sure?", 1)),
        )
        assertEquals(listOf<IdeCommand>(IdeCommand.NavigateDiagnostic(), IdeCommand.NavigateDiagnostic(true)), fixture.commands)
    }

    @Test
    fun `Shift F6 opens semantic rename only in the editor and Ctrl Shift Z redoes`() {
        val commands = mutableListOf<IdeCommand>()
        val actions = mutableListOf<IdeHitAction>()
        val adapter =
            IdeInputAdapter(
                commands::add,
                IdeClipboard { "" },
                IdeClientLimits(),
                IdeUiActionSink {
                    actions += it
                    true
                },
            )
        assertTrue(adapter.keyPressed(key(IdeKeyCode.F6, IdeModifier.SHIFT), IdeFocusState.Editor))
        assertFalse(adapter.keyPressed(key(IdeKeyCode.F6, IdeModifier.SHIFT), IdeFocusState.Tree))
        assertTrue(adapter.keyPressed(key(IdeKeyCode.Z, IdeModifier.CONTROL or IdeModifier.SHIFT), IdeFocusState.Editor))
        assertEquals(listOf(IdeHitAction.RenameSymbol), actions)
        assertEquals(listOf<IdeCommand>(IdeCommand.Edit(IdeEditorInput.Redo)), commands)
    }

    @Test
    fun `Find Usages shortcut and results keyboard navigation leave editor commands separate`() {
        val fixture = fixture()
        fixture.adapter.keyPressed(key(IdeKeyCode.F7, IdeModifier.ALT), IdeFocusState.Editor)
        val results = IdeFocusState.Editor.copy(usagesFocused = true)
        fixture.adapter.keyPressed(key(IdeKeyCode.DOWN), results)
        fixture.adapter.keyPressed(key(IdeKeyCode.ENTER), results)
        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), results)
        assertEquals(
            listOf(IdeCommand.FindUsages, IdeCommand.MoveUsage(1), IdeCommand.OpenUsage(), IdeCommand.CloseUsages),
            fixture.commands,
        )
    }

    @Test
    fun `find input takes precedence over completion and never edits source`() {
        val fixture = fixture()
        val focus = IdeFocusState(IdeFocusArea.Editor, completionVisible = true, findVisible = true, findFocused = true)
        fixture.adapter.keyPressed(key(IdeKeyCode.F, IdeModifier.CONTROL), IdeFocusState.Editor)
        fixture.adapter.charTyped(IdeCharacterInput("😀"), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.ENTER), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.ENTER, IdeModifier.SHIFT), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.BACKSPACE), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), focus)
        assertEquals(
            listOf(
                IdeCommand.OpenFind,
                IdeCommand.EditFind(IdeEditorInput.Type("😀")),
                IdeCommand.NavigateFind(false),
                IdeCommand.NavigateFind(true),
                IdeCommand.EditFind(IdeEditorInput.Backspace),
                IdeCommand.CloseFind,
            ),
            fixture.commands,
        )
    }

    @Test
    fun `character input preserves supplementary code points only for editor focus`() {
        val fixture = fixture()

        assertTrue(fixture.adapter.charTyped(IdeCharacterInput("😀"), IdeFocusState.Editor))
        assertEquals(listOf<IdeCommand>(IdeCommand.Edit(IdeEditorInput.Type("😀"))), fixture.commands)
        assertFalse(fixture.adapter.charTyped(IdeCharacterInput("x"), IdeFocusState.Tree))
    }

    @Test
    fun `editor shortcuts and modified navigation translate once`() {
        val fixture = fixture()

        fixture.adapter.keyPressed(key(IdeKeyCode.S, IdeModifier.CONTROL), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.L, IdeModifier.CONTROL or IdeModifier.ALT), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.B, IdeModifier.CONTROL), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.P, IdeModifier.CONTROL), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.F9, IdeModifier.CONTROL), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.SPACE, IdeModifier.CONTROL), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.Z, IdeModifier.CONTROL), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.Y, IdeModifier.CONTROL), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.LEFT, IdeModifier.SHIFT), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.LEFT, IdeModifier.ALT), IdeFocusState.Editor)
        fixture.adapter.keyPressed(key(IdeKeyCode.RIGHT, IdeModifier.ALT), IdeFocusState.Editor)

        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.Save,
                IdeCommand.Format,
                IdeCommand.GoToDeclaration(),
                IdeCommand.ShowParameterInfo,
                IdeCommand.Build,
                IdeCommand.ManualCompletion,
                IdeCommand.Edit(IdeEditorInput.Undo),
                IdeCommand.Edit(IdeEditorInput.Redo),
                IdeCommand.Edit(IdeEditorInput.Move(IdeMoveDirection.Left, true)),
                IdeCommand.NavigateBack,
                IdeCommand.NavigateForward,
            ),
            fixture.commands,
        )
    }

    @Test
    fun `editor fundamentals map word deletion indentation and page navigation`() {
        val fixture = fixture()
        val focus = IdeFocusState(IdeFocusArea.Editor, editorPageRows = 17)

        fixture.adapter.keyPressed(key(IdeKeyCode.LEFT, IdeModifier.CONTROL or IdeModifier.SHIFT), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.RIGHT, IdeModifier.CONTROL), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.BACKSPACE, IdeModifier.CONTROL), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.DELETE, IdeModifier.CONTROL), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.TAB), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.TAB, IdeModifier.SHIFT), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.PAGE_UP, IdeModifier.SHIFT), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.PAGE_DOWN), focus)

        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.Edit(IdeEditorInput.MoveWord(IdeHorizontalDirection.Left, true)),
                IdeCommand.Edit(IdeEditorInput.MoveWord(IdeHorizontalDirection.Right, false)),
                IdeCommand.Edit(IdeEditorInput.DeleteWordBackward),
                IdeCommand.Edit(IdeEditorInput.DeleteWordForward),
                IdeCommand.Edit(IdeEditorInput.Tab),
                IdeCommand.Edit(IdeEditorInput.Outdent),
                IdeCommand.Edit(IdeEditorInput.Page(IdeVerticalDirection.Up, 17, true)),
                IdeCommand.Edit(IdeEditorInput.Page(IdeVerticalDirection.Down, 17, false)),
            ),
            fixture.commands,
        )
    }

    @Test
    fun `copy and cut use the selected text at the UI clipboard edge`() {
        val commands = mutableListOf<IdeCommand>()
        val writes = mutableListOf<String>()
        val adapter =
            IdeInputAdapter(
                commands::add,
                IdeClipboard { "" },
                IdeClientLimits(),
                clipboardWriter = IdeClipboardWriter(writes::add),
                selectionSource = IdeSelectionSource { "выбор😀" },
            )

        assertTrue(adapter.keyPressed(key(IdeKeyCode.C, IdeModifier.CONTROL), IdeFocusState.Editor))
        assertTrue(adapter.keyPressed(key(IdeKeyCode.X, IdeModifier.CONTROL), IdeFocusState.Editor))

        assertEquals(listOf("выбор😀", "выбор😀"), writes)
        assertEquals(listOf<IdeCommand>(IdeCommand.Edit(IdeEditorInput.Cut)), commands)
    }

    @Test
    fun `Ctrl click navigates without first moving the caret`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val editor = textEditor("answer")
        val codeLeft = geometry.editor.left + 4 * geometry.font.cellWidth

        fixture.adapter.pointerClicked(
            codeLeft + geometry.font.cellWidth.toDouble(),
            geometry.editor.top + 1.0,
            IdeModifier.CONTROL,
            IdePointerContext(geometry, editor),
        )

        assertEquals(IdeCommand.GoToDeclaration(1), fixture.commands.first())
        assertFalse(fixture.commands.any { it is IdeCommand.Edit })
    }

    @Test
    fun `dragging across a diagnostic selects to the line boundary but clicking it still navigates`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val source = "broken"
        val editor = textEditor(source)
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val row = IdeDiagnosticRow(EditorDiagnostic(EditorDiagnosticSeverity.Error, "Problem", path, EditorRange(0, 6)), source)
        val left = IdeSourceGeometry(editor, geometry).codeLeft
        val top = geometry.editor.top
        val marker =
            IdeHitTarget(
                IdeHitAction.DiagnosticChoice,
                IdeRect(left - 8, top, left, top + 12),
                true,
                "Problem",
                IdeFocusGroup.Page,
                1,
                diagnostic = row,
            )
        val context = IdePointerContext(geometry, editor, hitTargets = listOf(marker))
        val x = left - 2.0
        val y = top + 1.0
        fixture.adapter.pointerClicked(left + 6.0 * geometry.font.cellWidth, y, 0, context)
        assertTrue(fixture.adapter.dragTextSelection(x, y, context))
        assertEquals(
            listOf(IdeEditorInput.SetCaret(6, false), IdeEditorInput.SetCaret(0, true)),
            fixture.commands.filterIsInstance<IdeCommand.Edit>().map { it.input },
        )
        assertFalse(fixture.commands.any { it is IdeCommand.OpenDiagnostic })
        fixture.adapter.endTextSelection()
        assertFalse(fixture.adapter.dragTextSelection(x, y, context))
        fixture.adapter.pointerClicked(x, y, 0, context)
        assertEquals(IdeCommand.OpenDiagnostic(row), fixture.commands.filterIsInstance<IdeCommand.OpenDiagnostic>().single())
    }

    @Test
    fun `pointer follows twelve pixel editor rows at their boundary`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val editor = textEditor("first\nsecond")
        val codeLeft = geometry.editor.left + 4 * geometry.font.cellWidth
        val context = IdePointerContext(geometry, editor)

        fixture.adapter.pointerClicked(codeLeft.toDouble(), geometry.editor.top + 11.0, 0, context)
        fixture.adapter.pointerClicked(codeLeft.toDouble(), geometry.editor.top + 12.0, 0, context)

        val carets = fixture.commands.filterIsInstance<IdeCommand.Edit>().map { it.input }
        assertEquals(listOf(IdeEditorInput.SetCaret(0, false), IdeEditorInput.SetCaret(6, false)), carets)
    }

    @Test
    fun `double click selects the token under the pointer`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val editor = textEditor("answer")
        val codeLeft = geometry.editor.left + 4 * geometry.font.cellWidth

        fixture.adapter.pointerClicked(
            codeLeft + 2.0 * geometry.font.cellWidth,
            geometry.editor.top + 1.0,
            0,
            IdePointerContext(geometry, editor),
            doubleClick = true,
        )

        assertEquals(IdeCommand.Edit(IdeEditorInput.SelectToken(2)), fixture.commands.first())
    }

    @Test
    fun `comment glyphs clear hover without preventing caret placement or nearby code hover`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val editor = textEditor("/* note */ main // detail")
        val context = IdePointerContext(geometry, editor)
        val source = IdeSourceGeometry(editor, geometry)
        val y = geometry.editor.top + 1.0
        for (column in listOf(3, 11, 20)) {
            fixture.adapter.pointerMoved(source.codeLeft + column * geometry.font.cellWidth + 1.0, y, 0, context)
        }
        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.SourcePointer(null, false),
                IdeCommand.SourcePointer(11, false),
                IdeCommand.SourcePointer(null, false),
            ),
            fixture.commands,
        )
        assertEquals(3, source.pointerOffset(source.codeLeft + 3.0 * geometry.font.cellWidth, y))
    }

    @Test
    fun `pointer mapping preserves tabs and surrogate pairs and clears outside source glyphs`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val editor = textEditor("a😀\tb")
        val codeLeft = geometry.editor.left + 4 * geometry.font.cellWidth
        val context = IdePointerContext(geometry, editor)

        fixture.adapter.pointerMoved(
            codeLeft + 4.0 * geometry.font.cellWidth,
            geometry.editor.top + 1.0,
            IdeModifier.CONTROL,
            context,
        )
        fixture.adapter.pointerMoved(
            codeLeft + 6.0 * geometry.font.cellWidth,
            geometry.editor.top + 1.0,
            0,
            context,
        )
        fixture.adapter.pointerMoved(geometry.editor.right + 1.0, geometry.editor.top + 1.0, 0, context)

        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.SourcePointer(4, true),
                IdeCommand.SourcePointer(null, false),
                IdeCommand.SourcePointer(null, false),
            ),
            fixture.commands,
        )
    }

    @Test
    fun `chooser consumes navigation keys before completion and ordinary editor input`() {
        val fixture = fixture()
        val focus = IdeFocusState(IdeFocusArea.Editor, completionVisible = true, declarationChooserVisible = true)

        fixture.adapter.keyPressed(key(IdeKeyCode.DOWN), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.UP), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.ENTER), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), focus)

        assertEquals(
            listOf(
                IdeCommand.MoveDeclarationChoice(1),
                IdeCommand.MoveDeclarationChoice(-1),
                IdeCommand.AcceptDeclarationChoice,
                IdeCommand.DismissSemanticInteraction,
            ),
            fixture.commands,
        )
    }

    @Test
    fun `clicking a declaration chooser row selects and accepts its exact index`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val editor = chooserEditor()
        val bounds = IdeRect(300, 100, 500, 112)
        val target =
            IdeHitTarget(
                IdeHitAction.DeclarationChoice,
                bounds,
                enabled = true,
                tooltip = null,
                focusGroup = IdeFocusGroup.Page,
                zIndex = 55,
                choiceIndex = 1,
            )

        fixture.adapter.pointerClicked(301.0, 101.0, 0, IdePointerContext(geometry, editor, hitTargets = listOf(target)))

        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.MoveDeclarationChoice(1),
                IdeCommand.AcceptDeclarationChoice,
                IdeCommand.PointerActivity,
            ),
            fixture.commands,
        )
    }

    @Test
    fun `completion consumes its navigation keys when no declaration chooser is open`() {
        val fixture = fixture()
        val focus = IdeFocusState(IdeFocusArea.Editor, completionVisible = true)

        fixture.adapter.keyPressed(key(IdeKeyCode.DOWN), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), focus)

        assertEquals(
            listOf<IdeCommand>(
                IdeCommand.Edit(IdeEditorInput.Move(IdeMoveDirection.Down, false)),
                IdeCommand.DismissCompletion,
            ),
            fixture.commands,
        )
    }

    @Test
    fun `control arrows select argument overload while plain arrows remain editing`() {
        val fixture = fixture()
        val focus = IdeFocusState.Editor.copy(parameterInfoVisible = true)
        fixture.adapter.keyPressed(key(IdeKeyCode.UP, IdeModifier.CONTROL), focus)
        fixture.adapter.keyPressed(key(IdeKeyCode.DOWN, IdeModifier.CONTROL), focus)
        assertEquals(listOf<IdeCommand>(IdeCommand.SelectParameterInfo(-1), IdeCommand.SelectParameterInfo(1)), fixture.commands)
        fixture.commands.clear()
        fixture.adapter.keyPressed(key(IdeKeyCode.DOWN), focus)
        assertTrue(fixture.commands.single() is IdeCommand.Edit)
    }

    @Test
    fun `escape dismisses visible completion before parameter info`() {
        val fixture = fixture()
        val focus = IdeFocusState(IdeFocusArea.Editor, completionVisible = true, parameterInfoVisible = true)

        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), focus)

        assertEquals(listOf<IdeCommand>(IdeCommand.DismissCompletion), fixture.commands)
        fixture.commands.clear()
        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), focus.copy(completionVisible = false))
        assertEquals(listOf<IdeCommand>(IdeCommand.DismissParameterInfo), fixture.commands)
    }

    @Test
    fun `dialog remains modal over declaration chooser`() {
        val fixture = fixture()
        val dialog = IdeDialogState.Confirmation("Delete", "Permanent", 7)
        val focus = IdeFocusState(IdeFocusArea.Editor, declarationChooserVisible = true, dialog = dialog)

        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), focus)

        assertEquals(listOf<IdeCommand>(IdeCommand.CancelDialog), fixture.commands)
    }

    @Test
    fun `releasing either control key clears semantic link state`() {
        val fixture = fixture()

        assertTrue(fixture.adapter.keyReleased(key(IdeKeyCode.LEFT_CONTROL)))
        assertTrue(fixture.adapter.keyReleased(key(IdeKeyCode.RIGHT_CONTROL)))

        assertEquals(listOf<IdeCommand>(IdeCommand.ControlReleased, IdeCommand.ControlReleased), fixture.commands)
    }

    @Test
    fun `paste is bounded on UTF-16 and UTF-8 boundaries`() {
        val fixture = fixture(clipboard = "😀абвextra", limits = IdeClientLimits(clipboardCodeUnits = 5, clipboardUtf8Bytes = 8))

        assertTrue(fixture.adapter.keyPressed(key(IdeKeyCode.V, IdeModifier.CONTROL), IdeFocusState.Editor))

        assertEquals(listOf<IdeCommand>(IdeCommand.Edit(IdeEditorInput.Paste("😀аб"))), fixture.commands)
    }

    @Test
    fun `unhandled keys fall through and pointer activity requests eager autosave`() {
        val fixture = fixture()

        assertFalse(fixture.adapter.keyPressed(key(IdeKeyCode.F8), IdeFocusState.Editor))
        fixture.adapter.pointerActivity()

        assertEquals(listOf<IdeCommand>(IdeCommand.PointerActivity), fixture.commands)
    }

    @Test
    fun `mouse maps code cells tree rows and start rows to commands`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val path = ProjectPath.file("src/main.kt")
        val editor =
            IdeEditorView.Text(
                path,
                listOf("a😀\tb"),
                listOf(0),
                0,
                0,
                1,
                0,
                null,
                null,
                0,
                0,
                false,
                false,
                KotlinLexicalSnapshot(0, emptyList()),
                IdeAnalysisState.Idle,
            )
        val codeLeft = geometry.editor.left + 4 * geometry.font.cellWidth
        val tree = checkNotNull(geometry.tree)

        fixture.adapter.pointerClicked(
            codeLeft + 2.0 * geometry.font.cellWidth,
            geometry.editor.top + 1.0,
            IdeModifier.SHIFT,
            IdePointerContext(geometry, editor = editor),
        )
        fixture.adapter.pointerClicked(
            tree.left + 2.0,
            tree.top + 5.0,
            0,
            IdePointerContext(
                geometry,
                tree = listOf(ProjectTreeEntry(path, ProjectFileKind.Text(1), null)),
            ),
        )
        fixture.adapter.pointerClicked(
            geometry.editor.left + 2.0,
            geometry.editor.top + 7.0,
            0,
            IdePointerContext(geometry, projects = listOf(IdeProjectSummary("demo", "Demo"))),
        )

        assertTrue(fixture.commands.contains(IdeCommand.Edit(IdeEditorInput.SetCaret(3, true))))
        assertTrue(fixture.commands.contains(IdeCommand.OpenFile(path)))
        assertTrue(fixture.commands.contains(IdeCommand.OpenProject("demo")))
    }

    @Test
    fun `wheel routes editor scroll through controller command`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val editor =
            IdeEditorView.Text(
                ProjectPath.file("main.kt"),
                listOf("x"),
                listOf(0),
                0,
                0,
                1,
                0,
                null,
                null,
                0,
                0,
                false,
                false,
                KotlinLexicalSnapshot(0, emptyList()),
                IdeAnalysisState.Idle,
            )

        fixture.adapter.scroll(geometry.editor.left + 1.0, geometry.editor.top + 1.0, 1.0, -2.0, IdePointerContext(geometry, editor))

        assertTrue(fixture.commands.contains(IdeCommand.ScrollEditor(6, 4)))
    }

    @Test
    fun `project choice hit target opens the indexed catalog project`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val projects = listOf(IdeProjectSummary("demo", "Demo"), IdeProjectSummary("second", "Second"))
        val choice =
            IdeHitTarget(
                IdeHitAction.ProjectChoice,
                IdeRect(20, 20, 180, 38),
                true,
                null,
                IdeFocusGroup.Page,
                70,
                choiceIndex = 1,
            )

        assertTrue(
            fixture.adapter.pointerClicked(
                30.0,
                30.0,
                0,
                IdePointerContext(geometry, projects = projects, hitTargets = listOf(choice)),
            ),
        )
        assertEquals(listOf<IdeCommand>(IdeCommand.OpenProject("second"), IdeCommand.PointerActivity), fixture.commands)
    }

    @Test
    fun `tree hit testing ignores the invisible partial row after scrolling`() {
        val adapter = fixture().adapter
        val entries = (0 until 80).map { ProjectTreeEntry(ProjectPath.file("src/file$it.kt"), ProjectFileKind.Text(1), null) }
        for (scale in listOf(2, 3)) {
            val geometry = IdeRenderGeometry.compute(1086 / scale, 720 / scale, 96, 64, true, true, IdeCodeFontProfile.DEFAULT)
            val tree = requireNotNull(geometry.tree)
            val rows = (tree.height - IdeMetrics.TREE_TOP) / IdeMetrics.ROW
            val end = tree.top + IdeMetrics.TREE_TOP + rows * IdeMetrics.ROW
            assertTrue(end < tree.bottom)
            val context = IdePointerContext(geometry, tree = entries, treeFirstRow = 6)
            val x = tree.left + 10.0
            val last = adapter.explorerRowAt(x, end - 0.1, context)
            assertEquals(entries[6 + rows - 1], (last as IdeExplorerRow.ProjectEntry).entry)
            assertEquals(null, adapter.explorerRowAt(x, end.toDouble(), context))
        }
    }

    @Test
    fun `wheel scrolls project tree without sending an editor command`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val entries =
            (0 until 80).map { index ->
                ProjectTreeEntry(ProjectPath.file("src/file$index.kt"), ProjectFileKind.Text(1), null)
            }
        val tree = checkNotNull(geometry.tree)

        assertTrue(
            fixture.adapter.scroll(
                tree.left + 1.0,
                tree.top + 1.0,
                0.0,
                -2.0,
                IdePointerContext(geometry, tree = entries),
            ),
        )

        assertEquals(6, fixture.adapter.treeFirstRow)
        assertFalse(fixture.commands.any { it is IdeCommand.ScrollEditor })
    }

    @Test
    fun `wheel scroll includes computer explorer rows`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val metadata = IdeTargetFileMetadata(IdeTargetFileKind.File, 1, 1, false)
        val rows =
            (0 until 80).map { index ->
                IdeExplorerRow.ComputerEntry(IdeComputerNode.File(IdeTargetVirtualPath.of("/file$index"), metadata), 1)
            }
        val tree = checkNotNull(geometry.tree)

        fixture.adapter.scroll(
            tree.left + 1.0,
            tree.top + 1.0,
            0.0,
            -2.0,
            IdePointerContext(geometry, explorer = rows),
        )

        assertEquals(6, fixture.adapter.treeFirstRow)
    }

    @Test
    fun `target toolbar actions dispatch controller commands`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val actions = listOf(IdeHitAction.Format, IdeHitAction.Verify, IdeHitAction.Deploy, IdeHitAction.Run)
        actions.forEachIndexed { index, action ->
            val bounds = IdeRect(index * 20, 0, index * 20 + 18, 18)
            fixture.adapter.pointerClicked(
                bounds.left + 1.0,
                bounds.top + 1.0,
                0,
                IdePointerContext(
                    geometry,
                    hitTargets = listOf(IdeHitTarget(action, bounds, true, null, IdeFocusGroup.Page, 1)),
                ),
            )
        }

        assertTrue(fixture.commands.containsAll(listOf(IdeCommand.Format, IdeCommand.Verify, IdeCommand.Deploy, IdeCommand.Run)))
    }

    @Test
    fun `overwrite dialog maps enter and escape to exact target decisions`() {
        val fixture = fixture()
        val dialog = IdeDialogState.TargetOverwrite(IdeDeploymentPath.fromProgramName("demo"), IdeExecutableRevision.Present(2))

        fixture.adapter.keyPressed(key(IdeKeyCode.ENTER), IdeFocusState(IdeFocusArea.Panel, dialog = dialog))
        fixture.adapter.keyPressed(key(IdeKeyCode.ESCAPE), IdeFocusState(IdeFocusArea.Panel, dialog = dialog))

        assertEquals(listOf(IdeCommand.ConfirmTargetDeployment, IdeCommand.CancelTargetDeployment), fixture.commands)
    }

    @Test
    fun `computer drag waits four pixels and drops only on project directories`() {
        val fixture = fixture()
        val geometry = IdeRenderGeometry.compute(960, 540, 180, 120, true, true, IdeCodeFontProfile.DEFAULT)
        val directory = ProjectTreeEntry(ProjectPath.file("src"), ProjectFileKind.Directory, null)
        val source =
            IdeComputerNode.File(
                IdeTargetVirtualPath.of("/home/a.kt"),
                IdeTargetFileMetadata(IdeTargetFileKind.File, 1, 1, false),
            )
        val rows = listOf(IdeExplorerRow.ProjectEntry(directory), IdeExplorerRow.ComputerEntry(source, 1))
        val context = IdePointerContext(geometry, explorer = rows)
        val tree = geometry.tree!!
        val sourceX = tree.left + 8.0
        val sourceY = tree.top + IdeMetrics.TREE_TOP + IdeMetrics.ROW + 2.0
        val destinationY = tree.top + IdeMetrics.TREE_TOP + 2.0

        assertTrue(fixture.adapter.explorerPressed(sourceX, sourceY, 0, context))
        assertTrue(fixture.adapter.explorerDragged(sourceX + 3, sourceY, context))
        assertFalse(fixture.adapter.explorerDragActive)
        assertTrue(fixture.adapter.explorerReleased(sourceX + 3, sourceY, 0, context))
        assertTrue(fixture.commands.contains(IdeCommand.OpenComputerFile(source.path)))

        fixture.commands.clear()
        fixture.adapter.explorerPressed(sourceX, sourceY, 0, context)
        fixture.adapter.explorerDragged(sourceX, destinationY, context)
        assertTrue(fixture.adapter.explorerDragActive)
        fixture.adapter.explorerReleased(sourceX, destinationY, 0, context)
        assertEquals(listOf(IdeCommand.DropComputerEntry(source.path, directory.path), IdeCommand.PointerActivity), fixture.commands)

        val projectFile = ProjectTreeEntry(ProjectPath.file("main.kt"), ProjectFileKind.Text(0), null)
        val fileContext =
            IdePointerContext(
                geometry,
                explorer = listOf(IdeExplorerRow.ProjectEntry(projectFile), IdeExplorerRow.ComputerEntry(source, 1)),
            )
        fixture.commands.clear()
        fixture.adapter.explorerPressed(sourceX, sourceY, 0, fileContext)
        fixture.adapter.explorerDragged(sourceX, destinationY, fileContext)
        fixture.adapter.explorerReleased(sourceX, destinationY, 0, fileContext)
        assertTrue(fixture.commands.isEmpty())
    }

    private fun fixture(
        clipboard: String = "",
        limits: IdeClientLimits = IdeClientLimits(),
    ): Fixture {
        val commands = mutableListOf<IdeCommand>()
        return Fixture(commands, IdeInputAdapter(commands::add, IdeClipboard { clipboard }, limits))
    }

    private fun key(
        key: Int,
        modifiers: Int = 0,
    ) = IdeKeyInput(key, modifiers, paste = key == IdeKeyCode.V && modifiers and IdeModifier.CONTROL != 0)

    private fun textEditor(text: String) =
        IdeEditorView.Text(
            ProjectPath.file("src/main.kt"),
            text.lines(),
            text.lines().runningFold(0) { offset, line -> offset + line.length + 1 }.dropLast(1),
            0,
            0,
            text.lines().size,
            0,
            null,
            null,
            0,
            0,
            false,
            false,
            KotlinLexicalSnapshot(
                0,
                text.lines().map {
                    ru.lazyhat.compukters.ide.highlight.KotlinLineLexer
                        .scan(it)
                },
            ),
            IdeAnalysisState.Idle,
        )

    private fun chooserEditor(): IdeEditorView.Text {
        val source = "val answer = sample"
        val identity = AnalysisSnapshotIdentity(SourceSnapshotId(Hash256.zero()), AnalysisProfileIdentity(Hash256.zero()))
        val path = VirtualSourcePath.kotlin("src/main.kt")
        val anchor = IdeSemanticAnchor(identity, path, 0, 6, EditorRange(4, 10))
        val chooser =
            IdeSemanticInteraction.Chooser(
                anchor,
                listOf(
                    IdeDeclarationTarget.Project(ProjectPath.file("src/One.kt"), EditorRange(0, 3)),
                    IdeDeclarationTarget.Project(ProjectPath.file("src/Two.kt"), EditorRange(0, 3)),
                ),
                selectedIndex = 0,
                maximumTargets = 64,
            )
        return IdeEditorView.Text(
            ProjectPath.file(path.value),
            listOf(source),
            listOf(0),
            0,
            0,
            1,
            0,
            null,
            null,
            0,
            0,
            false,
            false,
            KotlinLexicalSnapshot(0, emptyList()),
            IdeAnalysisState.Active(identity, path, 0, IdeAnalysisPresentation.Empty, null, chooser),
        )
    }

    private data class Fixture(
        val commands: MutableList<IdeCommand>,
        val adapter: IdeInputAdapter,
    )
}
