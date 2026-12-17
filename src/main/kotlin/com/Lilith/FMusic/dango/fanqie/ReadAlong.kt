package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.NeteaseTrack
import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors

/** One reader session. Seeking, pausing and rate changes only change the source time we look up. */
internal class ReadAlong {
    private companion object {
        val worker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "FMusic-ReadAlong").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
    }

    private var source = WeakReference<ByteArray>(null)
    private var pending: CompletableFuture<ReadAlongTimeline>? = null
    private var timeline: ReadAlongTimeline? = null
    private var sessionText: String? = null

    val hint: String
        get() = I18n.text(when {
            pending != null -> "Matching speech pauses… · Scroll to read"
            timeline?.aligned == true -> "Synced to speech pauses · Scroll to read"
            else -> "Estimated timing · Scroll to read"
        })

    fun close() {
        pending?.cancel(false)
        pending = null
        sessionText = null
        // Keep one completed timeline for reopening the same chapter. Never pin the audio bytes.
        if (timeline == null) source.clear()
    }

    fun lineAt(track: NeteaseTrack, text: String, starts: List<Int>, position: Long): Int {
        val duration = track.durationMs
        val bytes = MusicPlayer.chapterAudioFor(track)
        if (duration <= 0) return -1
        if (sessionText !== text) {
            close()
            sessionText = text
            if (timeline?.text != text || timeline?.duration != duration) {
                source.clear()
                timeline = null
            }
        }
        // A voice switch or damaged-cache retry can replace the audio without changing the chapter ID.
        if (source.get() !== bytes || (timeline != null && timeline?.duration != duration)) {
            pending?.cancel(false)
            pending = null
            timeline = null
            source = WeakReference(bytes)
        }
        if (bytes == null) {
            // A restored, paused session has a saved position before any audio is downloaded.
            if (timeline == null) timeline = ReadAlongTimeline(text, duration)
        } else if (timeline == null && pending == null) {
            val task = CompletableFuture<ReadAlongTimeline>()
            pending = task
            worker.execute {
                if (task.isCancelled) return@execute
                val timing = ReadAlongTimeline(text, duration)
                try {
                    timing.align(bytes) { !task.isCancelled && MusicPlayer.current === track }
                } catch (_: Exception) {
                    // A failed optional analysis must leave playback and the chapter cache untouched.
                }
                task.complete(timing)
            }
        }
        pending?.getNow(null)?.let {
            timeline = it
            pending = null
        }
        val offset = timeline?.offsetAt(position) ?: return -1
        val line = starts.binarySearch(offset)
        return if (line >= 0) line else -line - 2
    }
}
