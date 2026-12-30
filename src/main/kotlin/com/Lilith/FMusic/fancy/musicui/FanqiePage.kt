package com.Lilith.FMusic.fancy.musicui

import com.Lilith.FMusic.fancy.i18n.I18n
import com.Lilith.FMusic.fancy.fanqie.BookMessage
import com.Lilith.FMusic.fancy.fanqie.Fanqie
import com.Lilith.FMusic.fancy.fanqie.FanqieCache
import com.Lilith.FMusic.fancy.fanqie.FanqieCatalog
import com.Lilith.FMusic.fancy.fanqie.FanqieQueue
import com.Lilith.FMusic.fancy.fanqie.FanqieShelf
import com.Lilith.FMusic.fancy.fanqie.FanqieVoices
import com.Lilith.FMusic.fancy.fanqie.ReadAlong
import com.Lilith.FMusic.fancy.fanqie.FanqieCatalog.Item
import com.Lilith.FMusic.fancy.music.*
import com.Lilith.FMusic.fancy.platform.Keys
import com.Lilith.FMusic.fancy.ui.LayoutBounds
import com.Lilith.FMusic.fancy.ui.Theme
import java.util.concurrent.CompletableFuture

internal class FanqiePage(private val ui: Ui) {
    var area=LayoutBounds()
    var focused=false
        set(value) {
            if (field && !value) currentInput.cancel()
            field = value
        }
    private var clearUntil = 0L
    private fun searchInput() = TextField(ui, 60, transform = { it.filterNot(Char::isISOControl) })
    private val query = searchInput()
    private val jump = searchInput()
    private val shelfQuery = searchInput()
    private val currentInput get() = if (inShelf) shelfQuery else if (book == null) query else jump
    private var inputRect = LayoutBounds()

    fun onClickElsewhere(hit: Hit?) {
        if (hit?.first !== inputRect) focused = false
    }

    private var reversed=false
    private var filter=""
    private var pageSize=1
    private var order=emptyList<Int>()
    private fun rebuild(){
        val indices=if(reversed)chapters.indices.reversed() else chapters.indices
        order=indices.filter { filter.isEmpty() || chapters[it].name.contains(filter,ignoreCase=true) }
        offset=0
        locate=false
    }
    private fun locatePlaying(){
        jump.reset()
        filter=""
        rebuild()
        locate=true
        status=null
    }
    fun openCurrent(t:com.Lilith.FMusic.fancy.music.NeteaseTrack,text:Boolean){
        if(!Fanqie.owns(t))return
        closeText()
        focused=false
        if(text){reading=true;return}
        if(book?.id!=t.albumId || version!=FanqieVoices.edition(t) || chapters.isEmpty())openBook(FanqieQueue.bookFor(t),FanqieVoices.edition(t))
        else locatePlaying()
    }
    private var version=""
    private var editionChoice:FanqieVoices.Tone?=null
    private var fromTrack:com.Lilith.FMusic.fancy.music.NeteaseTrack?=null
    fun switchEdition(t:com.Lilith.FMusic.fancy.music.NeteaseTrack,tone:FanqieVoices.Tone){
        val id=if(tone.key.startsWith("Real"))tone.key.drop(4) else t.albumId
        if(id==FanqieVoices.edition(t) && id!=t.albumId){openCurrent(t,false);return}
        openBook(FanqieQueue.bookFor(t),id)
        editionChoice=tone
        fromTrack=t
    }
    private var book:Item?=null
    enum class Tab(private val source:String,val icon:String){
        HOME("Featured","⌂"), CATALOG("Browse","☰"), RANK("Charts","▤"),
        SHELF("My shelf","♥"), HISTORY("History","♪");

