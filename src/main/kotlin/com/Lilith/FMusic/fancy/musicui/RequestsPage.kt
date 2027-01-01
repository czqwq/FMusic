package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.module.impls.music.NeteaseMusicModule
import com.Lilith.FMusic.fancy.music.BilibiliRequests
import com.Lilith.FMusic.fancy.music.BiliLogin
import com.Lilith.FMusic.fancy.music.BiliModeration
import com.Lilith.FMusic.fancy.music.LiveDanmaku
import com.Lilith.FMusic.fancy.module.values.BooleanValue
import com.Lilith.FMusic.fancy.utils.Color
import com.Lilith.FMusic.fancy.music.RequestCommand
import com.Lilith.FMusic.fancy.music.MusicPlayer
import com.Lilith.FMusic.fancy.music.NeteaseTrack
import com.Lilith.FMusic.fancy.music.MusicScreen
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds

internal class RequestsPage(private val screen: MusicScreen, private val module: NeteaseMusicModule) {
    private enum class Tab(val title: String) {
        QUEUE("Request queue"), CHAT("Live chat"), RULES("Command"), PEOPLE("Viewers"), LOGIN("Bilibili account")
    }
    private var tab = Tab.QUEUE
    private data class Confirmation(val viewer: LiveDanmaku, val room: Long, val mute: Boolean)
    private var confirmation: Confirmation? = null

    fun leave() {
        blur()
        confirmation = null
        if (tab == Tab.LOGIN) BiliLogin.cancel()
    }

    internal fun captureTab(name: String) = switch(Tab.valueOf(name))

    private fun switch(next: Tab) {
        if (tab == next) return
        leave()
        scroll = 0f
        tab = next
    }
    private val ui = screen.ui
    private val prefix = TextField(ui, 96).apply { reset(module.requestPrefixes.value) }
    private val suffix = TextField(ui, 24).apply { reset(module.requestSuffix.value) }
    private val roomNumber = TextField(ui, 18, transform = { value -> value.filter { it in '0'..'9' } })
        .apply { reset(module.bilibiliRoom.value) }
    private val messageText = TextField(ui, 320)
    private var edit: TextField? = null
    private var activeField = LayoutBounds()
    private var scroll = 0f
    private var maxScroll = 0f
    var area = LayoutBounds()
    val focused: Boolean get() = edit != null

    fun click(hit: Hit?) {
        if (hit?.first !== activeField) blur()
    }

    fun blur() {
        if (edit === roomNumber) module.bilibiliRoom.value = roomNumber.text
        if (edit === prefix || edit === suffix) {
            module.requestPrefixes.value = prefix.text.trim()
            module.requestSuffix.value = suffix.text.trim()
            module.updateRequestSettings()
        }
        edit?.cancel()
        edit = null
    }

    fun scroll(wheel: Int) {
        scroll = (scroll + if (wheel > 0) -72f else 72f).coerceIn(0f, maxScroll)
    }

    fun keyTyped(char: Char, key: Int): Boolean {
        val field = edit ?: return false
        when {
            key == Keys.ESCAPE -> blur()
            key == Keys.RETURN || key == Keys.NUMPADENTER -> {
                blur()
                if (field === roomNumber) connect()
                if (field === messageText) BilibiliRequests.simulate(messageText.text)
            }
            else -> field.key(char, key)
        }
        return true
    }

    private fun connect() {
        val id = module.bilibiliRoom.value.toLongOrNull()?.takeIf { it > 0L }
        if (id == null) Library.showTemporaryStatus(I18n.text("Enter a valid live room number"), 4000)
        else BilibiliRequests.connect(id)
    }

