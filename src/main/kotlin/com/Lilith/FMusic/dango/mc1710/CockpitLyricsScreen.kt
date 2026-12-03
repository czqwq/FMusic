package com.Lilith.FMusic.dango.mc1710

import com.Lilith.FMusic.dango.DangoMusic
import com.Lilith.FMusic.dango.module.impls.music.LyricsModule
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiScreen
import org.lwjgl.input.Keyboard
import org.lwjgl.input.Mouse
import org.lwjgl.opengl.Display

/** Gives the lyric panel a cursor while the user holds Left Alt. */
internal class CockpitLyricsScreen(private val lyrics: LyricsModule) : GuiScreen() {
    var offset = 0
    private var rectangle: IntArray? = null
    private var hits = emptyList<Pair<IntRange, Long>>()

    fun updatePanel(x: Int, y: Int, width: Int, height: Int, rows: List<Pair<IntRange, Long>>) {
        rectangle = intArrayOf(x, y, x + width, y + height)
        hits = rows
    }

    fun clearPanel() {
        rectangle = null
        hits = emptyList()
    }

    private fun inside(x: Int, y: Int): Boolean = rectangle?.let { x >= it[0] && x < it[2] && y >= it[1] && y < it[3] } == true

    override fun doesGuiPauseGame() = false

    override fun drawScreen(mouseX: Int, mouseY: Int, partialTicks: Float) {
        lyrics.renderCockpit(this, mouseX, mouseY)
    }

    override fun handleMouseInput() {
        super.handleMouseInput()
        val wheel = Mouse.getEventDWheel()
        if (wheel == 0) return
        val x = Mouse.getEventX() * width / mc.displayWidth
        val y = height - Mouse.getEventY() * height / mc.displayHeight - 1
        if (inside(x, y)) offset = (offset + if (wheel > 0) -1 else 1).coerceIn(-10000, 10000)
    }

    override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
        if (mouseButton != 0 || !inside(mouseX, mouseY)) return
        val time = hits.firstOrNull { mouseY in it.first }?.second ?: return
        lyrics.seekCockpit(time)
        offset = 0
    }

    companion object {
        private var held = false

        fun tick() {
            if (!Keyboard.isCreated()) return
            val mc = Minecraft.getMinecraft()
            val pressed = Display.isActive() && Keyboard.isKeyDown(Keyboard.KEY_LMENU)
            val module = DangoMusic.instance.moduleManager.get(LyricsModule::class.java)
            val allowed = module.cockpitMouseAvailable() && mc.thePlayer != null && (!mc.gameSettings.hideGUI || module.lyricsWithF1.get())
            if (mc.currentScreen is CockpitLyricsScreen && (!pressed || !allowed)) mc.displayGuiScreen(null)
            else if (pressed && !held && allowed && mc.currentScreen == null) mc.displayGuiScreen(CockpitLyricsScreen(module))
            held = pressed
        }
    }
}
