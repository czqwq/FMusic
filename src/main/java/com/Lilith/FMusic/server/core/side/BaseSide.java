package com.Lilith.FMusic.server.core.side;

import java.io.File;
import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.TextDecoration;
import net.minecraft.util.StatCollector;

import com.Lilith.FMusic.codec.CommandType;
import com.Lilith.FMusic.codec.HudPosObj;
import com.Lilith.FMusic.codec.MusicPack;
import com.Lilith.FMusic.server.FMusicServer;
import com.Lilith.FMusic.server.core.FMusic;
import com.Lilith.FMusic.server.core.music.PlayMusic;
import com.Lilith.FMusic.server.core.objs.message.Msg;
import com.Lilith.FMusic.server.core.objs.music.PlayerAddMusicObj;
import com.Lilith.FMusic.server.core.objs.music.SongInfoObj;
import com.Lilith.FMusic.server.core.saves.HudSave;

public abstract class BaseSide {

    /**
     * 主线程运行任务
     *
     * @param run 任务
     */
    public abstract void runTask(Runnable run);

    /**
     * 主线程延迟任务
     *
     * @param run   任务
     * @param delay 延迟
     */
    public abstract void runTask(Runnable run, int delay);

    /**
     * 检查权限
     *
     * @param player 用户
     * @return 是否有权限
     */
    public abstract boolean checkPermission(Object player);

    /**
     * 是否为玩家执行指令
     *
     * @param source 命令源
     * @return 是否为玩家
     */
    public abstract boolean isPlayer(Object source);

    /**
     * 检查权限
     *
     * @param player     用户
     * @param permission 权限
     * @return 是否有权限
     */
    public abstract boolean checkPermission(Object player, String permission);

    /**
     * 是否需要播放
     *
     * @return 结果
     */
    public abstract boolean needPlay(boolean islist);

    /**
     * 获取所有玩家
     *
     * @return 玩家列表
     */
    public abstract Collection<?> getPlayers();

    /**
     * 获取玩家名字
     *
     * @param player 玩家
     * @return 名字
     */
    public abstract String getPlayerName(Object player);

    /**
     * 获取玩家所在的服务器
     *
     * @param player 玩家
     * @return 名字
     */
    public abstract String getPlayerServer(Object player);

    /**
     * 向玩家发送数据包
     *
     * @param player 玩家
     * @param pack   数据
     */
    public abstract void send(Object player, MusicPack pack);

    /**
     * 根据名字获取玩家
     *
     * @param player 名字
     * @return 玩家
     */
    public abstract Object getPlayer(String player);

    /**
     * 发送bar消息
     *
     * @param player 玩家
     * @param data   消息
     */
    public abstract void sendBar(Object player, Component data);

    /**
     * 获取插件配置文件夹
     *
     * @return 文件夹
     */
    public abstract File getFolder();

    /**
     * 发送消息
     *
     * @param obj     接受对象
     * @param message 消息
     */
    public abstract void sendMessage(Object obj, Component message);

    /**
     * 当歌曲添加时触发的事件
     *
     * @param obj 歌曲信息
     * @return 是否阻止播放
     */
    public abstract boolean onMusicPlay(SongInfoObj obj);

    /**
     * 当歌曲播放时触发的事件
     *
     * @param obj   发送者
     * @param music 歌曲信息
     * @return 是否阻止添加
     */
    public abstract boolean onMusicAdd(Object obj, PlayerAddMusicObj music);

    /**
     * 广播消息
     *
     * @param data 消息
     */
    public abstract void broadcast(Component data);

    /**
     * 重载
     */
    public final void reload() {
        FMusic.init(getFolder());
    }

    /**
     * 发送歌曲位置信息
     *
     * @param player 用户名
     * @param pos    歌曲位置(毫秒)
     */
    public final void sendPos(String player, int pos) {
        Object player1 = getPlayer(player);
        if (player1 == null) return;
        if (FMusic.isSkip(player, getPlayerServer(player), true)) return;
        try {
            send(player1, new MusicPack.IntMusicPack(CommandType.POS, pos));
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.hud_clear_err"));
            e.printStackTrace();
        }
    }

    /**
     * 发送停止指令
     *
     * @param name 用户名
     */
    public final void sendStop(String name) {
        PlayMusic.removeNowPlayPlayer(name);
        Object player = getPlayer(name);
        if (player == null) return;
        try {
            send(player, new MusicPack(CommandType.STOP));
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.stop_send_err"));
            e.printStackTrace();
        }
    }

