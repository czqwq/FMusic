package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.ui.LayoutBounds
import net.minecraft.client.gui.ScaledResolution
import org.lwjgl.opengl.GL11
import kotlin.math.roundToInt

internal object ResizeFeedback {
    /** Draw last, outside the content clip. Keep the outline a constant physical thickness. */
    fun outline(box: LayoutBounds, scale: Float) {
        val l = (box.left * scale).roundToInt()
        val t = (box.top * scale).roundToInt()
        val r = (box.right * scale).roundToInt()
        val b = (box.bottom * scale).roundToInt()
        val factor = ScaledResolution(mc, mc.displayWidth, mc.displayHeight).scaleFactor
        LegacyGfx.guarded {
            LegacyHud.begin()
            try {
                GL11.glDisable(GL11.GL_SCISSOR_TEST)
                GL11.glScalef(1f / factor, 1f / factor, 1f)
                fun stroke(p: Int, w: Int, color: Int) {
                    LegacyHud.rect(l + p, t + p, r - p, t + p + w, color)
                    LegacyHud.rect(l + p, b - p - w, r - p, b - p, color)
                    LegacyHud.rect(l + p, t + p + w, l + p + w, b - p - w, color)
                    LegacyHud.rect(r - p - w, t + p + w, r - p, b - p - w, color)
                }
                stroke(0, 4, 0x88303030.toInt())
                stroke(1, 2, 0xffb0b0b0.toInt())
            } finally { LegacyHud.end() }
        }
    }
}
