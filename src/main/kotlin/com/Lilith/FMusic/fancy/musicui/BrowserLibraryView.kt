package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Theme
import java.net.URLDecoder

/** Local filter for bookmarks and session history. Its lifetime and keyboard focus follow the library. */
internal class BrowserLibraryView(private val ui: Ui, private val nav: BrowserNavigation, val history: Boolean) {
    val input = TextField(ui, 256)
    private val query get() = input.text
    private var first = 0
    private var count = 1
    private var highlight = -1
    private var source: List<Map.Entry<String, String>>? = null
    private var matches = emptyList<Map.Entry<String, String>>()

    private fun results(): List<Map.Entry<String, String>> {
        val entries = BrowserLibrary.entries(history)
        if (entries !== source) {
            source = entries
            val term = query.trim()
            matches = if (term.isEmpty()) entries else entries.filter { (url, title) ->
                title.contains(term, true) || url.contains(term, true) ||
                    '%' in url && decoded(url).contains(term, true)
            }
        }
        return matches
    }

    private fun decoded(url: String): String = try {
        URLDecoder.decode(url.replace("+", "%2B"), "UTF-8")
    } catch (_: IllegalArgumentException) { url }

    private fun changed() {
        source = null
        first = 0
        highlight = -1
    }

    private fun clear() {
        input.reset()
        changed()
    }

    private fun go(url: String) {
        nav.hide()
        Browser.navigate(url)
    }

    private fun move(delta: Int) {
        first = (first + delta).coerceIn(0, (results().size - count).coerceAtLeast(0))
        highlight = -1
    }

    fun scroll(amount: Int) = move(if (amount > 0) -3 else 3)

    fun keyTyped(ch: Char, key: Int, ctrl: Boolean, shift: Boolean): Boolean {
        val platform = FancyClient.platform
        when {
            key == Keys.ESCAPE -> if (query.isEmpty()) nav.hide() else clear()
            ctrl && key == Keys.F -> input.selectAll()
            platform.isKeyDown(56) || platform.isKeyDown(Keys.RIGHT_ALT) -> return false
            key == Keys.RETURN || key == Keys.NUMPADENTER -> {
                results().getOrNull(if (highlight < 0) first else highlight)?.let { go(it.key) }
            }
            key == Keys.PRIOR -> move(-count)
            key == Keys.NEXT -> move(count)
            key == Keys.UP || key == Keys.DOWN -> {
                val last = results().lastIndex
                if (last >= 0) {
                    highlight = when {
                        highlight < 0 -> first
                        key == Keys.UP -> highlight - 1
                        else -> highlight + 1
                    }.coerceIn(0, last)
                    first = first.coerceIn(highlight - count + 1, highlight)
                }
            }
            else -> {
                val previous = query
                if (!input.key(ch, key, ctrl, shift)) return false
                if (previous != query) changed()
            }
        }
        return true
    }

    private fun button(box: LayoutBounds, label: String, hint: String, selected: Boolean = false,
                       enabled: Boolean = true, shortcut: String? = null, action: () -> Unit) {
        if (selected || enabled && ui.hover(box)) ui.card(box, ui.colors.hover, 6f)
        val color = when {
            !enabled -> ui.colors.disabled
            selected || ui.hover(box) -> RED
            else -> ui.colors.secondary
        }
        val value = I18n.text(label)
        val cx = box.x + box.width / 2f
        val cy = box.y + box.height / 2f
        if (value.length == 1) ui.icon(value, cx, cy, 14f, color)
        else ui.text(value, cx - ui.width(value, 11f) / 2f, cy - 5.5f, 11f, color)
        if (enabled) ui.hits += box to action
        ui.tip(box, I18n.text(hint), shortcut)
    }

