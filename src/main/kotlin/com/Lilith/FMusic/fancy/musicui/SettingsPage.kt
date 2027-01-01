package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.module.Module
import com.Lilith.FMusic.fancy.module.impls.music.DynamicIslandModule
import com.Lilith.FMusic.fancy.module.impls.music.LyricsModule
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.module.impls.music.SongCardModule
import com.Lilith.FMusic.fancy.module.values.BooleanValue
import com.Lilith.FMusic.fancy.module.values.ColorValue
import com.Lilith.FMusic.fancy.module.values.FloatValue
import com.Lilith.FMusic.fancy.module.values.IntValue
import com.Lilith.FMusic.fancy.module.values.TextValue
import com.Lilith.FMusic.fancy.music.LyricFonts
import com.Lilith.FMusic.fancy.module.values.ModuleValue
import com.Lilith.FMusic.fancy.music.MusicScreen
import com.Lilith.FMusic.fancy.music.MusicCache
import com.Lilith.FMusic.fancy.music.AudioOutputDevices
import com.Lilith.FMusic.fancy.music.NativeAudioDevices
import com.Lilith.FMusic.fancy.music.MusicPlayer
import com.Lilith.FMusic.fancy.music.JniAudioLibrary
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.platform.allowedPlayerKey
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.update.UpdateChecker
import com.Lilith.FMusic.fancy.utils.Color
import com.Lilith.FMusic.fancy.music.PlayerAppearance

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 设置页（侧栏齿轮）：按用途分类，每个标签是若干分组卡片，两列瀑布流排开。
 * 直接读写各模块的 @ModuleValue，改了立刻生效，ConfigManager 会自动存盘。
 */
internal class SettingsPage(private val screen: MusicScreen, private val module: NeteaseMusicModule) {
    private val ui = screen.ui

    private enum class Ctl { TOGGLE, SLIDER, KEY, LANGUAGE, APPEARANCE, COLOR, FONT, CHOICE, AUDIO_MODE, AUDIO_DEVICE, CACHE }

    /** scale：显示值 = 实际值 × scale（百分比的选项是 100），手动输入时按显示值换算回去 */
    private class Row(
        val label: String, val desc: String, val value: Any, val ctl: Ctl,
        val dep: BooleanValue?, val fmt: (Any) -> String, val scale: Float = 1f, val key: String = "",
    )

    /** owner：所属模块（模块关掉时整组变暗）；toggle：组标题右边显示模块总开关 */
    private class Group(val title: String, val sub: String, val owner: Module, val toggle: Boolean, val rows: List<Row>)

    /** 用 ◀ ▶ 切换的选项：设置名 → 每个值的显示名（从最小值开始） */
    private val choiceLabels = mapOf(
        "playbackFocus" to listOf("Keep playing", "Pause and resume", "Lower volume"),
        "lyricColors" to listOf("Custom color", "Cover color", "Cover gradient", "Rainbow"),
        "cockpitStyle" to listOf("Lyric panel", "Perspective side display"),
        "cockpitSide" to listOf("Left", "Right"),
        "cockpitColors" to listOf("Cover color", "Custom color", "Cover gradient", "Rainbow", "Aurora"),
        "audioQuality" to com.Lilith.FMusic.fancy.music.AudioQuality.values().map { it.label },
        "neteaseQuality" to com.Lilith.FMusic.fancy.music.NeteaseQuality.values().map { it.label },
    )

    private data class AudioDropdownOption(val label: String, val value: String, val enabled: Boolean = true)
    private var openAudioDropdown: String? = null
    private var audioDropdownAnchor = LayoutBounds()
    private var audioDropdownOptions: List<AudioDropdownOption> = emptyList()
    private var audioDropdownValue = ""
    private var audioDropdownViewport = LayoutBounds()
    private var audioDropdownScroll = 0f
    private val audioDropdownHits = mutableListOf<LayoutBounds>()

    /** 显示成百分比的选项 */
    private val percentKeys = setOf("requestQueueScale", "chatX", "chatY", "chatOpacity", "backgroundGain", "volume", "envStrength", "glowRadius", "posX", "posY", "cockpitTint", "cockpitX", "cockpitY", "lightBackgroundBrightness")

    private val tabs: List<List<Group>> by lazy { buildSettings() }
    private val audioModeSetting: IntValue by lazy { fieldsOf(module).getValue("audioOutput").second as IntValue }
    private val audioDeviceSetting: TextValue by lazy { fieldsOf(module).getValue("audioDevice").second as TextValue }
    private var captureAudioMode: Int? = null
    private var captureLanguage: Int? = null
    val captureAppearanceButtons = mutableMapOf<PlayerAppearance, LayoutBounds>()
    var captureBrightnessTrack: LayoutBounds? = null
        private set
    private val shownAudioMode: Int get() = captureAudioMode ?: audioModeSetting.value
    private val tabLabels = listOf("Lyrics", "Player", "HUD", "Live", "Hotkeys", "System")
    private val search = TextField(ui, 128, fontSize = 11f)
    private var searchFocused = false
    private var searchRect = LayoutBounds()
    private var searchResults: List<Group> = emptyList()

    /** 本帧画了设置列表的区域（滚轮用），没画就是空的 */
    var area = LayoutBounds()
    // 平滑滚动（逻辑像素）
    private var target = 0f
    private var pos = 0f
    private var maxScroll = 0f

    // 滑条拖动
    private var dragValue: Any? = null
    private var dragTrack = LayoutBounds()

    // 点数值手动输入
    private var editRow: Row? = null
    private val cachePath = TextField(ui, 4096, fontSize = 10f)
    private val number = TextField(ui, 10, fontSize = 11f, transform = { value ->
        value.trim().takeIf { it.all { c -> c.isDigit() || c in ".,-" } }.orEmpty()
    })
    private var editRect = LayoutBounds()
    private var clearCacheUntil = 0L
    private var clearCacheDirectory = ""

    // 正在录快捷键的那一项，以及本帧所有快捷键按钮的区域（点别处就取消录制）
    var bindingKey: IntValue? = null
    private val keyButtons = mutableListOf<LayoutBounds>()
    private val keyResetButtons = mutableListOf<Hit>()

    val editing: Boolean get() = editRow != null || hexEditing || searchFocused
    val capturingKey: Boolean get() = bindingKey != null

    // ---------------------------------------------------------------- 取色器（颜色选项点开后的小面板）

    /** 正在改的颜色；null = 没打开 */
    private var picker: ColorValue? = null
    /** 这个颜色那一行在屏幕上的位置（面板贴着它弹出来） */
    private var pickerAnchor = LayoutBounds()
    /** 色相 0..360、饱和度 0..1、亮度 0..1 */
    private var pickH = 0f
    private var pickS = 0f
    private var pickV = 1f
    /** 正在拖哪一条：0 没有，1 色相，2 饱和度，3 亮度 */
    private var pickerDrag = 0
    private val pickerBars = arrayOf(LayoutBounds(), LayoutBounds(), LayoutBounds())
    /** 本帧取色器（和颜色那一行）占的点击区域：点到这些以外的地方就收起面板 */
    private val pickerHits = mutableListOf<LayoutBounds>()
    private var hexEditing = false
    private val hex = TextField(ui, 6, fontSize = 11f, transform = { value ->
        value.trim().removePrefix("#").uppercase().takeIf { it.all { c -> c in '0'..'9' || c in 'A'..'F' } }.orEmpty()
    })
    private val presets = intArrayOf(0xF7E1D7, 0xFFFFFF, 0xFFB3C8, 0xFF5C8A, 0xFFD27A, 0xA8E6CF, 0x8EC5FF, 0xC5A3FF)

    private var copiedAt = 0L

    // 标签切换：红色选中块的位置（会被拉长一点，像液体）、内容过渡的进度、从哪个标签切过来、旧标签的滚动位置
    private val tabPill = Spring(300f, 23f, ScreenState.settingsTab.toFloat())
    private val tabFade = Spring(210f, 24f, 1f)
    private var tabFrom = -1
    private var tabFromPos = 0f

    /** 每个设置项的亮度（变暗 / 变亮的渐变） */
    private val rowFade = HashMap<Row, Spring>()
    /** 语言：红色选中块的位置 */
    private val langPill = HashMap<IntValue, Spring>()

    // ---------------------------------------------------------------- 每帧

    fun tick() {
        pos = ui.approach(pos, target, 70f)
        // 滑条：按住拖动
        if (dragValue != null) {
            if (FancyClient.platform.isMouseDown(0)) applyDrag() else dragValue = null
        }
        if (pickerDrag != 0) {
            if (FancyClient.platform.isMouseDown(0)) dragPicker() else pickerDrag = 0
        }
    }

    fun beginFrame() {
        captureBrightnessTrack = null
        pickerHits.clear()
        keyButtons.clear()
        keyResetButtons.clear()
        audioDropdownHits.clear()
        audioDropdownAnchor = LayoutBounds()
    }

    fun resetScroll() {
        target = 0f
        pos = 0f
    }

    fun scroll(wheel: Int) {
        if (openAudioDropdown != null && audioDropdownViewport.contains(ui.mx, ui.my)) {
            val total = audioDropdownOptions.size * 26f
            val maxDropdownScroll = max(0f, total - audioDropdownViewport.height)
            audioDropdownScroll = (audioDropdownScroll + (if (wheel > 0) -52f else 52f)).coerceIn(0f, maxDropdownScroll)
            return
        }
        target = (target + (if (wheel > 0) -60f else 60f) * (if (FancyClient.platform.ctrlDown) 4f else 1f)).coerceIn(0f, maxScroll)
    }

    fun stopDrag() {
        dragValue = null
    }

    // ---------------------------------------------------------------- 数值输入

    private fun numberText(r: Row): String = when (val v = r.value) {
        is TextValue -> if (r.ctl == Ctl.CACHE) try { MusicCache.directoryText(v.value) } catch (_: Exception) { v.value } else v.value
        is IntValue -> (v.value * r.scale).roundToInt().toString()
        is FloatValue -> {
            val x = v.value * r.scale
            if (r.scale != 1f || v.decimals == 0) x.roundToInt().toString() else "%.${v.decimals}f".format(x)
        }
        else -> ""
    }

