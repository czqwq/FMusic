package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.browser.BrowserManager
import net.minecraft.client.gui.GuiChat
import org.lwjgl.input.Mouse

/** GuiChat keeps keyboard focus and every mouse gesture that began outside the mini player. */
internal object BrowserChat {
    private var owner: GuiChat? = null
    private var overlay: BrowserOverlay? = null

    private fun current(chat: GuiChat): BrowserOverlay? {
        if (mc.currentScreen !== chat || !BrowserManager.pinned || mc.gameSettings.hideGUI) {
            close(chat)
            return null
        }
        if (owner !== chat) {
            owner?.let(::close)
            owner = chat
            overlay = BrowserOverlay(chat).also {
                it.move(Mouse.getX() * chat.width / mc.displayWidth, chat.height - Mouse.getY() * chat.height / mc.displayHeight - 1)
            }
        }
        return overlay
    }

    @JvmStatic fun draw(chat: GuiChat) {
        val editor = current(chat) ?: return
        BrowserRenderer.drawHud(chat.width, chat.height, editor)
    }

    @JvmStatic fun mouse(chat: GuiChat): Boolean {
        if (!BrowserManager.pinned && owner == null) return false
        val x = Mouse.getEventX() * chat.width / mc.displayWidth
        val y = chat.height - Mouse.getEventY() * chat.height / mc.displayHeight - 1
        val button = Mouse.getEventButton()
        return route(chat, x, y, button, button >= 0 && Mouse.getEventButtonState(), Mouse.getEventDWheel())
    }

    fun route(chat: GuiChat, x: Int, y: Int, button: Int = -1, down: Boolean = false, wheel: Int = 0): Boolean {
        val editor = current(chat) ?: return false
        val captured = editor.captured
        editor.move(x, y)
        if (!captured && !editor.hit(x, y)) {
            if (down) BrowserManager.focus(false)
            return false
        }
        when {
            button >= 0 && down -> editor.press(x, y, button)
            button >= 0 -> editor.release(x, y, button)
            wheel != 0 -> editor.scroll(x, y, BrowserWheel.normalize(wheel))
        }
        return true
    }

    @JvmStatic fun close(chat: GuiChat) {
        if (owner !== chat) return
        overlay?.close()
        overlay = null
        owner = null
    }
}