    fun draw(page: LayoutBounds) {
        ui.text(I18n.text("Bilibili requests"), page.x, page.y, 22f, ui.colors.text, Theme.FONT_DISPLAY)
        val service = BilibiliRequests
        Tab.entries.forEachIndexed { index, item ->
            val w = minOf(95f, (page.width - 210f) / Tab.entries.size)
            val box = LayoutBounds(page.right - (Tab.entries.size - index) * w, page.y, w - 4f, 27f)
            button(box, item.title, selected = tab == item) {
                switch(item)
            }
        }
        val sample = screen.captureSample
        val state = I18n.text("Bilibili ${service.state.name}")
        val status = listOfNotNull(state, service.connectedRoom?.toString(), service.error.takeIf { it.isNotBlank() })
            .joinToString(" · ")
        ui.text(ui.trim(status, page.width - 6f, 11f), page.x, page.y + 29f, 11f, ui.colors.secondary)
        val room = LayoutBounds(page.x, page.y + 49f, (page.width - 180f).coerceAtLeast(80f), 28f)
        field(room, roomNumber, "Live room number")
        button(LayoutBounds(room.right + 6f, room.y, 88f, 28f), "Connect / retry") { connect() }
        button(LayoutBounds(room.right + 99f, room.y, 76f, 28f), "Disconnect") { service.disconnect() }
        if (tab == Tab.LOGIN || tab == Tab.PEOPLE) {
            area = LayoutBounds(page.x, room.bottom + 16f, page.width, page.bottom - room.bottom - 16f - ui.bottomInset)
            if (area.height > 0) drawSection { y -> if (tab == Tab.LOGIN) drawLogin(y) else drawPeople(y) }
            return
        }
        val message = LayoutBounds(page.x, room.bottom + 7f, (page.width - 180f).coerceAtLeast(80f), 28f)
        field(message, messageText, "Type a message or request")
        button(LayoutBounds(message.right + 6f, message.y, 88f, 28f), "Simulate chat") {
            service.simulate(messageText.text)
        }
        button(LayoutBounds(message.right + 99f, message.y, 76f, 28f), "Clear chat") { service.clearChat() }
        if (tab != Tab.QUEUE) {
            area = LayoutBounds(page.x, message.bottom + 14f, page.width, page.bottom - message.bottom - 14f - ui.bottomInset)
            if (area.height <= 0f) return
            drawSection { y -> if (tab == Tab.CHAT) drawChat(y) else drawCommand(y) }
            return
        }
        val auto = module.autoQueueRequests
        val last = sample?.versions ?: service.result
        val resultText = I18n.text(when {
            sample == null -> service.status
            auto.get() -> "Request queued"
            else -> "Choose a song version"
        })
        val feedback = if (last == null) resultText else "${last.keyword} · $resultText"
        val label = I18n.text("Auto-queue first result")
        val toggle = LayoutBounds(page.right - 34f, message.bottom + 6f, 34f, 20f)
        val labelX = toggle.x - 8f - ui.width(label, 11f)
        ui.text(ui.trim(feedback, labelX - page.x - 12f, 11f), page.x, message.bottom + 10f, 11f, ui.colors.secondary)
        ui.text(label, labelX, message.bottom + 10f, 11f, ui.colors.text)
        ui.toggleSwitch(toggle, auto.get(), page, key = auto) {
            auto.toggle()
            module.updateRequestSettings()
        }
        area = LayoutBounds(page.x, message.bottom + 32f, page.width, (page.bottom - message.bottom - 32f - ui.bottomInset).coerceAtLeast(0f))
        if (area.height <= 0f) return
        val playing = screen.shownTrack
        if (playing != null && area.height >= 126f && (sample != null || MusicPlayer.shownActive)) {
            drawCurrent(playing)
            area = LayoutBounds(area.x, area.y + 68f, area.width, area.height - 68f)
        }
        var y = area.y - scroll
        ui.beginClip(area)
        val choices = when {
            sample == null -> service.pending()
            auto.get() -> emptyList()
            else -> listOf(sample.versions)
        }
        for (pending in choices) {
            val who = pending.viewer.ifEmpty { I18n.text("Simulated chat") }
            ui.text(ui.trim("${pending.keyword} · $who", area.width - 40f, 11f), area.x + 5f, y + 8f, 11f, ui.colors.secondary)
            button(LayoutBounds(area.right - 33f, y, 27f, 24f), "×", area) { service.dismiss(pending) }
            y += 28f
            for (track in pending.tracks) {
                val row = LayoutBounds(area.x, y, area.width, 46f)
                drawRow(row, track)
                button(LayoutBounds(row.right - 103f, y + 10f, 45f, 26f), "Queue", area) { service.select(pending, track) }
                button(LayoutBounds(row.right - 54f, y + 10f, 48f, 26f), "Copy", area) { FancyClient.platform.clipboard = service.command.format(track.id.toString()) ?: track.id.toString() }
                y += 51f
            }
        }
        val queue = when {
            sample == null -> service.queue()
            auto.get() -> sample.autoRequests
            else -> sample.requests
        }
        ui.text("${I18n.text("Request queue")} · ${queue.size}", area.x + 4f, y + 5f, 12f, ui.colors.secondary)
        y += 25f
        for ((index, request) in queue.withIndex()) {
            val row = LayoutBounds(area.x, y, area.width, 46f)
            drawRow(row, request.track, index + 1, request.viewer)
            button(LayoutBounds(row.right - 137f, y + 10f, 39f, 26f), "Play", area) { MusicPlayer.playRequest(request) }
            button(LayoutBounds(row.right - 94f, y + 10f, 24f, 26f), "↑", area) { service.move(request, -1) }
            button(LayoutBounds(row.right - 66f, y + 10f, 24f, 26f), "↓", area) { service.move(request, 1) }
            button(LayoutBounds(row.right - 38f, y + 10f, 32f, 26f), "×", area) { service.remove(request) }
            y += 51f
        }
        ui.endClip()
        maxScroll = (y + scroll - area.bottom).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)
    }

    private fun drawSection(draw: (Float) -> Float) {
        ui.beginClip(area)
        val height = draw(area.y - scroll)
        ui.endClip()
        maxScroll = (height - area.height).coerceAtLeast(0f)
        scroll = scroll.coerceIn(0f, maxScroll)
    }

    private fun drawLogin(y: Float): Float {
        val x = area.x
        val qr = BiliLogin.texture()
        val state = BiliLogin.state
        val waiting = state == BiliLogin.State.LOADING || state == BiliLogin.State.WAITING || state == BiliLogin.State.SCANNED
        val size = minOf(204f, area.height.coerceAtLeast(160f))
        val box = LayoutBounds(x, y, size, size)
        ui.card(box, if (qr == null) ui.colors.card else Color.WHITE, 10f)
        if (qr != null) ui.ctx.drawImage(box.expand(-8f, -8f), qr)
        else ui.icon(if (BiliLogin.saved) "✓" else "B", x + size / 2f, y + size / 2f, 45f, RED)
        val left = box.right + 22f
        val width = area.right - left
        val title = when (state) {
            BiliLogin.State.IDLE -> if (BiliLogin.saved) "QR login saved" else "Sign in with Bilibili"
            BiliLogin.State.LOADING -> "Loading QR code…"
            BiliLogin.State.WAITING -> "Scan with the Bilibili app"
            BiliLogin.State.SCANNED -> "Confirm on your phone"
            BiliLogin.State.SUCCESS -> "QR login saved"
            BiliLogin.State.EXPIRED -> "QR code expired"
            BiliLogin.State.ERROR -> "Account operation failed"
        }
        ui.text(I18n.text(title), left, y + 8f, 16f, ui.colors.text, Theme.FONT_SEMIBOLD)
        val hint = I18n.text("Sign in for room moderation. Only the host and moderators can mute viewers.")
        ui.wrap2(hint, width, 12f).forEachIndexed { i, line ->
            ui.text(line, left, y + 39f + 17f * i, 12f, ui.colors.secondary)
        }
        button(LayoutBounds(left, y + 86f, 112f, 28f), if (waiting) "Cancel" else "QR sign-in", area, !waiting) {
            if (waiting) BiliLogin.cancel() else BiliLogin.start()
        }
        if (BiliLogin.saved && !waiting) button(LayoutBounds(left + 122f, y + 86f, 112f, 28f),
            "Remove QR login", area) { BiliLogin.logout() }
        button(LayoutBounds(left, y + 128f, 112f, 28f), "Copy cookie path", area) {
            runCatching { FancyClient.platform.clipboard = BilibiliRequests.cookiePath.toString() }
                .onFailure { Library.showTemporaryStatus(I18n.text("Unable to open credential storage"), 4000L) }
        }
        ui.wrap2(I18n.text("A saved QR login takes priority over an imported cookie."), width, 11f)
            .forEachIndexed { i, line -> ui.text(line, left, y + 166f + i * 15f, 11f, ui.colors.secondary) }
        return maxOf(size, 202f)
    }

    private fun drawPeople(y: Float): Float {
        val service = BilibiliRequests
        val room = service.connectedRoom
        val confirm = confirmation
        if (confirm != null && confirm.room == room) {
            val label = I18n.text(if (confirm.mute) "Mute for 1 hour" else "Remove mute")
            val who = confirm.viewer
            ui.text("$label · #$room", area.x, y + 10f, 15f, ui.colors.text, Theme.FONT_SEMIBOLD)
            ui.text(ui.trim("${who.user} · UID ${who.uid}", area.width, 13f), area.x, y + 39f, 13f, ui.colors.text)
            ui.text(I18n.text("This action affects the Bilibili live room."), area.x, y + 65f, 12f, ui.colors.secondary)
            button(LayoutBounds(area.x, y + 94f, 92f, 28f), "Cancel", area) { confirmation = null }
            button(LayoutBounds(area.x + 106f, y + 94f, 106f, 28f), "Confirm", area, true) {
                if (confirmation === confirm) BiliModeration.submit(confirm.room, who.uid, confirm.mute)
                confirmation = null
            }
            return 132f
        }
        confirmation = null
        DanmakuImages.beginFrame()
        val people = service.people()
        val title = I18n.text("Recent viewers and local filters")
        ui.text("$title · ${people.size}", area.x, y + 4f, 14f, ui.colors.text, Theme.FONT_SEMIBOLD)
        val hint = BiliModeration.status.ifBlank { "Hide and request limits are local. Muting applies to the live room." }
        ui.text(ui.trim(I18n.text(hint), area.width, 11f), area.x, y + 27f, 11f, ui.colors.secondary)
        for ((i, person) in people.withIndex()) {
            val row = LayoutBounds(area.x, y + 51f + i * 44f, area.width, 40f)
            if (row.y >= area.bottom) break
            if (row.bottom <= area.y) continue
            ui.card(row, ui.colors.card, 8f)
            DanmakuImages.avatar(ui, person, row.x + 8f, row.y + 7f, 26f)
            val id = person.uid
            val role = when {
                person.anchor -> I18n.text("Anchor")
                person.admin -> I18n.text("Moderator")
                person.kind == LiveDanmaku.Kind.JOIN -> I18n.text("Joined the room")
                else -> ""
            }
            val name = person.user.ifBlank { I18n.text("Viewer") }
            ui.text(ui.trim(name, row.width - 393f, 13f), row.x + 43f, row.y + 5f, 13f, ui.colors.text)
            ui.text("UID $id  $role", row.x + 43f, row.y + 23f, 10f, ui.colors.secondary)
            fun action(index: Int, key: String, on: Boolean = false, click: () -> Unit) {
                button(LayoutBounds(row.right - 86f * (4 - index), row.y + 7f, 80f, 26f), key, area, on, click)
            }
            val hidden = service.isFiltered(id, true)
            val limited = service.isFiltered(id, false)
            action(0, if (hidden) "Unhide" else "Hide locally", hidden) {
                module.hiddenViewers.value = service.toggleFilter(id, true)
            }
            action(1, if (limited) "Allow requests" else "Block requests", limited) {
                module.restrictedViewers.value = service.toggleFilter(id, false)
            }
            if (!person.anchor && room != null && !BiliModeration.busy && person.user.isNotEmpty()) {
                action(2, "Mute for 1 hour") { confirmation = Confirmation(person, room, true); scroll = 0f }
                action(3, "Remove mute") { confirmation = Confirmation(person, room, false); scroll = 0f }
            }
        }
        return 51f + people.size * 44f
    }

    private fun drawChat(y: Float): Float {
        val width = minOf(326f, area.width - 190f)
        val height = 66f + module.chatRows.value * 24f
        val preview = LayoutBounds(area.x, y, width, height)
        module.danmakuHud.drawPanel(ui, preview, BilibiliRequests.live, module.chatOpacity.value)
        val x = preview.right + 18f
        val w = area.right - x
        fun toggle(key: String, value: BooleanValue, offset: Float) {
            ui.text(I18n.text(key), x, y + offset + 8f, 12f, ui.colors.text)
            button(LayoutBounds(area.right - 55f, y + offset, 55f, 28f), if (value.get()) "On" else "Off",
                area, selected = value.get()) { value.toggle() }
        }
        toggle("Live chat HUD", module.chatHud, 0f)
        toggle("Scrolling chat", module.scrollingChat, 36f)
        toggle("Request queue", module.bilibiliHud, 72f)
        button(LayoutBounds(x, y + 113f, w, 28f), "Display settings", area) { screen.openLiveSettings() }
        ui.wrap2(I18n.text("Adjust position, opacity and speed in Settings / Live"), w, 11f)
            .forEachIndexed { i, line -> ui.text(line, x, y + 154f + 16f * i, 11f, ui.colors.secondary) }
        return maxOf(194f, height)
    }

    private fun drawCommand(y: Float): Float {
        val split = area.width * 0.62f
        val x = area.x + split + 10f
        ui.text(I18n.text("Command prefixes"), area.x, y + 4f, 13f, ui.colors.text)
        ui.text(I18n.text("Command suffix"), x, y + 4f, 13f, ui.colors.text)
        field(LayoutBounds(area.x, y + 26f, split - 4f, 30f), prefix, "Optional · separate with commas", area)
        field(LayoutBounds(x, y + 26f, area.right - x, 30f), suffix, "Optional", area)
        val command = RequestCommand(prefix.text, suffix.text)
        val example = command.format(I18n.text("Song name or ID")) ?: I18n.text("Chat only · requests off")
        ui.text(ui.trim(example, area.width - 110f, 14f), area.x, y + 75f, 14f, ui.colors.text, Theme.FONT_SEMIBOLD)
        button(LayoutBounds(area.right - 94f, y + 68f, 94f, 28f), "Reset", area) {
            prefix.reset(RequestCommand.DEFAULT)
            suffix.reset()
            module.requestPrefixes.value = RequestCommand.DEFAULT
            module.requestSuffix.value = ""
            module.updateRequestSettings()
        }
        val hint = I18n.text("Separate prefixes with commas. Leave either end blank, or both for chat only.")
        ui.wrap2(hint, area.width, 12f).forEachIndexed { i, line ->
            ui.text(line, area.x, y + 110f + 18f * i, 12f, ui.colors.secondary)
        }
        return 154f
    }

    private fun drawCurrent(track: NeteaseTrack) {
        val sample = screen.captureSample
        val viewer = sample?.requester ?: MusicPlayer.shownRequester
        val state = if (sample == null) MusicPlayer.shownState
            else if (screen.playing) MusicPlayer.State.PLAYING else MusicPlayer.State.PAUSED
        val label = I18n.text(when (state) {
            MusicPlayer.State.PAUSED -> "Paused"
            MusicPlayer.State.LOADING -> "Loading"
            else -> "Now playing"
        })
        val box = LayoutBounds(area.x, area.y, area.width, 60f)
        ui.card(box, ui.colors.card, 10f)
        ui.requestCover(track, box.x + 9f, box.y + 8f, 44f)
        val x = box.x + 65f
        val right = box.right - 14f
        val labelWidth = ui.width(label, 11f, Theme.FONT_SEMIBOLD)
        ui.text(label, x, box.y + 10f, 11f, RED, Theme.FONT_SEMIBOLD)
        val who = viewer?.let { ui.trim(requester(it), box.width * 0.3f, 11f) }.orEmpty()
        val whoX = right - ui.width(who, 11f)
        ui.text(who, whoX, box.y + 10f, 11f, ui.colors.secondary)
        val titleX = x + labelWidth + 10f
        val name = ui.trim(track.name, whoX - titleX - 10f, 13f, Theme.FONT_SEMIBOLD)
        ui.text(name, titleX, box.y + 8f, 13f, ui.colors.text, Theme.FONT_SEMIBOLD)
        val duration = if (sample != null) track.durationMs else MusicPlayer.shownDurationMs
        val position = sample?.position ?: MusicPlayer.shownPositionMs
        val time = fmtTime(position) + " / " + if (duration > 0) fmtTime(duration) else "--:--"
        val timeX = right - ui.width(time, 11f)
        ui.text(ui.trim(requestArtist(track), timeX - x - 10f, 11f), x, box.y + 28f, 11f, ui.colors.secondary)
        ui.text(time, timeX, box.y + 28f, 11f, ui.colors.secondary)
        ui.progressBar(LayoutBounds(x, box.y + 47f, right - x, 3f),
            if (duration > 0) position.toFloat() / duration else 0f)
    }

    private fun drawRow(row: LayoutBounds, track: NeteaseTrack, number: Int = 0, viewer: String? = null) {
        if (row.intersect(area).height <= 0f) return
        ui.card(row, ui.colors.card, 8f)
        if (number > 0) ui.text(number.toString().padStart(2, '0'), row.x + 10f, row.y + 17f, 11f, ui.colors.secondary)
        val artwork = row.x + if (number > 0) 33f else 9f
        ui.requestCover(track, artwork, row.y + 6f, 34f)
        val x = artwork + 45f
        val duration = if (track.durationMs > 0) fmtTime(track.durationMs) else "--:--"
        val timeX = row.right - (if (viewer != null) 155f else 120f) - ui.width(duration, 11f)
        val who = viewer?.let { ui.trim(requester(it), row.width * 0.24f, 11f) }.orEmpty()
        val whoX = timeX - 24f - ui.width(who, 11f)
        val width = whoX - x - 10f
        ui.text(ui.trim(track.name, width, 12.5f, Theme.FONT_MEDIUM), x, row.y + 7f, 12.5f, ui.colors.text, Theme.FONT_MEDIUM)
        ui.text(ui.trim(requestArtist(track), width, 11f), x, row.y + 26f, 11f, ui.colors.secondary)
        ui.text(who, whoX, row.y + 17f, 11f, ui.colors.secondary)
        ui.text(duration, timeX, row.y + 17f, 11f, ui.colors.secondary)
    }

    private fun field(box: LayoutBounds, field: TextField, hint: String, clip: LayoutBounds? = null) {
        val hit = clip?.let(box::intersect) ?: box
        val editing = edit === field
        if (editing) activeField = hit
        ui.card(box, if (editing) ui.colors.hover else ui.colors.card, 8f)
        field.draw(box.expand(-8f, 0f), if (editing) "" else I18n.text(hint), editing)
        ui.hits += hit to {
            if (edit !== field) {
                screen.blurTextFields()
                edit = field
                activeField = hit
            }
            field.press()
        }
    }

    private fun button(box: LayoutBounds, key: String, clip: LayoutBounds? = null, selected: Boolean = false, action: () -> Unit) {
        val hit = clip?.let(box::intersect) ?: box
        if (hit.width <= 0f || hit.height <= 0f) return
        ui.card(box, if (selected) RED else if (ui.hover(hit)) ui.colors.hover else ui.colors.card, 7f)
        val text = ui.trim(I18n.text(key), box.width - 6f, 10f)
        ui.text(text, box.x + (box.width - ui.width(text, 10f)) / 2f, box.y + 8f, 10f, if (selected) Color.WHITE else ui.colors.text)
        ui.hits += hit to action
    }
}
