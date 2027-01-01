package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.browser.BrowserManager
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.module.values.FloatValue
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import net.minecraft.client.gui.GuiScreen
import org.lwjgl.input.Keyboard
import org.lwjgl.input.Mouse
import org.lwjgl.opengl.Display
import kotlin.math.roundToInt

/** A rendered card registers its actual bounds, including the module's own drawing scale.
 * Negative settings preserve the original pixel offsets until the first drag. */
internal class HudAnchor(
    private val x: FloatValue,
    private val y: FloatValue,
    private val zoom: FloatValue? = null,
    val scroll: ((Int) -> Unit)? = null,
) {
    private val initialZoom = zoom?.value
    private var resize: Resize? = null
    private class Resize(val x: Float, val y: Float, val width: Float, val height: Float, val scale: Float)
    val resizable get() = zoom != null
    private val initialX = x.value
    private val initialY = y.value
    private var left = 0f
    private var top = 0f
    private var w = 0f
    private var h = 0f
    private var travelX = 0f
    private var travelY = 0f
    private var dx = 0f
    private var dy = 0f

    fun place(width: Float, height: Float, viewportW: Float, viewportH: Float,
              defaultX: Float = 0f, defaultY: Float = 0f, offsetY: Float = 0f): LayoutBounds {
        val rangeX = (viewportW - width).coerceAtLeast(0f)
        val rangeY = (viewportH - height).coerceAtLeast(0f)
        val px = if (x.value < 0f) defaultX.coerceIn(0f, rangeX) else rangeX * x.value
        val py = (if (y.value < 0f) defaultY.coerceIn(0f, rangeY) else rangeY * y.value) + offsetY
        val cursor = mc.currentScreen as? HudCursorScreen
        if (cursor != null && viewportW > 0 && viewportH > 0) {
            val sx = cursor.width / viewportW
            val sy = cursor.height / viewportH
            left = px * sx
            top = py * sy
            w = width * sx
            h = height * sy
            travelX = rangeX * sx
            travelY = rangeY * sy
            cursor.register(this)
        }
        return LayoutBounds(px, py, width, height)
    }

    fun contains(mx: Int, my: Int) = mx >= left && mx < left + w && my >= top && my < top + h

    fun grab(mx: Int, my: Int) {
        dx = mx - left
        dy = my - top
        resize = if (zoom != null && dx >= w - HANDLE && dy >= h - HANDLE)
            Resize(left, top, w, h, zoom.value) else null
    }

    fun drag(mx: Int, my: Int) {
        val start = resize
        if (start != null && zoom != null) {
            // Project the pointer movement onto the diagonal. Always measure from the initial grab.
            val size = start.width * start.width + start.height * start.height
            val change = (mx - start.x - dx) * start.width + (my - start.y - dy) * start.height
            zoom.setValue(start.scale * (1f + change / size))
            val ratio = zoom.value / start.scale
            val freeX = travelX + w - start.width * ratio
            val freeY = travelY + h - start.height * ratio
            x.setValue(if (freeX > 0f) start.x / freeX else 0f)
            y.setValue(if (freeY > 0f) start.y / freeY else 0f)
            return
        }
        if (travelX > 0f) x.setValue(((mx - dx) / travelX).coerceIn(0f, 1f))
        if (travelY > 0f) y.setValue(((my - dy) / travelY).coerceIn(0f, 1f))
    }

    fun reset() {
        x.setValue(initialX)
        y.setValue(initialY)
        initialZoom?.let { zoom?.setValue(it) }
    }

    fun outline() {
        val l = left.roundToInt() - 2
        val t = top.roundToInt() - 2
        val r = (left + w).roundToInt() + 2
        val b = (top + h).roundToInt() + 2
        val color = 0xFFFF3862.toInt()
        LegacyHud.rect(l, t, r, t + 1, color)
        LegacyHud.rect(l, b - 1, r, b, color)
        LegacyHud.rect(l, t, l + 1, b, color)
        LegacyHud.rect(r - 1, t, r, b, color)
        if (resizable) {
            LegacyHud.rect(r - HANDLE, b - 3, r, b, color)
            LegacyHud.rect(r - 3, b - HANDLE, r, b, color)
        }
    }

    private companion object { const val HANDLE = 9 }
}

/** Hold the configured key to release the mouse. Only one HUD element can own a drag. */
internal class HudCursorScreen(private val keyHeld: () -> Boolean = { pressed() }) : GuiScreen() {
    internal val browser = BrowserOverlay(this)
    private val cards = ArrayList<HudAnchor>()
    private var grabbed: HudAnchor? = null

