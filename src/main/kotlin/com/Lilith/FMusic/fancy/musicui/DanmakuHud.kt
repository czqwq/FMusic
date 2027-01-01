package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.music.BilibiliRequests
import com.Lilith.FMusic.fancy.music.ChatLanes
import com.Lilith.FMusic.fancy.music.LiveDanmaku
import com.Lilith.FMusic.fancy.music.LiveDanmaku.Kind
import com.Lilith.FMusic.fancy.music.LiveFeed
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.utils.Color
import com.Lilith.FMusic.server.bili.bilibili.BilibiliLiveClient.State

internal class DanmakuHud {
    private val canvas by lazy { FancyClient.gfx.newCanvas() }
    private val ui = Ui { canvas }
    private val lanes = ChatLanes()
    private val muted = Color.fromRGB(0xC5C6D0)
    private val blue = Color.fromRGB(0x87D7FA)
    private val pink = Color.fromRGB(0xFF779D)
    private val gold = Color.fromRGB(0xFFCE88)
    private val coral = Color.fromRGB(0xE9665F)
    private val wine = Color.fromRGB(0xBD446C)
    private val bronze = Color.fromRGB(0xA9682A)
    private val teal = Color.fromRGB(0x1C859B)
    private var session = -1L
    private var language = -1
    private var panelWidth = -1f
    private val rows = ArrayDeque<Row>()

    private fun refresh(feed: LiveFeed.Snapshot) {
        if (session != feed.session) {
            session = feed.session
            rows.clear()
        }
    }

    fun render(module: NeteaseMusicModule, hidden: Boolean) {
        val feed = BilibiliRequests.live
        refresh(feed)
        val show = !hidden && module.chatHud.get() &&
            (BilibiliRequests.state != State.STOPPED || feed.items.isNotEmpty())
        val scroll = !hidden && module.scrollingChat.get()
        if (!scroll) lanes.reset(feed)
        if (!show && (!scroll || feed.items.isEmpty())) return

        val p = FancyClient.platform
        val scale = minOf(p.windowWidth / 1280f, p.windowHeight / 800f).coerceAtLeast(0.5f)
        val width = p.windowWidth / scale
        val height = p.windowHeight / scale
        val flights = if (!scroll) emptyList() else lanes.frame(feed, System.nanoTime(), width,
            module.chatLanes.value, module.chatSeconds.value) { text, media ->
            DanmakuImages.width(ui, text, media, 21f, Theme.FONT_SEMIBOLD)
        }
        if (!show && flights.isEmpty()) return
        ui.scale = scale
        canvas.begin(false, 0, 0)
        try {
            canvas.pushScale(scale, scale, 1f)
            ui.mt.clear()
            DanmakuImages.beginFrame()
            for (flight in flights) {
                val y = 62f + flight.lane * 29f
                val color = Color.fromRGB(flight.color).lerp(Color.WHITE, 0.22f)
                DanmakuImages.draw(ui, flight.text, flight.media, flight.x, y, 21f, color, Theme.FONT_SEMIBOLD, shadow = true)
            }
            if (show) {
                val w = minOf(326f, width)
                val h = minOf(66f + module.chatRows.value * 24f, height)
                paintPanel(ui, module.chatAnchor.place(w, h, width, height), feed, module.chatOpacity.value)
            }
            canvas.popTransform()
            ui.mt.flush(scale)
        } finally {
            canvas.end()
        }
    }

    private fun badge(item: LiveDanmaku): String = buildList {
        when {
            item.anchor -> add(I18n.text("Anchor"))
            item.admin -> add(I18n.text("Moderator"))
        }
        when (item.kind) {
            Kind.SUPER_CHAT -> add("¥${item.amount}")
            Kind.GUARD -> add(I18n.text("Guard"))
            Kind.GIFT -> add(I18n.text("Gift"))
            else -> if (item.level > 0) add("Lv ${item.level}")
        }
    }.joinToString(" ")

    private fun badgeColor(item: LiveDanmaku): Color = when {
        item.anchor -> wine
        item.admin -> teal
        item.kind == Kind.CHAT || item.kind == Kind.JOIN -> coral
        item.kind == Kind.GIFT -> wine
        else -> bronze
    }

    private fun body(item: LiveDanmaku): String = when (item.kind) {
        Kind.GIFT -> "${item.text} ×${item.amount}"
        Kind.JOIN -> I18n.text("Joined the room")
        else -> item.text
    }

    private class Row(val item: LiveDanmaku, val name: String, val tag: String, val tagX: Float,
                      val tagWidth: Float, val start: Float, val text: String, val end: Int)

