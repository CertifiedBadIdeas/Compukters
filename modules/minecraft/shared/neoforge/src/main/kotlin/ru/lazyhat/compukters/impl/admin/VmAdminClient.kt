/*
 * The Compukters Developers
 * Copyright 2026 Vsevolod Petrov (lazyhat)
 * Licensed under the Apache License, Version 2.0.
 */

package ru.lazyhat.compukters.impl.admin

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import ru.lazyhat.compukters.core.device.runtime.actor.VmCapacityGovernorConfig
import ru.lazyhat.compukters.impl.ide.IdeColors
import ru.lazyhat.compukters.impl.ide.IdeControlStyle
import ru.lazyhat.compukters.impl.ide.IdeControls
import ru.lazyhat.compukters.impl.ide.IdeFillCanvas
import ru.lazyhat.compukters.impl.ide.IdeFocusGroup
import ru.lazyhat.compukters.impl.ide.IdeHitAction
import ru.lazyhat.compukters.impl.ide.IdeHitTarget
import ru.lazyhat.compukters.impl.ide.IdeRect
import ru.lazyhat.compukters.impl.ide.IdeWindowSurface
import java.util.Locale

internal object VmAdminClient {
    fun receive(packet: AdminSnapshot) {
        val client = Minecraft.getInstance()
        if (packet.reply == AdminReply.OPEN) {
            client.setScreen(VmAdminScreen(packet))
        } else {
            (client.screen as? VmAdminScreen)?.receive(packet)
        }
    }
}

internal class AdminModel(
    initial: AdminSnapshot,
) {
    var sample = initial
        private set
    var saving = false
        private set
    var draft = initial.micros
        private set
    var notice: AdminReply? = null
        private set
    var instructionsPerTick: Long? = null
        private set
    var fuelPerTick: Long? = null
        private set
    val changed get() = draft != sample.micros

    fun submit(reset: Boolean): AdminRequest {
        check(!saving)
        saving = true
        return AdminRequest(sample.overrideMicros, if (reset) 0 else draft)
    }

    fun adjust(delta: Int) {
        draft = (draft + delta).coerceIn(500, VmCapacityGovernorConfig.MAX_WORKER_MICROS)
        notice = null
    }

    fun receive(next: AdminSnapshot) {
        if (next.reply != AdminReply.SAMPLE) saving = false
        val ticks = next.tick - sample.tick
        if (ticks > 0) {
            instructionsPerTick = (next.retired - sample.retired).coerceAtLeast(0) / ticks
            fuelPerTick = (next.consumed - sample.consumed).coerceAtLeast(0) / ticks
        }
        if (next.reply != AdminReply.SAMPLE || sample.micros != next.micros || sample.overrideMicros != next.overrideMicros) {
            notice = if (next.reply == AdminReply.SAMPLE && changed) AdminReply.CONFLICT else next.reply
            draft = next.micros
        }
        sample = next
    }
}

private fun label(key: String) = Component.translatable("screen.compukters.admin.$key")

