package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.fanqie.ChapterCache.Audio
import com.Lilith.FMusic.dango.fanqie.ChapterCache.read as cached
import com.Lilith.FMusic.dango.fanqie.Fanqie.notice
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.chapterText
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.digits
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.match
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.cache
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.resource
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.root
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.aiKey
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.edition
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.humanKey
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.installed
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.local
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.mac
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.macKey
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.powershell
import com.Lilith.FMusic.dango.fanqie.FanqieVoices.requested
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.TimeUnit

internal object FanqieAudio {
    @Volatile private var transfer: Pair<String, BookMessage>? = null

    fun progress(track: NeteaseTrack): String =
        transfer?.takeIf { it.first == track.key }?.second?.text ?: I18n.text("Loading…")

    private fun official(
        track: NeteaseTrack,
        book: String,
        id: String,
        v: String,
        active: () -> Boolean,
        background: Boolean,
    ): Audio? {
        require(digits.matches(book))
        val file = cache.resolve("$id-$v.mp4")
        var downloaded = false
        val result =
            ChapterCache.withFile(file) {
                cached(file, active)?.let {
                    return@withFile it
                }
                cached(cache.resolve("$id-$v.mp3"), active)?.let {
                    return@withFile it
                }
                if (!active()) return@withFile null
                cache.mkdirs()
                if (!background) notice = BookMessage("Loading Fanqie audio…")
                try {
                    ChapterAudio.fetch(
                        book,
                        id,
                        v.removePrefix("Fanqie"),
                        file.toPath(),
                        { active() },
                    ) {
                        if (!background) transfer = track.key to it
                    }
                    if (!active()) return@withFile null
                    checkNotNull(cached(file, active, fromCache = false)).also { downloaded = true }
                } finally {
                    if (!background) {
                        transfer = null
                        notice = null
                    }
                }
            }
        // Do not acquire maintenanceLock while holding the per-file lock. Cache cleanup
        // takes those locks in the opposite order when deleting chapter files.
        if (downloaded) FanqieCache.refreshCache()
        return result
    }

    private fun synthesize(pb: ProcessBuilder, active: () -> Boolean): Boolean {
        if (!active()) return false
        val p = pb.start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(90)
            while (!p.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (!active()) return false
                check(System.nanoTime() < deadline)
            }
            check(p.exitValue() == 0)
            return active()
        } finally {
            if (p.isAlive) p.destroyForcibly()
        }
    }

    private fun macSpeech(id: String, voice: String, target: File, active: () -> Boolean): Boolean {
        val name = installed.first { it.key == voice }.label
        val text = chapterText(id)
        check(text.isNotBlank()) { "No public text available for narration." }
        val input = Files.createTempFile(cache.toPath(), "speech-", ".txt").toFile()
        val output = File(input.path + ".wav")
        try {
            input.writeText(text)
            val pb =
                ProcessBuilder(
                        "/usr/bin/say",
                        "-v",
                        name,
                        "-f",
                        input.absolutePath,
                        "-o",
                        output.absolutePath,
                        "--file-format=WAVE",
                        "--data-format=LEI16@22050",
                    )
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
            if (!synthesize(pb, active)) return false
            check(cached(output, active) != null)
            Files.move(output.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            return true
        } finally {
            input.delete()
            output.delete()
        }
    }

    fun preload(t: NeteaseTrack, active: () -> Boolean) {
        if (aiKey.matches(requested(t)) || humanKey.matches(requested(t))) audio(t, active, true)
    }

    fun audio(t: NeteaseTrack, active: () -> Boolean, background: Boolean = false): Audio? {
        val id = (-t.id).toString()
        require(digits.matches(id))
        var v = requested(t)
        require(
            local.any { it.key == v } ||
                macKey.matches(v) ||
                aiKey.matches(v) ||
                humanKey.matches(v)
        )
        if (!active()) return null
        val remote = aiKey.matches(v) || humanKey.matches(v)
        if (edition(t) != t.albumId) {
            return official(t, edition(t), id, "Fanqie0", active, background)
        }
        if (remote) {
            try {
                if (humanKey.matches(v)) {
                    val real = v.drop(4)
                    val mapped =
                        match(real, t.name) ?: error("No matching chapter in the narrated edition.")
                    return official(t, real, mapped.id, "Fanqie0", active, background)
                }
                return official(t, t.albumId, id, v, active, background)
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (background || !active()) return null
                v = "Huihui"
            }
        }
        fun base(key: String) = id + if (key == "Huihui") "" else "-$key"
        fun existing(key: String): Audio? {
            val wave = cache.resolve(base(key) + ".wav")
            ChapterCache.withFile(wave) { cached(wave, active) }
                ?.let {
                    return it
                }
            val mp3 = cache.resolve(base(key) + ".mp3")
            return ChapterCache.withFile(mp3) { cached(mp3, active) }
        }
        var audio = existing(v)
        if (audio == null && active()) {
            val supported = installed
            if (supported.none { it.key == v }) {
                if (supported.isEmpty()) {
                    if (!remote) {
                        return official(t, t.albumId, id, "Fanqie74", active, background)
                            ?.copy(fallbackVoice = "Fanqie74")
                    }
                    throw SourceAccessException(
                        "Online audio unavailable. Change voice or try again later."
                    )
                }
                v = supported.first().key
                audio = existing(v)
            }
        }
        if (!active()) return null
        val target = cache.resolve(base(v) + ".wav")
        if (audio == null) {
            var generated = false
            audio =
                ChapterCache.withFile(target) {
                    cached(target, active)?.let {
                        return@withFile it
                    }
                    if (!active()) return@withFile null
                    cache.mkdirs()
                    if (!background) {
                        notice = BookMessage("Generating narration…")
                        transfer = t.key to BookMessage("Generating narration…")
                    }
                    try {
                        if (mac) {
                            if (!macSpeech(id, v, target, active)) return@withFile null
                        } else {
                            val script =
                                "\$Item='$id';\$Voice='$v';\$FontMap=@'\n" +
                                    resource("fanqie_font.dart") +
                                    "\n'@\n" +
                                    resource("voice.ps1")
                            val encoded =
                                java.util.Base64.getEncoder()
                                    .encodeToString(script.toByteArray(Charsets.UTF_16LE))
                            val pb =
                                ProcessBuilder(
                                        checkNotNull(powershell).path,
                                        "-NoProfile",
                                        "-NonInteractive",
                                        "-EncodedCommand",
                                        encoded,
                                    )
                                    .directory(root)
                                    .inheritIO()
                            pb.environment().putAll(mapOf("TEMP" to root.path, "TMP" to root.path))
                            if (!synthesize(pb, active)) return@withFile null
                        }
                        generated = true
                        cached(target, active, fromCache = false)
                    } finally {
                        if (!background) {
                            transfer = null
                            notice = null
                        }
                    }
                }
            // Match official() by scanning only after releasing the chapter file lock.
            if (generated) FanqieCache.refreshCache()
        }
        if (!active()) return null
        val result = checkNotNull(audio) { "Unrecognized chapter audio." }
        return if (requested(t) == v) result else result.copy(fallbackVoice = v)
    }
}
