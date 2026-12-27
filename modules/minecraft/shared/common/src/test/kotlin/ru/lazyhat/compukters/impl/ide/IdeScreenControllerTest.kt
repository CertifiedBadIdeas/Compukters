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

import ru.lazyhat.compukters.ide.client.analysis.IdeVisibleLatencyTrace
import ru.lazyhat.compukters.ide.client.controller.IdeClientController
import ru.lazyhat.compukters.ide.client.controller.IdeControllerClock
import ru.lazyhat.compukters.ide.client.state.BoundedIdeEventQueue
import ru.lazyhat.compukters.ide.client.state.IdeCommand
import ru.lazyhat.compukters.ide.client.state.IdeEditorInput
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.client.state.IdePageState
import ru.lazyhat.compukters.ide.client.target.IdeAttachResult
import ru.lazyhat.compukters.ide.client.target.IdeAttachedTarget
import ru.lazyhat.compukters.ide.client.target.IdeDeployResult
import ru.lazyhat.compukters.ide.client.target.IdeDeploymentPath
import ru.lazyhat.compukters.ide.client.target.IdeExecutableRevision
import ru.lazyhat.compukters.ide.client.target.IdeHeartbeatResult
import ru.lazyhat.compukters.ide.client.target.IdeRevisionResult
import ru.lazyhat.compukters.ide.client.target.IdeSubmissionResult
import ru.lazyhat.compukters.ide.client.target.IdeTargetArtifact
import ru.lazyhat.compukters.ide.client.target.IdeTargetCapabilities
import ru.lazyhat.compukters.ide.client.target.IdeTargetClaim
import ru.lazyhat.compukters.ide.client.target.IdeTargetCoordinator
import ru.lazyhat.compukters.ide.client.target.IdeTargetId
import ru.lazyhat.compukters.ide.client.target.IdeTargetPort
import ru.lazyhat.compukters.ide.client.target.IdeTargetProfileId
import ru.lazyhat.compukters.ide.client.target.IdeVerificationTicket
import ru.lazyhat.compukters.ide.client.target.IdeVerifyResult
import ru.lazyhat.compukters.ide.client.workspace.DefaultIdeWorkspace
import ru.lazyhat.compukters.ide.project.fs.ProjectPath
import ru.lazyhat.compukters.impl.ide.target.IdeNamedPeripheral
import ru.lazyhat.compukters.impl.ide.target.IdePeripheralReference
import ru.lazyhat.compukters.impl.ide.target.IdeTargetReference
import ru.lazyhat.compukters.impl.ide.target.IdeTargetReply
import ru.lazyhat.compukters.impl.ide.target.IdeTargetTerminalClient
import ru.lazyhat.compukters.impl.ui.CompuktersUiViewport
import java.util.concurrent.CompletableFuture
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IdeScreenControllerTest {
    @Test
    fun `dragging a selection moves it to a folder or root without opening the pressed file`() {
        Fixture().use { f ->
            f.openMain()
            val ui = f.ui
            val folder = ProjectPath.file("out")
            f.controller.dispatch(IdeCommand.CreateDirectory(folder))
            f.awaitTree(folder)
            val other = ProjectPath.file("src/other.kt")
            f.controller.dispatch(IdeCommand.CreateText(other))
            f.awaitTree(other)
            for (name in listOf("main.kt", "other.kt")) {
                val pointer = f.treePointer(name, IdeModifier.CONTROL)
                assertTrue(ui.mouseClicked(pointer, false))
                ui.mouseReleased(pointer)
            }
            val source = f.treePointer("other.kt")
            val destination = f.treePointer("▾ out")
            assertTrue(ui.mouseClicked(source, false))
            assertTrue(ui.mouseDragged(destination))
            val model = ui.frame(0, 0).model
            assertTrue(model.text.any { it.kind == IdeTextKind.DragGhost && it.value == "2 entries" })
            assertTrue(model.fills.any { it.kind == IdeFillKind.DropTarget })
            assertTrue(ui.mouseReleased(destination))
            f.awaitTree(ProjectPath.file("out/other.kt"))
            f.awaitTree(ProjectPath.file("out/main.kt"))
            f.awaitFile(ProjectPath.file("out/main.kt"))
            val root = f.treePointer("▾ Project · demo")
            assertTrue(ui.mouseClicked(f.treePointer("other.kt"), false))
            assertTrue(ui.mouseDragged(root))
            assertTrue(ui.mouseReleased(root))
            f.awaitTree(ProjectPath.file("other.kt"))
            val view = (f.controller.viewState().page as IdePageState.Workspace).value
            assertEquals(ProjectPath.file("out/main.kt"), view.activeFile)
            assertTrue(view.tree.flatten().none { it.path == other })
        }
    }

    @Test
    fun `cancel and invalid drag targets leave the folder expanded and the project unchanged`() {
        Fixture().use { f ->
            f.openMain()
            val ui = f.ui
            val child = ProjectPath.file("src/nested")
            f.controller.dispatch(IdeCommand.CreateDirectory(child))
            f.awaitTree(child)
            val folder = f.treePointer("▾ src")
            val nested = f.treePointer("▾ nested")
            assertTrue(ui.mouseClicked(folder, false))
            assertTrue(ui.mouseReleased(nested))
            assertEquals(nested, f.treePointer("▾ nested"))
            assertTrue(ui.mouseClicked(folder, false))
            assertTrue(ui.mouseDragged(nested))
            val model = ui.frame(0, 0).model
            assertTrue(model.fills.none { it.kind == IdeFillKind.DropTarget })
            assertTrue(ui.mouseReleased(nested))
            val file = f.treePointer("main.kt")
            assertTrue(ui.mouseClicked(file, false))
            assertTrue(ui.mouseDragged(nested))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            ui.mouseReleased(nested)
            val state = f.controller.viewState()
            assertTrue(state.busy.isEmpty())
            val view = (state.page as IdePageState.Workspace).value
            assertTrue(view.tree.flatten().any { it.path.value == "src/main.kt" })
            assertTrue(view.tree.flatten().none { it.path.value == "src/nested/main.kt" })
        }
    }

    @Test
    fun `delete range previews every path with wheel and keyboard before a single confirmation`() {
        Fixture().use { f ->
            f.openMain()
            val ui = f.ui
            for (index in 1..8) {
                val path = ProjectPath.file("src/file$index.kt")
                f.controller.dispatch(IdeCommand.CreateText(path))
                f.awaitTree(path)
            }
            for ((file, modifier) in listOf("file1.kt" to IdeModifier.CONTROL, "file8.kt" to IdeModifier.SHIFT)) {
                val pointer = f.treePointer(file, modifier)
                assertTrue(ui.mouseClicked(pointer, false))
                ui.mouseReleased(pointer)
            }
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.DELETE)))
            f.awaitConfirmation()

            fun labels(): List<String> {
                val model = ui.frame(0, 0).model
                return model.text.filter { it.kind == IdeTextKind.Dialog }.map { it.value }
            }
            assertTrue("src/file1.kt" in labels())
            assertFalse("src/file8.kt" in labels())
            assertTrue(ui.mouseScrolled(100.0, 100.0, 0.0, -1.0))
            assertTrue("src/file7.kt" in labels())
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.PAGE_DOWN)))
            assertTrue("src/file8.kt" in labels())
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            val pointer = f.treePointer("file4.kt").copy(mouseButton = 1)
            assertTrue(ui.mouseClicked(pointer, false))
            f.click(IdeHitAction.Delete)
            f.awaitConfirmation()
            assertTrue("src/file1.kt" in labels())
            f.click(IdeHitAction.Confirm)
            f.awaitRemoval(ProjectPath.file("src/file8.kt"))
            val view = (f.controller.viewState().page as IdePageState.Workspace).value
            assertTrue(view.tree.flatten().none { it.path.value.startsWith("src/file") })
            assertEquals(ProjectPath.file("src/main.kt"), view.activeFile)
        }
    }

    @Test
    fun `tree shortcuts and menu copy a group and move only on paste without touching text clipboard`() {
        Fixture().use { fixture ->
            fixture.openMain()
            val ui = fixture.ui
            val viewport = fixture.host.viewport()
            fixture.host.clipboard = "editor text"

            fun click(
                label: String,
                button: Int = 0,
                modifiers: Int = 0,
            ) {
                val model = ui.frame(0, 0).model
                val row = model.text.first { it.kind == IdeTextKind.TreeRow && it.value.trim() == label }
                val x = viewport.toMinecraftX(row.x + 2.0)
                val y = viewport.toMinecraftY(row.y + 2.0)
                assertTrue(ui.mouseClicked(IdePointerInput(x, y, button, modifiers), false))
            }

            click("main.kt", button = 1)
            fixture.click(IdeHitAction.CopyEntries)
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.V, IdeModifier.CONTROL, paste = true)))
            fixture.awaitTree(ProjectPath.file("src/main_copy.kt"))
            click("main_copy.kt", modifiers = IdeModifier.CONTROL)
            click("main.kt", button = 1)
            val menu = ui.frame(0, 0).model
            val group = menu.hitTargets.filter { it.enabled }
            assertTrue(group.any { it.action == IdeHitAction.CopyEntries })
            assertTrue(group.any { it.action == IdeHitAction.Delete })
            assertTrue(group.none { it.action == IdeHitAction.Rename })
            fixture.click(IdeHitAction.CopyEntries)
            click("▾ Project · demo", button = 1)
            fixture.click(IdeHitAction.PasteEntries)
            fixture.awaitTree(ProjectPath.file("main_copy.kt"))
            fixture.awaitTree(ProjectPath.file("main.kt"))
            val folder = ProjectPath.file("out")
            fixture.controller.dispatch(IdeCommand.CreateDirectory(folder))
            fixture.awaitTree(folder)
            click("main_copy.kt", button = 1)
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.X, IdeModifier.CONTROL)))

            fun workspace() = (fixture.controller.viewState().page as IdePageState.Workspace).value
            assertTrue(workspace().tree.flatten().any { it.path.value == "main_copy.kt" })
            click("▾ out", button = 1)
            fixture.click(IdeHitAction.PasteEntries)
            fixture.awaitTree(ProjectPath.file("out/main_copy.kt"))
            assertTrue(workspace().tree.flatten().none { it.path.value == "main_copy.kt" })
            assertTrue(workspace().tree.flatten().any { it.path.value == "src/main_copy.kt" })
            assertEquals("editor text", fixture.host.clipboard)
        }
    }

    @Test
    fun `project tree folds and context actions follow the clicked row instead of the editor`() {
        Fixture().use { fixture ->
            fixture.openMain()
            val ui = fixture.ui
            val viewport = fixture.host.viewport()

            fun rows() =
                ui
                    .frame(0, 0)
                    .model.text
                    .filter { it.kind == IdeTextKind.TreeRow }

            fun clickRow(
                name: String,
                button: Int,
            ) {
                val row = rows().single { it.value.endsWith(name) }
                val x = viewport.toMinecraftX(row.x + 2.0)
                val y = viewport.toMinecraftY(row.y + 2.0)
                val pointer = IdePointerInput(x, y, button, 0)
                assertTrue(ui.mouseClicked(pointer, false))
                ui.mouseReleased(pointer)
            }

            assertTrue(rows().any { it.value.endsWith("main.kt") })
            clickRow("src", 0)
            assertFalse(rows().any { it.value.endsWith("main.kt") })
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.RIGHT)))
            assertTrue(rows().any { it.value.endsWith("main.kt") })
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.LEFT)))
            clickRow("src", 1)
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.ExplorerMenu },
            )
            fixture.click(IdeHitAction.CreateText)
            assertTrue(ui.charTyped(IdeCharacterInput("draft.kt")))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER)))
            val draft =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/draft.kt")
            fixture.awaitTree(draft)
            clickRow("draft.kt", 1)
            fixture.click(IdeHitAction.Rename)
            assertTrue(ui.charTyped(IdeCharacterInput("renamed")))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER)))
            fixture.awaitTree(
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/renamed.kt"),
            )
            clickRow("renamed.kt", 1)
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.F2)))
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.hitTargets
                    .any { it.action == IdeHitAction.Confirm },
            )
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.DELETE)))
            fixture.awaitConfirmation()
            val dialog = fixture.controller.viewState().dialog
            assertTrue(dialog is ru.lazyhat.compukters.ide.client.state.IdeDialogState.Confirmation)
            assertTrue(dialog.message.contains("src/renamed.kt"))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertTrue(rows().any { it.value.endsWith("renamed.kt") })
        }
    }

    @Test
    fun `project search routes keyboard and filtered clicks to the displayed project`() {
        Fixture(projects = listOf("alpha", "quarry", "quartz")).use { fixture ->
            val ui = fixture.ui

            fun rows() =
                ui
                    .frame(0, 0)
                    .model.hitTargets
                    .filter { it.action == IdeHitAction.ProjectChoice }

            assertTrue(ui.charTyped(IdeCharacterInput("missing")))
            assertTrue(rows().isEmpty())
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER)))
            assertTrue(fixture.controller.viewState().page is IdePageState.Start)
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertEquals(3, rows().size)
            fixture.host.clipboard = "QUAR"
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.V, paste = true)))
            assertTrue(ui.charTyped(IdeCharacterInput("v")))
            assertEquals(2, rows().size)
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.DOWN)))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER)))
            fixture.awaitProject("quartz")
            fixture.click(IdeHitAction.ProjectSwitcher)
            assertTrue(ui.charTyped(IdeCharacterInput("rry")))
            assertEquals(1, rows().size)
            fixture.click(IdeHitAction.ProjectChoice, 0)
            fixture.awaitProject("quarry")
            fixture.click(IdeHitAction.ProjectSwitcher)
            assertEquals(3, rows().size)
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertTrue(rows().isEmpty())
        }
    }

    @Test
    fun `plain device name copies without lookup metadata or a source file despite duplicates`() {
        val entries =
            listOf(
                IdeNamedPeripheral("device_1", "minecraft:stone", duplicate = true),
                IdeNamedPeripheral("device_1", "minecraft:dirt", duplicate = true),
            )
        Fixture({ CompletableFuture.completedFuture(IdeTargetReply.NamedPeripherals(entries)) }).use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            fixture.awaitFile(main)
            fixture.controller.dispatch(IdeCommand.CloseFileTab(main))
            fixture.attach()
            fixture.click(IdeHitAction.Peripherals)
            fixture.ui.tick()
            fixture.click(IdeHitAction.PeripheralChoice, 1)
            assertTrue(fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.C, IdeModifier.CONTROL)))
            assertEquals("device_1", fixture.host.clipboard)
            fixture.host.clipboard = "reset"
            fixture.click(IdeHitAction.PeripheralCopyName)
            assertEquals("device_1", fixture.host.clipboard)
            val frame = fixture.ui.frame(0, 0)
            assertFalse(
                frame.model.hitTargets
                    .single { it.action == IdeHitAction.PeripheralCopyLookup }
                    .enabled,
            )
            assertTrue((fixture.controller.viewState().page as IdePageState.Workspace).value.editor is IdeEditorView.Empty)
        }
    }

    @Test
    fun `double click inserts selected device constant as one undoable edit`() {
        val entry = IdeNamedPeripheral("display_1", "compukters:display")
        Fixture({ CompletableFuture.completedFuture(IdeTargetReply.NamedPeripherals(listOf(entry))) }).use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            fixture.awaitFile(
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt"),
            )

            fun text() = ((fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text).visibleLines
            val before = text()
            fixture.attach()
            fixture.click(IdeHitAction.Peripherals)
            fixture.ui.tick()
            fixture.click(IdeHitAction.PeripheralChoice, 0)
            assertEquals(before, text())
            fixture.click(IdeHitAction.PeripheralChoice, 0, doubleClick = true)
            assertEquals(1, text().count { it.contains("const val DISPLAY_1 = \"display_1\"") })
            fixture.click(IdeHitAction.PeripheralChoice, 0, doubleClick = true)
            assertEquals(1, text().count { it.contains("const val DISPLAY_1 = \"display_1\"") })
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE))
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.Z, IdeModifier.CONTROL))
            assertEquals(before, text())
        }
    }

    @Test
    fun `Devices copy shortcut follows focus without editing or stealing editor copy`() {
        val entry = IdeNamedPeripheral("screen", "compukters:display")
        Fixture({ CompletableFuture.completedFuture(IdeTargetReply.NamedPeripherals(listOf(entry))) }).use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            fixture.awaitFile(
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt"),
            )

            fun text() = ((fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text).visibleLines
            val before = text()
            fixture.attach()
            fixture.click(IdeHitAction.Peripherals)
            fixture.ui.tick()
            fixture.host.clipboard = "unchanged"
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.C, IdeModifier.CONTROL))
            assertEquals("unchanged", fixture.host.clipboard)
            fixture.click(IdeHitAction.PeripheralChoice, 0)
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.C, IdeModifier.CONTROL))
            assertEquals("screen", fixture.host.clipboard)
            fixture.ui.charTyped(IdeCharacterInput("must not enter editor"))
            assertEquals(before, text())
            val frame = fixture.ui.frame(0, 0)
            fixture.ui.mouseClicked(
                IdePointerInput(
                    frame.viewport.toMinecraftX(frame.geometry.editor.left + 70.0),
                    frame.viewport.toMinecraftY(frame.geometry.editor.top + 10.0),
                    0,
                    0,
                ),
                false,
            )
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.A, IdeModifier.CONTROL))
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.C, IdeModifier.CONTROL))
            assertTrue(fixture.host.clipboard.contains("fun main"))
            assertEquals(before, text())
        }
    }

    @Test
    fun `double click on another row only selects and duplicate devices cannot insert`() {
        val entries =
            listOf(
                IdeNamedPeripheral("duplicate", "minecraft:dirt", duplicate = true),
                IdeNamedPeripheral("second", "minecraft:stone"),
            )
        Fixture({ CompletableFuture.completedFuture(IdeTargetReply.NamedPeripherals(entries)) }).use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            fixture.awaitFile(
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt"),
            )

            fun text() = ((fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text).visibleLines
            val before = text()
            fixture.attach()
            fixture.click(IdeHitAction.Peripherals)
            fixture.ui.tick()
            fixture.click(IdeHitAction.PeripheralChoice, 0)
            fixture.click(IdeHitAction.PeripheralChoice, 1, doubleClick = true)
            assertEquals(before, text())
            fixture.click(IdeHitAction.PeripheralChoice, 0)
            fixture.click(IdeHitAction.PeripheralChoice, 0, doubleClick = true)
            assertEquals(before, text())
        }
    }

    @Test
    fun `double click does not insert without an active Kotlin file`() {
        val entry = IdeNamedPeripheral("screen", "compukters:display")
        Fixture({ CompletableFuture.completedFuture(IdeTargetReply.NamedPeripherals(listOf(entry))) }).use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            fixture.awaitFile(main)
            fixture.controller.dispatch(IdeCommand.CloseFileTab(main))
            fixture.attach()
            fixture.click(IdeHitAction.Peripherals)
            fixture.ui.tick()
            fixture.click(IdeHitAction.PeripheralChoice, 0)
            fixture.click(IdeHitAction.PeripheralChoice, 0, doubleClick = true)
            assertTrue((fixture.controller.viewState().page as IdePageState.Workspace).value.editor is IdeEditorView.Empty)
        }
    }

    @Test
    fun `device selection and copy leave source unchanged while rename updates exact selected instance`() {
        val reference = IdePeripheralReference(java.util.UUID.randomUUID(), "compukters-display", "text")
        val entry =
            IdeNamedPeripheral(
                "display_1",
                "compukters:display",
                reference = reference,
                lookupTypes = listOf("compukter.display.TextDisplay", "compukter.display.GraphicalDisplay"),
            )
        val rename = CompletableFuture<IdeTargetReply>()
        var renamed: Triple<IdePeripheralReference, String, String>? = null
        Fixture(
            { CompletableFuture.completedFuture(IdeTargetReply.NamedPeripherals(listOf(entry))) },
            { _, device, old, name ->
                renamed = Triple(device, old, name)
                rename
            },
        ).use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val path =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            fixture.controller.dispatch(IdeCommand.OpenFile(path))
            fixture.awaitFile(path)

            fun text() = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            val before = text().visibleLines
            fixture.attach()
            fixture.click(IdeHitAction.Peripherals)
            fixture.ui.tick()
            fixture.click(IdeHitAction.PeripheralChoice, 0)
            assertEquals(before, text().visibleLines)
            fixture.click(IdeHitAction.PeripheralCopyName)
            assertEquals("display_1", fixture.host.clipboard)
            assertEquals(before, text().visibleLines)
            fixture.click(IdeHitAction.PeripheralLookupType)
            fixture.click(IdeHitAction.PeripheralCopyLookup)
            assertEquals("compukter.display.GraphicalDisplay.named(\"display_1\")", fixture.host.clipboard)
            assertEquals(before, text().visibleLines)
            fixture.click(IdeHitAction.PeripheralRename)
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.A, IdeModifier.CONTROL))
            fixture.ui.charTyped(IdeCharacterInput("Screen"))
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER))
            assertEquals(Triple(reference, "display_1", "screen"), renamed)
            rename.complete(IdeTargetReply.NamedPeripherals(listOf(entry.copy(name = "screen"))))
            fixture.ui.tick()
            fixture.click(IdeHitAction.PeripheralCopyName)
            assertEquals("screen", fixture.host.clipboard)
            fixture.click(IdeHitAction.PeripheralCopyLookup)
            assertEquals("compukter.display.TextDisplay.named(\"screen\")", fixture.host.clipboard)
            assertEquals(before, text().visibleLines)
            fixture.click(IdeHitAction.PeripheralInsert)
            assertTrue(text().visibleLines.any { it.contains("const val SCREEN = \"screen\"") })
        }
    }

    @Test
    fun `device rename shows server rejection and discards replies after attachment changes`() {
        val reference = IdePeripheralReference(java.util.UUID.randomUUID(), "compukters-redstone", "port")
        val entry = IdeNamedPeripheral("input", "compukters:redstone_port", reference = reference)
        val rename = CompletableFuture<IdeTargetReply>()
        Fixture(
            { CompletableFuture.completedFuture(IdeTargetReply.NamedPeripherals(listOf(entry))) },
            { _, _, _, _ -> rename },
        ).use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            fixture.attach()
            fixture.click(IdeHitAction.Peripherals)
            fixture.ui.tick()
            fixture.click(IdeHitAction.PeripheralChoice, 0)
            fixture.click(IdeHitAction.PeripheralRename)
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER))
            val failure =
                ru.lazyhat.compukters.ide.client.target.IdeTargetFailure(
                    ru.lazyhat.compukters.ide.client.target.IdeTargetFailureKind.Other,
                    "Name already used",
                )
            rename.complete(IdeTargetReply.Failed(failure, false))
            fixture.ui.tick()
            assertTrue(
                fixture.ui
                    .frame(0, 0)
                    .model.text
                    .any { it.value.contains("Name already used") },
            )
            fixture.controller.detachTarget()
            fixture.ui.tick()
            val model = fixture.ui.frame(0, 0).model
            assertFalse(model.panels.any { it.kind == IdePanelKind.Dialog })
            assertTrue(model.text.any { it.value == "Attach to a computer" })
        }
    }

    @Test
    fun `pending device rename is cancelled when attachment retires and cannot replace the new window`() {
        val reference = IdePeripheralReference(java.util.UUID.randomUUID(), "provider", "kind")
        val entry = IdeNamedPeripheral("device_1", "minecraft:stone", reference = reference)
        val rename = CompletableFuture<IdeTargetReply>()
        Fixture(
            { CompletableFuture.completedFuture(IdeTargetReply.NamedPeripherals(listOf(entry))) },
            { _, _, _, _ -> rename },
        ).use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            fixture.attach()
            fixture.click(IdeHitAction.Peripherals)
            fixture.ui.tick()
            fixture.click(IdeHitAction.PeripheralChoice, 0)
            fixture.click(IdeHitAction.PeripheralRename)
            fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER))
            fixture.controller.detachTarget()
            fixture.ui.tick()
            assertTrue(rename.isCancelled)
            assertFalse(rename.complete(IdeTargetReply.NamedPeripherals(listOf(entry.copy(name = "late")))))
            val model = fixture.ui.frame(0, 0).model
            assertFalse(model.panels.any { it.kind == IdePanelKind.Dialog })
            assertTrue(model.text.any { it.value == "Attach to a computer" })
        }
    }

    @Test
    fun `mode buttons preserve the editor and separate device controls from the source`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            fixture.awaitFile(
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt"),
            )

            fun editor() = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text

            fun frame() = fixture.ui.frame(0, 0)
            val before = editor()
            fixture.click(IdeHitAction.Peripherals)
            val devices = frame()
            val dock = checkNotNull(devices.geometry.devices)
            assertTrue(dock.left > devices.geometry.editor.right)
            assertEquals(
                dock,
                devices.model.panels
                    .single { it.kind == IdePanelKind.PeripheralSelection }
                    .bounds,
            )
            assertTrue(
                devices.model.hitTargets
                    .single { it.action == IdeHitAction.Peripherals }
                    .selected,
            )
            fixture.click(IdeHitAction.FocusMode)
            val focus = frame()
            assertFalse(focus.geometry.treeVisible)
            assertFalse(focus.geometry.diagnosticsExpanded)
            assertEquals(focus.geometry.content.left, focus.geometry.editor.left)
            assertTrue(focus.model.panels.none { it.kind == IdePanelKind.PeripheralSelection })
            assertTrue(
                focus.model.hitTargets
                    .single { it.action == IdeHitAction.FocusMode }
                    .selected,
            )
            fixture.click(IdeHitAction.CodeMode)
            assertTrue(frame().geometry.treeVisible)
            assertEquals(before.caretUtf16, editor().caretUtf16)
            assertEquals(before.source, editor().source)
            assertEquals(before.contentRevision, editor().contentRevision)
        }
    }

    @Test
    fun `devices opens an independent workspace panel and escape closes it`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val ui = fixture.ui
            val control =
                ui
                    .frame(0, 0)
                    .model.hitTargets
                    .single { it.action == IdeHitAction.Peripherals }
            val viewport = fixture.host.viewport()
            ui.mouseClicked(
                IdePointerInput(viewport.toMinecraftX(control.bounds.left + 2.0), viewport.toMinecraftY(control.bounds.top + 2.0), 0, 0),
                false,
            )
            val model = ui.frame(0, 0).model
            assertTrue(model.panels.any { it.kind == IdePanelKind.PeripheralSelection })
            assertTrue(model.text.any { it.value == "Attach to a computer" })
            assertFalse(model.panels.any { it.kind == IdePanelKind.Dialog })
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertFalse(
                ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.PeripheralSelection },
            )
        }
    }

    @Test
    fun `search follows the visible code width when switching between devices and focus`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val path =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/wide.kt")
            fixture.createFile(path, "a".repeat(110) + " Servo")
            fixture.controller.dispatch(IdeCommand.OpenFile(path))
            fixture.awaitFile(path)

            fun editor() = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text

            fun columns() = IdeSourceGeometry(editor(), fixture.ui.frame(0, 0).geometry).visibleColumns
            fixture.click(IdeHitAction.FocusMode)
            assertTrue(columns() >= 116)
            fixture.controller.dispatch(IdeCommand.OpenFind)
            fixture.controller.dispatch(IdeCommand.EditFind(IdeEditorInput.Type("Servo")))
            assertEquals(0, editor().firstVisibleColumn)
            fixture.click(IdeHitAction.Peripherals)
            val narrow = columns()
            assertTrue(narrow < 116)
            assertEquals(116 - narrow, editor().firstVisibleColumn)
            fixture.click(IdeHitAction.FocusMode)
            assertTrue(columns() >= 116)
            assertEquals(0, editor().firstVisibleColumn)
            assertEquals(116, editor().caretUtf16)
        }
    }

    @Test
    fun `selection reaches the line end and dragging beyond it cannot click controls`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val path =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/selection.kt")
            val line = "val value = missing"
            fixture.createFile(path, line)
            fixture.controller.dispatch(IdeCommand.OpenFile(path))
            fixture.awaitFile(path)

            fun editor() = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            val viewport = fixture.host.viewport()

            fun pointer(
                x: Int,
                y: Int,
            ) = IdePointerInput(viewport.toMinecraftX(x + 1.0), viewport.toMinecraftY(y + 1.0), 0, 0)
            val ui = fixture.ui
            val frame = ui.frame(0, 0)
            val geometry = frame.geometry
            val left = IdeSourceGeometry(editor(), geometry).codeLeft
            val top = geometry.editor.top
            assertTrue(ui.mouseClicked(pointer(left, top), false))
            assertTrue(ui.mouseDragged(pointer(geometry.editor.right - 20, top)))
            val button =
                frame.model.hitTargets
                    .single { it.action == IdeHitAction.FocusMode }
                    .bounds
            val outside = pointer(button.left, button.top)
            ui.mouseDragged(outside)
            ui.mouseReleased(outside)
            val after = ui.frame(0, 0)
            assertFalse(
                after.model.hitTargets
                    .single { it.action == IdeHitAction.FocusMode }
                    .selected,
            )
            assertEquals(0, editor().selectionStartUtf16)
            assertEquals(line.length, editor().selectionEndUtf16)
            assertEquals(0, editor().firstVisibleLine)
        }
    }

    @Test
    fun `typing bursts in a large file keep the caret visible across scale changes`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val path =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/large.kt")
            fixture.createFile(path, "// source line\n".repeat(4096))
            fixture.controller.dispatch(IdeCommand.OpenFile(path))
            fixture.awaitFile(path)
            var typed = 0
            for (scale in listOf(IdeUiScale.TWO, IdeUiScale.THREE, IdeUiScale.TWO)) {
                fixture.host.scale = scale
                fixture.ui.frame(0, 0)
                repeat(48) {
                    assertTrue(fixture.ui.charTyped(IdeCharacterInput("x")))
                    typed++
                }
                val frame = fixture.ui.frame(0, 0)
                val editor = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
                val source = IdeSourceGeometry(editor, frame.geometry)
                assertTrue(frame.viewport.supported)
                assertEquals(typed, editor.caretUtf16)
                val caret = frame.model.fills.single { it.kind == IdeFillKind.Caret }
                assertTrue(source.codeBounds.contains(caret.bounds))
                assertTrue(editor.visibleLines.first().startsWith("x".repeat(typed)))
                assertTrue(editor.visibleLines.size < editor.totalLines)
            }
        }
    }

    @Test
    fun `scaled editor scrollbar dragging changes viewport without moving caret or selection`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val path =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/scroll.kt")
            fixture.createFile(path, (0 until 180).joinToString("\n") { "// " + "x".repeat(240) })
            fixture.controller.dispatch(IdeCommand.OpenFile(path))
            fixture.awaitFile(path)

            fun editor() = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            val before = editor()
            val viewport = fixture.host.viewport()
            for (target in listOf(IdeScrollTarget.EditorLines, IdeScrollTarget.EditorColumns)) {
                val bar =
                    fixture.ui
                        .frame(0, 0)
                        .model.scrollbars
                        .single { it.target == target }
                val x = (bar.thumb.left + bar.thumb.right) / 2.0
                val y = (bar.thumb.top + bar.thumb.bottom) / 2.0
                assertTrue(fixture.ui.mouseClicked(IdePointerInput(viewport.toMinecraftX(x), viewport.toMinecraftY(y), 0, 0), false))
                assertTrue(
                    fixture.ui.mouseDragged(
                        IdePointerInput(
                            viewport.toMinecraftX(bar.track.right + 50.0),
                            viewport.toMinecraftY(bar.track.bottom + 50.0),
                            0,
                            0,
                        ),
                    ),
                )
                assertTrue(fixture.ui.mouseReleased(IdePointerInput(0.0, 0.0, 0, 0)))
                assertEquals(before.caretUtf16, editor().caretUtf16)
                assertEquals(before.selectionStartUtf16, editor().selectionStartUtf16)
                assertEquals(before.contentRevision, editor().contentRevision)
            }
            assertTrue(editor().firstVisibleLine > 0)
            assertTrue(editor().firstVisibleColumn > 0)
            assertTrue(editor().maximumVisualWidth >= 240)
        }
    }

    @Test
    fun `scaled project action opens a modal prompt and escape returns to the page`() {
        Fixture().use { fixture ->
            val create =
                fixture.ui
                    .frame(0, 0)
                    .model.hitTargets
                    .single { it.action == IdeHitAction.CreateProject }
            val viewport = fixture.host.viewport()
            assertTrue(
                fixture.ui.mouseClicked(
                    IdePointerInput(
                        viewport.toMinecraftX(create.bounds.left + 2.0),
                        viewport.toMinecraftY(create.bounds.top + 2.0),
                        0,
                        0,
                    ),
                    false,
                ),
            )
            assertTrue(
                fixture.ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.Dialog },
            )
            assertTrue(fixture.ui.charTyped(IdeCharacterInput("demo")))
            fixture.ui.mouseClicked(IdePointerInput(0.0, 0.0, 0, 0), false)
            assertTrue(
                fixture.ui
                    .frame(0, 0)
                    .model.text
                    .any { it.kind == IdeTextKind.Dialog && it.value.contains("demo") },
            )
            assertTrue(fixture.ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertFalse(
                fixture.ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.Dialog },
            )
            assertTrue(fixture.host.focusCleared > 0)
        }
    }

    @Test
    fun `modal field routes scaled dragging clipboard and undo without changing the page`() {
        Fixture().use { fixture ->
            val ui = fixture.ui
            val viewport = fixture.host.viewport()
            val create =
                ui
                    .frame(0, 0)
                    .model.hitTargets
                    .single { it.action == IdeHitAction.CreateProject }

            fun pointer(
                x: Double,
                y: Double,
            ) = IdePointerInput(viewport.toMinecraftX(x), viewport.toMinecraftY(y), 0, 0)
            ui.mouseClicked(pointer(create.bounds.left + 2.0, create.bounds.top + 2.0), false)
            ui.charTyped(IdeCharacterInput("abcdef"))
            val frame = ui.frame(0, 0)
            val bounds = IdePromptGeometry.compute(frame.geometry.panel).field
            val x = bounds.left + 5.0
            val y = bounds.top + 10.0
            val cell = IdeCodeFontProfile.DEFAULT.cellWidth
            ui.mouseClicked(pointer(x + cell, y), false)
            ui.mouseDragged(pointer(x + 4 * cell, y))
            ui.mouseReleased(pointer(x + 4 * cell, y))
            ui.keyPressed(IdeKeyInput(IdeKeyCode.C, IdeModifier.CONTROL))
            assertEquals("bcd", fixture.host.clipboard)
            ui.charTyped(IdeCharacterInput("X"))

            fun value() =
                ui
                    .frame(0, 0)
                    .model.text
                    .single {
                        it.kind == IdeTextKind.Dialog &&
                            it.clip == IdeRect(bounds.left + 1, bounds.top + 1, bounds.right - 1, bounds.bottom - 1)
                    }.value
            assertEquals("aXef", value())
            ui.keyPressed(IdeKeyInput(IdeKeyCode.Z, IdeModifier.CONTROL))
            assertEquals("abcdef", value())
            ui.keyPressed(IdeKeyInput(IdeKeyCode.A, IdeModifier.CONTROL))
            fixture.host.clipboard = "replacement"
            ui.keyPressed(IdeKeyInput(IdeKeyCode.V, IdeModifier.CONTROL, paste = true))
            assertEquals("replacement", value())
            assertTrue(fixture.controller.viewState().page is IdePageState.Start)
            ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE))
            assertFalse(
                ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.Dialog },
            )
        }
    }

    @Test
    fun `completed close ignores later screen ticks and releases the session only once`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CloseRequested)
            fixture.ui.tick()
            fixture.ui.tick()
            fixture.ui.removed()
            fixture.ui.mouseMoved(120.0, 100.0)
            fixture.ui.tick()
            assertEquals(1, fixture.host.restored)
            assertEquals(1, fixture.host.closed)
            assertEquals(0, fixture.host.abandoned)
        }
    }

    @Test
    fun `application shutdown ignores later screen ticks and removal`() {
        Fixture().use { fixture ->
            fixture.controller.close()
            repeat(3) { fixture.ui.tick() }
            fixture.ui.removed()
            fixture.ui.mouseMoved(120.0, 100.0)
            assertEquals(0, fixture.host.restored)
            assertEquals(1, fixture.host.closed)
            assertEquals(1, fixture.host.abandoned)
        }
    }

    @Test
    fun `removed screen ignores later ticks without restoring its parent`() {
        Fixture().use { fixture ->
            fixture.ui.removed()
            fixture.ui.mouseMoved(120.0, 100.0)
            repeat(3) { fixture.ui.tick() }
            assertEquals(0, fixture.host.restored)
            assertEquals(1, fixture.host.closed)
            assertEquals(1, fixture.host.abandoned)
        }
    }

    @Test
    fun `resizing reveals the active tab while explicit bar scrolling stays available`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            val other =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/longFileNameForScrolling.kt")
            val middle =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/anotherLongFileName.kt")
            fixture.controller.dispatch(IdeCommand.OpenFile(main))
            fixture.awaitFile(main)
            fixture.createFile(middle)
            fixture.controller.dispatch(IdeCommand.OpenFile(middle))
            fixture.awaitFile(middle)
            fixture.createFile(other)
            fixture.controller.dispatch(IdeCommand.OpenFile(other))
            fixture.awaitFile(other)
            fixture.ui.frame(0, 0)
            fixture.host.pixelWidth = 1400
            val tabs =
                fixture.ui
                    .frame(0, 0)
                    .model.hitTargets
                    .filter { it.action == IdeHitAction.FileTab }
            assertTrue(tabs.any { it.filePath == other })
            val bounds =
                fixture.ui
                    .frame(0, 0)
                    .geometry.fileTabs!!
            val viewport = fixture.host.viewport()
            repeat(2) {
                fixture.ui.mouseScrolled(viewport.toMinecraftX(bounds.left + 10.0), viewport.toMinecraftY(bounds.top + 5.0), 0.0, 1.0)
            }
            assertTrue(
                fixture.ui
                    .frame(0, 0)
                    .model.hitTargets
                    .any { it.action == IdeHitAction.FileTab && it.filePath == main },
            )
            fixture.host.pixelWidth = 1280
            assertTrue(
                fixture.ui
                    .frame(0, 0)
                    .model.hitTargets
                    .any { it.action == IdeHitAction.FileTab && it.filePath == other },
            )
        }
    }

    @Test
    fun `escape after copying a resource allows immediate paste at the editor caret`() {
        Fixture().use { fixture ->
            fixture.openMain()
            val ui = fixture.ui
            fixture.click(IdeHitAction.BlockCatalog)
            val frame = ui.frame(0, 0)
            val icon = frame.model.icons.first { it.itemId == "compukters:drone" && it.bounds.width == 20 }
            val x = frame.viewport.toMinecraftX(icon.bounds.left + 2.0)
            val y = frame.viewport.toMinecraftY(icon.bounds.top + 2.0)
            assertTrue(ui.mouseClicked(IdePointerInput(x, y, 1, 0), false))
            assertEquals("compukters:drone", fixture.host.clipboard)
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.V, paste = true)))
            val editor = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            assertTrue(editor.visibleLines.first().startsWith("compukters:drone"))
            assertTrue(ui.charTyped(IdeCharacterInput("v")))
            ui.keyReleased(IdeKeyInput(IdeKeyCode.V))

            fun lines() = ((fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text).visibleLines
            assertEquals(editor.visibleLines, lines())
            ui.keyPressed(IdeKeyInput(IdeKeyCode.V))
            assertTrue(ui.charTyped(IdeCharacterInput("v")))
            assertTrue(lines().first().startsWith("compukters:dronev"))
        }
    }

    @Test
    fun `temporary windows and closing tools leave the editor ready for typing`() {
        Fixture().use { fixture ->
            fixture.openMain()
            val ui = fixture.ui
            for (action in listOf(IdeHitAction.QuickOpen, IdeHitAction.ProjectSwitcher)) {
                fixture.click(action)
                assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)), action.name)
                assertEquals(IdeFocusArea.Editor, ui.focusArea, action.name)
            }
            fixture.click(IdeHitAction.GitToggle)
            assertEquals(IdeFocusArea.Git, ui.focusArea)
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE)))
            assertEquals(IdeFocusArea.Editor, ui.focusArea)
            for (action in listOf(IdeHitAction.ProjectTool, IdeHitAction.GitToggle, IdeHitAction.Peripherals)) {
                fixture.click(action)
                fixture.click(action)
                assertEquals(IdeFocusArea.Editor, ui.focusArea, action.name)
            }
        }
    }

    @Test
    fun `literal completion edits the whole ID and respects escapes and comments`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            fixture.controller.dispatch(IdeCommand.OpenFile(main))
            fixture.awaitFile(main)
            val ui = fixture.ui

            fun editor() = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            ui.charTyped(IdeCharacterInput("val id = \"old\""))
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(10, false)))
            ui.charTyped(IdeCharacterInput("compukters:dr"))
            val before = editor().visibleLines
            val frame = ui.frame(0, 0)
            assertEquals(1, frame.model.resourceRows.size)
            assertTrue(frame.model.icons.any { it.itemId == "compukters:drone" })
            ui.keyPressed(IdeKeyInput(IdeKeyCode.TAB))
            assertTrue(editor().visibleLines.first().startsWith("val id = \"compukters:drone\""))
            ui.keyPressed(IdeKeyInput(IdeKeyCode.Z, IdeModifier.CONTROL))
            assertEquals(before, editor().visibleLines)
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(10, false)))
            ui.keyPressed(IdeKeyInput(IdeKeyCode.SPACE, IdeModifier.CONTROL))
            assertEquals(
                2,
                ui
                    .frame(0, 0)
                    .model.resourceRows.size,
            )
            ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE))
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.resourceRows
                    .isEmpty(),
            )
            fixture.controller.dispatch(IdeCommand.Edit(IdeEditorInput.SetCaret(0, false)))
            ui.charTyped(IdeCharacterInput("// \"minecraft:"))
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.resourceRows
                    .isEmpty(),
            )
        }
    }

    @Test
    fun `block catalog filters by namespace and inserts a quoted ID as one edit`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            fixture.controller.dispatch(IdeCommand.OpenFile(main))
            fixture.awaitFile(main)
            val ui = fixture.ui

            fun editor() = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            val before = editor().visibleLines
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.B, IdeModifier.CONTROL or IdeModifier.SHIFT)))
            ui.charTyped(IdeCharacterInput("COMPUKTERS:dr"))
            val catalog = ui.frame(0, 0).model
            val rows = catalog.text
            assertTrue(catalog.icons.any { it.itemId == "compukters:drone" && it.bounds.width == 20 })
            assertTrue(rows.any { it.value == "compukters:drone" })
            assertFalse(rows.any { it.value == "minecraft:stone" })
            ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER))
            assertTrue(editor().visibleLines.any { it.contains("\"compukters:drone\"") })
            val code = ui.frame(0, 0)
            assertTrue(code.model.text.any { it.color == IdeColors.BLOCK_ID && it.value.contains("compukters:drone") })
            val icon = code.model.icons.single { it.itemId == "compukters:drone" }
            val hover =
                ui
                    .frame(
                        code.viewport.toMinecraftX(icon.bounds.right + 80.0).toInt(),
                        code.viewport.toMinecraftY(icon.bounds.top + 4.0).toInt(),
                    ).model
            assertTrue(hover.icons.any { it.itemId == "compukters:drone" && it.bounds.width == 32 })
            assertTrue(hover.text.any { it.kind == IdeTextKind.Tooltip && it.value == "compukters:drone" })
            ui.keyPressed(IdeKeyInput(IdeKeyCode.Z, IdeModifier.CONTROL))
            assertEquals(before, editor().visibleLines)
            ui.charTyped(IdeCharacterInput("// \"minecraft:stone\""))
            assertFalse(
                ui
                    .frame(0, 0)
                    .model.icons
                    .any { it.itemId == "minecraft:stone" },
            )
            assertFalse(
                ui
                    .frame(0, 0)
                    .model.text
                    .any { it.color == IdeColors.BLOCK_ID },
            )
        }
    }

    @Test
    fun `quick open searches collapsed files consumes modal input and activates the selected path`() {
        Fixture().use { fixture ->
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            val other =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/other.kt")
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            fixture.controller.dispatch(IdeCommand.CreateText(other))
            fixture.awaitTree(other)
            fixture.controller.dispatch(IdeCommand.OpenFile(main))
            fixture.awaitFile(main)
            val before = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            val ui = fixture.ui
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.N, IdeModifier.CONTROL or IdeModifier.SHIFT)))
            val modal = ui.frame(0, 0)
            assertTrue(modal.model.hitTargets.none { it.enabled })
            assertTrue(modal.model.text.any { it.kind == IdeTextKind.Dialog && it.value == other.value })
            fixture.host.pixelWidth = 0
            assertFalse(
                ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.Dialog },
            )
            fixture.host.pixelWidth = 1920
            ui.charTyped(IdeCharacterInput("no-match"))
            ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER))
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.text
                    .any { it.value == "No matching files" },
            )
            ui.mouseClicked(IdePointerInput(0.0, 0.0, 0, 0), false)
            ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE))
            val after = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            assertEquals(before.path, after.path)
            assertEquals(before.contentRevision, after.contentRevision)
            assertEquals(before.visibleLines, after.visibleLines)
            assertEquals(before.caretUtf16, after.caretUtf16)
            assertFalse(
                ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.Dialog },
            )
            val button =
                ui
                    .frame(0, 0)
                    .model.hitTargets
                    .single { it.action == IdeHitAction.QuickOpen }
            val viewport = fixture.host.viewport()
            ui.mouseClicked(
                IdePointerInput(viewport.toMinecraftX(button.bounds.left + 2.0), viewport.toMinecraftY(button.bounds.top + 2.0), 0, 0),
                false,
            )
            ui.charTyped(IdeCharacterInput("OTHER"))
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.text
                    .any { it.kind == IdeTextKind.Dialog && it.value == other.value },
            )
            ui.keyPressed(IdeKeyInput(IdeKeyCode.ENTER))
            fixture.awaitFile(other)
            assertEquals(IdeFocusArea.Editor, ui.focusArea)
            assertFalse(
                ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.Dialog },
            )
        }
    }

    @Test
    fun `quick open pointer selection shares scaled row geometry and query supports clipboard undo`() {
        Fixture().use { fixture ->
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            val other =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/other.kt")
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            fixture.controller.dispatch(IdeCommand.CreateText(other))
            fixture.awaitTree(other)
            fixture.controller.dispatch(IdeCommand.OpenFile(main))
            fixture.awaitFile(main)
            val ui = fixture.ui
            ui.keyPressed(IdeKeyInput(IdeKeyCode.N, IdeModifier.CONTROL or IdeModifier.SHIFT))
            fixture.host.clipboard = "other"
            ui.keyPressed(IdeKeyInput(IdeKeyCode.V, IdeModifier.CONTROL, paste = true))
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.text
                    .any { it.kind == IdeTextKind.Dialog && it.value == other.value },
            )
            ui.keyPressed(IdeKeyInput(IdeKeyCode.Z, IdeModifier.CONTROL))
            val frame = ui.frame(0, 0)
            val row =
                frame.model.text
                    .single { it.kind == IdeTextKind.Dialog && it.value == other.value }
                    .clip!!
            val viewport = fixture.host.viewport()
            ui.mouseClicked(IdePointerInput(viewport.toMinecraftX(row.left + 10.0), viewport.toMinecraftY(row.top + 5.0), 0, 0), true)
            fixture.awaitFile(other)
            assertFalse(
                ui
                    .frame(0, 0)
                    .model.panels
                    .any { it.kind == IdePanelKind.Dialog },
            )
        }
    }

    @Test
    fun `status details consume editing input copy full messages and return to the same editor`() {
        Fixture().use { fixture ->
            fixture.controller.dispatch(IdeCommand.CreateProject("demo"))
            fixture.awaitWorkspace()
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            fixture.controller.dispatch(IdeCommand.OpenFile(main))
            fixture.awaitFile(main)
            val before = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            val ui = fixture.ui
            val target =
                ui
                    .frame(0, 0)
                    .model.hitTargets
                    .single { it.action == IdeHitAction.StatusDetails }
            val viewport = fixture.host.viewport()
            ui.mouseClicked(
                IdePointerInput(viewport.toMinecraftX(target.bounds.left + 2.0), viewport.toMinecraftY(target.bounds.top + 2.0), 0, 0),
                false,
            )
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.text
                    .any { it.value == "Status details" },
            )
            assertTrue(ui.charTyped(IdeCharacterInput("must not enter the document")))
            assertTrue(ui.keyPressed(IdeKeyInput(IdeKeyCode.N, IdeModifier.CONTROL or IdeModifier.SHIFT)))
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.text
                    .any { it.value == "Status details" },
            )
            ui.keyPressed(IdeKeyInput(IdeKeyCode.C, IdeModifier.CONTROL))
            assertTrue(fixture.host.clipboard.contains("0 errors · 0 warnings"))
            assertTrue(fixture.host.clipboard.contains("UTF-16 ${before.caretUtf16}"))
            fixture.host.pixelWidth = 0
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.panels
                    .none { it.kind == IdePanelKind.Dialog },
            )
            fixture.host.pixelWidth = 1920
            ui.keyPressed(IdeKeyInput(IdeKeyCode.ESCAPE))
            assertTrue(
                ui
                    .frame(0, 0)
                    .model.panels
                    .none { it.kind == IdePanelKind.Dialog },
            )
            val after = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            assertEquals(before.path, after.path)
            assertEquals(before.contentRevision, after.contentRevision)
            assertEquals(before.visibleLines, after.visibleLines)
            assertEquals(before.caretUtf16, after.caretUtf16)
            assertEquals(IdeFocusArea.Editor, ui.focusArea)
            assertTrue(ui.charTyped(IdeCharacterInput("x")))
            val edited = (fixture.controller.viewState().page as IdePageState.Workspace).value.editor as IdeEditorView.Text
            assertTrue(edited.contentRevision > after.contentRevision)
        }
    }

    private class Host(
        private val closeApplication: () -> Unit,
    ) : IdeScreenHost {
        override var clipboard = ""
        var focusCleared = 0
        var restored = 0
        var abandoned = 0
        var closed = 0
        var pixelWidth = 1920
        var scale = IdeUiScale.TWO

        override fun viewport() = CompuktersUiViewport.admitIde(pixelWidth, 1080, 3, scale)

        override fun clearFocus() {
            focusCleared++
        }

        override fun restoreParent() {
            restored++
        }

        override fun abandonParent() {
            abandoned++
        }

        override fun closeSession() {
            closed++
            closeApplication()
        }
    }

    private class Fixture(
        request: (IdeTargetReference) -> CompletableFuture<IdeTargetReply>? = { null },
        rename: (IdeTargetReference, IdePeripheralReference, String, String) -> CompletableFuture<IdeTargetReply>? = { _, _, _, _ -> null },
        projects: List<String> = emptyList(),
    ) : AutoCloseable {
        private val root = createTempDirectory("ide-screen-controller-")
        private val workspace = DefaultIdeWorkspace(root.resolve("projects"))
        private val layout =
            object : IdeLayoutStore {
                override fun load() = IdeLayoutSettings.defaults()

                override fun save(settings: IdeLayoutSettings) = Unit

                override fun loadUiScale() = IdeUiScale.TWO

                override fun saveUiScale(scale: IdeUiScale) = Unit
            }
        private val preferences = IdeClientPreferences(root.resolve("preferences"), layout)
        private val hash =
            ru.lazyhat.compukters.compiler.worker.protocol.Hash256
                .of(ByteArray(32) { 1 })
        private val attached =
            IdeAttachedTarget(
                IdeTargetId("computer"),
                IdeTargetProfileId(hash),
                ru.lazyhat.compukters.ide.compiler.profile.TargetCompileProfile(
                    ru.lazyhat.compukters.ide.project
                        .ToolchainLockIdentity("2.4.10", "2.4", 1u, 2u, 1u, hash, hash),
                    emptyList(),
                    ru.lazyhat.compukters.compiler.worker.protocol
                        .WorkerLimits(),
                ),
                IdeTargetCapabilities(writableFileSystem = false, canonicalInput = false, terminal = false),
                "Computer",
            )
        private val port =
            object : IdeTargetPort {
                override fun attach(claim: IdeTargetClaim) =
                    CompletableFuture.completedFuture<IdeAttachResult>(IdeAttachResult.Attached(attached))

                override fun heartbeat(target: IdeAttachedTarget) =
                    CompletableFuture.completedFuture<IdeHeartbeatResult>(IdeHeartbeatResult.Alive)

                override fun detach(target: IdeAttachedTarget) = CompletableFuture.completedFuture(Unit)

                override fun verify(
                    target: IdeAttachedTarget,
                    artifact: IdeTargetArtifact,
                ): CompletableFuture<IdeVerifyResult> = error("unused")

                override fun executableRevision(
                    target: IdeAttachedTarget,
                    path: IdeDeploymentPath,
                ): CompletableFuture<IdeRevisionResult> = error("unused")

                override fun deploy(
                    target: IdeAttachedTarget,
                    ticket: IdeVerificationTicket,
                    path: IdeDeploymentPath,
                    expected: IdeExecutableRevision,
                ): CompletableFuture<IdeDeployResult> = error("unused")

                override fun submitCanonicalLine(
                    target: IdeAttachedTarget,
                    line: CharArray,
                ): CompletableFuture<IdeSubmissionResult> = error("unused")
            }
        val controller =
            IdeClientController(
                workspace,
                preferences,
                IdeControllerClock {
                    0L
                },
                BoundedIdeEventQueue(128),
                targetCoordinator = IdeTargetCoordinator(port, IdeControllerClock { 0L }),
            )
        private val terminal = IdeTargetTerminalClient { }
        val host = Host(controller::close)
        private val blocks = listOf("minecraft:stone", "compukters:drone").associateWith { IdeBlock(it, it, { "Block" }, 1f, true) }
        val ui =
            IdeScreenController(
                controller,
                preferences,
                terminal,
                IdeVisibleLatencyTrace.None,
                host,
                request,
                rename,
                catalog = { IdeResourceIndex(blocks) },
                resourceLookup = blocks::get,
            )

        init {
            projects.forEach { workspace.createProject(it).get() }
            controller.start()
            val deadline = System.nanoTime() + 5_000_000_000L
            while (controller.viewState().page !is IdePageState.Start && System.nanoTime() < deadline) {
                controller.tick()
                Thread.sleep(1)
            }
            assertTrue(controller.viewState().page is IdePageState.Start)
        }

        fun treePointer(
            label: String,
            modifiers: Int = 0,
        ): IdePointerInput {
            val model = ui.frame(0, 0).model
            val row = model.text.single { it.kind == IdeTextKind.TreeRow && it.value.trim() == label }
            val viewport = host.viewport()
            return IdePointerInput(viewport.toMinecraftX(row.x + 2.0), viewport.toMinecraftY(row.y + 2.0), 0, modifiers)
        }

        fun awaitRemoval(path: ProjectPath) =
            await {
                val view = (controller.viewState().page as IdePageState.Workspace).value
                view.tree.flatten().none { it.path == path }
            }

        fun openMain() {
            controller.dispatch(IdeCommand.CreateProject("demo"))
            awaitWorkspace()
            val main =
                ru.lazyhat.compukters.ide.project.fs.ProjectPath
                    .file("src/main.kt")
            controller.dispatch(IdeCommand.OpenFile(main))
            awaitFile(main)
        }

        fun createFile(
            path: ru.lazyhat.compukters.ide.project.fs.ProjectPath,
            text: String = "// Test file\n",
        ) {
            root
                .resolve("projects/demo")
                .resolve(path.value)
                .toFile()
                .writeText(text)
        }

        fun attach() {
            controller.attachTarget(IdeTargetClaim.of(byteArrayOf(1)))
            controller.tick()
        }

        fun click(
            action: IdeHitAction,
            index: Int? = null,
            doubleClick: Boolean = false,
        ) {
            val hit =
                ui
                    .frame(0, 0)
                    .model.hitTargets
                    .single { it.action == action && (index == null || it.choiceIndex == index) }
            assertTrue(hit.enabled, action.name)
            val viewport = host.viewport()
            assertTrue(
                ui.mouseClicked(
                    IdePointerInput(
                        viewport.toMinecraftX(hit.bounds.left + 2.0),
                        viewport.toMinecraftY(hit.bounds.top + 2.0),
                        0,
                        0,
                    ),
                    doubleClick,
                ),
            )
        }

        fun awaitProject(name: String) =
            await { (controller.viewState().page as? IdePageState.Workspace)?.value?.project?.displayName == name }

        fun awaitConfirmation() = await { controller.viewState().dialog != null }

        fun awaitWorkspace() = await { controller.viewState().page is IdePageState.Workspace }

        fun awaitTree(path: ru.lazyhat.compukters.ide.project.fs.ProjectPath) =
            await {
                (controller.viewState().page as? IdePageState.Workspace)
                    ?.value
                    ?.tree
                    ?.flatten()
                    ?.any { it.path == path } == true
            }

        fun awaitFile(path: ru.lazyhat.compukters.ide.project.fs.ProjectPath) =
            await {
                (controller.viewState().page as? IdePageState.Workspace)?.value?.activeFile == path
            }

        private fun await(condition: () -> Boolean) {
            val deadline = System.nanoTime() + 5_000_000_000L
            while (!condition() && System.nanoTime() < deadline) {
                controller.tick()
                Thread.sleep(1)
            }
            assertTrue(condition())
        }

        override fun close() {
            controller.close()
            terminal.close()
        }
    }
}
