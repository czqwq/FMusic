package com.Lilith.FMusic.server.network;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.INetHandler;
import net.minecraft.network.NetHandlerPlayServer;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.Lilith.FMusic.api.AddResult;
import com.Lilith.FMusic.api.FMusicApi;
import com.Lilith.FMusic.api.VoteInfo;
import com.Lilith.FMusic.codec.MusicPack;
import com.Lilith.FMusic.network.PointSongChannel;
import com.Lilith.FMusic.network.PointSongQuality;
import com.Lilith.FMusic.server.FMusicServer;
import com.Lilith.FMusic.server.core.FMusic;
import com.Lilith.FMusic.server.core.IMusicApi;
import com.Lilith.FMusic.server.core.command.PermissionList;
import com.Lilith.FMusic.server.core.music.LyricSave;
import com.Lilith.FMusic.server.core.music.PlayMusic;
import com.Lilith.FMusic.server.core.music.PlayRuntime;
import com.Lilith.FMusic.server.core.objs.music.LyricItemObj;
import com.Lilith.FMusic.server.core.objs.music.SongInfoObj;
import com.Lilith.FMusic.server.core.saves.SaveTask;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;

/**
 * 点歌信道 (fmusic:req) 的服务端处理器。
 *
 * <p>
 * 收到 {@link PointSongChannel#TYPE_REQUEST} 后走和 {@code /music <api> <id>} 完全一样的逻辑:
 * 权限 → 经济 → {@link FMusicApi#addMusicSync} (队列满/禁歌/重复/玩家上限/禁人/取歌信息/
 * MusicAddEvent/入队都在里面) → 把状态码发回客户端。
 *
 * <p>
 * 线程: 网络线程只解析包并定位玩家; 权限和经济检查放 {@code runTask} (服务端 tick 线程);
 * {@code addMusicSync} 会发 HTTP 请求, 必须放 {@link SaveTask} 后台线程; 结果再回 tick 线程发包。
 * 每个环节都 catch 住异常, 坏包/异常绝不能把网络线程或 tick 线程搞崩。
 *
 * <p>
 * 集成服务器 (单人游戏) 里客户端和服务端在同一个 JVM: 本处理器由 commonSetup 注册,
 * 单人游戏同样生效。
 */
public class PointSongServerHandler {

    private static final Logger LOGGER = LogManager.getLogger("FMusic PointSong");
    private static final ThreadPoolExecutor QUALITY_IO = new ThreadPoolExecutor(
        2,
        2,
        30,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(12),
        task -> {
            Thread thread = new Thread(task, "FMusic-Quality");
            thread.setDaemon(true);
            return thread;
        });

    private final Map<PointSongQuality, CompletableFuture<MusicPack.PlayMusicPack>> qualityLinks = new EnumMap<>(
        PointSongQuality.class);
    private final Map<EntityPlayerMP, Long> lastState = new WeakHashMap<>();
    private final Map<EntityPlayerMP, Long> lastQuality = new WeakHashMap<>();
    private MusicPack.PlayMusicPack qualityPlayback;

