package com.Lilith.FMusic.dango.music

import com.Lilith.FMusic.dango.FancyLogger
import com.Lilith.FMusic.dango.audio.JniAudio
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

internal object JniAudioLibrary {
    private val os = System.getProperty("os.name", "").lowercase(java.util.Locale.ROOT)
    val windows: Boolean = os.startsWith("windows")
    val systemBackend: String = if (os.contains("mac")) "CoreAudio" else "ALSA"
    val systemSupported: Boolean = os.contains("mac") || os.startsWith("linux")
    private val architecture = when (System.getProperty("os.arch", "").lowercase(java.util.Locale.ROOT)) {
        "amd64", "x86_64" -> "x86_64"
        "aarch64", "arm64" -> "aarch64"
        else -> null
    }
    private val system = when { windows -> "windows"; os.contains("mac") -> "macos"; os.startsWith("linux") -> "linux"; else -> null }
    private val libraryName = when (system) { "windows" -> "dango_audio.dll"; "macos" -> "libdango_audio.dylib"; else -> "libdango_audio.so" }
    val available: Boolean by lazy {
        if (system == null || architecture == null) false
        else runCatching {
            val resource = "/assets/fmusicdango/native/$system-$architecture/$libraryName"
            val bytes = checkNotNull(JniAudio::class.java.getResourceAsStream(resource)) { "Native audio library is not bundled: $resource" }.use { it.readBytes() }
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
            val folder = File(System.getProperty("java.io.tmpdir"), "dango-native-audio/$hash").apply { mkdirs() }
            val library = File(folder, libraryName)
            if (!library.isFile) {
                val temp = Files.createTempFile(folder.toPath(), "audio-", ".tmp")
                try {
                    Files.write(temp, bytes)
                    try { Files.move(temp, library.toPath()) } catch (race: java.nio.file.FileAlreadyExistsException) { /* another client loaded the same build */ }
                } finally { Files.deleteIfExists(temp) }
            }
            System.load(library.absolutePath)
            check(JniAudio.version() == 1) { "Native audio ABI mismatch" }
            true
        }.getOrElse {
            FancyLogger.warn("Native callback audio is unavailable: {}", it.toString())
            false
        }
    }
}

/** Java only produces PCM. The device consumes a preallocated native ring without entering the JVM. */
internal class JniCallbackOutput private constructor(nativeHandle: Long, private val rate: Int, private val frameBytes: Int) : AudioOutput {
    data class Status(val position: Long, val bufferedFrames: Long, val underruns: Long, val deviceXruns: Long,
                      val callbacks: Long, val latencyFrames: Long, val callbackFrames: Long, val lost: Boolean, val starts: Long)
    private val handle = AtomicLong(nativeHandle)
    private val epoch = AtomicLong(0L)
    private val producerLock = Any()
    private val controlLock = Any()
    private val statusLock = Any()
    private val values = LongArray(9)
    private val transfer = ByteBuffer.allocateDirect(32768)
    @Volatile private var running = false
    @Volatile private var dead = false
    @Volatile private var drained = false

    private fun sampleStatus(): Boolean {
        val h = handle.get()
        if (h == 0L) return false
        try { JniAudio.stats(h, values) } catch (failure: Exception) {
            if (handle.get() != 0L) { dead = true; throw failure }
            return false
        }
        return true
    }

    fun streamStatus(): Status = synchronized(statusLock) {
        if (!sampleStatus()) return@synchronized Status(0, 0, 0, 0, 0, 0, 0, true, 0)
        Status(values[0], values[1], values[2], values[3], values[4], values[5], values[6], values[7] != 0L, values[8])
    }

    // Hot-path polling reuses the same array instead of allocating one reply per decoder frame.
    override val positionMicros: Long get() = synchronized(statusLock) {
        if (!sampleStatus()) 0L else if (drained) values[0]
        else (values[0] - values[5] * 1_000_000L / rate).coerceAtLeast(0L)
    }
    override val isRunning: Boolean get() = handle.get() != 0L && running && !lost
    override val lost: Boolean get() = handle.get() == 0L || dead || synchronized(statusLock) { sampleStatus() && values[7] != 0L }