    override fun doesGuiPauseGame() = false
    internal fun beginFrame() = cards.clear()
    internal fun register(card: HudAnchor) { cards.add(card) }

    override fun drawScreen(mouseX: Int, mouseY: Int, partialTicks: Float) {
        if (grabbed !in cards) grabbed = null
        if (BrowserManager.pinned && grabbed == null) browser.move(mouseX, mouseY)
        else if (browser.captured) browser.close()
        else browser.clearHover()
        if (browser.captured || (grabbed == null && browser.hit(mouseX, mouseY))) return
        val card = grabbed ?: cards.lastOrNull { it.contains(mouseX, mouseY) } ?: return
        LegacyGfx.guarded {
            LegacyHud.begin()
            try {
                card.outline()
                val hint = I18n.text(if (card.resizable) "Drag corner to resize · Scroll list · Right-click to reset"
                    else "Drag to move · Right-click to reset")
                val x = (mouseX + 8).coerceIn(1, (width - mc.fontRenderer.getStringWidth(hint) - 6).coerceAtLeast(1))
                val y = if (mouseY < 20) mouseY + 10 else mouseY - 16
                LegacyHud.rect(x - 2, y - 2, x + mc.fontRenderer.getStringWidth(hint) + 2, y + 10, 0xE2191B26.toInt())
                LegacyHud.text(hint, x.toFloat(), y.toFloat(), -1, false)
            } finally { LegacyHud.end() }
        }
    }

    public override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
        if (grabbed != null || browser.captured) return
        if (browser.hit(mouseX, mouseY)) return browser.press(mouseX, mouseY, mouseButton)
        browser.leave()
        BrowserManager.focus(false)
        val card = cards.lastOrNull { it.contains(mouseX, mouseY) } ?: return
        when (mouseButton) {
            0 -> { grabbed = card; card.grab(mouseX, mouseY) }
            1 -> card.reset()
        }
    }

    public override fun mouseClickMove(mouseX: Int, mouseY: Int, clickedMouseButton: Int, timeSinceLastClick: Long) {
        if (clickedMouseButton == 0) grabbed?.drag(mouseX, mouseY)
        if (browser.captured) browser.move(mouseX, mouseY)
    }

    public override fun mouseMovedOrUp(mouseX: Int, mouseY: Int, state: Int) {
        super.mouseMovedOrUp(mouseX, mouseY, state)
        if (state < 0) return
        if (state == 0) grabbed = null
        if (browser.captured) browser.release(mouseX, mouseY, state)
    }

    override fun handleMouseInput() {
        super.handleMouseInput()
        val wheel = Mouse.getEventDWheel()
        if (wheel == 0 || grabbed != null || mc.currentScreen !== this) return
        scrollAt(Mouse.getEventX() * width / mc.displayWidth, height - Mouse.getEventY() * height / mc.displayHeight - 1, wheel)
    }

    internal fun scrollAt(x: Int, y: Int, wheel: Int) {
        if (browser.captured || browser.hit(x, y)) return browser.scroll(x, y, BrowserWheel.normalize(wheel))
        cards.lastOrNull { it.contains(x, y) }?.scroll?.invoke(if (wheel > 0) -1 else 1)
    }

    override fun keyTyped(typedChar: Char, keyCode: Int) {
        if (keyCode == Keyboard.KEY_ESCAPE && browser.resizing) return browser.cancelResize()
        if (keyCode == Keyboard.KEY_ESCAPE) return super.keyTyped(typedChar, keyCode)
        if (BrowserManager.pinned && grabbed == null && keyCode != BrowserManager.cursorKey) browser.key(keyCode)
    }

    override fun onGuiClosed() {
        grabbed = null
        cards.clear()
        browser.close()
        BrowserManager.cursorKey = 0
    }

    companion object {
        private var held = false
        private val binding get() = FancyMusic.instance.moduleManager.get(NeteaseMusicModule::class.java).keyCursor.value
        private fun pressed() = Keyboard.isCreated() && Display.isActive() && binding != Keys.NONE && LegacyPlatform.isKeyDown(binding)

        fun tick() {
            val cursor = mc.currentScreen as? HudCursorScreen
            val down = cursor?.keyHeld?.invoke() ?: pressed()
            val allowed = mc.thePlayer != null && mc.theWorld != null && !mc.gameSettings.hideGUI
            if (cursor != null && (!down || !allowed)) mc.displayGuiScreen(null)
            else if (!held && down && allowed && mc.currentScreen == null) {
                BrowserManager.cursorKey = binding
                mc.displayGuiScreen(HudCursorScreen())
            }
            held = down
        }
    }
}
