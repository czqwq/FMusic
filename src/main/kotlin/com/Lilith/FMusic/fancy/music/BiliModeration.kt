package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.server.bili.bilibili.BilibiliLiveClient.State
import com.Lilith.FMusic.server.bili.bilibili.CookieStore
import com.Lilith.FMusic.server.bili.http.SimpleHttpClient
import com.Lilith.FMusic.server.bili.json.Json
import com.Lilith.FMusic.server.bili.util.UrlCodec
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/** One confirmed action at a time, with no redirects or automatic retries. */
internal object BiliModeration {
    private const val ENDPOINT = "https://api.live.bilibili.com/xlive/web-ucenter/v1/banned/"
    private const val DISCONNECTED = "Connect to this room first"
    private const val SIGN_IN = "Sign in to moderate"
    private const val DENIED = "Moderation denied · check permissions"
    private const val FAILED = "Moderation failed · check connection"
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "FancyMusic-Bilibili-Moderation").apply { isDaemon = true }
    }

    @Volatile var busy = false
        private set
    @Volatile var status = ""
        private set
    @Volatile private var generation = 0L

    @Synchronized fun reset() {
        generation++
        status = ""
    }

    private fun connected(room: Long, cookies: CookieStore) = room > 0 && BilibiliRequests.connectedRoom == room &&
        BilibiliRequests.state == State.CONNECTED && BilibiliRequests.activeCookies === cookies

    @Synchronized fun submit(room: Long, uid: Long, mute: Boolean) {
        if (busy) return
        val cookies = BilibiliRequests.activeCookies
        if (cookies == null || !connected(room, cookies)) {
            status = DISCONNECTED
            return
        }
        val session = cookies.snapshot()
        val account = session["DedeUserID"]?.toLongOrNull() ?: 0L
        val csrf = session["bili_jct"].orEmpty()
        val ticket = session["SESSDATA"].orEmpty()
        if (account <= 0 || !validCookie(csrf) || !validCookie(ticket)) {
            status = SIGN_IN
            return
        }
        if (uid <= 0 || uid == account) {
            status = "Invalid viewer or own account"
            return
        }
        val token = generation
        status = "Applying moderation…"
        busy = true
        worker.execute {
            var result = FAILED
            try {
                result = if (token != generation || !connected(room, cookies) || session != cookies.snapshot()) DISCONNECTED
                else post(room, uid, mute, "DedeUserID=$account; SESSDATA=$ticket; bili_jct=$csrf", csrf)
            } catch (_: Exception) {
                // Never copy exceptions or remote error messages into the HUD or logs.
            } finally {
                synchronized(this) {
                    if (token == generation) status = if (connected(room, cookies)) result else DISCONNECTED
                    busy = false
                }
            }
        }
    }

    private fun validCookie(value: String) = value.length in 1..8192 && value.all { it in '!'..'~' && it != ';' }

    private fun post(room: Long, uid: Long, mute: Boolean, header: String, csrf: String): String {
        val action = if (mute) "AddSilentUser" else "DelSilentUser"
        val encoded = UrlCodec.encode(csrf)
        val data = ("room_id=$room&tuid=$uid&visit_id=&csrf=$encoded&csrf_token=$encoded" +
            if (mute) "&mobile_app=web&type=1&hour=1" else "").toByteArray(Charsets.UTF_8)
        val connection = URI(ENDPOINT + action).toURL().openConnection() as HttpsURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 6000
            connection.readTimeout = 8000
            connection.setFixedLengthStreamingMode(data.size)
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            connection.setRequestProperty("User-Agent", SimpleHttpClient.USER_AGENT)
            connection.setRequestProperty("Origin", "https://live.bilibili.com")
            connection.setRequestProperty("Referer", "https://live.bilibili.com/$room")
            connection.setRequestProperty("Cookie", header)
            connection.outputStream.use { it.write(data) }
            when (connection.responseCode) {
                401 -> return SIGN_IN
                403 -> return DENIED
                !in 200..299 -> return FAILED
            }
            val response = ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val chunk = ByteArray(4096)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    if (response.size() + n > 65536) return FAILED
                    response.write(chunk, 0, n)
                }
            }
            return when (Json.parse(response.toString("UTF-8")).get("code").asString("").toIntOrNull()) {
                0 -> if (mute) "Muted for 1 hour" else "Mute removed"
                -101, -111 -> SIGN_IN
                null -> FAILED
                else -> DENIED
            }
        } finally {
            connection.disconnect()
        }
    }
}