/** Vanilla widgets own input, focus and narration. The shared Islands surfaces paint those exact hit rectangles. */
internal abstract class VmAdminBaseScreen(
    initial: AdminSnapshot,
) : Screen(label("title")) {
    private val model = AdminModel(initial)
    private var age = 0
    private val controls = mutableMapOf<Button, IdeRect>()
    private lateinit var minus: Button
    private lateinit var plus: Button
    private lateinit var apply: Button
    private lateinit var reset: Button
    private lateinit var panel: IdeRect

    protected abstract fun send(request: AdminRequest)

    override fun isPauseScreen() = false

    override fun init() {
        val w = minOf(394, width - 12).coerceAtLeast(1)
        val x = (width - w) / 2
        val y = (height - 224) / 2
        panel = IdeRect(x, y, x + w, y + 224)
        controls.clear()

        fun button(
            text: Component,
            left: Int,
            top: Int,
            size: Int,
            action: () -> Unit,
        ): Button {
            val widget = Button.builder(text) { action() }.bounds(left, top, size, 18).build()
            controls[widget] = IdeRect(left, top, left + size, top + 18)
            return addWidget(widget)
        }
        val right = panel.right - 12
        button(Component.literal("×"), right - 18, y + 7, 18, ::onClose)
        minus = button(Component.literal("−"), right - 106, y + 158, 20) { model.adjust(-500) }
        plus = button(Component.literal("+"), right - 20, y + 158, 20) { model.adjust(500) }
        reset = button(label("reset"), right - 146, y + 195, 70) { submit(true) }
        apply = button(label("apply"), right - 70, y + 195, 70) { submit(false) }
        updateControls()
    }

    private fun submit(reset: Boolean) {
        send(model.submit(reset))
        updateControls()
    }

    private fun updateControls() {
        minus.active = !model.saving && model.draft > 500
        plus.active = !model.saving && model.draft < VmCapacityGovernorConfig.MAX_WORKER_MICROS
        apply.active = !model.saving && model.changed
        reset.active = !model.saving && (model.changed || model.sample.overrideMicros != 0)
    }

    fun receive(snapshot: AdminSnapshot) {
        model.receive(snapshot)
        age = 0
        updateControls()
    }

    override fun tick() {
        if (++age >= 120) {
            onClose()
        } else if (!model.saving && age % 20 == 0) {
            send(AdminRequest(model.sample.overrideMicros, AdminRequest.REFRESH))
        }
    }

    protected fun drawPanel(
        mouseX: Int,
        mouseY: Int,
        canvas: IdeFillCanvas,
        draw: (String, Int, Int, Int) -> Unit,
    ) {
        val m = model.sample
        val x = panel.left + 12
        val y = panel.top
        val right = panel.right - 12
        val w = right - x
        val middle = x + w / 2
        val text = IdeColors.TEXT
        val muted = IdeColors.MUTED
        val accent = IdeColors.ACCENT

        fun caption(key: String) = label(key).string

        fun decimal(value: Double) = String.format(Locale.ROOT, "%.1f", value)

        fun number(value: Long?): String = if (value == null) "—" else String.format(Locale.US, "%,d", value).replace(',', ' ')

        fun line(
            value: String,
            left: Int,
            row: Int,
            color: Int,
            available: Int = w,
        ) = draw(font.plainSubstrByWidth(value, available.coerceAtLeast(0)), left, y + row, color)

        fun end(
            value: String,
            edge: Int,
            row: Int,
            color: Int,
        ) = line(value, edge - font.width(value), row, color)

        canvas.fill(IdeRect(0, 0, width, height), IdeColors.DIM)
        IdeWindowSurface.shadows(panel, 0).forEach { canvas.fill(it.bounds, it.color) }
        IdeWindowSurface.paint(canvas, panel, IdeColors.PANEL)
        line(title.string, x, 12, text, w - 105)
        val live = age < 60
        end(caption(if (live) "live" else "stale"), right - 26, 12, if (live) IdeColors.GIT_ADDED else IdeColors.WARNING)

        fun tile(
            index: Int,
            key: String,
            value: String,
            color: Int,
        ) {
            val left = x + (w + 5) * index / 3
            val edge = x + (w + 5) * (index + 1) / 3 - 5
            IdeWindowSurface.roundedFill(canvas, IdeRect(left, y + 32, edge, y + 69), IdeColors.PANEL_ALT)
            line(caption(key), left + 6, 39, muted, edge - left - 10)
            line(value, left + 6, 53, color, edge - left - 10)
        }
        tile(0, "computers", "${m.actors} / ${m.maximum}", accent)
        tile(1, "running", "${m.runnable} / ${m.waiting}", text)
        tile(2, "mspt", decimal(m.mspt) + " ms", if (m.mspt > 50) IdeColors.WARNING else IdeColors.GIT_ADDED)

        fun pair(
            key: String,
            row: Int,
            value: String,
            second: Boolean = false,
        ) {
            val left = if (second) middle + 7 else x
            val edge = if (second) right else middle - 7
            val display = font.plainSubstrByWidth(value, (edge - left - 32).coerceAtLeast(0))
            line(caption(key), left, row, muted, edge - left - font.width(display) - 5)
            end(display, edge, row, text)
        }
        line(caption("work"), x, 79, accent)
        line("Fuel", middle + 7, 79, accent)
        pair("limit", 93, number(m.instructions.toLong()))
        pair("limit", 93, number(m.fuel.toLong()), true)
        pair("actual", 106, number(model.instructionsPerTick))
        pair("actual", 106, number(model.fuelPerTick), true)
        pair("estimate", 119, number(m.estimate.takeIf { it > 0 }))
        pair("hits", 119, number(m.fuelHits), true)
        pair("workers", 132, m.workers.toString())
        pair("timeHits", 132, number(m.timeHits), true)
        canvas.fill(IdeRect(x, y + 149, right, y + 150), IdeColors.CONTROL_BORDER)
        line(caption("time"), x, 157, text, w - 111)
        line(caption("active") + " " + decimal(m.micros / 1000.0) + " ms", x, 171, muted, w - 111)
        val value = decimal(model.draft / 1000.0) + " ms"
        line(value, right - 53 - font.width(value) / 2, 163, if (model.changed) accent else text)
        val status =
            when {
                model.saving -> "saving"
                model.notice == AdminReply.CONFLICT -> "conflict"
                model.notice == AdminReply.APPLIED -> "applied"
                model.notice == AdminReply.FAILED -> "failed"
                else -> "persistent"
            }
        line(caption(status), x, 200, if (status == "conflict" || status == "failed") IdeColors.WARNING else muted, w - 150)
        updateControls()
        for ((widget, bounds) in controls) {
            val hover = bounds.containsPoint(mouseX.toDouble(), mouseY.toDouble()) || widget.isFocused
            val target = IdeHitTarget(IdeHitAction.Confirm, bounds, widget.active, null, IdeFocusGroup.Dialog, 30, hover && widget.active)
            val role = if (widget === apply) IdeControlStyle.Primary else IdeControlStyle.Neutral
            val control = IdeControls.target(target, role)
            canvas.fill(bounds, control.panel.color)
            control.fills.forEach { canvas.fill(it.bounds, if (hover && widget.active) accent else it.color) }
            val name = font.plainSubstrByWidth(widget.message.string, bounds.width - 4)
            val left = bounds.left + (bounds.width - font.width(name)) / 2
            draw(name, left, bounds.top + (bounds.height - font.lineHeight) / 2, if (widget.active) text else muted)
        }
    }
}
