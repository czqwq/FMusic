package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.fanqie.BookTimer
import com.Lilith.FMusic.dango.fanqie.Fanqie
import com.Lilith.FMusic.dango.fanqie.FanqieAudio
import com.Lilith.FMusic.dango.fanqie.FanqieVoices
import com.Lilith.FMusic.dango.i18n.I18n

import com.Lilith.FMusic.dango.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.dango.music.CoverCache
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.MusicScreen
import com.Lilith.FMusic.dango.music.MusicSource
import com.Lilith.FMusic.dango.music.MusicSources
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.Lilith.FMusic.dango.platform.PlayerAction
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.ShadowStyle
import com.Lilith.FMusic.dango.ui.ShapeStyle
import com.Lilith.FMusic.dango.ui.Theme
import com.Lilith.FMusic.dango.ui.Vec2
import com.Lilith.FMusic.dango.utils.Color

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** 底部播放栏：左边当前歌曲，中间控制按钮 + 进度条，右边单曲循环 / 随机 + 音量 */
internal class PlayerBar(private val screen: MusicScreen, private val module: NeteaseMusicModule) {
    private val ui = screen.ui
    /** 变速变调、均衡器的按钮和面板（同时只开一个） */
    val tune: TunePanel = TunePanel(ui)
    val eq: EqPanel = EqPanel(ui)
    /** 红心旁边的"+"：加到自建歌单 */
    val add: AddPanel = AddPanel(ui)
    /** 音质切换徽章 + 面板（均衡器左边的空位） */
    val quality = QualityPanel(ui, module) { tone ->
        val t=MusicPlayer.shownTrack
        if(t!=null && Fanqie.owns(t) && (tone.key.startsWith("Real") || FanqieVoices.edition(t)!=t.albumId)){
            screen.go(Page.FANQIE)
            screen.fanqie.switchEdition(t,tone)
        }else FanqieVoices.selectVoice(tone)
    }

    init {
        tune.onOpen = { eq.open = false; add.open = false; quality.open = false }
        eq.onOpen = { tune.open = false; add.open = false; quality.open = false }
        add.onOpen = { tune.open = false; eq.open = false; quality.open = false }
        quality.onOpen = { tune.open = false; eq.open = false; add.open = false }
    }
    /** 开着的那个面板（没开是空的）：画下面的内容时鼠标在这里不算悬停 */
    var timerOpen=false
    private var timerRect=LayoutBounds()
    private var timerButton=LayoutBounds()
    val popupRect: LayoutBounds get() = if(timerOpen)timerRect else listOf(eq.panelRect, tune.panelRect, add.panelRect, quality.panelRect).firstOrNull { it.width > 0f } ?: LayoutBounds()

    private var lastSubtitle = ""
    private var subtitleAt = 0L
    private var lastSkipNotice = 0L
    private var progRect = LayoutBounds()
    private var volRect = LayoutBounds()
    /** 正在拖进度条：拖的时候只移动显示的位置，松开才真正跳过去（拖动过程中不反复重新解码） */
    private var seeking = false
    private var seekFraction = 0f
    /** 正在拖音量条：拖动时先不弹悬浮提示，免得挡住 */
    private var volumeDragging = false

    /** 一个按钮的动画：悬停底圈渐显、点击先缩再弹回、开关类按钮的选中颜色渐变 */
    private class Anim {
        val hover = Spring(300f, 26f)
        val press = Spring(420f, 13f)
        val on = Spring(240f, 24f)
    }
    private val prevA = Anim()
    private val playA = Anim()
    private val nextA = Anim()
    private val queueA = Anim()
    private val shuffleA = Anim()
    private val repeatA = Anim()
    private val modeA = Anim()
    private val likeA = Anim()
    private val commentA = Anim()
    /** 播放 ↔ 暂停图标的过渡 */
    private val playMorph = Spring(320f, 26f)
    /** 进度条上的圆钮：鼠标移上去时渐显 */
    private val progKnob = Spring(300f, 26f)

