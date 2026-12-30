package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.browser.BrowserFavicons
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Theme
import java.net.URI

internal class BrowserTools(private val ui: Ui, private val nav: BrowserNavigation) {
    private val colors get() = nav.colors
    private val actions = mutableListOf<Hit>()
    private var menu = false
    var finding = false
        private set
    val showing get() = menu || finding
    fun blocksPointer(x: Int, y: Int) = menu || (finding && popup.contains(x, y))
    private val input = TextField(ui, 512)
    private val query get() = input.text
    private var popup = LayoutBounds()
    private var feedback = 0L

    fun dismiss() {
        input.cancel()
        if (finding) Browser.find("")
        finding = false
        menu = false
        actions.clear()
    }

    fun showFind() {
        if (!Browser.canFind) return
        nav.hide()
        menu = false
        finding = true
        input.selectAll()
        if (query.isNotEmpty()) Browser.find(query)
    }

    fun zoom(direction: Int) {
        Browser.zoom(direction)
        feedback = System.nanoTime() + 1_500_000_000L
    }

    fun key(ch: Char, key: Int, ctrl: Boolean, shift: Boolean): Boolean {
        if (!showing) return false
        if (key == Keys.ESCAPE) { dismiss(); return true }
        if (menu) return !ctrl
        if (key == Keys.RETURN || key == Keys.NUMPADENTER || key == 61 || ctrl && key == 34) {
            Browser.find(query, shift)
            return true
        }
        val prev = query
        if (!input.key(ch, key, ctrl, shift)) return !ctrl
        if (query != prev) Browser.find(query)
        return true
    }

    fun mouseDown(button: Int): Boolean {
        if (!showing) return false
        if (!popup.contains(ui.mx, ui.my)) {
            val consume = menu
            dismiss()
            return consume
        }
        if (button == 0) actions.lastOrNull { it.first.contains(ui.mx, ui.my) }?.second?.invoke()
        return true
    }

    fun more(box: LayoutBounds) {
        if (ui.hover(box) || menu) ui.card(box, colors.hover, 12f)
        for (i in -1..1) ui.card(LayoutBounds(box.x + box.width / 2f - 1.4f + 5 * i, box.y + 12.6f, 2.8f, 2.8f), colors.ink, 1.4f)
        ui.tip(box, I18n.text("More tools"), "Alt+F")
        ui.hits += box to ::showMenu
    }

    fun showMenu() {
        dismiss()
        nav.hide()
        menu = true
    }

    fun draw(page: LayoutBounds) {
        actions.clear()
        if (!showing && (feedback <= System.nanoTime() || nav.open)) return
        ui.ctx.popTransform()
        try { ui.mt.flush(ui.scale) } finally { ui.ctx.pushScale(ui.scale, ui.scale, 1f) }
        val width = if (finding) 366f else if (menu) 276f else 104f
        val height = if (menu) 257f else 46f
        val b = LayoutBounds(page.right - width - 8f, page.y + 68f, width, height)
        popup = b
        ui.ctx.drawShape(b, ShapeStyle(colors.panel, 10f, 1f, colors.border))
        fun choice(x: Float, y: Float, w: Float, text: String, key: String = "", enabled: Boolean = true, onClick: () -> Unit) {
            val box = LayoutBounds(b.x + x, b.y + y, w, 29f)
            if (enabled && ui.hover(box)) ui.card(box, colors.hover, 6f)
            val color = if (enabled) colors.ink else colors.disabled
            if (key.isEmpty()) ui.text(text, box.x + (box.width - ui.width(text, 13f)) / 2f, box.y + 9f, 13f, color)
            else {
                ui.text(I18n.text(text), box.x + 10f, box.y + 9f, 12f, color)
                ui.text(key, box.right - 10f - ui.width(key, 11f), box.y + 9f, 11f, colors.muted)
            }
            if (enabled) actions += box to onClick
        }
        if (finding) {
            val field = LayoutBounds(b.x + 8f, b.y + 8f, 201f, 30f)
            ui.card(field, colors.hover, 6f)
            input.drawBrowser(field.expand(-8f, 0f), colors, I18n.text("Find on page"))
            actions += field to { input.press() }
            val (index, count) = Browser.matches
            ui.text("$index/$count", b.x + 217f, b.y + 18f, 11f, colors.muted)
            choice(266f, 8f, 30f, "↑") { Browser.find(query, true) }
            choice(297f, 8f, 30f, "↓") { Browser.find(query) }
            choice(328f, 8f, 30f, "×") { dismiss() }
        } else if (menu) {
            fun item(y: Float, label: String, key: String, enabled: Boolean = true, action: () -> Unit) {
                choice(6f, y, width - 12f, label, key, enabled) { dismiss(); action() }
            }
            item(7f, "New tab", "Ctrl+T", !Browser.running || Browser.canUseTabs && Browser.tabs.size < 8) { nav.newTab() }
            item(37f, "Duplicate tab", "Ctrl+Shift+K", Browser.canOpenTabs && Browser.tabs.size < 8 && Browser.url.startsWith("http")) {
                Browser.openTabs(listOf(Browser.url))
            }
            item(67f, "Reopen closed tab", "Ctrl+Shift+T") { nav.reopen() }
            ui.card(LayoutBounds(b.x + 12f, b.y + 101f, width - 24f, 1f), colors.border, 0f)
            ui.text(I18n.text("Zoom"), b.x + 16f, b.y + 118f, 12f, colors.ink)
            choice(130f, 109f, 35f, "−", enabled = Browser.canZoom) { zoom(-1) }
            choice(166f, 109f, 64f, Browser.zoomPercent.toString() + "%", enabled = Browser.canZoom) { zoom(0) }
            choice(231f, 109f, 35f, "+", enabled = Browser.canZoom) { zoom(1) }
            ui.card(LayoutBounds(b.x + 12f, b.y + 144f, width - 24f, 1f), colors.border, 0f)
            item(152f, "Find on page", "Ctrl+F", Browser.canFind) { showFind() }
            item(183f, "Bookmarks bar", "Ctrl+Shift+B") { bookmarksBar = !bookmarksBar }
            item(214f, "Search tabs", "Ctrl+Shift+A") { nav.searchTabs() }
        } else {
            ui.text(Browser.zoomPercent.toString() + "%", b.x + 31f, b.y + 17f, 14f, colors.ink, Theme.FONT_MEDIUM)
        }
    }