    @SubscribeEvent
    public void onServerPacket(final FMLNetworkEvent.ServerCustomPacketEvent evt) {
        if (evt == null || evt.packet == null) {
            return;
        }
        final PointSongChannel.Message msg;
        final EntityPlayerMP player;
        try {
            msg = PointSongChannel.read(evt.packet);
            // 同一个信道上还有能力包/结果包的方向, 服务端只关心点歌请求
            if (msg == null) {
                return;
            }
            player = playerOf(evt.packet);
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to read an incoming packet", t);
            return;
        }
        if (player == null || FMusic.side == null) {
            return;
        }

        if (msg.type == PointSongChannel.TYPE_STATE_REQUEST) {
            FMusic.side.runTask(() -> {
                if (!allow(lastState, player, 400)) return;
                try {
                    sendState(player, msg.lyricRevision);
                } catch (RuntimeException e) {
                    LOGGER.warn("Could not send the FMusic queue snapshot", e);
                }
            });
            return;
        }
        if (msg.type == PointSongChannel.TYPE_QUALITY_REQUEST) {
            FMusic.side.runTask(() -> requestQuality(player, msg));
            return;
        }
        if (msg.type == PointSongChannel.TYPE_ACTION_REQUEST) {
            final String apiId = msg.apiId == null ? "" : msg.apiId.trim();
            final String musicId = msg.musicId == null ? "" : msg.musicId.trim();
            final String name = player.getCommandSenderName();
            FMusic.side.runTask(() -> action(player, name, msg.action, apiId, musicId));
            return;
        }
        if (msg.type != PointSongChannel.TYPE_REQUEST) return;
        final String apiId = msg.apiId == null ? "" : msg.apiId.trim();
        final String musicId = msg.musicId == null ? "" : msg.musicId.trim();
        if (apiId.isEmpty() || musicId.isEmpty()) {
            reply(player, PointSongChannel.STATUS_BAD_REQUEST, null, null);
            return;
        }

        try {
            if (FMusic.side == null) {
                return;
            }
            final String name = player.getCommandSenderName();
            FMusic.side.runTask(() -> checkAndAdd(apiId, musicId, name, player));
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to schedule a request", t);
        }
    }

