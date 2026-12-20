package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.i18n.I18n

import com.Lilith.FMusic.dango.FancyClient
import com.Lilith.FMusic.dango.FancyMusic
import com.Lilith.FMusic.dango.music.CoverCache
import com.Lilith.FMusic.dango.music.MusicScreen
import com.Lilith.FMusic.dango.music.NeteaseApi
import com.Lilith.FMusic.dango.music.NeteasePlaylist
import com.Lilith.FMusic.dango.music.CloudDrives
import com.Lilith.FMusic.dango.music.AppleWebPlayer
import com.Lilith.FMusic.dango.music.MusicSource
import com.Lilith.FMusic.dango.music.MusicSources
import com.Lilith.FMusic.dango.music.NativeAccounts
import com.Lilith.FMusic.dango.platform.Keys
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.Vec2
import com.Lilith.FMusic.dango.ui.ShadowStyle
import com.Lilith.FMusic.dango.ui.GlassStyle
import com.Lilith.FMusic.dango.ui.ShapeStyle
import com.Lilith.FMusic.dango.ui.Theme
import com.Lilith.FMusic.dango.utils.Color

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 左侧玻璃侧栏：搜索框 / 主页 · 排行榜 · 正在播放 · 一起听 / 我的歌单 / 设置 / 账号。
 * 选中项下面有一块"果冻"选中块：上下两条边分开动，前面那条边 220ms、后面那条 380ms，拉伸着滑过去。
 */
internal class Sidebar(private val screen: MusicScreen) {
    private val ui = screen.ui

    // 搜索框
    var searchText = ""
        private set
    private var pendingHighSurrogate: Char? = null
    var searchFocused = false
        set(value) {
            field = value
            pendingHighSurrogate = null
        }
    /** 输入光标在 searchText 里的位置（0..length） */
    var searchCursor = 0
        private set
    var searchRect = LayoutBounds()
        private set

    // 本帧画出来的那段文字：鼠标点进来时按它把点击位置换算回字符下标
    private var searchTextLeft = 0f
    private var searchView = SearchView("", 0, 0f, 0, 0, 0f)

    // 歌单列表：滚动目标（行）和平滑后的当前位置
    var listArea = LayoutBounds()
        private set
    private var scroll = 0
    private var scrollPos = 0f
    private class PlaylistRow(val label: String, val playlist: NeteasePlaylist? = null)

    // 选中块：本帧算出的目标，下一帧往那里动
    private var selKey = ""
    private var selTarget: LayoutBounds? = null
    private var pillKey = ""
    private var pillTop = 0f
    private var pillBot = 0f
    private var pillAlpha = 0f
    private var pillFromTop = 0f
    private var pillFromBot = 0f
    private var pillAt = 0L
    private var pillDown = false

    private val MENU_ITEM_H = 30f

    /** 音源菜单的液态玻璃：比侧栏更暗、更磨砂，保证上面的字看得清 */
    private val MENU_GLASS = GlassStyle(
        radius = 14f,
        tint = Color(0.05f, 0.05f, 0.07f, 0.55f),
        maxLuma = 0.22f,
        saturation = 1.4f,
        frost = 0.9f,
        refraction = 12f,
        bevel = 12f,
        dispersion = 0.3f,
        highlight = 1.1f,
        shadow = ShadowStyle(Color(0f, 0f, 0f, 0.30f), 18f, Vec2(0f, -4f)),
    )

    /** 底部账号栏的音源菜单是否展开 */
    var menuOpen = false
    /** 本帧音源菜单和打开它的按钮的区域（点到这些以外的地方就收起菜单） */
    private val menuRects = mutableListOf<LayoutBounds>()

    fun isMenuHit(b: LayoutBounds): Boolean = menuRects.any { it === b }

    // 音源菜单的弹簧动画：sw 横向、sh 纵向的展开程度（0 收起，1 展开；弹出时会略微冲过 1 再弹回来）
    private var sw = 0f
    private var vw = 0f
    private var sh = 0f
    private var vh = 0f
    private var frameNanos = 0L

    // 搜索框：聚焦程度（聚焦时略微冲过 1 再回来）、点一下 / 回车时的轻微回弹
    private val searchFocus = Spring(260f, 17f)
    private val searchPress = Spring(420f, 13f)
    // 设置按钮：选中程度（颜色渐变）、点击时先缩一下再弹回来
    private val settingsOn = Spring(240f, 24f)
    private val settingsPress = Spring(420f, 13f)
    /** 上一帧音源按钮的位置：菜单从这里"长"出来、缩回这里 */
    private var chipRect = LayoutBounds()
    val sourcePopup: LayoutBounds?
        get() = if (ui.modern && menuOpen) {
            val height = 16f + MusicSource.entries.size * MENU_ITEM_H + if (loggedIn(MusicSources.selected)) 9f + MENU_ITEM_H else 0f
            LayoutBounds(chipRect.right - 196f, chipRect.bottom + 9f, 196f, height)
        } else null

    /** 菜单正在显示（展开中、展开着或正在收起） */
    private val menuVisible: Boolean get() = menuOpen || sw > 0.004f || sh > 0.004f

