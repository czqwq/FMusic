package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.DangoClient
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.dango.music.BilibiliRequests
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.MusicScreen
import com.Lilith.FMusic.dango.platform.Keys
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.Theme

internal class RequestsPage(private val screen: MusicScreen, private val module: NeteaseMusicModule) {
    private enum class Field { ROOM, MESSAGE }
    private val ui = screen.ui
    private var edit: Field? = null
    private var input = ""
    private var simulated = ""
    private var activeField = LayoutBounds()
    private var scroll = 0f
    private var maxScroll = 0f
    var area = LayoutBounds()
    val focused: Boolean get() = edit != null

    fun click(hit: Hit?) {
        if (hit?.first !== activeField) blur()
    }

    fun blur() {
        if (edit == Field.ROOM) module.bilibiliRoom.value = input
        if (edit == Field.MESSAGE) simulated = input
        edit = null
    }

    fun scroll(wheel: Int) {
        scroll = (scroll + if (wheel > 0) -72f else 72f).coerceIn(0f, maxScroll)
    }

    fun keyTyped(char: Char, key: Int): Boolean {
        val field = edit ?: return false
        val platform = DangoClient.platform
        when {
            key == Keys.ESCAPE -> blur()
            key == Keys.RETURN || key == Keys.NUMPADENTER -> {
                if (field == Field.ROOM) { blur(); connect() } else { BilibiliRequests.simulate(input); blur() }
            }
            key == Keys.BACK -> input = input.dropLast(1)
            platform.ctrlDown && key == Keys.A -> input = ""
            platform.ctrlDown && key == Keys.V -> append(platform.clipboard)
            !platform.ctrlDown && Keys.isAllowedChar(char) -> append(char.toString())
        }
        return true
    }

    private fun append(text: String) {
        input = if (edit == Field.ROOM) (input + text.filter { it in '0'..'9' }).take(18)
        else (input + text.filter(Keys::isAllowedChar)).take(260)
    }

    private fun connect() {
        val id = module.bilibiliRoom.value.toLongOrNull()?.takeIf { it > 0L }
        if (id == null) Library.showTemporaryStatus(I18n.text("Enter a valid live room number"), 4000)
        else BilibiliRequests.connect(id)
    }

