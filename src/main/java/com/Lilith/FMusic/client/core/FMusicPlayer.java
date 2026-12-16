package com.Lilith.FMusic.client.core;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.Stack;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import net.minecraft.client.Minecraft;
import net.minecraft.util.StatCollector;

import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.io.CloseMode;
import org.apache.hc.core5.util.Timeout;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.Lilith.FMusic.Config;
import com.Lilith.FMusic.client.core.objs.PlayTaskObj;
import com.Lilith.FMusic.client.core.player.decoder.BuffPack;
import com.Lilith.FMusic.client.core.player.decoder.ForwardPcmDecoder;
import com.Lilith.FMusic.client.core.player.decoder.IDecoder;
import com.Lilith.FMusic.client.core.player.decoder.flac.FlacDecoder;
import com.Lilith.FMusic.client.core.player.decoder.m4a.FragmentedM4ADecoder;
import com.Lilith.FMusic.client.core.player.decoder.m4a.M4ADecoder;
import com.Lilith.FMusic.client.core.player.decoder.m4a.mp4.MP4Container;
import com.Lilith.FMusic.client.core.player.decoder.mp3.Mp3Decoder;
import com.Lilith.FMusic.client.core.player.decoder.ogg.OggDecoder;
import com.Lilith.FMusic.client.network.LocalMediaClient;
import com.Lilith.FMusic.client.pointsong.PointSongAudio;
import com.Lilith.FMusic.codec.PlayHeaders;
import com.Lilith.FMusic.dango.music.AudioOutput;
import com.Lilith.FMusic.server.core.FMusic;

/**
 * Streams server music through an independent PCM output.
 * <p>
 * 线程模型: 连接/解码/入队/清理等播放逻辑只在 fmusic_run 线程执行; 网络包线程
 * (FMLNetworkEvent 处理 PLAY/STOP/POS)、客户端 tick 线程和定时器线程通过本类的公开方法
 * 提交命令。共享状态 (nowTask/tasks/isClose/reload/pendingTime) 统一由 {@link #lock} 保护,
 * 播放线程只持有短临界区, 不会在持锁时做网络连接、解码等耗时操作。
 * <p>
 * 播放线程必须通过局部变量 {@code task} 访问当前任务, 不能直接解引用 {@link #nowTask}:
 * STOP/新 PLAY/退出服务器会在任意时刻把 nowTask 置 null, 直接解引用会抛 NullPointerException
 * (历史 bug: 慢速 connect() 期间收到 STOP, run 线程在任务初始化尾部读取 nowTask.time 崩溃)。
 */
public class FMusicPlayer extends InputStream {

    private static final Logger LOGGER = LogManager.getLogger("FMusic Player");

    private static final long MAX_FRAGMENT_BYTES = 64L * 1024 * 1024;
    private static final long FRAGMENT_TIMEOUT = TimeUnit.SECONDS.toNanos(90);
    private static final RequestConfig AUDIO_REQUEST = RequestConfig.custom()
        .setResponseTimeout(Timeout.ofSeconds(10))
        .setAuthenticationEnabled(false)
        .build();

    /** 外部命令线程与 fmusic_run 线程的共享状态锁 */
    private final Object lock = new Object();
    private final Stack<PlayTaskObj> tasks = new Stack<>();
    private final Semaphore semaphore = new Semaphore(0);

