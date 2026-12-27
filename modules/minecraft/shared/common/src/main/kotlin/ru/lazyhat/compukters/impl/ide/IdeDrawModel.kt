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

import ru.lazyhat.compukters.ide.analysis.SemanticCategory
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.ide.highlight.KotlinLexicalKind

enum class IdePanelKind {
    Main,
    Header,
    Toolbar,
    ToolStripe,
    Tree,
    Editor,
    Diagnostics,
    Status,
    Control,
    Dialog,
    PeripheralSelection,
    ProjectSelection,
    ExplorerMenu,
    ProjectSwitcher,
    Tooltip,
}

enum class IdeTextKind {
    Header,
    Toolbar,
    ToolStripe,
    ToolWindow,
    StartProject,
    TreeRow,
    DragGhost,
    LineNumber,
    Source,
    Diagnostic,
    MethodUsageCount,
    Status,
    Binary,
    Dialog,
    Completion,
    CompletionMatch,
    CompletionBadge,
    CompletionReturnType,
    ParameterInfo,
    ParameterInfoHeader,
    Hover,
    ImportFixChoice,
    DeclarationChoice,
    ProjectChoice,
    RenameProjectFolder,
    DeleteProjectFolder,
    ForgetExternalProject,
    ProjectAction,
    Tooltip,
    Find,
    FileTab,
}

enum class IdeTextRotation { None, Clockwise90 }

enum class IdeFillKind {
    CurrentLine,
    DiagnosticMarker,
    TreeDiagnostic,
    DiagnosticUnderline,
    ParameterInfoActive,
    GitChange,
    CheckboxBorder,
    CheckboxMark,
    Background,
    Border,
    Shadow,
    SearchMatch,
    WordOccurrence,
    Selection,
    DropTarget,
    Caret,
    Splitter,
    HyperlinkUnderline,
    MutableUnderline,
    DialogScrim,
}

enum class IdeScissorKind { Tree, Editor, Diagnostics, Completion, SemanticPopup, ProjectSwitcher, Tooltip }

enum class IdeHitAction {
    CodeMode,
    FocusMode,
    PeripheralSource,
    Peripherals,
    PeripheralChoice,
    PeripheralRefresh,
    PeripheralClose,
    PeripheralInsert,
    PeripheralRename,
    PeripheralCopyName,
    PeripheralCopyLookup,
    PeripheralLookupType,
    StatusDetails,
    QuickOpen,
    BlockCatalog,
    ScaleAuto,
    ScaleTwo,
    ScaleThree,
    FileTab,
    CloseFileTab,
    PreviousFileTabs,
    NextFileTabs,
    CreateProject,
    OpenProject,
    OpenExisting,
    CloneProject,
    ProjectTool,
    GitToggle,
    GitClose,
    GitOperation,
    GitRemote,
    GitBranch,
    GitCommit,
    GitAuthenticate,
    GitForgetCredentials,
    GitCancel,
    ProjectSwitcher,
    ProjectChoice,
    RenameProjectFolder,
    DeleteProjectFolder,
    ForgetExternalProject,
    CreateText,
    CreateDirectory,
    Rename,
    MoveEntry,
    CopyEntries,
    CutEntries,
    PasteEntries,
    RenameSymbol,
    Delete,
    Format,
    SyncProject,
    Build,
    Cancel,
    Verify,
    Deploy,
    Run,
    Terminal,
    RefreshComputer,
    Confirm,
    Dismiss,
    ImportFixChoice,
    DeclarationChoice,
    FindFocus,
    FindPrevious,
    FindNext,
    FindClose,
    UsageChoice,
    MethodUsages,
    UsagesClose,
    DiagnosticChoice,
}

enum class IdeFocusGroup { Page, ProjectSwitcher, Dialog }

sealed interface IdeTerminalStatus {
    data object Closed : IdeTerminalStatus

    data object Opening : IdeTerminalStatus

    data object Active : IdeTerminalStatus

    data object Resyncing : IdeTerminalStatus

    data class Failed(
        val detail: String,
        val retryable: Boolean,
    ) : IdeTerminalStatus
}

sealed interface IdeTextStyle {
    data object Ui : IdeTextStyle

    data object Plain : IdeTextStyle

    data class Lexical(
        val kind: KotlinLexicalKind,
    ) : IdeTextStyle

    data class Semantic(
        val category: SemanticCategory,
        val isMutable: Boolean = false,
    ) : IdeTextStyle
}

data class IdePanelDraw(
    val kind: IdePanelKind,
    val bounds: IdeRect,
    val color: Int,
    val zIndex: Int,
    val radius: Int = 0,
    val hoverColor: Int? = null,
)

data class IdeTextDraw(
    val kind: IdeTextKind,
    val value: String,
    val x: Int,
    val y: Int,
    val color: Int,
    val style: IdeTextStyle,
    val codeFont: IdeCodeFontProfile?,
    val clip: IdeRect?,
    val sourceRange: EditorRange?,
    val zIndex: Int,
    val rotation: IdeTextRotation = IdeTextRotation.None,
)

data class IdeFillDraw(
    val kind: IdeFillKind,
    val bounds: IdeRect,
    val color: Int,
    val zIndex: Int,
    val radius: Int = 0,
)

data class IdeScissorDraw(
    val kind: IdeScissorKind,
    val bounds: IdeRect,
    val zIndex: Int,
)

data class IdeHitTarget(
    val action: IdeHitAction,
    val bounds: IdeRect,
    val enabled: Boolean,
    val tooltip: String?,
    val focusGroup: IdeFocusGroup,
    val zIndex: Int,
    val selected: Boolean = false,
    val choiceIndex: Int? = null,
    val diagnostic: ru.lazyhat.compukters.ide.client.state.IdeDiagnosticRow? = null,
    val gitOperation: ru.lazyhat.compukters.ide.git.GitOperation? = null,
    val gitCommand: ru.lazyhat.compukters.ide.client.state.IdeCommand? = null,
    val gitTextRange: EditorRange? = null,
    val filePath: ru.lazyhat.compukters.ide.project.fs.ProjectPath? = null,
) {
    val isProjectSwitcherControl: Boolean get() = focusGroup == IdeFocusGroup.ProjectSwitcher || action == IdeHitAction.ProjectSwitcher
}

sealed interface HoverAction {
    data class Type(
        val index: Int,
    ) : HoverAction

    data object Back : HoverAction
}

data class IdeDrawModel(
    val panels: List<IdePanelDraw>,
    val text: List<IdeTextDraw>,
    val fills: List<IdeFillDraw>,
    val scissors: List<IdeScissorDraw>,
    val hitTargets: List<IdeHitTarget>,
    val icons: List<IdeIconDraw>,
    val scrollbars: List<IdeScrollbar> = emptyList(),
    val hoverBounds: IdeRect? = null,
    val resourceRows: Map<IdeRect, Int> = emptyMap(),
    val hoverActions: Map<IdeRect, HoverAction> = emptyMap(),
    val hoverScrollMaximum: Int = 0,
    val bottomScrollMaximum: Int = 0,
    val gitScrollMaximum: Int? = null,
    val gitPreviewScrollMaximum: Int? = null,
    val gitPreviewBounds: IdeRect? = null,
    val gitFieldFocusScroll: Map<ru.lazyhat.compukters.ide.client.git.IdeGitField, Int> = emptyMap(),
)
