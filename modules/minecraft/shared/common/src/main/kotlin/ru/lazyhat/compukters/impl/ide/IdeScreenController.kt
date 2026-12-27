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

import ru.lazyhat.compukters.ide.client.IdeClientLimits
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState
import ru.lazyhat.compukters.ide.client.analysis.IdeSemanticInteraction
import ru.lazyhat.compukters.ide.client.analysis.IdeVisibleLatencyTrace
import ru.lazyhat.compukters.ide.client.controller.IdeClientController
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeDialogState
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.client.state.IdePageState
import ru.lazyhat.compukters.ide.client.state.IdeViewState
import ru.lazyhat.compukters.ide.client.state.IdeWorkspaceView
import ru.lazyhat.compukters.ide.client.target.IdeAttachedTarget
import ru.lazyhat.compukters.ide.client.target.IdeTargetState
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.ide.project.tree.ProjectFileKind
import ru.lazyhat.compukters.ide.project.tree.selectionRoots
import ru.lazyhat.compukters.impl.ide.target.IdeNamedPeripheral
import ru.lazyhat.compukters.impl.ide.target.IdePeripheralReference
import ru.lazyhat.compukters.impl.ide.target.IdeTargetReference
import ru.lazyhat.compukters.impl.ide.target.IdeTargetReply
import ru.lazyhat.compukters.impl.ide.target.IdeTargetTerminalClient
import ru.lazyhat.compukters.impl.ide.target.IdeTargetTerminalState
import ru.lazyhat.compukters.impl.ui.CompuktersUiViewport
import java.util.concurrent.CompletableFuture

/** Minecraft-specific effects; screen state and routing are owned by the shared controller. */
interface IdeScreenHost {
    var clipboard: String

    fun viewport(): CompuktersUiViewport

    fun clearFocus()

    fun restoreParent()

    fun abandonParent()

    fun closeSession()
}

data class IdePointerInput(
    val mouseX: Double,
    val mouseY: Double,
    val mouseButton: Int,
    val keys: Int,
) {
    fun x(): Double = mouseX

    fun y(): Double = mouseY

    fun button(): Int = mouseButton

    fun modifiers(): Int = keys

    fun map(viewport: CompuktersUiViewport): IdePointerInput =
        copy(mouseX = viewport.toVirtualX(mouseX), mouseY = viewport.toVirtualY(mouseY))
}

