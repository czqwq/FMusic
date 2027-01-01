package com.Lilith.FMusic.fancy.music

import com.Lilith.FMusic.fancy.fanqie.BookMessage
import com.Lilith.FMusic.fancy.fanqie.Fanqie
import com.Lilith.FMusic.fancy.fanqie.FanqieAudio
import com.Lilith.FMusic.fancy.fanqie.FanqieShelf
import com.Lilith.FMusic.fancy.fanqie.FanqieVoices
import com.Lilith.FMusic.fancy.FancyLogger
import com.Lilith.FMusic.fancy.FancyMusic
import com.Lilith.FMusic.fancy.fanqie.ChapterCache

import java.util.Random
import java.util.concurrent.Executors
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.max

/**
 * 内置网易云播放器：下载 mp3 → JLayer 解码 → Java Sound 输出（安卓等不带声音库的 Java 改用游戏的 OpenAL，见 [AudioOutput]）。
 * 播放进度 = 起始偏移 + 声卡实际已经播放的时长，所以歌词同步是精确的，拖动进度条也没问题。
 */
object MusicPlayer {

    enum class State { STOPPED, LOADING, PLAYING, PAUSED, ERROR }

    @Volatile var state = State.STOPPED
        private set
    @Volatile var current: NeteaseTrack? = null
        private set
    @Volatile var message: String = ""
        private set

    @Volatile var queue: List<NeteaseTrack> = emptyList()
        private set
    @Volatile var index = -1
        private set
    /** 重排后，仍可从原歌单接收后续加载的歌曲。 */
    private var reorderedPlaylist: List<NeteaseTrack>? = null

    @Volatile var shuffle = false
    /** 歌曲自然播完时重播当前曲目；手动切歌仍按队列 / Shuffle 工作。 */
    @Volatile var repeatOne = false
    /** 0..1 */
    @Volatile var volume = 0.2f
    @Volatile internal var focusGain = 1f
    @Volatile internal var mutedForBrowser = false
    internal val outputVolume: Float get() = if (mutedForBrowser) 0f else volume * focusGain
    @Volatile internal var fadeMs = 0

    /** 声音从哪里放：自动、Java Sound、游戏 OpenAL、DirectSound、WASAPI、ASIO 或 ALSA/CoreAudio。 */
    @Volatile private var outputModeValue = OUTPUT_AUTO
    @Volatile private var outputDeviceKey = ""
    var outputMode: Int
        get() = outputModeValue
        set(value) = configureOutput(value, outputDeviceKey)

    /** 模式和设备一并更新，只在正在播放时重开一次输出。 */
    fun configureOutput(mode: Int, deviceKey: String) {
        val nextMode = mode.coerceIn(OUTPUT_AUTO, OUTPUT_NATIVE)
        val nextDevice = deviceKey
        if (outputModeValue == nextMode && outputDeviceKey == nextDevice) return
        outputModeValue = nextMode
        outputDeviceKey = nextDevice
        if (state == State.PLAYING) seekLocal(positionMs)
    }

    @Volatile var quality = AudioQuality.STANDARD
    /** 网易云自己的六档音质（其它音源仍用 [quality] 三档） */
    @Volatile var neteaseQuality = NeteaseQuality.LOSSLESS
    @Volatile var currentQuality: AudioQuality? = null
        private set
    @Volatile var fromCache = false
        private set

    /** 声卡提前排队的音频毫秒数；调大更抗卡顿，切歌 / 暂停的反应会慢一点 */
    @Volatile var audioBufferMs = 1000
    /** 下一首预取：开始放歌 5 秒后在后台把下一首下好，切歌时直接用（只在内存里） */
    @Volatile var prefetchEnabled = true

