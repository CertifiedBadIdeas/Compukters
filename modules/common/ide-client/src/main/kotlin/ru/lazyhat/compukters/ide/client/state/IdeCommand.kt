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

package ru.lazyhat.compukters.ide.client.state

import ru.lazyhat.compukters.ide.client.target.IdeTargetVirtualPath
import ru.lazyhat.compukters.ide.git.GitCredentials
import ru.lazyhat.compukters.ide.git.GitOperation
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.ProjectTree

sealed interface IdeCommand {
    data class CreateProject(
        val name: String,
    ) : IdeCommand

    data class ImportProject(
        val root: String,
    ) : IdeCommand

    data class CloneProject(
        val name: String,
        val remote: String,
    ) : IdeCommand

    data class Git(
        val operation: GitOperation,
    ) : IdeCommand

    data class GitVisible(
        val visible: Boolean,
    ) : IdeCommand

    data class GitTab(
        val tab: IdeGitTab,
    ) : IdeCommand

    data class BottomTab(
        val tab: IdeBottomTab?,
    ) : IdeCommand

    data class ScrollBottom(
        val lines: Int,
        val maximum: Int,
    ) : IdeCommand

    data class GitMenu(
        val menu: IdeGitMenu?,
    ) : IdeCommand

    data class GitCheck(
        val path: ProjectPath?,
    ) : IdeCommand

    data class GitPreview(
        val path: ProjectPath,
        val showDiff: Boolean = false,
    ) : IdeCommand

    data class GitFocusField(
        val field: ru.lazyhat.compukters.ide.client.git.IdeGitField?,
        val scroll: Int? = null,
    ) : IdeCommand

    data class EditGitDraft(
        val input: IdeEditorInput,
    ) : IdeCommand

    data class GitCommitDraft(
        val push: Boolean = false,
    ) : IdeCommand

    data class ScrollGit(
        val lines: Int,
        val maximum: Int = 1_000_000,
        val area: IdeGitScrollArea = IdeGitScrollArea.Content,
    ) : IdeCommand

    data class SetGitCredentials(
        val credentials: GitCredentials?,
    ) : IdeCommand

    data object CancelGit : IdeCommand

    data class RenameProject(
        val directoryName: String,
        val name: String,
    ) : IdeCommand

    data class RequestRemoveProject(
        val directoryName: String,
    ) : IdeCommand

    data class OpenProject(
        val directoryName: String,
    ) : IdeCommand

    data class OpenFile(
        val path: ProjectPath,
    ) : IdeCommand

    data class SelectFileTab(
        val path: ProjectPath,
    ) : IdeCommand

    data class CloseFileTab(
        val path: ProjectPath,
    ) : IdeCommand

    data class ToggleComputerDirectory(
        val path: IdeTargetVirtualPath,
    ) : IdeCommand

    data object RefreshComputerTree : IdeCommand

    data class OpenComputerFile(
        val path: IdeTargetVirtualPath,
    ) : IdeCommand

    data class DropComputerEntry(
        val source: IdeTargetVirtualPath,
        val destinationDirectory: ProjectPath,
    ) : IdeCommand

    data object ConfirmComputerImport : IdeCommand

    data object CancelComputerImport : IdeCommand

    data class CreateText(
        val path: ProjectPath,
    ) : IdeCommand

    data class CreateDirectory(
        val path: ProjectPath,
    ) : IdeCommand

    data class PasteEntries(
        val sources: Set<ProjectPath>,
        val directory: ProjectPath?,
        val expected: ProjectTree,
        val move: Boolean,
    ) : IdeCommand

    data class Rename(
        val source: ProjectPath,
        val target: ProjectPath,
    ) : IdeCommand

    data class RenameSymbol(
        val newName: String,
    ) : IdeCommand

    data class RequestDelete(
        val paths: Set<ProjectPath>,
    ) : IdeCommand {
        constructor(path: ProjectPath) : this(setOf(path))
    }

    data class ConfirmDialog(
        val actionId: Long,
    ) : IdeCommand

    data object CancelDialog : IdeCommand

    data class InsertPeripheralConstant(
        val name: String,
    ) : IdeCommand

    data class Edit(
        val input: IdeEditorInput,
    ) : IdeCommand

    data class ScrollEditor(
        val lines: Int,
        val columns: Int,
    ) : IdeCommand

    data object Save : IdeCommand

    data object OpenFind : IdeCommand

    data object CloseFind : IdeCommand

    data class FocusFind(
        val focused: Boolean,
    ) : IdeCommand

    data class EditFind(
        val input: IdeEditorInput,
    ) : IdeCommand

    data class NavigateFind(
        val backwards: Boolean,
    ) : IdeCommand

    data object Format : IdeCommand

    data class OpenDiagnostic(
        val row: IdeDiagnosticRow,
    ) : IdeCommand

    data class NavigateDiagnostic(
        val backwards: Boolean = false,
    ) : IdeCommand

    data object FindUsages : IdeCommand

    data class FindUsagesAt(
        val offsetUtf16: Int,
    ) : IdeCommand

    data object CloseUsages : IdeCommand

    data object UnfocusUsages : IdeCommand

    data class MoveUsage(
        val delta: Int,
    ) : IdeCommand

    data class OpenUsage(
        val index: Int? = null,
    ) : IdeCommand

    /** Requests an admitted external-change poll. */
    data object Poll : IdeCommand

    /** Flushes a pending autosave after an ordinary pointer interaction. */
    data object PointerActivity : IdeCommand

    data object Resolve : IdeCommand

    data object ConfirmLockUpdate : IdeCommand

    data object Build : IdeCommand

    data object Verify : IdeCommand

    data object Deploy : IdeCommand

    data object Run : IdeCommand

    data object ConfirmTargetDeployment : IdeCommand

    data object CancelTargetDeployment : IdeCommand

    data object CancelBuild : IdeCommand

    data object ShowImportFixes : IdeCommand

    data object DismissImportFixes : IdeCommand

    data class MoveImportFix(
        val delta: Int,
    ) : IdeCommand

    data class AcceptImportFix(
        val index: Int? = null,
    ) : IdeCommand

    data object ManualCompletion : IdeCommand

    data object DismissCompletion : IdeCommand

    data object ShowParameterInfo : IdeCommand

    data object DismissParameterInfo : IdeCommand

    data class SelectParameterInfo(
        val delta: Int,
    ) : IdeCommand

    data class SourcePointer(
        val offsetUtf16: Int?,
        val controlDown: Boolean,
    ) : IdeCommand

    data class GoToDeclaration(
        val offsetUtf16: Int? = null,
    ) : IdeCommand

    data class OpenHoverType(
        val hover: ru.lazyhat.compukters.ide.client.analysis.IdeSemanticInteraction.Hover,
        val index: Int,
    ) : IdeCommand

    data object ControlReleased : IdeCommand

    data class MoveDeclarationChoice(
        val delta: Int,
    ) : IdeCommand

    data object AcceptDeclarationChoice : IdeCommand

    data object DismissSemanticInteraction : IdeCommand

    data object NavigateBack : IdeCommand

    data object NavigateForward : IdeCommand

    data object EditorFocusLost : IdeCommand

    data object CloseRequested : IdeCommand

    data class ResolveConflict(
        val action: IdeConflictAction,
    ) : IdeCommand
}

sealed interface IdeConflictAction {
    data object ReloadFromDisk : IdeConflictAction

    data class SaveAs(
        val path: ProjectPath,
    ) : IdeConflictAction

    data object DiscardAndClose : IdeConflictAction

    data object Cancel : IdeConflictAction
}
