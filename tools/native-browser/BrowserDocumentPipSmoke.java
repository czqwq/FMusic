import com.Lilith.FMusic.fancy.browser.BrowserProcess;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Offline, native Chromium Document PiP including a real MSE element and DOM controls. */
public class BrowserDocumentPipSmoke {
    private static final String HTML = "<!doctype html><meta charset=utf-8>"
        + "<style>body{margin:0;background:#123456}button{width:100px;height:60px}</style>"
        + "<div class=bpx-player-container><div class=bpx-player-control-bottom-right>"
        + "<button class=bpx-player-ctrl-pip id=pip>PiP</button><button id=other>Other</button></div>"
        + "<div id=area><video width=320 height=180 id=film muted loop></video></div></div>"
        + "<script>const report=t=>document.title=t; const v=film,host=area;"
        + "const ms=new MediaSource();v.src=URL.createObjectURL(ms);"
        + "ms.onsourceopen=async()=>{const sb=ms.addSourceBuffer('video/mp4; codecs=\"avc1.42C01E\"');"
        + "sb.onupdateend=()=>ms.endOfStream();sb.appendBuffer(await(await fetch('/v.mp4')).arrayBuffer())};"
        + "v.play().then(()=>report('playing'));v.onerror=()=>report('failed video');"
        + "pip.onclick=async()=>{try{const w=await documentPictureInPicture.requestWindow({width:560,height:315});"
        + "if(w!==documentPictureInPicture.window||w.require||w.process)throw Error('wrong window');"
        + "let d=w.document;d.body.style='margin:0;background:red';"
        + "const control=d.createElement('button');control.textContent='player';control.style='width:100px;height:60px';"
        + "control.onclick=()=>{d.body.style.background='lime';report('child clicked '+w.innerWidth+'x'+w.innerHeight)};"
        + "const exit=control.cloneNode(true);exit.onclick=()=>w.close();d.body.append(control,exit,d.createElement('br'),v);"
        + "w.addEventListener('pagehide',()=>{host.append(v);report(ms.readyState!=='closed'&&!v.paused?'returned':'failed restored playback')});"
        + "report(ms.readyState!=='closed'&&!v.paused?'native window':'failed mse');"
        + "}catch(e){report('failed '+e)}};"
        + "other.onclick=()=>documentPictureInPicture.requestWindow().then(()=>report('failed unauthorized'),()=>report('denied'));"
        + "if(location.search==='?compat'){pip.remove();const container=other.closest('.bpx-player-container');"
        + "container.style.background='red';other.onclick=()=>{container.style.background='lime';report('compat clicked')};"
        + "new MutationObserver(()=>{if(container.querySelector('[title=游戏小窗]'))report('supplied')})"
        + ".observe(container,{subtree:true,childList:true})}</script>";

    private final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
    private volatile String gpuToken = "";
    private final BrowserProcess browser = new BrowserProcess((op, arg) -> {
        if (op.equals("GPU")) gpuToken = arg;
        if (op.matches("READY|ERROR|TITLE|DOCPIP|REQUESTPIN|FULLSCREEN|EXIT|GPU|VIDEO")) {
            System.out.println(op + " " + arg);
            events.add(op + " " + arg);
        }
    });
    private final BrowserProcess.Frame frame = new BrowserProcess.Frame();

    private String expect(String prefix) throws Exception {
        long start = System.nanoTime();
        while (System.nanoTime() - start < 8_000_000_000L) {
            String value = events.poll(100, TimeUnit.MILLISECONDS);
            if (value == null) continue;
            if (value.startsWith(prefix)) return value;
            if (value.matches("(?:ERROR|EXIT|TITLE failed|FULLSCREEN 1|REQUESTPIN).*")) throw new AssertionError(value);
        }
        throw new AssertionError("Missing " + prefix);
    }

    private void click(int x) {
        browser.send("MOVE " + x + " 30 0 0");
        browser.send("BUTTON " + x + " 30 0 0 1 16");
        browser.send("BUTTON " + x + " 30 0 1 1 0");
    }

