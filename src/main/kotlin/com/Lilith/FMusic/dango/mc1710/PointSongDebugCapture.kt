package com.Lilith.FMusic.dango.mc1710

import com.Lilith.FMusic.client.core.FMusicCore
import com.Lilith.FMusic.client.core.player.decoder.flac.FlacDecoder
import com.Lilith.FMusic.client.core.player.decoder.ForwardPcmDecoder
import com.Lilith.FMusic.client.core.player.decoder.m4a.M4ADecoder
import com.Lilith.FMusic.client.core.player.decoder.mp3.Mp3Decoder
import com.Lilith.FMusic.client.core.player.decoder.ogg.OggDecoder
import com.Lilith.FMusic.client.pointsong.PointSongAudio
import com.Lilith.FMusic.client.pointsong.PointSongScreen
import com.Lilith.FMusic.client.pointsong.PointSongSettings
import com.Lilith.FMusic.client.pointsong.PointSongState
import com.Lilith.FMusic.dango.FancyMusic
import com.Lilith.FMusic.dango.debug.FancyCaptureSample
import com.Lilith.FMusic.dango.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.dango.music.AudioDecoder
import com.Lilith.FMusic.dango.music.AudioOutputMode
import com.Lilith.FMusic.dango.music.CatalogSearchResult
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.MusicSource
import com.Lilith.FMusic.dango.music.MusicSources
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.Lilith.FMusic.dango.music.PlayerAppearance
import com.Lilith.FMusic.dango.music.SoundStretcher
import com.Lilith.FMusic.dango.musicui.Page
import com.Lilith.FMusic.network.PointSongQuality
import com.Lilith.FMusic.server.core.FMusic
import com.Lilith.FMusic.server.core.IMusicApi
import com.Lilith.FMusic.server.core.music.LyricSave
import com.Lilith.FMusic.server.core.music.PlayMusic
import com.Lilith.FMusic.server.core.objs.config.ConfigObj
import com.Lilith.FMusic.server.core.objs.music.LyricItemObj
import com.Lilith.FMusic.server.core.objs.music.SearchPageObj
import com.Lilith.FMusic.server.core.objs.music.SongInfoObj
import com.sun.net.httpserver.HttpServer
import cpw.mods.fml.common.eventhandler.SubscribeEvent
import cpw.mods.fml.common.gameevent.TickEvent
import net.minecraft.client.Minecraft
import net.minecraft.client.audio.ISound
import net.minecraft.client.audio.MovingSound
import net.minecraft.client.audio.SoundCategory
import net.minecraft.client.audio.SoundHandler
import net.minecraft.client.audio.SoundManager
import net.minecraft.client.audio.SoundPoolEntry
import net.minecraft.client.settings.KeyBinding
import net.minecraft.util.ResourceLocation
import net.minecraft.util.ScreenShotHelper
import net.minecraft.world.WorldSettings
import net.minecraft.world.WorldType
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.BooleanSupplier
import javax.imageio.ImageIO

/** Runs only with FMUSIC_DEBUG_SCENARIO=point-song and a local fixture directory. */
internal class PointSongDebugCapture(private val destination: Path) {
    private val report = mutableListOf("check\tstatus\tdetail")
    private var stage = 0
    private var deadline = 0L
    private var pendingShot: String? = null
    private var finished = false
    private lateinit var screen: PointSongScreen
    private lateinit var playerScreen: LegacyMusicScreen
    private lateinit var fixtures: Path
    private lateinit var codecChecks: CompletableFuture<List<String>>
    private var http: HttpServer? = null
    private val variantDownloads = AtomicInteger()
    private var variantDurationMs = 0L
    private var qualitySwitchPosition = 0L
    private val names = listOf("Evening signal", "Paper constellations", "First train north")
    private val tracks = (1..22).map { index ->
        NeteaseTrack(index.toLong(), names.getOrElse(index - 1) { "Harbour sessions, track $index" },
            listOf(listOf("Lumen Field", "Mellow Current", "Nocturne Express")[(index - 1) % 3]), 45_000L, "")
    }
    private val module get() = FancyMusic.instance.moduleManager.get(NeteaseMusicModule::class.java)
    private var originalVolume = 0f
    private var originalSource = MusicSource.NETEASE
    private var originalAppearance: PlayerAppearance? = null
    private var originalPauseOnLostFocus: Boolean? = null

