package com.Lilith.FMusic.server.core.music;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import net.minecraft.util.StatCollector;

import com.Lilith.FMusic.codec.MusicPack;
import com.Lilith.FMusic.server.FMusicServer;
import com.Lilith.FMusic.server.core.FMusic;
import com.Lilith.FMusic.server.core.IMusicApi;
import com.Lilith.FMusic.server.core.objs.message.ARG;
import com.Lilith.FMusic.server.core.objs.message.Msg;
import com.Lilith.FMusic.server.core.objs.music.MusicObj;
import com.Lilith.FMusic.server.core.objs.music.SongInfoObj;
import com.Lilith.FMusic.server.core.utils.HudUtils;
import com.Lilith.FMusic.server.core.utils.UrlHeaderMatcher;

public class PlayRuntime {

    /**
     * 倒数计数器
     */
    private static int ping = 0;
    /**
     * 歌曲定时器
     */
    private static ScheduledExecutorService service;
    /**
     * 事务定时器
     */
    private static ScheduledExecutorService service2;

    private static boolean isPlay;

    /**
     * 启动歌曲工作
     */
    public static void start() {
        new Thread(PlayRuntime::musicPlayTask, "fMusic_play").start();

        service = Executors.newSingleThreadScheduledExecutor();
        service.scheduleAtFixedRate(PlayRuntime::time1, 0, 10, TimeUnit.MILLISECONDS);
        service2 = Executors.newSingleThreadScheduledExecutor();
        service2.scheduleAtFixedRate(PlayRuntime::time3, 0, 1, TimeUnit.SECONDS);
    }

    /**
     * 停止歌曲工作
     */
    public static void stop() {
        if (service != null) {
            service.shutdown();
            service = null;
        }
        if (service2 != null) {
            service2.shutdown();
            service2 = null;
        }
        PlayMusic.musicLessTime = 0;
        PlayMusic.playback = null;
    }

    public static Map<String, String> resolvePlayHeaders(IMusicApi api, String id, String url) {
        Map<String, String> headers = Collections.emptyMap();
        if (api != null && url != null) {
            try {
                headers = api.getPlayHeaders(id, url);
            } catch (RuntimeException | LinkageError e) {
                FMusicServer.LOGGER.warn(
                    "Could not resolve audio request headers: {}",
                    e.getClass()
                        .getSimpleName());
            }
        }
        return UrlHeaderMatcher.publicDefaults(url, headers);
    }

    /**
     * 清空歌曲数据
     */
    /**
     * 当前歌曲的展示名: 歌名(附 ID), 用于"无法播放"等提示 (避免只显示歌曲ID)
     */
    private static String displayName() {
        SongInfoObj music = PlayMusic.nowPlayMusic;
        if (music == null) {
            return "";
        }
        String name = music.getName();
        if (name == null || name.trim()
            .isEmpty()) {
            return music.getDisplayId();
        }
        return name + " (" + music.getDisplayId() + ")";
    }

    private static void clear() {
        isPlay = false;
        PlayMusic.playback = null;
        PlayMusic.url = null;

        VoteItem vote = PlayMusic.getVote();
        if (vote != null && vote.getType() == VoteItem.VoteType.NEXT
            && vote.getApi()
                .equalsIgnoreCase(PlayMusic.nowPlayMusic.getApi())
            && vote.getId()
                .equalsIgnoreCase(PlayMusic.nowPlayMusic.getId())) {
            FMusic.side.broadcastInTask(FMusic.getMessage().vote.cancel1);
            PlayMusic.removeVote();
        }

        PlayMusic.musicNowTime = 0;
        PlayMusic.musicAllTime = 0;
        PlayMusic.musicLessTime = 0;
        PlayMusic.lyric = null;
        PlayMusic.nowPlayMusic = null;
        FMusic.side.updateInfo();
        HudUtils.sendClearHud();
        HudUtils.sendHudNowData();
        HudUtils.sendHudTime();
        HudUtils.sendHudLyricData();
    }

