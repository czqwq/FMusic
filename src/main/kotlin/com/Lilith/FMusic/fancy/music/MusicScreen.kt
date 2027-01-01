package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.fancy.i18n.I18n

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.musicui.ArtistPage
import com.Lilith.FMusic.fancy.musicui.ArtistRef
import com.Lilith.FMusic.fancy.musicui.CommentsPage
import com.Lilith.FMusic.fancy.musicui.ContextMenu
import com.Lilith.FMusic.fancy.musicui.GridPage
import com.Lilith.FMusic.fancy.musicui.Library
import com.Lilith.FMusic.fancy.musicui.ListeningPage
import com.Lilith.FMusic.fancy.musicui.LyricsPage
import com.Lilith.FMusic.fancy.musicui.RequestsPage
import com.Lilith.FMusic.fancy.musicui.LoginDialog
import com.Lilith.FMusic.fancy.musicui.Page
import com.Lilith.FMusic.fancy.musicui.PageSnapshot
import com.Lilith.FMusic.fancy.musicui.PlayerBar
import com.Lilith.FMusic.fancy.musicui.PlayerPalette
import com.Lilith.FMusic.fancy.musicui.RED
import com.Lilith.FMusic.fancy.musicui.ScreenState
import com.Lilith.FMusic.fancy.musicui.SettingsPage
import com.Lilith.FMusic.fancy.musicui.Sidebar
import com.Lilith.FMusic.fancy.musicui.Spring
import com.Lilith.FMusic.fancy.musicui.TracksPage
import com.Lilith.FMusic.fancy.musicui.Ui
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.CursorShape
import com.Lilith.FMusic.fancy.ui.ShapeStyle
import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.utils.Color
import java.awt.image.BufferedImage

import kotlin.math.min

/**
 * 内置播放器界面。
 * 这个类只是"外壳"：打开 / 关闭、每帧的准备工作、页面切换、把鼠标键盘分发给各部分。
 * 它不依赖任何 Minecraft 版本：各版本的平台层用一个很薄的游戏界面类把事件转发进来
 * （[opened] / [render] / [mouseClicked] / [keyTyped] …），鼠标和窗口大小从 [FancyClient.platform] 读。
 * 具体的东西在 musicui 包里：
 *   [Sidebar] 左侧栏 · [PlayerBar] 底部播放栏 · [LoginDialog] 扫码登录
 *   [GridPage] 主页 / 排行榜歌单墙 · [TracksPage] 歌单 / 搜索 / 队列 · [ArtistPage] 歌手页 · [SettingsPage] 设置
 *   [Library] 从网易云读来的数据 · [ScreenState] 关掉再打开还保留的界面状态 · [Ui] 绘制工具
 *
 * 菜单字体（Inter）只有拉丁字符，所以中文（歌名、歌手、提示）和图标符号用 Minecraft 自带字体画。
 */
