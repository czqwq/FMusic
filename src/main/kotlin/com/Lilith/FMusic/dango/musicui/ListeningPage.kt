package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.DangoClient
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.MusicScreen
import com.Lilith.FMusic.dango.platform.Keys
import com.Lilith.FMusic.dango.rooms.ListeningClient
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.Theme

internal class ListeningPage(private val screen: MusicScreen) {
    private val ui = screen.ui
    private var name = ""
    var focused = false
        private set
    var area = LayoutBounds()
    private var field = LayoutBounds()
    private var scroll = 0f
    private var maxScroll = 0f

    fun click(hit: Hit?) {
        if (hit?.first !== field) focused = false
    }

    fun scroll(wheel: Int) {
        scroll = (scroll + if (wheel > 0) -64f else 64f).coerceIn(0f, maxScroll)
    }

    fun keyTyped(char: Char, key: Int): Boolean {
        if (!focused) return false
        val ctrl = DangoClient.platform.ctrlDown
        when {
            key == Keys.ESCAPE -> focused = false
            key == Keys.RETURN || key == Keys.NUMPADENTER -> create()
            key == Keys.BACK -> name = name.dropLast(1)
            ctrl && key == Keys.A -> name = ""
            ctrl && key == Keys.V -> name = (name + DangoClient.platform.clipboard.filter(Keys::isAllowedChar)).take(28)
            !ctrl && Keys.isAllowedChar(char) && name.length < 28 -> name += char
        }
        return true
    }

    private fun create() {
        if (name.isBlank()) return
        ListeningClient.action("create", name.trim())
        focused = false
    }

    fun draw(page: LayoutBounds) {
        ui.text(I18n.text("Listening rooms"), page.x, page.y, 22f, Theme.TEXT_PRIMARY, Theme.FONT_DISPLAY)
        val view = screen.captureSample?.listening ?: ListeningClient.view
        if (view == null) {
            ui.text(I18n.text("Listening rooms are unavailable on this server"), page.x, page.y + 38f, 13f, Theme.TEXT_SECONDARY)
            return
        }
        val joined = view.rooms.find { it.id == view.joined }
        val target = view.target
        val subtitle = when {
            target != null -> I18n.format("Listening to %s · %s", target.peer.name, target.state.song.title)
            joined != null -> I18n.format("In room: %s", joined.name)
            else -> I18n.format("Nearby sharing range: %d blocks", view.radius)
        }
        ui.text(ui.trim(subtitle, page.width - 12f, 11f), page.x, page.y + 30f, 11f, Theme.TEXT_SECONDARY)
        field = LayoutBounds(page.x, page.y + 50f, (page.width - 206f).coerceAtMost(320f), 30f)
        ui.card(field, if (focused) Theme.CARD_HOVER else Theme.CARD, 8f)
        val label = if (name.isEmpty() && !focused) I18n.text("Room name") else name + if (focused && caretVisible()) "|" else ""
        ui.text(ui.trim(label, field.width - 20f, 12f), field.x + 10f, field.y + 9f, 12f, Theme.TEXT_PRIMARY)
        ui.hits += field to { screen.blurTextFields(); focused = true }
        button(LayoutBounds(field.right + 8f, field.y, 96f, 30f), "Create room") { create() }
        if (joined != null) button(LayoutBounds(field.right + 112f, field.y, 88f, 30f), "Leave room") { ListeningClient.action("leave") }
        area = LayoutBounds(page.x, page.y + 90f, page.width - 12f, (page.height - 90f - ui.bottomInset).coerceAtLeast(0f))
        var y = area.y - scroll
        ui.beginClip(area)
        fun heading(text: String) {
            ui.text(I18n.text(text), area.x, y + 6f, 12f, Theme.TEXT_SECONDARY, Theme.FONT_SEMIBOLD)
            y += 27f
        }
        fun row(text: String, action: String? = null, detail: String = "", invoke: (() -> Unit)? = null) {
            val box = LayoutBounds(area.x, y, area.width, 35f)
            ui.card(box, Theme.CARD, 8f)
            ui.text(ui.trim(text, box.width - 210f, 12f), box.x + 12f, y + 11f, 12f, Theme.TEXT_PRIMARY)
            if (detail.isNotEmpty()) ui.text(ui.trim(detail, 95f, 10f), box.right - 194f, y + 12f, 10f, Theme.TEXT_SECONDARY)
            if (action != null && invoke != null) button(LayoutBounds(box.right - 91f, y + 4f, 82f, 27f), action, area, invoke)
            y += 41f
        }
        if (view.invites.isNotEmpty()) {
            heading("Room invitations")
            for (invite in view.invites) {
                val rowY = y
                row(I18n.format("%s invited you to %s", invite.from, invite.room.name), "Accept") {
                    ListeningClient.action("accept", invite.room.id)
                }
                button(LayoutBounds(area.right - 185f, rowY + 4f, 82f, 27f), "Decline", area) {
                    ListeningClient.action("decline", invite.room.id)
                }
            }
        }
        heading("Open rooms")
        if (view.rooms.isEmpty()) row(I18n.text("No listening rooms yet"))
        for (room in view.rooms) {
            val detail = "${room.host} · ${room.members}"
            if (room.id == view.joined) row(room.name, detail = detail)
            else row(room.name, "Join", detail) { ListeningClient.action("join", room.id) }
        }
        if (joined != null && view.peers.isNotEmpty()) {
            heading("Invite a player")
            for (peer in view.peers) row(peer.name, "Invite") { ListeningClient.action("invite", peer.id) }
        }
        ui.endClip()
        maxScroll = (y + scroll - area.bottom).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)
    }

    private fun button(bounds: LayoutBounds, label: String, clip: LayoutBounds? = null, action: () -> Unit) {
        val hit = clip?.let(bounds::intersect) ?: bounds
        if (hit.width <= 0 || hit.height <= 0) return
        ui.card(bounds, if (ui.hover(hit)) Theme.CARD_HOVER else Theme.CARD, 8f)
        val text = I18n.text(label)
        ui.text(text, bounds.x + (bounds.width - ui.width(text, 11f)) / 2f, bounds.y + (bounds.height - 11f) / 2f,
            11f, Theme.TEXT_PRIMARY)
        ui.hits += hit to action
    }
}
