package com.Lilith.FMusic.fancy.browser

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.gfx.Texture
import com.Lilith.FMusic.fancy.musicui.Ui
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import java.awt.image.BufferedImage
import java.net.URI
import java.util.Base64
import java.util.Locale

/** The browser sends fixed-size RGBA pixels. No remote URLs or image decoders run in the game. */
internal object BrowserFavicons {
    private const val SIDE = 32
    private const val BYTES = SIDE * SIDE * 4
    private const val MAX_SITES = 32
    private val byTab = mutableMapOf<Int, String>()
    private val byOrigin = linkedMapOf<String, String>()
    private val uploaded = mutableMapOf<String, Texture>()
    private var dirty = false

    private fun origin(url: String): String? {
        val uri = try { URI(url) } catch (_: java.net.URISyntaxException) { return null }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
        return "$scheme://$host:$port"
    }

    @Synchronized fun accept(arg: String) {
        val id = arg.substringBefore(' ').toIntOrNull() ?: return
        val tab = BrowserManager.tabs.firstOrNull { it.id == id } ?: return
        val encoded = arg.substringAfter(' ', "")
        if (encoded.isEmpty()) {
            if (byTab.remove(id) != null) dirty = true
            return
        }
        if (encoded.length != (BYTES + 2) / 3 * 4) return
        val key = origin(tab.url) ?: return
        byTab[id] = encoded
        byOrigin.remove(key)
        byOrigin[key] = encoded
        if (byOrigin.size > MAX_SITES) byOrigin.remove(byOrigin.keys.first())
        dirty = true
    }

    @Synchronized fun retain(ids: Collection<Int>) {
        if (byTab.keys.retainAll(ids)) dirty = true
    }

    @Synchronized fun clear() {
        byTab.clear()
        byOrigin.clear()
        dirty = true
    }

    /** Called on the render thread, including after the browser process exits. */
    @Synchronized fun flush() {
        if (!dirty) return
        val entries = uploaded.iterator()
        while (entries.hasNext()) {
            val (key, texture) = entries.next()
            if (key !in byTab.values && key !in byOrigin.values) {
                FancyClient.gfx.textures.delete(texture)
                entries.remove()
            }
        }
        dirty = false
    }

    @Synchronized fun draw(ui: Ui, id: Int, x: Float, y: Float, size: Float = 14f): Boolean {
        return drawIcon(ui, byTab[id] ?: return false, x, y, size)
    }

    @Synchronized fun draw(ui: Ui, url: String, x: Float, y: Float, size: Float = 14f): Boolean {
        val key = origin(url) ?: return false
        return drawIcon(ui, byOrigin[key] ?: return false, x, y, size)
    }

    private fun drawIcon(ui: Ui, encoded: String, x: Float, y: Float, size: Float): Boolean {
        val texture = uploaded.getOrPut(encoded) {
            val bytes = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) { return false }
            if (bytes.size != BYTES) return false
            val image = BufferedImage(SIDE, SIDE, BufferedImage.TYPE_INT_ARGB)
            fun channel(i: Int) = bytes[i].toInt() and 255
            for (i in 0 until SIDE * SIDE) {
                val p = i * 4
                val argb = (channel(p + 3) shl 24) or (channel(p) shl 16) or (channel(p + 1) shl 8) or channel(p + 2)
                image.setRGB(i % SIDE, i / SIDE, argb)
            }
            FancyClient.gfx.textures.upload("fancy_browser_icon", image)
        }
        ui.ctx.drawImage(LayoutBounds(x - size / 2f, y - size / 2f, size, size), texture)
        return true
    }
}
