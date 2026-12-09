package com.Lilith.FMusic.dango.debug

import com.Lilith.FMusic.dango.music.CoverCache
import com.Lilith.FMusic.dango.music.NeteasePlaylist
import com.Lilith.FMusic.dango.music.NeteaseTrack
import java.awt.Color
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage

/** Local fixtures for the player appearance screenshots. */
internal class ModernCaptureCatalog {
    var playing = false
    var updatedFavorites = false
    val favorite = NeteasePlaylist(80_100L, "我喜欢的音乐", 12, "", true, favorite = true)
    val playlists = listOf(favorite,
        NeteasePlaylist(80_101L, "午夜散步", 24, "", true),
        NeteasePlaylist(80_102L, "工厂 BGM", 18, "", true),
        NeteasePlaylist(80_103L, "Sunday Radio", 36, "", false))

    private val tracks = listOf(
        "雨后森林", "灯火越过河流", "星空航线", "回声", "海边早班车", "远山", "Blue Hour", "纸上星辰",
        "First Train North", "船与岛", "秋天的信", "Moonlit Factory",
    ).mapIndexed { i, name ->
        NeteaseTrack(80_200L + i, name, listOf(artists[i % artists.size]), 132_000L + i * 14_100L, "").apply {
            albumName = if (i % 3 == 1) "Harbour Sessions" else name
            playlistAddedAt = 100L - i
        }
    }
    private val newSong = NeteaseTrack(80_250L, "暮色列车", listOf("Cove"), 192_000L, "").apply {
        albumName = "Last Light"
        playlistAddedAt = 101L
    }
    private val updatedTracks = tracks.take(1) + newSong + tracks.drop(1)
    val playingTrack get() = tracks[1]
    val favoriteTracks get() = if (updatedFavorites) updatedTracks else tracks
    val recommendations = listOf(
        "每日推荐", "私人 FM", "沿海公路", "无人电台", "边听边走", "雪落下之前", "节拍实验室",
        "落日之后", "旅途留声机", "百叶窗里的光", "海风与合成器", "春日巡航", "夜色边缘", "晚风信箱", "Quiet Hours",
        "独立音乐现场", "潮汐倒影", "航向北方",
    ).mapIndexed { i, name -> NeteasePlaylist(80_300L + i, name, 14 + i * 3, "", false) }
    val charts = listOf(
        NeteasePlaylist(80_400L, "飙升榜", 100, "", false),
        NeteasePlaylist(80_401L, "新歌榜", 100, "", false),
        NeteasePlaylist(80_402L, "热歌榜", 100, "", false),
    )

    fun seedCovers() {
        val latest = tracks.first()
        CoverCache.seedCapture("t:${latest.key}", artwork(0, Color(0x6A8977)), large = true)
        tracks.drop(1).forEachIndexed { i, track -> CoverCache.seedCapture("t:${track.key}", artwork(i + 1)) }
        CoverCache.seedCapture("t:${newSong.key}", artwork(1), large = true)
        (playlists + recommendations + charts).forEachIndexed { i, p ->
            CoverCache.seedCapture("p:${p.id}", artwork(i + 3))
        }
    }

    private fun artwork(index: Int, color: Color = Color(hues[index % hues.size])): BufferedImage {
        val side = 224
        val image = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.paint = GradientPaint(0f, 0f, color.brighter(), side.toFloat(), side.toFloat(), color.darker())
        g.fillRect(0, 0, side, side)
        g.color = Color(252, 237, 215, 190)
        val sunX = 30 + index * 29 % 125
        g.fillOval(sunX, 24 + index * 5 % 70, 56, 56)
        for (ridge in 0..3) {
            g.color = Color(color.red * (6 - ridge) / 10, color.green * (6 - ridge) / 10, color.blue * (6 - ridge) / 10)
            val rise = index * (9 + ridge) % 44
            g.fillPolygon(intArrayOf(0, 66 + rise, 139, 188, side, side, 0),
                intArrayOf(121 + ridge * 19, 83 + ridge * 22, 145 + ridge * 15, 111 + ridge * 21, 138 + ridge * 17, side, side), 7)
        }
        g.dispose()
        return image
    }

    private companion object {
        val artists = listOf("Lumen Field", "FM Studio", "Cove", "Birch")
        val hues = intArrayOf(0x47996C, 0xB85A34, 0x585AA2, 0x426C9A, 0x9E4A62, 0x357B80, 0xAA782F, 0x685580)
    }
}