    fun draw(page: LayoutBounds) {
        ui.text(I18n.text("Bilibili requests"), page.x, page.y, 22f, Theme.TEXT_PRIMARY, Theme.FONT_DISPLAY)
        val service = BilibiliRequests
        val sample = screen.captureSample
        val state = I18n.text("Bilibili ${service.state.name}")
        val status = listOfNotNull(state, service.connectedRoom?.toString(), service.error.takeIf { it.isNotBlank() })
            .joinToString(" · ")
        ui.text(ui.trim(status, page.width, 11f), page.x, page.y + 29f, 11f, Theme.TEXT_SECONDARY)
        val room = LayoutBounds(page.x, page.y + 49f, (page.width - 180f).coerceAtLeast(80f), 28f)
        field(room, Field.ROOM, module.bilibiliRoom.value, "Live room number")
        button(LayoutBounds(room.right + 6f, room.y, 88f, 28f), "Connect / retry") { connect() }
        button(LayoutBounds(room.right + 99f, room.y, 76f, 28f), "Disconnect") { service.disconnect() }
        val message = LayoutBounds(page.x, room.bottom + 7f, (page.width - 180f).coerceAtLeast(80f), 28f)
        field(message, Field.MESSAGE, simulated, "/song song name or ID")
        button(LayoutBounds(message.right + 6f, message.y, 88f, 28f), "Simulate chat") {
            service.simulate(simulated)
        }
        button(LayoutBounds(message.right + 99f, message.y, 76f, 28f), "Copy cookie path") {
            runCatching { DangoClient.platform.clipboard = service.cookiePath.toString() }
                .onFailure { Library.showTemporaryStatus(I18n.text("Unable to open credential storage"), 4000L) }
        }
        val last = sample?.versions ?: service.result
        val resultText = I18n.text(if (sample == null) service.status else "Choose a song version")
        val feedback = if (last == null) resultText else "${last.keyword} · $resultText"
        ui.text(ui.trim(feedback, page.width, 11f), page.x, message.bottom + 7f, 11f, Theme.TEXT_SECONDARY)
        area = LayoutBounds(page.x, message.bottom + 26f, page.width, (page.bottom - message.bottom - 26f - ui.bottomInset).coerceAtLeast(0f))
        if (area.height <= 0f) return
        var y = area.y - scroll
        ui.beginClip(area)
        for (pending in if (sample == null) service.pending() else listOf(sample.versions)) {
            val who = pending.viewer.ifEmpty { I18n.text("Simulated chat") }
            ui.text(ui.trim("${pending.keyword} · $who", area.width - 40f, 11f), area.x + 5f, y + 8f, 11f, Theme.TEXT_SECONDARY)
            button(LayoutBounds(area.right - 33f, y, 27f, 24f), "×", area) { service.dismiss(pending) }
            y += 28f
            for (track in pending.tracks) {
                val row = LayoutBounds(area.x, y, area.width, 34f)
                drawRow(row, "${track.name} · ${track.artists.joinToString(" / ")}")
                button(LayoutBounds(row.right - 103f, y + 4f, 45f, 26f), "Queue", area) { service.select(pending, track) }
                button(LayoutBounds(row.right - 54f, y + 4f, 48f, 26f), "Copy", area) { DangoClient.platform.clipboard = "/song ${track.id}" }
                y += 39f
            }
        }
        val queue = sample?.requests ?: service.queue()
        ui.text("${I18n.text("Request queue")} · ${queue.size}", area.x + 4f, y + 5f, 12f, Theme.TEXT_SECONDARY)
        y += 25f
        for ((index, request) in queue.withIndex()) {
            val row = LayoutBounds(area.x, y, area.width, 34f)
            val viewer = request.viewer.ifEmpty { I18n.text("Simulated chat") }
            drawRow(row, "${index + 1}. ${request.track.name} · $viewer")
            button(LayoutBounds(row.right - 137f, y + 4f, 39f, 26f), "Play", area) { MusicPlayer.playRequest(request) }
            button(LayoutBounds(row.right - 94f, y + 4f, 24f, 26f), "↑", area) { service.move(request, -1) }
            button(LayoutBounds(row.right - 66f, y + 4f, 24f, 26f), "↓", area) { service.move(request, 1) }
            button(LayoutBounds(row.right - 38f, y + 4f, 32f, 26f), "×", area) { service.remove(request) }
            y += 39f
        }
        ui.endClip()
        maxScroll = (y + scroll - area.bottom).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)
    }

    private fun drawRow(row: LayoutBounds, title: String) {
        if (row.intersect(area).height <= 0f) return
        ui.card(row, Theme.CARD, 8f)
        ui.text(ui.trim(title, row.width - 150f, 12f), row.x + 8f, row.y + 10f, 12f, Theme.TEXT_PRIMARY)
    }

    private fun field(box: LayoutBounds, field: Field, value: String, hint: String) {
        val editing = edit == field
        if (editing) activeField = box
        ui.card(box, if (editing) Theme.CARD_HOVER else Theme.CARD, 8f)
        val text = if (editing) input + if (caretVisible()) "|" else "" else value.ifEmpty { I18n.text(hint) }
        ui.text(ui.trim(text, box.width - 16f, 12f), box.x + 8f, box.y + 8f, 12f, Theme.TEXT_PRIMARY)
        ui.hits += box to {
            if (!editing) {
                screen.blurTextFields()
                edit = field
                activeField = box
                input = value
            }
        }
    }

    private fun button(box: LayoutBounds, key: String, clip: LayoutBounds? = null, action: () -> Unit) {
        val hit = clip?.let(box::intersect) ?: box
        if (hit.width <= 0f || hit.height <= 0f) return
        ui.card(box, if (ui.hover(hit)) Theme.CARD_HOVER else Theme.CARD, 7f)
        val text = I18n.text(key)
        ui.text(text, box.x + (box.width - ui.width(text, 10f)) / 2f, box.y + 8f, 10f, Theme.TEXT_PRIMARY)
        ui.hits += hit to action
    }
}
