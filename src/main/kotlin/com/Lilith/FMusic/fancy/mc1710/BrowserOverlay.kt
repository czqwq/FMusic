package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.browser.BrowserManager
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.CursorShape
import org.lwjgl.input.Keyboard
import net.minecraft.client.gui.GuiScreen
import org.lwjgl.opengl.GL11
import java.net.URI
import kotlin.math.roundToInt

/** Pointer capture for the browser surface and its title bar. Shared by the HUD cursor and chat. */
internal class BrowserOverlay(private val screen: GuiScreen) {
    private val width get() = screen.width
    private val height get() = screen.height
    val captured get() = dragging || resizing || pressed >= 0
    val resizing get() = initial != null
    private var initial: Area? = null
    private var preview: Area? = null
    private var initialWidth = 0
    private var initialHeight = 0
    private var resizeEdges = 0
    private var mx = -1
    private var my = -1
    private var tip = ""
    private var tipSince = 0L
    private var clicks = 1
    private var lastButton = -1
    private var lastX = 0
    private var lastY = 0
    private var lastClick = 0L
    fun hit(x: Int, y: Int) = BrowserManager.pinned && bounds(width, height).let {
        x in it.left - GRIP until it.right + GRIP && y in it.header - GRIP until it.bottom + GRIP
    }
    internal class Area(val left: Int, val top: Int, val width: Int, val height: Int) {
        val right = left + width
        val bottom = top + height
        val header = top - headerHeight
        val controls = header + HEADER
        fun edgesAt(x: Int, y: Int): Int {
            if (x !in left - GRIP until right + GRIP || y !in header - GRIP until bottom + GRIP) return 0
            val h = when {
                x < left + 2 -> LEFT
                x >= right - 2 -> RIGHT
                else -> 0
            }
            val v = when {
                y < header + 2 -> TOP
                y >= bottom - 2 -> BOTTOM
                else -> 0
            }
            return h or v
        }
        fun contains(x: Int, y: Int) = x in left until right && y in top until bottom
        fun pageX(x: Int) = ((x - left) * BrowserManager.width / width).coerceIn(0, BrowserManager.width - 1)
        fun pageY(y: Int) = ((y - top) * BrowserManager.height / height).coerceIn(0, BrowserManager.height - 1)
    }

    private var dragX = 0
    private var dragY = 0
    private var dragging = false
    private var pressed = -1
    private var hoverX = -1
    private var hoverY = -1


    fun drawControls(a: Area) {
        if (resizing && !validDrag(a)) cancelResize()
        if (BrowserManager.documentPip) drawDocumentBar(a, mx, my) else drawBar(a)
        val hot = if (resizing) resizeEdges else if (!captured) a.edgesAt(mx, my) else 0
        val xAxis = when {
            hot and LEFT != 0 -> -1
            hot and RIGHT != 0 -> 1
            else -> 0
        }
        val yAxis = when {
            hot and TOP != 0 -> -1
            hot and BOTTOM != 0 -> 1
            else -> 0
        }
        NativeCursor.show(screen, CursorShape.resize(xAxis, yAxis))
        if (resizing) {
            tip = ""
            return
        }
        val edgeColor = 0xff8fc7ff.toInt()
        if (hot and LEFT != 0) LegacyHud.rect(a.left - 1, a.header, a.left + 1, a.bottom, edgeColor)
        if (hot and RIGHT != 0) LegacyHud.rect(a.right - 1, a.header, a.right + 1, a.bottom, edgeColor)
        if (hot and TOP != 0) LegacyHud.rect(a.left, a.header - 1, a.right, a.header + 1, edgeColor)
        if (hot and BOTTOM != 0) LegacyHud.rect(a.left, a.bottom - 1, a.right, a.bottom + 1, edgeColor)
        val close = a.right - CLOSE_W
        val restore = close - restoreWidth
        val hint = when {
            captured || hot != 0 || my !in a.header until minOf(a.top, a.controls) -> ""
            mx in close until a.right -> "Close"
            mx in restore until close -> "Back to tab"
            else -> ""
        }
        if (tip != hint) {
            tip = hint
            tipSince = System.nanoTime()
        }
        if (hint.isEmpty() || System.nanoTime() - tipSince < 350_000_000L) return
        val label = I18n.text(hint)
        val w = mc.fontRenderer.getStringWidth(label) + 10
        val scale = (2f * width / mc.displayWidth).coerceIn(0.5f, 1f)
        val x = (mx - w * scale / 2f).coerceIn(2f, (width - w * scale - 2f).coerceAtLeast(2f))
        val y = minOf(a.controls, a.top) + 1f
        GL11.glPushMatrix()
        try {
            GL11.glTranslatef(x, y, 0f)
            GL11.glScalef(scale, scale, 1f)
            LegacyHud.rect(0, 0, w, 16, 0xffbbbbbb.toInt())
            LegacyHud.rect(1, 1, w - 1, 15, 0xff292929.toInt())
            LegacyHud.text(label, 5f, 4f, -1, false)
        } finally { GL11.glPopMatrix() }
    }

