package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.fancy.config.CredentialStorage
import com.Lilith.FMusic.fancy.module.values.IntValue
import com.Lilith.FMusic.fancy.platform.KeyBindingLink
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.platform.PlayerAction
import com.Lilith.FMusic.fancy.platform.PlayerKeyBinding
import com.Lilith.FMusic.fancy.platform.savedPlayerKeys
import com.Lilith.FMusic.server.bili.bilibili.CookieStore
import com.Lilith.FMusic.server.bili.http.HttpResult
import com.Lilith.FMusic.server.bili.json.Json
import java.nio.file.Files
import java.nio.file.Path

/** No Minecraft context, network requests, real accounts or user configuration. */
fun main() {
    commands()
    events()
    media()
    lanes()
    requests()
    val root = Files.createTempDirectory("fmusic-danmaku-")
    try {
        bindings(root)
        credentials(root)
    } finally {
        root.toFile().deleteRecursively()
    }
    println("Danmaku checks passed: commands, events, media, lanes, playback, bindings and login storage.")
}

private fun commands() {
    val defaults = RequestCommand()
    check(defaults.parse("/SONG   42") == "42")
    check(defaults.parse("/songbook") == null)
    check(defaults.parse("点歌夏夜") == "夏夜")
    check(defaults.parse("/点歌 夏夜") == "夏夜")
    check(defaults.parse("点歌   ") == null)
    check(defaults.parse("点歌" + "A".repeat(257)) == null)
    val both = RequestCommand("点，点歌, /play", "谢谢")
    check(both.parse("点歌夏夜谢谢") == "夏夜")
    check(both.parse("点歌夏夜") == null)
    check(both.parse("夏夜谢谢") == null)
    val suffix = RequestCommand("", "请播放")
    check(suffix.parse("夏夜请播放") == "夏夜")
    for (command in listOf(defaults, both, suffix)) {
        check(command.parse(checkNotNull(command.format("A B"))) == "A B")
    }
    val disabled = RequestCommand(" , ", "")
    check(disabled.parse("hello") == null && disabled.format("hello") == null)
}

private fun events() {
    fun decode(raw: String) = LiveDanmaku.decode(Json.parse(raw), anchorUid = 42)
    val chat = checkNotNull(decode("""{"cmd":"DANMU_MSG:4:0","info":[[0,0,0,15],"hi\n","",[]]}"""))
    check(chat.text == "hi" && chat.color == 15 && !chat.anchor && !chat.admin)
    val admin = checkNotNull(decode("""{"cmd":"DANMU_MSG","info":[[],"hi",[7,"Mod",1],[8]]}"""))
    check(admin.uid == 7L && admin.level == 8 && admin.admin && !admin.anchor)
    val join = checkNotNull(decode("""{"cmd":"INTERACT_WORD","data":{"msg_type":1,"uid":42,"uname":"Luna"}}"""))
    check(join.kind == LiveDanmaku.Kind.JOIN && join.anchor)
    check(decode("""{"cmd":"INTERACT_WORD","data":{"msg_type":2,"uname":"Luna"}}""") == null)
    // Synthetic protobuf with entry kind 1, medal level 11 and uid/name/face nested in field 22.
    fun v2(pb: String) = decode("""{"cmd":"INTERACT_WORD_V2","data":{"pb":"$pb"}}""")
    val entry = checkNotNull(v2("KAFKAhALsgEcCCoSGAoETHVuYRIQLy9pMC5oZHNsYi5jb20vYQ=="))
    check(entry.kind == LiveDanmaku.Kind.JOIN && entry.uid == 42L && entry.user == "Luna")
    check(entry.level == 11 && entry.media.avatar == "https://i0.hdslb.com/a" && entry.anchor)
    check(v2("KAJKAhALsgEcCCoSGAoETHVuYRIQLy9pMC5oZHNsYi5jb20vYQ==") == null)
    for (invalid in listOf("!!", "KAES/w==", "gA==", "A".repeat(65537))) check(v2(invalid) == null)
    val gift = checkNotNull(decode("""{"cmd":"SEND_GIFT","data":{"giftName":"Star","num":3}}"""))
    check(gift.kind == LiveDanmaku.Kind.GIFT && gift.amount == 3)
    val guard = checkNotNull(decode("""{"cmd":"GUARD_BUY","data":{"username":"A","gift_name":"舰长"}}"""))
    check(guard.kind == LiveDanmaku.Kind.GUARD && !guard.admin)
    val sc = checkNotNull(decode("""{"cmd":"SUPER_CHAT_MESSAGE","data":{"message":"hi","price":30}}"""))
    check(sc.kind == LiveDanmaku.Kind.SUPER_CHAT && sc.amount == 30)
    check(decode("""{"cmd":"DANMU_MSG","info":[]}""") == null)
    check(decode("""{"cmd":"UNKNOWN"}""") == null)
}

