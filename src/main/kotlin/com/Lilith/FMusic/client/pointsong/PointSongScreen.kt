package com.Lilith.FMusic.client.pointsong

import com.Lilith.FMusic.client.core.FMusicCore
import com.Lilith.FMusic.fancy.mc1710.LegacyGfx
import com.Lilith.FMusic.fancy.mc1710.LegacyGl
import com.Lilith.FMusic.fancy.mc1710.LegacyTextInput
import com.Lilith.FMusic.fancy.mc1710.NativeCursor
import com.Lilith.FMusic.fancy.music.CatalogSearch
import com.Lilith.FMusic.fancy.music.CatalogSearchResult
import com.Lilith.FMusic.fancy.music.CoverCache
import com.Lilith.FMusic.fancy.music.MusicSource
import com.Lilith.FMusic.fancy.musicui.RED
import com.Lilith.FMusic.fancy.musicui.TextField
import com.Lilith.FMusic.fancy.musicui.Ui
import com.Lilith.FMusic.fancy.musicui.fmtTime
import com.Lilith.FMusic.fancy.musicui.trackRow
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.Theme
import com.Lilith.FMusic.fancy.utils.Color
import com.Lilith.FMusic.network.PointSongChannel
import com.Lilith.FMusic.network.PointSongQuality
import java.util.concurrent.Executors
import net.minecraft.client.gui.GuiScreen
import org.lwjgl.input.Keyboard
import org.lwjgl.input.Mouse

/** Server requests and this listener's playback controls. */
class PointSongScreen(private val parent: GuiScreen? = null) : GuiScreen() {
  private enum class Page(val title: String, val icon: String) {
    QUEUE("Request queue", "≡"),
    LYRICS("Lyrics", "♫"),
    SEARCH("Search", "⌕"),
    SETTINGS("Settings", "⚙"),
  }

  private enum class Menu {
    SOURCE,
    QUALITY,
  }

  private data class Search(val query: String, val result: CatalogSearchResult? = null)

  private val ui = Ui { canvas }
  private var page = Page.QUEUE
  private val searchInput = TextField(ui, 80)
  private val query
    get() = searchInput.text

  private var editing = false
    set(value) {
      if (field && !value) searchInput.cancel()
      field = value
    }

  @Volatile private var search: Search? = null
  private var searchBox = LayoutBounds()
  private var scrollArea = LayoutBounds()
  private var scroll = 0f
  private var scrollMax = 0f
  private var followLyrics = true
  private var lastLyricRevision = -1L
  private var searchBack = Page.QUEUE
  private var menu: Menu? = null
  private var menuHitStart = 0
  private var sourceAnchor = LayoutBounds()
  private var qualityAnchor = LayoutBounds()
  private var slider = LayoutBounds()
  private var volumeDrag = false
  private var statePollAt = 0L
  private var captureControls: MutableList<Pair<String, LayoutBounds>>? = null

  internal fun captureSearch(term: String, result: CatalogSearchResult) {
    captureControls = mutableListOf()
    searchInput.reset(term)
    search = Search(term, result)
    navigate(Page.SEARCH)
  }

  internal fun captureSearchSelection() {
    val x = ((searchBox.x + 32f) * width / ui.lw).toInt()
    val y = ((searchBox.y + 16f) * height / ui.lh).toInt()
    mouseClicked(x, y, 0)
    mouseMovedOrUp(x, y, 0)
    check(editing)
    searchInput.insert("Fancy 点歌")
    repeat(2) { searchInput.key(Char.MIN_VALUE, Keys.LEFT, ctrl = false, shift = true) }
    check(searchInput.selection == "点歌")
  }

  internal fun captureReturn() {
    keyTyped(Char.MIN_VALUE, Keys.ESCAPE)
    check(!editing)
    keyTyped(Char.MIN_VALUE, Keys.ESCAPE)
  }

  internal fun captureClick(label: String, occurrence: Int = 0) {
    val box = captureControls.orEmpty().filter { it.first == tr(label) }[occurrence].second
    mouseClicked(
        ((box.x + box.width / 2) * width / ui.lw).toInt(),
        ((box.y + box.height / 2) * height / ui.lh).toInt(),
        0,
    )
    finishVolume()
  }

  override fun doesGuiPauseGame() = false

  override fun initGui() {
    LegacyGl.init()
    Keyboard.enableRepeatEvents(true)
    ui.cancelTextDrag()
    NativeCursor.close(this)
    LegacyTextInput.reset()
    LegacyTextInput.subscribe { text ->
      if (mc.currentScreen === this && editing && LegacyTextInput.textEventsActive) {
        if (!isCtrlKeyDown()) searchInput.insert(text, typing = true)
      }
    }
    statePollAt = 0L
    updateScreen()
  }