    // Measure a visible message once. This also keeps GIF advances stable while a texture loads.
    private fun layout(ui: Ui, item: LiveDanmaku): Row {
        rows.firstOrNull { it.item === item }?.let { return it }
        val tag = badge(item)
        val badgeWidth = if (tag.isEmpty()) 0f else ui.width(tag, 11f) + 10f
        val name = ui.trim(item.user.ifBlank {
            I18n.text(if (item.uid == -1L) "Simulated chat" else "Viewer")
        }, minOf(103f, panelWidth - badgeWidth - 68f), 14f)
        val tagX = ui.width(name, 14f) + 6f
        val start = tagX + if (tag.isEmpty()) 0f else badgeWidth + 6f
        val text = body(item).take(100).dropLastWhile { it.isHighSurrogate() }
        val end = DanmakuImages.split(ui, text, item.media, 14f, panelWidth - start)
        return Row(item, name, tag, tagX, badgeWidth, start, text, end).also {
            if (rows.size >= 32) rows.removeFirst()
            rows.addLast(it)
        }
    }

    /** The in-panel preview shares the HUD's typography and line breaks. */
    fun drawPanel(ui: Ui, box: LayoutBounds, feed: LiveFeed.Snapshot, opacity: Float) {
        refresh(feed)
        DanmakuImages.beginFrame()
        paintPanel(ui, box, feed, opacity)
    }

    private fun paintPanel(ui: Ui, box: LayoutBounds, feed: LiveFeed.Snapshot, opacity: Float) {
        val x = box.x + 14f
        val right = box.right - 14f
        val nameX = x + 26f
        if (language != I18n.language || panelWidth != right - nameX) {
            language = I18n.language
            panelWidth = right - nameX
            rows.clear()
        }
        val top = box.y + 13f
        ui.card(box, Color(0.055f, 0.061f, 0.082f, opacity), 12f)
        ui.text(I18n.text("Live chat"), x, top, 15f, Color.WHITE, Theme.FONT_SEMIBOLD)
        val state = BilibiliRequests.state
        val label = BilibiliRequests.connectedRoom?.takeIf { state == State.CONNECTED }?.let { "#$it" }
            ?: I18n.text("Bilibili ${state.name}")
        val labelX = right - ui.width(label, 12f)
        ui.card(LayoutBounds(labelX - 12f, top + 5f, 6f, 6f),
            if (state == State.CONNECTED) Color.fromRGB(0x58E3AE) else muted, 3f)
        ui.text(label, labelX, top + 2f, 12f, muted)
        val stats = listOfNotNull(feed.watched?.let { I18n.format("%s watched", it) },
            I18n.format("%s messages", feed.count), I18n.format("%s queued", BilibiliRequests.queueSize()))
        ui.text(ui.trim(stats.joinToString("   ·   "), right - x, 12f), x, top + 23f, 12f, muted)
        ui.card(LayoutBounds(x, top + 42f, right - x, 1f), Color.WHITE.copy(a = 0.13f), 0f)
        if (feed.items.isEmpty()) {
            ui.text(I18n.text("Waiting for chat…"), x, top + 58f, 14f, muted)
            return
        }

        // Fill from the latest message backwards, reserving room for wrapped lines.
        var bottom = box.bottom - 5f
        for (item in feed.items.asReversed()) {
            if (bottom - 24f < box.y + 58f) break
            val row = layout(ui, item)
            val start = nameX + row.start
            val wrap = row.end < row.text.length && bottom - 43f >= box.y + 58f
            val y = bottom - if (wrap) 39f else 20f
            DanmakuImages.avatar(ui, item, x, y - 3.5f, 20f)
            ui.text(row.name, nameX, y, 14f, blue)
            if (row.tagWidth > 0f) {
                val tagX = nameX + row.tagX
                ui.card(LayoutBounds(tagX, y - 1f, row.tagWidth, 16f), badgeColor(item), 7f)
                ui.text(row.tag, tagX + 5f, y + 1f, 11f, Color.WHITE)
            }
            val color = when (item.kind) {
                Kind.CHAT -> Color.WHITE
                Kind.GIFT -> pink
                Kind.JOIN -> muted
                else -> gold
            }
            if (wrap) {
                DanmakuImages.draw(ui, row.text.take(row.end), item.media, start, y, 14f, color)
                DanmakuImages.draw(ui, row.text.drop(row.end), item.media, nameX, y + 19f, 14f, color, maxWidth = panelWidth)
            } else {
                DanmakuImages.draw(ui, row.text, item.media, start, y, 14f, color, maxWidth = right - start)
            }
            bottom = y - 4f
        }
    }
}
