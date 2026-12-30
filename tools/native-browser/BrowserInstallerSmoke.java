import com.Lilith.FMusic.fancy.browser.BrowserInstaller;
import com.Lilith.FMusic.fancy.browser.BrowserProcess;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

/** Java 8. Pass the original Electron ZIP for the host, "online", or "stock" and an extracted Electron directory. */
public final class BrowserInstallerSmoke {
    private static Path install(Path base) {
        try {
            return BrowserInstaller.ensure(base, p -> {
                if (!p.isEmpty() && !p.matches("[0-9]{1,3}%")) throw new AssertionError(p);
                if (p.endsWith("0%") || p.equals("99%")) System.out.println("Progress " + p);
            }, () -> false);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private static void stock(Path base, Path electron) throws IOException {
        if (BrowserProcess.Runtime.detect(electron) != null)
            throw new AssertionError("Stock Electron must require explicit opt-in");
        Path app = BrowserInstaller.external(base, electron, () -> false);
        if (!app.startsWith(base.resolve("managed")) || !Files.isRegularFile(app.resolve("frame.node")) ||
            !Files.isRegularFile(app.resolve("package.json")) || !Files.isRegularFile(app.resolve("gpu.js")) ||
            !Files.isRegularFile(app.resolve("features.js")) ||
            Files.exists(base.resolve("cache"))) throw new AssertionError("Invalid external app");
        Path js = app.resolve("main.js");
        long length = Files.size(js);
        Files.write(js, new byte[]{32}, StandardOpenOption.APPEND);
        if (!app.equals(BrowserInstaller.external(base, electron, () -> false)) || Files.size(js) != length)
            throw new AssertionError("External app repair failed");
        try {
            BrowserInstaller.external(electron, electron, () -> false);
            throw new AssertionError("Accepted browser data inside the stock distribution");
        } catch (IOException expected) {
            if (!expected.getMessage().contains("outside Electron")) throw expected;
        }
        System.out.println("Stock Electron preparation passed");
    }

    public static void main(String[] args) throws Exception {
        boolean stock = args.length == 2 && args[0].equals("stock");
        if (!stock && args.length != 1) throw new IllegalArgumentException("Expected Electron ZIP, online, or stock <dir>");
        if (!BrowserInstaller.hasBridge()) throw new AssertionError("Platform bridge missing in JAR");
        Path base = Files.createTempDirectory("Fancy Installer ");
        try {
            if (stock) {
                stock(base, Paths.get(args[1]).toAbsolutePath().normalize());
                return;
            }
            Path manual = Files.createDirectories(base.resolve("electron-x64")).resolve("manual.txt");
            Files.write(manual, new byte[]{42});
            String override = "fancymusic.browserArchive";
            System.clearProperty(override);
            if (BrowserInstaller.ensure(base, p -> {
                if (!p.isEmpty()) throw new AssertionError("Unexpected installation progress on empty cache: " + p);
            }, () -> false, false) != null) throw new AssertionError("Expected local cache miss");
            System.out.println("Empty local cache skipped without download");
            System.setProperty(override, manual.toString());
            try {
                BrowserInstaller.ensure(base, p -> {}, () -> false);
                throw new AssertionError("Corrupt archive accepted");
            } catch (IOException expected) {
                if (!"Invalid offline Electron ZIP".equals(expected.getMessage())) throw expected;
            }
            if (args[0].equals("online")) System.clearProperty(override);
            else System.setProperty(override, Paths.get(args[0]).toAbsolutePath().toString());
            AtomicBoolean cancel = new AtomicBoolean();
            try {
                BrowserInstaller.ensure(base, p -> cancel.set("90%".equals(p)), cancel::get);
                throw new AssertionError("Cancellation ignored");
            } catch (InterruptedIOException expected) {
                try (Stream<Path> paths = Files.list(base.resolve("managed"))) {
                    if (paths.anyMatch(Files::isDirectory)) throw new AssertionError("Incomplete installation");
                }
            }
            CompletableFuture<Path> parallel = CompletableFuture.supplyAsync(() -> install(base));
            Path runtime = install(base);
            if (!runtime.equals(parallel.get())) throw new AssertionError("Concurrent installs diverged");
            System.clearProperty(override);
            if (!runtime.equals(BrowserInstaller.ensure(base, p -> {}, () -> false, false)))
                throw new AssertionError("Local preload failed to reuse managed runtime");
            if (!args[0].equals("online")) System.setProperty(override, Paths.get(args[0]).toAbsolutePath().toString());
            if (BrowserProcess.Runtime.detect(runtime) != BrowserProcess.Runtime.ELECTRON)
                throw new AssertionError("Runtime did not match platform");
            Path version = runtime.resolve("version");
            byte[] original = Files.readAllBytes(version);
            Files.write(version, new byte[]{'0'});
            if (BrowserProcess.Runtime.detect(runtime) != null) throw new AssertionError("Unknown version accepted");
            Files.write(version, original);
            boolean mac = System.getProperty("os.name").startsWith("Mac");
            boolean windows = System.getProperty("os.name").startsWith("Windows");
            Path js = runtime.resolve(mac ? "app/main.js" : "resources/app/main.js");
            Path library = runtime.resolve(mac ? "Electron.app/Contents/Frameworks/Electron Framework.framework/Versions/A/Libraries/libffmpeg.dylib"
                : windows ? "ffmpeg.dll" : "libffmpeg.so");
            long jsSize = Files.size(js), librarySize = Files.size(library);
            if (mac) {
                Path framework = runtime.resolve("Electron.app/Contents/Frameworks/Electron Framework.framework");
                Path link = framework.resolve("Versions/Current");
                if (!Files.isSymbolicLink(link) || !Files.isSameFile(library, framework.resolve("Libraries/libffmpeg.dylib")) ||
                    !Files.isRegularFile(runtime.resolve("Electron.app/Contents/Resources/default_app.asar")) ||
                    Files.exists(runtime.resolve("Electron.app/Contents/Resources/app")))
                    throw new AssertionError("Incorrect macOS bundle layout");
                Files.delete(link);
                Files.createSymbolicLink(link, manual);
                if (!runtime.equals(install(base)) || !Files.isSameFile(library, framework.resolve("Libraries/libffmpeg.dylib")))
                    throw new AssertionError("Link repair failed");
            } else if (Files.exists(runtime.resolve("resources/default_app.asar"))) {
                throw new AssertionError("Default app retained");
            }
            if (!windows) {
                Path exe = runtime.resolve(mac ? "Electron.app/Contents/MacOS/Electron" : "electron");
                if (!exe.toFile().setExecutable(false, false) || !runtime.equals(install(base)) || !Files.isExecutable(exe))
                    throw new AssertionError("Executable permission repair failed");
            }
            Files.write(js, new byte[]{32}, StandardOpenOption.APPEND);
            if (!runtime.equals(install(base)) || Files.size(js) != jsSize) throw new AssertionError("App repair failed");
            Files.delete(library);
            if (!runtime.equals(install(base)) || Files.size(library) != librarySize) throw new AssertionError("Library repair failed");
            System.setProperty(override, manual.toString());
            if (!runtime.equals(install(base))) throw new AssertionError("Installed offline launch failed");
            if (Files.readAllBytes(manual)[0] != 42) throw new AssertionError("Manual runtime modified");
            System.out.println("Browser installer passed");
        } finally {
            try (Stream<Path> tree = Files.walk(base)) {
                for (Path path : tree.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new))
                    Files.delete(path);
            }
        }
    }
}