    @SubscribeEvent
    fun tick(event: TickEvent.ClientTickEvent) {
        if (finished || pendingShot != null || event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getMinecraft()
        try {
            if (deadline == 0L) deadline = System.nanoTime() + 170_000_000_000L
            check(System.nanoTime() < deadline) {
                "Stage $stage timed out. screen=${mc.currentScreen?.javaClass?.simpleName} current=${PointSongState.snapshot.current?.id} queue=${PointSongState.snapshot.queue.map { it.id }} output=${PointSongAudio.activeOutput} status=${PointSongState.status}"
            }
            when (stage) {
                0 -> {
                    if (!LegacyPlatform.inMainMenu) return
                    originalPauseOnLostFocus = mc.gameSettings.pauseOnLostFocus
                    mc.gameSettings.pauseOnLostFocus = false
                    fixtures = Paths.get(requireNotNull(System.getenv("FMUSIC_POINT_SONG_FIXTURES")))
                    codecChecks = CompletableFuture.supplyAsync(::checkDecoders)
                    check(ConfigObj.make().vote != null) { "New server configs must include vote settings" }
                    startFixtureServer()
                    originalVolume = MusicPlayer.volume
                    originalSource = MusicSources.selected
                    originalAppearance = module.appearance
                    val initialMode = if (AudioOutputMode.WASAPI in PointSongAudio.modes()) AudioOutputMode.WASAPI else AudioOutputMode.JAVA_SOUND
                    PointSongSettings.update(save = false) {
                        it.copy(liquidGlass = true, quality = PointSongQuality.SERVER, outputMode = initialMode, outputDevice = "", fullMachineVolume = false)
                    }
                    val settings = WorldSettings(921L, WorldSettings.GameType.CREATIVE, false, false, WorldType.FLAT)
                    mc.launchIntegratedServer("debug-${destination.fileName}", "FMusic point-song capture", settings)
                }
                1 -> {
                    if (mc.thePlayer == null || mc.currentScreen != null || !PointSongState.panel) return
                    FMusic.side.runTask { FMusic.MUSIC_APIS["netapi"] = fixtureApi() }
                    val key = mc.gameSettings.keyBindings.single { it.keyDescription == "key.fmusic.open_pointsong" }
                    check(key.keyCategory == "key.categories.fmusic")
                    KeyBinding.onTick(key.keyCode)
                }
                2 -> {
                    if (mc.currentScreen !is PointSongScreen) return
                    screen = mc.currentScreen as PointSongScreen
                    pass("OPEN_KEY", "FMusic category opens the independent screen")
                    screen.captureSearch("Harbour sessions", CatalogSearchResult(tracks))
                    pendingShot = "search"
                }
                3 -> {
                    for (row in names.indices) screen.captureClick("Request", row)
                }
                4 -> {
                    val state = PointSongState.snapshot
                    if (state.current?.id != "1" || state.queue.map { it.id } != listOf("2", "3") || !FMusicCore.isPlay()) return
                    if (PointSongAudio.activeOutput.isBlank()) return
                    pass("LIVE_REQUESTS", "clicked three results, one started and two queued; ${PointSongAudio.activeOutput}")
                    screen.captureClick("Request queue")
                    pendingShot = "queue"
                }
                5 -> screen.captureClick("Push vote")
                6 -> {
                    if (PointSongState.snapshot.queue.firstOrNull()?.id != "3") return
                    pass("PUSH_VOTE", "the selected third song moved before the second song")
                    screen.captureClick("Switch search API")
                    pendingShot = "sources"
                }
                7 -> {
                    screen.captureClick("QQ Music")
                    check(PointSongSettings.values.searchSource == MusicSource.QQ && MusicSources.selected == originalSource)
                    pass("SEARCH_SOURCE_ISOLATION", "FMusic selected QQ Music")
                    screen.captureClick("Lyrics")
                    check(PointSongState.snapshot.lyrics.size == 128)
                    pendingShot = "lyrics"
                }
                8 -> {
                    screen.captureClick("Settings")
                    pendingShot = "settings-glass"
                }
                9 -> {
                    screen.captureClick("Volume")
                    check(PointSongSettings.values.volume in 47..52 && MusicPlayer.volume == originalVolume)
                    checkMachineMix(mc, 0.25f)
                    screen.captureClick("On")
                    checkMachineMix(mc, 1f)
                    check(PointSongSettings.values.fullMachineVolume && PointSongSettings.values.volume in 47..52)
                    screen.captureClick("Grey")
                    check(!PointSongSettings.values.liquidGlass && module.appearance == originalAppearance)
                    pass("PREFERENCES_ISOLATION", "point-song volume and background changed independently")
                    pendingShot = "settings-grey"
                }
                10 -> {
                    val position = PointSongState.snapshot.position
                    if (position < 6_000L) return
                    screen.captureClick("Off")
                    checkMachineMix(mc, 0.25f)
                    pass("MACHINE_MIX", "GT5 blast furnace loop at 25%, 100%, 25% without changing song volume")
                    check(position + 4_000L < variantDurationMs) { "FLAC fixture is too short for the quality switch" }
                    qualitySwitchPosition = position
                    screen.captureClick("Lossless")
                }
                11 -> {
                    if (FMusicCore.pointSongQuality() != PointSongQuality.LOSSLESS || variantDownloads.get() == 0 || !FMusicCore.isPlay()) return
                    val state = PointSongState.snapshot
                    check(state.current?.id == "1" && state.position >= qualitySwitchPosition)
                    pass("QUALITY_SWITCH", "opened FLAC for the same song at server position ${state.position} ms on ${PointSongAudio.activeOutput}")
                    check(PointSongAudio.activeOutput != "Game OpenAL") { "No desktop output available for the route switch" }
                    screen.captureClick("Game OpenAL")
                }
                12 -> {
                    if (PointSongAudio.activeOutput != "Game OpenAL" || !FMusicCore.isPlay()) return
                    checkMachineMix(mc, 0.25f)
                    pass("OUTPUT_SWITCH", "switched an active FMusic song to Game OpenAL")
                }
                13 -> {
                    val state = PointSongState.snapshot
                    val serverPosition = PlayMusic.musicNowTime
                    check(state.current?.id == "1" && FMusicCore.pointSongQuality() == PointSongQuality.LOSSLESS)
                    if (FMusicCore.isPlay()) {
                        check(serverPosition <= variantDurationMs + 2_000L) { "FLAC is still playing at $serverPosition ms" }
                        return
                    }
                    checkMachineMix(mc, 1f)
                    pass("MACHINE_RESTORE", "Game OpenAL loop gain restored after playback")
                    check(serverPosition in variantDurationMs - 2_000L..variantDurationMs + 2_000L) {
                        "FLAC ended at server position $serverPosition ms (panel ${state.position} ms); expected about $variantDurationMs ms"
                    }
                    pass("LOSSLESS_SYNC", "FLAC ended at server position $serverPosition ms (panel ${state.position} ms) for a $variantDurationMs ms file")
                    playerScreen = LegacyMusicScreen().also { it.capture(FancyCaptureSample()) }
                    mc.displayGuiScreen(playerScreen)
                    module.appearance = PlayerAppearance.GLASS
                    playerScreen.capturePage(Page.SETTINGS)
                    pendingShot = "fancy-glass"
                }
                14 -> {
                    module.appearance = PlayerAppearance.GRAYSCALE
                    check(!PointSongSettings.values.liquidGlass)
                    pendingShot = "fancy-grey"
                }
                15 -> {
                    if (!codecChecks.isDone) return
                    playerScreen.captureOpenPointSong()
                    check(mc.currentScreen is PointSongScreen)
                    (mc.currentScreen as PointSongScreen).captureSearch("", CatalogSearchResult(emptyList()))
                    pendingShot = "fancy-link"
                }
                16 -> {
                    (mc.currentScreen as PointSongScreen).captureClick("‹")
                    check(mc.currentScreen === playerScreen)
                    pass("FANCY_LINK", "Fancy Music opens the FMusic screen and the back button returns")
                    codecChecks.join().forEach { pass("DECODER", it) }
                    finish(mc)
                    return
                }
            }
            stage++
        } catch (e: Exception) {
            fail(mc, e)
        }
    }

    @SubscribeEvent
    fun render(event: TickEvent.RenderTickEvent) {
        if (event.phase != TickEvent.Phase.END || finished) return
        val name = pendingShot ?: return
        val mc = Minecraft.getMinecraft()
        try {
            val target = destination.resolve("screenshots").resolve("$name.png")
            Files.createDirectories(target.parent)
            ScreenShotHelper.saveScreenshot(destination.toFile(), "$name.png", mc.displayWidth, mc.displayHeight, mc.framebuffer)
            val image = ImageIO.read(target.toFile())
            check(image.width > 0 && image.height > 0)
            pass("SCREENSHOT", "screenshots/$name.png")
            pendingShot = null
        } catch (e: Exception) {
            fail(mc, e)
        }
    }

    // Exercise the transformed game method with a GT5 sound ID, without requiring GregTech in the dev client.
    private fun checkMachineMix(mc: Minecraft, expected: Float) {
        val manager = SoundHandler::class.java.declaredFields.single { it.type == SoundManager::class.java }
            .apply { isAccessible = true }.get(mc.soundHandler)
        val normalize = SoundManager::class.java.declaredMethods.single {
            it.returnType == Float::class.javaPrimitiveType &&
                it.parameterTypes.contentEquals(arrayOf(ISound::class.java, SoundPoolEntry::class.java, SoundCategory::class.java))
        }.apply { isAccessible = true }
        fun volume(name: String, loop: Boolean): Float {
            val id = ResourceLocation(name)
            val sound = object : MovingSound(id) {
                init { repeat = loop }
                override fun update() {}
            }
            return normalize.invoke(manager, sound, SoundPoolEntry(id, 1.0, 0.6, false), SoundCategory.BLOCKS) as Float
        }
        val base = volume("minecraft:tile.piston.in", true)
        check(base > 0f)
        check(volume("gregtech:machines.MTEElectricBlastFurnace", false) == base)
        check(volume("gregtech:machines.MTEElectricBlastFurnace", true) == base * expected)
    }

    private fun startFixtureServer() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http = server
        for (file in listOf("default.mp3", "lossless.flac")) {
            val data = Files.readAllBytes(fixtures.resolve(file))
            if (file == "lossless.flac") {
                FlacDecoder(data.inputStream()).use { decoder ->
                    check(decoder.set())
                    variantDurationMs = decoder.streamInfo.numSamples * 1000 / decoder.outputFrequency
                }
            }
            server.createContext("/$file") { request ->
                if (file == "lossless.flac") variantDownloads.incrementAndGet()
                // Simulate an original stream whose startup lags behind the server clock.
                if (file == "default.mp3" && request.requestURI.query == "id=1") Thread.sleep(2_500L)
                val offset = request.requestHeaders.getFirst("Range")?.substringAfter("bytes=")?.substringBefore("-")
                    ?.toIntOrNull()?.coerceIn(0, data.size - 1) ?: 0
                request.responseHeaders.set("Content-Range", "bytes $offset-${data.size - 1}/${data.size}")
                request.sendResponseHeaders(206, (data.size - offset).toLong())
                request.responseBody.use { it.write(data, offset, data.size - offset) }
            }
        }
        server.start()
    }

