package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.mc1710.HudAnchor
import com.Lilith.FMusic.fancy.module.values.FloatValue
import com.Lilith.FMusic.fancy.music.BilibiliRequests
import com.Lilith.FMusic.fancy.music.BilibiliRequests.Request
import com.Lilith.FMusic.fancy.music.CoverCache
import com.Lilith.FMusic.fancy.music.MusicPlayer
import com.Lilith.FMusic.fancy.music.MusicPlayer.State
import com.Lilith.FMusic.fancy.music.NeteaseTrack
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.utils.Color

/** The current track stays pinned while the cursor scrolls the pending requests. */
internal class RequestQueueHud(x: FloatValue, y: FloatValue, private val zoom: FloatValue) {
    private val canvas by lazy { FancyClient.gfx.newCanvas() }
    private val ui = Ui { canvas }
    private val anchor = HudAnchor(x, y, zoom) { delta -> offset = (offset + delta).coerceIn(0, lastOffset) }
    private var lastOffset = 0
    internal var offset = 0
        private set
    private var first: Request? = null

    fun render(rows: Int) {
        val player = MusicPlayer
        val queue = BilibiliRequests.queue()
        val track = player.shownTrack
        val viewer = player.shownRequester
        if (queue.isEmpty() && viewer == null && BilibiliRequests.connectedRoom == null && !player.shownActive) return
        draw(rows, track, viewer, player.shownState, player.shownPositionMs, player.shownDurationMs, queue)
    }

    fun draw(rows: Int, track: NeteaseTrack?, viewer: String?, state: State, position: Long,
             duration: Long, queue: List<Request>): LayoutBounds {
        val p = FancyClient.platform
        val base = minOf(p.windowWidth / 1280f, p.windowHeight / 800f).coerceAtLeast(0.5f)
        val scale = minOf(base * zoom.value, p.windowWidth / WIDTH, p.windowHeight / (HEADER + ROW))
        val width = p.windowWidth / scale
        val height = p.windowHeight / scale
        val visible = minOf(rows, queue.size, ((height - HEADER) / ROW).toInt().coerceAtLeast(1))
        if (queue.firstOrNull() !== first) {
            first = queue.firstOrNull()
            offset = 0
        }
        lastOffset = queue.size - visible
        offset = offset.coerceIn(0, lastOffset)
        val box = anchor.place(WIDTH, HEADER + visible * ROW, width, height, 18f / zoom.value, 132f / zoom.value)
        ui.scale = scale
        CoverCache.upload()
        canvas.begin(false, 0, 0)
        try {
            canvas.pushScale(scale, scale, 1f)
            ui.mt.clear()
            ui.card(box, BACKGROUND, 15f)
            val left = box.x + 14f
            val right = box.right - 14f
            current(left, right, box.y, track, viewer, state, position, duration)
            val top = box.y + 111f
            ui.card(LayoutBounds(left, top, right - left, 1f), LINE, 0f)
            val title = I18n.text("Request queue")
            ui.text(title, left, top + 10f, 13f, Color.WHITE, Theme.FONT_SEMIBOLD)
            val count = queue.size.toString()
            val countX = left + ui.width(title, 13f, Theme.FONT_SEMIBOLD) + 7f
            ui.card(LayoutBounds(countX, top + 8f, ui.width(count, 11f) + 14f, 17f), LINE, 8.5f)
            ui.text(count, countX + 7f, top + 11f, 11f, MUTED)
            val range = when {
                queue.isEmpty() -> I18n.text("No requests yet")
                lastOffset > 0 -> "${offset + 1}–${offset + visible} / ${queue.size}"
                else -> ""
            }
            ui.text(range, right - ui.width(range, 11f), top + 11f, 11f, MUTED)
            repeat(visible) { row ->
                val index = offset + row
                pending(left, right, top + 35f + row * ROW, index + 1, queue[index])
            }
            if (lastOffset > 0) {
                val travel = visible * ROW - 10f
                val thumb = maxOf(10f, travel * visible / queue.size)
                val y = top + 35f + (travel - thumb) * offset / lastOffset
                ui.card(LayoutBounds(right + 7f, y, 2f, thumb), MUTED.copy(a = 0.6f), 1f)
            }
            canvas.popTransform()
            ui.mt.flush(scale)
        } finally {
            canvas.end()
        }
        return LayoutBounds(box.x * scale, box.y * scale, box.width * scale, box.height * scale)
    }