    fun draw(bar: LayoutBounds) {
        val ctx = ui.ctx
        drawPanel(bar)
        val sample = screen.captureSample
        val t = screen.shownTrack
        val book=t!=null && Fanqie.owns(t) && !MusicPlayer.external && !MusicPlayer.listening
        if(!book)timerOpen=false
        // 上面一排放封面、按钮和音量（中线在 [ry]），下面是横贯整条栏的进度条
        val ry = bar.y + if (ui.modern) bar.height / 2f + 1f else 34f

        // 左：封面 + 歌名 / 歌手
        val cs = if (ui.modern) 52f else 48f
        // 左边封面和右边音量都往里收，和下面进度条的两头对齐
        val coverBox = LayoutBounds(bar.x + PROGRESS_INSET, ry - cs / 2f, cs, cs)
        val coverRadius = if (ui.modern) cs / 2f else 13f
        ui.drawCover(coverBox, t?.let { CoverCache.trackRounded(it, coverRadius / cs) }, coverRadius)
        ctx.drawShape(coverBox, ShapeStyle(Color.TRANSPARENT, coverRadius, 1f, ui.colors.line))
        if (book && t!=null) {
            ui.hits+=coverBox to { screen.go(Page.FANQIE); screen.fanqie.openCurrent(t,true) }
            ui.tip(coverBox,I18n.text("Read along"),above=true)
        } else if (t != null) {
            ui.hits += coverBox to { screen.toggleLyricsPage() }
            ui.tip(coverBox, I18n.text(if (ui.lyricsScreen) "Back" else "Open lyrics"), above = true)
        }
        val infoX = coverBox.right + 12f
        // 窗口窄时歌名区跟着缩短，别压到中间的按钮上（红心也要留位置）
        // 左边界：播放模式按钮（中间那组最左边）再留一点空
        val controlSpacing = if(book) 79f else if (ui.modern) 47f else 62f
        val queueSpacing = if(book) 114f else if (ui.modern) 90f else 112f
        val leftLimit = bar.x + bar.width / 2f - queueSpacing - (if(book)84f else 24f)
        // 歌名后面的小按钮：网易云红心、加到歌单的 +、评论；放不下（窗口太窄）就不显示，免得压到播放模式按钮
        val likeWanted = sample == null && t != null && !MusicPlayer.external && MusicSources.api(t.source).canLike
        val addWanted = sample == null && add.available(t)
        // 评论只有网易云有；按钮上带评论数，所以比其它小按钮宽一点
        val commentWanted = sample == null && t != null && !MusicPlayer.external && t.source == MusicSource.NETEASE
        val room = leftLimit - infoX - 40f - 12f
        var used = 0f
        val likeShown = likeWanted && room >= used + 32f
        if (likeShown) used += 32f
        val addShown = addWanted && room >= used + 32f
        if (addShown) used += 32f
        val commentShown = commentWanted && room >= used + COMMENT_W
        if (commentShown) used += COMMENT_W
        if (!addShown) add.open = false
        val extras = used
        val infoW = (leftLimit - infoX - extras - (if (extras > 0f) 12f else 8f)).coerceIn(40f, 220f)
        val title = t?.name ?: I18n.text("Not playing")
        if(book && t!=null){
            val link=LayoutBounds(infoX,coverBox.y+4,infoW,40f)
            ui.hits+=link to { screen.go(Page.FANQIE); screen.fanqie.openCurrent(t,false) }
            ui.tip(link,I18n.text("Locate chapter"),above=true)
        }
        ui.text(ui.trim(title, infoW, 13f, Theme.FONT_SEMIBOLD), infoX, coverBox.y + 9f, 13f, ui.colors.text, Theme.FONT_SEMIBOLD)
        val playerMessage = if (t?.source == MusicSource.FANQIE && MusicPlayer.shownState == MusicPlayer.State.LOADING)
            FanqieAudio.progress(t) else MusicPlayer.shownMessage
        val sub = when {
            t == null -> "-"
            playerMessage.isNotEmpty() -> I18n.message(playerMessage)
            else -> FanqieVoices.byline(t)
        }
        val skipAt = MusicPlayer.skipNotice
        if (lastSkipNotice != skipAt) {
            lastSkipNotice = skipAt
            val remaining = 5_000_000_000L - (System.nanoTime() - skipAt)
            // 重开界面不重放过期事件，也不延长仍在显示的提示。
            if (skipAt != 0L && remaining > 0L) Library.showTemporaryStatus(
                I18n.text("This song could not be played. Skipped to the next song."), remaining / 1_000_000L)
        }
        if (sub != lastSubtitle) { lastSubtitle = sub; subtitleAt = System.nanoTime() }
        val overflow = ui.width(sub, 11f) - infoW
        if (playerMessage.isNotEmpty() && overflow > 0f) {
            val seconds = (System.nanoTime() - subtitleAt) / 1e9
            val travel = overflow / 28.0
            val phase = seconds % (travel * 2 + 3)
            val offset = when {
                phase < 1.5 -> 0f
                phase < 1.5 + travel -> ((phase - 1.5) * 28).toFloat()
                phase < 3 + travel -> overflow
                else -> (overflow - (phase - 3 - travel) * 28).toFloat()
            }
            ui.beginClip(LayoutBounds(infoX, coverBox.y + 23f, infoW, 20f))
            ui.text(sub, infoX - offset, coverBox.y + 27f, 11f, ui.colors.secondary)
            ui.endClip()
        } else if (t != null && !book && playerMessage.isEmpty()) {
            // 歌手名可以点，打开歌手页
            drawArtistLinks(screen, t, infoX, coverBox.y + 27f, infoW, 11f, ui.colors.secondary)
        } else ui.text(ui.trim(sub, infoW, 11f), infoX, coverBox.y + 27f, 11f, ui.colors.secondary)

        // 网易云：红心（登录了才有）
        if (t != null && likeShown) {
            Library.ensureLiked(t)
            val likeB = LayoutBounds(infoX + infoW + 8f, coverBox.y + cs / 2f - 14f, 28f, 28f)
            val k = button(likeB, likeA)
            val on = likeA.on.tick(if (Library.isLiked(t)) 1f else 0f).coerceIn(0f, 1f)
            ui.icon("♥", likeB.x + 14f, likeB.y + 14f, 15f * k, mixColor(ui.colors.secondary, RED, on))
            ui.hits += likeB to { likeA.press.v -= 7f; Library.toggleLike(t) }
            ui.tip(likeB, I18n.text(if (Library.isLiked(t)) "Unlike" else "Like"), above = true)
        }
        // 加到歌单（红心右边；没有红心就在红心的位置）
        if (t != null && addShown) {
            val ax = infoX + infoW + 8f + (if (likeShown) 32f else 0f)
            add.drawButton(LayoutBounds(ax, coverBox.y + cs / 2f - 14f, 28f, 28f), t)
        }
        // 评论（点开当前歌曲的评论页）
        if (t != null && commentShown) {
            val bx = infoX + infoW + 8f + (if (likeShown) 32f else 0f) + (if (addShown) 32f else 0f)
            drawCommentsButton(LayoutBounds(bx, coverBox.y + cs / 2f - 14f, COMMENT_W, 28f), t)
        }

        // 中：上一首 / 播放 / 下一首 / 队列。点击区域固定，动画只改画出来的样子
        val cx = bar.x + bar.width / 2f
        val cy = ry
        val playRadius = if (ui.modern) 19f else 24f
        val playB = LayoutBounds(cx - playRadius, cy - playRadius, playRadius * 2f, playRadius * 2f)
        val prevB = LayoutBounds(cx - controlSpacing - 16f, cy - 16f, 32f, 32f)
        val nextB = LayoutBounds(cx + controlSpacing - 16f, cy - 16f, 32f, 32f)
        val queueB = LayoutBounds(cx + queueSpacing - 16f, cy - 16f, 32f, 32f)
        // 播放模式（顺序 / 随机 / 单曲循环）：和右边的队列按钮对称
        val modeB = LayoutBounds(cx - queueSpacing - 16f, cy - 16f, 32f, 32f)
        drawModeButton(modeB, cy)
        if(book){
            for(direction in listOf(-1,1)){
                val box=LayoutBounds(cx+direction*44f-17,cy-13,34f,26f)
                ui.pill(box,ui.colors.card,if(direction<0)"-15" else "+15"){
                    MusicPlayer.seek((MusicPlayer.positionMs+direction*15000L).coerceAtLeast(0))
                }
                ui.tip(box,if(direction<0)I18n.text("Rewind 15 seconds") else I18n.text("Forward 15 seconds"),above=true)
            }
            timerButton=LayoutBounds(modeB.x-62,cy-13,56f,26f)
            val timer=Fanqie.timerLabel
            ui.pill(timerButton,if(timer.isEmpty())ui.colors.card else RED,I18n.text("Timer")){
                timerOpen=!timerOpen
                tune.open=false;eq.open=false;quality.open=false;add.open=false
            }
            ui.tip(timerButton,timer.ifEmpty { I18n.text("Sleep timer and intro/outro skips") },above=true)
        }
        val kPrev = button(prevB, prevA)
        val kPlay = drawPlayDisc(playB)
        val kNext = button(nextB, nextA)
        val kQueue = button(queueB, queueA)
        // 播放 ↔ 暂停：两个图标交叉淡入淡出，暂停的两道竖条从中间长出来，三角形收小淡出
        val playing = screen.playing
        val p = playMorph.tick(if (playing) 1f else 0f).coerceIn(0f, 1f)
        val playInk = if (ui.modern) Color.WHITE else ui.colors.text
        if (p > 0.01f) {
            ctx.pushOpacity(p)
            val bh = 16f * kPlay * (0.55f + 0.45f * p)
            ui.card(LayoutBounds(cx - 6f * kPlay, cy - bh / 2f, 4f * kPlay, bh), playInk, 1.5f)
            ui.card(LayoutBounds(cx + 2f * kPlay, cy - bh / 2f, 4f * kPlay, bh), playInk, 1.5f)
            ctx.popOpacity()
        }
        if (p < 0.99f) {
            ctx.pushOpacity(1f - p)
            ui.icon("▶", cx + 1.5f * kPlay, cy, 18f * kPlay * (1f - 0.35f * p), playInk)
            ctx.popOpacity()
        }
        // ⏮ = 竖条 + ◀，⏭ = ▶ + 竖条（围绕按钮中心缩放）
        // 按钮宽 32，中心在 16。⏮ 是竖条（左）+ ◀（右），组合的中心比 pc 偏右 1.25，所以 pc 往左挪回来
        val pc = prevB.x + prevB.width / 2f - 1.25f * kPrev
        ui.card(LayoutBounds(pc - 6f * kPrev, cy - 5.5f * kPrev, 2.2f * kPrev, 11f * kPrev), ui.colors.text, 1f)
        ui.icon("◀", pc + 2.5f * kPrev, cy, 12f * kPrev, ui.colors.text)
        // ⏭ 是 ▶（左）+ 竖条（右），组合的中心比 nc 偏左 1.25
        val nc = nextB.x + nextB.width / 2f + 1.25f * kNext
        ui.icon("▶", nc - 2.5f * kNext, cy, 12f * kNext, ui.colors.text)
        ui.card(LayoutBounds(nc + 3.8f * kNext, cy - 5.5f * kNext, 2.2f * kNext, 11f * kNext), ui.colors.text, 1f)
        val q = queueA.on.tick(if (ScreenState.page == Page.QUEUE) 1f else 0f)
        ui.icon("≡", queueB.x + queueB.width / 2f, cy, 14f * kQueue, mixColor(ui.colors.text, RED, q))
        ui.hits += prevB to { prevA.press.v -= 7f; MusicPlayer.prev() }
        ui.hits += playB to { playA.press.v -= 7f; MusicPlayer.togglePause() }
        ui.hits += nextB to { nextA.press.v -= 7f; MusicPlayer.next() }
        ui.hits += queueB to {
            queueA.press.v -= 7f
            if (ScreenState.page == Page.QUEUE) screen.goBackOrHome() else screen.go(Page.QUEUE)
        }
        ui.tip(prevB, if(book)I18n.text("Previous chapter") else I18n.text("Previous"), module.hotkeyName(PlayerAction.PREVIOUS), above = true)
        ui.tip(playB, I18n.text(if (playing) "Pause" else "Play"), module.hotkeyName(PlayerAction.PAUSE), above = true)
        ui.tip(nextB, if(book)I18n.text("Next chapter") else I18n.text("Next"), module.hotkeyName(PlayerAction.NEXT), above = true)
        ui.tip(queueB, I18n.text("Queue"), above = true)

        // 进度条：在栏的底部，两端上方标时间（当前时间亮一点）；鼠标移上去变粗、出现圆钮
        val dur = sample?.track?.durationMs ?: MusicPlayer.shownDurationMs
        val pos = sample?.position ?: MusicPlayer.shownPositionMs
        // 两头各留一段，不贴着播放栏的圆角
        progRect = if (ui.modern) LayoutBounds(bar.x, bar.y, bar.width, 3f)
            else LayoutBounds(bar.x + PROGRESS_INSET, bar.bottom - 11f, bar.width - PROGRESS_INSET * 2, 3f)
        val kn = progKnob.tick(if (seeking || progRect.expand(0f, 6f).contains(ui.mx, ui.my)) 1f else 0f).coerceIn(0f, 1.2f)
        val l = fmtTime(if (seeking && dur > 0) (seekFraction * dur).toLong() else pos)
        val rgt = fmtTime(dur)
        if (!seeking || ui.modern) {
            ui.tip(progRect.expand(0f, if (ui.modern) 6f else 10f),
                if (ui.modern && dur > 0) "$l / $rgt" else I18n.text("Drag to seek"),
                above = true, anchor = LayoutBounds(bar.x + bar.width / 2f - 1f, bar.y - 2f, 2f, 2f))
        }
        if (!ui.modern) {
            ui.text(l, progRect.x, progRect.y - 14f, 9.5f, ui.colors.text.copy(a = 0.9f), Theme.FONT_SEMIBOLD)
            ui.text(rgt, progRect.right - ui.width(rgt, 9.5f, Theme.FONT_SEMIBOLD), progRect.y - 14f, 9.5f, ui.colors.tertiary, Theme.FONT_SEMIBOLD)
            if (!MusicPlayer.external) MusicPlayer.currentQuality?.let { quality ->
                val label = if(book)Fanqie.timerLabel else I18n.text(quality.label) + if (MusicPlayer.fromCache) " · " + I18n.text("Local cache") else ""
                ui.text(label, progRect.x + ui.width(l, 9.5f, Theme.FONT_SEMIBOLD) + 12f, progRect.y - 14f,
                    9.5f, ui.colors.tertiary, Theme.FONT_SEMIBOLD)
            }
        }
        val thick = (if (ui.modern) 2f else 3f) + 2f * kn.coerceAtMost(1f)
        val lane = LayoutBounds(progRect.x, progRect.y + 1.5f - thick / 2f, progRect.width, thick)
        ui.card(lane, if (ui.modern) ui.colors.line else Color(1f, 1f, 1f, 0.08f), if (ui.modern) 0f else thick / 2f)
        if (dur > 0) {
            val f = if (seeking) seekFraction else (pos.toDouble() / dur).coerceIn(0.0, 1.0).toFloat()
            val progress = if (ui.darkPlayer) ui.colors.secondary else RED
            if (f > 0f || !ui.modern) ui.card(LayoutBounds(lane.x, lane.y, max(thick, lane.width * f), lane.height),
                progress, if (ui.modern) 0f else thick / 2f)
            if (kn > 0.01f) {
                val kx = lane.x + lane.width * f
                val ks = 12f * kn
                ctx.drawShape(LayoutBounds(kx - ks / 2f, progRect.y + 1.5f - ks / 2f, ks, ks), ShapeStyle(progress, ks / 2f))
            }
        }

        // 右：均衡器、变速变调 + 音量
        val vy = ry
        // 右边喇叭图标的右边缘对齐进度条的右端；窗口窄时先缩短音量条，再窄就不画音量条（按钮不和队列按钮挤在一起）
        val rightEdge = bar.right - PROGRESS_INSET - 14f
        val rightSpace = rightEdge - (cx + queueSpacing + 28f)
        val buttons = BTN_STEP * 2 + if (quality.narrator) 96f else 0f
        val showVolume = rightSpace >= VOL_GAP + buttons + VOL_MIN
        var tuneX: Float
        if (showVolume) {
            val volW = (rightSpace - VOL_GAP - buttons).coerceIn(VOL_MIN, 110f)
            volRect = LayoutBounds(rightEdge - volW, vy - 2f, volW, 4f)
            speaker(volRect.x - 22f, vy, false)
            speaker(volRect.right + 9f, vy, true)
            ui.card(volRect, ui.colors.track, 2f)
            ui.card(LayoutBounds(volRect.x, volRect.y, max(4f, volRect.width * MusicPlayer.volume), volRect.height), RED, 2f)
            val knobX = volRect.x + volRect.width * MusicPlayer.volume
            ctx.drawShape(LayoutBounds(knobX - 5f, volRect.y - 3f, 10f, 10f), ShapeStyle(ui.colors.text, 5f))
            tuneX = volRect.x - VOL_GAP - BTN_STEP + 4f
            if (!volumeDragging) {
                val percent = (MusicPlayer.volume.coerceIn(0f, 1f) * 100f).roundToInt()
                ui.tip(volRect.expand(10f, 12f), I18n.text("Volume") + " " + percent + "%", above = true)
            }
        } else {
            volRect = LayoutBounds()
            tuneX = rightEdge + 14f - 32f
        }
        // 变速变调紧挨着音量，均衡器再往左一个
        val apple = (t?.source ?: MusicSources.selected) == MusicSource.APPLE
        if (apple) {
            tune.open = false
            eq.open = false
        } else {
            tune.drawButton(LayoutBounds(tuneX, vy - 14f, 32f, 28f), vy)
        }
        // 均衡器：再往左一个
        val eqB = LayoutBounds(tuneX - BTN_STEP, vy - 14f, 32f, 28f)
        val compactVoice = quality.narrator && eqB.x - queueB.right < 54f
        if (!apple && !compactVoice) eq.drawButton(eqB, vy) else eq.open = false
        // 音质徽章：放在均衡器左边（用户需求截图的位置）；窗口太窄放不下时不画
        val badgeRight = if (compactVoice) tuneX else eqB.x
        val qualityW = if (quality.narrator) (badgeRight - queueB.right - 14f).coerceIn(40f, 88f) else quality.badgeWidth()
        val qualityX = badgeRight - 8f - qualityW
        if (!MusicPlayer.external && !apple && qualityX >= queueB.right + 6f) {
            quality.drawButton(LayoutBounds(qualityX, vy - 13f, qualityW, 26f))
        } else {
            quality.open = false
        }
        tune.drawPanel(bar)
        eq.drawPanel(bar)
        quality.drawPanel(bar)
        add.drawPanel(bar)
        if(timerOpen && t!=null)drawTimer(bar,t.albumId)
    }

