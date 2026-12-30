package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.browser.BrowserAddress
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

/** Only explicitly starred URLs go to disk. All collections here are owned by the UI thread. */
internal object BrowserLibrary {
    private const val HISTORY_SIZE = 100
    private const val BOOKMARK_LIMIT = 500
    private val saved = linkedMapOf<String, String>()
    private val recent = linkedMapOf<String, String>()
    private var bookmarks: List<Map.Entry<String, String>>? = null
    private var historyEntries: List<Map.Entry<String, String>>? = null
    private val file get() = FancyClient.platform.configDir.resolve("browser-bookmarks.tsv")
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "FancyBrowser-Bookmarks").apply { isDaemon = true }
    }
    private var last = ""
    private var loaded = false
    @Volatile var error = ""
        private set
    private val privateParameter = Regex(
        """(?i)[?&#](?:[^?&#=]*token|session(?:id)?|auth|code|key|password|signature|sig|ticket|state|secret)="""
    )

    private fun valid(url: String) = url.length <= 8192 &&
        (url.startsWith("https://") || url.startsWith("http://")) && BrowserAddress.resolve(url) == url

    // A clipped emoji must not leave an unpaired surrogate in the UTF-8 bookmark file.
    private fun clean(title: String) =
        title.take(128).dropLastWhile { it.isHighSurrogate() }.filterNot { it.isISOControl() }

    fun load() {
        if (loaded) return
        try {
            if (Files.exists(file)) {
                require(Files.size(file) <= 16L * 1024 * 1024)
                val items = linkedMapOf<String, String>()
                Files.newBufferedReader(file).useLines { lines ->
                    for (line in lines) {
                        val address = line.substringBefore('\t')
                        if (valid(address)) items[address] = clean(line.substringAfter('\t', ""))
                        if (items.size == BOOKMARK_LIMIT) break
                    }
                }
                saved.putAll(items)
                bookmarks = null
            }
            loaded = true
            error = ""
        } catch (_: Exception) {
            error = "Could not read bookmarks"
        }
    }

    fun visit(url: String, title: String) {
        if (url == last) {
            if (url in recent && title.isNotEmpty() && recent[url] != title) {
                val next = clean(title)
                if (recent[url] != next) {
                    recent[url] = next
                    historyEntries = null
                }
            }
            return
        }
        last = url
        if (!valid(url) || privateParameter.containsMatchIn(url)) return
        historyEntries = null
        recent.remove(url)
        recent[url] = clean(title)
        if (recent.size > HISTORY_SIZE) recent.remove(recent.keys.first())
    }

    // Keep 'last' so the current page is not re-added on the next render tick.
    fun removeHistory(url: String) {
        recent.remove(url)
        historyEntries = null
        BrowserTabStore.closed.removeAll { it.tab.url == url }
    }

    fun clearHistory() {
        recent.clear()
        historyEntries = null
        BrowserTabStore.closed.clear()
    }

    fun contains(url: String) = url in saved
    fun entries(history: Boolean): List<Map.Entry<String, String>> = if (history) {
        historyEntries ?: recent.entries.toList().asReversed().also { historyEntries = it }
    } else {
        bookmarks ?: saved.entries.toList().asReversed().also { bookmarks = it }
    }

    fun toggle(url: String, title: String) {
        if (!loaded || !valid(url)) return
        if (saved.remove(url) == null) {
            if (saved.size >= BOOKMARK_LIMIT) {
                error = "Bookmark limit reached"
                return
            }
            saved[url] = clean(title)
        }
        bookmarks = null
        val destination = file
        val snapshot = saved.map { (address, label) -> "$address\t$label" }
        error = ""
        writer.execute {
            try {
                Files.createDirectories(destination.parent)
                val temp = Files.createTempFile(destination.parent, "browser-bookmarks-", ".tmp")
                try {
                    Files.write(temp, snapshot, Charsets.UTF_8)
                    try {
                        Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING)
                    }
                } finally {
                    Files.deleteIfExists(temp)
                }
                error = ""
            } catch (_: Exception) {
                error = "Could not save bookmarks"
            }
        }
    }
}
