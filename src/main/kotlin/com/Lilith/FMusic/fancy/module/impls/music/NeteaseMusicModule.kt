package com.Lilith.FMusic.fancy.module.impls.music

import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.event.EventHandler
import com.Lilith.FMusic.fancy.events.TickEvent
import com.Lilith.FMusic.fancy.events.HudRenderEvent
import com.Lilith.FMusic.fancy.events.WorldRenderEndEvent
import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.music.BilibiliRequests
import com.Lilith.FMusic.fancy.music.RequestCommand
import com.Lilith.FMusic.fancy.musicui.DanmakuHud
import com.Lilith.FMusic.fancy.musicui.RequestQueueHud
import com.Lilith.FMusic.fancy.mc1710.HudAnchor
import com.Lilith.FMusic.fancy.module.values.TextValue
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.module.Category
import com.Lilith.FMusic.fancy.module.Module
import com.Lilith.FMusic.fancy.module.ModuleMeta
import com.Lilith.FMusic.fancy.module.values.BooleanValue
import com.Lilith.FMusic.fancy.module.values.FloatValue
import com.Lilith.FMusic.fancy.module.values.IntValue
import com.Lilith.FMusic.fancy.module.values.ModuleValue
import com.Lilith.FMusic.fancy.music.AudioQuality
import com.Lilith.FMusic.fancy.music.EnvironmentAudio
import com.Lilith.FMusic.fancy.music.NeteaseQuality
import com.Lilith.FMusic.fancy.music.PlayerAppearance
import com.Lilith.FMusic.fancy.music.ResumeStore
import com.Lilith.FMusic.fancy.music.RoomAcoustics
import com.Lilith.FMusic.fancy.music.MusicPlayer
import com.Lilith.FMusic.fancy.music.NeteaseApi
import com.Lilith.FMusic.fancy.music.MusicSources
import com.Lilith.FMusic.fancy.music.MusicSource
import com.Lilith.FMusic.fancy.music.SystemMedia
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.platform.allowedPlayerKey
import com.Lilith.FMusic.fancy.platform.PlayerAction
import com.Lilith.FMusic.fancy.platform.PlayerKeyBinding
import com.Lilith.FMusic.fancy.update.UpdateChecker

/**
 * 内置网易云播放器。按 Open key（默认 M）打开播放器界面，播放自己的网易云歌单。
 * 登录资料由 CredentialStorage 管理。
 * 开着 Lyrics 模块时，会优先用这里的播放进度、歌曲 ID 和封面。
 */
@ModuleMeta(Category.MUSIC, "NeteaseMusic")
class NeteaseMusicModule : Module() {

    @ModuleValue("Music source", "Select a music provider")
    private val musicSource = IntValue(0, MusicSource.values().lastIndex, 0)

    @ModuleValue("Store cookies in game config", "Applies after restarting Minecraft")
    internal val credentialsInConfig = BooleanValue(false)

    fun selectSource(source: MusicSource) {
        musicSource.setValue(source.ordinal)
        MusicSources.selected = source
    }

    @ModuleValue("Volume", "Playback volume")
    private val volume = FloatValue(0f, 1f, 0.2f, 2)

    @ModuleValue("Player appearance", "Change the player layout and background")
    private val playerAppearance = IntValue(0, PlayerAppearance.entries.lastIndex, PlayerAppearance.MODERN.ordinal)

    @ModuleValue("Light background brightness", "Brightness of the light player background")
    internal val lightBackgroundBrightness = FloatValue(0.5f, 1f, 1f, 2)

    internal var appearance: PlayerAppearance
        get() = PlayerAppearance.entries[playerAppearance.value]
        set(value) = playerAppearance.setValue(value.ordinal)

    @ModuleValue("Audio quality", "Audio quality for QQ Music and Kugou; switching reloads the current song")
    // 默认高音质：和加音质设置之前的行为一致（优先 320 kbps），标准档才是显式选的 128k。
    private val audioQuality = IntValue(0, 2, 1)

    @ModuleValue("NetEase audio quality", "NetEase's six quality tiers; switching reloads the current song")
    // 网易云自己的六档（标准 / 较高 / 极高 / 无损 / Hi-Res / 超清母带），默认无损
    private val neteaseQuality = IntValue(0, 5, NeteaseQuality.LOSSLESS.ordinal)

    @ModuleValue("Resume last session", "Restore the last queue and song position (paused) when you start the game")
    private val resumeSession = BooleanValue(true)

    @ModuleValue("Next track prefetch", "Download the next song in the background so switching songs is faster")
    private val prefetchNext = BooleanValue(true)

