package com.Lilith.FMusic.network;

import java.util.UUID;

import net.minecraft.entity.player.EntityPlayerMP;

import cpw.mods.fml.common.network.FMLEventChannel;
import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.internal.FMLProxyPacket;
import cpw.mods.fml.relauncher.Side;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

/** Versioned, bounded chunks stay below the 1.7.10 custom-payload limit in both directions. */
public final class LocalMediaChannel {

    public static final int FEATURE = 0, BEGIN = 1, DATA = 2, ACK = 3, GET = 4, OFFER = 5, ERROR = 6;
    public static final int CHUNK = 24 * 1024, WINDOW = CHUNK * 16;
    public static final UUID NONE = new UUID(0, 0);
    private static FMLEventChannel channel;

    private LocalMediaChannel() {}

    public static synchronized void init(Object handler) {
        if (channel == null) channel = NetworkRegistry.INSTANCE.newEventDrivenChannel("fmusic:media");
        channel.register(handler);
    }

    public static void send(EntityPlayerMP player, int type, UUID id, int offset, int total, byte[] data) {
        if (data == null) data = new byte[0];
        if (data.length > CHUNK) throw new IllegalArgumentException("Media chunk too large");
        ByteBuf buf = Unpooled.buffer(30 + data.length);
        buf.writeByte(1)
            .writeByte(type)
            .writeLong(id.getMostSignificantBits())
            .writeLong(id.getLeastSignificantBits());
        buf.writeInt(offset)
            .writeInt(total)
            .writeInt(data.length)
            .writeBytes(data);
        FMLProxyPacket packet = new FMLProxyPacket(buf, "fmusic:media");
        packet.setTarget(player == null ? Side.SERVER : Side.CLIENT);
        if (player == null) channel.sendToServer(packet);
        else channel.sendTo(packet, player);
    }

    public static Message read(FMLProxyPacket packet) {
        try {
            ByteBuf buf = packet.payload()
                .duplicate();
            if (buf.readableBytes() < 30 || buf.readableBytes() > 30 + CHUNK || buf.readByte() != 1) return null;
            int type = buf.readUnsignedByte();
            UUID id = new UUID(buf.readLong(), buf.readLong());
            int offset = buf.readInt(), total = buf.readInt(), size = buf.readInt();
            if (size < 0 || size > CHUNK || size != buf.readableBytes()) return null;
            byte[] data = new byte[size];
            buf.readBytes(data);
            return new Message(type, id, offset, total, data);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public static final class Message {

        public final int type, offset, total;
        public final UUID id;
        public final byte[] data;

        public Message(int type, UUID id, int offset, int total, byte[] data) {
            this.type = type;
            this.id = id;
            this.offset = offset;
            this.total = total;
            this.data = data;
        }
    }
}
