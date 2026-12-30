package com.Lilith.FMusic.fancy.browser

import com.Lilith.FMusic.fancy.FancyClient
import com.Lilith.FMusic.fancy.FancyLogger
import java.net.URI
import java.net.URLEncoder
import java.nio.file.Paths
import java.security.MessageDigest
import java.util.Locale
import java.util.Base64

internal data class BrowserTab(val id: Int, val title: String, val url: String)
internal enum class TabAudio { PLAYING, MUTED }
internal data class BrowserContext(val id: Int, val tab: Int, val x: Int, val y: Int, val flags: Int,
                                   val link: String?, val expires: Long)

/** One local browser shared by the panel and HUD. No server messages can open a URL. */
internal object BrowserManager {
    @Volatile private var session: BrowserProcess? = null
    @Volatile var epoch = 0L
        private set
    val running get() = session != null
    @Volatile var preparing = false
        private set
    @Volatile var setupProgress = ""
        private set
    @Volatile var gpuToken = ""
        private set
    @Volatile var audible = false
        private set
    @Volatile var canUseTabs = false
        private set
    @Volatile var canFind = false
        private set
    @Volatile var canContext = false
        private set
    @Volatile var canOpenTabs = false
        private set
    @Volatile var canZoom = false
        private set
    @Volatile var zoomPercent = 100
        private set
    @Volatile var matches = 0 to 0
        private set
    @Volatile var documentPip = false
        private set
    private val pendingTabs = java.util.ArrayDeque<String>()
    private var openingAtSize = -1
    @Volatile var tabs = emptyList<BrowserTab>()
        private set
    @Volatile var activeTabId = 0
        private set
    @Volatile var ready = false
        private set
    @Volatile var url = ""
        private set
    @Volatile var title = ""
        private set
    @Volatile var error = ""
        private set
    @Volatile var loading = false
        private set
    @Volatile var fullscreen = false
        private set
    @Volatile var pinned = false
        private set
    @Volatile var canPinVideo = false
        private set
    @Volatile private var tabAudio = emptyMap<Int, TabAudio>()
    @Volatile private var canMuteTabs = false
    private var legacyMuted = false
    val muted get() = if (canMuteTabs) tabAudio[activeTabId] == TabAudio.MUTED else legacyMuted
    fun audioState(id: Int) = tabAudio[id]
    var width = 1024
        private set
    var height = 640
        private set
    private var focused = false
    private var visible = true
    private var unclaimed = false
    private val preloadMode = System.getProperty("fancymusic.browserPreload", "auto")
    private var pendingUrl = ""
    private var lastMove = ""
    private var viewportChanged = false
    private var requestedTab = 0
    private var allowPagePin = false
    @Volatile var context: BrowserContext? = null
        private set
    var cursorKey = 0
    private val frame by lazy { BrowserProcess.Frame() }

    init {
        Runtime.getRuntime().addShutdownHook(Thread({
            session?.let { it.close(); it.awaitExit() }
        }, "FancyBrowser-Exit"))
    }

    /** Once per client. Closing the browser explicitly must leave the process stopped. */
    @Synchronized fun preload() {
        if (epoch != 0L || preloadMode == "false") return
        start(background = true)
    }

    @Synchronized fun openPanel() {
        unclaimed = false
        if (!running && preloadMode != "false") start()
    }

