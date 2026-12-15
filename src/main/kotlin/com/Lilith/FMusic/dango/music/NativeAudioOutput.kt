package com.Lilith.FMusic.dango.music

import com.Lilith.FMusic.dango.FancyLogger
import com.Lilith.FMusic.dango.audio.OpenAlWorker
import com.Lilith.FMusic.dango.audio.JniAudio
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.JarURLConnection
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

internal fun openNativePcmOutput(mode: Int, device: String, rate: Int, channels: Int, bufferMs: Int): AudioOutput =
    if (JniAudioLibrary.available || mode == AudioOutputMode.ASIO || mode == AudioOutputMode.NATIVE) {
        JniCallbackOutput.open(mode, device, rate, channels, bufferMs)
    } else {
        NativeAudioOutput.open(mode, device, rate, channels, bufferMs)
    }

/** Prefer native callbacks; retain the isolated OpenAL worker when the JNI library is unavailable. */
internal object NativeAudioDevices {
    data class Device(val key: String, val label: String)
    data class Snapshot(val devices: List<Device> = emptyList(), val loading: Boolean = true, val error: String = "")
    private data class Cached(val snapshot: Snapshot, val at: Long)
    private val cache = HashMap<Int, Cached>()
    private val pending = HashSet<Int>()
    private val directSoundConfig: File by lazy {
        // The default DirectSound ring is only 3 * 512 frames (~32 ms at 48 kHz).
        // Unlike the source queue, it must survive mixer scheduling delays on its own.
        Files.createTempFile("dango-dsound-", ".ini").toFile().apply {
            writeText("[general]\nperiod_size = 1024\nperiods = 8\n", Charsets.US_ASCII)
            deleteOnExit()
        }
    }
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "FancyMusic-OutputDevices").apply { isDaemon = true }
    }
    val available: Boolean by lazy {
        JniAudioLibrary.available || (System.getProperty("os.name", "").startsWith("Windows") && runCatching {
            Class.forName("org.lwjgl.openal.ALUtil", false, NativeAudioDevices::class.java.classLoader)
            true
        }.getOrDefault(false))
    }

    fun snapshot(mode: Int): Snapshot = synchronized(cache) {
        val old = cache[mode]
        if ((old == null || System.currentTimeMillis() - old.at > 15000L) && pending.add(mode)) {
            executor.execute {
                val next = try {
                    if (JniAudioLibrary.available) {
                        Snapshot(JniAudio.devices(mode).lineSequence().filter { it.isNotBlank() }.map { name ->
                            Device(key(mode, name), "${backendLabel(mode)}:$name")
                        }.toList(), false)
                    } else {
                    check(mode != MusicPlayer.OUTPUT_ASIO && mode != MusicPlayer.OUTPUT_NATIVE) { "Native audio output unavailable" }
                    val process = launch(mode, listOf("list"))
                    try {
                        val read = Executors.newSingleThreadExecutor { task -> Thread(task, "FancyMusic-OutputProbe").apply { isDaemon = true } }
                        try {
                            read.submit<Snapshot> {
                                val input = DataInputStream(BufferedInputStream(process.inputStream))
                                check(input.readBoolean()) { input.readUTF() }
                                val count = input.readInt()
                                check(count in 0..512) { "Invalid OpenAL device count" }
                                Snapshot(List(count) {
                                    val name = input.readUTF()
                                    Device(key(mode, name), "${backendLabel(mode)}:${name.removePrefix("OpenAL Soft on ")}")
                                }, false)
                            }.get(8, TimeUnit.SECONDS)
                        } finally { read.shutdownNow() }
                    } finally { process.destroyForcibly() }
                    }
                } catch (failure: Throwable) {
                    FancyLogger.warn("{} device enumeration failed: {}", backendLabel(mode), failure.toString())
                    Snapshot(loading = false, error = if (mode == MusicPlayer.OUTPUT_NATIVE) "Native audio output unavailable"
                        else if (mode == MusicPlayer.OUTPUT_ASIO) "ASIO requires the native audio library"
                        else if (available) "Native audio output unavailable"
                        else "Native audio output unavailable (requires lwjgl3ify)")
                }
                synchronized(cache) {
                    cache[mode] = Cached(next, System.currentTimeMillis())
                    pending.remove(mode)
                }
            }
        }
        old?.snapshot ?: Snapshot()
    }

    fun key(mode: Int, name: String) = "${backend(mode)}:$name"
    fun deviceName(mode: Int, key: String): String = key.takeIf { it.startsWith("${backend(mode)}:") }?.substringAfter(':') ?: ""
    fun backend(mode: Int) = when (mode) { MusicPlayer.OUTPUT_NATIVE -> JniAudioLibrary.systemBackend.lowercase(java.util.Locale.ROOT); MusicPlayer.OUTPUT_WASAPI -> "wasapi"; MusicPlayer.OUTPUT_ASIO -> "asio"; else -> "dsound" }
    fun backendLabel(mode: Int) = when (mode) { MusicPlayer.OUTPUT_NATIVE -> JniAudioLibrary.systemBackend; MusicPlayer.OUTPUT_WASAPI -> "WASAPI"; MusicPlayer.OUTPUT_ASIO -> "ASIO"; else -> "DirectSound" }

    fun launch(mode: Int, arguments: List<String>): Process {
        check(System.getProperty("os.name", "").startsWith("Windows")) { "Windows audio output is unavailable" }
        val modernAlc = Class.forName("org.lwjgl.openal.ALC")
        val modernCore = Class.forName("org.lwjgl.system.MemoryUtil")
        val provider = modernAlc.getMethod("getFunctionProvider").invoke(null)
        val sharedLibrary = Class.forName("org.lwjgl.system.SharedLibrary")
        val library = sharedLibrary.getMethod("getPath").invoke(provider) as String
        val nativeFile = File(library)
        check(nativeFile.isFile) { "The loaded OpenAL library cannot be located" }
        val classpath = listOf(OpenAlWorker::class.java, modernAlc, modernCore)
            .map(::classLocation).distinct().joinToString(File.pathSeparator)
        val java = File(System.getProperty("java.home"), "bin/java.exe")
        val nativePath = listOfNotNull(System.getProperty("org.lwjgl.librarypath"), nativeFile.parent).distinct().joinToString(File.pathSeparator)
        val command = listOf(java.absolutePath, "-Dorg.lwjgl.openal.libname=${nativeFile.absolutePath}",
            "-Dorg.lwjgl.librarypath=$nativePath", "-Djava.library.path=${System.getProperty("java.library.path", "")}",
            "-cp", classpath, OpenAlWorker::class.java.name) + arguments
        return ProcessBuilder(command).apply {
            environment()["ALSOFT_DRIVERS"] = backend(mode)
            if (mode == MusicPlayer.OUTPUT_DIRECTSOUND) {
                // App-specific override, read only by this worker; no global driver/config edits.
                environment()["ALSOFT_CONF"] = directSoundConfig.absolutePath
            }
            // Protocol output is binary. Keep library diagnostics off stdout.
            environment()["ALSOFT_LOGLEVEL"] = "0"
            redirectError(ProcessBuilder.Redirect.INHERIT)
        }.start()
    }

    private fun classLocation(type: Class<*>): String {
        var location = type.protectionDomain.codeSource.location
        // LaunchWrapper can report a jar:file:...!/ code source instead of its outer file: URL.
        while (location.protocol == "jar") location = (location.openConnection() as JarURLConnection).jarFileURL
        return File(location.toURI()).absolutePath
    }
}