  override fun onGuiClosed() {
    finishVolume()
    Keyboard.enableRepeatEvents(false)
    ui.cancelTextDrag()
    NativeCursor.close(this)
    LegacyTextInput.reset()
    LegacyTextInput.unsubscribe()
  }

  override fun updateScreen() {
    val now = System.nanoTime()
    if (PointSongState.panel && now >= statePollAt) {
      PointSongState.refresh()
      statePollAt = now + 1_000_000_000L
    }
  }

  override fun drawScreen(mouseX: Int, mouseY: Int, partialTicks: Float) {
    LegacyTextInput.setFocused(editing)
    val scale = minOf(mc.displayWidth / 1180f, mc.displayHeight / 740f).coerceAtLeast(0.2f)
    ui.scale = scale
    ui.lw = mc.displayWidth / scale
    ui.lh = mc.displayHeight / scale
    ui.mx = (mouseX * ui.lw / width).toInt()
    ui.my = (mouseY * ui.lh / height).toInt()
    val frame = LayoutBounds(24f, 20f, ui.lw - 48f, ui.lh - 40f)
    val rail =
        LayoutBounds(
            frame.x + 16f,
            frame.y + 18f,
            minOf(204f, frame.width * 0.21f),
            frame.height - 36f,
        )
    val footer = LayoutBounds(frame.x + 14f, frame.bottom - 79f, frame.width - 28f, 65f)
    val body =
        LayoutBounds(
            rail.right + 23f,
            frame.y + 22f,
            frame.right - rail.right - 46f,
            footer.y - frame.y - 32f,
        )
    val prefs = PointSongSettings.values
    val state = PointSongState.snapshot
    ui.hits.clear()
    ui.beginTextFrame()
    captureControls?.clear()
    ui.mt.clear()
    ui.beginTips()
    CoverCache.upload()
    val glass = prefs.liquidGlass
    if (!glass || mc.theWorld == null) {
      canvas.begin(false, ui.mx, ui.my)
      try {
        canvas.pushScale(scale, scale, 1f)
        ui.card(
            LayoutBounds(0f, 0f, ui.lw, ui.lh),
            if (glass) MENU_BACKGROUND else Theme.SOLID_BACKGROUND,
            0f,
        )
        canvas.popTransform()
      } finally {
        canvas.end()
      }
    }
    canvas.begin(glass, ui.mx, ui.my)
    try {
      canvas.pushScale(scale, scale, 1f)
      if (glass) ui.card(LayoutBounds(0f, 0f, ui.lw, ui.lh), BACKDROP_TINT, 0f)
      canvas.drawGlass(frame, Theme.GLASS_WINDOW)
      drawRail(rail)
      ui.card(
          LayoutBounds(rail.right + 11f, frame.y + 24f, 1f, footer.y - frame.y - 32f),
          Theme.HAIRLINE,
          0f,
      )
      when (page) {
        Page.QUEUE -> drawQueue(body, state)
        Page.LYRICS -> drawLyrics(body, state)
        Page.SEARCH -> drawSearch(body)
        Page.SETTINGS -> drawSettings(body, prefs)
      }
      canvas.popTransform()
      ui.mt.flush(scale)
      canvas.recaptureBackdrop()
      canvas.pushScale(scale, scale, 1f)
      drawFooter(footer, prefs, state)
      canvas.popTransform()
      ui.mt.flush(scale)
      canvas.pushScale(scale, scale, 1f)
      menuHitStart = ui.hits.size
      when (menu) {
        Menu.SOURCE -> drawSourceMenu()
        Menu.QUALITY -> drawQualityMenu()
        null -> Unit
      }
      ui.drawTips()
      canvas.popTransform()
      ui.mt.flush(scale)
    } finally {
      canvas.end()
    }
    NativeCursor.show(this, if (menu == null && !volumeDrag) ui.textCursor else null)
  }

