package com.Lilith.FMusic.dango.rooms

import com.Lilith.FMusic.dango.FancyLogger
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
    private const val SOURCE_ERROR = "Could not obtain the full shared song from the music source"
    private const val DECODER_ERROR = "Could not decode the shared audio"
    private const val OUTPUT_ERROR = "Could not play the shared audio on this output device"

    private data class Follow(val target: ListenTarget, val received: Long) {
        fun position(now: Long) = target.state.positionAfter((now - received) / 1_000_000L)
    }
    private class PlaybackFailure(message: String, cause: Exception? = null) : Exception(message, cause)

    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1),
        { r -> Thread(r, "FMusic-Listening").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardOldestPolicy())
    private var followed: Follow? = null
    private var cached: ByteArray? = null
    var locallyPaused = false
        private set
    private var output: AudioOutput? = null
    private var lastStart = 0L
    private var lastFailure = 0L
    private var endedAt: Long? = null
    @Volatile private var generation = 0
    @Volatile private var outputGeneration = -1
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

    val volume: Float get() = (MusicPlayer.volume * MusicPlayer.focusGain * gain).coerceIn(0f, 1f)
    val hasAudioOutput: Boolean get() = state == MusicPlayer.State.PLAYING && outputGeneration == generation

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
        val changed = previous == null || previous.peer.id != target.peer.id || previous.room != target.room ||
            previous.state.song.source != incoming.source || previous.state.song.id != incoming.id ||
            previous.state.song.media != incoming.media || previous.state.song.album != incoming.album ||
            previous.state.song.version != incoming.version
        if (changed) {
            halt()
            cached = null
            locallyPaused = false
            lastFailure = 0
            endedAt = null
            track = incoming.track()
        }
        followed = Follow(target, at)
        gain = target.gain.coerceIn(0f, 1f)
        val now = System.nanoTime()
        val expected = followed!!.position(now)
        if (!target.state.playing || locallyPaused) {
            if (state == MusicPlayer.State.PLAYING || state == MusicPlayer.State.LOADING) halt()
            samplePosition = expected
            message = if (locallyPaused) "Listening paused locally" else "Shared playback is paused"
            state = MusicPlayer.State.PAUSED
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
        locallyPaused = !locallyPaused
        follow(follow.target, follow.received)
    }

    @Synchronized
    fun stop() {
        halt()
        followed = null
        cached = null
        locallyPaused = false
        track = null
        endedAt = null
        message = ""
        state = MusicPlayer.State.STOPPED
    }

    private fun halt() {
        ++generation
        val line = output ?: return
        output = null
        runCatching { line.stop() }
        runCatching { line.flush() }
        runCatching { line.close() }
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
        message = "Loading shared song…"
        state = MusicPlayer.State.LOADING
        worker.execute {
            if (token != generation) return@execute
            try {
                val data = ready ?: playbackStep(SOURCE_ERROR) {
                    MusicPlayer.fetchListeningAudio(song) { generation == token }
                } ?: throw PlaybackFailure(SOURCE_ERROR)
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
                    message = (e as? PlaybackFailure)?.message ?: DECODER_ERROR
                    state = MusicPlayer.State.ERROR
                    FancyLogger.warn("Listening audio: {} ({})", message, (e.cause ?: e).javaClass.simpleName)
                }
            }
        }
    }

    private inline fun <T> playbackStep(error: String, run: () -> T): T = try {
        run()
    } catch (e: Exception) {
        throw PlaybackFailure(error, e)
    }

    private fun decode(data: ByteArray, start: Long, playbackSpeed: Float, token: Int) {
        val started = playbackStep(DECODER_ERROR) { AudioDecoder.start(data, start) { token == generation } }
        val decoder = started.decoder
        var line: AudioOutput? = null
        try {
            var frame = started.first ?: throw PlaybackFailure(DECODER_ERROR)
            val format = AudioFormat(frame.rate.toFloat(), 16, frame.channels, true, false)
            val opened = playbackStep(OUTPUT_ERROR) { MusicPlayer.openListeningOutput(format) }
            line = opened
            val stretch = if (playbackSpeed == 1f) null else SoundStretcher(frame.channels, frame.rate).apply { speed = playbackSpeed }
            val beginAt = started.skippedMs.toLong()
            synchronized(this) {
                if (token != generation) return
                output = opened
                samplePosition = beginAt
                sampleAt = System.nanoTime()
                playbackStep(OUTPUT_ERROR) {
                    opened.setVolume(volume)
                    opened.start()
                }
                message = ""
                state = MusicPlayer.State.PLAYING
            }
            var bytes = ByteArray(0)
            var appliedVolume = -1f
            fun sample(micros: Long) = synchronized(this) {
                if (token != generation) return@synchronized
                if (micros > 0) outputGeneration = token
                samplePosition = beginAt + (micros / 1000.0 * playbackSpeed).toLong()
                sampleAt = System.nanoTime()
            }
            fun write(samples: ShortArray, count: Int) {
                if (count == 0 || token != generation) return
                if (bytes.size < count * 2) bytes = ByteArray(count * 2)
                for (i in 0 until count) {
                    val pcm = samples[i].toInt()
                    bytes[2 * i] = pcm.toByte()
                    bytes[2 * i + 1] = (pcm shr 8).toByte()
                }
                val micros = playbackStep(OUTPUT_ERROR) {
                    opened.write(bytes, 0, count * 2)
                    opened.positionMicros
                }
                sample(micros)
            }
            while (token == generation) {
                if (frame.rate == format.sampleRate.toInt() && frame.channels == format.channels) {
                    val currentVolume = volume
                    if (currentVolume != appliedVolume) {
                        playbackStep(OUTPUT_ERROR) { opened.setVolume(currentVolume) }
                        appliedVolume = currentVolume
                    }
                    val samples = stretch?.process(frame.samples, frame.length) ?: frame.samples
                    val count = stretch?.lastLength ?: frame.length
                    write(samples, count)
                }
                frame = playbackStep(DECODER_ERROR) { decoder.read() } ?: break
            }
            if (token == generation) {
                if (stretch != null) write(stretch.finish(), stretch.lastLength)
                playbackStep(OUTPUT_ERROR) { opened.drain(::sample) }
                synchronized(this) {
                    if (token == generation) {
                        endedAt = samplePosition
                        message = "The shared audio has ended"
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
