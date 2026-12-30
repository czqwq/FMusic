package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.browser.BrowserTab
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShadowStyle
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.ui.Vec2
import com.Lilith.FMusic.fancy.utils.Color

/** Owns its hits because the menu covers the address bar as well as a portion of the website. */
internal class BrowserTabPicker(private val ui: Ui, private val nav: BrowserNavigation) {
    private enum class Mode { TABS, SORT, WORKSPACES }
    private data class Row(
        val title: String,
        val tab: BrowserTab? = null,
        val recent: BrowserTabStore.Closed? = null,
        val urls: List<String>? = null,
        val section: Boolean = false,
        val action: () -> Unit,
    )

    private val colors get() = nav.colors
    private val hits = mutableListOf<Hit>()
    private val middle = mutableListOf<Hit>()
    private var mode = Mode.TABS
    private var bounds = LayoutBounds()
    val input = TextField(ui, 128)
    private val text get() = input.text
    private var first = 0
    private var highlight = -1
    private var rows = emptyList<Row>()
    private var expandOpen = true
    private var expandRecent = true
    private var pendingDelete = ""
    var warning = ""
    var open = false
        private set
    var textFocused = false
        private set

    fun show(search: Boolean) {
        open = true
        expandOpen = search || BrowserTabStore.closed.isEmpty()
        expandRecent = true
        switch(Mode.TABS)
    }

    private fun switch(next: Mode) {
        mode = next
        input.reset(limit = if (next == Mode.WORKSPACES) 48 else 128)
        warning = ""
        pendingDelete = ""
        textFocused = next != Mode.SORT
        first = 0
        highlight = -1
        rows = emptyList()
        hits.clear()
        middle.clear()
        if (next == Mode.WORKSPACES) BrowserTabStore.load()
    }

    fun hide() {
        open = false
        textFocused = false
        input.cancel()
        rows = emptyList()
        hits.clear()
        middle.clear()
    }

    fun mouseDown(button: Int) {
        if (!bounds.contains(ui.mx, ui.my)) {
            hide()
            return
        }
        if (button != 0 && button != 2) return
        val targets = if (button == 2) middle else hits
        targets.firstOrNull { it.first.contains(ui.mx, ui.my) }?.second?.invoke()
    }

    fun scroll(amount: Int) {
        first = (first + if (amount > 0) -3 else 3).coerceAtLeast(0)
        highlight = -1
    }

    private fun save() {
        val name = text.trim()
        if (name.isEmpty()) { textFocused = true; return }
        warning = BrowserTabStore.save(name)
        if (warning.isEmpty()) {
            input.reset()
            first = 0
            pendingDelete = ""
        }
    }

    fun keyTyped(ch: Char, key: Int, ctrl: Boolean, shift: Boolean): Boolean {
        when {
            key == Keys.ESCAPE -> if (mode == Mode.TABS) hide() else switch(Mode.TABS)
            ctrl && key in listOf(Keys.L, Keys.TAB, 20, 17, 35, 32) -> return false
            key == Keys.UP || key == Keys.DOWN -> {
                rows = currentRows()
                val choices = rows.indices.filterNot { rows[it].section }
                if (choices.isNotEmpty()) {
                    val pos = choices.indexOf(highlight)
                    val index = if (key == Keys.DOWN) (pos + 1) % choices.size
                        else if (pos <= 0) choices.lastIndex else pos - 1
                    highlight = choices[index]
                }
            }
            key == Keys.RETURN || key == Keys.NUMPADENTER -> {
                // Multiple text events and Enter can be received before another frame is drawn.
                rows = currentRows()
                if (mode == Mode.WORKSPACES && highlight < 0) save()
                else (rows.getOrNull(highlight) ?: rows.firstOrNull { !it.section })?.action?.invoke()
            }
            !textFocused -> return true
            else -> {
                val previous = text
                input.key(ch, key, ctrl, shift)
                if (previous != text) {
                    first = 0
                    highlight = -1
                    warning = ""
                    pendingDelete = ""
                }
            }
        }
        return true
    }