private fun media() {
    check(DanmakuMedia.cdn("http://i1.hdslb.com/p.png") == "https://i1.hdslb.com/p.png")
    for (url in listOf("file:///p", "https://other.invalid/p", "https://i0.hdslb.com.invalid/p",
        "https://user@i0.hdslb.com/p", "//i0.hdslb.com:88/p", "//i0.hdslb.com/p#f")) {
        check(DanmakuMedia.cdn(url).isEmpty())
    }
    val options = """{"url":"//i0.hdslb.com/sticker","width":120,"height":60}"""
    val mode = """{"user":{"uid":5,"base":{"name":"A","face":"//i1.hdslb.com/face"}},
        "extra":"{\"emots\":{\"[笑]\":{\"url\":\"//i1.hdslb.com/smile\"}}}"}"""
    val raw = """{"cmd":"DANMU_MSG","info":[[0,0,0,0,0,0,0,0,0,0,0,0,0,$options,0,$mode],"",[0,""]]}"""
    val item = checkNotNull(LiveDanmaku.decode(Json.parse(raw)))
    check(item.text.isNotEmpty() && item.user == "A" && item.uid == 5L)
    check(item.media.avatar == "https://i1.hdslb.com/face")
    check(item.media.emotes["[笑]"] == "https://i1.hdslb.com/smile")
    check(item.media.sticker == "https://i0.hdslb.com/sticker" && item.media.stickerRatio == 2f)
}

private fun lanes() {
    val feed = LiveFeed()
    val lanes = ChatLanes()
    val time = 10_000_000_000L
    fun frame(ms: Int) = lanes.frame(feed.snapshot, time + ms * 1_000_000L, 800f, 1, 8) { _, _ -> 100f }
    feed.append(LiveDanmaku("A", "first", uid = 1, received = time))
    feed.append(LiveDanmaku("B", "", LiveDanmaku.Kind.JOIN, uid = 2, received = time))
    feed.append(LiveDanmaku("B", "second", uid = 2, received = time))
    check(frame(0).single().x == 800f)
    check(frame(1000).single().x == 700f)
    check(frame(1500).map { it.text } == listOf("first", "second"))
    feed.hide(1)
    check(feed.snapshot.items.all { it.uid == 2L } && feed.snapshot.count == 3L)
    check(frame(1600).isEmpty())
    check(ChatLanes().frame(feed.snapshot, time, 800f, 1, 8) { _, _ -> 0f }.isEmpty())
    feed.append(LiveDanmaku("B", "third", uid = 2, received = time))
    check(frame(2000).single().text == "third")
    check(frame(12000).isEmpty())
    feed.clear()
    repeat(100) { feed.append(LiveDanmaku("A", it.toString(), received = time)) }
    check(feed.snapshot.items.size == 80 && feed.snapshot.count == 100L)
    check(frame(13000).isEmpty())
    lanes.reset(feed.snapshot)
    check(frame(14000).isEmpty())
}

/** Drive the real player via offline track notifications. No MusicKit connection or audio device. */
private fun requests() {
    val service = BilibiliRequests
    val player = MusicPlayer
    fun song(id: Long) = NeteaseTrack(id, "Track $id", emptyList(), 5000, "", MusicSource.APPLE)
    val (a, b, c, d) = (1L..4L).map(::song)
    val playlist = listOf(a, d)
    fun match(vararg tracks: NeteaseTrack) =
        service.acceptResult(BilibiliRequests.Result("search", "viewer", tracks.toList()))
    fun report(track: NeteaseTrack, playing: Boolean, list: List<NeteaseTrack>? = null) =
        player.acceptAppleState(track, 500L, playing, list, System.nanoTime(), 0L)
    fun finish(track: NeteaseTrack) {
        check(player.current === track)
        report(track, true)
        player.finishAppleTrack()
    }
    player.prefetchEnabled = false
    check(service.autoQueue && !ResumeStore.enabled)
    match()
    check(service.queueSize() == 0 && service.pending().isEmpty())
    match(b, c)
    match(b, d)
    check(service.queue().single().let { it.track === b && it.viewer == "viewer" })
    check(service.pending().isEmpty())
    player.tickRequests()
    check(player.requestPlaying && player.current === b && service.queueSize() == 0)
    finish(b)
    check(!player.requestPlaying && player.state == MusicPlayer.State.STOPPED)

    // While paused, and later while playing, a request must wait until the end notification.
    player.repeatOne = true
    report(a, false, playlist)
    match(b, d)
    player.tickRequests()
    check(player.current === a && player.state == MusicPlayer.State.PAUSED)
    report(a, true)
    player.tickRequests()
    check(player.current === a && service.queueSize() == 1)
    finish(a)
    check(player.requestPlaying && player.current === b && player.index == 0 && player.queue === playlist)
    check(player.shownRequester == "viewer")
    service.acceptResult(BilibiliRequests.Result("search", "second", listOf(c, d)))
    report(b, true)
    player.tickRequests()
    check(player.current === b && service.queueSize() == 1)
    check(player.moveQueueTrack(playlist, 0, 1))
    finish(b)
    check(player.requestPlaying && player.current === c)
    check(player.shownRequester == "second")
    finish(c)
    check(player.currentRequest == null)
    check(!player.requestPlaying && player.current === a && player.index == 1 && player.repeatOne)
    finish(a)
    check(player.current === a && !player.requestPlaying)

    player.repeatOne = false
    report(a, true, playlist)
    match(b, c)
    finish(a)
    finish(b)
    check(player.current === d && player.index == 1 && !player.requestPlaying)
    player.stop(clearResume = false)

    // Preserve the single-result shortcut and manual version picker with automatic selection off.
    service.configure(RequestCommand.DEFAULT, "", false)
    match(b, c)
    check(service.queueSize() == 0)
    val pick = service.pending().single()
    service.select(pick, c)
    check(service.pending().isEmpty() && service.queue().single().track === c)
    player.tickRequests()
    check(player.state == MusicPlayer.State.STOPPED)
    player.playRequest(service.queue().single())
    finish(c)
    check(player.state == MusicPlayer.State.STOPPED && !player.requestPlaying)
    match(b)
    check(service.poll()?.track === b)
    service.configure(RequestCommand.DEFAULT, "", true)
    player.prefetchEnabled = true
}

