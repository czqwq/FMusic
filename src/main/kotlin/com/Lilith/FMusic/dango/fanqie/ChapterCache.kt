package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.music.AudioAnalysis
import com.Lilith.FMusic.dango.music.Mp3Probe
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/** Only requests for the same chapter and voice wait for each other. */
internal object ChapterCache {
    private class Entry(var users: Int = 0)
    private val entries = HashMap<File, Entry>()

    fun <T> withFile(file: File, action: () -> T): T {
        val entry = synchronized(entries) {
            entries.getOrPut(file) { Entry() }.also { it.users++ }
        }
        try {
            return synchronized(entry) { action() }
        } finally {
            synchronized(entries) {
                if (--entry.users == 0) entries.remove(file)
            }
        }
    }

    fun delete(file: File): Boolean = withFile(file) {
        if (Files.isSymbolicLink(file.toPath())) return@withFile false
        Files.deleteIfExists(file.toPath())
    }

    data class Audio(
        val bytes: ByteArray,
        val duration: Long,
        val file: File,
        val fromCache: Boolean,
        val fallbackVoice: String? = null,
    )

    fun read(file: File, active: () -> Boolean, fromCache: Boolean = true): Audio? {
        if (!active() || !file.isFile || Files.isSymbolicLink(file.toPath())) return null
        if (file.length() !in 4096..67108864L) return null
        val bytes = try {
            file.readBytes()
        } catch (_: FileNotFoundException) {
            // Cache cleanup can run concurrently with a read.
            return null
        }
        val duration = AudioAnalysis.duration(bytes, active)
        if (!active()) return null
        if (duration <= 0 || !Mp3Probe.decodable(bytes)) {
            if (active()) discard(file, bytes)
            return null
        }
        return Audio(bytes, duration, file, fromCache)
    }

    /** A seek can fail long after the original read. Never discard a newer replacement. */
    fun discard(file: File, failed: ByteArray) = withFile(file) {
        if (!file.isFile || Files.isSymbolicLink(file.toPath()) || file.length() != failed.size.toLong()) return@withFile
        val same = file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            var offset = 0
            while (offset < failed.size) {
                val n = input.read(buffer, 0, minOf(buffer.size, failed.size - offset))
                if (n < 0) return@use false
                for (i in 0 until n) if (buffer[i] != failed[offset + i]) return@use false
                offset += n
            }
            input.read() == -1
        }
        if (same) Files.deleteIfExists(file.toPath())
        Unit
    }
}
