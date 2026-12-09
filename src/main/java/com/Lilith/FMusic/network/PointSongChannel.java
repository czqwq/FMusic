package com.Lilith.FMusic.network;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.entity.player.EntityPlayerMP;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.Lilith.FMusic.codec.PlayHeaders;

import cpw.mods.fml.common.network.FMLEventChannel;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import cpw.mods.fml.relauncher.Side;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/**
 * 「右键 → 发送到点歌系统」用的独立信道 (fmusic:req)。
 *
 * <p>
 * 不和已有的 {@code fmusic:channel} 混传: 旧信道的载荷是 {@code CommandType} 序号 + 字段,
 * 老版本客户端/服务端不认识新类型, 混进去只会解析出乱码。这里自带协议版本号, 版本对不上就整包丢弃,
 * 老客户端/老服务端既不认这个信道也就不会崩。
 *
 * <p>
 * 三条消息:
 * <ul>
 * <li>服务端 → 客户端 {@link #TYPE_FEATURE}: 进服后告诉客户端本服务端支不支持点歌;</li>
 * <li>客户端 → 服务端 {@link #TYPE_REQUEST}: 音源 ID + 歌曲 ID;</li>
 * <li>服务端 → 客户端 {@link #TYPE_RESULT}: 状态码 + 歌名 + 作者。</li>
 * </ul>
 *
 * <p>
 * 载荷格式 (大端): byte 协议版本, byte 类型, 之后按类型写字段; 字符串 = int 长度 + UTF-8 字节
 * (-1 表示 null)。FML 1.7.10 出站时会用 {@code payload.array()} 取整个底层数组 (含未写满的容量),
 * 所以发送前先把可读部分裁剪成精确的 byte[]。
 *
 * <p>
 * 一个 JVM 里同名通道只能创建一次 (第二次会抛 "That channel is already registered"), 因此
 * {@link #init(Object)} 做成幂等的: 客户端和集成服务器在同一个 JVM 里各注册自己的 handler 即可。
 */
public final class PointSongChannel {

    /** 信道名, 必须和客户端完全一致 */
    public static final String NAME = "fmusic:req";

    /** 载荷协议版本, 对不上直接当坏包丢弃 */
    public static final byte PROTOCOL = 1;

    /** 服务端 → 客户端: 是否支持右键点歌 */
    public static final byte TYPE_FEATURE = 0;
    /** 客户端 → 服务端: 点歌请求 */
    public static final byte TYPE_REQUEST = 1;
    /** 服务端 → 客户端: 点歌结果 */
    public static final byte TYPE_RESULT = 2;
    /** 客户端请求 FMusic 当前播放 / 队列 / 投票快照。 */
    public static final byte TYPE_STATE_REQUEST = 3;
    /** 服务端返回当前播放 / 队列 / 投票快照。 */
    public static final byte TYPE_STATE = 4;
    /** 客户端请求投票动作。 */
    public static final byte TYPE_ACTION_REQUEST = 7;
    /** 服务端返回投票动作结果。 */
    public static final byte TYPE_ACTION_RESULT = 8;
    public static final byte TYPE_QUALITY_REQUEST = 9;
    public static final byte TYPE_QUALITY_RESULT = 10;

    public static final byte ACTION_SWITCH = 1;
    public static final byte ACTION_PUSH = 2;
    public static final byte ACTION_AGREE = 3;
    public static final byte ACTION_CANCEL_SWITCH = 4;
    public static final byte ACTION_CANCEL_PUSH = 5;

    /** 点歌成功 */
    public static final String STATUS_SUCCESS = "SUCCESS";
    /** 没有 fmusic.addmusic 权限 */
    public static final String STATUS_PERMISSION_DENIED = "PERMISSION_DENIED";
    /** 钱不够 */
    public static final String STATUS_NO_MONEY = "NO_MONEY";
    /** 包内容非法 (缺字段 / 字段超长) */
    public static final String STATUS_BAD_REQUEST = "BAD_REQUEST";

    /** 单个字符串上限 (字符数), 防止坏包塞超大字符串 */
    private static final int MAX_STRING = 2048;
    private static final int MAX_LYRIC_LINES = 2048;
    private static final int MAX_STATE_BYTES = 240 * 1024;
    private static final int TRACK_KEY_BYTES = 32;

    private static final Logger LOGGER = LogManager.getLogger("FMusic PointSong");

