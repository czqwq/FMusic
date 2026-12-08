package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.i18n.I18n

import com.Lilith.FMusic.dango.music.CoverCache
import com.Lilith.FMusic.dango.music.MusicScreen
import com.Lilith.FMusic.dango.music.NeteaseApi
import com.Lilith.FMusic.dango.music.NeteasePlaylist
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.ShapeStyle
import com.Lilith.FMusic.dango.ui.Theme
import com.Lilith.FMusic.dango.utils.Color

import kotlin.math.max
import kotlin.math.min

/** 歌单墙（主页推荐、排行榜）：正方形封面 + 下面两行名字，平滑滚动 */
internal class GridPage(private val screen: MusicScreen) {
    private val ui = screen.ui

    /** 本帧画了歌单墙的区域（滚轮用），没画就是空的 */
    var area = LayoutBounds()
    // 平滑滚动（逻辑像素）
    private var target = 0f
    private var pos = 0f
    private var maxScroll = 0f

    fun tick() {
        pos = ui.approach(pos, target, 70f)
    }

    fun resetScroll() {
        target = 0f
        pos = 0f
    }

    fun scroll(wheel: Int) {
        target = (target + (if (wheel > 0) -120f else 120f)).coerceIn(0f, maxScroll)
    }

    fun draw(page: LayoutBounds, title: String, sub: String, items: List<NeteasePlaylist>, loading: Boolean) {
        ui.headerAnim {
            ui.text(title, page.x, page.y, 22f, ui.colors.text, Theme.FONT_DISPLAY)
            ui.text(if (loading) I18n.text("Loading...") else sub, page.x, page.y + 30f, 11f, ui.colors.secondary, Theme.FONT_SEMIBOLD)
            if (loading) ui.progressBar(LayoutBounds(page.x, page.y + 48f, 200f, 3f), null)
        }
        area = LayoutBounds(page.x, page.y + 54f, page.width, page.bottom - (page.y + 54f))
        drawGrid(area, items)
    }

    fun drawHome(page: LayoutBounds, items: List<NeteasePlaylist>, personalLibrary: Boolean, loading: Boolean) {
        area = page
        val gap = 14f
        val featureColumns = (page.width / 119f).toInt().coerceIn(3, 7)
        val columns = (page.width / 107f).toInt().coerceIn(3, 8)
        val featureWidth = (page.width - gap * (featureColumns - 1)) / featureColumns
        val width = (page.width - gap * (columns - 1)) / columns
        val featured = when {
            personalLibrary -> emptyList()
            items.size >= featureColumns + columns -> items.take(featureColumns)
            else -> items.filter { it.id == NeteaseApi.DAILY_ID || it.id == NeteaseApi.FM_ID }
        }
        val featuredIds = featured.map { it.id }.toSet()
        val regular = items.filterNot { it.id in featuredIds }
        val firstRow = regular.take(columns)
        val charts = screen.homeCharts.take(3)
        val more = regular.drop(columns)
        val chartWidth = (page.width - gap * 2) / 3f
        val chartHeight = (chartWidth * 0.52f).coerceIn(86f, 162f)
        val headline = I18n.text(if (personalLibrary) "Your playlists" else "Recommended playlists")

        if (items.isEmpty() && charts.isEmpty()) {
            updateScroll(0f)
            ui.text(headline, page.x, page.y, 17f, ui.colors.text, Theme.FONT_DISPLAY)
            if (loading) {
                ui.text(I18n.text("Loading..."), page.x, page.y + 29f, 12f, ui.colors.secondary)
                ui.progressBar(LayoutBounds(page.x, page.y + 49f, 166f, 3f), null)
            } else ui.text(I18n.text("No playlists"), page.x, page.y + 29f, 12f, ui.colors.secondary)
            return
        }

        val featuredHeight = if (featured.isEmpty()) 0f else featureWidth + 42f + 25f
        val firstHeight = if (firstRow.isEmpty()) 0f else width + 82f
        val chartsHeight = if (charts.isEmpty()) 0f else chartHeight + 58f
        val moreRows = (more.size + columns - 1) / columns
        val moreHeight = if (moreRows == 0) 0f else 28f + moreRows * (width + 45f)
        updateScroll(featuredHeight + firstHeight + chartsHeight + moreHeight - page.height)

        ui.beginClip(page)
        var y = page.y - pos
        for ((i, playlist) in featured.withIndex()) {
            val card = LayoutBounds(page.x + i * (featureWidth + gap), y, featureWidth, featureWidth + 42f)
            if (!visible(card)) continue
            val art = LayoutBounds(card.x, card.y, featureWidth, featureWidth)
            ui.card(card, if (ui.hover(card)) ui.colors.hover else ui.colors.card, 7f)
            ui.drawCover(art, CoverCache.playlistRoundedLarge(playlist, 0.045f), 7f)
            val lines = ui.wrap2(playlist.name, card.width - 16f, 11.5f, Theme.FONT_SEMIBOLD)
            lines.forEachIndexed { line, value ->
                ui.text(value, card.x + 8f, art.bottom + 7f + line * 14f, 11.5f, ui.colors.text, Theme.FONT_SEMIBOLD)
            }
            homeHit(card, playlist)
        }
        y += featuredHeight
        if (firstRow.isNotEmpty()) {
            homeHeading(headline, y)
            drawHomeSquares(firstRow, y + 29f, width, gap, columns)
        }
        y += firstHeight
        if (charts.isNotEmpty()) {
            homeHeading(I18n.text("Charts"), y)
            for ((i, playlist) in charts.withIndex()) {
                val card = LayoutBounds(page.x + i * (chartWidth + gap), y + 29f, chartWidth, chartHeight)
                if (!visible(card)) continue
                ui.card(card, if (ui.hover(card)) ui.colors.hover else ui.colors.card, 7f)
                val art = LayoutBounds(card.x, card.y, chartHeight, chartHeight)
                ui.drawCover(art, CoverCache.playlistRoundedLarge(playlist, 0.045f), 7f)
                val lines = ui.wrap2(playlist.name, card.right - art.right - 24f, 14f, Theme.FONT_DISPLAY)
                lines.forEachIndexed { line, value ->
                    ui.text(value, art.right + 13f, card.y + (card.height - lines.size * 17f) / 2f + line * 17f,
                        14f, ui.colors.text, Theme.FONT_DISPLAY)
                }
                homeHit(card, playlist)
            }
        }
        y += chartsHeight
        if (more.isNotEmpty()) {
            homeHeading(I18n.text("More playlists"), y)
            drawHomeSquares(more, y + 29f, width, gap, columns)
        }
        ui.endClip()
    }