    fun scrollBy(rows: Int) {
        scroll += rows
    }

    fun draw(side: LayoutBounds) {
        val ctx = ui.ctx
        val page = ScreenState.page
        if (!ui.modern) {
            ctx.drawGlass(side, Theme.GLASS_SIDEBAR)
            drawSelectionPill(side)
        }
        var newKey = ""
        var newTarget: LayoutBounds? = null
        val x = side.x + 12f
        val iw = side.width - 24f
        var y = side.y + 12f
        val compact = ui.modern && side.height < 480f

        menuRects.clear()
        val now = System.nanoTime()
        val dt = if (frameNanos == 0L) 0.016f else ((now - frameNanos) / 1e9f).coerceIn(0f, 0.05f)
        frameNanos = now
        stepMenu(dt)
        searchFocus.step(if (searchFocused) 1f else 0f, dt)
        searchPress.step(0f, dt)
        settingsOn.step(if (page == Page.SETTINGS) 1f else 0f, dt)
        settingsPress.step(0f, dt)
        val menuNow = if (!ui.modern && menuVisible) menuRect(side) else null
        if (ui.modern) {
            val badge = LayoutBounds(x + 9f, side.y + 18f, 25f, 25f)
            ui.card(badge, RED, 12.5f)
            ui.icon("♫", badge.x + 12.5f, badge.y + 12.5f, 14f, Color.WHITE)
            ui.text(FancyMusic.NAME, badge.right + 9f, badge.y + 5f, 15f, ui.colors.text, Theme.FONT_SEMIBOLD)
            y = side.y + if (compact) 59f else 78f
        } else {
            drawSearch(LayoutBounds(x, y, iw, 32f))
            y += 42f
        }

        fun section(label: String) {
            ui.text(label, x + 2f, y, 10f, ui.colors.tertiary, Theme.FONT_SEMIBOLD)
            y += 16f
        }

        fun nav(glyph: String, label: String, active: Boolean, redIcon: Boolean, action: () -> Unit) {
            val inset = if (ui.modern) 14f else 6f
            val height = if (compact) 24f else 30f
            val row = LayoutBounds(side.x + inset, y, side.width - inset * 2f, height)
            if (active) {
                if (ui.modern) ui.card(row, RED, 7f)
                else {
                    newKey = "nav:$glyph"
                    newTarget = row
                }
            } else if (ui.hover(row)) {
                ui.card(row, ui.colors.hover, 9f)
            }
            val iconColor = when {
                ui.modern && active -> Color.WHITE
                active || redIcon -> RED
                else -> ui.colors.secondary
            }
            val textColor = if (ui.modern && active) Color.WHITE else if (active) ui.colors.text else ui.colors.secondary
            ui.icon(glyph, row.x + 16f, row.y + height / 2f, 12f, iconColor)
            ui.text(ui.trim(label, row.width - 38f, 12f, Theme.FONT_MEDIUM), row.x + 32f, row.y + height / 2f - 6f,
                12f, textColor, Theme.FONT_MEDIUM)
            ui.hits += row to action
            y += height + if (ui.modern) 4f else 2f
        }

        fun footer() {
            if (ui.modern) return
            val settingsY = side.bottom - 84f
            if (menuNow == null || menuNow.y > settingsY + 32f) drawSettingsButton(x, iw, settingsY, page)
            drawAccount(LayoutBounds(side.x + 6f, side.bottom - 46f, side.width - 12f, 40f))
            if (menuNow != null) drawSourceMenu(LayoutBounds(side.x + 6f, menuTop(side), side.width - 12f, 0f), menuRect(side))
        }
        if (MusicSources.selected == MusicSource.FANQIE) {
            listArea = LayoutBounds()
            section(I18n.text("Audiobooks"))
            for(tab in FanqiePage.Tab.values()){
                nav(tab.icon,tab.title,page==Page.FANQIE && screen.fanqie.tab==tab,false) {
                    screen.go(Page.FANQIE)
                    screen.fanqie.open(tab)
                }
            }
            nav("♫", I18n.text("Queue"), page == Page.QUEUE, false) { screen.go(Page.QUEUE) }

            footer()
            selKey = newKey
            selTarget = newTarget
            return
        }
        if (!ui.modern) section(FancyMusic.NAME)
        nav("⌂", I18n.text("Home"), page == Page.HOME, true) { screen.go(Page.HOME) }
        if (!ui.modern) section(I18n.text("DISCOVER"))
        nav("▤", I18n.text("Charts"), page == Page.CHARTS, false) { screen.go(Page.CHARTS) }
        nav("♫", I18n.text("Now Playing"), page == Page.QUEUE, false) { screen.go(Page.QUEUE) }
        nav("♬", I18n.text("Listening rooms"), page == Page.LISTENING, false) { screen.go(Page.LISTENING) }
        nav("♪", I18n.text("Bilibili requests"), page == Page.REQUESTS, false) { screen.go(Page.REQUESTS) }
        nav("♫", I18n.text("FMusic point song"), false, false, screen.openPointSong)
        val playlists = screen.playlists
        // 云盘是固定入口，不跟着歌单滚动；列表未加载完时也允许直接打开。
        CloudDrives.entry(MusicSources.selected)?.let { cloud ->
            nav("☁", I18n.text("Cloud drive"), page == Page.PLAYLIST && ScreenState.opened?.id == cloud.id, false) {
                screen.openPlaylist(cloud, null)
            }
        }
        if (ui.modern) {
            ui.card(LayoutBounds(x + 8f, y + 8f, iw - 16f, 1f), ui.colors.line, 0f)
            y += 22f
        } else y += 4f
        section(I18n.text("MY PLAYLISTS"))
        if (ui.modern) playlists.firstOrNull { it.favorite }?.let { favorite ->
            nav("♥", favorite.name, page == Page.PLAYLIST && ScreenState.opened?.id == favorite.id, false) {
                screen.openPlaylist(favorite, null)
            }
        }

        // 歌单列表（底部留出按钮和账号的位置）
        val rowH = 30f
        val footerH = if (ui.modern) 14f else 92f
        val listInset = if (ui.modern) 14f else 6f
        listArea = LayoutBounds(side.x + listInset, y, side.width - listInset * 2f, (side.bottom - footerH - y).coerceAtLeast(0f))
        val rows = max(1, (listArea.height / rowH).toInt())
        val cloudId = CloudDrives.id(MusicSources.selected)
        val list = playlists.filterNot { it.id == cloudId || (ui.modern && it.favorite) }
        val entries = if (ui.modern) buildList {
            val (created, saved) = list.partition { it.owned }
            for ((label, group) in listOf("Created playlists" to created, "Saved playlists" to saved)) {
                if (group.isEmpty()) continue
                add(PlaylistRow(I18n.text(label)))
                group.forEach { add(PlaylistRow(it.name, it)) }
            }
        } else list.map { PlaylistRow(it.name, it) }
        scroll = scroll.coerceIn(0, max(0, entries.size - rows))
        scrollPos = ui.easeScroll(scrollPos, scroll, rows * 3)
        val first = kotlin.math.floor(scrollPos).toInt()
        val frac = scrollPos - first
        // 音源菜单打开时，歌单只画到菜单上沿：文字是最后统一画的，不让出来会透过菜单显示
        val listShown = if (menuNow != null) LayoutBounds(listArea.x, listArea.y, listArea.width,
            max(0f, kotlin.math.min(listArea.bottom, menuNow.y - 4f) - listArea.y)) else listArea
        ui.beginClip(listShown)
        for (r in 0..rows) {
            val i = first + r
            if (i < 0) continue
            if (i >= entries.size) break
            val entry = entries[i]
            val row = LayoutBounds(listArea.x, listArea.y + (r - frac) * rowH, listArea.width, rowH - 2f)
            val p = entry.playlist
            if (p == null) {
                ui.card(LayoutBounds(row.x + 6f, row.y + 2f, row.width - 12f, 1f), ui.colors.line, 0f)
                ui.text(entry.label, row.x + 6f, row.y + 13f, 10.5f, ui.colors.tertiary, Theme.FONT_SEMIBOLD)
                continue
            }
            val active = page == Page.PLAYLIST && ScreenState.opened?.id == p.id
            if (active) {
                if (ui.modern) ui.card(row, RED, 7f)
                else {
                    newKey = "pl:${p.id}"
                    newTarget = row
                }
            } else if (ui.hover(row)) {
                ui.card(row, ui.colors.hover, 9f)
            }
            val liked = p.favorite
            // 歌单封面的小缩略图；"我喜欢的音乐"和还没加载出封面的照旧画图标
            val thumb = if (liked || p.coverUrl.isEmpty()) null else CoverCache.playlistRounded(p, 0.25f)
            if (thumb != null) ui.drawCover(LayoutBounds(row.x + 9f, row.y + 5f, 18f, 18f), thumb)
            else ui.icon(if (liked) "♥" else "≡", row.x + 18f, row.y + 14f, 12f,
                if (ui.modern && active) Color.WHITE else if (liked || active) RED else ui.colors.secondary)
            val c = if (ui.modern && active) Color.WHITE else if (active || p.owned) ui.colors.text else ui.colors.secondary
            ui.text(ui.trim(entry.label, row.right - 8f - (row.x + 34f), 12f), row.x + 34f, row.y + 9f, 12f, c)
            ui.hits += row.intersect(listShown) to { screen.openPlaylist(p, null) }
        }
        ui.endClip()
        if (playlists.isEmpty() && listArea.height >= 24f && (menuNow == null || listArea.y + 18f < menuNow.y)) {
            val loggedIn = if (MusicSources.selected == MusicSource.APPLE) AppleWebPlayer.authorized else loggedIn(MusicSources.selected)
            val msg = if (Library.playlistsLoading) I18n.text("Loading...") else if (loggedIn) I18n.text("No playlists") else I18n.text("Log in to see your playlists")
            ui.text(msg, x + 2f, listArea.y + 6f, 11f, ui.colors.tertiary)
            if (Library.playlistsLoading) ui.progressBar(LayoutBounds(x + 2f, listArea.y + 24f, iw - 4f, 3f), null)
        }

        // 设置按钮（歌单会在打开播放器时自动刷新，不需要刷新按钮）；被音源菜单盖住时不画
        footer()

        // 下一帧选中块往这里动
        selKey = newKey
        selTarget = newTarget
    }