    /**
     * 静态单例: 同 JVM 里客户端 handler 和服务端 handler 都注册到这一个通道的事件总线上。
     */
    private static volatile FMLEventChannel channel;

    private PointSongChannel() {}

    /**
     * 创建/复用信道并注册 handler (幂等: 重复调用只会多注册 handler, 不会重复建通道)。
     *
     * @param handler 带 {@code @SubscribeEvent} 方法的对象
     */
    public static synchronized void init(Object handler) {
        if (channel == null) {
            channel = NetworkRegistry.INSTANCE.newEventDrivenChannel(NAME);
        }
        if (handler != null) {
            // EventBus.register 对同一个对象重复注册是幂等的
            channel.register(handler);
        }
    }

    /**
     * 客户端 → 服务端: 请求把这首歌加进点歌队列。
     *
     * @param apiId   音源 ID (netapi/qqmusic/kugou)
     * @param musicId 歌曲 ID
     */
    public static void sendRequest(String apiId, String musicId) {
        FMLEventChannel bus = channel;
        if (bus == null) {
            LOGGER.warn("[PointSong] channel is not initialized, request dropped");
            return;
        }
        try {
            ByteBuf buf = Unpooled.buffer();
            buf.writeByte(PROTOCOL);
            buf.writeByte(TYPE_REQUEST);
            writeString(buf, apiId);
            writeString(buf, musicId);
            bus.sendToServer(packet(buf, Side.SERVER));
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to send a point-song request", t);
        }
    }

    /**
     * 服务端 → 客户端: 告诉客户端本服务端支不支持点歌。
     *
     * @param player    目标玩家
     * @param supported 是否支持
     */
    public static void sendFeature(EntityPlayerMP player, boolean supported) {
        FMLEventChannel bus = channel;
        if (bus == null || player == null) {
            return;
        }
        try {
            ByteBuf buf = Unpooled.buffer();
            buf.writeByte(PROTOCOL);
            buf.writeByte(TYPE_FEATURE);
            buf.writeByte(supported ? 1 : 0);
            buf.writeBoolean(supported);
            bus.sendTo(packet(buf, Side.CLIENT), player);
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to send the feature packet", t);
        }
    }

    /**
     * 服务端 → 客户端: 点歌结果。
     *
     * <p>
     * 歌名/作者为空时填空串而不是 null: 客户端把它们直接拼进提示文本里, null 会在那边炸空指针。
     *
     * @param player   目标玩家
     * @param status   状态码 (见 {@link #STATUS_SUCCESS} 等)
     * @param songName 歌名, 可为 null
     * @param author   作者, 可为 null
     */
    public static void sendResult(EntityPlayerMP player, String status, String songName, String author) {
        FMLEventChannel bus = channel;
        if (bus == null || player == null) {
            return;
        }
        try {
            ByteBuf buf = Unpooled.buffer();
            buf.writeByte(PROTOCOL);
            buf.writeByte(TYPE_RESULT);
            writeString(buf, status == null ? "" : status);
            writeString(buf, songName == null ? "" : songName);
            writeString(buf, author == null ? "" : author);
            bus.sendTo(packet(buf, Side.CLIENT), player);
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to send a point-song result", t);
        }
    }

    public static void requestState(long lyricRevision) {
        FMLEventChannel bus = channel;
        if (bus == null) return;
        try {
            ByteBuf buf = Unpooled.buffer()
                .writeByte(PROTOCOL)
                .writeByte(TYPE_STATE_REQUEST);
            buf.writeLong(lyricRevision);
            bus.sendToServer(packet(buf, Side.SERVER));
        } catch (RuntimeException e) {
            LOGGER.warn("[PointSong] failed to request state", e);
        }
    }

    public static void requestAction(byte action, String apiId, String musicId) {
        FMLEventChannel bus = channel;
        if (bus == null) return;
        try {
            ByteBuf buf = Unpooled.buffer();
            buf.writeByte(PROTOCOL);
            buf.writeByte(TYPE_ACTION_REQUEST);
            buf.writeByte(action);
            writeString(buf, apiId == null ? "" : apiId);
            writeString(buf, musicId == null ? "" : musicId);
            bus.sendToServer(packet(buf, Side.SERVER));
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to send action request", t);
        }
    }

