package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.FancyMusic
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.module.impls.music.LyricsModule
import com.Lilith.FMusic.dango.music.CoverCache
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.MusicScreen
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.ShapeStyle
import com.Lilith.FMusic.dango.ui.Theme
import com.Lilith.FMusic.dango.utils.Color
import kotlin.math.min

internal class LyricsPage(private val screen: MusicScreen) {
    private val ui = screen.ui
    var area = LayoutBounds()
    private var song = ""
    private var offset = 0f
    private var maximum = 0f
    private var follow = true
    private var translation = true
    private val vinyl = VinylRecord(ui)

    fun scroll(wheel: Int) {
        follow = false
        offset = (offset + if (wheel > 0) -98f else 98f).coerceIn(0f, maximum)
    }

    fun draw(page: LayoutBounds) {
        val sample = screen.captureSample
        val track = screen.shownTrack
        val pos = sample?.position ?: MusicPlayer.shownPositionMs
        val songKey = track?.key.orEmpty()
        if (songKey != song) {
            song = songKey
            follow = true
            offset = 0f
        }
        val lyricBox = if (ui.darkPlayer) drawModernHeader(page, track, pos) else drawClassicHeader(page, track)
        if (track == null) return
        val module = FancyMusic.instance.moduleManager.get(LyricsModule::class.java)
        val lyrics = sample?.lyrics ?: module.displayLyrics(track)
        if (lyrics == null || lyrics.lines.isEmpty()) {
            val message = if (module.lyricsPending(track)) "Loading lyrics…" else "No synced lyrics for this song"
            ui.text(I18n.text(message), lyricBox.x, lyricBox.y + 4f, 13f, ui.colors.secondary)
            return
        }
        area = lyricBox
        if (area.height <= 0f) return
        val lines = lyrics.lines
        val current = lyrics.indexAt(pos)
        val rowHeight = if (ui.darkPlayer) (if (translation) 60f else 42f) else if (translation) 48f else 32f
        val lead = if (ui.darkPlayer) area.height * 0.35f else 0f
        val tail = if (ui.darkPlayer) area.height * 0.65f - rowHeight else 0f
        maximum = (lines.size * rowHeight + lead + tail - area.height).coerceAtLeast(0f)
        if (follow) offset = (current * rowHeight + lead - area.height * 0.35f).coerceIn(0f, maximum)
        offset = offset.coerceIn(0f, maximum)
        val first = ((offset - lead) / rowHeight).toInt().coerceAtLeast(0)
        val last = ((offset + area.height - lead) / rowHeight).toInt().coerceAtMost(lines.lastIndex)
        val seekable = sample == null && !MusicPlayer.external && !MusicPlayer.listening
        val size = if (ui.darkPlayer) 17f else 15f
        val translationSize = if (ui.darkPlayer) 13f else 11f
        val inset = if (ui.darkPlayer) 0f else 10f
        ui.beginClip(area)
        for (index in first..last) {
            val line = lines[index]
            val box = LayoutBounds(area.x, area.y + lead + index * rowHeight - offset, area.width, rowHeight - 2f)
            val hit = box.intersect(area)
            val highlighted = index == current
            if ((!ui.darkPlayer && highlighted) || (seekable && ui.hover(hit))) ui.card(box, ui.colors.hover, 8f)
            val text = ui.trim(line.text, box.width - inset - 10f, size)
            val x = box.x + inset
            val y = box.y + 6f
            val fade = if (ui.darkPlayer && !highlighted) {
                val depth = min(y - area.y, area.bottom - y)
                (depth / 115f).coerceIn(0.13f, 0.78f)
            } else 1f
            val color = when {
                ui.darkPlayer && highlighted -> ui.colors.text.copy(a = if (line.words == null) 1f else 0.72f)
                highlighted && line.words == null -> RED
                highlighted -> ui.colors.text
                else -> ui.colors.secondary.copy(a = ui.colors.secondary.a * fade)
            }
            val font = if (ui.darkPlayer && highlighted) Theme.FONT_SEMIBOLD else Theme.FONT_REGULAR
            ui.text(text, x, y, size, color, font)
            if (highlighted && text == line.text) {
                val sung = line.words?.takeWhile { it.startMs <= pos }?.joinToString("") { it.text }.orEmpty()
                if (sung.isNotEmpty() && text.startsWith(sung)) ui.text(sung, x, y, size, if (ui.darkPlayer) Color.WHITE else RED, font)
            }
            if (translation && !line.translation.isNullOrBlank()) {
                val shade = ui.colors.secondary.copy(a = ui.colors.secondary.a * fade)
                ui.text(ui.trim(line.translation, box.width - inset - 10f, translationSize),
                    x, box.y + if (ui.darkPlayer) 30f else 27f, translationSize, shade)
            }
            if (seekable) ui.hits += hit to { MusicPlayer.seek(line.timeMs); follow = true }
        }
        ui.endClip()
    }

