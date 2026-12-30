package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.browser.BrowserAddress
import com.Lilith.FMusic.fancy.browser.BrowserManager as Browser
import com.Lilith.FMusic.fancy.browser.BrowserTab
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors

/** Open and closed tabs stay in memory. Only explicitly named snapshots are written to disk. */
internal object BrowserTabStore {
    enum class Order(val label: String) {
        ORIGINAL("Original order"), SITE("Group by site"), TITLE("Sort by title"), CUSTOM("Custom order")
    }

    data class Closed(val tab: BrowserTab, val at: Long = System.currentTimeMillis())
    val closed = mutableListOf<Closed>()
    var vertical = false
    var order = Order.ORIGINAL
    private var generation = Browser.epoch
    private val pinned = mutableSetOf<Int>()
    private val custom = mutableListOf<Int>()
    val hasCustom get() = custom.isNotEmpty()
    private var lastSource: List<BrowserTab>? = null
    private var lastOrder = Order.ORIGINAL
    private var ordered = emptyList<BrowserTab>()
    private val privateParameter = Regex(
        """(?i)[?&#](?:[^?&#=]*token|session(?:id)?|auth|code|key|password|signature|sig|ticket|state|secret)="""
    )

    fun domain(url: String): String = try {
        URI(url).host.orEmpty().lowercase().removePrefix("www.")
    } catch (_: Exception) { "" }

    fun tabs(): List<BrowserTab> {
        if (generation != Browser.epoch) {
            generation = Browser.epoch
            pinned.clear()
            custom.clear()
            if (order == Order.CUSTOM) order = Order.ORIGINAL
            lastSource = null
        }
        val source = Browser.tabs
        if (source !== lastSource || order != lastOrder) {
            pinned.removeAll { id -> source.none { it.id == id } }
            custom.removeAll { id -> source.none { it.id == id } }
            if (custom.isEmpty() && order == Order.CUSTOM) order = Order.ORIGINAL
            lastSource = source
            lastOrder = order
            val sorted = when (order) {
                Order.ORIGINAL -> source
                Order.SITE -> source.sortedBy { domain(it.url).ifEmpty { "~" } }
                Order.TITLE -> source.sortedBy { it.title.ifBlank { it.url }.lowercase() }
                Order.CUSTOM -> source.sortedBy { custom.indexOf(it.id).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }
            }
            ordered = if (pinned.isEmpty()) sorted else sorted.sortedBy { it.id !in pinned }
        }
        return ordered
    }

    fun pinned(id: Int) = generation == Browser.epoch && id in pinned

    fun togglePinned(id: Int) {
        if (tabs().none { it.id == id }) return
        if (!pinned.add(id)) pinned.remove(id)
        lastSource = null
    }

    /** A drag starts with the visible order, including any title or site sort already applied. */
    fun move(id: Int, target: Int) {
        val ids = tabs().map { it.id }.toMutableList()
        val index = ids.indexOf(target)
        if (id == target || index < 0 || pinned(id) != pinned(target) || !ids.remove(id)) return
        ids.add(index, id)
        custom.clear()
        custom.addAll(ids)
        order = Order.CUSTOM
        lastSource = null
    }

    private fun valid(url: String) = url.length <= 8192 &&
        (url.startsWith("http://") || url.startsWith("https://")) &&
        BrowserAddress.resolve(url) == url && !privateParameter.containsMatchIn(url)

    fun url(tab: BrowserTab): String =
        if (tab.id == Browser.activeTabId && Browser.url.isNotEmpty()) Browser.url else tab.url

    fun remember(id: Int) {
        val tab = Browser.tabs.firstOrNull { it.id == id } ?: return
        val address = url(tab)
        if (!valid(address)) return
        closed.add(0, Closed(tab.copy(url = address)))
        if (closed.size > 32) closed.removeAt(closed.lastIndex)
    }

    private const val LIMIT = 32
    private val saved = linkedMapOf<String, List<String>>()
    val workspaces get() = saved.entries.toList().asReversed()
    fun contains(name: String) = name in saved
    private fun validName(name: String) =
        name.length in 1..48 && name.isNotBlank() && name.none { it.isISOControl() } && !name.last().isHighSurrogate()
    private val file get() = FancyClient.platform.configDir.resolve("browser-workspaces.tsv")
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "FancyBrowser-Workspaces").apply { isDaemon = true }
    }
    private var loaded = false
    @Volatile var error = ""
        private set

    fun load() {
        if (loaded) return
        try {
            val current = linkedMapOf<String, List<String>>()
            if (Files.exists(file)) {
                require(Files.size(file) <= 8L * 1024 * 1024)
                Files.newBufferedReader(file).useLines { lines ->
                    for (line in lines) {
                        val parts = line.split('\t', limit = 10)
                        val name = parts[0]
                        val urls = parts.drop(1)
                        if (validName(name) &&
                            urls.size in 1..8 && urls.all(::valid)) current[name] = urls
                        if (current.size == LIMIT) break
                    }
                }
            }
            saved.putAll(current)
            error = ""
            loaded = true
        } catch (_: Exception) {
            error = "Could not load workspaces"
        }
    }

    fun save(name: String): String {
        if (!loaded) return "Could not load workspaces"
        if (!validName(name)) return "Workspace name"
        if (name !in saved && saved.size >= LIMIT) return "Workspace limit reached"
        val urls = tabs().map(::url).filter(::valid)
        if (urls.isEmpty()) return "No pages to save"
        saved.remove(name)
        saved[name] = urls
        persist()
        return ""
    }

    fun delete(name: String) {
        if (loaded && saved.remove(name) != null) persist()
    }

    private fun persist() {
        val target = file
        val snapshot = saved.map { (name, urls) -> (listOf(name) + urls).joinToString("\t") }
        error = ""
        writer.execute {
            try {
                Files.createDirectories(target.parent)
                val temp = Files.createTempFile(target.parent, "browser-workspaces-", ".tmp")
                try {
                    Files.write(temp, snapshot, Charsets.UTF_8)
                    try {
                        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
                    }
                } finally {
                    Files.deleteIfExists(temp)
                }
                error = ""
            } catch (_: Exception) {
                error = "Could not save workspaces"
            }
        }
    }
}