    private fun startEdit(r: Row) {
        if (editRow === r) return
        commitEdit()
        editRow = r
        if (r.ctl == Ctl.CACHE) {
            clearCacheUntil = 0L
            cachePath.reset(numberText(r))
        } else {
            number.reset(numberText(r))
            number.selectAll()
        }
        screen.blurTextFields()
        bindingKey = null
    }

    /** 输入的数字写回去（超出范围的自动夹到范围内，乱输的忽略） */
    fun commitEdit() {
        val r = editRow ?: return
        editRow = null
        if (r.ctl == Ctl.CACHE) {
            cachePath.cancel()
            val input = cachePath.text.trim().removeSurrounding("\"")
            val value = try { if (input.isEmpty()) "" else MusicCache.directoryText(input) } catch (_: Exception) {
                Library.showStatus(I18n.text("Invalid cache directory"))
                return
            }
            (r.value as TextValue).value = value
            clearCacheUntil = 0L
            MusicCache.configure(value)
            return
        }
        number.cancel()
        val n = number.text.trim().replace(',', '.').toFloatOrNull() ?: return
        when (val v = r.value) {
            is IntValue -> v.setValue((n / r.scale).roundToInt())
            is FloatValue -> v.setValue(n / r.scale)
        }
    }

    /** 点到别处时：收起快捷键录制和数值输入 */
    fun onClickElsewhere(hit: Hit?) {
        if (hit?.first !== searchRect) blurSearch()
        if (openAudioDropdown != null && (hit == null || audioDropdownHits.none { it === hit.first })) closeAudioDropdown()
        if (picker != null && (hit == null || pickerHits.none { it === hit.first })) closePicker()
        if (bindingKey != null && (hit == null || hit.first !in keyButtons)) bindingKey = null
        if (editRow != null && (hit == null || hit.first != editRect.intersect(area))) commitEdit()
    }

    // ---------------------------------------------------------------- 选项列表

    private fun fieldsOf(m: Module): LinkedHashMap<String, Pair<ModuleValue, Any>> {
        val out = LinkedHashMap<String, Pair<ModuleValue, Any>>()
        for (f in m.javaClass.declaredFields) {
            val ann = f.getAnnotation(ModuleValue::class.java) ?: continue
            // 播放器窗口的位置和大小（windowX/windowY/windowW/windowH）是拖窗口边缘改的，设置页里不显示。
            // 上游是在 take 之前逐个 remove 掉；这里按前缀统一跳过，省得以后再加字段时漏一个、
            // 让它掉进"其它 / Hotkeys"组里变成 4 个没意义的滑块。
            // HUD anchors are changed by dragging the visible card.
            if (f.name.startsWith("window") || ann.name.isEmpty() && (f.name.startsWith("hud") || f.name.startsWith("browser"))) continue
            f.isAccessible = true
            val v = f.get(m) ?: continue
            out[f.name] = ann to v
        }
        return out
    }

    private fun fmtValue(v: Any): String = when (v) {
        is IntValue -> v.value.toString()
        is FloatValue -> "%.${v.decimals}f".format(v.value)
        else -> ""
    }

    private fun percent(v: Any): String = "${((v as FloatValue).value * 100f).roundToInt()}%"

    private fun buildSettings(): List<List<Group>> {
        val mm = FancyMusic.instance.moduleManager

        /** 一个模块的设置；take(...) 按名字取出若干行，剩下的最后放进 "Other" */
        class Src(val m: Module, val deps: Map<String, String> = emptyMap(), val fmts: Map<String, (Any) -> String> = emptyMap()) {
            val all = fieldsOf(m)
            val left = LinkedHashMap(all)
            fun take(names: List<String>? = null): List<Row> = (names ?: left.keys.toList()).mapNotNull { k ->
                val (ann, v) = left.remove(k) ?: return@mapNotNull null
                val ctl = when {
                    k == "cacheDirectory" -> Ctl.CACHE
                    k == "language" -> Ctl.LANGUAGE
                    k == "playerAppearance" -> Ctl.APPEARANCE
                    k == "lyricFont" -> Ctl.FONT
                    k == "audioOutput" -> Ctl.AUDIO_MODE
                    k == "audioDevice" -> Ctl.AUDIO_DEVICE
                    k in choiceLabels -> Ctl.CHOICE
                    v is BooleanValue -> Ctl.TOGGLE
                    k == "openKey" || (k.startsWith("key") && v is IntValue) -> Ctl.KEY
                    v is ColorValue -> Ctl.COLOR
                    v is IntValue || v is FloatValue -> Ctl.SLIDER
                    else -> return@mapNotNull null
                }
                val dep = deps[k]?.let { all[it]?.second as? BooleanValue }
                // 歌词字体这一行同时管"平滑字体"开关（像素字体 = 关）
                val value = if (ctl == Ctl.FONT) FontChoice(v as TextValue, all.getValue("smoothFont").second as BooleanValue) else v
                Row(ann.name.ifEmpty { k }, ann.desc, value, ctl, dep, fmts[k] ?: ::fmtValue, if (k in percentKeys) 100f else 1f, k)
            }
        }

        val ly = Src(
            mm.get(LyricsModule::class.java),
            deps = mapOf(
                "distance" to "worldMode", "facePlayer" to "worldMode", "keepAway" to "worldMode", "stayOnScreen" to "worldMode", "aboveGround" to "worldMode", "spread" to "worldMode",
                "glowNightOnly" to "glow", "glowStrength" to "glow", "glowRadius" to "glow", "customGlow" to "glow", "glowColor" to "customGlow",
                "cockpitStyle" to "cockpit", "cockpitSide" to "cockpit", "cockpitColors" to "cockpit",
                "cockpitTint" to "cockpit", "cockpitGlass" to "cockpit", "cockpitInertia" to "cockpit",
                "wiggleFps" to "wiggle", "wiggleAmount" to "wiggle",
                "flashSize" to "textFlash",
                "danceAuto" to "dance", "danceTap" to "dance", "danceSpin" to "dance", "danceAmount" to "dance", "danceOffset" to "dance",
                "danceSpinSpeed" to "danceSpin",
                "translationColor" to "translation", "translationAnimation" to "translation", "translationWiggle" to "translation",
            ),
            fmts = mapOf(
                "spread" to { v: Any -> "${(v as FloatValue).value.roundToInt()}°" },
                "glowRadius" to ::percent,
                "cockpitTint" to ::percent, "cockpitX" to ::percent, "cockpitY" to ::percent,
                "danceSpinSpeed" to { v: Any -> "%.2f×".format((v as FloatValue).value) },
                "danceOffset" to { v: Any -> "${(v as IntValue).value} ms" },
            ),
        )
        ly.left.remove("smoothFont")   // 合进了"歌词字体"那一行
        val lyrics = mutableListOf(
            Group("Appearance", "Font and colors", ly.m, false, ly.take(listOf("worldMode", "worldLines", "scale", "lyricFont", "lyricColors", "textColor", "rainbowSpeed", "splitLines", "lyricsWithF1"))),
            Group("Wall lyrics", "Block surface projection", ly.m, false, ly.take(listOf("wallMode", "wallRange", "wallHistory", "wallScale", "wallGlow"))),
            Group("Cockpit lyrics", "Synced lyric HUD", ly.m, false, ly.take(listOf("cockpit", "cockpitStyle",
                "cockpitSide", "cockpitGlass", "cockpitInertia", "cockpitColors", "cockpitTint", "cockpitColor",
                "cockpitMouse", "cockpitLines", "cockpitX", "cockpitY"))),
            Group("Position", "Where the lyrics float", ly.m, false, ly.take(listOf("distance", "facePlayer", "keepAway", "stayOnScreen", "aboveGround", "spread"))),
            Group("Translation", "Under each line", ly.m, false, ly.take(listOf("translation", "translationColor", "translationAnimation", "translationWiggle"))),
            Group("Glow", "Deep Glow", ly.m, false, ly.take(listOf("glow", "glowNightOnly", "customGlow", "glowColor", "glowStrength", "glowRadius"))),
            Group("Motion", "Animation", ly.m, false, ly.take(listOf("wiggle", "wiggleFps", "wiggleAmount", "textFlash", "wordPop", "flashSize"))),
            Group("Dance", "Mobs on the beat", ly.m, false, ly.take(listOf("dance", "danceAuto", "danceTap", "danceSpin", "danceSpinSpeed", "danceAmount", "danceOffset", "danceRange"))),
        )
        // 左上角的原版风格"正在播放"和 Song card 是同一类东西，放到 Music & HUD 里
        val nowPlaying = Group("Song info", "Top left, classic style", ly.m, false, ly.take(listOf("nowPlaying", "showCover")))
        ly.take().let { if (it.isNotEmpty()) lyrics += Group("Other", "More", ly.m, false, it) }

        val player = Src(module,
            deps = mapOf("requestQueueScale" to "bilibiliHud", "requestQueueRows" to "bilibiliHud",
                "chatRows" to "chatHud", "chatX" to "chatHud", "chatY" to "chatHud",
                "chatOpacity" to "chatHud", "chatLanes" to "scrollingChat", "chatSeconds" to "scrollingChat",
                "envRain" to "envAudio", "envStrength" to "envAudio", "envRays" to "envAudio", "systemMediaOffset" to "systemMedia"),
            fmts = mapOf(
                "requestQueueScale" to ::percent, "chatX" to ::percent, "chatY" to ::percent, "chatOpacity" to ::percent,
                "backgroundGain" to ::percent, "chatSeconds" to { v -> "${(v as IntValue).value} s" },
                "trackFade" to { v -> "${(v as IntValue).value} ms" },
                "volume" to ::percent,
                "lightBackgroundBrightness" to ::percent,
                "envStrength" to ::percent,
                "systemMediaOffset" to { v: Any -> "${(v as IntValue).value} ms" },
                "audioBuffer" to { v: Any -> "${(v as FloatValue).value.roundToInt()} ms" },
            ))
        player.left.remove("shuffle")   // 随机播放用播放栏上的按钮就够了，设置页不再显示（状态照样保存）
        player.left.remove("repeatOne") // 单曲循环同样通过播放栏控制
        player.left.remove("musicSource") // 音源通过侧栏切换。
        val card = Src(mm.get(SongCardModule::class.java), fmts = mapOf("posX" to ::percent, "posY" to ::percent))
        val island = Src(mm.get(DynamicIslandModule::class.java), fmts = mapOf("notifyTime" to { v: Any -> "%.1f s".format((v as FloatValue).value) }))
        // 先取走，免得落进下面的 Hotkeys 组
        val updates = player.take(listOf("checkUpdates"))
        val multiplayer = player.take(listOf("shareNearby", "hearNearby", "shareRoom", "hearRoom", "roomTakeover", "nearbyNotice", "nearbyWithF1"))
        val requests = player.take(listOf("autoQueueRequests", "bilibiliHud", "requestQueueScale", "requestQueueRows", "requestsWithF1"))
        player.take(listOf("bilibiliRoom", "requestPrefixes", "requestSuffix"))
        val cacheSettings = player.take(listOf("cacheDirectory"))
        val environment = player.take(listOf("envAudio", "envRain", "envStrength", "envRays"))
        // 别的播放器只在 Windows 10+ 读得到，其它系统不显示
        val otherPlayers = player.take(listOf("systemMedia", "systemMediaOffset"))
            .takeIf { com.Lilith.FMusic.fancy.music.SystemMedia.supported }
        val music = listOf(
            Group("Player", "Playback", player.m, false, player.take(listOf("playerAppearance", "lightBackgroundBrightness", "volume", "normalize", "audioQuality", "neteaseQuality", "audioOutput", "audioDevice", "language"))),
            Group("Playback continuity", "Resume, prefetch and buffering", player.m, false, player.take(listOf("resumeSession", "prefetchNext", "audioBuffer"))),
            Group("Background playback", "Playback", player.m, false, player.take(listOf("playbackFocus", "backgroundGain", "trackFade"))),
            Group("Environment audio", "Sound around you", player.m, false, environment),
        ) + listOfNotNull(otherPlayers?.let { Group("Other players", "Windows media", player.m, false, it) })
        val hud = listOf(
            Group("Song card", "Overlay", card.m, true, card.take()),
            nowPlaying,
            Group("Dynamic Island", "Overlay", island.m, true, island.take()),
        )
        val live = listOf(
            Group("Live chat HUD", "Bilibili requests", player.m, false,
                player.take(listOf("chatHud", "chatRows", "chatOpacity", "chatX", "chatY"))),
            Group("Scrolling chat", "Bilibili requests", player.m, false,
                player.take(listOf("scrollingChat", "chatLanes", "chatSeconds"))),
            Group("Request queue", "Bilibili requests", player.m, false, requests),
            Group("Listening rooms", "Multiplayer sharing", player.m, false, multiplayer),
        )
        val keys = listOf(
            Group("Panels and HUD", "Synced with Minecraft controls", player.m, false,
                player.take(listOf("openKey", "keyBrowser", "keyCursor", "keyLyrics"))),
            Group("Playback", "Synced with Minecraft controls", player.m, false,
                player.take(listOf("keyPause", "keyPrev", "keyNext", "keyVolUp", "keyVolDown"))),
        )
        val system = mutableListOf(
            Group("Audio cache", "Disk storage", player.m, false, cacheSettings),
            Group("Credential storage", "Login data", player.m, false, player.take(listOf("credentialsInConfig"))),
            Group("Updates", "GitHub releases", player.m, false, updates),
        )
        player.take().let { if (it.isNotEmpty()) system += Group("Other", "More", player.m, false, it) }
        return listOf(lyrics, music, hud, live, keys, system)
    }

