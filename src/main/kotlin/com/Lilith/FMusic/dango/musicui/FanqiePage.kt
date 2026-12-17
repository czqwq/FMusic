package com.Lilith.FMusic.dango.musicui

import com.Lilith.FMusic.dango.FancyClient
import com.Lilith.FMusic.dango.fanqie.Fanqie as F
import com.Lilith.FMusic.dango.fanqie.Fanqie.Item
import com.Lilith.FMusic.dango.music.*
import com.Lilith.FMusic.dango.platform.Keys
import com.Lilith.FMusic.dango.ui.LayoutBounds
import com.Lilith.FMusic.dango.ui.Theme
import java.util.concurrent.CompletableFuture

internal class FanqiePage(private val ui: Ui) {
    var area=LayoutBounds()
    var focused=false
    private var clearUntil = 0L
    private var query=""
    private var jump=""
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
        jump=""
        filter=""
        rebuild()
        locate=true
        status=""
    }
    fun openCurrent(t:com.Lilith.FMusic.dango.music.NeteaseTrack,text:Boolean){
        if(!F.owns(t))return
        closeText()
        focused=false
        if(text){reading=true;return}
        if(book?.id!=t.albumId || version!=F.edition(t) || chapters.isEmpty())openBook(F.bookFor(t),F.edition(t))
        else locatePlaying()
    }
    private var version=""
    private var editionChoice:F.Tone?=null
    private var fromTrack:com.Lilith.FMusic.dango.music.NeteaseTrack?=null
    fun switchEdition(t:com.Lilith.FMusic.dango.music.NeteaseTrack,tone:F.Tone){
        val id=if(tone.key.startsWith("Real"))tone.key.drop(4) else t.albumId
        if(id==F.edition(t) && id!=t.albumId){openCurrent(t,false);return}
        openBook(F.bookFor(t),id)
        editionChoice=tone
        fromTrack=t
    }
    private var book:Item?=null
    enum class Tab(val title:String,val icon:String){
        HOME("首页推荐","⌂"), CATALOG("分类书城","☰"), RANK("排行榜","▤"),
        SHELF("我的书架","♥"), HISTORY("收听历史","♪")
    }
    var tab=Tab.HOME
        private set
    private var feed:List<Item>?=null
    private var female=false
    private var newBooks=false
    private var category=Item("8","科幻末世")
    private var sections=emptyList<Pair<String,List<Item>>>()
    private val batches=mutableMapOf<String,Int>()
    private val cards=mutableListOf<Pair<LayoutBounds,Item>>()
    private var cleanup:String?=null
    private var rankState=0
    private var length=0
    private var newest=false
    private var shelfState=0
    private var shelfSort=0
    private var shelfQuery=""
    private val states=listOf("","连载","完结","未听完","未听","有更新")
    private val sorting=listOf("最近收听","最近更新","加入时间")
    private val lengths=listOf("全部字数","100万以下","100–300万","300万以上")
    private val inShelf get()=browsing && tab==Tab.SHELF
    private var resumeOnLoad=false
    private val browsing get()=book==null && results==null
    private val online get()=tab==Tab.HOME || tab==Tab.CATALOG || tab==Tab.RANK
    private var reading=false
    private var detail=false
    private var textTask:CompletableFuture<String>?=null
    private var textId=""
    private var textOffset=0
    private var textLimit=0
    private var follow=true
    private var lines=emptyList<String>()
    private var lineEnds=emptyList<Int>()
    private var lineWidth=0f
    private var results:List<Item>?=null
    private var chapters=emptyList<Item>()
    private var pending:CompletableFuture<F.Results>?=null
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
        query=""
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
        status="加载中…"
        pending?.cancel(false)
        pending=CompletableFuture.supplyAsync {
            when(target){
                Tab.HOME -> F.Results(emptyList(),sections=F.homeSections())
                Tab.CATALOG -> F.categories(group)
                Tab.RANK -> F.ranking(group,fresh,id)
                else -> error("本地书单")
            }
        }
    }
    private fun more(step:Int){
        val cursor=next ?: return
        if(pending!=null || book!=null || results==null)return
        append=true
        advance=step
        pending=CompletableFuture.supplyAsync{ F.lookup(searched,false,cursor) }
    }
    private var checking:CompletableFuture<String>?=null
    private var status=""
    private var offset=0
    private var limit=0
    private var rankPageSize=1
    private var columns=1
    private var locate=false
    private val ink get()=ui.colors.text
    private val muted get()=ui.colors.secondary
    private val accent=com.Lilith.FMusic.dango.utils.Color.fromHex("#FF6448")

    private fun guard(action:()->Unit){
        try { action() } catch(e:Exception){status="操作失败，请检查本地听书目录";e.printStackTrace()}
    }
    private fun show(target:Item?, search:Boolean=false)=openBook(target,target?.let { F.editionFor(it.id) }.orEmpty(),search)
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
        jump=""
        filter=""
        reversed=false
        order=emptyList()
        locate=false
        F.notice=""
        status=""
        chapters=emptyList()
        if(target==null && !search){results=null;return}
        val key=if(target==null)query.trim() else edition
        if(target==null){results=emptyList();searched=key;next=null}
        if(key.isEmpty())return
        status="加载中…"
        pending=CompletableFuture.supplyAsync{ if(target==null)F.lookup(key,false) else F.directory(key) }
    }
    private fun submit(){
        focused=false
        if(inShelf){offset=0;return}
        if(book==null){if(query.isNotBlank())guard { F.rememberQuery(query.trim()) };show(null,true)}
        else {
            val term=jump.trim()
            val page=term.removeSuffix("页").removePrefix("p").removePrefix("P").toIntOrNull()
            val number=term.toIntOrNull()
            status=""
            when {
                number!=null -> {
                    if(number !in 1..chapters.size){status="序号范围 1 至 ${chapters.size}";return}
                    filter=""
                    rebuild()
                    offset=order.indexOf(number-1)
                }
                page!=null && (term.endsWith("页") || term.startsWith("p",true)) -> {
                    val pages=(order.size+pageSize-1)/pageSize
                    if(page in 1..pages)offset=(page-1)*pageSize else status="页码范围 1 至 $pages"
                }
                else -> {
                    filter=term
                    rebuild()
                    if(order.isEmpty())status="没有匹配章节，清空搜索可恢复目录"
                }
            }
        }
    }
    fun replay() = guard {
        val queue=F.readQueue()
        if(queue!=null && queue.legacy && F.editionFor(queue.first.id)!=queue.first.id){
            show(queue.first)
            resumeOnLoad=true
        }else F.replay(queue)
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
        val platform=FancyClient.platform
        var value=if(inShelf)shelfQuery else if(book==null)query else jump
        when {
            key==Keys.ESCAPE -> focused=false
            key==Keys.RETURN || key==156 -> submit()
            key==Keys.BACK -> value=value.dropLast(1)
            platform.ctrlDown && key==Keys.V -> value+=platform.clipboard.trim()
            platform.ctrlDown && key==Keys.A -> value=""
            c>=' ' && c!='\u007f' -> value+=c
        }
        if(inShelf){shelfQuery=value.filterNot{it.isISOControl()}.take(60);offset=0}
        else if(book==null)query=value.filterNot{it.isISOControl()}.take(60)
        else jump=value.filterNot{it.isISOControl()}.take(60)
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

    private fun label(s:String,x:Float,y:Float,w:Float,size:Float=12f,color:com.Lilith.FMusic.dango.utils.Color=ink){
        val font=if(size>=14)Theme.FONT_SEMIBOLD else Theme.FONT_MEDIUM
        ui.text(ui.trim(s,w.coerceAtLeast(1f),size,font),x,y,size,color,font)
    }
    private fun button(x:Float,y:Float,w:Float,title:String,action:()->Unit){
        ui.pill(LayoutBounds(x,y,w,24f),ui.colors.hover,title){focused=false;guard(action)}
    }
    private fun art(b:Item,x:Float,y:Float,size:Float){
        val url=F.cover(b.id)
        val tex=if(url.isEmpty())null else CoverCache.rounded("fanqie:"+b.id+url.hashCode(),url,.08f)
        ui.drawCover(LayoutBounds(x,y,size,size),tex,7f)
        if(tex==null)label("书",x+size/2-8,y+size/2-9,size,17f,muted)
    }
    private fun play(i:Int,resume:Boolean){
        val b=book?:return
        if(i !in chapters.indices)return
        focused=false
        guard{
            editionChoice?.let { F.rememberVoice(b.id,it) }
            F.play(b, chapters.drop(i), resume, version, source = fromTrack)
            editionChoice=null
            fromTrack=null
            status=""
        }
    }
    private fun closeText(){
        reading=false
        detail=false
        textTask?.cancel(false)
        textTask=null
        textId=""
    }
    private fun drawText(bounds:LayoutBounds){
        val t=MusicPlayer.shownTrack?.takeIf(F::owns)
        val id=if(detail)book?.id.orEmpty() else t?.let { (-it.id).toString() }.orEmpty()
        val x=bounds.x+10
        val y=bounds.y+9
        val w=bounds.width-20
        val rows=((bounds.bottom-ui.bottomInset-y-80)/23).toInt().coerceAtLeast(1)
        if(id!=textId){
            textTask?.cancel(false)
            textId=id
            textOffset=0
            follow=true
            lineWidth=0f
            val info=detail
            textTask=if(id.isEmpty())null else CompletableFuture.supplyAsync {
                if(info)F.details(id) else t?.let(F::originalFor)?.let(F::chapterText).orEmpty()
            }
        }
        button(x,y,50f,"返回"){closeText()}
        label(if(detail)"书籍详情" else t?.name.orEmpty(),x+60,y+3,w-150,15f)
        if(reading)button(x+w-84,y,84f,if(follow)"估算同步" else "回到当前"){follow=true}
        val task=textTask
        val text=if(task?.isDone==true)runCatching { task.join() }.getOrNull() else null
        if(text.isNullOrBlank()){
            label(when{
                task==null -> "请先播放小说"
                !task.isDone -> "加载中…"
                detail -> "书籍详情暂不可用"
                else -> "本章暂无可用公开正文，可继续听书"
            },x,y+44,w,13f,muted)
            return
        }
        if(lineWidth!=w){
            lineWidth=w
            val wrapped=mutableListOf<String>()
            val ends=mutableListOf<Int>()
            var total=0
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
                    total+=end-start
                    ends+=total
                    start=end
                }
            }
            lines=wrapped
            lineEnds=ends
        }
        val duration=MusicPlayer.shownDurationMs
        val active=if(reading && duration>0 && lines.isNotEmpty()){
            val pos=MusicPlayer.shownPositionMs.coerceIn(0L,duration)
            val char=(pos*lineEnds.last()/duration).toInt()
            lineEnds.indexOfFirst { it>char }.let { if(it<0)lines.lastIndex else it }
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
        label(if(reading)"按字数估算进度 · 滚轮浏览" else "书籍简介",x,bottom+6,w-124,11f,muted)
        button(x+w-114,bottom,54f,"上页"){scroll(-rows)}
        button(x+w-54,bottom,54f,"下页"){scroll(rows)}
    }
    private fun registerCard(box:LayoutBounds,b:Item){
        cards+=box to b
        if(ui.hover(box))ui.tip(box,ui.trim(F.summary(b.id).ifBlank { b.name },minOf(420f,area.width-20),12f))
    }
    fun menuAt(x:Int,y:Int,menu:ContextMenu):Boolean {
        val b=cards.firstOrNull { it.first.contains(x,y) }?.second ?: return false
        val listed=F.onShelf(b)
        menu.show(listOf(
            ContextMenu.Item("继续收听",F.mark(b).isNotEmpty()){show(b);resumeOnLoad=true},
            ContextMenu.Item("书籍详情"){show(b);detail=true},
            ContextMenu.Item(if(listed)"移出书架" else "加入书架"){guard { F.setListed(b,!listed) }},
            ContextMenu.Item(if(F.pinned(b))"取消置顶" else "置顶",listed){guard { F.togglePin(b) }},
            ContextMenu.Item("清理本书缓存"){
                show(b)
                cleanup=b.id
                F.notice="点击下方确认按钮清理本书音频，保留收听进度"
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
            label(title,x,y+3,w-100,16f)
            val first=batches[title]?:0
            if(books.size>cols)button(x+w-74,y,74f,"换一批"){
                batches[title]=(first+cols)%books.size
            }
            for(i in 0 until minOf(cols,books.size)){
                val b=books[(first+i)%books.size]
                val box=LayoutBounds(x+i*cell,y+32,cell-10,step-42)
                ui.card(box,if(ui.hover(box))ui.colors.hover else ui.colors.card,10f)
                val size=minOf(box.width-16,box.height-58)
                if(size>8)art(b,box.x+(box.width-size)/2,box.y+7,size)
                label(b.name.substringBefore(" · "),box.x+9,box.bottom-44,box.width-18,13f)
                label(b.name.substringAfter(" · ","番茄小说"),box.x+9,box.bottom-22,box.width-18,11f,muted)
                ui.hits+=box to {show(b)}
                registerCard(box,b)
            }
        }
        if(MusicPlayer.shownTrack?.let(F::owns)==true)button(x,bottom,90f,"正文跟读"){reading=true}
        if (w >= 360f) button(x + 96, bottom, 90f, "续听队列", ::replay)
        if(limit>0){
            button(x+w-166,bottom,80f,"上一栏"){scroll(-1)}
            button(x+w-80,bottom,80f,"下一栏"){scroll(1)}
        }
    }
    fun draw(bounds:LayoutBounds){
        cards.clear()
        area=bounds
        if(reading || detail){drawText(bounds);return}
        if(browsing && online && feed==null && pending==null)loadFeed()
        checking?.takeIf { it.isDone }?.let {
            checking=null
            if(browsing && tab==Tab.SHELF)status=runCatching { it.join() }.getOrDefault("检查更新失败")
        }
        pending?.takeIf{it.isDone}?.let {
            pending=null
            try{
                val page=it.join()
                if(browsing){
                    feed=page.items
                    if(tab==Tab.HOME)sections=page.sections
                    status=when {
                        tab==Tab.HOME && sections.isNotEmpty() -> ""
                        page.items.isEmpty() -> "暂无书目，请切换栏目"
                        tab==Tab.RANK && (page.total?:0)>page.items.size ->
                            "暂时只加载了前 ${page.items.size} 本，共 ${page.total} 本，点击当前榜单重试"
                        else -> ""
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
                    status=""
                    val targetBook=book!!
                    val source=fromTrack
                    if(source==null)guard { F.recordDirectory(targetBook.id,chapters,true) }
                    else if(chapters.isNotEmpty()){
                        val resumeId=F.versionMark(targetBook,version).getOrNull(1)
                        val savedIndex=chapters.indexOfFirst { it.id==resumeId }
                        val exact=if(savedIndex>=0)savedIndex else F.matchedIndex(chapters,source.name)
                        if(exact>=0 && MusicPlayer.current===source){
                            play(exact,savedIndex>=0)
                        }else{
                            if (MusicPlayer.current !== source) fromTrack = null
                            val candidate=if(exact>=0)exact else F.suggestion(chapters,source.name)
                            locate=false
                            offset=candidate.coerceAtLeast(0)
                            status=if(candidate>=0)"已定位相似标题，请点选确认。原播放保持不变" else "分集不同，请选择起播集，或从第一集开始"
                        }
                    }
                    if(resumeOnLoad){
                        resumeOnLoad=false
                        val savedId=F.versionMark(targetBook,version).getOrNull(1)
                        val i=chapters.indexOfFirst { it.id==savedId }
                        val old=F.mark(targetBook).getOrNull(4).orEmpty()
                        val mapped=if(i<0)F.matchedIndex(chapters,old) else i
                        if(mapped>=0)play(mapped,i>=0) else {
                            locate=false
                            offset=F.suggestion(chapters,old).coerceAtLeast(0)
                            status="版本分集不同，请选择起播集"
                        }
                    }
                }
                if(!browsing && (book==null || page.items.isEmpty()))status=if(page.items.isEmpty() && !append)"暂无结果，换个关键词试试" else ""
            }catch(e:Exception){status="加载失败，请检查网络后重试";e.printStackTrace()}
        }
        val b=book
        val catalog=browsing && tab==Tab.CATALOG
        val ranked=browsing && tab==Tab.RANK
        val items=when {
            b!=null -> chapters
            results!=null -> results.orEmpty()
            tab==Tab.SHELF -> F.shelfBooks(shelfQuery,shelfSort,states[shelfState])
            ranked -> F.filterBooks(feed.orEmpty(),states[rankState],length).let { rows->if(newest)rows.sortedByDescending { F.updated(it.id) } else rows }
            tab==Tab.HISTORY -> F.history()
            else -> feed.orEmpty()
        }
        val x=bounds.x+10f
        val y=bounds.y+9f
        val w=bounds.width-20f
        val bottom=bounds.bottom-ui.bottomInset-32f
        val real=b!=null && version!=b.id
        val heading=if(real)"真人分集" else if(b!=null)"章节目录" else if(browsing)tab.title else "搜索结果"
        if(b!=null || results!=null)button(x,y,50f,"返回"){back()}
        label(heading,x+if(b!=null || results!=null)60f else 0f,y+2,100f,18f)
        val sw=(w-228).coerceIn(82f,230f)
        val field=LayoutBounds(x+w-sw-58,y,sw,24f)
        ui.card(field,if(focused)ui.colors.hover else ui.colors.card,8f)
        ui.hits+=field to { focused=true }
        val value=if(inShelf)shelfQuery else if(b==null)query else jump
        label(if(focused)value+"|" else value.ifEmpty{if(inShelf)"筛选书架" else if(b==null)"输入书名或书号" else "章节名、序号或 P页码"},field.x+9,y+6,sw-16,12f,if(focused)ink else muted)
        button(x+w-52,y,52f,if(inShelf)"清空" else if(b==null)"搜索" else "查找"){if(inShelf){shelfQuery="";offset=0}else submit()}
        val mark=b?.let{F.versionMark(it,version)}.orEmpty()
        val saved=if(b==null)-1 else chapters.indexOfFirst{it.id==mark.getOrNull(1)}
        var top=y+40
        if(b!=null){
            art(b,x,top,60f)
            label(b.name.substringBefore(" · "),x+72,top+5,w-200,17f)
            val narrator=editionChoice?.label ?: F.label("Real"+version,b.id)
            label(if(real)"共 ${items.size} 集 · $narrator" else b.name.substringAfter(" · ","番茄小说")+"   ·   共 ${items.size} 章",x+72,top+34,w-200,12f,muted)
            if(saved>=0)button(x+w-123,top+17,123f,"续听  "+fmtTime(mark[2].toLong())){play(saved,true)}
            top+=72
            val listed=F.onShelf(b)
            button(x,top,82f,if(listed)"移出书架" else "加入书架"){
                F.setListed(b,!listed)
                F.notice=""
                status=if(listed)"已移出书架，收听进度已保留" else "已加入书架"
            }
            if(listed)button(x+88,top,76f,if(F.pinned(b))"取消置顶" else "置顶"){
                F.togglePin(b)
            }
            button(x+170,top,64f,"详情"){detail=true}
            if(MusicPlayer.shownTrack?.albumId==b.id)button(x+240,top,64f,"跟读"){reading=true}
            if(w<540)top+=30
            val start=if(w<540)x else x+w-225
            button(start,top,80f,"定位当前"){locatePlaying()}
            button(start+86,top,62f,if(reversed)"倒序" else "正序"){reversed=!reversed;rebuild()}
            if(filter.isNotEmpty())button(start+154,top,70f,"清除筛选"){jump="";filter="";status="";rebuild()}
            top+=32
        }else if(browsing){
            fun chip(pos:Float,width:Float,title:String,chosen:Boolean,action:()->Unit){
                val box=LayoutBounds(x+pos,top,width,25f)
                ui.pill(box,if(chosen)accent else ui.colors.hover,title){
                    focused=false
                    if(!chosen || items.isEmpty() || (ranked && status.isNotEmpty()))action()
                }
            }
            if(tab==Tab.HOME){
                val recent=F.history().firstOrNull()
                if(recent!=null && bottom-top>220){
                    val progress=F.mark(recent)
                    ui.card(LayoutBounds(x,top,w,82f),ui.colors.card,12f)
                    art(recent,x+10,top+10,62f)
                    label("最近收听",x+84,top+9,w-185,11f,accent)
                    label(recent.name.substringBefore(" · "),x+84,top+27,w-185,16f)
                    label(progress.getOrNull(4).orEmpty()+"  ·  "+fmtTime(progress.getOrNull(2)?.toLongOrNull()?:0L),x+84,top+54,w-185,11f,muted)
                    ui.hits+=LayoutBounds(x,top,w-98,82f) to {show(recent)}
                    button(x+w-94,top+28,82f,"继续收听"){show(recent);resumeOnLoad=true}
                    top+=94
                }
                val message=F.notice.ifEmpty { status }
                if(message.isNotBlank()){label(message,x,top,w-110,12f,muted);top+=24}
                drawHome(x,top,w,bottom)
                return
            }else if(catalog || ranked){
                fun group(value:Boolean){
                    female=value
                    category=Item("8","科幻末世")
                    if(ranked)open(Tab.CATALOG) else loadFeed()
                }
                chip(0f,52f,"男频",!female){group(false)}
                chip(58f,52f,"女频",female){group(true)}
                if(ranked){
                    chip(118f,64f,"阅读榜",!newBooks){newBooks=false;loadFeed()}
                    chip(188f,64f,"新书榜",newBooks){newBooks=true;loadFeed()}
                    button(x+260,top,82f,ui.trim(category.name,68f,12f)){open(Tab.CATALOG)}
                    top+=31
                    button(x,top,80f,states[rankState].ifEmpty { "全部状态" }){rankState=(rankState+1)%3;offset=0}
                    button(x+86,top,100f,lengths[length]){length=(length+1)%4;offset=0}
                    button(x+192,top,88f,if(newest)"最近更新" else "榜单顺序"){newest=!newest;offset=0}
                    if(w>410)label("榜内筛选 · ${items.size} 本",x+292,top+6,w-300,11f,muted)
                }else if(w>380)label("选择分类查看阅读榜和新书榜",x+124,top+6,w-128,11f,muted)
            }else if(tab==Tab.HISTORY){
                label("按最近收听时间排列",x,top+6,w-100,11f,muted)
            }
            if(!online && MusicPlayer.shownTrack?.let(F::owns)==true)button(x+w-90,top,90f,"正文跟读"){reading=true}
            if(inShelf){
                button(x+92,top,90f,sorting[shelfSort]){shelfSort=(shelfSort+1)%sorting.size;offset=0}
                button(x+188,top,88f,states[shelfState].ifEmpty { "全部状态" }){shelfState=(shelfState+1)%states.size;offset=0}
            }
            if(inShelf)button(x,top,86f,if(checking!=null)"检查中…" else "检查更新"){
                if(checking==null){
                    F.notice=""
                    status=""
                    checking=CompletableFuture.supplyAsync { F.checkUpdates() }
                }
            }
            top+=32
        }
        if(results!=null && b==null && searched.isEmpty()){
            val recent=F.recentQueries()
            label("最近搜索",x,top,w-80,14f)
            if(recent.isNotEmpty())button(x+w-70,top,70f,"清空"){F.rememberQuery("")}
            recent.forEachIndexed { i,q->
                val col=if(w>540)3 else 2
                val cw=w/col
                button(x+i%col*cw,top+34+i/col*31,cw-8,ui.trim(q,cw-25,12f)){query=q;submit()}
            }
            return
        }
        val message=F.notice.ifEmpty{status}
        if(b==null && results!=null && next==null && items.isNotEmpty() && w>480)
            label("共 ${items.size} 本",x+144,y+5,70f,11f,muted)
        if(message.isNotEmpty() || items.isEmpty()){
            label(message.ifEmpty{if(inShelf || ranked)"暂无匹配书籍，请调整筛选条件" else if(tab==Tab.HISTORY)"播放小说后会在这里显示收听记录" else "搜索书名，进入目录后可加入书架"},x,top,w,12f,muted)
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
                val badge=F.badge(v)
                label(badge.ifEmpty { v.name.substringAfter(" · ","番茄小说") },tx,rowY+35,tw,11f,if(badge.isEmpty())muted else accent)
                val m=F.mark(v)
                val ms=m.getOrNull(2)?.toLongOrNull()?:0L
                val length=m.getOrNull(3)?.toLongOrNull()?:0L
                label(if(m.isEmpty())F.info(v.id).ifEmpty { "查看目录" } else fmtTime(ms)+"  "+m.getOrElse(4){"继续收听"},tx,rowY+58,tw,11f,accent)
                if(length>0){
                    ui.card(LayoutBounds(tx,rowY+78,tw,3f),ui.colors.track,1f)
                    ui.card(LayoutBounds(tx,rowY+78,tw*(ms.toFloat()/length).coerceIn(.01f,1f),3f),accent,1f)
                }
            }else{
                val now=current!=null && F.owns(current) && -current.id==v.id.toLong()
                val badge=when{
                    now && MusicPlayer.state==MusicPlayer.State.PLAYING -> "正在播放"
                    now && MusicPlayer.state==MusicPlayer.State.PAUSED -> "已暂停"
                    now && MusicPlayer.state==MusicPlayer.State.LOADING -> "加载中"
                    MusicPlayer.preparedChapter(v.id) -> "已预载"
                    i==saved -> "上次收听"
                    F.hasCache(v.id) -> "已缓存"
                    else -> ""
                }
                label((i+1).toString(),left+10,rowY+8,42f,11f,muted)
                label(v.name,left+54,rowY+7,w-136,12f,if(now)accent else ink)
                label(badge,left+w-66,rowY+8,64f,11f,if(now)accent else muted)
            }
        }
        if(b!=null && cleanup==b.id){
            button(x,bottom,98f,"确认清理本书"){
                cleanup=null
                F.notice="正在清理本书缓存…"
                F.clearBook(b)
            }
        }else if(b!=null)label(if(real)"共 $total 集" else "共 $total 章",x,bottom+6,98f,11f,muted)
        if (w >= 325f) {
            val confirm = System.nanoTime() < clearUntil
            button(if(b==null)x else x+104,bottom,92f,if (confirm) "确认清理？" else F.cacheLabel) {
                if (System.nanoTime() < clearUntil) {
                    clearUntil = 0L
                    F.clearAudio()
                } else clearUntil = System.nanoTime() + 3000000000L
            }
        }
        val searchable=b==null && results!=null
        val canLoad=searchable && next!=null
        if(limit>0 || canLoad){
            button(x+w-114,bottom,54f,"上页"){scroll(-count/columns)}
            button(x+w-54,bottom,54f,when {
                pending!=null -> "加载中"
                canLoad && offset==limit -> "更多"
                else -> "下页"
            }){scroll(maxOf(1,count/columns))}
            val range="${offset+1}–${minOf(offset+count,total)} / $total"
            if(w>420)label(when {
                searchable -> "已加载 ${items.size} 本"
                b!=null && w>510 -> "第 ${offset/pageSize+1} / ${(total+pageSize-1)/pageSize} 页   ·   $range"
                ranked && w>510 -> "第 ${offset/rankPageSize+1} / ${limit/rankPageSize+1} 页   ·   $range"
                else -> range
            },x+202,bottom+6,w-320,11f,muted)
        }
    }
}
