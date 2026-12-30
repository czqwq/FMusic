package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.browser.BrowserFavicons
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.browser.BrowserTab
import com.Lilith.FMusic.fancy.browser.TabAudio
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.utils.Color
import kotlin.math.atan2
import kotlin.math.hypot

internal enum class BrowserIcon {
    TABS, CLOSE, NEW, LEFT, RIGHT, BACK, NEXT, RELOAD, STAR, SAVED, BOOKMARKS, HISTORY, MAXIMIZE, RESTORE,
    SOUND, MUTED, PIN, LOCK, SEARCH, SITE, TV, EMPTY, MINIMIZE, UP, VERTICAL, ORGANIZE, WORKSPACE, CHECK, TACK
}

internal class BrowserColors(private val dark: Boolean) {
    private fun color(light: Int, night: Int) = Color.fromRGB(if (dark) night else light)
    val strip = color(0xD4E3FC, 0x202B3B)
    val panel = color(0xFFFFFF, 0x303C4C)
    val ink = color(0x202932, 0xEDF3FD)
    val muted = color(0x4B5562, 0xC8D2DF)
    val disabled = color(0x929EAB, 0x8491A3)
    val border = color(0xCFD3D7, 0x576577)
    val divider = color(0x8B9AAF, 0x60718B)
    val hover = color(0xEAF1FC, 0x43536A)
    val pressed = color(0xD6E7FF, 0x304F78)
    val accent = color(0x1762C3, 0x93C3FF)
}

internal fun TextField.drawBrowser(
    box: LayoutBounds, colors: BrowserColors, placeholder: String, focused: Boolean = true,
    preview: String? = null, completion: String = "",
) = draw(box, placeholder, focused, colors.ink, colors.muted, colors.pressed, preview, completion)

/** The tab picker and address bar remain in the game UI, outside the browser texture. */
internal class BrowserNavigation(private val ui: Ui) {
    private val light = BrowserColors(false)
    private val dark = BrowserColors(true)
    val colors get() = if (ui.darkPlayer) dark else light
    private var libraryView: BrowserLibraryView? = null
        set(value) {
            field?.input?.cancel()
            field = value
        }
    private var tabStart = 0
    private var lastActive = -1
    private var lastVisible = 0
    private val picker = BrowserTabPicker(ui, this)
    private var pickerOrigin = LayoutBounds()
    private val actions = BrowserTabActions(ui, this)
    private var railFirst = 0
    private var railActive = -1
    private var railVisible = 0
    val picking get() = picker.open || actions.menuOpen
    val textFocused get() = library || picker.open && picker.textFocused
    val library get() = libraryView != null
    val open get() = library || picking
    val showHistory get() = libraryView?.history == true
    val showBookmarks get() = libraryView?.history == false

    fun hide() {
        actions.reset()
        libraryView = null
        picker.hide()
    }

    fun toggle(showHistory: Boolean) {
        actions.reset()
        picker.hide()
        libraryView = if (libraryView?.history == showHistory) null else BrowserLibraryView(ui, this, showHistory)
    }

    fun searchTabs() {
        actions.reset()
        libraryView = null
        picker.show(search = true)
    }

    fun reopen() {
        val recent = BrowserTabStore.closed.firstOrNull()
        if (recent == null) {
            searchTabs()
            picker.warning = "No recently closed tabs"
        } else restore(recent)
    }

    fun restore(recent: BrowserTabStore.Closed) {
        if (openPages(listOf(recent.tab.url))) BrowserTabStore.closed.remove(recent)
    }

    fun openPages(urls: List<String>): Boolean {
        if (Browser.ready && !Browser.canOpenTabs) {
            if (!picking) searchTabs()
            picker.warning = "Update your manual browser installation"
            return false
        }
        if (!Browser.openTabs(urls)) {
            if (!picking) searchTabs()
            picker.warning = "Not enough free tabs"
            return false
        }
        hide()
        return true
    }

    fun keyTyped(ch: Char, key: Int, ctrl: Boolean = FancyClient.platform.ctrlDown, shift: Boolean = false): Boolean =
        actions.keyTyped(key) || (libraryView?.keyTyped(ch, key, ctrl, shift) ?: (picker.open && picker.keyTyped(ch, key, ctrl, shift)))

