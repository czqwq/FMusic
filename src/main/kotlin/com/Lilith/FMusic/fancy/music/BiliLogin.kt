package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.gfx.Texture
import com.Lilith.FMusic.server.bili.http.HttpResult
import com.Lilith.FMusic.server.bili.http.SimpleHttpClient
import com.Lilith.FMusic.server.bili.json.Json
import com.Lilith.FMusic.server.bili.json.JsonValue
import java.awt.image.BufferedImage
import java.net.URI
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Executors
import java.util.concurrent.Future

/** QR authorization for the local live-room client. Manual cookie imports remain independent. */
internal object BiliLogin {
    enum class State { IDLE, LOADING, WAITING, SCANNED, SUCCESS, EXPIRED, ERROR }

    private const val endpoint = "https://passport.bilibili.com/x/passport-login/web/qrcode/"
    private val http = SimpleHttpClient(6000, 8000, 64 * 1024)
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "FancyMusic-Bilibili-Login").apply { isDaemon = true }
    }
    private val path get() = FancyMusic.instance.credentials.path("bilibili/qr.json")
    private var task: Future<*>? = null
    @Volatile private var generation = 0L
    @Volatile private var image: BufferedImage? = null
    @Volatile var state = State.IDLE
        private set
    private var hasSession: Boolean? = null
    val saved: Boolean
        @Synchronized get() = hasSession ?: runCatching { Files.isRegularFile(path) }.getOrDefault(false)
            .also { hasSession = it }

    private var uploaded: BufferedImage? = null
    private var qr: Texture? = null

    /** Called only by the render thread, including when leaving the account tab. */
    fun texture(): Texture? {
        val next = image
        if (uploaded !== next) {
            qr?.let { FancyClient.gfx.textures.delete(it) }
            qr = next?.let { FancyClient.gfx.textures.upload("fancy_bili_qr", it) }
            uploaded = next
        }
        return qr
    }

    @Synchronized fun cancel() {
        generation++
        task?.cancel(true)
        task = null
        image = null
        texture()
        state = State.IDLE
    }

    @Synchronized fun start() {
        cancel()
        val token = generation
        state = State.LOADING
        task = executor.submit {
            try {
                authorize(token)
            } catch (_: Exception) {
                // A transport exception may include the QR key or the login response.
                publish(token, State.ERROR)
            }
        }
    }

    /** Local sign-out only. The next connection will use the optional manual cookie file. */
    @Synchronized fun logout() {
        cancel()
        try {
            Files.deleteIfExists(path)
            hasSession = false
            BilibiliRequests.refreshLogin()
        } catch (_: Exception) {
            state = State.ERROR
        }
    }

    @Synchronized private fun publish(token: Long, next: State, bitmap: BufferedImage? = null) {
        if (generation != token) return
        image = bitmap
        state = next
    }

    private fun authorize(token: Long) {
        val generated = data(http.get(endpoint + "generate", ""))
        val url = generated.get("url").asString("")
        val key = generated.get("qrcode_key").asString("")
        require(key.length in 1..256 && validUrl(url))
        val bitmap = NeteaseLogin.makeQr(url, 320)
        val poll = endpoint + "poll?qrcode_key=" + URLEncoder.encode(key, "UTF-8")
        val started = System.nanoTime()
        publish(token, State.WAITING, bitmap)
        while (generation == token && System.nanoTime() - started < 180_000_000_000L) {
            Thread.sleep(2000)
            if (generation != token) return
            val result = http.get(poll, "")
            when (val next = pollState(data(result).get("code").asInt(-1))) {
                State.WAITING, State.SCANNED -> publish(token, next, bitmap)
                State.SUCCESS -> {
                    val cookies = loginCookies(result)
                    synchronized(this) {
                        if (generation != token) return
                        save(path, cookies)
                        hasSession = true
                        publish(token, State.SUCCESS)
                        BilibiliRequests.refreshLogin()
                    }
                    return
                }
                else -> return publish(token, next)
            }
        }
        publish(token, State.EXPIRED)
    }

    internal fun validUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return uri.scheme == "https" && uri.host in setOf("account.bilibili.com", "passport.bilibili.com") &&
            uri.userInfo == null && (uri.port == -1 || uri.port == 443)
    }

    private fun data(response: HttpResult): JsonValue {
        check(response.successful())
        val root = Json.parse(response.body)
        check(root.get("code").asInt(-1) == 0)
        return root.get("data")
    }

    internal fun pollState(code: Int): State = when (code) {
        86101 -> State.WAITING
        86090 -> State.SCANNED
        86038 -> State.EXPIRED
        0 -> State.SUCCESS
        else -> State.ERROR
    }

    internal fun loginCookies(result: HttpResult): Map<String, String> {
        val allowed = setOf("SESSDATA", "DedeUserID", "DedeUserID__ckMd5", "bili_jct", "sid")
        val cookies = mutableMapOf<String, String>()
        for ((key, values) in result.headers) {
            if (!"Set-Cookie".equals(key, ignoreCase = true)) continue
            for (header in values) {
                val pair = header.substringBefore(';')
                val name = pair.substringBefore('=').trim()
                val value = pair.substringAfter('=', "").trim()
                if (name in allowed && value.isNotEmpty() && value.all { it in '!'..'~' }) cookies[name] = value
            }
        }
        check("SESSDATA" in cookies && (cookies["DedeUserID"]?.toLongOrNull() ?: 0) > 0)
        return cookies
    }

    internal fun save(file: Path, cookies: Map<String, String>) {
        Files.createDirectories(file.parent)
        val tmp = Files.createTempFile(file.parent, ".qr-", ".tmp")
        try {
            Files.write(tmp, Json.stringifyObject(cookies).toByteArray(Charsets.UTF_8))
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }
}
