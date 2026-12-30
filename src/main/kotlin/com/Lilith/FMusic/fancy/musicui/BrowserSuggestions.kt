package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.browser.BrowserAddress
import com.Lilith.FMusic.fancy.browser.BrowserFavicons
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.browser.BrowserSearchHints
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.module.values.BooleanValue
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShadowStyle
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.ui.Vec2
import com.Lilith.FMusic.fancy.utils.Color
import java.net.URI
import java.net.URLDecoder

/** Suggestions never replace the typed draft. Only a click or Enter can navigate. */
internal class BrowserSuggestions(private val ui: Ui, private val nav: BrowserNavigation, private val online: BooleanValue) {
    private enum class Source(val label: String, val icon: BrowserIcon) {
        ALL("Filter suggestions", BrowserIcon.SEARCH),
        HISTORY("Browsing history", BrowserIcon.HISTORY),
        FAVORITES("Favorites", BrowserIcon.STAR),
        TABS("Browser tabs", BrowserIcon.WORKSPACE)
    }

    private data class Entry(val url: String, val title: String, val icon: BrowserIcon, val tab: Int? = null,
                             val term: Boolean = false, val completion: String = "")
    private val hints = BrowserSearchHints()
    private val controls = mutableListOf<Hit>()
    private var entries = emptyList<Entry>()
    private var source = Source.ALL
    private var query = ""
    private var searchOnly = false
    private var allowInline = false
    private var allowNetwork = false
    private var remote = emptyList<String>()
    private var index = -1
    private var first = 0
    private var visible = 0
    private var navigating = false
    var bounds: LayoutBounds? = null
        private set
    var open = false
        private set
    val completion get() = if (open && index == 0 && allowInline) entries.firstOrNull()?.completion.orEmpty() else ""
    val preview get() = if (!navigating) null else entries.getOrNull(index)?.let { if (it.term) it.title else it.url }
    internal val remoteCount get() = remote.size
    internal fun controlBounds(index: Int) = controls[index].first

    fun drawIcon(x: Float, y: Float, size: Float, address: Boolean = false, position: Int = index) {
        val entry = entries.getOrNull(position)
        if (entry != null && !entry.term) {
            if (BrowserFavicons.draw(ui, entry.url, x, y, size)) return
            if (entry.url.startsWith("https://www.bilibili.com/")) {
                nav.icon(BrowserIcon.TV, x, y, Color.fromRGB(0x00A1D6))
                return
            }
        }
        val icon = entry?.icon ?: BrowserIcon.SEARCH
        nav.icon(icon, x, y, if (!address && icon == BrowserIcon.SITE) nav.colors.accent else nav.colors.muted)
    }

    fun hide() {
        hints.update(null)
        entries = emptyList()
        controls.clear()
        remote = emptyList()
        source = Source.ALL
        query = ""
        open = false
        navigating = false
        index = -1
        first = 0
        bounds = null
    }

    fun update(input: String, search: Boolean, inline: Boolean = false, network: Boolean = false) {
        if (input.length > 256) return hide()
        open = true
        query = input.trim()
        searchOnly = search
        // A complete address (including localhost, IPs and explicit dotted names) is always authoritative.
        allowInline = inline && input == query && !search && domainPrefix.matches(query) &&
            !query.equals("localhost", true)
        allowNetwork = network
        refresh()
    }

    private fun refresh() {
        index = -1
        first = 0
        navigating = false
        remote = emptyList()
        hints.update(query.takeIf { allowNetwork && online.get() && source == Source.ALL })
        rebuild()
    }

    private fun searchEntry(term: String, icon: BrowserIcon = BrowserIcon.SEARCH) =
        Entry(BrowserAddress.search(term), term, icon, term = true)

    // History may include a search results page. Show its decoded query as a search, not an opaque URL.
    private fun searchTerm(url: String): String? {
        if (!url.startsWith("https://www.bing.com/search?") && !url.startsWith("https://cn.bing.com/search?")) return null
        val q = url.substringAfter('?').split('&').firstOrNull { it.startsWith("q=") } ?: return null
        return runCatching { URLDecoder.decode(q.drop(2), "UTF-8") }.getOrNull()
            ?.takeIf { it.length in 1..128 && it.none(Char::isISOControl) }
    }

