package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.FancyLogger
import com.Lilith.FMusic.fancy.ui.CursorShape
import net.minecraft.client.gui.GuiScreen
import org.lwjgl.BufferUtils
import org.lwjgl.input.Cursor
import org.lwjgl.input.Mouse
import java.util.EnumMap
import kotlin.math.abs

/** Only the active screen owns the native cursor. Restore any previous mod cursor on leave. */
internal object NativeCursor {
    private val cursors = EnumMap<CursorShape, Cursor>(CursorShape::class.java)
    private var owner: GuiScreen? = null
    private var previous: Cursor? = null
    private var current: Cursor? = null
    private var unavailable = false

    fun show(screen: GuiScreen, axis: CursorShape?) {
        if (unavailable || mc.currentScreen !== screen) return
        try {
            if (axis == null) {
                if (owner === screen) restore()
                return
            }
            val next = cursors.getOrPut(axis) { create(axis) }
            if (current === next && owner === screen) return
            val old = Mouse.setNativeCursor(next)
            if (current == null || old !== current) previous = old
            current = next
            owner = screen
        } catch (e: Exception) {
            unavailable = true
            runCatching { restore() }
            FancyLogger.warn("Custom cursor unavailable: {}", e.toString())
        }
    }

    private fun restore() {
        if (current != null && Mouse.getNativeCursor() === current) Mouse.setNativeCursor(previous)
        current = null
        previous = null
        owner = null
    }

    fun close(screen: GuiScreen) {
        if (owner != null && owner !== screen) return
        runCatching { restore() }
        cursors.values.forEach { runCatching { it.destroy() } }
        cursors.clear()
    }

    fun active(axis: CursorShape): Boolean = current != null && current === cursors[axis] && Mouse.getNativeCursor() === current

    // Opaque black arrows with a white keyline also work with one-bit LWJGL 2 cursors.
    fun pixels(axis: CursorShape, size: Int): IntArray {
        val c = size / 2
        fun inside(x: Int, y: Int): Boolean {
            val dx = (x - c) * 32f / size
            val dy = (y - c) * 32f / size
            val u: Float
            val v: Float
            when (axis) {
                CursorShape.TEXT -> return abs(dy) <= 11 && (abs(dx) < 1 || abs(dy) >= 10 && abs(dx) <= 4)
                CursorShape.HORIZONTAL -> { u = abs(dx); v = abs(dy) }
                CursorShape.VERTICAL -> { u = abs(dy); v = abs(dx) }
                CursorShape.NW_SE -> { u = abs(dx + dy) * 0.7071f; v = abs(dx - dy) * 0.7071f }
                CursorShape.NE_SW -> { u = abs(dx - dy) * 0.7071f; v = abs(dx + dy) * 0.7071f }
            }
            return u <= 8 && v <= 1 || u >= 7 && u + v <= 13
        }
        return IntArray(size * size) { i ->
            val x = i % size
            val y = i / size
            when {
                inside(x, y) -> 0xff000000.toInt()
                (-1..1).any { dx -> (-1..1).any { dy -> inside(x + dx, y + dy) } } -> -1
                else -> 0
            }
        }
    }

    private fun create(axis: CursorShape): Cursor {
        val size = 32.coerceIn(Cursor.getMinCursorSize(), Cursor.getMaxCursorSize())
        val pixels = pixels(axis, size)
        val buffer = BufferUtils.createIntBuffer(pixels.size)
        // LWJGL's image rows and hotspot both start at the bottom left.
        for (row in size - 1 downTo 0) buffer.put(pixels, row * size, size)
        buffer.rewind()
        return Cursor(size, size, size / 2, size - 1 - size / 2, 1, buffer, null)
    }

}
