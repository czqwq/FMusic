package com.Lilith.FMusic.dango.fanqie

import com.Lilith.FMusic.dango.music.*
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import java.util.Properties
import java.util.concurrent.TimeUnit

internal object Fanqie : MusicSourceApi {
    override val source = MusicSource.FANQIE
    // Books and chapters use their own catalog and local audio pipeline.
    override fun search(query: String) = emptyList<NeteaseTrack>()
    override fun songUrl(track: NeteaseTrack, quality: AudioQuality, active: () -> Boolean) = null
    override fun lyrics(track: NeteaseTrack) = null
    private val root by lazy {
        val dir = System.getProperty("fmusic.fanqie.dir")?.let(::File)
            ?: com.Lilith.FMusic.dango.FancyMusic.instance.clientDir.resolveSibling("fanqie").toFile()
        dir.resolve("cache").mkdirs()
        dir
    }
    private val cache get() = root.resolve("cache")
    private val shelfFile get() = root.resolve("shelf.properties")
    private fun read(file: File) = Properties().apply {
        if (file.isFile) file.inputStream().use { load(it) }
    }
    private val shelf by lazy { read(shelfFile) }
    private val art by lazy { runCatching { read(cache.resolve("covers.properties")) }.getOrDefault(Properties()) }
    data class Tone(val key:String, val label:String, val tag:String)
    private val local = listOf(Tone("Huihui","慧慧","离线朗读"), Tone("Yaoyao","瑶瑶","离线朗读"), Tone("Kangkang","康康","离线朗读"))
    private val defaults = listOf(Tone("Fanqie74","成熟大叔音升级版","智能朗读"), Tone("Fanqie6","温柔淑女音","智能朗读"))
    private val windows = System.getProperty("os.name","").startsWith("Windows",ignoreCase=true)
    private val mac = System.getProperty("os.name","").startsWith("Mac",ignoreCase=true)
    private val macKey=Regex("Mac[0-9a-f]{32}")
    private fun macVoices(lines:List<String>):List<Tone> {
        val pattern=Regex("""^(.+?)\s+zh[_-](CN|TW|HK|SG|MO)\s*(?:#.*)?$""",RegexOption.IGNORE_CASE)
        return lines.mapNotNull { line ->
            val match=pattern.matchEntire(line.trim()) ?: return@mapNotNull null
            val name=match.groupValues[1]
            val key=java.util.UUID.nameUUIDFromBytes(name.toByteArray()).toString().replace("-","")
            Tone("Mac$key",name,"本地朗读 · "+match.groupValues[2])
        }.distinctBy { it.key }.sortedByDescending { it.tag.endsWith("CN") }
    }
    private val powershell by lazy {
        if(!windows)return@lazy null
        System.getenv("SystemRoot")?.let { File(it,"System32/WindowsPowerShell/v1.0/powershell.exe") }?.takeIf { it.isFile }
    }
    private val installed by lazy {
        runCatching {
            if(mac){
                val list=Files.createTempFile(cache.toPath(),"voices-", ".txt").toFile()
                try {
                    val p=ProcessBuilder("/usr/bin/say","-v","?").redirectOutput(list).start()
                    try {
                        check(p.waitFor(8,TimeUnit.SECONDS) && p.exitValue()==0)
                        return@runCatching macVoices(list.readLines())
                    } finally { if(p.isAlive)p.destroyForcibly() }
                } finally { list.delete() }
            }
            val exe=powershell ?: return@runCatching emptyList<Tone>()
            val command="[Windows.Media.SpeechSynthesis.SpeechSynthesizer,Windows.Media.SpeechSynthesis,ContentType=WindowsRuntime]::AllVoices | ForEach-Object { \$_.DisplayName }"
            val builder=ProcessBuilder(exe.path,"-NoProfile","-NonInteractive","-Command",command).directory(root)
            builder.environment().putAll(mapOf("TEMP" to root.path,"TMP" to root.path))
            val p=builder.start()
            try {
                check(p.waitFor(8,TimeUnit.SECONDS) && p.exitValue()==0)
                val names=p.inputStream.bufferedReader().use { it.readLines() }
                local.filter { "Microsoft "+it.key in names }
            } finally { if(p.isAlive)p.destroyForcibly() }
        }.getOrDefault(emptyList())
    }
    private val choice get() = root.resolve("voice.txt")
    private val aiKey = Regex("Fanqie[1-9][0-9]{0,5}")
    private val humanKey = Regex("Real[0-9]{15,19}")
    private val savedVoice by lazy { runCatching { choice.readText().trim() }.getOrNull()?.takeIf { key ->
        (windows && local.any{it.key==key}) || aiKey.matches(key)
    } ?: if(windows)"Huihui" else defaults.first().key }
    private val catalogs = java.util.concurrent.ConcurrentHashMap<String, List<Item>>()
    private val prefix = Regex("""^\s*第?\s*[0-9]+\s*[集章回]?\s*[.、:：-]?\s*""")
    private fun title(s:String) = s.replaceFirst(prefix,"").trim()
    private fun match(id:String,name:String):Item? {
        val key=title(name)
        if(key.isEmpty())return null
        val rows=catalogs.computeIfAbsent(id){lookup(it,true).items}
        return rows.singleOrNull { title(it.name)==key }
    }
    private val menus = java.util.concurrent.ConcurrentHashMap<String,List<Tone>>()
    private fun loadMenu(book:String):List<Tone> {
        require(digits.matches(book))
        val home="https://fanqienovel.com/"
        val data=SourceHttp.json(home+"reading/bookapi/audio/toneinfo/?book_id=$book&aid=1967",home).getAsJsonObject("data")
        val ai=data.getAsJsonArray("tts_tones")?.toList().orEmpty().mapNotNull {
            val row=it.asJsonObject
            val key="Fanqie"+row.str("id")
            if(!aiKey.matches(key) || row.str("title").isBlank())null
            else Tone(key,row.str("title"),"智能朗读 "+row.str("description"))
        }
        val real=data.getAsJsonArray("audio_tones")?.toList().orEmpty().mapNotNull {
            val row=it.asJsonObject
            val id=row.str("abook_id")
            if(!digits.matches(id))null else Tone("Real"+id,row.str("title").removePrefix("主播："),"真人讲书")
        }
        return (real+ai).distinctBy{it.key}
    }
    fun available(book:String,chapter:String):List<Tone> {
        val menu=menus.computeIfAbsent(book){loadMenu(it)}
        return (menu.ifEmpty { defaults }+installed).filter { !it.key.startsWith("Real") || runCatching { match(it.key.drop(4),chapter)!=null }.getOrDefault(false) }
    }
    private var pending:java.util.concurrent.CompletableFuture<List<Tone>>?=null
    private var target=""
    private var options=defaults
    var menuStatus=""
        private set
    fun optionsFor(t:NeteaseTrack?):List<Tone> {
        val id=t?.albumId.orEmpty()
        val token=id+":"+t?.id
        if(target!=token){
            target=token
            options=defaults
            val name=t?.name.orEmpty()
            menuStatus=if(digits.matches(id))"正在查询本书音色…" else "播放章节后显示在线音色"
            pending=if(digits.matches(id))java.util.concurrent.CompletableFuture.supplyAsync {
                installed
                available(id,name)
            } else null
        }
        pending?.takeIf{it.isDone}?.let {
            pending=null
            options=try { it.join().also { menuStatus=when {
                installed.isNotEmpty() -> ""
                mac -> "未检测到中文系统语音，请在 macOS 中下载中文语音"
                windows -> "未检测到兼容的离线语音"
                else -> "当前系统使用在线朗读"
            } } }
                catch(e:Exception){menuStatus="查询失败，显示常用音色";defaults+installed}
        }
        return options
    }
    private val settingsFile get() = root.resolve("books.properties")
    private val settings by lazy { read(settingsFile) }
    @Synchronized private fun update(change: Properties.()->Unit) {
        val copy=Properties().apply { putAll(settings); change() }
        if(copy == settings)return
        val tmp=root.resolve("books.tmp")
        tmp.outputStream().use { copy.store(it,null) }
        Files.move(tmp.toPath(),settingsFile.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        synchronized(settings){ settings.clear(); settings.putAll(copy) }
    }
    private fun keyFor(book:String)=settings.getProperty("voice.$book")?.takeIf { key ->
        (mac && macKey.matches(key)) || (windows && local.any { it.key==key }) || aiKey.matches(key) || humanKey.matches(key)
    } ?: savedVoice
    private fun label(key:String,book:String)=(menus[book]?:options).firstOrNull{it.key==key}?.label
        ?: local.firstOrNull{it.key==key}?.label ?: settings.getProperty("label.$book.$key") ?: defaults.firstOrNull{it.key==key}?.label ?: if(key.startsWith("Real"))"真人讲书" else key
    fun selected(t:NeteaseTrack?)=t?.nativeId?.substringAfter('-', "Huihui") ?: savedVoice
    fun speaker(t:NeteaseTrack?)=label(selected(t),t?.albumId.orEmpty())
    fun rememberVoice(id:String,tone:Tone)=update {
        require(digits.matches(id) && (local.any { it.key==tone.key } || (mac && macKey.matches(tone.key)) || aiKey.matches(tone.key) || humanKey.matches(tone.key)))
        setProperty("voice.$id",tone.key)
        setProperty("label.$id.${tone.key}",tone.label)
    }
    fun selectVoice(tone:Tone) {
        try {
            val track=MusicPlayer.current ?: return
            val id=track.albumId
            if(!owns(track) || !digits.matches(id))return
            if(MusicPlayer.state==MusicPlayer.State.LOADING){
                notice="加载完成后请再次选择音色"
                return
            }
            rememberVoice(id,tone)
            notice=""
            MusicPlayer.switchNarrator()
        } catch(e:java.io.IOException){notice="音色设置保存失败"}
    }

    fun voiced(t: NeteaseTrack): NeteaseTrack {
        if (!owns(t)) return t
        val key=keyFor(t.albumId)
        val speaker=label(key,t.albumId)
        val suffix = if (key == "Huihui") "" else "-$key"
        val artist = t.artists.firstOrNull().orEmpty().substringBeforeLast(" · ")
        return NeteaseTrack(t.id, t.name, listOf("$artist · $speaker"), 0L, t.coverUrl,
            source = MusicSource.FANQIE, nativeId = "fanqie:" + (-t.id) + suffix, albumId = t.albumId)
    }
    data class Item(val id: String, val name: String) {
        val line get() = "$id $name"
    }
    private val digits = Regex("[1-9][0-9]{14,18}")
    private fun item(line: String) = Item(line.substringBefore(' '), line.substringAfter(' '))
    fun cover(id: String) = art.getProperty(id, "").takeIf { it.matches(Regex("https://[a-zA-Z0-9.-]+[.](byteimg|fqnovelpic)[.]com/[^ ]+")) }.orEmpty()
    private fun JsonObject.str(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty().replace('\n',' ').replace('\r',' ')
    private val glyphs by lazy {
        Regex("""(\d{5}): "(.)"""").findAll(resource("fanqie_font.dart"))
            .associate { it.groupValues[1].toInt().toChar() to it.groupValues[2][0] }
    }
    private fun decoded(text:String)=buildString {
        for(c in text) append(if(c in '\uE000'..'\uF8FF') glyphs[c] ?: c else c)
    }
    private fun webState(path:String):JsonObject {
        val home="https://fanqienovel.com/"
        fun request()=SourceHttp.bytes(home+path,home,8*1024*1024)
        val bytes=try { request() } catch(e:javax.net.ssl.SSLHandshakeException){
            if(e.cause !is java.io.EOFException)throw e
            request()
        }
        val html=String(checkNotNull(bytes),Charsets.UTF_8)
        val state=html.substringAfter("window.__INITIAL_STATE__=","").substringBefore("</script>")
        return JsonParser().parse(com.google.gson.stream.JsonReader(state.reader())).asJsonObject
    }
    private fun bookInfo(row:JsonObject):Item {
        val id=row.str("bookId")
        require(digits.matches(id) && row.str("bookName").isNotBlank())
        val url=row.str("thumbUri").replaceFirst("http://","https://")
        if(url.isNotBlank())art.setProperty(id,url)
        return Item(id,decoded(row.str("bookName")+" · "+row.str("author")))
    }
    private val homeFeeds=mutableMapOf<String,Results>()
    private var homeUpdated=0L
    fun recommendations(channel:String):Results = synchronized(homeFeeds) {
        if(homeFeeds.isEmpty() || System.nanoTime()-homeUpdated>TimeUnit.MINUTES.toNanos(10)){
            val home=webState("").getAsJsonObject("home")
            val feeds=listOf("editorList","weekList","boyList","girlList").associateWith { key ->
                home.getAsJsonArray(key)?.let { booksFrom(it) } ?: Results(emptyList())
            }
            saveArt()
            homeFeeds.putAll(feeds)
            homeUpdated=System.nanoTime()
        }
        homeFeeds.getValue(channel)
    }
    fun categories(female:Boolean):Results {
        val groups=webState("rank").getAsJsonObject("rank").getAsJsonObject("rankCategoryTypeList")
        val rows=groups.getAsJsonArray(if(female)"female" else "male")
        return Results(rows.map { Item(it.asJsonObject.str("id"),it.asJsonObject.str("name")) }
            .filter { it.id.toIntOrNull()!=null && it.name.isNotBlank() }.distinctBy { it.id })
    }
    fun ranking(female:Boolean=false,newBooks:Boolean=false,category:Int=8):Results {
        require(category>=0)
        val path="rank/"+(if(female)"0" else "1")+(if(newBooks)"_1_" else "_2_")+category
        return booksFrom(webState(path).getAsJsonObject("rank").getAsJsonArray("book_list")).also { saveArt() }
    }
    private fun booksFrom(rows:com.google.gson.JsonArray):Results {
        val books=rows.mapNotNull {
            val row=it.asJsonObject
            if(digits.matches(row.str("bookId")) && row.str("bookName").isNotBlank())bookInfo(row) else null
        }.distinctBy { it.id }
        return Results(books)
    }
    fun details(id:String):String {
        require(digits.matches(id))
        val row=webState("page/$id").getAsJsonObject("page")
        require(row.str("bookId")==id)
        val book=bookInfo(row)
        saveArt()
        val state=when(row.str("creationStatus")) { "0"->"已完结"; "1"->"连载中"; else->"" }
        val stats=listOf(state,row.str("category"),row.str("wordNumber").let { if(it.isEmpty())"" else it+" 字" })
        return listOf(book.name,stats.filter { it.isNotBlank() }.joinToString(" · "),
            decoded(row.str("lastChapterTitle")).let { if(it.isBlank())"" else "最新章节 · "+it },
            decoded(row.str("abstract"))).filter { it.isNotBlank() }.joinToString("\n")
    }
    fun chapterText(id:String):String {
        require(digits.matches(id))
        val row=webState("reader/$id").getAsJsonObject("reader").getAsJsonObject("chapterData")
        require(row.str("itemId")==id)
        if(listOf("needPay","isChapterLock").any { row.str(it) in listOf("true","1") })return ""
        return decoded(row.str("content").replace(Regex("(?i)</p>|<br\\s*/?>"),"\n")
            .replace(Regex("<[^>]*>"),"").replace("&nbsp;"," ").replace("&quot;","\"")
            .replace("&lt;","<").replace("&gt;",">").replace("&amp;","&").trim())
    }
    @Synchronized private fun saveArt() {
        cache.mkdirs()
        cache.resolve("covers.properties").outputStream().use { art.store(it,null) }
    }
    data class Results(val items: List<Item>, val next: Int? = null)
    fun lookup(query: String, directory: Boolean, offset: Int = 0): Results {
        val home = "https://fanqienovel.com/"
        if (directory) {
            require(digits.matches(query))
            val data = SourceHttp.json(home+"api/reader/directory/detail?bookId=$query",home).getAsJsonObject("data")
            return Results(data.getAsJsonArray("chapterListWithVolume").flatMap { volume ->
                volume.asJsonArray.map { Item(it.asJsonObject.str("itemId"),it.asJsonObject.str("title")) }
            }.filter { digits.matches(it.id) && it.id.toLongOrNull()!=null })
        }
        val id = query.removePrefix(home+"page/").substringBefore('?').trimEnd('/')
        if (digits.matches(id)) return Results(listOf(Item(id,id)))
        val url = "https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/?aid=1967&offset=$offset&q="+SourceHttp.enc(query)
        val data = SourceHttp.json(url,home).getAsJsonObject("data")
        val results = data.getAsJsonArray("ret_data") ?: return Results(emptyList())
        val books = results.mapNotNull {
            val b=it.asJsonObject
            val key=b.str("book_id")
            if (!digits.matches(key) || b.str("title").isBlank()) return@mapNotNull null
            listOf(b.str("thumb_url"),b.str("audio_thumb_uri")).firstOrNull { u -> ".byteimg.com/" in u }
                ?.let { u -> art.setProperty(key,u.replaceFirst("http://","https://")) }
            Item(key,b.str("title")+" · "+b.str("author"))
        }
        saveArt()
        val next = data.str("offset").toIntOrNull() ?: (offset + results.size())
        val more = data.str("has_more") !in listOf("false","0") && results.size()>0 && next>offset
        return Results(books, next.takeIf { more })
    }

    fun owns(t: NeteaseTrack) = t.id < 0 && t.nativeId.substringBefore('-') == "fanqie:"+(-t.id)
    @Volatile var notice = ""
    private val synthesisLock = Any()
    @Volatile private var transfer: Pair<String,String>? = null
    fun progress(track:NeteaseTrack): String = transfer?.takeIf { it.first == track.key }?.second ?: "加载中…"

    private val audioName = Regex("""[1-9]\d{14,18}(-(?:Fanqie\d{1,6}|Mac[0-9a-f]{32}|Yaoyao|Kangkang))?\.(mp3|mp4|wav)""")
    @Volatile private var sizeLabel = "缓存"
    private val scan by lazy { java.util.concurrent.CompletableFuture.runAsync { refreshCache() } }
    val cacheLabel:String get() { scan; return sizeLabel }
    fun clearAudio() {
        java.util.concurrent.CompletableFuture.runAsync { refreshCache(true) }
    }
    private fun refreshCache(clear:Boolean=false) = synchronized(synthesisLock) {
        val files = cache.listFiles { f -> audioName.matches(f.name) && f.isFile && !Files.isSymbolicLink(f.toPath()) }
            ?: return@synchronized
        var size = files.sumOf { it.length() }
        val limit = if (clear) 0L else 1024L*1024*1024
        if (size > limit) {
            for (f in files.sortedBy { it.lastModified() }) {
                if (size <= limit) break
                val bytes = f.length()
                if (f.delete()) size -= bytes
            }
        }
        sizeLabel = "缓存 " + (size / 1048576) + "M"
        if (clear) notice = if (size == 0L) "音频缓存已清理" else "部分音频缓存无法清理"
    }
    private fun resource(name:String) = javaClass.getResourceAsStream("/fanqie/$name")!!
        .bufferedReader().use { it.readText().removePrefix("\uFEFF") }
    data class Audio(val bytes:ByteArray,val duration:Long)
    private fun cached(file:File,active:()->Boolean):Audio? {
        if(!active() || !file.isFile || file.length() !in 4096..67108864L)return null
        val bytes=file.readBytes()
        val duration=AudioAnalysis.duration(bytes,active)
        if(duration<=0 || !active())return null
        return Audio(bytes,duration)
    }
    private fun official(track:NeteaseTrack, book:String, id:String, v:String, active:()->Boolean): Audio? {
        require(digits.matches(book))
        val file=cache.resolve("$id-$v.mp4")
        cached(file,active)?.let { return it }
        cached(cache.resolve("$id-$v.mp3"),active)?.let { return it }
        if(!active())return null
        cache.mkdirs()
        notice="正在加载番茄音轨"
        ChapterAudio.fetch(book,id,v.removePrefix("Fanqie"),file.toPath(),{active()}) {
            transfer=track.key to it
        }
        if(!active())return null
        return checkNotNull(cached(file,active)).also { refreshCache() }
    }

    private fun synthesize(pb:ProcessBuilder,active:()->Boolean):Boolean {
        if(!active())return false
        val p=pb.start()
        try {
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90)
            while(!p.waitFor(200,TimeUnit.MILLISECONDS)){
                if(!active())return false
                check(System.nanoTime()<deadline)
            }
            check(p.exitValue()==0)
            return active()
        } finally { if(p.isAlive)p.destroyForcibly() }
    }

    private fun macSpeech(id:String,voice:String,target:File,active:()->Boolean):Boolean {
        val name=installed.first { it.key==voice }.label
        val text=chapterText(id)
        check(text.isNotBlank()) { "本章暂无可朗读的公开正文" }
        val input=Files.createTempFile(cache.toPath(),"speech-", ".txt").toFile()
        val output=File(input.path+".wav")
        try {
            input.writeText(text)
            val pb=ProcessBuilder("/usr/bin/say","-v",name,"-f",input.absolutePath,
                "-o",output.absolutePath,"--file-format=WAVE","--data-format=LEI16@22050")
                .redirectError(ProcessBuilder.Redirect.INHERIT)
            if(!synthesize(pb,active))return false
            check(cached(output,active)!=null)
            Files.move(output.toPath(),target.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
            return true
        } finally { input.delete(); output.delete() }
    }

    fun preload(t:NeteaseTrack, active:()->Boolean) {
        if (aiKey.matches(selected(t)) || humanKey.matches(selected(t))) audio(t,active,true)
    }

    fun audio(t: NeteaseTrack, active: () -> Boolean) = audio(t,active,false)
    private fun audio(t: NeteaseTrack, active: () -> Boolean, background:Boolean): Audio? = synchronized(synthesisLock) {
        val id=(-t.id).toString()
        require(digits.matches(id))
        var v=t.nativeId.substringAfter('-',"Huihui")
        require(local.any{it.key==v} || macKey.matches(v) || aiKey.matches(v) || humanKey.matches(v))
        if(!active())return null
        val remote=aiKey.matches(v) || humanKey.matches(v)
        if(remote){
            try {
                if(humanKey.matches(v)){
                    val real=v.drop(4)
                    val mapped=match(real,t.name) ?: error("真人版没有对应章节")
                    return official(t,real,mapped.id,"Fanqie0",active)
                }
                return official(t,t.albumId,id,v,active)
            } catch(e:java.util.concurrent.CancellationException){throw e}
            catch(e:Exception){
                if(background || !active())return null
                v="Huihui"
            } finally { transfer=null; notice="" }
        }
        fun base(key:String)=id+if(key=="Huihui")"" else "-$key"
        fun existing(key:String)=cached(cache.resolve(base(key)+".wav"),active)
            ?: cached(cache.resolve(base(key)+".mp3"),active)
        val requested=v
        var audio=existing(v)
        if(audio==null && active()){
            val supported=installed
            if(supported.none { it.key==v }){
                if(supported.isEmpty()){
                    if(!remote){
                        notice="未检测到本地语音，尝试在线朗读"
                        try { return official(t,t.albumId,id,"Fanqie74",active) }
                        finally { transfer=null;notice="" }
                    }
                    notice="在线音轨不可用，请切换音色或稍后重试"
                    error(notice)
                }
                v=supported.first().key
                audio=existing(v)
            }
        }
        if(!active())return null
        if(audio==null){
            cache.mkdirs()
            notice="正在生成朗读音频"
            transfer=t.key to notice
            try {
                if(mac){
                    if(!macSpeech(id,v,cache.resolve(base(v)+".wav"),active))return null
                }else{
                    val script = "\$Item='$id';\$Voice='$v';\$FontMap=@'\n" + resource("fanqie_font.dart") +
                        "\n'@\n" + resource("voice.ps1")
                    val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))
                    val pb=ProcessBuilder(checkNotNull(powershell).path,
                        "-NoProfile","-NonInteractive","-EncodedCommand",encoded)
                        .directory(root).inheritIO()
                    pb.environment().putAll(mapOf("TEMP" to root.path,"TMP" to root.path))
                    if(!synthesize(pb,active))return null
                }
                notice=""
            } catch(e:Exception){notice="朗读失败，请检查章节和本地语音";throw e}
            finally { transfer=null }
            audio=cached(cache.resolve(base(v)+".wav"),active)
            refreshCache()
        }
        if(!active())return null
        if(remote || requested!=v)notice="原音色不可用，已改用"+label(v,t.albumId)+"朗读"
        checkNotNull(audio) { "无法识别章节音频" }
    }

    fun history()=synchronized(shelf) { shelf.stringPropertyNames().sortedByDescending { shelf.getProperty(it) }.map(::item) }
    fun pinned(b:Item)=settings.containsKey("pin."+b.id)
    fun onShelf(b:Item)=!settings.containsKey("hidden."+b.id) &&
        (settings.containsKey("added."+b.id) || mark(b).isNotEmpty())
    fun books()=(history()+settings.stringPropertyNames().filter { it.startsWith("added.") }
        .sortedDescending().map { item(settings.getProperty(it)) })
        .distinctBy { it.id }.filterNot { settings.containsKey("hidden."+it.id) }.sortedByDescending(::pinned)
    fun setListed(b:Item,listed:Boolean)=update {
        if(listed){
            remove("hidden."+b.id)
            setProperty("added."+b.id,b.line)
        } else {
            remove("pin."+b.id)
            remove("added."+b.id)
            setProperty("hidden."+b.id,"1")
        }
    }
    fun togglePin(b:Item)=update {
        val key="pin."+b.id
        if(remove(key)==null)setProperty(key,"1")
    }
    fun badge(b:Item)=listOfNotNull(if(pinned(b))"置顶" else null,
        settings.getProperty("new."+b.id)?.let { "新增 ${it} 章" }).joinToString(" · ")
    fun recordDirectory(id:String,rows:List<Item>,opened:Boolean) {
        if(rows.isEmpty())return
        update {
            val key="last.$id"
            val last=getProperty(key)
            if(opened || last==null){
                setProperty(key,rows.last().id)
                remove("new.$id")
            } else {
                val index=rows.indexOfLast { it.id==last }
                if(index in 0 until rows.lastIndex)setProperty("new.$id",(rows.lastIndex-index).toString())
                else remove("new.$id")
            }
        }
    }
    fun checkUpdates():String {
        val list=books()
        var failed=0
        var changed=0
        for(b in list){
            try {
                val rows=lookup(b.id,true).items
                check(rows.isNotEmpty())
                recordDirectory(b.id,rows,false)
                if(settings.containsKey("new."+b.id))changed++
            } catch(e:Exception){failed++}
        }
        return "已检查 ${list.size} 本，$changed 本有更新" + if(failed>0)"，$failed 本检查失败" else ""
    }
    fun mark(book:Item):List<String> {
        val key=shelf.stringPropertyNames().firstOrNull{ it.startsWith(book.id+" ") } ?: return emptyList()
        return shelf.getProperty(key)?.split(" ",limit=5).orEmpty()
    }
    private var playing:Item?=null

    fun play(book:Item, chapters:List<Item>, resume:Boolean) {
        checkpoint()
        val saved=mark(book)
        val coverUrl = cover(book.id)
        val key=keyFor(book.id)
        val speaker=label(key,book.id)
        val suffix=if(key=="Huihui") "" else "-$key"
        val tracks=chapters.map {
            NeteaseTrack(-it.id.toLong(),it.name,listOf(book.name.substringBefore(" · ")+" · "+speaker),0L,
                coverUrl,source=MusicSource.FANQIE,nativeId="fanqie:"+it.id+suffix,albumId=book.id)
        }
        val tmp=root.resolve("queue.tmp")
        tmp.writeText("#book "+book.line+"\n"+chapters.joinToString("\n"){it.line})
        Files.move(tmp.toPath(),root.resolve("queue.txt").toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        playing=book

        notice=""
        val ms=saved.getOrNull(2)?.toLongOrNull()
        if (resume && ms!=null && saved.getOrNull(1)==chapters.first().id) {
            val old=saved.getOrNull(3)?.toLongOrNull()?:0L
            MusicPlayer.playTrackAt(tracks.first(),{
                if(old>0)ms*tracks.first().durationMs/old else ms
            },false)
            MusicPlayer.growQueue(MusicPlayer.queue,tracks)
        } else MusicPlayer.playQueue(tracks,0)
    }
    private fun queueItem(line:String):Item? {
        if(' ' !in line)return null
        return item(line).takeIf { digits.matches(it.id) && it.id.toLongOrNull()!=null && it.name.isNotBlank() }
    }
    fun readQueue():Pair<Item,List<Item>>? {
        val file=root.resolve("queue.txt")
        if(!file.isFile || file.length()>16*1024*1024)return null
        val lines=file.readLines()
        val rows=lines.mapNotNull(::queueItem).distinctBy { it.id }
        if(rows.isEmpty())return null
        val header=lines.firstOrNull()?.takeIf { it.startsWith("#book ") }?.drop(6)?.let(::queueItem)
        val meta=cache.resolve("queue-book.txt")
        val book=header ?: history().firstOrNull{ b-> val id=mark(b).getOrNull(1); rows.any{it.id==id} }
            ?: meta.takeIf { it.isFile && it.length()<=65536 }?.readLines()?.let {
                if(it.size==2 && queueItem(it.first())?.id==rows.first().id)queueItem(it.last()) else null
            } ?: return null
        val id=mark(book).getOrNull(1)
        return book to rows.drop(rows.indexOfFirst { it.id==id }.coerceAtLeast(0))
    }
    fun replay(){
        val queue=readQueue()
        if(queue==null){
            notice="暂无可续听的队列，请从书架选择章节"
            return
        }
        play(queue.first,queue.second,true)
    }
    val repeatChapter get() = settings.getProperty("repeatChapter") == "true"
    fun cycleMode():String {
        try { update { setProperty("repeatChapter",(!repeatChapter).toString()) } }
        catch(e:java.io.IOException){return "播放模式保存失败"}
        return if(repeatChapter)"单章循环" else "顺序播放"
    }
    private val sleep=BookTimer()
    private fun now()=System.nanoTime()/1000000
    val timerLabel get()=synchronized(MusicPlayer){ sleep.label(now()) }
    fun cycleTimer()=synchronized(MusicPlayer){
        val t=MusicPlayer.current
        if(t==null || !owns(t) || MusicPlayer.external || MusicPlayer.listening){
            notice="请先播放小说"
        }else{
            notice=""
            sleep.cycle(t.albumId,now())
        }
    }
    fun trackChanged(t:NeteaseTrack?) { sleep.retain(t?.takeIf(::owns)?.albumId.orEmpty()) }
    fun pauseAtEnd()=sleep.due(now(),true)
    fun tick()=synchronized(MusicPlayer){
        trackChanged(MusicPlayer.current?.takeUnless { MusicPlayer.external || MusicPlayer.listening })
        if(MusicPlayer.state!=MusicPlayer.State.LOADING && sleep.due(now(),false)){
            MusicPlayer.pauseForListening()
        }
    }
    fun hud(t:NeteaseTrack):String {
        val artist=t.artists.joinToString(" / ")
        if(!owns(t))return artist
        if(MusicPlayer.shownState==MusicPlayer.State.LOADING)return progress(t)
        val speed=SoundTuning.get(t.key).speed.toString().removeSuffix(".0")
        val timer=timerLabel
        return speed+"× · "+(if(timer.isEmpty())"" else "$timer · ")+artist
    }
    @Synchronized fun checkpoint(allowStart:Boolean=false){
        val t=MusicPlayer.current ?: return
        if(!owns(t) || MusicPlayer.state !in listOf(MusicPlayer.State.PLAYING,MusicPlayer.State.PAUSED))return
        val book=playing?.takeIf{ it.id == t.albumId } ?: history().firstOrNull{it.id==t.albumId} ?: return
        val ms=MusicPlayer.positionMs
        if((ms<=0 && !allowStart) || MusicPlayer.current !== t)return
        val pos=" ${-t.id} $ms ${t.durationMs} ${t.name}"
        if(shelf.getProperty(book.line,"").endsWith(pos))return
        val tmp=root.resolve("shelf-native.tmp")
        val copy=Properties().apply{putAll(shelf)}
        copy.stringPropertyNames().filter{it.startsWith(book.id+" ")}.forEach{copy.remove(it)}
        copy.setProperty(book.line,System.currentTimeMillis().toString()+pos)
        tmp.outputStream().use{copy.store(it,null)}
        Files.move(tmp.toPath(),shelfFile.toPath(),ATOMIC_MOVE,REPLACE_EXISTING)
        synchronized(shelf){ shelf.clear(); shelf.putAll(copy) }
    }
}