    private fun fixtureApi() = object : IMusicApi {
        override fun getId() = "netapi"
        override fun getMusic(id: String, player: String, isList: Boolean): SongInfoObj {
            val track = tracks[id.toInt() - 1]
            // Give the first stream room to drain before the server moves on to the next request.
            val duration = if (id == "1") variantDurationMs + 5_000L else track.durationMs
            return SongInfoObj(track.artists.first(), track.name, id, "", player, "Harbour sessions", isList,
                duration, null, false, null, getId())
        }
        override fun search(args: Array<out String>, isDefault: Boolean): SearchPageObj? = null
        override fun setList(id: String, sender: Any) = Unit
        override fun getLyric(id: String) = LyricSave().apply {
            setLyric((0 until 128).associate { index ->
                val label = listOf("Follow the lanterns down the harbour", "Quiet footsteps cross the water",
                    "Keep a light on until the morning", "The voices carry out to sea")[index % 4]
                val time = index * 330L
                time to LyricItemObj(label, listOf("沿着港口的灯光", "脚步声越过水面", "留一盏灯直到天亮", "歌声飘向海面")[index % 4], time)
            })
            setHaveLyric(true)
        }
        override fun getPlayUrl(id: String): String = "http://127.0.0.1:${http!!.address.port}/default.mp3?id=$id"
        override fun getPlayUrl(id: String, quality: PointSongQuality): String? =
            if (quality == PointSongQuality.LOSSLESS) "http://127.0.0.1:${http!!.address.port}/lossless.flac?id=$id" else null
        override fun isBusy() = false
        override fun getMusicId(input: String) = input
        override fun checkId(id: String) = id.toIntOrNull()?.let { it in 1..tracks.size } ?: false
    }

