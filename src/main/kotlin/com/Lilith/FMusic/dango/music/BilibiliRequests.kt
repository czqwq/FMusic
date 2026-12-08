package com.Lilith.FMusic.dango.music

import com.Lilith.FMusic.dango.FancyMusic
import com.Lilith.FMusic.server.bili.bilibili.BilibiliLiveClient
import com.Lilith.FMusic.server.bili.bilibili.CookieStore
import com.Lilith.FMusic.server.bili.config.PluginSettings
import com.Lilith.FMusic.server.bili.request.DanmakuMessage
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object BilibiliRequests {
    class Request(val track: NeteaseTrack, val viewer: String)
    data class Result(val keyword: String, val viewer: String, val tracks: List<NeteaseTrack>)

    private val search = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(8),
        { task -> Thread(task, "FancyMusic-Bilibili-Search").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardPolicy())
    private val entries = mutableListOf<Request>()
    private val candidates = mutableListOf<Result>()
    private val viewers = LinkedHashMap<Long, Long>()
    private val connectionLock = Any()
    @Volatile private var client: BilibiliLiveClient? = null
    @Volatile private var epoch = 0L
    private var room = 0L
    private var lastRequest = 0L
    @Volatile var result: Result? = null
        private set
    @Volatile var status = ""
        private set
    private val prefixes = listOf("/song", "/点歌", "点歌")

    val state get() = client?.state() ?: BilibiliLiveClient.State.STOPPED
    val error get() = client?.lastError().orEmpty()
    val connectedRoom get() = client?.realRoomId()?.takeIf { it > 0L }
    val cookiePath get() = FancyMusic.instance.credentials.path("bilibili/cookie.json")

    fun connect(roomId: Long) = synchronized(connectionLock) {
        if (roomId <= 0L) return@synchronized
        if (room == roomId && client != null) {
            client?.reconnect()
            return@synchronized
        }
        disconnect()
        room = roomId
        val token = epoch
        val settings = PluginSettings.forClient(roomId)
        val directory = try {
            FancyMusic.instance.credentials.path("bilibili/device.properties")
            cookiePath.parent
        } catch (_: java.io.IOException) {
            status = "Unable to open credential storage"
            return@synchronized
        }
        val cookies = CookieStore(directory.toFile(), settings.cookieFile)
        client = BilibiliLiveClient(settings, cookies) { receive(it, token, false) }.also { it.start() }
    }

    fun disconnect() = synchronized(connectionLock) {
        synchronized(this) {
            epoch++
            viewers.clear()
            lastRequest = 0L
        }
        client?.stop()
        client = null
        room = 0L
        search.queue.clear()
    }

    fun simulate(text: String) = receive(DanmakuMessage(-1L, "", text, 0L), epoch, true)

    internal fun keyword(text: String): String? {
        val trimmed = text.trim()
        val prefix = prefixes.firstOrNull {
            trimmed.startsWith(it, ignoreCase = true) && trimmed.length > it.length &&
                (it == "点歌" || trimmed[it.length].isWhitespace())
        } ?: return null
        return trimmed.substring(prefix.length).trim().takeIf { it.isNotEmpty() && it.length <= 256 }
    }

    internal fun songId(query: String): Long? {
        if (query.all { it in '0'..'9' }) return query.toLongOrNull()?.takeIf { it > 0L }
        val uri = runCatching { URI(query) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host?.lowercase() != "music.163.com" || uri.userInfo != null) return null
        val route = if (uri.path == "/" && uri.fragment != null) uri.fragment else uri.path + "?" + uri.query.orEmpty()
        if (route.substringBefore('?').trimEnd('/') != "/song") return null
        return route.substringAfter('?', "").split('&').firstOrNull { it.startsWith("id=") }
            ?.substringAfter('=')?.takeIf { it.all { c -> c in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0L }
    }

    @Synchronized private fun receive(message: DanmakuMessage, token: Long, simulated: Boolean) {
        if (token != epoch) return
        val query = keyword(message.text) ?: return
        val now = System.nanoTime()
        if (!simulated) {
            val last = viewers[message.uid]
            if ((lastRequest != 0L && now - lastRequest < 1_000_000_000L) ||
                (last != null && now - last < 20_000_000_000L)) return
            viewers[message.uid] = now
            if (viewers.size > 512) viewers.remove(viewers.keys.first())
            lastRequest = now
        }
        val viewer = message.username.filter { !it.isISOControl() && it != '§' }.take(48)
        search.execute {
            val tracks = runCatching {
                val id = songId(query)
                when {
                    id != null -> listOfNotNull(NeteaseApi.findSong(id))
                    query.contains("://") -> emptyList()
                    else -> NeteaseApi.search(query, 6).distinctBy { it.key }.take(6)
                }
            }.getOrDefault(emptyList())
            synchronized(this) {
                if (token != epoch) return@synchronized
                result = Result(query, viewer, tracks)
                status = when (tracks.size) {
                    0 -> "No matching requests"
                    1 -> if (add(tracks[0], viewer)) "Request queued" else status
                    else -> {
                        candidates.add(Result(query, viewer, tracks))
                        if (candidates.size > 8) candidates.removeAt(0)
                        "Choose a song version"
                    }
                }
            }
        }
    }

    @Synchronized fun add(track: NeteaseTrack, viewer: String): Boolean {
        if (entries.size >= 50 || entries.any { it.track.key == track.key }) {
            status = "Request already queued or queue full"
            return false
        }
        entries.add(Request(track, viewer))
        status = "Request queued"
        return true
    }

    @Synchronized fun queue(): List<Request> = entries.toList()

    @Synchronized fun pending(): List<Result> = candidates.toList()

    @Synchronized fun select(result: Result, track: NeteaseTrack) {
        if (result in candidates && track in result.tracks && add(track, result.viewer)) candidates.remove(result)
    }

    @Synchronized fun dismiss(result: Result) {
        candidates.remove(result)
    }

    @Synchronized fun first(): Request? = entries.firstOrNull()

    @Synchronized fun poll(): Request? = if (entries.isEmpty()) null else entries.removeAt(0)

    @Synchronized fun remove(request: Request): Boolean = entries.remove(request)

    @Synchronized fun move(request: Request, delta: Int) {
        val index = entries.indexOf(request)
        val target = index + delta
        if (index in entries.indices && target in entries.indices) {
            entries.removeAt(index)
            entries.add(target, request)
        }
    }
}
