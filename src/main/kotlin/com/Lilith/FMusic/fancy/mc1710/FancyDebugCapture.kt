package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.fancy.FancyLogger
import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.debug.FancyCaptureSample
import com.Lilith.FMusic.fancy.debug.ModernCaptureCatalog
import com.Lilith.FMusic.fancy.music.AppleLyrics
import com.Lilith.FMusic.fancy.music.BilibiliRequests
import com.Lilith.FMusic.server.bili.json.Json
import com.Lilith.FMusic.fancy.music.BundledApplePlayer
import com.Lilith.FMusic.fancy.music.MusicPlayer
import com.Lilith.FMusic.fancy.music.NativeAudioDevices
import com.Lilith.FMusic.fancy.music.PlayerAppearance
import com.Lilith.FMusic.fancy.music.JniCallbackOutput
import com.Lilith.FMusic.fancy.lyrics.GlassText
import com.Lilith.FMusic.fancy.module.impls.music.COCKPIT_AURORA
import com.Lilith.FMusic.fancy.module.impls.music.COCKPIT_GRADIENT
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.module.impls.music.SideLyrics
import com.Lilith.FMusic.fancy.musicui.Page
import com.Lilith.FMusic.fancy.musicui.RequestQueueHud
import com.Lilith.FMusic.fancy.module.values.FloatValue
import com.Lilith.FMusic.fancy.music.NeteaseTrack
import com.Lilith.FMusic.fancy.musicui.ScreenState
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.platform.PlayerAction
import cpw.mods.fml.common.FMLCommonHandler
import cpw.mods.fml.common.eventhandler.SubscribeEvent
import cpw.mods.fml.common.gameevent.TickEvent
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiScreen
import net.minecraft.init.Blocks
import net.minecraft.util.ScreenShotHelper
import net.minecraft.world.WorldSettings
import net.minecraft.world.WorldType
import net.minecraftforge.client.event.RenderWorldLastEvent
import net.minecraftforge.common.MinecraftForge
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.math.floor

/** Opt-in visual smoke test for the Fancy Music screens and world renderer. */
internal class FancyDebugCapture private constructor(private val destination: Path) {
    private enum class Shot(val page: Page? = null) {
        DANMAKU_QUEUE(Page.REQUESTS), DANMAKU_MANUAL(Page.REQUESTS), DANMAKU_CHAT(Page.REQUESTS), DANMAKU_RULES(Page.REQUESTS),
        DANMAKU_PEOPLE(Page.REQUESTS), DANMAKU_LOGIN(Page.REQUESTS), DANMAKU_LIVE(Page.SETTINGS),
        DANMAKU_KEYS(Page.SETTINGS), DANMAKU_HUD, DANMAKU_RESIZED, DANMAKU_EMPTY,
        LISTENING(Page.LISTENING), LYRICS(Page.LYRICS), REQUESTS(Page.REQUESTS), SETTINGS(Page.SETTINGS),
        APPLE_MUSIC(Page.HOME), APPLE_LYRICS(Page.LYRICS),
        CREDENTIAL_STORAGE(Page.SETTINGS),
        AUDIO_MODE_ZH(Page.SETTINGS), AUDIO_MODE_EN(Page.SETTINGS),
        AUDIO_WASAPI_DEVICES(Page.SETTINGS), AUDIO_DIRECTSOUND_DEVICES(Page.SETTINGS), AUDIO_ASIO_DEVICES(Page.SETTINGS),
        DEBUG_UNLOCKED, DEBUG_MODE, WALL_CONCAVE, WALL_CONVEX, FREECAM_RETURN, COCKPIT_SOLID, COCKPIT_GLASS,
        MODERN_HOME(Page.HOME), MODERN_FAVORITES(Page.PLAYLIST), MODERN_FAVORITES_UPDATED(Page.PLAYLIST),
        MODERN_LYRICS_PAUSED(Page.LYRICS), MODERN_LYRICS_PLAYING(Page.LYRICS), MODERN_SETTINGS(Page.SETTINGS),
        MODERN_SETTINGS_MID(Page.SETTINGS), MODERN_SETTINGS_DIM(Page.SETTINGS),
        MODERN_DARK(Page.SETTINGS), MODERN_LEGACY_GLASS(Page.SETTINGS), MODERN_GRAYSCALE(Page.SETTINGS),
        MODERN_RESTORED(Page.SETTINGS), MODERN_SETTINGS_FULL(Page.SETTINGS), MODERN_LIGHT_DIM(Page.HOME),
        MODERN_SEARCH(Page.HOME), MODERN_SEARCH_EDITED(Page.HOME),
    }

    private data class Wall(val x: Int, val y: Int, val z: Int, val concave: Boolean)

