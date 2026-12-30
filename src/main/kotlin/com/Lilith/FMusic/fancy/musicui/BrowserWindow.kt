package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.CursorShape
import com.Lilith.FMusic.fancy.ui.ShadowStyle
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Vec2
import com.Lilith.FMusic.fancy.utils.Color
import kotlin.math.abs
import kotlin.math.round

/** All bounds and all hit tests share the screen's logical coordinates. */
internal class BrowserWindow(private val ui: Ui, val settings: NeteaseMusicModule) {
    private data class Drag(val start: LayoutBounds, val x: Int, val y: Int, val horizontal: Int, val vertical: Int)
    private var drag: Drag? = null
    private var doubleClickAt = 0L
    private var titleX = 0
    private var titleY = 0
    var bounds = LayoutBounds()
        private set
    var preview: LayoutBounds? = null
        private set
    val resizeAxis get() = (drag ?: edge())?.let { CursorShape.resize(it.horizontal, it.vertical) }
    val captured get() = drag != null
    val maximized get() = settings.browserMaximized.get()
    private val minWidth get() = minOf(480f, ui.lw)
    private val minHeight get() = minOf(340f, ui.lh)

    fun layout() {
        if (maximized) {
            bounds = LayoutBounds(0f, 0f, ui.lw, ui.lh)
        } else if (!captured) {
            val w = round(ui.lw * settings.browserWidth.value).coerceIn(minWidth, ui.lw)
            val h = round(ui.lh * settings.browserHeight.value).coerceIn(minHeight, ui.lh)
            bounds = LayoutBounds(round(ui.lw * settings.browserX.value).coerceIn(0f, ui.lw - w),
                round(ui.lh * settings.browserY.value).coerceIn(0f, ui.lh - h), w, h)
        }
    }

    fun toggle() {
        cancel()
        doubleClickAt = 0L
        settings.browserMaximized.toggle()
    }

    private fun edge(): Drag? {
        val b = bounds
        if (maximized || !b.expand(6f, 6f).contains(ui.mx, ui.my)) return null
        val corner = ui.mx >= b.right - 12f && ui.my >= b.bottom - 12f
        val x = when {
            ui.mx < b.x + 2f -> -1
            corner || ui.mx >= b.right - 2f -> 1
            else -> 0
        }
        val y = when {
            ui.my < b.y + 3f -> -1
            corner || ui.my >= b.bottom - 2f -> 1
            else -> 0
        }
        if (x == 0 && y == 0) return null
        return Drag(b, ui.mx, ui.my, x, y)
    }

    fun beginResize(): Boolean {
        drag = edge() ?: return false
        preview = bounds
        doubleClickAt = 0L
        return true
    }

    // Only unclaimed title-bar space gets here. Tabs and all three window buttons have priority.
    fun beginMove() {
        if (ui.my >= bounds.y + 34f || !bounds.contains(ui.mx, ui.my)) return
        val now = System.nanoTime()
        if (now - doubleClickAt in 1..350_000_000L && abs(titleX - ui.mx) < 5 && abs(titleY - ui.my) < 5) {
            toggle()
            return
        }
        doubleClickAt = now
        titleX = ui.mx
        titleY = ui.my
        if (!maximized) drag = Drag(bounds, ui.mx, ui.my, 0, 0)
    }

    fun move() {
        val d = drag ?: return
        val b = d.start
        val dx = (ui.mx - d.x).toFloat()
        val dy = (ui.my - d.y).toFloat()
        if (d.horizontal == 0 && d.vertical == 0) {
            if (abs(dx) > 4 || abs(dy) > 4) doubleClickAt = 0L
            bounds = b.copy(x = (b.x + dx).coerceIn(0f, (ui.lw - b.width).coerceAtLeast(0f)),
                y = (b.y + dy).coerceIn(0f, (ui.lh - b.height).coerceAtLeast(0f)))
            return
        }
        val left = if (d.horizontal < 0) (b.x + dx).coerceIn(0f, (b.right - minWidth).coerceAtLeast(0f)) else b.x
        val top = if (d.vertical < 0) (b.y + dy).coerceIn(0f, (b.bottom - minHeight).coerceAtLeast(0f)) else b.y
        val right = if (d.horizontal > 0) (b.right + dx).coerceIn(minOf(ui.lw, b.x + minWidth), ui.lw) else b.right
        val bottom = if (d.vertical > 0) (b.bottom + dy).coerceIn(minOf(ui.lh, b.y + minHeight), ui.lh) else b.bottom
        preview = LayoutBounds(left, top, right - left, bottom - top)
    }

    fun cancel() {
        drag = null
        preview = null
    }

    fun release() {
        val d = drag ?: return
        preview?.let { bounds = it }
        cancel()
        if (bounds == d.start || ui.lw <= 0 || ui.lh <= 0) return
        settings.browserX.setValue(bounds.x / ui.lw)
        settings.browserY.setValue(bounds.y / ui.lh)
        settings.browserWidth.setValue(bounds.width / ui.lw)
        settings.browserHeight.setValue(bounds.height / ui.lh)
    }

    fun background() {
        if (!maximized) {
            ui.card(LayoutBounds(0f, 0f, ui.lw, ui.lh), Color(0.03f, 0.05f, 0.09f, 0.25f), 0f)
            ui.ctx.drawShape(bounds, ShapeStyle(ui.colors.background, 8f, 0f, Color.TRANSPARENT,
                ShadowStyle(Color(0f, 0f, 0f, 0.32f), 20f, Vec2(0f, -5f), outside = true)))
        } else ui.card(bounds, ui.colors.background, 0f)
    }

    fun drawEdges() {
        if (maximized) return
        val b = bounds
        val hover = !captured && edge() != null
        val ink = if (hover) Color.fromRGB(0x488DEB) else ui.colors.secondary
        if (hover) ui.ctx.drawShape(b.expand(1f, 1f), ShapeStyle(Color.TRANSPARENT, 8f, 1.5f, ink))
        ui.card(LayoutBounds(b.right - 12f, b.bottom - 12f, 12f, 12f), ui.colors.background, 2f)
        for (row in 0..2) for (col in 0..row) {
            ui.card(LayoutBounds(b.right - 4f - col * 3f, b.bottom - 10f + row * 3f, 1.8f, 1.8f), ink, 0.9f)
        }
        if (hover && !captured) ui.tip(LayoutBounds(ui.mx - 2f, ui.my - 2f, 5f, 5f), I18n.text("Drag to resize the window"))
    }
}