    @ModuleValue("Audio buffer", "Milliseconds of audio queued ahead; raise it if playback stutters under load")
    private val audioBuffer = FloatValue(200f, 2000f, 1000f, 0)

    @ModuleValue("Cache directory", "Leave empty to use the default directory")
    private val cacheDirectory = com.Lilith.FMusic.fancy.module.values.TextValue()

    @ModuleValue("Audio output", "Choose the output mode")
    // 0 自动，1 Java Sound，2 游戏 OpenAL，3 DirectSound，4 WASAPI，5 ASIO，6 ALSA/CoreAudio
    private val audioOutput = IntValue(0, 6, 0)

    @ModuleValue("Output device", "Choose a system audio device")
    private val audioDevice = com.Lilith.FMusic.fancy.module.values.TextValue()

    // 播放器窗口的位置和大小：占屏幕的比例（换分辨率 / GUI 缩放也不会跑到屏幕外）；宽为 0 = 默认大小。
    // 拖窗口边缘时改，设置页里不显示
    @ModuleValue("Window X", "")
    private val windowX = FloatValue(0f, 1f, 0f, 4)

    @ModuleValue("Window Y", "")
    private val windowY = FloatValue(0f, 1f, 0f, 4)

    @ModuleValue("Window width", "")
    private val windowW = FloatValue(0f, 1f, 0f, 4)

    @ModuleValue("Window height", "")
    private val windowH = FloatValue(0f, 1f, 0f, 4)

    /** 玩家拖过的窗口位置大小 [x, y, 宽, 高]（占屏幕比例）；没拖过是 null */
    fun windowFrame(): FloatArray? =
        if (windowW.value <= 0f || windowH.value <= 0f) null
        else floatArrayOf(windowX.value, windowY.value, windowW.value, windowH.value)

    /** 记下窗口位置大小；null = 恢复默认 */
    fun setWindowFrame(frame: FloatArray?) {
        if (frame == null) {
            windowW.setValue(0f)
            windowH.setValue(0f)
            return
        }
        windowX.setValue(frame[0]); windowY.setValue(frame[1]); windowW.setValue(frame[2]); windowH.setValue(frame[3])
    }

    @ModuleValue("Language", "Choose the player interface language")
    // -1：尚未根据游戏语言初始化。早期 Fabric 入口处 Options 可能仍为空。
    private val language = IntValue(-1, 1, -1)

    fun applyLanguage() {
        if (language.value < 0) {
            val gameLanguage = FancyMusic.instance.platform.languageCode ?: return
            language.setValue(I18n.defaultLanguage(gameLanguage))
        }
        I18n.language = language.value
    }

    @ModuleValue("Shuffle", "Play songs in random order")
    private val shuffle = BooleanValue(false)

    @ModuleValue("Repeat one", "Repeat the current song when it finishes")
    private val repeatOne = BooleanValue(false)

    @ModuleValue("Open key", "Key that opens the player")
    val openKey = IntValue(-100, 255, Keys.M)

    // 其它快捷键：默认都不绑定（0 = 无），在播放器设置里自己设
    @ModuleValue("Play / Pause", "Hotkey to play or pause")
    private val keyPause = IntValue(-100, 255, 0)

    @ModuleValue("Previous", "Hotkey for the previous song")
    private val keyPrev = IntValue(-100, 255, 0)

    @ModuleValue("Next", "Hotkey for the next song")
    private val keyNext = IntValue(-100, 255, 0)

    @ModuleValue("Volume up", "Hotkey to raise the volume by 5%")
    private val keyVolUp = IntValue(-100, 255, 0)

    @ModuleValue("Volume down", "Hotkey to lower the volume by 5%")
    private val keyVolDown = IntValue(-100, 255, 0)

    @ModuleValue("Toggle lyrics", "Hotkey to turn lyrics on or off")
    private val keyLyrics = IntValue(-100, 255, 0)

    @ModuleValue("Open browser", "Hotkey to open the browser directly")
    internal val keyBrowser = IntValue(-100, 255, Keys.B)

    @ModuleValue("Show HUD cursor", "Hold to move music cards and interact with the mini player")
    internal val keyCursor = IntValue(-100, 255, Keys.RIGHT_ALT)