    private fun drawBar(a: Area) {
        LegacyHud.rect(a.left - 1, a.header, a.right + 1, a.top, 0xF41A1D29.toInt())
        fun button(left: Int, right: Int, text: String, y: Int = a.header) {
            if (mx in left until right && my in y until y + HEADER) {
                LegacyHud.rect(left, y, right, y + HEADER, 0xFF414B65.toInt())
            }
            val x = (left + right - mc.fontRenderer.getStringWidth(text)) / 2f
            LegacyHud.text(text, x, y + 4f, -1, false)
        }
        val muteX = a.right - CLOSE_W - RESTORE_W - MUTE_W
        button(a.left, muteX, I18n.text("Drag"))
        button(muteX, muteX + MUTE_W, I18n.text(if (BrowserManager.muted) "Unmute" else "Mute"))
        button(a.right - CLOSE_W - RESTORE_W, a.right - CLOSE_W, I18n.text("Restore"))
        button(a.right - CLOSE_W, a.right, "×")
        if (a.controls < a.top) {
            val labels = arrayOf("-5s", "+5s", I18n.text("Play / Pause"), I18n.text("Vol-"), I18n.text("Vol+"))
            for (i in labels.indices) {
                button(a.left + a.width * edges[i] / 100, a.left + a.width * edges[i + 1] / 100, labels[i], a.controls)
            }
        }
    }

    // Only the origin and window controls belong to the host. Everything below is site content.
    private fun drawDocumentBar(a: Area, mx: Int, my: Int) {
        val origin = runCatching {
            val uri = URI(BrowserManager.url)
            uri.scheme + "://" + uri.host.orEmpty() + if (uri.port < 0) "" else ":" + uri.port
        }.getOrDefault("")
        val ink = 0xffe6e6e6.toInt()
        val background = 0xff2e2e2e.toInt()
        LegacyHud.rect(a.left - 1, a.header, a.right + 1, a.top, background)
        val close = a.right - CLOSE_W
        val restore = close - DOC_RESTORE_W
        if (my in a.header until a.top && mx in restore until a.right) {
            if (mx >= close) LegacyHud.rect(close, a.header, a.right, a.top, 0xffba3544.toInt())
            else LegacyHud.rect(restore, a.header, close, a.top, 0xff484848.toInt())
        }
        GL11.glPushMatrix()
        try {
            GL11.glTranslatef(a.left.toFloat(), a.header.toFloat(), 0f)
            GL11.glScalef(0.5f, 0.5f, 1f)
            val x = (restore - a.left) * 2
            fun outline(left: Int, y: Int, w: Int, h: Int) {
                LegacyHud.rect(left, y, left + w, y + h, ink)
                LegacyHud.rect(left + 1, y + 1, left + w - 1, y + h - 1, background)
            }
            val secure = origin.startsWith("https://")
            if (secure) {
                outline(11, 6, 6, 7)
                outline(9, 10, 10, 8)
            }
            val start = if (secure) 26 else 10
            val label = mc.fontRenderer.trimStringToWidth(origin, (x - start - 4).coerceAtLeast(0))
            LegacyHud.text(label, start.toFloat(), 8f, ink, false)
            outline(x + 10, 7, 14, 10)
            LegacyHud.rect(x + 17, 12, x + 25, 18, ink)
            for (i in 0..10) {
                LegacyHud.rect(x + 47 + i, 7 + i, x + 49 + i, 8 + i, ink)
                LegacyHud.rect(x + 47 + i, 17 - i, x + 49 + i, 18 - i, ink)
            }
        } finally { GL11.glPopMatrix() }
    }

    fun move(mouseX: Int, mouseY: Int) {
        mx = mouseX
        my = mouseY
        val area = bounds(width, height)
        val original = initial
        if (original != null) {
            resize(original, mouseX - dragX, mouseY - dragY)
        } else if (dragging) {
            anchorX = ((mouseX - dragX - PAD).toFloat() / (width - area.width - 2 * PAD).coerceAtLeast(1)).coerceIn(0f, 1f)
            anchorY = ((mouseY - dragY - PAD - headerHeight).toFloat() /
                (height - area.height - 2 * PAD - headerHeight).coerceAtLeast(1)).coerceIn(0f, 1f)
        } else if (pressed >= 0 || area.contains(mouseX, mouseY) && area.edgesAt(mouseX, mouseY) == 0) {
            val x = area.pageX(mouseX)
            val y = area.pageY(mouseY)
            if (x != hoverX || y != hoverY) {
                BrowserManager.move(x, y)
                hoverX = x
                hoverY = y
            }
        } else {
            leave()
        }
    }

