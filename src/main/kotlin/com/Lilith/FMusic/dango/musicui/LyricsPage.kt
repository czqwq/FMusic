package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.DangoMusic
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.module.impls.music.LyricsModule
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.MusicScreen
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.Theme

internal class LyricsPage(private val screen: MusicScreen) {
    private val ui = screen.ui
    var area = LayoutBounds()
    private var song = ""
    private var offset = 0f
    private var maximum = 0f
    private var follow = true
    private var translation = true

    fun scroll(wheel: Int) {
        follow = false
        offset = (offset + if (wheel > 0) -98f else 98f).coerceIn(0f, maximum)
    }

    fun draw(page: LayoutBounds) {
        val sample = screen.captureSample
        val track = sample?.track ?: MusicPlayer.shownTrack
        val songKey = track?.key.orEmpty()
        if (songKey != song) {
            song = songKey
            follow = true
            offset = 0f
        }
        button(LayoutBounds(page.x, page.y, 52f, 26f), "Back") { screen.goBack() }
        button(LayoutBounds(page.right - 196f, page.y, 94f, 26f), if (follow) "Following lyrics" else "Follow lyrics") { follow = true }
        button(LayoutBounds(page.right - 96f, page.y, 94f, 26f), if (translation) "Hide translation" else "Show translation") {
            translation = !translation
        }
        val title = track?.name ?: I18n.text("Not playing")
        ui.text(ui.trim(title, page.width - 10f, 20f, Theme.FONT_DISPLAY), page.x, page.y + 36f, 20f, Theme.TEXT_PRIMARY, Theme.FONT_DISPLAY)
        if (track == null) return
        val module = DangoMusic.instance.moduleManager.get(LyricsModule::class.java)
        val lyrics = sample?.lyrics ?: module.displayLyrics(track)
        if (lyrics == null || lyrics.lines.isEmpty()) {
            val message = if (module.lyricsPending(track)) "Loading lyrics…" else "No synced lyrics for this song"
            ui.text(I18n.text(message), page.x, page.y + 70f, 13f, Theme.TEXT_SECONDARY)
            return
        }
        area = LayoutBounds(page.x, page.y + 68f, page.width, (page.height - ui.bottomInset - 68f).coerceAtLeast(0f))
        if (area.height <= 0f) return
        val lines = lyrics.lines
        val pos = sample?.position ?: MusicPlayer.shownPositionMs
        val current = lyrics.indexAt(pos)
        val rowHeight = if (translation) 48f else 32f
        maximum = (lines.size * rowHeight - area.height).coerceAtLeast(0f)
        if (follow) offset = (current * rowHeight - area.height * 0.35f).coerceIn(0f, maximum)
        offset = offset.coerceIn(0f, maximum)
        val first = (offset / rowHeight).toInt()
        val last = ((offset + area.height) / rowHeight).toInt().coerceAtMost(lines.lastIndex)
        ui.beginClip(area)
        for (index in first..last) {
            val line = lines[index]
            val box = LayoutBounds(area.x, area.y + index * rowHeight - offset, area.width, rowHeight - 2f)
            val hit = box.intersect(area)
            val highlighted = index == current
            val seekable = sample == null && !MusicPlayer.external && !MusicPlayer.listening
            if (highlighted || (seekable && ui.hover(hit))) ui.card(box, Theme.CARD_HOVER, 8f)
            val text = ui.trim(line.text, box.width - 22f, 15f)
            val x = box.x + 10f
            val y = box.y + 6f
            ui.text(text, x, y, 15f, if (highlighted && line.words == null) RED else if (highlighted) Theme.TEXT_PRIMARY else Theme.TEXT_SECONDARY)
            if (highlighted && text == line.text) {
                val sung = line.words?.takeWhile { it.startMs <= pos }?.joinToString("") { it.text }.orEmpty()
                if (sung.isNotEmpty() && text.startsWith(sung)) ui.text(sung, x, y, 15f, RED)
            }
            if (translation && !line.translation.isNullOrBlank()) {
                ui.text(ui.trim(line.translation, box.width - 22f, 11f), x, box.y + 27f, 11f, Theme.TEXT_SECONDARY)
            }
            if (seekable) ui.hits += hit to { MusicPlayer.seek(line.timeMs); follow = true }
        }
        ui.endClip()
    }

    private fun button(box: LayoutBounds, key: String, action: () -> Unit) {
        ui.card(box, if (ui.hover(box)) Theme.CARD_HOVER else Theme.CARD, 7f)
        val label = I18n.text(key)
        ui.text(label, box.x + (box.width - ui.width(label, 10f)) / 2f, box.y + 8f, 10f, Theme.TEXT_PRIMARY)
        ui.hits += box to action
    }
}
