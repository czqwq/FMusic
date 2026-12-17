package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.fanqie.Fanqie.notice
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.Item
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.catalog
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.cache
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.editionFor
import com.Lilith.FMusic.dango.i18n.I18n
import java.nio.file.Files

internal object FanqieCache {
    private val maintenanceLock = Any()

    private val audioName =
        Regex(
            """[1-9]\d{14,18}(-(?:Fanqie\d{1,6}|Mac[0-9a-f]{32}|Yaoyao|Kangkang))?\.(mp3|mp4|wav)"""
        )
    @Volatile private var sizeMb: Long? = null
    private val scan by lazy { java.util.concurrent.CompletableFuture.runAsync { refreshCache() } }
    val cacheLabel: String
        get() {
            scan
            return sizeMb?.let { I18n.format("Cache %s MB", it) } ?: I18n.text("Cache")
        }

    fun clearBook(b: Item) {
        java.util.concurrent.CompletableFuture.runAsync {
            try {
                val ids = linkedSetOf(b.id, editionFor(b.id))
                ids += FanqieShelf.savedEditions(b.id)
                ids += FanqieVoices.knownEditions(b.id)
                val chapters = ids.flatMap { catalog(it) }.mapTo(hashSetOf()) { it.id }
                synchronized(maintenanceLock) {
                    var deleted = 0
                    var failed = 0
                    cache
                        .listFiles()
                        .orEmpty()
                        .filter { file ->
                            file.isFile &&
                                audioName.matches(file.name) &&
                                !Files.isSymbolicLink(file.toPath()) &&
                                file.nameWithoutExtension.substringBefore('-') in chapters
                        }
                        .forEach { if (ChapterCache.delete(it)) deleted++ else failed++ }
                    refreshCache()
                    notice =
                        if (failed > 0)
                            BookMessage(
                                "Cleared %s audio files for this book. Failed to clear %s.",
                                deleted,
                                failed,
                            )
                        else BookMessage("Cleared %s audio files for this book.", deleted)
                }
            } catch (e: Exception) {
                notice = BookMessage("Could not load all chapters. The cache was kept.")
            }
        }
    }

    fun clearAudio() {
        java.util.concurrent.CompletableFuture.runAsync { refreshCache(true) }
    }

    @Volatile private var cachedIds = emptySet<String>()

    fun hasCache(id: String) = id in cachedIds

    fun refreshCache(clear: Boolean = false) =
        synchronized(maintenanceLock) {
            val files =
                cache.listFiles { f ->
                    audioName.matches(f.name) && f.isFile && !Files.isSymbolicLink(f.toPath())
                } ?: return@synchronized
            var size = files.sumOf { it.length() }
            val limit = if (clear) 0L else 1024L * 1024 * 1024
            if (size > limit) {
                for (f in files.sortedBy { it.lastModified() }) {
                    if (size <= limit) break
                    val bytes = f.length()
                    if (ChapterCache.delete(f)) size -= bytes
                }
            }
            cachedIds =
                files
                    .filter { it.length() in 4096..67108864L }
                    .mapTo(hashSetOf()) { it.nameWithoutExtension.substringBefore('-') }
            sizeMb = size / 1048576
            if (clear)
                notice =
                    if (size == 0L) BookMessage("Audio cache cleared")
                    else BookMessage("Some cached audio could not be cleared.")
        }
}
