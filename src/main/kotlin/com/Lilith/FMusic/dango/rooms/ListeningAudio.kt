package com.Lilith.FMusic.dango.rooms

import com.Lilith.FMusic.dango.DangoLogger
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.AudioDecoder
import com.Lilith.FMusic.dango.music.AudioOutput
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.Lilith.FMusic.dango.music.SoundStretcher
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import kotlin.math.abs

/** A listening session has its own output and never changes the personal queue or resume file. */
internal object ListeningAudio {
    private data class Follow(val target: ListenTarget, val received: Long) {
        fun position(now: Long) = target.state.positionAfter((now - received) / 1_000_000L)
    }

    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        { r -> Thread(r, "FMusic-Listening").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardOldestPolicy())
    private var followed: Follow? = null
    private var cached: ByteArray? = null
    private var muted = false
    private var output: AudioOutput? = null
    private var lastStart = 0L
    private var lastFailure = 0L
    private var endedAt: Long? = null
    @Volatile private var generation = 0
    @Volatile private var sampleAt = 0L
    @Volatile private var samplePosition = 0L
    @Volatile private var speed = 1f
    @Volatile private var gain = 1f
    @Volatile var track: NeteaseTrack? = null
        private set
    @Volatile var state = MusicPlayer.State.STOPPED
        private set
    @Volatile var message = ""
        private set

    val position: Long get() =
        (samplePosition + if (state == MusicPlayer.State.PLAYING) {
            ((System.nanoTime() - sampleAt).coerceIn(0, 200_000_000) / 1_000_000L * speed).toLong()
        } else 0L).coerceAtMost(track?.durationMs?.takeIf { it > 0 } ?: ListenSong.MAX_POSITION)

    @Synchronized
    fun follow(target: ListenTarget?, at: Long) {
        if (target == null) {
            if (followed != null) stop()
            return
        }
        val previous = followed?.target
        val incoming = target.state.song
        val changed = previous == null || previous.peer.id != target.peer.id ||
            previous.state.song.source != incoming.source || previous.state.song.id != incoming.id ||
            previous.state.song.version != incoming.version
        if (changed) {
            halt()
            cached = null
            muted = false
            lastFailure = 0
            endedAt = null
            track = incoming.track()
        }
        followed = Follow(target, at)
        gain = target.gain.coerceIn(0f, 1f)
        val now = System.nanoTime()
        val expected = followed!!.position(now)
        if (!target.state.playing || muted) {
            if (state == MusicPlayer.State.PLAYING || state == MusicPlayer.State.LOADING) halt()
            samplePosition = expected
            state = MusicPlayer.State.PAUSED
            message = if (muted) "Listening paused locally" else I18n.format("Following %s", target.peer.name)
        } else if (endedAt?.let { expected >= it - 1_500L } != true &&
            (changed || state == MusicPlayer.State.PAUSED || state == MusicPlayer.State.STOPPED ||
            speed != target.state.speed || (state == MusicPlayer.State.ERROR && now - lastFailure > 15_000_000_000L) ||
            (state == MusicPlayer.State.PLAYING && now - lastStart > 2_500_000_000L && abs(expected - position) > 1_800))
        ) {
            start(expected, target.state.speed)
        }
    }

    @Synchronized
    fun toggle() {
        val follow = followed ?: return
        muted = !muted
        follow(follow.target, follow.received)
    }

    @Synchronized
    fun stop() {
        halt()
        followed = null
        cached = null
        muted = false
        track = null
        endedAt = null
        state = MusicPlayer.State.STOPPED
        message = ""
    }

    private fun halt() {
        ++generation
        val line = output
        output = null
        runCatching { line?.stop(); line?.flush(); line?.close() }
    }

    private fun start(expected: Long, newSpeed: Float) {
        val song = track ?: return
        endedAt = null
        halt()
        val token = generation
        val ready = cached
        speed = newSpeed
        samplePosition = expected
        lastStart = System.nanoTime()
        state = MusicPlayer.State.LOADING
        message = "Loading shared song…"
        worker.execute {
            if (token != generation) return@execute
            try {
                val data = ready ?: MusicPlayer.fetchListeningAudio(song) { generation == token }
                    ?: error("Track unavailable")
                val start = synchronized(this) {
                    if (token != generation) return@execute
                    cached = data
                    followed?.position(System.nanoTime()) ?: expected
                }
                decode(data, start, newSpeed, token)
            } catch (e: Exception) {
                synchronized(this) {
                    if (token != generation) return@synchronized
                    lastFailure = System.nanoTime()
                    state = MusicPlayer.State.ERROR
                    message = "Cannot play this shared song with your music account"
                    DangoLogger.warn("Listening audio unavailable: {}", e.javaClass.simpleName)
                }
            }
        }
    }

    private fun decode(data: ByteArray, start: Long, playbackSpeed: Float, token: Int) {
        val started = AudioDecoder.start(data, start) { token == generation }
        val decoder = started.decoder
        var line: AudioOutput? = null
        try {
            var frame = started.first ?: error("No audio at shared position")
            val format = AudioFormat(frame.rate.toFloat(), 16, frame.channels, true, false)
            val opened = MusicPlayer.openListeningOutput(format)
            line = opened
            val stretch = if (playbackSpeed == 1f) null else SoundStretcher(frame.channels, frame.rate).apply { speed = playbackSpeed }
            val beginAt = started.skippedMs.toLong()
            synchronized(this) {
                if (token != generation) return
                output = opened
                samplePosition = beginAt
                sampleAt = System.nanoTime()
                opened.setVolume(MusicPlayer.volume * MusicPlayer.focusGain * gain)
                opened.start()
                state = MusicPlayer.State.PLAYING
                message = ""
            }
            var bytes = ByteArray(0)
            var appliedVolume = -1f
            while (token == generation) {
                if (frame.rate == format.sampleRate.toInt() && frame.channels == format.channels) {
                    val volume = (MusicPlayer.volume * MusicPlayer.focusGain * gain).coerceIn(0f, 1f)
                    if (volume != appliedVolume) {
                        opened.setVolume(volume)
                        appliedVolume = volume
                    }
                    val samples = stretch?.process(frame.samples, frame.length) ?: frame.samples
                    val count = stretch?.lastLength ?: frame.length
                    if (bytes.size < count * 2) bytes = ByteArray(count * 2)
                    for (i in 0 until count) {
                        val sample = samples[i].toInt()
                        bytes[2 * i] = sample.toByte()
                        bytes[2 * i + 1] = (sample shr 8).toByte()
                    }
                    opened.write(bytes, 0, count * 2)
                    samplePosition = beginAt + (opened.positionMicros / 1000 * playbackSpeed).toLong()
                    sampleAt = System.nanoTime()
                }
                frame = decoder.read() ?: break
            }
            if (token == generation) {
                opened.drain()
                synchronized(this) {
                    if (token == generation) {
                        samplePosition = position
                        endedAt = samplePosition
                        state = MusicPlayer.State.PAUSED
                    }
                }
            }
        } finally {
            runCatching { decoder.close() }
            synchronized(this) { if (output === line) output = null }
            runCatching { line?.close() }
        }
    }
}