    // ---------------------------------------------------------------- 绘制

    fun draw(page: LayoutBounds) {
        ui.headerAnim {
            ui.text(I18n.text("Settings"), page.x, page.y, 22f, ui.colors.text, Theme.FONT_DISPLAY)
            ui.text(I18n.text("Changes apply instantly and are saved automatically"), page.x, page.y + 30f, 11f, ui.colors.secondary, Theme.FONT_SEMIBOLD)
            drawTabs(page)
        }

        var top = page.y + 54f
        val export = LayoutBounds(page.right - 108f, top, 96f, 30f)
        val openDebug = screen.settingsDebugAction
        val separateDebugRow = openDebug != null && page.width < 400f
        val debug = LayoutBounds(if (separateDebugRow) export.x else export.x - 104f,
            if (separateDebugRow) top + 36f else top, 96f, 30f)
        val searchRight = if (openDebug != null && !separateDebugRow) debug.x else export.x
        drawSearch(LayoutBounds(page.x, top, searchRight - page.x - 10f, 30f))
        ui.card(export, if (ui.hover(export)) ui.colors.hover else ui.colors.card, 8f)
        val label = I18n.text("Export settings")
        ui.text(label, export.x + (export.width - ui.width(label, 11f)) / 2f, export.y + 9f, 11f, ui.colors.text)
        ui.hits += export to {
            val path = runCatching { FancyMusic.instance.configManager.exportSettings() }.getOrNull()
            if (path != null) FancyClient.platform.clipboard = path.toAbsolutePath().toString()
            Library.showTemporaryStatus(I18n.text(if (path != null) "Export saved and path copied" else "Could not export settings"), 4000)
        }
        openDebug?.let { open ->
            ui.card(debug, if (ui.hover(debug)) ui.colors.hover else ui.colors.card, 8f)
            val title = I18n.text("Debug mode")
            ui.text(title, debug.x + (debug.width - ui.width(title, 11f)) / 2f, debug.y + 9f, 11f, ui.colors.text)
            ui.hits += debug to { commitEdit(); stopDrag(); open() }
        }
        top += if (separateDebugRow) 76f else 40f
        // 有新版本时在最上面常驻一条（设置里关掉"检查更新"就不显示）
        val update = UpdateChecker.available?.takeIf { module.checkUpdates.get() }
        if (update != null) {
            drawUpdate(LayoutBounds(page.x, top, page.width - 12f, 40f), update)
            top += 50f
        }
        val view = LayoutBounds(page.x, top, page.width, page.bottom - top)
        area = view
        val tab = ScreenState.settingsTab.coerceIn(0, tabs.size - 1)
        val searching = search.text.isNotBlank()
        val groups = if (searching) searchResults else tabs[tab]
        val contentH = layoutHeight(groups, view)
        maxScroll = max(0f, contentH + ui.bottomInset - view.height)
        target = target.coerceIn(0f, maxScroll)
        pos = pos.coerceIn(0f, maxScroll)

        // 切标签：旧内容往一边滑走淡出，新内容从另一边滑进来淡入（弹簧，略带回弹）
        val t = tabFade.tick(1f)
        val from = tabFrom
        ui.beginClip(view)
        if (searching) {
            tabFrom = -1
            if (groups.isEmpty()) {
                ui.text(I18n.text("No matching settings"), view.x + 12f, view.y + 14f, 12f, ui.colors.secondary)
            } else {
                drawTab(groups, view, pos, animate = false)
            }
        } else if (from >= 0 && from != tab && t < 0.999f) {
            val dir = if (tab > from) 1f else -1f
            val out = (1f - t * 1.6f).coerceIn(0f, 1f)
            if (out > 0.01f) {
                // 旧内容只是画出来，点击区域不保留
                val keep = ui.hits.size
                ui.shifted(-dir * 36f * t.coerceIn(0f, 1f), 0f, out) { drawTab(tabs[from], view, tabFromPos, animate = false) }
                while (ui.hits.size > keep) ui.hits.removeAt(ui.hits.size - 1)
            }
            ui.shifted(dir * 36f * (1f - t), 0f, t.coerceIn(0f, 1f)) { drawTab(tabs[tab], view, pos, animate = false) }
        } else {
            tabFrom = -1
            drawTab(tabs[tab], view, pos, animate = true)
        }
        ui.endClip()

        // 滚动条（只显示位置）
        if (maxScroll > 0f && contentH > 0f) {
            val th = max(30f, view.height * view.height / contentH)
            val ty = view.y + (view.height - th) * (pos / maxScroll)
            ui.ctx.drawShape(LayoutBounds(view.right - 4f, ty, 4f, th), ShapeStyle(Color(1f, 1f, 1f, 0.30f), 2f))
        }
        drawPicker(view)
    }

    /** Called after MusicScreen has flushed the page's deferred CJK text. */
    fun drawOverlay() {
        if (ScreenState.page == Page.SETTINGS) drawAudioDropdown(area) else closeAudioDropdown()
    }

    private fun drawSearch(bounds: LayoutBounds) {
        searchRect = bounds
        ui.card(bounds, if (searchFocused) ui.colors.hover else ui.colors.card, 12f)
        if (searchFocused) {
            ui.ctx.drawShape(bounds, ShapeStyle(Color(0f, 0f, 0f, 0f), 12f, 1f, RED))
        }
        val placeholder = search.text.isEmpty()
        val available = bounds.width - (if (placeholder) 24f else 48f)
        search.draw(LayoutBounds(bounds.x + 12f, bounds.y, available, bounds.height),
            I18n.text("Search all settings (Ctrl+F)"), searchFocused, muted = ui.colors.secondary)
        if (!placeholder) {
            val clear = LayoutBounds(bounds.right - 30f, bounds.y + 4f, 22f, 22f)
            if (ui.hover(clear)) ui.card(clear, ui.colors.hover, 8f)
            ui.icon("×", clear.x + 11f, clear.y + 11f, 12f, ui.colors.secondary)
            ui.hits += clear to { updateSearch(""); focusSearch() }
        }
        ui.hits += bounds to { focusSearch(); search.press() }
    }

    internal fun captureSearch(): TextField {
        screen.captureClick(searchRect)
        check(searchFocused && !screen.sidebar.searchFocused)
        return search
    }

    private fun focusSearch() {
        if (!searchFocused) screen.blurTextFields()
        searchFocused = true
    }

    fun blurSearch() {
        searchFocused = false
        search.cancel()
    }