    @ModuleValue internal val hudBrowserX = FloatValue(0f, 1f, 1f, 4)
    @ModuleValue internal val hudBrowserY = FloatValue(0f, 1f, 0f, 4)
    @ModuleValue internal val hudBrowserSize = FloatValue(0f, 1f, 0.32f, 4)
    // Zero retains the original 16:9 layout until the first manual resize.
    @ModuleValue internal val hudBrowserHeight = FloatValue(0f, 1f, 0f, 4)
    @ModuleValue internal val browserX = FloatValue(0f, 1f, 0.07f, 4)
    @ModuleValue internal val browserY = FloatValue(0f, 1f, 0.075f, 4)
    @ModuleValue internal val browserWidth = FloatValue(0f, 1f, 0.86f, 4)
    @ModuleValue internal val browserHeight = FloatValue(0f, 1f, 0.85f, 4)
    @ModuleValue internal val browserMaximized = BooleanValue(false)
    @ModuleValue internal val browserBingSuggestions = BooleanValue(false)
    @ModuleValue private val hudQueueX = FloatValue(-1f, 1f, -1f, 4)
    @ModuleValue private val hudQueueY = FloatValue(-1f, 1f, -1f, 4)
    @ModuleValue("Queue scale", "Drag the bottom right corner with the HUD cursor")
    internal val requestQueueScale = FloatValue(0.65f, 1.8f, 1f, 2)

    @ModuleValue("Queue rows", "Scroll over the queue with the HUD cursor to see more songs")
    internal val requestQueueRows = IntValue(1, 10, 4)

    private val requestHud = RequestQueueHud(hudQueueX, hudQueueY, requestQueueScale)
    @ModuleValue private val hudNearbyX = FloatValue(-1f, 1f, -1f, 4)
    @ModuleValue private val hudNearbyY = FloatValue(-1f, 1f, -1f, 4)
    private val nearbyAnchor = HudAnchor(hudNearbyX, hudNearbyY)

    @ModuleValue("Volume normalization", "Keep songs at a similar loudness")
    private val normalize = BooleanValue(true)

    /**
     * 默认关。
     *
     * 环境音效开着的时候会持续烧 CPU：游戏线程每 4 tick 发一次射线读方块算房间混响，
     * 解码线程还要对每一个采样做低通 + 混响。单机下客户端和内置服务器共用一个 JVM，
     * 这些开销会和游戏抢 CPU，实测表现为播放时周期性卡顿（"Can't keep up!"、区块 tick 变慢）。
     * 功能本身完整保留，想要的人在播放器设置里自己打开。
     */
    @ModuleValue("Environment audio", "Echo follows the room you are in (size and materials), muffled underwater")
    private val envAudio = BooleanValue(false)

    @ModuleValue("Rain", "A little quieter in rain and thunder")
    private val envRain = BooleanValue(true)

    @ModuleValue("Environment audio strength", "How strong the environment effects are")
    private val envStrength = FloatValue(0f, 1f, 1f, 2)

    @ModuleValue("Show sound rays", "Debug: draw the rays used to measure the room, and its numbers")
    private val envRays = BooleanValue(false)

    @ModuleValue("Show other players", "When ${FancyMusic.NAME} isn't playing, show the song from another app on Windows (Spotify, Apple Music…) with lyrics")
    private val systemMedia = BooleanValue(false)

    @ModuleValue("Other player lyrics offset", "Other apps report their progress a little late; positive moves lyrics later, negative earlier")
    private val systemMediaOffset = IntValue(-3000, 3000, 0)

    @ModuleValue("Check for updates", "Look for a newer release on GitHub once per launch and remind you")
    val checkUpdates = BooleanValue(true)

    private val keyBindings by lazy {
        listOf(
            PlayerKeyBinding(PlayerAction.OPEN, openKey), PlayerKeyBinding(PlayerAction.PAUSE, keyPause),
            PlayerKeyBinding(PlayerAction.PREVIOUS, keyPrev), PlayerKeyBinding(PlayerAction.NEXT, keyNext),
            PlayerKeyBinding(PlayerAction.VOLUME_UP, keyVolUp), PlayerKeyBinding(PlayerAction.VOLUME_DOWN, keyVolDown),
            PlayerKeyBinding(PlayerAction.LYRICS, keyLyrics),
            PlayerKeyBinding(PlayerAction.HUD_CURSOR, keyCursor),
            PlayerKeyBinding(PlayerAction.BROWSER, keyBrowser),
        )
    }

    internal fun syncKeys() = FancyMusic.instance.platform.syncKeyBindings(keyBindings)

    internal fun bindKey(value: IntValue, code: Int) {
        value.setValue(allowedPlayerKey(code))
        syncKeys()
    }

    fun resetKeyBinding(value: IntValue) {
        val binding = keyBindings.firstOrNull { it.value === value } ?: return
        bindKey(value, binding.action.defaultKey)
    }

    /** 快捷键的显示名（没绑定返回空字符串）：播放栏的悬浮提示用 */
    fun hotkeyName(action: PlayerAction): String {
        val binding = keyBindings.firstOrNull { it.action == action } ?: return ""
        val value = allowedPlayerKey(binding.value.value)
        return if (value == Keys.NONE) "" else Keys.name(value).orEmpty()
    }