    private fun drawClassicHeader(page: LayoutBounds, track: NeteaseTrack?): LayoutBounds {
        button(LayoutBounds(page.x, page.y, 52f, 26f), "Back") { screen.goBack() }
        button(LayoutBounds(page.right - 196f, page.y, 94f, 26f), if (follow) "Following lyrics" else "Follow lyrics") { follow = true }
        button(LayoutBounds(page.right - 96f, page.y, 94f, 26f), if (translation) "Hide translation" else "Show translation") {
            translation = !translation
        }
        val title = track?.name ?: I18n.text("Not playing")
        ui.text(ui.trim(title, page.width - 10f, 20f, Theme.FONT_DISPLAY), page.x, page.y + 36f, 20f, ui.colors.text, Theme.FONT_DISPLAY)
        return LayoutBounds(page.x, page.y + 68f, page.width, (page.height - ui.bottomInset - 68f).coerceAtLeast(0f))
    }

    private fun drawModernHeader(page: LayoutBounds, track: NeteaseTrack?, pos: Long): LayoutBounds {
        val back = LayoutBounds(page.x + 26f, page.y + 18f, 35f, 30f)
        if (ui.hover(back)) ui.card(back, ui.colors.hover, 7f)
        Theme.drawChevron(ui.ctx, back.x + 17.5f, back.y + 14f, 17f, 90f, ui.colors.text)
        ui.hits += back to { screen.goBack() }
        ui.tip(back, I18n.text("Back"))

        val discSize = min(page.width * 0.286f, page.height * 0.57f)
        val cx = page.x + page.width * 0.266f
        val cy = page.y + page.height * 0.55f
        val disc = LayoutBounds(cx - discSize / 2f, cy - discSize / 2f, discSize, discSize)
        val cover = track?.let { CoverCache.trackRoundedLarge(it, 0.5f) }
        vinyl.draw(disc, cover, screen.playing)

        val x = page.x + page.width * 0.52f
        val y = page.y + page.height * 0.12f
        val actionsX = page.right - (page.width * 0.09f).coerceIn(44f, 100f)
        val width = actionsX - x - 12f
        val title = track?.name ?: I18n.text("Not playing")
        ui.text(ui.trim(title, width, 22f, Theme.FONT_DISPLAY), x, y, 22f, ui.colors.text, Theme.FONT_DISPLAY)
        val caption = listOfNotNull(track?.albumName?.takeIf(String::isNotBlank), track?.artists?.joinToString(" / ")?.takeIf(String::isNotBlank))
            .joinToString("    ·    ")
        ui.text(ui.trim(caption, width, 12f), x, y + 34f, 12f, ui.colors.secondary)
        if (track != null) {
            val followLabel = if (follow) "Following lyrics" else "Follow lyrics"
            button(LayoutBounds(x, y + 64f, 106f, 27f), followLabel) { follow = true }
            button(LayoutBounds(x + 113f, y + 64f, 110f, 27f), if (translation) "Hide translation" else "Show translation") {
                translation = !translation
            }
            if (!MusicPlayer.external && !MusicPlayer.listening) {
                seekButton(LayoutBounds(actionsX, y + 118f, 28f, 28f), "-5", "Back 5 seconds", pos - 5_000L)
                seekButton(LayoutBounds(actionsX, y + 152f, 28f, 28f), "+5", "Forward 5 seconds", pos + 5_000L)
            }
        }
        val top = y + 112f
        return LayoutBounds(x, top, width, (page.bottom - top - 16f).coerceAtLeast(0f))
    }

    private fun seekButton(box: LayoutBounds, label: String, tip: String, target: Long) {
        ui.ctx.drawShape(box, ShapeStyle(if (ui.hover(box)) ui.colors.hover else Color.TRANSPARENT, 14f, 1f, ui.colors.line))
        ui.text(label, box.x + (box.width - ui.width(label, 10f)) / 2f, box.y + 9f, 10f, ui.colors.secondary)
        ui.hits += box to { MusicPlayer.seek(target); follow = true }
        ui.tip(box, I18n.text(tip))
    }

    private fun button(box: LayoutBounds, key: String, action: () -> Unit) {
        ui.card(box, if (ui.hover(box)) ui.colors.hover else ui.colors.card, 7f)
        val label = I18n.text(key)
        ui.text(label, box.x + (box.width - ui.width(label, 10f)) / 2f, box.y + 8f, 10f, ui.colors.text)
        ui.hits += box to action
    }
}
