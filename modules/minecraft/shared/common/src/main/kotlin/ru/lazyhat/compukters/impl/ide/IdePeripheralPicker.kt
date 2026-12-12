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

import ru.lazyhat.compukters.ide.analysis.PeripheralAvailability
import ru.lazyhat.compukters.ide.client.analysis.IdeAnalysisState
import ru.lazyhat.compukters.ide.client.state.IdeEditorView
import ru.lazyhat.compukters.ide.editor.EditorRange
import ru.lazyhat.compukters.impl.ide.target.IdeNamedPeripheral
import ru.lazyhat.compukters.impl.ide.target.IdeTargetReply

data class IdePeripheralPickerView(
    val entries: List<IdeNamedPeripheral> = emptyList(),
    val message: String? = null,
    val loading: Boolean = false,
    val firstRow: Int = 0,
    val writable: Boolean = false,
    val selectedIndex: Int? = null,
    val lookupIndex: Int = 0,
    val observation: IdeTargetReply.NamedPeripherals? = null,
    val detached: Boolean = false,
)

internal object IdePeripheralPicker {
    const val MIN_WIDTH = 208
    const val ROW_HEIGHT = 40
    private const val DETAILS_HEIGHT = 132

    fun selected(view: IdePeripheralPickerView): IdeNamedPeripheral? = view.entries.getOrNull(view.selectedIndex ?: -1)

    fun lookup(view: IdePeripheralPickerView): String? {
        val entry = selected(view)?.takeUnless { it.duplicate } ?: return null
        val type = entry.lookupTypes.getOrNull(view.lookupIndex) ?: return null
        return "$type.named(${ru.lazyhat.compukters.ide.editor.PeripheralConstantInsertion.quote(entry.name)})"
    }

    fun highlight(
        output: IdeDrawBuilder,
        geometry: IdeRenderGeometry,
        editor: IdeEditorView.Text,
        view: IdePeripheralPickerView,
    ) {
        val entry = selected(view)?.takeUnless { it.duplicate } ?: return
        val path = editor.path ?: return
        val analysis = editor.analysis as? IdeAnalysisState.Active ?: return
        val source = IdeSourceGeometry(editor, geometry)
        val color =
            when (availability(view, entry)) {
                null -> IdeColors.MUTED
                PeripheralAvailability.Available -> IdeColors.ONLINE
                else -> IdeColors.WARNING
            }
        for (lookup in analysis.presentation.peripheralLookups) {
            if (lookup.path.value != path.value || lookup.name != entry.name) continue
            if (entry.lookupTypes.isNotEmpty() && lookup.type !in entry.lookupTypes) continue
            val anchor = source.anchor(lookup.range)?.let(source::clipCode) ?: continue
            output.fill(IdeFillDraw(IdeFillKind.Border, anchor.copy(top = anchor.bottom - 1), color, IdeDrawLayers.Z_SELECTION))
        }
    }

    fun nextReference(
        view: IdePeripheralPickerView,
        editor: IdeEditorView.Text?,
    ): EditorRange? {
        val entry = selected(view)?.takeUnless { it.duplicate } ?: return null
        val path = editor?.path ?: return null
        val analysis = editor.analysis as? IdeAnalysisState.Active ?: return null
        val ranges =
            analysis.presentation.peripheralLookups
                .asSequence()
                .filter {
                    it.path.value == path.value && it.name == entry.name && (entry.lookupTypes.isEmpty() || it.type in entry.lookupTypes)
                }.map { it.range }
        return ranges.filter { it.startUtf16 >= editor.caretUtf16 }.minByOrNull { it.startUtf16 }
            ?: ranges.minByOrNull { it.startUtf16 }
    }

    private fun availability(
        view: IdePeripheralPickerView,
        entry: IdeNamedPeripheral,
    ): PeripheralAvailability? {
        val observation = view.observation ?: return null
        val match =
            observation.entries.singleOrNull {
                if (entry.reference !=
                    null
                ) {
                    it.reference == entry.reference && it.name == entry.name
                } else {
                    it.name == entry.name && !entry.duplicate
                }
            }
        return match?.availability ?: PeripheralAvailability.Unavailable.takeIf { !observation.truncated && !entry.duplicate }
    }

    private fun status(value: PeripheralAvailability?) =
        when (value) {
            PeripheralAvailability.Available -> "Connected"
            PeripheralAvailability.OutOfRange -> "Out of range"
            PeripheralAvailability.OtherDimension -> "Other dimension"
            PeripheralAvailability.Unloaded -> "Chunk unloaded"
            PeripheralAvailability.Replaced -> "Replaced"
            PeripheralAvailability.Unavailable -> "Unavailable"
            null -> "Unknown"
        }

