package com.Lilith.FMusic.fancy.mc1710

import com.Lilith.FMusic.client.core.FMusicCore
import com.Lilith.FMusic.fancy.browser.BrowserManager
import com.Lilith.FMusic.fancy.music.MusicPlayer

/**
 * 声音优先级为正在出声的浏览器、Fancy Music、服务端点歌。
 * 仅临时静音本地输出，保持用户的音量、暂停状态、听歌房与点歌进度。
 * 浏览器无声或关闭时由下一个客户端 tick 解除静音。
 */
object FancyAudioArbiter {

    /** Fancy Music 此刻是否正在出声（加载中 / 暂停都不算） */
    val fancyPlaying: Boolean get() = try {
        MusicPlayer.state == MusicPlayer.State.PLAYING ||
            (MusicPlayer.listening && MusicPlayer.shownState == MusicPlayer.State.PLAYING)
    } catch (_: Throwable) {
        false
    }

    /** 当前的静音是不是我们做的（用户自己没要求静音），用来决定要不要还原 */
    @Volatile private var mutedByUs = false

    /**
     * 客户端 tick 调用。整体兜一层：这里出问题最多是没让路，不该把客户端的 tick 处理器搞崩。
     */
    @JvmStatic
    fun tick() {
        try {
            val browser = BrowserManager.audible
            MusicPlayer.mutedForBrowser = browser
            val playing = fancyPlaying || browser
            if (playing) {
                // 网页或 Fancy Music 在出声 → 点歌静音。这里不管点歌当前有没有在放：
                // 提前静着，服务端下一首推过来时就不会先漏出一两声。
                if (!mutedByUs) {
                    FMusicCore.setMuted(true)
                    mutedByUs = true
                }
            } else if (mutedByUs) {
                // 网页和 Fancy Music 都不出声了 → 放开点歌的声音（处于实时位置，和服务器同步）
                FMusicCore.setMuted(false)
                mutedByUs = false
            }
        } catch (t: Throwable) {
            // 下一 tick 会按状态重新对齐，这里不刷日志
        }
    }
}