    @Synchronized private fun start(background: Boolean = false) {
        if (running) return
        val os = System.getProperty("os.name", "")
        val windows = os.startsWith("Windows")
        val arch = when (System.getProperty("os.arch", "").lowercase(Locale.ROOT)) {
            "amd64", "x86_64" -> "x64"
            "arm64", "aarch64" -> "arm64"
            else -> ""
        }
        if (arch.isEmpty() || !(windows || os.startsWith("Linux") || os.startsWith("Mac"))) {
            if (!background) error = "Unsupported browser platform"
            return
        }
        val base = Paths.get(if (windows) System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")
            else System.getProperty("user.home"))
            .resolve("FancyMusic/Browser").toAbsolutePath()
        // Never put browser cookies in the modpack or use an existing music account profile.
        val path = FancyClient.platform.configDir.toAbsolutePath().normalize().toString()
        val instance = if (windows) path.lowercase(Locale.ROOT) else path
        val generation = ++epoch
        error = ""
        ready = false
        loading = false
        url = ""
        title = ""
        unclaimed = background
        visible = !background
        lastMove = ""
        val host = BrowserProcess { name, arg -> event(generation, name, arg) }
        session = host
        preparing = true
        Thread({
            try {
                val id = MessageDigest.getInstance("SHA-256").digest(instance.toByteArray()).take(12)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                val stock = System.getProperty("fancymusic.electronDir")?.let { Paths.get(it).toAbsolutePath().normalize() }
                val manual = System.getProperty("fancymusic.browserDir")?.let { Paths.get(it).toAbsolutePath() }
                    ?: base.resolve("electron-$arch").takeIf { BrowserProcess.Runtime.ELECTRON.installed(it) }
                    ?: base.resolve("win-x64").takeIf { windows && arch == "x64" && BrowserProcess.Runtime.CEF.installed(it) }
                if ((stock == null && manual == null && !windows) ||
                    ((stock != null || manual == null) && !BrowserInstaller.hasBridge())) {
                    event(generation, "ERROR", "Install FancyBrowser in ${base.resolve("electron-$arch")}")
                    event(generation, "EXIT", "")
                    return@Thread
                }
                val app = stock?.let { BrowserInstaller.external(base, it) { session !== host } }
                fun install(download: Boolean) = BrowserInstaller.ensure(base,
                    { synchronized(this) { if (session === host) setupProgress = it } }, { session !== host }, download)
                val runtime = stock ?: manual ?: install(!background || preloadMode == "true") ?: run {
                    // The panel may have been opened while the local cache was being checked.
                    synchronized(this) {
                        if (session !== host) return@Thread
                        if (unclaimed) { close(); return@Thread }
                    }
                    checkNotNull(install(true))
                }
                if (app == null) checkNotNull(BrowserProcess.Runtime.detect(runtime))
                if (session !== host) return@Thread
                val mode = System.getProperty("fancymusic.browserGpu", "auto")
                val gpu = windows && (mode == "true" || mode == "auto" && (stock != null || manual == null)) &&
                    (app != null || BrowserProcess.Runtime.ELECTRON.installed(runtime)) &&
                    BrowserGpu.init((app ?: runtime.resolve("resources/app")).resolve("FancyGpu.dll"))
                synchronized(this) {
                    if (session !== host) return@Thread
                    host.start(runtime, base.resolve("profiles").resolve(id), gpu, app)
                }
            } catch (e: Exception) {
                if (session !== host) return@Thread
                FancyLogger.warn("Browser setup failed: {}", e.toString())
                event(generation, "ERROR", "Browser setup failed. Check your connection or install the runtime manually.")
                event(generation, "EXIT", "")
            }
        }, "FancyBrowser-Setup").apply { isDaemon = true; start() }
    }

    @Synchronized private fun event(generation: Long, name: String, arg: String) {
        if (generation != epoch || !running) return
        when (name) {
            "READY" -> {
                preparing = false
                canPinVideo = arg == "electron"
                ready = true
                loading = pendingUrl.isNotEmpty()
                send("SIZE $width $height")
                if (!visible) send("VISIBLE 0")
                if (!canMuteTabs) mute(legacyMuted)
                focus(focused)
                if (unclaimed) FancyLogger.info("Browser preload ready ({})", arg)
                if (pendingUrl.isNotEmpty()) send("NAV " + BrowserProcess.encode(pendingUrl))
                pendingUrl = ""
                advanceTabs()
            }
            "URL" -> { context = null; url = arg }
            "CONTEXT" -> if (visible && focused && !pinned && ready) context = parseContext(arg)
            "CAPS" -> {
                val caps = arg.split(' ')
                canUseTabs = "tabs" in caps
                canOpenTabs = "open" in caps
                canFind = "find" in caps
                canContext = "context" in caps
                canZoom = "zoom" in caps
                canMuteTabs = "tabaudio" in caps
            }
            "TABS" -> updateTabs(arg)
            "ICON" -> BrowserFavicons.accept(arg)
            "FOUND" -> {
                val parts = arg.split(' ')
                if (parts.size == 3 && parts[0].toIntOrNull() == activeTabId) {
                    matches = (parts[1].toIntOrNull() ?: 0) to (parts[2].toIntOrNull() ?: 0)
                }
            }
            "ZOOM" -> if (arg.substringBefore(' ').toIntOrNull() == activeTabId) {
                zoomPercent = arg.substringAfter(' ').toIntOrNull() ?: 100
            }
            "DOCPIP" -> {
                if (documentPip && arg == "0" && pinned) pinned = false
                documentPip = arg == "1"
                // Parent and child have separate viewports even when the HUD size matches.
                viewportChanged = true
            }
            "GPU" -> gpuToken = arg
            "AUDIBLE" -> audible = arg == "1"
            "TAB_AUDIO" -> if (canMuteTabs) {
                val states = mutableMapOf<Int, TabAudio>()
                for (entry in arg.split(' ', limit = 9)) {
                    val id = entry.substringBefore(':').toIntOrNull() ?: continue
                    if (tabs.none { it.id == id }) continue
                    states[id] = when (entry.substringAfter(':')) {
                        "playing" -> TabAudio.PLAYING
                        "muted" -> TabAudio.MUTED
                        else -> continue
                    }
                }
                tabAudio = states
            }
            "REQUESTPIN" -> if (allowPagePin && !pinned && focused && visible && ready) requestedTab = arg.toIntOrNull() ?: 0
            "TITLE" -> title = arg.take(512)
            "LOADING" -> loading = arg == "1"
            "FULLSCREEN" -> fullscreen = arg == "1"
            "ERROR" -> {
                if (!unclaimed) error = arg.take(240)
                loading = false
            }
            "EXIT" -> {
                val reason = if (unclaimed) "" else error.ifEmpty { "Browser process stopped" }
                close()
                error = reason
            }
        }
    }

