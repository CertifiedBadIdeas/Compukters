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

import ru.lazyhat.compukters.ide.client.IdeClientLimits
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState
import ru.lazyhat.compukters.ide.client.analysis.IdeSemanticInteraction
import ru.lazyhat.compukters.ide.client.files.IdeComputerNode
import ru.lazyhat.compukters.ide.client.git.IdeGitDraftView
import ru.lazyhat.compukters.ide.client.git.IdeGitField
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeConflictAction
import ru.lazyhat.compukters.ide.client.state.IdeDialogState
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.client.state.IdeGitMenu
import ru.lazyhat.compukters.ide.client.state.IdeGitScrollArea
import ru.lazyhat.compukters.ide.client.state.IdeHorizontalDirection
import ru.lazyhat.compukters.ide.client.state.IdeProjectSummary
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.ProjectFileKind
import ru.lazyhat.compukters.ide.project.tree.ProjectTreeEntry

fun interface IdeCommandSink {
    fun dispatch(command: IdeCommand)
}

fun interface IdeClipboard {
    fun text(): String
}

fun interface IdeClipboardWriter {
    fun setText(value: String)
}

fun interface IdeSelectionSource {
    fun selectedText(): String?
}

fun interface IdeUiActionSink {
    fun activate(action: IdeHitAction): Boolean
}

fun interface IdeProjectActionSink {
    fun activate(
        action: IdeHitAction,
        project: IdeProjectSummary,
    ): Boolean
}

enum class IdeFocusArea { Editor, Git, Tree, Panel, Peripherals, Terminal, None }

data class IdeFocusState(
    val area: IdeFocusArea,
    val completionVisible: Boolean = false,
    val declarationChooserVisible: Boolean = false,
    val dialog: IdeDialogState? = null,
    val editorPageRows: Int = 1,
    val parameterInfoVisible: Boolean = false,
    val findVisible: Boolean = false,
    val findFocused: Boolean = false,
    val findSelectedText: String? = null,
    val usagesFocused: Boolean = false,
    val gitVisible: Boolean = false,
    val gitDiffVisible: Boolean = false,
    val gitPreviewScrollMaximum: Int = 0,
    val gitScrollMaximum: Int = 1_000_000,
    val gitDraft: IdeGitDraftView? = null,
    val gitMenu: IdeGitMenu? = null,
    val gitFieldFocusScroll: Map<IdeGitField, Int> = emptyMap(),
    val importFixesVisible: Boolean = false,
) {
    companion object {
        val Initial = IdeFocusState(IdeFocusArea.Editor)
        val Editor = IdeFocusState(IdeFocusArea.Editor)
        val Tree = IdeFocusState(IdeFocusArea.Tree)
        val Panel = IdeFocusState(IdeFocusArea.Panel)
        val None = IdeFocusState(IdeFocusArea.None)
    }
}

data class IdePointerContext(
    val geometry: IdeRenderGeometry,
    val editor: IdeEditorView.Text? = null,
    val projects: List<IdeProjectSummary> = emptyList(),
    val tree: List<ProjectTreeEntry> = emptyList(),
    val explorer: List<IdeExplorerRow> = emptyList(),
    val treeFirstRow: Int = 0,
    val hitTargets: List<IdeHitTarget> = emptyList(),
    val dialog: IdeDialogState? = null,
    val usages: ru.lazyhat.compukters.ide.client.analysis.IdeUsages? = null,
    val gitVisible: Boolean = false,
    val gitMenu: IdeGitMenu? = null,
    val gitScrollMaximum: Int = 1_000_000,
    val gitDraft: IdeGitDraftView? = null,
    val gitPreviewScrollMaximum: Int = 0,
    val gitPreviewBounds: IdeRect? = null,
    val bottomTab: ru.lazyhat.compukters.ide.client.state.IdeBottomTab? = null,
    val bottomScrollMaximum: Int = 0,
    val gitFieldFocusScroll: Map<IdeGitField, Int> = emptyMap(),
)

data class IdeExplorerDragVisual(
    val label: String,
    val x: Double,
    val y: Double,
    val destination: IdeExplorerRow?,
)