    private var wasDown = false

    internal fun browserKey(down: Boolean) {
        val platform = FancyMusic.instance.platform
        val wasHeld = hotkeyDown.put(keyBrowser, down) == true
        if (down && !wasHeld && (platform.inGame || platform.inMainMenu)) platform.openBrowserScreen()
    }

    /** 界面用打开键关闭时，消费这次按下，防止同一 tick 又从游戏里打开。 */
    fun consumeOpenKey() { wasDown = true }
    /** 每个快捷键上一刻是否按着（只在按下的瞬间触发一次） */
    private val hotkeyDown = HashMap<IntValue, Boolean>()

    private val hotkeys: List<Pair<IntValue, () -> Unit>> by lazy {
        listOf(
            keyPause to { MusicPlayer.togglePause() },
            keyPrev to { MusicPlayer.prev() },
            keyNext to { MusicPlayer.next() },
            keyVolUp to { changeVolume(0.05f) },
            keyVolDown to { changeVolume(-0.05f) },
            keyLyrics to { lyrics()?.toggleLyrics() },
        )
    }

    override fun onEnable() {
        updateRequestSettings()
        BilibiliRequests.loadFilters(hiddenViewers.value, restrictedViewers.value)
        NeteaseApi.ensureCookieFile()
        installShutdownSave()
    }

    override fun onDisable() {
        BilibiliRequests.disconnect()
        com.Lilith.FMusic.fancy.musicui.DanmakuImages.clear()
        focusPauseToken = null
        MusicPlayer.focusGain = 1f
        // 关闭模块不是"用户主动停止"，保留续播记录，下次打开模块 / 重启游戏还能接着放
        MusicPlayer.stop(clearResume = false)
    }

    /** 退出游戏时同步写一次续播进度（异步写入可能来不及落盘） */
    private fun installShutdownSave() {
        if (shutdownHookInstalled) return
        shutdownHookInstalled = true
        try {
            Runtime.getRuntime().addShutdownHook(Thread({
                try { MusicPlayer.saveResumeNow() } catch (_: Throwable) {}
            }, "FancyMusic-ResumeSave"))
        } catch (_: Throwable) {
        }
    }

    /** 进游戏后恢复上次的队列和进度（暂停在原处）；没有记录或播放器已经在用就不动 */
    private fun restoreResume() {
        if (!resumeSession.get()) return
        val state = MusicPlayer.state
        if (state != MusicPlayer.State.STOPPED && state != MusicPlayer.State.ERROR) return
        val session = ResumeStore.load() ?: return
        if (!MusicPlayer.restoreSession(session)) return
        val track = session.tracks[session.index]
        // 恢复的歌可能来自另一个音源：侧栏、歌单缓存都跟着切过去
        selectSource(track.source)
        com.Lilith.FMusic.fancy.FancyLogger.info("Resumed last session: {} ({} ms)", track.name, session.positionMs)
    }

    fun setVolume(v: Float) {
        volume.setValue(v)
    }

    /** 当前选择的音质（设置页和播放栏的音质徽章共用） */
    fun preferredQuality(): AudioQuality = AudioQuality.fromSetting(audioQuality.value)

    /** 网易云自己的六档音质（设置页和播放栏的音质徽章共用） */
    fun preferredNeteaseQuality(): NeteaseQuality = NeteaseQuality.fromSetting(neteaseQuality.value)

    /** 播放栏快速切换音质：写回设置并按新档位立刻重新加载当前歌曲 */
    fun selectQuality(quality: AudioQuality) {
        if (preferredQuality() == quality) return
        audioQuality.setValue(quality.ordinal)
        MusicPlayer.switchQuality(quality)
    }

    /** 播放栏快速切换网易云音质（六档）：写回设置并按新档位立刻重新加载当前歌曲 */
    fun selectNeteaseQuality(quality: NeteaseQuality) {
        if (preferredNeteaseQuality() == quality) return
        neteaseQuality.setValue(quality.ordinal)
        MusicPlayer.switchNeteaseQuality(quality)
    }

    private fun changeVolume(d: Float) {
        volume.setValue((volume.value + d).coerceIn(0f, 1f))
        MusicPlayer.volume = volume.value
        updatePlaybackFocus()
        MusicPlayer.fadeMs = trackFade.value
    }

    fun toggleShuffle() {
        shuffle.toggle()
        MusicPlayer.shuffle = shuffle.get()
    }

    fun toggleRepeatOne() {
        repeatOne.toggle()
        MusicPlayer.repeatOne = repeatOne.get()
    }