    private fun rebuild() {
        val pages = mutableListOf<Entry>()
        val terms = mutableListOf<Entry>()
        val all = source == Source.ALL
        val seen = hashSetOf<String>()
        val q = query
        fun add(url: String, title: String, kind: Source, tab: Int? = null) {
            if (url.isEmpty() || url == "about:blank" || !url.startsWith("http") || url in seen) return
            val text = url.substringAfter("://").removePrefix("www.")
            val term = if (kind == Source.HISTORY) searchTerm(url) else null
            if (q.isNotEmpty() && !title.contains(q, true) && !text.contains(q, true) &&
                term?.contains(q, true) != true && !url.startsWith(q, true)) return
            if (BrowserAddress.resolve(url) != url) return
            seen += url
            if (term != null && (q.isEmpty() || term.contains(q, true))) {
                terms += searchEntry(term, BrowserIcon.HISTORY)
                return
            }
            pages += Entry(url, title.ifBlank { text.substringBefore('/').take(96) },
                if (kind == Source.ALL) BrowserIcon.SITE else kind.icon, tab)
        }
        if (all || source == Source.HISTORY) for ((url, title) in BrowserLibrary.entries(true)) add(url, title, Source.HISTORY)
        if (all || source == Source.FAVORITES) for ((url, title) in BrowserLibrary.entries(false)) add(url, title, Source.FAVORITES)
        if (all || source == Source.TABS) for (tab in BrowserTabStore.tabs()) {
            add(BrowserTabStore.url(tab), nav.caption(tab), Source.TABS, tab.id)
        }
        if (all && !searchOnly) for ((url, title) in sites) add(url, title, Source.ALL)
        fun host(e: Entry) = URI(e.url).host.orEmpty().removePrefix("www.")
        val sorted = if (q.isEmpty()) pages else pages.sortedBy {
            when {
                host(it).startsWith(q, true) -> 0
                it.title.startsWith(q, true) -> 1
                else -> 2
            }
        }
        val list = mutableListOf<Entry>()
        // Complete just the host. Never append paths, credentials or query parameters from a prior visit.
        if (all && allowInline) {
            val best = sorted.firstOrNull {
                val uri = URI(it.url)
                uri.scheme == "https" && uri.rawAuthority == uri.host && '.' in host(it) && host(it).startsWith(q, true)
            }
            if (best != null) {
                val domain = host(best)
                val root = "https://" + URI(best.url).host + "/"
                val label = if (root == best.url) best.title else domain
                list += Entry(root, label, BrowserIcon.SITE, completion = q + domain.drop(q.length))
            }
        }
        if (all && q.isNotEmpty() && BrowserAddress.resolve(q) != null) {
            val resolved = BrowserAddress.resolve(q)
            if (!searchOnly && resolved != null && resolved != BrowserAddress.search(q)) {
                list += Entry(resolved, q, BrowserIcon.SITE)
            }
            list += searchEntry(q)
        }
        list += terms.take(3)
        list += remote.take(5).map { searchEntry(it) }
        list += sorted
        list += terms.drop(3)
        entries = list.distinctBy { if (it.term) it.url else it.url.removeSuffix("/") }.take(32)
        if (entries.firstOrNull()?.completion?.isNotEmpty() == true) index = 0
    }

    fun cancelCompletion(): Boolean {
        if (completion.isEmpty() || completion == query) return false
        allowInline = false
        refresh()
        return true
    }

    fun move(direction: Int) {
        if (entries.isEmpty()) return
        navigating = true
        allowInline = false
        index = when (val next = index + direction) {
            -2 -> entries.lastIndex
            entries.size -> -1
            else -> next
        }
        if (index < 0) first = 0
    }

    fun activate(visit: (String) -> Unit, switch: (Int) -> Unit): Boolean {
        val row = entries.getOrNull(index) ?: return source != Source.ALL
        if (row.tab == null) visit(row.url) else if (Browser.tabs.any { it.id == row.tab }) switch(row.tab)
        return true
    }

    fun layout(field: LayoutBounds, page: LayoutBounds) {
        val next = hints.results(query)
        if (!navigating && next != remote) {
            remote = next
            rebuild()
        }
        val y = field.bottom + 1f
        val limit = ((page.bottom - y - FOOTER - 10f) / ROW).toInt().coerceIn(1, 9)
        visible = minOf(entries.size, limit)
        if (index >= 0) first = first.coerceIn(index - visible + 1, index)
        first = first.coerceIn(0, entries.size - visible)
        val width = field.width.coerceAtLeast(465f).coerceAtMost(page.width - 12f)
        bounds = LayoutBounds(minOf(field.x, page.right - width - 6f), y, width, 6f + maxOf(1, visible) * ROW + FOOTER)
    }

    fun click(button: Int, visit: (String) -> Unit, switch: (Int) -> Unit): Boolean {
        val box = bounds ?: return false
        if (!box.contains(ui.mx, ui.my)) return false
        if (button == 0) {
            val action = controls.firstOrNull { it.first.contains(ui.mx, ui.my) }
            if (action != null) action.second() else {
                val pos = ((ui.my - box.y - 3f) / ROW).toInt()
                if (pos in 0 until visible) {
                    index = first + pos
                    activate(visit, switch)
                }
            }
        }
        return true
    }

