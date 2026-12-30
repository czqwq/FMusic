package com.Lilith.FMusic.fancy.ui

/** Positive screen coordinates run right and down. Opposite corners share a cursor. */
internal enum class CursorShape {
    TEXT, HORIZONTAL, VERTICAL, NW_SE, NE_SW;

    companion object {
        fun resize(x: Int, y: Int): CursorShape? = when {
            x == 0 && y == 0 -> null
            x == 0 -> VERTICAL
            y == 0 -> HORIZONTAL
            x == y -> NW_SE
            else -> NE_SW
        }
    }
}