    /** 播放栏左边的播放模式按钮：顺序 → 单曲循环 → 随机 → 顺序（和网易云一样）。返回切到的模式名（界面提示用） */
    fun cyclePlayMode(): String {
        val next = when {
            shuffle.get() -> "Play in order"
            repeatOne.get() -> "Shuffle"
            else -> "Repeat one"
        }
        shuffle.set(next == "Shuffle")
        repeatOne.set(next == "Repeat one")
        MusicPlayer.shuffle = shuffle.get()
        MusicPlayer.repeatOne = repeatOne.get()
        return next
    }

    /** 播放器界面里按键时调用：是某个快捷键就执行并返回 true */
    fun handleHotkey(keyCode: Int): Boolean {
        if (allowedPlayerKey(keyCode) == Keys.NONE) return false
        val hit = hotkeys.firstOrNull { it.first.value == keyCode } ?: return false
        hit.second()
        return true
    }

    private fun lyrics(): LyricsModule? = try {
        FancyMusic.instance.moduleManager.get(LyricsModule::class.java)
    } catch (_: Exception) {
        null
    }

    private var tickCount = 0
    /** 进游戏后只尝试恢复一次续播（用户已经开始听了就不覆盖） */
    private var resumeAttempted = false
    private var shutdownHookInstalled = false

    /** 调试：把测房间用的射线画在世界里（绿 → 黄 → 橙 → 红 → 紫 = 第几次反弹，灰 = 射出去没碰到东西） */
    @EventHandler
    fun onWorldRender(e: WorldRenderEndEvent) {
        RoomAcoustics.debugRays = enabled && envAudio.get() && envRays.get()
        if (!RoomAcoustics.debugRays) return
        val segments = RoomAcoustics.rays
        if (segments.isEmpty()) return
        val gfx = FancyClient.gfx
        gfx.guarded {
            val world = gfx.world
            val pen = gfx.text
            world.begin()
            fun facing(rx: Double, ry: Double, rz: Double): FloatArray = floatArrayOf(
                Math.toDegrees(kotlin.math.atan2(-rx, rz)).toFloat(),
                Math.toDegrees(kotlin.math.atan2(-ry, kotlin.math.sqrt(rx * rx + rz * rz))).toFloat())
            // 碰到方块的点：一个朝向镜头的小 "+"
            fun mark(x: Double, y: Double, z: Double, argb: Int) {
                val rx = x - world.cameraX; val ry = y - world.cameraY; val rz = z - world.cameraZ
                val f = facing(rx, ry, rz)
                // 远近看起来差不多大
                world.push(rx, ry, rz, f[0], f[1], (0.0015 * kotlin.math.sqrt(rx * rx + ry * ry + rz * rz)).toFloat().coerceIn(0.004f, 0.03f))
                pen.pixelText("+", -pen.pixelWidth("+") / 2f + 0.5f, -4f, argb, false)
                world.pop()
            }
            // 一段线：在线段中点放一块朝向镜头的面，把 "-" 沿线段方向转过去、拉长到线段在这块面上的长度
            fun line(x1: Double, y1: Double, z1: Double, x2: Double, y2: Double, z2: Double, argb: Int) {
                val mx = (x1 + x2) / 2 - world.cameraX; val my = (y1 + y2) / 2 - world.cameraY; val mz = (z1 + z2) / 2 - world.cameraZ
                val dist = kotlin.math.sqrt(mx * mx + my * my + mz * mz)
                if (dist < 1e-3) return
                val vx = mx / dist; val vy = my / dist; val vz = mz / dist
                // 镜头看过去的右方向和下方向
                val rX = -vz; val rZ = vx
                val rLen = kotlin.math.sqrt(rX * rX + rZ * rZ).coerceAtLeast(1e-6)
                val rightX = rX / rLen; val rightZ = rZ / rLen
                // 上方向 = 右 × 视线
                val upX = -vy * rightZ; val upY = rightZ * vx - rightX * vz; val upZ = rightX * vy
                val dx = x2 - x1; val dy = y2 - y1; val dz = z2 - z1
                val along = dx * rightX + dz * rightZ
                val across = -(dx * upX + dy * upY + dz * upZ)
                val length = kotlin.math.sqrt(along * along + across * across)
                if (length < 1e-3) return
                val f = facing(mx, my, mz)
                world.push(mx, my, mz, f[0], f[1], 1f / 16f)
                pen.push()
                pen.rotate(Math.toDegrees(kotlin.math.atan2(across, along)).toFloat())
                // "-" 是 5 像素宽、1 像素高；线粗随距离变一点，远处也看得见
                pen.scale((length * 16 / 5).toFloat(), (0.4 + dist * 0.02).toFloat().coerceAtMost(1.5f))
                pen.pixelText("-", -2.5f, -4.5f, argb, false)
                pen.pop()
                world.pop()
            }
            var i = 0
            while (i + 6 < segments.size) {
                val bounce = segments[i + 6].toInt()
                val color = if (bounce < 0) 0x60A0A0A0 else RAY_COLORS[bounce.coerceAtMost(RAY_COLORS.size - 1)]
                val x1 = segments[i].toDouble(); val y1 = segments[i + 1].toDouble(); val z1 = segments[i + 2].toDouble()
                var x2 = segments[i + 3].toDouble(); var y2 = segments[i + 4].toDouble(); var z2 = segments[i + 5].toDouble()
                if (bounce < 0) {
                    // 射出去没碰到的只画前 6 格，不然满天都是线
                    val len = kotlin.math.sqrt((x2 - x1) * (x2 - x1) + (y2 - y1) * (y2 - y1) + (z2 - z1) * (z2 - z1))
                    if (len > 6) { val k = 6 / len; x2 = x1 + (x2 - x1) * k; y2 = y1 + (y2 - y1) * k; z2 = z1 + (z2 - z1) * k }
                }
                line(x1, y1, z1, x2, y2, z2, color)
                if (bounce >= 0) mark(x2, y2, z2, color or 0xFF000000.toInt())
                i += 7
            }
        }
    }