        val title get() = I18n.text(source)
    }
    var tab=Tab.HOME
        private set
    private var feed:List<Item>?=null
    private var female=false
    private var newBooks=false
    private val defaultCategory = Item("8", "Sci-fi")
    private var category=defaultCategory
    private var sections=emptyList<Pair<String,List<Item>>>()
    private val batches=mutableMapOf<String,Int>()
    private val cards=mutableListOf<Pair<LayoutBounds,Item>>()
    private var cleanup:String?=null
    private var rankState=0
    private var length=0
    private var newest=false
    private var shelfState=0
    private var shelfSort=0
    private val states = FanqieCatalog.BookFilter.values()
    private val sorting=listOf("Recent","Updated","Date added")
    private val lengths=listOf("All lengths","Under 1M","1M–3M","3M+")
    private val inShelf get()=browsing && tab==Tab.SHELF
    private var resumeOnLoad=false
    private val browsing get()=book==null && results==null
    private val online get()=tab==Tab.HOME || tab==Tab.CATALOG || tab==Tab.RANK
    private var reading=false
    private var detail=false
    private var textTask:CompletableFuture<() -> String>?=null
    private var textId=""
    private var textOffset=0
    private var textLimit=0
    private var follow=true
    private var lines=emptyList<String>()
    private var lineStarts=emptyList<Int>()
    private val readAlong = ReadAlong()
    private var lineWidth=0f
    private var lineLanguage = -1
    private var results:List<Item>?=null
    private var chapters=emptyList<Item>()
    private var pending:CompletableFuture<FanqieCatalog.Results>?=null
    private var next:Int?=null
    private var searched=""
    private var previousOffset=0
    private var append=false
    private var advance=0
    fun open(target:Tab){
        show(null)
        tab=target
        next=null
        feed=null
        if(online)loadFeed()
    }
    fun search(){
        query.reset()
        show(null,true)
        next=null
        focused=true
    }
    private fun loadFeed(){
        val group=female
        val fresh=newBooks
        val id=category.id.toInt()
        val target=tab
        offset=0
        feed=emptyList()
        status=BookMessage("Loading…")
        pending?.cancel(false)
        pending=CompletableFuture.supplyAsync {
            when(target){
                Tab.HOME -> FanqieCatalog.Results(emptyList(),sections=FanqieCatalog.homeSections())
                Tab.CATALOG -> FanqieCatalog.categories(group)
                Tab.RANK -> FanqieCatalog.ranking(group,fresh,id)
                else -> error("Cannot load a local list as a feed")
            }
        }
    }
    private fun more(step:Int){
        val cursor=next ?: return
        if(pending!=null || book!=null || results==null)return
        append=true
        advance=step
        pending=CompletableFuture.supplyAsync{ FanqieCatalog.lookup(searched,false,cursor) }
    }
    private var checking:CompletableFuture<BookMessage>?=null
    private var status: BookMessage? = null
    private var offset=0
    private var limit=0
    private var rankPageSize=1
    private var columns=1
    private var locate=false
    private val ink get()=ui.colors.text
    private val muted get()=ui.colors.secondary
    private val accent=com.Lilith.FMusic.fancy.utils.Color.fromHex("#FF6448")

    private fun guard(action:()->Unit){
        try { action() } catch(e:Exception){status=BookMessage("Action failed. Check the local audiobook folder.");e.printStackTrace()}
    }
    private fun show(target:Item?, search:Boolean=false)=openBook(target,target?.let { FanqieVoices.editionFor(it.id) }.orEmpty(),search)
    private fun openBook(target:Item?,edition:String,search:Boolean=false){
        version=edition
        cleanup=null
        editionChoice=null
        fromTrack=null
        closeText()
        resumeOnLoad=false
        if(browsing && pending!=null)feed=null
        focused=false
        pending?.cancel(false)
        pending=null
        if(target!=null && book==null)previousOffset=offset
        append=false
        book=target
        offset=0
        jump.reset()
        filter=""
        reversed=false
        order=emptyList()
        locate=false
        Fanqie.notice=null
        status=null
        chapters=emptyList()
        if(target==null && !search){results=null;return}
        val key=if(target==null)query.text.trim() else edition
        if(target==null){results=emptyList();searched=key;next=null}
        if(key.isEmpty())return
        status=BookMessage("Loading…")
        pending=CompletableFuture.supplyAsync{ if(target==null)FanqieCatalog.lookup(key,false) else FanqieCatalog.directory(key) }
    }
    private fun submit(){
        focused=false
        if(inShelf){offset=0;return}
        if(book==null){if(query.text.isNotBlank())guard { FanqieCatalog.rememberQuery(query.text.trim()) };show(null,true)}
        else {
            val term=jump.text.trim()
            val page=term.removeSuffix("页").removePrefix("p").removePrefix("P").toIntOrNull()
            val number=term.toIntOrNull()
            status=null
            when {
                number!=null -> {
                    if(number !in 1..chapters.size){status=BookMessage("Enter a chapter number from 1 to %s.", chapters.size);return}
                    filter=""
                    rebuild()
                    offset=order.indexOf(number-1)
                }
                page!=null && (term.endsWith("页") || term.startsWith("p",true)) -> {
                    val pages=(order.size+pageSize-1)/pageSize
                    if(page in 1..pages)offset=(page-1)*pageSize else status=BookMessage("Enter a page number from 1 to %s.", pages)
                }
                else -> {
                    filter=term
                    rebuild()
                    if(order.isEmpty())status=BookMessage("No matching chapters. Clear the search to see all chapters.")
                }
            }
        }
    }
    private fun replay() = guard {
        val queue=FanqieQueue.readQueue()
        if(queue!=null && queue.legacy && FanqieVoices.editionFor(queue.first.id)!=queue.first.id){
            show(queue.first)
            resumeOnLoad=true
        }else FanqieQueue.replay(queue)
    }
    fun key(c:Char,key:Int):Boolean {
        if(reading || detail){
            if(key==Keys.ESCAPE){closeText();return true}
            return false
        }
        if(!focused){
            if(key==Keys.ESCAPE && (book!=null || results!=null)){back();return true}
            return false
        }
        when (key) {
            Keys.ESCAPE -> focused = false
            Keys.RETURN, Keys.NUMPADENTER -> submit()
            else -> {
                val before = shelfQuery.text
                currentInput.key(c, key)
                if (before != shelfQuery.text) offset = 0
            }
        }
        return true
    }
    private fun back(){
        val previous=if(book!=null)results else null
        val directory=book!=null
        show(null)
        results=previous
        if(directory)offset=previousOffset
        if(previous==null)next=null
    }
    fun scroll(step:Int){
        if(reading || detail){
            follow=false
            textOffset=(textOffset+step).coerceIn(0,textLimit)
            return
        }
        if(browsing && tab==Tab.HOME){offset=(offset+step.compareTo(0)).coerceIn(0,limit);return}
        if(browsing && tab==Tab.RANK){
            offset=(offset+step.compareTo(0)*rankPageSize).coerceIn(0,limit)
            return
        }
        val old=offset
        offset=(offset+step*columns).coerceIn(0,limit)
        if(step>0 && offset==limit)more(if(old==limit)step*columns else 0)
    }

