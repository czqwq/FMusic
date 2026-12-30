package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.music.PlayerAppearance
import com.Lilith.FMusic.fancy.musicui.BrowserPage
import com.Lilith.FMusic.fancy.musicui.BrowserWindow
import com.Lilith.FMusic.fancy.musicui.PlayerPalette
import com.Lilith.FMusic.fancy.musicui.Ui
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.platform.PlayerAction
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.utils.Color
import net.minecraft.client.gui.GuiScreen
import org.lwjgl.input.Keyboard
import org.lwjgl.input.Mouse

/** Browser-only screen. Returning to the player leaves its page and search state intact. */
internal class BrowserScreen(private val parent: GuiScreen?, fromHotkey: Boolean = false) : GuiScreen() {
    private var openingKey = if (fromHotkey) module.keyBrowser.value else Keys.NONE
    private val module get() = FancyMusic.instance.moduleManager.get(NeteaseMusicModule::class.java)
    private val ui = Ui { canvas }
    private var initialized = false
    private var exit = false
    private val window = BrowserWindow(ui, module)
    private val page = BrowserPage(ui, window, { module.hotkeyName(PlayerAction.HUD_CURSOR) }) { exit = true }
    private var lastDraw = 0L

    override fun initGui() {
        window.cancel()
        ui.cancelTextDrag()
        NativeCursor.close(this)
        Keyboard.enableRepeatEvents(true)
        LegacyTextInput.reset()
        LegacyTextInput.subscribe { text ->
            if (mc.currentScreen === this && !page.commitText(text)) captureText(text)
        }
        page.drawPanel = { box, scale ->
            BrowserRenderer.drawPanel(canvas, box.x, box.y, box.width, box.height, scale, !window.captured)
        }
        if (!initialized) {
            initialized = true
            page.opened()
        }
        Browser.visible(true)
    }

    override fun doesGuiPauseGame() = false

    override fun onGuiClosed() {
        window.cancel()
        ui.cancelTextDrag()
        NativeCursor.close(this)
        page.closed()
        Browser.pagePin(false)
        if (!Browser.pinned) Browser.visible(false)
        Keyboard.enableRepeatEvents(false)
        LegacyTextInput.reset()
        LegacyTextInput.unsubscribe()
    }

    private fun pointer(x: Int, y: Int) {
        ui.mx = (x / ui.scale).toInt()
        ui.my = (y / ui.scale).toInt()
    }

    override fun drawScreen(mouseX: Int, mouseY: Int, partialTicks: Float) {
        if (exit) {
            mc.displayGuiScreen(if (Browser.pinned) null else parent)
            return
        }
        if (openingKey != Keys.NONE && !LegacyPlatform.isKeyDown(openingKey)) openingKey = Keys.NONE
        val w = mc.displayWidth.coerceAtLeast(1)
        val h = mc.displayHeight.coerceAtLeast(1)
        val scale = minOf(w / 1280f, h / 800f).coerceIn(1f, 1.75f).coerceAtMost(minOf(w / 480f, h / 340f))
        ui.scale = scale
        ui.lw = w / scale
        ui.lh = h / scale
        ui.colors = if (module.appearance == PlayerAppearance.DARK) PlayerPalette.DARK else PlayerPalette.light(1f)
        val now = System.nanoTime()
        ui.frameDt = ((now - lastDraw) / 1e6f).coerceIn(1f, 50f)
        lastDraw = now
        if (capturePointer == null) pointer(Mouse.getX(), h - Mouse.getY() - 1)
        else capturePointer?.let { (x, y) -> ui.mx = x; ui.my = y }
        ui.hits.clear()
        ui.beginTextFrame()
        ui.beginTips()
        if (page.fullscreen) window.cancel() else window.move()
        window.layout()
        canvas.begin(false, ui.mx, ui.my)
        try {
            canvas.pushScale(scale, scale, 1f)
            try {
                if (page.fullscreen) {
                    ui.card(LayoutBounds(0f, 0f, ui.lw, ui.lh), Color.fromRGB(0x000000), 0f)
                    page.drawFullscreen()
                } else {
                    window.background()
                    page.draw(window.bounds, !window.captured)
                    window.drawEdges()
                }
            } finally { canvas.popTransform() }
            canvas.noScissor()
            ui.mt.flush(scale)
            canvas.pushScale(scale, scale, 1f)
            try { ui.drawTips() } finally { canvas.popTransform() }
            ui.mt.flush(scale)
        } finally { canvas.end() }
        NativeCursor.show(this, when {
            page.fillsWindow -> null
            ui.draggingText -> ui.textCursor
            page.dragging -> null
            window.captured -> window.resizeAxis
            else -> window.resizeAxis ?: ui.textCursor
        })
        window.preview?.let { ResizeFeedback.outline(it, scale) }
        LegacyTextInput.setFocused(page.focused)
    }

    private fun press(button: Int) {
        if (exit || window.captured) return
        if (button == 0 && !page.fillsWindow && !page.dragging && window.beginResize()) {
            page.dismissPopups()
            return
        }
        if (page.mouseDown(button)) return
        page.blur()
        if (button == 0) {
            val hit = ui.hits.lastOrNull { it.first.contains(ui.mx, ui.my) }
            if (hit != null) hit.second() else if (!page.fillsWindow) window.beginMove()
        }
    }

