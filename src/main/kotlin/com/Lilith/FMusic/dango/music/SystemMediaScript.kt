package com.Lilith.FMusic.dango.music

import java.security.MessageDigest

/** Pin the bundled executable script in compiled code, independent of resource overrides. */
internal object SystemMediaScript {
    // SHA-256 of UTF-8 script text with CRLF normalized to LF. Update only after reviewing script changes.
    private const val SHA256 = "5f5e4f6cdaf4eef61641a55133831df3ed1f4fdc5f0f6c165487364b5ddafd35"

    fun decodeVerified(bytes: ByteArray): String {
        // Git checks .ps1 files out as CRLF on Windows; both forms represent the same script.
        val text = bytes.toString(Charsets.UTF_8).replace("\r\n", "\n")
        val actual = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        check(actual == SHA256) { "Bundled system-media.ps1 failed SHA-256 verification; execution blocked" }
        // Execute this exact verified snapshot; never re-read the resource before execution.
        return text
    }
}