    fun drawTopBar(bar: LayoutBounds) {
        val back = LayoutBounds(bar.x, bar.y + 2f, 27f, 32f)
        val canGoBack = ScreenState.page == Page.SETTINGS || ScreenState.backPage != null || ScreenState.trail.isNotEmpty()
        ui.ctx.drawShape(back, ShapeStyle(if (canGoBack && ui.hover(back)) ui.colors.hover else Color.TRANSPARENT, 7f, 1f, ui.colors.line))
        Theme.drawChevron(ui.ctx, back.x + 13.5f, back.y + 16f, 12f, 180f, if (canGoBack) ui.colors.secondary else ui.colors.disabled)
        if (canGoBack) ui.hits += back to { screen.goBack() }
        val settings = LayoutBounds(bar.right - 28f, bar.y + 4f, 28f, 28f)
        val accountWidth = if (bar.width >= 500f) 207f else 154f
        val account = LayoutBounds(settings.x - accountWidth - 8f, bar.y - 2f, accountWidth, 40f)
        val searchWidth = (account.x - back.right - 14f).coerceIn(58f, 246f)
        drawSearch(LayoutBounds(back.right + 8f, back.y, searchWidth, back.height))
        drawAccount(account)
        val active = ScreenState.page == Page.SETTINGS
        if (active || ui.hover(settings)) ui.card(settings, ui.colors.hover, 6f)
        ui.icon("⚙", settings.x + 14f, settings.y + 14f, 15f, if (active) RED else ui.colors.secondary)
        ui.hits += settings to { screen.toggleSettings() }
        ui.tip(settings, I18n.text("Settings"))
    }

