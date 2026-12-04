package com.Lilith.FMusic.server.network;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.network.NetHandlerPlayServer;

import com.Lilith.FMusic.media.AudioMetadata;
import com.Lilith.FMusic.media.MediaBundle;
import com.Lilith.FMusic.network.LocalMediaChannel;
import com.Lilith.FMusic.network.LocalMediaChannel.Message;
import com.Lilith.FMusic.server.core.FMusic;
import com.Lilith.FMusic.server.core.music.DirectMusic;
import com.Lilith.FMusic.server.core.music.PlayMusic;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;

/** Server owns uploaded bytes for this world session. No client supplies a server path. */
public final class LocalMediaServer {

    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(
        1,
        1,
        0,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(256),
        r -> {
            Thread t = new Thread(r, "fmusic-media-server");
            t.setDaemon(true);
            return t;
        });
    private static final Map<UUID, Upload> UPLOADS = new HashMap<>();
    private static final Map<UUID, Path> MEDIA = new HashMap<>();
    private static final Map<UUID, Long> MEDIA_ADDED = new HashMap<>();
    private static Path directory;
    private static volatile long generation;
    private static long nextCleanup;

    @SubscribeEvent
    public void packet(FMLNetworkEvent.ServerCustomPacketEvent event) {
        Message message = LocalMediaChannel.read(event.packet);
        if (!FMusic.isRun || message == null || !(event.packet.handler() instanceof NetHandlerPlayServer)) return;
        EntityPlayerMP player = ((NetHandlerPlayServer) event.packet.handler()).playerEntity;
        if (message.type == LocalMediaChannel.BEGIN) {
            FMusic.side.runTask(() -> {
                if (!DirectMusic.allowed(player, player.getCommandSenderName())) {
                    error(player, message.id, "fmusic.media.denied");
                    return;
                }
                work(player, message, session -> begin(player, message, session));
            });
        } else if (message.type == LocalMediaChannel.DATA) {
            work(player, message, session -> upload(player, message, session));
        } else if (message.type == LocalMediaChannel.GET) {
            work(player, message, session -> download(player, message, session));
        }
    }

