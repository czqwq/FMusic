package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.fanqie.FanqieAudio.progress
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.settings
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.update
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.byline
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.*

/** Keep background messages in source form until the UI reads them. */
internal class BookMessage(private val source: String, private vararg val args: Any) {
    val text
        get() = if (args.isEmpty()) I18n.text(source) else I18n.format(source, *args)
}

internal object Fanqie : MusicSourceApi {
    override val source = MusicSource.FANQIE

    // Books and chapters use their own catalog and local audio pipeline.
    override fun search(query: String) = emptyList<NeteaseTrack>()

    override fun songUrl(track: NeteaseTrack, quality: AudioQuality, active: () -> Boolean) = null

    override fun lyrics(track: NeteaseTrack) = null

    fun owns(t: NeteaseTrack) = t.id < 0 && t.nativeId.substringBefore('-') == "fanqie:" + (-t.id)

    @Volatile var notice: BookMessage? = null

    fun skipSeconds(id: String, part: String) =
        settings.getProperty("$part.$id")?.toIntOrNull()?.coerceIn(0, 120) ?: 0

    fun changeSkip(id: String, part: String) {
        val choices = listOf(0, 5, 10, 15, 30, 45, 60, 90, 120)
        val next = choices[(choices.indexOf(skipSeconds(id, part)) + 1) % choices.size]
        try {
            update { setProperty("$part.$id", next.toString()) }
        } catch (e: java.io.IOException) {
            notice = BookMessage("Could not save skip settings.")
        }
    }

    fun skipMs(t: NeteaseTrack, part: String): Long {
        if (!owns(t)) return 0
        val intro = skipSeconds(t.albumId, "intro") * 1000L
        val outro = skipSeconds(t.albumId, "outro") * 1000L
        if (t.durationMs <= intro + outro + 1000) return 0
        return if (part == "intro") intro else outro
    }

    val repeatChapter
        get() = settings.getProperty("repeatChapter") == "true"

    fun cycleMode(): String {
        try {
            update { setProperty("repeatChapter", (!repeatChapter).toString()) }
        } catch (e: java.io.IOException) {
            return I18n.text("Could not save playback mode.")
        }
        return if (repeatChapter) I18n.text("Repeat chapter") else I18n.text("Play in order")
    }

    private val sleep = BookTimer()

    private fun now() = System.nanoTime() / 1000000

    val timerLabel
        get() = synchronized(MusicPlayer) { sleep.label(now()) }

    fun setTimer(choice: Int) =
        synchronized(MusicPlayer) {
            val t = MusicPlayer.current
            if (t == null || !owns(t) || MusicPlayer.external || MusicPlayer.listening) {
                notice = BookMessage("Play an audiobook first.")
            } else {
                notice = null
                sleep.select(t.albumId, now(), choice)
            }
        }

    fun trackChanged(t: NeteaseTrack?) {
        FanqieVoices.trackChanged(t)
        sleep.retain(t?.takeIf(::owns)?.albumId.orEmpty())
    }

    fun pauseAtEnd() = sleep.due(now(), true)

    fun tick() =
        synchronized(MusicPlayer) {
            trackChanged(
                MusicPlayer.current?.takeUnless { MusicPlayer.external || MusicPlayer.listening }
            )
            if (MusicPlayer.state != MusicPlayer.State.LOADING && sleep.due(now(), false)) {
                MusicPlayer.pauseForListening()
            }
        }

    fun hud(t: NeteaseTrack): String {
        val artist = byline(t)
        if (!owns(t)) return artist
        if (MusicPlayer.shownState == MusicPlayer.State.LOADING) return progress(t)
        val speed = SoundTuning.get(t.key).speed.toString().removeSuffix(".0")
        val timer = timerLabel
        return speed + "× · " + (if (timer.isEmpty()) "" else "$timer · ") + artist
    }
}