    fun clearSearch() {
        blurSearch()
        updateSearch("")
    }

    internal fun captureCredentialStorage() {
        updateSearch(I18n.text("Store cookies in game config"))
    }

    internal fun captureAppearanceSettings() {
        clearSearch()
        ScreenState.settingsTab = 1
        resetScroll()
    }

    internal fun captureAudioDropdown(mode: Int, english: Boolean, device: Boolean) {
        val language = fieldsOf(module).getValue("language").second as IntValue
        if (captureLanguage == null) captureLanguage = language.value
        language.setValue(if (english) I18n.ENGLISH else I18n.CHINESE)
        module.applyLanguage()
        captureAudioMode = mode
        clearSearch()
        ScreenState.settingsTab = 1
        target = 100f
        pos = target
        openAudioDropdown = if (device) "audioDevice" else "audioOutput"
        audioDropdownScroll = 0f
    }

    internal fun restoreAudioCapture() {
        captureLanguage?.let { (fieldsOf(module).getValue("language").second as IntValue).setValue(it) }
        captureLanguage = null
        captureAudioMode = null
        closeAudioDropdown()
        module.applyLanguage()
    }

    private fun updateSearch(value: String) {
        if (value == search.text) return
        search.reset(value)
        refreshSearch()
    }

    private fun refreshSearch() {
        val value = search.text
        resetScroll()
        if (value.isBlank()) {
            searchResults = emptyList()
            return
        }
        val ranker = SettingsSearchRank(value)
        searchResults = tabs.flatMapIndexed { tab, groups ->
            groups.mapNotNull { group ->
                val groupNames = (I18n.searchTexts(group.title) + I18n.searchTexts(tabLabels[tab])).distinct()
                val matches = group.rows.mapNotNull { row ->
                    val score = ranker.score(I18n.searchTexts(row.label), groupNames, I18n.searchTexts(row.desc) + I18n.searchTexts(group.sub))
                    if (score >= 0) row to score else null
                }.sortedByDescending { it.second }
                if (matches.isEmpty()) null
                else Group(group.title, group.sub, group.owner, group.toggle, matches.map { it.first }) to matches.first().second
            }
        }.sortedByDescending { it.second }.map { it.first }
    }

    // ---------------------------------------------------------------- 取色器

    private fun rgb(c: Int) = Color((c shr 16 and 255) / 255f, (c shr 8 and 255) / 255f, (c and 255) / 255f, 1f)

    private fun hsv(h: Float, s: Float, v: Float): Int {
        val hh = ((h % 360f) + 360f) % 360f / 60f
        val i = hh.toInt()
        val f = hh - i
        val p = v * (1f - s)
        val q = v * (1f - s * f)
        val t = v * (1f - s * (1f - f))
        val (r, g, b) = when (i) {
            0 -> Triple(v, t, p)
            1 -> Triple(q, v, p)
            2 -> Triple(p, v, t)
            3 -> Triple(p, q, v)
            4 -> Triple(t, p, v)
            else -> Triple(v, p, q)
        }
        return ((r * 255f).roundToInt() shl 16) or ((g * 255f).roundToInt() shl 8) or (b * 255f).roundToInt()
    }

    /** 从颜色算回色相 / 饱和度 / 亮度（灰色时保留原来的色相，拖饱和度不会跳） */
    private fun setPick(c: Int) {
        val r = (c shr 16 and 255) / 255f
        val g = (c shr 8 and 255) / 255f
        val b = (c and 255) / 255f
        val mx = maxOf(r, g, b)
        val mn = minOf(r, g, b)
        val d = mx - mn
        pickV = mx
        pickS = if (mx <= 0f) 0f else d / mx
        if (d > 0f) {
            pickH = when (mx) {
                r -> 60f * (((g - b) / d) % 6f)
                g -> 60f * ((b - r) / d + 2f)
                else -> 60f * ((r - g) / d + 4f)
            }
            if (pickH < 0f) pickH += 360f
        }
    }

    private fun openPicker(v: ColorValue) {
        commitEdit()
        bindingKey = null
        picker = v
        hexEditing = false
        setPick(v.value)
    }

    fun closePicker() {
        if (hexEditing) applyHex()
        picker = null
        pickerDrag = 0
        hexEditing = false
    }

    private fun applyHex() {
        hexEditing = false
        val v = picker ?: return
        hex.cancel()
        val c = ColorValue.parse(hex.text) ?: return
        v.setValue(c)
        setPick(c)
    }

    private fun dragPicker() {
        val v = picker ?: return
        val bar = pickerBars[pickerDrag - 1]
        if (bar.width <= 0f) return
        val p = ((ui.mx - bar.x) / bar.width).coerceIn(0f, 1f)
        when (pickerDrag) {
            1 -> pickH = p * 360f
            2 -> pickS = p
            3 -> pickV = p
        }
        v.setValue(hsv(pickH, pickS, pickV))
    }

    /** 在设置列表上面画取色器：预览 + 十六进制、色相 / 饱和度 / 亮度三条、几个常用色；点击区域放在最前面，优先处理 */
    private fun drawPicker(view: LayoutBounds) {
        val v = picker ?: return
        val ctx = ui.ctx
        val w = 224f
        val h = 178f
        var px = pickerAnchor.right - w
        var py = pickerAnchor.bottom + 2f
        if (py + h > view.bottom) py = pickerAnchor.y - h - 2f
        px = px.coerceIn(view.x, view.right - w - 8f)
        py = py.coerceIn(view.y, max(view.y, view.bottom - h))
        val panel = LayoutBounds(px, py, w, h)
        ctx.drawShape(panel, ShapeStyle(if (ui.modern) ui.colors.panel else Color(0.11f, 0.11f, 0.13f, 0.98f),
            12f, 1f, if (ui.modern) ui.colors.line else Color(1f, 1f, 1f, 0.14f)))
        val hits = ArrayList<Hit>()
        val x = px + 12f
        val iw = w - 24f
        var y = py + 12f

        // 预览 + 十六进制（点一下可以直接输入）+ 恢复默认
        ctx.drawShape(LayoutBounds(x, y, 28f, 28f), ShapeStyle(rgb(v.value), 8f, 1f, Color(1f, 1f, 1f, 0.35f)))
        val hexBox = LayoutBounds(x + 36f, y + 2f, 86f, 24f)
        ui.card(hexBox, if (hexEditing) ui.colors.hover else ui.colors.card, 6f)
        if (hexEditing) ctx.drawShape(hexBox, ShapeStyle(Color(0f, 0f, 0f, 0f), 6f, 1f, RED))
        if (!hexEditing) {
            val digits = v.hex().removePrefix("#")
            if (digits != hex.text) hex.reset(digits)
        }
        ui.text("#", hexBox.x + 8f, hexBox.y + 7f, 11f, ui.colors.text, Theme.FONT_SEMIBOLD)
        hex.draw(LayoutBounds(hexBox.x + 17f, hexBox.y, hexBox.width - 22f, hexBox.height), focused = hexEditing)
        hits += hexBox to {
            if (!hexEditing) hex.reset(v.hex().removePrefix("#"))
            hex.press(selectOnClick = !hexEditing)
            hexEditing = true
        }
        val reset = I18n.text("Reset")
        val resetBox = LayoutBounds(px + w - 12f - ui.width(reset, 11f, Theme.FONT_MEDIUM) - 16f, y + 2f, ui.width(reset, 11f, Theme.FONT_MEDIUM) + 16f, 24f)
        ui.card(resetBox, if (ui.hover(resetBox)) ui.colors.hover else ui.colors.card, 6f)
        ui.text(reset, resetBox.x + 8f, resetBox.y + 12f - 11f * 0.39f - 0.5f, 11f, ui.colors.secondary, Theme.FONT_MEDIUM)
        hits += resetBox to {
            v.reset()
            setPick(v.value)
            hexEditing = false
        }
        y += 40f

        // 三条：色相（彩虹）、饱和度（灰 → 纯色）、亮度（黑 → 颜色）；拖动或点一下
        val segs = intArrayOf(36, 20, 20)
        for (bi in 0..2) {
            val bar = LayoutBounds(x, y, iw, 12f)
            pickerBars[bi] = bar
            val n = segs[bi]
            val sw = bar.width / n
            for (k in 0 until n) {
                val t = (k + 0.5f) / n
                val c = when (bi) {
                    0 -> hsv(t * 360f, 1f, 1f)
                    1 -> hsv(pickH, t, pickV.coerceAtLeast(0.15f))
                    else -> hsv(pickH, pickS, t)
                }
                val radius = if (k == 0 || k == n - 1) 6f else 0f
                ctx.drawShape(LayoutBounds(bar.x + k * sw, bar.y, sw + 0.6f, bar.height), ShapeStyle(rgb(c), radius))
            }
            val knob = when (bi) { 0 -> pickH / 360f; 1 -> pickS; else -> pickV }
            val kx = bar.x + bar.width * knob.coerceIn(0f, 1f)
            ctx.drawShape(LayoutBounds(kx - 7f, bar.y - 1f, 14f, 14f), ShapeStyle(rgb(v.value), 7f, 2f, Color(1f, 1f, 1f, 1f)))
            hits += bar.expand(4f, 6f) to {
                pickerDrag = bi + 1
                hexEditing = false
                dragPicker()
            }
            y += 26f
        }

        // 常用色
        y += 4f
        presets.forEachIndexed { i, c ->
            val sb = LayoutBounds(x + i * (iw - 18f) / (presets.size - 1), y, 18f, 18f)
            val sel = v.value == c
            if (sel) ctx.drawShape(sb.expand(3f, 3f), ShapeStyle(Color(0f, 0f, 0f, 0f), 12f, 1.5f, ui.colors.text))
            ctx.drawShape(sb, ShapeStyle(rgb(c), 9f, 1f, Color(1f, 1f, 1f, 0.25f)))
            hits += sb.expand(3f, 3f) to {
                v.setValue(c)
                setPick(c)
                hexEditing = false
            }
        }

        // 面板本身吃掉点击（点空白处不会点到下面的选项）；点击区域插到最前面，比设置列表优先
        hits += panel to {}
        for (hh in hits) pickerHits += hh.first
        ui.hits.addAll(0, hits)
    }

