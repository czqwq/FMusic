package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.fanqie.FanqieStorage.cache
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.read
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.resource
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.settings
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.update
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.edition
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Properties
import java.util.concurrent.TimeUnit

internal object FanqieCatalog {
    data class Item(val id: String, val name: String) {
        val line
            get() = "$id $name"
    }

    val digits = Regex("[1-9][0-9]{14,18}")

    fun item(line: String) = Item(line.substringBefore(' '), line.substringAfter(' '))

    fun cover(id: String) =
        art.getProperty(id, "")
            .takeIf {
                it.matches(Regex("https://[a-zA-Z0-9.-]+[.](byteimg|fqnovelpic)[.]com/[^ ]+"))
            }
            .orEmpty()

    fun JsonObject.str(key: String) =
        get(key)
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            .orEmpty()
            .replace('\n', ' ')
            .replace('\r', ' ')

    private val art by lazy {
        runCatching { read(cache.resolve("covers.properties")) }.getOrDefault(Properties())
    }

    private val glyphs by lazy {
        Regex("""(\d{5}): "(.)"""").findAll(resource("fanqie_font.dart")).associate {
            it.groupValues[1].toInt().toChar() to it.groupValues[2][0]
        }
    }

    private fun decoded(text: String) = buildString {
        for (c in text) append(if (c in '\uE000'..'\uF8FF') glyphs[c] ?: c else c)
    }

    private fun webState(path: String): JsonObject {
        val home = "https://fanqienovel.com/"
        fun request() = SourceHttp.bytes(home + path, home, 8 * 1024 * 1024)
        val bytes =
            try {
                request()
            } catch (e: javax.net.ssl.SSLHandshakeException) {
                if (e.cause !is java.io.EOFException) throw e
                request()
            }
        val html = String(checkNotNull(bytes), Charsets.UTF_8)
        val state =
            html.substringAfter("window.__INITIAL_STATE__=", "").substringBefore("</script>")
        return JsonParser().parse(com.google.gson.stream.JsonReader(state.reader())).asJsonObject
    }

    private fun bookInfo(row: JsonObject): Item {
        val id = row.str("bookId")
        require(digits.matches(id) && row.str("bookName").isNotBlank())
        val status = row.str("creationStatus")
        if (status in listOf("0", "1")) art.setProperty("status.$id", status)
        val words = row.str("wordNumber")
        if (words.isNotBlank()) art.setProperty("words.$id", words)
        val stamp = row.str("lastChapterUpdateTime")
        if (stamp.isNotBlank()) art.setProperty("time.$id", stamp)
        summaries[id] = decoded(row.str("abstract")).take(240)
        val url = row.str("thumbUri").replaceFirst("http://", "https://")
        if (url.isNotBlank()) art.setProperty(id, url)
        return Item(id, decoded(row.str("bookName") + " · " + row.str("author")))
    }

    private val summaries = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun summary(id: String) = summaries[id].orEmpty()

    enum class BookFilter(private val source: String) {
        ALL("All states"),
        ONGOING("Ongoing"),
        COMPLETE("Complete"),
        IN_PROGRESS("In progress"),
        UNPLAYED("Unplayed"),
        UPDATED("Has updates");

        val label
            get() = I18n.text(source)
    }

    fun statusOf(id: String) =
        when (art.getProperty("status.$id")) {
            "0" -> BookFilter.COMPLETE
            "1" -> BookFilter.ONGOING
            else -> null
        }

    fun words(id: String) = art.getProperty("words.$id")?.toLongOrNull() ?: 0L

    fun updated(id: String) = art.getProperty("time.$id")?.toLongOrNull() ?: 0L

    fun info(id: String) =
        listOfNotNull(
                statusOf(id)?.label,
                words(id).takeIf { it > 0 }?.let { I18n.format("%s characters", it) },
                art.getProperty("category.$id"),
            )
            .filter { it.isNotBlank() }
            .joinToString(" · ")

    fun recentQueries() = settings.getProperty("recent", "").split("\n").filter { it.isNotBlank() }

    fun rememberQuery(q: String) = update {
        if (q.isBlank()) remove("recent")
        else
            setProperty(
                "recent",
                (listOf(q) + recentQueries()).distinct().take(8).joinToString("\n"),
            )
    }

    fun filterBooks(rows: List<Item>, state: BookFilter, length: Int): List<Item> = rows.filter {
        val n = words(it.id)
        (state == BookFilter.ALL || statusOf(it.id) == state) &&
            when (length) {
                1 -> n in 1..999999L
                2 -> n in 1000000L..2999999L
                3 -> n >= 3000000L
                else -> true
            }
    }