    fun drawSourceOverlay() {
        sourcePopup?.let { drawSourceMenu(it, it) }
    }

    private fun drawSearch(bounds: LayoutBounds) {
        if (MusicSources.selected == MusicSource.FANQIE) {
            searchRect = LayoutBounds()
            ui.pill(bounds, ui.colors.card, I18n.text("Search books")) {
                screen.go(Page.FANQIE)
                screen.fanqie.search()
            }
            return
        }
        val ctx = ui.ctx
        searchRect = bounds
        val x = bounds.x
        val y = bounds.y
        val f = searchFocus.x
        val fc = f.coerceIn(0f, 1f)
        val grow = if (ui.modern) 0f else f * 2f + searchPress.x * 3f
        val box = LayoutBounds(x - grow, y - grow * 0.5f, bounds.width + grow * 2f, bounds.height + grow)
        val radius = if (ui.modern) 7f else 10f + grow * 0.5f
        if (!ui.modern && fc > 0.01f) ui.card(box.expand(3f * fc, 3f * fc), RED.copy(a = 0.12f * fc), radius + 3f * fc)
        val border = if (ui.modern) ui.colors.line.lerp(RED, fc) else RED.copy(a = fc)
        ctx.drawShape(box, ShapeStyle(mix(ui.colors.card, ui.colors.hover, fc), radius, 1f, border))
        val icon = mix(ui.colors.secondary, RED, fc)
        val my = box.y + box.height / 2f
        ctx.drawShape(LayoutBounds(x + 11f, my - 6f, 9f, 9f), ShapeStyle(Color.TRANSPARENT, 4.5f, 1.4f, icon))
        ctx.drawShape(LayoutBounds(x + 18.5f, my + 2f, 4.5f, 1.6f), ShapeStyle(icon, 0.8f))
        val textX = x + 30f
        val maxW = (bounds.width - 40f).coerceAtLeast(4f)
        searchTextLeft = textX
        searchView = searchWindow(maxW)
        if (searchText.isEmpty()) {
            val fade = (1f - fc * 1.3f).coerceIn(0f, 1f)
            if (fade > 0.01f) {
                val ph = ui.trim(I18n.text("Search songs..."), maxW - 12f * fc, 12f)
                ui.text(ph, textX + 12f * fc, my - 6f, 12f, ui.colors.tertiary.copy(a = ui.colors.tertiary.a * fade))
            }
        } else {
            ui.text(searchView.visible, textX, my - 6f, 12f, ui.colors.text)
        }
        if (searchFocused && caretVisible()) ui.text("|", textX + searchView.caretX, my - 6f, 12f, ui.colors.text)
        ui.hits += searchRect to {
            if (!searchFocused) searchPress.v -= 6f
            searchFocused = true
            searchCursor = searchCursorAt(ui.mx.toFloat())
        }
    }

    private class SearchView(
        val text: String, val caret: Int, val width: Float,
        val start: Int, val end: Int, val caretX: Float,
    ) {
        val visible = text.substring(start, end)
    }