    // 两列瀑布流：每组放进当前较矮的一列
    private val gap = 14f
    private val rowH = 40f
    private val headH = 36f

    /** 缓存目录那一行比普通设置行高（输入框 + 用量 + 两个按钮 + 两行提示） */
    private val cacheRowH = 174f

    /** 每组的位置：列号、在列里的 y、高度 */
    private fun layout(groups: List<Group>, view: LayoutBounds): List<Triple<Int, Float, Float>> {
        val cols = if (view.width >= 560f) 2 else 1
        val colY = FloatArray(cols)
        return groups.map { g ->
            val h = headH + g.rows.sumOf { rowHeight(it).toDouble() }.toFloat() + 6f
            var c = 0
            for (i in 1 until cols) if (colY[i] < colY[c] - 0.5f) c = i
            val p = Triple(c, colY[c], h)
            colY[c] += h + gap
            p
        }
    }

    private fun layoutHeight(groups: List<Group>, view: LayoutBounds): Float =
        max(0f, (layout(groups, view).maxOfOrNull { it.second + it.third + gap } ?: 0f) - gap)

    private fun rowHeight(row: Row): Float = when {
        row.ctl == Ctl.CACHE -> cacheRowH
        row.ctl == Ctl.APPEARANCE -> 64f
        row.ctl == Ctl.AUDIO_MODE || row.ctl == Ctl.AUDIO_DEVICE -> 64f
        row.key == "credentialsInConfig" -> 72f
        else -> rowH
    }

    /** 画一个标签的全部分组；[animate] 时每组按进页面的时间依次升起 */
    private fun drawTab(groups: List<Group>, view: LayoutBounds, scroll: Float, animate: Boolean) {
        val cols = if (view.width >= 560f) 2 else 1
        val colW = (view.width - 12f - gap * (cols - 1)) / cols
        val placed = layout(groups, view)
        groups.forEachIndexed { gi, g ->
            val (c, gy, gh) = placed[gi]
            val b = LayoutBounds(view.x + c * (colW + gap), view.y + gy - scroll, colW, gh)
            if (b.bottom < view.y || b.y > view.bottom) return@forEachIndexed
            if (animate) ui.itemAnim(gi) { drawGroup(b, g, view, rowH, headH) } else drawGroup(b, g, view, rowH, headH)
        }
    }

    /** 新版本提醒：版本号 + 复制下载链接（只提醒，不下载） */
    private fun drawUpdate(b: LayoutBounds, info: UpdateChecker.Info) {
        ui.card(b, RED.copy(a = 0.16f), 12f)
        val label = I18n.text("New version available: ") + info.version
        ui.text(label, b.x + 14f, b.y + 9f, 12f, ui.colors.text, Theme.FONT_SEMIBOLD)
        val current = UpdateChecker.currentVersion
        if (current.isNotEmpty()) ui.text(I18n.text("You have ") + current, b.x + 14f, b.y + 25f, 10f, ui.colors.secondary)
        val copied = System.currentTimeMillis() - copiedAt < 1500
        val text = if (copied) I18n.text("Copied") else I18n.text("Copy download link")
        val w = ui.width(text, 12f, Theme.FONT_SEMIBOLD) + 30f
        ui.pill(LayoutBounds(b.right - w - 8f, b.y + 6f, w, 28f), Color(1f, 1f, 1f, 0.14f), text) {
            FancyClient.platform.clipboard = info.download
            copiedAt = System.currentTimeMillis()
        }
    }

    /** 分类标签。红色选中块用弹簧滑过去，滑动时被拉长一点；文字颜色跟着渐变 */
    private fun drawTabs(page: LayoutBounds) {
        val names = tabLabels.map(I18n::text)
        val tabW = minOf(82f, (page.width - 110f) / names.size)
        val bar = LayoutBounds(page.right - tabW * names.size - 8f, page.y + 2f, tabW * names.size + 8f, 32f)
        ui.card(bar, ui.colors.card, 11f)
        val p = tabPill.tick(ScreenState.settingsTab.toFloat())
        names.forEachIndexed { i, _ ->
            val b = LayoutBounds(bar.x + 4f + i * tabW, bar.y + 4f, tabW, 24f)
            if (i != ScreenState.settingsTab && ui.hover(b)) ui.card(b, ui.colors.hover, 8f)
        }
        val stretch = kotlin.math.min(18f, kotlin.math.abs(tabPill.v) * 6f)
        val px = bar.x + 4f + p.coerceIn(-0.06f, names.size - 0.94f) * tabW - (if (tabPill.v > 0f) stretch else 0f)
        ui.ctx.drawShape(LayoutBounds(px, bar.y + 4f, tabW + stretch, 24f), ShapeStyle(RED, 8f))
        names.forEachIndexed { i, n ->
            val b = LayoutBounds(bar.x + 4f + i * tabW, bar.y + 4f, tabW, 24f)
            val on = (1f - kotlin.math.abs(p - i)).coerceIn(0f, 1f)
            val w = ui.width(n, 12f, Theme.FONT_SEMIBOLD)
            ui.text(n, b.x + (b.width - w) / 2f, b.y + 12f - 12f * 0.39f - 0.5f, 12f,
                mixColor(ui.colors.secondary, ui.colors.text, on), Theme.FONT_SEMIBOLD)
            ui.hits += b to {
                clearSearch()
                if (ScreenState.settingsTab != i) {
                    commitEdit()
                    tabFrom = ScreenState.settingsTab
                    tabFromPos = pos
                    tabFade.x = 0f
                    tabFade.v = 0f
                    ScreenState.settingsTab = i
                    resetScroll()
                    bindingKey = null
                }
            }
        }
    }

    private fun drawGroup(b: LayoutBounds, g: Group, clip: LayoutBounds, rowH: Float, headH: Float) {
        val ctx = ui.ctx
        ctx.drawShape(b, ShapeStyle(if (ui.modern) ui.colors.panel else Color(1f, 1f, 1f, 0.05f), 14f))
        val x = b.x + 14f
        val iw = b.width - 28f
        val title = I18n.text(g.title)
        ui.text(title, x, b.y + 13f, 13f, ui.colors.text, Theme.FONT_SEMIBOLD)
        ui.text(I18n.text(g.sub), x + ui.width(title, 13f, Theme.FONT_SEMIBOLD) + 8f, b.y + 14.5f, 10f, ui.colors.tertiary)
        if (g.toggle) {
            val m = g.owner
            val toggle = LayoutBounds(b.right - 14f - 34f, b.y + 9f, 34f, 20f)
            ui.toggleSwitch(toggle, m.enabled, clip, key = m) { m.enabled = !m.enabled }
            ui.tip(toggle.expand(4f, 4f), I18n.text("Enable or disable this module"))
        }
        var y = b.y + headH
        val moduleOff = !g.owner.enabled
        for (r in g.rows) {
            ctx.drawShape(LayoutBounds(x, y, iw, 1f), ShapeStyle(ui.colors.line))
            // 依赖的开关 / 整个模块关掉时变暗：渐变过去，不是一下子变
            val dim = moduleOff || (r.dep != null && !r.dep.get())
            val target = if (dim) 0.4f else 1f
            val alpha = rowFade.getOrPut(r) { Spring(170f, 26f, target) }.tick(target).coerceIn(0.4f, 1f)
            val faded = alpha < 0.999f
            if (faded) ctx.pushOpacity(alpha)
            val height = rowHeight(r)
            drawRow(LayoutBounds(x, y, iw, height), r, clip)
            if (faded) ctx.popOpacity()
            y += height
        }
    }

    private fun drawCache(b: LayoutBounds, r: Row, clip: LayoutBounds) {
        MusicCache.refresh()
        val status = MusicCache.status
        val value = r.value as TextValue
        ui.text(I18n.text("Cache directory"), b.x, b.y + 8f, 12f, ui.colors.text, Theme.FONT_MEDIUM)
        val input = LayoutBounds(b.x, b.y + 26f, b.width, 26f)
        val editing = editRow === r
        ui.card(input, if (editing || ui.hover(input)) ui.colors.hover else ui.colors.card, 6f)
        if (editing) {
            editRect = input
            ui.ctx.drawShape(input, ShapeStyle(Color(0f, 0f, 0f, 0f), 6f, 1f, RED))
        }
        if (!editing) {
            val path = numberText(r)
            if (path != cachePath.text) cachePath.reset(path)
        }
        cachePath.draw(input.expand(-7f, 0f), focused = editing)
        ui.hits += input.intersect(clip) to { startEdit(r); cachePath.press() }
        if (!editing) ui.tip(input, I18n.text("Click to edit"))
        ui.text(ui.trim(I18n.text("Relative to game directory · Enter save"), b.width, 9.5f), b.x, b.y + 59f, 9.5f, ui.colors.tertiary)
        val usage = status.bytes?.let { bytes ->
            val size = when {
                bytes >= 1024L * 1024 * 1024 -> "%.2f GiB".format(bytes / (1024.0 * 1024 * 1024))
                bytes >= 1024L * 1024 -> "%.1f MiB".format(bytes / (1024.0 * 1024))
                bytes >= 1024L -> "%.1f KiB".format(bytes / 1024.0)
                else -> "$bytes B"
            }
            I18n.text("Disk usage: ") + size + " · " + status.files + I18n.text(" files")
        } ?: I18n.text("Calculating cache size...")
        ui.text(ui.trim(usage, b.width, 11f), b.x, b.y + 79f, 11f, ui.colors.secondary)
        val confirming = clearCacheDirectory == status.directory && System.currentTimeMillis() < clearCacheUntil
        fun button(x: Float, text: String, enabled: Boolean, tip: String, action: () -> Unit) {
            val box = LayoutBounds(x, b.y + 99f, (b.width - 8f) / 2f, 25f)
            ui.card(box, if (enabled && ui.hover(box)) ui.colors.hover else ui.colors.card, 6f)
            val label = ui.trim(I18n.text(text), box.width - 12f, 10.5f)
            ui.text(label, box.x + (box.width - ui.width(label, 10.5f)) / 2f, box.y + 8f, 10.5f,
                if (enabled) ui.colors.text else ui.colors.tertiary)
            ui.tip(box, I18n.text(tip))
            if (enabled) ui.hits += box.intersect(clip) to action
        }
        button(b.x, "Default directory", !status.busy, "Use the default cache directory") {
            editRow = null
            value.value = ""
            clearCacheUntil = 0L
            MusicCache.configure("")
        }
        button(b.x + (b.width + 8f) / 2f, if (confirming) "Confirm clear" else "Clear cache", !status.busy && status.bytes != null,
            if (confirming) "Click again to delete cached audio" else "Clear the audio cache in this directory (click twice to confirm)") {
            val current = MusicCache.status
            if (current.directory != status.directory || current.busy) {
                clearCacheUntil = 0L
                return@button
            }
            if (clearCacheDirectory == current.directory && System.currentTimeMillis() < clearCacheUntil) {
                clearCacheUntil = 0L
                MusicCache.clear()
            } else {
                clearCacheDirectory = status.directory
                clearCacheUntil = System.currentTimeMillis() + 5000L
            }
        }
        val message = if (confirming) "Click again to delete cached audio" else status.message
        if (message.isNotEmpty()) ui.text(ui.trim(I18n.text(message), b.width, 10f), b.x, b.y + 132f, 10f, ui.colors.secondary)
        ui.text(ui.trim(I18n.text("Changing directory does not move existing cache"), b.width, 9.5f), b.x, b.y + 152f, 9.5f, ui.colors.tertiary)
    }

