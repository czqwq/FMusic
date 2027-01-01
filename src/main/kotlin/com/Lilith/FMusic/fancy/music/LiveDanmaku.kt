package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.server.bili.json.JsonValue

/** A blank prefix permits suffix-only requests. Two blank fields mean chat only. */
internal class RequestCommand(val prefixes: String = DEFAULT, val suffix: String = "") {
    private val commands = prefixes.split(',', '，').map { it.trim() }.filter { it.isNotEmpty() }
    private val byLength = commands.sortedByDescending { it.length }
    private val ending = suffix.trim()

    fun parse(text: String): String? {
        val message = text.trim()
        if (!message.endsWith(ending, ignoreCase = true)) return null
        val body = message.dropLast(ending.length).trimEnd()
        val prefix = if (commands.isEmpty()) {
            if (ending.isEmpty()) return null
            ""
        } else byLength.firstOrNull {
            body.startsWith(it, ignoreCase = true) && body.length > it.length &&
                // Keep /song from matching /songbook. Chinese commands may touch the title.
                (it.last() !in 'a'..'z' && it.last() !in 'A'..'Z' || body[it.length].isWhitespace())
        } ?: return null
        return body.drop(prefix.length).trim().takeIf { it.length in 1..256 }
    }

    fun format(title: String): String? {
        if (commands.isEmpty() && ending.isEmpty()) return null
        return listOfNotNull(commands.firstOrNull(), title, ending.takeIf(String::isNotEmpty)).joinToString(" ")
    }

    companion object {
        const val DEFAULT = "/song, /点歌, 点歌"
    }
}