  private fun drawRail(rail: LayoutBounds) {
    val back = LayoutBounds(rail.x, rail.y + 1f, 30f, 30f)
    button(back, "‹") { mc.displayGuiScreen(parent) }
    ui.text("FMusic", rail.x + 42f, rail.y + 3f, 25f, Theme.TEXT_PRIMARY, Theme.FONT_DISPLAY)

    searchBox = LayoutBounds(rail.x, rail.y + 52f, rail.width, 34f)
    ui.card(searchBox, if (editing) Theme.CARD_HOVER else Theme.CARD, 9f)
    ui.icon("⌕", searchBox.x + 16f, searchBox.y + 17f, 14f, Theme.TEXT_SECONDARY)
    searchInput.draw(
        LayoutBounds(searchBox.x + 30f, searchBox.y, searchBox.width - 60f, searchBox.height),
        if (editing) "" else tr("Search songs..."),
        editing,
        Theme.TEXT_PRIMARY,
        Theme.TEXT_TERTIARY,
    )
    ui.hits +=
        searchBox to
            {
              editing = true
              searchInput.press()
            }
    if (query.isNotBlank()) {
      val enter = LayoutBounds(searchBox.right - 26f, searchBox.y + 4f, 22f, 26f)
      button(enter, "↵") { startSearch() }
      ui.tip(enter, tr("Search"))
    }

    val selectedSource = tr(PointSongSettings.values.searchSource.label)
    sourceAnchor = LayoutBounds(rail.x, rail.y + 94f, rail.width, 28f)
    button(sourceAnchor, "$selectedSource  ⇄") { menu = Menu.SOURCE }
    captureControls?.add(tr("Switch search API") to sourceAnchor)
    ui.tip(sourceAnchor, tr("Switch search API"))

    for ((index, target) in Page.values().withIndex()) {
      val item = LayoutBounds(rail.x, rail.y + 143f + index * 42f, rail.width, 38f)
      if (target == page) canvas.drawGlass(item, Theme.GLASS_SELECTION)
      else if (ui.hover(item)) ui.card(item, Theme.CARD_HOVER, 9f)
      ui.icon(
          target.icon,
          item.x + 17f,
          item.y + 19f,
          15f,
          if (page == target) RED else Theme.TEXT_SECONDARY,
      )
      ui.text(
          tr(target.title),
          item.x + 34f,
          item.y + 11f,
          13f,
          Theme.TEXT_PRIMARY,
          Theme.FONT_MEDIUM,
      )
      ui.hits += item to { navigate(target) }
      captureControls?.add(tr(target.title) to item)
    }
    val pointStatus =
        when {
          PointSongState.status.isNotEmpty() -> PointSongState.status
          mc.theWorld == null || (mc.isSingleplayer && !PointSongState.requests) ->
              tr("Join a server to request songs")
          !PointSongState.panel -> tr("Update FMusic on the server for queue and votes")
          else -> ""
        }
    for ((index, line) in ui.wrap2(pointStatus, rail.width - 8f, 11f).withIndex()) {
      ui.text(line, rail.x + 4f, rail.y + 326f + index * 15f, 11f, Theme.TEXT_SECONDARY)
    }
  }

  private fun drawQueue(body: LayoutBounds, state: PointSongState.Snapshot) {
    heading(body, tr("Request queue"), PointSongText.format("%d songs", state.queue.size))
    val current = state.current
    if (current != null) {
      val playing = LayoutBounds(body.x, body.y + 61f, body.width, 66f)
      ui.card(playing, Theme.CARD, 11f)
      ui.text(tr("Now playing"), playing.x + 14f, playing.y + 10f, 11f, RED)
      itemText(playing, current, 124f, yOffset = 25f)
      button(LayoutBounds(playing.right - 111f, playing.y + 16f, 98f, 33f), tr("Skip vote")) {
        PointSongState.action(PointSongChannel.ACTION_SWITCH)
      }
    }
    var y = body.y + if (current == null) 62f else 139f
    state.vote?.let { vote ->
      val bounds = LayoutBounds(body.x, y, body.width, 49f)
      val subject = if (vote.type.toInt() == 1) tr("Skip vote") else tr("Push vote")
      val title =
          if (vote.type.toInt() == 2)
              state.queue.firstOrNull { it.api == vote.api && it.id == vote.id }?.name.orEmpty()
          else current?.name.orEmpty()
      ui.card(bounds, Theme.CARD, 9f)
      ui.text(
          ui.trim(
              "$subject  ${vote.agree}/${vote.need}   ${vote.remain}s",
              bounds.width - 122f,
              12f,
          ),
          bounds.x + 14f,
          y + 7f,
          12f,
          Theme.TEXT_PRIMARY,
          Theme.FONT_SEMIBOLD,
      )
      val details =
          if (title.isEmpty()) PointSongText.format("started by %s", vote.sender)
          else "$title  ·  ${PointSongText.format("started by %s", vote.sender)}"
      ui.text(
          ui.trim(details, bounds.width - 122f, 11f),
          bounds.x + 14f,
          y + 25f,
          11f,
          Theme.TEXT_SECONDARY,
      )
      button(LayoutBounds(bounds.right - 100f, y + 9f, 86f, 30f), tr("Agree")) {
        PointSongState.action(PointSongChannel.ACTION_AGREE)
      }
      y += 59f
    }

    val list = LayoutBounds(body.x, y, body.width, body.bottom - y)
    if (state.queue.isEmpty()) {
      empty(
          list,
          tr(
              if (PointSongState.panel) "The request queue is empty"
              else "Waiting for the server queue"
          ),
      )
      return
    }
    rows(list, state.queue.size, ROW) { i, row ->
      val item = state.queue[i]
      if (ui.hover(row.intersect(list))) ui.card(row, Theme.CARD_HOVER, 8f)
      ui.text((i + 1).toString(), row.x + 12f, row.y + 16f, 11f, Theme.TEXT_TERTIARY)
      itemText(row, item, 126f, 7f, 43f)
      if (i > 0) {
        button(LayoutBounds(row.right - 111f, row.y + 7f, 98f, 29f), tr("Push vote"), clip = list) {
          PointSongState.action(PointSongChannel.ACTION_PUSH, item)
        }
      }
    }
  }