    private fun drawTimer(bar:LayoutBounds,id:String){
        val x=(timerButton.x-100).coerceAtLeast(bar.x+6)
        val y=bar.y-198f
        timerRect=LayoutBounds(x,y,292f,188f)
        ui.panel(timerRect,Theme.GLASS_SIDEBAR)
        ui.text(I18n.format("Sleep timer · %s", Fanqie.timerLabel.ifEmpty { I18n.text("Off") }),x+14,y+12,12f,ui.colors.text)
        BookTimer.labels().forEachIndexed { i,name ->
            ui.pill(LayoutBounds(x+12+i%3*91,y+34+i/3*30,85f,25f),ui.colors.hover,name){
                Fanqie.setTimer(i)
                timerOpen=false
            }
        }
        ui.text(I18n.text("Skip for this book · Applies on next play"),x+14,y+127,11f,ui.colors.secondary)
        listOf("intro","outro").forEachIndexed { i,part ->
            val sec=Fanqie.skipSeconds(id,part)
            ui.pill(LayoutBounds(x+12+136*i,y+148,130f,27f),ui.colors.hover,
                I18n.format(if (i == 0) "Intro · %s" else "Outro · %s", if (sec == 0) I18n.text("Off") else I18n.format("%s sec", sec))){
                Fanqie.changeSkip(id,part)
            }
        }
        ui.hits+=timerRect to {}
    }