    private val sample = FancyCaptureSample()
    private val queueCursor by lazy { HudCursorScreen { true } }
    private val queueZoom = FloatValue(0.65f, 1.8f, 1f, 2)
    private val queueHud by lazy {
        RequestQueueHud(FloatValue(-1f, 1f, -1f, 4), FloatValue(-1f, 1f, -1f, 4), queueZoom)
    }
    private val requests by lazy {
        val tracks = checkNotNull(sample.modern).favoriteTracks.drop(2)
        val names = listOf("月下清风", "Aster", "小桃子", "Birch", "星空下的第七颗橘子糖")
        tracks.mapIndexed { i, t ->
            val song = if (i == 4) NeteaseTrack(99001, "长歌名与封面缺失测试 · After the last evening train",
                listOf("北岸工作室", "FMusic Session Players"), 0, "") else t
            BilibiliRequests.Request(song, names[i % names.size])
        }
    }
    private val cockpit = SideLyrics()
    private val cockpitScreen = object : GuiScreen() {
        override fun doesGuiPauseGame() = false
    }
    private val audioShots = setOf(Shot.AUDIO_MODE_ZH, Shot.AUDIO_MODE_EN, Shot.AUDIO_WASAPI_DEVICES, Shot.AUDIO_DIRECTSOUND_DEVICES, Shot.AUDIO_ASIO_DEVICES)
    private val scenario = System.getProperty("fmusic.debugScenario") ?: System.getenv("FMUSIC_DEBUG_SCENARIO")
    private val audioOnly = scenario == "audio-output"
    private val danmakuOnly = scenario == "danmaku"
    private val modernOnly = scenario == "modern"
    private val shots = Shot.entries.filter {
        when {
            danmakuOnly -> it.name.startsWith("DANMAKU_")
            it.name.startsWith("DANMAKU_") -> false
            modernOnly -> it.name.startsWith("MODERN_")
            audioOnly -> it in audioShots
            else -> it !in audioShots && !it.name.startsWith("MODERN_")
        }
    }
    private val playerModule get() = FancyMusic.instance.moduleManager.get(NeteaseMusicModule::class.java)
    private var originalAuto: Boolean? = null
    private var originalChat: Pair<Boolean, Boolean>? = null
    private var originalAppearance: PlayerAppearance? = null
    private var originalLightBrightness: Float? = null
    private var pausedRecord: BufferedImage? = null
    private val results = mutableListOf("page\tstatus\twidth\theight\tfile")
    private var startedAt = 0L
    private var firstFrameAt = 0L
    private var index = 0
    private val shot get() = shots[index]
    private var screen: LegacyMusicScreen? = null
    private var worldSettingsScreen: LegacyMusicScreen? = null
    private var drawer: FancyDebugScreen? = null
    private var freecam: FreecamScreen? = null
    private var wallFrameAt = 0L
    private var wallHit = ""
    private var concave: Wall? = null
    private var convex: Wall? = null
    private var cameraOwner: net.minecraft.entity.EntityLivingBase? = null
    private var thirdPerson = 0
    private var turned = 0
    private var worldLaunched = false
    private var readyAt = 0L
    private var nextShot = false
    private var finished = false
    private var nativeCheck: CompletableFuture<String>? = null
    private var nativeCheckMode = -1
    private val nativeChecked = HashSet<Int>()