    @EventHandler
    fun onHud(e: HudRenderEvent) {
        renderListeningHud(hidden = false)
        if (!RoomAcoustics.debugRays) return
        val room = RoomAcoustics.room ?: return
        val lines = listOf(
            "Room: enclosure %.2f".format(room.enclosure),
            "Decay %.2fs  early %.0fms".format(room.decaySeconds, room.earlyDelayMs),
            "Absorption %.2f  pan %+.2f".format(room.absorption, room.pan),
        )
        FancyClient.gfx.guarded {
            val hud = FancyClient.gfx.hud
            hud.begin()
            lines.forEachIndexed { n, line -> hud.text(line, 4f, 60f + n * 10f, 0xFFFFFFFF.toInt(), true) }
            hud.end()
        }
    }

    internal val danmakuHud = DanmakuHud()

    internal fun renderListeningHud(hidden: Boolean) {
        if (!enabled) return
        com.Lilith.FMusic.fancy.music.AppleWebPlayer.tick()
        danmakuHud.render(this, hidden && !requestsWithF1.get())
        if (bilibiliHud.get() && (!hidden || requestsWithF1.get())) {
            requestHud.render(requestQueueRows.value)
        }
        val peer = com.Lilith.FMusic.fancy.rooms.ListeningClient.view?.target
            ?.takeIf { !it.room && MusicPlayer.listening && nearbyNotice.get() && (!hidden || nearbyWithF1.get()) }
            ?: return
        val gfx = FancyClient.gfx
        val platform = FancyClient.platform
        val scale = platform.guiScale.coerceAtLeast(1)
        val width = platform.windowWidth / scale
        val panel = (width - 16).coerceIn(0, 195)
        if (panel < 40) return
        val line = I18n.format("Listening nearby: %s", peer.peer.name)
        gfx.guarded {
            val hud = gfx.hud
            hud.begin()
            try {
                val box = nearbyAnchor.place(panel.toFloat(), 19f,
                    width.toFloat(), platform.windowHeight.toFloat() / scale, 5f, 24f)
                val x = box.x.toInt()
                val y = box.y.toInt()
                val font = net.minecraft.client.Minecraft.getMinecraft().fontRenderer
                hud.rect(x, y, x + panel, y + 19, 0xA0151720.toInt())
                hud.text(font.trimStringToWidth(line, panel - 12), x + 6f, y + 5f, 0xFFF2EEF4.toInt(), true)
            } finally {
                hud.end()
            }
        }
    }

    private var feedSession = 0L

