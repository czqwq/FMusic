package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.server.bili.json.Json
import com.Lilith.FMusic.server.bili.json.JsonValue
import java.net.URI

/** Inline emotes are indexed by their literal chat text, e.g. [笑哭]. */
internal data class DanmakuMedia(
    val avatar: String = "",
    val emotes: Map<String, String> = emptyMap(),
    val sticker: String = "",
    val stickerRatio: Float = 1f,
) {
    companion object {
        /** Some rooms send the options and extra metadata as JSON-encoded strings. */
        private fun unpack(value: JsonValue): JsonValue {
            if (value.type() != JsonValue.Type.STRING) return value
            val text = value.asString("").trim()
            if (text.length !in 2..16384 || !text.startsWith('{')) return JsonValue.nullValue()
            return runCatching { Json.parse(text) }.getOrNull() ?: JsonValue.nullValue()
        }

        // Do not fetch arbitrary URLs supplied by a chat event. Upgrade old CDN links to HTTPS.
        internal fun cdn(value: String): String {
            if (value.length !in 1..1024) return ""
            val uri = runCatching { URI(value) }.getOrNull() ?: return ""
            if (uri.scheme != null && !uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) return ""
            val host = uri.host?.lowercase() ?: return ""
            if (!host.endsWith(".hdslb.com") || uri.port != -1 || uri.userInfo != null || uri.fragment != null ||
                uri.rawPath.isNullOrBlank()) return ""
            return "https://$host${uri.rawPath}" + (uri.rawQuery?.let { "?$it" } ?: "")
        }

        fun decode(body: JsonValue): DanmakuMedia {
            val info = body.get("info").get(0)
            val mode = info.get(15)
            val data = body.get("data")
            val face = sequenceOf(
                mode.get("user").get("base"), data.get("uinfo").get("base"),
                data.get("sender_uinfo").get("base"), data.get("user_info"), data,
            ).map { cdn(it.get("face").asString("")) }.firstOrNull { it.isNotEmpty() }.orEmpty()
            val options = unpack(info.get(13))
            val sticker = cdn(options.get("url").asString(""))
            val ratio = options.get("width").asInt(1).toFloat() / options.get("height").asInt(1).coerceAtLeast(1)
            val extra = unpack(mode.get("extra"))
            val emotes = buildMap {
                for ((token, emote) in extra.get("emots").asObject()) {
                    if (token.length !in 1..48) continue
                    val url = cdn(emote.get("url").asString(""))
                    if (url.isNotEmpty()) put(token, url)
                    if (size >= 16) break
                }
            }
            return DanmakuMedia(face, emotes, sticker, ratio.coerceIn(0.6f, 4f))
        }
    }
}