    fun clearHover() {
        mx = -1
        my = -1
        leave()
        NativeCursor.show(screen, null)
    }

    fun leave() {
        if (hoverX >= 0) BrowserManager.move(hoverX, hoverY, true)
        hoverX = -1
        hoverY = -1
    }

    fun drawPreview() {
        val p = preview ?: return
        ResizeFeedback.outline(LayoutBounds(p.left.toFloat(), p.header.toFloat(), p.width.toFloat(),
            (p.bottom - p.header).toFloat()), LegacyPlatform.guiScale.toFloat())
    }

    private fun validDrag(a: Area) = width == initialWidth && height == initialHeight &&
        initial?.header == a.header && a.top - a.header == headerHeight

    fun cancelResize() {
        initial = null
        preview = null
    }

    private fun resize(a: Area, dx: Int, dy: Int) {
        if (!validDrag(a)) return cancelResize()
        val minW = minOf(minWidth, a.width)
        val minH = minOf(MIN_HEIGHT, a.height)
        val left = if (resizeEdges and LEFT != 0) (a.left + dx).coerceIn(PAD, a.right - minW) else a.left
        val right = if (resizeEdges and RIGHT != 0) (a.right + dx).coerceIn(a.left + minW, width - PAD) else a.right
        val top = if (resizeEdges and TOP != 0) (a.top + dy).coerceIn(PAD + headerHeight, a.bottom - minH) else a.top
        val bottom = if (resizeEdges and BOTTOM != 0) (a.bottom + dy).coerceIn(a.top + minH, height - PAD) else a.bottom
        preview = Area(left, top, right - left, bottom - top)
    }

    private fun commit(a: Area) {
        if (a.width == initial?.width && a.height == initial?.height) return
        fraction = a.width.toFloat() / width
        heightFraction = a.height.toFloat() / height
        anchorX = (a.left - PAD).toFloat() / (width - a.width - 2 * PAD).coerceAtLeast(1)
        anchorY = (a.header - PAD).toFloat() / (height - a.height - 2 * PAD - headerHeight).coerceAtLeast(1)
    }

    fun press(mouseX: Int, mouseY: Int, mouseButton: Int) {
        if (captured) return
        val a = bounds(width, height)
        val sides = a.edgesAt(mouseX, mouseY)
        if (mouseButton == 0 && sides != 0) {
            leave()
            initial = a
            initialWidth = width
            initialHeight = height
            preview = a
            resizeEdges = sides
            dragX = mouseX
            dragY = mouseY
            return
        }
        if (a.contains(mouseX, mouseY)) {
            if (mouseButton == 3) return BrowserManager.back()
            if (mouseButton == 4) return BrowserManager.forward()
            if (mouseButton !in 0..2) return
            pressed = mouseButton
            val now = System.nanoTime()
            clicks = if (mouseButton == lastButton && now - lastClick < 400_000_000L &&
                kotlin.math.abs(mouseX - lastX) <= 3 && kotlin.math.abs(mouseY - lastY) <= 3) 2 else 1
            lastClick = now
            lastButton = if (clicks == 2) -1 else mouseButton
            lastX = mouseX
            lastY = mouseY
            hoverX = a.pageX(mouseX)
            hoverY = a.pageY(mouseY)
            BrowserManager.focus(true)
            BrowserManager.move(hoverX, hoverY)
            BrowserManager.button(hoverX, hoverY, pressed, false, clicks)
            return
        }
        if (mouseX !in a.left until a.right || mouseY !in a.header until a.top) return
        if (mouseButton == 1) {
            anchorX = 1f
            anchorY = 0f
            fraction = 0.32f
            heightFraction = 0f
            return
        }
        if (mouseButton != 0) return
        if (mouseY >= a.controls) {
            when ((1 until edges.size).first { mouseX < a.left + a.width * edges[it] / 100 }) {
                1 -> BrowserManager.media("seek", -5.0)
                2 -> BrowserManager.media("seek", 5.0)
                3 -> BrowserManager.media("toggle", 0.0)
                4 -> BrowserManager.media("volume", -0.1)
                5 -> BrowserManager.media("volume", 0.1)
            }
            return
        }
        when {
            mouseX >= a.right - CLOSE_W -> {
                close()
                if (BrowserManager.documentPip) BrowserManager.restore() else BrowserManager.close()
            }
            mouseX >= a.right - CLOSE_W - restoreWidth -> {
                BrowserManager.restore()
                mc.displayGuiScreen(BrowserScreen(null))
            }
            !BrowserManager.documentPip && mouseX >= a.right - CLOSE_W - RESTORE_W - MUTE_W -> BrowserManager.mute(!BrowserManager.muted)
            else -> {
                dragging = true
                dragX = mouseX - a.left
                dragY = mouseY - a.top
            }
        }
    }