internal data class LiveDanmaku(
    val user: String,
    val text: String,
    val kind: Kind = Kind.CHAT,
    val uid: Long = 0,
    val level: Int = 0,
    val color: Int = 0xffffff,
    val amount: Int = 0,
    val received: Long = System.nanoTime(),
    val media: DanmakuMedia = DanmakuMedia(),
    val admin: Boolean = false,
    val anchor: Boolean = false,
) {
    enum class Kind { CHAT, GIFT, GUARD, SUPER_CHAT, JOIN }

    companion object {
        fun clean(value: String, limit: Int = 320): String = value.take(limit)
            .filterNot { it.isISOControl() || it == '§' || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
            .trim().dropLastWhile { it.isHighSurrogate() }

        fun decode(body: JsonValue, anchorUid: Long = 0): LiveDanmaku? {
            val cmd = body.get("cmd").asString("").substringBefore(':')
            if (cmd == "DANMU_MSG") {
                val info = body.get("info")
                val who = LiveIdentity.chat(body, anchorUid)
                val media = DanmakuMedia.decode(body)
                val text = clean(info.get(1).asString("")).ifEmpty {
                    if (media.sticker.isEmpty()) return null
                    "[表情]"
                }
                return LiveDanmaku(who.name, text, uid = who.uid, level = who.level,
                    color = info.get(0).get(3).asInt(0xffffff), media = media,
                    admin = who.admin, anchor = who.anchor)
            }
            if (cmd == "INTERACT_WORD" || cmd == "INTERACT_WORD_V2") {
                val who = LiveIdentity.join(body, anchorUid) ?: return null
                return LiveDanmaku(who.name, "", Kind.JOIN, who.uid, who.level,
                    media = DanmakuMedia(avatar = DanmakuMedia.cdn(who.avatar)),
                    admin = who.admin, anchor = who.anchor)
            }
            if (cmd != "SEND_GIFT" && cmd != "GUARD_BUY" && cmd != "SUPER_CHAT_MESSAGE") return null
            val data = body.get("data")
            val sender = data.get("sender_uinfo").takeUnless { it.isNull } ?: data.get("uinfo")
            val uid = data.get("uid").asLong(0).takeIf { it > 0 } ?: sender.get("uid").asLong(0)
            val info = data.get("user_info")
            val name = clean(info.get("uname").asString("").ifBlank { data.get("uname").asString("") }
                .ifBlank { data.get("username").asString("") }.ifBlank { sender.get("base").get("name").asString("") }, 40)
            val medal = data.get("medal_info")
            val level = medal.get("medal_level").asInt(medal.get("level").asInt(0)).coerceIn(0, 999)
            val admin = info.get("manager").asInt(0) == 1 || info.get("manager").asBoolean(false)
            fun event(kind: Kind, text: String, amount: Int = 0) = LiveDanmaku(name, text, kind, uid, level,
                amount = amount, media = DanmakuMedia.decode(body), admin = admin, anchor = anchorUid > 0 && uid == anchorUid)
            return when (cmd) {
                "SEND_GIFT" -> event(Kind.GIFT, clean(data.get("giftName").asString(""), 48).ifEmpty { return null },
                    data.get("num").asInt(1).coerceAtLeast(1))
                "GUARD_BUY" -> event(Kind.GUARD, clean(data.get("gift_name").asString(""), 48))
                else -> event(Kind.SUPER_CHAT, clean(data.get("message").asString("")).ifEmpty { return null },
                    data.get("price").asInt(0).coerceAtLeast(0))
            }
        }
    }
}

/** Publish immutable snapshots. Only the socket callback and local simulator append to this buffer. */
internal class LiveFeed {
    data class Snapshot(val items: List<LiveDanmaku> = emptyList(), val count: Long = 0,
                        val watched: Long? = null, val session: Long = 0, val resetAt: Long = 0)
    @Volatile var snapshot = Snapshot()
        private set

    fun append(item: LiveDanmaku) {
        val old = snapshot
        snapshot = old.copy(items = old.items.takeLast(79) + item, count = old.count + 1)
    }

    fun watched(count: Long) {
        if (count >= 0) snapshot = snapshot.copy(watched = count)
    }

    fun clear() { snapshot = Snapshot(session = snapshot.session + 1) }

    fun hide(uid: Long) {
        if (uid <= 0L) return
        val old = snapshot
        // Flush in-flight messages too. A new lane consumer must not replay retained history.
        snapshot = old.copy(items = old.items.filterNot { it.uid == uid }, session = old.session + 1, resetAt = old.count)
    }
}

/** Fixed speed for every item in a lane prevents a long message overtaking a short one. */
internal class ChatLanes {
    class Flight(val text: String, val color: Int, val width: Float, val lane: Int, var x: Float, val media: DanmakuMedia)
    private val active = mutableListOf<Flight>()
    private val pending = ArrayDeque<LiveDanmaku>()
    private var last = 0L
    private var session = -1L
    private var seen = 0L

    fun reset(feed: LiveFeed.Snapshot) {
        active.clear()
        pending.clear()
        session = feed.session
        seen = feed.count
        last = 0L
    }

    fun frame(feed: LiveFeed.Snapshot, now: Long, width: Float, lanes: Int, seconds: Int,
              measure: (String, DanmakuMedia) -> Float): List<Flight> {
        if (session != feed.session) {
            reset(feed)
            seen = feed.resetAt
        }
        val distance = if (last == 0L) 0f else (now - last) / 1e9f * width / seconds
        last = now
        active.removeAll {
            it.x -= distance
            it.x + it.width <= 0f || it.lane >= lanes
        }
        val added = (feed.count - seen).coerceIn(0, feed.items.size.toLong()).toInt()
        seen = feed.count
        for (index in feed.items.size - added until feed.items.size) {
            val item = feed.items[index]
            if (item.kind == LiveDanmaku.Kind.CHAT) pending.addLast(item)
        }
        while (pending.isNotEmpty() && (pending.size > 24 || now - pending.first().received > 4_000_000_000L)) {
            pending.removeFirst()
        }
        for (lane in 0 until lanes) {
            if (pending.isEmpty()) break
            if (active.any { it.lane == lane && it.x + it.width + 42f > width }) continue
            val item = pending.removeFirst()
            val text = item.text.take(96).dropLastWhile { it.isHighSurrogate() }
            active += Flight(text, item.color, measure(text, item.media), lane, width, item.media)
        }
        return active
    }
}