    private fun control(command: Int, value: Float = 0f) = synchronized(controlLock) {
        val h = handle.get()
        if (h != 0L) JniAudio.control(h, command, value)
    }
    override fun start() { control(1); running = true }
    override fun stop() { control(2); running = false }
    override fun setVolume(volume: Float) = control(4, if (volume.isFinite()) volume.coerceIn(0f, 1f) else 0f)
    override fun flush() = synchronized(controlLock) {
        epoch.incrementAndGet()
        drained = false
        control(3)
    }

    override fun write(data: ByteArray, offset: Int, length: Int) = synchronized(producerLock) write@ {
        require(offset >= 0 && length >= 0 && offset <= data.size - length && length % frameBytes == 0)
        var sent = 0
        var preparedAt = -1
        val version = epoch.get()
        var lastProgress = System.nanoTime()
        while (sent < length) {
            val h = handle.get()
            if (h == 0L || epoch.get() != version) return@write
            val count = minOf(transfer.capacity() / frameBytes * frameBytes, length - sent)
            if (preparedAt != sent) {
                transfer.clear()
                transfer.put(data, offset + sent, count)
                preparedAt = sent
            }
            val accepted = synchronized(controlLock) submit@ {
                if (handle.get() == 0L || epoch.get() != version) return@submit -1
                drained = false
                try { JniAudio.write(h, transfer, count) } catch (failure: Exception) {
                    dead = true
                    throw failure
                }
            }
            if (accepted < 0) return@write
            sent += accepted
            if (accepted > 0) lastProgress = System.nanoTime()
            else {
                // Stopping the callback deliberately leaves a full ring unchanged.
                if (!running) lastProgress = System.nanoTime()
                if (System.nanoTime() - lastProgress >= 8_000_000_000L) {
                    dead = true
                    error("Native audio queue stalled")
                }
                // This waits only for queue capacity; there is no per-block IPC or callback handshake.
                LockSupport.parkNanos(1_000_000L)
            }
        }
    }

    override fun drain(progress: (Long) -> Unit) {
        val version = epoch.get()
        control(5)
        var lastPosition = -1L
        var lastProgress = System.nanoTime()
        while (handle.get() != 0L && epoch.get() == version) {
            val status = streamStatus()
            check(!status.lost) { "Native audio output disconnected" }
            progress((status.position - status.latencyFrames * 1_000_000L / rate).coerceAtLeast(0L))
            if (status.bufferedFrames == 0L) {
                // Callback consumption precedes the device: allow its pending hardware period to finish.
                LockSupport.parkNanos((status.latencyFrames + status.callbackFrames) * 1_000_000_000L / rate)
                if (epoch.get() == version && handle.get() != 0L) {
                    drained = true
                    progress(status.position)
                }
                return
            }
            if (!running || status.position != lastPosition) { lastPosition = status.position; lastProgress = System.nanoTime() }
            if (System.nanoTime() - lastProgress >= 8_000_000_000L) {
                dead = true
                error("Native audio drain stalled")
            }
            LockSupport.parkNanos(2_000_000L)
        }
    }

    override fun close() {
        synchronized(controlLock) {
            val h = handle.getAndSet(0L)
            running = false
            if (h != 0L) JniAudio.close(h)
        }
    }

    companion object {
        fun open(mode: Int, deviceKey: String, rate: Int, channels: Int, bufferMs: Int): JniCallbackOutput {
            check(JniAudioLibrary.available) { "Native audio output unavailable" }
            val name = NativeAudioDevices.deviceName(mode, deviceKey).removePrefix("OpenAL Soft on ")
            val h = JniAudio.open(mode, name, rate, channels, bufferMs.coerceIn(200, 2000))
            return JniCallbackOutput(h, rate, channels * 2)
        }
    }
}
