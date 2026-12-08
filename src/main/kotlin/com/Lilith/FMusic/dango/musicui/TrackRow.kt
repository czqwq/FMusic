package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.music.CoverCache
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.Lilith.FMusic.dango.ui.LayoutBounds

/** The cover, title, artist and duration layout used in catalog results. */
internal fun Ui.trackRow(
    row: LayoutBounds,
    track: NeteaseTrack,
    selected: Boolean = false,
    titleRight: Float = row.right - 56f,
    artists: (x: Float, y: Float, width: Float) -> Unit,
) {
    val inset = if (modern) 6f else 4f
    val size = row.height - inset * 2f
    val thumb = LayoutBounds(row.x + 46f, row.y + inset, size, size)
    drawCover(thumb, CoverCache.trackRounded(track, if (modern) 0.10f else 0.15f), 6f)
    val x = thumb.right + if (modern) 9f else 12f
    val avail = (titleRight - x).coerceAtLeast(0f)
    text(trim(track.name, avail, 13f), x, row.y + 7f, 13f, if (selected) RED else colors.text)
    artists(x, row.y + 23f, avail)
    if (track.durationMs > 0L) {
        val duration = fmtTime(track.durationMs)
        text(duration, row.right - 12f - width(duration, 11f), row.y + if (modern) 17f else 15f, 11f, colors.tertiary)
    }
}