    @EventHandler
    fun onTick(e: TickEvent) {
        // 即使播放器被关闭，也要初始化并保存界面语言。
        applyLanguage()
        val session = BilibiliRequests.live.session
        if (feedSession != session) {
            com.Lilith.FMusic.fancy.musicui.DanmakuImages.clear()
            feedSession = session
        }
        MusicSources.selected = MusicSource.values()[musicSource.value]
        com.Lilith.FMusic.fancy.music.MusicCache.configure(cacheDirectory.value)
        syncKeys()
        UpdateChecker.tick(checkUpdates.get())
        // 别的播放器：开关变了才启动 / 关掉后台读取
        SystemMedia.enabled = enabled && systemMedia.get()
        SystemMedia.offsetMs = systemMediaOffset.value.toLong()
        // 放歌时（包括显示着的别的播放器在放）原版背景音乐让路；停了、暂停了，原版照常放
        try {
            FancyMusic.instance.platform.holdVanillaMusic(enabled && MusicPlayer.shownState == MusicPlayer.State.PLAYING)
        } catch (_: Throwable) {}
        if (!enabled) return
        // 歌词模块一直开着（显示与否由 3D lyrics 控制）；等配置读回之后再检查
        if (++tickCount > 5) lyrics()?.let { if (!it.enabled) it.enabled = true }
        MusicPlayer.volume = volume.value
        MusicPlayer.configureOutput(audioOutput.value, audioDevice.value)
        // 设置页改了音质也要立即生效（和播放栏的音质徽章走同一条路：按新档位重载当前歌曲）
        val selectedQuality = AudioQuality.fromSetting(audioQuality.value)
        if (MusicPlayer.quality != selectedQuality) MusicPlayer.switchQuality(selectedQuality)
        val selectedNeteaseQuality = NeteaseQuality.fromSetting(neteaseQuality.value)
        if (MusicPlayer.neteaseQuality != selectedNeteaseQuality) MusicPlayer.switchNeteaseQuality(selectedNeteaseQuality)
        MusicPlayer.prefetchEnabled = prefetchNext.get()
        MusicPlayer.audioBufferMs = audioBuffer.value.toInt()
        ResumeStore.enabled = enabled && resumeSession.get()
        MusicPlayer.shuffle = shuffle.get()

        MusicPlayer.repeatOne = repeatOne.get()

        MusicPlayer.normalize = normalize.get()
        MusicPlayer.tickRequests()

        // 环境音效：设置和玩家周围的环境交给解码线程
        val envOn = envAudio.get()
        EnvironmentAudio.enabled = envOn
        EnvironmentAudio.rain = envRain.get()
        EnvironmentAudio.strength = envStrength.value
        // 房间回声：只在放歌时测（要发射线读方块）
        RoomAcoustics.tick(FancyMusic.instance.platform, envOn && MusicPlayer.state == MusicPlayer.State.PLAYING)
        // 采样玩家周围的环境（闭塞度 / 水下 / 天空 / 下雨）要读几十上百次方块，
        // 每次 tick 都算一遍纯属浪费——环境音效关着的时候干脆不采样，
        // 传 null 进去让 EnvironmentAudio 把目标值归零（process() 随后会直接早退）。
        EnvironmentAudio.update(if (envOn) try { FancyMusic.instance.platform.environment } catch (_: Exception) { null } else null, RoomAcoustics.room)

        // 续播：等配置读回、模块启用后尝试恢复一次；已经在放歌就不覆盖
        if (!resumeAttempted && tickCount > 10) {
            resumeAttempted = true
            restoreResume()
        }
        // 播放中每 10 秒把进度写一次（换歌 / 暂停 / 拖动时另有即时写入）
        if (tickCount % 20 == 0) com.Lilith.FMusic.fancy.fanqie.Fanqie.tick()
        if (tickCount % 60 == 0) runCatching { com.Lilith.FMusic.fancy.fanqie.FanqieShelf.checkpoint() }
            .onFailure { com.Lilith.FMusic.fancy.FancyLogger.warn("Fanqie checkpoint failed", it) }
        if (ResumeStore.enabled && MusicPlayer.state == MusicPlayer.State.PLAYING && tickCount % 200 == 0) {
            MusicPlayer.checkpointResume()
        }

        // 打开键额外支持主菜单；其他播放快捷键仍只在世界内响应。
        val platform = FancyMusic.instance.platform
        val inGame = platform.inGame
        val down = openKey.value != Keys.NONE && try { platform.isKeyDown(openKey.value) } catch (_: Exception) { false }
        val open = down && !wasDown && (inGame || platform.inMainMenu)
        wasDown = down
        if (open) platform.openMusicScreen()
        browserKey(keyBrowser.value != Keys.NONE && platform.isKeyDown(keyBrowser.value))

        for ((key, action) in hotkeys) {
            val code = key.value
            val now = code != Keys.NONE && try { platform.isKeyDown(code) } catch (_: Exception) { false }
            if (now && hotkeyDown[key] != true && inGame) action()
            hotkeyDown[key] = now
        }
    }

    @ModuleValue("Live chat HUD", "Show recent messages while connected")
    internal val chatHud = BooleanValue(true)

    @ModuleValue("Scrolling chat", "Move chat across the top of the game")
    internal val scrollingChat = BooleanValue(false)

