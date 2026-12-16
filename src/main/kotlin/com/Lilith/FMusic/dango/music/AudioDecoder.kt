package com.Lilith.FMusic.dango.music

import java.io.ByteArrayInputStream
import java.io.Closeable
import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.Decoder
import javazoom.jl.decoder.SampleBuffer
import com.Lilith.FMusic.client.core.player.decoder.ogg.jcraft.jorbis.FancyVorbis
import com.Lilith.FMusic.client.core.player.decoder.IDecoder
import com.Lilith.FMusic.client.core.player.decoder.m4a.FragmentedM4ADecoder
import com.Lilith.FMusic.client.core.player.decoder.m4a.M4ADecoder

/** 分块解码，MP3、Vorbis 和 FLAC 共用后面的音量、鼓点、混响和音频输出。 */
internal interface AudioDecoder : Closeable {
    class Frame(val samples: ShortArray, val length: Int, val rate: Int, val channels: Int) {
        val durationMs: Float get() = length * 1000f / (rate * channels)
    }
    fun read(): Frame?

    /** Decode through the seek point so stateful codecs retain their bit-reservoir/history. */
    fun positionAt(ms: Long, active: () -> Boolean): Position {
        val targetMs = ms.coerceAtLeast(0L).toDouble()
        var skippedMs = 0.0
        while (active()) {
            val frame = read() ?: return Position(skippedMs.toFloat(), null)
            check(frame.rate > 0 && frame.channels > 0 && frame.length > 0 && frame.length % frame.channels == 0) {
                "Invalid audio format while seeking"
            }
            val frameSamples = frame.length / frame.channels
            val frameDurationMs = frameSamples * 1000.0 / frame.rate
            if (skippedMs + frameDurationMs <= targetMs) {
                skippedMs += frameDurationMs
                continue
            }
            val requestedSamples = (targetMs - skippedMs).coerceAtLeast(0.0) * frame.rate / 1000.0
            val trim = kotlin.math.ceil(requestedSamples - 1e-9).toLong().coerceIn(0L, frameSamples.toLong()).toInt()
            if (trim == frameSamples) {
                skippedMs += frameDurationMs
                continue
            }
            skippedMs += trim * 1000.0 / frame.rate
            val first = if (trim == 0) frame else {
                val offset = trim * frame.channels
                val remaining = frame.length - offset
                Frame(frame.samples.copyOfRange(offset, offset + remaining), remaining, frame.rate, frame.channels)
            }
            return Position(skippedMs.toFloat(), first)
        }
        throw java.util.concurrent.CancellationException()
    }

    class Position(val skippedMs: Float, val first: Frame?)
    class Started(val decoder: AudioDecoder, val skippedMs: Float, val first: Frame?)

    companion object {
        /** A bad catalog duration must not turn a valid seek into an undecodable-file error. */
        fun start(bytes: ByteArray, startMs: Long, active: () -> Boolean): Started {
            var decoder = open(bytes)
            try {
                var position = decoder.positionAt(startMs, active)
                if (!active()) throw java.util.concurrent.CancellationException()
                if (position.first == null && startMs > 0 && position.skippedMs > 0f) {
                    decoder.close()
                    decoder = open(bytes)
                    position = decoder.positionAt((position.skippedMs.toLong() - 1000L).coerceAtLeast(0L), active)
                    if (!active()) throw java.util.concurrent.CancellationException()
                }
                return Started(decoder, position.skippedMs, position.first)
            } catch (e: Throwable) {
                try { decoder.close() } catch (_: Exception) {}
                throw e
            }
        }

        fun open(bytes: ByteArray): AudioDecoder = when (Mp3Probe.kind(bytes)) {
            "flac" -> Flac(bytes)
            "ogg-vorbis" -> Vorbis(bytes)
            "ogg-opus" -> throw SourceAccessException("Ogg Opus audio is not supported yet.")
            "ogg" -> throw SourceAccessException("Unrecognized Ogg audio encoding.")
            "mp4" -> M4a(
                if (Mp3Probe.isFragmentedMp4(bytes)) FragmentedM4ADecoder(bytes)
                else M4ADecoder.open(bytes)
            )
            else -> Mp3(bytes)
        }
    }
}