    private fun drawRow(b: LayoutBounds, r: Row, clip: LayoutBounds) {
        if (r.ctl == Ctl.CACHE) { drawCache(b, r, clip); return }
        if (r.ctl == Ctl.AUDIO_MODE || r.ctl == Ctl.AUDIO_DEVICE) {
            drawAudioSelector(b, r, clip)
            return
        }
        val ctlW = when (r.ctl) {
            Ctl.TOGGLE -> 34f
            Ctl.SLIDER -> 166f
            Ctl.KEY -> 130f
            Ctl.LANGUAGE -> 142f
            Ctl.APPEARANCE -> 202f
            Ctl.COLOR -> 92f
            Ctl.FONT -> 166f
            Ctl.CHOICE -> 144f
            Ctl.AUDIO_MODE, Ctl.AUDIO_DEVICE -> 0f
            Ctl.CACHE -> 0f
        }
        val textW = b.width - ctlW - 14f
        ui.text(ui.trim(I18n.text(r.label), textW, 12f, Theme.FONT_MEDIUM), b.x, b.y + 8f, 12f, ui.colors.text, Theme.FONT_MEDIUM)
        if (r.desc.isNotEmpty()) ui.text(ui.trim(I18n.text(r.desc), textW, 9.5f), b.x, b.y + 24f, 9.5f, ui.colors.tertiary)
        val credentialRow = r.key == "credentialsInConfig"
        if (credentialRow) {
            val storage = FancyMusic.instance.credentials
            ui.text(I18n.text("Potential cookie leakage risk"), b.x, b.y + 40f, 10f, RED, Theme.FONT_SEMIBOLD)
            val message = if (storage.migrationFailed) "Credential migration incomplete"
                else if (storage.inConfig) "Active: game config" else "Active: user directory"
            val copyLabel = I18n.text("Copy login directory")
            val copyWidth = ui.width(copyLabel, 9.5f) + 10f
            val copy = LayoutBounds(b.right - copyWidth, b.y + 51f, copyWidth, 18f)
            ui.text(ui.trim(I18n.text(message), copy.x - b.x - 6f, 9.5f), b.x, b.y + 55f,
                9.5f, if (storage.migrationFailed) RED else ui.colors.secondary)
            ui.card(copy, if (ui.hover(copy)) ui.colors.hover else ui.colors.card, 5f)
            ui.text(copyLabel, copy.x + 5f, copy.y + 5f, 9.5f, ui.colors.text)
            ui.hits += copy.intersect(clip) to { FancyClient.platform.clipboard = storage.directory.toString() }
        }
        val cy = b.y + if (credentialRow) 20f else b.height / 2f
        val cx = b.right - ctlW
        when (r.ctl) {
            Ctl.TOGGLE -> {
                val v = r.value as BooleanValue
                val toggle = LayoutBounds(cx, cy - 10f, 34f, 20f)
                ui.toggleSwitch(toggle, v.get(), clip, key = v) {
                    v.toggle()
                    if (v === module.autoQueueRequests) module.updateRequestSettings()
                    if (credentialRow) FancyMusic.instance.configManager.saveIfChanged()
                }
                ui.tip(toggle.expand(4f, 4f), if (r.desc.isNotEmpty()) I18n.text(r.desc) else I18n.text(r.label))
            }
            Ctl.CACHE -> Unit
            Ctl.SLIDER -> drawSlider(b, r, clip, cx, cy)
            Ctl.KEY -> drawKeyButton(r.value as IntValue, clip, cx, cy)
            Ctl.COLOR -> {
                // 颜色块 + 十六进制值，点一下弹出取色器
                val v = r.value as ColorValue
                val open = picker === v
                val box = LayoutBounds(cx - 4f, cy - 13f, 96f, 26f)
                if (open || ui.hover(box)) ui.card(box, ui.colors.hover, 7f)
                ui.ctx.drawShape(LayoutBounds(cx, cy - 9f, 18f, 18f), ShapeStyle(rgb(v.value), 6f, 1f, Color(1f, 1f, 1f, 0.35f)))
                ui.text(v.hex(), cx + 26f, cy - 11f * 0.39f - 0.5f, 11f, if (open) ui.colors.text else ui.colors.secondary, Theme.FONT_SEMIBOLD)
                if (open) pickerAnchor = b
                val hit = box.intersect(clip)
                pickerHits += hit
                ui.hits += hit to { if (picker === v) closePicker() else openPicker(v) }
                ui.tip(box, I18n.text("Click to pick a color"))
            }
            Ctl.FONT -> drawFontPicker(r.value as FontChoice, clip, cx, cy)
            Ctl.AUDIO_MODE, Ctl.AUDIO_DEVICE -> Unit
            Ctl.APPEARANCE -> {
                // 四种外观按两行排，避免长标签在单个行里被挤窄
                val modes = PlayerAppearance.entries
                val gap = 4f
                val cols = 2
                val width = (ctlW - gap * (cols - 1)) / cols
                val rows = (modes.size + cols - 1) / cols
                val top = cy - (rows * 24f + (rows - 1) * gap) / 2f
                for ((index, mode) in modes.withIndex()) {
                    val box = LayoutBounds(cx + (index % cols) * (width + gap), top + (index / cols) * (24f + gap),
                        width, 24f)
                    val selected = module.appearance == mode
                    val fill = when {
                        selected -> RED
                        ui.hover(box) -> ui.colors.hover
                        else -> ui.colors.card
                    }
                    ui.card(box, fill, 6f)
                    val label = I18n.text(mode.label)
                    ui.text(label, box.x + (width - ui.width(label, 10.5f, Theme.FONT_MEDIUM)) / 2f, box.y + 7f,
                        10.5f, if (selected) Color.WHITE else ui.colors.text, Theme.FONT_MEDIUM)
                    val hit = box.intersect(clip)
                    if (screen.captureSample?.modern != null) captureAppearanceButtons[mode] = hit
                    ui.hits += hit to { module.appearance = mode }
                }
            }
            Ctl.CHOICE -> {
                val v = r.value as IntValue
                val labels = choiceLabels.getValue(r.key)
                stepper(clip, cx, cy, I18n.text(labels[(v.value - v.minRange).coerceIn(0, labels.size - 1)]), labels.size > 1) { delta ->
                    v.setValue(v.minRange + Math.floorMod(v.value - v.minRange + delta, labels.size))
                }
            }
            Ctl.LANGUAGE -> {
                // 红色选中块用弹簧滑到另一个语言上
                val v = r.value as IntValue
                val sel = langPill.getOrPut(v) { Spring(320f, 24f, v.value.coerceAtLeast(0).toFloat()) }.tick(v.value.coerceAtLeast(0).toFloat())
                listOf("English", "中文").forEachIndexed { i, _ ->
                    val button = LayoutBounds(cx + i * 74f, cy - 12f, 68f, 24f)
                    ui.card(button, if (ui.hover(button) && v.value != i) ui.colors.hover else ui.colors.card, 7f)
                }
                if (v.value >= 0) ui.card(LayoutBounds(cx + sel * 74f, cy - 12f, 68f, 24f), RED, 7f)
                listOf("English", "中文").forEachIndexed { i, label ->
                    val button = LayoutBounds(cx + i * 74f, cy - 12f, 68f, 24f)
                    ui.text(label, button.x + (button.width - ui.width(label, 11f, Theme.FONT_MEDIUM)) / 2f,
                        cy - 11f * 0.39f - 0.5f, 11f, if (v.value == i) Color.WHITE else ui.colors.text, Theme.FONT_MEDIUM)
                    ui.hits += button.intersect(clip) to {
                        v.setValue(i)
                        module.applyLanguage()
                    }
                }
            }
        }
    }