    private fun current(left: Float, right: Float, top: Float, track: NeteaseTrack?, viewer: String?,
                        state: State, position: Long, duration: Long) {
        val label = when (state) {
            State.LOADING -> "Loading"
            State.PAUSED -> "Paused"
            State.ERROR -> "Playback failed"
            State.STOPPED -> "Waiting for requests"
            State.PLAYING -> "Now playing"
        }
        val text = I18n.text(label)
        val bold = Theme.FONT_SEMIBOLD
        for (i in 0..3) {
            val h = if (state == State.PLAYING) BAR_HEIGHTS[i] else 4f
            ui.card(LayoutBounds(left + 4f * i, top + 18f - h / 2f, 2.5f, h), ACCENT, 1.25f)
        }
        ui.text(text, left + 22f, top + 12f, 12f, ACCENT, bold)
        val active = track != null && state != State.STOPPED
        val source = when {
            !active -> ""
            viewer != null -> requester(viewer)
            MusicPlayer.external || MusicPlayer.listening -> ""
            else -> I18n.text("My playlist")
        }
        val who = ui.trim(source, right - left - 34f - ui.width(text, 12f, bold), 12f)
        ui.text(who, right - ui.width(who, 12f), top + 12f, 12f, MUTED)
        val song = track.takeIf { active }
        ui.requestCover(song, left, top + 34f, 46f, LINE, PINK)
        val x = left + 58f
        val title = song?.name ?: "—"
        ui.text(ui.trim(title, right - x, 17f, bold), x, top + 37f, 17f, Color.WHITE, bold)
        val artist = song?.let(::requestArtist).orEmpty()
        ui.text(ui.trim(artist, right - x, 12.5f), x, top + 61f, 12.5f, MUTED)
        val total = if (active) duration.coerceAtLeast(0) else 0L
        val elapsed = if (!active) 0L else position.coerceIn(0L, total.takeIf { it > 0 } ?: Long.MAX_VALUE)
        val time = if (active) fmtTime(elapsed) else "--:--"
        val end = if (total > 0) fmtTime(total) else "--:--"
        val startX = left + ui.width(time, 11f) + 9f
        val endX = right - ui.width(end, 11f)
        ui.text(time, left, top + 89f, 11f, Color.WHITE)
        ui.text(end, endX, top + 89f, 11f, MUTED)
        val length = endX - 9f - startX
        ui.card(LayoutBounds(startX, top + 93f, length, 3.5f), LINE, 1.75f)
        if (total > 0 && elapsed > 0) {
            val fill = maxOf(3.5f, length * elapsed / total)
            ui.card(LayoutBounds(startX, top + 93f, fill, 3.5f), ACCENT, 1.75f)
        }
    }

    private fun pending(left: Float, right: Float, y: Float, number: Int, request: Request) {
        val song = request.track
        val order = number.toString().padStart(2, '0')
        ui.text(order, left, y + 11f, 11f, MUTED)
        ui.requestCover(song, left + 23f, y, 34f, LINE, PINK)
        val x = left + 67f
        val duration = if (song.durationMs > 0) fmtTime(song.durationMs) else "--:--"
        val endX = right - ui.width(duration, 11f)
        ui.text(duration, endX, y + 2f, 11f, MUTED)
        val font = Theme.FONT_MEDIUM
        ui.text(ui.trim(song.name, endX - x - 8f, 13.5f, font), x, y + 1f, 13.5f, Color.WHITE, font)
        val who = ui.trim(requester(request.viewer), (right - x) * 0.57f, 11f)
        val whoX = right - ui.width(who, 11f)
        ui.text(ui.trim(requestArtist(song), whoX - x - 8f, 11f), x, y + 20f, 11f, MUTED)
        ui.text(who, whoX, y + 20f, 11f, PINK)
    }

    private companion object {
        const val WIDTH = 304f
        const val HEADER = 146f
        const val ROW = 44f
        val BACKGROUND = Color(0.055f, 0.061f, 0.088f, 0.83f)
        val LINE = Color(1f, 1f, 1f, 0.16f)
        val MUTED = Color.fromRGB(0xC5C6D0)
        val ACCENT = Color.fromRGB(0xFF779D)
        val PINK = Color.fromRGB(0xFFC1D3)
        val BAR_HEIGHTS = floatArrayOf(6f, 13f, 9f, 5f)
    }
}

internal fun requestArtist(track: NeteaseTrack) =
    track.artists.joinToString(" / ").ifBlank { I18n.text("Unknown artist") }

internal fun requester(name: String) =
    I18n.format("Requested by %s", name.ifBlank { I18n.text("Simulated chat") })

internal fun Ui.requestCover(track: NeteaseTrack?, x: Float, y: Float, size: Float,
                             background: Color = colors.card, note: Color = colors.secondary) {
    val box = LayoutBounds(x, y, size, size)
    val image = track?.let { CoverCache.trackRounded(it) }
    if (image != null) drawCover(box, image) else {
        card(box, background, size * 0.2f)
        icon("♫", x + size / 2f, y + size / 2f, size * 0.5f, note)
    }
}