    private fun currentRows(): List<Row> {
        if (mode == Mode.WORKSPACES) return BrowserTabStore.workspaces.map { (name, urls) ->
            Row(name, urls = urls) { nav.openPages(urls) }
        }
        val result = mutableListOf<Row>()
        val query = text.trim()
        fun matches(tab: BrowserTab) = query.isEmpty() || tab.title.contains(query, true) || tab.url.contains(query, true)
        val active = BrowserTabStore.tabs().filter(::matches)
        val recent = BrowserTabStore.closed.filter { matches(it.tab) }
        if (mode == Mode.SORT || query.isEmpty() || active.isNotEmpty()) {
            if (mode == Mode.TABS) result += Row("Open tabs", section = true) { expandOpen = !expandOpen }
            if (expandOpen || query.isNotEmpty() || mode == Mode.SORT) {
                for (tab in active) result += Row(nav.caption(tab), tab) { nav.select(tab.id) }
            }
        }
        if (mode == Mode.TABS && (query.isEmpty() || recent.isNotEmpty())) {
            result += Row("Recently closed", section = true) { expandRecent = !expandRecent }
            if (expandRecent || query.isNotEmpty()) {
                for (entry in recent) result += Row(nav.caption(entry.tab), entry.tab, entry) { nav.restore(entry) }
            }
        }
        return result
    }

    private fun command(y: Float, type: BrowserIcon, label: String, selected: Boolean = false, action: () -> Unit) {
        val box = LayoutBounds(bounds.x + 5f, y, bounds.width - 10f, 31f)
        if (ui.hover(box)) ui.card(box, colors.hover, 5f)
        nav.icon(type, box.x + 20f, box.y + 15f, if (selected) colors.accent else colors.ink)
        ui.text(I18n.text(label), box.x + 39f, y + 10f, 13f, colors.ink)
        if (selected) nav.icon(BrowserIcon.CHECK, box.right - 18f, box.y + 15f, colors.accent)
        hits += box to action
    }

    private fun entry(y: Float, workspace: Boolean) {
        val field = LayoutBounds(bounds.x + 10f, y, bounds.width - if (workspace) 84f else 20f, 30f)
        ui.ctx.drawShape(field, ShapeStyle(colors.panel, 8f, if (textFocused) 1.8f else 1f,
            if (textFocused) colors.accent else colors.border))
        hits += field to { textFocused = true; input.press(); highlight = -1 }
        nav.icon(if (workspace) BrowserIcon.WORKSPACE else BrowserIcon.SEARCH, field.x + 15f, y + 15f, colors.ink)
        val x = field.x + 27f
        var width = field.right - x - 8f
        if (!workspace && text.isEmpty() && field.width > 242f) {
            val key = "Ctrl+Shift+A"
            val length = ui.width(key, 11f)
            ui.text(key, field.right - length - 9f, y + 10f, 11f, colors.muted)
            width -= length + 8f
        }
        val hint = I18n.text(if (workspace) "Workspace name" else "Search tabs")
        input.drawBrowser(LayoutBounds(x, y, width, field.height), colors, ui.trim(hint, width, 12f), textFocused)
        if (workspace) {
            val save = LayoutBounds(field.right + 7f, y, 57f, 30f)
            val enabled = text.isNotBlank()
            ui.card(save, if (enabled) colors.accent else colors.hover, 7f)
            val label = I18n.text(if (BrowserTabStore.contains(text.trim())) "Update" else "Save")
            ui.text(label, save.x + (save.width - ui.width(label, 12f)) / 2f, y + 10f, 12f, if (enabled) colors.panel else colors.disabled)
            if (enabled) hits += save to ::save
            ui.tip(save, I18n.text("Save open tabs"))
        }
    }