    /** 当前播放任务 (仅 fmusic_run 线程写入/置空, 外部请求停止时为 null); 播放线程只读局部快照 */
    private volatile PlayTaskObj nowTask;
    /** 当前任务的 URL, 仅 fmusic_run 线程访问 (断点续传重连用) */
    private String taskUrl;
    private Map<String, String> taskHeaders = Collections.emptyMap();
    private CloseableHttpResponse response;
    private volatile BufferedInputStream content;
    private Path fragmentFile;
    private volatile boolean isClose = false;
    private volatile boolean reload = false;
    private IDecoder decoder;
    private volatile boolean isPlay = false;
    /** A new POS must reopen the stream once sequential positioning has started. Guarded by lock. */
    private boolean positioning;
    private long local;
    private long contentLength = -1;
    /** 文件总长度 (首次连接记录, 用于断流判断; contentLength 是本次响应的剩余长度, 坐标系不同) */
    private long totalLength = -1;
    private int reconnectCount = 0;
    private int decodeErrorCount = 0;
    private volatile boolean isRun = true;
    private volatile boolean isChat;
    private int chatCount = 0;
    /**
     * 互斥静音: 本模组内置的客户端播放器 (移植自 DangoMusic) 要出声时, 把点歌的声音压到 0。
     * <p>
     * 关键点是**只改增益, 不暂停也不停止**: 点歌是和服务器同步的 (服务端按歌曲时长推进, 歌词/KTV
     * 由服务端推送), 一旦暂停本地的流, 位置就和服务器上其他人错开了, 恢复时会和歌词对不上。
     * 保持流按实时推进、只是听不见, 取消静音时听到的就是"此刻"的正确位置。
     */
    private volatile boolean muted = false;
    /**
     * 游戏暂停(单人按Esc, pause_at_freeze=true)时音乐是否被冻结
     */
    private volatile boolean frozen;
    /**
     * 是否已到文件尾且缓冲所剩无几 (自然结束在即)
     */
    private volatile boolean nearEnd;
    /**
     * POS 先于 PLAY 到达时缓存的跳转时间 (ms), 任务开始时应用; 由 lock 保护
     */
    private int pendingTime = 0;
    private long pendingTimeAt;

