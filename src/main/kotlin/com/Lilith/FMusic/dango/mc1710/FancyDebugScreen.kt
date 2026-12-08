package com.Lilith.FMusic.dango.mc1710

import com.Lilith.FMusic.dango.FancyMusic
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.module.impls.music.DynamicIslandModule
import com.Lilith.FMusic.dango.module.impls.music.LyricsModule
import com.Lilith.FMusic.dango.module.impls.music.NeteaseMusicModule
import net.minecraft.client.gui.GuiButton
import net.minecraft.client.gui.GuiScreen
import org.lwjgl.input.Keyboard

internal class FancyDebugScreen(private val settings: LegacyMusicScreen) : GuiScreen() {
    private val modules get() = FancyMusic.instance.moduleManager
    private val lyrics get() = modules.get(LyricsModule::class.java)
    private val player get() = modules.get(NeteaseMusicModule::class.java)
    private val island get() = modules.get(DynamicIslandModule::class.java)

    private var left = 12
    private var top = 26
    private var dragX = 0
    private var dragY = 0
    private var dragging = false

    override fun doesGuiPauseGame() = false

    override fun initGui() {
        dragging = false
        place(left, top)
    }

    private fun place(x: Int, y: Int) {
        left = x.coerceIn(0, (width - PANEL_WIDTH).coerceAtLeast(0))
        top = y.coerceIn(0, (height - PANEL_HEIGHT).coerceAtLeast(0))
        buttonList.clear()
        fun button(id: Int, row: Int, label: String) = GuiButton(id, left + 8, top + 23 + row * 23, PANEL_WIDTH - 16, 20, label)
        fun checked(label: String, enabled: Boolean) = (if (enabled) "[x] " else "[ ] ") + I18n.text(label)
        buttonList.add(button(0, 0, I18n.text("Free camera")).also { it.enabled = FreecamScreen.canEnter(mc) })
        buttonList.add(button(1, 1, checked("3D lyrics", lyrics.worldMode.get())))
        buttonList.add(button(2, 2, checked("Wall lyrics", lyrics.wallMode.get())))
        buttonList.add(button(3, 3, checked("Wall lyric glow", lyrics.wallGlow.get())))
        buttonList.add(button(4, 4, checked("Dynamic Island", island.enabled)))
        buttonList.add(button(5, 5, checked("Bilibili request HUD", player.bilibiliHud.get())))
        buttonList.add(button(6, 6, I18n.text("Back to settings")))
    }

    internal fun openFreecam() {
        if (FreecamScreen.canEnter(mc)) mc.displayGuiScreen(FreecamScreen(this))
    }

    override fun actionPerformed(button: GuiButton) {
        when (button.id) {
            0 -> return openFreecam()
            1 -> lyrics.worldMode.toggle()
            2 -> lyrics.wallMode.toggle()
            3 -> lyrics.wallGlow.toggle()
            4 -> island.enabled = !island.enabled
            5 -> player.bilibiliHud.toggle()
            6 -> return mc.displayGuiScreen(settings)
        }
        place(left, top)
    }

    override fun drawScreen(mouseX: Int, mouseY: Int, partialTicks: Float) {
        drawRect(left, top, left + PANEL_WIDTH, top + PANEL_HEIGHT, 0xD0101822.toInt())
        drawRect(left, top, left + PANEL_WIDTH, top + 20, 0xE02F465B.toInt())
        drawString(fontRendererObj, I18n.text("Debug mode"), left + 8, top + 6, 0xFFFFFF)
        super.drawScreen(mouseX, mouseY, partialTicks)
    }

    override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
        if (mouseButton == 0 && mouseX in left until left + PANEL_WIDTH && mouseY in top until top + 20) {
            dragging = true
            dragX = mouseX - left
            dragY = mouseY - top
            return
        }
        super.mouseClicked(mouseX, mouseY, mouseButton)
        if (mouseButton != 0) player.handleHotkey(mouseButton - 100)
    }

    override fun mouseClickMove(mouseX: Int, mouseY: Int, button: Int, elapsed: Long) {
        if (dragging && button == 0) place(mouseX - dragX, mouseY - dragY)
    }

    override fun mouseMovedOrUp(mouseX: Int, mouseY: Int, button: Int) {
        if (button == 0) dragging = false
        super.mouseMovedOrUp(mouseX, mouseY, button)
    }

    override fun keyTyped(character: Char, code: Int) {
        if (code == Keyboard.KEY_ESCAPE || code == Keyboard.KEY_TAB) mc.displayGuiScreen(settings)
        else if (!Keyboard.isRepeatEvent()) player.handleHotkey(code)
    }

    override fun updateScreen() {
        if (mc.theWorld == null || mc.thePlayer?.isEntityAlive != true) mc.displayGuiScreen(null)
    }

    private companion object {
        const val PANEL_WIDTH = 168
        const val PANEL_HEIGHT = 188
    }
}
