package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.FancyClient
import com.Lilith.FMusic.dango.gfx.Texture
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.ShapeStyle
import com.Lilith.FMusic.dango.utils.Color
import java.awt.image.BufferedImage
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

internal class VinylRecord(private val ui: Ui) {
    private val arm = Spring(165f, 24f)
    private var rotation = 0f

    fun draw(disc: LayoutBounds, cover: Texture?, playing: Boolean) {
        val size = disc.width
        val radius = size / 2f
        val cx = disc.x + radius
        val cy = disc.y + radius
        val ctx = ui.ctx
        val rim = size * 0.035f
        ctx.drawShape(disc.expand(rim, rim), ShapeStyle(RIM, radius + rim, 1f, RIM_EDGE, bottomColor = RIM_BOTTOM))
        ctx.drawImage(disc, texture ?: createDisc().also { texture = it })

        val labelRadius = size * 0.337f
        if (playing) rotation = (rotation + ui.frameDt * 0.020f) % 360f
        ctx.pushTranslate(cx, cy, 0f)
        ctx.pushRotate(rotation, 0f, 0f, 1f)
        val label = LayoutBounds(-labelRadius, -labelRadius, labelRadius * 2f, labelRadius * 2f)
        ui.drawCover(label, cover, labelRadius)
        ctx.popTransform()
        ctx.popTransform()

        val pivot = cy - size * 0.76f
        val socket = size * 0.048f
        ui.card(LayoutBounds(cx - socket, pivot - socket, socket * 2f, socket * 2f), SOCKET, socket)
        ctx.pushTranslate(cx, pivot, 0f)
        ctx.pushRotate(31f * arm.tick(if (playing) 1f else 0f).coerceIn(0f, 1f), 0f, 0f, 1f)
        ctx.pushScale(size, size, 1f)
        segment(0f, 0f, 0.118f, 0.115f)
        segment(0.118f, 0.115f, 0.217f, 0.183f)
        segment(0.217f, 0.183f, 0.327f, 0.204f)
        segment(0.327f, 0.204f, 0.431f, 0.218f)
        ctx.pushTranslate(0.436f, 0.219f, 0f)
        ctx.pushRotate(8f, 0f, 0f, 1f)
        ui.card(LayoutBounds(-0.040f, -0.015f, 0.085f, 0.030f), METAL, 0.006f)
        ui.card(LayoutBounds(0.035f, -0.023f, 0.055f, 0.046f), Color.WHITE, 0.009f)
        ctx.popTransform()
        ctx.popTransform()
        ctx.popTransform()
        ctx.popTransform()
        ctx.popTransform()

        val cap = size * 0.027f
        ui.card(LayoutBounds(cx - cap, pivot - cap, cap * 2f, cap * 2f), Color.WHITE, cap)
        val pin = cap * 0.37f
        ui.card(LayoutBounds(cx - pin, pivot - pin, pin * 2f, pin * 2f), METAL, pin)
    }

    private fun segment(x1: Float, y1: Float, x2: Float, y2: Float) {
        val ctx = ui.ctx
        val dx = x2 - x1
        val dy = y2 - y1
        ctx.pushTranslate(x1, y1, 0f)
        ctx.pushRotate(Math.toDegrees(atan2(dy, dx).toDouble()).toFloat(), 0f, 0f, 1f)
        ui.card(LayoutBounds(-0.008f, -0.008f, hypot(dx, dy) + 0.016f, 0.016f), METAL, 0.008f)
        ctx.popTransform()
        ctx.popTransform()
    }

    companion object {
        private val RIM = Color.fromHex("#465053")
        private val RIM_BOTTOM = Color.fromHex("#2F3538")
        private val RIM_EDGE = Color.fromHex("#4D5559")
        private val SOCKET = Color.fromHex("#30383C")
        private val METAL = Color.fromHex("#DBDFE2")
        private var texture: Texture? = null

        private fun createDisc(): Texture {
            val size = 512
            val center = size / 2f
            val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until size) {
                for (x in 0 until size) {
                    val dx = x + 0.5f - center
                    val dy = y + 0.5f - center
                    val r = hypot(dx, dy)
                    if (r > center + 0.5f) continue
                    val light = dy / r.coerceAtLeast(1f)
                    val sheen = light * light * 20f
                    val groove = 2.3f * cos(r * 1.68f) + 1.4f * cos(r * 0.34f)
                    val edge = when {
                        r > center - 3f -> -9f
                        r > center - 10f -> 4f
                        else -> 0f
                    }
                    val value = (15f + sheen + groove + edge).roundToInt().coerceIn(5, 47)
                    val alpha = ((center + 0.5f - r).coerceIn(0f, 1f) * 255f).roundToInt()
                    image.setRGB(x, y, (alpha shl 24) or (value * 0x010101))
                }
            }
            return FancyClient.gfx.textures.upload("fancy_vinyl", image)
        }
    }
}