    fun bounds(area: IdeRect): IdeRect {
        if (area.height < 244 || area.width < MIN_WIDTH + 8) return area
        val width = minOf(440, area.width - 8)
        val height = minOf(420, area.height - 8)
        return IdeRect(area.right - width - 4, area.top + 4, area.right - 4, area.top + height + 4)
    }

    fun visibleRows(area: IdeRect): Int = rowCount(bounds(area))

    fun rowCount(bounds: IdeRect): Int =
        if (bounds.height < 236) {
            ((bounds.height - 94) / 24).coerceAtLeast(1)
        } else {
            (bounds.height - 64 - DETAILS_HEIGHT) / ROW_HEIGHT
        }

    fun draw(
        output: IdeDrawBuilder,
        area: IdeRect,
        view: IdePeripheralPickerView,
        bounds: IdeRect = bounds(area),
        editor: IdeEditorView.Text? = null,
    ): Unit =
        with(output) {
            if (bounds.width < MIN_WIDTH || bounds.height < 120) return
            val compact = bounds.height < 236
            val z = IdeDrawLayers.Z_PROJECT_SWITCHER
            val controlZ = IdeDrawLayers.Z_PROJECT_SWITCHER_TARGET
            val textZ = IdeDrawLayers.Z_PROJECT_SWITCHER_TEXT
            panel(IdePanelKind.PeripheralSelection, bounds, IdeColors.PANEL_ALT, z)
            ui(IdeTextKind.Header, "Devices  ${view.entries.size}", bounds.left + 8, bounds.top + 8, z = textZ)
            val close = IdeRect(bounds.right - 24, bounds.top + 4, bounds.right - 4, bounds.top + 24)
            target(IdeHitAction.PeripheralClose, close, true, "Close peripherals", z = controlZ, style = IdeControlStyle.Ghost)
            centeredUi(IdeTextKind.Toolbar, "×", close.left + (close.width - uiWidth("×")) / 2, close, z = textZ)
            val refresh = IdeRect(bounds.right - 90, bounds.top + 4, bounds.right - 28, bounds.top + 24)
            target(
                IdeHitAction.PeripheralRefresh,
                refresh,
                !view.loading && !view.detached,
                "Refresh peripherals",
                z = controlZ,
                style = IdeControlStyle.Neutral,
            )
            centeredUi(IdeTextKind.Toolbar, "Refresh", refresh.left + (refresh.width - uiWidth("Refresh")) / 2, refresh, z = textZ)
            val message =
                view.message
                    ?: if (view.loading) {
                        "Loading…"
                    } else if (view.entries.isEmpty()) {
                        "No named peripherals"
                    } else if (view.selectedIndex == null) {
                        "Select a device"
                    } else {
                        null
                    }
            message?.takeIf { !compact || view.entries.isEmpty() }?.let {
                ui(
                    IdeTextKind.Status,
                    fitUi(it, bounds.width - 16),
                    bounds.left + 8,
                    bounds.top + 33,
                    IdeColors.MUTED,
                    bounds,
                    textZ,
                )
            }
            if (view.entries.isEmpty() && !compact) {
                val guide =
                    when {
                        view.loading -> "Waiting for the computer…"
                        view.detached -> "Open the IDE from a computer to inspect its network and jump to named lookups."
                        else -> "Name peripherals in the configurator, then refresh this list."
                    }
                val lines = IdePopupText.lines(guide, (bounds.width - 24) / uiWidth("M"), 6)
                lines.forEachIndexed { index, line ->
                    ui(IdeTextKind.Status, line, bounds.left + 8, bounds.top + 58 + index * 14, IdeColors.MUTED, bounds, textZ)
                }
                return
            }
            val count = rowCount(bounds)
            val first = view.firstRow.coerceIn(0, (view.entries.size - count).coerceAtLeast(0))
            view.entries.drop(first).take(count).forEachIndexed { index, entry ->
                val height = if (compact) 24 else ROW_HEIGHT
                val top = bounds.top + (if (compact) 28 else 56) + index * height
                val row = IdeRect(bounds.left + 4, top, bounds.right - 4, top + height - 2)
                val connection = availability(view, entry)
                target(
                    IdeHitAction.PeripheralChoice,
                    row,
                    !view.loading && !view.detached,
                    "${entry.name} · ${status(connection)} · Double-click to insert a name constant",
                    selected = view.selectedIndex == first + index,
                    z = controlZ,
                    choiceIndex = first + index,
                )
                val size = if (compact) 16 else 32
                icon(
                    IdeIconDraw(
                        IdeIconKind.Resolve,
                        IdeRect(row.left + 3, top + 3, row.left + 3 + size, top + 3 + size),
                        IdeColors.TEXT,
                        textZ,
                        entry.itemId,
                    ),
                )
                val x = row.left + 10 + size
                val labelWidth = row.right - x - 16
                ui(IdeTextKind.ProjectChoice, fitUi(entry.name, labelWidth), x, top + 5, clip = row, z = textZ)
                val color =
                    when (connection) {
                        null -> IdeColors.MUTED
                        PeripheralAvailability.Available -> IdeColors.ONLINE
                        else -> IdeColors.WARNING
                    }
                fill(IdeFillDraw(IdeFillKind.Border, IdeRect(row.right - 11, top + 9, row.right - 6, top + 14), color, textZ))
                if (!compact) {
                    val type = entry.lookupTypes.firstOrNull()?.substringAfterLast('.') ?: entry.itemId
                    val caption = if (entry.duplicate) "Duplicate name" else "$type · ${status(connection)}"
                    ui(IdeTextKind.ProjectChoice, fitUi(caption, labelWidth), x, top + 20, IdeColors.MUTED, row, textZ)
                }
            }
            val entry = selected(view)

            fun button(
                action: IdeHitAction,
                label: String,
                rect: IdeRect,
                enabled: Boolean,
                tooltip: String = label,
            ) {
                val role = if (action == IdeHitAction.PeripheralInsert) IdeControlStyle.Primary else IdeControlStyle.Neutral
                target(action, rect, enabled && !view.loading, tooltip, z = controlZ, style = role)
                centeredUi(
                    IdeTextKind.Toolbar,
                    fitUi(label, rect.width - 8),
                    rect.left + (rect.width - uiWidth(fitUi(label, rect.width - 8))) / 2,
                    rect,
                    role.label(enabled && !view.loading),
                    z = textZ,
                )
            }
            val left = bounds.left + 6
            val width = (bounds.width - 16) / 2
            val rowHeight = if (compact) 20 else 24
            val top = bounds.bottom - rowHeight * 3 - 4

            fun cell(
                column: Int,
                row: Int,
            ): IdeRect {
                val x = left + column * (width + 4)
                val y = top + row * rowHeight
                return IdeRect(x, y, x + width, y + rowHeight - 2)
            }
            if (!compact) {
                val y = bounds.bottom - DETAILS_HEIGHT
                fill(IdeFillDraw(IdeFillKind.Border, IdeRect(left, y, bounds.right - 6, y + 1), IdeColors.CONTROL_BORDER, textZ))
                val title = entry?.let { it.name + " · " + status(availability(view, it)) } ?: "Inspector"
                ui(IdeTextKind.Header, fitUi(title, bounds.width - 12), left, y + 8, clip = bounds, z = textZ)
                val hint =
                    when {
                        entry == null -> "Select a device"
                        entry.duplicate -> "Duplicate name"
                        else -> entry.itemId
                    }
                ui(IdeTextKind.Status, fitUi(hint, bounds.width - 12), left, y + 28, IdeColors.MUTED, bounds, textZ)
            }
            val type = entry?.lookupTypes?.getOrNull(view.lookupIndex)
            button(
                IdeHitAction.PeripheralLookupType,
                type?.substringAfterLast('.') ?: "No API",
                cell(0, 0),
                (entry?.lookupTypes?.size ?: 0) > 1,
                "Choose lookup API",
            )
            button(
                IdeHitAction.PeripheralSource,
                "Go to code",
                cell(1, 0),
                nextReference(view, editor) != null,
                "Next resolved lookup in this file",
            )
            button(IdeHitAction.PeripheralCopyName, "Copy name", cell(0, 1), entry != null, "Copy exact network name (Ctrl+C)")
            button(IdeHitAction.PeripheralCopyLookup, "Copy lookup", cell(1, 1), lookup(view) != null)
            button(
                IdeHitAction.PeripheralInsert,
                "Insert constant",
                cell(0, 2),
                entry != null && !entry.duplicate && view.writable,
                "Insert a name constant into the writable Kotlin file",
            )
            button(
                IdeHitAction.PeripheralRename,
                "Rename",
                cell(1, 2),
                entry?.reference != null,
                "Rename in network only. Source code is unchanged.",
            )
        }
}
