package com.Lilith.FMusic.client.core;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import net.minecraft.util.StatCollector;

import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.message.BasicHeader;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.Lilith.FMusic.Config;
import com.Lilith.FMusic.client.core.objs.ConfigObj;
import com.Lilith.FMusic.client.core.render.HudGlState;
import com.Lilith.FMusic.client.pointsong.PointSongSettings;
import com.Lilith.FMusic.client.pointsong.PointSongState;
import com.Lilith.FMusic.codec.CommandType;
import com.Lilith.FMusic.codec.HudPosObj;
import com.Lilith.FMusic.codec.MusicPack;
import com.Lilith.FMusic.codec.MusicPacketCodec;
import com.Lilith.FMusic.network.PointSongChannel;
import com.Lilith.FMusic.network.PointSongQuality;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import io.netty.buffer.ByteBuf;

/**
 * FMusic核心
 */
public class FMusicCore {

    private static String pointSongBaseUrl;
    private static String pointSongActiveUrl;
    private static Map<String, String> pointSongBaseHeaders = Collections.emptyMap();
    private static long qualitySerial;
    private static long qualityRequestedAt;
    private static PointSongQuality requestedQuality;
    private static PointSongQuality actualQuality = PointSongQuality.SERVER;

    static final String PLAY_REQUEST_HEADERS = "fmusic.playRequestHeaders";
    public static final CommandType[] types = CommandType.values();

    private static final Gson gson = new Gson();
    /**
     * 与游戏链接的桥
     */
    public static FMusicBridge bridge;
    /**
     * 配置文件
     */
    public static ConfigObj config;
    public static CloseableHttpClient client;
    /**
     * 音频解码器与播放器
     */
    private static FMusicPlayer player;
    /**
     * 界面显示内容
     */
    private static FMusicHud hud;

    private static final Logger LOGGER = LogManager.getLogger("FMusic Client");

    /**
     * 客户端核心未初始化完成的提示只打一次, 避免渲染线程每帧刷屏
     */
    private static volatile boolean initWarned = false;

    /**
     * HUD 漏 GL 状态的告警也只打一次 (修好之后这条不会再出现, 出现了就把日志里的状态名贴出来)
     */
    private static final AtomicBoolean hudStateWarned = new AtomicBoolean(false);

    public static final ScheduledExecutorService service = Executors.newScheduledThreadPool(4);

    /**
     * 客户端核心是否已初始化 (hud 与 player 由 init()/renderInit() 一起创建)
     */
    public static boolean isInitialized() {
        return hud != null && player != null;
    }

    private static void warnNotInitialized(String where) {
        if (initWarned) {
            return;
        }
        initWarned = true;
        LOGGER.warn(
            "FMusic client core is not initialized ({} called); skipping this action."
                + " The client init log above explains why.",
            where);
    }

    /**
     * 更新音频缓存
     */
    public static void tick() {
        if (player != null) {
            player.tick();
        }
    }

    /**
     * 降低播放音量
     */
    public static void chat() {
        if (player != null) {
            player.setChat();
        }
    }

    /**
     * 是否正在播放音乐
     *
     * @return 是否在播放
     */
    public static boolean isPlay() {
        if (player == null) {
            return false;
        }
        return player.isPlay();
    }