    private val homeFeeds = mutableMapOf<String, Results>()
    private var homeUpdated = 0L

    private fun recommendations(channel: String): Results =
        synchronized(homeFeeds) {
            if (
                homeFeeds.isEmpty() ||
                    System.nanoTime() - homeUpdated > TimeUnit.MINUTES.toNanos(10)
            ) {
                val home = webState("").getAsJsonObject("home")
                val feeds =
                    listOf("editorList", "weekList", "boyList", "girlList").associateWith { key ->
                        home.getAsJsonArray(key)?.let { booksFrom(it) } ?: Results(emptyList())
                    }
                saveArt()
                homeFeeds.putAll(feeds)
                homeUpdated = System.nanoTime()
            }
            homeFeeds.getValue(channel)
        }

    fun homeSections(): List<Pair<String, List<Item>>> {
        val blocks =
            listOf(
                "Editors’ picks" to "editorList",
                "Popular this week" to "weekList",
                "Men’s picks" to "boyList",
                "Women’s picks" to "girlList",
            )
        return blocks
            .map { it.first to recommendations(it.second).items }
            .filter { it.second.isNotEmpty() }
    }

    fun categories(female: Boolean): Results {
        val groups =
            webState("rank").getAsJsonObject("rank").getAsJsonObject("rankCategoryTypeList")
        val rows = groups.getAsJsonArray(if (female) "female" else "male")
        return Results(
            rows
                .map { Item(it.asJsonObject.str("id"), it.asJsonObject.str("name")) }
                .filter { it.id.toIntOrNull() != null && it.name.isNotBlank() }
                .distinctBy { it.id }
        )
    }

    fun ranking(female: Boolean = false, newBooks: Boolean = false, category: Int = 8): Results {
        require(category >= 0)
        val gender = if (female) 0 else 1
        val mold = if (newBooks) 1 else 2
        val home = "https://fanqienovel.com/"
        val url =
            home +
                "api/rank/category/list?app_id=2503&rank_list_type=3&offset=0&limit=100" +
                "&category_id=$category&rank_version=&gender=$gender&rankMold=$mold"
        val data =
            try {
                val response = SourceHttp.json(url, home)
                check(response.str("code") == "0")
                response.getAsJsonObject("data").also { check(it.has("book_list")) }
            } catch (e: Exception) {
                webState("rank/${gender}_${mold}_$category").getAsJsonObject("rank")
            }
        val books = booksFrom(data.getAsJsonArray("book_list"))
        saveArt()
        return books.copy(total = data.str("total_num").toIntOrNull())
    }

    private fun booksFrom(rows: com.google.gson.JsonArray): Results {
        val books =
            rows
                .mapNotNull {
                    val row = it.asJsonObject
                    if (digits.matches(row.str("bookId")) && row.str("bookName").isNotBlank())
                        bookInfo(row)
                    else null
                }
                .distinctBy { it.id }
        return Results(books)
    }

    fun details(id: String): () -> String {
        require(digits.matches(id))
        val row = webState("page/$id").getAsJsonObject("page")
        require(row.str("bookId") == id)
        val book = bookInfo(row)
        saveArt()
        val state = statusOf(id)
        val category = row.str("category")
        val count = row.str("wordNumber")
        val latest = decoded(row.str("lastChapterTitle"))
        val abstractText = decoded(row.str("abstract"))
        return {
            val stats =
                listOfNotNull(
                    state?.label,
                    category,
                    count.takeIf { it.isNotEmpty() }?.let { I18n.format("%s characters", it) },
                )
            listOf(
                    book.name,
                    stats.filter { it.isNotBlank() }.joinToString(" · "),
                    if (latest.isBlank()) "" else I18n.format("Latest chapter · %s", latest),
                    abstractText,
                )
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }
    }

    fun chapterText(id: String): String {
        require(digits.matches(id))
        val row = webState("reader/$id").getAsJsonObject("reader").getAsJsonObject("chapterData")
        require(row.str("itemId") == id)
        if (listOf("needPay", "isChapterLock").any { row.str(it) in listOf("true", "1") }) return ""
        return decoded(
            row.str("content")
                .replace(Regex("(?i)</p>|<br\\s*/?>"), "\n")
                .replace(Regex("<[^>]*>"), "")
                .replace("&nbsp;", " ")
                .replace("&quot;", "\"")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&")
                .trim()
        )
    }