    fun mouseDown(button: Int): Boolean {
        if (picker.open) {
            picker.mouseDown(button)
            return true
        }
        return actions.mouseDown(button)
    }

    fun mouseUp(button: Int) = actions.mouseUp(button)

    fun newTab() {
        if (Browser.tabs.size >= MAX_TABS || Browser.ready && !Browser.canUseTabs) {
            searchTabs()
            picker.warning = if (Browser.tabs.size >= MAX_TABS) "Tab limit reached" else "Update your manual browser installation"
            return
        }
        hide()
        Browser.newTab()
    }

    fun closeTab(id: Int) {
        hide()
        BrowserTabStore.remember(id)
        Browser.closeTab(id)
    }

    fun cycle(backward: Boolean) {
        val tabs = BrowserTabStore.tabs()
        if (tabs.size < 2) return
        hide()
        val active = tabs.indexOfFirst { it.id == Browser.activeTabId }.coerceAtLeast(0)
        val next = (active + if (backward) tabs.size - 1 else 1) % tabs.size
        Browser.selectTab(tabs[next].id)
    }

    fun select(id: Int) {
        hide()
        if (id != Browser.activeTabId) Browser.selectTab(id)
    }

    /** All positions use logical pixels. Thin straight strokes snap to the physical pixel grid. */
    fun icon(type: BrowserIcon, x: Float, y: Float, color: Color) {
        fun line(x1: Float, y1: Float, x2: Float, y2: Float) {
            if (x1 == x2 || y1 == y2) {
                ui.crispLine(x + x1, y + y1, x + x2, y + y2, 1.15f, color)
                return
            }
            val dx = x2 - x1
            val dy = y2 - y1
            // Rotated one-pixel strokes disappear at fractional GUI scales.
            val r = maxOf(0.78f, 0.84f / ui.scale)
            ui.ctx.pushTranslate(x + x1, y + y1, 0f)
            ui.ctx.pushRotate(Math.toDegrees(atan2(dy, dx).toDouble()).toFloat(), 0f, 0f, 1f)
            ui.card(LayoutBounds(-r, -r, hypot(dx, dy) + 2f * r, 2f * r), color, r)
            ui.ctx.popTransform()
            ui.ctx.popTransform()
        }
        fun outline(dx: Float, dy: Float, w: Float, h: Float, radius: Float, fill: Color = Color.TRANSPARENT) {
            ui.ctx.drawShape(LayoutBounds(x + dx, y + dy, w, h), ShapeStyle(fill, radius, ui.snapLength(1.1f), color))
        }
        when (type) {
            BrowserIcon.TABS -> { line(-4f, -2f, 0f, 2f); line(0f, 2f, 4f, -2f) }
            BrowserIcon.UP -> { line(-4f, 2f, 0f, -2f); line(0f, -2f, 4f, 2f) }
            BrowserIcon.MINIMIZE -> line(-5f, 0f, 5f, 0f)
            BrowserIcon.MAXIMIZE -> outline(-5f, -5f, 10f, 10f, 1f)
            BrowserIcon.RESTORE -> {
                outline(-3f, -6f, 9f, 9f, 1f)
                outline(-6f, -3f, 9f, 9f, 1f, colors.panel)
            }
            BrowserIcon.CHECK -> { line(-5f, 0f, -1.5f, 3.5f); line(-1.5f, 3.5f, 5f, -4f) }
            BrowserIcon.VERTICAL -> {
                outline(-6f, -5.5f, 12f, 11f, 2f)
                line(-2.5f, -4.5f, -2.5f, 4.5f)
                line(0f, -2f, 3f, -2f); line(0f, 1f, 2f, 1f)
            }
            BrowserIcon.ORGANIZE -> {
                outline(-6f, -4f, 10f, 10f, 2f)
                line(5f, -7f, 5f, -1f); line(2f, -4f, 8f, -4f)
                line(-3f, 0f, 0f, 0f); line(-3f, 3f, 1f, 3f)
            }
            BrowserIcon.WORKSPACE -> {
                outline(-7f, -6f, 10f, 10f, 2f)
                outline(-3f, -3f, 10f, 10f, 2f, colors.panel)
            }
            BrowserIcon.CLOSE -> { line(-3.5f, -3.5f, 3.5f, 3.5f); line(-3.5f, 3.5f, 3.5f, -3.5f) }
            BrowserIcon.NEW -> { line(-6f, 0f, 6f, 0f); line(0f, -6f, 0f, 6f) }
            BrowserIcon.LEFT, BrowserIcon.RIGHT, BrowserIcon.BACK, BrowserIcon.NEXT -> {
                val d = if (type == BrowserIcon.LEFT || type == BrowserIcon.BACK) -1f else 1f
                val arrow = type == BrowserIcon.BACK || type == BrowserIcon.NEXT
                val tip = d * if (arrow) 6f else 2f
                line(tip, 0f, tip - 5f * d, -5f)
                line(tip, 0f, tip - 5f * d, 5f)
                if (arrow) line(tip, 0f, -tip, 0f)
            }
            BrowserIcon.RELOAD -> ui.icon("↻", x, y, 17f, color)
            BrowserIcon.STAR, BrowserIcon.SAVED -> ui.icon(if (type == BrowserIcon.STAR) "☆" else "★", x, y, 16f, color)
            BrowserIcon.BOOKMARKS -> {
                line(-4.5f, 6f, -4.5f, -6f); line(-4.5f, -6f, 4.5f, -6f); line(4.5f, -6f, 4.5f, 6f)
                line(-4.5f, 6f, 0f, 3f); line(0f, 3f, 4.5f, 6f)
            }
            BrowserIcon.HISTORY -> {
                outline(-6f, -6f, 12f, 12f, 6f)
                line(0f, -3.5f, 0f, 0f); line(0f, 0f, 3f, 1.5f)
            }
            BrowserIcon.MUTED, BrowserIcon.SOUND -> {
                line(-6f, -2f, -6f, 2f); line(-6f, -2f, -3f, -2f); line(-6f, 2f, -3f, 2f)
                line(-3f, -2f, 1f, -5.5f); line(-3f, 2f, 1f, 5.5f); line(1f, -5.5f, 1f, 5.5f)
                if (type == BrowserIcon.MUTED) {
                    line(4f, -2f, 7f, 2f); line(4f, 2f, 7f, -2f)
                } else {
                    line(4f, -3f, 6f, 0f); line(6f, 0f, 4f, 3f)
                }
            }
            BrowserIcon.PIN -> {
                outline(-7f, -5.5f, 14f, 11f, 2f)
                ui.card(LayoutBounds(x, y - 0.5f, 5f, 4f), color, 0.8f)
            }
            BrowserIcon.TACK -> {
                line(-3.5f, -5f, 3.5f, -5f)
                line(-2.5f, -5f, -2.5f, -1f); line(2.5f, -5f, 2.5f, -1f)
                line(-2.5f, -1f, -5f, 1.5f); line(2.5f, -1f, 5f, 1.5f)
                line(-5f, 1.5f, 5f, 1.5f); line(0f, 1.5f, 0f, 6f)
            }
            BrowserIcon.LOCK -> {
                outline(-3f, -6f, 6f, 8f, 3f)
                outline(-5f, -1.5f, 10f, 7f, 1.5f, colors.panel)
                ui.card(LayoutBounds(x - 0.9f, y + 1f, 1.8f, 2f), color, 1f)
            }
            BrowserIcon.SEARCH -> {
                outline(-5f, -5f, 8f, 8f, 4f)
                line(2f, 2f, 5f, 5f)
            }
            BrowserIcon.TV -> {
                line(-4f, -7f, -1.5f, -4.5f)
                line(4f, -7f, 1.5f, -4.5f)
                outline(-7f, -4.5f, 14f, 11f, 2.5f)
                line(-3f, 0f, -3f, 2f)
                line(3f, 0f, 3f, 2f)
            }
            BrowserIcon.SITE -> {
                outline(-6f, -6f, 12f, 12f, 6f)
                outline(-2.5f, -6f, 5f, 12f, 2.5f)
                line(-5f, 0f, 5f, 0f)
            }
            BrowserIcon.EMPTY -> {
                outline(-6f, -5.5f, 12f, 11f, 2f)
                line(-5f, -2f, 5f, -2f)
                line(-3f, 1f, -2f, 1f)
            }
        }
    }

