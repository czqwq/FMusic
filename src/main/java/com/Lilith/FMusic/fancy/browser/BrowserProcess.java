package com.Lilith.FMusic.fancy.browser;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** One sandboxed Chromium host. All process and pipe I/O happens off the game thread. */
public final class BrowserProcess implements AutoCloseable {
    static final String VERSION = "45.8.2";
    static final String PLATFORM = platform(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));

    static String platform(String os, String architecture) {
        String arch = architecture.toLowerCase(Locale.ROOT);
        String cpu = arch.equals("amd64") || arch.equals("x86_64") ? "x64" :
            arch.equals("aarch64") || arch.equals("arm64") ? "arm64" : null;
        if (cpu != null) {
            if (os.startsWith("Windows")) return "windows-" + cpu;
            if (os.startsWith("Linux")) return "linux-" + cpu;
            if (os.startsWith("Mac")) return "macos-" + cpu;
        }
        return "unsupported";
    }

    // Official archives and our bridges are thin x64/arm64 binaries. Reject mismatches before launch.
    static boolean matchesHost(Path file) throws IOException {
        boolean arm = PLATFORM.endsWith("-arm64");
        if (PLATFORM.startsWith("windows-")) {
            try (RandomAccessFile in = new RandomAccessFile(file.toFile(), "r")) {
                if (in.length() < 64 || in.readUnsignedShort() != 0x4d5a) return false;
                in.seek(0x3c);
                long offset = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
                if (offset > in.length() - 6) return false;
                in.seek(offset);
                return in.readInt() == 0x50450000 && in.readUnsignedShort() == (arm ? 0x64aa : 0x6486);
            }
        }
        if (Files.size(file) < 64) return false;
        try (DataInputStream in = new DataInputStream(Files.newInputStream(file))) {
            if (PLATFORM.startsWith("linux-")) {
                if (in.readInt() != 0x7f454c46 || in.readUnsignedShort() != 0x0201 || in.skipBytes(12) != 12) return false;
                return in.readUnsignedShort() == (arm ? 0xb700 : 0x3e00);
            }
            return PLATFORM.startsWith("macos-") && in.readInt() == 0xcffaedfe &&
                in.readInt() == (arm ? 0x0c000001 : 0x07000001);
        }
    }

    public enum Runtime {
        CEF("FancyBrowser.exe", "FancyBrowser.dll", "libcef.dll"),
        ELECTRON(electronFiles());

        private static String[] electronFiles() {
            if (PLATFORM.startsWith("macos-")) return new String[] {
                "Electron.app/Contents/MacOS/Electron", "app/main.js", "app/package.json", "app/frame.node"
            };
            boolean windows = PLATFORM.startsWith("windows-");
            return new String[] {windows ? "electron.exe" : "electron", windows ? "ffmpeg.dll" : "libffmpeg.so",
                "resources/app/main.js", "resources/app/package.json", "resources/app/frame.node"};
        }

        private final String[] files;

        Runtime(String... files) {
            this.files = files;
        }

        public boolean installed(Path dir) {
            if (this == CEF && !"windows-x64".equals(PLATFORM)) return false;
            for (String file : files) if (!Files.isRegularFile(dir.resolve(file))) return false;
            if (this == CEF) return true;
            try {
                return compatible(dir) && matchesHost(dir.resolve(files[files.length - 1]));
            } catch (IOException invalid) {
                return false;
            }
        }

        private boolean compatible(Path dir) throws IOException {
            Path version = dir.resolve("version");
            Path binary = dir.resolve(files[0]);
            return Files.isRegularFile(version, LinkOption.NOFOLLOW_LINKS) && Files.size(version) <= 32 &&
                VERSION.equals(new String(Files.readAllBytes(version), StandardCharsets.US_ASCII).trim()) &&
                Files.isRegularFile(binary) && Files.isExecutable(binary) && matchesHost(binary);
        }

        /** The stock default app accepts a separate app directory, even for signed Electron.app. */
        static void requireStock(Path dir) throws IOException {
            Path resources = dir.resolve(PLATFORM.startsWith("macos-") ?
                "Electron.app/Contents/Resources" : "resources");
            if (!ELECTRON.compatible(dir) || !Files.isRegularFile(resources.resolve("default_app.asar")) ||
                Files.exists(resources.resolve("app.asar")) || Files.exists(resources.resolve("app")) ||
                (!PLATFORM.startsWith("macos-") && !Files.isRegularFile(dir.resolve(ELECTRON.files[1])))) {
                throw new IOException("Expected an unmodified Electron " + VERSION + " distribution for " + PLATFORM);
            }
        }

        public static Runtime detect(Path dir) {
            for (Runtime runtime : values()) if (runtime.installed(dir)) return runtime;
            return null;
        }
    }

    public static final int MAX_WIDTH = 1920, MAX_HEIGHT = 1080;
    private static final int HEADER = 64, CAPACITY = MAX_WIDTH * MAX_HEIGHT * 4;
    private final ArrayBlockingQueue<String> commands = new ArrayBlockingQueue<>(512);
    private final BiConsumer<String, String> events;
    private volatile boolean closing;
    private volatile Process child;
    private volatile ByteBuffer shared;
    private int lastSequence;
    private static final Object HOST_LOCK = new Object();

    public BrowserProcess(BiConsumer<String, String> events) {
        this.events = events;
    }

    public static String encode(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    public void start(Path runtime, Path data) {
        start(runtime, data, false);
    }

    public void start(Path runtime, Path data, boolean gpu) {
        start(runtime, data, gpu, null);
    }

    /** externalApp is supplied only for an explicitly selected stock Electron distribution. */
    public void start(Path runtime, Path data, boolean gpu, Path externalApp) {
        daemon("Host", () -> {
            // A rapid close/reopen must wait for Chromium to release its profile.
            synchronized (HOST_LOCK) {
                if (closing) return;
                try {
                    run(runtime.toAbsolutePath(), data.toAbsolutePath(), gpu, externalApp);
                } catch (IOException | RuntimeException e) {
                    if (!closing) events.accept("ERROR", "Browser failed to start");
                } finally {
                    events.accept("EXIT", "");
                }
            }
        });
    }

    private static void daemon(String name, Runnable work) {
        Thread t = new Thread(work, "FancyBrowser-" + name);
        t.setDaemon(true);
        t.start();
    }

    private void run(Path runtime, Path data, boolean gpu, Path externalApp) throws IOException {
        if (externalApp != null) Runtime.requireStock(runtime);
        Runtime engine = externalApp == null ? Runtime.detect(runtime) : Runtime.ELECTRON;
        if (engine == null) throw new IOException("Incomplete browser installation");
        if (engine == Runtime.ELECTRON) data = data.resolve("electron");
        Files.createDirectories(data);
        try (FileChannel guard = FileChannel.open(data.resolve("host.lock"),
                 java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
             FileLock lease = guard.tryLock()) {
            if (lease == null) throw new IOException("Browser profile in use");
            Path file = data.resolve("frames.bgra");
            try (RandomAccessFile frames = new RandomAccessFile(file.toFile(), "rw")) {
                frames.setLength(HEADER + CAPACITY);
                shared = frames.getChannel().map(FileChannel.MapMode.READ_WRITE, 0, HEADER + CAPACITY)
                    .order(ByteOrder.LITTLE_ENDIAN);
            }
            shared.putInt(0, 0);
            try {
                if (closing) return;
                ProcessBuilder builder = new ProcessBuilder(runtime.resolve(engine.files[0]).toString(),
                    "--fm-map=" + file, "--fm-profile=" + data.resolve("profile"))
                    .directory(runtime.toFile()).redirectError(new java.io.File(
                        java.io.File.separatorChar == '\\' ? "NUL" : "/dev/null"));
                if (engine == Runtime.ELECTRON) {
                    if (externalApp != null) {
                        builder.command().add(1, externalApp.toAbsolutePath().toString());
                    } else if (engine.files[0].startsWith("Electron.app/")) {
                        builder.command().add(1, runtime.resolve("app").toString());
                    }
                    if (gpu) builder.command().add("--fm-gpu");
                    builder.environment().remove("ELECTRON_RUN_AS_NODE");
                    builder.environment().remove("NODE_OPTIONS");
                    builder.environment().remove("NODE_PATH");
                }
                Process p = builder.start();
                child = p;
                daemon("Commands", () -> writeCommands(p));
                try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = in.readLine()) != null) {
                        if (!line.startsWith("FM ") || line.length() > 65536 || closing) continue;
                        int space = line.indexOf(' ', 3);
                        String op = line.substring(3, space < 0 ? line.length() : space);
                        String arg = space < 0 ? "" : line.substring(space + 1);
                        if ("URL".equals(op) || "TITLE".equals(op) || "ERROR".equals(op)) {
                            try {
                                arg = new String(Base64.getDecoder().decode(arg), StandardCharsets.UTF_8);
                            } catch (IllegalArgumentException invalid) {
                                continue;
                            }
                        }
                        events.accept(op, arg);
                    }
                }
            } finally {
                close();
                awaitExit();
                ByteBuffer page = shared;
                shared = null;
                // A fixed file per profile avoids accumulating locked Windows mappings.
                // Erase the last webpage even if the JDK still holds the mapping.
                page.clear();
                byte[] zero = new byte[8192];
                while (page.hasRemaining()) page.put(zero, 0, Math.min(page.remaining(), zero.length));
            }
        }
    }

    private void writeCommands(Process p) {
        try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8))) {
            while (!closing) {
                String cmd = commands.poll(250, TimeUnit.MILLISECONDS);
                if (cmd == null) continue;
                if (closing) break;
                out.write(cmd);
                out.newLine();
                out.flush();
            }
            out.write("CLOSE\n");
            out.flush();
        } catch (IOException | InterruptedException e) {
            if (!closing) p.destroy();
        }
    }

    public void send(String command) {
        if (closing) return;
        if (!commands.offer(command) && !command.startsWith("MOVE ")) {
            events.accept("ERROR", "Browser is not responding");
            close();
        }
    }

    @Override public void close() {
        if (closing) return;
        closing = true;
        commands.clear();
        commands.offer("CLOSE");
        if (child != null) daemon("Shutdown", this::awaitExit);
    }

    public void awaitExit() {
        Process p = child;
        if (p == null) return;
        try {
            if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly().waitFor(1, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    /** Reused only on the render thread. BGRA rows are top down with no padding. */
    public static final class Frame {
        public int width, height;
        public final ByteBuffer pixels = ByteBuffer.allocateDirect(CAPACITY);
    }

    // The native producer marks writes odd, completed frames even.
    // Do not upload if the producer lapped us while copying. Every published frame is complete.
    public boolean pollFrame(Frame frame) {
        ByteBuffer page = shared;
        if (page == null || closing) return false;
        int seq = page.getInt(0);
        if (seq == lastSequence || (seq & 1) != 0) return false;
        int w = page.getInt(4), h = page.getInt(8);
        if (w < 1 || h < 1 || w > MAX_WIDTH || h > MAX_HEIGHT) return false;
        ByteBuffer src = page.duplicate();
        src.position(HEADER);
        src.limit(HEADER + w * h * 4);
        frame.pixels.clear();
        frame.pixels.put(src);
        frame.pixels.flip();
        if (page.getInt(0) != seq || closing) return false;
        lastSequence = seq;
        frame.width = w;
        frame.height = h;
        return true;
    }
}
