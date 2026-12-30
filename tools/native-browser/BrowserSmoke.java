import com.Lilith.FMusic.fancy.browser.BrowserProcess;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Exercise the real Java 8 bridge with an isolated profile, local webpage and silent FFmpeg samples. */
public class BrowserSmoke {
    private static final String FEATURES = "<!doctype html><meta charset=utf-8><canvas width=2 height=2></canvas>"
        + "<a href='/one' style='position:fixed;left:0;top:0;width:180px;height:60px'>本地查找样本</a>"
        + "<script type=module>try{const worker=new Worker('/worker.js',{type:'module'});"
        + "const work=new Promise((resolve,reject)=>{worker.onmessage=e=>resolve(e.data);"
        + "worker.onerror=()=>reject(Error('worker'));worker.postMessage(6)});"
        + "const [module,data,result]=await Promise.all([import('/module.js'),fetch('/data.json').then(r=>r.json()),work]);"
        + "worker.terminate();if(module.scale(data.value)!==42||result!==42)throw Error('script values');"
        + "const ctx=document.querySelector('canvas').getContext('2d');ctx.fillStyle='#123456';ctx.fillRect(0,0,2,2);"
        + "if(ctx.getImageData(1,1,1,1).data.join(',')!=='18,52,86,255')throw Error('canvas pixel');"
        + "document.title='module worker fetch promise canvas'}catch(e){document.title='failed '+e}</script>";

    private static final String HTML = "<!doctype html><meta charset=utf-8>"
        + "<style>body{margin:0;background:#123456}button{width:128px;height:60px}</style>"
        + "<button id=go>Play</button><input id=field><br><video muted loop width=320 height=180></video>"
        + "<script>const v=document.querySelector('video');let ext=location.search.slice(1);"
        + "const report=s=>document.title=s; field.oninput=()=>report('typed '+field.value);"
        + "if(typeof require!=='undefined'||typeof process!=='undefined')throw Error('Unexpected page bindings');"
        + "const once=(target,name)=>new Promise((resolve,reject)=>{target.addEventListener(name,resolve,{once:true});"
        + "target.addEventListener('error',reject,{once:true})});"
        + "async function append(ms,track,codec){const buf=ms.addSourceBuffer(track+'/mp4; codecs=\"'+codec+'\"');"
        + "const bytes=await(await fetch('/'+track[0]+'.mp4')).arrayBuffer(),view=new DataView(bytes);"
        + "let pos=0,from=0,fragments=0;"
        + "async function push(to){const done=once(buf,'updateend');buf.appendBuffer(bytes.slice(from,to));await done;from=to}"
        + "while(pos+8<=bytes.byteLength){const size=view.getUint32(pos);if(size<8)throw Error('box');"
        + "if(view.getUint32(pos+4)===0x6d6f6f66){await push(pos);fragments++}pos+=size}"
        + "await push(bytes.byteLength);if(fragments<2||buf.buffered.end(0)<3)throw Error('fragment count')}"
        + "async function mse(){const ctx=new OfflineAudioContext(2,48000,48000);"
        + "const pcm=await ctx.decodeAudioData(await(await fetch('/video.mp4')).arrayBuffer());"
        + "if(pcm.duration<3.9||pcm.numberOfChannels!==2)throw Error('AAC decode');"
        + "const ms=new MediaSource();v.src=URL.createObjectURL(ms);await once(ms,'sourceopen');"
        + "await Promise.all([append(ms,'video','avc1.42C01E'),append(ms,'audio','mp4a.40.2')]);ms.endOfStream()}"
        + "go.onclick=async()=>{try{if(ext==='mse')await mse();else v.src=ext==='converted'?'/converted.webm':'/video.'+ext;"
        + "await v.play()}catch(e){if(!v.error)report('failed '+e)}};"
        + "v.onplaying=()=>{if(v.dataset.start)return;v.dataset.start='1';"
        + "v.requestVideoFrameCallback(function frame(t,info){if(ext==='mse'&&info.mediaTime<1.5)"
        + "v.requestVideoFrameCallback(frame);else report('playing '+ext+' '+info.mediaTime)})};"
        + "v.onerror=()=>report('failed code '+v.error.code);"
        + "window.onkeydown=e=>{if(e.key==='f')v.requestFullscreen()};"
        + "requestAnimationFrame(()=>requestAnimationFrame(()=>report('JS '+(6*7)+' '+ext+' '+['video/webm; codecs=vp9','audio/webm; codecs=opus',"
        + "'video/mp4; codecs=avc1.42E01E','audio/mp4; codecs=mp4a.40.2']"
        + ".map(t=>v.canPlayType(t)||'no').join('/'))));</script>";
    private final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
    private BrowserProcess browser = new BrowserProcess((op, arg) -> events.add(op + " " + arg));
    private final BrowserProcess.Frame frame = new BrowserProcess.Frame();