    fun control(box: LayoutBounds, type: BrowserIcon, hint: String, enabled: Boolean = true,
                selected: Boolean = false, shortcut: String? = null, action: () -> Unit) {
        val hover = enabled && ui.hover(box)
        val foreground = when {
            !enabled -> colors.disabled
            selected -> colors.accent
            else -> colors.ink
        }
        if (hover || selected && type != BrowserIcon.SAVED || type == BrowserIcon.TABS) {
            val bg = when {
                selected || hover && type == BrowserIcon.TABS -> colors.pressed
                else -> colors.hover
            }
            ui.card(box.expand(-1.5f, -1.5f), bg, if (type == BrowserIcon.TABS) 7f else 12f)
        }
        icon(type, box.x + box.width / 2f, box.y + box.height / 2f, foreground)
        if (enabled) ui.hits += box to action
        ui.tip(box, I18n.text(hint), shortcut)
    }

    fun caption(tab: BrowserTab): String = tab.title.takeUnless { it.isBlank() || it == "about:blank" }
        ?: tab.url.takeUnless { it.isBlank() || it == "about:blank" } ?: I18n.text("New tab")

    private fun speaker(tab: BrowserTab, row: LayoutBounds, compact: Boolean = false): LayoutBounds? {
        val state = Browser.audioState(tab.id) ?: return null
        val muted = state == TabAudio.MUTED
        val button = if (compact) LayoutBounds(row.right - 17f, row.y + 4f, 17f, 22f)
            else LayoutBounds(row.x + 23f, row.y + 4f, 22f, 22f)
        control(button, if (muted) BrowserIcon.MUTED else BrowserIcon.SOUND,
            if (muted) "Unmute tab" else "Mute tab") { Browser.mute(!muted, tab.id) }
        return button
    }