/** AAC in an ordinary (non-fragmented) M4A/MP4 container. The old FMusic decoder already
 * produces signed 16-bit PCM; adapting it here lets the native callback output and Fancy Music
 * processing chain share the same decoder result without buffering the complete song. */
private class M4a(private val decoder: IDecoder) : AudioDecoder {
    init {
        try {
            check(decoder.set()) { "Empty AAC track" }
        } catch (e: Exception) {
            try { decoder.close() } catch (failure: Exception) { e.addSuppressed(failure) }
            throw e
        }
    }

    private val rate = decoder.outputFrequency
    private val channels = decoder.outputChannels
    override fun read(): AudioDecoder.Frame? {
        val pack = decoder.decodeFrame() ?: return null
        val length = pack.len.coerceAtMost(pack.buff.size)
        check(rate in 8000..192000 && channels in 1..2 && length > 0 && length % 2 == 0) { "Unsupported M4A audio format" }
        val pcm = ShortArray(length / 2)
        for (i in pcm.indices) {
            val p = i * 2
            pcm[i] = ((pack.buff[p].toInt() and 255) or (pack.buff[p + 1].toInt() shl 8)).toShort()
        }
        check(pcm.size % channels == 0) { "Invalid M4A PCM frame" }
        return AudioDecoder.Frame(pcm, pcm.size, rate, channels)
    }
    override fun close() = decoder.close()
}

private class Mp3(bytes: ByteArray) : AudioDecoder {
    private val stream = Bitstream(ByteArrayInputStream(bytes))
    private val decoder = Decoder()
    override fun read(): AudioDecoder.Frame? {
        // 容忍少量损坏帧，但损坏数据不能无限占用解码线程。
        repeat(128) {
            val header = stream.readFrame() ?: return null
            try {
                val pcm = decoder.decodeFrame(header, stream) as SampleBuffer
                return AudioDecoder.Frame(pcm.buffer, pcm.bufferLength, header.frequency(), pcm.channelCount)
            } catch (e: Exception) {
                if (e is java.io.EOFException) throw e
            } finally { stream.closeFrame() }
        }
        throw IllegalStateException("Too many damaged audio frames")
    }
    override fun close() { stream.close() }
}

private class Vorbis(bytes: ByteArray) : AudioDecoder {
    private val stream = FancyVorbis(ByteArrayInputStream(bytes))
    private val buffer = ByteArray(8192)
    override fun read(): AudioDecoder.Frame? {
        val count = stream.readPcm(buffer)
        if (count == 0) return null
        check(count > 0) { "Damaged Ogg Vorbis audio" }
        val info = stream.getInfo(-1)
        check(info.rate in 8000..192000 && info.channels in 1..2 && count % (info.channels * 2) == 0) { "Unsupported Vorbis audio format" }
        val pcm = ShortArray(count / 2)
        for (i in pcm.indices) pcm[i] = ((buffer[i * 2].toInt() and 255) or (buffer[i * 2 + 1].toInt() shl 8)).toShort()
        return AudioDecoder.Frame(pcm, pcm.size, info.rate, info.channels)
    }
    override fun close() = stream.close()
}

/** 原生 FLAC 只解码当前帧，输出继续交给共用的音效和声卡链路。 */
private class Flac(bytes: ByteArray) : AudioDecoder {
    private val reader = FlacReader(bytes)
    override fun read(): AudioDecoder.Frame? = reader.readFrame()?.let { AudioDecoder.Frame(it.samples, it.samples.size, it.rate, it.channels) }
    override fun close() = reader.close()
}