    /**
     * 播放模式按钮，图标用线条画：顺序 = 两条平行的右箭头，单曲循环 = 圆圈箭头里一个 1，随机 = 两条交叉的箭头。
     * 不是顺序时图标是红色
     */
    private fun drawModeButton(b: LayoutBounds, cy: Float) {
        val k = button(b, modeA)
        val book = MusicPlayer.shownTrack?.let(Fanqie::owns) == true
        val shuffle = !book && MusicPlayer.shuffle
        val one = if (book) Fanqie.repeatChapter else MusicPlayer.repeatOne
        val o = modeA.on.tick(if (shuffle || one) 1f else 0f).coerceIn(0f, 1f)
        val c = mixColor(ui.colors.text, RED, o)
        val mx = b.x + b.width / 2f
        // 和上一首 / 下一首的竖条一样粗：着色器的抗锯齿往里淡出 1 像素，太细会整条发虚
        val t = 2.2f * k
        when {
            one -> {
                // 带缺口的圆弧：从右侧稍下方开始顺时针绕到顶部偏右，缺口留在右上方，箭头在终点顺着圆弧方向
                val r = 7.5f * k
                val from = 10.0
                val to = 280.0
                val steps = 9
                for (i in 0 until steps) {
                    val a1 = Math.toRadians(from + (to - from) * i / steps)
                    val a2 = Math.toRadians(from + (to - from) * (i + 1) / steps)
                    segment(mx + (Math.cos(a1) * r).toFloat(), cy + (Math.sin(a1) * r).toFloat(),
                        mx + (Math.cos(a2) * r).toFloat(), cy + (Math.sin(a2) * r).toFloat(), t, c)
                }
                val end = Math.toRadians(to)
                // 顺时针方向的切线：(-sin, cos)
                val dir = Math.toDegrees(Math.atan2(Math.cos(end), -Math.sin(end))).toFloat()
                arrowHead(mx + (Math.cos(end) * r).toFloat(), cy + (Math.sin(end) * r).toFloat(), dir, 3.8f * k, t, c)
                val size = 9f * k
                ui.text("1", mx - ui.width("1", size, Theme.FONT_SEMIBOLD) / 2f, cy - size * 0.39f - 0.3f, size, c, Theme.FONT_SEMIBOLD)
            }
            shuffle -> {
                // 两条 S 形交叉的线：左右两端水平，中间斜着交叉，右端的箭头朝右
                val left = mx - 8f * k
                val bend1 = mx - 3.5f * k
                val bend2 = mx + 3f * k
                val right = mx + 7.5f * k
                val dy = 4.5f * k
                for (sign in floatArrayOf(-1f, 1f)) {
                    val y1 = cy + sign * dy
                    val y2 = cy - sign * dy
                    segment(left, y1, bend1, y1, t, c)
                    segment(bend1, y1, bend2, y2, t, c)
                    segment(bend2, y2, right, y2, t, c)
                    arrowHead(right, y2, 0f, 3.8f * k, t, c)
                }
            }
            else -> {
                // 两条平行的右箭头
                for (dy in floatArrayOf(-3.5f * k, 3.5f * k)) {
                    segment(mx - 8f * k, cy + dy, mx + 7.5f * k, cy + dy, t, c)
                    arrowHead(mx + 7.5f * k, cy + dy, 0f, 3.8f * k, t, c)
                }
            }
        }
        val modeName = when {
            book -> if (one) "Repeat chapter" else "Play in order"
            one -> "Repeat one"
            shuffle -> "Shuffle"
            else -> "Play in order"
        }
        ui.tip(b, I18n.text("Play mode") + " · " + I18n.text(modeName), above = true)
        ui.hits += b to {
            modeA.press.v -= 7f
            Library.showTemporaryStatus(if (book) Fanqie.cycleMode() else I18n.text(module.cyclePlayMode()), 1_500L)
        }
    }