    private fun tabContent(tab: BrowserTab, row: LayoutBounds, closeable: Boolean, active: Boolean) {
        val close = LayoutBounds(row.right - 25f, row.y + (row.height - 21f) / 2f, 21f, 21f)
        val body = row.copy(width = row.width - if (closeable) 25f else 0f)
        val label = caption(tab)
        favicon(tab, row.x + 14f, row.y + row.height / 2f)
        ui.hits += body to { select(tab.id) }
        val sound = speaker(tab, row)
        if (closeable) actions.register(row, tab.id, close, sound)
        val textX = if (sound == null) row.x + 26f else sound.right + 3f
        val maxWidth = body.right - textX - 4f
        if (maxWidth > 13f) {
            val value = ui.trim(label.take(80), maxWidth, 11.5f)
            ui.text(value, textX, row.y + row.height / 2f - 5f, 11.5f, if (active) colors.ink else colors.muted)
        }
        if (sound?.contains(ui.mx, ui.my) != true) ui.tip(body, label.take(100), if (closeable) "Ctrl+Tab" else null)
        if (closeable && BrowserTabStore.pinned(tab.id)) {
            control(close, BrowserIcon.TACK, "Unpin tab", selected = true) { BrowserTabStore.togglePinned(tab.id) }
        } else if (closeable) control(close, BrowserIcon.CLOSE, "Close tab", shortcut = "Ctrl+W") { closeTab(tab.id) }
    }

    fun favicon(tab: BrowserTab, x: Float, y: Float, closed: Boolean = false) {
        val blank = tab.url.isEmpty() || tab.url == "about:blank"
        if (!blank) {
            val drawn = if (closed) BrowserFavicons.draw(ui, tab.url, x, y, 15f)
                else BrowserFavicons.draw(ui, tab.id, x, y, 15f)
            if (drawn) return
        }
        icon(if (blank) BrowserIcon.EMPTY else BrowserIcon.SITE, x, y, if (blank) colors.muted else colors.accent)
    }

