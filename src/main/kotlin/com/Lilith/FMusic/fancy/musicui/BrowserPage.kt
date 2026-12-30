package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.browser.BrowserAddress
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.utils.Color
import kotlin.math.abs

/** The page owns input focus. The browser process and its texture survive GUI changes. */
internal class BrowserPage(private val ui: Ui, private val window: BrowserWindow,
                          private val cursorName: () -> String, private val closePanel: () -> Unit) {
    private val platform get() = FancyClient.platform
    private val address get() = Browser.url.takeUnless { it == "about:blank" }.orEmpty()
    private var field = LayoutBounds()
    internal var pinButton = LayoutBounds()
        private set
    private var editing = false
    private var searching = false
    private val input = TextField(ui, MAX_URL)
    private val draft get() = input.text
    internal val selection get() = input.selection
    internal val addressField get() = field.expand(-ADDRESS_PAD, 0f)
    private var highSurrogate: Char? = null
    private var mouseInside = false
    private var lastX = 0
    private var lastY = 0
    private var lastClick = 0L
    private var clickX = 0
    private var clickY = 0
    private var lastButton = -1
    private var lastLeftTab = 0
    private val buttons = IntArray(3)
    private val keys = mutableSetOf<Int>()
    private val navigation = BrowserNavigation(ui)
    private val tools = BrowserTools(ui, navigation)
    private val contextMenu = BrowserContextMenu(ui, navigation)
    internal val suggestions = BrowserSuggestions(ui, navigation, window.settings.browserBingSuggestions)
    internal val completion get() = suggestions.completion
    internal val addressDraft get() = draft
    private var activeTab = -1
    val dragging get() = buttons.any { it != 0 } || ui.draggingText
    var drawPanel: (LayoutBounds, Float) -> Boolean = { _, _ -> false }
    val focused get() = editing || webFocused || navigation.textFocused || tools.finding
    var webFocused = false
        private set
    var area = LayoutBounds()
        private set

    fun opened() {
        Browser.openPanel()
        Browser.restore()
        BrowserLibrary.load()
        navigation.hide()
        activeTab = Browser.activeTabId
        if (address.isEmpty() && !Browser.loading) edit() else blur()
    }

    fun closed() {
        dismissPopups()
    }

    fun dismissPopups() {
        contextMenu.dismiss()
        navigation.hide()
        tools.dismiss()
        blur()
    }

    fun blur() {
        lastLeftTab = 0
        input.cancel()
        editing = false
        searching = false
        suggestions.hide()
        highSurrogate = null
        if (webFocused) {
            for (button in buttons.indices) mouseUp(button)
            for (key in keys) Browser.key(key, false)
            keys.clear()
            Browser.focus(false)
            webFocused = false
        }
        leave()
    }

    private fun edit(showSuggestions: Boolean = false) {
        tools.dismiss()
        navigation.hide()
        suggestions.hide()
        if (!editing) {
            blur()
            input.reset(address)
        }
        editing = true
        input.selectAll()
        if (showSuggestions) suggestions.update("", searching)
    }

    private fun switchTab(id: Int) {
        blur()
        navigation.select(id)
    }

    private fun submit() {
        if (suggestions.activate(::visit, ::switchTab)) return
        val input = draft.trim()
        if (searching && BrowserAddress.resolve(input) != null) {
            visit(BrowserAddress.search(input))
        } else visit(input)
    }

    private fun visit(target: String) {
        if (target.isBlank()) return
        suggestions.hide()
        Browser.navigate(target)
        if (Browser.error.isEmpty()) blur()
    }

    var fillsWindow = false
        private set
    val fullscreen get() = Browser.fullscreen && Browser.ready && !Browser.pinned

    /** DOM fullscreen owns the entire Minecraft viewport, including the former sidebar and player bar. */
    fun drawFullscreen() {
        val entering = !fillsWindow
        fillsWindow = true
        if (entering) { navigation.hide(); tools.dismiss() }
        field = LayoutBounds()
        area = LayoutBounds(0f, 0f, ui.lw, ui.lh)
        if (consumePagePin(true)) return
        if (entering && !webFocused) {
            blur()
            webFocused = true
            Browser.focus(true)
        }
        drawPanel(area, ui.scale)
        val x = px(ui.mx)
        val y = py(ui.my)
        if (Browser.context != null) {
            contextMenu.draw(area)
            return
        }
        if (!mouseInside || x != lastX || y != lastY) Browser.move(x, y)
        mouseInside = true
        lastX = x
        lastY = y
    }

    private fun consumePagePin(interactive: Boolean): Boolean {
        val currentTab = Browser.activeTabId
        Browser.pagePin(interactive && platform.player != null && !navigation.open && !tools.showing && address.isNotEmpty())
        if (Browser.takePinRequest() && interactive && webFocused && platform.player != null &&
            !navigation.open && lastLeftTab == currentTab && System.nanoTime() - lastClick in 0L..1_500_000_000L) {
            Browser.pin(false, fromPage = true)
            closePanel()
            return true
        }
        return false
    }

    fun draw(page: LayoutBounds, interactive: Boolean) {
        val previous = ui.popup
        try {
            drawContent(page, interactive)
        } finally {
            ui.popup = previous
        }
        if (Browser.context != null) contextMenu.draw(area, page)
        else if (suggestions.bounds != null) suggestions.draw() else tools.draw(page)
    }

    private fun drawContent(page: LayoutBounds, interactive: Boolean) {
        fillsWindow = false
        if (consumePagePin(interactive)) return
        val currentTab = Browser.activeTabId
        if (activeTab == 0 && currentTab != 0) {
            // Preserve a draft or IME composition typed while the first renderer was starting.
            activeTab = currentTab
        } else if (activeTab != currentTab) {
            activeTab = currentTab
            input.reset()
            tools.dismiss()
            blur()
            navigation.hide()
            // Electron reports the first about:blank before navigating to the requested URL.
            if (address.isEmpty() && !Browser.loading && interactive) edit()
        }
        if (!Browser.loading) BrowserLibrary.visit(address, Browser.title)
        navigation.drawTabs(page, address, window, closePanel) {
            blur()
            Browser.close()
            input.reset()
            closePanel()
        }
        val y = page.y + 38f
        val ready = Browser.ready
        val inWorld = platform.player != null
        val step = ((page.width - 128f) / 8f).coerceIn(22f, 33f)
        fun slot(index: Int): LayoutBounds {
            val x = if (index >= 0) page.x + 3f + step * index else page.right - 3f + step * index
            return LayoutBounds(x, y, step, 28f)
        }
        navigation.control(slot(0), BrowserIcon.BACK, "Back", ready || navigation.open) {
            if (navigation.open) navigation.hide() else Browser.back()
        }
        navigation.control(slot(1), BrowserIcon.NEXT, "Forward", ready && !navigation.open) { Browser.forward() }
        val loading = Browser.loading
        navigation.control(slot(2), if (loading) BrowserIcon.CLOSE else BrowserIcon.RELOAD,
            if (loading) "Stop loading" else "Reload", ready && !navigation.open, shortcut = if (loading) null else "F5") {
            if (loading) Browser.stop() else Browser.reload()
        }
        val left = slot(2).right + 3f
        field = LayoutBounds(left, y, (slot(-5).x - left - 5f).coerceAtLeast(1f), 28f)
        if (editing && suggestions.open) {
            suggestions.layout(field, page)
            ui.popup = suggestions.bounds
        }
        drawAddress()
        val saved = BrowserLibrary.contains(address)
        val star = LayoutBounds(field.right - ADDRESS_PAD, y + 1f, 25f, 26f)
        navigation.control(star, if (saved) BrowserIcon.SAVED else BrowserIcon.STAR,
            if (saved) "Remove bookmark" else "Bookmark this address", ready && address.isNotEmpty(), saved, "Ctrl+D") {
            BrowserLibrary.toggle(address, Browser.title)
        }
        navigation.control(slot(-5), BrowserIcon.BOOKMARKS, "Bookmarks", selected = navigation.showBookmarks, shortcut = "Ctrl+Shift+O") {
            navigation.toggle(false)
        }
        navigation.control(slot(-4), BrowserIcon.HISTORY, "Session history", selected = navigation.showHistory, shortcut = "Ctrl+H") {
            navigation.toggle(true)
        }
        val muted = Browser.muted
        navigation.control(slot(-3), if (muted) BrowserIcon.MUTED else BrowserIcon.SOUND,
            if (muted) "Unmute" else "Mute", ready, muted, "Ctrl+M") { Browser.mute(!Browser.muted) }
        val pinTip = when {
            !inWorld -> "Enter a world to pin the browser"
            Browser.canPinVideo -> "Pin video · Shift for full page · Hold for cursor"
            else -> "Hold for cursor · Drag or scroll the title bar"
        }
        tools.more(slot(-1))
        pinButton = slot(-2)
        navigation.control(pinButton, BrowserIcon.PIN, pinTip, ready && inWorld && address.isNotEmpty(),
            shortcut = if (inWorld) cursorName() else null) {
            Browser.pin(platform.isKeyDown(42) || platform.isKeyDown(54))
            closePanel()
        }
        ui.card(LayoutBounds(page.x, page.y + 69f, page.width, 1f), navigation.colors.border, 0f)
        val progress = Browser.setupProgress
        if (loading || Browser.preparing) ui.progressBar(LayoutBounds(field.x, field.bottom + 2f, field.width, 2f),
            progress.removeSuffix("%").toFloatOrNull()?.div(100f))
        val error = I18n.message(Browser.error.ifEmpty { BrowserLibrary.error })
        val showPage = ready && address.isNotEmpty() && page.width > 0f
        val banner = (navigation.open || showPage) && error.isNotEmpty()
        if (banner) ui.text(ui.trim(error, page.width, 12f), page.x, field.bottom + 6f, 12f, RED)
        val top = tools.bookmarkRow(page, field.bottom + if (banner) 26f else 4f)
        val view = navigation.drawRail(LayoutBounds(page.x, top, page.width, (page.bottom - top).coerceAtLeast(1f)))
        if (navigation.picking) {
            leave()
            area = view
            if (!showPage || !drawPanel(view, ui.scale)) ui.card(view, ui.colors.card, 10f)
            navigation.drawPicker(view)
            return
        }
        if (navigation.library) {
            area = view
            navigation.drawLibrary(view.expand(-4f, -6f))
            return
        }
        if (showPage && drawPanel(view, ui.scale)) {
            area = view
            val inside = interactive && !tools.blocksPointer(ui.mx, ui.my) && Browser.context == null && ui.hover(view)
            if (inside && !dragging || buttons.any { it != 0 }) {
                val x = px(ui.mx)
                val v = py(ui.my)
                if (!mouseInside || x != lastX || v != lastY) Browser.move(x, v)
                mouseInside = true
                lastX = x
                lastY = v
            } else leave()
            return
        }
        // A new GPU surface can take a frame to arrive after a resize. Keep keyboard focus.
        if (webFocused && !showPage) blur() else leave()
        area = if (showPage && Browser.ready) view else LayoutBounds()
        if (!showPage && !loading && error.isEmpty()) {
            tools.startPage(view) { edit(true) }
            return
        }
        ui.card(view, ui.colors.card, 10f)
        val cy = view.y + view.height / 2f
        fun centered(value: String, topY: Float, size: Float, color: Color) {
            val line = ui.trim(value, (view.width - 24f).coerceAtLeast(0f), size)
            ui.text(line, view.x + (view.width - ui.width(line, size)) / 2f, topY, size, color)
        }
        val waiting = Browser.preparing || (error.isEmpty() && Browser.running && (!ready || loading || showPage))
        centered(I18n.text(when {
            Browser.preparing -> "Preparing browser…"
            waiting -> "Opening browser…"
            else -> "Browser"
        }), cy - 36f, 21f, ui.colors.text)
        centered(error.ifEmpty { if (Browser.preparing) progress else I18n.text("Enter a web address above and press Enter") }, cy, 13f,
            if (error.isEmpty()) ui.colors.secondary else RED)
        if (!waiting) {
            val box = LayoutBounds(view.x + view.width / 2f - 74f, cy + 30f, 148f, 30f)
            ui.pill(box, ui.colors.hover, I18n.text("Address bar") + "   Ctrl+L") { edit() }
        }
    }

    private fun drawAddress() {
        val colors = navigation.colors
        ui.ctx.drawShape(field, ShapeStyle(colors.panel, field.height / 2f, if (editing) 1.5f else 1f,
            if (editing) colors.accent else colors.border))
        val cy = field.y + field.height / 2f
        if (editing) suggestions.drawIcon(field.x + 14f, cy, 14f, address = true)
        else navigation.icon(when {
            address.isEmpty() -> BrowserIcon.SEARCH
            address.startsWith("https://", true) -> BrowserIcon.LOCK
            else -> BrowserIcon.SITE
        }, field.x + 14f, cy, colors.muted)
        if (!suggestions.open) ui.tip(field, Browser.title.take(100).ifBlank { I18n.text("Address bar") }, "Ctrl+L")
        input.drawBrowser(addressField, colors, I18n.text(if (searching) "Search the web" else "Search or enter an address"),
            editing, if (editing) suggestions.preview else address, suggestions.completion)
    }

    private fun px(mx: Int) = ((mx - area.x) * Browser.width / area.width).toInt()
    private fun py(my: Int) = ((my - area.y) * Browser.height / area.height).toInt()

    private fun leave() {
        if (mouseInside) Browser.move(lastX, lastY, true)
        mouseInside = false
    }

    fun mouseDown(button: Int): Boolean {
        if (contextMenu.press(button)) return true
        if (!fillsWindow && suggestions.click(button, ::visit, ::switchTab)) return true
        if (!fillsWindow && tools.mouseDown(button)) return true
        if (!fillsWindow && navigation.mouseDown(button)) { blur(); return true }
        if (button == 0 && field.contains(ui.mx, ui.my) && ui.mx < field.right - ADDRESS_PAD) {
            val first = !editing
            if (first || draft.isEmpty()) edit(true) else suggestions.update(draft, searching)
            input.press(selectOnClick = first)
            return true
        }
        if (!area.contains(ui.mx, ui.my)) return false
        if (navigation.open) return false
        if (button == 3) Browser.back()
        if (button == 4) Browser.forward()
        if (button !in buttons.indices) return true
        if (!webFocused) {
            blur()
            webFocused = true
            Browser.focus(true)
        }
        val now = System.nanoTime()
        val x = px(ui.mx)
        val y = py(ui.my)
        val twice = button == lastButton && now - lastClick < 400_000_000L && abs(x - clickX) <= 4 && abs(y - clickY) <= 4
        buttons[button] = if (twice) 2 else 1
        lastButton = if (twice) -1 else button
        lastClick = now
        lastLeftTab = if (button == 0) Browser.activeTabId else 0
        clickX = x
        clickY = y
        Browser.button(x, y, button, false, buttons[button])
        return true
    }

    fun mouseUp(button: Int): Boolean {
        if (button == 0 && ui.releaseText()) return true
        if (navigation.mouseUp(button)) return true
        if (button !in buttons.indices || buttons[button] == 0) return false
        if (area.width > 0f) Browser.button(px(ui.mx), py(ui.my), button, true, buttons[button])
        buttons[button] = 0
        return true
    }

    fun wheel(x: Int, y: Int, amount: Int) {
        contextMenu.dismiss()
        if (tools.blocksPointer(x, y)) return
        if (suggestions.bounds?.contains(x, y) == true) {
            suggestions.move(if (amount > 0) -1 else 1)
            return
        }
        if (navigation.open || x < area.x) navigation.scroll(amount)
        else if (area.contains(x, y)) {
            if (platform.ctrlDown && Browser.canZoom) tools.zoom(amount)
            else Browser.wheel(px(x), py(y), amount)
        }
    }

    /** SDL commits an IME candidate as a single string. Keep its surrogate pairs and order intact. */
    fun commitText(text: String): Boolean {
        if (editing) {
            if (!platform.ctrlDown) {
                val printable = text.filter(Keys::isAllowedChar)
                if (printable.isNotEmpty()) insertAddress(printable)
            }
            return true
        }
        if (!webFocused) return false
        if (!platform.ctrlDown) {
            val printable = text.filterNot { it.isISOControl() }
            if (printable.isNotEmpty()) {
                if (printable.length == 1 && printable[0].code < 128) Browser.character(printable[0])
                else Browser.insertText(printable)
            }
        }
        return true
    }

    fun keyReleased(key: Int) {
        if (keys.remove(key)) Browser.key(key, false)
    }

    fun keyTyped(ch: Char, key: Int, repeat: Boolean = false, ctrl: Boolean = platform.ctrlDown,
                 shift: Boolean = platform.isKeyDown(42) || platform.isKeyDown(54)): Boolean {
        val alt = platform.isKeyDown(56) || platform.isKeyDown(Keys.RIGHT_ALT)
        if (contextMenu.dismiss() && key == Keys.ESCAPE) return true
        if (fillsWindow && key == Keys.ESCAPE) {
            if (!repeat) Browser.exitFullscreen()
            return true
        }
        if (repeat && ctrl && key in listOf(32, 35, 20, 17, 37, Keys.TAB, Keys.B, Keys.F)) return true
        fun panelAction(action: () -> Unit) {
            if (fillsWindow) Browser.exitFullscreen()
            blur()
            tools.dismiss()
            action()
        }
        when {
            ctrl && shift && key == Keys.L -> {
                if (!repeat) {
                    val target = platform.clipboard.trim()
                    if (target.isNotEmpty()) panelAction { navigation.hide(); visit(target) }
                }
                return true
            }
            ctrl && key == KEY_E -> {
                if (!repeat) panelAction {
                    edit()
                    searching = true
                    input.reset()
                }
                return true
            }
            ctrl && key == Keys.M -> {
                if (!repeat && Browser.ready) Browser.mute(!Browser.muted)
                return true
            }
            alt && !ctrl && (key == Keys.F || key == KEY_E) -> {
                if (!repeat) panelAction(tools::showMenu)
                return true
            }
        }
        if (!fillsWindow && navigation.keyTyped(ch, key, ctrl, shift)) return true
        if (!fillsWindow && tools.key(ch, key, ctrl, shift)) return true
        when {
            ctrl && shift && key == Keys.A -> panelAction(navigation::searchTabs)
            ctrl && shift && key == 20 -> panelAction(navigation::reopen)
            ctrl && shift && key == 37 && Browser.canOpenTabs && address.isNotEmpty() -> panelAction {
                Browser.openTabs(listOf(address))
            }
            ctrl && shift && key == 24 -> panelAction { navigation.toggle(false) }
            ctrl && shift && key == Keys.B -> BrowserTools.bookmarksBar = !BrowserTools.bookmarksBar
            alt && key == Keys.LEFT -> Browser.back()
            alt && key == Keys.RIGHT -> Browser.forward()
            (ctrl && (key == Keys.F || key == 34) || key == 61) && Browser.canFind -> panelAction(tools::showFind)
            ctrl && Browser.canZoom && (key == 13 || key == 78) -> tools.zoom(1)
            ctrl && Browser.canZoom && (key == 12 || key == 74) -> tools.zoom(-1)
            ctrl && Browser.canZoom && (key == 11 || key == 82) -> tools.zoom(0)
            ctrl && key in 2..10 && Browser.canUseTabs -> {
                val tabs = BrowserTabStore.tabs()
                tabs.getOrNull(if (key == 10) tabs.lastIndex else key - 2)?.let { tab -> panelAction { navigation.select(tab.id) } }
            }
            (ctrl && (key == Keys.L || key == 37) || alt && key == 32 || key == 64) -> panelAction { edit(true) }
            ctrl && key == 32 -> if (address.isNotEmpty()) BrowserLibrary.toggle(address, Browser.title) // Ctrl+D
            ctrl && key == 35 -> panelAction { navigation.toggle(true) }
            ctrl && key == 20 -> panelAction(navigation::newTab)
            ctrl && key == 17 -> panelAction {
                if (Browser.canUseTabs) navigation.closeTab(Browser.activeTabId) else Browser.close()
                if (!Browser.running) closePanel()
            }
            ctrl && (key == Keys.TAB || key == Keys.PRIOR || key == Keys.NEXT) && Browser.canUseTabs -> panelAction {
                navigation.cycle(key == Keys.PRIOR || key == Keys.TAB && shift)
            }
            key == Keys.ESCAPE && suggestions.open -> suggestions.hide()
            key == Keys.ESCAPE && navigation.open -> navigation.hide()
            key == Keys.ESCAPE && Browser.fullscreen -> Browser.exitFullscreen()
            key == Keys.ESCAPE && focused -> blur()
            (key == 63 || ctrl && key == 19) && Browser.ready -> Browser.reload()
            editing -> editKey(ch, key, ctrl, shift)
            !webFocused -> return false
            else -> {
                if (key != Keys.NONE) {
                    keys.add(key)
                    Browser.key(key, true)
                }
                if (!ctrl) when {
                    key == Keys.RETURN || key == Keys.NUMPADENTER -> Browser.character('\r')
                    key == Keys.BACK -> Browser.character('\b')
                    key == Keys.TAB -> Browser.character('\t')
                    ch.isHighSurrogate() -> highSurrogate = ch
                    ch.isLowSurrogate() -> {
                        highSurrogate?.let { Browser.insertText("$it$ch") }
                        highSurrogate = null
                    }
                    !ch.isISOControl() -> {
                        highSurrogate = null
                        Browser.character(ch)
                    }
                }
            }
        }
        return true
    }

    private fun insertAddress(text: String) {
        input.insert(text, typing = true)
        suggestions.update(draft, searching, inline = input.caret == draft.length, network = true)
    }

    private fun editKey(ch: Char, key: Int, ctrl: Boolean, shift: Boolean) {
        when {
            key == Keys.RETURN || key == Keys.NUMPADENTER -> submit()
            key == Keys.UP || key == Keys.DOWN -> {
                if (!suggestions.open) suggestions.update(if (input.all) "" else draft, searching)
                suggestions.move(if (key == Keys.DOWN) 1 else -1)
            }
            !ctrl && !shift && (key == Keys.BACK || key == Keys.DELETE) && suggestions.cancelCompletion() -> Unit
            !ctrl && !shift && (key == Keys.RIGHT || key == Keys.END || key == Keys.TAB) && completion.isNotEmpty() -> {
                input.insert(completion.substring(draft.length))
                suggestions.update(draft, searching)
            }
            else -> {
                val previous = draft
                if (!input.key(ch, key, ctrl, shift)) return
                if (draft != previous) {
                    val typed = !ctrl && Keys.isAllowedChar(ch)
                    suggestions.update(draft, searching, inline = typed && input.caret == draft.length,
                        network = typed || key == Keys.BACK || key == Keys.DELETE)
                } else if (key != Keys.C && !ch.isHighSurrogate()) suggestions.hide()
            }
        }
    }

    private companion object {
        const val ADDRESS_PAD = 28f
        const val MAX_URL = 8192
        const val KEY_E = 18
    }
}
