package com.Lilith.FMusic.fancy.ui

import com.Lilith.FMusic.fancy.platform.Keys
import java.util.ArrayDeque

/** Single-line editing state. Indices are UTF-16 offsets at code point boundaries. */
internal class TextEditor(var limit: Int, private val transform: (String) -> String = { it }) {
    private data class Snapshot(val text: String, val anchor: Int, val caret: Int)
    private val undo = ArrayDeque<Snapshot>()
    private val redo = ArrayDeque<Snapshot>()
    private var typedAt = 0L
    private var high: Char? = null
    var text = ""
        private set
    var caret = 0
        private set
    var anchor = 0
        private set
    val lo get() = minOf(anchor, caret)
    val hi get() = maxOf(anchor, caret)
    val selected get() = anchor != caret
    val selection get() = text.substring(lo, hi)
    val all get() = selected && hi - lo == text.length

    fun cancel() {
        high = null
        typedAt = 0L
    }

    // Limits are UTF-16 lengths used by existing fields. Never admit half a surrogate pair.
    private fun singleLine(value: String, room: Int): String = buildString(minOf(value.length, room)) {
        var i = 0
        while (i < value.length && length < room) {
            val c = value[i++]
            when {
                c.isHighSurrogate() && i < value.length && value[i].isLowSurrogate() -> {
                    if (length + 2 > room) break
                    append(c).append(value[i++])
                }
                !c.isSurrogate() && Keys.isAllowedChar(c) -> append(c)
            }
        }
    }

    /** Rebinding a widget to a new document must also discard its undo history. */
    fun reset(value: String = "") {
        text = singleLine(value, limit)
        select(text.length)
        undo.clear()
        redo.clear()
    }

    private fun boundary(i: Int): Int {
        val offset = i.coerceIn(0, text.length)
        return if (offset in 1 until text.length && text[offset].isLowSurrogate()) offset - 1 else offset
    }

    fun select(start: Int, end: Int = start) {
        cancel()
        anchor = boundary(start)
        caret = boundary(end)
    }

    fun selectAll() = select(0, text.length)

    private fun word(at: Int): Boolean {
        val c = text.codePointAt(at)
        return Character.isLetterOrDigit(c) || c == '_'.code
    }

    fun selectWord(at: Int) {
        if (text.isEmpty()) return
        var a = if (at >= text.length) text.offsetByCodePoints(text.length, -1) else boundary(at)
        var b = text.offsetByCodePoints(a, 1)
        val part = word(a)
        while (a > 0) {
            val prev = text.offsetByCodePoints(a, -1)
            if (word(prev) != part) break
            a = prev
        }
        while (b < text.length && word(b) == part) b = text.offsetByCodePoints(b, 1)
        select(a, b)
    }

    fun step(from: Int, right: Boolean, byWord: Boolean = false): Int {
        var i = boundary(from)
        fun skip(part: Boolean) {
            while (if (right) i < text.length else i > 0) {
                val n = text.offsetByCodePoints(i, if (right) 1 else -1)
                if (byWord && word(minOf(i, n)) != part) return
                i = n
                if (!byWord) return
            }
        }
        skip(right)
        if (byWord) skip(!right)
        return i
    }

    private fun snapshot() = Snapshot(text, anchor, caret)

    private fun restore(from: ArrayDeque<Snapshot>, to: ArrayDeque<Snapshot>) {
        val state = from.pollLast() ?: return
        to.addLast(snapshot())
        text = state.text
        select(state.anchor, state.caret)
    }

    fun insert(value: String, typing: Boolean = false) {
        if (value.isEmpty()) return
        val room = (limit - text.length + hi - lo).coerceAtLeast(0)
        val add = singleLine(transform(value), room)
        if (add.isNotEmpty()) replace(lo, hi, add, typing)
    }

    fun deleteSelection() {
        if (selected) replace(lo, hi, "")
    }

    private fun replace(from: Int, to: Int, add: String, typing: Boolean = false) {
        val now = System.nanoTime()
        // Keep a burst of typed characters (including IME commits) as one undo step.
        if (!typing || selected || typedAt == 0L || now - typedAt !in 0..750_000_000L) {
            if (undo.size == 48) undo.removeFirst()
            undo.addLast(snapshot())
        }
        redo.clear()
        text = text.replaceRange(from, to, add)
        select(from + add.length)
        if (typing) typedAt = now
    }

    fun key(ch: Char, key: Int, ctrl: Boolean, shift: Boolean): Boolean {
        val prev = high
        high = null
        when {
            ctrl && key == Keys.A -> selectAll()
            ctrl && key == Keys.Z && !shift -> restore(undo, redo)
            ctrl && (key == Keys.Y || key == Keys.Z && shift) -> restore(redo, undo)
            key == Keys.LEFT || key == Keys.RIGHT || key == Keys.HOME || key == Keys.END -> {
                val next = when {
                    key == Keys.HOME -> 0
                    key == Keys.END -> text.length
                    !shift && selected && !ctrl -> if (key == Keys.LEFT) lo else hi
                    else -> step(caret, key == Keys.RIGHT, ctrl)
                }
                select(if (shift) anchor else next, next)
            }
            key == Keys.BACK || key == Keys.DELETE -> {
                if (selected) deleteSelection()
                else {
                    val other = step(caret, key == Keys.DELETE, ctrl)
                    if (other != caret) replace(minOf(caret, other), maxOf(caret, other), "")
                }
            }
            !ctrl && Keys.isAllowedChar(ch) -> when {
                ch.isHighSurrogate() -> high = ch
                ch.isLowSurrogate() -> if (prev != null) insert("$prev$ch", typing = true)
                else -> insert(ch.toString(), typing = true)
            }
            else -> return false
        }
        return true
    }
}
