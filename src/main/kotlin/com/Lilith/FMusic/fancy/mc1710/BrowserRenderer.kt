package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.FancyLogger
import com.Lilith.FMusic.fancy.browser.BrowserGpu
import com.Lilith.FMusic.fancy.browser.BrowserManager
import com.Lilith.FMusic.fancy.browser.BrowserProcess
import com.Lilith.FMusic.fancy.browser.BrowserFavicons
import com.Lilith.FMusic.fancy.gfx.GuiCanvas
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import net.minecraft.client.gui.Gui
import net.minecraft.client.gui.GuiChat
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL12
import org.lwjgl.opengl.GL13
import org.lwjgl.opengl.GL15
import org.lwjgl.opengl.GL21
import kotlin.math.roundToInt

/** One GL texture follows the browser across screen changes. Only the client thread touches it. */
internal object BrowserRenderer : LegacyBindableTexture {
    private var texture = 0
    private var textureWidth = 0
    private var textureHeight = 0
    private var epoch = -1L
    private var failed = false
    private var gpuName = ""
    private var pendingOpen = ""
    private var retryOpenAt = 0L
    private var gpuReported = false
    private var configured = false
    private val tokenPattern = Regex("\\{[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}\\}")

    override fun bind() {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture)
        if (!configured) {
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE)
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE)
            configured = true
        }
    }

    fun tick() {
        BrowserFavicons.flush()
        invalidateOldFrame()
        if (BrowserManager.running) {
            BrowserManager.visible(BrowserManager.pinned ||
                mc.currentScreen is BrowserScreen)
        }
    }

    private fun invalidateOldFrame() {
        val current = BrowserManager.epoch
        if (epoch == current && (texture == 0 || BrowserManager.running)) return
        release()
        epoch = current
        pendingOpen = ""
        failed = false
        gpuReported = false
    }

    private fun release() {
        if (gpuName.isNotEmpty()) BrowserGpu.close()
        gpuName = ""
        if (texture != 0) GL11.glDeleteTextures(texture)
        configured = false
        texture = 0
        textureWidth = 0
        textureHeight = 0
    }

    fun drawPanel(canvas: GuiCanvas, x: Float, y: Float, width: Float, height: Float, scale: Float, resize: Boolean): Boolean {
        if (width <= 0f || height <= 0f || !BrowserManager.running) return false
        // Keep the viewport aspect when fitting the shared frame capacity on high-DPI displays.
        val density = minOf(maxOf(scale, 320f / width, 180f / height),
            BrowserProcess.MAX_WIDTH / width, BrowserProcess.MAX_HEIGHT / height)
        // Stretch the last surface during a drag. Reallocate the actual viewport once on release.
        if (resize && !BrowserManager.pinned) {
            BrowserManager.resize((width * density).roundToInt(), (height * density).roundToInt())
        }
        return draw { canvas.drawImage(LayoutBounds(x, y, width, height), this) }
    }

    fun drawHud(width: Int, height: Int, chat: BrowserOverlay? = null) {
        if (!BrowserManager.pinned || !BrowserManager.running || mc.gameSettings.hideGUI) return
        if (mc.currentScreen is LegacyMusicScreen || mc.currentScreen is BrowserScreen) return
        // Chat draws after its messages and input field, using its own mouse handler.
        if (mc.currentScreen is GuiChat && chat == null) return
        val editor = chat ?: (mc.currentScreen as? HudCursorScreen)?.browser
        val area = BrowserOverlay.bounds(width, height)
        // Keep both the video rectangle and the Chromium viewport unchanged until release.
        if (editor?.resizing != true) {
            val base = if (BrowserManager.documentPip) 560f else 960f
            val density = minOf(
                maxOf(base / area.width, 180f / area.height, mc.displayWidth.toFloat() / width),
                BrowserProcess.MAX_WIDTH.toFloat() / area.width, BrowserProcess.MAX_HEIGHT.toFloat() / area.height)
            BrowserManager.resize((area.width * density).roundToInt(), (area.height * density).roundToInt())
        }
        LegacyGfx.guarded {
            LegacyHud.begin()
            try {
                GL11.glDisable(GL11.GL_SCISSOR_TEST)
                GL11.glDisable(GL11.GL_ALPHA_TEST)
                LegacyHud.rect(area.left - 1, area.top - 1, area.right + 1, area.bottom + 1, 0xD9141721.toInt())
                draw {
                    GL11.glEnable(GL11.GL_TEXTURE_2D)
                    GL11.glColor4f(1f, 1f, 1f, 1f)
                    bind()
                    Gui.func_146110_a(area.left, area.top, 0f, 0f, area.width, area.height,
                        area.width.toFloat(), area.height.toFloat())
                }
                editor?.drawControls(area)
            } finally {
                LegacyHud.end()
            }
        }
        editor?.drawPreview()
    }

    private fun fallback(operation: String) {
        release()
        pendingOpen = ""
        FancyLogger.warn("Browser GPU interop unavailable during {}, switching to CPU frames", operation)
        BrowserManager.fallbackGpu()
    }

    private inline fun draw(render: () -> Unit): Boolean {
        invalidateOldFrame()
        val name = BrowserManager.gpuToken
        if (name != gpuName) {
            if (name.isNotEmpty() && name == pendingOpen && System.nanoTime() < retryOpenAt) return false
            release()
            if (name.isNotEmpty()) {
                texture = GL11.glGenTextures()
                if (!BrowserGpu.loaded || !tokenPattern.matches(name)) {
                    fallback("initialization")
                    return false
                }
                if (!BrowserGpu.open(name, texture)) {
                    // A resize can retire the texture before its replacement reaches the IPC reader.
                    // Allow one retry without blocking the render thread or disabling GPU for the session.
                    if (name == pendingOpen && BrowserManager.gpuToken == name) fallback("texture open")
                    else {
                        pendingOpen = name
                        retryOpenAt = System.nanoTime() + 100_000_000L
                    }
                    return false
                }
                gpuName = name
            }
            pendingOpen = ""
        }
        if (gpuName.isNotEmpty()) {
            when (BrowserGpu.lock()) {
                0 -> return false
                1 -> try {
                    render()
                    if (!gpuReported) {
                        FancyLogger.info("Browser GPU interop active (D3D11 to OpenGL)")
                        gpuReported = true
                    }
                    return true
                } finally {
                    if (!BrowserGpu.unlock()) fallback("texture unlock")
                }
                else -> {
                    fallback("texture lock")
                    return false
                }
            }
        }
        try {
            val frame = BrowserManager.pollFrame()
            if (frame != null && BrowserManager.epoch == epoch && BrowserManager.running) upload(frame)
        } catch (e: RuntimeException) {
            if (!failed) FancyLogger.warn("Browser frame upload failed: {}", e.toString())
            failed = true
            return false
        }
        if (textureWidth == 0 || BrowserManager.epoch != epoch || !BrowserManager.running) return false
        render()
        return true
    }

    /** CEF rows are top-down BGRA, matching the UI's top-left (0,0) texel. No JVM pixel conversion. */
    private fun upload(frame: BrowserProcess.Frame) {
        val w = frame.width
        val h = frame.height
        require(w in 1..BrowserProcess.MAX_WIDTH && h in 1..BrowserProcess.MAX_HEIGHT &&
            frame.pixels.isDirect && frame.pixels.remaining() >= w * h * 4)
        // The outer GUI/HUD guard restores the texture units. Pixel unpack state is global and
        // another renderer may have bound a PBO, set a row stride or left a non-zero source offset.
        val alignment = GL11.glGetInteger(GL11.GL_UNPACK_ALIGNMENT)
        val stride = GL11.glGetInteger(GL11.GL_UNPACK_ROW_LENGTH)
        val rows = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_ROWS)
        val cols = GL11.glGetInteger(GL11.GL_UNPACK_SKIP_PIXELS)
        val pbo = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
        try {
            if (pbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4)
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0)
            GL13.glActiveTexture(GL13.GL_TEXTURE0)
            if (texture == 0) texture = GL11.glGenTextures()
            bind()
            if (textureWidth != w || textureHeight != h) {
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0,
                    GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, frame.pixels)
                textureWidth = w
                textureHeight = h
            } else {
                GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, w, h,
                    GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, frame.pixels)
            }
        } finally {
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, alignment)
            GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, stride)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, rows)
            GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, cols)
            if (pbo != 0) GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, pbo)
        }
    }
}
