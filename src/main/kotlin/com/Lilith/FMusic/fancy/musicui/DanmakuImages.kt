package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.music.DanmakuMedia
import com.Lilith.FMusic.fancy.music.LiveDanmaku
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.utils.Color

/** Keep the same advances before and after upload, including when a CDN image is missing. */
internal object DanmakuImages {
    private val shade = Color.BLACK.copy(a = 0.8f)
    private val avatarColor = Color.fromRGB(0x536583)

    fun beginFrame() = DanmakuImageCache.beginFrame()

    fun clear() = DanmakuImageCache.clear()

    fun avatar(ui: Ui, item: LiveDanmaku, x: Float, y: Float, size: Float) {
        val box = LayoutBounds(x, y, size, size)
        val texture = DanmakuImageCache.texture(item.media.avatar, true)
        if (texture != null) {
            ui.ctx.drawImage(box, texture)
            return
        }
        ui.card(box, avatarColor, size / 2f)
        val name = item.user.ifBlank { "?" }
        val first = name.take(name.offsetByCodePoints(0, 1))
        val fontSize = size * 0.55f
        ui.text(first, x + (size - ui.width(first, fontSize)) / 2f, y + size * 0.24f, fontSize, Color.WHITE)
    }

    /** Plain spans and indivisible picture tokens share one walk for measuring and rendering. */
    private inline fun spans(text: String, media: DanmakuMedia, emit: (String, String) -> Unit) {
        if (text.isEmpty()) return
        if (media.sticker.isNotEmpty() || media.emotes.isEmpty()) {
            emit(text, media.sticker)
            return
        }
        var start = 0
        var i = 0
        while (i < text.length) {
            val token = media.emotes.keys.firstOrNull { text.startsWith(it, i) }
            if (token.isNullOrEmpty()) {
                i++
                continue
            }
            if (i > start) emit(text.substring(start, i), "")
            emit(token, media.emotes.getValue(token))
            i += token.length
            start = i
        }
        if (start < text.length) emit(text.substring(start), "")
    }

    private fun pictureWidth(media: DanmakuMedia, size: Float): Float =
        size * 1.3f * (if (media.sticker.isEmpty()) 1f else media.stickerRatio) + 2f

    fun width(ui: Ui, text: String, media: DanmakuMedia, size: Float, font: String = Theme.FONT_REGULAR): Float {
        var result = 0f
        spans(text, media) { token, url ->
            result += if (url.isEmpty()) ui.width(token, size, font) else pictureWidth(media, size)
        }
        return result
    }

    private fun fittingEnd(ui: Ui, text: String, size: Float, maxWidth: Float, font: String): Int {
        var low = 0
        var high = text.codePointCount(0, text.length)
        while (low < high) {
            val mid = (low + high + 1) / 2
            val end = text.offsetByCodePoints(0, mid)
            if (ui.width(text.take(end), size, font) <= maxWidth) low = mid else high = mid - 1
        }
        return text.offsetByCodePoints(0, low)
    }

    fun split(ui: Ui, text: String, media: DanmakuMedia, size: Float, maxWidth: Float,
              font: String = Theme.FONT_REGULAR): Int {
        var remaining = maxWidth
        var end = 0
        spans(text, media) { token, url ->
            val w = if (url.isEmpty()) ui.width(token, size, font) else pictureWidth(media, size)
            if (w > remaining) {
                if (url.isNotEmpty()) return end
                return end + fittingEnd(ui, token, size, remaining, font)
            }
            remaining -= w
            end += token.length
        }
        return end
    }

    fun draw(ui: Ui, text: String, media: DanmakuMedia, x: Float, y: Float, size: Float, color: Color,
             font: String = Theme.FONT_REGULAR, maxWidth: Float = Float.MAX_VALUE, shadow: Boolean = false) {
        var pen = x
        fun label(value: String) {
            if (shadow) ui.text(value, pen + 1.5f, y + 1.5f, size, shade, font)
            ui.text(value, pen, y, size, color, font)
        }

        val clip = maxWidth < Float.MAX_VALUE && width(ui, text, media, size, font) > maxWidth
        val shown = if (clip) {
            val space = maxWidth - ui.width("…", size, font)
            if (space < 0f) return
            text.take(split(ui, text, media, size, space, font))
        } else text
        spans(shown, media) { token, url ->
            if (url.isEmpty()) {
                label(token)
                pen += ui.width(token, size, font)
            } else {
                val w = pictureWidth(media, size)
                val texture = DanmakuImageCache.texture(url, false)
                if (texture != null) {
                    ui.ctx.drawImage(LayoutBounds(pen + 1f, y - size * 0.18f, w - 2f, size * 1.3f), texture)
                } else {
                    val name = token.removeSurrounding("[", "]")
                    label(name.take(fittingEnd(ui, name, size, w, font)).ifBlank { "…" })
                }
                pen += w
            }
        }
        if (clip) label("…")
    }
}
