package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.browser.BrowserContext
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShadowStyle
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Vec2
import com.Lilith.FMusic.fancy.utils.Color

/** Chromium decides if a context menu exists. Web editors retain focus until an action is chosen. */
internal class BrowserContextMenu(private val ui: Ui, private val nav: BrowserNavigation) {
    private val hits = mutableListOf<Hit>()
    private var displayed: BrowserContext? = null

    fun dismiss(): Boolean {
        val menu = Browser.context ?: return false
        Browser.finishContext(menu)
        return true
    }

    fun press(button: Int): Boolean {
        val menu = Browser.context ?: return false
        val action = if (button == 0 && menu === displayed) hits.firstOrNull { it.first.contains(ui.mx, ui.my) } else null
        if (action == null) dismiss() else action.second()
        return true
    }

    fun draw(area: LayoutBounds, window: LayoutBounds = area) {
        val menu = Browser.context ?: return
        if (System.nanoTime() >= menu.expires || area.width < 1f || area.height < 1f) {
            Browser.finishContext(menu)
            return
        }
        displayed = menu
        hits.clear()
        val c = nav.colors
        val flags = menu.flags
        val link = menu.link
        val rows = 4 + (if (link != null) 2 else 0) + Integer.bitCount(flags and 79)
        val width = 228f
        val height = rows * 27f + 12f
        val x = (area.x + menu.x * area.width / Browser.width).coerceIn(window.x + 5f, window.right - width - 5f)
        val y = (area.y + menu.y * area.height / Browser.height).coerceIn(window.y + 5f, window.bottom - height - 5f)
        ui.ctx.popTransform()
        try { ui.mt.flush(ui.scale) } finally { ui.ctx.pushScale(ui.scale, ui.scale, 1f) }
        ui.beginTips()
        ui.ctx.drawShape(LayoutBounds(x, y, width, height), ShapeStyle(c.panel, 8f, 1f, c.border,
            ShadowStyle(Color(0f, 0f, 0f, 0.18f), 12f, Vec2(1f, -3f), outside = true)))
        var top = y + 6f
        fun row(label: String, key: String = "", enabled: Boolean = true, command: String = "cancel", run: () -> Unit = {}) {
            val box = LayoutBounds(x + 5f, top, width - 10f, 27f)
            if (enabled) {
                if (ui.hover(box)) ui.card(box, c.hover, 5f)
                hits += box to { if (Browser.finishContext(menu, command)) run() }
            }
            ui.text(I18n.text(label), x + 14f, top + 8f, 12f, if (enabled) c.ink else c.disabled)
            ui.text(key, x + width - 14f - ui.width(key, 11f), top + 8f, 11f, c.muted)
            top += box.height
        }
        val room = Browser.canOpenTabs && Browser.tabs.size < 8
        if (link != null) {
            row("Open link in new tab", enabled = room) { Browser.openTabs(listOf(link)) }
            row("Copy link address") { FancyClient.platform.clipboard = link }
        }
        if (flags and 1 != 0) row("Cut", "Ctrl+X", command = "cut")
        if (flags and 2 != 0) row("Copy", "Ctrl+C", command = "copy")
        if (flags and 4 != 0) row("Paste", "Ctrl+V", command = "paste")
        if (flags and 8 != 0) row("Select all", "Ctrl+A", command = "selectAll")
        if (flags and 64 != 0) row("Search Bing for selection", enabled = room, command = "search")
        row("Back", "Alt+←", flags and 16 != 0, run = Browser::back)
        row("Forward", "Alt+→", flags and 32 != 0, run = Browser::forward)
        row("Reload", "F5", run = Browser::reload)
        row("Copy URL") { FancyClient.platform.clipboard = Browser.url }
    }
}