    fun draw() {
        val box = bounds ?: return
        ui.ctx.popTransform()
        try { ui.mt.flush(ui.scale) } finally { ui.ctx.pushScale(ui.scale, ui.scale, 1f) }
        val c = nav.colors
        ui.ctx.drawShape(box, ShapeStyle(c.panel, 9f, 1f, c.border,
            ShadowStyle(Color(0f, 0f, 0f, 0.16f), 13f, Vec2(0f, -4f), outside = true)))
        for (i in 0 until visible) {
            val entry = entries[first + i]
            val row = LayoutBounds(box.x + 1f, box.y + 3f + i * ROW, box.width - 2f, ROW)
            val active = first + i == index
            if (active || ui.hover(row)) ui.card(row, if (active) c.hover else c.hover.copy(a = 0.55f), 0f)
            if (active) ui.card(LayoutBounds(row.x, row.y, 3f, ROW), c.accent, 0f)
            val cy = row.y + ROW / 2f
            drawIcon(row.x + 20f, cy, 16f, position = first + i)
            val x = row.x + 40f
            val y = cy - 5.5f
            val suffix = when {
                entry.tab != null -> I18n.text("Switch to tab")
                entry.term -> if (entry.title == query) I18n.text("Search with Bing") else ""
                else -> entry.url.substringAfter("://").removePrefix("www.").removeSuffix("/").take(160)
            }
            val available = row.width - 58f
            val maxTitle = if (suffix.isEmpty()) available else available - minOf(available * 0.45f, ui.width(suffix, 12f) + 16f)
            val label = ui.trim(entry.title.take(160), maxTitle, 12.5f)
            val match = label.indexOf(query, ignoreCase = true)
            if (match < 0 || query.isEmpty()) ui.text(label, x, y, 12.5f, c.ink)
            else {
                val prefix = label.take(match)
                val matched = label.substring(match, match + query.length)
                val left = x + ui.width(prefix, 12.5f)
                ui.text(prefix, x, y, 12.5f, c.ink)
                ui.text(matched, left, y, 12.5f, c.ink, Theme.FONT_SEMIBOLD)
                ui.text(label.drop(match + query.length), left + ui.width(matched, 12.5f, Theme.FONT_SEMIBOLD), y, 12.5f, c.ink)
            }
            if (suffix.isNotEmpty()) {
                val sx = x + ui.width(label, 12.5f) + 5f
                ui.text(ui.trim("–  " + suffix, (row.right - sx - 12f).coerceAtLeast(1f), 12f), sx, y, 12f, c.accent)
            }
        }
        if (entries.isEmpty()) ui.text(I18n.text("No matching suggestions"), box.x + 16f, box.y + 15f, 12f, c.muted)
        if (entries.size > visible) {
            val h = visible * ROW
            ui.card(LayoutBounds(box.right - 5f, box.y + 3f + h * first / entries.size, 2f, h * visible / entries.size), c.divider, 1f)
        }
        footer(box)
    }

    private fun footer(box: LayoutBounds) {
        controls.clear()
        val c = nav.colors
        val top = box.bottom - FOOTER
        ui.card(LayoutBounds(box.x + 12f, top, box.width - 24f, 1f), c.border, 0f)
        var x = box.x + 10f
        val compact = box.width < 540f
        if (!compact) {
            val label = I18n.text("Filter suggestions")
            ui.text(label, x + 5f, top + 14f, 11.5f, c.muted)
            x += ui.width(label, 11.5f) + 16f
        }
        for (s in listOf(Source.HISTORY, Source.FAVORITES, Source.TABS)) {
            val label = I18n.text(s.label)
            val button = LayoutBounds(x, top + 5f, 36f + ui.width(label, 11.5f), 27f)
            val active = s == source
            if (active || ui.hover(button)) ui.card(button, if (active) c.pressed else c.hover, 6f)
            nav.icon(s.icon, x + 15f, top + 18.5f, if (active) c.accent else c.muted)
            ui.text(label, x + 28f, top + 14f, 11.5f, if (active) c.accent else c.ink)
            controls += button to { source = if (active) Source.ALL else s; refresh() }
            x = button.right + 4f
        }
        val enabled = online.get()
        val label = I18n.text(if (enabled) "Bing hints on" else "Bing hints off")
        val width = ui.width(label, 11.5f) + 37f
        val button = LayoutBounds(box.right - width - 8f, top + 5f, width, 27f)
        if (ui.hover(button)) ui.card(button, c.hover, 6f)
        ui.text(label, button.x + 4f, top + 14f, 11.5f, if (enabled) c.accent else c.muted)
        ui.card(LayoutBounds(button.right - 25f, top + 8f + 5f, 21f, 11f), if (enabled) c.accent else c.divider, 6f)
        ui.card(LayoutBounds(button.right - (if (enabled) 13f else 23f), top + 15f, 7f, 7f), Color.WHITE, 4f)
        ui.tip(button, I18n.text("Send typed search prefixes to Bing for suggestions"), above = true)
        controls += button to { online.toggle(); refresh() }
    }

    private companion object {
        const val ROW = 36f
        const val FOOTER = 38f
        val domainPrefix = Regex("[a-zA-Z][a-zA-Z0-9-]*")
        val sites = listOf("https://www.bilibili.com/" to "哔哩哔哩 · bilibili",
            "https://www.bing.com/" to "Bing", "https://github.com/" to "GitHub",
            "https://www.minecraft.net/" to "Minecraft", "https://minecraft.wiki/" to "Minecraft Wiki")
    }
}
