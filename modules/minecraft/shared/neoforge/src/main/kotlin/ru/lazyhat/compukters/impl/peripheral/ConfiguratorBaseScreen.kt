/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.peripheral

import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import ru.lazyhat.compukters.impl.ide.IdeColors
import ru.lazyhat.compukters.impl.ide.IdeControlStyle
import ru.lazyhat.compukters.impl.ide.IdeControls
import ru.lazyhat.compukters.impl.ide.IdeFillCanvas
import ru.lazyhat.compukters.impl.ide.IdeFocusGroup
import ru.lazyhat.compukters.impl.ide.IdeHitAction
import ru.lazyhat.compukters.impl.ide.IdeHitTarget
import ru.lazyhat.compukters.impl.ide.IdeMetrics
import ru.lazyhat.compukters.impl.ide.IdeRect
import ru.lazyhat.compukters.impl.ide.IdeScrollbarInteraction
import ru.lazyhat.compukters.impl.ide.IdeWindowSurface
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralConfiguratorMode
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralConfiguratorSaveResult
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralConfiguratorSnapshot
import ru.lazyhat.compukters.minecraft.peripheral.PeripheralNetworkAvailability

private const val KEY = "screen.compukters.peripheral_configurator"

private fun label(
    key: String,
    vararg args: Any,
) = Component.translatable("$KEY.$key", *args)