    /** 光标在可见范围内时保留文字位置。失焦时显示末尾，删除文字或窗口变宽时向左补齐。 */
    private fun searchWindow(maxW: Float): SearchView {
        val text = searchText
        val caret = if (searchFocused) searchCursor else text.length
        val width = (maxW - ui.width("|", 12f)).coerceAtLeast(0f)
        val last = searchView
        if (last.text == text && last.caret == caret && last.width == width) return last

        var start = min(last.start, caret)
        if (start in 1 until text.length && text[start].isLowSurrogate()) start--
        while (start < caret && ui.width(text.substring(start, caret), 12f) > width) {
            start = nextCursor(text, start)
        }
        var end = text.length
        if (ui.width(text.substring(start), 12f) <= width) {
            while (start > 0) {
                val prev = prevCursor(text, start)
                if (ui.width(text.substring(prev), 12f) > width) break
                start = prev
            }
        } else {
            end = caret
            while (end < text.length) {
                val next = nextCursor(text, end)
                if (ui.width(text.substring(start, next), 12f) > width) break
                end = next
            }
        }
        return SearchView(text, caret, width, start, end, ui.width(text.substring(start, caret), 12f))
    }

    /** 鼠标点击搜索框时，按当前显示的文字范围找最近的字符边界。 */
    private fun searchCursorAt(clickX: Float): Int {
        val text = searchText
        if (text.isEmpty()) return 0
        val from = searchView.start.coerceIn(0, text.length)
        val to = searchView.end.coerceIn(from, text.length)
        if (clickX <= searchTextLeft) return from
        val local = clickX - searchTextLeft
        var best = from
        var bestDist = local
        var i = from
        while (i < to) {
            i = text.offsetByCodePoints(i, 1)
            val dist = abs(ui.width(text.substring(from, i), 12f) - local)
            if (dist < bestDist || (dist == bestDist && i > best)) {
                best = i
                bestDist = dist
            }
        }
        return best
    }

    /** 设置按钮：点一下先缩一下再弹回来，选中的红色渐入渐出（点击区域固定，动画只改画出来的样子） */
    private fun drawSettingsButton(x: Float, iw: Float, by: Float, page: Page) {
        val ctx = ui.ctx
        val sb = LayoutBounds(x, by, iw, 32f)
        val o = settingsOn.x.coerceIn(0f, 1f)
        val k = 1f + settingsPress.x * 0.12f
        val b = LayoutBounds(sb.x + sb.width * (1f - k) / 2f, sb.y + sb.height * (1f - k) / 2f, sb.width * k, sb.height * k)
        val base = if (ui.hover(sb)) ui.colors.hover else ui.colors.card
        ui.card(b, mix(base, RED.copy(a = 0.22f), o), 10f * k)
        if (o > 0.01f) ctx.drawShape(b, ShapeStyle(Color(0f, 0f, 0f, 0f), 10f * k, 1f, RED.copy(a = 0.6f * o)))
        val sCol = mix(ui.colors.text, RED, o)
        val sLabel = I18n.text("Settings")
        val size = 12f * k
        val sw = 14f * k + 6f * k + ui.width(sLabel, size, Theme.FONT_SEMIBOLD)
        val sx = b.x + (b.width - sw) / 2f
        val cy = b.y + b.height / 2f
        ui.icon("⚙", sx + 7f * k, cy, 14f * k, sCol)
        ui.text(sLabel, sx + 20f * k, cy - size * 0.39f - 0.5f, size, sCol, Theme.FONT_SEMIBOLD)
        ui.hits += sb to {
            settingsPress.v -= 7f
            screen.toggleSettings()
        }
    }

    private fun mix(a: Color, b: Color, t: Float) =
        Color(lerp(a.r, b.r, t), lerp(a.g, b.g, t), lerp(a.b, b.b, t), lerp(a.a, b.a, t))

    private fun loggedIn(source: MusicSource): Boolean = when (source) {
        MusicSource.NETEASE -> NeteaseApi.loggedIn
        MusicSource.APPLE, MusicSource.FANQIE -> false // Account sign-out is handled by the official Apple page.
        else -> NativeAccounts.get(source) != null
    }