    /**
     * 画一条从 (x1, y1) 到 (x2, y2)、粗 [thick] 的线：两头各多出半个线宽做成胶囊，
     * 再短的线段也画得出来（圆角不会超过宽度的一半），相邻线段在接缝处自然重叠成圆角
     */
    private fun segment(x1: Float, y1: Float, x2: Float, y2: Float, thick: Float, color: Color) {
        // 水平 / 竖直的线对齐到屏幕像素：界面缩放不是整数时，几条平行线会落在像素格的不同位置，
        // 有的实、有的被抗锯齿摊开，看着粗细不一样
        if (abs(y1 - y2) < 0.01f || abs(x1 - x2) < 0.01f) {
            ui.crispLine(x1, y1, x2, y2, thick, color)
            return
        }
        val len = Math.hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()).toFloat()
        val ang = Math.toDegrees(Math.atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())).toFloat()
        val ctx = ui.ctx
        ctx.pushTranslate((x1 + x2) / 2f, (y1 + y2) / 2f, 0f)
        ctx.pushRotate(ang, 0f, 0f, 1f)
        val full = len + thick
        ui.card(LayoutBounds(-full / 2f, -thick / 2f, full, thick), color, thick / 2f)
        ctx.popTransform()
        ctx.popTransform()
    }

    /** 箭头尖在 (x, y)，朝 [degrees] 方向（0 = 向右），两边各一道 [size] 长的斜线 */
    private fun arrowHead(x: Float, y: Float, degrees: Float, size: Float, thick: Float, color: Color) {
        for (side in floatArrayOf(-1f, 1f)) {
            val a = Math.toRadians((degrees + 180f + side * 42f).toDouble())
            segment(x, y, x + (Math.cos(a) * size).toFloat(), y + (Math.sin(a) * size).toFloat(), thick, color)
        }
    }

    /**
     * 播放栏的底：和侧栏同一种液态玻璃，圆角更大；下面压着一团强调色的光晕
     */
    private fun drawPanel(bar: LayoutBounds) {
        if (ui.modern) {
            ui.card(bar, if (ui.darkPlayer) MODERN_DARK_BAR else ui.colors.panel, 0f)
            return
        }
        val glowW = bar.width * 0.6f
        ui.ctx.drawShape(LayoutBounds(bar.x + (bar.width - glowW) / 2f, bar.bottom - 40f, glowW, 36f),
            ShapeStyle(Color.TRANSPARENT, 18f, shadow = ShadowStyle(RED.copy(a = 0.12f), 30f, Vec2(0f, -6f))))
        ui.ctx.drawGlass(bar, BAR_GLASS)
    }

    /**
     * 播放键：实心的强调色圆；正在播放时外面一圈一圈地往外扩散。
     * 返回当前的缩放（悬停放大、点击回弹），里面的图标按它缩放
     */
    private fun drawPlayDisc(b: LayoutBounds): Float {
        val ctx = ui.ctx
        val hover = playA.hover.tick(if (ui.hover(b)) 1f else 0f).coerceIn(0f, 1f)
        val k = 1f + playA.press.tick(0f) * 0.14f + hover * 0.06f
        if (!ui.modern && screen.playing) {
            val phase = (System.nanoTime() / 1e9 % 2.8 / 2.8).toFloat()
            if (phase < 0.7f) {
                val ring = b.scaled(k * (1f + 0.4f * phase / 0.7f))
                ctx.drawShape(ring, ShapeStyle(Color.TRANSPARENT, ring.height / 2f, 1.5f, RED.copy(a = 0.7f * (1f - phase / 0.7f))))
            }
        }
        val disc = b.scaled(k)
        ctx.drawShape(disc, ShapeStyle(if (ui.darkPlayer) ui.colors.hover else RED, disc.height / 2f))
        return k
    }

    /** 圆形按钮的底：悬停时渐显、跟着点击回弹；返回当前的缩放，图标按它缩放 */
    private fun button(b: LayoutBounds, a: Anim): Float {
        val h = a.hover.tick(if (ui.hover(b)) 1f else 0f).coerceIn(0f, 1f)
        val k = 1f + a.press.tick(0f) * 0.14f + h * 0.04f
        if (h > 0.01f) {
            val d = b.scaled(k)
            ui.ctx.drawShape(d, ShapeStyle(ui.colors.hover.copy(a = ui.colors.hover.a * h), d.height / 2f))
        }
        return k
    }

    /** 评论按钮：对话气泡 + 评论数（点开当前歌曲的评论页；只有网易云有） */
    private fun drawCommentsButton(b: LayoutBounds, track: NeteaseTrack) {
        val k = button(b, commentA)
        val count = screen.comments.countFor(track)
        val cy = b.y + b.height / 2f
        val iconX = b.x + 12f
        // 气泡：圆角矩形 + 左下角小尾巴 + 三个点
        val bubble = LayoutBounds(iconX - 7f * k, cy - 7.5f * k, 14f * k, 10.5f * k)
        ui.card(bubble, ui.colors.text, 5f * k)
        val ctx = ui.ctx
        ctx.pushTranslate(bubble.x + 3.2f * k, bubble.bottom - 0.8f * k, 0f)
        ctx.pushRotate(38f, 0f, 0f, 1f)
        ui.card(LayoutBounds(-2f * k, -2f * k, 4f * k, 4f * k), ui.colors.text, 1.2f * k)
        ctx.popTransform()
        ctx.popTransform()
        val dot = 1.6f * k
        for (i in 0 until 3) {
            ui.card(LayoutBounds(bubble.x + 3.4f * k + i * 3.0f * k, cy - 1.2f * k - dot / 2f, dot, dot),
                if (ui.modern && !ui.darkPlayer) ui.colors.panel else Color(0.10f, 0.10f, 0.13f, 1f), dot / 2f)
        }
        // 评论数：还没拿到时显示 …，一万以上显示 9999+
        val text = when {
            count == null -> "…"
            count > 9999 -> "9999+"
            else -> count.toString()
        }
        ui.text(text, iconX + 10f, cy - 5.5f, 9f, ui.colors.secondary, Theme.FONT_SEMIBOLD)
        ui.hits += b to {
            commentA.press.v -= 7f
            screen.openComments(track)
        }
        ui.tip(b, I18n.text("Comments") + if (count != null) " · $count" else "", above = true)
    }

    /** 随机 / 单曲循环：选中的红底渐入渐出，点击先缩再弹回 */
    private fun toggleButton(b: LayoutBounds, vy: Float, on: Boolean, a: Anim, glyph: String, action: () -> Unit) {
        val o = a.on.tick(if (on) 1f else 0f).coerceIn(0f, 1f)
        val h = a.hover.tick(if (ui.hover(b)) 1f else 0f).coerceIn(0f, 1f)
        val k = 1f + a.press.tick(0f) * 0.14f
        val base = mixColor(Color(1f, 1f, 1f, 0.07f), ui.colors.hover, h)
        ui.card(b.scaled(k), mixColor(base, RED.copy(a = 0.85f), o), 9f * k)
        ui.icon(glyph, b.x + 16f, vy, 14f * k, ui.colors.text)
        ui.hits += b to {
            a.press.v -= 7f
            action()
        }
    }

    /** 小喇叭图标：方块 + 喇叭口，loud = 右边再加两道声波 */
    private fun speaker(x: Float, cy: Float, loud: Boolean) {
        ui.card(LayoutBounds(x, cy - 2.5f, 3.5f, 5f), ui.colors.secondary, 1f)
        ui.card(LayoutBounds(x + 3f, cy - 5f, 3.5f, 10f), ui.colors.secondary, 1.2f)
        if (loud) {
            ui.card(LayoutBounds(x + 8.5f, cy - 2.5f, 1.4f, 5f), ui.colors.secondary, 0.7f)
            ui.card(LayoutBounds(x + 11.5f, cy - 4.5f, 1.4f, 9f), ui.colors.secondary, 0.7f)
        }
    }

    /** 点在进度条 / 音量条上就处理掉，返回 true；按在进度条上开始拖动 */
    fun mouseDown(mx: Int, my: Int): Boolean {
        if(timerOpen && !timerRect.contains(mx,my) && !timerButton.contains(mx,my))timerOpen=false
        if (tune.mouseDown(mx, my)) return true
        if (eq.mouseDown(mx, my)) return true
        if (quality.mouseDown(mx, my)) return true
        if (add.mouseDown(mx, my)) return true
        if (progRect.expand(0f, 6f).contains(mx, my)) {
            if (MusicPlayer.shownDurationMs > 0) {
                seeking = true
                seekFraction = fractionAt(mx)
            }
            return true
        }
        if (volRect.width > 0f && volRect.expand(6f, 8f).contains(mx, my)) {
            volumeDragging = true
            setVolumeAt(mx)
            return true
        }
        return false
    }

    /** 按住拖动：拖进度条时跟着鼠标走（拖出条外也算），否则拖音量 */
    fun mouseDrag(mx: Int, my: Int) {
        if (tune.dragging) {
            tune.mouseDrag(mx)
            return
        }
        if (eq.dragging) {
            eq.mouseDrag(my)
            return
        }
        if (seeking) {
            seekFraction = fractionAt(mx)
            return
        }
        if (volRect.width > 0f && volRect.expand(12f, 12f).contains(mx, my)) setVolumeAt(mx)
    }

    /** 松开鼠标：拖进度条的话现在才跳过去 */
    fun mouseUp() {
        tune.mouseUp()
        eq.mouseUp()
        volumeDragging = false
        if (!seeking) return
        seeking = false
        val dur = MusicPlayer.shownDurationMs
        if (dur > 0) MusicPlayer.seek((seekFraction * dur).toLong())
    }

    private fun fractionAt(x: Int): Float =
        if (progRect.width <= 0f) 0f else ((x - progRect.x) / progRect.width).coerceIn(0f, 1f)

    private fun setVolumeAt(x: Int) {
        // 音量条还没画出来（宽度是 0）时算出来是 NaN
        if (volRect.width <= 0f) return
        val v = ((x - volRect.x) / volRect.width).coerceIn(0f, 1f)
        module.setVolume(v)
        MusicPlayer.volume = v
    }
}

/** 播放栏的玻璃：用侧栏那一套，圆角放大、阴影比侧栏淡一点 */
private val BAR_GLASS = Theme.GLASS_SIDEBAR.copy(radius = 28f, shadow = ShadowStyle(Color(0f, 0f, 0f, 0.10f), 14f, Vec2(0f, -3f)))
private val MODERN_DARK_BAR = Color.fromHex("#262B2E")
/** 右边小按钮的间隔（按钮 32 宽） */
private const val BTN_STEP = 36f
/** 评论按钮宽一点：气泡 + 评论数 */
private const val COMMENT_W = 46f
/** 最靠右的按钮和音量条之间：留给左边的小喇叭 */
private const val VOL_GAP = 32f
/** 音量条最短 */
private const val VOL_MIN = 40f
/** 进度条离播放栏左右两边的距离 */
private const val PROGRESS_INSET = 72f
