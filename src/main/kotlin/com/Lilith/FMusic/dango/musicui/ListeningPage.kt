package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.DangoClient
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.music.MusicPlayer
import com.Lilith.FMusic.dango.music.MusicScreen
import com.Lilith.FMusic.dango.platform.Keys
import com.Lilith.FMusic.dango.rooms.ListenView
import com.Lilith.FMusic.dango.rooms.ListeningAudio
import com.Lilith.FMusic.dango.rooms.ListeningClient
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.Theme

internal class ListeningPage(private val screen: MusicScreen) {
    private data class RowAction(val label: String, val invoke: () -> Unit)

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
        val sample = screen.captureSample?.listening
        val view = sample ?: ListeningClient.view
        if (view == null) {
            ui.text(I18n.text("Listening rooms are unavailable on this server"), page.x, page.y + 38f, 13f, Theme.TEXT_SECONDARY)
            return
        }
        val joined = view.rooms.find { it.id == view.joined }
        val contentWidth = (page.width - 12f).coerceAtLeast(0f)
        val subtitle = if (joined != null) I18n.format("In room: %s", joined.name)
            else I18n.format("Nearby sharing range: %d blocks", view.radius)
        ui.text(ui.trim(subtitle, contentWidth, 12f), page.x, page.y + 30f, 12f, Theme.TEXT_PRIMARY)
        val status = if (sample == null) playbackStatus(view) else sample.target?.let {
            I18n.format("Shared song · %s · %s", it.peer.name, it.state.song.title)
        }.orEmpty()
        val resume = joined != null && sample == null && ListeningClient.canResumePersonal
        val resumeLabel = "Resume personal playback"
        val resumeWidth = if (resume) buttonWidth(resumeLabel).coerceAtMost(contentWidth * 0.5f) else 0f
        if (resume) {
            button(LayoutBounds(page.x + contentWidth - resumeWidth, page.y + 45f, resumeWidth, 24f), resumeLabel) {
                ListeningClient.resumePersonal()
            }
        }
        if (status.isNotEmpty()) {
            val statusWidth = (contentWidth - if (resume) resumeWidth + 10f else 0f).coerceAtLeast(0f)
            ui.text(ui.trim(status, statusWidth, 11f), page.x, page.y + 51f, 11f, Theme.TEXT_SECONDARY)
        }
        val formTop = if (status.isNotEmpty() || resume) 75f else 50f
        val formButtons = if (joined != null) 200f else 104f
        field = LayoutBounds(page.x, page.y + formTop, (contentWidth - formButtons).coerceIn(0f, 320f), 30f)
        ui.card(field, if (focused) Theme.CARD_HOVER else Theme.CARD, 8f)
        val label = if (name.isEmpty() && !focused) I18n.text("Room name") else name + if (focused && caretVisible()) "|" else ""
        ui.text(ui.trim(label, (field.width - 20f).coerceAtLeast(0f), 12f), field.x + 10f, field.y + 9f, 12f, Theme.TEXT_PRIMARY)
        ui.hits += field to { screen.blurTextFields(); focused = true }
        button(LayoutBounds(field.right + 8f, field.y, 96f, 30f), "Create room", page) { create() }
        if (joined != null) button(LayoutBounds(field.right + 112f, field.y, 88f, 30f), "Leave room", page) { ListeningClient.action("leave") }
        val listTop = formTop + 40f
        area = LayoutBounds(page.x, page.y + listTop, contentWidth, (page.height - listTop - ui.bottomInset).coerceAtLeast(0f))
        var y = area.y - scroll
        ui.beginClip(area)
        fun heading(text: String) {
            ui.text(I18n.text(text), area.x, y + 6f, 12f, Theme.TEXT_SECONDARY, Theme.FONT_SEMIBOLD)
            y += 27f
        }
        fun row(text: String, detail: String = "", vararg actions: RowAction) {
            val box = LayoutBounds(area.x, y, area.width, if (detail.isEmpty()) 35f else 42f)
            ui.card(box, Theme.CARD, 8f)
            var right = box.right - 9f
            val maxActionWidth = (box.width - 100f).coerceAtLeast(0f) / actions.size.coerceAtLeast(1)
            for (action in actions.reversed()) {
                val width = buttonWidth(action.label).coerceAtMost(maxActionWidth)
                button(LayoutBounds(right - width, y + (box.height - 27f) / 2f, width, 27f), action.label, area, action.invoke)
                right -= width + 8f
            }
            val textWidth = (right - box.x - 12f).coerceAtLeast(0f)
            ui.text(ui.trim(text, textWidth, 12f), box.x + 12f, y + if (detail.isEmpty()) 11f else 7f, 12f, Theme.TEXT_PRIMARY)
            if (detail.isNotEmpty()) ui.text(ui.trim(detail, textWidth, 10f), box.x + 12f, y + 23f, 10f, Theme.TEXT_SECONDARY)
            y += box.height + 6f
        }
        val roster = view.joinedMembers
        if (joined != null && roster != null) {
            heading("Room members")
            val canManage = roster.viewerId == roster.hostId
            for (member in roster.members.sortedBy { it.id != roster.hostId }) {
                val isSelf = member.id == roster.viewerId
                val role = buildList {
                    if (member.id == roster.hostId) add(I18n.text("Room host"))
                    if (isSelf) add(I18n.text("You"))
                }.joinToString(" · ")
                if (canManage && !isSelf) {
                    row(member.name, role,
                        RowAction("Transfer host") { ListeningClient.action("transfer", member.id) },
                        RowAction("Kick") { ListeningClient.action("kick", member.id) })
                } else {
                    row(member.name, role)
                }
            }
        }
        if (view.invites.isNotEmpty()) {
            heading("Room invitations")
            for (invite in view.invites) {
                row(I18n.format("%s invited you to %s", invite.from, invite.room.name), "",
                    RowAction("Accept") { ListeningClient.action("accept", invite.room.id) },
                    RowAction("Decline") { ListeningClient.action("decline", invite.room.id) })
            }
        }
        heading("Open rooms")
        if (view.rooms.isEmpty()) row(I18n.text("No listening rooms yet"))
        for (room in view.rooms) {
            val detail = "${room.host} · ${room.members}"
            if (room.id == view.joined) row(room.name, I18n.format("Joined · %s", detail))
            else row(room.name, detail, RowAction("Join") { ListeningClient.action("join", room.id) })
        }
        val memberIds = roster?.members.orEmpty().mapTo(HashSet()) { it.id }
        val invitees = view.peers.filter { it.id !in memberIds }
        if (joined != null && invitees.isNotEmpty()) {
            heading("Invite a player")
            for (peer in invitees) row(peer.name, "", RowAction("Invite") { ListeningClient.action("invite", peer.id) })
        }
        ui.endClip()
        maxScroll = (y + scroll - area.bottom).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)
    }

    private fun playbackStatus(view: ListenView): String {
        val local = MusicPlayer.current
        if (view.joinedMembers?.sharing == true && local != null) {
            when (MusicPlayer.state) {
                MusicPlayer.State.PLAYING -> return I18n.format("Sharing your music · %s", local.name)
                MusicPlayer.State.PAUSED -> return I18n.format("Your shared playback is paused · %s", local.name)
                else -> Unit
            }
        }
        val reception = ListeningClient.reception
        if (reception == null) return when {
            view.joined.isEmpty() -> ""
            ListeningClient.roomListeningDisabled -> I18n.text("Room listening is disabled")
            else -> I18n.text("Waiting for someone to share a song")
        }
        val target = reception.target
        val name = target.peer.name
        val song = target.state.song.title
        return when {
            !target.state.playing -> I18n.format("Shared playback paused · %s · %s", name, song)
            reception.blockedByPersonalPlayback -> I18n.text("Personal playback has priority")
            ListeningAudio.locallyPaused -> I18n.text("Listening paused locally")
            ListeningAudio.state == MusicPlayer.State.ERROR || ListeningAudio.state == MusicPlayer.State.PAUSED ->
                I18n.message(ListeningAudio.message)
            ListeningAudio.hasAudioOutput && ListeningAudio.volume > 0f -> I18n.format("Listening to %s · %s", name, song)
            ListeningAudio.hasAudioOutput -> I18n.text("Listening volume is muted")
            else -> I18n.format("Loading from %s · %s", name, song)
        }
    }

    private fun buttonWidth(label: String) = (ui.width(I18n.text(label), 11f) + 20f).coerceAtLeast(74f)

    private fun button(bounds: LayoutBounds, label: String, clip: LayoutBounds? = null, action: () -> Unit) {
        val hit = clip?.let(bounds::intersect) ?: bounds
        if (hit.width <= 0 || hit.height <= 0) return
        ui.card(bounds, if (ui.hover(hit)) Theme.CARD_HOVER else Theme.CARD, 8f)
        val text = ui.trim(I18n.text(label), (bounds.width - 8f).coerceAtLeast(0f), 11f)
        ui.text(text, bounds.x + (bounds.width - ui.width(text, 11f)) / 2f, bounds.y + (bounds.height - 11f) / 2f,
            11f, Theme.TEXT_PRIMARY)
        ui.hits += hit to action
    }
}