    /**
     * 发送停止指令
     */
    public final void sendStop() {
        PlayMusic.clearNowPlayer();
        try {
            for (Object player : getPlayers()) {
                send(player, new MusicPack(CommandType.STOP));
            }
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.stop_send_err"));
            e.printStackTrace();
        }
    }

    /**
     * 向指定玩家发送播放歌曲指令
     *
     * @param player 玩家
     * @param url    地址
     */
    public final void sendMusic(String player, String url) {
        sendMusic(player, url, Collections.emptyMap());
    }

    public final void sendMusic(String player, String url, Map<String, String> headers) {
        FMusicServer.LOGGER
            .debug(StatCollector.translateToLocalFormatted("fmusic.log.server.send_music_direct", player, url));
        PlayMusic.addNowPlayPlayer(player);
        Object player1 = getPlayer(player);
        if (player1 == null) return;
        try {
            if (FMusic.isSkip(player, getPlayerServer(player), false)) return;
            send(
                player1,
                new MusicPack.PlayMusicPack(
                    url,
                    com.Lilith.FMusic.server.core.utils.UrlHeaderMatcher.publicDefaults(url, headers)));
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.music_send_err"));
            e.printStackTrace();
        }
    }

    /**
     * 发送Hud的歌词数据
     *
     * @param pack 数据
     */
    public final void sendHudLyric(MusicPack.LyricMusicPack pack) {
        for (Object player : getPlayers()) {
            String name = getPlayerName(player);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            if (FMusic.isSkip(name, getPlayerServer(player), true)) continue;
            try {
                HudPosObj obj = HudSave.getOrNew(name);
                if (!obj.lyric.enable) continue;
                send(player, pack);
            } catch (Exception e) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.lyric_send_err"));
                e.printStackTrace();
            }
        }
    }

    /**
     * 发送Hud的歌词数据
     */
    public final void sendHudKtv() {
        MusicPack.LyricKtvMusicPack pack = new MusicPack.LyricKtvMusicPack(
            PlayMusic.musicNowTime,
            PlayMusic.lyric.getKtvNow());

        for (Object player : getPlayers()) {
            String name = getPlayerName(player);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            if (FMusic.isSkip(name, getPlayerServer(player), true)) continue;
            try {
                HudPosObj obj = HudSave.getOrNew(name);
                if (!obj.lyric.enable) continue;
                send(player, pack);
            } catch (Exception e) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.lyric_send_err"));
                e.printStackTrace();
            }
        }
    }

    /**
     * 发送Hud的信息数据
     *
     * @param data 数据
     */
    public final void sendHudInfo(String data) {
        for (Object player : getPlayers()) {
            String name = getPlayerName(player);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            if (FMusic.isSkip(name, getPlayerServer(player), true)) continue;
            try {
                HudPosObj obj = HudSave.getOrNew(name);
                if (!obj.info.enable) continue;
                send(player, new MusicPack.StringMusicPack(CommandType.INFO, data));
            } catch (Exception e) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.lyric_info_send_err"));
                e.printStackTrace();
            }
        }
    }

    public final void sendHudTime(MusicPack.TimeMusicPack pack) {
        for (Object player : getPlayers()) {
            String name = getPlayerName(player);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            if (FMusic.isSkip(name, getPlayerServer(player), true)) continue;
            try {
                HudPosObj obj = HudSave.getOrNew(name);
                if (!obj.state.enable) continue;
                send(player, pack);
            } catch (Exception e) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.lyric_info_send_err"));
                e.printStackTrace();
            }
        }
    }

    /**
     * 发送Hud的位置信息
     *
     * @param name 用户名
     */
    public final void sendHudPos(String name) {
        Object player = getPlayer(name);
        if (player == null) return;
        if (FMusic.isSkip(name, null, false)) return;
        try {
            HudPosObj obj = HudSave.getOrNew(name);
            String data = FMusic.gson.toJson(obj);
            send(player, new MusicPack.StringMusicPack(CommandType.HUD_DATA, data));
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.hud_pos_send_err"));
            e.printStackTrace();
        }
    }

    /**
     * 发送Hud数据
     *
     * @param name 用户名
     * @param data 信息
     */
    public final void sendInfo(String name, String data) {
        try {
            Object player = getPlayer(name);
            if (player == null) return;
            if (FMusic.isSkip(name, getPlayerServer(player), true)) return;
            send(player, new MusicPack.StringMusicPack(CommandType.INFO, data));
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.stop_send_err"));
            e.printStackTrace();
        }
    }

    /**
     * 发送Hud数据
     *
     * @param name 用户名
     * @param pack 数据
     */
    public final void sendLyric(String name, MusicPack.LyricMusicPack pack) {
        try {
            Object player = getPlayer(name);
            if (player == null) return;
            if (FMusic.isSkip(name, getPlayerServer(player), true)) return;
            send(player, pack);
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.stop_send_err"));
            e.printStackTrace();
        }
    }

    /**
     * 发送Hud位置数据
     */
    public final void sendHudUtilsAll() {
        for (Object player : getPlayers()) {
            String name = getPlayerName(player);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            try {
                HudPosObj obj = HudSave.getOrNew(name);
                String data = FMusic.gson.toJson(obj);
                send(player, new MusicPack.StringMusicPack(CommandType.HUD_DATA, data));
            } catch (Exception e1) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.data_send_err"));
                e1.printStackTrace();
            }
        }
    }

    /**
     * 发送Bar数据
     *
     * @param data 数据
     */
    public final void sendBar(Component data) {
        for (Object player : getPlayers()) {
            String name = getPlayerName(player);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            try {
                if (FMusic.isSkip(name, getPlayerServer(player), true)) continue;
                sendBar(player, data);
            } catch (Exception e1) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.data_send_err"));
                e1.printStackTrace();
            }
        }
    }

    /**
     * 发送播放歌曲指令
     *
     * @param url 歌曲Url
     */
    public final void sendMusic(String url) {
        sendMusic(url, Collections.emptyMap());
    }

    public final void sendMusic(String url, Map<String, String> headers) {
        MusicPack.PlayMusicPack playback = new MusicPack.PlayMusicPack(
            url,
            com.Lilith.FMusic.server.core.utils.UrlHeaderMatcher.publicDefaults(url, headers));
        FMusicServer.LOGGER
            .debug(StatCollector.translateToLocalFormatted("fmusic.log.server.send_music_broadcast", url));
        for (Object player : getPlayers()) {
            String name = getPlayerName(player);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            if (FMusic.isSkip(name, getPlayerServer(player), false)) continue;
            try {
                send(player, playback);
                PlayMusic.addNowPlayPlayer(name);
            } catch (Exception e) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.music_send_err"));
                e.printStackTrace();
            }
        }
    }

    /**
     * 发送图片数据指令
     *
     * @param url 图片地址
     */
    public final void sendPic(String url) {
        for (Object player : getPlayers()) {
            String name = getPlayerName(player);
            if (name == null) continue;
            name = name.toLowerCase(Locale.ROOT);
            if (FMusic.isSkip(name, getPlayerServer(player), true)) continue;
            HudPosObj obj = HudSave.getOrNew(name);
            if (!obj.pic.enable) continue;
            try {
                send(player, new MusicPack.StringMusicPack(CommandType.IMG, url));
            } catch (Exception e) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.img_send_err"));
                e.printStackTrace();
            }
        }
    }

    /**
     * 发送图片数据指令
     *
     * @param player 用户名
     * @param url    图片地址
     */
    public final void sendPic(String player, String url) {
        Object player1 = getPlayer(player);
        if (player1 == null) return;
        if (FMusic.isSkip(player, getPlayerServer(player), true)) return;
        try {
            send(player1, new MusicPack.StringMusicPack(CommandType.IMG, url));
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.img_send_err"));
            e.printStackTrace();
        }
    }

    /**
     * 清理Hud数据
     *
     * @param name 用户名
     */
    public final void clearHud(String name) {
        Object player = getPlayer(name);
        if (player == null) return;
        try {
            send(player, new MusicPack(CommandType.CLEAR));
        } catch (Exception e) {
            FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.hud_clear_err"));
            e.printStackTrace();
        }
    }

    /**
     * 清理Hud数据
     */
    public final void clearHud() {
        for (Object player : getPlayers()) {
            try {
                send(player, new MusicPack(CommandType.CLEAR));
            } catch (Exception e) {
                FMusic.log.data(StatCollector.translateToLocal("fmusic.log.core.hud_clear_err"));
                e.printStackTrace();
            }
        }
    }

    /**
     * 在主线程中广播消息
     *
     * @param data 消息
     */
    public final void broadcastInTask(Component data) {
        runTask(() -> broadcast(data));
    }

    /**
     * 在主线程中广播消息
     *
     * @param data 消息
     */
    public final void broadcastInTask(String data) {
        broadcastInTask(miniMessage(data));
    }

    /**
     * 在主线程广播 i18n 消息
     *
     * @param msg 消息
     */
    public final void broadcastInTask(Msg msg) {
        broadcastInTask(msg.component());
    }

    /**
     * 在主线程更新信息栏 (i18n)
     *
     * @param msg 消息
     */
    public final void sendBarInTask(Msg msg) {
        sendBarInTask(msg.component());
    }

    /**
     * 可点击按钮: 文本走 i18n, 点击执行指令 (run_command)
     *
     * @param label   按钮文本
     * @param command 点击执行的指令
     * @return 组件
     */
    public final Component button(Msg label, String command) {
        return label.component()
            .decorate(TextDecoration.UNDERLINED)
            .clickEvent(ClickEvent.runCommand(command));
    }

    /**
     * 可点击按钮: 文本走 i18n, 点击把指令<b>填入聊天框</b> (suggest_command)
     *
     * @param label   按钮文本
     * @param command 点击填入的指令
     * @return 组件
     */
    public final Component suggestButton(Msg label, String command) {
        return label.component()
            .decorate(TextDecoration.UNDERLINED)
            .clickEvent(ClickEvent.suggestCommand(command));
    }

    /**
     * 在主线程发送消息
     *
     * @param obj     接受对象
     * @param message 消息
     */
    public final void sendMessageTask(Object obj, String message) {
        runTask(() -> sendMessage(obj, miniMessage(message)));
    }

    /**
     * 在主线程发送 i18n 消息 (服务端只发 key + 参数, 各客户端按自己的语言渲染)
     *
     * @param obj 接受对象
     * @param msg 消息
     */
    public final void sendMessageTask(Object obj, Msg msg) {
        runTask(() -> sendMessage(obj, msg.component()));
    }

    /**
     * 广播消息
     *
     * @param data 消息
     */
    public final void broadcast(String data) {
        broadcast(miniMessage(data));
    }

    /**
     * 广播 i18n 消息
     *
     * @param msg 消息
     */
    public final void broadcast(Msg msg) {
        broadcast(msg.component());
    }

    /**
     * 发送消息
     *
     * @param obj     接受对象
     * @param message 消息
     */
    public final void sendMessage(Object obj, String message) {
        sendMessage(obj, miniMessage(message));
    }

    /**
     * 发送 i18n 消息
     *
     * @param obj 接受对象
     * @param msg 消息
     */
    public final void sendMessage(Object obj, Msg msg) {
        sendMessage(obj, msg.component());
    }

    /**
     * 按玩家名发送消息 (上游 AllMusic 兼容重载, 投票等照搬代码使用)
     *
     * @param name    玩家名
     * @param message 消息
     */
    public final void sendMessage(String name, String message) {
        Object player = getPlayer(name);
        if (player == null) {
            return;
        }
        sendMessage(player, miniMessage(message));
    }

    /**
     * 按玩家名发送 i18n 消息 (上游 AllMusic 兼容重载)
     *
     * @param name 玩家名
     * @param msg  消息
     */
    public final void sendMessage(String name, Msg msg) {
        Object player = getPlayer(name);
        if (player == null) {
            return;
        }
        sendMessage(player, msg.component());
    }

    public abstract Component miniMessage(String input);

    public abstract Component miniMessageRun(String input, String command);

    public abstract Component miniMessageSuggest(String input, String command);

    /**
     * 更新信息
     */
    public void updateInfo() {

    }

    /**
     * 更新歌词
     */
    public void updateLyric() {

    }

    /**
     * BC发送ping包
     */
    public void ping() {

    }

    /***
     * 在主线程中广播
     *
     * @param data 数据
     */
    public void sendBarInTask(Component data) {
        runTask(() -> sendBar(data));
    }

    /***
     * 在主线程中广播
     *
     * @param data 数据
     */
    public void sendBarInTask(String data) {
        sendBarInTask(miniMessage(data));
    }
}