internal abstract class ConfiguratorBaseScreen(
    private val hand: InteractionHand,
    private val snapshot: PeripheralConfiguratorSnapshot,
) : Screen(Component.translatable(if (snapshot.mode == PeripheralConfiguratorMode.EDIT_DEVICE) KEY else "$KEY.network")) {
    protected abstract fun sendName(payload: SavePayload)

    protected abstract fun removeMember(payload: RemoveMemberPayload)

    private val network = snapshot.mode == PeripheralConfiguratorMode.INSPECT_NETWORK
    private val fieldLabel = label(if (network) "network_name" else "name")
    private var editing = !network
    protected var nameBox: EditBox? = null
        private set
    private lateinit var layout: ConfiguratorLayout
    private val nameEdit =
        ConfiguratorName(snapshot.mode, snapshot.configuredName, snapshot.nameCounts.keys, snapshot.topologyLimitExceeded)
    private lateinit var saveButton: Button
    private var saveResult: PeripheralConfiguratorSaveResult? = null
    protected val scroll = IdeScrollbarInteraction()
    private val removals = mutableListOf<Button>()
    private val buttons = mutableListOf<Control>()

    private data class Control(
        val widget: Button,
        val bounds: IdeRect,
        val style: IdeControlStyle,
    )

    override fun isPauseScreen() = false

    override fun tick() {
        super.tick()
        // Let the click finish assigning focus to Edit before replacing it with the field.
        if (editing != layout.editing) rebuildWidgets()
    }

    override fun init() {
        val value = nameBox?.value ?: snapshot.configuredName
        scroll.release()
        val offset = if (::layout.isInitialized) layout.first else 0
        layout = ConfiguratorLayout(width, height, if (snapshot.topologyLimitExceeded) 0 else snapshot.entries.size, offset, editing)
        buttons.clear()
        removals.clear()

        fun button(
            bounds: IdeRect,
            text: Component,
            style: IdeControlStyle,
            action: () -> Unit,
        ): Button {
            val widget = Button.builder(text) { action() }.bounds(bounds.left, bounds.top, bounds.width, bounds.height).build()
            buttons += Control(addWidget(widget), bounds, style)
            return widget
        }
        if (editing) {
            val field = layout.field
            val box =
                EditBox(
                    font,
                    field.left + 6,
                    field.top + (field.height - font.lineHeight) / 2,
                    field.width - 12,
                    font.lineHeight + 4,
                    fieldLabel,
                )
            box.setBordered(false)
            box.setTextColor(IdeColors.TEXT)
            box.setMaxLength(32)
            box.value = value
            nameBox = addWidget(box)
            setInitialFocus(box)
            saveButton = button(layout.save, label("save"), IdeControlStyle.Primary, ::save)
            updateSave()
            box.setResponder {
                saveResult = null
                updateSave()
            }
        } else {
            button(layout.edit, label("edit"), IdeControlStyle.Neutral) { editing = true }
        }
        button(layout.close, label("close"), IdeControlStyle.Neutral, ::onClose)
        if (network) {
            for (index in layout.first until layout.end) {
                val slot = index - layout.first
                removals +=
                    button(layout.remove(index), Component.empty(), IdeControlStyle.Ghost) {
                        val instance = snapshot.entries[layout.first + slot].instance ?: return@button
                        removeMember(RemoveMemberPayload(hand, snapshot.context.toWire(), instance))
                    }
            }
            updateRemovals()
        }
    }

    private fun updateRemovals() {
        removals.forEachIndexed { slot, widget ->
            val entry = snapshot.entries[layout.first + slot]
            widget.visible = entry.instance != null
            widget.active = widget.visible
            widget.message = label("remove", entry.name ?: entry.deviceKey)
        }
    }

    private fun scrollTo(position: Int) {
        val next = position.coerceIn(0, layout.scrollbar?.maximum ?: return)
        if (next == layout.first) return
        layout = ConfiguratorLayout(width, height, snapshot.entries.size, next, layout.editing)
        updateRemovals()
    }

    protected fun pressScrollbar(
        x: Double,
        y: Double,
    ): Boolean {
        val bar = layout.scrollbar ?: return false
        return scroll.press(listOf(bar), x, y) { _, position -> scrollTo(position) }
    }

    protected fun dragScrollbar(
        x: Double,
        y: Double,
    ): Boolean = scroll.drag(x, y) { _, position -> scrollTo(position) }

    override fun mouseScrolled(
        mouseX: Double,
        mouseY: Double,
        scrollX: Double,
        scrollY: Double,
    ): Boolean {
        if (!layout.list.containsPoint(mouseX, mouseY) || snapshot.topologyLimitExceeded || scrollY == 0.0) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
        }
        if (!scroll.active) scrollTo(layout.first + if (scrollY > 0) -1 else 1)
        return true
    }

    internal fun handleSave(result: PeripheralConfiguratorSaveResult) {
        when (result) {
            PeripheralConfiguratorSaveResult.NAMED_DEVICE,
            PeripheralConfiguratorSaveResult.NAMED_NETWORK,
            PeripheralConfiguratorSaveResult.MEMBER_REMOVED,
            -> {
                onClose()
            }

            else -> {
                val conflict = result == PeripheralConfiguratorSaveResult.CONFLICT
                nameEdit.failed(conflict)
                saveResult = result.takeUnless { conflict }
                updateSave()
            }
        }
    }

    private fun updateSave() {
        nameEdit.edit(nameBox?.value ?: return)
        saveButton.active = saveResult == null && nameEdit.status == NameStatus.FREE
    }

    protected fun save() {
        if (nameBox == null || !saveButton.active) return
        val name = nameEdit.beginSave() ?: return
        updateSave()
        sendName(SavePayload(hand, snapshot.context.toWire(), name))
    }

    private fun status(): Pair<Component, Int> {
        saveResult?.let { return label("result.${it.name.lowercase()}") to IdeColors.ERROR }
        return when (nameEdit.status) {
            NameStatus.EMPTY -> label("hint") to IdeColors.MUTED
            NameStatus.INVALID -> label("invalid") to IdeColors.ERROR
            NameStatus.FREE -> label("free") to IdeColors.ONLINE
            NameStatus.CURRENT -> label("current") to IdeColors.ACCENT
            NameStatus.CONFLICT -> label("conflict") to IdeColors.ERROR
            NameStatus.LIMIT -> label("limit") to IdeColors.WARNING
            NameStatus.SAVING -> label("saving") to IdeColors.MUTED
        }
    }

    protected fun drawPanel(
        mouseX: Int,
        mouseY: Int,
        canvas: IdeFillCanvas,
        draw: (String, Int, Int, Int) -> Unit,
    ) {
        val panel = layout.panel
        val left = layout.left
        val right = layout.right
        val top = panel.top

        fun hovered(rect: IdeRect) = rect.containsPoint(mouseX.toDouble(), mouseY.toDouble())

        fun fit(
            text: String,
            available: Int,
        ): String =
            if (font.width(text) <= available) text else font.plainSubstrByWidth(text, (available - font.width("…")).coerceAtLeast(0)) + "…"

        canvas.fill(IdeRect(0, 0, width, height), IdeColors.DIM)
        IdeWindowSurface.shadows(panel, 0).forEach { canvas.fill(it.bounds, it.color) }
        IdeWindowSurface.paint(canvas, panel, IdeColors.DIALOG)
        draw(fit(title.string, right - left), left, top + 10, IdeColors.EMPHASIS)
        canvas.fill(IdeRect(left, top + 24, right, top + 25), IdeColors.CONTROL_BORDER)
        val box = nameBox
        if (box != null) {
            draw(fieldLabel.string, left, top + 30, IdeColors.TEXT)
            val count = "${box.value.length} / 32"
            draw(count, layout.field.right - font.width(count), top + 30, IdeColors.MUTED)
            val f = layout.field
            val inside = IdeRect(f.left + 1, f.top + 1, f.right - 1, f.bottom - 1)
            IdeControls.field(f, inside, box.isFocused, 0).forEach {
                IdeWindowSurface.roundedFill(canvas, it.bounds, it.color, it.radius)
            }
            val (message, color) = status()
            draw(fit(message.string, right - left), left, top + 69, color)
        } else {
            val name = fit(snapshot.configuredName, layout.edit.left - left - 6)
            draw(name, left, layout.edit.top + (layout.edit.height - font.lineHeight) / 2, IdeColors.TEXT)
        }
        val page =
            if (layout.end > 0 && (snapshot.entries.size > layout.rows || snapshot.truncated)) {
                "${layout.first + 1}–${layout.end} / ${snapshot.totalDevices}"
            } else {
                ""
            }
        val pageLeft = right - font.width(page)
        val removal =
            buttons.firstOrNull { (widget, bounds, style) ->
                style == IdeControlStyle.Ghost && widget.visible && (hovered(bounds) || widget.isFocused)
            }
        val summary = if (page.isEmpty()) label("summary", snapshot.totalDevices) else label("devices")
        val error = if (box == null && saveResult != null) status().first else null
        val hint = removal?.widget?.message ?: error
        val info = (hint ?: summary).string
        val summaryY = layout.list.top - 13
        draw(fit(info, pageLeft - left - 6), left, summaryY, if (hint == null) IdeColors.TEXT else IdeColors.ERROR)
        draw(page, pageLeft, summaryY, IdeColors.MUTED)
        IdeWindowSurface.roundedFill(canvas, layout.list, IdeColors.PANEL_ALT)
        if (layout.end == 0) {
            val limit = snapshot.topologyLimitExceeded
            val empty = label(if (limit) "limit" else "empty").string
            draw(fit(empty, right - left - 16), left + 8, layout.list.top + 10, if (limit) IdeColors.WARNING else IdeColors.MUTED)
        }
        for (index in layout.first until layout.end) {
            val row = layout.row(index)
            val entry = snapshot.entries[index]
            if (hovered(row)) IdeWindowSurface.roundedFill(canvas, row, IdeColors.HOVER)
            if (index > layout.first) canvas.fill(IdeRect(left + 6, row.top, row.right - 6, row.top + 1), IdeColors.BORDER)
            val stateColor =
                when {
                    entry.duplicate -> IdeColors.ERROR
                    entry.availability == PeripheralNetworkAvailability.AVAILABLE -> IdeColors.ONLINE
                    entry.availability == PeripheralNetworkAvailability.COMPUTER -> IdeColors.ACCENT
                    else -> IdeColors.WARNING
                }
            val state = label(if (entry.duplicate) "duplicate" else "availability.${entry.availability.name.lowercase()}").string
            val end = row.right - if (network) 30 else 8
            val badge = fit(state, (end - left) / 2)
            val badgeLeft = end - font.width(badge)
            draw(badge, badgeLeft, row.top + 10, stateColor)
            val available = badgeLeft - left - 18
            draw(fit(entry.name ?: label("unnamed").string, available), left + 8, row.top + 4, IdeColors.TEXT)
            draw(fit("${entry.providerId}:${entry.deviceKey.replace('_', ' ')}", available), left + 8, row.top + 16, IdeColors.MUTED)
        }
        layout.scrollbar?.let { bar ->
            val color =
                when {
                    scroll.active -> IdeColors.ACCENT
                    hovered(bar.track) -> IdeColors.TEXT
                    else -> IdeColors.MUTED
                }
            IdeWindowSurface.roundedFill(canvas, bar.track, IdeColors.FIELD, IdeMetrics.BUTTON_RADIUS)
            IdeWindowSurface.roundedFill(canvas, bar.thumb, color, IdeMetrics.BUTTON_RADIUS)
        }
        for ((widget, bounds, style) in buttons) {
            if (!widget.visible) continue
            val hover = hovered(bounds) || widget.isFocused
            val target = IdeHitTarget(IdeHitAction.Confirm, bounds, widget.active, null, IdeFocusGroup.Dialog, 30)
            val remove = style == IdeControlStyle.Ghost
            val role = if (remove && hover) IdeControlStyle.Danger else style
            IdeControls.paint(canvas, IdeControls.target(target, role).panel, hover)
            val text = if (remove) "×" else fit(widget.message.string, bounds.width - 6)
            draw(
                text,
                bounds.left + (bounds.width - font.width(text)) / 2,
                bounds.top + (bounds.height - font.lineHeight) / 2,
                role.label(widget.active),
            )
        }
    }
}