    private fun audioSelectorOptions(r: Row): List<AudioDropdownOption> {
        return when (r.ctl) {
        Ctl.AUDIO_MODE -> listOf(
            AudioDropdownOption(I18n.text("Auto"), "0"),
            AudioDropdownOption(I18n.text("Java Sound"), "1"),
            AudioDropdownOption(I18n.text("Game audio (OpenAL)"), "2", FancyMusic.instance.platform.hasGameAudio),
            AudioDropdownOption(I18n.text("DirectSound"), "3", JniAudioLibrary.windows),
            AudioDropdownOption(I18n.text("WASAPI"), "4", JniAudioLibrary.windows),
            AudioDropdownOption(I18n.text("ASIO"), "5", JniAudioLibrary.windows),
        ) + if (JniAudioLibrary.systemSupported) listOf(
            AudioDropdownOption(JniAudioLibrary.systemBackend, MusicPlayer.OUTPUT_NATIVE.toString()),
        ) else emptyList()
        Ctl.AUDIO_DEVICE -> {
            if (shownAudioMode == MusicPlayer.OUTPUT_NATIVE || shownAudioMode == MusicPlayer.OUTPUT_ASIO || shownAudioMode == AudioOutputDevices.MODE_WASAPI ||
                (shownAudioMode == AudioOutputDevices.MODE_DIRECTSOUND && NativeAudioDevices.available)) {
                val snapshot = NativeAudioDevices.snapshot(shownAudioMode)
                return buildList {
                    add(AudioDropdownOption(I18n.text("System default"), ""))
                    snapshot.devices.forEach { add(AudioDropdownOption(it.label, it.key)) }
                    if (snapshot.loading) add(AudioDropdownOption(I18n.text("Finding output devices..."), "", false))
                    else if (snapshot.error.isNotEmpty()) add(AudioDropdownOption(I18n.text(snapshot.error), "", false))
                    else if (snapshot.devices.isEmpty()) add(AudioDropdownOption(I18n.text(
                        if (shownAudioMode == MusicPlayer.OUTPUT_ASIO) "No ASIO drivers installed" else "No output devices found"), "", false))
                }
            }
            val devices = AudioOutputDevices.forMode(shownAudioMode)
            buildList {
                add(AudioDropdownOption(I18n.text("System default"), ""))
                devices.forEach { add(AudioDropdownOption(it.label, it.key)) }
                if (devices.isEmpty() && shownAudioMode == AudioOutputDevices.MODE_DIRECTSOUND) {
                    add(AudioDropdownOption(I18n.text("No DirectSound devices found"), "", false))
                } else if (devices.isEmpty() && shownAudioMode == AudioOutputDevices.MODE_WASAPI) {
                    add(AudioDropdownOption(I18n.text("No WASAPI devices found"), "", false))
                } else if (devices.isEmpty()) {
                    add(AudioDropdownOption(I18n.text("No output devices found"), "", false))
                }
            }
        }
        else -> emptyList()
        }
    }

    private fun audioSelectorValue(r: Row): String = when (r.ctl) {
        Ctl.AUDIO_MODE -> shownAudioMode.toString()
        Ctl.AUDIO_DEVICE -> (r.value as TextValue).value
        else -> ""
    }

    private fun drawAudioSelector(b: LayoutBounds, r: Row, clip: LayoutBounds) {
        val label = I18n.text(r.label)
        ui.text(ui.trim(label, b.width, 12f, Theme.FONT_MEDIUM), b.x, b.y + 6f, 12f, ui.colors.text, Theme.FONT_MEDIUM)
        val box = LayoutBounds(b.x, b.y + 24f, b.width, 27f)
        if (r.ctl == Ctl.AUDIO_DEVICE && shownAudioMode == 2 && FancyMusic.instance.platform.hasGameAudio) {
            ui.card(box, ui.colors.card, 8f)
            val message = I18n.text("Uses Minecraft's selected sound device")
            ui.text(ui.trim(message, box.width - 18f, 10.5f), box.x + 9f, box.y + 8f, 10.5f, ui.colors.secondary)
            ui.tip(box, I18n.text(r.desc))
            return
        }
        val isOpen = openAudioDropdown == r.key
        ui.card(box, if (isOpen || ui.hover(box)) ui.colors.hover else ui.colors.card, 8f)
        val options = audioSelectorOptions(r)
        val selectedValue = audioSelectorValue(r)
        val selectedLabel = options.firstOrNull { it.value == selectedValue }?.label
            ?: if (r.ctl == Ctl.AUDIO_DEVICE && selectedValue.isNotEmpty()) I18n.text("Saved device unavailable")
            else I18n.text("Unavailable")
        ui.text(ui.trim(selectedLabel, box.width - 38f, 11f, Theme.FONT_MEDIUM), box.x + 10f, box.y + 8f,
            11f, ui.colors.text, Theme.FONT_MEDIUM)
        ui.text(if (isOpen) "⌃" else "⌄", box.right - 15f, box.y + 7f, 13f, ui.colors.secondary)
        ui.tip(box, I18n.text(r.desc))
        val hit = box.intersect(clip)
        audioDropdownHits += hit
        ui.hits += hit to {
            if (openAudioDropdown == r.key) closeAudioDropdown() else {
                closePicker()
                openAudioDropdown = r.key
                audioDropdownScroll = 0f
                audioDropdownAnchor = box
                audioDropdownOptions = options
                audioDropdownValue = selectedValue
            }
        }
        if (isOpen) {
            audioDropdownAnchor = box
            audioDropdownOptions = options
            audioDropdownValue = selectedValue
        }
    }

    /** The popup is drawn after the settings list clip so its options can extend beyond the row. */
    private fun drawAudioDropdown(view: LayoutBounds) {
        if (openAudioDropdown == null) return
        val anchor = audioDropdownAnchor
        if (anchor.height <= 0f || anchor.bottom < view.y || anchor.y > view.bottom) {
            closeAudioDropdown()
            return
        }
        val options = audioDropdownOptions
        val itemHeight = 26f
        val listHeight = minOf(156f, max(26f, view.height - 16f), max(26f, options.size * itemHeight))
        val panelHeight = listHeight + 8f
        var py = anchor.bottom + 3f
        if (py + panelHeight > view.bottom) py = anchor.y - panelHeight - 3f
        py = py.coerceIn(view.y, max(view.y, view.bottom - panelHeight))
        val panel = LayoutBounds(anchor.x, py, anchor.width, panelHeight)
        val list = LayoutBounds(panel.x + 4f, panel.y + 4f, panel.width - 8f, listHeight)
        audioDropdownViewport = list
        val totalHeight = options.size * itemHeight
        val maxDropdownScroll = max(0f, totalHeight - list.height)
        audioDropdownScroll = audioDropdownScroll.coerceIn(0f, maxDropdownScroll)

        ui.ctx.drawShape(panel, ShapeStyle(if (ui.modern) ui.colors.panel else Color(0.11f, 0.12f, 0.14f, 1f),
            10f, 1f, if (ui.modern) ui.colors.line else Color(1f, 1f, 1f, 0.12f)))
        val hits = ArrayList<Hit>()
        ui.beginClip(list)
        options.forEachIndexed { index, option ->
            val item = LayoutBounds(list.x, list.y + index * itemHeight - audioDropdownScroll, list.width, itemHeight)
            if (item.bottom < list.y || item.y > list.bottom) return@forEachIndexed
            val selected = option.value == audioDropdownValue && option.enabled
            if (selected || ui.hover(item)) {
                val fill = if (selected && ui.modern) RED.copy(a = 0.12f)
                    else if (selected) Color(1f, 1f, 1f, 0.10f) else ui.colors.hover
                ui.card(item, fill, 6f)
            }
            val textColor = if (option.enabled) ui.colors.text else ui.colors.tertiary
            val shown = ui.trim(option.label, item.width - 26f, 10.5f, Theme.FONT_MEDIUM)
            ui.text(shown, item.x + 9f, item.y + 8f, 10.5f, textColor, Theme.FONT_MEDIUM)
            hits += item.intersect(list) to {
                if (option.enabled) {
                    val key = openAudioDropdown
                    when (key) {
                        "audioOutput" -> (audioDropdownValueTarget() as? IntValue)?.setValue(option.value.toIntOrNull() ?: 0)
                        "audioDevice" -> (audioDropdownValueTarget() as? TextValue)?.value = option.value
                    }
                    closeAudioDropdown()
                }
            }
        }
        ui.endClip()
        if (maxDropdownScroll > 0f) {
            val thumbHeight = max(18f, list.height * list.height / totalHeight)
            val thumbY = list.y + (list.height - thumbHeight) * (audioDropdownScroll / maxDropdownScroll)
            ui.ctx.drawShape(LayoutBounds(list.right - 3f, thumbY, 2f, thumbHeight), ShapeStyle(Color(1f, 1f, 1f, 0.3f), 1f))
        }
        // Row hits come before the panel hit so the background only absorbs clicks on empty space.
        hits += panel to {}
        for (hit in hits) audioDropdownHits += hit.first
        ui.hits.addAll(0, hits)
    }

    private fun audioDropdownValueTarget(): Any? = when (openAudioDropdown) {
        "audioOutput" -> audioModeSetting
        "audioDevice" -> audioDeviceSetting
        else -> null
    }

    private fun closeAudioDropdown() {
        openAudioDropdown = null
        audioDropdownViewport = LayoutBounds()
        audioDropdownScroll = 0f
    }

    /** 选项按钮：◀ 当前选项 ▶，点箭头往前 / 往后切 */
    private fun stepper(clip: LayoutBounds, cx: Float, cy: Float, label: String, enabled: Boolean, step: (Int) -> Unit) {
        val prev = LayoutBounds(cx, cy - 11f, 22f, 22f)
        val next = LayoutBounds(cx + 122f, cy - 11f, 22f, 22f)
        for ((button, glyph, delta) in listOf(Triple(prev, "◀", -1), Triple(next, "▶", 1))) {
            ui.card(button, if (ui.hover(button)) ui.colors.hover else ui.colors.card, 6f)
            ui.icon(glyph, button.x + 11f, cy, 8f, if (enabled) ui.colors.text else ui.colors.tertiary)
            ui.hits += button.intersect(clip) to { step(delta) }
        }
        val shown = ui.trim(label, 94f, 11f, Theme.FONT_MEDIUM)
        ui.text(shown, cx + 72f - ui.width(shown, 11f, Theme.FONT_MEDIUM) / 2f, cy - 11f * 0.39f - 0.5f, 11f, ui.colors.text, Theme.FONT_MEDIUM)
    }

    /** 歌词字体这一行的值：字体文件名 + 平滑字体开关 */
    private class FontChoice(val font: TextValue, val smooth: BooleanValue)

