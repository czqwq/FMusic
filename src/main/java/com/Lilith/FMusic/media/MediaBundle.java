package com.Lilith.FMusic.media;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.stream.Stream;

/** A bounded, uncompressed bundle. Remote names are display text, never filesystem paths. */
public final class MediaBundle {

    public static final int MAX_AUDIO = 128 * 1024 * 1024;
    public static final int MAX_LYRIC = 1024 * 1024;
    public static final int MAX_COVER = 4 * 1024 * 1024;
    public static final int MAX_BUNDLE = MAX_AUDIO + MAX_LYRIC + MAX_COVER + 4096;
    public final String name;
    public final Path audio;
    public final Path lyric;
    public final Path cover;

    private MediaBundle(String name, Path audio, Path lyric, Path cover) {
        this.name = name;
        this.audio = audio;
        this.lyric = lyric;
        this.cover = cover;
    }

    public static Path create(Path audio) throws IOException {
        if (!Files.isRegularFile(audio)) throw new IOException("fmusic.media.file_missing");
        String name = audio.getFileName()
            .toString();
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? ""
            : name.substring(dot + 1)
                .toLowerCase(Locale.ROOT);
        if (!ext.matches("mp3|flac|ogg|m4a")) throw new IOException("fmusic.media.format");
        String base = name.substring(0, dot);
        Path dir = audio.toAbsolutePath()
            .getParent();
        Path lyric = find(dir, base + ".lrc");
        Path cover = null;
        for (String stem : new String[] { base, "cover", "folder", "front" }) {
            for (String suffix : new String[] { ".png", ".jpg", ".jpeg" }) {
                cover = find(dir, stem + suffix);
                if (cover != null) break;
            }
            if (cover != null) break;
        }
        Path bundle = Files.createTempFile("fmusic-upload-", ".media");
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(bundle))) {
            out.writeInt(0x464D0001);
            out.writeUTF(name);
            writeFile(out, audio, MAX_AUDIO);
            writeFile(out, lyric, MAX_LYRIC);
            writeFile(out, cover, MAX_COVER);
        } catch (IOException e) {
            Files.deleteIfExists(bundle);
            throw e;
        }
        return bundle;
    }

    private static Path find(Path dir, String name) throws IOException {
        try (Stream<Path> paths = Files.list(dir)) {
            return paths.filter(Files::isRegularFile)
                .filter(
                    p -> p.getFileName()
                        .toString()
                        .equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
        }
    }

    private static void writeFile(DataOutputStream out, Path path, int max) throws IOException {
        long size = path == null ? 0 : Files.size(path);
        if (size > max) throw new IOException("fmusic.media.too_large");
        out.writeInt((int) size);
        if (path != null) {
            try (InputStream in = Files.newInputStream(path)) {
                copy(in, out, size);
            }
        }
    }

    public static MediaBundle unpack(Path bundle, Path directory) throws IOException {
        if (Files.size(bundle) > MAX_BUNDLE) throw new IOException("fmusic.media.too_large");
        Files.createDirectories(directory);
        try (DataInputStream in = new DataInputStream(Files.newInputStream(bundle))) {
            if (in.readInt() != 0x464D0001) throw new IOException("fmusic.media.invalid");
            String name = in.readUTF();
            if (name.length() > 255 || name.indexOf('/') >= 0
                || name.indexOf('\\') >= 0
                || name.chars()
                    .anyMatch(c -> Character.isISOControl(c) || c == 167)) {
                throw new IOException("fmusic.media.invalid");
            }
            Path audio = readFile(in, directory.resolve("audio"), MAX_AUDIO);
            Path lyric = readFile(in, directory.resolve("lyric"), MAX_LYRIC);
            Path cover = readFile(in, directory.resolve("cover"), MAX_COVER);
            if (audio == null || in.read() != -1) throw new IOException("fmusic.media.invalid");
            return new MediaBundle(name, audio, lyric, cover);
        }
    }

    private static Path readFile(DataInputStream in, Path path, int max) throws IOException {
        int size = in.readInt();
        if (size < 0 || size > max) throw new IOException("fmusic.media.too_large");
        if (size == 0) return null;
        try (OutputStream out = Files.newOutputStream(path)) {
            copy(in, out, size);
        }
        return path;
    }

    public static void copy(InputStream in, OutputStream out, long size) throws IOException {
        byte[] buffer = new byte[16384];
        while (size > 0) {
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, size));
            if (n < 0) throw new IOException("fmusic.media.invalid");
            out.write(buffer, 0, n);
            size -= n;
        }
    }

    public static void deleteTree(Path root) {
        if (root == null) return;
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(java.util.Comparator.reverseOrder())
                .forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {}
                });
        } catch (IOException ignored) {}
    }
}