    fun release(mouseX: Int, mouseY: Int, state: Int) {
        if (state == 0 && (dragging || resizing)) {
            move(mouseX, mouseY)
            preview?.let(::commit)
            cancelResize()
            dragging = false
        }
        if (pressed >= 0 && state == pressed) {
            val a = bounds(width, height)
            BrowserManager.button(a.pageX(mouseX), a.pageY(mouseY), pressed, true, clicks)
            pressed = -1
        }
    }

    fun key(keyCode: Int) {
        if (!mediaControls || Keyboard.isRepeatEvent()) return
        when (keyCode) {
            Keyboard.KEY_SPACE -> BrowserManager.media("toggle", 0.0)
            Keyboard.KEY_LEFT -> BrowserManager.media("seek", -5.0)
            Keyboard.KEY_RIGHT -> BrowserManager.media("seek", 5.0)
            Keyboard.KEY_DOWN -> BrowserManager.media("volume", -0.1)
            Keyboard.KEY_UP -> BrowserManager.media("volume", 0.1)
        }
    }

    fun scroll(x: Int, y: Int, wheel: Int) {
        if (captured || !hit(x, y)) return
        val a = bounds(width, height)
        if (a.contains(x, y)) {
            BrowserManager.wheel(a.pageX(x), a.pageY(y), wheel)
            return
        }
        val minScale = maxOf(minWidth.toFloat() / a.width, MIN_HEIGHT.toFloat() / a.height)
        val maxScale = minOf((width - 2 * PAD).toFloat() / a.width, (height - 2 * PAD - headerHeight).toFloat() / a.height)
        val scale = (1f + (if (wheel > 0) 12f else -12f) / a.width).coerceIn(minOf(minScale, maxScale), maxScale)
        fraction = a.width * scale / width
        if (heightFraction > 0f) heightFraction = a.height * scale / height
    }

    fun close() {
        if (pressed >= 0) BrowserManager.button(hoverX, hoverY, pressed, true, clicks)
        pressed = -1
        dragging = false
        cancelResize()
        NativeCursor.close(screen)
        tip = ""
        leave()
        BrowserManager.focus(false)
    }

    companion object {
        private const val HEADER = 16
        private val mediaControls get() = BrowserManager.canPinVideo && BrowserManager.canUseTabs && !BrowserManager.documentPip
        private val headerHeight get() = if (BrowserManager.documentPip) 12 else if (mediaControls) 2 * HEADER else HEADER
        private val edges = intArrayOf(0, 15, 30, 70, 85, 100)
        private const val PAD = 5
        private const val GRIP = 3
        private const val LEFT = 1
        private const val RIGHT = 2
        private const val TOP = 4
        private const val BOTTOM = 8
        private const val MIN_HEIGHT = 72
        private val minWidth get() = if (BrowserManager.documentPip) 128 else 170
        private val restoreWidth get() = if (BrowserManager.documentPip) DOC_RESTORE_W else RESTORE_W
        private const val CLOSE_W = 18
        private const val RESTORE_W = 42
        private const val DOC_RESTORE_W = 17
        private const val MUTE_W = 42
        private val settings get() = FancyMusic.instance.moduleManager.get(NeteaseMusicModule::class.java)
        private var anchorX: Float
            get() = settings.hudBrowserX.value
            set(value) = settings.hudBrowserX.setValue(value)
        private var anchorY: Float
            get() = settings.hudBrowserY.value
            set(value) = settings.hudBrowserY.setValue(value)
        private var fraction: Float
            get() = settings.hudBrowserSize.value
            set(value) = settings.hudBrowserSize.setValue(value)

        private var heightFraction: Float
            get() = settings.hudBrowserHeight.value
            set(value) = settings.hudBrowserHeight.setValue(value)

        /** Normalized anchors keep the video and its controls on screen after GUI/resolution changes. */
        fun bounds(width: Int, height: Int): Area {
            val maxH = (height - 2 * PAD - headerHeight).coerceAtLeast(1)
            val auto = heightFraction <= 0f
            val maxW = minOf(width - 2 * PAD, if (auto) maxH * 16 / 9 else width).coerceAtLeast(1)
            val w = (width * fraction).roundToInt().coerceIn(minOf(minWidth, maxW), maxW)
            val h = if (auto) (w * 9f / 16).roundToInt().coerceAtLeast(1)
                else (height * heightFraction).roundToInt().coerceIn(minOf(MIN_HEIGHT, maxH), maxH)
            return Area(PAD + ((width - w - 2 * PAD) * anchorX).roundToInt(),
                PAD + headerHeight + ((height - h - 2 * PAD - headerHeight) * anchorY).roundToInt(), w, h)
        }
    }
}