    private fun drawHomeSquares(items: List<NeteasePlaylist>, y: Float, width: Float, gap: Float, columns: Int) {
        for ((i, playlist) in items.withIndex()) {
            val art = LayoutBounds(area.x + (i % columns) * (width + gap), y + (i / columns) * (width + 45f), width, width)
            val card = LayoutBounds(art.x, art.y, width, width + 38f)
            if (!visible(card)) continue
            val hover = area.contains(ui.mx, ui.my) && ui.hover(card)
            if (hover) ui.card(card.expand(4f, 4f), ui.colors.hover, 7f)
            ui.drawCover(art, CoverCache.playlistRoundedLarge(playlist, 0.04f), 6f)
            ui.wrap2(playlist.name, width - 3f, 12f, Theme.FONT_MEDIUM).forEachIndexed { line, value ->
                ui.text(value, art.x, art.bottom + 8f + line * 15f, 12f, if (hover) RED else ui.colors.text, Theme.FONT_MEDIUM)
            }
            homeHit(card, playlist)
        }
    }

    private fun homeHeading(title: String, y: Float) {
        if (y + 22f > area.y && y < area.bottom) ui.text(title, area.x, y, 17f, ui.colors.text, Theme.FONT_DISPLAY)
    }

    private fun visible(card: LayoutBounds): Boolean = card.bottom > area.y && card.y < area.bottom

    private fun homeHit(card: LayoutBounds, playlist: NeteasePlaylist) {
        ui.hits += card.intersect(area) to { screen.openPlaylist(playlist, Page.HOME) }
    }

    private fun updateScroll(overflow: Float) {
        maxScroll = overflow.coerceAtLeast(0f)
        target = target.coerceIn(0f, maxScroll)
        pos = pos.coerceIn(0f, maxScroll)
    }

    /** 只画封面墙（歌手页的专辑用，标题自己画） */
    fun drawItems(area: LayoutBounds, items: List<NeteasePlaylist>) {
        this.area = area
        drawGrid(area, items)
    }

    private fun drawGrid(area: LayoutBounds, items: List<NeteasePlaylist>) {
        val gap = 22f
        val cols = max(2, ((area.width + gap) / (160f + gap)).toInt())
        val cw = (area.width - gap * (cols - 1)) / cols
        val rowH = cw + 46f
        val totalRows = (items.size + cols - 1) / cols
        updateScroll(totalRows * rowH + ui.bottomInset - area.height)

        // 上下多留一点空间给悬停时放大的边框
        val clip = LayoutBounds(area.x - 6f, area.y - 6f, area.width + 12f, area.height + 6f)
        ui.beginClip(clip)
        val firstRow = max(0, (pos / rowH).toInt())
        val lastRow = min(totalRows - 1, ((pos + area.height) / rowH).toInt())
        for (r in firstRow..lastRow) {
            for (c in 0 until cols) {
                val i = r * cols + c
                if (i >= items.size) break
                val p = items[i]
                val x = area.x + c * (cw + gap)
                val y = area.y + r * rowH - pos
                ui.itemAnim((r - firstRow) * cols + c) {
                    val cover = LayoutBounds(x, y, cw, cw)
                    val cell = LayoutBounds(x, y, cw, rowH - 6f)
                    val hov = ui.hover(cell) && clip.contains(ui.mx, ui.my)
                    if (hov) ui.ctx.drawShape(LayoutBounds(x - 5f, y - 5f, cw + 10f, rowH + 2f), ShapeStyle(ui.colors.hover, 14f))
                    ui.drawCover(cover, CoverCache.playlistRoundedLarge(p, 0.08f), 12f)
                    if (hov) {
                        // 悬停：右下角一个播放按钮
                        val pb = LayoutBounds(cover.right - 40f, cover.bottom - 40f, 30f, 30f)
                        ui.ctx.drawShape(pb, ShapeStyle(RED, 15f))
                        ui.icon("▶", pb.x + 16f, pb.y + 15f, 12f, if (ui.modern) Color.WHITE else ui.colors.text)
                    }
                    val lines = ui.wrap2(p.name, cw - 4f, 12f, Theme.FONT_MEDIUM)
                    lines.forEachIndexed { li, line ->
                        ui.text(line, x + 2f, cover.bottom + 8f + li * 15f, 12f, ui.colors.text, Theme.FONT_MEDIUM)
                    }
                    val from = ScreenState.page
                    ui.hits += cell.intersect(area) to { screen.openPlaylist(p, from) }
                }
            }
        }
        ui.endClip()
    }
}