    private fun elapsed(whenClosed: Long): String {
        val minutes = (System.currentTimeMillis() - whenClosed).coerceAtLeast(0L) / 60000L
        return when {
            minutes == 0L -> I18n.text("Just now")
            minutes < 60L -> I18n.format("%s min ago", minutes)
            else -> I18n.format("%s h ago", minutes / 60L)
        }
    }

    private fun drawRow(row: Row, box: LayoutBounds, selected: Boolean) {
        val cy = box.y + box.height / 2f
        val hovering = ui.hover(box)
        if (hovering || selected) ui.card(box, colors.hover, 6f)
        if (row.section) {
            val expanded = if (row.title == "Open tabs") expandOpen else expandRecent
            ui.text(I18n.text(row.title), box.x + 11f, cy - 5f, 11.5f, colors.muted, Theme.FONT_SEMIBOLD)
            if (text.isBlank()) {
                nav.icon(if (expanded) BrowserIcon.UP else BrowserIcon.TABS, box.right - 18f, cy, colors.ink)
                hits += box to row.action
            }
            return
        }
        val tab = row.tab
        val recent = row.recent
        val urls = row.urls
        val active = tab != null && recent == null && tab.id == Browser.activeTabId
        val badge = LayoutBounds(box.x + 5f, cy - 15f, 30f, 30f)
        ui.card(badge, if (active) colors.pressed else colors.border.copy(a = 0.62f), 7f)
        if (tab != null) nav.favicon(tab, badge.x + 15f, cy, recent != null)
        else nav.icon(BrowserIcon.WORKSPACE, badge.x + 15f, cy, colors.ink)
        val x = box.x + 44f
        val right = LayoutBounds(box.right - 29f, cy - 12f, 24f, 24f)
        val hasClose = recent == null && (hovering || urls != null)
        val width = (if (hasClose) right.x else box.right - 7f) - x
        val secondary = if (tab == null) I18n.format("%s tabs", urls?.size ?: 0) else
            BrowserTabStore.domain(tab.url).take(80).ifEmpty { I18n.text("New tab") } +
                if (recent != null) "   |   " + elapsed(recent.at) else ""
        ui.text(ui.trim(row.title.take(88), width, 12f), x, cy - 12f, 12f, if (active) colors.accent else colors.ink)
        ui.text(ui.trim(secondary, width, 10f), x, cy + 4f, 10f, colors.muted)
        if (hasClose) {
            val confirm = urls != null && pendingDelete == row.title
            if (ui.hover(right)) ui.card(right, colors.pressed, 6f)
            nav.icon(if (confirm) BrowserIcon.CHECK else BrowserIcon.CLOSE, right.x + 12f, cy,
                if (confirm) RED else colors.muted)
            ui.tip(right, I18n.text(if (urls == null) "Close tab" else "Delete workspace"))
            hits += right to {
                when {
                    tab != null -> nav.closeTab(tab.id)
                    confirm -> { BrowserTabStore.delete(row.title); pendingDelete = "" }
                    else -> pendingDelete = row.title
                }
            }
        }
        if (tab != null && recent == null) middle += box to { nav.closeTab(tab.id) }
        if (recent != null) ui.tip(box, I18n.text("Reopen closed tab"), if (recent === BrowserTabStore.closed.firstOrNull()) "Ctrl+Shift+T" else null)
        hits += box to row.action
    }