    private val loader = Executors.newSingleThreadExecutor { r -> Thread(r, "FancyMusic-MusicLoader").apply { isDaemon = true } }
    private val radioWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "FancyMusic-MusicRadio").apply { isDaemon = true } }
    /** 预取线程：低优先级，失败或被取消都不影响正在放的歌 */
    private val prefetcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "FancyMusic-MusicPrefetch").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    /** 预取好的下一首（只留一首，避免占太多内存） */
    private class Prepared(val trackKey: String, val qualityTag: String, val audio: Fetched, val at: Long)
    @Volatile private var prepared: Prepared? = null
    fun preparedChapter(id:String)=prepared?.trackKey?.substringBefore('-')=="${MusicSource.FANQIE.key}:fanqie:$id"
    private class PrefetchRequest(val key: String)
    @Volatile private var prefetchRequest: PrefetchRequest? = null

    /** 电台式的队列（私人 FM）：快放完时用它再要几首接在后面；普通歌单是 null */
    @Volatile var radio: (() -> List<NeteaseTrack>)? = null
        private set
    private val random = Random()

    /** 每次换歌 / 拖动都 +1，旧的解码线程看到代数变了就自己退出 */
    @Volatile private var generation = 0
    @Volatile private var audio: ByteArray? = null

    /** Borrow the already loaded chapter for read-along analysis, including prefetched audio. */
    internal fun chapterAudioFor(track: NeteaseTrack): ByteArray? {
        if (current !== track || !Fanqie.owns(track)) return null
        val bytes = audio
        return if (current === track) bytes else null
    }

    private var chapterFile: java.io.File? = null
    private var retryCachedChapter = false
    @Volatile private var line: AudioOutput? = null
    /** 声卡上次报的播放位置（微秒）和取样的时刻，由解码线程写、渲染线程读；见 [positionMs] */
    @Volatile private var positionMicrosAt = 0L
    @Volatile private var positionSampledAt = 0L
    @Volatile private var seekBaseMs = 0L
    @Volatile private var pausedAtMs = 0L
    @Volatile private var appleClock = ApplePlaybackClock()
    @Volatile internal var appleAttached = false
        private set
    private var applePendingStart: (() -> Long)? = null
    private var applePendingPause = false

    val durationMs: Long get() = current?.durationMs ?: 0L

    // ---------------------------------------------------------------- 鼓点检测（文闪用）

    /** (歌曲内时间 ms, 强度 0..1)，解码时根据低频能量突增检测出来 */
    private class Beat(val timeMs: Long, val strength: Float)
    private val beats = ArrayDeque<Beat>()

    /**
     * 当前的"鼓点冲击"强度：最近一个鼓点之后迅速衰减，0..1。
     * posMs 用歌曲内时间（和歌词同一条时间线）。
     */
    fun beatPulse(posMs: Long): Float {
        var best = 0f
        synchronized(beats) {
            for (b in beats) {
                val dt = posMs - b.timeMs
                if (dt < 0 || dt > 600) continue
                best = max(best, b.strength * kotlin.math.exp(-dt / 110f))
            }
        }
        return best
    }

    private fun clearBeats() = synchronized(beats) { beats.clear() }

    /** 最近检测到的鼓点：[0] 时间（歌曲内 ms），[1] 强度 0..1，从早到晚 */
    fun beatSnapshot(): Array<FloatArray> = synchronized(beats) {
        Array(beats.size) { val b = beats.elementAt(it); floatArrayOf(b.timeMs.toFloat(), b.strength) }
    }

    // ---------------------------------------------------------------- 声卡时间 ↔ 歌曲时间（变速时进度靠它）

    /** 写到声卡第 [outUs] 微秒的地方，对应歌里第 [songMs] 毫秒，之后每放 1ms 歌走 [speed] ms */
    private class Anchor(val outUs: Long, val songMs: Double, val speed: Float)
    private val anchors = ArrayDeque<Anchor>()

    private fun clearAnchors() = synchronized(anchors) { anchors.clear() }

    private fun anchor(outUs: Long, songMs: Double, speed: Float) = synchronized(anchors) {
        anchors.addLast(Anchor(outUs, songMs, speed))
        while (anchors.size > 160) anchors.removeFirst()   // 每块 20~30ms，几秒的记录足够
    }

    /** 声卡已经放到 [playedUs]：找它之前最近的一笔往后推 */
    private fun songAt(playedUs: Long): Long? = synchronized(anchors) {
        if (anchors.isEmpty()) return null
        var a = anchors.first()
        for (i in anchors.indices.reversed()) if (anchors[i].outUs <= playedUs) { a = anchors[i]; break }
        (a.songMs + (playedUs - a.outUs) / 1000.0 * a.speed).toLong()
    }

    /**
     * 播放位置（毫秒）。
     *
     * 这里是渲染 / 界面线程每帧都会读的热点（3D 歌词、Song card、灵动岛、播放器进度条）。
     * **不能**在这里直接问声卡：`SourceDataLine.getMicrosecondPosition()` 和解码线程正在阻塞的
     * `write()` 抢同一把锁，一旦被写操作挡住，整个渲染线程就会卡在那里（单机下还会连带拖慢
     * 内置服务器 tick）。FMusic 原来的播放器没有这个问题，是因为它的位置来自 OpenAL（无锁查询）。
     *
     * 所以改成：解码线程每次 write 之后把声卡位置记进 [positionMicrosAt]（约每秒几十次），
     * 渲染线程只读这两个 @Volatile 字段，再用经过的时间做线性插值。
     * 播放是实时的，插值误差上限就是两次采样之间的间隔；这里再夹一个 200ms 的上限，
     * 万一解码线程停了也不会让歌词一直往前飘。
     */
    val positionMs: Long
        get() {
            if (state == State.PLAYING && current?.source == MusicSource.APPLE) {
                val position = appleClock.positionAt(System.nanoTime())
                return if (durationMs > 0) position.coerceAtMost(durationMs) else position
            }
            return when (state) {
            State.PLAYING -> {
                val elapsed = ((System.nanoTime() - positionSampledAt) / 1000).coerceIn(0L, 200_000L)
                val us = positionMicrosAt + elapsed
                songAt(us) ?: (seekBaseMs + us / 1000)
            }
            State.PAUSED -> pausedAtMs
            else -> 0L
            }
        }

    val active: Boolean get() = current != null && (state == State.PLAYING || state == State.PAUSED || state == State.LOADING)

    // ---------------------------------------------------------------- 别的播放器（系统媒体）

    /** 自己没在放、别的播放器在放（设置里打开了"显示其它播放器"）：界面和 HUD 显示它，按钮也转给它 */
    internal val listening: Boolean get() = com.Lilith.FMusic.fancy.rooms.ListeningAudio.track != null &&
        state != State.PLAYING && state != State.LOADING
    val external: Boolean get() = !listening && !active && SystemMedia.track != null
    val shownTrack: NeteaseTrack? get() = when {
        listening -> com.Lilith.FMusic.fancy.rooms.ListeningAudio.track
        external -> SystemMedia.track
        else -> current
    }
    val shownState: State get() = when {
        listening -> com.Lilith.FMusic.fancy.rooms.ListeningAudio.state
        external -> if (SystemMedia.playing) State.PLAYING else State.PAUSED
        else -> state
    }
    val shownPositionMs: Long get() = when {
        listening -> com.Lilith.FMusic.fancy.rooms.ListeningAudio.position
        external -> SystemMedia.positionMs
        else -> positionMs
    }
    val shownDurationMs: Long get() = if (external) SystemMedia.durationMs else shownTrack?.durationMs ?: 0L
    val shownActive: Boolean get() = listening || active || SystemMedia.track != null
    internal val shownMessage: String get() = when {
        listening -> com.Lilith.FMusic.fancy.rooms.ListeningAudio.message
        external -> ""
        else -> message
    }

    @Synchronized internal fun pauseForListening(): Int? {
        if (state != State.PLAYING) return null
        togglePersonalPause()
        return generation
    }

    internal fun isPausedForListening(token: Int?): Boolean = token != null && generation == token && state == State.PAUSED

    @Synchronized internal fun resumeAfterListening(token: Int?) {
        if (isPausedForListening(token)) togglePersonalPause()
    }

    @Synchronized internal fun resumePersonalPlayback() {
        if (state == State.PAUSED) togglePersonalPause()
    }

    internal fun fetchListeningAudio(track: NeteaseTrack, active: () -> Boolean): ByteArray? =
        fetch(track, qualityFor(track), active)?.takeUnless { it.info.trialOnly || it.info.replaced }?.bytes

    internal fun openListeningOutput(format: AudioFormat): AudioOutput = openOutput(format, bufferBytes(format))

    // ---------------------------------------------------------------- 队列控制

    @Synchronized @JvmOverloads fun playQueue(tracks: List<NeteaseTrack>, startIndex: Int, radio: (() -> List<NeteaseTrack>)? = null) {
        if (tracks.isNotEmpty() && !canPlay(tracks[Math.floorMod(startIndex, tracks.size)])) return
        queue = tracks
        reorderedPlaylist = null
        this.radio = radio
        playIndex(startIndex)
    }

    private val failedTracks = HashSet<String>()
    // 点播期间保留个人歌单和 index，重排队列时 index 也会跟着原曲移动。
    private enum class RequestOrigin { IDLE, PLAYLIST }
    private data class ActiveRequest(val request: BilibiliRequests.Request, val origin: RequestOrigin)
    @Volatile private var activeRequest: ActiveRequest? = null
    private val requestOrigin get() = activeRequest?.origin
    internal val currentRequest get() = activeRequest?.request
    internal val shownRequester: String? get() = currentRequest?.takeIf {
        !listening && !external && it.track.key == current?.key
    }?.viewer
    private val playingRequest get() = requestOrigin != null
    internal val requestPlaying: Boolean get() = playingRequest
    private var prefetchedRequest: BilibiliRequests.Request? = null
    private val failureTimer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "FancyMusic-Skip").apply { isDaemon = true } }
    @Volatile var skipNotice = 0L
        private set

    @Synchronized fun playIndex(i: Int) {
        failedTracks.clear()
        playIndexInternal(i)
    }

    @Synchronized internal fun playQueueSlot(expected: List<NeteaseTrack>, slot: Int) {
        if (queue === expected && slot in expected.indices) playIndex(slot)
    }

    private fun playIndexInternal(i: Int) {
        val q = queue
        if (q.isEmpty()) return
        val idx = ((i % q.size) + q.size) % q.size
        val track = q[idx]
        if (!canPlay(track)) return
        index = idx
        activeRequest = null
        startTrack(track)
        if (radio != null && idx >= q.size - 2) extendRadio(null)
    }

    private fun startTrack(track: NeteaseTrack, startAt: (() -> Long)? = null, paused: Boolean = false) {
        if (current?.source == MusicSource.APPLE) AppleWebPlayer.command("stop")
        appleAttached = false
        applePendingStart = null
        applePendingPause = false
        appleClock = ApplePlaybackClock()
        val gen = ++generation
        stopLine()
        audio = null
        current = track
        Fanqie.trackChanged(track)
        state = State.LOADING
        message = "Loading…"
        currentQuality = null
        fromCache = false
        cancelPrefetchUnless(track)
        saveResume()
        if (track.source == MusicSource.APPLE) {
            applePendingStart = startAt
            applePendingPause = paused
            if (!AppleWebPlayer.load(track)) {
                state = State.ERROR
                message = AppleWebPlayer.message
            }
            return
        }
        val requestedQuality = qualityFor(track)
        loader.execute { load(gen, track, requestedQuality, startAt, paused) }
        if (playingRequest) failureTimer.schedule({
            synchronized(this) {
                if (gen == generation && state == State.LOADING) fail(gen, "The requested song took too long to load")
            }
        }, 10, java.util.concurrent.TimeUnit.SECONDS)
    }

    /** 电台：再要几首接到队列后面（去掉已经在队列里的），然后执行 [then] */
    private fun extendRadio(then: (() -> Unit)?) {
        val fetch = radio ?: return
        radioWorker.execute {
            if (radio !== fetch) return@execute
            // 已经有好几首没放的就不用再要了（连续调用时只要一次）
            if (queue.size - index <= 2) {
                val more = try { fetch() } catch (e: Exception) {
                    FancyLogger.warn("Radio fetch failed: {}", e.toString())
                    emptyList()
                }
                synchronized(this) {
                    if (radio !== fetch) return@execute
                    val have = queue.mapTo(HashSet()) { it.key }
                    val fresh = more.filter { have.add(it.key) }
                    if (fresh.isNotEmpty()) queue = queue + fresh
                }
            }
            synchronized(this) {
                if (radio === fetch) then?.invoke()
            }
        }
    }

    /**
     * 歌单还在加载时就开始放了：加载出更多后把队列换成更长的版本。
     * 只在队列还是 [from] 本身、并且 [to] 以它为开头时才换，当前这首和播放位置都不变。
     */
    @Synchronized fun growQueue(from: List<NeteaseTrack>, to: List<NeteaseTrack>) {
        if ((queue !== from && reorderedPlaylist !== from) || radio != null || to.size <= from.size) return
        for (i in from.indices) if (from[i].key != to[i].key) return
        if (queue === from) {
            queue = to
        } else {
            queue = queue + to.subList(from.size, to.size)
            reorderedPlaylist = to
        }
    }

    /** 按下标保留当前播放的条目，因为队列中可能有重复歌曲。 */
    @Synchronized internal fun moveQueueTrack(expected: List<NeteaseTrack>, from: Int, to: Int): Boolean {
        if (queue !== expected || from == to || from !in expected.indices || to !in expected.indices) return false
        val reordered = expected.toMutableList()
        reordered.add(to, reordered.removeAt(from))
        if (reorderedPlaylist == null && radio == null) reorderedPlaylist = expected
        index = when {
            index == from -> to
            from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1
            else -> index
        }
        queue = reordered
        val refreshPrefetch = prefetchRequest != null || prepared != null || positionMs >= 5_000L
        val next = reordered.getOrNull(index + 1)
        if (next != null) cancelPrefetchUnless(next) else {
            prepared = null
            prefetchRequest = null
        }
        if (refreshPrefetch && active && audio != null) schedulePrefetch(generation)
        saveResume()
        return true
    }

    /** 一起听已移除：没有房间来源 / 私有云盘的限制，本地单人播放一律可放。 */
    @Suppress("UNUSED_PARAMETER")
    private fun canPlay(track: NeteaseTrack): Boolean {
        return true
    }

    /**
     * 从指定位置开始播放某首歌。
     * 起始位置在下载完成、真正开始播放前才计算（下载要好几秒，提前算会落后）。
     */
    @Synchronized fun playTrackAt(track: NeteaseTrack, startAt: () -> Long, paused: Boolean) {
        if (!canPlay(track)) return
        activeRequest = null
        queue = listOf(track)
        reorderedPlaylist = null
        radio = null
        index = 0
        startTrack(track, startAt, paused)
    }

    /**
     * 切换请求音质：立即按新档位重新加载当前歌曲（保持播放位置和暂停状态），不用等下一首。
     * 新档位已经有缓存时重载很快；正在加载时切换会取消旧请求、按新档位重新开始。
     * 只改本机播放器自己的取流，不影响服务端点歌和其它播放器。
     */
    @Synchronized fun switchQuality(value: AudioQuality) {
        val changed = quality != value
        quality = value
        if (changed) reloadCurrent()
    }

    /** 网易云音质换档（六档），行为和 [switchQuality] 一样 */
    @Synchronized fun switchNeteaseQuality(value: NeteaseQuality) {
        val changed = neteaseQuality != value
        neteaseQuality = value
        if (changed) reloadCurrent()
    }

    /** 目录可能异步返回。提交整份队列时再核对来源章节和用户最新的暂停操作。 */
    @Synchronized internal fun playChapters(
        tracks: List<NeteaseTrack>, source: NeteaseTrack?, startAt: (() -> Long)?
    ): Boolean {
        if (tracks.isEmpty() || (source != null && (current !== source || external || listening))) return false
        val paused = source != null && state == State.PAUSED
        failedTracks.clear()
        activeRequest = null
        queue = tracks
        reorderedPlaylist = null
        radio = null
        index = 0
        startTrack(tracks.first(), startAt, paused)
        return true
    }

    @Synchronized internal fun switchNarrator() {
        val old = current ?: return
        if (!Fanqie.owns(old) || external || listening || queue.getOrNull(index) !== old) return
        if (state == State.LOADING) {
            Fanqie.notice = BookMessage("Select a voice again after loading.")
            return
        }
        if (state != State.PLAYING && state != State.PAUSED && state != State.ERROR) return
        val replacement = FanqieVoices.voiced(old)
        if (replacement.key == old.key && FanqieVoices.selected(old)==FanqieVoices.selected(replacement)) return
        val ms = positionMs
        val duration = old.durationMs
        val paused = state == State.PAUSED
        failedTracks.clear()
        queue = queue.mapIndexed { i, t -> if (i == index) replacement else FanqieVoices.voiced(t) }
        reorderedPlaylist = null
        prepared = null
        prefetchRequest = null
        val startAt: (() -> Long)? = if (ms == 0L) null else
            ({ if (duration > 0) ms * replacement.durationMs / duration else ms })
        startTrack(replacement, startAt, paused)
    }

    @Synchronized private fun reloadCurrent() {
        if (external) return
        val track = current ?: return
        if (track.source == MusicSource.APPLE) return
        if (state != State.PLAYING && state != State.PAUSED && state != State.LOADING) return
        val paused = state == State.PAUSED
        val at = if (state == State.PLAYING || paused) positionMs else 0L
        val gen = ++generation
        stopLine()
        audio = null
        current = track
        state = State.LOADING
        message = "Loading…"
        currentQuality = null
        fromCache = false
        prepared = null
        prefetchRequest = null
        saveResume()
        val requested = qualityFor(track)
        loader.execute { load(gen, track, requested, { at }, paused) }
    }

    /** 把一首歌插在当前这首后面，放完接着原来的队列 */
    @Synchronized fun playNext(track: NeteaseTrack) {
        val q = queue
        reorderedPlaylist = null
        if (q.isEmpty() || index !in q.indices) {
            queue = listOf(track)
            playIndex(0)
            return
        }
        queue = q.subList(0, index + 1) + track + q.subList(index + 1, q.size)
        playIndex(index + 1)
    }

    /** 跳到 ms 并设成播放 / 暂停（当前这首已经下载好时用） */
    @Synchronized fun syncTo(ms: Long, play: Boolean) {
        val bytes = audio ?: return
        val target = ms.coerceIn(0L, max(0L, durationMs - 500))
        pausedAtMs = target
        state = if (play) State.PLAYING else State.PAUSED   // 解码线程据此决定声卡是开着还是停着
        val gen = ++generation
        stopLine()
        startDecode(gen, bytes, target)
    }

    @Synchronized fun next() {
        if (listening) return
        if (!playingRequest && external) return SystemMedia.next()
        if (current?.source == MusicSource.APPLE && AppleWebPlayer.stationActive) return AppleWebPlayer.command("next")
        if (advanceRequest()) return
        val q = queue
        if (q.isEmpty() || requestOrigin == RequestOrigin.IDLE) {
            if (playingRequest) stop(clearResume = false)
            return
        }
        if (playingRequest && repeatQueueTrack()) {
            playIndex(index)
            return
        }
        // 电台按顺序往下放；放到最后一首时先要几首新的再切
        if (radio != null) {
            if (index + 1 < q.size) playIndex(index + 1)
            else {
                val gen = generation
                extendRadio { if (gen == generation) playIndex(index + 1) }
            }
            return
        }
        if (q.getOrNull(index)?.let(Fanqie::owns) == true) {
            if (index < q.lastIndex) playIndex(index + 1) else stop(clearResume = false)
        } else playIndex(if (shuffle && q.size > 1) pickRandom(q.size) else index + 1)
    }

    @Synchronized internal fun playRequest(request: BilibiliRequests.Request) {
        if (listening || !BilibiliRequests.remove(request)) return
        startRequest(request)
    }

    private fun startRequest(request: BilibiliRequests.Request) {
        val origin = requestOrigin ?: run {
            saveResume()
            if (active && index in queue.indices) RequestOrigin.PLAYLIST else RequestOrigin.IDLE
        }
        activeRequest = ActiveRequest(request, origin)
        startTrack(request.track)
    }

    private fun advanceRequest(): Boolean {
        val request = BilibiliRequests.poll() ?: return false
        startRequest(request)
        return true
    }

    private fun repeatQueueTrack(): Boolean {
        val track = queue.getOrNull(index) ?: return false
        return if (Fanqie.owns(track)) Fanqie.repeatChapter else repeatOne
    }

    @Synchronized internal fun tickRequests() {
        val first = BilibiliRequests.first()
        if (!active && !playingRequest) {
            if (first != null && BilibiliRequests.autoQueue && !listening && !external) advanceRequest()
            return
        }
        if (state != State.PLAYING && state != State.PAUSED) return
        if (prefetchedRequest !== first) {
            prefetchedRequest = first
            schedulePrefetch(generation)
        }
    }

    @Synchronized fun prev() {
        if (listening) return
        if (external) return SystemMedia.prev()
        if (current?.source == MusicSource.APPLE && AppleWebPlayer.stationActive) return AppleWebPlayer.command("previous")
        if (positionMs > 3000) {
            seek(0)
            return
        }
        if (index == 0 && current?.let(Fanqie::owns) == true) seek(0) else playIndex(index - 1)
    }

    private fun pickRandom(size: Int): Int {
        var r: Int
        do { r = random.nextInt(size) } while (r == index)
        return r
    }

    @Synchronized fun togglePause() {
        if (listening) return com.Lilith.FMusic.fancy.rooms.ListeningAudio.toggle()
        if (external) return SystemMedia.togglePause()
        togglePersonalPause()
    }

    private fun togglePersonalPause() {
        val track = current
        if(state==State.ERROR && track!=null && Fanqie.owns(track)){
            startTrack(track)
            return
        }
        if (track?.source == MusicSource.APPLE) {
            when (state) {
                State.PLAYING -> if (AppleWebPlayer.tryCommand("pause", null)) {
                    pausedAtMs = positionMs
                    state = State.PAUSED
                    saveResume()
                }
                State.PAUSED -> if (appleAttached) AppleWebPlayer.command("play")
                    else {
                        val at = pausedAtMs
                        startTrack(track, { at })
                    }
                State.ERROR -> startTrack(track)
                else -> Unit
            }
            return
        }
        when (state) {
            State.PLAYING -> {
                pausedAtMs = positionMs
                state = State.PAUSED
                line?.stop()
            }
            State.PAUSED -> {
                val l = line
                if (l != null) {
                    // 声卡输出只是停住了，接着放就行；解码线程看到状态变回 PLAYING 会继续写数据
                    l.start()
                    positionSampledAt = System.nanoTime()
                    state = State.PLAYING
                } else if (audio != null) {
                    state = State.LOADING
                    seekLocal(pausedAtMs)
                } else {
                    // 续播恢复出来的暂停状态：音频还没下载，按保存的位置重新加载后再出声
                    val track = current ?: return
                    val at = pausedAtMs
                    val gen = ++generation
                    state = State.LOADING
                    message = "Loading…"
                    currentQuality = null
                    fromCache = false
                    // 定时结束停在尚未加载的下一章时，等测得时长再计算片头。
                    val startAt: (() -> Long)? = if (Fanqie.owns(track) && at == 0L) null else ({ at })
                    loader.execute { load(gen, track, qualityFor(track), startAt, false) }
                }
            }
            else -> {}
        }
        saveResume()
    }

    fun seek(ms: Long) {
        if (listening) return
        if (external) return SystemMedia.seek(ms)
        if (current?.source == MusicSource.APPLE) {
            val target = ms.coerceIn(0L, durationMs)
            if (appleAttached) AppleWebPlayer.command("seek", target / 1000.0)
            else if (state == State.PAUSED) {
                pausedAtMs = target
                saveResume()
            }
            return
        }
        if (audio == null) return
        seekLocal(ms)
    }

    @Synchronized private fun seekLocal(ms: Long) {
        val bytes = audio ?: return
        val target = ms.coerceIn(0L, max(0L, durationMs - 500))
        // 暂停时拖动：停在新位置，仍保持暂停
        if (state == State.PAUSED) pausedAtMs = target
        val gen = ++generation
        stopLine()
        startDecode(gen, bytes, target)
        saveResume()
    }

    /** 用户主动停止：清掉续播记录，下次进游戏不恢复 */
    @Synchronized fun stop() = stop(clearResume = true)

    /** [clearResume] = false：不是用户主动停止（关闭模块等），保留续播记录 */
    @Synchronized fun stop(clearResume: Boolean) {
        if (!clearResume) saveResumeNow() else ResumeStore.clear()
        ++generation
        if (current?.source == MusicSource.APPLE) AppleWebPlayer.command("stop")
        appleAttached = false
        applePendingStart = null
        applePendingPause = false
        stopLine()
        audio = null
        current = null
        Fanqie.trackChanged(null)
        activeRequest = null
        prefetchedRequest = null
        currentQuality = null
        fromCache = false
        state = State.STOPPED
        message = ""
        prepared = null
        prefetchRequest = null
    }

    @Synchronized internal fun acceptAppleState(
        track: NeteaseTrack, position: Long, playing: Boolean, stationQueue: List<NeteaseTrack>?,
        receivedAt: Long, seekSequence: Long,
    ) {
        val sameTrack = current?.key == track.key
        if (!sameTrack) {
            ++generation
            stopLine()
            audio = null
            currentQuality = null
            fromCache = false
            activeRequest = null
        }
        if (stationQueue != null || !sameTrack) {
            val candidates = stationQueue?.takeIf { it.isNotEmpty() } ?: queue
            val found = candidates.indexOfFirst { it.key == track.key }
            queue = if (found >= 0) candidates else listOf(track)
            index = found.coerceAtLeast(0)
            if (!sameTrack) radio = null
        }
        current = track
        appleAttached = true
        appleClock = appleClock.report(position, receivedAt, seekSequence, sameTrack && state == State.PLAYING && playing)
        pausedAtMs = position
        state = if (playing) State.PLAYING else State.PAUSED
        message = ""
        applePendingStart?.let { AppleWebPlayer.command("seek", it().coerceIn(0L, track.durationMs) / 1000.0) }
        if (applePendingPause) AppleWebPlayer.command("pause")
        applePendingStart = null
        applePendingPause = false
    }

    @Synchronized internal fun clearAppleState(reason: String = "") {
        if (current?.source != MusicSource.APPLE) return
        appleAttached = false
        applePendingStart = null
        applePendingPause = false
        if (reason.isEmpty()) {
            stop(clearResume = false)
        } else {
            state = State.ERROR
            message = reason
        }
    }

    @Synchronized internal fun finishAppleTrack() {
        if (current?.source != MusicSource.APPLE) return
        if (!playingRequest && repeatOne) {
            if (!advanceRequest()) playIndex(index)
        } else next()
    }

    /**
     * 进游戏时恢复上次的队列、曲目和进度：保持暂停在原处，按播放才真正开始下载和出声。
     * 队列 / 进度来自 [ResumeStore]，返回 false 表示当前播放器已经有东西在放、不覆盖。
     */
    @Synchronized fun restoreSession(session: ResumeStore.Session): Boolean {
        if (state != State.STOPPED && state != State.ERROR) return false
        val tracks = session.tracks
        val restoredIndex = session.index
        if (tracks.isEmpty() || restoredIndex !in tracks.indices) return false
        ++generation
        stopLine()
        audio = null
        prepared = null
        prefetchRequest = null
        activeRequest = null
        queue = tracks
        reorderedPlaylist = null
        radio = null
        index = restoredIndex
        current = tracks[restoredIndex]
        currentQuality = null
        fromCache = false
        val duration = tracks[restoredIndex].durationMs
        pausedAtMs = if (duration > 0) session.positionMs.coerceIn(0L, max(0L, duration - 1000))
            else session.positionMs.coerceAtLeast(0L)
        state = State.PAUSED
        message = ""
        ResumeStore.adopt(tracks)
        return true
    }

    // ---------------------------------------------------------------- 加载 / 解码

    private fun load(gen: Int, track: NeteaseTrack, requestedQuality: AudioQuality,
                     startAt: (() -> Long)? = null, paused: Boolean = false, recovering: Boolean = false) {
        try {
            if (gen != generation) return
            val active = { gen == generation }
            val fetched = takePrepared(gen, track) ?: fetch(track, requestedQuality, active)
            if (gen != generation) return
            if (fetched == null) return fail(gen, loadFailureMessage(track))
            val url = fetched.info
            if (playingRequest && (url.trialOnly || url.replaced)) return fail(gen, "The requested full version is unavailable")
            val bytes = fetched.bytes
            val actualQuality = fetched.actualQuality
            synchronized(this) {
                if (gen != generation) return
                currentQuality = actualQuality
                fromCache = fetched.fromCache
                if (Fanqie.owns(track)) FanqieVoices.applyVoice(track,fetched.fallbackVoice)
                if (fetched.measuredDuration > 0) track.durationMs = fetched.measuredDuration
                chapterFile = fetched.chapterFile
                retryCachedChapter = fetched.chapterFile != null && !recovering
                audio = bytes
                message = when {
                    Fanqie.owns(track) -> ""
                    url.trialOnly -> "Preview only: membership is needed for the full song"
                    url.replaced -> "The original was unavailable, playing another version"
                    actualQuality.ordinal < requestedQuality.ordinal -> "Requested quality unavailable; playing a lower quality"
                    else -> ""
                }
                trackGain = if (normalize) fetched.measuredGain ?: loudnessGain(url) else 1f
                FancyLogger.info("Audio analysis: source={} cloud={} durationMs={} localGain={} appliedGain={} prefetched={}",
                    track.source.key, track.cloud, fetched.measuredDuration, fetched.measuredGain != null, trackGain, fetched.prefetched)
                val start = (startAt?.invoke() ?: Fanqie.skipMs(track,"intro")).coerceIn(0L, max(0L, track.durationMs - 1000))
                if (paused) {
                    pausedAtMs = start
                    state = State.PAUSED
                }
                startDecode(gen, bytes, start)
            }
        } catch (_: java.util.concurrent.CancellationException) {
        } catch (e: Throwable) {
            // 包括 NoClassDefFoundError 之类的 Error：不接住的话线程会悄悄退出，界面一直停在"加载中"
            if (track.source == MusicSource.NETEASE) {
                FancyLogger.warn("Music load failed: {}", e.javaClass.simpleName)
                fail(gen, if (e is SourceAccessException) e.message.orEmpty() else "Load failed: " + describe(e))
            } else {
                FancyLogger.warn("Source {} load failed: {}", track.source.key, e.javaClass.simpleName)
                fail(gen, if (e is SourceAccessException) e.message.orEmpty() else "Playback request failed. Check your connection or log in again.")
            }
        }
    }

    /** 下载 / 缓存命中之后的成品：解码线程不关心它是刚下的还是预取好的 */
    private data class Fetched(
        val info: NeteaseApi.SongUrl,
        val bytes: ByteArray,
        val actualQuality: AudioQuality,
        val measuredDuration: Long,
        val measuredGain: Float?,
        val fromCache: Boolean,
        val prefetched: Boolean,
        val fallbackVoice: String? = null,
        val chapterFile: java.io.File? = null,
    )

    /**
     * 解析播放地址 → 读磁盘缓存 / 下载 → 判定实际音质 → 写缓存 → 量时长和响度。
     * 正常播放和下一首预取共用这一条链路，所以预取好的音频和现下的完全一样。
     */
    private fun fetch(track: NeteaseTrack, requestedQuality: AudioQuality, active: () -> Boolean, background: Boolean = false): Fetched? {
        if (Fanqie.owns(track)) {
            val chapter = FanqieAudio.audio(track, active, background) ?: return null
            return Fetched(NeteaseApi.SongUrl(track.nativeId, false), chapter.bytes, AudioQuality.STANDARD,
                chapter.duration, null, chapter.fromCache, false, chapter.fallbackVoice, chapter.file)
        }
        if (track.source == MusicSource.APPLE) return null
        val cache = if (requestedQuality.cacheEnabled) MusicCache.access() else null
        val identity = cacheIdentity(track)
        val cached = if (cache != null) cache.read(identity, requestedQuality, active) else null
        if (!active()) return null
        val kugou = if (cached == null && track.source == MusicSource.KUGOU) KugouMusicSource.loadAudio(track, requestedQuality, active) else null
        val url = cached?.info ?: when (track.source) {
            MusicSource.KUGOU -> kugou?.info
            MusicSource.NETEASE -> NeteaseApi.songUrl(track, neteaseQuality, active)
            else -> MusicSources.api(track.source).songUrl(track, requestedQuality, active)
        }
        if (!active()) return null
        if (url == null) throw SourceAccessException(loadFailureMessage(track))
        val bytes = cached?.bytes ?: kugou?.bytes ?: when (track.source) {
            MusicSource.NETEASE -> NeteaseApi.request(url.url, maxBytes = AudioCache.MAX_AUDIO_BYTES, active = active)
            MusicSource.QQ -> SourceHttp.bytes(url.url, "https://y.qq.com/", AudioCache.MAX_AUDIO_BYTES, active)
            else -> SourceHttp.bytes(url.url, "https://m.kugou.com/", AudioCache.MAX_AUDIO_BYTES, active)
        }
        if (!active()) return null
        if (bytes == null || bytes.isEmpty() || (!track.cloud && bytes.size < 10_000)) {
            throw SourceAccessException(emptyAudioMessage(track))
        }
        val actualQuality = when {
            Mp3Probe.kind(bytes) == "flac" -> AudioQuality.LOSSLESS
            url.quality == AudioQuality.LOSSLESS -> AudioQuality.STANDARD
            else -> url.quality
        }
        val info = NeteaseApi.SongUrl(url.url, url.trialOnly, url.gainDb, url.peak, url.replaced, actualQuality)
        if (cached == null && cache != null) cache.write(identity, info, bytes, active)
        if (!active()) return null
        // 云盘列表给的时长单位不可靠，用压缩音频自己算一遍才能拖进度
        val measuredDuration = if (track.cloud) AudioAnalysis.duration(bytes) { active() } else 0L
        val measuredGain = if (normalize) AudioAnalysis.gain(bytes) { active() } else null
        if (!active()) return null
        return Fetched(info, bytes, actualQuality, measuredDuration, measuredGain, fromCache = cached != null, prefetched = false)
    }

    private fun loadFailureMessage(track: NeteaseTrack): String =
        if (track.source == MusicSource.NETEASE) "Unable to get playback URL"
        else if (NativeAccounts.get(track.source) != null) "No playable MP3. Your login may have expired, or this song is restricted by membership or region."
        else "No guest MP3 available. Login, payment or regional restrictions may apply."

    private fun emptyAudioMessage(track: NeteaseTrack): String =
        if (track.source != MusicSource.NETEASE) "Unable to download this guest MP3. Try another song."
        else if (NeteaseApi.loggedIn) "You don't have permission to play this song" else "Log in to play (VIP songs require membership)"

    private fun cacheIdentity(track: NeteaseTrack): String {
        val account = if (track.source == MusicSource.NETEASE) NeteaseApi.audioCacheScope()
            else NativeAccounts.get(track.source)?.let { "${it.userId}:${it.concept}" } ?: "guest"
        // 网易云六档音质共用一个入口，缓存也要按档位分开（否则 Hi-Res 会静默复用普通的无损缓存）
        val tier = if (track.source == MusicSource.NETEASE) ":netease:${neteaseQuality.key}" else ""
        return "${track.key}:${track.mediaId}:${track.cloud}:${track.cloudId}:$account$tier"
    }

    /** 失败跳过独立计时，不占用加载线程；旧请求不能切掉用户新选的歌。 */
    @Synchronized private fun fail(gen: Int, msg: String) {
        if (gen != generation) return
        state = State.ERROR
        message = msg
        current?.let {
            if(Fanqie.owns(it) && FanqieVoices.edition(it)!=it.albumId){
                message="Episode unavailable. Press play to retry or change voice."
                return
            }
        }
        if (playingRequest) {
            val failedGeneration = ++generation
            failureTimer.schedule({
                synchronized(this) {
                    if (failedGeneration == generation && state == State.ERROR) {
                        skipNotice = System.nanoTime()
                        next()
                    }
                }
            }, 2, java.util.concurrent.TimeUnit.SECONDS)
            return
        }
        current?.let { failedTracks.add(it.key) }
        if (failedTracks.size >= 10 || queue.none { it.key !in failedTracks }) {
            message = msg + " · " + "Auto-skip stopped after repeated playback failures."
            return
        }
        failureTimer.schedule({
            synchronized(this) {
                if (gen == generation && state == State.ERROR && failedTracks.size < 10) {
                    val candidates = queue.indices.filter { queue[it].key !in failedTracks }
                    if (candidates.isNotEmpty()) {
                        val next = if (current?.let(Fanqie::owns) == true)
                            candidates.firstOrNull { it > index } ?: return@schedule
                            else if (shuffle) candidates[random.nextInt(candidates.size)]
                            else candidates.firstOrNull { it > index } ?: candidates.first()
                        skipNotice = System.nanoTime()
                        playIndexInternal(next)
                    }
                }
            }
        }, 3, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun describe(e: Throwable): String {
        val m = e.message?.take(60)
        return e.javaClass.simpleName + if (m.isNullOrBlank()) "" else ": $m"
    }

    /**
     * 打开声卡输出。默认设备打不开时（被别的程序独占、格式不支持等），
     * 依次试系统里其它能输出这个格式的设备。
     */
    /** 测试用：-Dfancymusic.openal=true 时电脑上也用游戏的 OpenAL 放歌 */
    private val forceOpenAl = FancyMusic.flagEnabled("openal")
    private var loggedOutput = ""

    /** 这次该先试游戏的 OpenAL 吗 */
    private fun preferGameAudio(): Boolean = when (outputMode) {
        OUTPUT_JAVA_SOUND -> false
        OUTPUT_GAME -> true
        OUTPUT_DIRECTSOUND, OUTPUT_WASAPI, OUTPUT_ASIO, OUTPUT_NATIVE -> false
        // 安卓上 Java Sound 是模拟出来的，放歌会掉帧；电脑上 Java Sound 不占游戏的声音通道，更稳
        else -> forceOpenAl || AndroidRuntime.detected || !AudioOutput.javaSoundNative
    }

    /**
     * 打开声音输出：按 [outputMode] 先试游戏的 OpenAL 或 Java Sound，打不开再换另一个。
     */
    private fun openOutput(format: AudioFormat, bufferBytes: Int): AudioOutput {
        if (preferGameAudio()) platformOutput(format)?.let { return it }
        if (outputMode in OUTPUT_DIRECTSOUND..OUTPUT_NATIVE) {
            if (JniAudioLibrary.available || outputMode == OUTPUT_ASIO || outputMode == OUTPUT_NATIVE) {
                return openNativePcmOutput(outputMode, outputDeviceKey, format.sampleRate.toInt(), format.channels, audioBufferMs)
                    .also { logOutput("Native callback / ${NativeAudioDevices.backendLabel(outputMode)}") }
            }
            if (NativeAudioDevices.available || outputMode == OUTPUT_WASAPI) {
                return openNativePcmOutput(outputMode, outputDeviceKey, format.sampleRate.toInt(), format.channels, audioBufferMs)
                    .also { logOutput("OpenAL Soft / ${NativeAudioDevices.backendLabel(outputMode)}") }
            }
            return JavaSoundOutput(openLine(format, bufferBytes)).also {
                logOutput("Java Sound / DirectSound")
            }
        }
        return try {
            JavaSoundOutput(openLine(format, bufferBytes)).also { logOutput("Java Sound") }
        } catch (e: Throwable) {
            platformOutput(format) ?: throw e
        }
    }

    /**
     * 声音系统重启后重新打开输出。游戏要一会儿才能把声音系统开回来，最多等几秒；
     * 原来用的是游戏的 OpenAL 就继续等它，等不到再按平常的顺序打开。
     */
    private fun reopenOutput(gen: Int, old: AudioOutput, rate: Int, channels: Int): AudioOutput? {
        // Java Sound 线路卡住（换了默认设备，#55）：不用等游戏的声音系统，直接按平常的顺序在新的默认设备上重开
        val javaSound = old is JavaSoundOutput || old is NativeAudioOutput || old is JniCallbackOutput
        FancyLogger.info(if (javaSound) "Fancy Music: audio device changed, reopening output" else "Fancy Music: game audio restarted, reopening output")
        try { old.close() } catch (_: Exception) {}
        val format = AudioFormat(rate.toFloat(), 16, channels, true, false)
        var out: AudioOutput? = null
        if (!javaSound) {
            val deadline = System.currentTimeMillis() + 5000L
            while (out == null && gen == generation && System.currentTimeMillis() < deadline) {
                out = platformOutput(format)
                if (out == null) Thread.sleep(100)
            }
        }
        if (gen != generation) {
            try { out?.close() } catch (_: Exception) {}
            return null
        }
        // 重开时用和 decodeLoop 一样的缓冲（缓冲长度是设置项，默认 1 秒，见「音频缓冲」）
        if (out == null) out = openOutput(format, bufferBytes(format))
        try {
            if (publishOutput(gen, out)) return out
        } catch (failure: Throwable) {
            try { out.close() } catch (cleanup: Exception) { failure.addSuppressed(cleanup) }
            throw failure
        }
        out.close()
        return null
    }

    @Synchronized private fun publishOutput(gen: Int, out: AudioOutput): Boolean {
        if (gen != generation) return false
        if (state != State.PAUSED) out.start()
        positionMicrosAt = 0L
        positionSampledAt = System.nanoTime()
        line = out
        if (state != State.PAUSED) state = State.PLAYING
        return true
    }

    private fun platformOutput(format: AudioFormat): AudioOutput? = try {
        com.Lilith.FMusic.fancy.FancyMusic.instance.platform.openAudioOutput(format.sampleRate.toInt(), format.channels)
            ?.also { logOutput("game OpenAL") }
    } catch (e: Throwable) {
        FancyLogger.warn("Game audio output failed: {}", e.toString())
        null
    }

    private fun logOutput(name: String) {
        if (loggedOutput == name) return
        loggedOutput = name
        FancyLogger.info("Fancy Music: playing through {}", name)
    }

    private fun openLine(format: AudioFormat, bufferBytes: Int): SourceDataLine {
        var last: Throwable? = null
        val requestedMode = outputMode
        val requiredBackend = when (requestedMode) {
            OUTPUT_DIRECTSOUND -> AudioBackend.DIRECTSOUND
            OUTPUT_WASAPI -> AudioBackend.WASAPI
            else -> null
        }
        val info = DataLine.Info(SourceDataLine::class.java, format)
        val devices = AudioOutputDevices.all()
        val selected = AudioOutputDevices.selected(outputDeviceKey)
            ?.takeIf { AudioOutputDevices.supportsMode(it, requestedMode) }
        val candidates = ArrayList<AudioOutputDevice>()
        selected?.let { candidates += it }
        if (requiredBackend != null) {
            candidates += devices.filter { it.backend == requiredBackend && it.key != selected?.key }
            if (candidates.isEmpty()) {
                val name = if (requiredBackend == AudioBackend.DIRECTSOUND) "DirectSound" else "WASAPI"
                throw IllegalStateException("No $name output device is available")
            }
        } else {
            if (selected == null) {
                try {
                    val line = AudioSystem.getSourceDataLine(format)
                    openLine(line, format, bufferBytes)
                    return line
                } catch (e: Throwable) {
                    last = e
                    FancyLogger.warn("Default audio line failed: {}", e.toString())
                }
            }
            candidates += devices.filter { it.key != selected?.key }
        }
        for (device in candidates) {
            try {
                val mixer = AudioSystem.getMixer(device.info)
                if (!mixer.isLineSupported(info)) continue
                val line = mixer.getLine(info) as SourceDataLine
                openLine(line, format, bufferBytes)
                FancyLogger.info("Using audio device: {}", device.label)
                return line
            } catch (e: Throwable) {
                last = e
            }
        }
        throw last ?: IllegalStateException("No audio output device available")
    }

    private fun openLine(line: SourceDataLine, format: AudioFormat, bufferBytes: Int) {
        try {
            line.open(format, bufferBytes)
        } catch (_: Exception) {
            line.open(format)
        }
    }

    /** 音量均衡（设置里开关）：按音源给的响度把每首歌调到差不多响 */
    @Volatile var normalize = true
    /** 这首歌要乘的倍数（1 = 原样） */
    @Volatile private var trackGain = 1f

    private fun loudnessGain(url: NeteaseApi.SongUrl): Float {
        if (!normalize || url.gainDb == 0f) return 1f
        var gain = Math.pow(10.0, url.gainDb / 20.0).toFloat()
        // 有峰值就别把峰值推过 1（会破音）
        if (url.peak > 0f) gain = minOf(gain, 0.98f / url.peak)
        return gain.coerceIn(0.25f, 2f)
    }

    private fun startDecode(gen: Int, bytes: ByteArray, startMs: Long) {
        Thread({ decodeLoop(gen, bytes, startMs) }, "FancyMusic-MusicDecode").apply {
            isDaemon = true
            start()
        }
    }

    /** Only failures inside the decoder may invalidate a chapter, never output or DSP errors. */
    private class DecodeFailure(cause: Exception) : Exception(cause)

    private inline fun <T> decodeFrame(block: () -> T): T = try {
        block()
    } catch (cancelled: java.util.concurrent.CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        throw DecodeFailure(e)
    }

    @Synchronized private fun recoverChapter(gen: Int, bytes: ByteArray, startMs: Long): Boolean {
        if (gen != generation || audio !== bytes) return false
        val file = chapterFile ?: return false
        val track = current?.takeIf(Fanqie::owns) ?: return false
        val retry = retryCachedChapter
        val paused = state == State.PAUSED
        val at = max(startMs, positionMs)
        val nextGen = if (retry) ++generation else generation
        audio = null
        line = null // decodeLoop closes its own output in finally.
        if (retry) {
            state = State.LOADING
            message = "Damaged cache. Reloading…"
            prepared = null
            prefetchRequest = null
        }
        loader.execute {
            try {
                ChapterCache.discard(file, bytes)
                if (retry && nextGen == generation)
                    load(nextGen, track, qualityFor(track), { at }, paused, recovering = true)
            } catch (e: Exception) {
                FancyLogger.warn("Failed to discard damaged chapter", e)
                if (retry) fail(nextGen, "Could not clear the damaged chapter cache.")
            }
        }
        return retry
    }

    private fun decodeLoop(gen: Int, bytes: ByteArray, startMs: Long) {
        var out: AudioOutput? = null
        var finished = false
        var source: AudioDecoder? = null
        try {
            val started = decodeFrame { AudioDecoder.start(bytes, startMs) { gen == generation } }
            val decoder = started.decoder
            source = decoder
            val skipped = started.skippedMs
            val first = started.first ?: run {
                if (!recoverChapter(gen, bytes, startMs)) fail(gen, "No decodable audio was found.")
                return
            }
            val (trackKey, gain) = synchronized(this) {
                if (gen != generation) return
                seekBaseMs = skipped.toLong()
                clearBeats()
                clearAnchors()
                EnvironmentAudio.reset()
                current?.key to (trackGain.takeIf { it.isFinite() } ?: 1f)
            }
            var decodedMs = skipped
            // 变速变调：写进声卡的每一块都记一笔"声卡时间 ↔ 歌曲时间"，进度按它算
            val endAt=current?.let { track ->
                val tail=Fanqie.skipMs(track,"outro")
                if(tail>0 && startMs<track.durationMs-tail)track.durationMs-tail else Long.MAX_VALUE
            } ?: Long.MAX_VALUE
            var stretcher: SoundStretcher? = null
            var stretchTune: SoundTuning.Effective? = null
            var equalizer: Equalizer? = null
            val limiter = SoftLimiter()
            var processed = FloatArray(0)
            var data = ByteArray(0)
            var outUs = 0L
            var songOutMs = skipped.toDouble()
            var lowPass = 0f
            var avgEnergy = 0f
            var lastBeatMs = -1000f

            var appliedVolume = -1f
            var prefetchScheduled = false
            var pending: AudioDecoder.Frame? = first
            while (gen == generation) {
                val input = if (decodedMs >= endAt) null else pending ?: decodeFrame { decoder.read() }
                pending = null
                val requested = SoundTuning.effective(trackKey)
                val oldStretch = stretcher
                val tail = oldStretch != null && (input == null || requested.bypass)
                if (input == null && !tail) {
                    finished = true
                    break
                }
                val frame = if (tail && oldStretch != null) {
                    pending = input
                    stretcher = null
                    val pcm = oldStretch.finish()
                    AudioDecoder.Frame(pcm, oldStretch.lastLength, first.rate, first.channels)
                } else checkNotNull(input)
                check(frame.rate == first.rate && frame.channels == first.channels) { "PCM format changed during playback" }
                if (out == null) {
                    val format = AudioFormat(frame.rate.toFloat(), 16, frame.channels, true, false)
                    // 缓冲长度来自设置「音频缓冲」。默认 1 秒：解码线程一旦被 GC 或游戏线程挤一下
                    // （单机下客户端和内置服务器共用一个 JVM），声卡就会 underrun，
                    // 听感就是"播放卡一下 / 爆音"。音乐不需要低延迟，缓冲给足更稳。
                    out = openOutput(format, bufferBytes(format))
                    if (!publishOutput(gen, out)) return
                }
                // 暂停：不再往声卡写数据，原地等待。
                // （Java Sound 在输出停止时被写数据会自动重新开始或直接返回，
                //   不这样等的话会一口气把整首歌"读完"，然后误以为放完了跳下一首）
                while (state == State.PAUSED && gen == generation) {
                    Thread.sleep(15)
                }
                if (gen != generation) break
                val outputVolume = MusicPlayer.outputVolume
                if (outputVolume != appliedVolume) {
                    out.setVolume(outputVolume)
                    appliedVolume = outputVolume
                }
                val len = frame.length
                val pcm = frame.samples

                // 鼓点：低频（底鼓）能量比最近一秒的平均值突然高出很多
                val frameMs = if (tail) 0f else frame.durationMs
                val ch = frame.channels.coerceAtLeast(1)
                var energy = 0f
                var k = 0
                while (k + ch - 1 < len) {
                    var mono = 0f
                    for (c in 0 until ch) mono += pcm[k + c].toFloat()
                    mono /= ch * 32768f
                    lowPass += (mono - lowPass) * 0.04f
                    energy += lowPass * lowPass
                    k += ch
                }
                energy /= (len / ch).coerceAtLeast(1)
                if (!tail && avgEnergy > 0f && energy > avgEnergy * 1.7f && energy > 2e-4f && decodedMs - lastBeatMs > 170f) {
                    val strength = ((energy / avgEnergy - 1.7f) / 2f + 0.45f).coerceIn(0f, 1f)
                    synchronized(beats) {
                        beats.addLast(Beat(decodedMs.toLong(), strength))
                        while (beats.size > 48) beats.removeFirst()
                    }
                    lastBeatMs = decodedMs
                }
                avgEnergy = if (avgEnergy == 0f) energy else avgEnergy + (energy - avgEnergy) * (frameMs / 1000f).coerceAtMost(1f)
                decodedMs += frameMs
                val tune = if (tail) checkNotNull(stretchTune) else requested
                var outPcm = pcm
                var outLen = len
                if (tail) {
                    stretchTune = null
                } else if (tune.bypass) {
                    songOutMs = (decodedMs - frameMs).toDouble()
                } else {
                    val st = stretcher ?: SoundStretcher(ch, frame.rate).also { stretcher = it }
                    stretchTune = tune
                    st.speed = tune.speed
                    st.pitch = tune.pitch
                    outPcm = st.process(pcm, len)
                    outLen = st.lastLength
                }
                if (outLen == 0) continue
                val outFrames = outLen / ch
                val outMs = outFrames * 1000f / frame.rate
                val chunkSongMs = songOutMs
                synchronized(this) {
                    if (gen != generation) return
                    anchor(outUs, chunkSongMs, tune.speed)
                }
                outUs += outFrames * 1_000_000L / frame.rate
                songOutMs += outMs * tune.speed
                // 变速变调之后用浮点处理增益、均衡与混响，写入声卡时才量化为 16 位。
                if (processed.size < outLen) processed = FloatArray(outLen)
                for (i in 0 until outLen) processed[i] = outPcm[i] * gain
                // 均衡器：关着就不经过（再开时滤波器从静止开始）
                val eqGains = tune.eq
                if (eqGains == null) equalizer = null
                else (equalizer ?: Equalizer(ch, frame.rate).also { equalizer = it }).process(processed, outLen, eqGains)
                val environmentApplied = EnvironmentAudio.process(processed, outLen, ch, frame.rate, outMs)
                if (gain > 1f || eqGains != null || environmentApplied) limiter.process(processed, outLen, ch, frame.rate)
                else limiter.reset()
                val byteCount = outLen * 2
                if (data.size < byteCount) data = ByteArray(byteCount)
                val fade = fadeMs
                val trackEnd = durationMs
                for (i in 0 until outLen) {
                    val envelope = if (fade == 0) 1f else {
                        val elapsed = outUs / 1000.0 - outMs + (i / ch) * 1000.0 / frame.rate
                        val ending = if (trackEnd > 0) ((trackEnd - chunkSongMs - (i / ch) * tune.speed * 1000.0 / frame.rate) / fade) else 1.0
                        minOf(elapsed / fade, ending).coerceIn(0.0, 1.0).toFloat()
                    }
                    val v = (processed[i] * envelope).toInt()
                    data[i * 2] = (v and 0xFF).toByte()
                    data[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                }
                try {
                    out.write(data, 0, byteCount)
                } catch (e: Throwable) {
                    if (!out.lost || gen != generation) throw e
                    // 游戏重启了声音系统：换一个新的输出，从这一块接着放（缓冲里没放完的零点几秒丢掉）
                    val reopened = reopenOutput(gen, out, frame.rate, frame.channels) ?: throw e
                    out = reopened
                    synchronized(this) {
                        if (gen != generation) return
                        seekBaseMs = chunkSongMs.toLong()
                        clearAnchors()
                        anchor(0L, chunkSongMs, tune.speed)
                    }
                    outUs = outFrames * 1_000_000L / frame.rate
                    appliedVolume = -1f
                    if (reopened.lost) throw e
                    reopened.setVolume(outputVolume)
                    appliedVolume = outputVolume
                    reopened.write(data, 0, byteCount)
                }
                // 顺便把声卡的实际播放位置记下来给渲染线程用（见 positionMs 的说明）：
                // 只有解码线程碰声卡，渲染线程永远不会被阻塞的 write() 挡住。
                sampleOutput(gen, out, out.positionMicros)
                // 已经放出去 5 秒：在后台准备下一首，切歌时直接用（只在内存里，失败就当没预取）
                if (!prefetchScheduled && decodedMs - skipped >= 5_000f) {
                    prefetchScheduled = true
                    schedulePrefetch(gen)
                }
            }
            if (finished && gen == generation) {
                // 最后一点正在放的时候声音系统重启了：就当放完了
                val tailOutput = out
                if (tailOutput != null) {
                    try { tailOutput.drain { sampleOutput(gen, tailOutput, it) } }
                    catch (e: Throwable) { if (!tailOutput.lost) throw e }
                }
                while (state == State.PAUSED && gen == generation) Thread.sleep(15)
                synchronized(this) { if (gen == generation) failedTracks.clear() }
            }
        } catch (e: Throwable) {
            finished = false
            val error = if (e is DecodeFailure) e.cause ?: e else e
            FancyLogger.warn("Music decode failed: {}", error.toString())
            if (gen == generation) {
                if (e is DecodeFailure && recoverChapter(gen, bytes, startMs)) return
                fail(gen, "Playback failed: " + describe(error))
            }
        } finally {
            try { source?.close() } catch (_: Exception) {}
            synchronized(this) { if (line === out) line = null }
            try { out?.close() } catch (_: Exception) {}
        }
        if (finished) {
            synchronized(this) {
                if (gen != generation || state == State.PAUSED) return
                val book = !playingRequest && current?.let(Fanqie::owns) == true
                if (book && Fanqie.pauseAtEnd()) {
                    if (index == queue.lastIndex) return stop(clearResume = false)
                    // Defer loading until resume so a failed download cannot auto-skip the sleep pause.
                    ++generation
                    audio = null
                    prefetchRequest = null
                    index++
                    current = queue[index]
                    Fanqie.trackChanged(current)
                    currentQuality = null
                    fromCache = false
                    pausedAtMs = 0L
                    state = State.PAUSED
                    message = ""
                    saveResume()
                    runCatching { FanqieShelf.checkpoint(allowStart = true) }
                        .onFailure { FancyLogger.warn("Fanqie save failed", it) }
                } else if (!playingRequest && (if (book) Fanqie.repeatChapter else repeatOne)) {
                    if (advanceRequest()) return
                    // 复用已下载的音频，从头解码，不重新请求播放地址或下载。
                    seek(current?.let { Fanqie.skipMs(it,"intro") } ?: 0L)
                } else {
                    next()
                }
            }
        }
    }

    @Synchronized private fun sampleOutput(gen: Int, out: AudioOutput, micros: Long) {
        if (gen != generation || line !== out) return
        positionMicrosAt = micros
        positionSampledAt = System.nanoTime()
    }

    private fun stopLine() {
        val l = line
        line = null
        positionMicrosAt = 0L
        positionSampledAt = System.nanoTime()
        try { l?.close() } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- 音质 / 缓冲 / 预取 / 续播

    /** 当前这首歌实际要请求的音质档位（网易云用六档，其它音源用三档） */
    private fun qualityFor(track: NeteaseTrack): AudioQuality =
        if (track.source == MusicSource.NETEASE) neteaseQuality.audioQuality else quality

    /** 预取缓存的键：同一首歌 + 同一档音质才算命中 */
    private fun qualityTag(track: NeteaseTrack): String =
        if (track.source == MusicSource.NETEASE) "netease:${neteaseQuality.key}" else "audio:${quality.key}"

    /** 下一首要放的歌；电台 / 随机 / 单曲循环时不预取（下一首不确定或不需要重新下载） */
    @Synchronized private fun schedulePrefetch(gen: Int) {
        if (gen != generation || !prefetchEnabled) return
        val requestTrack = BilibiliRequests.first()?.track
        val track = requestTrack ?: run {
            if (requestOrigin == RequestOrigin.IDLE) return
            if (playingRequest && repeatQueueTrack()) return@run queue[index]
            if (radio != null) return
            if (current?.let(Fanqie::owns) == true) {
                if (Fanqie.repeatChapter) return
            } else if (shuffle || repeatOne) return
            queue.getOrNull(index + 1) ?: return
        }
        val tag = qualityTag(track)
        val key = "${track.key}|$tag"
        if (prefetchRequest?.key == key) return
        // 已经有一首预取好的也没必要再预取
        prepared?.let { if (it.trackKey == track.key && it.qualityTag == tag) return else prepared = null }
        val request = PrefetchRequest(key)
        prefetchRequest = request
        val requested = qualityFor(track)
        val following = if (requestTrack == null && Fanqie.owns(track))
            queue.getOrNull(index + 2)?.takeIf(Fanqie::owns) else null
        prefetcher.execute {
            val alive = { prefetchRequest === request }
            try {
                val fetched = fetch(track, requested, alive, background = true) ?: return@execute
                synchronized(this) {
                    if (!alive()) return@execute
                    prepared = Prepared(track.key, tag, fetched.copy(prefetched = true), System.currentTimeMillis())
                }
                FancyLogger.info("Prefetched next track ({} KB)", fetched.bytes.size / 1024)
                if (following != null && alive()) FanqieAudio.preload(following, alive)
            } catch (e: Throwable) {
                if (alive()) FancyLogger.info("Prefetch skipped: {}", e.javaClass.simpleName)
            } finally {
                synchronized(this) {
                    if (alive()) prefetchRequest = null
                }
            }
        }
    }

    /** 切歌时：预取的不是这首就取消掉；是这首就留给 [load] 去取用 */
    private fun cancelPrefetchUnless(track: NeteaseTrack) {
        val p = prepared
        if (p != null && (p.trackKey != track.key || p.qualityTag != qualityTag(track))) prepared = null
        val key = prefetchRequest?.key
        if (key != null && key != "${track.key}|${qualityTag(track)}") prefetchRequest = null
    }

    /** 拿走预取好的音频（档位对不上 / 放太久就丢掉）；实际档位偏低也照样用，播放栏显示的是实际音质 */
    @Synchronized private fun takePrepared(gen: Int, track: NeteaseTrack): Fetched? {
        if (gen != generation) return null
        val p = prepared ?: return null
        if (p.trackKey != track.key || p.qualityTag != qualityTag(track)) return null
        prepared = null
        if (prefetchRequest?.key == "${p.trackKey}|${p.qualityTag}") prefetchRequest = null
        if (System.currentTimeMillis() - p.at > PREPARED_MAX_AGE_MS) return null
        return p.audio
    }

    /** 声卡缓冲字节数：按设置里的毫秒数算，夹在 1/5 秒到 2 秒之间 */
    private fun bufferBytes(format: AudioFormat): Int {
        val perSecond = (format.sampleRate.toInt().coerceAtLeast(8000) * format.channels * 2)
        val ms = audioBufferMs.coerceIn(200, 2000)
        return (perSecond.toLong() * ms / 1000L).toInt().coerceIn(perSecond / 5, perSecond * 2)
    }

    /** 定时 / 切歌 / 暂停时把续播进度写进文件（异步） */
    @Synchronized private fun saveResume() {
        if (!ResumeStore.enabled || playingRequest) return
        if (current == null || state == State.STOPPED) return
        val q = queue
        if (index !in q.indices) return
        ResumeStore.save(q, index, positionMs)
    }

    /** 退出游戏时同步写一次，保证最后落盘的是最终进度 */
    @Synchronized fun saveResumeNow() {
        runCatching { FanqieShelf.checkpoint() }.onFailure { FancyLogger.warn("Fanqie save failed", it) }
        runCatching { FanqieShelf.flushShelf() }.onFailure { FancyLogger.warn("Fanqie shelf flush failed", it) }
        if (!ResumeStore.enabled || playingRequest) return
        if (current == null || state == State.STOPPED) return
        val q = queue
        if (index !in q.indices) return
        ResumeStore.save(q, index, positionMs, sync = true)
    }

    /** 播放中每 10 秒调用一次（由模块 tick 驱动） */
    fun checkpointResume() = saveResume()

    const val OUTPUT_AUTO = AudioOutputMode.AUTO
    const val OUTPUT_JAVA_SOUND = AudioOutputMode.JAVA_SOUND
    const val OUTPUT_GAME = AudioOutputMode.GAME
    const val OUTPUT_DIRECTSOUND = AudioOutputMode.DIRECTSOUND
    const val OUTPUT_WASAPI = AudioOutputMode.WASAPI
    const val OUTPUT_ASIO = AudioOutputMode.ASIO
    const val OUTPUT_NATIVE = AudioOutputMode.NATIVE

    /** 预取结果最多留多久（毫秒）：放太久就丢掉，切歌时重新下载 */
    private const val PREPARED_MAX_AGE_MS = 30L * 60 * 1000
}
