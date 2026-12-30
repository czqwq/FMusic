package com.Lilith.FMusic.fancy.browser;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Call from the browser worker only. Manual installations and profiles are outside this tree. */
public final class BrowserInstaller {
    private static final String VERSION = BrowserProcess.VERSION;
    private static final String PLATFORM = BrowserProcess.PLATFORM;
    private static final boolean WINDOWS = PLATFORM.startsWith("windows-");
    private static final boolean ARM = PLATFORM.equals("windows-arm64");
    private static final String FILE = "electron-v" + VERSION + "-win32-" + (ARM ? "arm64" : "x64") + ".zip";
    private static final String[] SOURCES = {
        "https://github.com/electron/electron/releases/download/v" + VERSION + "/" + FILE,
        "https://cdn.npmmirror.com/binaries/electron/" + VERSION + "/" + FILE
    };
    // Pinned from the electron npm package checksums.json. Both mirrors must supply identical bytes.
    private static final long ZIP_SIZE = ARM ? 156279973L : 158598101L;
    private static final String ZIP_HASH = ARM
        ? "5d12016a128e277d8f765daccd6102ceae349f526b6f77879fb7b75fe8a55e94"
        : "995589212d0daceb6e37e828dcc565765c343aba9bf2b7acbc4f912c8b1be3b3";
    // SHA-256 over sorted (UTF-8 relative path, NUL, raw SHA-256) from that ZIP, excluding default_app.
    private static final String TREE_HASH = ARM
        ? "b783c548c7d7a86fadec56da7dbb3edeab188e220dfd0a37e53d26496c2acbfd"
        : "8dc067888f7ae3e841984c820ae3808d39ddbe343b576243051a2c440811535b";
    private static final String LICENSE = "LICENSE.node-api-headers.txt";
    private static final String[] APP = WINDOWS
        ? new String[]{"main.js", "gpu.js", "features.js", "package.json", "frame.node", "FancyGpu.dll", LICENSE}
        : new String[]{"main.js", "gpu.js", "features.js", "package.json", "frame.node", LICENSE};

    private final Consumer<String> progress;
    private final BooleanSupplier cancelled;
    private final byte[] buffer = new byte[128 * 1024];
    private final Map<String, byte[]> app = new TreeMap<>();

    private BrowserInstaller(Consumer<String> progress, BooleanSupplier cancelled) {
        this.progress = progress;
        this.cancelled = cancelled;
    }

    public static Path ensure(Path base, Consumer<String> progress, BooleanSupplier cancelled) throws IOException {
        return ensure(base, progress, cancelled, true);
    }

    /** A speculative launch may reuse local files but must never trigger a download. */
    public static Path ensure(Path base, Consumer<String> progress, BooleanSupplier cancelled, boolean allowDownload) throws IOException {
        if (!WINDOWS) throw new IOException("Automatic browser installation is unavailable for " + PLATFORM);
        return new BrowserInstaller(progress, cancelled).install(base.toAbsolutePath().normalize(), false, allowDownload);
    }

    /** The caller explicitly selected an extracted official ZIP. Never write into that distribution. */
    public static Path external(Path base, Path electron, BooleanSupplier cancelled) throws IOException {
        BrowserProcess.Runtime.requireStock(electron);
        Path root = electron.toRealPath();
        Path target = base.toAbsolutePath().normalize();
        requireSeparateDirectory(target.resolve("managed"), root);
        requireSeparateDirectory(target.resolve("profiles"), root);
        return new BrowserInstaller(p -> {}, cancelled).install(target, true, false);
    }

    private static void requireSeparateDirectory(Path target, Path root) throws IOException {
        // Resolve existing parent links even before the first managed directory is created.
        Path parent = target;
        while (parent != null && !Files.exists(parent, LinkOption.NOFOLLOW_LINKS)) parent = parent.getParent();
        if (parent == null || parent.toRealPath().resolve(parent.relativize(target)).startsWith(root))
            throw new IOException("Browser data directory must be outside Electron");
    }