    fun drawTabs(page: LayoutBounds, address: String, window: BrowserWindow, minimize: () -> Unit, closeBrowser: () -> Unit) {
        actions.begin(page)
        val y = page.y
        val strip = LayoutBounds(page.x, y, page.width, 34f)
        ui.card(strip, colors.strip, 8f)
        ui.card(LayoutBounds(page.x, y + 20f, page.width, 14f), colors.strip, 0f)
        ui.card(LayoutBounds(page.x, strip.bottom, page.width, 36f), colors.panel, 0f)
        val snapshot = BrowserTabStore.tabs()
        val multiple = Browser.canUseTabs && snapshot.isNotEmpty()
        val tabs = if (multiple) snapshot else listOf(BrowserTab(Browser.activeTabId, Browser.title, address))
        pickerOrigin = LayoutBounds(page.x + 2f, strip.bottom, page.width - 4f, page.bottom - strip.bottom)
        control(LayoutBounds(page.x + 2f, y + 2f, 30f, 30f), BrowserIcon.TABS, "Open tabs", selected = picker.open,
            shortcut = "Ctrl+Shift+A") {
            libraryView = null
            picker.show(search = false)
        }
        control(LayoutBounds(page.right - 114f, y, 38f, 34f), BrowserIcon.MINIMIZE, "Minimize browser", action = minimize)
        control(LayoutBounds(page.right - 76f, y, 38f, 34f),
            if (window.maximized) BrowserIcon.RESTORE else BrowserIcon.MAXIMIZE,
            if (window.maximized) "Restore window" else "Maximize window", action = window::toggle)
        control(LayoutBounds(page.right - 38f, y, 38f, 34f), BrowserIcon.CLOSE, "Close browser", action = closeBrowser)
        if (BrowserTabStore.vertical) {
            val active = tabs.firstOrNull { it.id == Browser.activeTabId } ?: tabs.first()
            favicon(active, page.x + 49f, y + 17f)
            ui.text(ui.trim(caption(active).take(100), (page.width - 200f).coerceAtLeast(0f), 12f),
                page.x + 64f, y + 12f, 12f, colors.ink)
            return
        }
        // Always reserve draggable space between the last tab and the window controls.
        val available = (page.width - 218f).coerceAtLeast(1f)
        val overflow = available / tabs.size < 96f
        val stripWidth = (available - if (overflow) 44f else 0f).coerceAtLeast(1f)
        val visible = (stripWidth / 96f).toInt().coerceIn(1, tabs.size)
        val width = (stripWidth / visible).coerceAtMost(236f)
        val active = Browser.activeTabId
        val index = tabs.indexOfFirst { it.id == active }
        if ((lastActive != active || lastVisible != visible) && index >= 0) {
            lastActive = active
            lastVisible = visible
            tabStart = tabStart.coerceIn(index - visible + 1, index)
        }
        tabStart = tabStart.coerceIn(0, tabs.size - visible)
        var x = page.x + 34f
        if (overflow) {
            control(LayoutBounds(x, y + 4f, 22f, 26f), BrowserIcon.LEFT, "Scroll tabs left", tabStart > 0) { tabStart-- }
            x += 22f
        }
        for (i in tabStart until tabStart + visible) {
            val tab = tabs[i]
            val row = LayoutBounds(x, y + 4f, width, 30f)
            if (tab.id == active) {
                ui.card(row, colors.panel, 8f)
                ui.card(LayoutBounds(x, row.bottom - 9f, width, 10f), colors.panel, 0f)
            } else {
                if (ui.hover(row)) ui.card(row.expand(-2f, -2f), colors.hover, 7f)
                if (i + 1 != index) ui.crispLine(row.right, y + 10f, row.right, y + 25f, 1f, colors.divider)
            }
            tabContent(tab, row, multiple, tab.id == active)
            x += width
        }
        if (overflow) {
            control(LayoutBounds(x, y + 4f, 22f, 26f), BrowserIcon.RIGHT, "Scroll tabs right",
                tabStart + visible < tabs.size) { tabStart++ }
            x += 22f
        }
        actions.drawDrag()
        val full = tabs.size >= MAX_TABS
        control(LayoutBounds(x + 2f, y + 4f, 28f, 26f), BrowserIcon.NEW, if (full) "Tab limit reached" else "New tab",
            (!Browser.running || Browser.ready) && !full, shortcut = "Ctrl+T") { newTab() }
        if (!window.maximized) ui.tip(LayoutBounds(x + 32f, y, page.right - 146f - x, 34f),
            I18n.text("Drag to move the window"))
    }