    private fun checkDecoders(): List<String> {
        val checked = mutableListOf<String>()
        for (file in listOf("fast.m4a", "tail.m4a", "fragmented.m4a", "mono.m4a")) {
            val bytes = Files.readAllBytes(fixtures.resolve(file))
            val channels = if (file == "mono.m4a") 1 else 2
            AudioDecoder.open(bytes).use { decoder ->
                var pcmSamples = 0L
                var nonzero = false
                while (true) {
                    val frame = decoder.read() ?: break
                    check(frame.rate == 48_000 && frame.channels == channels)
                    pcmSamples += frame.length / channels
                    if (!nonzero) nonzero = frame.samples.any { it.toInt() != 0 }
                }
                check(nonzero && pcmSamples in 98_000L..104_000L) { "$file produced $pcmSamples samples" }
            }
            val seek = AudioDecoder.start(bytes, 1_400L) { true }
            seek.decoder.use {
                check(seek.first != null && seek.skippedMs in 1370f..1440f) { "$file seek reached ${seek.skippedMs} ms" }
            }
            checked += "$file | PCM format, duration and seek"
        }
        val bytes = Files.readAllBytes(fixtures.resolve("fast.m4a"))
        fun noSkip(input: ByteArray) = object : ByteArrayInputStream(input) { override fun skip(n: Long) = 0L }
        val valid = M4ADecoder(noSkip(bytes))
        try {
            check(valid.set())
            valid.set(1600)
            check(valid.decodeFrame() != null)
        } finally { valid.close() }
        val short = M4ADecoder(noSkip(bytes.copyOf(bytes.size / 3)))
        try {
            check(short.set())
            short.set(1600)
            check(runCatching { short.decodeFrame() }.exceptionOrNull() is EOFException)
        } finally { short.close() }
        checked += "short reads and skip returning zero | finite EOF"
        checked += checkFlac("lossless.flac")
        checked += checkForwardSeek("default.mp3", ::Mp3Decoder)
        for (name in listOf("seek-32k.mp3", "seek-48k-vbr.mp3", "seek.ogg")) {
            if (!Files.exists(fixtures.resolve(name))) continue
            checked += if (name.endsWith(".ogg")) checkForwardSeek(name, ::OggDecoder)
            else checkForwardSeek(name, ::Mp3Decoder)
        }
        if (Files.exists(fixtures.resolve("seek.ogg"))) checked += checkOggReadFailure()
        if (Files.exists(fixtures.resolve("stereo-32.flac"))) checked += checkFlac("stereo-32.flac")
        checked += checkStretcherTail()
        return checked
    }