    private fun label(s:String,x:Float,y:Float,w:Float,size:Float=12f,color:com.Lilith.FMusic.fancy.utils.Color=ink){
        val font=if(size>=14)Theme.FONT_SEMIBOLD else Theme.FONT_MEDIUM
        ui.text(ui.trim(s,w.coerceAtLeast(1f),size,font),x,y,size,color,font)
    }
    private fun button(x:Float,y:Float,w:Float,title:String,action:()->Unit){
        ui.pill(LayoutBounds(x,y,w,24f),ui.colors.hover,ui.trim(title, w - 6f, 12f, Theme.FONT_SEMIBOLD)){focused=false;guard(action)}
    }
    private fun art(b:Item,x:Float,y:Float,size:Float){
        val url=FanqieCatalog.cover(b.id)
        val tex=if(url.isEmpty())null else CoverCache.rounded("fanqie:"+b.id+url.hashCode(),url,.08f)
        ui.drawCover(LayoutBounds(x,y,size,size),tex,7f)
        if (tex == null) {
            val placeholder = I18n.text("Book")
            val width = ui.width(placeholder, 14f, Theme.FONT_SEMIBOLD)
            label(placeholder, x + maxOf(0f, (size - width) / 2), y + size / 2 - 7, size, 14f, muted)
        }
    }
    private fun play(i:Int,resume:Boolean){
        val b=book?:return
        if(i !in chapters.indices)return
        focused=false
        guard{
            editionChoice?.let { FanqieVoices.rememberVoice(b.id,it) }
            FanqieQueue.play(b, chapters.drop(i), resume, version, source = fromTrack)
            editionChoice=null
            fromTrack=null
            status=null
        }
    }
    private fun closeText(){
        readAlong.close()
        reading=false
        detail=false
        textTask?.cancel(false)
        textTask=null
        textId=""
    }
    private fun drawText(bounds:LayoutBounds){
        val t=MusicPlayer.shownTrack?.takeIf(Fanqie::owns)
        val id=if(detail)book?.id.orEmpty() else t?.let { (-it.id).toString() }.orEmpty()
        val x=bounds.x+10
        val y=bounds.y+9
        val w=bounds.width-20
        val rows=((bounds.bottom-ui.bottomInset-y-80)/23).toInt().coerceAtLeast(1)
        if(id!=textId){
            readAlong.close()
            textTask?.cancel(false)
            textId=id
            textOffset=0
            follow=true
            lineWidth=0f
            val info=detail
            textTask=if(id.isEmpty())null else CompletableFuture.supplyAsync {
                if (info) FanqieCatalog.details(id) else {
                    val chapter = t?.let(FanqieCatalog::originalFor)?.let(FanqieCatalog::chapterText).orEmpty()
                    return@supplyAsync { chapter }
                }
            }
        }
        button(x,y,50f,I18n.text("Back")){closeText()}
        label(if(detail)I18n.text("Book details") else t?.name.orEmpty(),x+60,y+3,w-150,15f)
        if(reading)button(x+w-84,y,84f,if(follow)I18n.text("Auto-sync") else I18n.text("Sync now")){follow=true}
        val task=textTask
        val text=if(task?.isDone==true)runCatching { task.join().invoke() }.getOrNull() else null
        if(text.isNullOrBlank()){
            label(when{
                task==null -> I18n.text("Play an audiobook first.")
                !task.isDone -> I18n.text("Loading…")
                detail -> I18n.text("Book details are unavailable.")
                else -> I18n.text("No public text for this chapter. You can keep listening.")
            },x,y+44,w,13f,muted)
            return
        }
        if(lineWidth!=w || lineLanguage != I18n.language){
            lineLanguage = I18n.language
            lineWidth=w
            val wrapped=mutableListOf<String>()
            val starts=mutableListOf<Int>()
            var paragraphStart=0
            for(p in text.lineSequence()){
                var start=0
                while(start<p.length){
                    var end=start
                    var used=0f
                    while(end<p.length){
                        val next=p.offsetByCodePoints(end,1)
                        val width=ui.width(p.substring(end,next),14f,Theme.FONT_MEDIUM)
                        if(end>start && used+width>w-28)break
                        used+=width
                        end=next
                    }
                    wrapped+=p.substring(start,end)
                    starts+=paragraphStart+start
                    start=end
                }
                paragraphStart+=p.length+1
            }
            lines=wrapped
            lineStarts=starts
        }
        val active=if(reading && t!=null && lines.isNotEmpty()){
            readAlong.lineAt(t, text, lineStarts, MusicPlayer.shownPositionMs)
        }else -1
        textLimit=(lines.size-rows).coerceAtLeast(0)
        if(follow && active>=0)textOffset=active-rows/2
        textOffset=textOffset.coerceIn(0,textLimit)
        for(i in textOffset until minOf(lines.size,textOffset+rows)){
            val top=y+37+(i-textOffset)*23
            if(i==active)ui.card(LayoutBounds(x,top,w,22f),ui.colors.hover,6f)
            ui.text(lines[i],x+12,top+4,14f,if(i==active)accent else ink,Theme.FONT_MEDIUM)
        }
        val bottom=bounds.bottom-ui.bottomInset-32
        label(if(reading)readAlong.hint else I18n.text("Synopsis"),x,bottom+6,w-124,11f,muted)
        button(x+w-114,bottom,54f,I18n.text("Prev")){scroll(-rows)}
        button(x+w-54,bottom,54f,I18n.text("Next ›")){scroll(rows)}
    }
    private fun registerCard(box:LayoutBounds,b:Item){
        cards+=box to b
        if(ui.hover(box))ui.tip(box,ui.trim(FanqieCatalog.summary(b.id).ifBlank { b.name },minOf(420f,area.width-20),12f))
    }
    fun menuAt(x:Int,y:Int,menu:ContextMenu):Boolean {
        val b=cards.firstOrNull { it.first.contains(x,y) }?.second ?: return false
        val listed=FanqieShelf.onShelf(b)
        menu.show(listOf(
            ContextMenu.Item(I18n.text("Continue"),FanqieShelf.mark(b).isNotEmpty()){show(b);resumeOnLoad=true},
            ContextMenu.Item(I18n.text("Book details")){show(b);detail=true},
            ContextMenu.Item(if(listed)I18n.text("Remove") else I18n.text("Add to shelf")){guard { FanqieShelf.setListed(b,!listed) }},
            ContextMenu.Item(if(FanqieShelf.pinned(b))I18n.text("Unpin") else I18n.text("Pin"),listed){guard { FanqieShelf.togglePin(b) }},
            ContextMenu.Item(I18n.text("Clear audio for this book")){
                show(b)
                cleanup=b.id
                Fanqie.notice=BookMessage("Confirm below to clear this book’s audio and keep your progress.")
            }
        ),x,y)
        return true
    }
    private fun drawHome(x:Float,top:Float,w:Float,bottom:Float){
        val cols=(w/136).toInt().coerceIn(2,6)
        val cell=(w+10)/cols
        val height=bottom-top
        val visible=(height/185).toInt().coerceIn(1,3)
        val step=minOf(211f,height/visible)
        limit=(sections.size-visible).coerceAtLeast(0)
        offset=offset.coerceIn(0,limit)
        for(row in 0 until minOf(visible,sections.size)){
            val (title,books)=sections[offset+row]
            val y=top+row*step
            label(I18n.text(title),x,y+3,w-100,16f)
            val first=batches[title]?:0
            if(books.size>cols)button(x+w-74,y,74f,I18n.text("Next set")){
                batches[title]=(first+cols)%books.size
            }
            for(i in 0 until minOf(cols,books.size)){
                val b=books[(first+i)%books.size]
                val box=LayoutBounds(x+i*cell,y+32,cell-10,step-42)
                ui.card(box,if(ui.hover(box))ui.colors.hover else ui.colors.card,10f)
                val size=minOf(box.width-16,box.height-58)
                if(size>8)art(b,box.x+(box.width-size)/2,box.y+7,size)
                label(b.name.substringBefore(" · "),box.x+9,box.bottom-44,box.width-18,13f)
                label(b.name.substringAfter(" · ",I18n.text("Fanqie")),box.x+9,box.bottom-22,box.width-18,11f,muted)
                ui.hits+=box to {show(b)}
                registerCard(box,b)
            }
        }
        if(MusicPlayer.shownTrack?.let(Fanqie::owns)==true)button(x,bottom,90f,I18n.text("Read along")){reading=true}
        if (w >= 360f) button(x + 96, bottom, 90f, I18n.text("Resume queue"), ::replay)
        if(limit>0){
            button(x+w-166,bottom,80f,I18n.text("Prev row")){scroll(-1)}
            button(x+w-80,bottom,80f,I18n.text("Next row")){scroll(1)}
        }
    }
    fun draw(bounds:LayoutBounds){
        cards.clear()
        area=bounds
        if(reading || detail){drawText(bounds);return}
        if(browsing && online && feed==null && pending==null)loadFeed()
        checking?.takeIf { it.isDone }?.let {
            checking=null
            if(browsing && tab==Tab.SHELF)status=runCatching { it.join() }.getOrDefault(BookMessage("Update check failed."))
        }
        pending?.takeIf{it.isDone}?.let {
            pending=null
            try{
                val page=it.join()
                if(browsing){
                    feed=page.items
                    if(tab==Tab.HOME)sections=page.sections
                    status=when {
                        tab==Tab.HOME && sections.isNotEmpty() -> null
                        page.items.isEmpty() -> BookMessage("No books here. Try another section.")
                        tab==Tab.RANK && (page.total?:0)>page.items.size ->
                            BookMessage("Loaded %s of %s books. Select this chart again to retry.", page.items.size, page.total ?: 0)
                        else -> null
                    }
                }else if(book==null){
                    val prior=if(append)results.orEmpty() else emptyList()
                    val merged=(prior+page.items).distinctBy{v->v.id}
                    next=page.next
                    if(append && merged.size>prior.size && offset==limit)offset+=advance
                    results=merged
                }else {
                    chapters=page.items
                    rebuild()
                    locate=true
                    status=null
                    val targetBook=book!!
                    val source=fromTrack
                    if(source==null)guard { FanqieShelf.recordDirectory(targetBook.id,chapters,true) }
                    else if(chapters.isNotEmpty()){
                        val resumeId=FanqieShelf.versionMark(targetBook,version).getOrNull(1)
                        val savedIndex=chapters.indexOfFirst { it.id==resumeId }
                        val exact=if(savedIndex>=0)savedIndex else FanqieCatalog.matchedIndex(chapters,source.name)
                        if(exact>=0 && MusicPlayer.current===source){
                            play(exact,savedIndex>=0)
                        }else{
                            if (MusicPlayer.current !== source) fromTrack = null
                            val candidate=if(exact>=0)exact else FanqieCatalog.suggestion(chapters,source.name)
                            locate=false
                            offset=candidate.coerceAtLeast(0)
                            status=if(candidate>=0)BookMessage("Similar title found. Select it to switch. Playback continues until then.") else BookMessage("Episodes differ. Choose a starting episode or start from the beginning.")
                        }
                    }
                    if(resumeOnLoad){
                        resumeOnLoad=false
                        val savedId=FanqieShelf.versionMark(targetBook,version).getOrNull(1)
                        val i=chapters.indexOfFirst { it.id==savedId }
                        val old=FanqieShelf.mark(targetBook).getOrNull(4).orEmpty()
                        val mapped=if(i<0)FanqieCatalog.matchedIndex(chapters,old) else i
                        if(mapped>=0)play(mapped,i>=0) else {
                            locate=false
                            offset=FanqieCatalog.suggestion(chapters,old).coerceAtLeast(0)
                            status=BookMessage("This edition has different episodes. Choose where to start.")
                        }
                    }
                }
                if(!browsing && (book==null || page.items.isEmpty()))status=if(page.items.isEmpty() && !append)BookMessage("No results. Try another keyword.") else null
            }catch(e:Exception){status=BookMessage("Could not load. Check your connection and retry.");e.printStackTrace()}
        }
        val b=book
        val catalog=browsing && tab==Tab.CATALOG
        val ranked=browsing && tab==Tab.RANK
        val items=when {
            b!=null -> chapters
            results!=null -> results.orEmpty()
            tab==Tab.SHELF -> FanqieShelf.shelfBooks(shelfQuery.text,shelfSort,states[shelfState])
            ranked -> FanqieCatalog.filterBooks(feed.orEmpty(),states[rankState],length).let { rows->if(newest)rows.sortedByDescending { FanqieCatalog.updated(it.id) } else rows }
            tab==Tab.HISTORY -> FanqieShelf.history()
            else -> feed.orEmpty()
        }
        val x=bounds.x+10f
        val y=bounds.y+9f
        val w=bounds.width-20f
        val bottom=bounds.bottom-ui.bottomInset-32f
        val real=b!=null && version!=b.id
        val heading=if(real)I18n.text("Episodes") else if(b!=null)I18n.text("Chapters") else if(browsing)tab.title else I18n.text("Results")
        if(b!=null || results!=null)button(x,y,50f,I18n.text("Back")){back()}
        label(heading,x+if(b!=null || results!=null)60f else 0f,y+2,100f,18f)
        val sw=(w-228).coerceIn(82f,230f)
        inputRect = LayoutBounds(x + w - sw - 58f, y, sw, 24f)
        ui.card(inputRect, if (focused) ui.colors.hover else ui.colors.card, 8f)
        ui.hits += inputRect to {
            focused = true
            currentInput.press()
        }
        val hint = when {
            focused -> ""
            inShelf -> I18n.text("Filter shelf")
            b == null -> I18n.text("Book title or ID")
            else -> I18n.text("Title, number or P + page")
        }
        currentInput.draw(inputRect.expand(-8f, 0f), hint, focused, if (focused) ink else muted, muted)
        button(x+w-52,y,52f,if(inShelf)I18n.text("Clear") else if(b==null)I18n.text("Search") else I18n.text("Find")){
            if (inShelf) {
                shelfQuery.reset()
                offset = 0
            } else submit()
        }
        val mark=b?.let{FanqieShelf.versionMark(it,version)}.orEmpty()
        val saved=if(b==null)-1 else chapters.indexOfFirst{it.id==mark.getOrNull(1)}
        var top=y+40
        if(b!=null){
            art(b,x,top,60f)
            label(b.name.substringBefore(" · "),x+72,top+5,w-200,17f)
            val narrator=editionChoice?.label ?: FanqieVoices.label("Real"+version,b.id)
            label(if(real)I18n.format("%s episodes · %s",items.size,narrator) else b.name.substringAfter(" · ",I18n.text("Fanqie"))+"   ·   "+I18n.format("%s chapters",items.size),x+72,top+34,w-200,12f,muted)
            if(saved>=0)button(x+w-123,top+17,123f,I18n.format("Resume %s",fmtTime(mark[2].toLong()))){play(saved,true)}
            top+=72
            val listed=FanqieShelf.onShelf(b)
            button(x,top,82f,if(listed)I18n.text("Remove") else I18n.text("Add to shelf")){
                FanqieShelf.setListed(b,!listed)
                Fanqie.notice=null
                status=if(listed)BookMessage("Removed from shelf. Your progress is saved.") else BookMessage("Added to shelf")
            }
            if(listed)button(x+88,top,76f,if(FanqieShelf.pinned(b))I18n.text("Unpin") else I18n.text("Pin")){
                FanqieShelf.togglePin(b)
            }
            button(x+170,top,64f,I18n.text("Details")){detail=true}
            if(MusicPlayer.shownTrack?.albumId==b.id)button(x+240,top,64f,I18n.text("Read")){reading=true}
            if(w<540)top+=30
            val start=if(w<540)x else x+w-225
            button(start,top,80f,I18n.text("Current")){locatePlaying()}
            button(start+86,top,62f,if(reversed)I18n.text("Desc") else I18n.text("Asc")){reversed=!reversed;rebuild()}
            if(filter.isNotEmpty())button(start+154,top,70f,I18n.text("Reset filter")){jump.reset();filter="";status=null;rebuild()}
            top+=32
        }else if(browsing){
            fun chip(pos:Float,width:Float,title:String,chosen:Boolean,action:()->Unit){
                val box=LayoutBounds(x+pos,top,width,25f)
                ui.pill(box,if(chosen)accent else ui.colors.hover,title){
                    focused=false
                    if(!chosen || items.isEmpty() || (ranked && status != null))action()
                }
            }
            if(tab==Tab.HOME){
                val recent=FanqieShelf.history().firstOrNull()
                if(recent!=null && bottom-top>220){
                    val progress=FanqieShelf.mark(recent)
                    ui.card(LayoutBounds(x,top,w,82f),ui.colors.card,12f)
                    art(recent,x+10,top+10,62f)
                    label(I18n.text("Recent"),x+84,top+9,w-185,11f,accent)
                    label(recent.name.substringBefore(" · "),x+84,top+27,w-185,16f)
                    label(progress.getOrNull(4).orEmpty()+"  ·  "+fmtTime(progress.getOrNull(2)?.toLongOrNull()?:0L),x+84,top+54,w-185,11f,muted)
                    ui.hits+=LayoutBounds(x,top,w-98,82f) to {show(recent)}
                    button(x+w-94,top+28,82f,I18n.text("Continue")){show(recent);resumeOnLoad=true}
                    top+=94
                }
                val message=(Fanqie.notice ?: status)?.text.orEmpty()
                if(message.isNotBlank()){label(message,x,top,w-110,12f,muted);top+=24}
                drawHome(x,top,w,bottom)
                return
            }else if(catalog || ranked){
                fun group(value:Boolean){
                    female=value
                    category=defaultCategory
                    if(ranked)open(Tab.CATALOG) else loadFeed()
                }
                chip(0f,52f,I18n.text("Men"),!female){group(false)}
                chip(58f,52f,I18n.text("Women"),female){group(true)}
                if(ranked){
                    chip(118f,64f,I18n.text("Popular"),!newBooks){newBooks=false;loadFeed()}
                    chip(188f,64f,I18n.text("New"),newBooks){newBooks=true;loadFeed()}
                    button(x+260,top,82f,ui.trim(if (category === defaultCategory) I18n.text(category.name) else category.name,68f,12f)){open(Tab.CATALOG)}
                    top+=31
                    button(x,top,80f,states[rankState].label){rankState=(rankState+1)%3;offset=0}
                    button(x+86,top,100f,I18n.text(lengths[length])){length=(length+1)%4;offset=0}
                    button(x+192,top,88f,if(newest)I18n.text("Updated") else I18n.text("Rank order")){newest=!newest;offset=0}
                    if(w>410)label(I18n.format("Filtered · %s books",items.size),x+292,top+6,w-300,11f,muted)
                }else if(w>380)label(I18n.text("Choose a category to see popular and new books."),x+124,top+6,w-128,11f,muted)
            }else if(tab==Tab.HISTORY){
                label(I18n.text("Most recently played first"),x,top+6,w-100,11f,muted)
            }
            if(!online && MusicPlayer.shownTrack?.let(Fanqie::owns)==true)button(x+w-90,top,90f,I18n.text("Read along")){reading=true}
            if(inShelf){
                button(x+92,top,90f,I18n.text(sorting[shelfSort])){shelfSort=(shelfSort+1)%sorting.size;offset=0}
                button(x+188,top,88f,states[shelfState].label){shelfState=(shelfState+1)%states.size;offset=0}
            }
            if(inShelf)button(x,top,86f,if(checking!=null)I18n.text("Checking…") else I18n.text("Check now")){
                if(checking==null){
                    Fanqie.notice=null
                    status=null
                    checking=CompletableFuture.supplyAsync { FanqieShelf.checkUpdates() }
                }
            }
            top+=32
        }
        if(results!=null && b==null && searched.isEmpty()){
            val recent=FanqieCatalog.recentQueries()
            label(I18n.text("Recent searches"),x,top,w-80,14f)
            if(recent.isNotEmpty())button(x+w-70,top,70f,I18n.text("Clear")){FanqieCatalog.rememberQuery("")}
            recent.forEachIndexed { i,q->
                val col=if(w>540)3 else 2
                val cw=w/col
                button(x+i%col*cw,top+34+i/col*31,cw-8,ui.trim(q,cw-25,12f)){query.reset(q);submit()}
            }
            return
        }
        val message=(Fanqie.notice ?: status)?.text.orEmpty()
        if(b==null && results!=null && next==null && items.isNotEmpty() && w>480)
            label(I18n.format("%s books",items.size),x+144,y+5,70f,11f,muted)
        if(message.isNotEmpty() || items.isEmpty()){
            label(message.ifEmpty{if(inShelf || ranked)I18n.text("No matches. Try changing the filters.") else if(tab==Tab.HISTORY)I18n.text("Your listening history will appear here.") else I18n.text("Search for a book and open its chapters to add it to your shelf.")},x,top,w,12f,muted)
            top+=22
        }
        columns=when{
            catalog -> (w/130).toInt().coerceIn(2,6)
            b==null -> (w/245).toInt().coerceIn(1,3)
            else -> 1
        }
        val step=when{catalog->48f; b==null->98f; else->33f}
        val count=((bottom-top-5)/step).toInt().coerceAtLeast(0)*columns
        val total=if(b==null)items.size else order.size
        pageSize=count.coerceAtLeast(1)
        if(ranked){
            rankPageSize=count.coerceAtLeast(1)
            limit=items.lastIndex.coerceAtLeast(0)/rankPageSize*rankPageSize
            offset=offset/rankPageSize*rankPageSize
        }else if(b!=null){
            limit=((total-1).coerceAtLeast(0)/pageSize)*pageSize
        }else limit=(items.size-count).coerceAtLeast(0)
        if(locate && b!=null){
            val track=MusicPlayer.current
            val playing=if(track?.albumId==b.id)chapters.indexOfFirst { it.id==(-track.id).toString() } else -1
            offset=order.indexOf(if(playing>=0)playing else saved).coerceAtLeast(0)/pageSize*pageSize
            locate=false
        }
        offset=offset.coerceIn(0,limit)
        val cell=(w+10)/columns
        val current=MusicPlayer.current
        for(j in 0 until minOf(count,total-offset)){
            val i=if(b==null)offset+j else order[offset+j]
            val v=items[i]
            val left=x+j%columns*cell
            val rowY=top+j/columns*step
            val box=LayoutBounds(left,rowY,cell-10,step-5)
            ui.card(box,if(ui.hover(box))ui.colors.hover else ui.colors.card,8f)
            if(catalog){
                label(v.name,left+12,rowY+13,cell-32,13f)
                ui.hits+=box to {category=v;open(Tab.RANK)}
                continue
            }
            ui.hits+=box to { if(b==null)show(v) else play(i,false) }
            if(b==null)registerCard(box,v)
            if(b==null){
                art(v,left+9,rowY+9,72f)
                val tx=left+92
                val tw=cell-112
                val rank=if(ranked)"${feed.orEmpty().indexOf(v)+1}. " else ""
                label(rank+v.name.substringBefore(" · "),tx,rowY+12,tw,15f)
                val badge=FanqieShelf.badge(v)
                label(badge.ifEmpty { v.name.substringAfter(" · ",I18n.text("Fanqie")) },tx,rowY+35,tw,11f,if(badge.isEmpty())muted else accent)
                val m=FanqieShelf.mark(v)
                val ms=m.getOrNull(2)?.toLongOrNull()?:0L
                val length=m.getOrNull(3)?.toLongOrNull()?:0L
                label(if(m.isEmpty())FanqieCatalog.info(v.id).ifEmpty { I18n.text("View chapters") } else fmtTime(ms)+"  "+m.getOrElse(4){I18n.text("Continue")},tx,rowY+58,tw,11f,accent)
                if(length>0){
                    ui.card(LayoutBounds(tx,rowY+78,tw,3f),ui.colors.track,1f)
                    ui.card(LayoutBounds(tx,rowY+78,tw*(ms.toFloat()/length).coerceIn(.01f,1f),3f),accent,1f)
                }
            }else{
                val now=current!=null && Fanqie.owns(current) && -current.id==v.id.toLong()
                val badge=when{
                    now && MusicPlayer.state==MusicPlayer.State.PLAYING -> I18n.text("Now playing")
                    now && MusicPlayer.state==MusicPlayer.State.PAUSED -> I18n.text("Paused")
                    now && MusicPlayer.state==MusicPlayer.State.LOADING -> I18n.text("Loading")
                    MusicPlayer.preparedChapter(v.id) -> I18n.text("Preloaded")
                    i==saved -> I18n.text("Last played")
                    FanqieCache.hasCache(v.id) -> I18n.text("Cached")
                    else -> ""
                }
                label((i+1).toString(),left+10,rowY+8,42f,11f,muted)
                label(v.name,left+54,rowY+7,w-136,12f,if(now)accent else ink)
                label(badge,left+w-66,rowY+8,64f,11f,if(now)accent else muted)
            }
        }
        if(b!=null && cleanup==b.id){
            button(x,bottom,98f,I18n.text("Clear book")){
                cleanup=null
                Fanqie.notice=BookMessage("Clearing audio for this book…")
                FanqieCache.clearBook(b)
            }
        }else if(b!=null)label(if(real)I18n.format("%s episodes",total) else I18n.format("%s chapters",total),x,bottom+6,98f,11f,muted)
        if (w >= 325f) {
            val confirm = System.nanoTime() < clearUntil
            button(if(b==null)x else x+104,bottom,92f,if (confirm) I18n.text("Clear cache?") else FanqieCache.cacheLabel) {
                if (System.nanoTime() < clearUntil) {
                    clearUntil = 0L
                    FanqieCache.clearAudio()
                } else clearUntil = System.nanoTime() + 3000000000L
            }
        }
        val searchable=b==null && results!=null
        val canLoad=searchable && next!=null
        if(limit>0 || canLoad){
            button(x+w-114,bottom,54f,I18n.text("Prev")){scroll(-count/columns)}
            button(x+w-54,bottom,54f,when {
                pending!=null -> I18n.text("Loading")
                canLoad && offset==limit -> I18n.text("More ›")
                else -> I18n.text("Next ›")
            }){scroll(maxOf(1,count/columns))}
            val range="${offset+1}–${minOf(offset+count,total)} / $total"
            if(w>420)label(when {
                searchable -> I18n.format("%s books loaded",items.size)
                b!=null && w>510 -> I18n.format("Page %s / %s · %s",offset/pageSize+1,(total+pageSize-1)/pageSize,range)
                ranked && w>510 -> I18n.format("Page %s / %s · %s",offset/rankPageSize+1,limit/rankPageSize+1,range)
                else -> range
            },x+202,bottom+6,w-320,11f,muted)
        }
    }
}