    fun bookmarkRow(page: LayoutBounds, top: Float): Float {
        if (!bookmarksBar) return top
        ui.card(LayoutBounds(page.x, top, page.width, 30f), colors.panel, 0f)
        var x = page.x + 10f
        val entries = BrowserLibrary.entries(false)
        if (entries.isEmpty()) ui.text(I18n.text("Press Ctrl+D to bookmark the current page"), x, top + 9f, 12f, colors.muted)
        for ((url, title) in entries) {
            val text = ui.trim(title.ifBlank { host(url) }, 134f, 12f)
            val w = 34f + ui.width(text, 12f)
            if (x + w > page.right - 8f) break
            val hit = LayoutBounds(x, top + 2f, w, 26f)
            if (ui.hover(hit)) ui.card(hit, colors.hover, 5f)
            if (!BrowserFavicons.draw(ui, url, x + 12f, top + 15f)) nav.icon(BrowserIcon.SITE, x + 12f, top + 15f, colors.muted)
            ui.text(text, x + 24f, top + 10f, 12f, colors.ink)
            ui.tip(hit, url.take(128))
            ui.hits += hit to { nav.hide(); Browser.navigate(url) }
            x += w + 3f
        }
        ui.card(LayoutBounds(page.x, top + 29f, page.width, 1f), colors.border, 0f)
        return top + 30f
    }

    private fun host(url: String) = runCatching { URI(url).host?.removePrefix("www.") }.getOrNull() ?: url

    fun startPage(view: LayoutBounds, edit: () -> Unit) {
        val width = minOf(view.width - 44f, 590f).coerceAtLeast(100f)
        val x = view.x + (view.width - width) / 2f
        val y = view.y + ((view.height - 200f) * 0.35f).coerceAtLeast(8f)
        val name = I18n.text("New tab")
        ui.text(name, view.x + (view.width - ui.width(name, 25f, Theme.FONT_SEMIBOLD)) / 2f, y, 25f, colors.ink, Theme.FONT_SEMIBOLD)
        val search = LayoutBounds(x, y + 48f, width, 46f)
        ui.ctx.drawShape(search, ShapeStyle(colors.panel, 23f, 1f, if (ui.hover(search)) colors.accent else colors.border))
        nav.icon(BrowserIcon.SEARCH, x + 23f, search.y + 23f, colors.muted)
        ui.text(I18n.text("Search or enter an address"), x + 43f, search.y + 17f, 14f, colors.muted)
        if (width > 320f) ui.text("Ctrl+L", search.right - 62f, search.y + 18f, 12f, colors.muted)
        ui.hits += search to edit
        val entries = (BrowserLibrary.entries(false) + BrowserLibrary.entries(true)).distinctBy { it.key }
        val count = minOf((width / 96f).toInt(), entries.size)
        if (count < 1 || y + 188f > view.bottom) return
        val left = x + (width - count * 96f) / 2f
        for ((i, entry) in entries.take(count).withIndex()) {
            val cx = left + i * 96f + 48f
            val hit = LayoutBounds(cx - 46f, y + 110f, 92f, 78f)
            if (ui.hover(hit)) ui.card(hit, colors.hover, 12f)
            ui.card(LayoutBounds(cx - 20f, hit.y + 6f, 40f, 40f), colors.panel, 10f)
            if (!BrowserFavicons.draw(ui, entry.key, cx, hit.y + 26f, 22f)) nav.icon(BrowserIcon.SITE, cx, hit.y + 26f, colors.accent)
            val label = ui.trim(host(entry.key), 84f, 12f)
            ui.text(label, cx - ui.width(label, 12f) / 2f, hit.y + 55f, 12f, colors.ink)
            ui.tip(hit, entry.value.take(90))
            ui.hits += hit to { Browser.navigate(entry.key) }
        }
    }

    companion object {
        var bookmarksBar = false
    }
}