class IdeScreenController(
    private val controller: IdeClientController,
    private val preferences: IdeClientPreferences,
    targetTerminal: IdeTargetTerminalClient,
    private val visibleLatency: IdeVisibleLatencyTrace,
    private val host: IdeScreenHost,
    private val peripheralRequest: (
        IdeTargetReference,
    ) -> CompletableFuture<IdeTargetReply>? = { null },
    private val peripheralRename: (
        IdeTargetReference,
        IdePeripheralReference,
        String,
        String,
    ) -> CompletableFuture<IdeTargetReply>? = { _, _, _, _ -> null },
    private val peripheralInspection: (IdeTargetReference) -> CompletableFuture<IdeTargetReply>? = { null },
    private val catalog: () -> IdeResourceIndex = IdeBlockCatalog::index,
    private val resourceLookup: (String) -> IdeBlock? = IdeBlockCatalog::lookup,
) {
    private val overlays =
        IdeLocalOverlays(
            ::acceptChoice,
            ::confirmPrompt,
            { event, doubleClick, geometry ->
                input.pointerClicked(event.x(), event.y(), event.modifiers(), pointerContext(geometry), doubleClick)
            },
            { host.clipboard },
            { host.clipboard = it },
        )
    private val prompt get() = overlays.prompt
    private val quickOpen get() = overlays.quickOpen
    private val resources = IdeResourceCompletion(catalog)

    private fun resourceEditor() = (controller.viewState().page as? IdePageState.Workspace)?.value?.editor as? IdeEditorView.Text

    private fun insertResource(index: Int) {
        resources.accept(index) { controller.dispatch(IdeCommand.Edit(it)) }
    }

    private val input =
        IdeInputAdapter(
            { command ->
                controller.dispatch(command)
                if (command is IdeCommand.Edit) {
                    when (command.input) {
                        is IdeEditorInput.Type, is IdeEditorInput.Paste, IdeEditorInput.Backspace, IdeEditorInput.Delete -> {
                            resources
                                .request(
                                    resourceEditor(),
                                )
                        }

                        else -> {
                            resources.dismiss()
                        }
                    }
                }
                when (command) {
                    is IdeCommand.OpenFile, is IdeCommand.OpenComputerFile -> focusArea = IdeFocusArea.Editor
                    is IdeCommand.GitVisible -> if (!command.visible) focusArea = IdeFocusArea.Editor
                    else -> Unit
                }
            },
            IdeClipboard { host.clipboard },
            IdeClientLimits(),
            IdeUiActionSink(::activateUiAction),
            IdeClipboardWriter { host.clipboard = it },
            IdeSelectionSource(controller::selectedText),
            IdeProjectActionSink(::activateProjectAction),
        )
    private val splitters = IdeSplitterInteraction(preferences.layout(), preferences::saveLayout)
    private val terminalOverlay = IdeTerminalOverlayController(targetTerminal)
    var focusArea = IdeFocusState.Initial.area
        private set
    private val treeSelection = IdeExplorerSelection()
    private val selectedTreePath get() = treeSelection.focus
    private var explorerGeneration = -1L
    private var explorerMenu: IdeExplorerMenu? = null
    private var explorerProject: String? = null
    private var projectExpanded = true
    private val collapsed = mutableSetOf<ProjectPath>()
    private var revealedFile: ProjectPath? = null
    private var returningToParent = false
    private var sessionClosed = false
    private var controlDown = false
    private var shortcutKey: Int? = null
    private var pointerX: Double? = null
    private var pointerY: Double? = null
    private val projectSearch = IdeProjectSearch()
    private var projectSwitcherOpen = false
        set(value) {
            if (value != field) resetProjectSearch()
            field = value
        }

    private fun resetProjectSearch() {
        projectSearch.clear()
        input.projectFirstRow = 0
    }

    private fun searchingProjects() = projectSwitcherOpen || (!terminalOverlay.visible && controller.viewState().page is IdePageState.Start)

    private fun projectKey(event: IdeKeyInput): Boolean {
        when (event.key) {
            IdeKeyCode.ESCAPE -> {
                if (projectSwitcherOpen) {
                    projectSwitcherOpen = false
                } else if (projectSearch.view().text.isNotEmpty()) {
                    resetProjectSearch()
                } else {
                    return input.keyPressed(event, focusState())
                }
            }

            IdeKeyCode.UP, IdeKeyCode.DOWN, IdeKeyCode.ENTER -> {
                val snapshot = presentation()
                val projects = snapshot.pointer.projects
                val rows = snapshot.model.hitTargets.filter { it.action == IdeHitAction.ProjectChoice }
                if (rows.isEmpty()) return true
                val first = rows.first().choiceIndex ?: 0
                if (event.key == IdeKeyCode.ENTER) {
                    if (snapshot.state.busy.isNotEmpty()) return true
                    val project = projects.getOrNull(projectSearch.selected.takeIf { it >= 0 } ?: first) ?: return true
                    val current = (snapshot.state.page as? IdePageState.Workspace)?.value?.project
                    if (projectSwitcherOpen) projectSwitcherOpen = false else resetProjectSearch()
                    focusArea = IdeFocusArea.Editor
                    if (project.directoryName != current?.directoryName) controller.dispatch(IdeCommand.OpenProject(project.directoryName))
                } else {
                    projectSearch.move(if (event.key == IdeKeyCode.UP) -1 else 1, projects.size, first)
                    val selected = projectSearch.selected
                    input.projectFirstRow = first.coerceIn((selected - rows.size + 1).coerceAtLeast(0), selected)
                }
            }

            else -> {
                if (projectSearch.edit(event, { host.clipboard }, { host.clipboard = it })) input.projectFirstRow = 0
            }
        }
        return true
    }

    private val peripheralObserver = IdePeripheralObserver(peripheralInspection, controller::observePeripherals)
    private var peripheralPicker: IdePeripheralPickerView? = null
    private var peripheralFuture: CompletableFuture<IdeTargetReply>? = null
    private var peripheralTarget: IdeTargetReference? = null
    private var peripheralRenameEntry: IdeNamedPeripheral? = null
    private var peripheralRenameFuture: CompletableFuture<IdeTargetReply>? = null

    private var fileTabFirstIndex = 0
    private var lastActiveTab: ProjectPath? = null
    private var lastFileTabWidth = 0

    fun mouseClicked(
        event: IdePointerInput,
        doubleClick: Boolean,
    ): Boolean {
        if (sessionClosed || controller.isClosed()) return false
        input.endTextSelection()
        input.cancelExplorerDrag()
        val viewport = viewport()
        val uiEvent = event.map(viewport)
        if (explorerMenu != null) {
            val model = presentation().model
            val menu = explorerMenu
            explorerMenu = null
            if (menu != null && menu.project == explorerProject && menu.path == selectedTreePath && uiEvent.button() == 0) {
                val hit = model.hitTargets.lastOrNull { it.enabled && it.bounds.contains(uiEvent.x(), uiEvent.y()) }
                if (hit != null && menu.items.any { it.first == hit.action }) executeExplorerAction(hit.action)
            }
            return true
        }
        if (uiEvent.button() == 0 &&
            (!viewport.supported || (!overlays.active && controller.viewState().dialog == null))
        ) {
            IdeUiScaleControl.hit(IdeRect(0, 0, viewport.width, viewport.height), uiEvent.x(), uiEvent.y())?.let { mode ->
                preferences.saveUiScale(mode)
                return true
            }
        }
        if (!viewport.supported) return true
        val geometry = geometry()
        val state = controller.viewState()
        synchronizeQuickOpen()
        if (overlays.press(uiEvent, doubleClick, geometry)) {
            input.pointerActivity()
            host.clearFocus()
            return true
        }
        if (state.dialog != null) {
            input.pointerClicked(uiEvent.x(), uiEvent.y(), uiEvent.modifiers(), pointerContext(geometry), doubleClick)
            host.clearFocus()
            return true
        }
        if ((state.page as? IdePageState.Workspace)?.value?.git?.menu != null) {
            input.pointerClicked(uiEvent.x(), uiEvent.y(), uiEvent.modifiers(), pointerContext(geometry), doubleClick)
            focusArea =
                if ((controller.viewState().page as? IdePageState.Workspace)?.value?.git?.menu !=
                    null
                ) {
                    IdeFocusArea.Git
                } else {
                    IdeFocusArea.Editor
                }
            host.clearFocus()
            return true
        }
        if (uiEvent.button() == 0 && searchingProjects() && projectSearch.press(uiEvent, presentation(geometry).model, doubleClick)) {
            input.pointerActivity()
            host.clearFocus()
            return true
        }
        peripheralPicker?.takeIf { !projectSwitcherOpen && !terminalOverlay.visible }?.let {
            if (geometry.deviceBounds.contains(uiEvent.x(), uiEvent.y())) {
                val hit =
                    presentation(geometry).model.hitTargets.asReversed().firstOrNull { target ->
                        target.bounds.contains(uiEvent.x(), uiEvent.y())
                    }
                focusArea = IdeFocusArea.Peripherals
                terminalOverlay.focusLost()
                if (uiEvent.button() == 0 && hit?.enabled == true) {
                    if (hit.action == IdeHitAction.PeripheralChoice) {
                        val sameDevice = it.selectedIndex == hit.choiceIndex
                        peripheralPicker = it.copy(selectedIndex = hit.choiceIndex, lookupIndex = 0, message = null)
                        if (doubleClick && sameDevice) activateUiAction(IdeHitAction.PeripheralInsert)
                    } else {
                        activateUiAction(hit.action)
                    }
                }
                input.pointerActivity()
                host.clearFocus()
                return true
            }
        }
        if (projectSwitcherOpen) {
            val switcherContext = pointerContext(geometry)
            val switcherTarget =
                switcherContext.hitTargets
                    .asReversed()
                    .firstOrNull { it.enabled && it.bounds.contains(uiEvent.x(), uiEvent.y()) }
            if (switcherTarget?.isProjectSwitcherControl != true) {
                projectSwitcherOpen = false
                input.pointerActivity()
                return true
            }
            input.pointerClicked(uiEvent.x(), uiEvent.y(), uiEvent.modifiers(), switcherContext, doubleClick)
            if (switcherTarget?.action == IdeHitAction.ProjectChoice || controller.viewState().dialog != null) {
                projectSwitcherOpen = false
            }
            if (switcherTarget.action == IdeHitAction.ProjectChoice) focusArea = IdeFocusArea.Editor
            host.clearFocus()
            terminalOverlay.focusLost()
            return true
        }
        val overlay = terminalOverlayGeometry(geometry)
        if (terminalOverlay.visible && overlay.panel.contains(uiEvent.x(), uiEvent.y())) {
            focusArea = IdeFocusArea.Terminal
            terminalOverlay.focus()
            if (overlay.title.contains(uiEvent.x(), uiEvent.y())) terminalOverlay.retry()
            overlay.grid?.let { terminalOverlay.press(it, uiEvent.x(), uiEvent.y(), uiEvent.button()) }
            host.clearFocus()
            input.pointerActivity()
            return true
        }
        if (uiEvent.button() == 0 && geometry.devices?.let {
                uiEvent.x() >= it.left - IdeRenderGeometry.SPLITTER_SIZE && uiEvent.x() < it.left &&
                    uiEvent.y() >= it.top && uiEvent.y() < it.bottom
            } == true && !terminalOverlay.visible
        ) {
            resizingDevices = true
            input.pointerActivity()
            return true
        }
        if (splitters.press(uiEvent.x().toInt(), uiEvent.y().toInt(), geometry)) {
            input.pointerActivity()
            return true
        }
        val scrollModel = presentation(geometry).model
        scrollModel.resourceRows.entries.firstOrNull { it.key.contains(uiEvent.x(), uiEvent.y()) }?.let {
            if (uiEvent.button() == 0) insertResource(it.value)
            return true
        }
        resources.dismiss()
        val bars =
            if (scrollModel.hoverBounds?.contains(uiEvent.x(), uiEvent.y()) == true) {
                scrollModel.scrollbars.filter { it.target == IdeScrollTarget.Hover }
            } else {
                scrollModel.scrollbars
            }
        if (uiEvent.button() == 0 && scrollbarInteraction.press(bars, uiEvent.x(), uiEvent.y(), ::moveScrollbar)) return true
        if (scrollModel.hoverBounds?.contains(uiEvent.x(), uiEvent.y()) == true) {
            val action =
                when (uiEvent.button()) {
                    0 -> {
                        scrollModel.hoverActions.entries
                            .firstOrNull { it.key.contains(uiEvent.x(), uiEvent.y()) }
                            ?.value
                    }

                    3 -> {
                        HoverAction.Back
                    }

                    else -> {
                        null
                    }
                }
            if (action != null) {
                hoverViewport.activate(action, controlDown || uiEvent.modifiers() and IdeModifier.CONTROL != 0)?.let {
                    if (action is HoverAction.Type) controller.dispatch(IdeCommand.OpenHoverType(it, action.index))
                }
            }
            return true
        }
        val pointerContext = pointerContext(geometry)
        if (!pointerContext.gitVisible && geometry.tree?.contains(uiEvent.x(), uiEvent.y()) == true) {
            val row = input.explorerRowAt(uiEvent.x(), uiEvent.y(), pointerContext)
            val path = (row as? IdeExplorerRow.ProjectEntry)?.entry?.path
            if (uiEvent.button() == 1) {
                val workspace = (state.page as? IdePageState.Workspace)?.value ?: return true
                val computer = row is IdeExplorerRow.ComputerRoot || row is IdeExplorerRow.ComputerEntry
                treeSelection.context(path)
                focusArea = if (computer) IdeFocusArea.Editor else IdeFocusArea.Tree
                terminalOverlay.focusLost()
                host.clearFocus()
                explorerMenu =
                    IdeExplorerMenu(
                        workspace.project.directoryName,
                        path,
                        computer,
                        uiEvent.x().toInt(),
                        uiEvent.y().toInt(),
                        count = treeSelection.paths.size,
                        canPaste = treeSelection.canPaste,
                    )
                return true
            }
            if (uiEvent.button() != 0) return true
            if (row is IdeExplorerRow.ProjectEntry || row is IdeExplorerRow.ProjectRoot) {
                focusArea = IdeFocusArea.Tree
                terminalOverlay.focusLost()
                host.clearFocus()
                val range = uiEvent.modifiers() and IdeModifier.SHIFT != 0
                val additive = uiEvent.modifiers() and IdeModifier.CONTROL != 0
                if (path != null && (range || additive)) {
                    treeSelection.extend(path, pointerContext.explorer, range, additive)
                    return true
                }
                if (path == null) {
                    treeSelection.select(null)
                    projectExpanded = !projectExpanded
                    return true
                }
                val workspace = (state.page as? IdePageState.Workspace)?.value ?: return true
                treeSelection.context(path)
                val sources = treeSelection.paths.selectionRoots()
                input.projectPressed(
                    uiEvent.x(),
                    uiEvent.y(),
                    sources,
                    onClick = { context ->
                        val pressed = input.explorerRowAt(uiEvent.x(), uiEvent.y(), context)
                        if ((pressed as? IdeExplorerRow.ProjectEntry)?.entry?.path != path) return@projectPressed
                        treeSelection.select(path)
                        if (row.expanded != null) {
                            if (!collapsed.add(path)) collapsed.remove(path)
                        } else {
                            controller.dispatch(IdeCommand.OpenFile(path))
                            if (doubleClick) focusArea = IdeFocusArea.Editor
                        }
                    },
                    onDrop = { directory ->
                        projectExpanded = true
                        if (directory != null) collapsed.remove(directory)
                        controller.dispatch(IdeCommand.PasteEntries(sources, directory, workspace.tree, move = true))
                    },
                )
                return true
            }
        }
        treeSelection.select(null)
        if (focusArea == IdeFocusArea.Tree) focusArea = IdeFocusArea.Editor
        if (input.explorerPressed(uiEvent.x(), uiEvent.y(), uiEvent.modifiers(), pointerContext)) {
            focusArea = IdeFocusArea.Editor
            treeSelection.select(null)
            host.clearFocus()
            terminalOverlay.focusLost()
            return true
        }
        val hit =
            pointerContext.hitTargets
                .asReversed()
                .firstOrNull { it.enabled && it.bounds.contains(uiEvent.x(), uiEvent.y()) }
        val hitAction = hit?.action
        if (input.pointerClicked(uiEvent.x(), uiEvent.y(), uiEvent.modifiers(), pointerContext, doubleClick)) {
            if (hitAction == IdeHitAction.ProjectChoice) resetProjectSearch()
            if (hitAction == IdeHitAction.GitOperation || hitAction == IdeHitAction.Build ||
                hitAction == IdeHitAction.Run
            ) {
                focusMode = false
            }
            focusArea =
                when {
                    hitAction == IdeHitAction.Peripherals && peripheralPicker != null -> {
                        IdeFocusArea.Peripherals
                    }

                    hitAction == IdeHitAction.GitClose || (hit?.gitCommand as? IdeCommand.GitPreview)?.showDiff == true -> {
                        IdeFocusArea.Editor
                    }

                    hitAction in
                        setOf(
                            IdeHitAction.FindFocus,
                            IdeHitAction.FindPrevious,
                            IdeHitAction.FindNext,
                            IdeHitAction.FindClose,
                            IdeHitAction.DiagnosticChoice,
                            IdeHitAction.FileTab,
                            IdeHitAction.CloseFileTab,
                            IdeHitAction.PreviousFileTabs,
                            IdeHitAction.NextFileTabs,
                        )
                    -> {
                        IdeFocusArea.Editor
                    }

                    geometry.editor.contains(uiEvent.x(), uiEvent.y()) -> {
                        IdeFocusArea.Editor
                    }

                    pointerContext.gitVisible && geometry.tree?.contains(uiEvent.x(), uiEvent.y()) == true -> {
                        IdeFocusArea.Git
                    }

                    // Buttons and transient windows do not own text input. Keep the action's focus.
                    else -> {
                        focusArea
                    }
                }
            host.clearFocus()
            if (focusArea == IdeFocusArea.Terminal) terminalOverlay.focus() else terminalOverlay.focusLost()
            return true
        }
        input.pointerActivity()
        return geometry.panel.contains(uiEvent.x(), uiEvent.y())
    }

    fun mouseDragged(event: IdePointerInput): Boolean {
        if (sessionClosed || controller.isClosed()) return false
        val viewport = viewport()
        if (!viewport.supported) return true
        val uiEvent = event.map(viewport)
        val geometry = geometry()
        synchronizeQuickOpen()
        if (overlays.drag(uiEvent, geometry.panel) || projectSearch.drag(uiEvent.x())) return true
        if (controller.viewState().dialog != null) {
            scrollbarInteraction.release()
            return true
        }
        if (scrollbarInteraction.drag(uiEvent.x(), uiEvent.y(), ::moveScrollbar)) return true
        if (terminalOverlay.visible) {
            val overlay = terminalOverlayGeometry(geometry)
            if (overlay.grid?.let { terminalOverlay.drag(it, uiEvent.x(), uiEvent.y()) } == true) return true
            if (overlay.panel.contains(uiEvent.x(), uiEvent.y())) return true
        }
        if (resizingDevices) {
            deviceWidth = (geometry.content.right - uiEvent.x().toInt()).coerceIn(IdePeripheralPicker.MIN_WIDTH, 440)
            return true
        }
        if (splitters.drag(uiEvent.x().toInt(), uiEvent.y().toInt(), geometry)) return true
        if (input.explorerDragged(uiEvent.x(), uiEvent.y(), pointerContext(geometry))) return true
        if (focusArea == IdeFocusArea.Editor) {
            return input.dragTextSelection(uiEvent.x(), uiEvent.y(), pointerContext(geometry))
        }
        return false
    }

    fun mouseReleased(event: IdePointerInput): Boolean {
        if (sessionClosed || controller.isClosed()) return false
        projectSearch.release()
        input.endTextSelection()
        if (resizingDevices) {
            resizingDevices = false
            return true
        }
        val viewport = viewport()
        if (!viewport.supported) {
            input.cancelExplorerDrag()
            return true
        }
        val uiEvent = event.map(viewport)
        synchronizeQuickOpen()
        if (overlays.active || controller.viewState().dialog != null) input.cancelExplorerDrag()
        if (terminalOverlay.release()) return true
        if (scrollbarInteraction.release()) return true
        if (overlays.release()) return true
        if (controller.viewState().dialog != null) return true
        if (splitters.release()) return true
        if (input.explorerReleased(uiEvent.x(), uiEvent.y(), uiEvent.modifiers(), pointerContext(geometry()))) return true
        return false
    }

    private fun moveScrollbar(
        target: IdeScrollTarget,
        position: Int,
    ) {
        if (target == IdeScrollTarget.Hover) {
            hoverViewport.move(position)
            return
        }
        val workspace = (controller.viewState().page as? IdePageState.Workspace)?.value ?: return
        val editor = workspace.editor as? IdeEditorView.Text ?: return
        controller.dispatch(
            IdeCommand.ScrollEditor(
                if (target == IdeScrollTarget.EditorLines) position - editor.firstVisibleLine else 0,
                if (target == IdeScrollTarget.EditorColumns) position - editor.firstVisibleColumn else 0,
            ),
        )
    }

    private val hoverViewport = IdeHoverViewport()
    private val scrollbarInteraction = IdeScrollbarInteraction()
    private var scrollbarDocument: Pair<ru.lazyhat.compukters.ide.client.state.IdeEditorSource, Long>? = null

    private var confirmationId: Long? = null
    private var confirmationFirstRow = 0

    private fun confirmationRow(
        dialog: IdeDialogState?,
        delta: Int = 0,
    ): Int {
        val confirmation = dialog as? IdeDialogState.Confirmation ?: return 0
        if (confirmationId != confirmation.actionId) {
            confirmationId = confirmation.actionId
            confirmationFirstRow = 0
        }
        val maximum = (confirmation.lines.size - IdeRenderer.CONFIRMATION_ROWS).coerceAtLeast(0)
        confirmationFirstRow = (confirmationFirstRow + delta).coerceIn(0, maximum)
        return confirmationFirstRow
    }

    fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        scrollX: Double,
        scrollY: Double,
    ): Boolean {
        if (sessionClosed || controller.isClosed()) return false
        val viewport = viewport()
        if (!viewport.supported) return true
        if (explorerMenu != null) return true
        val uiMouseX = viewport.toVirtualX(mouseX)
        val uiMouseY = viewport.toVirtualY(mouseY)
        val geometry = geometry()
        synchronizeQuickOpen()
        if (overlays.scroll(uiMouseX, uiMouseY, scrollX, scrollY, geometry.panel)) return true
        controller.viewState().dialog?.let {
            confirmationRow(it, -scrollY.compareTo(0.0))
            return true
        }
        if ((controller.viewState().page as? IdePageState.Workspace)?.value?.git?.menu != null) {
            return input.scroll(uiMouseX, uiMouseY, scrollX, scrollY, pointerContext(geometry))
        }
        if (searchingProjects()) {
            val first = input.projectFirstRow
            input.scrollProjects(uiMouseX, uiMouseY, scrollY, pointerContext(geometry))
            if (first != input.projectFirstRow) projectSearch.scrolled(input.projectFirstRow)
            return true
        }
        peripheralPicker?.takeIf { !projectSwitcherOpen && !terminalOverlay.visible }?.let { view ->
            if (geometry.deviceBounds.contains(uiMouseX, uiMouseY)) {
                val maximum = (view.entries.size - IdePeripheralPicker.rowCount(geometry.deviceBounds)).coerceAtLeast(0)
                peripheralPicker = view.copy(firstRow = (view.firstRow - scrollY.toInt()).coerceIn(0, maximum))
                return true
            }
        }
        val hoverModel = presentation(geometry).model
        if (scrollY != 0.0 && hoverModel.resourceRows.keys.any { it.contains(uiMouseX, uiMouseY) }) {
            resources.move(if (scrollY > 0) -1 else 1)
            return true
        }
        if (hoverViewport.scroll(hoverModel, uiMouseX, uiMouseY, scrollY)) return true
        if (terminalOverlay.visible && terminalOverlayGeometry(geometry).panel.contains(uiMouseX, uiMouseY)) {
            terminalOverlay.scroll(scrollY)
            return true
        }
        if (geometry.fileTabs?.contains(uiMouseX, uiMouseY) == true) {
            if (scrollY != 0.0 ||
                scrollX != 0.0
            ) {
                fileTabFirstIndex = (fileTabFirstIndex + if (scrollY < 0 || scrollX > 0) 1 else -1).coerceAtLeast(0)
            }
            return true
        }
        return input.scroll(uiMouseX, uiMouseY, scrollX, scrollY, pointerContext(geometry))
    }

    fun mouseMoved(
        mouseX: Double,
        mouseY: Double,
    ) {
        if (sessionClosed || controller.isClosed()) return
        val viewport = viewport()
        if (viewport.supported) {
            val uiX = viewport.toVirtualX(mouseX)
            val uiY = viewport.toVirtualY(mouseY)
            pointerX = uiX
            pointerY = uiY
            if (quickOpen.visible) quickOpen.hover(uiX, uiY, geometry().panel)
            if (overlays.active || scrollbarInteraction.active) return
            val model = presentation().model
            if (model.resourceRows.keys.any { it.contains(uiX, uiY) }) return
            if (model.hoverBounds?.contains(uiX, uiY) == true) return
            val modifiers = if (controlDown) IdeModifier.CONTROL else 0
            input.pointerMoved(
                uiX,
                uiY,
                modifiers,
                pointerContext(geometry()),
            )
        }
    }

    fun keyPressed(event: IdeKeyInput): Boolean {
        if (sessionClosed || controller.isClosed()) return false
        shortcutKey = null
        val handled = routeKey(event)
        // Minecraft may recognize paste from the live keyboard state even when the
        // platform omitted Ctrl from this key's modifier mask.
        if (handled && (event.key in IdeKeyCode.A..IdeKeyCode.Z || event.key == IdeKeyCode.SPACE) &&
            (event.paste || (event.modifiers and (IdeModifier.CONTROL or IdeModifier.ALT) == IdeModifier.CONTROL))
        ) {
            shortcutKey = event.key
        }
        return handled
    }

    private fun routeKey(event: IdeKeyInput): Boolean {
        if (event.key == IdeKeyCode.ESCAPE && input.cancelExplorerDrag()) return true
        if (input.explorerDragActive) return true
        if (
            event.key == IdeKeyCode.LEFT_CONTROL || event.key == IdeKeyCode.RIGHT_CONTROL ||
            event.modifiers and IdeModifier.CONTROL != 0
        ) {
            controlDown = true
        }
        if (!viewport().supported) return event.key != IdeKeyCode.ESCAPE
        synchronizeQuickOpen()
        if (overlays.key(event, geometry().panel)) return true
        controller.viewState().dialog?.let { dialog ->
            if (dialog is IdeDialogState.Confirmation && dialog.lines.size > IdeRenderer.CONFIRMATION_ROWS) {
                val delta =
                    when (event.key) {
                        IdeKeyCode.UP -> -1
                        IdeKeyCode.DOWN -> 1
                        IdeKeyCode.PAGE_UP -> -IdeRenderer.CONFIRMATION_ROWS
                        IdeKeyCode.PAGE_DOWN -> IdeRenderer.CONFIRMATION_ROWS
                        else -> 0
                    }
                if (delta != 0) {
                    confirmationRow(dialog, delta)
                    return true
                }
            }
            return input.keyPressed(event, focusState())
        }
        if ((controller.viewState().page as? IdePageState.Workspace)?.value?.git?.menu != null) {
            val handled = input.keyPressed(event, focusState())
            if ((controller.viewState().page as? IdePageState.Workspace)?.value?.git?.menu == null) focusArea = IdeFocusArea.Editor
            return handled
        }
        if (focusArea == IdeFocusArea.Tree && (event.modifiers == IdeModifier.CONTROL || event.paste)) {
            val action =
                when {
                    event.paste || event.key == IdeKeyCode.V -> IdeHitAction.PasteEntries
                    event.key == IdeKeyCode.C -> IdeHitAction.CopyEntries
                    event.key == IdeKeyCode.X -> IdeHitAction.CutEntries
                    else -> null
                }
            if (action != null) {
                if (explorerMenu?.computer == true) return true
                explorerMenu = null
                executeExplorerAction(action)
                return true
            }
        }
        explorerMenu?.let { menu ->
            val count = menu.items.size
            when (event.key) {
                IdeKeyCode.ESCAPE -> {
                    explorerMenu = null
                }

                IdeKeyCode.UP -> {
                    explorerMenu = menu.copy(index = if (menu.index <= 0) count - 1 else menu.index - 1)
                }

                IdeKeyCode.DOWN -> {
                    explorerMenu = menu.copy(index = (menu.index + 1) % count)
                }

                IdeKeyCode.ENTER -> {
                    explorerMenu = null
                    menu.items.getOrNull(menu.index)?.let { executeExplorerAction(it.first) }
                }
            }
            return true
        }
        if (focusArea == IdeFocusArea.Tree && event.modifiers == IdeModifier.SHIFT &&
            (event.key == IdeKeyCode.UP || event.key == IdeKeyCode.DOWN)
        ) {
            navigateProject(event.key, extend = true)
            return true
        }
        if (focusArea == IdeFocusArea.Tree && event.modifiers == 0) {
            when (event.key) {
                IdeKeyCode.ESCAPE -> {
                    treeSelection.cancelCut()
                    treeSelection.select(null)
                    focusArea = IdeFocusArea.Editor
                }

                IdeKeyCode.UP, IdeKeyCode.DOWN, IdeKeyCode.LEFT, IdeKeyCode.RIGHT, IdeKeyCode.ENTER -> {
                    navigateProject(event.key)
                }

                IdeKeyCode.DELETE -> {
                    executeExplorerAction(IdeHitAction.Delete)
                }

                IdeKeyCode.F2 -> {
                    executeExplorerAction(IdeHitAction.Rename)
                }

                else -> {
                    return input.keyPressed(event, focusState())
                }
            }
            return true
        }
        if (searchingProjects()) return projectKey(event)
        if (focusArea == IdeFocusArea.Editor) {
            if (event.key == IdeKeyCode.SPACE && event.modifiers == IdeModifier.CONTROL &&
                resources.request(resourceEditor(), explicit = true)
            ) {
                return true
            }
            val list = resources.view(resourceEditor())
            if (list != null && event.modifiers == 0) {
                when (event.key) {
                    IdeKeyCode.UP -> resources.move(-1)
                    IdeKeyCode.DOWN -> resources.move(1)
                    IdeKeyCode.ENTER, IdeKeyCode.TAB -> insertResource(list.selected)
                    IdeKeyCode.ESCAPE -> resources.dismiss()
                    else -> return input.keyPressed(event, focusState())
                }
                return true
            }
        }
        if ((event.key == IdeKeyCode.N || event.key == IdeKeyCode.B) &&
            event.modifiers and (IdeModifier.CONTROL or IdeModifier.SHIFT) == (IdeModifier.CONTROL or IdeModifier.SHIFT) &&
            event.modifiers and IdeModifier.ALT == 0 && focusArea != IdeFocusArea.Terminal
        ) {
            return openQuickOpen(blocks = event.key == IdeKeyCode.B)
        }
        if (event.key == IdeKeyCode.ESCAPE && focusMode && !projectSwitcherOpen && !terminalOverlay.visible &&
            (controller.viewState().page as? IdePageState.Workspace)?.value?.editor.let {
                it !is IdeEditorView.Text ||
                    (
                        it.find == null && it.analysis.completion == null &&
                            (it.analysis as? IdeAnalysisState.Active)?.interaction !is IdeSemanticInteraction.Chooser
                    )
            }
        ) {
            focusMode = false
            return true
        }
        if (event.key == IdeKeyCode.ESCAPE && peripheralPicker != null && !projectSwitcherOpen && !terminalOverlay.visible) {
            closePeripherals()
            return true
        }
        if (focusArea == IdeFocusArea.Peripherals && peripheralPicker != null && !projectSwitcherOpen && !terminalOverlay.visible) {
            if (event.key == IdeKeyCode.C &&
                event.modifiers and (IdeModifier.CONTROL or IdeModifier.SHIFT or IdeModifier.ALT) == IdeModifier.CONTROL
            ) {
                activateUiAction(IdeHitAction.PeripheralCopyName)
            }
            return true
        }
        if (splitters.captured) return true
        if (focusArea == IdeFocusArea.Terminal && terminalOverlay.keyPressed(event, host.clipboard) { host.clipboard = it }) {
            return true
        }
        if (
            focusArea == IdeFocusArea.Editor &&
            (event.key == IdeKeyCode.LEFT_CONTROL || event.key == IdeKeyCode.RIGHT_CONTROL)
        ) {
            val x = pointerX
            val y = pointerY
            if (x != null && y != null && presentation().model.hoverBounds?.contains(x, y) != true) {
                input.pointerMoved(x, y, IdeModifier.CONTROL, pointerContext(geometry()))
            }
        }
        return input.keyPressed(event, focusState())
    }

    fun keyReleased(event: IdeKeyInput): Boolean {
        if (sessionClosed || controller.isClosed()) return false
        if (event.key == shortcutKey) shortcutKey = null
        if (event.key == IdeKeyCode.LEFT_CONTROL || event.key == IdeKeyCode.RIGHT_CONTROL) controlDown = false
        if (!viewport().supported) return true
        if (overlays.active) return true
        val semanticHandled = input.keyReleased(event)
        if (focusArea == IdeFocusArea.Terminal && terminalOverlay.keyReleased(event.key)) return true
        return semanticHandled
    }

    fun charTyped(event: IdeCharacterInput): Boolean {
        if (sessionClosed || controller.isClosed()) return false
        // Some input backends emit a text event for the letter of a handled shortcut.
        val shortcut = shortcutKey
        shortcutKey = null
        if (shortcut != null && event.text
                .singleOrNull()
                ?.uppercaseChar()
                ?.code == shortcut
        ) {
            return true
        }
        if (!viewport().supported) return true
        synchronizeQuickOpen()
        if (overlays.type(event.text)) return true
        if (explorerMenu != null || focusArea == IdeFocusArea.Tree) return true
        if (controller.viewState().dialog == null && searchingProjects()) {
            if (projectSearch.type(event.text)) input.projectFirstRow = 0
            return true
        }
        if (focusArea == IdeFocusArea.Peripherals && peripheralPicker != null && !projectSwitcherOpen &&
            !terminalOverlay.visible
        ) {
            return true
        }
        val inputEvent = IdeCharacterInput(event.text)
        if (focusArea == IdeFocusArea.Terminal && terminalOverlay.charTyped(inputEvent)) return true
        return input.charTyped(inputEvent, focusState())
    }

    fun removed() {
        input.endTextSelection()
        overlays.close()
        input.cancelExplorerDrag()
        splitters.focusLost()
        terminalOverlay.focusLost()
        if (!sessionClosed && !controller.isClosed()) controller.dispatch(IdeCommand.EditorFocusLost)
        if (!returningToParent) {
            host.abandonParent()
            closeSession()
        }
    }

    fun tick() {
        if (sessionClosed || controller.isClosed()) return
        controller.tick()
        if (controller.viewState().page !is IdePageState.Workspace) focusMode = false
        prompt.pollTokenCheck()
        peripheralObserver.tick(controller.viewState().target.attachedTarget())
        pollPeripherals()
        terminalOverlay.setTarget(
            controller
                .viewState()
                .target
                .terminalReference(),
        )
        if (!terminalOverlay.visible && focusArea == IdeFocusArea.Terminal) focusArea = IdeFocusArea.Editor
        if (controller.isCloseReady()) restoreParent()
    }

    fun frame(
        mouseX: Int,
        mouseY: Int,
    ): IdeScreenFrame {
        val viewport = viewport()
        val snapshot =
            presentation(
                viewport = viewport,
                pointerX = viewport.toVirtualX(mouseX.toDouble()).toInt(),
                pointerY = viewport.toVirtualY(mouseY.toDouble()).toInt(),
            )
        val geometry = snapshot.geometry
        val state = snapshot.state
        val model = snapshot.model
        IdeVisibleFrameEvidence.from(state, model)?.let { evidence ->
            visibleLatency.frameExtracted(
                evidence.documentRevision,
                evidence.presentationVisible,
                evidence.completionVisible,
            )
        }
        return IdeScreenFrame(
            viewport,
            geometry,
            model,
            terminalOverlay.state(),
            terminalOverlay.visible && viewport.supported,
            terminalOverlay.focused,
        )
    }

    private var projectTreeVisible = true
    private var focusMode = false
    private var deviceWidth: Int? = null
    private var resizingDevices = false

    private fun geometry(
        viewport: CompuktersUiViewport = viewport(),
        state: IdeViewState = controller.viewState(),
    ): IdeRenderGeometry {
        val layout = splitters.layout
        val workspace = (state.page as? IdePageState.Workspace)?.value
        return IdeRenderGeometry.compute(
            viewport.width,
            viewport.height,
            layout.treeWidth,
            layout.diagnosticsHeight,
            workspace?.bottom?.tab != null,
            treeVisible = workspace != null && (projectTreeVisible || workspace.git.visible),
            IdeCodeFontProfile.DEFAULT,
            findVisible =
                (workspace?.editor as? IdeEditorView.Text)?.find != null,
            tabsVisible = workspace?.openFiles?.isNotEmpty() == true,
            mode =
                when {
                    workspace == null -> IdeWorkspaceMode.Code
                    focusMode -> IdeWorkspaceMode.Focus
                    peripheralPicker != null && !terminalOverlay.visible -> IdeWorkspaceMode.Devices
                    else -> IdeWorkspaceMode.Code
                },
            deviceWidth = deviceWidth ?: viewport.width / 4,
            terminalVisible = terminalOverlay.visible,
        )
    }

    private fun viewport(): CompuktersUiViewport = host.viewport()

    private fun admitFileTabScroll(
        geometry: IdeRenderGeometry,
        state: IdeViewState,
    ) {
        val workspace = (state.page as? IdePageState.Workspace)?.value
        val active = workspace?.activeFile
        val bounds = geometry.fileTabs
        if (workspace != null && bounds != null) {
            fileTabFirstIndex =
                IdeFileTabBar
                    .layout(
                        bounds,
                        workspace.openFiles,
                        fileTabFirstIndex,
                        if (active != lastActiveTab || bounds.width != lastFileTabWidth) {
                            active
                        } else {
                            null
                        },
                    ).firstIndex
        } else {
            fileTabFirstIndex = 0
        }
        lastActiveTab = active
        lastFileTabWidth = bounds?.width ?: 0
    }

    private fun focusState(): IdeFocusState = presentation().focus(focusArea)

    private fun pointerContext(geometry: IdeRenderGeometry): IdePointerContext = presentation(geometry).pointer

    private fun presentation(
        geometryOverride: IdeRenderGeometry? = null,
        viewport: CompuktersUiViewport = viewport(),
        pointerX: Int? = null,
        pointerY: Int? = null,
    ): IdePresentationSnapshot {
        val initial = controller.viewState()
        val geometry = geometryOverride ?: geometry(viewport, initial)
        val source = (initial.page as? IdePageState.Workspace)?.value?.editor as? IdeEditorView.Text
        if (source != null && geometry.supported && viewport.supported) {
            val area = IdeSourceGeometry(source, geometry)
            controller.updateEditorViewport(area.visibleColumns, area.visibleRows)
        }
        val raw = controller.viewState()
        val state = if (projectSwitcherOpen || raw.page is IdePageState.Start) projectSearch.filtered(raw) else raw
        synchronizeQuickOpen(state)
        prompt.admitLayout(geometry.panel)
        admitFileTabScroll(geometry, state)
        val workspace = (state.page as? IdePageState.Workspace)?.value
        val rows = explorerRows(workspace)
        val treeFirstRow = input.clampTree(rows.size, geometry.tree?.height ?: 0)
        if (overlays.active || state.dialog != null || geometry.tree == null || workspace?.git?.visible != false) {
            explorerMenu = null
            input.cancelExplorerDrag()
        }
        val analysis = (workspace?.editor as? IdeEditorView.Text)?.analysis as? IdeAnalysisState.Active
        val editor = workspace?.editor as? IdeEditorView.Text
        if (overlays.active || state.dialog != null || projectSwitcherOpen || focusArea != IdeFocusArea.Editor) resources.dismiss()
        val document = editor?.let { it.source to it.contentRevision }
        if (document != scrollbarDocument) scrollbarInteraction.release()
        scrollbarDocument = document
        val hover = analysis?.interaction as? IdeSemanticInteraction.Hover
        hoverViewport.admit(hover)
        val model =
            IdeRenderer.extract(
                state,
                geometry,
                resources = resources.view(editor),
                blockLookup = resourceLookup,
                prompt = prompt.state,
                confirmationFirstRow = confirmationRow(state.dialog),
                hoverScroll = hoverViewport.scroll,
                hoverControlDown = controlDown,
                hoverDocumentation = hoverViewport.documentation,
                statusDetails = if (viewport.supported && geometry.supported) overlays.details.view(geometry.panel) else null,
                quickOpen = if (viewport.supported && geometry.supported) quickOpen.view(geometry.panel) else null,
                treeFirstRow = treeFirstRow,
                selectedTreePath = selectedTreePath,
                selectedTreePaths = treeSelection.paths,
                cutTreePaths = treeSelection.cut,
                explorerRows = rows,
                explorerMenu = explorerMenu,
                terminalState = terminalOverlay.state().presentationStatus(),
                terminalVisible = terminalOverlay.visible,
                explorerDrag = input.explorerDragVisual,
                projectFirstRow = input.projectFirstRow,
                projectField = projectSearch.view(),
                projectSelection = projectSearch.selected,
                fileTabFirstIndex = fileTabFirstIndex,
                peripheralPicker =
                    peripheralPicker
                        ?.takeIf {
                            !overlays.active && state.dialog == null && !projectSwitcherOpen &&
                                !terminalOverlay.visible
                        }?.copy(
                            observation = peripheralObserver.snapshot(state.target.attachedTarget()),
                            writable =
                                (workspace?.editor as? IdeEditorView.Text)?.let {
                                    !it.readOnly && it.path?.value?.endsWith(
                                        ".kt",
                                    ) == true
                                } ==
                                    true,
                        ),
                projectSwitcherOpen = projectSwitcherOpen && !overlays.active && state.dialog == null,
                uiScale = preferences.uiScale(),
                viewportSupported = viewport.supported,
                pointerX = pointerX,
                pointerY = pointerY,
            )
        return IdePresentationSnapshot(state, geometry, model, treeFirstRow, rows)
    }

    private fun cancelPeripheralRename() {
        peripheralRenameFuture?.cancel(false)
        peripheralRenameFuture = null
        peripheralRenameEntry = null
        if (prompt.state?.kind is IdePromptKind.RenamePeripheral) prompt.cancel()
    }

    private fun closePeripherals() {
        if (focusArea == IdeFocusArea.Peripherals) focusArea = IdeFocusArea.Editor
        cancelPeripheralRename()
        peripheralPicker = null
        resizingDevices = false
        peripheralFuture?.cancel(false)
        peripheralFuture = null
        peripheralTarget = null
    }

    private fun refreshPeripherals() {
        cancelPeripheralRename()
        peripheralFuture?.cancel(false)
        peripheralFuture = null
        peripheralTarget =
            controller
                .viewState()
                .target
                .attachedTarget()
                ?.let { IdeTargetReference(it.id, it.profile) }
        val target = peripheralTarget
        if (target == null) {
            peripheralPicker = IdePeripheralPickerView(message = "Attach to a computer", detached = true)
            return
        }
        peripheralFuture = peripheralRequest(target)
        peripheralPicker =
            IdePeripheralPickerView(
                loading = peripheralFuture != null,
                message =
                    if (peripheralFuture ==
                        null
                    ) {
                        "Discovery unavailable"
                    } else {
                        null
                    },
            )
    }

    private fun pollPeripherals() {
        if (peripheralPicker == null) return
        if (controller.viewState().page !is IdePageState.Workspace) {
            closePeripherals()
            return
        }
        val target =
            controller
                .viewState()
                .target
                .attachedTarget()
                ?.let { IdeTargetReference(it.id, it.profile) }
        if (target != peripheralTarget) {
            refreshPeripherals()
            return
        }
        pollPeripheralRename()
        val future = peripheralFuture ?: return
        if (!future.isDone) return
        peripheralFuture = null
        val reply = runCatching { future.join() }.getOrNull()
        peripheralPicker =
            when (reply) {
                is IdeTargetReply.NamedPeripherals -> {
                    IdePeripheralPickerView(
                        reply.entries,
                        if (reply.truncated) "List truncated" else null,
                    )
                }

                is IdeTargetReply.Failed -> {
                    IdePeripheralPickerView(message = reply.failure.detail)
                }

                else -> {
                    IdePeripheralPickerView(message = "Peripheral discovery failed")
                }
            }
    }

    private fun activateUiAction(action: IdeHitAction): Boolean {
        when (action) {
            IdeHitAction.CodeMode, IdeHitAction.FocusMode -> {
                closePeripherals()
                terminalOverlay.hide()
                projectSwitcherOpen = false
                focusMode = action == IdeHitAction.FocusMode
                if (!focusMode) projectTreeVisible = true
                focusArea = IdeFocusArea.Editor
            }

            IdeHitAction.PeripheralSource -> {
                val view = peripheralPicker ?: return false
                val editor = (controller.viewState().page as? IdePageState.Workspace)?.value?.editor as? IdeEditorView.Text ?: return false
                val range = IdePeripheralPicker.nextReference(view, editor) ?: return false
                controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(range.startUtf16, false)))
                controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(range.endUtf16, true)))
                focusArea = IdeFocusArea.Editor
                if (geometry().devices == null) closePeripherals()
            }

            IdeHitAction.Peripherals -> {
                focusMode = false
                if (peripheralPicker != null && !terminalOverlay.visible) {
                    closePeripherals()
                } else {
                    projectSwitcherOpen = false
                    terminalOverlay.hide()
                    if (peripheralPicker == null) refreshPeripherals()
                }
            }

            IdeHitAction.PeripheralRefresh -> {
                refreshPeripherals()
            }

            IdeHitAction.PeripheralClose -> {
                closePeripherals()
            }

            IdeHitAction.PeripheralInsert -> {
                val entry = peripheralPicker?.let(IdePeripheralPicker::selected) ?: return false
                val editor = (controller.viewState().page as? IdePageState.Workspace)?.value?.editor as? IdeEditorView.Text
                if (entry.duplicate || peripheralPicker?.loading == true || editor == null || editor.readOnly ||
                    editor.path?.value?.endsWith(".kt") != true
                ) {
                    return false
                }
                controller.dispatch(IdeCommand.InsertPeripheralConstant(entry.name))
            }

            IdeHitAction.PeripheralCopyName -> {
                val view = peripheralPicker ?: return false
                if (view.loading) return false
                host.clipboard = IdePeripheralPicker.selected(view)?.name ?: return false
                peripheralPicker = view.copy(message = "Name copied")
            }

            IdeHitAction.PeripheralCopyLookup -> {
                val view = peripheralPicker ?: return false
                if (view.loading) return false
                host.clipboard = IdePeripheralPicker.lookup(view) ?: return false
                peripheralPicker = view.copy(message = "Lookup copied")
            }

            IdeHitAction.PeripheralLookupType -> {
                val view = peripheralPicker ?: return false
                val count = IdePeripheralPicker.selected(view)?.lookupTypes?.size ?: return false
                if (count == 0 || view.loading) return false
                peripheralPicker = view.copy(lookupIndex = (view.lookupIndex + 1) % count, message = null)
            }

            IdeHitAction.PeripheralRename -> {
                val view = peripheralPicker ?: return false
                val entry = IdePeripheralPicker.selected(view) ?: return false
                if (entry.reference == null || view.loading || peripheralTarget == null) return false
                peripheralRenameEntry = entry
                prompt.open(IdePromptKind.RenamePeripheral(entry.name), entry.name)
                controller.dispatch(IdeCommand.EditorFocusLost)
                host.clearFocus()
            }

            IdeHitAction.StatusDetails -> {
                val state = controller.viewState()
                val workspace = (state.page as? IdePageState.Workspace)?.value ?: return false
                if (overlays.active || state.dialog != null || splitters.captured) return false
                projectSwitcherOpen = false
                input.cancelExplorerDrag()
                terminalOverlay.hide()
                if (focusArea == IdeFocusArea.Terminal) focusArea = IdeFocusArea.Editor
                controller.dispatch(IdeCommand.EditorFocusLost)
                overlays.details.open(
                    workspace.project.directoryName,
                    IdeStatusBar.messages(workspace, state.target, state.tooling, state.busy),
                )
                host.clearFocus()
                return true
            }

            IdeHitAction.BlockCatalog -> {
                return openQuickOpen(blocks = true)
            }

            IdeHitAction.QuickOpen -> {
                return openQuickOpen()
            }

            IdeHitAction.PreviousFileTabs -> {
                fileTabFirstIndex = (fileTabFirstIndex - 1).coerceAtLeast(0)
            }

            IdeHitAction.NextFileTabs -> {
                fileTabFirstIndex++
            }

            IdeHitAction.ScaleAuto, IdeHitAction.ScaleTwo, IdeHitAction.ScaleThree -> {
                preferences.saveUiScale(IdeUiScale.entries.single { it.action == action })
            }

            IdeHitAction.CreateProject -> {
                projectSwitcherOpen = false
                prompt.open(IdePromptKind.CreateProject)
            }

            IdeHitAction.OpenProject -> {
                focusArea = IdeFocusArea.Editor
            }

            IdeHitAction.ProjectSwitcher -> {
                projectSwitcherOpen = !projectSwitcherOpen
                if (projectSwitcherOpen) {
                    terminalOverlay.hide()
                    if (focusArea == IdeFocusArea.Terminal) focusArea = IdeFocusArea.Editor
                }
            }

            IdeHitAction.OpenExisting -> {
                projectSwitcherOpen = false
                prompt.open(IdePromptKind.OpenExisting)
            }

            IdeHitAction.CloneProject -> {
                projectSwitcherOpen = false
                prompt.open(IdePromptKind.CloneRemote)
            }

            IdeHitAction.ProjectTool -> {
                if (focusMode) projectTreeVisible = false
                focusMode = false
                val workspace = (controller.viewState().page as? IdePageState.Workspace)?.value
                if (workspace?.git?.visible == true) {
                    controller.dispatch(IdeCommand.GitVisible(false))
                    projectTreeVisible = true
                } else {
                    projectTreeVisible = !projectTreeVisible
                }
                focusArea = IdeFocusArea.Editor
            }

            IdeHitAction.GitToggle -> {
                focusMode = false
                val page = controller.viewState().page as? IdePageState.Workspace ?: return false
                controller.dispatch(IdeCommand.GitVisible(!page.value.git.visible))
                focusArea = if (page.value.git.visible) IdeFocusArea.Editor else IdeFocusArea.Git
            }

            IdeHitAction.GitRemote -> {
                val workspace = (controller.viewState().page as? IdePageState.Workspace)?.value
                prompt.open(
                    IdePromptKind.GitRemoteUrl,
                    workspace
                        ?.git
                        ?.status
                        ?.remote
                        .orEmpty(),
                )
            }

            IdeHitAction.GitBranch -> {
                controller.dispatch(IdeCommand.GitMenu(null))
                prompt.open(IdePromptKind.GitBranch)
            }

            IdeHitAction.GitCommit -> {
                controller.dispatch(IdeCommand.GitCommitDraft())
            }

            IdeHitAction.GitAuthenticate -> {
                projectSwitcherOpen = false
                prompt.open(IdePromptKind.GitServer, "https://${controller.gitCredentialScope().authority}")
            }

            IdeHitAction.CreateText, IdeHitAction.CreateDirectory, IdeHitAction.Rename,
            IdeHitAction.CopyEntries,
            IdeHitAction.CutEntries,
            IdeHitAction.PasteEntries,
            IdeHitAction.MoveEntry, IdeHitAction.Delete,
            -> {
                executeExplorerAction(action)
            }

            IdeHitAction.RenameSymbol -> {
                val workspace = controller.viewState().page as? IdePageState.Workspace ?: return false
                val editor = workspace.value.editor as? IdeEditorView.Text ?: return false
                if (editor.readOnly || editor.path?.value?.endsWith(".kt") != true) return false
                prompt.open(IdePromptKind.RenameSymbol)
            }

            IdeHitAction.Terminal -> {
                focusMode = false
                terminalOverlay.toggle()
                focusArea = if (terminalOverlay.visible) IdeFocusArea.Terminal else IdeFocusArea.Editor
            }

            IdeHitAction.Confirm -> {
                return confirmPrompt()
            }

            IdeHitAction.Dismiss -> {
                return prompt.cancel()
            }

            else -> {
                return false
            }
        }
        host.clearFocus()
        return true
    }

    private fun terminalOverlayGeometry(geometry: IdeRenderGeometry): IdeTerminalOverlayGeometry = geometry.terminal()

    private fun IdeTargetState.terminalReference(): IdeTargetReference? =
        attachedTarget()?.takeIf { it.capabilities.terminal }?.let { IdeTargetReference(it.id, it.profile) }

    private fun IdeTargetState.attachedTarget(): IdeAttachedTarget? =
        when (this) {
            IdeTargetState.LocalOnly,
            is IdeTargetState.Attaching,
            is IdeTargetState.Detached,
            -> null

            is IdeTargetState.Attached -> target

            is IdeTargetState.Uploading -> target

            is IdeTargetState.Verified -> target

            is IdeTargetState.Observing -> target

            is IdeTargetState.ConfirmationRequired -> target

            is IdeTargetState.Deploying -> target

            is IdeTargetState.Deployed -> target

            is IdeTargetState.Submitting -> target

            is IdeTargetState.CommandSubmitted -> target

            is IdeTargetState.Failed -> target
        }

    private fun activateProjectAction(
        action: IdeHitAction,
        project: ru.lazyhat.compukters.ide.client.state.IdeProjectSummary,
    ): Boolean {
        if (action != IdeHitAction.RenameProjectFolder || project.external) return false
        projectSwitcherOpen = false
        prompt.open(IdePromptKind.RenameProject(project.directoryName), project.displayName)
        return true
    }

    private fun synchronizeQuickOpen(state: IdeViewState = controller.viewState()) {
        overlays.synchronize(state)
    }

    private fun openQuickOpen(blocks: Boolean = false): Boolean {
        val state = controller.viewState()
        val workspace = (state.page as? IdePageState.Workspace)?.value ?: return false
        if (blocks) {
            val editor = workspace.editor as? IdeEditorView.Text ?: return false
            if (editor.readOnly || editor.path?.value?.endsWith(".kt") != true) return false
        }
        if (prompt.state != null || state.dialog != null || state.busy.isNotEmpty() || splitters.captured) return false
        projectSwitcherOpen = false
        input.cancelExplorerDrag()
        input.pointerActivity()
        terminalOverlay.focusLost()
        controller.dispatch(IdeCommand.EditorFocusLost)
        if (blocks) quickOpen.openBlocks(workspace, catalog) else quickOpen.open(workspace)
        focusArea = IdeFocusArea.Editor
        host.clearFocus()
        return true
    }

    private fun acceptChoice(choice: QuickChoice) {
        when (choice) {
            is QuickChoice.File -> controller.dispatch(IdeCommand.OpenFile(choice.path))
            is QuickChoice.Block -> controller.dispatch(IdeCommand.Edit(IdeEditorInput.Type("\"${choice.value}\"")))
        }
        focusArea = IdeFocusArea.Editor
        host.clearFocus()
    }

    private fun confirmPrompt(): Boolean {
        if (prompt.state?.kind is IdePromptKind.RenamePeripheral) return confirmPeripheralRename()
        if (prompt.state?.kind is IdePromptKind.GitToken && prompt.state?.tokenCheck?.canSave != true) {
            prompt.checkToken(controller::validateGitCredentials)
            return true
        }
        val command = prompt.confirm() ?: return true
        controller.dispatch(command)
        return true
    }

    private fun confirmPeripheralRename(): Boolean {
        if (peripheralRenameFuture != null) return true
        val entry = peripheralRenameEntry ?: return true
        val target = peripheralTarget ?: return true
        val reference = entry.reference ?: return true
        val name =
            prompt.state
                ?.value
                ?.trim()
                ?.lowercase(java.util.Locale.ROOT) ?: return true
        if (!name.matches(Regex("[a-z][a-z0-9_-]{0,31}"))) {
            prompt.error("Use 1–32 letters, digits, underscores or hyphens, starting with a letter")
            return true
        }
        val current =
            controller
                .viewState()
                .target
                .attachedTarget()
                ?.let { IdeTargetReference(it.id, it.profile) }
        if (current != target) {
            prompt.error("Computer attachment changed; refresh Devices")
            return true
        }
        peripheralRenameFuture = runCatching { peripheralRename(target, reference, entry.name, name) }.getOrNull()
        if (peripheralRenameFuture == null) {
            prompt.error("Device rename unavailable")
        } else {
            peripheralPicker = peripheralPicker?.copy(loading = true, message = "Renaming…")
        }
        return true
    }

    private fun pollPeripheralRename() {
        val future = peripheralRenameFuture ?: return
        if (!future.isDone) return
        peripheralRenameFuture = null
        val entry = peripheralRenameEntry
        val view = peripheralPicker ?: return
        when (val reply = runCatching { future.join() }.getOrNull()) {
            is IdeTargetReply.NamedPeripherals -> {
                val index = reply.entries.indexOfFirst { it.reference == entry?.reference }.takeIf { it >= 0 }
                peripheralPicker =
                    view.copy(entries = reply.entries, selectedIndex = index, loading = false, lookupIndex = 0, message = "Device renamed")
                if (prompt.state?.kind is IdePromptKind.RenamePeripheral) prompt.cancel()
                peripheralRenameEntry = null
            }

            else -> {
                val message = (reply as? IdeTargetReply.Failed)?.failure?.detail ?: "Device rename failed"
                peripheralPicker = view.copy(loading = false, message = message)
                if (prompt.state?.kind is IdePromptKind.RenamePeripheral) prompt.error(message)
            }
        }
    }

    private fun restoreParent() {
        returningToParent = true
        closeSession()
        host.restoreParent()
    }

    private fun closeSession() {
        closePeripherals()
        if (sessionClosed) return
        sessionClosed = true
        projectSearch.close()
        peripheralObserver.close()
        host.closeSession()
    }

    private fun explorerRows(workspace: IdeWorkspaceView?): List<IdeExplorerRow> {
        val generation = controller.viewState().generation
        if (explorerGeneration != generation || explorerProject != workspace?.project?.directoryName) {
            explorerGeneration = generation
            explorerProject = workspace?.project?.directoryName
            input.cancelExplorerDrag()
            treeSelection.reset()
            explorerMenu = null
            collapsed.clear()
            projectExpanded = true
            revealedFile = null
        }
        if (workspace == null || workspace.git.visible) return emptyList()
        if (revealedFile != workspace.activeFile) {
            revealedFile = workspace.activeFile
            workspace.activeFile?.let { file ->
                projectExpanded = true
                collapsed.removeAll { file.value.startsWith(it.value + "/") }
            }
        }
        val rows = workspace.explorerRows(collapsed, projectExpanded)
        val selected = selectedTreePath
        treeSelection.synchronize(rows, workspace.tree)
        if (selected != selectedTreePath) explorerMenu = null
        return rows
    }

    private fun navigateProject(
        key: Int,
        extend: Boolean = false,
    ) {
        val snapshot = presentation()
        val bounds = snapshot.geometry.tree ?: return
        val rows = snapshot.pointer.explorer.takeWhile { it is IdeExplorerRow.ProjectEntry || it is IdeExplorerRow.ProjectRoot }
        if (rows.isEmpty()) return
        val index = rows.indexOfFirst { it is IdeExplorerRow.ProjectEntry && it.entry.path == selectedTreePath }.coerceAtLeast(0)
        val current = rows[index] as? IdeExplorerRow.ProjectEntry
        val path = current?.entry?.path
        var next = index
        when (key) {
            IdeKeyCode.UP -> {
                next--
            }

            IdeKeyCode.DOWN -> {
                next++
            }

            IdeKeyCode.LEFT -> {
                if (path == null) {
                    projectExpanded = false
                } else if (current.expanded == true) {
                    collapsed.add(path)
                } else {
                    val parent = path.value.substringBeforeLast('/', "")
                    next = rows.indexOfFirst { it is IdeExplorerRow.ProjectEntry && it.entry.path.value == parent }
                }
            }

            IdeKeyCode.RIGHT, IdeKeyCode.ENTER -> {
                if (path == null) {
                    if (key == IdeKeyCode.ENTER) projectExpanded = !projectExpanded else projectExpanded = true
                } else if (current.expanded == false) {
                    collapsed.remove(path)
                } else if (current.expanded == true) {
                    if (key == IdeKeyCode.ENTER) {
                        collapsed.add(path)
                    } else {
                        val child = rows.getOrNull(index + 1) as? IdeExplorerRow.ProjectEntry
                        if (child
                                ?.entry
                                ?.path
                                ?.value
                                ?.startsWith(path.value + "/") == true
                        ) {
                            next++
                        }
                    }
                } else if (key == IdeKeyCode.ENTER) {
                    controller.dispatch(IdeCommand.OpenFile(path))
                    focusArea = IdeFocusArea.Editor
                }
            }
        }
        next = next.coerceIn(rows.indices)
        val nextPath = (rows[next] as? IdeExplorerRow.ProjectEntry)?.entry?.path
        if (extend && nextPath != null) {
            treeSelection.extend(nextPath, rows, range = true, additive = false)
        } else {
            treeSelection.select(nextPath)
        }
        input.revealTreeRow(next, bounds.height)
    }

    private fun executeExplorerAction(action: IdeHitAction) {
        val workspace = (controller.viewState().page as? IdePageState.Workspace)?.value ?: return
        if (workspace.git.visible || workspace.project.directoryName != explorerProject || geometry().tree == null ||
            explorerGeneration != controller.viewState().generation
        ) {
            return
        }
        if (treeSelection.paths.size > 1 && action !in setOf(IdeHitAction.CopyEntries, IdeHitAction.CutEntries, IdeHitAction.Delete)) return
        val path = selectedTreePath
        val entry = path?.let { key -> workspace.tree.flatten().firstOrNull { it.path == key } ?: return }
        val directory = entry?.kind is ProjectFileKind.Directory
        val parent = if (directory) path.value else path?.value?.substringBeforeLast('/', "").orEmpty()
        val prefix = if (parent.isEmpty()) "" else "$parent/"
        when (action) {
            IdeHitAction.CopyEntries, IdeHitAction.CutEntries -> {
                treeSelection.stage(workspace.tree, move = action == IdeHitAction.CutEntries)
            }

            IdeHitAction.PasteEntries -> {
                val destination = parent.takeIf { it.isNotEmpty() }?.let(ProjectPath::file)
                val command = treeSelection.paste(destination) ?: return
                projectExpanded = true
                if (destination != null) collapsed.remove(destination)
                controller.dispatch(command)
            }

            IdeHitAction.CreateText, IdeHitAction.CreateDirectory -> {
                projectExpanded = true
                if (directory) collapsed.remove(path)
                val kind = if (action == IdeHitAction.CreateText) IdePromptKind.CreateText else IdePromptKind.CreateDirectory
                prompt.open(kind, prefix)
            }

            IdeHitAction.Rename, IdeHitAction.MoveEntry -> {
                if (path == null) return
                val move = action == IdeHitAction.MoveEntry
                prompt.open(IdePromptKind.Rename(path, move, directory), if (move) path.value else path.value.substringAfterLast('/'))
            }

            IdeHitAction.Delete -> {
                if (path != null) controller.dispatch(IdeCommand.RequestDelete(treeSelection.paths.toSet()))
            }

            IdeHitAction.RefreshComputer -> {
                controller.dispatch(IdeCommand.RefreshComputerTree)
            }

            else -> {
                return
            }
        }
    }

    private fun IdeRect.contains(
        x: Double,
        y: Double,
    ): Boolean = x >= left && x < right && y >= top && y < bottom

    private companion object {
    }
}

private fun IdeTargetTerminalState.presentationStatus(): IdeTerminalStatus =
    when (this) {
        IdeTargetTerminalState.Closed -> IdeTerminalStatus.Closed
        is IdeTargetTerminalState.Opening -> IdeTerminalStatus.Opening
        is IdeTargetTerminalState.Active -> IdeTerminalStatus.Active
        is IdeTargetTerminalState.Resyncing -> IdeTerminalStatus.Resyncing
        is IdeTargetTerminalState.Failed -> IdeTerminalStatus.Failed(detail, retryable)
    }