    public static byte[] trackKey(String url) {
        try {
            return MessageDigest.getInstance("SHA-256")
                .digest(url.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void requestQuality(long serial, String originalUrl, PointSongQuality quality) {
        FMLEventChannel bus = channel;
        if (bus == null) return;
        try {
            ByteBuf buf = Unpooled.buffer()
                .writeByte(PROTOCOL)
                .writeByte(TYPE_QUALITY_REQUEST);
            buf.writeLong(serial)
                .writeByte(quality.ordinal())
                .writeBytes(trackKey(originalUrl));
            bus.sendToServer(packet(buf, Side.SERVER));
        } catch (RuntimeException e) {
            LOGGER.warn("[PointSong] failed to request audio quality", e);
        }
    }

    public static void sendQuality(EntityPlayerMP player, long serial, String url, Map<String, String> headers) {
        sendQuality(player, serial, url, headers, -1L);
    }

    public static void sendQuality(EntityPlayerMP player, long serial, String url, Map<String, String> headers,
        long positionMs) {
        FMLEventChannel bus = channel;
        if (bus == null || player == null) return;
        try {
            ByteBuf buf = Unpooled.buffer()
                .writeByte(PROTOCOL)
                .writeByte(TYPE_QUALITY_RESULT)
                .writeLong(serial);
            writeString(buf, url == null ? "" : url);
            Map<String, String> safe = PlayHeaders.sanitize(headers);
            buf.writeInt(safe.size());
            safe.forEach((name, value) -> {
                writeString(buf, name);
                writeString(buf, value);
            });
            // Older clients stop reading after the headers.
            if (positionMs >= 0) buf.writeLong(positionMs);
            bus.sendTo(packet(buf, Side.CLIENT), player);
        } catch (RuntimeException e) {
            LOGGER.warn("[PointSong] failed to send audio quality", e);
        }
    }

    public static void sendState(EntityPlayerMP player, Snapshot snapshot) {
        FMLEventChannel bus = channel;
        if (bus == null || player == null || snapshot == null) return;
        try {
            ByteBuf buf = Unpooled.buffer();
            buf.writeByte(PROTOCOL);
            buf.writeByte(TYPE_STATE);
            buf.writeBoolean(snapshot.current != null);
            if (snapshot.current != null) writeItem(buf, snapshot.current);
            buf.writeLong(snapshot.positionMs);
            buf.writeLong(snapshot.durationMs);
            List<Item> queue = snapshot.queue == null ? Collections.emptyList() : snapshot.queue;
            buf.writeInt(Math.min(queue.size(), 256));
            for (int i = 0; i < queue.size() && i < 256; i++) writeItem(buf, queue.get(i));
            Vote vote = snapshot.vote;
            buf.writeBoolean(vote != null);
            if (vote != null) {
                buf.writeByte(vote.type);
                writeString(buf, vote.api);
                writeString(buf, vote.id);
                writeString(buf, vote.sender);
                buf.writeInt(vote.agree);
                buf.writeInt(vote.need);
                buf.writeInt(vote.remain);
                buf.writeInt(vote.queued);
            }
            buf.writeLong(snapshot.lyricRevision);
            buf.writeBoolean(snapshot.lyrics != null);
            if (snapshot.lyrics != null) {
                int countAt = buf.writerIndex();
                buf.writeInt(0);
                int count = 0;
                for (LyricLine line : snapshot.lyrics) {
                    if (count >= MAX_LYRIC_LINES) break;
                    int start = buf.writerIndex();
                    buf.writeLong(line.start);
                    writeDisplayString(buf, line.lyric);
                    writeDisplayString(buf, line.translation);
                    if (buf.writerIndex() > MAX_STATE_BYTES) {
                        buf.writerIndex(start);
                        break;
                    }
                    count++;
                }
                buf.setInt(countAt, count);
            }
            bus.sendTo(packet(buf, Side.CLIENT), player);
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to send state", t);
        }
    }

    public static void sendActionResult(EntityPlayerMP player, String status, String message) {
        FMLEventChannel bus = channel;
        if (bus == null || player == null) return;
        try {
            ByteBuf buf = Unpooled.buffer();
            buf.writeByte(PROTOCOL);
            buf.writeByte(TYPE_ACTION_RESULT);
            writeString(buf, status);
            writeString(buf, message);
            bus.sendTo(packet(buf, Side.CLIENT), player);
        } catch (Throwable t) {
            LOGGER.warn("[PointSong] failed to send action result", t);
        }
    }

    private static void writeItem(ByteBuf buf, Item item) {
        writeString(buf, item.api);
        writeString(buf, item.id);
        writeDisplayString(buf, item.name);
        writeDisplayString(buf, item.author);
        writeDisplayString(buf, item.requester);
        buf.writeLong(item.lengthMs);
    }

    private static void writeDisplayString(ByteBuf buf, String text) {
        writeString(buf, text == null ? "" : text.substring(0, Math.min(text.length(), 180)));
    }

    /**
     * 解析一个数据包。
     *
     * <p>
     * 跑在网络线程: 任何异常 (版本不对、字段缺失、包被截断) 都只返回 null, 绝不往外抛。
     *
     * @param packet 收到的原始包
     * @return 解析结果, 不是我们的包/坏包返回 null
     */
    public static Message read(FMLProxyPacket packet) {
        if (packet == null) {
            return null;
        }
        try {
            ByteBuf payload = packet.payload();
            if (payload == null) {
                return null;
            }
            int size = payload.readableBytes();
            if (size < 2 || size > 1024 * 1024) {
                return null;
            }
            ByteBuf buf = payload.duplicate();

            if (buf.readByte() != PROTOCOL) {
                return null;
            }
            Message message = new Message();
            message.type = buf.readByte();
            switch (message.type) {
                case TYPE_FEATURE:
                    if (buf.readableBytes() < 1) {
                        return null;
                    }
                    message.supported = buf.readByte() != 0;
                    message.panel = buf.isReadable() && buf.readBoolean();
                    return message;
                case TYPE_REQUEST:
                    message.apiId = readString(buf);
                    message.musicId = readString(buf);
                    if (message.apiId == null || message.musicId == null) {
                        return null;
                    }
                    return message;
                case TYPE_RESULT:
                    message.status = readString(buf);
                    message.songName = readString(buf);
                    message.author = readString(buf);
                    // 发送侧三个字段总会写全; 缺任何一个都当坏包, 免得把 null 传给 Kotlin 侧的非空参数
                    if (message.status == null || message.songName == null || message.author == null) {
                        return null;
                    }
                    return message;
                case TYPE_STATE_REQUEST:
                    message.lyricRevision = buf.readLong();
                    return message;
                case TYPE_STATE:
                    message.current = buf.readBoolean() ? readItem(buf) : null;
                    message.positionMs = buf.readLong();
                    message.durationMs = buf.readLong();
                    int queueCount = readCount(buf, 256);
                    message.queue = new ArrayList<Item>(queueCount);
                    for (int i = 0; i < queueCount; i++) message.queue.add(readItem(buf));
                    if (buf.readBoolean()) {
                        message.vote = new Vote();
                        message.vote.type = buf.readByte();
                        message.vote.api = readString(buf);
                        message.vote.id = readString(buf);
                        message.vote.sender = readString(buf);
                        message.vote.agree = buf.readInt();
                        message.vote.need = buf.readInt();
                        message.vote.remain = buf.readInt();
                        message.vote.queued = buf.readInt();
                    }
                    message.lyricRevision = buf.readLong();
                    if (buf.readBoolean()) {
                        int lyricCount = readCount(buf, MAX_LYRIC_LINES);
                        message.lyrics = new ArrayList<>(lyricCount);
                        for (int i = 0; i < lyricCount; i++) {
                            message.lyrics.add(new LyricLine(buf.readLong(), readString(buf), readString(buf)));
                        }
                    }
                    return message;
                case TYPE_ACTION_REQUEST:
                    if (buf.readableBytes() < 1) return null;
                    message.action = buf.readByte();
                    message.apiId = readString(buf);
                    message.musicId = readString(buf);
                    return message.apiId == null || message.musicId == null ? null : message;
                case TYPE_ACTION_RESULT:
                    message.status = readString(buf);
                    message.message = readString(buf);
                    return message.status == null || message.message == null ? null : message;
                case TYPE_QUALITY_REQUEST:
                    message.serial = buf.readLong();
                    int quality = buf.readUnsignedByte();
                    if (quality <= 0 || quality >= PointSongQuality.values().length) return null;
                    message.quality = PointSongQuality.values()[quality];
                    message.trackKey = new byte[TRACK_KEY_BYTES];
                    buf.readBytes(message.trackKey);
                    return message;
                case TYPE_QUALITY_RESULT:
                    message.serial = buf.readLong();
                    message.url = readString(buf);
                    if (message.url == null) return null;
                    int headerCount = readCount(buf, 5);
                    Map<String, String> headers = new LinkedHashMap<>();
                    for (int i = 0; i < headerCount; i++) headers.put(readString(buf), readString(buf));
                    message.headers = PlayHeaders.sanitize(headers);
                    message.positionMs = buf.isReadable(Long.BYTES) ? buf.readLong() : -1L;
                    return message;
                default:
                    return null;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 包一层 FMLProxyPacket: 只带可读部分 (FML 出站走的是 {@code payload.array()}, 不裁剪会把
     * 底层数组里没写满的 0 一起发出去)。
     */
    private static FMLProxyPacket packet(ByteBuf buf, Side target) {
        byte[] data = new byte[buf.readableBytes()];
        buf.readBytes(data);
        FMLProxyPacket packet = new FMLProxyPacket(Unpooled.wrappedBuffer(data), NAME);
        packet.setTarget(target);
        return packet;
    }

    private static void writeString(ByteBuf buf, String text) {
        if (text == null) {
            buf.writeInt(-1);
            return;
        }
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        buf.writeInt(data.length);
        buf.writeBytes(data);
    }

    private static String readString(ByteBuf buf) {
        if (buf.readableBytes() < 4) {
            return null;
        }
        int length = buf.readInt();
        // -1 = null; 其余负数/超过上限/超过剩余长度都当坏包
        if (length < 0 || length > MAX_STRING * 4 || length > buf.readableBytes()) {
            return null;
        }
        if (length == 0) {
            return "";
        }
        byte[] data = new byte[length];
        buf.readBytes(data);
        return new String(data, StandardCharsets.UTF_8);
    }

    private static int readCount(ByteBuf buf, int max) {
        if (buf.readableBytes() < 4) throw new IllegalArgumentException("missing count");
        int count = buf.readInt();
        if (count < 0 || count > max) throw new IllegalArgumentException("bad count");
        return count;
    }

    private static Item readItem(ByteBuf buf) {
        Item item = new Item();
        item.api = readString(buf);
        item.id = readString(buf);
        item.name = readString(buf);
        item.author = readString(buf);
        item.requester = readString(buf);
        item.lengthMs = buf.readLong();
        if (item.api == null || item.id == null || item.name == null || item.author == null || item.requester == null)
            throw new IllegalArgumentException("bad item");
        return item;
    }

    /** 解析出来的一条消息 (一条包里只有一个) */
    public static final class Message {

        /** {@link #TYPE_FEATURE} / {@link #TYPE_REQUEST} / {@link #TYPE_RESULT} */
        public byte type;
        /** TYPE_FEATURE: 服务端是否支持点歌 */
        public boolean supported;
        public boolean panel;
        /** TYPE_REQUEST: 音源 ID */
        public String apiId;
        /** TYPE_REQUEST: 歌曲 ID */
        public String musicId;
        /** TYPE_RESULT: 状态码 */
        public String status;
        /** TYPE_RESULT: 歌名 (可能为空串) */
        public String songName;
        /** TYPE_RESULT: 作者 (可能为空串) */
        public String author;
        public byte action;
        public String message;
        public Item current;
        public long positionMs, durationMs, lyricRevision;
        public List<Item> queue;
        public Vote vote;
        public List<LyricLine> lyrics;
        public PointSongQuality quality;
        public long serial;
        public byte[] trackKey;
        public String url;
        public Map<String, String> headers;
    }

    public static class Item {

        public String api, id, name, author, requester;
        public long lengthMs;

        public Item() {}

        public Item(String api, String id, String name, String author, String requester, long lengthMs) {
            this.api = api;
            this.id = id;
            this.name = name;
            this.author = author;
            this.requester = requester;
            this.lengthMs = lengthMs;
        }
    }

    public static class Vote {

        public byte type;
        public String api, id, sender;
        public int agree, need, remain, queued;
    }

    public static class LyricLine {

        public long start;
        public String lyric, translation;

        public LyricLine() {}

        public LyricLine(long start, String lyric, String translation) {
            this.start = start;
            this.lyric = lyric;
            this.translation = translation;
        }
    }

    public static class Snapshot {

        public Item current;
        public long positionMs, durationMs, lyricRevision;
        public List<Item> queue;
        public Vote vote;
        public List<LyricLine> lyrics;
    }
}