    public FMusicPlayer() {
        new Thread(this::run, "fmusic_run").start();
        FMusicCore.service.scheduleAtFixedRate(this::timerTick, 0, 10, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        isRun = false;
        semaphore.release();
        synchronized (lock) {
            isClose = true;
            nowTask = null;
            tasks.clear();
        }
    }

    public void setChat() {
        isChat = true;
    }

    /**
     * 互斥静音: 只把增益压到 0, 不改变播放状态。
     *
     * @param muted true = 静音(但继续流式播放, 保持与服务器同步); false = 恢复原本的增益
     */
    public void setMuted(boolean muted) {
        this.muted = muted;
    }

    public boolean isMuted() {
        return muted;
    }

    public void timerTick() {
        synchronized (lock) {
            if (isPlay && !isClose && !frozen && nowTask != null && nowTask.time < Integer.MAX_VALUE - 10) {
                nowTask.time += 10;
            }
        }
    }

    public boolean isPlay() {
        return isPlay;
    }

    /**
     * 当前曲目是否已到文件尾且缓冲所剩无几 (自然结束在即)。
     * <p>
     * 客户端起播比服务端计时晚 (网络连接 + 解码初始化), 所以服务端按歌曲时长到点发 STOP 时,
     * 歌曲真正的结尾往往还在客户端缓冲队列里。此时不应硬切, 应让缓冲尾部自然播完。
     */
    public boolean isNearEnd() {
        return isPlay && nearEnd;
    }

    /**
     * 只排队下一首, 不打断当前曲目: 用于当前曲目已到结尾、服务端切歌的场景,
     * 让缓冲中的尾部音频自然播完后再开始新歌。
     */
    public void queueMusic(String url) {
        queueMusic(url, Collections.emptyMap());
    }

    public void queueMusic(String url, Map<String, String> headers) {
        synchronized (lock) {
            PlayTaskObj taskObj = new PlayTaskObj();
            taskObj.time = 0;
            taskObj.url = taskObj.originalUrl = url;
            taskObj.headers = taskObj.originalHeaders = PlayHeaders.sanitize(headers);
            tasks.push(taskObj);
        }
        semaphore.release();
    }

    /**
     * 丢弃排队中的任务 (不打断当前播放)
     */
    public void discardPending() {
        synchronized (lock) {
            tasks.clear();
            pendingTimeAt = 0L;
        }
    }

    public void setTime(int time) {
        synchronized (lock) {
            PlayTaskObj task = tasks.isEmpty() ? nowTask : tasks.peek();
            if (task == null) {
                // 播放任务尚未开始 (PLAY/POS 同批到达时 POS 先于任务弹出), 缓存待任务开始时应用
                FMusicLog.debug(LOGGER, StatCollector.translateToLocal("fmusic.log.player.seek_cached"));
                pendingTime = Math.max(0, time);
                pendingTimeAt = System.nanoTime();
                return;
            }
            FMusicLog.debug(LOGGER, StatCollector.translateToLocalFormatted("fmusic.log.player.seek_request", time));
            setSyncPosition(task, time);
            if ((!isPlay && !positioning) || task != nowTask) {
                // 任务仍在启动阶段 (连接/解码器初始化), run 线程会在解码器就绪后应用新的 time, 无需重启
                return;
            }
            isClose = true;
            tasks.clear();
            tasks.push(task);
            semaphore.release();
        }
    }

    public void connect() throws IOException {
        streamClose();
        if (taskUrl == null) {
            throw new IOException("No active play task url");
        }
        if (LocalMediaClient.isMedia(taskUrl)) {
            content = new BufferedInputStream(LocalMediaClient.open(taskUrl, local));
            contentLength = -1;
            totalLength = -1;
            return;
        }
        HttpGet request = audioRequest(taskUrl, local, taskHeaders);
        HttpClientContext context = HttpClientContext.create();
        context.setAttribute(FMusicCore.PLAY_REQUEST_HEADERS, taskHeaders);
        context.setCookieStore(new org.apache.hc.client5.http.cookie.BasicCookieStore());
        response = FMusicCore.client.execute(request, context);
        int statusCode = response.getCode();
        if (statusCode < 200 || statusCode >= 400) {
            throw new IOException("Unexpected code " + statusCode);
        }
        HttpEntity entity = response.getEntity();
        if (entity == null) {
            throw new IOException("Response entity is null");
        }
        contentLength = entity.getContentLength();
        if (local == 0) {
            totalLength = contentLength;
        }
        if (local > 0 && (statusCode != 206 || response.getFirstHeader("Content-Range") == null
            || !response.getFirstHeader("Content-Range")
                .getValue()
                .startsWith("bytes " + local + "-"))) {
            // 服务器忽略 Range 返回全量: 继续读会从头播放 (卡开头音), 拒绝并交由上层处理
            throw new IOException("server did not honor the Range offset, local=" + local);
        }
        content = new BufferedInputStream(entity.getContent());
        FMusicLog.debug(
            LOGGER,
            StatCollector
                .translateToLocalFormatted("fmusic.log.player.connect", local, statusCode, contentLength, totalLength));
    }

    static HttpGet audioRequest(String url, long offset, Map<String, String> headers) {
        HttpGet request = new HttpGet(url);
        request.setConfig(AUDIO_REQUEST);
        PlayHeaders.sanitize(headers)
            .forEach(request::setHeader);
        request.setHeader("Range", "bytes=" + offset + "-");
        return request;
    }

    private void checkChat() {
        if (isChat) {
            chatCount++;
            if (chatCount >= 200) {
                isChat = false;
                chatCount = 0;
            }
        }
    }

    private float gain() {
        return muted ? 0.0F : PointSongAudio.volume() * (isChat ? 0.5F : 1.0F);
    }

    /**
     * 从任务队列取出下一个播放任务 (fmusic_run 线程调用)。无任务时返回 null。
     * 只在持锁的短临界区内修改共享状态, 后续耗时操作全部使用返回的局部 task。
     */
    private PlayTaskObj takeTask() {
        synchronized (lock) {
            if (tasks.isEmpty()) {
                return null;
            }
            PlayTaskObj task = tasks.pop();
            tasks.clear();
            if (task == null || task.url == null || task.url.isEmpty()) {
                nowTask = null;
                return null;
            }
            if (pendingTimeAt != 0L) {
                // 应用 PLAY 前到达的 POS 缓存, 避免从头播放
                task.time = pendingTime;
                task.positionAtNanos = pendingTimeAt;
                FMusicLog.debug(
                    LOGGER,
                    StatCollector.translateToLocalFormatted("fmusic.log.player.seek_applied", pendingTime));
                task.syncPosition = true;
                pendingTimeAt = 0L;
            }
            nowTask = task;
            taskUrl = task.url;
            taskHeaders = task.headers;
            reconnectCount = 0;
            isClose = false;
            reload = false;
            isPlay = false;
            nearEnd = false;
            return task;
        }
    }

    /**
     * 任务是否已被 STOP / 新 PLAY / 退出服务器取消 (nowTask 不再是它)
     */
    private boolean isCancelled(PlayTaskObj task) {
        synchronized (lock) {
            return !isRun || isClose || nowTask != task;
        }
    }

    /**
     * 结束当前任务: 复位播放标志并清空共享的当前任务引用 (只在 nowTask 仍是它时清空)
     */
    private void finishTask(PlayTaskObj task) {
        decodeErrorCount = 0;
        nearEnd = false;
        taskUrl = null;
        synchronized (lock) {
            isPlay = false;
            positioning = false;
            if (nowTask == task) {
                nowTask = null;
            }
        }
    }

    /**
     * 未预期异常兜底: 释放流/解码器并复位状态, 避免播放线程带着旧连接/解码器回到等待
     */
    private void run() {
        while (isRun) {
            try {
                semaphore.acquire();
                if (!isRun) return;
                PlayTaskObj task = takeTask();
                if (task == null) continue;
                try {
                    play(task);
                } catch (Exception e) {
                    if (!isCancelled(task)) {
                        LOGGER.warn("FMusic playback failed: {}", e.toString());
                        if (!fallbackToBroadcast(task)) {
                            FMusicCore.bridge.sendMessage(StatCollector.translateToLocal("fmusic.player.unsupported"));
                        }
                    }
                } finally {
                    try {
                        decodeClose();
                    } catch (Exception e) {
                        LOGGER.debug("Could not close FMusic decoder", e);
                    }
                    try {
                        streamClose();
                    } catch (IOException e) {
                        LOGGER.debug("Could not close FMusic stream", e);
                    }
                    PointSongAudio.clearOutput();
                    finishTask(task);
                }
            } catch (InterruptedException e) {
                Thread.currentThread()
                    .interrupt();
                return;
            }
        }
    }

    private void play(PlayTaskObj task) throws Exception {
        local = 0;
        connect();
        byte[] head = new byte[64];
        BufferedInputStream stream = requireContent();
        stream.mark(head.length);
        int headRead = readHeader(stream, head);
        stream.reset();
        boolean mp4 = headRead >= 8 && "ftyp".equals(brand(head, 4));
        if (mp4) {
            openMp4(task, isFragmented(head, headRead));
        } else if (headRead >= 4 && head[0] == 'f' && head[1] == 'L' && head[2] == 'a' && head[3] == 'C') {
            decoder = new FlacDecoder(this, () -> !isCancelled(task));
        } else if (headRead >= 4 && head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S') {
            decoder = new OggDecoder(this, () -> !isCancelled(task));
        } else if ((headRead >= 3 && head[0] == 'I' && head[1] == 'D' && head[2] == '3')
            || (headRead >= 2 && head[0] == (byte) 0xFF && (head[1] & 0xE0) == 0xE0)) {
                decoder = new Mp3Decoder(this, () -> !isCancelled(task));
            } else {
                throw new IOException("Unrecognized audio container");
            }

        if (!decoder.set()) throw new IOException("Unsupported audio stream");
        if (isCancelled(task)) return;
        int rate = decoder.getOutputFrequency();
        int channels = decoder.getOutputChannels();
        if (rate <= 0 || channels < 1 || channels > 2) {
            throw new IOException("Unsupported PCM format");
        }
        PointSongAudio.Routing routing = PointSongAudio.routing();
        int bufferMs = (int) Math.max(200L, Math.min(2000L, FMusicCore.config.queueSize * 10L));
        AudioOutput output = PointSongAudio
            .open(task.outputRetries >= 2 ? new PointSongAudio.Routing(0, "") : routing, rate, channels, bufferMs);
        try {
            int seek;
            boolean sequential = decoder instanceof FlacDecoder || decoder instanceof ForwardPcmDecoder
                || decoder instanceof M4ADecoder && ((M4ADecoder) decoder).requiresSequentialSeek();
            synchronized (lock) {
                if (isCancelled(task)) return;
                seek = startupPosition(task);
                positioning = sequential;
                if (!sequential) startClock(task, seek);
            }
            for (int pass = 0;; pass++) {
                if (seek != 0) decoder.set(seek);
                if (!sequential) break;
                // Discarding streamed samples takes time. Catch up before starting the output clock.
                synchronized (lock) {
                    if (isCancelled(task)) return;
                    int target = startupPosition(task);
                    // A connection that is slower than real time cannot close the gap indefinitely.
                    if (target - seek <= 10 || pass >= 3) {
                        positioning = false;
                        startClock(task, seek);
                        break;
                    }
                    seek = target;
                }
            }
            streamPcm(task, output, routing, channels);
        } finally {
            output.close();
        }
    }

    // Called under lock during decoder startup.
    private int startupPosition(PlayTaskObj task) {
        long elapsed = !frozen && (task.syncPosition || fragmentFile != null)
            ? TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - task.positionAtNanos)
            : 0L;
        return (int) Math.min(Integer.MAX_VALUE, task.time + elapsed);
    }

