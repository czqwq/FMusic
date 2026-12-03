package com.Lilith.FMusic.codec;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

public class MusicPacketCodec {

    // Existing readers consume only the URL. Appending metadata retains both the PLAY ordinal and its URL encoding.
    private static final int PLAY_HEADER_MARKER = 0x464D4801;
    public static final CommandType[] types = CommandType.values();

    public static ByteBuf pack(MusicPack pack) {
        ByteBuf buf = Unpooled.buffer(0);
        pack(buf, pack);
        return buf;
    }

    public static void pack(ByteBuf buf, MusicPack pack) {
        buf.writeByte(pack.type.ordinal());
        switch (pack.type) {
            case HUD_DATA:
            case INFO:
            case IMG:
            case PLAY:
                MusicPack.StringMusicPack pack1 = (MusicPack.StringMusicPack) pack;
                writeString(buf, pack1.data);
                if (pack instanceof MusicPack.PlayMusicPack) {
                    Map<String, String> headers = ((MusicPack.PlayMusicPack) pack).headers;
                    if (!headers.isEmpty()) {
                        buf.writeInt(PLAY_HEADER_MARKER);
                        buf.writeByte(headers.size());
                        headers.forEach((name, value) -> {
                            writeString(buf, name);
                            writeString(buf, value);
                        });
                    }
                }
                break;
            case LYRIC:
                MusicPack.LyricMusicPack pack2 = (MusicPack.LyricMusicPack) pack;
                writeString(buf, pack2.lyric);
                writeString(buf, pack2.tlyric);
                writeString(buf, pack2.klyric);
                break;
            case LYRIC_KTV:
                MusicPack.LyricKtvMusicPack pack3 = (MusicPack.LyricKtvMusicPack) pack;
                if (pack3.data == null) {
                    buf.writeLong(-1);
                } else {
                    buf.writeLong(pack3.time)
                        .writeLong(pack3.data.start)
                        .writeLong(pack3.data.time)
                        .writeInt(pack3.data.charCount)
                        .writeInt(pack3.data.items.size());
                    for (KtvLyricObj.KtvItem item : pack3.data.items) {
                        buf.writeLong(item.start)
                            .writeLong(item.time);
                        writeString(buf, item.key);
                    }
                }
                break;
            case POS:
                MusicPack.IntMusicPack pack4 = (MusicPack.IntMusicPack) pack;
                buf.writeInt(pack4.data);
                break;
            case TIME:
                MusicPack.TimeMusicPack pack5 = (MusicPack.TimeMusicPack) pack;
                buf.writeLong(pack5.time)
                    .writeLong(pack5.now);
                break;
        }
    }

    private static void writeString(ByteBuf buf, String text) {
        byte[] temp = text.getBytes(StandardCharsets.UTF_8);
        buf.writeInt(temp.length);
        buf.writeBytes(temp);
    }

    private static String readString(ByteBuf buf) {
        return readString(buf, Integer.MAX_VALUE);
    }

    private static String readString(ByteBuf buf, int limit) {
        int size = buf.readInt();
        if (size < 0 || size > limit || size > buf.readableBytes()) {
            throw new IllegalArgumentException("Invalid music packet string length");
        }
        byte[] temp = new byte[size];
        buf.readBytes(temp);

        return new String(temp, StandardCharsets.UTF_8);
    }

    private static Map<String, String> readPlayHeaders(ByteBuf buf) {
        if (buf.readableBytes() < 5 || buf.readInt() != PLAY_HEADER_MARKER) return Collections.emptyMap();
        int count = buf.readUnsignedByte();
        if (count > PlayHeaders.MAX_HEADERS) return Collections.emptyMap();
        Map<String, String> headers = new LinkedHashMap<>();
        try {
            for (int i = 0; i < count; i++) headers.put(readString(buf, 32), readString(buf, PlayHeaders.MAX_VALUE));
            return buf.isReadable() ? Collections.emptyMap() : headers;
        } catch (IndexOutOfBoundsException | IllegalArgumentException ignored) {
            return Collections.emptyMap();
        }
    }

    public static MusicPack decode(ByteBuf buf) {
        byte type = buf.readByte();
        if (type >= types.length || type < 0) {
            buf.clear();
            return new MusicPack(CommandType.STOP);
        }
        CommandType type1 = types[type];
        MusicPack pack;
        switch (type1) {
            case PLAY:
                pack = new MusicPack.PlayMusicPack(readString(buf), readPlayHeaders(buf));
                break;
            case INFO:
            case IMG:
            case HUD_DATA:
                pack = new MusicPack.StringMusicPack(type1, readString(buf));
                break;
            case LYRIC:
                pack = new MusicPack.LyricMusicPack(readString(buf), readString(buf), readString(buf));
                break;
            case LYRIC_KTV:
                KtvLyricObj ktv = null;
                long state = buf.readLong();
                if (state != -1) {
                    ktv = new KtvLyricObj();
                    ktv.start = buf.readLong();
                    ktv.time = buf.readLong();
                    ktv.charCount = buf.readInt();
                    ktv.items = new ArrayList<>();
                    int size = buf.readInt();
                    for (int i = 0; i < size; i++) {
                        KtvLyricObj.KtvItem item = new KtvLyricObj.KtvItem();
                        item.start = buf.readLong();
                        item.time = buf.readLong();
                        item.key = readString(buf);
                        ktv.items.add(item);
                    }
                }
                pack = new MusicPack.LyricKtvMusicPack(state, ktv);
                break;
            case POS:
                pack = new MusicPack.IntMusicPack(type1, buf.readInt());
                break;
            case TIME:
                pack = new MusicPack.TimeMusicPack(buf.readLong(), buf.readLong());
                break;
            default:
                pack = new MusicPack(type1);
        }
        buf.clear();

        return pack;
    }
}
