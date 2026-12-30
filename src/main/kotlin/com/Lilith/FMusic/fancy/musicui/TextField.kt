package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.TextEditor
import com.Lilith.FMusic.fancy.utils.Color
import kotlin.math.abs

/** Reusable single-line field. Pages supply decoration, focus, submit and search behavior. */
internal class TextField(
    private val ui: Ui,
    limit: Int,
    private val fontSize: Float = 12f,
    transform: (String) -> String = { it },
) {
    private val editor = TextEditor(limit, transform)
    val text get() = editor.text
    val caret get() = editor.caret
    val selected get() = editor.selected
    val selection get() = editor.selection
    val all get() = editor.all
    private var start = 0
    private var inner = LayoutBounds()
    private var down: Int? = null
    private var origin = 0
    private var moved = false
    private var lastClick = 0L
    private var lastX = 0
    private var lastY = 0
    private var clicks = 0
    private val shiftDown get() = FancyClient.platform.isKeyDown(42) || FancyClient.platform.isKeyDown(54)

    fun reset(value: String = "", limit: Int = editor.limit) {
        cancel()
        editor.limit = limit
        editor.reset(value)
        start = 0
    }

    fun cancel() {
        down = null
        lastClick = 0L
        editor.cancel()
        ui.dropText(this)
    }

    fun selectAll() {
        cancel()
        editor.selectAll()
        start = 0
    }

    fun end() {
        cancel()
        editor.select(text.length)
    }

    fun insert(value: String, typing: Boolean = false) {
        if (down != null) cancel()
        lastClick = 0L
        editor.insert(value, typing)
    }

    fun key(ch: Char, key: Int, ctrl: Boolean = FancyClient.platform.ctrlDown, shift: Boolean = shiftDown): Boolean {
        if (down != null) cancel()
        lastClick = 0L
        val platform = FancyClient.platform
        when {
            ctrl && (key == Keys.C || key == Keys.X) -> if (selected) {
                platform.clipboard = selection
                if (key == Keys.X) editor.deleteSelection()
            }
            ctrl && key == Keys.V -> {
                val value = platform.clipboard.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')
                if (value.isNotEmpty()) insert(value)
            }
            else -> return editor.key(ch, key, ctrl, shift)
        }
        return true
    }

    private fun width(value: String) = ui.width(value, fontSize)

    private fun position(mx: Int, hitGlyph: Boolean = false): Int {
        var left = start.coerceAtMost(text.length)
        if (left in 1 until text.length && text[left].isLowSurrogate()) left--
        var x = inner.x
        while (left < text.length) {
            val next = text.offsetByCodePoints(left, 1)
            val advance = width(text.substring(left, next))
            if (mx < x + (if (hitGlyph) advance else advance / 2f)) break
            x += advance
            left = next
        }
        return left
    }

    fun press(selectOnClick: Boolean = false) {
        ui.grabText(this)
        val shift = shiftDown
        val index = position(ui.mx)
        val now = System.nanoTime()
        clicks = if (!shift && now - lastClick in 1..400_000_000L &&
            abs(ui.mx - lastX) <= 3 && abs(ui.my - lastY) <= 3) clicks % 3 + 1 else 1
        lastClick = if (shift) 0L else now
        lastX = ui.mx
        lastY = ui.my
        origin = if (shift) editor.anchor else index
        when {
            shift -> editor.select(origin, index)
            clicks == 2 -> editor.selectWord(position(ui.mx, hitGlyph = true))
            clicks == 3 || selectOnClick -> editor.selectAll()
            else -> editor.select(index)
        }
        down = ui.mx
        moved = false
    }

    private fun drag() {
        val x = down ?: return
        if (!moved && abs(ui.mx - x) < 2) return
        moved = true
        lastClick = 0L
        val to = when {
            ui.mx < inner.x -> editor.step(start, false)
            ui.mx > inner.right -> editor.step(position(inner.right.toInt()), true)
            else -> position(ui.mx)
        }
        editor.select(origin, to)
    }

    fun release(): Boolean {
        if (down == null) return false
        drag()
        down = null
        ui.dropText(this)
        return true
    }

    fun draw(
        box: LayoutBounds, placeholder: String = "", focused: Boolean = true,
        ink: Color = ui.colors.text, muted: Color = ui.colors.tertiary,
        highlight: Color = Color(0.25f, 0.53f, 1f, 0.35f),
        preview: String? = null, completion: String = "",
    ) {
        inner = box
        if (!focused && down != null) cancel()
        val outer = ui.mt.clip
        val clip = outer?.intersect(box) ?: box
        if (clip.width <= 2f || clip.height <= 0f) return
        ui.textArea(clip)
        drag()
        val active = focused && preview == null
        val inline = active && !selected && caret == text.length && completion.length > text.length
        val value = preview ?: if (inline) completion else text
        val cursor = if (active && (!all || moved && down != null)) caret else 0
        val count = (box.width / 2f).toInt() + 16
        start = start.coerceIn(maxOf(0, cursor - count), cursor)
        if (start in 1 until value.length && value[start].isLowSurrogate()) start--
        var before = width(value.substring(start, cursor))
        while (before + 2f > box.width && start < cursor) {
            val next = value.offsetByCodePoints(start, 1)
            before -= width(value.substring(start, next))
            start = next
        }
        if (start > 0 && cursor == value.length && down == null) {
            while (start > 0 && cursor - start < count) {
                val previous = value.offsetByCodePoints(start, -1)
                val advance = width(value.substring(previous, start))
                if (before + advance + 2f > box.width) break
                before += advance
                start = previous
            }
        }
        var end = minOf(value.length, maxOf(cursor, start + count))
        if (end < value.length && value[end].isLowSurrogate()) end++
        val x = box.x
        val y = box.y + box.height / 2f
        val top = y - fontSize / 2f + 1f
        ui.beginClip(clip)
        try {
            if (active && selected) {
                val a = editor.lo.coerceIn(start, end)
                val b = editor.hi.coerceIn(start, end)
                val dx = width(value.substring(start, a))
                ui.card(LayoutBounds(x + dx, top - 4f, width(value.substring(a, b)), fontSize + 6f), highlight, 2f)
            }
            if (value.isEmpty()) ui.text(placeholder, x, top, fontSize, muted)
            else if (inline) {
                val tail = value.substring(caret, end)
                ui.text(text.substring(start), x, top, fontSize, ink)
                ui.card(LayoutBounds(x + before, top - 4f, width(tail), fontSize + 6f), Color.fromRGB(0x2168D3), 0f)
                ui.text(tail, x + before, top, fontSize, Color.WHITE)
            } else ui.text(value.substring(start, end), x, top, fontSize, ink)
            if (active && !inline && !selected && caretVisible())
                ui.card(LayoutBounds(x + before, top - 3f, ui.snapLength(1f), fontSize + 4f), ink, 0f)
        } finally {
            if (outer == null) ui.endClip() else ui.beginClip(outer)
        }
    }
}