    private fun drawSearch(field: LayoutBounds) {
        val colors = nav.colors
        ui.ctx.drawShape(field, ShapeStyle(colors.panel, 8f, 1.4f, colors.accent))
        nav.icon(BrowserIcon.SEARCH, field.x + 16f, field.y + 15f, colors.muted)
        ui.hits += field to { input.press(); highlight = -1 }
        val width = field.width - 64f
        input.drawBrowser(LayoutBounds(field.x + 30f, field.y, width, field.height), colors,
            ui.trim(I18n.text("Search by title or URL"), width, 12f))
        if (query.isNotEmpty()) nav.control(LayoutBounds(field.right - 28f, field.y + 3f, 24f, 24f),
            BrowserIcon.CLOSE, "Clear search", action = ::clear)
    }

    fun draw(view: LayoutBounds) {
        val entries = results()
        count = ((view.height - 102f) / 39f).toInt().coerceAtLeast(1)
        val maximum = (entries.size - count).coerceAtLeast(0)
        first = first.coerceIn(0, maximum)
        if (highlight !in entries.indices) highlight = -1
        val x = view.x
        val title = I18n.text(if (history) "Session history" else "Bookmarks")
        val right = view.right - 30f
        val suffix = if (query.isBlank()) "" else " / " + BrowserLibrary.entries(history).size
        ui.text("$title  ·  " + entries.size + suffix, x, view.y + 6f, 14f, ui.colors.text, Theme.FONT_SEMIBOLD)
        button(LayoutBounds(right, view.y, 30f, 24f), "×", "Back") { nav.hide() }
        if (history && query.isBlank() && (entries.isNotEmpty() || BrowserTabStore.closed.isNotEmpty())) {
            button(LayoutBounds(right - 58f, view.y, 56f, 24f), "Clear", "Clear session history") {
                BrowserLibrary.clearHistory()
            }
        }
        drawSearch(LayoutBounds(x, view.y + 30f, view.width, 30f))
        if (entries.isEmpty()) {
            val hint = when {
                query.isNotBlank() -> if (history) "No matching history" else "No matching bookmarks"
                history -> "No pages visited this session"
                else -> "Press Ctrl+D to bookmark the current page"
            }
            ui.text(ui.trim(I18n.text(hint), view.width, 12f), x, view.y + 78f, 12f, ui.colors.secondary)
            return
        }
        var y = view.y + 68f
        for (index in first until minOf(first + count, entries.size)) {
            val (url, titleText) = entries[index]
            val row = LayoutBounds(x, y, view.width, 36f)
            val star = LayoutBounds(view.right - if (history) 64f else 32f, y + 3f, 28f, 30f)
            val content = row.copy(width = star.x - x)
            ui.card(row, if (index == highlight || ui.hover(content)) ui.colors.hover else ui.colors.card, 7f)
            val width = (content.width - 20f).coerceAtLeast(0f)
            ui.text(ui.trim(titleText.ifBlank { url.take(128) }, width, 12f), x + 10f, y + 4f, 12f, ui.colors.text)
            ui.text(ui.trim(url.take(150), width, 10f), x + 10f, y + 21f, 10f, ui.colors.secondary)
            ui.hits += content to { go(url) }
            val saved = BrowserLibrary.contains(url)
            button(star, if (saved) "★" else "☆", if (saved) "Remove bookmark" else "Bookmark this address", saved) {
                BrowserLibrary.toggle(url, titleText)
            }
            if (history) button(LayoutBounds(view.right - 32f, y + 3f, 28f, 30f), "×", "Remove from history") {
                BrowserLibrary.removeHistory(url)
                highlight = -1
            }
            y += 39f
        }
        if (maximum > 0) {
            val range = (first + 1).toString() + "–" + minOf(first + count, entries.size) + " / " + entries.size
            ui.text(range, x, y + 6f, 11f, ui.colors.secondary)
            button(LayoutBounds(right - 34f, y, 30f, 24f), "←", "Previous page", enabled = first > 0, shortcut = "PgUp") { move(-count) }
            button(LayoutBounds(right, y, 30f, 24f), "→", "Next page", enabled = first < maximum, shortcut = "PgDn") { move(count) }
        }
    }
}