    @Synchronized
    private fun saveArt() {
        cache.mkdirs()
        cache.resolve("covers.properties").outputStream().use { art.store(it, null) }
    }

    data class Results(
        val items: List<Item>,
        val next: Int? = null,
        val total: Int? = null,
        val sections: List<Pair<String, List<Item>>> = emptyList(),
    )

    fun lookup(query: String, directory: Boolean, offset: Int = 0): Results {
        val home = "https://fanqienovel.com/"
        if (directory) {
            require(digits.matches(query))
            val data =
                SourceHttp.json(home + "api/reader/directory/detail?bookId=$query", home)
                    .getAsJsonObject("data")
            return Results(
                data
                    .getAsJsonArray("chapterListWithVolume")
                    .flatMap { volume ->
                        volume.asJsonArray.map {
                            Item(it.asJsonObject.str("itemId"), it.asJsonObject.str("title"))
                        }
                    }
                    .filter { digits.matches(it.id) && it.id.toLongOrNull() != null }
            )
        }
        val id = query.removePrefix(home + "page/").substringBefore('?').trimEnd('/')
        if (digits.matches(id)) return Results(listOf(Item(id, id)))
        val url =
            "https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/?aid=1967&offset=$offset&q=" +
                SourceHttp.enc(query)
        val data = SourceHttp.json(url, home).getAsJsonObject("data")
        val results = data.getAsJsonArray("ret_data") ?: return Results(emptyList())
        val books = results.mapNotNull {
            val b = it.asJsonObject
            val key = b.str("book_id")
            if (!digits.matches(key) || b.str("title").isBlank()) return@mapNotNull null
            summaries[key] = b.str("abstract").take(240)
            if (b.str("creation_status") in listOf("0", "1"))
                art.setProperty("status.$key", b.str("creation_status"))
            if (b.str("category").isNotBlank()) art.setProperty("category.$key", b.str("category"))
            listOf(b.str("thumb_url"), b.str("audio_thumb_uri"))
                .firstOrNull { u -> ".byteimg.com/" in u }
                ?.let { u -> art.setProperty(key, u.replaceFirst("http://", "https://")) }
            Item(key, b.str("title") + " · " + b.str("author"))
        }
        saveArt()
        val next = data.str("offset").toIntOrNull() ?: (offset + results.size())
        val more =
            data.str("has_more") !in listOf("false", "0") && results.size() > 0 && next > offset
        return Results(books, next.takeIf { more })
    }

    private val catalogs = java.util.concurrent.ConcurrentHashMap<String, List<Item>>()
    private val prefix = Regex("""^\s*第?\s*[0-9]+\s*[集章回]?\s*[.、:：-]?\s*""")

    private fun title(s: String) = s.replaceFirst(prefix, "").trim()

    fun match(id: String, name: String): Item? {
        val key = title(name)
        if (key.isEmpty()) return null
        val rows = catalogs.computeIfAbsent(id) { lookup(it, true).items }
        return rows.singleOrNull { title(it.name) == key }
    }

    fun catalog(id: String) =
        catalogs.computeIfAbsent(id) {
            lookup(it, true).items.also { rows -> check(rows.isNotEmpty()) }
        }

    fun directory(id: String): Results {
        val rows = lookup(id, true).items
        if (rows.isNotEmpty()) catalogs[id] = rows
        return Results(rows)
    }

    fun matchedIndex(rows: List<Item>, name: String): Int {
        val key = title(name).filter { it.isLetterOrDigit() }
        if (key.isBlank()) return -1
        return rows.indices.singleOrNull {
            title(rows[it].name).filter { c -> c.isLetterOrDigit() } == key
        } ?: -1
    }

    fun suggestion(rows: List<Item>, name: String): Int {
        val key = title(name).filter { it.isLetterOrDigit() }
        if (key.length < 3) return -1
        val parts = key.windowed(2).toSet()
        return rows.indices
            .mapNotNull { i ->
                val other = title(rows[i].name).filter { it.isLetterOrDigit() }
                val hits = other.windowed(2).distinct().count { it in parts }
                if (hits >= 2 && hits * 2 >= parts.size) i to hits else null
            }
            .maxByOrNull { it.second }
            ?.first ?: -1
    }

    fun originalFor(t: NeteaseTrack): String? {
        if (edition(t) == t.albumId) return (-t.id).toString()
        val rows = catalog(t.albumId)
        return rows.getOrNull(matchedIndex(rows, t.name))?.id
    }
}