    fun draw(available: LayoutBounds) {
        hits.clear()
        middle.clear()
        val workspaces = mode == Mode.WORKSPACES
        rows = currentRows()
        val notice = warning.ifEmpty { if (workspaces) BrowserTabStore.error else "" }
        val empty = when {
            workspaces && rows.isEmpty() -> "No saved workspaces"
            rows.isEmpty() -> "No matching tabs"
            mode == Mode.TABS && text.isEmpty() && expandRecent && BrowserTabStore.closed.isEmpty() -> "No recently closed tabs"
            else -> ""
        }
        val header = when (mode) {
            Mode.TABS -> 165f
            Mode.SORT -> if (BrowserTabStore.hasCustom) 176f else 144f
            Mode.WORKSPACES -> 91f
        } + if (notice.isEmpty()) 0f else 24f
        val visible = ((available.height - header - 9f) / 40f).toInt().coerceIn(1, 11)
        val count = minOf(rows.size + if (empty.isNotEmpty()) 1 else 0, visible)
        bounds = LayoutBounds(available.x, available.y, minOf(316f, available.width), header + 6f + count * 40f)
        ui.ctx.drawShape(bounds, ShapeStyle(colors.panel, 6f, 0.75f, colors.border,
            ShadowStyle(Color(0f, 0f, 0f, 0.18f), 13f, Vec2(1f, -4f), outside = true)))
        val y = bounds.y + 7f
        when (mode) {
            Mode.TABS -> {
                command(y, BrowserIcon.VERTICAL, if (BrowserTabStore.vertical) "Turn off vertical tabs" else "Turn on vertical tabs") {
                    BrowserTabStore.vertical = !BrowserTabStore.vertical
                    hide()
                }
                command(y + 32f, BrowserIcon.ORGANIZE, "Organize tabs") { switch(Mode.SORT) }
                command(y + 64f, BrowserIcon.WORKSPACE, "Manage workspaces") { switch(Mode.WORKSPACES) }
                ui.crispLine(bounds.x + 8f, y + 105f, bounds.right - 8f, y + 105f, 1f, colors.border)
                entry(y + 119f, false)
            }
            Mode.SORT -> {
                command(y, BrowserIcon.BACK, "Organize tabs") { switch(Mode.TABS) }
                BrowserTabStore.Order.values().forEachIndexed { index, order ->
                    if (order == BrowserTabStore.Order.CUSTOM && !BrowserTabStore.hasCustom) return@forEachIndexed
                    val icon = when (order) {
                        BrowserTabStore.Order.SITE -> BrowserIcon.SITE
                        BrowserTabStore.Order.TITLE -> BrowserIcon.ORGANIZE
                        BrowserTabStore.Order.ORIGINAL -> BrowserIcon.HISTORY
                        BrowserTabStore.Order.CUSTOM -> BrowserIcon.VERTICAL
                    }
                    command(y + 34f + index * 32f, icon, order.label, BrowserTabStore.order == order) {
                        BrowserTabStore.order = order
                        first = 0
                        highlight = -1
                    }
                }
            }
            Mode.WORKSPACES -> {
                command(y, BrowserIcon.BACK, "Manage workspaces") { switch(Mode.TABS) }
                entry(y + 42f, true)
            }
        }
        if (notice.isNotEmpty()) ui.text(I18n.text(notice), bounds.x + 14f, bounds.y + header - 19f, 11.5f, RED)
        if (highlight >= rows.size) highlight = -1
        if (highlight >= 0) first = first.coerceIn(highlight - visible + 1, highlight)
        first = first.coerceIn(0, (rows.size - visible).coerceAtLeast(0))
        var top = bounds.y + header
        for (i in first until minOf(first + visible, rows.size)) {
            drawRow(rows[i], LayoutBounds(bounds.x + 6f, top, bounds.width - 12f, 39f), i == highlight)
            top += 40f
        }
        if (empty.isNotEmpty() && top < bounds.bottom - 10f) ui.text(I18n.text(empty), bounds.x + 17f, top + 8f, 11.5f, colors.muted)
        if (rows.size > visible) {
            val height = visible * 40f
            val thumb = height * visible / rows.size
            val offset = (height - thumb) * first / (rows.size - visible)
            ui.card(LayoutBounds(bounds.right - 4f, bounds.y + header + offset, 2f, thumb), colors.divider, 1f)
        }
    }
}