    /** 歌词字体：◀ 像素字体 / 平滑字体 / fonts 文件夹里的字体 ▶，左边的小文件夹按钮打开那个文件夹 */
    private fun drawFontPicker(choice: FontChoice, clip: LayoutBounds, cx: Float, cy: Float) {
        val files = LyricFonts.list()
        // 0 = 像素字体，1 = 平滑字体（默认），之后是文件
        val index = when {
            !choice.smooth.get() -> 0
            choice.font.value.isEmpty() || choice.font.value !in files -> 1
            else -> 2 + files.indexOf(choice.font.value)
        }
        val name = when (index) {
            0 -> I18n.text("Pixel font")
            1 -> I18n.text("Smooth font")
            else -> LyricFonts.label(files[index - 2])
        }
        // 文件夹按钮放在最左边，后面的 ◀ ▶ 和其他选项行右对齐
        stepper(clip, cx + 22f, cy, name, true) { delta ->
            val next = Math.floorMod(index + delta, files.size + 2)
            if (choice.smooth.get() != (next != 0)) choice.smooth.toggle()
            choice.font.value = if (next >= 2) files[next - 2] else ""
        }
        // 文件夹图标：一个小标签 + 一个圆角方块
        val folder = LayoutBounds(cx, cy - 11f, 18f, 22f)
        val tint = if (ui.hover(folder)) ui.colors.text else ui.colors.secondary
        ui.card(LayoutBounds(folder.x + 2f, cy - 5f, 6f, 3f), tint, 1f)
        ui.card(LayoutBounds(folder.x + 2f, cy - 3f, 14f, 9f), tint, 2f)
        ui.hits += folder.intersect(clip) to {
            // 打不开文件夹（安卓等）：在底部提示栏告诉玩家往哪放
            if (!LyricFonts.openFolder())
                Library.showStatus(I18n.text("Fonts folder: ") + LyricFonts.folder.absolutePath + I18n.text(" (put .ttf / .otf files here)"))
        }
        ui.tip(folder.expand(2f, 2f), I18n.text("Open fonts folder"))
    }

    private fun drawSlider(b: LayoutBounds, r: Row, clip: LayoutBounds, cx: Float, cy: Float) {
        val ctx = ui.ctx
        val track = LayoutBounds(cx + 2f, cy - 2f, 108f, 4f)
        if (screen.captureSample?.modern != null && r.value === module.lightBackgroundBrightness) {
            captureBrightnessTrack = track
        }
        val p = when (val v = r.value) {
            is IntValue -> v.normalize()
            is FloatValue -> v.normalize()
            else -> 0f
        }.coerceIn(0f, 1f)
        val active = dragValue === r.value
        if (active) dragTrack = track
        ctx.drawShape(track, ShapeStyle(ui.colors.track, 2f))
        ctx.drawShape(LayoutBounds(track.x, track.y, track.width * p, track.height), ShapeStyle(RED, 2f))
        val k = if (active || ui.hover(track.expand(6f, 10f))) 14f else 11f
        ctx.drawShape(LayoutBounds(track.x + track.width * p - k / 2f, cy - k / 2f, k, k), ShapeStyle(Color(1f, 1f, 1f, 1f), k / 2f))
        // 数值：点一下可以直接输入
        val vb = LayoutBounds(b.right - 46f, cy - 10f, 46f, 20f)
        if (editRow === r) {
            editRect = vb
            ui.card(vb, ui.colors.hover, 6f)
            ctx.drawShape(vb, ShapeStyle(Color(0f, 0f, 0f, 0f), 6f, 1f, RED))
            number.draw(vb.expand(-4f, 0f))
        } else {
            ui.textArea(vb.intersect(clip))
            val s = r.fmt(r.value)
            val sw = ui.width(s, 11f, Theme.FONT_SEMIBOLD)
            val hot = ui.hover(vb)
            if (hot) ui.card(LayoutBounds(b.right - sw - 6f, cy - 10f, sw + 6f, 20f), ui.colors.hover, 6f)
            ui.text(s, b.right - sw - (if (hot) 3f else 0f), cy - 11f * 0.39f - 0.5f, 11f,
                if (active) RED else if (hot) ui.colors.text else ui.colors.secondary, Theme.FONT_SEMIBOLD)
        }
        ui.hits += vb.intersect(clip) to {
            if (editRow === r) number.press() else startEdit(r)
        }
        ui.hits += track.expand(8f, 12f).intersect(clip) to {
            dragValue = r.value
            dragTrack = track
            applyDrag()
        }
        if (dragValue == null) {
            ui.tip(track.expand(8f, 12f), I18n.text("Drag to adjust"))
            if (editRow !== r) ui.tip(vb, I18n.text("Click to type a value"))
        }
    }

    private fun drawKeyButton(v: IntValue, clip: LayoutBounds, cx: Float, cy: Float) {
        val kb = LayoutBounds(cx, cy - 12f, 72f, 24f)
        val binding = bindingKey === v
        ui.card(kb, if (binding) RED.copy(a = 0.22f) else if (ui.hover(kb)) ui.colors.hover else ui.colors.card, 7f)
        if (binding) ui.ctx.drawShape(kb, ShapeStyle(Color(0f, 0f, 0f, 0f), 7f, 1f, RED))
        val name = when {
            binding -> I18n.text("Press a key")
            v.value == 0 -> I18n.text("None")
            else -> Keys.name(v.value) ?: "#${v.value}"
        }
        val s = ui.trim(name, kb.width - 10f, 11f, Theme.FONT_SEMIBOLD)
        ui.text(s, kb.x + (kb.width - ui.width(s, 11f, Theme.FONT_SEMIBOLD)) / 2f, cy - 11f * 0.39f - 0.5f, 11f,
            if (binding) RED else if (v.value == 0) ui.colors.tertiary else ui.colors.text, Theme.FONT_SEMIBOLD)
        val hb = kb.intersect(clip)
        keyButtons += hb
        ui.hits += hb to { bindingKey = if (bindingKey === v) null else v }
        ui.tip(kb, I18n.text("Click, then press a key · Backspace clears"))

        val reset = LayoutBounds(kb.right + 6f, kb.y, 52f, kb.height)
        ui.card(reset, if (ui.hover(reset)) ui.colors.hover else ui.colors.card, 7f)
        val label = I18n.text("Reset")
        ui.text(label, reset.x + (reset.width - ui.width(label, 11f, Theme.FONT_MEDIUM)) / 2f,
            cy - 11f * 0.39f - 0.5f, 11f, ui.colors.secondary, Theme.FONT_MEDIUM)
        val resetHit: Hit = reset.intersect(clip) to {
            bindingKey = null
            module.resetKeyBinding(v)
        }
        keyResetButtons += resetHit
        ui.hits += resetHit
        ui.tip(reset, I18n.text("Reset to default"))
    }

    /** 重置优先于鼠标录制，避免点击重置时反而绑定成鼠标左键。 */
    fun resetKeyAt(x: Int, y: Int): Boolean {
        val hit = keyResetButtons.firstOrNull { it.first.contains(x, y) } ?: return false
        commitEdit()
        screen.blurTextFields()
        hit.second.invoke()
        return true
    }

    private fun applyDrag() {
        val v = dragValue ?: return
        if (dragTrack.width <= 0f) return
        val p = ((ui.mx - dragTrack.x) / dragTrack.width).coerceIn(0f, 1f)
        when (v) {
            is IntValue -> v.setValue((v.minRange + p * (v.maxRange - v.minRange)).roundToInt())
            is FloatValue -> v.setValue(v.minRange + p * (v.maxRange - v.minRange))
        }
    }

    // ---------------------------------------------------------------- 按键

    /** 正在输入数值或录快捷键时的按键；返回 true 表示按键被吃掉了 */
    fun keyTyped(typedChar: Char, keyCode: Int): Boolean {
        val platform = FancyClient.platform
        val ctrl = platform.ctrlDown
        if (ScreenState.page == Page.SETTINGS && bindingKey == null && ctrl && keyCode == Keys.F) {
            commitEdit()
            closePicker()
            focusSearch()
            search.selectAll()
            return true
        }
        // 取色器里输入十六进制：Enter 确定，Esc 取消
        if (hexEditing) {
            when {
                keyCode == Keys.RETURN || keyCode == Keys.NUMPADENTER -> applyHex()
                keyCode == Keys.ESCAPE -> {
                    hex.cancel()
                    hexEditing = false
                }
                else -> hex.key(typedChar, keyCode)
            }
            return true
        }
        if (picker != null && keyCode == Keys.ESCAPE) {
            closePicker()
            return true
        }
        // 输入数值或缓存目录时，Enter 确定，Esc 取消。
        if (editRow != null) {
            val field = if (editRow?.ctl == Ctl.CACHE) cachePath else number
            when {
                keyCode == Keys.RETURN || keyCode == Keys.NUMPADENTER -> commitEdit()
                keyCode == Keys.ESCAPE -> {
                    field.cancel()
                    editRow = null
                }
                field === cachePath && ctrl && keyCode == Keys.C && !field.selected -> platform.clipboard = field.text
                else -> field.key(typedChar, keyCode)
            }
            return true
        }
        // 正在录按键：Esc 取消；Backspace / Delete 清空。
        val v = bindingKey
        if (v != null) {
            when {
                keyCode == Keys.ESCAPE -> {}
                (keyCode == Keys.BACK || keyCode == Keys.DELETE) && v.minRange <= 0 -> module.bindKey(v, Keys.NONE)
                keyCode != 0 -> module.bindKey(v, keyCode)
            }
            bindingKey = null
            return true
        }
        if (ScreenState.page != Page.SETTINGS || !searchFocused) return false
        when {
            keyCode == Keys.ESCAPE -> clearSearch()
            keyCode == Keys.RETURN || keyCode == Keys.NUMPADENTER -> blurSearch()
            else -> {
                val old = search.text
                search.key(typedChar, keyCode)
                if (search.text != old) refreshSearch()
            }
        }
        return true
    }

    fun bindMouse(button: Int): Boolean {
        val value = bindingKey ?: return false
        // 左键 / 右键不能绑（绑上以后界面点不了），照常当点击处理
        if (allowedPlayerKey(Keys.mouse(button)) == Keys.NONE) return false
        module.bindKey(value, Keys.mouse(button))
        bindingKey = null
        return true
    }
}