class MusicScreen(
    private val module: NeteaseMusicModule,
    /** 关掉这个界面（由平台层提供） */
    private val closeScreen: () -> Unit,
    internal val openPointSong: () -> Unit,
    internal val openBrowser: () -> Unit,
) {
    private val platform get() = FancyClient.platform

    internal val ui = Ui()
    internal var captureSample: com.Lilith.FMusic.fancy.debug.FancyCaptureSample? = null
    internal fun captureCredentialStorage() = settings.captureCredentialStorage()
    internal fun captureAppearanceSettings() = settings.captureAppearanceSettings()
    internal fun captureChooseAppearance(mode: PlayerAppearance) {
        captureClick(settings.captureAppearanceButtons.getValue(mode))
        check(module.appearance == mode) { "Appearance control did not select ${mode.label}" }
    }
    internal fun captureBrightness(fraction: Float) {
        captureClick(checkNotNull(settings.captureBrightnessTrack), fraction)
        settings.stopDrag()
    }
    internal fun captureBrightnessPanelPoint(): Pair<Int, Int> {
        val track = checkNotNull(settings.captureBrightnessTrack)
        // 滑轨上方的留白，避开滑块、文字和分隔线。
        return ((track.x + track.width / 2f) * ui.scale).toInt() to ((track.y - 10f) * ui.scale).toInt()
    }
    internal fun captureClick(box: LayoutBounds, fraction: Float = 0.5f) {
        val x = ui.mx
        val y = ui.my
        try {
            ui.mx = Math.round(box.x + box.width * fraction)
            ui.my = (box.y + box.height / 2f).toInt()
            mouseClicked(0)
            ui.releaseText()
        } finally {
            ui.mx = x
            ui.my = y
        }
    }
    internal fun captureSettingsSearch() = settings.captureSearch()
    internal fun captureAudioDropdown(mode: Int, english: Boolean, device: Boolean) = settings.captureAudioDropdown(mode, english, device)
    internal fun restoreAudioCapture() = settings.restoreAudioCapture()
    internal var openDebug: (() -> Unit)? = null
    private var debugKeyProgress = 0
    internal val settingsDebugAction: (() -> Unit)?
        get() = openDebug.takeIf { debugKeyProgress == DEBUG_KEYS.size && ScreenState.page == Page.SETTINGS }
    private var appleConnection = ""
    private var renderedAppearance: PlayerAppearance? = null
    private var paletteCover: BufferedImage? = null
    private var coverTone: Color? = null
    private var lastFavoriteTracks: List<NeteaseTrack>? = null
    private var lastFavoriteCoverTrack: NeteaseTrack? = null
    internal val sidebar = Sidebar(this)
    internal val tracks = TracksPage(this)
    internal val login = LoginDialog(this)
    internal val grid = GridPage(this)
    private val artistPage = ArtistPage(this)
    /** 当前歌曲的网易云评论页 */
    internal val comments = CommentsPage(this)
    private val settings = SettingsPage(this, module)
    private val listeningPage = ListeningPage(this)
    private val lyricsPage = LyricsPage(this)
    private val requestsPage = RequestsPage(this, module)
    internal fun openLiveSettings() {
        ScreenState.settingsTab = 3
        toggleSettings()
    }

    internal fun captureRequests(name: String) = requestsPage.captureTab(name)

    internal fun leaveRequests() = requestsPage.leave()
    /** 歌曲列表行上的右键菜单（目前只有"发送到点歌系统"） */
    private val songMenu = ContextMenu(ui)

    /** 有输入框在打字（搜索、筛选、设置里改数值 / 颜色、评论输入）：平台层据此让系统输入法可用 */
    internal val fanqie by lazy { com.Lilith.FMusic.fancy.musicui.FanqiePage(ui) }
    val textInputActive: Boolean
        get() = sidebar.searchFocused || tracks.filterFocused || settings.editing || comments.editing ||
            (ScreenState.page == Page.FANQIE && fanqie.focused) ||
            (ScreenState.page == Page.LISTENING && listeningPage.focused) ||
            (ScreenState.page == Page.REQUESTS && requestsPage.focused)
    private val bar = PlayerBar(this, module)

    private var openedAt = 0L
    private var closingAt = 0L
    private var closingAlpha = 1f
    private var closed = false
    private var openKeyHeld = false
    private var lastNanos = 0L
    /** 换页（含换歌单 / 设置换标签 / 新搜索 / 列表↔封面墙）就重新播入场动画 */
    private var pageKey = ""

    /** 界面打开时调用 */
    fun opened() {
        cancelWindowDrag()
        if (closingAt != 0L) return // 关闭期间的窗口尺寸变化不重新播放入场。
        closed = false
        module.syncKeys()
        openKeyHeld = module.openKey.value != Keys.NONE && platform.isKeyDown(module.openKey.value)
        if (ScreenState.context == null) ScreenState.context = FancyClient.gfx.newCanvas()
        openedAt = System.currentTimeMillis()
        if (captureSample != null) return
        Library.ensureSource()
        if (MusicSources.selected == MusicSource.FANQIE) {
            if (ScreenState.page != Page.FANQIE) go(Page.FANQIE)
            return
        }
        refreshAccount(MusicSources.selected)
        if (Library.playlists.isEmpty()) Library.reloadPlaylists()
        else if (Library.stale) Library.softRefresh()
        Library.loadRecommend()
        if (module.appearance.modernLayout && ScreenState.page == Page.HOME) Library.loadCharts()
    }

    private fun close() {
        if (closingAt != 0L || closed) return
        val now = System.currentTimeMillis()
        closingAlpha = opacity(now)
        closingAt = now
        songMenu.close()
        requestsPage.blur()
        settings.commitEdit()
        settings.stopDrag()
        tracks.scrollbarUp()
        tracks.cancelQueueDrag()
    }

    private fun opacity(now: Long): Float = if (closingAt == 0L) {
        ((now - openedAt) / 180f).coerceIn(0f, 1f)
    } else {
        closingAlpha * (1f - (now - closingAt) / 180f).coerceIn(0f, 1f)
    }

    // ---------------------------------------------------------------- 导航

    internal fun selectSource(source: MusicSource) {
        if (source == MusicSources.selected) return
        module.selectSource(source)
        refreshAccount(source)
        sidebar.clearSearch()
        sidebar.searchFocused = false
        ScreenState.lastQuery = ""
        ScreenState.opened = null
        Library.ensureSource()
        go(Page.HOME)
    }

    private fun refreshAccount(source: MusicSource) {
        if (source == MusicSource.FANQIE) return
        if (source == MusicSource.APPLE) AppleWebPlayer.restoreNativeIfNeeded()
        else NativeAccounts.refreshProfile(source)
    }

    internal fun go(p: Page) {
        if (p == Page.HOME && MusicSources.selected == MusicSource.FANQIE) return go(Page.FANQIE)
        songMenu.close()
        comments.close()
        tracks.clearFilter()
        sidebar.menuOpen = false
        setPage(p)
        ScreenState.backPage = null
        ScreenState.trail.clear()
        ScreenState.artist = null
        tracks.resetScroll()
        grid.resetScroll()
        when (p) {
            Page.HOME -> {
                if (captureSample?.modern == null) {
                    Library.loadRecommend()
                    if (module.appearance.modernLayout) Library.loadCharts()
                }
            }
            Page.CHARTS -> Library.loadCharts()
            Page.QUEUE -> if (ScreenState.coverView) tracks.focusCurrentInCoverflow()
            else -> {}
        }
    }

    internal fun goBack() {
        songMenu.close()
        comments.close()
        if (ScreenState.page == Page.SETTINGS) {
            setPage(ScreenState.settingsBack)
            return
        }
        val b = ScreenState.backPage
        if (b != null) {
            setPage(b)
            ScreenState.backPage = null
            return
        }
        // 歌手页、从歌手页点进的专辑：退回进来之前的那一层
        val snap = ScreenState.trail.removeLastOrNull()
        if (snap == null) {
            if (ScreenState.page == Page.ARTIST) go(Page.HOME)
            return
        }
        if (ScreenState.opened?.id != snap.opened?.id) tracks.clearFilter()
        setPage(snap.page)
        ScreenState.opened = snap.opened
        ScreenState.backPage = snap.backPage
        ScreenState.artist = snap.artist
        ScreenState.lastQuery = snap.lastQuery
        tracks.resetScroll()
        grid.resetScroll()
    }

    internal fun toggleLyricsPage() {
        if (ScreenState.page == Page.LYRICS) {
            goBack()
            return
        }
        blurTextFields()
        sidebar.menuOpen = false
        songMenu.close()
        pushTrail()
        ScreenState.backPage = null
        setPage(Page.LYRICS)
    }

    /** 记下现在的界面，之后"返回"能回到这里 */
    private fun pushTrail() {
        val s = ScreenState
        s.trail.addLast(PageSnapshot(s.page, s.opened, s.backPage, s.artist, s.lastQuery))
        while (s.trail.size > 20) s.trail.removeFirst()
    }

    /** 打开歌手页（当前音源的歌手）；已经在看这个歌手就不动 */
    internal fun openArtist(ref: ArtistRef) {
        if (ref.source != MusicSources.selected || !MusicSources.api(ref.source).hasArtists) return
        val cur = ScreenState.artist
        if (ScreenState.page == Page.ARTIST && cur != null && cur.source == ref.source &&
            ((ref.id.isNotEmpty() && cur.id == ref.id) || (ref.id.isEmpty() && cur.name == ref.name))) return
        if (ScreenState.page == Page.SETTINGS) setPage(ScreenState.settingsBack)
        pushTrail()
        tracks.clearFilter()
        setPage(Page.ARTIST)
        ScreenState.artist = ref
        ScreenState.backPage = null
        tracks.resetScroll()
        grid.resetScroll()
    }

    internal fun goBackOrHome() {
        if (ScreenState.backPage != null) goBack() else go(Page.HOME)
    }

    /** 打开当前歌曲的评论页（只有网易云有评论；其它音源按钮不显示） */
    internal fun openComments(track: NeteaseTrack) {
        if (track.source != MusicSource.NETEASE) return
        if (ScreenState.page == Page.COMMENTS) {
            comments.open(track)
            return
        }
        songMenu.close()
        ScreenState.backPage = ScreenState.page
        setPage(Page.COMMENTS)
        comments.open(track)
        tracks.resetScroll()
        grid.resetScroll()
    }

    internal fun openPlaylist(p: NeteasePlaylist, from: Page?) {
        // 从歌手页点进专辑：记下歌手页，返回时回到它
        val fromArtist = from == Page.ARTIST
        if (fromArtist) pushTrail()
        if (ScreenState.opened?.id != p.id) tracks.clearFilter()
        ScreenState.opened = p
        setPage(Page.PLAYLIST)
        ScreenState.backPage = if (fromArtist) null else from
        tracks.resetScroll()
        tracks.resetCoverflow()
        // 自己的歌单可能在手机上改过：有缓存也先显示缓存，同时后台重拉
        if (captureSample?.modern == null) Library.loadTracks(p.id, refresh = p.owned && Library.tracks(p.id) != null)
    }

    internal fun doSearch() {
        val q = sidebar.searchText.trim()
        if (q.isEmpty()) return
        sidebar.searchFocused = false
        tracks.clearFilter()
        if (ScreenState.page != Page.SEARCH) ScreenState.backPage = ScreenState.page
        setPage(Page.SEARCH)
        tracks.resetScroll()
        tracks.resetCoverflow()
        ScreenState.lastQuery = q
        Library.search(q)
    }

    internal fun toggleSettings() {
        settings.commitEdit()
        blurTextFields()
        settings.bindingKey = null
        if (ScreenState.page == Page.SETTINGS) {
            setPage(ScreenState.settingsBack)
        } else {
            ScreenState.settingsBack = ScreenState.page
            setPage(Page.SETTINGS)
            settings.resetScroll()
        }
    }

    internal fun toggleCoverView() {
        ScreenState.coverView = !ScreenState.coverView
        if (ScreenState.coverView) tracks.focusCurrentInCoverflow()
    }

    /** 取消所有输入框的焦点（搜索、筛选） */
    internal fun blurTextFields() {
        sidebar.searchFocused = false
        tracks.filterFocused = false
        settings.blurSearch()
        comments.onClickElsewhere(null)
        fanqie.focused = false
        listeningPage.click(null)
        requestsPage.blur()
    }

    // ---------------------------------------------------------------- 绘制

    /** 每帧调用 */
    @JvmOverloads
    fun render(menuBackdropReady: Boolean = false) {
        val appearance = module.appearance
        val glass = appearance == PlayerAppearance.GLASS
        if (appearance != renderedAppearance) {
            if (renderedAppearance != null && appearance.modernLayout && captureSample == null) Library.loadCharts()
            renderedAppearance = appearance
            sidebar.menuOpen = false
        }
        if (captureSample == null && MusicSources.selected == MusicSource.APPLE) {
            val connection = AppleWebPlayer.authState
            if (connection != appleConnection) {
                appleConnection = connection
                Library.refreshAll()
            }
        }
        if (closed) return
        val alpha = opacity(System.currentTimeMillis())
        if (closingAt != 0L && alpha <= 0f) {
            closed = true
            if (platform.isKeyDown(module.openKey.value)) module.consumeOpenKey()
            closeScreen()
            return
        }
        val scale = min(platform.windowWidth / 1280f, platform.windowHeight / 800f).coerceAtLeast(0.5f)
        ui.scale = scale
        ui.lw = platform.windowWidth / scale
        ui.lh = platform.windowHeight / scale
        ui.mx = if (captureSample?.modern != null) -1000 else (platform.mouseX / scale).toInt()
        ui.my = if (captureSample?.modern != null) -1000 else (platform.mouseY / scale).toInt()
        val ctx = ui.ctx
        // 没有世界时原版不会在播放器下面重画背景。先覆盖上一帧，
        // 否则玻璃会反复采样自身，饱和度不断累积，最终变成亮粉色。
        if (appearance == PlayerAppearance.GRAYSCALE || (platform.player == null && !menuBackdropReady)) {
            ctx.begin(false, ui.mx, ui.my)
            try {
                ctx.drawShape(
                    LayoutBounds(0f, 0f, platform.windowWidth.toFloat(), platform.windowHeight.toFloat()),
                    ShapeStyle(if (appearance == PlayerAppearance.GRAYSCALE) GRAYSCALE_BACKGROUND else MENU_BACKGROUND),
                )
            } finally {
                ctx.end()
            }
        }
        ctx.begin(glass, ui.mx, ui.my)
        try {
            val now = System.nanoTime()
            ui.frameDt = if (lastNanos == 0L) 16f else ((now - lastNanos) / 1e6f).coerceAtMost(50f)
            lastNanos = now
            grid.tick()
            tracks.tick()
            artistPage.tick()
            settings.tick()
            comments.tick()

            // 滑条在 settings.tick() 里更新，整帧的背景、设置面板和播放栏共用更新后的配色。
            ui.colors = when {
                !appearance.modernLayout -> PlayerPalette.CLASSIC
                appearance == PlayerAppearance.DARK || ScreenState.page == Page.LYRICS -> PlayerPalette.DARK
                else -> PlayerPalette.light(module.lightBackgroundBrightness.value)
            }

            ui.hits.clear()
            ui.beginTextFrame()
            settings.beginFrame()
            ui.mt.clear()
            ui.beginTips()
            tracks.beginFrame()
            CoverCache.upload()
            login.uploadQr()

            ctx.pushScale(scale, scale, 1f)
            ctx.pushOpacity(alpha)
            ctx.drawShape(LayoutBounds(0f, 0f, ui.lw, ui.lh), ShapeStyle(MENU_SHADE))
            drawWindow(alpha)
            // 播放栏浮在内容上面：先把内容的文字画出来，再把画好的内容截成玻璃背景，
            // 这样列表滚到播放栏下面时会模糊地透出来，而不是被整个盖住
            ctx.popOpacity()
            ctx.popTransform()
            ctx.noScissor()
            ui.mt.flush(scale)

            // Menus must cover both immediate Latin text and the page's deferred CJK text.
            ctx.pushScale(scale, scale, 1f)
            ctx.pushOpacity(alpha)
            settings.drawOverlay()
            ctx.popOpacity()
            ctx.popTransform()
            ctx.noScissor()
            ui.mt.flush(scale)
            ctx.recaptureBackdrop()
            ctx.pushScale(scale, scale, 1f)
            ctx.pushOpacity(alpha)
            // 右键菜单开着：播放栏里鼠标在菜单下面也不算悬停（菜单自己画的时候要能悬停）
            ui.popup = if (songMenu.isOpen) songMenu.rect else null
            drawBar()
            ui.popup = null
            if (ui.modern && !ui.lyricsScreen) sidebar.drawSourceOverlay()
            songMenu.draw()
            ctx.popOpacity()
            ctx.popTransform()
            ctx.noScissor()
            ui.mt.flush(scale)

            if (login.visible) {
                // 登录框是模态的：底下的按钮不弹悬浮提示，只留登录框自己的
                ui.beginTips()
                ctx.pushScale(scale, scale, 1f)
                ctx.pushOpacity(alpha)
                login.draw()
                ctx.popOpacity()
                ctx.popTransform()
                ui.mt.flush(scale)
            }
            // 悬浮提示画在最上面（登录框之后）
            ctx.pushScale(scale, scale, 1f)
            ctx.pushOpacity(alpha)
            ui.drawTips()
            ctx.popOpacity()
            ctx.popTransform()
            ui.mt.flush(scale)
        } finally {
            ctx.end()
        }
    }

    // ---------------------------------------------------------------- 窗口位置和大小

    /** 拖动窗口时改的是哪里 */
    private enum class Grab(val x: Int, val y: Int) {
        MOVE(0, 0), LEFT(-1, 0), RIGHT(1, 0), TOP(0, -1), BOTTOM(0, 1),
        TOP_LEFT(-1, -1), TOP_RIGHT(1, -1), BOTTOM_LEFT(-1, 1), BOTTOM_RIGHT(1, 1)
    }

    internal val resizeAxis get() = if (login.visible || closingAt != 0L || closed) null
        else (grab ?: grabAt(ui.mx, ui.my))?.let { CursorShape.resize(it.x, it.y) }
    internal val pointerShape get() = when {
        login.visible || songMenu.isOpen || closingAt != 0L || closed -> null
        ui.draggingText -> ui.textCursor
        grab != null -> resizeAxis
        else -> resizeAxis ?: ui.textCursor
    }
    internal val resizePreview get() = if (grab == Grab.MOVE) null else dragWin
    internal val captureWindow get() = winRect
    internal fun captureResize(dx: Int, dy: Int) {
        val x = winRect.right.toInt() - 2
        val y = winRect.bottom.toInt() - 2
        check(beginWindowDrag(x, y))
        dragWindow(x + dx, y + dy)
    }
    internal fun captureRelease() = endWindowDrag()

    /** 这一帧窗口的位置（不含打开动画的位移），拖动时用 */
    private var winRect = LayoutBounds()
    private var grab: Grab? = null
    private var grabStart = LayoutBounds()
    private var grabX = 0
    private var grabY = 0
    /** 拖动过程中的窗口；松开时存进设置 */
    private var dragWin: LayoutBounds? = null
    private var lastMoveClick = 0L

    /** Leave the game visible around a centered window. Double-clicking the title restores it. */
    private fun defaultWin(): LayoutBounds {
        val width = (ui.lw * 0.84f).coerceIn(min(MIN_WIN_W, ui.lw), 1280f)
        val height = (ui.lh * 0.86f).coerceIn(min(MIN_WIN_H, ui.lh), 840f)
        return LayoutBounds((ui.lw - width) / 2f, (ui.lh - height) / 2f, width, height)
    }

    /** 玩家调过的窗口（按现在的屏幕换算回来，不小于最小尺寸、不超出屏幕） */
    private fun savedWin(): LayoutBounds {
        if (captureSample?.modern != null) return defaultWin()
        val f = module.windowFrame() ?: return defaultWin()
        return fitWin(LayoutBounds(f[0] * ui.lw, f[1] * ui.lh, f[2] * ui.lw, f[3] * ui.lh))
    }

    private fun fitWin(b: LayoutBounds): LayoutBounds {
        val w = b.width.coerceIn(min(MIN_WIN_W, ui.lw), ui.lw)
        val h = b.height.coerceIn(min(MIN_WIN_H, ui.lh), ui.lh)
        return LayoutBounds(b.x.coerceIn(0f, ui.lw - w), b.y.coerceIn(0f, ui.lh - h), w, h)
    }

    /** 鼠标在窗口的哪条边 / 哪个角上（可以拖着改大小），或者顶部那条能拖着移动的地方；都不是返回 null */
    private fun grabAt(mx: Int, my: Int): Grab? {
        val w = winRect
        if (w.width <= 0f) return null
        val e = EDGE_GRAB
        val inX = mx >= w.x - e && mx <= w.right + e
        val inY = my >= w.y - e && my <= w.bottom + e
        if (!inX || !inY) return null
        val left = mx <= w.x + e
        val right = mx >= w.right - e
        val top = my <= w.y + e
        val bottom = my >= w.bottom - e
        return when {
            top && left -> Grab.TOP_LEFT
            top && right -> Grab.TOP_RIGHT
            bottom && left -> Grab.BOTTOM_LEFT
            bottom && right -> Grab.BOTTOM_RIGHT
            left -> Grab.LEFT
            right -> Grab.RIGHT
            top -> Grab.TOP
            bottom -> Grab.BOTTOM
            // 内容区上方那条空白（侧栏右边、页面标题上面）：拖着移动窗口
            my <= w.y + (if (ui.modern) 62f else MOVE_STRIP) &&
                mx >= w.x + (if (ui.modern) 210f else 234f) -> Grab.MOVE
            else -> null
        }
    }

    /** 按下鼠标：按在边 / 角 / 顶部空白上就开始拖，返回 true（这次点击不再交给别的东西） */
    private fun beginWindowDrag(mx: Int, my: Int): Boolean {
        val g = grabAt(mx, my) ?: return false
        if (g == Grab.MOVE) {
            if (ui.hits.any { it.first.contains(mx, my) }) return false
            val now = System.currentTimeMillis()
            // 双击顶部空白：恢复默认大小
            if (now - lastMoveClick < 350L) {
                lastMoveClick = 0L
                module.setWindowFrame(null)
                return true
            }
            lastMoveClick = now
        }
        grab = g
        grabStart = winRect
        grabX = mx
        grabY = my
        dragWin = winRect
        return true
    }

    private fun dragWindow(mx: Int, my: Int) {
        val g = grab ?: return
        val s = grabStart
        val dx = (mx - grabX).toFloat()
        val dy = (my - grabY).toFloat()
        var x1 = s.x; var y1 = s.y; var x2 = s.right; var y2 = s.bottom
        if (g == Grab.MOVE) {
            x1 += dx; x2 += dx; y1 += dy; y2 += dy
            val w = s.width; val h = s.height
            val x = x1.coerceIn(0f, ui.lw - w)
            val y = y1.coerceIn(0f, ui.lh - h)
            dragWin = LayoutBounds(x, y, w, h)
            return
        }
        val minW = min(MIN_WIN_W, ui.lw)
        val minH = min(MIN_WIN_H, ui.lh)
        if (g.x < 0) x1 = (s.x + dx).coerceIn(0f, (x2 - minW).coerceAtLeast(0f))
        if (g.x > 0) x2 = (s.right + dx).coerceIn(min(x1 + minW, ui.lw), ui.lw)
        if (g.y < 0) y1 = (s.y + dy).coerceIn(0f, (y2 - minH).coerceAtLeast(0f))
        if (g.y > 0) y2 = (s.bottom + dy).coerceIn(min(y1 + minH, ui.lh), ui.lh)
        dragWin = LayoutBounds(x1, y1, x2 - x1, y2 - y1)
    }

    /** 松开鼠标：把拖好的窗口存起来（按占屏幕的比例存） */
    private fun endWindowDrag() {
        val w = dragWin
        if (grab != null && w != null && w != grabStart && ui.lw > 0f && ui.lh > 0f) {
            module.setWindowFrame(floatArrayOf(w.x / ui.lw, w.y / ui.lh, w.width / ui.lw, w.height / ui.lh))
        }
        cancelWindowDrag()
    }

    internal fun cancelWindowDrag() {
        grab = null
        dragWin = null
    }

    /** 鼠标移到能改大小的边 / 角上时边框微微发亮（顶部那条移动用的空白不画任何东西） */
    private fun drawWindowHints() {
        val w = winRect
        val hover = grab ?: grabAt(ui.mx, ui.my)?.takeUnless {
            ui.modern && it == Grab.MOVE && ui.hits.any { hit -> hit.first.contains(ui.mx, ui.my) }
        }
        // 悬浮提示：能拖窗口大小 / 移动窗口的地方。锚点用窗口边/角的中点（固定位置，
        // 鼠标沿边移动时提示不会因为跟随鼠标而反复消失重开。
        if (hover != null && grab == null) {
            val label = I18n.text(if (hover == Grab.MOVE) "Drag to move the window" else "Drag to resize the window")
            val cx = (w.x + w.right) / 2f
            val cy = (w.y + w.bottom) / 2f
            val ax = when (hover) {
                Grab.LEFT, Grab.TOP_LEFT, Grab.BOTTOM_LEFT -> w.x
                Grab.RIGHT, Grab.TOP_RIGHT, Grab.BOTTOM_RIGHT -> w.right
                else -> cx
            }
            val ay = when (hover) {
                Grab.TOP, Grab.TOP_LEFT, Grab.TOP_RIGHT, Grab.MOVE -> w.y
                Grab.BOTTOM, Grab.BOTTOM_LEFT, Grab.BOTTOM_RIGHT -> w.bottom
                else -> cy
            }
            ui.tip(LayoutBounds(ax - 1f, ay - 1f, 2f, 2f), label)
        }
        val k = edgeGlow.tick(if (hover != null && hover != Grab.MOVE) 1f else 0f).coerceIn(0f, 1f)
        if (k > 0.01f) {
            val edge = if (ui.modern) ui.colors.secondary else Color.WHITE
            ui.ctx.drawShape(w, ShapeStyle(Color.TRANSPARENT, if (ui.modern) 0f else Theme.GLASS_WINDOW.radius,
                1.5f, edge.copy(a = 0.35f * k)))
        }
    }

    private val edgeGlow = Spring(300f, 26f)

    private fun drawWindow(alpha: Float) {
        val base = when (grab) {
            null -> savedWin()
            Grab.MOVE -> dragWin ?: grabStart
            else -> grabStart
        }
        winRect = base
        val win = LayoutBounds(base.x, base.y + (1f - alpha) * 12f, base.width, base.height)
        if (ui.modern) {
            drawModernWindow(win)
            return
        }
        ui.ctx.drawGlass(win, Theme.GLASS_WINDOW)

        val pad = 10f
        val sideW = 224f
        val barH = 88f
        val side = LayoutBounds(win.x + pad, win.y + pad, sideW, win.height - pad * 2)
        val mainX = side.right + pad + 8f
        val mainW = win.right - pad - 8f - mainX
        // 播放栏浮在内容上面：左右和底部留出间距；内容一直延伸到窗口底部，滚动时从播放栏后面经过
        val barX = mainX + 2f
        val barRect = LayoutBounds(barX, win.bottom - pad - 8f - barH, win.right - pad - 12f - barX, barH)
        val content = LayoutBounds(mainX, win.y + pad + 14f, mainW, win.bottom - pad - (win.y + pad + 14f))

        ui.popup = if (songMenu.isOpen) songMenu.rect else bar.popupRect.takeIf { it.width > 0f }
        sidebar.draw(side)
        ui.occluder = barRect
        ui.bottomInset = content.bottom - barRect.y + 10f
        drawContent(content)
        ui.occluder = null
        ui.popup = null
        this.barRect = barRect
    }

    private fun drawModernWindow(win: LayoutBounds) {
        val footer = 74f
        val bodyHeight = (win.height - footer).coerceAtLeast(0f)
        barRect = LayoutBounds(win.x, win.y + bodyHeight, win.width, footer)
        ui.bottomInset = 0f
        ui.popup = if (songMenu.isOpen) songMenu.rect else bar.popupRect.takeIf { it.width > 0f }

        val dark = ui.darkPlayer
        val track = if (dark) shownTrack else favoriteCoverTrack
        val image = track?.let {
            CoverCache.image("t:${it.key}") ?: run {
                CoverCache.track(it)
                null
            }
        }
        if (image !== paletteCover) {
            paletteCover = image
            coverTone = image?.let { CoverArt.coverPalette(it, minColorWeight = 0.01).firstOrNull() }?.let { Color.fromARGB(it) }
                ?.takeIf { maxOf(it.r, it.g, it.b) - minOf(it.r, it.g, it.b) > 0.06f }
        }
        val base = ui.colors.background
        val body = LayoutBounds(win.x, win.y, win.width, bodyHeight)
        val tone = coverTone
        val top = when {
            dark -> tone?.let { LYRICS_TOP.lerp(it, 0.10f) } ?: LYRICS_TOP
            tone != null -> base.lerp(tone.brighter(ui.colors.brightness), 0.21f)
            else -> base
        }
        if (dark) {
            ui.ctx.drawShape(body, ShapeStyle(top, bottomColor = base))
        } else {
            ui.card(body, base, 0f)
            if (tone != null) {
                ui.ctx.drawShape(LayoutBounds(win.x, win.y, win.width, bodyHeight * 0.62f), ShapeStyle(top, bottomColor = base))
            }
        }
        if (ui.lyricsScreen) {
            drawContent(body)
            drawClose(LayoutBounds(win.right - 46f, win.y + 18f, 28f, 28f))
        } else {
            val sidebarBase = ui.colors.sidebar
            val sideW = (win.width * 0.145f).coerceIn(156f, 218f)
            val pad = (win.width * 0.028f).coerceIn(18f, 40f)
            val side = LayoutBounds(win.x, win.y, sideW, bodyHeight)
            val sideTop = if (!dark && tone == null) sidebarBase else top.lerp(sidebarBase, 0.30f)
            ui.ctx.drawShape(side, ShapeStyle(sideTop, bottomColor = sidebarBase))
            sidebar.draw(side)
            val mainX = side.right + pad
            val mainWidth = win.right - pad - mainX
            sidebar.drawTopBar(LayoutBounds(mainX, win.y + 15f, mainWidth - 36f, 36f))
            drawClose(LayoutBounds(win.right - pad - 28f, win.y + 19f, 28f, 28f))
            if (!songMenu.isOpen) sidebar.sourcePopup?.let { ui.popup = it }
            val topInset = 78f
            drawContent(LayoutBounds(mainX, win.y + topInset, mainWidth, (bodyHeight - topInset).coerceAtLeast(0f)))
        }
        ui.popup = null
    }

    private fun drawClose(box: LayoutBounds) {
        if (ui.hover(box)) ui.card(box, ui.colors.hover, 6f)
        ui.icon("×", box.x + box.width / 2f, box.y + box.height / 2f, 17f, ui.colors.secondary)
        ui.hits += box to ::close
        ui.tip(box, I18n.text("Close"))
    }

    internal val shownTrack: NeteaseTrack? get() = captureSample?.track ?: MusicPlayer.shownTrack
    internal val playing: Boolean get() = captureSample?.modern?.playing ?: (MusicPlayer.shownState == MusicPlayer.State.PLAYING)
    internal val playlists: List<NeteasePlaylist> get() = captureSample?.modern?.playlists ?: Library.playlists
    internal val homeCharts: List<NeteasePlaylist> get() = captureSample?.modern?.charts ?: Library.charts.orEmpty()

    internal val favoriteCoverTrack: NeteaseTrack?
        get() {
            val tracks = ScreenState.opened?.takeIf { ScreenState.page == Page.PLAYLIST && it.favorite }
                ?.let { playlistTracks(it.id) }
            if (tracks !== lastFavoriteTracks) {
                lastFavoriteTracks = tracks
                lastFavoriteCoverTrack = tracks?.maxByOrNull(NeteaseTrack::playlistAddedAt)
            }
            return lastFavoriteCoverTrack
        }

    internal fun playlistTracks(id: Long): List<NeteaseTrack>? {
        val catalog = captureSample?.modern
        return if (catalog != null && catalog.favorite.id == id) catalog.favoriteTracks else Library.tracks(id)
    }

    /** 这一帧播放栏的位置（[drawWindow] 里算好，内容画完之后再画播放栏） */
    private var barRect = LayoutBounds()

    private fun drawBar() {
        // 播放栏画在最上面，点击也要先轮到它（点到的是第一个命中的区域）
        val before = ui.hits.size
        bar.draw(barRect)
        val barHits = ui.hits.subList(before, ui.hits.size).toList()
        repeat(barHits.size) { ui.hits.removeAt(ui.hits.size - 1) }
        // 播放栏的空白处也要挡住点击，不然会点到底下那首歌
        ui.hits.addAll(0, barHits + listOf(barRect to {}))
        drawWindowHints()
    }

    private fun drawContent(area: LayoutBounds) {
        // 底部小字只在有提示（读取失败等）时显示
        val foot = I18n.message(Library.status)
        // 提示文字放在播放栏上面，不被它挡住
        if (foot.isNotEmpty()) ui.text(ui.trim(foot, area.width, 10f, Theme.FONT_SEMIBOLD), area.x, area.bottom - ui.bottomInset - 13f, 10f, RED, Theme.FONT_SEMIBOLD)
        val body = LayoutBounds(area.x, area.y, area.width, area.height - (if (foot.isNotEmpty()) 18f else 4f))
        // 滚轮区域：哪一页画了，哪一页才有
        grid.area = LayoutBounds()
        tracks.area = LayoutBounds()
        settings.area = LayoutBounds()
        artistPage.area = LayoutBounds()
        comments.area = LayoutBounds()
        listeningPage.area = LayoutBounds()
        lyricsPage.area = LayoutBounds()
        requestsPage.area = LayoutBounds()

        val s = ScreenState
        // 设置页的标签切换有自己的过渡动画，不算换页（否则整页会从透明重新淡入，看起来闪一下）
        // 列表 / 封面墙切换有自己的过渡动画，不算换页（否则整页会从透明重新淡入，看起来闪一下）
        val key = "${s.page}|${s.opened?.id}|${s.lastQuery}|${s.artist?.source}|${s.artist?.id}|${s.artist?.name}"
        if (key != pageKey) {
            pageKey = key
            ui.pageAt = System.currentTimeMillis()
            tracks.onPageChanged()
            if (s.page != Page.SETTINGS) settings.clearSearch()
            if (s.page != Page.LISTENING) listeningPage.click(null)
            if (s.page != Page.REQUESTS) leaveRequests()
        }

        when (s.page) {
            Page.HOME -> {
                if ((MusicSources.selected == MusicSource.APPLE && captureSample?.modern == null) || captureSample?.apple == true) {
                    val cards = captureSample?.takeIf { it.apple }?.appleCards
                        ?: Library.recommend ?: AppleMusicSource.shortcuts()
                    val status = if (captureSample?.apple == true) I18n.text("Catalog and personal library")
                        else AppleWebPlayer.message.ifBlank { I18n.text("Catalog and personal library") }
                    grid.draw(body, "Apple Music", I18n.message(status), cards, Library.recommendLoading && cards.isEmpty())
                    return
                }
                val rec = captureSample?.modern?.recommendations ?: Library.recommend
                val items = if (rec.isNullOrEmpty()) playlists else rec
                val label = if (rec.isNullOrEmpty()) I18n.text("Your playlists") else I18n.text("Recommended playlists")
                if (ui.modern) grid.drawHome(body, items, rec.isNullOrEmpty(), Library.recommendLoading)
                else grid.draw(body, I18n.text("Welcome to ${FancyMusic.NAME}!"), "$label · ${items.size}", items, Library.recommendLoading && items.isEmpty())
            }
            Page.CHARTS -> {
                val c = Library.charts ?: emptyList()
                grid.draw(body, I18n.text("Charts"), I18n.format("%d charts", c.size), c, Library.chartsLoading)
            }
            Page.SETTINGS -> settings.draw(body)
            Page.ARTIST -> artistPage.draw(body)
            Page.COMMENTS -> comments.draw(body)
            Page.FANQIE -> fanqie.draw(body)
            Page.LISTENING -> listeningPage.draw(body)
            Page.LYRICS -> lyricsPage.draw(body)
            Page.REQUESTS -> requestsPage.draw(body)
            else -> tracks.draw(body)
        }
    }

    // ---------------------------------------------------------------- 鼠标

    fun mouseClicked(mouseButton: Int) {
        if (closingAt != 0L || closed || grab != null) return
        val mx = ui.mx
        val my = ui.my
        if (login.visible) {
            login.mouseClicked(mx, my, mouseButton)
            return
        }
        if (mouseButton == 0 && beginWindowDrag(mx, my)) return
        if (mouseButton == 0 && settings.resetKeyAt(mx, my)) return
        if (settings.bindMouse(mouseButton)) return
        val mouseKey = Keys.mouse(mouseButton)
        if (mouseKey == module.openKey.value) {
            if (!openKeyHeld) {
                openKeyHeld = true
                module.consumeOpenKey()
                close()
            }
            return
        }
        if (module.handleHotkey(mouseKey)) return
        // 鼠标侧键 / 右键：在歌曲列表的某一行上弹出右键菜单，其它地方还是返回上一页
        if (mouseButton == 1 || mouseButton == 3) {
            tracks.cancelQueueDrag()
            if (songMenu.isOpen) {
                songMenu.close()
                return
            }
            // 评论页没有右键菜单，右键不触发"返回"，免得误退
            if (ScreenState.page == Page.COMMENTS) return
            // 播放栏（含它周围那条边距）和它上面浮着的面板挡着列表：右击这里还是返回上一页，
            // 别弹出它们底下那首歌的菜单
            if ((barRect.height > 0f && my >= barRect.y - 12f) || bar.popupRect.contains(mx, my)) {
                goBack()
                return
            }
            if(ScreenState.page==Page.FANQIE && fanqie.menuAt(mx,my,songMenu))return
            val target = tracks.trackAt(mx, my)
            if (target != null) {
                val item = ContextMenu.Item(I18n.text("Send to request queue"), PointSongBridge.canSend(target)) {
                    PointSongBridge.send(target)
                }
                songMenu.show(listOf(item), mx, my)
                return
            }
            goBack()
            return
        }
        if (mouseButton != 0) return
        // 右键菜单开着：点菜单项就执行，点别处只关菜单（这一下不传给下面的列表）
        if (songMenu.isOpen) {
            songMenu.mouseDown(mx, my)
            return
        }
        if (bar.mouseDown(mx, my)) return
        if (tracks.scrollbarDown(mx, my)) return
        val hit = ui.hits.firstOrNull { it.first.contains(mx, my) }
        if (ScreenState.page == Page.FANQIE) fanqie.onClickElsewhere(hit)
        settings.onClickElsewhere(hit)
        listeningPage.click(hit)
        requestsPage.click(hit)
        comments.onClickElsewhere(hit)
        if (hit == null || hit.first !== sidebar.searchRect) sidebar.searchFocused = false
        if (hit == null || !sidebar.isMenuHit(hit.first)) sidebar.menuOpen = false
        if (hit == null || hit.first !== tracks.filterRect) tracks.filterFocused = false
        if (!bar.popupRect.contains(mx, my) && tracks.queueMouseDown(mx, my)) return
        if (!bar.popupRect.contains(mx, my) && tracks.coverMouseDown(mx, my) { hit?.second?.invoke() }) return
        hit?.second?.invoke()
    }

    /** 按住鼠标拖动时调用 */
    fun mouseDragged() {
        if (closingAt != 0L || closed || ui.draggingText) return
        if (grab != null) {
            dragWindow((platform.mouseX / ui.scale).toInt(), (platform.mouseY / ui.scale).toInt())
            return
        }
        if (tracks.sbDragging) {
            tracks.scrollbarDrag((platform.mouseY / ui.scale).toInt())
            return
        }
        if (!login.visible && tracks.coverMouseMove((platform.mouseX / ui.scale).toInt())) return
        if (!login.visible) bar.mouseDrag(ui.mx, ui.my)
    }

    fun mouseReleased(mouseButton: Int) {
        if (module.openKey.value < 0) openKeyHeld = false
        if (mouseButton == 0 && ui.draggingText) {
            ui.mx = (platform.mouseX / ui.scale).toInt()
            ui.my = (platform.mouseY / ui.scale).toInt()
            ui.releaseText()
            return
        }
        if (grab != null) {
            if (mouseButton == 0) {
                mouseDragged()
                endWindowDrag()
            }
            return
        }
        if (mouseButton == 0) {
            val mx = (platform.mouseX / ui.scale).toInt()
            val my = (platform.mouseY / ui.scale).toInt()
            if (closingAt == 0L && !closed && !login.visible && !bar.popupRect.contains(mx, my)) {
                tracks.queueMouseUp(mx, my)
                tracks.coverMouseUp(mx, my)
            } else {
                tracks.cancelQueueDrag()
                tracks.cancelCoverDrag()
            }
        }
        bar.mouseUp()
        tracks.scrollbarUp()
        settings.stopDrag()
    }

    /** 滚轮：[wheel] 正数向上；(x, y) 是滚动时鼠标的窗口像素位置 */
    fun scroll(wheel: Int, x: Int, y: Int) {
        if (closingAt != 0L || closed) return
        if (wheel == 0 || login.visible) return
        val lx = (x / ui.scale).toInt()
        val ly = (y / ui.scale).toInt()
        // 按住 Ctrl 滚得快十倍
        val step = (if (wheel > 0) -3 else 3) * (if (platform.ctrlDown) 10 else 1)
        when {
            bar.add.open && bar.add.panelRect.contains(lx, ly) -> bar.add.scroll(wheel)
            settings.area.contains(lx, ly) -> settings.scroll(wheel)
            ScreenState.page == Page.FANQIE && fanqie.area.contains(lx, ly) -> fanqie.scroll(step)
            listeningPage.area.contains(lx, ly) -> listeningPage.scroll(wheel)
            lyricsPage.area.contains(lx, ly) -> lyricsPage.scroll(wheel)
            requestsPage.area.contains(lx, ly) -> requestsPage.scroll(wheel)
            sidebar.listArea.contains(lx, ly) -> sidebar.scrollBy(step)
            grid.area.contains(lx, ly) -> grid.scroll(wheel)
            artistPage.area.contains(lx, ly) -> artistPage.scroll(wheel)
            comments.area.contains(lx, ly) -> comments.scroll(wheel)
            tracks.area.contains(lx, ly) -> tracks.scroll(wheel, step)
        }
    }

    // ---------------------------------------------------------------- 键盘

    /** 按键：[keyCode] 是 [Keys] 键码 */
    fun keyTyped(typedChar: Char, keyCode: Int, repeat: Boolean = false) {
        if (grab != null) {
            if (keyCode == Keys.ESCAPE) cancelWindowDrag()
            return
        }
        if (closingAt != 0L || closed) {
            if (keyCode == module.openKey.value) module.consumeOpenKey()
            return
        }
        // 右键菜单开着：任意键先只关掉菜单（ESC 不会顺带把整个播放器关了）
        if (songMenu.isOpen) {
            songMenu.close()
            return
        }
        if (login.visible) {
            login.keyTyped(keyCode)
            return
        }
        if (keyCode == Keys.ESCAPE && bar.timerOpen) { bar.timerOpen=false;return }
        if (keyCode == Keys.ESCAPE && tracks.cancelQueueDrag()) return
        if (handleDebugKey(keyCode, repeat)) return
        // 正在输入 / 录按键的地方先拿走按键
        if (settings.keyTyped(typedChar, keyCode)) return
        if (ScreenState.page == Page.FANQIE && !sidebar.searchFocused && fanqie.key(typedChar, keyCode)) return
        if (ScreenState.page == Page.LISTENING && listeningPage.keyTyped(typedChar, keyCode)) return
        if (ScreenState.page == Page.REQUESTS && requestsPage.keyTyped(typedChar, keyCode)) return
        if (sidebar.keyTyped(typedChar, keyCode)) return
        if (tracks.filterKeyTyped(typedChar, keyCode)) return
        if (comments.keyTyped(typedChar, keyCode)) return
        if (keyCode != Keys.NONE && keyCode == module.openKey.value) {
            if (!openKeyHeld) {
                openKeyHeld = true
                module.consumeOpenKey()
                close()
            }
            return
        }
        // 自己设的快捷键在播放器里也能用
        if (keyCode != Keys.ESCAPE && keyCode != module.openKey.value && module.handleHotkey(keyCode)) return
        if (tracks.shortcutBefore(keyCode)) return
        when {
            // 其它页面 Ctrl+F 是全网搜索
            platform.ctrlDown && keyCode == Keys.F && !ui.lyricsScreen -> sidebar.focusSearch()
            keyCode == Keys.SPACE -> MusicPlayer.togglePause()
            keyCode == Keys.BACK -> goBack()
            tracks.coverflowKey(keyCode) -> {}
            keyCode == Keys.RIGHT -> MusicPlayer.seek(MusicPlayer.positionMs + 5000)
            keyCode == Keys.LEFT -> MusicPlayer.seek(MusicPlayer.positionMs - 5000)
            keyCode == Keys.ESCAPE -> if (ui.lyricsScreen) goBack() else close()
        }
    }

    private fun handleDebugKey(keyCode: Int, repeat: Boolean): Boolean {
        if (debugKeyProgress == DEBUG_KEYS.size) return false
        if (openDebug == null || ScreenState.page != Page.SETTINGS || textInputActive ||
            settings.capturingKey || platform.ctrlDown) {
            debugKeyProgress = 0
            return false
        }
        if (keyCode <= Keys.NONE) return false
        if (repeat) return debugKeyProgress > 0 || keyCode == DEBUG_KEYS[0]
        if (keyCode == DEBUG_KEYS[debugKeyProgress]) {
            debugKeyProgress++
            return true
        }
        if (debugKeyProgress == 0) return false
        debugKeyProgress = 0
        return true
    }

    private fun setPage(page: Page) {
        if (ScreenState.page != page) debugKeyProgress = 0
        ScreenState.page = page
    }

    /** 松开打开键后，下一次按下才是关闭；长按重复事件不算新按下。 */
    fun keyReleased(keyCode: Int) {
        if (keyCode == module.openKey.value) openKeyHeld = false
    }
}

private val DEBUG_KEYS = intArrayOf(Keys.UP, Keys.UP, Keys.DOWN, Keys.DOWN,
    Keys.LEFT, Keys.RIGHT, Keys.LEFT, Keys.RIGHT, Keys.B, Keys.A)

/** 播放器窗口最小多大（逻辑像素）：再小侧栏和播放栏就排不下了 */
private const val MIN_WIN_W = 880f
private const val MIN_WIN_H = 480f
/** 窗口边缘里外多宽算"按在边上"（可以拖着改大小） */
private const val EDGE_GRAB = 6f
/** 窗口顶部多高的空白能拖着移动 */
private const val MOVE_STRIP = 22f
private val MENU_BACKGROUND = Color.fromHex("#13161C")
private val GRAYSCALE_BACKGROUND = Color.fromHex("#747474")
private val MENU_SHADE = Color(0f, 0f, 0f, 0.22f)
private val LYRICS_TOP = Color.fromHex("#3C474B")