    private fun parseContext(data: String): BrowserContext? {
        val parts = data.split(' ', limit = 6)
        if (parts.size != 6 || parts[0].toIntOrNull() != activeTabId) return null
        val id = parts[1].toIntOrNull() ?: return null
        val x = parts[2].toIntOrNull() ?: return null
        val y = parts[3].toIntOrNull() ?: return null
        val flags = parts[4].toIntOrNull() ?: return null
        val link = if (parts[5] == "-") null else runCatching {
            String(Base64.getDecoder().decode(parts[5]), Charsets.UTF_8)
        }.getOrNull()?.takeIf { it.startsWith("http") && BrowserAddress.resolve(it) == it }
        return BrowserContext(id, activeTabId, x, y, flags, link, System.nanoTime() + 15_000_000_000L)
    }

    @Synchronized fun finishContext(menu: BrowserContext, action: String = "cancel"): Boolean {
        if (context !== menu) return false
        context = null
        if (menu.tab != activeTabId || System.nanoTime() >= menu.expires || !focused || !visible || pinned) return false
        send("EDIT ${menu.id} $action")
        return true
    }

    private fun updateTabs(data: String) {
        val fields = data.split(' ', limit = 10)
        val selected = fields[0].toIntOrNull() ?: return
        fun decode(s: String) = String(Base64.getDecoder().decode(s), Charsets.UTF_8)
        try {
            val list = fields.drop(1).take(8).map { record ->
                val parts = record.split(':', limit = 3)
                if (parts.size != 3) return
                BrowserTab(parts[0].toIntOrNull() ?: return, decode(parts[1]), decode(parts[2]))
            }
            if (list.none { it.id == selected }) return
            if (selected != activeTabId) {
                context = null
                error = ""
                lastMove = ""
                requestedTab = 0
                matches = 0 to 0
                zoomPercent = 100
            }
            tabs = list
            activeTabId = selected
            BrowserFavicons.retain(list.map { it.id })
            if (openingAtSize >= 0 && list.size != openingAtSize) {
                openingAtSize = -1
                advanceTabs()
            }
        } catch (_: IllegalArgumentException) { /* Ignore malformed host metadata. */ }
    }

    @Synchronized fun close() {
        val host = session
        session = null
        host?.close()
        ready = false
        preparing = false
        setupProgress = ""
        gpuToken = ""
        audible = false
        tabAudio = emptyMap()
        canMuteTabs = false
        legacyMuted = false
        unclaimed = false
        tabs = emptyList()
        pendingTabs.clear()
        openingAtSize = -1
        BrowserFavicons.clear()
        documentPip = false
        context = null
        canFind = false
        canContext = false
        canOpenTabs = false
        canZoom = false
        zoomPercent = 100
        matches = 0 to 0
        activeTabId = 0
        requestedTab = 0
        allowPagePin = false
        canUseTabs = false
        loading = false
        focused = false
        fullscreen = false
        pinned = false
        canPinVideo = false
        pendingUrl = ""
        url = ""
        title = ""
        error = ""
    }

    fun pollFrame(): BrowserProcess.Frame? {
        val host = session ?: return null
        if (!ready || !host.pollFrame(frame) || host !== session) return null
        return frame
    }