    /** 账号栏：头像 + 昵称（没登录时是"登录 xx"），右边是当前音源，点开菜单切换音源 / 退出登录 */
    private fun drawAccount(ub: LayoutBounds) {
        val av = LayoutBounds(ub.x + 6f, ub.y + 6f, 28f, 28f)
        val source = if (screen.captureSample?.apple == true) MusicSource.APPLE else MusicSources.selected
        val native = source != MusicSource.NETEASE
        val account = if (native && source != MusicSource.APPLE && source != MusicSource.FANQIE) NativeAccounts.get(source) else null

        // 右边的音源按钮：当前音源名 + ⇄；登记在整行前面，点它只开关菜单
        val chipLabel = I18n.text(source.label)
        val chipW = ui.width(chipLabel, 10f, Theme.FONT_MEDIUM) + 26f
        val chip = LayoutBounds(ub.right - chipW - 6f, ub.y + 9f, chipW, 22f)
        ui.card(chip, if (menuOpen || ui.hover(chip)) ui.colors.hover else ui.colors.card, 7f)
        ui.text(chipLabel, chip.x + 8f, chip.y + 7f, 10f, if (menuOpen) ui.colors.text else ui.colors.secondary, Theme.FONT_MEDIUM)
        ui.icon("⇄", chip.right - 10f, chip.y + 11f, 10f, ui.colors.secondary)
        chipRect = chip
        menuRects += chip
        ui.hits += chip to { menuOpen = !menuOpen }

        if (source == MusicSource.FANQIE) {
            ui.text(I18n.text("Listen"), ub.x + 9f, ub.y + 14f, 11f, ui.colors.secondary)
            return
        }
        val textW = chip.x - 8f - (av.right + 10f)
        if (source == MusicSource.APPLE) {
            val button = LayoutBounds(ub.x + 4f, ub.y + 5f, chip.x - ub.x - 9f, 30f)
            ui.card(button, if (ui.hover(button)) ui.colors.hover else ui.colors.card, 7f)
            val label = I18n.text(if (AppleWebPlayer.authorized) "Account" else "Log in")
            ui.text(ui.trim(label, button.width - 12f, 11f), button.x + 6f, button.y + 9f, 11f, ui.colors.text)
            ui.hits += button to { menuOpen = false; AppleWebPlayer.startNative() }
            return
        }
        if (if (native) account != null else NeteaseApi.loggedIn) {
            val aurl = if (native) account!!.avatarUrl else NeteaseApi.avatarUrl
            val avatarKey = if (native) "u:${source.key}:${account!!.userId}:$aurl" else "u:${NeteaseApi.userId}"
            ui.drawCover(av, if (aurl.isNotEmpty()) CoverCache.get(avatarKey, aurl) else null, 14f)
            val who = if (native) account!!.nickname.ifEmpty { I18n.text(source.label) + " · " + account.userId }
                else NeteaseApi.nickname.ifEmpty { I18n.text("Logged in") }
            // 酷狗概念版：名字太长时先缩名字，"· 概念版"一直留着
            val badge = if (native && account!!.concept) " · " + I18n.text("Lite") else ""
            val badgeW = if (badge.isEmpty()) 0f else ui.width(badge, 12f)
            val shown = ui.trim(who, textW - badgeW, 12f)
            ui.text(shown, av.right + 10f, ub.y + 14f, 12f, ui.colors.text)
            if (badge.isNotEmpty()) ui.text(badge, av.right + 10f + ui.width(shown, 12f), ub.y + 14f, 12f, ui.colors.secondary)
        } else {
            // 没登录：只有头像 + "登录"这一块是按钮，不是整行
            val label = ui.trim(I18n.text("Log in"), textW, 12f, Theme.FONT_SEMIBOLD)
            val lb = LayoutBounds(ub.x + 2f, ub.y + 3f, min(chip.x - 6f, av.right + 10f + ui.width(label, 12f, Theme.FONT_SEMIBOLD) + 10f) - (ub.x + 2f), 34f)
            if (ui.hover(lb)) ui.card(lb, ui.colors.hover, 10f)
            ui.ctx.drawShape(av, ShapeStyle(ui.colors.track, 14f))
            ui.icon("?", av.x + 14f, av.y + 14f, 12f, ui.colors.secondary)
            ui.text(label, av.right + 10f, ub.y + 14f, 12f, RED, Theme.FONT_SEMIBOLD)
            ui.hits += lb to {
                menuOpen = false
                screen.login.open()
            }
        }
    }

    /** 音源菜单的上沿（菜单高度：三个音源 + 已登录时的分隔线和"退出登录"） */
    private fun menuTop(side: LayoutBounds): Float {
        val h = 8f + MusicSource.values().size * MENU_ITEM_H + (if (loggedIn(MusicSources.selected)) 9f + MENU_ITEM_H else 0f) + 8f
        return side.bottom - 46f - 6f - h
    }