    private fun release(button: Int) {
        if (button == 0 && window.captured) {
            window.move()
            window.release()
        } else page.mouseUp(button)
    }

    override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) = press(mouseButton)
    override fun mouseMovedOrUp(mouseX: Int, mouseY: Int, state: Int) {
        super.mouseMovedOrUp(mouseX, mouseY, state)
        if (state >= 0) release(state)
    }

    override fun handleMouseInput() {
        pointer(Mouse.getEventX(), mc.displayHeight - Mouse.getEventY() - 1)
        super.handleMouseInput()
        val wheel = Mouse.getEventDWheel()
        if (!exit && !window.captured && wheel != 0 &&
            (page.fillsWindow || window.bounds.contains(ui.mx, ui.my))) page.wheel(ui.mx, ui.my, BrowserWheel.normalize(wheel))
    }

    override fun keyTyped(typedChar: Char, keyCode: Int) {
        if (exit || keyCode != Keys.NONE && keyCode == openingKey) return
        if (window.captured) {
            if (keyCode == Keys.ESCAPE) window.cancel()
            return
        }
        val repeat = Keyboard.isRepeatEvent()
        if (LegacyTextInput.textEventsActive && Keys.isAllowedChar(typedChar) && !LegacyPlatform.ctrlDown &&
            !LegacyPlatform.isKeyDown(56) && !LegacyPlatform.isKeyDown(Keys.RIGHT_ALT)) {
            if (page.webFocused) page.keyTyped('\u0000', keyCode, repeat)
            return
        }
        if (!page.keyTyped(typedChar, keyCode, repeat) && keyCode == Keys.ESCAPE && !repeat) exit = true
    }

    override fun handleKeyboardInput() {
        if (!Keyboard.getEventKeyState()) {
            if (Keyboard.getEventKey() == openingKey) openingKey = Keys.NONE
            page.keyReleased(Keyboard.getEventKey())
            if (LegacyTextInput.focused) {
                val ime = LegacyTextInput.imeCharOrNul()
                if (ime != '\u0000') page.keyTyped(ime, Keys.NONE)
            }
        }
        super.handleKeyboardInput()
    }

    internal fun captureText(text: String) = text.forEach { page.keyTyped(it, Keys.NONE) }
    internal fun captureDebugKey(key: Int) = page.keyTyped('\u0000', key)
    internal fun captureShortcut(key: Int, shift: Boolean = false) = page.keyTyped('\u0000', key, ctrl = true, shift = shift)
    internal fun capturePinBrowser() = click(page.pinButton)
    internal fun captureClickVideo() = click(page.area)
    internal val captureWindow get() = window.bounds
    internal val capturePreview get() = window.preview
    private var capturePointer: Pair<Int, Int>? = null
    internal fun captureResize(x: Int, y: Int, dx: Int, dy: Int) {
        ui.mx = window.bounds.x.toInt() + x
        ui.my = window.bounds.y.toInt() + y
        press(0)
        capturePointer = (ui.mx + dx) to (ui.my + dy)
    }
    internal fun captureRelease() {
        release(0)
        capturePointer = null
    }
    internal val captureCompletion get() = page.completion
    internal val captureDraft get() = page.addressDraft
    internal val captureSelection get() = page.selection
    internal fun captureSelect(from: Int, to: Int) {
        val box = page.addressField
        fun x(index: Int) = (box.x + ui.width(page.addressDraft.take(index), 12f)).toInt()
        ui.mx = x(from)
        ui.my = (box.y + box.height / 2f).toInt()
        press(0)
        ui.mx = x(to)
        release(0)
        capturePointer = ui.mx to ui.my
    }
    internal fun captureClearPointer() { capturePointer = null }
    internal fun captureShift(key: Int) = page.keyTyped('\u0000', key, shift = true)
    internal val captureSuggestions get() = page.suggestions
    internal fun captureWheel(delta: Int, fractionX: Float = 0.5f) {
        val view = page.area
        check(view.width > 0 && view.height > 0)
        page.wheel((view.x + view.width * fractionX).toInt(), (view.y + view.height - 60).toInt(), BrowserWheel.normalize(delta))
    }
    internal fun captureClick(x: Float, y: Float) = click(LayoutBounds(
        (if (x < 0) window.bounds.right else window.bounds.x) + x, window.bounds.y + y, 1f, 1f))
    internal fun capturePress(x: Int, y: Int, button: Int = 1, endX: Int = x, endY: Int = y) {
        val b = window.bounds
        ui.mx = b.x.toInt() + x
        ui.my = b.y.toInt() + y
        press(button)
        ui.mx = b.x.toInt() + endX
        ui.my = b.y.toInt() + endY
        release(button)
    }
    internal fun click(box: LayoutBounds) {
        ui.mx = (box.x + box.width / 2f).toInt()
        ui.my = (box.y + box.height / 2f).toInt()
        press(0)
        release(0)
    }

    private companion object {
        val canvas by lazy { LegacyGfx.newCanvas() }
    }
}
