package com.Lilith.FMusic.dango.music

import com.Lilith.FMusic.dango.FancyClient
import com.Lilith.FMusic.client.pointsong.PointSongState
import com.Lilith.FMusic.client.pointsong.PointSongText
import com.Lilith.FMusic.dango.i18n.I18n
import com.Lilith.FMusic.dango.musicui.Library
import com.Lilith.FMusic.network.PointSongChannel

/**
 * 右键菜单里「发送到点歌系统」的客户端桥。
 *
 * 三种东西交汇在这里：
 * - 收包：服务端的能力包/结果包由 `client/network/ClientPointSongHandler` 在**网络线程**调进来；
 * - 发包：界面在渲染线程调 [send]；
 * - 提示：统一走 [Library.showTemporaryStatus]（只发一个 volatile 状态，两个线程都能安全调）。
 *
 * 放在 `dango/music` 而不是平台层：除了「有没有连服务器」之外它不碰任何 Minecraft 类，
 * 那个判断走 [FancyClient.platform] 的抽象（和界面其它地方一致）。
 */
object PointSongBridge {
    private const val STATUS_MS = 4_000L

    private val pendingUntil = java.util.concurrent.atomic.AtomicLong()
    private val supported: Boolean get() = PointSongState.requests

    @JvmStatic
    fun onResult(status: String, songName: String, author: String) {
        val deadline = pendingUntil.getAndSet(0L)
        if (deadline == 0L || System.nanoTime() >= deadline) return
        Library.showTemporaryStatus(PointSongText.requestResult(status, songName, author, I18n::text), STATUS_MS)
    }

    /** 这首歌能不能发去点歌系统：音源认得出、ID 是真的（不是「显示其它播放器」那条占位歌） */
    fun canSend(track: NeteaseTrack?): Boolean {
        if (track == null) return false
        if (PointSongState.api(track.source) == null) return false
        val id = track.nativeId
        return id.isNotEmpty() && !id.startsWith(SystemMedia.PLACEHOLDER_PREFIX)
    }

    /** 把这首歌发给服务端；未连接/服务端不支持/歌本身不对，都只提示，不发包 */
    fun send(track: NeteaseTrack) {
        if (FancyClient.platform.player == null) {
            Library.showTemporaryStatus(I18n.text("Not connected to a server"), STATUS_MS)
            return
        }
        if (!supported) {
            Library.showTemporaryStatus(
                I18n.text("The server does not support this (FMusic version is too old)"),
                STATUS_MS,
            )
            return
        }
        val api = PointSongState.api(track.source)
        // 界面本来会先问 canSend，这里再挡一次：占位歌 / 空 ID 发出去服务端也只能回 INVALID_ID
        if (api == null || !canSend(track)) {
            Library.showTemporaryStatus(I18n.text("Invalid song ID"), STATUS_MS)
            return
        }
        // 服务端是异步处理的（权限、经济、拉歌信息），先给个「已发出」的反馈
        Library.showTemporaryStatus(I18n.text("Requesting song…"), STATUS_MS)
        pendingUntil.set(System.nanoTime() + 20_000_000_000L)
        PointSongChannel.sendRequest(api, track.nativeId)
    }

}