  private fun itemText(
      row: LayoutBounds,
      item: PointSongChannel.Item,
      right: Float,
      yOffset: Float,
      left: Float = 14f,
  ) {
    val x = row.x + left
    val available = row.width - left - right
    ui.text(
        ui.trim(item.name.orEmpty(), available, 13f),
        x,
        row.y + yOffset,
        13f,
        Theme.TEXT_PRIMARY,
        Theme.FONT_MEDIUM,
    )
    val details =
        listOfNotNull(
                item.author?.takeIf { it.isNotBlank() },
                item.requester?.takeIf { it.isNotBlank() },
            )
            .joinToString("  ·  ")
    ui.text(ui.trim(details, available, 11f), x, row.y + yOffset + 18f, 11f, Theme.TEXT_SECONDARY)
  }

  private fun drawLyrics(body: LayoutBounds, state: PointSongState.Snapshot) {
    heading(body, tr("Lyrics"), state.current?.name.orEmpty(), 126f)
    button(
        LayoutBounds(body.right - 119f, body.y + 11f, 119f, 30f),
        tr("Follow playback"),
        selected = followLyrics,
    ) {
      followLyrics = !followLyrics
    }
    val list = LayoutBounds(body.x, body.y + 62f, body.width, body.height - 62f)
    val lyrics = state.lyrics
    if (lyrics.isEmpty()) {
      empty(list, tr("No lyrics for this song"))
      return
    }
    if (lastLyricRevision != state.lyricRevision) {
      lastLyricRevision = state.lyricRevision
      followLyrics = true
      scroll = 0f
    }
    val position = state.position
    val found = lyrics.binarySearchBy(position) { it.start }
    val active = if (found >= 0) found else -found - 2
    if (followLyrics) scroll = if (active < 0) 0f else active * LYRIC_ROW - list.height * 0.35f
    rows(list, lyrics.size, LYRIC_ROW) { i, row ->
      val lyric = lyrics[i]
      val selected = i == active
      if (selected) ui.card(row, Theme.CARD_HOVER, 8f)
      ui.text(
          fmtTime(lyric.start),
          row.x + 13f,
          row.y + 12f,
          11f,
          if (selected) RED else Theme.TEXT_TERTIARY,
      )
      val lineX = row.x + 65f
      val max = row.right - 12f - lineX
      ui.text(
          ui.trim(lyric.lyric.orEmpty(), max, 15f),
          lineX,
          row.y + 7f,
          15f,
          if (selected) Theme.TEXT_PRIMARY else Theme.TEXT_SECONDARY,
          Theme.FONT_SEMIBOLD,
      )
      if (!lyric.translation.isNullOrBlank()) {
        ui.text(ui.trim(lyric.translation, max, 11f), lineX, row.y + 26f, 11f, Theme.TEXT_TERTIARY)
      }
    }
  }