class IdeInputAdapter(
    private val sink: IdeCommandSink,
    private val clipboard: IdeClipboard,
    private val limits: IdeClientLimits,
    private val uiActions: IdeUiActionSink = IdeUiActionSink { false },
    private val clipboardWriter: IdeClipboardWriter = IdeClipboardWriter {},
    private val selectionSource: IdeSelectionSource = IdeSelectionSource { null },
    private val projectActions: IdeProjectActionSink = IdeProjectActionSink { _, _ -> false },
) {
    private val editorInput = IdeEditorInputRouter(sink, clipboard, limits, uiActions, clipboardWriter, selectionSource)

    var projectFirstRow: Int = 0
        internal set
    var treeFirstRow: Int = 0
        private set
    private var selectingText = false
    private var explorerCapture: ExplorerCapture? = null
    val explorerDragActive: Boolean get() = explorerCapture?.active == true
    val explorerDragVisual: IdeExplorerDragVisual?
        get() =
            explorerCapture
                ?.takeIf { it.active }
                ?.let { IdeExplorerDragVisual(it.label, it.x, it.y, it.destination) }

    fun revealTreeRow(
        index: Int,
        treeHeight: Int,
    ) {
        val visible = visibleExplorerRows(treeHeight).coerceAtLeast(1)
        treeFirstRow = treeFirstRow.coerceIn((index - visible + 1).coerceAtLeast(0), index)
    }

    fun clampTree(
        entryCount: Int,
        treeHeight: Int,
    ): Int {
        treeFirstRow = treeFirstRow.coerceIn(0, maximumTreeRow(entryCount, treeHeight))
        return treeFirstRow
    }

    fun keyPressed(
        event: IdeKeyInput,
        focus: IdeFocusState,
    ): Boolean {
        focus.dialog?.let { return dialogKey(event, it) }
        if (focus.gitDiffVisible && focus.area == IdeFocusArea.Editor && focus.gitMenu == null) {
            val lines =
                when (event.key) {
                    IdeKeyCode.UP -> -1
                    IdeKeyCode.DOWN -> 1
                    IdeKeyCode.PAGE_UP -> -focus.editorPageRows
                    IdeKeyCode.PAGE_DOWN -> focus.editorPageRows
                    else -> 0
                }
            if (event.key == IdeKeyCode.ESCAPE) {
                dispatch(IdeCommand.GitTab(ru.lazyhat.compukters.ide.client.state.IdeGitTab.Changes))
            } else if (lines != 0) {
                dispatch(IdeCommand.ScrollGit(lines, focus.gitPreviewScrollMaximum, IdeGitScrollArea.Preview))
            }
            return true
        }
        if (focus.usagesFocused && focus.area != IdeFocusArea.Git) {
            when (event.key) {
                IdeKeyCode.UP -> return dispatch(IdeCommand.MoveUsage(-1))
                IdeKeyCode.DOWN -> return dispatch(IdeCommand.MoveUsage(1))
                IdeKeyCode.ENTER -> return dispatch(IdeCommand.OpenUsage())
                IdeKeyCode.ESCAPE -> return dispatch(IdeCommand.CloseUsages)
                IdeKeyCode.TAB -> return dispatch(IdeCommand.UnfocusUsages)
            }
        }
        if (focus.gitMenu != null || (focus.gitVisible && focus.area == IdeFocusArea.Git)) {
            val draft = focus.gitDraft
            val focusedField = draft?.focused
            if (event.key == IdeKeyCode.ESCAPE) {
                return when {
                    focus.gitMenu != null -> dispatch(IdeCommand.GitMenu(null))
                    draft?.focused != null -> dispatch(IdeCommand.GitFocusField(null))
                    else -> dispatch(IdeCommand.GitVisible(false))
                }
            }
            val control = event.modifiers and IdeModifier.CONTROL != 0
            val shift = event.modifiers and IdeModifier.SHIFT != 0
            if (control && event.key == IdeKeyCode.ENTER) {
                if (focus.gitMenu == null) dispatch(IdeCommand.GitCommitDraft(push = shift))
                return true
            }
            if (draft != null && focusedField != null) {
                if (event.paste) {
                    return dispatch(
                        IdeCommand.EditGitDraft(IdeEditorInput.Type(IdeClipboardText.bounded(clipboard.text(), limits))),
                    )
                }
                if (control && (event.key == IdeKeyCode.C || event.key == IdeKeyCode.X)) {
                    val field = draft.field(focusedField)
                    val selected = field.selection?.let { field.text.substring(it.startUtf16, it.endUtf16) }
                    if (selected != null) clipboardWriter.setText(selected)
                    return if (event.key == IdeKeyCode.X) dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Cut)) else true
                }
                if (event.key == IdeKeyCode.TAB) {
                    val fields =
                        if (focus.gitMenu ==
                            IdeGitMenu.Settings
                        ) {
                            listOf(IdeGitField.AuthorName, IdeGitField.AuthorEmail)
                        } else {
                            listOf(IdeGitField.Message)
                        }
                    val next = fields[Math.floorMod(fields.indexOf(focusedField) + if (shift) -1 else 1, fields.size)]
                    return dispatch(
                        IdeCommand.GitFocusField(next, focus.gitFieldFocusScroll[next]),
                    )
                }
                val input =
                    if (control) {
                        when (event.key) {
                            IdeKeyCode.A -> IdeEditorInput.SelectAll
                            IdeKeyCode.Z -> if (shift) IdeEditorInput.Redo else IdeEditorInput.Undo
                            IdeKeyCode.Y -> IdeEditorInput.Redo
                            IdeKeyCode.LEFT -> IdeEditorInput.MoveWord(IdeHorizontalDirection.Left, shift)
                            IdeKeyCode.RIGHT -> IdeEditorInput.MoveWord(IdeHorizontalDirection.Right, shift)
                            IdeKeyCode.BACKSPACE -> IdeEditorInput.DeleteWordBackward
                            IdeKeyCode.DELETE -> IdeEditorInput.DeleteWordForward
                            else -> null
                        }
                    } else {
                        (editorInput.editingKey(event.key, shift, focus.editorPageRows) as? IdeCommand.Edit)?.input
                    }
                return input?.let { dispatch(IdeCommand.EditGitDraft(it)) } ?: true
            }
            return when (event.key) {
                IdeKeyCode.TAB -> {
                    if (focus.gitFieldFocusScroll.isNotEmpty()) {
                        dispatch(
                            IdeCommand.GitFocusField(focus.gitFieldFocusScroll.keys.first(), focus.gitFieldFocusScroll.values.first()),
                        )
                    } else {
                        true
                    }
                }

                IdeKeyCode.ESCAPE -> {
                    dispatch(IdeCommand.GitVisible(false))
                }

                IdeKeyCode.UP -> {
                    dispatch(IdeCommand.ScrollGit(-1, focus.gitScrollMaximum))
                }

                IdeKeyCode.DOWN -> {
                    dispatch(IdeCommand.ScrollGit(1, focus.gitScrollMaximum))
                }

                IdeKeyCode.PAGE_UP -> {
                    dispatch(IdeCommand.ScrollGit(-focus.editorPageRows, focus.gitScrollMaximum))
                }

                IdeKeyCode.PAGE_DOWN -> {
                    dispatch(IdeCommand.ScrollGit(focus.editorPageRows, focus.gitScrollMaximum))
                }

                else -> {
                    false
                }
            }
        }
        return editorInput.keyPressed(event, focus)
    }

    fun charTyped(
        event: IdeCharacterInput,
        focus: IdeFocusState,
    ): Boolean {
        if (focus.gitMenu != null || (focus.gitVisible && focus.area == IdeFocusArea.Git)) {
            if (focus.gitDraft?.focused != null) dispatch(IdeCommand.EditGitDraft(IdeEditorInput.Type(event.text)))
            return true
        }
        if (focus.usagesFocused || (focus.gitDiffVisible && focus.area == IdeFocusArea.Editor)) return true
        if (focus.dialog != null || focus.area != IdeFocusArea.Editor) return false
        return editorInput.charTyped(event, focus)
    }

    fun keyReleased(event: IdeKeyInput): Boolean =
        if (event.key == IdeKeyCode.LEFT_CONTROL || event.key == IdeKeyCode.RIGHT_CONTROL) {
            dispatch(IdeCommand.ControlReleased)
        } else {
            false
        }

    fun pointerActivity() {
        sink.dispatch(IdeCommand.PointerActivity)
    }

    fun explorerPressed(
        x: Double,
        y: Double,
        modifiers: Int,
        context: IdePointerContext,
    ): Boolean {
        val row = explorerRowAt(x, y, context) as? IdeExplorerRow.ComputerEntry ?: return false
        explorerCapture =
            ExplorerCapture(
                row.node.name,
                x,
                y,
                onClick = { pointerClicked(x, y, modifiers, it) },
                onDrop = { sink.dispatch(IdeCommand.DropComputerEntry(row.node.path, requireNotNull(it))) },
            )
        return true
    }

    internal fun projectPressed(
        x: Double,
        y: Double,
        sources: Set<ProjectPath>,
        onClick: (IdePointerContext) -> Unit,
        onDrop: (ProjectPath?) -> Unit,
    ) {
        val label = sources.singleOrNull()?.value?.substringAfterLast('/') ?: "${sources.size} entries"
        explorerCapture = ExplorerCapture(label, x, y, onClick, onDrop, sources)
    }

    fun explorerDragged(
        x: Double,
        y: Double,
        context: IdePointerContext,
    ): Boolean {
        val capture = explorerCapture ?: return false
        val active = capture.active || capture.pastThreshold(x, y)
        explorerCapture =
            capture.copy(
                x = x,
                y = y,
                active = active,
                destination = if (active) capture.destinationAt(x, y, context) else null,
            )
        return true
    }

    fun explorerReleased(
        x: Double,
        y: Double,
        modifiers: Int,
        context: IdePointerContext,
    ): Boolean {
        val capture = explorerCapture ?: return false
        explorerCapture = null
        if (!capture.active) {
            if (!capture.pastThreshold(x, y)) capture.onClick(context)
            return true
        }
        val destination = capture.destinationAt(x, y, context) ?: return true
        capture.onDrop((destination as? IdeExplorerRow.ProjectEntry)?.entry?.path)
        pointerActivity()
        return true
    }

    fun cancelExplorerDrag(): Boolean {
        if (explorerCapture == null) return false
        explorerCapture = null
        return true
    }

    internal fun explorerRowAt(
        x: Double,
        y: Double,
        context: IdePointerContext,
    ): IdeExplorerRow? {
        if (context.gitVisible) return null
        val bounds = context.geometry.tree ?: return null
        if (!bounds.contains(x, y)) return null
        val local = y - bounds.top - IdeMetrics.TREE_TOP
        if (local < 0 || local >= visibleExplorerRows(bounds.height) * IdeMetrics.ROW) return null
        val row = context.treeFirstRow + local.toInt() / IdeMetrics.ROW
        if (context.explorer.isNotEmpty()) return context.explorer.getOrNull(row)
        return context.tree.getOrNull(row)?.let(IdeExplorerRow::ProjectEntry)
    }

    private fun ExplorerCapture.destinationAt(
        x: Double,
        y: Double,
        context: IdePointerContext,
    ): IdeExplorerRow? {
        val row = explorerRowAt(x, y, context)
        if (row is IdeExplorerRow.ProjectRoot && sources.any { '/' in it.value }) return row
        if (row !is IdeExplorerRow.ProjectEntry || row.entry.kind !is ProjectFileKind.Directory) return null
        val path = row.entry.path
        if (sources.any { it == path || path.value.startsWith("${it.value}/") }) return null
        if (sources.isNotEmpty() && sources.all { it.value.substringBeforeLast('/', "") == path.value }) return null
        return row
    }

    fun endTextSelection() {
        selectingText = false
    }

    fun dragTextSelection(
        x: Double,
        y: Double,
        context: IdePointerContext,
    ): Boolean {
        if (!selectingText) return false
        val editor = context.editor ?: return false
        val offset = editorOffset(x, y, editor, context.geometry) ?: return true
        sink.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(offset, true)))
        pointerActivity()
        return true
    }

    fun pointerClicked(
        x: Double,
        y: Double,
        modifiers: Int,
        context: IdePointerContext,
        doubleClick: Boolean = false,
    ): Boolean {
        val geometry = context.geometry
        context.hitTargets
            .asReversed()
            .firstOrNull { it.enabled && it.bounds.contains(x, y) }
            ?.let { target ->
                target.gitCommand?.let { command ->
                    dispatch(command)
                    val range = target.gitTextRange
                    val field = (command as? IdeCommand.GitFocusField)?.field
                    if (field != null && range != null) {
                        val text = context.gitDraft?.field(field)?.text ?: return true
                        val visible = text.substring(range.startUtf16, range.endUtf16)
                        val column =
                            ((x - target.bounds.left) / geometry.font.cellWidth).toInt().coerceIn(
                                0,
                                visible.codePointCount(0, visible.length),
                            )
                        dispatch(
                            IdeCommand.EditGitDraft(
                                IdeEditorInput.SetCaret(
                                    range.startUtf16 + visible.offsetByCodePoints(0, column),
                                    modifiers and IdeModifier.SHIFT != 0,
                                ),
                            ),
                        )
                    }
                    pointerActivity()
                    return true
                }
                target.gitOperation?.let { return dispatch(IdeCommand.Git(it)) }
                if (target.action == IdeHitAction.DiagnosticChoice) {
                    val row = target.diagnostic ?: return false
                    return dispatch(IdeCommand.OpenDiagnostic(row))
                }
                if (target.action == IdeHitAction.MethodUsages) {
                    val counts = (context.editor?.analysis as? IdeAnalysisState.Active)?.presentation?.methodUsages
                    val usage = target.choiceIndex?.let { counts?.getOrNull(it) } ?: return false
                    sink.dispatch(IdeCommand.FindUsagesAt(usage.range.startUtf16))
                    return true
                }
                if (target.action == IdeHitAction.UsageChoice && target.choiceIndex != null) {
                    sink.dispatch(IdeCommand.OpenUsage(target.choiceIndex))
                    return true
                }
                if (target.action == IdeHitAction.ImportFixChoice && target.choiceIndex != null) {
                    sink.dispatch(IdeCommand.AcceptImportFix(target.choiceIndex))
                    pointerActivity()
                    return true
                }
                if (target.action == IdeHitAction.DeclarationChoice) {
                    val chooser =
                        ((context.editor?.analysis as? IdeAnalysisState.Active)?.interaction as? IdeSemanticInteraction.Chooser)
                    val index = target.choiceIndex
                    if (chooser != null && index != null) {
                        sink.dispatch(IdeCommand.MoveDeclarationChoice(index - chooser.selectedIndex))
                        sink.dispatch(IdeCommand.AcceptDeclarationChoice)
                        pointerActivity()
                        return true
                    }
                }
                if (target.action == IdeHitAction.RenameProjectFolder || target.action == IdeHitAction.DeleteProjectFolder ||
                    target.action == IdeHitAction.ForgetExternalProject
                ) {
                    val project = target.choiceIndex?.let(context.projects::getOrNull) ?: return false
                    if (target.action == IdeHitAction.RenameProjectFolder) {
                        if (project.external) return false
                        return projectActions.activate(target.action, project)
                    }
                    if ((target.action == IdeHitAction.ForgetExternalProject) != project.external) return false
                    return dispatch(IdeCommand.RequestRemoveProject(project.directoryName))
                }
                if (target.action == IdeHitAction.FileTab || target.action == IdeHitAction.CloseFileTab) {
                    val path = target.filePath ?: return false
                    pointerActivity()
                    return dispatch(
                        if (target.action ==
                            IdeHitAction.FileTab
                        ) {
                            IdeCommand.SelectFileTab(path)
                        } else {
                            IdeCommand.CloseFileTab(path)
                        },
                    )
                }
                if (target.action == IdeHitAction.ProjectChoice) {
                    val index = target.choiceIndex
                    val project = index?.let(context.projects::getOrNull)
                    if (project != null) {
                        sink.dispatch(IdeCommand.OpenProject(project.directoryName))
                        pointerActivity()
                        return true
                    }
                    return false
                }
                val handled = activate(target.action, context.dialog)
                if (handled) pointerActivity()
                return handled
            }
        if (context.gitMenu != null) return true
        if (context.gitVisible && geometry.tree?.contains(x, y) == true) {
            dispatch(IdeCommand.GitFocusField(null))
            return true
        }
        if (geometry.editor.contains(x, y)) {
            if (context.gitVisible) dispatch(IdeCommand.GitFocusField(null))
            if (context.usages?.focused == true) sink.dispatch(IdeCommand.UnfocusUsages)
            if (context.editor?.find != null) sink.dispatch(IdeCommand.FocusFind(false))
            val editor = context.editor
            if (editor != null) {
                val offset = editorOffset(x, y, editor, geometry) ?: return true
                val control = modifiers and IdeModifier.CONTROL != 0
                val shift = modifiers and IdeModifier.SHIFT != 0
                selectingText = !control || shift
                if (!selectingText) {
                    sink.dispatch(IdeCommand.GoToDeclaration(offset))
                } else if (doubleClick && !shift) {
                    sink.dispatch(IdeCommand.Edit(IdeEditorInput.SelectToken(offset)))
                } else {
                    sink.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(offset, shift)))
                }
            } else if (context.projects.isNotEmpty() && context.hitTargets.none { it.action == IdeHitAction.ProjectChoice }) {
                val row = ((y - geometry.editor.top - START_ROWS_TOP).toInt() / UI_LINE_HEIGHT)
                context.projects.getOrNull(row)?.let { sink.dispatch(IdeCommand.OpenProject(it.directoryName)) }
            }
            pointerActivity()
            return true
        }
        val tree = geometry.tree
        if (tree != null && tree.contains(x, y)) {
            when (val entry = explorerRowAt(x, y, context)) {
                is IdeExplorerRow.ProjectEntry -> {
                    if (entry.entry.kind !is ProjectFileKind.Directory) sink.dispatch(IdeCommand.OpenFile(entry.entry.path))
                }

                is IdeExplorerRow.ComputerRoot -> {
                    val available = entry.state as? ru.lazyhat.compukters.ide.client.files.IdeComputerTreeState.Available
                    if (available != null) sink.dispatch(IdeCommand.ToggleComputerDirectory(available.root.path))
                }

                is IdeExplorerRow.ComputerEntry -> {
                    when (entry.node) {
                        is IdeComputerNode.Directory -> {
                            sink.dispatch(IdeCommand.ToggleComputerDirectory(entry.node.path))
                        }

                        is IdeComputerNode.File -> {
                            sink.dispatch(IdeCommand.OpenComputerFile(entry.node.path))
                        }
                    }
                }

                else -> {
                    Unit
                }
            }
            pointerActivity()
            return true
        }
        return false
    }

    fun pointerMoved(
        x: Double,
        y: Double,
        modifiers: Int,
        context: IdePointerContext,
    ) {
        val geometry = context.geometry
        val interaction = (context.editor?.analysis as? IdeAnalysisState.Active)?.interaction
        if (interaction is IdeSemanticInteraction.Chooser) return
        val offset =
            context.editor
                ?.takeIf { geometry.editor.contains(x, y) }
                ?.let { editorOffset(x, y, it, geometry, sourceGlyphOnly = true) }
        sink.dispatch(IdeCommand.SourcePointer(offset, modifiers and IdeModifier.CONTROL != 0))
    }

    private fun activate(
        action: IdeHitAction,
        dialog: IdeDialogState?,
    ): Boolean =
        when (action) {
            IdeHitAction.GitClose -> {
                dispatch(IdeCommand.GitVisible(false))
            }

            IdeHitAction.GitForgetCredentials -> {
                dispatch(IdeCommand.SetGitCredentials(null))
            }

            IdeHitAction.GitCancel -> {
                dispatch(IdeCommand.CancelGit)
            }

            IdeHitAction.GitOperation -> {
                false
            }

            IdeHitAction.FindFocus -> {
                dispatch(IdeCommand.FocusFind(true))
            }

            IdeHitAction.FindPrevious -> {
                dispatch(IdeCommand.NavigateFind(true))
            }

            IdeHitAction.FindNext -> {
                dispatch(IdeCommand.NavigateFind(false))
            }

            IdeHitAction.FindClose -> {
                dispatch(IdeCommand.CloseFind)
            }

            IdeHitAction.UsagesClose -> {
                dispatch(IdeCommand.CloseUsages)
            }

            IdeHitAction.UsageChoice -> {
                false
            }

            IdeHitAction.MethodUsages -> {
                false
            }

            IdeHitAction.SyncProject -> {
                dispatch(IdeCommand.Resolve)
            }

            IdeHitAction.Build -> {
                dispatch(IdeCommand.Build)
            }

            IdeHitAction.Format -> {
                dispatch(IdeCommand.Format)
            }

            IdeHitAction.Cancel -> {
                dispatch(IdeCommand.CancelBuild)
            }

            IdeHitAction.Delete -> {
                uiActions.activate(action)
            }

            IdeHitAction.CodeMode,
            IdeHitAction.FocusMode,
            IdeHitAction.PeripheralSource,
            IdeHitAction.Peripherals,
            IdeHitAction.PeripheralChoice,
            IdeHitAction.PeripheralRefresh,
            IdeHitAction.PeripheralClose,
            IdeHitAction.PeripheralInsert,
            IdeHitAction.PeripheralRename,
            IdeHitAction.PeripheralCopyName,
            IdeHitAction.PeripheralCopyLookup,
            IdeHitAction.PeripheralLookupType,
            IdeHitAction.ScaleAuto,
            IdeHitAction.ScaleTwo,
            IdeHitAction.ScaleThree,
            IdeHitAction.OpenExisting,
            IdeHitAction.CloneProject,
            IdeHitAction.ProjectTool,
            IdeHitAction.GitToggle,
            IdeHitAction.GitRemote,
            IdeHitAction.GitBranch,
            IdeHitAction.GitCommit,
            IdeHitAction.GitAuthenticate,
            IdeHitAction.CreateProject,
            IdeHitAction.RenameProjectFolder,
            IdeHitAction.DeleteProjectFolder,
            IdeHitAction.ForgetExternalProject,
            IdeHitAction.OpenProject,
            IdeHitAction.ProjectSwitcher,
            IdeHitAction.QuickOpen,
            IdeHitAction.BlockCatalog,
            IdeHitAction.StatusDetails,
            IdeHitAction.CreateText,
            IdeHitAction.CreateDirectory,
            IdeHitAction.Rename,
            IdeHitAction.CopyEntries,
            IdeHitAction.CutEntries,
            IdeHitAction.PasteEntries,
            IdeHitAction.MoveEntry,
            IdeHitAction.RenameSymbol,
            IdeHitAction.Terminal,
            -> {
                uiActions.activate(action)
            }

            IdeHitAction.Confirm -> {
                when (dialog) {
                    is IdeDialogState.Confirmation -> dispatch(IdeCommand.ConfirmDialog(dialog.actionId))
                    is IdeDialogState.LockUpdate -> dispatch(IdeCommand.ConfirmLockUpdate)
                    is IdeDialogState.FileConflict -> dispatch(IdeCommand.ResolveConflict(dialog.confirmAction()))
                    is IdeDialogState.TargetOverwrite -> dispatch(IdeCommand.ConfirmTargetDeployment)
                    is IdeDialogState.ComputerImport -> dispatch(IdeCommand.ConfirmComputerImport)
                    else -> uiActions.activate(action)
                }
            }

            IdeHitAction.Dismiss -> {
                when (dialog) {
                    null -> uiActions.activate(action)
                    is IdeDialogState.TargetOverwrite -> dispatch(IdeCommand.CancelTargetDeployment)
                    is IdeDialogState.ComputerImport -> dispatch(IdeCommand.CancelComputerImport)
                    else -> dispatch(IdeCommand.CancelDialog)
                }
            }

            IdeHitAction.Verify -> {
                dispatch(IdeCommand.Verify)
            }

            IdeHitAction.Deploy -> {
                dispatch(IdeCommand.Deploy)
            }

            IdeHitAction.Run -> {
                dispatch(IdeCommand.Run)
            }

            IdeHitAction.RefreshComputer -> {
                dispatch(IdeCommand.RefreshComputerTree)
            }

            IdeHitAction.ImportFixChoice,
            IdeHitAction.DeclarationChoice,
            -> {
                false
            }

            IdeHitAction.PreviousFileTabs, IdeHitAction.NextFileTabs -> {
                return uiActions.activate(action)
            }

            IdeHitAction.FileTab, IdeHitAction.CloseFileTab,
            IdeHitAction.ProjectChoice, IdeHitAction.DiagnosticChoice,
            -> {
                false
            }
        }

    internal fun scrollProjects(
        x: Double,
        y: Double,
        vertical: Double,
        context: IdePointerContext,
    ): Boolean {
        val projectRows = context.hitTargets.filter { it.action == IdeHitAction.ProjectChoice }
        if (projectRows.isNotEmpty() && projectRows.any { y >= it.bounds.top && y < it.bounds.bottom } &&
            context.hitTargets.any {
                it.bounds.contains(x, y) && (
                    it.action == IdeHitAction.ProjectChoice ||
                        it.action == IdeHitAction.RenameProjectFolder || it.action == IdeHitAction.DeleteProjectFolder ||
                        it.action == IdeHitAction.ForgetExternalProject
                )
            }
        ) {
            val first = projectRows.minOf { it.choiceIndex ?: 0 }
            projectFirstRow =
                (first - vertical.compareTo(0.0)).coerceIn(0, (context.projects.size - projectRows.size).coerceAtLeast(0))
            pointerActivity()
            return true
        }
        return false
    }

    fun scroll(
        x: Double,
        y: Double,
        horizontal: Double,
        vertical: Double,
        context: IdePointerContext,
    ): Boolean {
        if (scrollProjects(x, y, vertical, context)) return true
        if (context.bottomTab == ru.lazyhat.compukters.ide.client.state.IdeBottomTab.GitLog &&
            context.geometry.diagnostics?.contains(x, y) == true
        ) {
            sink.dispatch(IdeCommand.ScrollBottom((-vertical * SCROLL_ROWS).toInt(), context.bottomScrollMaximum))
            return true
        }
        if (context.gitMenu != null ||
            (context.gitVisible && (context.geometry.tree?.contains(x, y) == true || context.gitPreviewBounds?.contains(x, y) == true))
        ) {
            val preview = context.gitMenu == null && context.gitPreviewBounds?.contains(x, y) == true
            sink.dispatch(
                IdeCommand.ScrollGit(
                    (-vertical * SCROLL_ROWS).toInt(),
                    if (preview) context.gitPreviewScrollMaximum else context.gitScrollMaximum,
                    if (preview) IdeGitScrollArea.Preview else IdeGitScrollArea.Content,
                ),
            )
            return true
        }
        if (context.usages != null && context.geometry.diagnostics?.contains(x, y) == true) {
            val rows = (-vertical * SCROLL_ROWS).toInt()
            if (rows != 0) sink.dispatch(IdeCommand.MoveUsage(rows))
            return true
        }
        if (context.geometry.editor.contains(x, y) && context.editor != null) {
            val lines = (-vertical * SCROLL_ROWS).toInt()
            val columns = (horizontal * SCROLL_COLUMNS).toInt()
            if (lines != 0 || columns != 0) sink.dispatch(IdeCommand.ScrollEditor(lines, columns))
            pointerActivity()
            return true
        }
        val tree = context.geometry.tree
        if (tree != null && tree.contains(x, y)) {
            val entries = if (context.explorer.isEmpty()) context.tree.size else context.explorer.size
            clampTree(entries, tree.height)
            treeFirstRow = (treeFirstRow + (-vertical * SCROLL_ROWS).toInt()).coerceIn(0, maximumTreeRow(entries, tree.height))
            pointerActivity()
            return true
        }
        return false
    }

    private fun maximumTreeRow(
        entryCount: Int,
        treeHeight: Int,
    ): Int {
        val visibleRows = visibleExplorerRows(treeHeight).coerceAtLeast(1)
        return (entryCount - visibleRows).coerceAtLeast(0)
    }

    private fun dialogKey(
        event: IdeKeyInput,
        dialog: IdeDialogState,
    ): Boolean {
        if (event.key == IdeKeyCode.ESCAPE) {
            val command =
                when (dialog) {
                    is IdeDialogState.FileConflict -> IdeCommand.ResolveConflict(IdeConflictAction.Cancel)
                    is IdeDialogState.TargetOverwrite -> IdeCommand.CancelTargetDeployment
                    is IdeDialogState.ComputerImport -> IdeCommand.CancelComputerImport
                    else -> IdeCommand.CancelDialog
                }
            return dispatch(command)
        }
        if (event.key != IdeKeyCode.ENTER) return true
        return when (dialog) {
            is IdeDialogState.Confirmation -> dispatch(IdeCommand.ConfirmDialog(dialog.actionId))
            is IdeDialogState.LockUpdate -> dispatch(IdeCommand.ConfirmLockUpdate)
            is IdeDialogState.FileConflict -> dispatch(IdeCommand.ResolveConflict(dialog.confirmAction()))
            is IdeDialogState.TargetOverwrite -> dispatch(IdeCommand.ConfirmTargetDeployment)
            is IdeDialogState.ComputerImport -> dispatch(IdeCommand.ConfirmComputerImport)
        }
    }

    private fun IdeDialogState.FileConflict.confirmAction(): IdeConflictAction =
        if (closing) IdeConflictAction.DiscardAndClose else IdeConflictAction.ReloadFromDisk

    private fun dispatch(command: IdeCommand): Boolean {
        sink.dispatch(command)
        return true
    }

    private fun editorOffset(
        x: Double,
        y: Double,
        editor: IdeEditorView.Text,
        geometry: IdeRenderGeometry,
        sourceGlyphOnly: Boolean = false,
    ): Int? = IdeSourceGeometry(editor, geometry).pointerOffset(x, y, sourceGlyphOnly)

    private fun IdeRect.contains(
        x: Double,
        y: Double,
    ): Boolean = x >= left && x < right && y >= top && y < bottom

    private companion object {
        const val UI_LINE_HEIGHT = 12
        const val START_ROWS_TOP = 6
        const val SCROLL_ROWS = 3
        const val SCROLL_COLUMNS = 4
        const val DRAG_THRESHOLD = 4.0
    }

    private data class ExplorerCapture(
        val label: String,
        val pressX: Double,
        val pressY: Double,
        val onClick: (IdePointerContext) -> Unit,
        val onDrop: (ProjectPath?) -> Unit,
        val sources: Set<ProjectPath> = emptySet(),
        val x: Double = pressX,
        val y: Double = pressY,
        val active: Boolean = false,
        val destination: IdeExplorerRow? = null,
    ) {
        fun pastThreshold(
            x: Double,
            y: Double,
        ): Boolean = maxOf(kotlin.math.abs(x - pressX), kotlin.math.abs(y - pressY)) >= DRAG_THRESHOLD
    }
}

