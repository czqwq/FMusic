package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.FancyLogger
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties
import java.util.concurrent.Executors

/** The UI reads the in-memory shelf immediately. Only this thread writes its snapshots. */
internal class ShelfWriter(
    private val shelf: Properties,
    private val file: File,
    private val recordAdded: (Map<String, Long>) -> Unit,
) {
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "FancyMusic-Shelf").apply { isDaemon = true }
    }
    private val pending = linkedMapOf<String, Long>()
    private var scheduled = false

    @Synchronized fun changed(book: String, now: Long) {
        pending.putIfAbsent(book, now)
        if (scheduled) return
        scheduled = true
        executor.execute(::writeLatest)
    }

    private fun writeLatest() {
        val changes = synchronized(this) {
            scheduled = false
            if (pending.isEmpty()) return
            pending.toMap().also { pending.clear() }
        }
        try {
            val snapshot = Properties()
            synchronized(shelf) { snapshot.putAll(shelf) }
            val tmp = file.resolveSibling("shelf-native.tmp")
            tmp.outputStream().use { snapshot.store(it, null) }
            try {
                Files.move(tmp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), REPLACE_EXISTING)
            }
            recordAdded(changes)
        } catch (e: Exception) {
            synchronized(this) {
                for ((book, time) in changes) pending[book] = maxOf(time, pending[book] ?: 0L)
            }
            FancyLogger.warn("Fanqie shelf save failed", e)
        }
    }

    fun flush() {
        // Drain earlier writes even if the last tick already recorded the current position.
        executor.submit { writeLatest() }.get()
    }
}
