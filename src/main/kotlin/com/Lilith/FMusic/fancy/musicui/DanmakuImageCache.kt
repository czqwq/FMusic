package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.gfx.Texture
import com.Lilith.FMusic.fancy.music.DanmakuMedia
import java.awt.AlphaComposite
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.metadata.IIOMetadataNode
import javax.imageio.stream.MemoryCacheImageInputStream

/** No credentials, disk cache or redirects. Only the worker pool touches the network and ImageIO. */
internal object DanmakuImageCache {
    private const val MAX_BYTES = 2 * 1024 * 1024
    private const val MAX_FRAMES = 24
    private val worker = ThreadPoolExecutor(2, 2, 20L, TimeUnit.SECONDS, ArrayBlockingQueue(24),
        { task -> Thread(task, "FancyMusic-Live-Image").apply { isDaemon = true } }).apply {
        allowCoreThreadTimeOut(true)
    }
    private data class Frame(var pixels: BufferedImage?, val endMs: Int, var texture: Texture? = null)
    private class Entry(var task: Future<List<Frame>>?) {
        var frames: List<Frame> = emptyList()
        var start = 0L
        var lastUse = 0L
        fun release() {
            task?.cancel(true)
            frames.forEach { frame -> frame.texture?.let { FancyClient.gfx.textures.delete(it) } }
        }
    }

    // Render-thread-only cache. No worker retains an Entry or uploads a texture.
    private val entries = LinkedHashMap<String, Entry>(64, 0.75f, true)
    private var now = 0L
    private var uploads = 0
    private var frameCount = 0

    fun clear() {
        entries.values.forEach { it.release() }
        entries.clear()
        worker.purge()
        frameCount = 0
    }

    fun beginFrame() {
        now = System.nanoTime()
        uploads = 0
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val item = iterator.next()
            if (entries.size <= 80 && frameCount <= 192 && now - item.lastUse < 60_000_000_000L) break
            frameCount -= item.frames.size
            iterator.remove()
            item.release()
        }
    }

    fun texture(url: String, avatar: Boolean): Texture? {
        if (url.isEmpty()) return null
        val key = if (avatar) "face:$url" else url
        val item = entries[key] ?: run {
            if (entries.size >= 112) return null
            val safe = DanmakuMedia.cdn(url).ifEmpty { return null }
            val task = try {
                worker.submit<List<Frame>> { decode(download(safe), avatar) }
            } catch (_: RejectedExecutionException) {
                return null
            }
            Entry(task).also { entries[key] = it }
        }
        item.lastUse = now
        item.task?.let {
            if (!it.isDone) return null
            item.task = null
            item.start = now
            item.frames = runCatching { it.get() }.getOrDefault(emptyList())
            frameCount += item.frames.size
        }
        // Keep failed downloads as negative cache entries to avoid hammering the CDN.
        if (item.frames.isEmpty()) {
            if (now - item.start > 60_000_000_000L) entries.remove(key)
            return null
        }
        val time = ((now - item.start) / 1_000_000L) % item.frames.last().endMs
        val frame = item.frames.first { it.endMs > time }
        frame.pixels?.let {
            if (uploads >= 4) return item.frames.firstOrNull { it.texture != null }?.texture
            frame.texture = FancyClient.gfx.textures.upload("fancy_live", it)
            frame.pixels = null
            uploads++
        }
        return frame.texture
    }

    private fun download(url: String): ByteArray {
        val connection = URL(url).openConnection() as HttpURLConnection
        val start = System.nanoTime()
        try {
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Referer", "https://live.bilibili.com/")
            check(connection.responseCode == 200 && connection.contentLengthLong <= MAX_BYTES)
            return connection.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    check(!Thread.currentThread().isInterrupted && System.nanoTime() - start < 10_000_000_000L)
                    val n = input.read(buffer)
                    if (n < 0) break
                    check(out.size() + n <= MAX_BYTES)
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun decode(bytes: ByteArray, avatar: Boolean): List<Frame> {
        MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
            val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return emptyList()
            try {
                val gif = reader.formatName.equals("gif", true)
                reader.setInput(input, true, !gif)
                if (gif && !avatar) return decodeGif(reader)
                checkSize(reader.getWidth(0), reader.getHeight(0))
                return listOf(Frame(resize(reader.read(0), avatar), 1000))
            } finally {
                reader.dispose()
            }
        }
    }

    private fun checkSize(w: Int, h: Int) {
        require(w in 1..2048 && h in 1..2048 && w.toLong() * h <= 2_097_152L)
    }

    private fun resize(src: BufferedImage, avatar: Boolean): BufferedImage {
        val size = if (avatar) 64 else 96
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            if (avatar) {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.fill(Ellipse2D.Float(0f, 0f, size.toFloat(), size.toFloat()))
                g.composite = AlphaComposite.SrcIn
            }
            g.drawImage(src, 0, 0, size, size, null)
        } finally {
            g.dispose()
        }
        return image
    }

    private fun decodeGif(reader: ImageReader): List<Frame> {
        val stream = reader.streamMetadata.getAsTree("javax_imageio_gif_stream_1.0") as IIOMetadataNode
        val screen = stream.getElementsByTagName("LogicalScreenDescriptor").item(0) as IIOMetadataNode
        val w = screen.getAttribute("logicalScreenWidth").toInt()
        val h = screen.getAttribute("logicalScreenHeight").toInt()
        checkSize(w, h)
        val canvas = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val result = mutableListOf<Frame>()
        var end = 0
        for (i in 0 until minOf(MAX_FRAMES, 8_388_608 / (w * h))) {
            if (Thread.currentThread().isInterrupted) break
            val meta = try {
                reader.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0") as IIOMetadataNode
            } catch (_: IndexOutOfBoundsException) {
                break
            }
            val desc = meta.getElementsByTagName("ImageDescriptor").item(0) as IIOMetadataNode
            val control = meta.getElementsByTagName("GraphicControlExtension").item(0) as? IIOMetadataNode
            val x = desc.getAttribute("imageLeftPosition").toInt()
            val y = desc.getAttribute("imageTopPosition").toInt()
            val fw = reader.getWidth(i)
            val fh = reader.getHeight(i)
            checkSize(fw, fh)
            require(x >= 0 && y >= 0 && x + fw <= w && y + fh <= h)
            val disposal = control?.getAttribute("disposalMethod")
            val previous = if (disposal == "restoreToPrevious") canvas.getRGB(x, y, fw, fh, null, 0, fw) else null
            end += ((control?.getAttribute("delayTime")?.toIntOrNull() ?: 10) * 10).coerceIn(40, 5000)
            val g = canvas.createGraphics()
            try {
                g.drawImage(reader.read(i), x, y, null)
                result += Frame(resize(canvas, false), end)
                if (previous != null) canvas.setRGB(x, y, fw, fh, previous, 0, fw)
                if (disposal == "restoreToBackgroundColor") {
                    g.composite = AlphaComposite.Clear
                    g.fillRect(x, y, fw, fh)
                }
            } finally {
                g.dispose()
            }
        }
        return result
    }
}
