package com.Lilith.FMusic.dango.debug

import com.Lilith.FMusic.dango.lyrics.LyricLine
import com.Lilith.FMusic.dango.lyrics.LyricWord
import com.Lilith.FMusic.dango.lyrics.Lyrics
import com.Lilith.FMusic.dango.music.BilibiliRequests
import com.Lilith.FMusic.dango.music.NeteaseTrack
import com.Lilith.FMusic.dango.rooms.ListenInvite
import com.Lilith.FMusic.dango.rooms.ListenPeer
import com.Lilith.FMusic.dango.rooms.ListenRoom
import com.Lilith.FMusic.dango.rooms.ListenRoomMembers
import com.Lilith.FMusic.dango.rooms.ListenSong
import com.Lilith.FMusic.dango.rooms.ListenState
import com.Lilith.FMusic.dango.rooms.ListenTarget
import com.Lilith.FMusic.dango.rooms.ListenView

/** Offline sample data scoped to the screenshot screen. */
internal class FancyCaptureSample {
    var apple = false
    var modern: ModernCaptureCatalog? = null
    val appleCards get() = com.Lilith.FMusic.dango.music.AppleMusicSource.shortcuts()
    val track get() = modern?.playingTrack ?: if (apple) appleTrack else baseTrack
    private val baseTrack = NeteaseTrack(101, "灯火越过河流", listOf("FM Studio"), 187_000, "")
    private val appleTrack = NeteaseTrack(102, "灯火越过河流", listOf("FM Studio"), 187_000, "",
        com.Lilith.FMusic.dango.music.MusicSource.APPLE, "102")
    val position = 12_650L
    val lyrics = Lyrics(listOf(
        LyricLine(3_000, "The evening settles by the river", translation = "暮色落在河边"),
        LyricLine(7_000, "We listen to the quiet", translation = "我们静听夜色"),
        LyricLine(12_000, "灯火越过河流", listOf(
            LyricWord(12_000, 600, "灯火"), LyricWord(12_600, 600, "越过"), LyricWord(13_200, 800, "河流"),
        ), "Lanterns drift across the river"),
        LyricLine(17_000, "风把歌带向远方", translation = "The wind carries our song away"),
        LyricLine(21_000, "星星还没有睡"),
        LyricLine(25_000, "留一盏灯，等我们的歌"),
    ), "Debug Capture")

    private val owner = ListenPeer("host", "Aster")
    private val speaker = ListenPeer("cove", "Cove")
    private val room = ListenRoom("night", "午夜电台", owner.name, 3)
    private val invite = ListenRoom("works", "工厂 BGM", "Birch", 2)
    val listening = ListenView(listOf(room, invite), room.id, listOf(ListenInvite(invite, "Birch")),
        listOf(ListenPeer("birch", "Birch")),
        ListenSong.from(track)?.let { ListenTarget(speaker, ListenState(it, position, true, 1f), 1f, true) },
        joinedMembers = ListenRoomMembers(owner.id, owner.id, listOf(owner, speaker, ListenPeer("reed", "Reed")), false))

    private val morning = NeteaseTrack(102, "海边早班车", listOf("Cove"), 142_000, "")
    private val moon = NeteaseTrack(103, "Moonlit Factory", listOf("Birch"), 199_000, "")
    val requests = listOf(BilibiliRequests.Request(morning, "Aster"), BilibiliRequests.Request(moon, "Cove"))
    val versions = BilibiliRequests.Result(track.name, "Birch", listOf(track,
        NeteaseTrack(104, "灯火越过河流 (Live)", listOf("FM Studio"), 191_000, "")))
}
