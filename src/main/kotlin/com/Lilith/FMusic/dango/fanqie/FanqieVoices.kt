package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.fanqie.Fanqie.notice
import com.Lilith.FMusic.dango.fanqie.Fanqie.owns
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.catalog
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.digits
import com.Lilith.FMusic.dango.fanqie.FanqieCatalog.str
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.cache
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.root
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.settings
import com.Lilith.FMusic.dango.fanqie.FanqieStorage.update
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.*
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

internal object FanqieVoices {
    data class Tone(
        val key: String,
        val name: String,
        val tagSource: String,
        val detail: String = "",
        val builtIn: Boolean = false,
    ) {
        val label
            get() = if (builtIn) I18n.text(name) else name

        val tag
            get() =
                when {
                    "%s" in tagSource -> I18n.format(tagSource, detail)
                    detail.isEmpty() -> I18n.text(tagSource)
                    else -> I18n.text(tagSource) + " " + detail
                }
    }

    val local =
        listOf(
            Tone("Huihui", "Huihui", "Offline voice", builtIn = true),
            Tone("Yaoyao", "Yaoyao", "Offline voice", builtIn = true),
            Tone("Kangkang", "Kangkang", "Offline voice", builtIn = true),
        )
    private val defaults =
        listOf(
            Tone("Fanqie74", "Mature male (enhanced)", "AI voice", builtIn = true),
            Tone("Fanqie6", "Gentle female", "AI voice", builtIn = true),
        )
    private val windows = System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)
    val mac = System.getProperty("os.name", "").startsWith("Mac", ignoreCase = true)
    val macKey = Regex("Mac[0-9a-f]{32}")

    private fun macVoices(lines: List<String>): List<Tone> {
        val pattern =
            Regex("""^(.+?)\s+zh[_-](CN|TW|HK|SG|MO)\s*(?:#.*)?$""", RegexOption.IGNORE_CASE)
        return lines
            .mapNotNull { line ->
                val match = pattern.matchEntire(line.trim()) ?: return@mapNotNull null
                val name = match.groupValues[1]
                val key =
                    java.util.UUID.nameUUIDFromBytes(name.toByteArray()).toString().replace("-", "")
                Tone("Mac$key", name, "Local voice · %s", match.groupValues[2])
            }
            .distinctBy { it.key }
            .sortedByDescending { it.detail == "CN" }
    }

    val powershell by lazy {
        if (!windows) return@lazy null
        System.getenv("SystemRoot")
            ?.let { File(it, "System32/WindowsPowerShell/v1.0/powershell.exe") }
            ?.takeIf { it.isFile }
    }
    val installed by lazy {
        runCatching {
                if (mac) {
                    val list = Files.createTempFile(cache.toPath(), "voices-", ".txt").toFile()
                    try {
                        val p =
                            ProcessBuilder("/usr/bin/say", "-v", "?").redirectOutput(list).start()
                        try {
                            check(p.waitFor(8, TimeUnit.SECONDS) && p.exitValue() == 0)
                            return@runCatching macVoices(list.readLines())
                        } finally {
                            if (p.isAlive) p.destroyForcibly()
                        }
                    } finally {
                        list.delete()
                    }
                }
                val exe = powershell ?: return@runCatching emptyList<Tone>()
                val command =
                    "[Windows.Media.SpeechSynthesis.SpeechSynthesizer,Windows.Media.SpeechSynthesis,ContentType=WindowsRuntime]::AllVoices | ForEach-Object { \$_.DisplayName }"
                val builder =
                    ProcessBuilder(exe.path, "-NoProfile", "-NonInteractive", "-Command", command)
                        .directory(root)
                builder.environment().putAll(mapOf("TEMP" to root.path, "TMP" to root.path))
                val p = builder.start()
                try {
                    check(p.waitFor(8, TimeUnit.SECONDS) && p.exitValue() == 0)
                    val names = p.inputStream.bufferedReader().use { it.readLines() }
                    local.filter { "Microsoft " + it.key in names }
                } finally {
                    if (p.isAlive) p.destroyForcibly()
                }
            }
            .getOrDefault(emptyList())
    }
    private val choice
        get() = root.resolve("voice.txt")

    val aiKey = Regex("Fanqie[1-9][0-9]{0,5}")
    val humanKey = Regex("Real[0-9]{15,19}")
    val savedVoice by lazy {
        runCatching { choice.readText().trim() }
            .getOrNull()
            ?.takeIf { key ->
                (windows && local.any { it.key == key }) || aiKey.matches(key)
            } ?: if (windows) "Huihui" else defaults.first().key
    }

    private val menus = java.util.concurrent.ConcurrentHashMap<String, List<Tone>>()

    private fun loadMenu(book: String): List<Tone> {
        require(digits.matches(book))
        val home = "https://fanqienovel.com/"
        val data =
            SourceHttp.json(home + "reading/bookapi/audio/toneinfo/?book_id=$book&aid=1967", home)
                .getAsJsonObject("data")
        val ai =
            data.getAsJsonArray("tts_tones")?.toList().orEmpty().mapNotNull {
                val row = it.asJsonObject
                val key = "Fanqie" + row.str("id")
                if (!aiKey.matches(key) || row.str("title").isBlank()) null
                else Tone(key, row.str("title"), "AI voice", row.str("description"))
            }
        val real =
            data.getAsJsonArray("audio_tones")?.toList().orEmpty().mapNotNull {
                val row = it.asJsonObject
                val id = row.str("abook_id")
                if (!digits.matches(id)) null
                else Tone("Real" + id, row.str("title").removePrefix("主播："), "Narrator")
            }
        return (real + ai).distinctBy { it.key }
    }

    fun available(book: String): List<Tone> {
        val menu = menus.computeIfAbsent(book) { loadMenu(it) }
        return (menu.ifEmpty { defaults } + installed).map { tone ->
            if (!humanKey.matches(tone.key)) tone
            else {
                val id = tone.key.drop(4)
                val count = runCatching { catalog(id).size }.getOrNull()
                if (count != null)
                    tone.copy(tagSource = "Human · %s ep.", detail = count.toString())
                else tone.copy(tagSource = "Human · …%s", detail = id.takeLast(4))
            }
        }
    }

    fun edition(t: NeteaseTrack) =
        t.mediaId.removePrefix("edition:").takeIf {
            t.mediaId.startsWith("edition:") && requested(t) == "Real" + it && digits.matches(it)
        } ?: t.albumId

    fun editionFor(book: String) = keyFor(book).takeIf { humanKey.matches(it) }?.drop(4) ?: book

    private var pending: java.util.concurrent.CompletableFuture<List<Tone>>? = null
    private var target = ""
    private var options = defaults
    private var menuStatus = ""

    fun optionsFor(t: NeteaseTrack?): List<Tone> {
        val id = t?.albumId.orEmpty()
        val token = id
        if (target != token) {
            target = token
            options = defaults
            menuStatus =
                if (digits.matches(id)) "Finding voices for this book…"
                else "Play a chapter to see online voices"
            pending =
                if (digits.matches(id))
                    java.util.concurrent.CompletableFuture.supplyAsync {
                        installed
                        available(id)
                    }
                else null
        }
        pending
            ?.takeIf { it.isDone }
            ?.let {
                pending = null
                options =
                    try {
                        it.join().also {
                            menuStatus =
                                when {
                                    installed.isNotEmpty() -> ""
                                    mac ->
                                        "Download a Chinese voice in macOS to use offline narration."
                                    windows -> "No compatible offline voice found."
                                    else -> "Using online narration on this system."
                                }
                        }
                    } catch (e: Exception) {
                        menuStatus = "Could not load voices. Showing defaults."
                        defaults + installed
                    }
            }
        return options
    }

    fun keyFor(book: String) =
        settings.getProperty("voice.$book")?.takeIf { key ->
            (mac && macKey.matches(key)) ||
                (windows && local.any { it.key == key }) ||
                aiKey.matches(key) ||
                humanKey.matches(key)
        } ?: savedVoice

    fun label(key: String, book: String) =
        (menus[book] ?: options).firstOrNull { it.key == key }?.label
            ?: local.firstOrNull { it.key == key }?.label
            ?: settings.getProperty("label.$book.$key")
            ?: defaults.firstOrNull { it.key == key }?.label
            ?: if (key.startsWith("Real")) I18n.text("Narrator") else key

    fun requested(t: NeteaseTrack) = t.nativeId.substringAfter('-', "Huihui")

    @Volatile private var fallback: Pair<NeteaseTrack, String>? = null

    fun selected(t: NeteaseTrack?) =
        if (t == null) savedVoice else fallback?.takeIf { it.first === t }?.second ?: requested(t)

    fun applyVoice(t: NeteaseTrack, override: String?) {
        fallback = override?.let { t to it }
    }

    fun byline(t: NeteaseTrack): String {
        val artist = t.artists.joinToString(" / ")
        if (!owns(t)) return artist
        val key = selected(t)
        return artist.substringBeforeLast(" · ") + " · " + label(key, t.albumId)
    }

    fun speaker(t: NeteaseTrack?) = label(selected(t), t?.albumId.orEmpty())

    fun voiceHint(t: NeteaseTrack?) =
        if (t != null && selected(t) != requested(t))
            I18n.format(
                "Using %s for this chapter only. Your preferred voice is unchanged.",
                speaker(t),
            )
        else
            I18n.text(
                menuStatus.ifEmpty { "Changing voice keeps your relative position in the chapter." }
            )

    fun rememberVoice(id: String, tone: Tone) = update {
        require(
            digits.matches(id) &&
                (local.any { it.key == tone.key } ||
                    (mac && macKey.matches(tone.key)) ||
                    aiKey.matches(tone.key) ||
                    humanKey.matches(tone.key))
        )
        setProperty("voice.$id", tone.key)
        setProperty("label.$id.${tone.key}", tone.name)
    }

    fun selectVoice(tone: Tone) {
        try {
            val track = MusicPlayer.current ?: return
            val id = track.albumId
            if (!owns(track) || !digits.matches(id)) return
            if (MusicPlayer.state == MusicPlayer.State.LOADING) {
                notice = BookMessage("Select a voice again after loading.")
                return
            }
            rememberVoice(id, tone)
            notice = null
            MusicPlayer.switchNarrator()
        } catch (e: java.io.IOException) {
            notice = BookMessage("Could not save voice settings.")
        }
    }

    fun voiced(t: NeteaseTrack): NeteaseTrack {
        if (!owns(t)) return t
        val key = keyFor(t.albumId)
        val speaker = label(key, t.albumId)
        val suffix = if (key == "Huihui") "" else "-$key"
        val artist = t.artists.firstOrNull().orEmpty().substringBeforeLast(" · ")
        return NeteaseTrack(
            t.id,
            t.name,
            listOf("$artist · $speaker"),
            0L,
            t.coverUrl,
            source = MusicSource.FANQIE,
            nativeId = "fanqie:" + (-t.id) + suffix,
            albumId = t.albumId,
        )
    }

    fun knownEditions(book: String) =
        menus[book].orEmpty().filter { humanKey.matches(it.key) }.map { it.key.drop(4) }

    fun trackChanged(track: NeteaseTrack?) {
        if (fallback?.first !== track) fallback = null
    }
}