class IdeSplitterInteraction(
    initial: IdeLayoutSettings,
    private val persist: (IdeLayoutSettings) -> Unit,
) {
    var layout: IdeLayoutSettings = initial
        private set
    private var capture: Capture? = null
    val captured: Boolean get() = capture != null

    fun press(
        x: Int,
        y: Int,
        geometry: IdeRenderGeometry,
    ): Boolean {
        capture =
            when {
                geometry.treeSplitter?.contains(x, y) == true -> Capture.Tree
                geometry.diagnosticsSplitter?.contains(x, y) == true -> Capture.Diagnostics
                else -> null
            }
        return captured
    }

    fun drag(
        x: Int,
        y: Int,
        geometry: IdeRenderGeometry,
    ): Boolean {
        layout =
            when (capture) {
                Capture.Tree -> layout.copy(treeWidth = geometry.treeWidthAt(x))
                Capture.Diagnostics -> layout.copy(diagnosticsHeight = geometry.diagnosticsHeightAt(y))
                null -> return false
            }
        return true
    }

    fun release(): Boolean {
        if (capture == null) return false
        capture = null
        persist(layout)
        return true
    }

    fun focusLost() {
        release()
    }

    private fun IdeRect.contains(
        x: Int,
        y: Int,
    ): Boolean = x in left until right && y in top until bottom

    private enum class Capture { Tree, Diagnostics }
}
