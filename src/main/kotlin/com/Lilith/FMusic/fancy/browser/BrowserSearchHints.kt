package com.Lilith.FMusic.fancy.browser

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Optional search terms only. The address bar owns updates and never waits for network I/O. */
internal class BrowserSearchHints {
    private class Request(val query: String) {
        @Volatile var terms = emptyList<String>()
        var task: ScheduledFuture<*>? = null
    }

    @Volatile private var current: Request? = null

    fun update(query: String?) {
        val text = query?.trim(' ')?.takeIf(::eligible)
        if (current?.query == text) return
        val previous = current
        val request = text?.let(::Request)
        current = request
        previous?.task?.cancel(false)
        if (request == null) return
        request.task = worker.schedule({
            if (current !== request) return@schedule
            try {
                request.terms = fetch(request)
            } catch (_: Exception) {
                // Offline, timeout or unexpected response. Keep local suggestions and never log input.
            }
        }, 250, TimeUnit.MILLISECONDS)
    }

    fun results(query: String): List<String> {
        val request = current ?: return emptyList()
        return if (request.query == query.trim(' ')) request.terms else emptyList()
    }

    private fun eligible(text: String): Boolean {
        // Reject schemes, hostnames with dots/ports, paths, email, credentials and token-like strings.
        if (text.length !in 1..64 || text.none(Char::isLetter)) return false
        if (text.any { it != ' ' && !it.isLetterOrDigit() }) return false
        return !privateInput.containsMatchIn(text)
    }

    private fun fetch(request: Request): List<String> {
        val query = URLEncoder.encode(request.query, "UTF-8")
        val endpoint = URI.create("https://cn.bing.com/osjson.aspx?language=zh-CN&query=$query")
        val conn = endpoint.toURL().openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.connectTimeout = 2000
            conn.readTimeout = 1500
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Accept-Encoding", "identity")
            conn.setRequestProperty("Accept-Language", "zh-CN")
            val deadline = System.nanoTime() + 3_500_000_000L
            if (current !== request || conn.responseCode != 200 || conn.contentLengthLong > MAX_BYTES) return emptyList()
            val bytes = ByteArray(MAX_BYTES + 1)
            var size = 0
            conn.inputStream.use { input ->
                while (true) {
                    if (current !== request || System.nanoTime() >= deadline) return emptyList()
                    val n = input.read(bytes, size, bytes.size - size)
                    if (n < 0) break
                    size += n
                    if (size > MAX_BYTES) return emptyList()
                }
            }
            val terms = linkedSetOf<String>()
            JsonReader(String(bytes, 0, size, Charsets.UTF_8).reader()).use { json ->
                json.beginArray()
                if (!json.nextString().equals(request.query, ignoreCase = true)) return emptyList()
                json.beginArray()
                while (terms.size < 8 && json.hasNext() && json.peek() == JsonToken.STRING) {
                    val term = json.nextString().trim()
                    if (term.length !in 1..96 || term.equals(request.query, ignoreCase = true)) continue
                    if (term.none { it.isISOControl() || it == '§' || it.category == CharCategory.FORMAT }) terms += term
                }
            }
            return terms.toList()
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val MAX_BYTES = 16 * 1024
        val privateInput = Regex(
            """(?i)localhost|intranet|internal|bearer|token|secret|password|passwd|api *key|验证码|密码|密钥|[0-9]{6}|[a-z0-9]{20}"""
        )
        val worker = ScheduledThreadPoolExecutor(2) { task ->
            Thread(task, "FancyBrowser-SearchHints").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