    private String expect(String... starts) throws Exception {
        long start = System.nanoTime();
        while (System.nanoTime() - start < 20_000_000_000L) {
            String s = events.poll(250, TimeUnit.MILLISECONDS);
            if (s == null) continue;
            if (!s.startsWith("TABS ")) System.out.println(s);
            for (String prefix : starts) if (s.startsWith(prefix)) return s;
            if (s.startsWith("EXIT") || s.startsWith("ERROR") || s.startsWith("TITLE failed") ||
                s.startsWith("REQUESTPIN "))
                throw new AssertionError(s);
        }
        throw new AssertionError("Timed out waiting for " + starts[0]);
    }

    private void waitFrame(int w, int h, boolean background) throws Exception {
        for (int i = 0; i < 500; i++) {
            if (browser.pollFrame(frame) && frame.width == w && frame.height == h) {
                if (!background || frame.pixels.getInt((w*h - 1)*4) == 0x563412FF) return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Missing or incorrect BGRA frame at " + w + "x" + h);
    }

    private void click(int x) {
        browser.send("MOVE " + x + " 30 0 0");
        browser.send("BUTTON " + x + " 30 0 0 1 16");
        browser.send("BUTTON " + x + " 30 0 1 1 0");
    }

    private void menuAndTools(String base) throws Exception {
        browser.send("FOCUS 1");
        browser.send("FIND " + BrowserProcess.encode("查找样本") + " 1");
        expect("FOUND 1 1 1");
        browser.send("STOPFIND");
        expect("FOUND 1 0 0");
        browser.send("ZOOM 1");
        expect("ZOOM 1 110");
        browser.send("ZOOM 0");
        expect("ZOOM 1 100");
        browser.send("MOVE 50 30 0 0");
        browser.send("BUTTON 50 30 1 0 1 64");
        browser.send("BUTTON 50 30 1 1 1 0");
        String[] parts = expect("CONTEXT 1 ").split(" ");
        if (parts.length != 7 || !parts[6].equals(BrowserProcess.encode(base.replace("?", "one"))))
            throw new AssertionError("Wrong link context");
        browser.send("EDIT " + parts[2] + " cancel");
        System.out.println("PASS: Chinese find, zoom and Chromium link context menu.");
    }

    private static final String SCROLL = "<!doctype html><style>html{scrollbar-width:none}"
        + "body{margin:0;height:50000px;background:#123456}"
        + "section{position:fixed;top:0;width:180px;height:300px;overflow:auto}"
        + "div{height:10000px}</style><section id=inner><div></div></section>"
        + "<section id=stepped style='left:200px'><div></div></section><script>"
        + "const inner=document.querySelector('#inner'),stepped=document.querySelector('#stepped');"
        + "let sum=0;stepped.addEventListener('wheel',e=>{e.preventDefault();"
        + "if(!e.isTrusted)return;sum+=e.deltaY;stepped.scrollTop+=Math.sign(e.deltaY)*40},{passive:false});"
        + "const report=()=>document.title=['scroll',scrollY,inner.scrollTop,sum,stepped.scrollTop].join(' ');"
        + "requestAnimationFrame(()=>requestAnimationFrame(()=>setInterval(report,50)))"
        + "</script>";

    private void wheel(int x, int amount, int count) {
        browser.send("MOVE " + x + " 150 0 0");
        for (int i = 0; i < count; i++) browser.send("WHEEL " + x + " 150 " + amount + " 0");
    }

    private void scrolling(String base) throws Exception {
        browser.send("NAV " + BrowserProcess.encode(base.replace("?", "scroll")));
        expect("TITLE scroll 0 0 0 0");
        waitFrame(640, 360, true);
        browser.send("FOCUS 1");
        wheel(540, -120, 10); // One Minecraft tick can deliver a burst of events.
        expect("TITLE scroll 1200 0 0 0");
        wheel(90, -1200, 1); // Other drivers combine the same burst into one large delta.
        expect("TITLE scroll 1200 1200 0 0");
        wheel(90, -15, 1);
        expect("TITLE scroll 1200 1215 0 0");
        wheel(90, 120, 5);
        expect("TITLE scroll 1200 615 0 0");
        wheel(250, -120, 10);
        String first = expect("TITLE scroll 1200 615 1200 ");
        wheel(250, -1200, 1);
        String second = expect("TITLE scroll 1200 615 2400 ");
        // A page can implement its own scroll steps. Chromium may still merge
        // individual notches, but must not collapse a whole burst to one step.
        int before = Integer.parseInt(first.substring(first.lastIndexOf(' ') + 1));
        int after = Integer.parseInt(second.substring(second.lastIndexOf(' ') + 1));
        if (before <= 80 || after - before <= 80)
            throw new AssertionError("Coalesced wheel input: " + first + ", " + second);
        // A free-spinning wheel keeps supplying batches at game tick boundaries.
        // Check actual scroll distance, including fine and combined reverse input.
        String nested = " 615 2400 " + after;
        for (int tick = 0; tick < 12; tick++) {
            if (tick > 0) Thread.sleep(50);
            wheel(540, -120, 10);
        }
        long release = System.nanoTime();
        expect("TITLE scroll 15600" + nested);
        long tail = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - release);
        if (tail >= 1000) throw new AssertionError("Free-spin scroll took another " + tail + " ms after release");
        wheel(540, -5, 180);
        expect("TITLE scroll 16500" + nested);
        wheel(540, 14400, 1);
        expect("TITLE scroll 2100" + nested);
        System.out.println("PASS: free-spin 14400 px, " + tail + " ms after release, fine +900 px and reverse -14400 px.");
        System.out.println("PASS: burst, combined, fine and reverse wheel, nested and script-controlled scrolling.");
    }

    private void tabs() throws Exception {
        browser.send("TEXT " + BrowserProcess.encode("中文🚀"));
        expect("TITLE typed x中文🚀");
        for (int i = 2; i <= 8; i++) {
            browser.send("NEW");
            String state = expect("TABS " + i + " ");
            if (state.split(" ").length != i + 2) throw new AssertionError(state);
        }
        browser.send("NEW");
        browser.send("TAB 1");
        expect("TITLE typed x中文🚀");
        String state = expect("TABS 1 ");
        if (state.split(" ").length != 10) throw new AssertionError(state);
        browser.send("TAB 8");
        expect("TABS 8 ");
        for (int i = 8; i > 1; i--) {
            browser.send("DROP " + i);
            expect("TABS " + (i - 1) + " ");
        }
        expect("AUDIBLE 0");
        System.out.println("PASS: text, eight tabs, switching, closing and restoring the original page.");
    }

    private void controls() throws Exception {
        browser.send("MEDIA toggle 0");
        browser.send("MEDIA volume -0.5");
        browser.send("MEDIA seek -5");
        browser.send("MEDIA seek 1");
        browser.send("MEDIA status 0");
        String status = expect("VIDEO [320,180,");
        String[] parts = status.substring(7, status.length() - 1).split(",");
        if (!parts[3].equals("true") || Math.abs(Double.parseDouble(parts[2]) - 1) > 0.1 ||
            Double.parseDouble(parts[5]) != 0.5) throw new AssertionError(status);
        browser.send("MEDIA toggle 0");
        browser.send("MEDIA status 0");
        if (!expect("VIDEO [320,180,").contains(",false,")) throw new AssertionError("Resume failed");
    }

    private static final String NESTED = "<!doctype html><iframe width=600 height=340 allowfullscreen></iframe>"
        + "<script>const child=document.querySelector('iframe').contentDocument;"
        + "const root=child.body.attachShadow({mode:'open'});"
        + "root.innerHTML='<div class=video-js><video width=320 height=180 autoplay muted loop src=/video.mp4></video>"
        + "<span>captions</span></div>';"
        + "root.querySelector('video').onplaying=()=>document.title='nested video';"
        + "child.onfullscreenchange=()=>{if(root.fullscreenElement?.querySelector('span'))document.title='captions kept'};"
        + "document.cookie='fixture=present; Max-Age=120; SameSite=Strict';localStorage.fixture='ok'</script>";

    // Both videos use local silent samples. The smaller, paused one owns the clicked control.
    private static final String PLAYERS = "<!doctype html><meta charset=utf-8>"
        + "<style>body{margin:0}button{width:120px;height:60px}video{display:block}</style>"
        + "<div id=player class=bpx-player-container><div class=bpx-player-control-bottom-right>"
        + "<button id=pip class=bpx-player-ctrl-pip aria-label=画中画><svg width=60 height=40></svg></button>"
        + "<button id=settings title=开启自动小窗>Setting</button>"
        + "<button class=bpx-player-ctrl-web>网页全屏</button><button id=full class=bpx-player-ctrl-full>全屏</button></div>"
        + "<video id=film muted loop src=/v.mp4 width=320 height=180></video>"
        + "<span>弹幕 字幕</span></div>"
        + "<video muted loop autoplay src=/video.mp4 width=560 height=290></video>"
        + "<script>const report=t=>document.title=t;film.volume=.25;"
        + "if(location.search==='?live'){player.className='live-player-mounter';pip.className='';pip.title='小窗播放';"
        + "pip.removeAttribute('aria-label')}"
        + "pip.onclick=e=>report(e.isTrusted?'original control':'synthetic click');"
        + "settings.onclick=()=>{pip.click();setTimeout(()=>report('setting kept'),220)};"
        + "full.onclick=()=>document.fullscreenElement?document.exitFullscreen():player.requestFullscreen();"
        + "window.onkeydown=e=>{if(e.key==='r')pip.remove()};"
        + "new MutationObserver(()=>report(document.querySelector('[title=游戏小窗]')?'added':'removed'))"
        + ".observe(player,{childList:true,subtree:true});"
        + "document.onfullscreenchange=()=>{const el=document.fullscreenElement;"
        + "report(!el?'restored':el===player&&el.querySelector('span')&&el.contains(settings)?'layers kept':'failed target')};"
        + "film.play().then(()=>{film.pause();report('players '+document.pictureInPictureEnabled+' '+"
        + "document.featurePolicy.allowsFeature('camera'))}).catch(e=>report('failed '+e))"
        + "</script>";

    private void players(String base) throws Exception {
        browser.send("CANPIN 1");
        browser.send("NAV " + BrowserProcess.encode(base + "ordinary"));
        expect("TITLE players ");
        click(60);
        expect("TITLE original control");
        click(180);
        expect("TITLE setting kept");
        browser.send("CANPIN 0");
        if (!Boolean.getBoolean("fixture.bili")) return;
        // The isolated fixture runner enables the Bilibili adapter only for /bili on loopback.
        for (String page : new String[] {"bili?live", "bili"}) {
            browser.send("NAV " + BrowserProcess.encode(base + page));
            expect("TITLE players false false");
            click(60);
            expect("TITLE original control");
            browser.send("CANPIN 1");
            click(180);
            expect("TITLE setting kept");
            click(60);
            expect("REQUESTPIN 1");
            browser.send("CANPIN 0");
            browser.send("PINVIDEO");
            expect("TITLE layers kept");
            browser.send("MEDIA status 0");
            String status = expect("VIDEO [320,180,");
            if (!status.contains(",true,") || !status.contains(",0.25,")) throw new AssertionError(status);
            browser.send("RESTORE");
            expect("TITLE restored");
            click(300);
            expect("FULLSCREEN 1");
            expect("TITLE layers kept");
            browser.send("RESTORE"); // A website's own fullscreen survives HUD restoration.
            click(420);
            expect("FULLSCREEN 0");
            expect("TITLE restored");
        }
        browser.send("CANPIN 1");
        browser.send("KEY 82 1 0");
        browser.send("KEY 82 0 0");
        expect("TITLE added");
        click(60);
        expect("REQUESTPIN 1");
        browser.send("CANPIN 0");
        expect("TITLE removed");
        System.out.println("PASS: Bilibili controls, click isolation, PiP policy, player selection, layers and restore.");
    }

    private void test(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            boolean video = path.equals("/video.webm") || path.equals("/video.mp4") || path.equals("/converted.webm")
                || path.equals("/v.mp4") || path.equals("/a.mp4");
            String content = HTML;
            String type = video ? "video/" + path.substring(path.lastIndexOf('.') + 1) : "text/html";
            switch (path) {
                case "/features": content = FEATURES; break;
                case "/scroll": content = SCROLL; break;
                case "/module.js": type = "text/javascript"; content = "export const scale=x=>x*7"; break;
                case "/worker.js":
                    type = "text/javascript";
                    content = "import {scale} from '/module.js';self.onmessage=e=>postMessage(scale(e.data))";
                    break;
                case "/data.json": type = "application/json"; content = "{\"value\":6}"; break;
                case "/bili":
                case "/ordinary":
                    content = PLAYERS;
                    exchange.getResponseHeaders().set("Permissions-Policy", "camera=(), picture-in-picture=*");
                    break;
                case "/nested": content = NESTED; break;
                case "/saved":
                    content = "<script>document.title=localStorage.fixture==='ok'&&document.cookie.includes('fixture=present')?"
                        + "'persisted':'failed persistence'</script>";
                    break;
            }
            byte[] data = video ? Files.readAllBytes(Paths.get(args[1], path.substring(1))) : content.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", type);
            exchange.sendResponseHeaders(200, data.length);
            try { exchange.getResponseBody().write(data); } finally { exchange.close(); }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/?";
        try {
            browser.start(Paths.get(args[0]), Paths.get(args[1], "test profile"));
            boolean electron = expect("READY").equals("READY electron");
            if (electron != (BrowserProcess.Runtime.detect(Paths.get(args[0])) == BrowserProcess.Runtime.ELECTRON))
                throw new AssertionError("Unexpected browser backend");
            browser.send("SIZE 640 360");
            browser.send("NAV " + BrowserProcess.encode(base.replace("?", "features")));
            expect("TITLE module worker fetch promise canvas");
            if (electron) {
                menuAndTools(base);
                scrolling(base);
            }
            browser.send("NAV " + BrowserProcess.encode(base + "webm"));
            expect("TITLE JS 42 webm ");
            waitFrame(640, 360, true);
            browser.send("FOCUS 1");
            click(166);
            browser.send("CHAR 20013 0");
            expect("TITLE typed 中");
            browser.send("KEY 65 1 4");
            browser.send("KEY 65 0 4");
            browser.send("CHAR 120 0");
            expect("TITLE typed x");
            if (electron) tabs();
            click(60);
            expect("TITLE playing webm");
            browser.send("KEY 70 1 0");
            browser.send("KEY 70 0 0");
            expect("FULLSCREEN 1");
            browser.send("SIZE 960 540");
            waitFrame(960, 540, false);
            for (int i = 0; i < 5; i++) waitFrame(960, 540, false);
            browser.send("EXITFULL");
            expect("FULLSCREEN 0");
            browser.send("NAV " + BrowserProcess.encode(base + "mp4"));
            expect("TITLE JS 42 mp4 ");
            waitFrame(960, 540, true);
            click(60);
            String result = expect("TITLE playing mp4", "TITLE failed");
            System.out.println("H.264/AAC capability = " + result);
            if (electron && !result.startsWith("TITLE playing mp4")) throw new AssertionError(result);
            if (result.startsWith("TITLE playing mp4")) {
                browser.send("NAV " + BrowserProcess.encode(base + "mse"));
                expect("TITLE JS 42 mse ");
                waitFrame(960, 540, true);
                click(60);
                expect("TITLE playing mse");
                if (electron) {
                    controls();
                    browser.send("PINVIDEO");
                    expect("FULLSCREEN 1");
                    browser.send("RESTORE");
                    expect("FULLSCREEN 0");
                    browser.send("NAV " + BrowserProcess.encode(base.replace("?", "nested")));
                    expect("TITLE nested video");
                    browser.send("PINVIDEO");
                    expect("TITLE captions kept");
                    browser.send("RESTORE");
                    expect("FULLSCREEN 0");
                    players(base.replace("?", ""));
                    System.out.println("PASS: MP4, stereo AAC decode, separate MSE tracks, automatic video pin and restore.");
                }
            }
            browser.send("NAV " + BrowserProcess.encode(base + "converted"));
            expect("TITLE JS 42 converted ");
            waitFrame(960, 540, true);
            click(60);
            expect("TITLE playing converted");
            browser.send("NAV " + BrowserProcess.encode("file:///"));
            expect("ERROR Only HTTP");
            browser.close();
            expect("EXIT");
            if (electron) {
                browser = new BrowserProcess((op, arg) -> events.add(op + " " + arg));
                browser.start(Paths.get(args[0]), Paths.get(args[1], "test profile"));
                expect("READY electron");
                browser.send("NAV " + BrowserProcess.encode(base.replace("?", "saved")));
                expect("TITLE persisted");
                browser.close();
                expect("EXIT");
            }
            System.out.println("PASS: Java bridge, JS, Chinese input, VP9/Opus, fullscreen, resize, scheme restriction, exit.");
        } finally {
            browser.close();
            browser.awaitExit();
            server.stop(0);
        }
    }
    public static void main(String[] args) throws Exception { new BrowserSmoke().test(args); }
}