    private static void action(EntityPlayerMP player, String name, byte action, String apiId, String musicId) {
        try {
            if (FMusic.getConfig().needPermission) {
                String permission = action == PointSongChannel.ACTION_PUSH ? PermissionList.PERMISSION_PUSH
                    : PermissionList.PERMISSION_VOTE;
                if (!FMusic.side.checkPermission(player, permission)) {
                    PointSongChannel
                        .sendActionResult(player, PointSongChannel.STATUS_PERMISSION_DENIED, "permission denied");
                    return;
                }
            }
            AddResult result;
            switch (action) {
                case PointSongChannel.ACTION_SWITCH:
                    result = FMusicApi.startSwitchVote(name);
                    break;
                case PointSongChannel.ACTION_PUSH:
                    result = FMusicApi.startPushVote(apiId, musicId, name);
                    break;
                case PointSongChannel.ACTION_AGREE:
                    result = FMusicApi.agreeVote(name);
                    break;
                case PointSongChannel.ACTION_CANCEL_SWITCH:
                    result = FMusicApi.cancelVote(name, false) ? AddResult.success(null)
                        : AddResult.failure(AddResult.Status.INVALID_ID, "no vote to cancel");
                    break;
                case PointSongChannel.ACTION_CANCEL_PUSH:
                    result = FMusicApi.cancelVote(name, true) ? AddResult.success(null)
                        : AddResult.failure(AddResult.Status.INVALID_ID, "no vote to cancel");
                    break;
                default:
                    result = AddResult.failure(AddResult.Status.INVALID_ID, "unknown action");
            }
            PointSongChannel
                .sendActionResult(player, result.status.name(), result.message == null ? "" : result.message);
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] action failed", t);
            PointSongChannel.sendActionResult(player, AddResult.Status.PARSE_FAILED.name(), "action failed");
        }
    }

    private static boolean allow(Map<EntityPlayerMP, Long> rate, EntityPlayerMP player, long intervalMs) {
        long now = System.nanoTime();
        Long previous = rate.get(player);
        if (previous != null && now - previous < TimeUnit.MILLISECONDS.toNanos(intervalMs)) return false;
        rate.put(player, now);
        return true;
    }

    private void requestQuality(EntityPlayerMP player, PointSongChannel.Message msg) {
        if (!allow(lastQuality, player, 125)) {
            PointSongChannel.sendQuality(player, msg.serial, null, Collections.emptyMap());
            return;
        }
        MusicPack.PlayMusicPack playback = PlayMusic.playback;
        SongInfoObj song = PlayMusic.nowPlayMusic;
        String playerName = player.getCommandSenderName();
        String name = playerName.toLowerCase(Locale.ROOT);
        if (playback == null || song == null
            || song.getPlayerUrl() != null
            || song.isTrial()
            || !PlayMusic.getNowPlayPlayer()
                .contains(name)
            || !Arrays.equals(msg.trackKey, PointSongChannel.trackKey(playback.data))) {
            PointSongChannel.sendQuality(player, msg.serial, null, Collections.emptyMap());
            return;
        }
        IMusicApi api = FMusic.MUSIC_APIS.get(song.getApi());
        if (api == null) {
            PointSongChannel.sendQuality(player, msg.serial, null, Collections.emptyMap());
            return;
        }
        if (qualityPlayback != playback) {
            qualityPlayback = playback;
            qualityLinks.clear();
        }
        try {
            qualityLinks
                .computeIfAbsent(
                    msg.quality,
                    quality -> CompletableFuture
                        .supplyAsync(() -> resolveQuality(api, song.getId(), quality), QUALITY_IO))
                .whenComplete((variant, error) -> FMusic.side.runTask(() -> {
                    if (PlayMusic.playback == playback && PlayMusic.getNowPlayPlayer()
                        .contains(name) && FMusic.side.getPlayer(playerName) == player) {
                        PointSongChannel.sendQuality(
                            player,
                            msg.serial,
                            variant == null ? null : variant.data,
                            variant == null ? Collections.emptyMap() : variant.headers,
                            PlayMusic.musicNowTime);
                    }
                }));
        } catch (RejectedExecutionException e) {
            PointSongChannel.sendQuality(player, msg.serial, null, Collections.emptyMap());
        }
    }

    private static MusicPack.PlayMusicPack resolveQuality(IMusicApi api, String id, PointSongQuality quality) {
        try {
            String url = api.getPlayUrl(id, quality);
            return url == null || url.isEmpty() ? null
                : new MusicPack.PlayMusicPack(url, PlayRuntime.resolvePlayHeaders(api, id, url));
        } catch (RuntimeException e) {
            LOGGER.warn(
                "Could not resolve {} quality for {} ({})",
                quality,
                api.getId(),
                e.getClass()
                    .getSimpleName());
            return null;
        }
    }

    private static void sendState(EntityPlayerMP player, long clientRevision) {
        PointSongChannel.Snapshot snapshot = new PointSongChannel.Snapshot();
        SongInfoObj now = PlayMusic.nowPlayMusic;
        snapshot.current = item(now);
        snapshot.positionMs = PlayMusic.musicNowTime;
        snapshot.durationMs = now == null ? 0L : now.getLength();
        snapshot.queue = new ArrayList<>();
        for (SongInfoObj song : PlayMusic.getList()) snapshot.queue.add(item(song));
        VoteInfo vote = FMusicApi.getCurrentVote();
        if (vote != null) {
            PointSongChannel.Vote v = new PointSongChannel.Vote();
            v.type = vote.type == VoteInfo.Type.SWITCH ? PointSongChannel.ACTION_SWITCH : PointSongChannel.ACTION_PUSH;
            v.api = vote.api;
            v.id = vote.id;
            v.sender = vote.sender;
            v.agree = vote.agreeCount;
            v.need = vote.needCount;
            v.remain = vote.remainSeconds;
            v.queued = vote.queuedCount;
            snapshot.vote = v;
        }
        LyricSave lyric = now == null ? null : PlayMusic.lyric;
        snapshot.lyricRevision = lyric == null ? 0L : lyric.getRevision();
        if (clientRevision != snapshot.lyricRevision) {
            snapshot.lyrics = new ArrayList<>();
            if (lyric != null) {
                for (LyricItemObj line : lyric.getLines()) {
                    snapshot.lyrics.add(new PointSongChannel.LyricLine(line.start, line.lyric, line.tlyric));
                }
            }
        }
        PointSongChannel.sendState(player, snapshot);
    }

    private static PointSongChannel.Item item(SongInfoObj song) {
        if (song == null) return null;
        return new PointSongChannel.Item(
            song.getApi(),
            song.getId(),
            song.getName(),
            song.getAuthor(),
            song.getCall(),
            song.getLength());
    }

    /**
     * tick 线程: 权限 + 经济检查, 然后把真正耗时的点歌丢给后台线程。
     */
    private static void checkAndAdd(final String apiId, final String musicId, final String name,
        final EntityPlayerMP player) {
        try {
            if (FMusic.getConfig().needPermission
                && !FMusic.side.checkPermission(player, PermissionList.PERMISSION_ADD_MUSIC)) {
                reply(player, PointSongChannel.STATUS_PERMISSION_DENIED, null, null);
                return;
            }
            final boolean useCost = FMusic.getConfig().cost.useCost && FMusic.economy != null;
            final int cost = FMusic.getConfig().cost.addMusicCost;
            if (useCost && !FMusic.economy.check(name, cost)) {
                reply(player, PointSongChannel.STATUS_NO_MONEY, null, null);
                return;
            }
            SaveTask.task(() -> add(apiId, musicId, name, player, useCost, cost));
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] request check failed for " + name, t);
            reply(player, AddResult.Status.PARSE_FAILED.name(), null, null);
        }
    }

    /**
     * 后台线程: 走和 {@code /music <api> <id>} 一样的入队流程, 成功后扣钱, 最后把结果发回客户端。
     */
    private static void add(final String apiId, final String musicId, final String name, final EntityPlayerMP player,
        final boolean useCost, final int cost) {
        AddResult result = null;
        try {
            result = FMusicApi.addMusicSync(apiId, musicId, name);
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] addMusicSync threw for " + name, t);
        }
        if (result == null) {
            reply(player, AddResult.Status.PARSE_FAILED.name(), null, null);
            return;
        }
        final String status = result.status.name();
        final String songName = result.song == null ? null : result.song.name;
        final String author = result.song == null ? null : result.song.author;
        if (result.ok() && useCost) {
            // 钱在入队之后才扣: 扣失败也只记 warn, 歌已经在队列里了, 不能反过来回滚/报错
            try {
                if (!FMusic.economy.cost(name, cost)) {
                    LOGGER.warn("[PointSong] failed to charge " + name + " " + cost);
                }
            } catch (Throwable t) {
                LOGGER.warn("[PointSong] economy error while charging " + name, t);
            }
        }
        reply(player, status, songName, author);
    }

    /**
     * 回 tick 线程发结果包: 发包要碰实体/网络, 不能在网络线程或后台线程直接做。
     */
    private static void reply(final EntityPlayerMP player, final String status, final String songName,
        final String author) {
        if (FMusic.side == null) {
            return;
        }
        try {
            FMusic.side.runTask(() -> {
                try {
                    // 解析可能要好几秒: 玩家可能已经下线 (没人收结果包), 也可能已经重生
                    // (旧的 EntityPlayerMP 实例换掉了) —— 按名字取当前在线的那一个
                    EntityPlayerMP target = player;
                    if (FMusicServer.server != null) {
                        Object online = FMusic.side.getPlayer(player.getCommandSenderName());
                        if (!(online instanceof EntityPlayerMP)) {
                            return;
                        }
                        target = (EntityPlayerMP) online;
                    }
                    PointSongChannel.sendResult(target, status, songName, author);
                } catch (Throwable t) {
                    LOGGER.warn("[PointSong] failed to send result " + status, t);
                }
            });
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to schedule result " + status, t);
        }
    }

    /** 从数据包拿到发包的玩家 (1.7.10 里包只带 net handler) */
    private static EntityPlayerMP playerOf(FMLProxyPacket packet) {
        if (packet == null) {
            return null;
        }
        INetHandler handler = packet.handler();
        if (!(handler instanceof NetHandlerPlayServer)) {
            return null;
        }
        return ((NetHandlerPlayServer) handler).playerEntity;
    }
}
