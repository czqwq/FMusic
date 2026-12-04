package com.Lilith.FMusic.client.network;

import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import net.minecraft.client.Minecraft;
import net.minecraft.util.ChatComponentTranslation;

import com.Lilith.FMusic.media.MediaBundle;
import com.Lilith.FMusic.network.LocalMediaChannel;
import com.Lilith.FMusic.network.LocalMediaChannel.Message;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.network.FMLNetworkEvent;

/** Local paths originate only in a command typed by this client. Packets only contain opaque IDs. */
public final class LocalMediaClient {

    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(
        1,
        1,
        0,
        TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(512),
        r -> {
            Thread t = new Thread(r, "fmusic-media-client");
            t.setDaemon(true);
            return t;
        });
    private static final Map<UUID, CompletableFuture<MediaBundle>> READY = new ConcurrentHashMap<>();
    private static final Map<UUID, Download> DOWNLOADS = new HashMap<>();
    private static final Map<UUID, Long> CACHED = new java.util.LinkedHashMap<>();
    private static volatile boolean supported;
    private static volatile long generation;
    private static volatile UUID playing;
    private static Path directory;
    private static Upload upload;
    private static long nextCleanup;

    @SubscribeEvent
    public void packet(FMLNetworkEvent.ClientCustomPacketEvent event) {
        Message msg = LocalMediaChannel.read(event.packet);
        if (msg == null) return;
        if (msg.type == LocalMediaChannel.FEATURE) {
            supported = true;
            return;
        }
        long session = generation;
        execute(() -> {
            if (session != generation) return;
            try {
                if (msg.type == LocalMediaChannel.OFFER) request(msg.id);
                else if (msg.type == LocalMediaChannel.ACK) uploadWindow(msg);
                else if (msg.type == LocalMediaChannel.DATA) receive(msg);
                else if (msg.type == LocalMediaChannel.ERROR) {
                    String key = new String(msg.data, StandardCharsets.UTF_8);
                    fail(msg.id, key.startsWith("fmusic.media.") ? key : "fmusic.media.failed");
                }
            } catch (Exception e) {
                fail(msg.id, key(e));
            }
        });
    }