    private void pixel(int w, int h, int color) throws Exception {
        for (int i = 0; i < 500; i++) {
            if (browser.pollFrame(frame) && frame.width == w && frame.height == h &&
                frame.pixels.getInt((w * h - 1) * 4) == color) return;
            Thread.sleep(10);
        }
        throw new AssertionError("Missing BGRA " + Integer.toHexString(color) + " at " + w + "x" + h);
    }

    private void run(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", Integer.getInteger("fixture.port", 0)), 0);
        server.createContext("/", exchange -> {
            boolean video = exchange.getRequestURI().getPath().equals("/v.mp4");
            byte[] data = video ? Files.readAllBytes(Paths.get(args[1], "v.mp4")) : HTML.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", video ? "video/mp4" : "text/html");
            exchange.sendResponseHeaders(200, data.length);
            try { exchange.getResponseBody().write(data); } finally { exchange.close(); }
        });
        server.start();
        boolean gpu = Boolean.getBoolean("fixture.gpu");
        try {
            if (args[0].equals("--serve")) {
                System.out.println("Fixture http://127.0.0.1:" + server.getAddress().getPort() + "/bili");
                Thread.sleep(600_000L);
                return;
            }
            browser.start(Paths.get(args[0]), Files.createTempDirectory(Paths.get(args[1]), "doc-"), gpu);
            expect("READY electron");
            browser.send("SIZE 960 540");
            browser.send("MUTE 1");
            browser.send("FOCUS 1");
            String page = "http://127.0.0.1:" + server.getAddress().getPort() + "/bili";
            browser.send("NAV " + BrowserProcess.encode(page));
            expect("TITLE playing");
            if (gpu && gpuToken.isEmpty()) expect("GPU ");
            String token = gpuToken;
            click(150);
            expect("TITLE denied");
            for (int i = 0; i < 2; i++) {
                browser.send("CANPIN 1");
                browser.send("MEDIA status 0");
                expect("VIDEO [320,180,");
                click(30);
                expect("REQUESTPIN 1");
                browser.send("CANPIN 0");
                browser.send("PINVIDEO");
                expect("DOCPIP 1");
                browser.send("SIZE 560 315");
                pixel(560, 315, 0x0000FFFF);
                int width = i == 0 ? 720 : 360;
                int height = i == 0 ? 360 : 480;
                browser.send("SIZE " + width + " " + height);
                pixel(width, height, 0x0000FFFF);
                browser.send("MEDIA status 0");
                if (!expect("VIDEO [320,180,").contains(",false,")) throw new AssertionError("MSE paused");
                click(30);
                expect("TITLE child clicked " + width + "x" + height);
                pixel(width, height, 0x00FF00FF);
                if (i == 0) browser.send("RESTORE");
                else click(150);
                expect("DOCPIP 0");
                browser.send("SIZE 960 540");
                if (gpu) {
                    if (gpuToken.isEmpty()) expect("GPU ");
                    if (gpuToken.isEmpty() || token.equals(gpuToken)) throw new AssertionError("No fresh texture");
                    token = gpuToken;
                } else pixel(960, 540, 0x563412FF);
                browser.send("MEDIA status 0");
                if (!expect("VIDEO [320,180,").contains(",false,")) throw new AssertionError("Playback lost on return");
            }
            browser.send("NAV " + BrowserProcess.encode(page + "?compat"));
            expect("TITLE playing");
            browser.send("CANPIN 1");
            expect("TITLE supplied");
            click(30);
            expect("REQUESTPIN 1");
            browser.send("CANPIN 0");
            browser.send("PINVIDEO");
            expect("DOCPIP 1");
            pixel(560, 315, 0x0000FFFF);
            click(30);
            expect("TITLE compat clicked");
            pixel(560, 315, 0x00FF00FF);
            browser.send("RESTORE");
            expect("DOCPIP 0");
            browser.send("MEDIA status 0");
            if (!expect("VIDEO [320,180,").contains(",false,")) throw new AssertionError("Compatibility playback lost");
            System.out.println("PASS: native Document PiP MSE, 720x360 and 360x480 resize, DOM controls, child/host close, texture restore, site fallback.");
        } finally {
            browser.close();
            browser.awaitExit();
            server.stop(0);
        }
    }

    public static void main(String[] args) throws Exception {
        new BrowserDocumentPipSmoke().run(args);
    }
}