internal class NativeAudioOutput private constructor(private val process: Process, device: String) : AudioOutput {
    internal data class StreamStatus(val underruns: Int = 0, val starts: Int = 0, val bufferedFrames: Long = 0L)
    private data class Reply(val position: Long = 0L, val failure: String? = null)
    private val input = DataInputStream(BufferedInputStream(process.inputStream))
    private val output = DataOutputStream(BufferedOutputStream(process.outputStream))
    private val replies = LinkedBlockingQueue<Reply>()
    private val commandLock = Any()
    @Volatile private var closed = false
    @Volatile private var dead = false
    @Volatile private var running = false
    @Volatile private var position = 0L
    @Volatile private var status = StreamStatus()

    init {
        Thread({
            try {
                while (!closed) {
                    if (!input.readBoolean()) {
                        val failure = input.readUTF()
                        dead = true
                        replies.offer(Reply(failure = failure))
                        break
                    }
                    position = input.readLong()
                    val next = StreamStatus(input.readInt(), input.readInt(), input.readLong())
                    if (next.underruns > status.underruns) {
                        FancyLogger.warn("Native audio buffer underrun (total={}): decoder did not refill the audio queue in time", next.underruns)
                    }
                    status = next
                    replies.offer(Reply(position))
                }
            } catch (failure: Exception) {
                if (!closed) {
                    dead = true
                    replies.offer(Reply(failure = failure.toString()))
                }
            }
        }, "FancyMusic-NativeAudioStatus").apply { isDaemon = true; start() }
        try {
            output.writeUTF(device)
            output.flush()
            awaitReply()
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    override val positionMicros: Long get() = position
    override val isRunning: Boolean get() = running && !closed && !dead
    override val lost: Boolean get() = !closed && (dead || !process.isAlive)

    internal fun streamStatus(): StreamStatus {
        command(OpenAlWorker.STATUS)
        return status
    }

    private fun awaitReply() {
        val reply = replies.poll(8, TimeUnit.SECONDS)
        if (reply == null || reply.failure != null) {
            dead = true
            process.destroyForcibly()
            error(reply?.failure ?: "Native audio output timed out")
        }
    }

    private fun command(id: Int, write: (DataOutputStream) -> Unit = {}) = synchronized(commandLock) {
        if (closed) return@synchronized
        check(!lost) { "Native audio output disconnected" }
        try {
            output.writeByte(id)
            write(output)
            output.flush()
            awaitReply()
        } catch (failure: Exception) {
            dead = true
            throw failure
        }
    }

    override fun start() = synchronized(commandLock) {
        command(OpenAlWorker.START)
        running = !closed
    }
    override fun stop() = synchronized(commandLock) {
        command(OpenAlWorker.STOP)
        running = false
    }
    override fun write(data: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= data.size - length && length <= 1024 * 1024)
        while (!closed) {
            synchronized(commandLock) {
                check(!lost) { "Native audio output disconnected" }
                // The worker cannot read a START command while handling a WRITE to a paused queue.
                if (running) {
                    command(OpenAlWorker.WRITE) { it.writeInt(length); it.write(data, offset, length) }
                    return
                }
            }
            Thread.sleep(5)
        }
    }
    override fun drain(progress: (Long) -> Unit) {
        // Each reply includes position and queue depth. Release the command lock between polls
        // so pause/resume and close can still reach the worker during a long tail.
        var last = position
        var moved = System.nanoTime()
        while (!closed) {
            command(OpenAlWorker.DRAIN)
            progress(position)
            if (status.bufferedFrames == 0L) return
            if (!running || position != last) {
                last = position
                moved = System.nanoTime()
            } else if (System.nanoTime() - moved >= 8_000_000_000L) {
                dead = true
                error("Native audio drain stalled")
            }
            Thread.sleep(10)
        }
    }
    override fun flush() = command(OpenAlWorker.FLUSH)
    override fun setVolume(volume: Float) = command(OpenAlWorker.GAIN) {
        it.writeFloat(if (volume.isFinite()) volume.coerceIn(0f, 1f) else 0f)
    }
    override fun close() {
        if (closed) return
        closed = true
        running = false
        // Closing must unblock a writer waiting on a full native buffer, including while paused.
        process.destroyForcibly()
    }

    companion object {
        fun open(mode: Int, deviceKey: String, rate: Int, channels: Int, bufferMs: Int): NativeAudioOutput {
            require(rate > 0 && channels in 1..2)
            val process = NativeAudioDevices.launch(mode, listOf("stream", rate.toString(), channels.toString(), bufferMs.toString()))
            return NativeAudioOutput(process, NativeAudioDevices.deviceName(mode, deviceKey))
        }
    }
}