    @SubscribeEvent
    fun tick(event: TickEvent.ClientTickEvent) {
        if (finished || event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getMinecraft()
        val now = System.nanoTime()
        if (startedAt == 0L) startedAt = now
        try {
            check(now - startedAt < 180_000_000_000L) { "Timed out waiting for ${shot.name} (folded glyphs: $turned)" }
            if (screen == null) {
                if (!LegacyPlatform.inMainMenu) return
                if (danmakuOnly) {
                    check(BilibiliRequests.state.name == "STOPPED")
                    checkKeyBindings(mc)
                    originalAuto = playerModule.autoQueueRequests.get()
                    playerModule.autoQueueRequests.set(true)
                    seedChat()
                }
                if (modernOnly || danmakuOnly) {
                    originalAppearance = playerModule.appearance
                    originalLightBrightness = playerModule.lightBackgroundBrightness.value
                    playerModule.appearance = PlayerAppearance.MODERN
                    playerModule.lightBackgroundBrightness.setValue(1f)
                    sample.modern = ModernCaptureCatalog().also { it.seedCovers() }
                }
                screen = LegacyMusicScreen(mc.currentScreen).also {
                    it.capture(sample)
                    mc.displayGuiScreen(it)
                    it.capturePage(shot.page ?: Page.LISTENING)
                }
                prepareAudioShot()
            }
            if (nextShot) {
                if (index == shots.lastIndex) return finish(mc)
                index++
                nextShot = false
                firstFrameAt = 0L
                turned = 0
                wallFrameAt = 0L
                wallHit = ""
                val page = shot.page
                if (page != null) {
                    sample.apple = shot == Shot.APPLE_MUSIC || shot == Shot.APPLE_LYRICS
                    if (shot == Shot.APPLE_MUSIC) checkAppleComponent()
                    screen?.capturePage(page)
                    if (shot == Shot.CREDENTIAL_STORAGE) screen?.captureCredentialStorage()
                    prepareAudioShot()
                    if (danmakuOnly) {
                        playerModule.autoQueueRequests.set(shot != Shot.DANMAKU_MANUAL)
                        when (shot) {
                            Shot.DANMAKU_MANUAL -> screen?.captureRequests("QUEUE")
                            Shot.DANMAKU_LIVE -> ScreenState.settingsTab = 3
                            Shot.DANMAKU_KEYS -> ScreenState.settingsTab = 4
                            else -> screen?.captureRequests(shot.name.removePrefix("DANMAKU_"))
                        }
                    }
                    if (modernOnly) prepareModernShot(checkNotNull(screen))
                }
            }
            when (shot) {
                Shot.DEBUG_UNLOCKED, Shot.DANMAKU_HUD -> enterWorld(mc, now)
                Shot.DEBUG_MODE -> if (drawer == null) {
                    checkNotNull(worldSettingsScreen).captureOpenDebug()
                    drawer = mc.currentScreen as? FancyDebugScreen ?: error("Debug mode did not open")
                }
                Shot.WALL_CONCAVE -> if (freecam == null) {
                    val debug = checkNotNull(drawer)
                    val player = checkNotNull(mc.thePlayer)
                    val playerX = player.posX
                    val playerZ = player.posZ
                    val playerYaw = player.rotationYaw
                    cameraOwner = mc.renderViewEntity
                    thirdPerson = mc.gameSettings.thirdPersonView
                    debug.openFreecam()
                    freecam = mc.currentScreen as? FreecamScreen ?: error("Free camera did not open")
                    frameWall(checkNotNull(concave))
                    check(player.posX == playerX && player.posZ == playerZ && player.rotationYaw == playerYaw) {
                        "Free camera changed player position or rotation"
                    }
                }
                Shot.WALL_CONVEX -> if (wallFrameAt == 0L) frameWall(checkNotNull(convex))
                Shot.FREECAM_RETURN -> if (freecam != null) {
                    freecam?.captureReturn()
                    freecam = null
                    check(mc.currentScreen === drawer && mc.renderViewEntity === cameraOwner &&
                        mc.gameSettings.thirdPersonView == thirdPerson) { "Tab did not restore the previous camera and debug panel" }
                }
                Shot.COCKPIT_SOLID -> if (mc.currentScreen === drawer) mc.displayGuiScreen(cockpitScreen)
                else -> Unit
            }
            if (wallFrameAt != 0L && now - wallFrameAt > 8_000_000_000L && turned == 0) {
                error("Wall did not fold (hit=$wallHit, screen=${mc.currentScreen?.javaClass?.simpleName})")
            }
        } catch (error: Exception) {
            fail(mc, error.message ?: error.javaClass.simpleName)
        }
    }

    private fun checkKeyBindings(mc: Minecraft) {
        playerModule.syncKeys()
        val mappings = PlayerAction.entries.associateWith { action ->
            mc.gameSettings.keyBindings.single { it.keyDescription == action.translationKey }
                .also { check(it.keyCategory == "key.categories.fmusic") }
        }
        val open = mappings.getValue(PlayerAction.OPEN)
        val old = open.keyCode
        val alternate = if (old == Keys.F) Keys.L else Keys.F
        try {
            open.keyCode = alternate
            playerModule.syncKeys()
            check(playerModule.openKey.value == alternate)
        } finally {
            playerModule.bindKey(playerModule.openKey, old)
        }
        check(open.keyCode == old)
    }

    /** Synthetic messages only. The scenario never connects to a room or starts a login. */
    private fun seedChat() {
        BilibiliRequests.clearChat()
        BilibiliRequests.receiveEvent(Json.parse("""{"cmd":"WATCHED_CHANGE","data":{"num":186}}"""))
        BilibiliRequests.receiveEvent(Json.parse("""{"cmd":"INTERACT_WORD","data":{"uid":121,"uname":"青鸟","msg_type":1}}"""))
        val lines = listOf("欢迎来到直播间", "晚上好！", "今天一起听歌", "Can we see the queue?", "按住右 Alt 键，可以把这个小窗拖到屏幕的任意位置")
        for ((i, line) in lines.withIndex()) {
            val user = listOf("南风", "Cove", "青鸟", "Birch", "南风")[i]
            val id = listOf(120, 122, 121, 123, 120)[i]
            val json = """{"cmd":"DANMU_MSG:4","info":[[0,1,25,16761035],"$line",[$id,"$user",${if (id == 120) 1 else 0}],[${i + 1}]]}"""
            BilibiliRequests.receiveEvent(Json.parse(json))
        }
        BilibiliRequests.receiveEvent(Json.parse("""{"cmd":"SEND_GIFT","data":{"uid":124,"uname":"星河","giftName":"小花花","num":3}}"""))
    }

    private fun prepareModernShot(screen: LegacyMusicScreen) {
        val catalog = checkNotNull(sample.modern)
        when (shot) {
            Shot.MODERN_FAVORITES -> ScreenState.opened = catalog.favorite
            Shot.MODERN_FAVORITES_UPDATED -> catalog.updatedFavorites = true
            Shot.MODERN_LYRICS_PLAYING -> catalog.playing = true
            Shot.MODERN_SETTINGS -> screen.captureAppearanceSettings()
            Shot.MODERN_SETTINGS_MID -> screen.captureBrightness(0.5f)
            Shot.MODERN_SETTINGS_DIM -> screen.captureBrightness(0f)
            Shot.MODERN_SETTINGS_FULL -> screen.captureBrightness(1f)
            Shot.MODERN_DARK -> screen.captureChooseAppearance(PlayerAppearance.DARK)
            Shot.MODERN_LEGACY_GLASS -> screen.captureChooseAppearance(PlayerAppearance.GLASS)
            Shot.MODERN_GRAYSCALE -> screen.captureChooseAppearance(PlayerAppearance.GRAYSCALE)
            Shot.MODERN_RESTORED -> screen.captureChooseAppearance(PlayerAppearance.MODERN)
            Shot.MODERN_LIGHT_DIM -> playerModule.lightBackgroundBrightness.setValue(0.5f)
            Shot.MODERN_SEARCH -> {
                screen.captureSearchClick("")
                screen.captureText("A音乐B")
                check(screen.capturedSearch == "A音乐B") { "Search did not accept mixed text" }
            }
            Shot.MODERN_SEARCH_EDITED -> {
                screen.captureSearchClick("A音")
                screen.captureText("🎵")
                check(screen.capturedSearch == "A音🎵乐B") { "Search click missed the character boundary" }
                screen.captureDebugKey(Keys.LEFT)
                screen.captureDebugKey(Keys.DELETE)
                screen.captureDebugKey(Keys.RIGHT)
                screen.captureText("FM")
                check(screen.capturedSearch == "A音乐FMB") { "Search cursor did not move by code point" }
            }
            else -> Unit
        }
    }

    private fun checkModernScreenshot(image: BufferedImage) {
        val frame = checkNotNull(screen).captureWindow
        val scale = minOf(image.width / 1280f, image.height / 800f).coerceAtLeast(0.5f)
        val sampleColor = Color(image.getRGB(((frame.x + frame.width * 0.55f) * scale).toInt(), ((frame.y + 55f) * scale).toInt()))
        when (shot) {
            Shot.MODERN_HOME -> check(sampleColor.red > 228 && sampleColor.blue >= sampleColor.red) {
                "Home did not render its neutral light background: $sampleColor"
            }
            Shot.MODERN_FAVORITES -> check(sampleColor.green - sampleColor.red >= 8) {
                "The first favorite's cover did not tint the background green: $sampleColor"
            }
            Shot.MODERN_FAVORITES_UPDATED -> check(sampleColor.red - sampleColor.green >= 8) {
                "Adding a different favorite did not change the background: $sampleColor"
            }
            Shot.MODERN_LYRICS_PAUSED -> {
                check(sampleColor.red < 115 && sampleColor.green < 115) { "Lyrics did not use the dark player background" }
                pausedRecord = image
            }
            Shot.MODERN_LYRICS_PLAYING -> {
                val paused = checkNotNull(pausedRecord)
                var changed = 0
                for (y in image.height * 11 / 100 until image.height * 34 / 100) {
                    for (x in image.width * 26 / 100 until image.width * 44 / 100) {
                        val unlit = Color(paused.getRGB(x, y)).red
                        val lit = Color(image.getRGB(x, y)).red
                        if (kotlin.math.abs(lit - unlit) > 80) changed++
                    }
                }
                check(changed > 20) { "The tonearm did not move when playback began" }
            }
            Shot.MODERN_SETTINGS, Shot.MODERN_SETTINGS_FULL -> checkSettingsBrightness(image, sampleColor, 1f)
            Shot.MODERN_SETTINGS_MID -> checkSettingsBrightness(image, sampleColor, 0.75f)
            Shot.MODERN_SETTINGS_DIM, Shot.MODERN_RESTORED -> checkSettingsBrightness(image, sampleColor, 0.5f)
            Shot.MODERN_DARK -> {
                check(playerModule.appearance == PlayerAppearance.DARK)
                check(sampleColor.red < 115 && sampleColor.green < 125 && sampleColor.blue < 130) {
                    "Dark appearance did not match the record-page background brightness: $sampleColor"
                }
            }
            Shot.MODERN_LEGACY_GLASS -> check(playerModule.appearance == PlayerAppearance.GLASS)
            Shot.MODERN_LIGHT_DIM -> check(sampleColor.red in 100..155 && kotlin.math.abs(sampleColor.red - sampleColor.blue) < 15) {
                "Light background brightness did not dim the background: $sampleColor"
            }
            Shot.MODERN_GRAYSCALE -> {
                check(playerModule.appearance == PlayerAppearance.GRAYSCALE)
                val corner = Color(image.getRGB(4, 4))
                check(corner.red in 60..135 && kotlin.math.abs(corner.red - corner.blue) < 15) {
                    "The grayscale backdrop was not rendered: $corner"
                }
            }
            else -> Unit
        }
    }

    private fun checkSettingsBrightness(image: BufferedImage, background: Color, brightness: Float) {
        check(playerModule.appearance == PlayerAppearance.MODERN)
        check(playerModule.lightBackgroundBrightness.value == brightness) {
            "Brightness slider expected $brightness, got ${playerModule.lightBackgroundBrightness.value}"
        }
        val (x, y) = checkNotNull(screen).captureBrightnessPanelPoint()
        val panel = Color(image.getRGB(x, y))
        val frame = checkNotNull(screen).captureWindow
        val scale = minOf(image.width / 1280f, image.height / 800f).coerceAtLeast(0.5f)
        val footer = Color(image.getRGB(((frame.x + frame.width * 0.25f) * scale).toInt(), (frame.bottom * scale).toInt() - 8))
        fun matches(color: Color, red: Int, green: Int, blue: Int) =
            kotlin.math.abs(color.red - red * brightness) <= 3 &&
                kotlin.math.abs(color.green - green * brightness) <= 3 &&
                kotlin.math.abs(color.blue - blue * brightness) <= 3
        check(matches(background, 245, 247, 250) && matches(panel, 255, 255, 255) && matches(footer, 255, 255, 255)) {
            "Inconsistent brightness at $brightness: background=$background panel=$panel footer=$footer"
        }
    }

    private fun prepareAudioShot() {
        if (shot !in audioShots) return
        val mode = when (shot) { Shot.AUDIO_ASIO_DEVICES -> MusicPlayer.OUTPUT_ASIO; Shot.AUDIO_DIRECTSOUND_DEVICES -> MusicPlayer.OUTPUT_DIRECTSOUND; else -> MusicPlayer.OUTPUT_WASAPI }
        screen?.captureAudioDropdown(mode, shot == Shot.AUDIO_MODE_EN,
            shot == Shot.AUDIO_WASAPI_DEVICES || shot == Shot.AUDIO_DIRECTSOUND_DEVICES || shot == Shot.AUDIO_ASIO_DEVICES)
    }

    private fun checkAppleComponent() {
        val lyrics = AppleLyrics.parse(
            """<tt xmlns="http://www.w3.org/ns/ttml"><body><p begin="12s"><span begin="12s" end="13s">灯火</span></p></body></tt>""",
            "ttml",
        )
        check(lyrics?.lines?.singleOrNull()?.words?.singleOrNull()?.text == "灯火") { "Apple TTML parsing failed" }
        if (System.getProperty("os.name", "").startsWith("Windows")) {
            val executable = BundledApplePlayer.install(destination.resolve("apple-component"))
            check(Files.isRegularFile(executable)) { "Bundled Apple player could not be extracted" }
        }
    }

    private fun enterWorld(mc: Minecraft, now: Long) {
        if (!worldLaunched) {
            worldLaunched = true
            val settings = WorldSettings(921L, WorldSettings.GameType.CREATIVE, false, false, WorldType.FLAT)
            mc.launchIntegratedServer("debug-${destination.fileName}", "FMusic Debug Capture", settings)
            return
        }
        val world = mc.theWorld ?: return
        val player = mc.thePlayer ?: return
        if (readyAt == 0L) readyAt = now
        if (worldSettingsScreen != null || now - readyAt < 1_200_000_000L) return
        if (shot == Shot.DANMAKU_HUD) {
            if (originalChat == null) {
                originalChat = playerModule.chatHud.get() to playerModule.scrollingChat.get()
                playerModule.chatHud.set(true)
                playerModule.scrollingChat.set(true)
                seedChat()
                mc.displayGuiScreen(queueCursor)
            }
            return
        }
        val x = floor(player.posX).toInt()
        val y = floor(player.boundingBox.minY).toInt().coerceAtLeast(5) + 2
        val z = floor(player.posZ).toInt() + 10
        val inside = Wall(x - 6, y, z, true)
        val outside = Wall(x + 6, y, z, false)
        concave = inside
        convex = outside
        for (height in y - 3..y + 4) {
            for (dx in 0..4) {
                world.setBlock(inside.x + dx, height, z, Blocks.stonebrick, 0, 3)
                for (dz in 0..4) world.setBlock(outside.x + dx, height, z + dz, Blocks.stonebrick, 0, 3)
            }
            for (dz in 1..4) world.setBlock(inside.x - 1, height, z - dz, Blocks.stonebrick, 0, 3)
        }
        val playerScreen = LegacyMusicScreen().also { it.capture(sample) }
        mc.displayGuiScreen(playerScreen)
        playerScreen.capturePage(Page.SETTINGS)
        val code = listOf(Keys.UP, Keys.UP, Keys.DOWN, Keys.DOWN, Keys.LEFT, Keys.RIGHT,
            Keys.LEFT, Keys.RIGHT, Keys.B, Keys.A)
        check(!playerScreen.debugAvailable) { "Debug action was visible by default" }

        playerScreen.captureDebugKey(Keys.UP)
        playerScreen.captureDebugKey(Keys.F)
        code.drop(1).forEach { playerScreen.captureDebugKey(it) }
        check(!playerScreen.debugAvailable) { "Wrong key did not reset the debug sequence" }

        playerScreen.captureDebugKey(Keys.UP)
        playerScreen.captureDebugKey(Keys.UP, repeat = true)
        code.drop(2).forEach { playerScreen.captureDebugKey(it) }
        check(!playerScreen.debugAvailable) { "Held key advanced the debug sequence" }

        code.dropLast(1).forEach { playerScreen.captureDebugKey(it) }
        check(!playerScreen.debugAvailable) { "Partial sequence unlocked the debug action" }
        playerScreen.capturePage(Page.LISTENING)
        playerScreen.capturePage(Page.SETTINGS)
        playerScreen.captureDebugKey(Keys.A)
        check(!playerScreen.debugAvailable) { "Debug sequence survived leaving settings" }

        code.forEach { playerScreen.captureDebugKey(it) }
        check(playerScreen.debugAvailable) { "Correct sequence did not unlock the debug action" }
        worldSettingsScreen = playerScreen
    }

    private fun frameWall(wall: Wall) {
        val x = wall.x + if (wall.concave) 2.3 else -2.1
        val y = wall.y + 0.6
        val z = wall.z - 3.8
        checkNotNull(freecam).captureView(x, y, z, wall.x + 0.5, wall.y + 0.5, wall.z.toDouble())
        wallFrameAt = System.nanoTime()
    }

    @SubscribeEvent
    fun drawWorld(event: RenderWorldLastEvent) {
        if (finished || freecam == null) return
        val wall = when (shot) {
            Shot.WALL_CONCAVE -> concave
            Shot.WALL_CONVEX -> convex
            else -> null
        } ?: return
        val hit = Minecraft.getMinecraft().renderViewEntity?.rayTrace(32.0, event.partialTicks)
        wallHit = hit?.let { "${it.blockX - wall.x},${it.blockY - wall.y},${it.blockZ - wall.z} side ${it.sideHit}" } ?: "miss"
        if (hit == null || hit.blockX != wall.x || hit.blockY != wall.y || hit.blockZ != wall.z || hit.sideHit != 2) return
        FancyClient.gfx.guarded {
            turned = LegacyWallLyrics.draw(
                listOf("Follow the lanterns round the corner", "灯火越过河流，歌声转过墙角"),
                event.partialTicks, 32, 2f, true,
            )
        }
    }

    private fun captureQueue(mc: Minecraft) {
        val empty = shot == Shot.DANMAKU_EMPTY
        val box = queueHud.draw(4, sample.track, sample.requester, MusicPlayer.State.PLAYING, 65_000L,
            sample.track.durationMs, if (empty) emptyList() else requests)
        val x = (box.right * queueCursor.width / mc.displayWidth).toInt() - 2
        val y = (box.bottom * queueCursor.height / mc.displayHeight).toInt() - 2
        if (firstFrameAt == 0L && shot == Shot.DANMAKU_RESIZED) {
            queueCursor.scrollAt(x, y, -120)
            queueCursor.mouseClicked(x, y, 0)
            queueCursor.mouseClickMove(x + 24, y + 24, 0, 100L)
            queueCursor.mouseMovedOrUp(x + 24, y + 24, 0)
            check(queueZoom.value > 1f && queueHud.offset == 1) { "Queue HUD resize or scroll failed" }
        }
        if (firstFrameAt == 0L && empty) {
            queueCursor.mouseClicked(x, y, 1)
            check(queueZoom.value == 1f && queueHud.offset == 0) { "Queue HUD reset failed" }
        }
    }

    @SubscribeEvent
    fun render(event: TickEvent.RenderTickEvent) {
        if (finished || nextShot || event.phase != TickEvent.Phase.END) return
        val mc = Minecraft.getMinecraft()
        val visible = when (shot) {
            Shot.DEBUG_UNLOCKED -> worldSettingsScreen?.let {
                mc.currentScreen === it && it.capturedPage == Page.SETTINGS && it.debugAvailable
            } == true
            Shot.DEBUG_MODE, Shot.FREECAM_RETURN -> drawer != null && mc.currentScreen === drawer
            Shot.DANMAKU_HUD, Shot.DANMAKU_RESIZED, Shot.DANMAKU_EMPTY -> mc.currentScreen === queueCursor
            Shot.COCKPIT_SOLID, Shot.COCKPIT_GLASS -> mc.currentScreen === cockpitScreen
            Shot.WALL_CONCAVE, Shot.WALL_CONVEX -> freecam != null && mc.currentScreen === freecam && turned > 0
            else -> mc.currentScreen === screen && screen?.capturedPage == shot.page
        }
        if (!visible) return
        if (danmakuOnly && mc.currentScreen === queueCursor) {
            try {
                captureQueue(mc)
            } catch (error: Exception) {
                return fail(mc, "Queue HUD: ${error.message}")
            }
        }
        if (shot == Shot.AUDIO_WASAPI_DEVICES || shot == Shot.AUDIO_DIRECTSOUND_DEVICES || shot == Shot.AUDIO_ASIO_DEVICES) {
            val mode = when (shot) { Shot.AUDIO_ASIO_DEVICES -> MusicPlayer.OUTPUT_ASIO; Shot.AUDIO_WASAPI_DEVICES -> MusicPlayer.OUTPUT_WASAPI; else -> MusicPlayer.OUTPUT_DIRECTSOUND }
            val snapshot = NativeAudioDevices.snapshot(mode)
            if (snapshot.loading) return
            if (snapshot.error.isNotEmpty() || snapshot.devices.isEmpty()) {
                fail(mc, "Native device enumeration failed: ${snapshot.error}")
                return
            }
            if (mode !in nativeChecked) {
                if (nativeCheckMode != mode) {
                    nativeCheckMode = mode
                    nativeCheck = CompletableFuture.supplyAsync {
                        val output = JniCallbackOutput.open(mode, snapshot.devices.last().key, 48000, 2, 1000)
                        try {
                            output.setVolume(0f)
                            // Fill while paused, then leave Java unable to produce PCM during GC.
                            output.write(ByteArray(48000 * 4 * 3 / 4), 0, 48000 * 4 * 3 / 4)
                            output.start()
                            val beforeGc = output.streamStatus()
                            System.gc()
                            Thread.sleep(250)
                            val afterGc = output.streamStatus()
                            check(afterGc.callbacks > beforeGc.callbacks && afterGc.position > beforeGc.position) { "Native callback stopped with Java producer" }
                            check(afterGc.underruns == 0L) { "Native queue exhausted during GC/stall" }
                            output.stop()
                            val paused = output.positionMicros
                            Thread.sleep(80)
                            output.setVolume(0f)
                            check(output.positionMicros == paused) { "Paused native output position advanced" }
                            output.start()
                            output.drain()
                            val played = output.positionMicros
                            check(played == 750000L) { "Native output frame count was $played" }
                            output.flush()
                            check(output.positionMicros == 0L) { "Native output did not flush" }
                            // Tiny decoder/stretcher writes must still provide the configured buffer.
                            // Include scheduling stalls rather than validating only silence/frame totals.
                            val startsBefore = output.streamStatus().starts
                            var sent = 0
                            val pcm = ByteArray(48 * 4)
                            val started = System.nanoTime()
                            while (sent < 48000 * 4) {
                                for (i in 0 until 48) {
                                    val value = (kotlin.math.sin((sent + i) * 2.0 * Math.PI * 440.0 / 48000) * 2000).toInt()
                                    for (channel in 0..1) {
                                        pcm[i * 4 + channel * 2] = value.toByte()
                                        pcm[i * 4 + channel * 2 + 1] = (value shr 8).toByte()
                                    }
                                }
                                output.write(pcm, 0, pcm.size)
                                sent += 48
                                if (sent % 24000 == 0) Thread.sleep(120)
                            }
                            output.drain()
                            val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                            val status = output.streamStatus()
                            check(output.positionMicros == 4_000_000L) { "Continuous native output lost PCM frames" }
                            check(status.underruns == 0L && status.starts == startsBefore + 1) {
                                "Native buffer underruns=${status.underruns}; starts=${status.starts - startsBefore}"
                            }
                            // A short final block must play even when below the normal prebuffer threshold.
                            output.flush()
                            output.write(pcm, 0, pcm.size)
                            output.drain()
                            check(output.positionMicros == 1000L) { "Short native output tail was lost" }
                            // A seek while the producer is blocked by a paused full queue must cancel
                            // that write without deadlock or refilling the flushed queue with old PCM.
                            output.stop()
                            output.flush()
                            val full = ByteArray(48000 * 4)
                            output.write(full, 0, full.size)
                            val entered = CountDownLatch(1)
                            val blocked = CompletableFuture.runAsync {
                                entered.countDown()
                                output.write(full, 0, full.size)
                            }
                            check(entered.await(2, TimeUnit.SECONDS)) { "Producer did not start" }
                            Thread.sleep(8_300)
                            check(!blocked.isDone && !output.lost) { "A paused full queue was treated as a device failure" }
                            output.flush()
                            blocked.get(2, TimeUnit.SECONDS)
                            check(output.streamStatus().bufferedFrames == 0L) { "Stale PCM survived concurrent flush" }
                            output.write(full, 0, full.size)
                            val drainStarted = CountDownLatch(1)
                            val draining = CompletableFuture.runAsync {
                                output.drain { drainStarted.countDown() }
                            }
                            check(drainStarted.await(2, TimeUnit.SECONDS)) { "Drain did not report progress" }
                            Thread.sleep(8_300)
                            check(!draining.isDone && !output.lost) { "Paused drain finished or lost the device" }
                            output.start()
                            draining.get(5, TimeUnit.SECONDS)
                            check(output.positionMicros == 1_000_000L) { "Resuming a paused drain lost PCM" }
                            // Repeat on the actual default output, which can behave differently
                            // from a virtual device (notably DirectSound's native mixer ring).
                            // ASIO permits one active stream; release the selected-device stream first.
                            output.close()
                            val defaultOutput = JniCallbackOutput.open(mode, "", 48000, 2, 1000)
                            val defaultDetails = try {
                                defaultOutput.setVolume(0f)
                                defaultOutput.start()
                                val defaultStarted = System.nanoTime()
                                var frames = 0
                                val block = ByteArray(1152 * 4)
                                while (frames < 48000 * 4) {
                                    val count = minOf(1152, 48000 * 4 - frames)
                                    defaultOutput.write(block, 0, count * 4)
                                    val previous = frames
                                    frames += count
                                    if (frames / 24000 != previous / 24000) Thread.sleep(120)
                                }
                                defaultOutput.drain()
                                val defaultMs = (System.nanoTime() - defaultStarted) / 1_000_000L
                                val defaultStatus = defaultOutput.streamStatus()
                                check(defaultOutput.positionMicros == 4_000_000L && defaultStatus.underruns == 0L && defaultStatus.starts == 1L) {
                                    "Default native output lost continuity: $defaultStatus"
                                }
                                check(defaultMs in 3800..4500) { "Default output took $defaultMs ms for 4000 ms of PCM" }
                                "default_elapsed_ms=$defaultMs; default_underruns=${defaultStatus.underruns}; callback_frames=${defaultStatus.callbackFrames}; device_latency_frames=${defaultStatus.latencyFrames}; device_xruns=${defaultStatus.deviceXruns}"
                            } finally { defaultOutput.close() }
                            "played_us=$played; GC/producer_stall_callbacks=${afterGc.callbacks - beforeGc.callbacks}; long_paused_write_and_drain=PASS; concurrent_flush=PASS; continuous_us=4000000; elapsed_ms=$elapsedMs; underruns=${status.underruns}; starts=${status.starts - startsBefore}; short_tail_us=1000; $defaultDetails"
                        } finally { output.close() }
                    }
                }
                val check = checkNotNull(nativeCheck)
                if (!check.isDone) return
                try {
                    val details = check.get()
                    nativeChecked += mode
                    results += "${NativeAudioDevices.backendLabel(mode)}_PCM\tPASS\t\t\tdevices=${snapshot.devices.size}; $details"
                } catch (failure: Exception) {
                    val cause = failure.cause ?: failure
                    if (mode == MusicPlayer.OUTPUT_ASIO && cause.message.orEmpty().contains("Cannot open native audio stream")) {
                        // An installed virtual driver can enumerate while its external engine is off.
                        nativeChecked += mode
                        results += "ASIO_PCM\tUNAVAILABLE\t\t\t$cause"
                    } else {
                        fail(mc, "Native PCM check failed: $cause")
                        return
                    }
                }
            }
        }
        if (shot == Shot.COCKPIT_SOLID || shot == Shot.COCKPIT_GLASS) {
            val glass = shot == Shot.COCKPIT_GLASS
            val lines = sample.lyrics.lines
            val frame = SideLyrics.Frame(sample.track.key, sample.track.name, "FM Studio", lines,
                sample.lyrics.indexAt(sample.position), sample.position, 0x77E3FF,
                listOf(0x77E3FF, 0xB093FA, 0xFF98C3), 0.35f, true)
            FancyClient.gfx.guarded {
                cockpit.draw(frame, SideLyrics.Settings(true, glass, false, true,
                    if (glass) COCKPIT_GRADIENT else COCKPIT_AURORA, 0x8EC5FF, if (glass) 0.65f else 0.3f))
            }
        }
        val now = System.nanoTime()
        if (firstFrameAt == 0L) firstFrameAt = now
        if (now - firstFrameAt < 900_000_000L) return
        val name = "%02d-%s.png".format(Locale.ROOT, index + 1, shot.name.lowercase(Locale.ROOT))
        try {
            if (shot == Shot.COCKPIT_SOLID || shot == Shot.COCKPIT_GLASS) {
                check((FancyClient.gfx.glassText as GlassText).lastComposite) { "Cockpit text shader did not composite" }
            }
            ScreenShotHelper.saveScreenshot(destination.toFile(), name, mc.displayWidth, mc.displayHeight, mc.framebuffer)
            val path = destination.resolve("screenshots").resolve(name)
            val image = ImageIO.read(path.toFile()) ?: error("Screenshot is not a PNG")
            if (modernOnly) checkModernScreenshot(image)
            if (danmakuOnly) {
                val window = checkNotNull(screen).captureWindow
                check(window.x > 0 && window.y > 0)
                check(BilibiliRequests.live.items.size == 7 && BilibiliRequests.people().size == 5)
            }
            val center = image.getRGB(image.width / 2, image.height / 2)
            val hasDetail = (1..7).any { x -> (1..7).any { y -> image.getRGB(image.width * x / 8, image.height * y / 8) != center } }
            check(hasDetail) { "Screenshot is a single color" }
            results += "${shot.name}\tPASS\t${image.width}\t${image.height}\tscreenshots/$name"
            FancyLogger.info("[FMUSIC-CAPTURE] Saved {} (folded glyphs: {})", path, turned)
            nextShot = true
        } catch (error: Exception) {
            fail(mc, "Could not capture ${shot.name}: ${error.message}")
        }
    }

    private fun fail(mc: Minecraft, reason: String) {
        results += "${shot.name}\tFAIL\t\t\t${reason.replace('\t', ' ').replace('\n', ' ')}"
        FancyLogger.error("[FMUSIC-CAPTURE] {}", reason)
        finish(mc)
    }

    private fun finish(mc: Minecraft) {
        finished = true
        if (audioOnly) screen?.restoreAudioCapture()
        originalAuto?.let { playerModule.autoQueueRequests.set(it) }
        originalChat?.let {
            playerModule.chatHud.set(it.first)
            playerModule.scrollingChat.set(it.second)
        }
        originalAppearance?.let { playerModule.appearance = it }
        originalLightBrightness?.let { playerModule.lightBackgroundBrightness.setValue(it) }
        try {
            Files.write(destination.resolve("capture.tsv"), results, StandardCharsets.UTF_8)
            FancyLogger.info("[FMUSIC-CAPTURE] Report: {}", destination.resolve("capture.tsv"))
        } catch (error: Exception) {
            FancyLogger.error("[FMUSIC-CAPTURE] Could not write report: {}", error)
        } finally {
            mc.shutdown()
        }
    }

    companion object {
        fun registerIfEnabled() {
            val output = System.getProperty("fmusic.debugCapture") ?: System.getenv("FMUSIC_DEBUG_CAPTURE") ?: return
            if (output.isBlank()) return
            try {
                val root = Paths.get(output).toAbsolutePath().normalize()
                Files.createDirectories(root)
                val destination = Files.createTempDirectory(root, "fmusic-")
                val scenario = System.getProperty("fmusic.debugScenario") ?: System.getenv("FMUSIC_DEBUG_SCENARIO")
                val capture = when (scenario) {
                    "point-song" -> PointSongDebugCapture(destination)
                    "browser" -> BrowserDebugCapture(destination)
                    else -> FancyDebugCapture(destination)
                }
                FMLCommonHandler.instance().bus().register(capture)
                MinecraftForge.EVENT_BUS.register(capture)
                FancyLogger.info("[FMUSIC-CAPTURE] Output: {}", destination)
            } catch (error: Exception) {
                FancyLogger.error("[FMUSIC-CAPTURE] Could not start: {}", error)
            }
        }
    }
}