    /**
     * 歌曲时间定时器
     */
    private static void time1() {
        // 游戏暂停(单人, pause_at_freeze)时冻结计时, 保持歌词与音乐同步
        if (FMusic.frozen) {
            return;
        }
        if (isPlay) {
            PlayMusic.musicNowTime += 10;
            // 进度不应超过总时长: fixSongTime>0 时倒计时比真实时长多走一段, 这段时间保持 100%
            if (PlayMusic.musicAllTime > 0 && PlayMusic.musicNowTime > PlayMusic.musicAllTime) {
                PlayMusic.musicNowTime = PlayMusic.musicAllTime;
            }
            if (PlayMusic.musicLessTime >= 10) {
                PlayMusic.musicLessTime -= 10;
            } else {
                PlayMusic.musicLessTime = 0;
            }
        }

        if (PlayMusic.lyric != null && PlayMusic.lyric.isHaveLyric()) {
            try {
                if (PlayMusic.lyric == null) return;
                boolean res = PlayMusic.lyric.lyricGetNext(PlayMusic.musicNowTime);
                if (res) {
                    HudUtils.sendHudLyricData();
                    FMusic.side.updateLyric();
                    FMusic.side.sendHudKtv();
                }

                if (FMusic.getConfig().ktvMode) {
                    if (PlayMusic.lyric.ktvGetNext(PlayMusic.musicNowTime)) {
                        FMusic.side.sendHudKtv();
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    public static int getMiniVote() {
        return Math.min(
            FMusic.getConfig().vote.minVote,
            FMusic.side.getPlayers()
                .size());
    }

    public static boolean checkMusic(String id, String api) {
        if (PlayMusic.nowPlayMusic.getId()
            .equalsIgnoreCase(id)
            && PlayMusic.nowPlayMusic.getApi()
                .equalsIgnoreCase(api)) {
            return true;
        }
        return PlayMusic.getMusic(id, api) != null;
    }

    private static void sendVoteInfo(boolean timeout) {
        if (timeout) {
            VoteItem vote = PlayMusic.getVote();
            FMusic.side.broadcastInTask(
                FMusic.getMessage().vote.timeOut.replace(ARG.count, String.valueOf(vote.votePlayer.size()))
                    .replace(ARG.countAll, String.valueOf(getMiniVote())));
        }

        int count = PlayMusic.getVoteCount();
        if (count > 0) {
            FMusic.side.broadcastInTask(FMusic.getMessage().vote.list.replace(ARG.count, String.valueOf(count)));
        }
    }

    /**
     * 事务定时器
     */
    private static void time3() {
        try {
            ping++;
            if (ping >= 10) {
                FMusic.side.ping();
            }

            VoteItem vote = PlayMusic.getVote();
            if (vote != null) {
                PlayMusic.voteTick();
                if (PlayMusic.getVoteTime() <= 0) {
                    sendVoteInfo(true);
                    PlayMusic.removeVote();
                } else {
                    if (PlayMusic.getVote().votePlayer.size() >= getMiniVote()) {
                        sendVoteInfo(false);
                        PlayMusic.doVote();
                    }
                }
            } else {
                vote = PlayMusic.nextVote();
                if (vote != null) {
                    if (vote.getType() == VoteItem.VoteType.NEXT) {
                        Msg data = FMusic.getMessage().vote.bq;
                        data = data.replace(ARG.player, vote.getVoteSender())
                            .replace(ARG.time, String.valueOf(FMusic.getConfig().vote.voteTime))
                            .replace(ARG.countAll, String.valueOf(PlayRuntime.getMiniVote()));
                        FMusic.side.broadcast(data);
                        FMusic.side.broadcast(
                            FMusic.getMessage().vote.bq1.component()
                                .append(FMusic.side.button(FMusic.getMessage().vote.bq2, "/music agree")));
                    } else if (vote.getType() == VoteItem.VoteType.PUSH) {
                        SongInfoObj music = PlayMusic.getMusic(vote.getId(), vote.getApi());
                        if (music == null) {
                            FMusic.side.broadcast(FMusic.getMessage().push.err4);
                            PlayMusic.removeVote();
                            return;
                        }
                        Msg data = FMusic.getMessage().push.bq;
                        data = data.replace(ARG.player, vote.getVoteSender())
                            .replace(ARG.time, String.valueOf(FMusic.getConfig().vote.voteTime))
                            .replace(ARG.musicName, music.getName())
                            .replace(ARG.musicAuthor, music.getAuthor())
                            .replace(ARG.countAll, String.valueOf(PlayRuntime.getMiniVote()));
                        FMusic.side.broadcast(data);
                        FMusic.side.broadcast(
                            FMusic.getMessage().push.bq1.component()
                                .append(FMusic.side.button(FMusic.getMessage().push.bq2, "/music agree")));
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    private static void musicPlayTask() {
        FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.play_thread_start"));
        while (FMusic.isRun) {
            try {
                if (PlayMusic.getListSize() == 0) {
                    Thread.sleep(1000);
                    if (PlayMusic.error >= 10) {
                        Thread.sleep(10000);
                    } else if (FMusic.side.needPlay(true) && PlayMusic.getIdleListSize() > 0) {
                        MusicObj music = PlayMusic.getIdleMusic();
                        if (music != null) {
                            IMusicApi api = FMusic.MUSIC_APIS.get(music.api);
                            if (api != null && !api.isBusy()) {
                                PlayMusic
                                    .addMusic(null, music.id, api, FMusic.getMessage().custom.idle.resolve(), true);
                            }
                        }
                    }
                } else {
                    HudUtils.sendClearHud();
                    HudUtils.sendHudNowData();
                    HudUtils.sendHudTime();
                    HudUtils.sendHudLyricData();
                    FMusic.side.sendHudUtilsAll();
                    PlayMusic.playback = null;
                    PlayMusic.url = null;
                    PlayMusic.nowPlayMusic = PlayMusic.remove(0);
                    if (FMusic.side.onMusicPlay(PlayMusic.nowPlayMusic)) {
                        FMusic.side.broadcastInTask(FMusic.getMessage().musicPlay.cancel);
                        continue;
                    }

                    IMusicApi api = FMusic.MUSIC_APIS.get(PlayMusic.nowPlayMusic.getApi());

                    PlayMusic.url = PlayMusic.nowPlayMusic.getPlayerUrl() == null
                        ? api.getPlayUrl(PlayMusic.nowPlayMusic.getId())
                        : PlayMusic.nowPlayMusic.getPlayerUrl();
                    if (PlayMusic.url == null) {
                        Msg data = FMusic.getMessage().musicPlay.emptyCanPlay;
                        FMusic.side.broadcastInTask(data.replace(ARG.musicId, displayName()));
                        PlayMusic.nowPlayMusic = null;
                        continue;
                    }

                    if (PlayMusic.nowPlayMusic instanceof DirectMusic.Song)
                        PlayMusic.lyric = ((DirectMusic.Song) PlayMusic.nowPlayMusic).lyrics;
                    else if (PlayMusic.nowPlayMusic.getPlayerUrl() == null)
                        PlayMusic.lyric = api.getLyric(PlayMusic.nowPlayMusic.getId());
                    else PlayMusic.lyric = new LyricSave();

                    long length = PlayMusic.nowPlayMusic.getLength();
                    if (length != 0) {
                        // 进度条/总时长用真实时长; 停止倒计时单独加 fixSongTime
                        // (正值 = 给客户端起播延迟/网络留尾巴, 避免服务端按真实时长到点发 STOP 时切掉尾部缓冲)
                        PlayMusic.musicAllTime = length;
                        PlayMusic.musicLessTime = length + FMusic.getConfig().fixSongTime;
                        isPlay = true;
                        FMusicServer.LOGGER.debug(
                            StatCollector.translateToLocalFormatted("fmusic.log.server.play_task", PlayMusic.url));
                        MusicPack.PlayMusicPack playback = new MusicPack.PlayMusicPack(
                            PlayMusic.url,
                            resolvePlayHeaders(api, PlayMusic.nowPlayMusic.getId(), PlayMusic.url));
                        PlayMusic.playback = playback;
                        FMusic.side.sendMusic(playback.data, playback.headers);
                        if (!FMusic.getConfig().mutePlayMessage) {
                            SongInfoObj music = PlayMusic.nowPlayMusic;
                            if (FMusic.getConfig().showInBar) {
                                Msg info = FMusic.getMessage().musicPlay.nowPlay
                                    .replace(ARG.musicName, HudUtils.messageLimit(music.getName()))
                                    .replace(ARG.musicAuthor, HudUtils.messageLimit(music.getAuthor()))
                                    .replace(ARG.musicAl, HudUtils.messageLimit(music.getAl()))
                                    .replace(ARG.musicAlia, HudUtils.messageLimit(music.getAlia()))
                                    .replace(ARG.player, music.getCall());
                                FMusic.side.sendBarInTask(info);
                            } else {
                                Msg info = FMusic.getMessage().musicPlay.nowPlay.replace(ARG.musicName, music.getName())
                                    .replace(ARG.musicAuthor, music.getAuthor())
                                    .replace(ARG.musicAl, music.getAl())
                                    .replace(ARG.musicAlia, music.getAlia())
                                    .replace(ARG.player, music.getCall());
                                FMusic.side.broadcastInTask(info);
                            }
                        }
                        if (PlayMusic.nowPlayMusic.getPicUrl() != null) {
                            FMusic.side.sendPic(PlayMusic.nowPlayMusic.getPicUrl());
                        }
                        if (PlayMusic.nowPlayMusic.isTrial()) {
                            FMusic.side.broadcastInTask(FMusic.getMessage().musicPlay.trail);
                            PlayMusic.musicLessTime = PlayMusic.nowPlayMusic.getTrialInfo().end;
                            PlayMusic.musicNowTime = PlayMusic.nowPlayMusic.getTrialInfo().start;
                        }

                        FMusic.side.updateInfo();

                        while (PlayMusic.musicLessTime > 0) {
                            HudUtils.sendHudNowData();
                            HudUtils.sendHudTime();
                            if (PlayMusic.nowPlayMusic == null
                                || !FMusic.side.needPlay(PlayMusic.nowPlayMusic.isList())) {
                                PlayMusic.musicLessTime = 10;
                            }
                            Thread.sleep(FMusic.getConfig().sendDelay);
                        }
                        FMusic.side.sendStop();
                    } else {
                        Msg data = FMusic.getMessage().musicPlay.emptyCanPlay;
                        FMusic.side.broadcastInTask(data.replace(ARG.musicId, displayName()));
                    }
                    clear();
                }
            } catch (Exception e) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.play_error"));
                e.printStackTrace();
            }
        }
        FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.play_thread_stop"));
    }
}