  private fun drawSearch(body: LayoutBounds) {
    val search = search
    val result = search?.result
    val detail =
        when {
          search == null -> tr("Enter a song or artist")
          result == null -> tr("Searching...")
          result.error.isNotEmpty() -> tr("Source unavailable. Please retry.")
          result.tracks.isEmpty() -> tr("No results")
          else -> PointSongText.format("%d songs", result.tracks.size)
        }
    heading(
        body,
        if (search == null) tr("Search") else PointSongText.format("Search  \"%s\"", search.query),
        detail,
    )
    val list = LayoutBounds(body.x, body.y + 72f, body.width, body.height - 72f)
    if (result == null || result.tracks.isEmpty()) {
      setScroll(list, 0f)
      return
    }
    rows(list, result.tracks.size, ROW) { i, row ->
      val track = result.tracks[i]
      if (ui.hover(row.intersect(list))) ui.card(row, Theme.CARD_HOVER, 8f)
      val trackArea = LayoutBounds(row.x, row.y, row.width - 119f, row.height)
      ui.text((i + 1).toString(), row.x + 12f, row.y + 15f, 11f, Theme.TEXT_TERTIARY)
      ui.trackRow(trackArea, track) { x, y, width ->
        ui.text(
            ui.trim(track.artists.joinToString(" / "), width, 11f),
            x,
            y,
            11f,
            Theme.TEXT_SECONDARY,
        )
      }
      button(
          LayoutBounds(row.right - 111f, row.y + 7f, 98f, 29f),
          tr("Request"),
          enabled = PointSongState.requests,
          clip = list,
      ) {
        PointSongState.request(track)
      }
    }
  }

  private fun drawSettings(body: LayoutBounds, prefs: PointSongSettingsData) {
    heading(body, tr("Settings"), tr("FMusic point song"))
    val list = LayoutBounds(body.x, body.y + 62f, body.width, body.height - 62f)
    val modes = PointSongAudio.modes()
    val devices = PointSongAudio.devices(prefs.outputMode)
    val settingsHeight =
        363f + devices.entries.size * 34f + if (devices.status.isBlank()) 0f else 27f
    setScroll(list, settingsHeight)
    ui.beginClip(list)
    var y = list.y - scroll
    section(list, y, "Audio quality")
    choices(
        list,
        y + 22f,
        PointSongQuality.values().toList(),
        prefs.quality,
        { tr(it.label) },
        ::setQuality,
    )
    y += 62f
    section(list, y, "Audio output")
    choices(list, y + 22f, modes, prefs.outputMode, { tr(PointSongAudio.label(it)) }) { mode ->
      PointSongSettings.update { it.copy(outputMode = mode, outputDevice = "") }
      scroll = 0f
    }
    y += 67f
    section(list, y, "Full GT5 machine volume during song requests")
    choices(
        list,
        y + 22f,
        listOf(false, true),
        prefs.fullMachineVolume,
        { tr(if (it) "On" else "Off") },
    ) { fullVolume ->
      PointSongSettings.update { it.copy(fullMachineVolume = fullVolume) }
    }
    y += 67f
    section(list, y, "Liquid glass background")
    choices(
        list,
        y + 22f,
        listOf(true, false),
        prefs.liquidGlass,
        { tr(if (it) "Liquid glass" else "Grey") },
    ) { glass ->
      PointSongSettings.update { it.copy(liquidGlass = glass) }
    }
    y += 67f
    section(list, y, "Output device")
    y += 22f
    val available = PointSongAudio.activeOutput
    if (available.isNotEmpty()) {
      ui.text(
          ui.trim(PointSongText.format("Playing through %s", available), list.width - 12f, 11f),
          list.x + 4f,
          y,
          11f,
          Theme.TEXT_SECONDARY,
      )
      y += 19f
    }
    if (devices.status.isNotBlank()) {
      ui.text(
          ui.trim(tr(devices.status), list.width - 12f, 11f),
          list.x + 4f,
          y,
          11f,
          Theme.TEXT_SECONDARY,
      )
      y += 22f
    }
    for (device in devices.entries) {
      val row = LayoutBounds(list.x, y, list.width - 5f, 30f)
      button(row, tr(device.label), selected = device.key == prefs.outputDevice, clip = list) {
        PointSongSettings.update { it.copy(outputDevice = device.key) }
      }
      y += 34f
    }
    ui.endClip()
  }

  private fun section(list: LayoutBounds, y: Float, title: String) {
    if (y + 18f >= list.y && y < list.bottom) {
      ui.text(tr(title), list.x + 4f, y, 13f, Theme.TEXT_PRIMARY, Theme.FONT_SEMIBOLD)
    }
  }

  private fun <T> choices(
      list: LayoutBounds,
      y: Float,
      options: List<T>,
      selected: T,
      label: (T) -> String,
      choose: (T) -> Unit,
  ) {
    val step = minOf(126f, list.width / options.size)
    for ((i, option) in options.withIndex()) {
      button(
          LayoutBounds(list.x + i * step, y, step - 5f, 30f),
          label(option),
          selected = option == selected,
          clip = list,
      ) {
        choose(option)
      }
    }
  }

