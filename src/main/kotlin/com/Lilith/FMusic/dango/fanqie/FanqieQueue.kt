package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.fanqie.Fanqie.notice
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.Item
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.cover
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.digits
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.item
import com.Lilith.FMusic.dango.fanqie.FanqieShelf.checkpoint
import com.Lilith.FMusic.dango.fanqie.FanqieShelf.history
import com.Lilith.FMusic.dango.fanqie.FanqieShelf.mark
import com.Lilith.FMusic.dango.fanqie.FanqieShelf.versionMark
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.cache
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.root
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.editionFor
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.humanKey
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.keyFor
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.label
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.savedVoice
import com.Lilith.FMusic.dango.music.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal object FanqieQueue {
    @Volatile
    var playing: Item? = null
        private set

    fun bookFor(t: NeteaseTrack) =
        playing?.takeIf { it.id == t.albumId }
            ?: history().firstOrNull { it.id == t.albumId }
            ?: Item(t.albumId, t.artists.firstOrNull()?.substringBeforeLast(" · ") ?: t.albumId)

    fun play(
        book: Item,
        chapters: List<Item>,
        resume: Boolean,
        version: String = editionFor(book.id),
        oldQueue: Boolean = false,
        source: NeteaseTrack? = null,
    ) {
        checkpoint()
        val saved = versionMark(book, version)
        val coverUrl = cover(book.id)
        val key =
            if (version != book.id) "Real$version"
            else keyFor(book.id).let { if (!oldQueue && humanKey.matches(it)) savedVoice else it }
        val speaker = label(key, book.id)
        val suffix = if (key == "Huihui") "" else "-$key"
        val tracks = chapters.map {
            NeteaseTrack(
                -it.id.toLong(),
                it.name,
                listOf(book.name.substringBefore(" · ") + " · " + speaker),
                0L,
                coverUrl,
                source = MusicSource.FANQIE,
                nativeId = "fanqie:" + it.id + suffix,
                mediaId = if (version == book.id) it.id else "edition:$version",
                albumId = book.id,
            )
        }
        val ms = saved.getOrNull(2)?.toLongOrNull()
        val old = saved.getOrNull(3)?.toLongOrNull() ?: 0L
        val startAt: (() -> Long)? =
            if (resume && ms != null && ms > 0 && saved.getOrNull(1) == chapters.first().id)
                ({ if (old > 0) ms * tracks.first().durationMs / old else ms })
            else null
        if (!MusicPlayer.playChapters(tracks, source, startAt)) return
        val tmp = root.resolve("queue.tmp")
        tmp.writeText(
            "#book " +
                book.line +
                "\n#edition " +
                version +
                "\n" +
                chapters.joinToString("\n") { it.line }
        )
        Files.move(tmp.toPath(), root.resolve("queue.txt").toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        playing = book
        notice = null
    }

    private fun queueItem(line: String): Item? {
        if (' ' !in line) return null
        return item(line).takeIf {
            digits.matches(it.id) && it.id.toLongOrNull() != null && it.name.isNotBlank()
        }
    }

    data class Queue(
        val first: Item,
        val second: List<Item>,
        val edition: String,
        val legacy: Boolean,
    )

    fun readQueue(): Queue? {
        val file = root.resolve("queue.txt")
        if (!file.isFile || file.length() > 16 * 1024 * 1024) return null
        val lines = file.readLines()
        val rows = lines.mapNotNull(::queueItem).distinctBy { it.id }
        if (rows.isEmpty()) return null
        val header =
            lines.firstOrNull()?.takeIf { it.startsWith("#book ") }?.drop(6)?.let(::queueItem)
        val meta = cache.resolve("queue-book.txt")
        val book =
            header
                ?: history().firstOrNull { b ->
                    val id = mark(b).getOrNull(1)
                    rows.any { it.id == id }
                }
                ?: meta
                    .takeIf { it.isFile && it.length() <= 65536 }
                    ?.readLines()
                    ?.let {
                        if (it.size == 2 && queueItem(it.first())?.id == rows.first().id)
                            queueItem(it.last())
                        else null
                    }
                ?: return null
        val version =
            lines.getOrNull(1)?.substringAfter("#edition ", "")?.takeIf { digits.matches(it) }
        val id = versionMark(book, version ?: book.id).getOrNull(1)
        return Queue(
            book,
            rows.drop(rows.indexOfFirst { it.id == id }.coerceAtLeast(0)),
            version ?: book.id,
            version == null,
        )
    }

    fun replay(queue: Queue? = readQueue()) {
        if (queue == null) {
            notice = BookMessage("No queue to resume. Choose a chapter from your shelf.")
            return
        }
        play(queue.first, queue.second, true, queue.edition, queue.legacy)
    }
}