    private static void work(EntityPlayerMP player, Message message, Operation operation) {
        long session = generation;
        try {
            IO.execute(() -> {
                if (session != generation) return;
                try {
                    operation.run(session);
                } catch (Exception e) {
                    Upload upload = UPLOADS.get(message.id);
                    if (upload != null && upload.player == player) discard(message.id);
                    error(player, message.id, DirectMusic.errorKey(e));
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException e) {
            error(player, message.id, "fmusic.media.busy");
        }
    }

    private static void begin(EntityPlayerMP player, Message msg, long session) throws IOException {
        if (session != generation || !FMusic.isRun) return;
        cleanup();
        if (msg.total <= 0 || msg.total > MediaBundle.MAX_BUNDLE
            || msg.offset != 0
            || msg.data.length != 0
            || UPLOADS.containsKey(msg.id)
            || MEDIA.containsKey(msg.id)) throw new IOException("fmusic.media.invalid");
        if (UPLOADS.size() >= 4 || UPLOADS.values()
            .stream()
            .anyMatch(u -> u.player == player)) throw new IOException("fmusic.media.busy");
        if (directory == null) directory = Files.createTempDirectory("fmusic-server-media-");
        long reserved = 0;
        for (Path path : MEDIA.values()) reserved += Files.size(path) * 2L;
        for (Upload upload : UPLOADS.values()) reserved += upload.total;
        if (reserved + msg.total * 2L > 512L * 1024 * 1024) throw new IOException("fmusic.media.busy");
        Path file = directory.resolve(msg.id + ".media");
        Files.createFile(file);
        UPLOADS.put(msg.id, new Upload(player, msg.total, file));
        LocalMediaChannel.send(player, LocalMediaChannel.ACK, msg.id, 0, msg.total, null);
    }

    private static void upload(EntityPlayerMP player, Message msg, long session) throws IOException {
        if (session != generation || !FMusic.isRun) return;
        Upload upload = UPLOADS.get(msg.id);
        if (upload == null || upload.player != player) return;
        if (msg.offset != upload.offset || msg.total != upload.total
            || msg.data.length == 0
            || msg.data.length > upload.total - upload.offset) throw new IOException("fmusic.media.invalid");
        try (RandomAccessFile file = new RandomAccessFile(upload.file.toFile(), "rw")) {
            file.seek(upload.offset);
            file.write(msg.data);
        }
        upload.offset += msg.data.length;
        upload.touched = System.nanoTime();
        if (upload.offset == upload.total) {
            Path assets = directory.resolve(msg.id.toString());
            MediaBundle bundle = MediaBundle.unpack(upload.file, assets);
            long duration = AudioMetadata.duration(bundle.audio);
            if (session != generation || !FMusic.isRun) {
                MediaBundle.deleteTree(assets);
                discard(msg.id);
                return;
            }
            DirectMusic.Song song = new DirectMusic.Song(
                msg.id.toString(),
                "file",
                bundle.name,
                player.getCommandSenderName(),
                duration,
                "fmusic-local:" + msg.id + "/audio",
                bundle.cover == null ? null : "fmusic-local:" + msg.id + "/cover",
                DirectMusic.lyrics(bundle.lyric));
            MEDIA.put(msg.id, upload.file);
            MEDIA_ADDED.put(msg.id, System.nanoTime());
            UPLOADS.remove(msg.id);
            FMusic.side.runTask(() -> {
                if (session != generation || !FMusic.isRun || !player.playerNetServerHandler.netManager.isChannelOpen())
                    return;
                if (DirectMusic.enqueue(player, player.getCommandSenderName(), song)) {
                    // Queue prefetch includes players who stopped/muted playback; playback itself keeps those
                    // preferences.
                    for (Object other : FMusic.side.getPlayers()) {
                        if (other instanceof EntityPlayerMP) LocalMediaChannel
                            .send((EntityPlayerMP) other, LocalMediaChannel.OFFER, msg.id, 0, upload.total, null);
                    }
                    LocalMediaChannel.send(player, LocalMediaChannel.ACK, msg.id, msg.total, msg.total, null);
                } else {
                    error(player, msg.id, "fmusic.media.denied");
                    IO.execute(() -> discard(msg.id));
                }
            });
        } else if (upload.offset % LocalMediaChannel.WINDOW == 0) {
            LocalMediaChannel.send(player, LocalMediaChannel.ACK, msg.id, upload.offset, upload.total, null);
        }
    }

    private static void download(EntityPlayerMP player, Message msg, long session) throws IOException {
        if (session != generation || !FMusic.isRun) return;
        Path path = MEDIA.get(msg.id);
        if (path == null || msg.offset < 0 || msg.offset % LocalMediaChannel.WINDOW != 0 || msg.data.length != 0) {
            throw new IOException("fmusic.media.unavailable");
        }
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            int total = (int) file.length();
            if (msg.offset >= total) throw new IOException("fmusic.media.invalid");
            file.seek(msg.offset);
            int end = Math.min(total, msg.offset + LocalMediaChannel.WINDOW);
            for (int offset = msg.offset; offset < end;) {
                byte[] data = new byte[Math.min(LocalMediaChannel.CHUNK, end - offset)];
                file.readFully(data);
                LocalMediaChannel.send(player, LocalMediaChannel.DATA, msg.id, offset, total, data);
                offset += data.length;
            }
        }
    }

    public static void tick() {
        if (System.nanoTime() < nextCleanup) return;
        nextCleanup = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        try {
            IO.execute(LocalMediaServer::cleanup);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {}
    }

    private static void cleanup() {
        for (UUID id : new java.util.ArrayList<>(UPLOADS.keySet())) {
            Upload upload = UPLOADS.get(id);
            if (System.nanoTime() - upload.touched > TimeUnit.MINUTES.toNanos(2)
                || !upload.player.playerNetServerHandler.netManager.isChannelOpen()) discard(id);
        }
        for (UUID id : new java.util.ArrayList<>(MEDIA.keySet())) {
            if (!PlayMusic.haveMusic(id.toString(), "file")
                && System.nanoTime() - MEDIA_ADDED.getOrDefault(id, System.nanoTime()) > TimeUnit.MINUTES.toNanos(2))
                discard(id);
        }
    }

    private static void discard(UUID id) {
        Upload upload = UPLOADS.remove(id);
        Path path = MEDIA.remove(id);
        MEDIA_ADDED.remove(id);
        try {
            if (upload != null) Files.deleteIfExists(upload.file);
            if (path != null) Files.deleteIfExists(path);
        } catch (IOException ignored) {}
        if (directory != null) MediaBundle.deleteTree(directory.resolve(id.toString()));
    }

    public static void stop() {
        generation++;
        IO.getQueue()
            .clear();
        IO.execute(() -> {
            UPLOADS.clear();
            MEDIA.clear();
            MEDIA_ADDED.clear();
            MediaBundle.deleteTree(directory);
            directory = null;
        });
    }

    private static void error(EntityPlayerMP player, UUID id, String key) {
        LocalMediaChannel.send(player, LocalMediaChannel.ERROR, id, 0, 0, key.getBytes(StandardCharsets.UTF_8));
    }

    private interface Operation {

        void run(long session) throws Exception;
    }

    private static final class Upload {

        final EntityPlayerMP player;
        final int total;
        final Path file;
        int offset;
        long touched = System.nanoTime();

        Upload(EntityPlayerMP player, int total, Path file) {
            this.player = player;
            this.total = total;
            this.file = file;
        }
    }
}