  private fun drawFooter(
      bar: LayoutBounds,
      prefs: PointSongSettingsData,
      state: PointSongState.Snapshot,
  ) {
    canvas.drawGlass(bar, FOOTER_GLASS)
    val track = state.current
    val titleArea = minOf(300f, bar.width * 0.3f)
    ui.text(
        ui.trim(track?.name ?: tr("Nothing is playing"), titleArea - 26f, 14f),
        bar.x + 17f,
        bar.y + 14f,
        14f,
        Theme.TEXT_PRIMARY,
        Theme.FONT_SEMIBOLD,
    )
    ui.text(
        ui.trim(track?.author.orEmpty(), titleArea - 26f, 11f),
        bar.x + 17f,
        bar.y + 35f,
        11f,
        Theme.TEXT_SECONDARY,
    )
    val left = bar.x + titleArea
    slider = LayoutBounds(bar.right - 156f, bar.y + 18f, 100f, 30f)
    val gear = LayoutBounds(slider.x - 50f, bar.y + 17f, 38f, 32f)
    button(gear, "", selected = page == Page.SETTINGS) { navigate(Page.SETTINGS) }
    for (i in 0..2) {
      val y = gear.y + 9f + 7f * i
      ui.crispLine(gear.x + 10f, y, gear.right - 10f, y, 1.2f, Theme.TEXT_PRIMARY)
      ui.card(
          LayoutBounds(gear.x + (if (i == 1) 23f else 13f) - 2f, y - 2f, 4f, 4f),
          Theme.TEXT_PRIMARY,
          2f,
      )
    }
    ui.tip(gear, tr("Settings"), above = true)
    val reported = FMusicCore.pointSongQuality()
    val qualityLabel = tr(reported?.label ?: prefs.quality.label)
    qualityAnchor = LayoutBounds(gear.x - 142f, bar.y + 17f, 131f, 32f)
    button(
        qualityAnchor,
        qualityLabel,
        selected = menu == Menu.QUALITY || reported != null && reported != PointSongQuality.SERVER,
    ) {
      menu = Menu.QUALITY
    }
    val qualityTip =
        when {
          track == null || prefs.quality == PointSongQuality.SERVER -> tr("Audio quality")
          reported == PointSongQuality.SERVER ->
              tr("This song is using the server's original audio")
          reported != null -> tr("Audio quality")
          else -> tr("Selecting audio quality...")
        }
    ui.tip(qualityAnchor, qualityTip, above = true)
    val trackWidth = maxOf(0f, qualityAnchor.x - 18f - left)
    val progress =
        if (state.durationMs > 0) (state.position.toDouble() / state.durationMs).toFloat() else 0f
    if (trackWidth >= 110f) {
      meter(LayoutBounds(left, bar.y + 25f, trackWidth, 3f), progress)
      ui.text(fmtTime(state.position), left, bar.y + 34f, 10f, Theme.TEXT_SECONDARY)
      val end = fmtTime(state.durationMs)
      ui.text(end, left + trackWidth - ui.width(end, 10f), bar.y + 34f, 10f, Theme.TEXT_SECONDARY)
    }
    val amount = prefs.volume / 100f
    meter(LayoutBounds(slider.x, slider.y + 13f, slider.width, 4f), amount)
    ui.card(
        LayoutBounds(slider.x + slider.width * amount - 5f, slider.y + 10f, 10f, 10f),
        Theme.TEXT_PRIMARY,
        5f,
    )
    ui.text("${prefs.volume}%", slider.right + 9f, slider.y + 7f, 11f, Theme.TEXT_PRIMARY)
    ui.tip(slider, PointSongText.format("Volume %d%%", prefs.volume), above = true)
    val iconX = slider.x - 1f
    val iconY = slider.y + 15f
    for (i in 0..2) {
      val x = iconX + i * 3f - 12f
      val h = 2f + i * 2f
      ui.crispLine(x, iconY - h, x, iconY + h, 1.1f, Theme.TEXT_SECONDARY)
    }
    ui.hits +=
        slider to
            {
              volumeDrag = true
              setVolume(ui.mx.toFloat())
            }
    captureControls?.add(tr("Volume") to slider)
  }

  private fun drawSourceMenu() {
    val x = sourceAnchor.x
    val y = sourceAnchor.bottom + 5f
    val sources = PointSongSettings.sources
    val bounds = LayoutBounds(x, y, sourceAnchor.width, 12f + sources.size * 34f)
    ui.card(bounds, MENU_BACKGROUND, 10f)
    for ((i, value) in sources.withIndex()) {
      val option = LayoutBounds(x + 6f, y + 6f + i * 34f, bounds.width - 12f, 31f)
      button(option, tr(value.label), selected = PointSongSettings.values.searchSource == value) {
        selectSource(value)
      }
    }
  }