private fun bindings(root: Path) {
    val options = root.resolve("options.txt")
    val key = PlayerAction.OPEN.translationKey
    Files.write(options, listOf("key_key.jump:57", "key_$key:${Keys.F}"))
    val saved = savedPlayerKeys(options)
    check(saved == mapOf(key to Keys.F.toString()))
    val config = IntValue(-100, 255, Keys.M)
    val setting = PlayerKeyBinding(PlayerAction.OPEN, config)
    var native = Keys.M
    val link = KeyBindingLink(setting, { native }, { native = it }, saved.getValue(key).toInt())
    check(config.value == Keys.F && native == Keys.F && !link.sync())
    native = Keys.mouse(3)
    check(link.sync() && config.value == Keys.mouse(3) && !link.sync())
    config.setValue(Keys.L)
    check(link.sync() && native == Keys.L && !link.sync())
    native = Keys.mouse(0)
    check(link.sync() && native == Keys.NONE && config.value == Keys.NONE)
    config.setValue(Keys.M)
    KeyBindingLink(setting, { native }, { native = it }, null)
    check(native == Keys.M)
}

private fun credentials(root: Path) {
    val login = BiliLogin
    check(login.validUrl("https://account.bilibili.com/h5/account-h5/auth/scan-web?mock"))
    check(!login.validUrl("http://account.bilibili.com"))
    check(!login.validUrl("https://account.bilibili.com.invalid"))
    check(!login.validUrl("https://user@passport.bilibili.com"))
    check(login.pollState(86101) == BiliLogin.State.WAITING)
    check(login.pollState(86090) == BiliLogin.State.SCANNED)
    check(login.pollState(86038) == BiliLogin.State.EXPIRED)
    check(login.pollState(0) == BiliLogin.State.SUCCESS)
    check(login.pollState(-1) == BiliLogin.State.ERROR)
    val raw = HttpResult(200, "{}", mapOf("set-COOKIE" to listOf(
        "SESSDATA=mock%2Ctest=; Path=/; Secure", "DedeUserID=42; HttpOnly", "other=ignore", "sid=invalid\r\nvalue")))
    val cookies = login.loginCookies(raw)
    check(cookies.size == 2 && cookies["SESSDATA"] == "mock%2Ctest=")
    check(runCatching { login.loginCookies(HttpResult(200, "{}", emptyMap())) }.isFailure)

    val legacy = root.resolve("instance/config")
    val privateRoot = root.resolve("profile/credentials")
    fun storage(inConfig: Boolean) = CredentialStorage(legacy, privateRoot, inConfig).apply {
        prepare()
        check(!migrationFailed)
        check(directory == if (inConfig) legacy else privateRoot)
    }
    val config = storage(true)
    val path = "bilibili/qr.json"
    login.save(config.path(path), cookies)
    Files.write(config.path("bilibili/cookie.json"), "DedeUserID=7; manual=foo".toByteArray())
    val personal = storage(false)
    check(Files.isRegularFile(personal.path(path)) && !Files.exists(config.path(path)))
    storage(true)
    check(!Files.exists(personal.path(path)) && Files.isRegularFile(config.path(path)))
    val parent = config.path(path).parent.toFile()
    val client = CookieStore(parent, "cookie.json", "qr.json")
    client.reload()
    check(client.uid() == 42L && client.get("manual").isEmpty())
    val server = CookieStore(parent, "cookie.json")
    server.reload()
    check(server.uid() == 7L)
    Files.delete(config.path(path))
    client.reload()
    check(client.uid() == 7L && client.get("manual") == "foo")
}
