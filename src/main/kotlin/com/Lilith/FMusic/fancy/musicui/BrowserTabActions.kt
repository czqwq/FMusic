package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.browser.BrowserAddress
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShadowStyle
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Vec2
import com.Lilith.FMusic.fancy.utils.Color
import kotlin.math.abs

/** Tab clicks, reordering and context menus share the same horizontal or vertical hit boxes. */
internal class BrowserTabActions(private val ui: Ui, private val nav: BrowserNavigation) {
    private data class Slot(val id: Int, val row: LayoutBounds, val button: LayoutBounds?, val speaker: LayoutBounds?)
    private data class Press(val id: Int, val x: Int, val y: Int, val epoch: Long = Browser.epoch)

    private val slots = mutableListOf<Slot>()
    private val hits = mutableListOf<Hit>()
    private var frame = LayoutBounds()
    private var frameEpoch = -1L
    private var press: Press? = null
    private var menu: Press? = null
    val menuOpen get() = menu != null

    fun reset() {
        press = null
        menu = null
        hits.clear()
    }

    private fun valid(p: Press) = p.epoch == Browser.epoch && Browser.canUseTabs && Browser.tabs.any { it.id == p.id }

    fun begin(page: LayoutBounds) {
        slots.clear()
        frame = page
        frameEpoch = Browser.epoch
        if (menu?.let { !valid(it) } == true || press?.let { !valid(it) } == true) reset()
    }

    fun register(row: LayoutBounds, id: Int, button: LayoutBounds? = null, speaker: LayoutBounds? = null) {
        slots += Slot(id, row, button, speaker)
    }

    fun keyTyped(key: Int): Boolean {
        if (menu == null && press == null) return false
        if (key == Keys.ESCAPE) reset()
        return true
    }

    fun mouseDown(button: Int): Boolean {
        val popup = menu
        if (popup != null) {
            val action = hits.firstOrNull { it.first.contains(ui.mx, ui.my) }?.second
            reset()
            if (button == 0 && valid(popup)) action?.invoke()
            return true
        }
        val slot = slots.firstOrNull { it.row.contains(ui.mx, ui.my) } ?: return false
        val start = Press(slot.id, ui.mx, ui.my, frameEpoch)
        if (!valid(start)) return true
        when (button) {
            0 -> {
                if (slot.button?.contains(ui.mx, ui.my) == true || slot.speaker?.contains(ui.mx, ui.my) == true) return false
                nav.hide()
                press = start
            }
            1 -> { nav.hide(); menu = start }
            2 -> nav.closeTab(slot.id)
            else -> return false
        }
        return true
    }

    private fun moved(p: Press) = abs(ui.mx - p.x) >= 4 || abs(ui.my - p.y) >= 4

    private fun dropTarget(p: Press): Slot? = slots.firstOrNull {
        it.row.expand(0f, if (BrowserTabStore.vertical) 1f else 0f).contains(ui.mx, ui.my) &&
            BrowserTabStore.pinned(it.id) == BrowserTabStore.pinned(p.id)
    }

    fun mouseUp(button: Int): Boolean {
        if (button != 0) return false
        val start = press ?: return false
        press = null
        if (!valid(start)) return true
        val target = dropTarget(start) ?: return true
        if (moved(start)) BrowserTabStore.move(start.id, target.id)
        else if (target.id == start.id) nav.select(start.id)
        return true
    }

    fun drawDrag() {
        val start = press ?: return
        if (!moved(start)) return
        val from = slots.indexOfFirst { it.id == start.id }
        if (from < 0) return
        val colors = nav.colors
        ui.ctx.drawShape(slots[from].row, ShapeStyle(Color.TRANSPARENT, 7f, 1f, colors.accent))
        val target = dropTarget(start) ?: return
        if (target.id == start.id) return
        val after = slots.indexOf(target) > from
        val row = target.row
        if (BrowserTabStore.vertical) {
            val y = if (after) row.bottom else row.y
            ui.crispLine(row.x + 2f, y, row.right - 2f, y, 2f, colors.accent)
        } else {
            val x = if (after) row.right else row.x
            ui.crispLine(x, row.y + 2f, x, row.bottom - 2f, 2f, colors.accent)
        }
    }

    fun drawMenu() {
        val popup = menu ?: return
        hits.clear()
        val id = popup.id
        val tab = Browser.tabs.firstOrNull { it.id == id } ?: return
        val colors = nav.colors
        val w = 222f
        val h = 202f
        val x = popup.x.toFloat().coerceIn(frame.x + 4f, maxOf(frame.x + 4f, frame.right - w - 4f))
        val y = popup.y.toFloat().coerceIn(frame.y + 4f, maxOf(frame.y + 4f, frame.bottom - h - 4f))
        ui.ctx.drawShape(LayoutBounds(x, y, w, h), ShapeStyle(colors.panel, 8f, 1f, colors.border,
            ShadowStyle(Color(0f, 0f, 0f, 0.18f), 12f, Vec2(1f, -4f), outside = true)))
        fun item(top: Float, icon: BrowserIcon, label: String, enabled: Boolean = true, action: () -> Unit) {
            val box = LayoutBounds(x + 5f, y + top, w - 10f, 30f)
            if (enabled && ui.hover(box)) ui.card(box, colors.hover, 5f)
            val color = if (enabled) colors.ink else colors.disabled
            nav.icon(icon, box.x + 17f, box.y + 15f, color)
            ui.text(I18n.text(label), box.x + 36f, box.y + 10f, 12f, color)
            if (enabled) hits += box to action
        }
        val url = BrowserTabStore.url(tab)
        val usable = (url.startsWith("http://") || url.startsWith("https://")) && BrowserAddress.resolve(url) == url
        val pinned = BrowserTabStore.pinned(id)
        item(5f, BrowserIcon.TACK, if (pinned) "Unpin tab" else "Pin tab") { BrowserTabStore.togglePinned(id) }
        item(36f, BrowserIcon.WORKSPACE, "Copy URL", usable) { FancyClient.platform.clipboard = url }
        item(67f, BrowserIcon.ORGANIZE, "Duplicate tab", usable && Browser.tabs.size < 8) { nav.openPages(listOf(url)) }
        item(98f, BrowserIcon.HISTORY, "Original order", BrowserTabStore.order != BrowserTabStore.Order.ORIGINAL) {
            BrowserTabStore.order = BrowserTabStore.Order.ORIGINAL
        }
        ui.crispLine(x + 10f, y + 132f, x + w - 10f, y + 132f, 1f, colors.border)
        val others = Browser.tabs.filter { it.id != id && !BrowserTabStore.pinned(it.id) }
        item(137f, BrowserIcon.TABS, "Close other tabs", others.isNotEmpty()) {
            nav.select(id)
            for (other in others) {
                if (!valid(popup)) break
                if (Browser.tabs.any { it.id == other.id }) nav.closeTab(other.id)
            }
        }
        item(168f, BrowserIcon.CLOSE, "Close tab") { nav.closeTab(id) }
    }
}
