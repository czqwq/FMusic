package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.music.CoverCache
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.Theme

/** The cover, title, artist and duration layout used in catalog results. */
internal fun Ui.trackRow(
    row: LayoutBounds,
    track: NeteaseTrack,
    selected: Boolean = false,
    artists: (x: Float, y: Float, width: Float) -> Unit,
) {
    val thumb = LayoutBounds(row.x + 46f, row.y + 4f, row.height - 8f, row.height - 8f)
    drawCover(thumb, CoverCache.trackRounded(track, 0.15f), 6f)
    val x = thumb.right + 12f
    val avail = (row.right - 56f - x).coerceAtLeast(0f)
    text(trim(track.name, avail, 13f), x, row.y + 7f, 13f, if (selected) RED else Theme.TEXT_PRIMARY)
    artists(x, row.y + 23f, avail)
    if (track.durationMs > 0L) {
        val duration = fmtTime(track.durationMs)
        text(duration, row.right - 12f - width(duration, 11f), row.y + 15f, 11f, Theme.TEXT_TERTIARY)
    }
}