    public static boolean hasBridge() {
        return BrowserInstaller.class.getResource(resourcePath("frame.node")) != null &&
            (!WINDOWS || BrowserInstaller.class.getResource(resourcePath("FancyGpu.dll")) != null);
    }

    private void check() throws InterruptedIOException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Browser installation cancelled");
    }

    private FileLock acquire(FileChannel channel) throws IOException {
        while (true) {
            check();
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) return lock;
            } catch (OverlappingFileLockException busy) {
                // A previous browser request in this JVM is still shutting down.
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Browser installation cancelled");
            }
        }
    }

    private Path install(Path base, boolean external, boolean allowDownload) throws IOException {
        check();
        if (!hasBridge()) throw new IOException("Missing browser bridge for " + PLATFORM);
        progress.accept("");
        for (String file : APP) {
            try (InputStream in = resource(file)) {
                app.put(external || file.equals(LICENSE) ? file : "resources/app/" + file, hash(in));
            }
        }
        Path managed = Files.createDirectories(base.resolve("managed"));
        String prefix = external ? "app-" + PLATFORM + "-" : ARM ? "electron-arm64-" : "electron-";
        Path runtime = managed.resolve(prefix + VERSION + "-" + fingerprint(app).substring(0, 20));
        try (FileChannel channel = FileChannel.open(managed.resolve("install.lock"),
                 StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lease = acquire(channel)) {
            if (valid(runtime, external)) return runtime;
            Path archive = external ? null : archive(base.resolve("cache"), allowDownload);
            if (!external && archive == null) return null;
            Path stage = Files.createTempDirectory(managed, ".install-");
            try {
                if (!external) extract(archive, stage);
                for (String name : app.keySet()) {
                    Path path = stage.resolve(name);
                    Files.createDirectories(path.getParent());
                    try (InputStream in = resource(path.getFileName().toString())) {
                        Files.copy(in, path);
                    }
                }
                progress.accept("99%");
                if (!valid(stage, external)) throw new IOException("Browser integrity check failed");
                check();
                // Never update a live executable in place or delete an unrecognized installation.
                if (Files.exists(runtime, LinkOption.NOFOLLOW_LINKS)) {
                    Files.move(runtime, managed.resolve(".invalid-" + java.util.UUID.randomUUID()),
                        StandardCopyOption.ATOMIC_MOVE);
                }
                Files.move(stage, runtime, StandardCopyOption.ATOMIC_MOVE);
                progress.accept("100%");
                return runtime;
            } finally {
                if (Files.exists(stage, LinkOption.NOFOLLOW_LINKS)) removeStage(stage);
            }
        }
    }

    private static String resourcePath(String name) {
        String root = "/fmusic-browser/";
        if (!name.equals("frame.node") && !name.equals("FancyGpu.dll")) return root + name;
        String platformFile = root + PLATFORM + "/" + name;
        if (PLATFORM.equals("windows-x64") && BrowserInstaller.class.getResource(platformFile) == null)
            return root + name;
        return platformFile;
    }

    private static InputStream resource(String name) throws IOException {
        InputStream in = BrowserInstaller.class.getResourceAsStream(resourcePath(name));
        if (in == null) throw new IOException("Missing browser resource in mod JAR: " + name);
        return in;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private byte[] hash(InputStream in) throws IOException {
        MessageDigest digest = sha256();
        for (int n; (n = in.read(buffer)) != -1;) {
            check();
            digest.update(buffer, 0, n);
        }
        return digest.digest();
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }

    private static String fingerprint(Map<String, byte[]> files) {
        MessageDigest digest = sha256();
        files.forEach((name, hash) -> {
            digest.update(name.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(hash);
        });
        return hex(digest.digest());
    }

    /** Recheck contents on every launch, including DLLs and scripts. No local manifest is trusted. */
    private boolean valid(Path dir, boolean external) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return false;
        Map<String, byte[]> files = new TreeMap<>();
        Files.walkFileTree(dir, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                check();
                if (!attrs.isRegularFile() || attrs.isSymbolicLink() || files.size() >= (external ? 0 : 72) + app.size()) {
                    files.clear();
                    return FileVisitResult.TERMINATE;
                }
                try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                    files.put(dir.relativize(file).toString().replace('\\', '/'), hash(in));
                }
                return FileVisitResult.CONTINUE;
            }
        });
        for (Map.Entry<String, byte[]> item : app.entrySet()) {
            if (!MessageDigest.isEqual(item.getValue(), files.remove(item.getKey()))) return false;
        }
        Path appDir = external ? dir : dir.resolve("resources/app");
        return (external ? files.isEmpty() : TREE_HASH.equals(fingerprint(files))) &&
            BrowserProcess.matchesHost(appDir.resolve("frame.node")) &&
            (!WINDOWS || BrowserProcess.matchesHost(appDir.resolve("FancyGpu.dll")));
    }

    private boolean verified(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) != ZIP_SIZE) return false;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            return ZIP_HASH.equals(hex(hash(in)));
        }
    }

    private Path archive(Path cache, boolean allowDownload) throws IOException {
        String offline = System.getProperty("fancymusic.browserArchive");
        if (offline != null) {
            Path file = Paths.get(offline);
            if (!verified(file)) throw new IOException("Invalid offline Electron ZIP");
            return file;
        }
        Files.createDirectories(cache);
        Path file = cache.resolve(FILE);
        if (verified(file)) return file;
        if (!allowDownload) return null;
        IOException last = null;
        for (String url : SOURCES) {
            check();
            Path part = Files.createTempFile(cache, ".download-", ".part");
            try {
                download(url, part);
                if (!verified(part)) throw new IOException("Electron ZIP checksum mismatch");
                Files.move(part, file, StandardCopyOption.REPLACE_EXISTING);
                return file;
            } catch (IOException failure) {
                check();
                last = failure;
            } finally {
                Files.deleteIfExists(part);
            }
        }
        throw new IOException("Browser download failed", last);
    }

    private void download(String url, Path part) throws IOException {
        progress.accept("0%");
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        conn.setUseCaches(false);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "FancyMusic-BrowserInstaller");
        try {
            if (conn.getResponseCode() != 200) throw new IOException("Unexpected browser download response");
            long total = 0;
            int previous = 0;
            try (InputStream in = conn.getInputStream(); OutputStream out = Files.newOutputStream(part)) {
                for (int n; (n = in.read(buffer)) != -1;) {
                    check();
                    total += n;
                    if (total > ZIP_SIZE) throw new IOException("Electron ZIP exceeds expected size");
                    out.write(buffer, 0, n);
                    int percent = (int) (90 * total / ZIP_SIZE);
                    if (percent > previous) {
                        previous = percent;
                        progress.accept(percent + "%");
                    }
                }
            }
        } finally {
            conn.disconnect();
        }
    }

    private void extract(Path archive, Path stage) throws IOException {
        progress.accept("90%");
        final long limit = 400L * 1024 * 1024;
        long remaining = limit;
        int entries = 0;
        int previous = 90;
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(
                 Files.newInputStream(archive, LinkOption.NOFOLLOW_LINKS), buffer.length))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                check();
                String name = entry.getName();
                if (++entries > 100 || !name.matches("[a-zA-Z0-9._/-]+") || name.contains(".."))
                    throw new IOException("Invalid browser archive entry");
                Path path = stage.resolve(name).normalize();
                if (!path.startsWith(stage) || path.equals(stage)) throw new IOException("Invalid browser archive path");
                if (entry.isDirectory() || name.equals("resources/default_app.asar")) continue;
                Files.createDirectories(path.getParent());
                try (OutputStream out = new BufferedOutputStream(
                         Files.newOutputStream(path, StandardOpenOption.CREATE_NEW), buffer.length)) {
                    for (int n; (n = zip.read(buffer)) != -1;) {
                        check();
                        if ((remaining -= n) < 0) throw new IOException("Browser archive exceeds expected size");
                        out.write(buffer, 0, n);
                        int percent = 90 + (int) (9 * (limit - remaining) / limit);
                        if (percent > previous) {
                            previous = percent;
                            progress.accept(percent + "%");
                        }
                    }
                }
            }
        }
    }

    private static void removeStage(Path stage) throws IOException {
        Files.walkFileTree(stage, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