    /** Reserve the sidebar before calculating browser texture size and pointer coordinates. */
    fun drawRail(view: LayoutBounds): LayoutBounds {
        if (!BrowserTabStore.vertical) return view
        val width = if (view.width < 540f) 42f else (view.width * 0.19f).coerceIn(156f, 240f)
        val rail = view.copy(width = width)
        ui.card(rail, colors.strip, 0f)
        val tabs = BrowserTabStore.tabs()
        val overflow = view.height < tabs.size * 32f + 44f
        val visible = ((view.height - if (overflow) 90f else 44f) / 32f).toInt().coerceAtLeast(1)
        val index = tabs.indexOfFirst { it.id == Browser.activeTabId }
        if (index >= 0 && (railActive != Browser.activeTabId || railVisible != visible)) {
            railActive = Browser.activeTabId
            railVisible = visible
            railFirst = railFirst.coerceIn(index - visible + 1, index)
        }
        railFirst = railFirst.coerceIn(0, (tabs.size - visible).coerceAtLeast(0))
        var y = view.y + 5f
        if (overflow) {
            control(LayoutBounds(view.x + 4f, y, width - 8f, 22f), BrowserIcon.UP, "Previous page", railFirst > 0) { railFirst-- }
            y += 23f
        }
        for (i in railFirst until minOf(tabs.size, railFirst + visible)) {
            val tab = tabs[i]
            val row = LayoutBounds(view.x + 4f, y, width - 8f, 30f)
            val active = tab.id == Browser.activeTabId
            if (active || ui.hover(row)) ui.card(row, if (active) colors.panel else colors.hover, 7f)
            if (width > 60f) tabContent(tab, row, true, active)
            else {
                ui.hits += row to { select(tab.id) }
                val sound = speaker(tab, row, compact = true)
                favicon(tab, row.x + (if (sound == null) row.width / 2f else 8.5f), y + 15f)
                actions.register(row, tab.id, speaker = sound)
                if (BrowserTabStore.pinned(tab.id)) ui.card(LayoutBounds(row.x, y + 7f, 3f, 16f), colors.accent, 1.5f)
                if (sound?.contains(ui.mx, ui.my) != true) ui.tip(row, caption(tab).take(100), "Ctrl+Tab")
            }
            y += 32f
        }
        if (overflow) {
            control(LayoutBounds(view.x + 4f, y, width - 8f, 22f), BrowserIcon.TABS, "Next page",
                railFirst + visible < tabs.size) { railFirst++ }
            y += 23f
        }
        actions.drawDrag()
        val add = LayoutBounds(view.x + 4f, y, width - 8f, 30f)
        val full = tabs.size >= MAX_TABS
        val enabled = !full && (!Browser.running || Browser.ready)
        if (enabled && ui.hover(add)) ui.card(add, colors.hover, 7f)
        val color = if (enabled) colors.ink else colors.disabled
        icon(BrowserIcon.NEW, add.x + 16f, y + 15f, color)
        if (width > 60f) ui.text(I18n.text("New tab"), add.x + 31f, y + 10f, 12f, color)
        if (enabled) ui.hits += add to ::newTab
        ui.tip(add, I18n.text(if (full) "Tab limit reached" else "New tab"), "Ctrl+T")
        return view.copy(x = view.x + width, width = (view.width - width).coerceAtLeast(1f))
    }

    fun scroll(amount: Int) {
        if (actions.menuOpen) return
        if (picker.open) picker.scroll(amount)
        else if (!library && BrowserTabStore.vertical) railFirst = (railFirst + if (amount > 0) -1 else 1).coerceAtLeast(0)
        else libraryView?.scroll(amount)
    }

    fun drawPicker(view: LayoutBounds) {
        // MixedText replays buffered CJK glyphs in framebuffer pixels, outside the UI scale.
        ui.ctx.popTransform()
        try {
            ui.mt.flush(ui.scale)
        } finally {
            ui.ctx.pushScale(ui.scale, ui.scale, 1f)
        }
        ui.beginTips()
        if (actions.menuOpen) actions.drawMenu()
        else picker.draw(pickerOrigin.copy(height = view.bottom - pickerOrigin.y))
    }

    fun drawLibrary(view: LayoutBounds) {
        libraryView?.draw(view)
    }

    private companion object {
        const val MAX_TABS = 8
    }
}