    public static boolean command(String text) {
        String[] parts = text.trim()
            .split("\\s+", 3);
        if (parts.length < 2 || !parts[0].equalsIgnoreCase("/music") || !parts[1].equalsIgnoreCase("file"))
            return false;
        if (parts.length < 3) {
            message("fmusic.media.file_usage");
            return true;
        }
        if (!supported) {
            message("fmusic.media.unsupported");
            return true;
        }
        String value = parts[2].trim();
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\""))
            value = value.substring(1, value.length() - 1);
        final String path = value;
        final long session = generation;
        execute(() -> {
            Path bundle = null;
            try {
                if (session != generation) return;
                if (upload != null) {
                    message("fmusic.media.busy");
                    return;
                }
                Path audio = Paths.get(path);
                if (!audio.isAbsolute()) audio = Minecraft.getMinecraft().mcDataDir.toPath()
                    .resolve(audio);
                bundle = MediaBundle.create(audio);
                if (session != generation) {
                    Files.deleteIfExists(bundle);
                    return;
                }
                UUID id = UUID.randomUUID();
                upload = new Upload(id, bundle, (int) Files.size(bundle));
                LocalMediaChannel.send(null, LocalMediaChannel.BEGIN, id, 0, upload.total, null);
                message("fmusic.media.uploading");
            } catch (Exception e) {
                if (bundle != null) try {
                    Files.deleteIfExists(bundle);
                } catch (IOException ignored) {}
                message(key(e));
            }
        });
        return true;
    }

    private static void uploadWindow(Message msg) throws IOException {
        if (upload == null || !upload.id.equals(msg.id)) return;
        if (msg.total != upload.total || msg.offset != upload.offset) throw new IOException("fmusic.media.invalid");
        upload.touched = System.nanoTime();
        if (msg.offset == upload.total) {
            reserve(upload.total);
            if (directory == null) directory = Files.createTempDirectory("fmusic-client-media-");
            MediaBundle bundle = MediaBundle.unpack(upload.file, directory.resolve(upload.id.toString()));
            CompletableFuture<MediaBundle> ready = READY.get(upload.id);
            if (ready == null || ready.isDone()) READY.put(upload.id, CompletableFuture.completedFuture(bundle));
            else ready.complete(bundle);
            Download pending = DOWNLOADS.remove(upload.id);
            if (pending != null) Files.deleteIfExists(pending.file);
            CACHED.put(upload.id, (long) upload.total);
            Files.deleteIfExists(upload.file);
            upload = null;
            message("fmusic.media.shared");
            return;
        }
        try (RandomAccessFile file = new RandomAccessFile(upload.file.toFile(), "r")) {
            file.seek(msg.offset);
            int end = Math.min(upload.total, msg.offset + LocalMediaChannel.WINDOW);
            while (upload.offset < end) {
                byte[] data = new byte[Math.min(LocalMediaChannel.CHUNK, end - upload.offset)];
                file.readFully(data);
                LocalMediaChannel.send(null, LocalMediaChannel.DATA, msg.id, upload.offset, upload.total, data);
                upload.offset += data.length;
            }
        }
    }

    private static void request(UUID id) throws IOException {
        CompletableFuture<MediaBundle> previous = READY.putIfAbsent(id, new CompletableFuture<>());
        if (previous != null) return;
        if (DOWNLOADS.size() >= 4) {
            READY.remove(id)
                .completeExceptionally(new IOException("fmusic.media.busy"));
            return;
        }
        if (directory == null) directory = Files.createTempDirectory("fmusic-client-media-");
        Path target = directory.resolve(id + ".media");
        Files.createFile(target);
        DOWNLOADS.put(id, new Download(target));
        LocalMediaChannel.send(null, LocalMediaChannel.GET, id, 0, 0, null);
    }

    private static void receive(Message msg) throws IOException {
        Download download = DOWNLOADS.get(msg.id);
        if (download == null) return;
        if (msg.total <= 0 || msg.total > MediaBundle.MAX_BUNDLE
            || msg.offset != download.offset
            || msg.data.length == 0
            || msg.data.length > msg.total - msg.offset
            || (download.total != 0 && download.total != msg.total)) throw new IOException("fmusic.media.invalid");
        if (download.total == 0) reserve(msg.total);
        download.total = msg.total;
        try (RandomAccessFile file = new RandomAccessFile(download.file.toFile(), "rw")) {
            file.seek(download.offset);
            file.write(msg.data);
        }
        download.offset += msg.data.length;
        download.touched = System.nanoTime();
        if (download.offset == msg.total) {
            MediaBundle bundle = MediaBundle.unpack(download.file, directory.resolve(msg.id.toString()));
            Files.deleteIfExists(download.file);
            DOWNLOADS.remove(msg.id);
            CACHED.put(msg.id, (long) msg.total);
            READY.get(msg.id)
                .complete(bundle);
        } else if (download.offset % LocalMediaChannel.WINDOW == 0) {
            LocalMediaChannel.send(null, LocalMediaChannel.GET, msg.id, download.offset, msg.total, null);
        }
    }

    private static void reserve(long size) throws IOException {
        long used = size;
        for (Long bytes : CACHED.values()) used += bytes;
        for (Download download : DOWNLOADS.values()) used += download.total;
        for (UUID id : new java.util.ArrayList<>(CACHED.keySet())) {
            if (used <= 512L * 1024 * 1024) break;
            if (id.equals(playing)) continue;
            used -= CACHED.remove(id);
            READY.remove(id);
            MediaBundle.deleteTree(directory.resolve(id.toString()));
        }
        if (used > 512L * 1024 * 1024) throw new IOException("fmusic.media.busy");
    }

    public static boolean isMedia(String url) {
        return url != null && url.startsWith("fmusic-local:");
    }

    public static InputStream open(String url, long offset) throws IOException {
        try {
            String[] parts = url.substring("fmusic-local:".length())
                .split("/", -1);
            if (parts.length != 2 || !(parts[1].equals("audio") || parts[1].equals("cover")))
                throw new IOException("fmusic.media.invalid");
            UUID id = UUID.fromString(parts[0]);
            long session = generation;
            CompletableFuture<MediaBundle> future = new CompletableFuture<>();
            CompletableFuture<MediaBundle> cachedBundle = READY.get(id);
            if (cachedBundle != null && cachedBundle.isDone() && !cachedBundle.isCompletedExceptionally()) {
                MediaBundle bundle = cachedBundle.getNow(null);
                Path cached = parts[1].equals("audio") ? bundle.audio : bundle.cover;
                if (cached == null || offset < 0 || offset > Files.size(cached))
                    throw new IOException("fmusic.media.unavailable");
                if (parts[1].equals("audio")) playing = id;
                InputStream stream = Files.newInputStream(cached);
                try {
                    long remaining = offset;
                    while (remaining > 0) {
                        long skipped = stream.skip(remaining);
                        if (skipped <= 0) {
                            if (stream.read() < 0) throw new IOException("fmusic.media.invalid");
                            skipped = 1;
                        }
                        remaining -= skipped;
                    }
                    return stream;
                } catch (Exception e) {
                    stream.close();
                    throw e;
                }
            }
            execute(() -> {
                if (session != generation) {
                    future.completeExceptionally(new IOException("fmusic.media.unavailable"));
                    return;
                }
                try {
                    request(id);
                    CompletableFuture<MediaBundle> ready = READY.get(id);
                    if (ready == null) throw new IOException("fmusic.media.busy");
                    ready.whenComplete((bundle, error) -> {
                        if (error != null) future.completeExceptionally(error);
                        else future.complete(bundle);
                    });
                } catch (Exception e) {
                    future.completeExceptionally(e);
                }
            });
            MediaBundle bundle = future.get(3, TimeUnit.MINUTES);
            Path path = parts[1].equals("audio") ? bundle.audio : bundle.cover;
            if (path == null || offset < 0 || offset > Files.size(path))
                throw new IOException("fmusic.media.unavailable");
            if (parts[1].equals("audio")) playing = id;
            InputStream in = Files.newInputStream(path);
            try {
                long remaining = offset;
                while (remaining > 0) {
                    long skipped = in.skip(remaining);
                    if (skipped <= 0) {
                        if (in.read() < 0) throw new IOException("fmusic.media.invalid");
                        skipped = 1;
                    }
                    remaining -= skipped;
                }
                return in;
            } catch (Exception e) {
                in.close();
                throw e;
            }
        } catch (Exception e) {
            throw new IOException("fmusic.media.unavailable", e);
        }
    }

    public static void tick() {
        if (System.nanoTime() < nextCleanup) return;
        nextCleanup = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        execute(() -> {
            for (UUID id : new java.util.ArrayList<>(DOWNLOADS.keySet())) {
                if (System.nanoTime() - DOWNLOADS.get(id).touched > TimeUnit.MINUTES.toNanos(2))
                    fail(id, "fmusic.media.timeout");
            }
            if (upload != null && System.nanoTime() - upload.touched > TimeUnit.MINUTES.toNanos(2))
                fail(upload.id, "fmusic.media.timeout");
        });
    }

    public static void disconnect() {
        supported = false;
        generation++;
        playing = null;
        for (CompletableFuture<MediaBundle> future : READY.values())
            future.completeExceptionally(new IOException("Disconnected"));
        READY.clear();
        IO.getQueue()
            .clear();
        execute(() -> {
            DOWNLOADS.clear();
            CACHED.clear();
            if (upload != null) {
                try {
                    Files.deleteIfExists(upload.file);
                } catch (IOException ignored) {}
                upload = null;
            }
            MediaBundle.deleteTree(directory);
            directory = null;
        });
    }

    private static void fail(UUID id, String key) {
        CompletableFuture<MediaBundle> ready = READY.remove(id);
        if (ready != null) ready.completeExceptionally(new IOException(key));
        Download download = DOWNLOADS.remove(id);
        try {
            if (download != null) Files.deleteIfExists(download.file);
            if (upload != null && upload.id.equals(id)) {
                Files.deleteIfExists(upload.file);
                upload = null;
            }
        } catch (IOException ignored) {}
        if (directory != null) MediaBundle.deleteTree(directory.resolve(id.toString()));
        message(key);
    }

    private static void execute(Runnable action) {
        try {
            IO.execute(action);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            message("fmusic.media.busy");
        }
    }

    private static String key(Exception e) {
        return e.getMessage() != null && e.getMessage()
            .startsWith("fmusic.media.") ? e.getMessage() : "fmusic.media.failed";
    }

    private static void message(String key) {
        Minecraft.getMinecraft()
            .func_152344_a(() -> {
                if (Minecraft.getMinecraft().thePlayer != null)
                    Minecraft.getMinecraft().thePlayer.addChatMessage(new ChatComponentTranslation(key));
            });
    }

    private static final class Upload {

        final UUID id;
        final Path file;
        final int total;
        int offset;
        long touched = System.nanoTime();

        Upload(UUID id, Path file, int total) {
            this.id = id;
            this.file = file;
            this.total = total;
        }
    }

    private static final class Download {

        final Path file;
        int offset, total;
        long touched = System.nanoTime();

        Download(Path file) {
            this.file = file;
        }
    }
}