    @ModuleValue("Chat rows", "Maximum visible rows in the chat panel")
    internal val chatRows = IntValue(3, 12, 7)

    @ModuleValue("Chat background", "Opacity of the live chat panel")
    internal val chatOpacity = FloatValue(0.1f, 1f, 0.62f, 2)

    @ModuleValue("Chat X", "Horizontal position of the chat panel")
    internal val chatX = FloatValue(0f, 1f, 0.985f, 3)

    @ModuleValue("Chat Y", "Vertical position of the chat panel")
    internal val chatY = FloatValue(0f, 1f, 0.48f, 3)

    internal val chatAnchor = com.Lilith.FMusic.fancy.mc1710.HudAnchor(chatX, chatY)

    @ModuleValue internal val hiddenViewers = TextValue()
    @ModuleValue internal val restrictedViewers = TextValue()

    @ModuleValue("Scrolling lanes", "Number of rows for moving messages")
    internal val chatLanes = IntValue(1, 8, 4)

    @ModuleValue("Crossing time", "Seconds to cross the screen")
    internal val chatSeconds = IntValue(4, 15, 8)

    @ModuleValue("Command prefixes")
    internal val requestPrefixes = TextValue(RequestCommand.DEFAULT)

    @ModuleValue("Command suffix")
    internal val requestSuffix = TextValue()

    @ModuleValue("Auto-queue first result", "Queue the first match automatically. Turn off to choose between versions.")
    internal val autoQueueRequests = BooleanValue(true)

    internal fun updateRequestSettings() =
        BilibiliRequests.configure(requestPrefixes.value, requestSuffix.value, autoQueueRequests.get())

    @ModuleValue("Bilibili request HUD", "Show the live request queue on screen")
    internal val bilibiliHud = BooleanValue(false)

    @ModuleValue("Background playback", "How music behaves when the game is paused or in the background")
    private val playbackFocus = IntValue(0, 2, 0)

    @ModuleValue("Background volume", "Relative volume when background playback is set to lower volume")
    private val backgroundGain = FloatValue(0f, 1f, 0.25f, 2)

    @ModuleValue("Track edge fade", "Fade in at playback start and fade out at the end of the track (ms)")
    private val trackFade = IntValue(0, 1200, 0)

    private var focusPauseToken: Int? = null

    private fun updatePlaybackFocus() {
        val mc = net.minecraft.client.Minecraft.getMinecraft()
        val background = mc.isGamePaused || !org.lwjgl.opengl.Display.isActive()
        val target = if (background && playbackFocus.value == 2) backgroundGain.value else 1f
        val old = MusicPlayer.focusGain
        MusicPlayer.focusGain = if (kotlin.math.abs(target - old) < 0.005f) target else old + (target - old) * 0.25f
        if (background && playbackFocus.value == 1) {
            if (!MusicPlayer.isPausedForListening(focusPauseToken)) focusPauseToken = MusicPlayer.pauseForListening()
        } else {
            MusicPlayer.resumeAfterListening(focusPauseToken)
            focusPauseToken = null
        }
    }

    @ModuleValue("Requests with F1", "Keep the request HUD visible when the vanilla HUD is hidden")
    private val requestsWithF1 = BooleanValue(false)

    @ModuleValue("Nearby listening hint", "Show which nearby player you are following")
    private val nearbyNotice = BooleanValue(true)

    @ModuleValue("Nearby hint with F1", "Keep the nearby listening hint visible when the vanilla HUD is hidden")
    private val nearbyWithF1 = BooleanValue(false)

    @ModuleValue("Live room number", "The Bilibili live room used for local requests")
    internal val bilibiliRoom = com.Lilith.FMusic.fancy.module.values.TextValue()

    @ModuleValue("Share nearby", "Share your current song with players near you")
    internal val shareNearby = BooleanValue(false)

    @ModuleValue("Hear nearby", "Hear songs from nearby players in the same dimension")
    internal val hearNearby = BooleanValue(false)

    @ModuleValue("Share to listening room", "Let the other members of your current room follow your song")
    internal val shareRoom = BooleanValue(true)

    @ModuleValue("Hear listening room", "Follow the room speaker regardless of dimension")
    internal val hearRoom = BooleanValue(true)

    @ModuleValue("Listening room pauses local playback", "Resume your personal music after leaving the room")
    internal val roomTakeover = BooleanValue(true)
}

/** 调试射线的颜色：第 0~4 次反弹 */
private val RAY_COLORS = intArrayOf(0xC055FF55.toInt(), 0xC0FFFF55.toInt(), 0xC0FFAA33.toInt(), 0xC0FF5555.toInt(), 0xC0CC66FF.toInt())