    @Synchronized fun navigate(address: String) {
        unclaimed = false
        val target = BrowserAddress.resolve(address)
        if (target == null) {
            error = "Enter a valid HTTP or HTTPS address"
            return
        }
        if (!running) start()
        if (!running) return
        error = ""
        loading = true
        if (ready) send("NAV " + BrowserProcess.encode(target)) else pendingUrl = target
    }

    private fun send(line: String) { if (ready) session?.send(line) }
    fun fallbackGpu() { gpuToken = ""; send("CPU") }
    @Synchronized fun newTab() {
        if (!running) start()
        else if (canUseTabs && tabs.size < 8 && openingAtSize < 0) send("NEW")
    }

    @Synchronized fun openTabs(urls: List<String>): Boolean {
        if (urls.isEmpty() || urls.size > 8 || urls.any { BrowserAddress.resolve(it) != it }) return false
        if (running && (!ready || !canOpenTabs || openingAtSize >= 0 || pendingTabs.isNotEmpty())) return false
        val reuse = !running || tabs.size == 1 && url == "about:blank" && !loading
        if (urls.size + (if (reuse) 0 else tabs.size) > 8) return false
        if (reuse) {
            navigate(urls.first())
            if (!running) return false
            pendingTabs.addAll(urls.drop(1))
        } else pendingTabs.addAll(urls)
        advanceTabs()
        return true
    }