    private fun checkForwardSeek(
        name: String,
        factory: (java.io.InputStream, BooleanSupplier) -> ForwardPcmDecoder,
    ): String {
        val bytes = Files.readAllBytes(fixtures.resolve(name))
        val seek = 1_417
        val decoder = factory(object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 227))
            override fun markSupported() = false
            override fun reset() = error("Sequential input cannot rewind")
        }, BooleanSupplier { true })
        val reference = factory(bytes.inputStream(), BooleanSupplier { true })
        try {
            check(decoder.set() && reference.set())
            decoder.set(1_400)
            decoder.set(seek)
            var offset = seek * reference.outputFrequency / 1_000 * reference.outputChannels * 2
            var block = checkNotNull(reference.decodeFrame())
            while (offset >= block.len) {
                offset -= block.len
                block = checkNotNull(reference.decodeFrame())
            }
            val actual = checkNotNull(decoder.decodeFrame())
            check(actual.len == block.len - offset)
            check((0 until actual.len).all { actual.buff[it] == block.buff[offset + it] }) { "$name PCM mismatch after seek" }
            check(runCatching { decoder.set(seek - 100) }.exceptionOrNull() is IOException)
        } finally {
            try { decoder.close() } finally { reference.close() }
        }
        return "$name | sequential seek on a short-reading unseekable stream matched continuous PCM"
    }

    private fun checkOggReadFailure(): String {
        val bytes = Files.readAllBytes(fixtures.resolve("seek.ogg"))
        var breakReads = false
        val input = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (breakReads) throw IOException("Simulated Ogg connection loss")
                return super.read(b, off, minOf(len, 227))
            }
        }
        val decoder = OggDecoder(input) { true }
        try {
            check(decoder.set())
            checkNotNull(decoder.decodeFrame())
            breakReads = true
            val failure = runCatching { while (decoder.decodeFrame() != null) Unit }.exceptionOrNull()
            check(failure is IOException) { "Vorbis input error was lost or mistaken for EOF" }
        } finally { decoder.close() }
        return "seek.ogg | an input error after valid PCM terminated decoding"
    }

    private fun checkStretcherTail(): String {
        val input = ShortArray(1_000) { 1_000 }
        for ((speed, pitch) in listOf(1.5f to 1f, 1.5f to 1.5f, 0.75f to 1f)) {
            val stretch = SoundStretcher(1, 48_000).apply { this.speed = speed; this.pitch = pitch }
            stretch.process(input, input.size)
            val emitted = stretch.lastLength
            val tail = stretch.finish()
            check(stretch.lastLength > 0 && (0 until stretch.lastLength).any { tail[it] != 0.toShort() })
            check(kotlin.math.abs(emitted + stretch.lastLength - input.size / speed) <= 2f)
            stretch.finish()
            check(stretch.lastLength == 0)
        }
        return "Stretcher | WSOLA and resampler tails preserve the output duration"
    }

    private fun checkFlac(name: String): String {
        val bytes = Files.readAllBytes(fixtures.resolve(name))
        FlacDecoder(bytes.inputStream()).use { decoder ->
            check(decoder.set())
            decoder.set(1_400)
            val seek = 1_417
            decoder.set(seek)
            val pcm = checkNotNull(decoder.decodeFrame())
            AudioDecoder.open(bytes).use { reference ->
                val channels = decoder.outputChannels
                var offset = seek * decoder.outputFrequency / 1_000 * channels
                while (true) {
                    val frame = checkNotNull(reference.read())
                    if (offset >= frame.length) {
                        offset -= frame.length
                        continue
                    }
                    check(pcm.len == (frame.length - offset) * 2) { "FLAC seek did not preserve the frame tail" }
                    check((offset until frame.length).any { frame.samples[it] != 0.toShort() })
                    for (i in 0 until pcm.len / 2) {
                        val actual = (pcm.buff[i * 2].toInt() and 255) or (pcm.buff[i * 2 + 1].toInt() shl 8)
                        check(actual == frame.samples[offset + i].toInt()) { "FLAC PCM mismatch at sample ${offset + i}" }
                    }
                    break
                }
            }
            return "$name | ${decoder.streamInfo.sampleDepth}-bit FLAC matched reference PCM16 at $seek ms"
        }
    }

    private fun pass(name: String, detail: String) { report += "$name\tPASS\t$detail" }

    private fun fail(mc: Minecraft, e: Exception) {
        com.Lilith.FMusic.dango.FancyLogger.error("Point-song capture failed at stage {}", stage, e)
        report += "STAGE_$stage\tFAIL\t${e.message}"
        finish(mc)
    }

    private fun finish(mc: Minecraft) {
        finished = true
        http?.stop(0)
        originalAppearance?.let { module.appearance = it }
        originalPauseOnLostFocus?.let { mc.gameSettings.pauseOnLostFocus = it }
        try {
            Files.write(destination.resolve("capture.tsv"), report, Charsets.UTF_8)
        } finally {
            mc.shutdown()
        }
    }
}
