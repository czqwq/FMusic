import com.Lilith.FMusic.fancy.browser.BrowserProcess;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Opt-in, muted test for a public video or a local fixture, using an isolated temporary profile. */
public class BrowserPlaybackProbe {
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[1].matches("https?://.+"))
            throw new IllegalArgumentException("Expected runtime directory and public test page");
        LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
        BrowserProcess browser = new BrowserProcess((op, arg) -> {
            if (op.matches("READY|ERROR|VIDEO|EXIT|FULLSCREEN|LOADING")) events.add(op + " " + arg);
        });
        BrowserProcess.Frame frame = new BrowserProcess.Frame();
        int count = 0, polls = 0, playing = 0;
        boolean pin = Boolean.getBoolean("probe.pin");
        long firstFrame = -1, lastFrame = 0;
        long first = 0, last = 0;
        try {
            browser.start(Paths.get(args[0]), Files.createTempDirectory("browser-playback-"));
            long start = System.nanoTime(), next = Long.MAX_VALUE;
            boolean requested = false;
            while (System.nanoTime() - start < 50_000_000_000L) {
                String event = events.poll(5, TimeUnit.MILLISECONDS);
                if (event != null) {
                    System.out.println(event);
                    if (event.startsWith("READY")) {
                        browser.send("SIZE 1920 1080");
                        browser.send("MUTE 1");
                        browser.send("NAV " + BrowserProcess.encode(args[1]));
                        next = System.nanoTime() + 2_000_000_000L;
                    } else if (event.startsWith("EXIT") || event.startsWith("ERROR")) break;
                    else if (event.startsWith("VIDEO [") && !event.equals("VIDEO []")) {
                        String[] values = event.substring(7, event.length() - 1).split(",");
                        if ("false".equals(values[3]) && Integer.parseInt(values[6]) >= 2) {
                            lastFrame = Long.parseLong(values[4]);
                            if (firstFrame < 0) firstFrame = lastFrame;
                            if (pin && ++playing == 3) {
                                browser.send("PINVIDEO");
                                browser.send("SIZE 960 540");
                            }
                            if (pin && playing == 9) {
                                browser.send("RESTORE");
                                browser.send("SIZE 1920 1080");
                            }
                        }
                        if (values[3].equals("true") && !requested) {
                            browser.send("MEDIA toggle 0");
                            requested = true;
                        }
                    }
                }
                if (browser.pollFrame(frame) && frame.width == 1920 && frame.height == 1080) {
                    if (count++ == 0) first = System.nanoTime();
                    last = System.nanoTime();
                }
                if (System.nanoTime() >= next) {
                    if (++polls > Integer.getInteger("probe.seconds", 20)) break;
                    browser.send("MEDIA status 0");
                    next += 1_000_000_000L;
                }
            }
        } finally {
            browser.close();
            browser.awaitExit();
        }
        if (!pin && last > first) System.out.printf("1920x1080 samples %d, %.2f fps%n", count,
            (count - 1) * 1.0e9 / (last - first));
        if (firstFrame < 0 || lastFrame <= firstFrame || count < 2)
            throw new AssertionError("No sustained playback with frame delivery");
    }
}