    private void startClock(PlayTaskObj task, int position) {
        task.time = position;
        task.positionAtNanos = System.nanoTime();
        isPlay = true;
    }

    // Called under lock when a server position arrives.
    private static void setSyncPosition(PlayTaskObj task, long position) {
        task.time = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, position));
        task.positionAtNanos = System.nanoTime();
        task.syncPosition = true;
    }

    private void openMp4(PlayTaskObj task, boolean fragmentedBrand) throws IOException {
        if (!fragmentedBrand) {
            try {
                decoder = new M4ADecoder(this);
                if (((M4ADecoder) decoder).hasFrames()) return;
                decodeMp4ProbeClose();
            } catch (MP4Container.RandomAccessRequired e) {
                // Read the whole file when the sample table is behind the media data.
            }
            local = 0;
            connect();
        }
        fragmentFile = downloadFragment(task);
        streamClose();
        if (FragmentedM4ADecoder.isFragmented(fragmentFile.toFile())) {
            decoder = new FragmentedM4ADecoder(fragmentFile.toFile());
        } else {
            decoder = new M4ADecoder(fragmentFile.toFile());
        }
    }

    private void decodeMp4ProbeClose() throws IOException {
        try {
            decoder.close();
        } catch (Exception e) {
            throw new IOException("Could not close MP4 probe", e);
        } finally {
            decoder = null;
        }
    }

    private void streamPcm(PlayTaskObj task, AudioOutput output, PointSongAudio.Routing routing, int channels)
        throws Exception {
        boolean running = false;
        float volume = -1F;
        long openedAt = System.nanoTime();
        long chatAt = 0L;
        while (!isCancelled(task)) {
            if (reload || !routing.equals(PointSongAudio.routing())) {
                retryOutput(task, 0);
                return;
            }
            try {
                if (output.getLost()) throw new IllegalStateException("Playback device disconnected");
                float gain = gain();
                if (gain != volume) {
                    output.setVolume(gain);
                    volume = gain;
                }
                if (frozen) {
                    if (running) output.stop();
                    running = false;
                    Thread.sleep(25);
                    continue;
                }
                if (!running) {
                    output.start();
                    running = true;
                }
            } catch (RuntimeException e) {
                if (recoverOutput(task, openedAt, e)) return;
                throw e;
            }

            BuffPack pcm;
            try {
                pcm = decoder.decodeFrame();
                if (pcm != null && (pcm.buff == null || pcm.len < 0
                    || pcm.len > pcm.buff.length
                    || pcm.len % (2 * channels) != 0)) {
                    throw new IOException("Decoder returned an invalid PCM block");
                }
                decodeErrorCount = 0;
            } catch (Exception e) {
                if (isCancelled(task)) return;
                if (++decodeErrorCount >= 3) throw e;
                LOGGER.debug("Skipping failed FMusic audio frame", e);
                Thread.sleep(25);
                continue;
            }

            if (isCancelled(task)) return;
            try {
                if (pcm == null) {
                    nearEnd = true;
                    output.drain();
                    return;
                }
                if (pcm.len > 0) output.write(pcm.buff, 0, pcm.len);
            } catch (RuntimeException e) {
                if (recoverOutput(task, openedAt, e)) return;
                throw e;
            }
            long now = System.nanoTime();
            if (now - chatAt >= TimeUnit.MILLISECONDS.toNanos(5)) {
                checkChat();
                chatAt = now;
            }
        }
    }

    private boolean recoverOutput(PlayTaskObj task, long openedAt, RuntimeException failure) {
        if (isCancelled(task)) return true;
        int retries = System.nanoTime() - openedAt >= TimeUnit.SECONDS.toNanos(5) ? 1 : task.outputRetries + 1;
        if (retries > 2) return false;
        LOGGER.warn("Reopening FMusic audio output: {}", failure.toString());
        retryOutput(task, retries);
        return true;
    }

    private void retryOutput(PlayTaskObj task, int retries) {
        synchronized (lock) {
            if (isCancelled(task) || !tasks.isEmpty()) return;
            task.outputRetries = retries;
            task.positionAtNanos = System.nanoTime();
            task.syncPosition = true;
            isClose = true;
            tasks.push(task);
            semaphore.release();
        }
    }

    private boolean fallbackToBroadcast(PlayTaskObj task) {
        if (task.url.equals(task.originalUrl)
            || !replaceStream(task.originalUrl, task.originalUrl, task.originalHeaders)) {
            return false;
        }
        FMusicCore.pointSongVariantFailed(task.url);
        return true;
    }

    /** Replace this broadcast's stream for one listener while keeping its server position. */
    boolean replaceStream(String original, String url, Map<String, String> headers) {
        return replaceStream(original, url, headers, -1L);
    }

    boolean replaceStream(String original, String url, Map<String, String> headers, long serverPositionMs) {
        synchronized (lock) {
            if (!tasks.isEmpty()) {
                PlayTaskObj pending = tasks.peek();
                if (!original.equals(pending.originalUrl)) return false;
                pending.url = url;
                pending.headers = PlayHeaders.sanitize(headers);
                if (serverPositionMs >= 0) setSyncPosition(pending, serverPositionMs);
                return true;
            }
            PlayTaskObj active = nowTask;
            if (isClose || active == null || !original.equals(active.originalUrl)) return false;
            if (active.url.equals(url)) return true;
            PlayTaskObj replacement = new PlayTaskObj();
            replacement.originalUrl = active.originalUrl;
            replacement.originalHeaders = active.originalHeaders;
            replacement.url = url;
            replacement.headers = PlayHeaders.sanitize(headers);
            if (serverPositionMs >= 0) {
                setSyncPosition(replacement, serverPositionMs);
            } else {
                replacement.time = active.time;
                replacement.positionAtNanos = isPlay ? System.nanoTime() : active.positionAtNanos;
                replacement.syncPosition = true;
            }
            tasks.push(replacement);
            isClose = true;
            semaphore.release();
            return true;
        }
    }

    public void tick() {
        frozen = Config.pauseAtFreeze && Minecraft.getMinecraft()
            .isGamePaused();
        FMusic.frozen = frozen;
    }

    /**
     * 停止当前播放 (STOP/新 PLAY/退出服务器); 只清共享状态, 实际资源释放由播放线程完成
     */
    public void closePlayer() {
        synchronized (lock) {
            closePlayerLocked();
        }
    }

    private void closePlayerLocked() {
        isClose = true;
        reload = false;
        nowTask = null;
        tasks.clear();
        pendingTimeAt = 0L;
    }

    public void setMusic(String url) {
        setMusic(url, Collections.emptyMap());
    }

    public void setMusic(String url, Map<String, String> headers) {
        synchronized (lock) {
            if (nowTask != null && nowTask.url != null && nowTask.url.equalsIgnoreCase(url)) {
                return;
            }
            for (PlayTaskObj item : tasks) {
                if (item.url != null && item.url.equalsIgnoreCase(url)) {
                    return;
                }
            }

            long savedTimeAt = nowTask == null && tasks.isEmpty() ? pendingTimeAt : 0L;
            closePlayerLocked();
            pendingTimeAt = savedTimeAt;
            PlayTaskObj taskObj = new PlayTaskObj();
            taskObj.time = 0;
            taskObj.url = taskObj.originalUrl = url;
            taskObj.headers = taskObj.originalHeaders = PlayHeaders.sanitize(headers);
            tasks.push(taskObj);
        }
        semaphore.release();
    }

    private void streamClose() throws IOException {
        CloseableHttpResponse connection = response;
        BufferedInputStream stream = content;
        response = null;
        content = null;
        try {
            if (connection != null) connection.close(CloseMode.IMMEDIATE);
        } finally {
            if (stream != null) stream.close();
        }
    }

    /**
     * 取当前音频流; 流已关闭时抛 IOException。
     */
    private BufferedInputStream requireContent() throws IOException {
        BufferedInputStream stream = content;
        if (stream == null) {
            throw new IOException("FMusic player stream is closed");
        }
        return stream;
    }

    private void decodeClose() throws Exception {
        try {
            if (decoder != null) decoder.close();
        } finally {
            decoder = null;
            if (fragmentFile != null) {
                Path file = fragmentFile;
                fragmentFile = null;
                Files.deleteIfExists(file);
            }
        }
    }

    private static int readHeader(InputStream input, byte[] bytes) throws IOException {
        int count = 0;
        while (count < bytes.length) {
            int n = input.read(bytes, count, bytes.length - count);
            if (n <= 0) break;
            count += n;
        }
        return count;
    }

    private static String brand(byte[] bytes, int offset) {
        return new String(bytes, offset, 4, StandardCharsets.US_ASCII);
    }

    static boolean isFragmented(byte[] bytes, int count) {
        if (count < 12 || !"ftyp".equals(brand(bytes, 4))) return false;
        int boxSize = ByteBuffer.wrap(bytes, 0, 4)
            .getInt();
        for (int offset = 8; offset + 4 <= Math.min(count, boxSize); offset += 4) {
            if (offset == 12) continue; // minor version
            switch (brand(bytes, offset)) {
                case "dash":
                case "msdh":
                case "msix":
                case "iso5":
                case "iso6":
                    return true;
                default:
                    break;
            }
        }
        return false;
    }

    private Path downloadFragment(PlayTaskObj task) throws IOException {
        if (totalLength > MAX_FRAGMENT_BYTES) throw new IOException("Fragment exceeds download limit");
        Path target = Files.createTempFile("fmusic-fmp4-", ".m4a");
        boolean complete = false;
        try {
            long written = 0;
            long start = System.nanoTime();
            byte[] buffer = new byte[16384];
            try (OutputStream out = Files.newOutputStream(target)) {
                while (true) {
                    if (!isRun || isCancelled(task)) throw new IOException("Fragment download cancelled");
                    if (System.nanoTime() - start >= FRAGMENT_TIMEOUT)
                        throw new IOException("Fragment download timed out");
                    int count = content.read(buffer);
                    if (count < 0) break;
                    written += count;
                    if (written > MAX_FRAGMENT_BYTES) throw new IOException("Fragment exceeds download limit");
                    out.write(buffer, 0, count);
                }
            }
            if (written == 0 || totalLength > 0 && written != totalLength) {
                throw new IOException("Fragment download incomplete");
            }
            complete = true;
            return target;
        } finally {
            if (!complete) Files.deleteIfExists(target);
        }
    }

    public void setReload() {
        if (isPlay) {
            reload = true;
        }
    }

    @Override
    public int read() throws IOException {
        int temp = requireContent().read();
        if (temp >= 0) {
            local++;
        }
        return temp;
    }

    @Override
    public int read(byte[] buf) throws IOException {
        return read(buf, 0, buf.length);
    }

    @Override
    public long skip(long n) throws IOException {
        long skipped = requireContent().skip(n);
        local += skipped;
        return skipped;
    }

    @Override
    public synchronized int read(byte[] buf, int off, int len) throws IOException {
        if (len == 0) return 0;
        while (true) {
            if (isClose) throw new java.io.InterruptedIOException("FMusic stream cancelled");
            try {
                int count = requireContent().read(buf, off, len);
                if (count >= 0) {
                    local += count;
                    if (count > 0) reconnectCount = 0;
                    return count;
                }
                if (totalLength < 0 || local >= totalLength) return -1;
                if (isClose || reconnectCount >= 5) throw new IOException("Incomplete FMusic stream");
            } catch (IOException e) {
                if (isClose || reconnectCount >= 5) throw e;
            }
            reconnectCount++;
            connect();
        }
    }

    @Override
    public synchronized int available() throws IOException {
        return requireContent().available();
    }

    @Override
    public void close() throws IOException {
        streamClose();
    }

    public void setLocal(long local) throws IOException {
        streamClose();
        this.local = local;
        connect();
    }
}
