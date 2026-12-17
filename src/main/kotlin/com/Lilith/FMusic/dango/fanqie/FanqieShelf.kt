package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.fanqie.Fanqie.owns
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.BookFilter
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.Item
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.digits
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.item
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.lookup
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.statusOf
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.updated
import com.Lilith.FMusic.dango.fanqie.FanqieQueue.playing
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.read
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.settings
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.shelfFile
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.update
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.edition
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.editionFor
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.*

internal object FanqieShelf {
    private val shelf by lazy { read(shelfFile) }
    private val progressKeys =
        lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            HashMap<String, String>().also { keys ->
                synchronized(shelf) {
                    for (key in shelf.stringPropertyNames()) {
                        val id = key.substringBefore(' ')
                        if (digits.matches(id)) keys[id] = key
                    }
                }
            }
        }
    private val shelfWriter = lazy {
        ShelfWriter(shelf, shelfFile) { changes ->
            if (changes.keys.any { !settings.containsKey("addedAt.$it") })
                update {
                    for ((book, time) in changes) putIfAbsent("addedAt.$book", time.toString())
                }
        }
    }

    fun flushShelf() {
        if (shelfWriter.isInitialized()) shelfWriter.value.flush()
    }

    fun history() =
        synchronized(shelf) {
            shelf
                .stringPropertyNames()
                .filterNot { it.startsWith("@") }
                .sortedByDescending { shelf.getProperty(it) }
                .map(::item)
        }

    fun pinned(b: Item) = settings.containsKey("pin." + b.id)

    fun onShelf(b: Item) =
        !settings.containsKey("hidden." + b.id) &&
            (settings.containsKey("added." + b.id) || mark(b).isNotEmpty())

    fun books() =
        (history() +
                settings
                    .stringPropertyNames()
                    .filter { it.startsWith("added.") }
                    .sortedDescending()
                    .map { item(settings.getProperty(it)) })
            .distinctBy { it.id }
            .filterNot { settings.containsKey("hidden." + it.id) }
            .sortedByDescending(::pinned)

    fun setListed(b: Item, listed: Boolean) = update {
        if (listed) {
            remove("hidden." + b.id)
            setProperty("added." + b.id, b.line)
            setProperty("addedAt." + b.id, System.currentTimeMillis().toString())
        } else {
            remove("pin." + b.id)
            remove("added." + b.id)
            setProperty("hidden." + b.id, "1")
        }
    }

    fun togglePin(b: Item) = update {
        val key = "pin." + b.id
        if (remove(key) == null) setProperty(key, "1")
    }

    fun badge(b: Item) =
        listOfNotNull(
                if (pinned(b)) I18n.text("Pinned") else null,
                settings.getProperty("new." + b.id)?.let { I18n.format("%s new chapters", it) },
            )
            .joinToString(" · ")

    fun shelfBooks(query: String, sort: Int, state: BookFilter): List<Item> {
        val rows =
            books().filter {
                it.name.contains(query.trim(), true) &&
                    when (state) {
                        BookFilter.UPDATED -> settings.containsKey("new." + it.id)
                        BookFilter.UNPLAYED -> mark(it).isEmpty()
                        BookFilter.IN_PROGRESS ->
                            mark(it).let { m ->
                                m.size >= 4 &&
                                    (m[2].toLongOrNull() ?: 0) < (m[3].toLongOrNull() ?: 0)
                            }
                        BookFilter.ALL -> true
                        else -> statusOf(it.id) == state
                    }
            }
        val sorted =
            when (sort) {
                1 -> rows.sortedByDescending { updated(it.id) }
                2 ->
                    rows.sortedByDescending {
                        settings.getProperty("addedAt." + it.id, "0").toLongOrNull() ?: 0
                    }
                else -> rows
            }
        return sorted.sortedByDescending(::pinned)
    }

    fun recordDirectory(id: String, rows: List<Item>, opened: Boolean) {
        if (rows.isEmpty()) return
        update {
            val key = "last.$id"
            val last = getProperty(key)
            if (opened || last == null) {
                setProperty(key, rows.last().id)
                remove("new.$id")
            } else {
                val index = rows.indexOfLast { it.id == last }
                if (index in 0 until rows.lastIndex)
                    setProperty("new.$id", (rows.lastIndex - index).toString())
                else remove("new.$id")
            }
        }
    }

    fun checkUpdates(): BookMessage {
        val list = books()
        var failed = 0
        var changed = 0
        for (b in list) {
            try {
                val rows = lookup(editionFor(b.id), true).items
                check(rows.isNotEmpty())
                recordDirectory(b.id, rows, false)
                if (settings.containsKey("new." + b.id)) changed++
            } catch (e: Exception) {
                failed++
            }
        }
        return if (failed > 0)
            BookMessage(
                "Checked %s books. Updated books: %s. Failed checks: %s.",
                list.size,
                changed,
                failed,
            )
        else BookMessage("Checked %s books. Updated books: %s.", list.size, changed)
    }

    fun versionMark(book: Item, edition: String): List<String> {
        val record = shelf.getProperty("@${book.id}.$edition")
        if (record != null) return record.split(" ", limit = 5)
        return if (edition == book.id && !shelf.containsKey("@last." + book.id)) mark(book)
        else emptyList()
    }

    fun mark(book: Item): List<String> {
        val key =
            shelf.stringPropertyNames().firstOrNull { it.startsWith(book.id + " ") }
                ?: return emptyList()
        return shelf.getProperty(key)?.split(" ", limit = 5).orEmpty()
    }

    fun checkpoint(allowStart: Boolean = false) =
        synchronized(MusicPlayer) {
            val t = MusicPlayer.current ?: return
            if (
                !owns(t) ||
                    (MusicPlayer.state != MusicPlayer.State.PLAYING &&
                        MusicPlayer.state != MusicPlayer.State.PAUSED)
            )
                return
            val ms = MusicPlayer.positionMs
            if (ms <= 0 && !allowStart) return
            val book =
                playing?.takeIf { it.id == t.albumId }
                    ?: Item(
                        t.albumId,
                        t.artists.firstOrNull()?.substringBeforeLast(" · ") ?: t.albumId,
                    )
            val version = edition(t)
            val pos = " ${-t.id} $ms ${t.durationMs} ${t.name}"
            val now = System.currentTimeMillis()
            synchronized(shelf) {
                if (
                    shelf.getProperty("@last." + book.id) == version &&
                        shelf.getProperty(book.line, "").endsWith(pos)
                )
                    return
                if (!shelf.containsKey("@last." + book.id))
                    mark(book)
                        .takeIf { it.isNotEmpty() }
                        ?.let {
                            if (
                                version != book.id ||
                                    shelf.getProperty("@${book.id}.${book.id}") == null
                            )
                                shelf.setProperty("@${book.id}.${book.id}", it.joinToString(" "))
                        }
                progressKeys.value.remove(book.id)?.takeIf { it != book.line }?.let(shelf::remove)
                progressKeys.value[book.id] = book.line
                val record = now.toString() + pos
                shelf.setProperty("@last." + book.id, version)
                shelf.setProperty("@${book.id}.$version", record)
                shelf.setProperty(book.line, record)
            }
            shelfWriter.value.changed(book.id, now)
        }

    fun savedEditions(book: String) =
        shelf
            .stringPropertyNames()
            .filter { it.startsWith("@$book.") }
            .map { it.substringAfter('.') }
}