    /** 推进菜单的弹簧（按 1/240 秒的小步走，跳帧时也稳定） */
    private fun stepMenu(frameDt: Float) {
        var dt = frameDt
        val target = if (menuOpen) 1f else 0f
        // 弹出：稍软、带一点回弹，纵向比横向更软，像液体被拉出来；收起：更快，不回弹
        val kw = if (menuOpen) 320f else 560f
        val dw = if (menuOpen) 23f else 48f
        val kh = if (menuOpen) 210f else 560f
        val dh = if (menuOpen) 16f else 48f
        while (dt > 0f) {
            val step = kotlin.math.min(dt, 1f / 240f)
            vw += ((target - sw) * kw - vw * dw) * step
            sw += vw * step
            vh += ((target - sh) * kh - vh * dh) * step
            sh += vh * step
            dt -= step
        }
        if (!menuOpen && sw < 0.004f && sh < 0.004f) {
            sw = 0f; sh = 0f; vw = 0f; vh = 0f
        }
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    /** 菜单当前的大小：从音源按钮（右下角对齐）长到完整菜单，冲过头时往左上多鼓出来一点 */
    private fun menuRect(side: LayoutBounds): LayoutBounds {
        val top = menuTop(side)
        val full = LayoutBounds(side.x + 6f, top, side.width - 12f, side.bottom - 46f - 6f - top)
        val c = chipRect
        val right = lerp(c.right, full.right, sw.coerceIn(0f, 1f))
        val bottom = lerp(c.bottom, full.bottom, sh.coerceIn(0f, 1f))
        val w = max(1f, lerp(c.width, full.width, sw))
        val h = max(1f, lerp(c.height, full.height, sh))
        return LayoutBounds(right - w, bottom - h, w, h)
    }

    /** 绿点和底色标记当前音源，登录状态决定是否显示退出选项。 */
    private fun drawSourceMenu(full: LayoutBounds, menu: LayoutBounds) {
        val ctx = ui.ctx
        val current = MusicSources.selected
        val sources = MusicSource.values()
        val itemH = MENU_ITEM_H
        val canLogOut = loggedIn(current)
        // 液态玻璃底：圆角、斜面和折射跟着当前大小走，小的时候也不会变形
        val r = kotlin.math.min(14f, menu.height / 2f)
        val edge = kotlin.math.min(12f, kotlin.math.min(menu.width, menu.height) / 3f)
        ui.panel(menu, MENU_GLASS.copy(radius = r, bevel = edge, refraction = edge))
        if (!ui.modern) ctx.drawShape(menu, ShapeStyle(Color.TRANSPARENT, r, 1f, Color(1f, 1f, 1f, 0.10f)))

        // 内容在菜单长到一半以后逐行淡入、从下往上浮起；收起时一起淡出
        val content = if (ui.modern) 1f else ((sh - 0.35f) / 0.5f).coerceIn(0f, 1f)
        val interactive = menuOpen && (ui.modern || sh > 0.85f)
        if (interactive) menuRects += menu
        val hits = mutableListOf<Hit>()
        ui.beginClip(menu)
        var y = full.y + 8f
        var index = 0
        fun rowAt(rowY: Float): Pair<LayoutBounds, Float> {
            val a = if (ui.modern) 1f else (content * 1.4f - index * 0.12f).coerceIn(0f, 1f)
            index++
            return LayoutBounds(full.x + 6f, rowY + (1f - a) * 8f, full.width - 12f, itemH - 2f) to a
        }
        for (s in sources) {
            val (row, a) = rowAt(y)
            val on = s == current
            ctx.pushOpacity(a)
            if (on) ui.card(row, RED.copy(a = 0.20f), 8f) else if (interactive && ui.hover(row)) ui.card(row, ui.colors.hover, 8f)
            if (on) ctx.drawShape(LayoutBounds(row.x + 10f, row.y + row.height / 2f - 3f, 6f, 6f), ShapeStyle(Theme.GREEN, 3f))
            ui.text(I18n.text(s.label), row.x + 24f, row.y + 9f, 12f, if (on) ui.colors.text else ui.colors.secondary,
                if (on) Theme.FONT_SEMIBOLD else Theme.FONT_MEDIUM)
            ctx.popOpacity()
            if (interactive) {
                menuRects += row
                hits += row to {
                    menuOpen = false
                    screen.selectSource(s)
                }
            }
            y += itemH
        }
        if (canLogOut) {
            val (row0, a) = rowAt(y + 9f)
            ctx.pushOpacity(a)
            ctx.drawShape(LayoutBounds(full.x + 12f, row0.y - 5f, full.width - 24f, 1f), ShapeStyle(ui.colors.line, 0.5f))
            if (interactive && ui.hover(row0)) ui.card(row0, ui.colors.hover, 8f)
            ui.text(I18n.text("Log out"), row0.x + 24f, row0.y + 9f, 12f, ui.colors.tertiary, Theme.FONT_MEDIUM)
            ctx.popOpacity()
            if (interactive) {
                menuRects += row0
                hits += row0 to {
                    menuOpen = false
                    try {
                        if (current == MusicSource.NETEASE) NeteaseApi.logout() else NativeAccounts.logout(current)
                        Library.refreshAll()
                    } catch (_: Exception) { Library.showStatus("Unable to clear the saved login. Please try again.") }
                }
            }
        }
        ui.endClip()
        // 菜单里的空白处也算菜单：点了不穿透到下面的歌单（菜单盖在歌单上面，所以它的点击排在最前面）
        if (interactive) hits += menu to {}
        ui.hits.addAll(0, hits)
    }

    /** 侧栏选中块（用上一帧记下的选中行位置） */
    private fun drawSelectionPill(side: LayoutBounds) {
        val now = System.currentTimeMillis()
        val tgt = selTarget
        if (tgt != null) {
            if (pillAlpha < 0.02f || pillKey.isEmpty()) {
                pillTop = tgt.y
                pillBot = tgt.bottom
                pillKey = selKey
                pillAt = 0L
            } else if (selKey != pillKey) {
                pillFromTop = pillTop
                pillFromBot = pillBot
                pillDown = tgt.y > pillTop
                pillAt = now
                pillKey = selKey
            }
            if (pillAt != 0L) {
                val e = (now - pillAt).toFloat()
                val pt = e / (if (pillDown) 380f else 220f)
                val pb = e / (if (pillDown) 220f else 380f)
                pillTop = pillFromTop + (tgt.y - pillFromTop) * ui.easeOut(pt)
                pillBot = pillFromBot + (tgt.bottom - pillFromBot) * ui.easeOut(pb)
                if (pt >= 1f && pb >= 1f) pillAt = 0L
            } else {
                pillTop = tgt.y
                pillBot = tgt.bottom
            }
            pillAlpha = min(1f, pillAlpha + ui.frameDt / 120f)
        } else {
            pillAlpha = max(0f, pillAlpha - ui.frameDt / 120f)
            if (pillAlpha <= 0f) pillKey = ""
        }
        if (pillAlpha > 0.01f && pillBot - pillTop > 2f) {
            ui.ctx.pushOpacity(pillAlpha)
            ui.ctx.drawGlass(LayoutBounds(side.x + 6f, pillTop, side.width - 12f, pillBot - pillTop), Theme.GLASS_SELECTION)
            ui.ctx.popOpacity()
        }
    }

    fun clearSearch() {
        searchText = ""
        searchCursor = 0
        pendingHighSurrogate = null
    }

    /** Ctrl+F 聚焦搜索框时把光标放到末尾。 */
    fun focusSearch() {
        if (!searchFocused) searchPress.v -= 6f
        searchFocused = true
        searchCursor = searchText.length
    }

    /** 搜索框有焦点时的按键；返回 true 表示按键被吃掉了 */
    fun keyTyped(typedChar: Char, keyCode: Int): Boolean {
        if (menuOpen && keyCode == Keys.ESCAPE) {
            menuOpen = false
            return true
        }
        if (!searchFocused) return false
        // 输入法把一个补充字符分成两个 Char 事件。只插入完整的代理对。
        val high = pendingHighSurrogate
        pendingHighSurrogate = null
        when {
            keyCode == Keys.ESCAPE -> searchFocused = false
            keyCode == Keys.RETURN || keyCode == Keys.NUMPADENTER -> {
                searchPress.v -= 6f
                screen.doSearch()
            }
            keyCode == Keys.LEFT -> searchCursor = prevCursor(searchText, searchCursor)
            keyCode == Keys.RIGHT -> searchCursor = nextCursor(searchText, searchCursor)
            keyCode == Keys.HOME -> searchCursor = 0
            keyCode == Keys.END -> searchCursor = searchText.length
            keyCode == Keys.BACK -> deleteBeforeSearchCursor()
            keyCode == Keys.DELETE -> deleteAfterSearchCursor()
            FancyClient.platform.ctrlDown && keyCode == Keys.V -> {
                // 游戏里打不了中文时，可以复制后粘贴进来
                val clip = FancyClient.platform.clipboard.replace(Regex("[\\r\\n]"), " ")
                insertSearchText(clip)
            }
            FancyClient.platform.ctrlDown && keyCode == Keys.A -> clearSearch()
            !FancyClient.platform.ctrlDown && Keys.isAllowedChar(typedChar) -> when {
                typedChar.isHighSurrogate() -> pendingHighSurrogate = typedChar
                typedChar.isLowSurrogate() -> if (high != null) insertSearchText("$high$typedChar")
                else -> insertSearchText(typedChar.toString())
            }
        }
        return true
    }

    private fun prevCursor(text: String, index: Int): Int {
        val safe = index.coerceIn(0, text.length)
        return if (safe == 0) 0 else text.offsetByCodePoints(safe, -1)
    }

    private fun nextCursor(text: String, index: Int): Int {
        val safe = index.coerceIn(0, text.length)
        return if (safe == text.length) text.length else text.offsetByCodePoints(safe, 1)
    }

    private fun deleteBeforeSearchCursor() {
        val end = searchCursor.coerceIn(0, searchText.length)
        if (end <= 0) return
        val start = searchText.offsetByCodePoints(end, -1)
        searchText = searchText.removeRange(start, end)
        searchCursor = start
    }

    private fun deleteAfterSearchCursor() {
        val start = searchCursor.coerceIn(0, searchText.length)
        if (start >= searchText.length) return
        val end = searchText.offsetByCodePoints(start, 1)
        searchText = searchText.removeRange(start, end)
        searchCursor = start
    }

    private fun insertSearchText(value: String) {
        if (value.isEmpty()) return
        val cursor = searchCursor.coerceIn(0, searchText.length)
        val room = 80 - searchText.length
        if (room <= 0) return
        var insert = value.take(room)
        // 不要从代理对中间截断（emoji 等）
        if (insert.isNotEmpty() && insert.last().isHighSurrogate()) insert = insert.dropLast(1)
        if (insert.isEmpty()) return
        searchText = searchText.substring(0, cursor) + insert + searchText.substring(cursor)
        searchCursor = cursor + insert.length
    }
}