  private fun drawQualityMenu() {
    val x = qualityAnchor.x - 24f
    val y = qualityAnchor.y - 154f
    val bounds = LayoutBounds(x, y, 155f, 147f)
    ui.card(bounds, MENU_BACKGROUND, 10f)
    for ((i, value) in PointSongQuality.values().withIndex()) {
      val option = LayoutBounds(x + 6f, y + 6f + i * 34f, bounds.width - 12f, 31f)
      button(option, tr(value.label), selected = PointSongSettings.values.quality == value) {
        setQuality(value)
      }
    }
  }

  private fun heading(body: LayoutBounds, title: String, detail: String, inset: Float = 0f) {
    ui.text(
        ui.trim(title, body.width - inset, 28f, Theme.FONT_DISPLAY),
        body.x,
        body.y,
        28f,
        Theme.TEXT_PRIMARY,
        Theme.FONT_DISPLAY,
    )
    ui.text(
        ui.trim(detail, body.width - inset, 12f),
        body.x,
        body.y + 35f,
        12f,
        Theme.TEXT_SECONDARY,
    )
  }

  private fun empty(bounds: LayoutBounds, label: String) {
    setScroll(bounds, 0f)
    ui.text(label, bounds.x + 3f, bounds.y + 13f, 13f, Theme.TEXT_TERTIARY)
  }

  private fun meter(bounds: LayoutBounds, value: Float) {
    ui.card(bounds, Theme.HAIRLINE, 2f)
    if (value > 0f)
        ui.card(LayoutBounds(bounds.x, bounds.y, bounds.width * value, bounds.height), RED, 2f)
  }

  private fun button(
      bounds: LayoutBounds,
      label: String,
      selected: Boolean = false,
      enabled: Boolean = true,
      clip: LayoutBounds? = null,
      action: () -> Unit,
  ) {
    val hit = clip?.let(bounds::intersect) ?: bounds
    if (hit.width <= 0f || hit.height <= 0f) return
    val active = enabled && ui.hover(hit)
    ui.card(bounds, if (selected) TINT else if (active) Theme.CARD_HOVER else Theme.CARD, 8f)
    val shown = ui.trim(label, bounds.width - 8f, 11f, Theme.FONT_MEDIUM)
    val color = if (!enabled) Theme.TEXT_TERTIARY else if (selected) RED else Theme.TEXT_PRIMARY
    ui.text(
        shown,
        bounds.x + (bounds.width - ui.width(shown, 11f, Theme.FONT_MEDIUM)) / 2f,
        bounds.y + bounds.height / 2f - 6f,
        11f,
        color,
        Theme.FONT_MEDIUM,
    )
    if (enabled) ui.hits += hit to action
    if (enabled) captureControls?.add(label to hit)
    if (shown != label) ui.tip(hit, label)
  }

  private fun setScroll(area: LayoutBounds, total: Float) {
    scrollArea = area
    scrollMax = (total - area.height).coerceAtLeast(0f)
    scroll = scroll.coerceIn(0f, scrollMax)
  }

  private fun rows(
      area: LayoutBounds,
      size: Int,
      stride: Float,
      draw: (Int, LayoutBounds) -> Unit,
  ) {
    setScroll(area, size * stride)
    ui.beginClip(area)
    val first = (scroll / stride).toInt()
    val end = minOf(size, first + (area.height / stride).toInt() + 2)
    for (i in first until end) {
      draw(i, LayoutBounds(area.x, area.y + i * stride - scroll, area.width - 10f, stride - 3f))
    }
    ui.endClip()
    if (scrollMax > 0f && area.height > 0f) {
      val thumb =
          (area.height * area.height / (size * stride)).coerceIn(
              minOf(20f, area.height),
              area.height,
          )
      ui.card(
          LayoutBounds(
              area.right - 3f,
              area.y + (area.height - thumb) * scroll / scrollMax,
              3f,
              thumb,
          ),
          Theme.HAIRLINE,
          2f,
      )
    }
  }

  private fun navigate(target: Page) {
    if (target != page) scroll = 0f
    if (target == Page.SEARCH && page != Page.SEARCH) searchBack = page
    page = target
    editing = target == Page.SEARCH && search == null
    menu = null
  }

  private fun selectSource(source: MusicSource) {
    menu = null
    if (source == PointSongSettings.values.searchSource) return
    PointSongSettings.update { it.copy(searchSource = source) }
    if (page == Page.SEARCH && query.isNotBlank()) startSearch(source) else search = null
  }