    /** The host creates one BrowserWindow at a time. Wait for its TABS acknowledgement. */
    private fun advanceTabs() {
        if (!ready || openingAtSize >= 0 || pendingTabs.isEmpty()) return
        if (!canOpenTabs || tabs.size >= 8) { pendingTabs.clear(); return }
        openingAtSize = tabs.size
        send("OPEN " + BrowserProcess.encode(pendingTabs.removeFirst()))
    }
    fun zoom(direction: Int) { if (canZoom) send("ZOOM ${direction.coerceIn(-1, 1)}") }
    fun find(text: String, backwards: Boolean = false) {
        if (!canFind) return
        if (text.isEmpty()) {
            matches = 0 to 0
            send("STOPFIND")
        } else send("FIND " + BrowserProcess.encode(text.take(512)) + if (backwards) " -1" else " 1")
    }
    fun selectTab(id: Int) { if (canUseTabs) send("TAB $id") }
    fun closeTab(id: Int) {
        if (tabs.size == 1 && id == activeTabId) close()
        else if (canUseTabs) send("DROP $id")
    }
    fun insertText(text: String) {
        if (!canUseTabs) return text.forEach(::character)
        var start = 0
        while (start < text.length) {
            var end = minOf(start + 4096, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            send("TEXT " + BrowserProcess.encode(text.substring(start, end)))
            start = end
        }
    }
    fun media(action: String, value: Double = 0.0) {
        if (canUseTabs && action in listOf("toggle", "volume", "seek") && value.isFinite()) send("MEDIA $action $value")
    }
    fun back() { error = ""; send("BACK") }
    fun forward() { error = ""; send("FORWARD") }
    fun reload() { error = ""; send("RELOAD") }
    fun stop() = send("STOP")
    fun exitFullscreen() = send("EXITFULL")
    @Synchronized fun pagePin(value: Boolean) {
        val enabled = value && canUseTabs && ready && !pinned && visible
        if (enabled == allowPagePin) return
        allowPagePin = enabled
        if (!enabled) requestedTab = 0
        send(if (enabled) "CANPIN 1" else "CANPIN 0")
    }
    @Synchronized fun takePinRequest(): Boolean {
        val valid = requestedTab != 0 && requestedTab == activeTabId && focused && visible && !pinned && ready
        requestedTab = 0
        return valid
    }
    @Synchronized fun pin(wholePage: Boolean, fromPage: Boolean = false) {
        if (!ready) return
        pinned = true
        pagePin(false)
        if (canPinVideo && !wholePage && (fromPage || !fullscreen)) send("PINVIDEO")
    }
    @Synchronized fun restore() {
        if (pinned && canPinVideo) send("RESTORE")
        pinned = false
    }
    @Synchronized fun visible(value: Boolean) {
        if (!value) pagePin(false)
        if (value == visible) return
        visible = value
        send(if (value) "VISIBLE 1" else "VISIBLE 0")
    }
    @Synchronized fun focus(value: Boolean) {
        if (!value) context = null
        if (!value) requestedTab = 0
        focused = value
        send(if (value) "FOCUS 1" else "FOCUS 0")
    }
    @Synchronized fun mute(value: Boolean, id: Int = activeTabId) {
        if (canMuteTabs) {
            if (tabs.none { it.id == id }) return
            tabAudio = if (value) tabAudio + (id to TabAudio.MUTED) else tabAudio - id
            send("TABMUTE $id " + if (value) "1" else "0")
        } else {
            legacyMuted = value
            send(if (value) "MUTE 1" else "MUTE 0")
        }
    }
    @Synchronized fun resize(width: Int, height: Int) {
        val w = width.coerceIn(320, BrowserProcess.MAX_WIDTH)
        val h = height.coerceIn(180, BrowserProcess.MAX_HEIGHT)
        if (w == this.width && h == this.height && !viewportChanged) return
        viewportChanged = false
        this.width = w
        this.height = h
        lastMove = ""
        send("SIZE $w $h")
    }

    // CEF event_flags_t uses different bits from LWJGL's button/key indices.
    private fun flags(): Int {
        val platform = FancyClient.platform
        var bits = 0
        fun held(key: Int) = (!pinned || key != cursorKey) && platform.isKeyDown(key)
        if (held(42) || held(54)) bits = bits or 2
        if (held(29) || held(157)) bits = bits or 4
        if (held(56) || held(184)) bits = bits or 8
        if (platform.isMouseDown(0)) bits = bits or 16
        if (platform.isMouseDown(2)) bits = bits or 32
        if (platform.isMouseDown(1)) bits = bits or 64
        return bits
    }

    fun move(x: Int, y: Int, leave: Boolean = false) {
        val cmd = "MOVE $x $y ${flags()} ${if (leave) 1 else 0}"
        if (cmd == lastMove) return
        lastMove = cmd
        send(cmd)
    }
    fun button(x: Int, y: Int, button: Int, up: Boolean, clicks: Int = 1) {
        if (button in 0..2) send("BUTTON $x $y $button ${if (up) 1 else 0} $clicks ${flags()}")
    }
    fun wheel(x: Int, y: Int, delta: Int) = send("WHEEL $x $y $delta ${flags()}")
    fun character(ch: Char) = send("CHAR ${ch.code} ${flags()}")
    fun key(keyCode: Int, down: Boolean) {
        val vk = virtualKey(keyCode)
        if (vk != 0) send("KEY $vk ${if (down) 1 else 0} ${flags()}")
    }

    private fun virtualKey(code: Int): Int = when (code) {
        1 -> 27
        in 2..11 -> "1234567890"[code - 2].code
        12 -> 189
        13 -> 187
        14 -> 8
        15 -> 9
        in 16..25 -> "QWERTYUIOP"[code - 16].code
        26 -> 219
        27 -> 221
        28, 156 -> 13
        29, 157 -> 17
        in 30..38 -> "ASDFGHJKL"[code - 30].code
        39 -> 186
        40 -> 222
        41 -> 192
        42, 54 -> 16
        43 -> 220
        in 44..50 -> "ZXCVBNM"[code - 44].code
        51 -> 188
        52 -> 190
        53 -> 191
        55 -> 106
        56, 184 -> 18
        57 -> 32
        58 -> 20
        in 59..68 -> code + 53
        in 71..83 -> intArrayOf(103,104,105,109,100,101,102,107,97,98,99,96,110)[code - 71]
        87, 88 -> code + 35
        181 -> 111
        199 -> 36
        200 -> 38
        201 -> 33
        203 -> 37
        205 -> 39
        207 -> 35
        208 -> 40
        209 -> 34
        210 -> 45
        211 -> 46
        else -> 0
    }
}

internal object BrowserAddress {
    fun search(text: String) = "https://www.bing.com/search?q=" + URLEncoder.encode(text, "UTF-8")
    private val scheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val localPort = Regex("^[^/: ]+:[0-9]+(?:[/?#].*)?$")
    fun resolve(input: String): String? {
        val raw = input.trim()
        if (raw.isEmpty() || raw.length > 8192 || raw.any { it.isISOControl() || it == '\\' }) return null
        val address = when {
            localPort.matches(raw) -> "https://$raw"
            scheme.containsMatchIn(raw) -> raw
            raw.contains(' ') || !raw.contains('.') && raw != "localhost" ->
                search(raw)
            else -> "https://$raw"
        }
        val parsed = try { URI(address) } catch (_: Exception) { return null }
        if (!parsed.scheme.equals("https", true) && !parsed.scheme.equals("http", true)) return null
        if (parsed.rawAuthority.isNullOrBlank() || '@' in parsed.rawAuthority || '%' in parsed.rawAuthority) return null
        return address
    }
}