    public static void init(Path file, FMusicBridge bridge, IntBuffer source) {
        List<Header> headers = new ArrayList<>();
        headers.add(
            new BasicHeader(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36 Edg/146.0.0.0"));
        client = HttpClients.custom()
            .setDefaultHeaders(headers)
            .setRedirectStrategy(new DefaultRedirectStrategy() {

                @Override
                public boolean isRedirectAllowed(HttpHost current, HttpHost next, HttpRequest request,
                    HttpContext context) {
                    Object metadata = context.getAttribute(PLAY_REQUEST_HEADERS);
                    if (!current.equals(next) && metadata instanceof Map) {
                        ((Map<?, ?>) metadata).keySet()
                            .forEach(name -> request.removeHeaders((String) name));
                    }
                    return super.isRedirectAllowed(current, next, request, context);
                }
            })
            .build();

        File configFile = new File(file.toFile(), "fmusic_client.json");
        if (configFile.exists()) {
            try {
                InputStreamReader reader = new InputStreamReader(
                    Files.newInputStream(configFile.toPath()),
                    StandardCharsets.UTF_8);
                BufferedReader bf = new BufferedReader(reader);
                config = new Gson().fromJson(bf, ConfigObj.class);
                bf.close();
                reader.close();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        if (config == null) {
            config = new ConfigObj();
            config.picSize = 120;
            config.queueSize = 100;
            try {
                String data = new GsonBuilder().setPrettyPrinting()
                    .create()
                    .toJson(config);
                FileOutputStream out = new FileOutputStream(configFile);
                OutputStreamWriter write = new OutputStreamWriter(out, StandardCharsets.UTF_8);
                write.write(data);
                write.close();
                out.close();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        FMusicCore.bridge = bridge;
        player = new FMusicPlayer();

        // 注意: 这里刻意不碰 log4j 的配置树 (尤其不要调用 LoggerContext.updateLoggers)。
        // Forge 1.7.10 的 log4j2.xml 里 Root 级别是 ALL, 而其它 mod (例如 JourneyMap) 是用
        // ((Logger) logger).setLevel(...) 这种"临时覆盖"压低自己日志级别的; 任何人调用一次
        // updateLoggers() (或触发重新配置), 配置树里的 LoggerConfig 都会重新覆盖所有 Logger
        // 实例, 把临时级别冲掉并回落到 Root 的 ALL (DEBUG/TRACE 全开)。
        // 之前这里本想压制 httpclient5 的日志, 但 Forge 默认配置里没有 org.apache.hc.client5 的
        // LoggerConfig, getLoggerConfig() 会回退返回 Root LoggerConfig, 结果实际把全局根级别改成
        // 了 INFO, 顺带关掉所有 mod (含本 mod 的 FMusicLog) 的 debug 输出; 而 shadow 进来的
        // httpclient5 用的是 relocate 过、没有 binding 的 slf4j-api, 本来就不写 log4j2, 无需压制。
    }

    public static void stop() {
        service.shutdown();

        if (player != null) {
            player.stop();
        }
        if (hud != null) {
            hud.stop();
        }
    }

    /**
     * 初始化核心
     *
     * @param file   配置文件
     * @param bridge 游戏桥
     */
    public static void init(Path file, FMusicBridge bridge) {
        init(file, bridge, null);
    }

    /**
     * 贴图初始化
     */
    public static void renderInit() {
        hud = new FMusicHud(config.picSize);
    }

    /**
     * 获取当前 HUD (可视化配置界面使用)
     */
    public static FMusicHud getHud() {
        return hud;
    }

    /**
     * 退出服务器时
     */
    public static synchronized void onServerQuit() {
        clearPointSongPlayback();
        try {
            stopPlaying();
        } catch (Exception e) {
            e.printStackTrace();
        }
        if (hud != null) {
            hud.close();
        }
    }

    /**
     * 停止播放
     */
    private static void stopPlaying() {
        if (player != null) {
            player.closePlayer();
        }
        clearHudOnly();
    }

    /**
     * 互斥静音：本模组内置的客户端播放器（移植自 DangoMusic）要出声时，把点歌压到静音。
     * <p>
     * 只改增益，**不暂停也不停止**。点歌是和服务器同步的（服务端按歌曲时长推进，歌词/KTV 由服务端推），
     * 一旦暂停本地的流，位置就和服务器上其他玩家错开；保持流按实时推进、只是听不见，
     * 取消静音时听到的就是此刻的正确位置。调用方见 FancyAudioArbiter。
     */
    public static void setMuted(boolean muted) {
        if (player != null) {
            player.setMuted(muted);
        }
    }

    public static boolean isMuted() {
        return player != null && player.isMuted();
    }

    /**
     * 只清 HUD, 不打断当前播放 (用于已到文件尾的收尾 STOP/切歌, 让尾部缓冲自然播完)
     */
    private static void clearHudOnly() {
        if (hud != null) {
            hud.clear();
        }
    }

    /**
     * 重载音频
     */
    public static void reload() {
        if (player != null) {
            player.setReload();
        }
    }

    private static void clearPointSongPlayback() {
        qualitySerial++;
        qualityRequestedAt = 0;
        pointSongBaseUrl = null;
        pointSongActiveUrl = null;
        pointSongBaseHeaders = Collections.emptyMap();
        actualQuality = PointSongQuality.SERVER;
    }

    public static synchronized void syncPointSongQuality() {
        if (pointSongBaseUrl == null || player == null) return;
        requestedQuality = PointSongSettings.INSTANCE.getValues()
            .getQuality();
        long serial = ++qualitySerial;
        if (requestedQuality == PointSongQuality.SERVER || !PointSongState.INSTANCE.getPanel()) {
            if (!pointSongBaseUrl.equals(pointSongActiveUrl))
                player.replaceStream(pointSongBaseUrl, pointSongBaseUrl, pointSongBaseHeaders);
            pointSongActiveUrl = pointSongBaseUrl;
            actualQuality = PointSongQuality.SERVER;
            qualityRequestedAt = 0;
            return;
        }
        qualityRequestedAt = System.nanoTime();
        PointSongChannel.requestQuality(serial, pointSongBaseUrl, requestedQuality);
    }

    public static synchronized PointSongQuality pointSongQuality() {
        if (pointSongBaseUrl == null) return null;
        if (qualityRequestedAt != 0 && System.nanoTime() - qualityRequestedAt < TimeUnit.SECONDS.toNanos(12))
            return null;
        return actualQuality;
    }

    public static synchronized void onPointSongQuality(PointSongChannel.Message message) {
        if (message.serial != qualitySerial || pointSongBaseUrl == null || player == null) return;
        qualityRequestedAt = 0;
        boolean variant = !message.url.isEmpty();
        String url = variant ? message.url : pointSongBaseUrl;
        if (player.replaceStream(
            pointSongBaseUrl,
            url,
            variant ? message.headers : pointSongBaseHeaders,
            message.positionMs)) {
            pointSongActiveUrl = url;
            actualQuality = variant ? requestedQuality : PointSongQuality.SERVER;
        }
    }

    static synchronized void pointSongVariantFailed(String url) {
        if (url.equals(pointSongActiveUrl)) {
            pointSongActiveUrl = pointSongBaseUrl;
            actualQuality = PointSongQuality.SERVER;
        }
    }

    /**
     * 更新显示内容
     *
     * <p>
     * HUD 画在 {@code RenderGameOverlayEvent.Pre(PORTAL)} —— 原版 overlay 的正中间, 后面还要画
     * 准星 / 血量 / 快捷栏 / 聊天 / TAB, 而且它们共用同一套 GL 状态; Angelica 还会把几何攒着
     * 稍后一起刷。所以 HUD 里的任何一次 glEnable/glDisable/glScissor/glDepthMask/绑纹理只要
     * 漏掉还原, 坏的就不只是 HUD 那一小块, 而是整屏 (全屏合成 quad 用错状态 = 整屏黑, 日志里
     * 什么都不会有)。这里统一加一层状态护栏, 并且真的漏了会在日志里点名一次。
     */
    public static void hudUpdate() {
        if (hud == null) {
            warnNotInitialized("hudUpdate");
            return;
        }

        HudGlState state = HudGlState.push();
        try {
            hud.update();
        } finally {
            String leaked = state.diff();
            state.restore();
            if (!leaked.isEmpty() && hudStateWarned.compareAndSet(false, true)) {
                LOGGER.warn(
                    "FMusic HUD leaked GL state during draw ({}); restored automatically."
                        + " A leak like this can blank the whole screen on state-caching renderers,"
                        + " so please report it with this line.",
                    leaked);
            }
        }
    }

    /**
     * 读取数据包
     *
     * @param buffer 数据包
     */
    public static void packRead(ByteBuf buffer) {
        packDo(MusicPacketCodec.decode(buffer));
    }

    /**
     * 解析数据包
     *
     * @param pack 数据
     */
    public static synchronized void packDo(MusicPack pack) {
        // 核心没初始化好时忽略服务端下发的指令, 避免在 hud/player 上空指针
        if (hud == null || player == null) {
            warnNotInitialized("packDo/" + pack.type);
            return;
        }
        if (pack.type == CommandType.PLAY) {
            bridge.stopPlayMusic();
        }

        switch (pack.type) {
            case LYRIC:
                MusicPack.LyricMusicPack pack1 = (MusicPack.LyricMusicPack) pack;
                hud.setLyric(pack1.lyric, pack1.tlyric, pack1.klyric);
                break;
            case LYRIC_KTV:
                MusicPack.LyricKtvMusicPack pack2 = (MusicPack.LyricKtvMusicPack) pack;
                hud.setKtv(pack2.time, pack2.data);
                break;
            case INFO:
                MusicPack.StringMusicPack pack3 = (MusicPack.StringMusicPack) pack;
                hud.setInfo(pack3.data);
                break;
            case PLAY:
                MusicPack.StringMusicPack pack5 = (MusicPack.StringMusicPack) pack;
                Map<String, String> playHeaders = pack5 instanceof MusicPack.PlayMusicPack
                    ? ((MusicPack.PlayMusicPack) pack5).headers
                    : Collections.emptyMap();
                FMusicLog.debug(
                    LOGGER,
                    StatCollector
                        .translateToLocalFormatted("fmusic.log.player.recv_play", pack5.data, player.isPlay()));
                if (player.isNearEnd()) {
                    // 上一首已解码到文件尾, 只剩缓冲里的尾巴: 不硬切, 新歌排队等它自然播完
                    FMusicLog.debug(
                        LOGGER,
                        StatCollector.translateToLocalFormatted("fmusic.log.player.next_queued", pack5.data));
                    clearHudOnly();
                    player.queueMusic(pack5.data, playHeaders);
                } else {
                    clearHudOnly();
                    player.setMusic(pack5.data, playHeaders);
                }
                pointSongBaseUrl = pointSongActiveUrl = pack5.data;
                pointSongBaseHeaders = playHeaders;
                actualQuality = PointSongQuality.SERVER;
                syncPointSongQuality();
                break;
            case IMG:
                MusicPack.StringMusicPack pack6 = (MusicPack.StringMusicPack) pack;
                hud.setImg(pack6.data);
                break;
            case STOP:
                clearPointSongPlayback();
                FMusicLog.debug(LOGGER, StatCollector.translateToLocal("fmusic.log.player.recv_stop"));
                if (player.isNearEnd()) {
                    // 服务端按歌曲时长到点发的 STOP: 尾部还在客户端缓冲里, 让缓冲自然播完再结束
                    FMusicLog.debug(LOGGER, StatCollector.translateToLocal("fmusic.log.player.graceful_stop"));
                    player.discardPending();
                    clearHudOnly();
                } else {
                    stopPlaying();
                }
                break;
            case CLEAR:
                hud.clear();
                break;
            case POS:
                MusicPack.IntMusicPack pack7 = (MusicPack.IntMusicPack) pack;
                player.setTime(pack7.data);
                break;
            case HUD_DATA:
                MusicPack.StringMusicPack pack8 = (MusicPack.StringMusicPack) pack;
                HudPosObj hudObj = gson.fromJson(pack8.data, HudPosObj.class);
                // 本地可视化配置的 HUD 位置优先于服务端下发
                Config.loadHudPos(hudObj);
                boolean fail = hud.setPos(hudObj);
                if (!fail) {
                    bridge.kick();
                }
                break;
            case TIME:
                MusicPack.TimeMusicPack pack9 = (MusicPack.TimeMusicPack) pack;
                hud.setTime(pack9.time, pack9.now);
                break;
        }
    }
}