  private fun startSearch(source: MusicSource = PointSongSettings.values.searchSource) {
    val term = query.trim()
    if (term.isBlank()) return
    navigate(Page.SEARCH)
    editing = false
    scroll = 0f
    val pending = Search(term)
    search = pending
    worker.execute {
      if (search === pending) {
        val result = CatalogSearch.find(source, term, authenticated = false)
        // Joins publication to the same thread that changes the query.
        mc.func_152344_a(Runnable { if (search === pending) search = Search(term, result) })
      }
    }
  }

  private fun setQuality(value: PointSongQuality) {
    menu = null
    if (PointSongSettings.values.quality != value) {
      PointSongSettings.update { it.copy(quality = value) }
      FMusicCore.syncPointSongQuality()
    }
  }

  private fun setVolume(x: Float) {
    val value = Math.round(100f * (x - slider.x) / slider.width).coerceIn(0, 100)
    PointSongSettings.update(save = false) { it.copy(volume = value) }
  }

  private fun finishVolume() {
    if (volumeDrag) PointSongSettings.save()
    volumeDrag = false
  }

  override fun mouseClicked(mouseX: Int, mouseY: Int, mouseButton: Int) {
    if (mouseButton != 0) return
    ui.mx = (mouseX * ui.lw / width).toInt()
    ui.my = (mouseY * ui.lh / height).toInt()
    val boundary = menuHitStart.coerceAtMost(ui.hits.size)
    val targets =
        if (menu == null) ui.hits.subList(0, boundary) else ui.hits.subList(boundary, ui.hits.size)
    val hit = targets.lastOrNull { it.first.contains(ui.mx, ui.my) }
    if (hit?.first !== searchBox) editing = false
    if (hit == null) menu = null
    hit?.second?.invoke()
  }

  override fun mouseClickMove(
      mouseX: Int,
      mouseY: Int,
      clickedMouseButton: Int,
      timeSinceLastClick: Long,
  ) {
    if (volumeDrag && clickedMouseButton == 0) setVolume(mouseX * ui.lw / width)
  }

  override fun mouseMovedOrUp(mouseX: Int, mouseY: Int, state: Int) {
    super.mouseMovedOrUp(mouseX, mouseY, state)
    if (state == 0) {
      ui.mx = (mouseX * ui.lw / width).toInt()
      ui.my = (mouseY * ui.lh / height).toInt()
      ui.releaseText()
      finishVolume()
    }
  }

  override fun handleMouseInput() {
    super.handleMouseInput()
    val wheel = Mouse.getEventDWheel()
    if (menu == null && wheel != 0 && scrollArea.contains(ui.mx, ui.my)) {
      if (page == Page.LYRICS) followLyrics = false
      scroll = (scroll + if (wheel > 0) -3f * ROW else 3f * ROW).coerceIn(0f, scrollMax)
    }
  }

  override fun keyTyped(typedChar: Char, keyCode: Int) {
    if (editing) {
      when {
        keyCode == Keys.ESCAPE -> editing = false
        keyCode == Keys.RETURN || keyCode == Keys.NUMPADENTER -> startSearch()
        else -> {
          val ch = if (LegacyTextInput.textEventsActive) Char.MIN_VALUE else typedChar
          searchInput.key(ch, keyCode)
        }
      }
      return
    }
    when {
      isCtrlKeyDown() && keyCode == Keys.F -> editing = true
      keyCode == Keys.ESCAPE && menu != null -> menu = null
      keyCode == Keys.ESCAPE && page == Page.SEARCH -> navigate(searchBack)
      keyCode == Keys.ESCAPE -> mc.displayGuiScreen(parent)
    }
  }

  override fun handleKeyboardInput() {
    if (!Keyboard.getEventKeyState() && editing) {
      val ime = LegacyTextInput.imeCharOrNul()
      if (ime != '\u0000') searchInput.key(ime, Keys.NONE)
    }
    super.handleKeyboardInput()
  }

  companion object {
    private const val ROW = 45f
    private const val LYRIC_ROW = 46f
    private val FOOTER_GLASS = Theme.GLASS_SIDEBAR.copy(radius = 25f)
    private val MENU_BACKGROUND = Color.fromHex("#24252C")
    private val BACKDROP_TINT = Color(0f, 0f, 0f, 0.22f)
    private val TINT = Color(0.95f, 0.24f, 0.36f, 0.15f)
    private val canvas by lazy { LegacyGfx.newCanvas() }
    private val worker =
        Executors.newFixedThreadPool(2) { task ->
          Thread(task, "FMusic-CatalogSearch").apply { isDaemon = true }
        }

    private fun tr(text: String) = PointSongText.text(text)
  }
}
