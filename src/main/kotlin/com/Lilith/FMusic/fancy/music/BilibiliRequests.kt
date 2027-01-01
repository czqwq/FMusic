package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.server.bili.bilibili.BilibiliLiveClient
import com.Lilith.FMusic.server.bili.bilibili.CookieStore
import com.Lilith.FMusic.server.bili.config.PluginSettings
import com.Lilith.FMusic.server.bili.json.JsonValue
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
    private val recent = LinkedHashMap<Long, LiveDanmaku>()
    private val hidden = linkedSetOf<Long>()
    private val restricted = linkedSetOf<Long>()
    private val connectionLock = Any()
    @Volatile private var client: BilibiliLiveClient? = null
    @Volatile private var epoch = 0L
    private var room = 0L
    private var lastRequest = 0L
    @Volatile var result: Result? = null
        private set
    @Volatile var status = ""
        private set
    private val feed = LiveFeed()
    val live get() = feed.snapshot
    @Volatile var command = RequestCommand()
        private set

    @Volatile var autoQueue = true
        private set

    fun configure(prefixes: String, suffix: String, autoQueue: Boolean) {
        this.autoQueue = autoQueue
        if (command.prefixes != prefixes || command.suffix != suffix) command = RequestCommand(prefixes, suffix)
    }

    @Synchronized fun loadFilters(chat: String, requests: String) {
        fun restore(ids: MutableSet<Long>, value: String) {
            ids.clear()
            value.split(',').mapNotNull { it.toLongOrNull() }.filter { it > 0 }.forEach { ids.add(it) }
        }
        restore(hidden, chat)
        restore(restricted, requests)
    }

    @Synchronized fun isFiltered(uid: Long, chat: Boolean) = uid in if (chat) hidden else restricted

    @Synchronized fun toggleFilter(uid: Long, chat: Boolean): String {
        val ids = if (chat) hidden else restricted
        if (uid > 0L && !ids.remove(uid)) {
            ids.add(uid)
            if (chat) feed.hide(uid)
        }
        return ids.joinToString(",")
    }

    @Synchronized fun people(): List<LiveDanmaku> = recent.values.toList().asReversed() +
        (hidden + restricted).filterNot(recent::containsKey).map { LiveDanmaku("", "", uid = it) }

    @Synchronized fun clearChat() = feed.clear()

    val state get() = client?.state() ?: BilibiliLiveClient.State.STOPPED
    val error get() = client?.lastError().orEmpty()
    val connectedRoom get() = client?.realRoomId()?.takeIf { it > 0L }
    @Volatile var activeCookies: CookieStore? = null
        private set

    fun refreshLogin() = synchronized(connectionLock) {
        BiliModeration.reset()
        client?.reconnect()
    }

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
            FancyMusic.instance.credentials.path("bilibili/qr.json")
            cookiePath.parent
        } catch (_: java.io.IOException) {
            status = "Unable to open credential storage"
            return@synchronized
        }
        val cookies = CookieStore(directory.toFile(), settings.cookieFile, "qr.json")
        activeCookies = cookies
        client = BilibiliLiveClient.forLiveRoom(settings, cookies) { receiveEvent(it, token) }
        client?.start()
    }

    fun disconnect() = synchronized(connectionLock) {
        synchronized(this) {
            epoch++
            feed.clear()
            recent.clear()
            BiliModeration.reset()
            result = null
            status = ""
            viewers.clear()
            lastRequest = 0L
        }
        client?.stop()
        client = null
        activeCookies = null
        room = 0L
        search.queue.clear()
    }

    @Synchronized fun simulate(text: String) {
        val content = LiveDanmaku.clean(text).ifEmpty { return }
        receive(LiveDanmaku("", content, uid = -1), epoch, true)
    }

    @Synchronized internal fun receiveEvent(body: JsonValue, token: Long = epoch) {
        if (token != epoch) return
        if (body.get("cmd").asString("") == "WATCHED_CHANGE") {
            feed.watched(body.get("data").get("num").asLong(-1))
            return
        }
        receive(LiveDanmaku.decode(body, client?.anchorUid() ?: 0L) ?: return, token, false)
    }

    internal fun keyword(text: String): String? = command.parse(text)

    internal fun songId(query: String): Long? {
        if (query.all { it in '0'..'9' }) return query.toLongOrNull()?.takeIf { it > 0L }
        val uri = runCatching { URI(query) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host?.lowercase() != "music.163.com" || uri.userInfo != null) return null
        val route = if (uri.path == "/" && uri.fragment != null) uri.fragment else uri.path + "?" + uri.query.orEmpty()
        if (route.substringBefore('?').trimEnd('/') != "/song") return null
        return route.substringAfter('?', "").split('&').firstOrNull { it.startsWith("id=") }
            ?.substringAfter('=')?.takeIf { it.all { c -> c in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0L }
    }

    private fun receive(message: LiveDanmaku, token: Long, simulated: Boolean) {
        if (message.uid > 0) {
            val previous = recent.remove(message.uid)
            recent[message.uid] = if (previous == null) message else message.copy(
                user = message.user.ifBlank { previous.user },
                admin = if (message.kind == LiveDanmaku.Kind.CHAT) message.admin else previous.admin || message.admin,
                anchor = previous.anchor || message.anchor,
                media = message.media.copy(avatar = message.media.avatar.ifBlank { previous.media.avatar }))
            if (recent.size > 100) recent.remove(recent.keys.first())
        }
        if (message.uid !in hidden) feed.append(recent[message.uid] ?: message)
        if (message.kind != LiveDanmaku.Kind.CHAT || message.uid in restricted || message.media.sticker.isNotEmpty()) return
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
        val viewer = message.user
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
                if (token != epoch || message.uid in restricted) return@synchronized
                acceptResult(Result(query, viewer, tracks))
            }
        }
    }

    /** Only enqueue here. Playback runs under the player lock, never inside the search callback. */
    @Synchronized internal fun acceptResult(match: Result) {
        result = match
        when {
            match.tracks.isEmpty() -> status = "No matching requests"
            autoQueue || match.tracks.size == 1 -> add(match.tracks.first(), match.viewer)
            else -> {
                candidates.add(match)
                if (candidates.size > 8) candidates.removeAt(0)
                status = "Choose a song version"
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

    @Synchronized fun queueSize() = entries.size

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
