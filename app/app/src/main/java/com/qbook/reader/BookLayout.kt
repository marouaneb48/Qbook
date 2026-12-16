package com.qbook.reader

import org.json.JSONArray
import org.json.JSONObject

// Coordinates refer to the current source Markdown, in UTF-16 code units.
// The organized edition stores only boundaries and labels. The original
// page IDs remain the keys for repairs, bookmarks, PDF links and progress.
internal data class LayoutCut(val offset:Int,val title:String)
// Parent -1 is an explicit root. Only inferred headings (-2) use depth.
internal data class LayoutEntry(val offset:Int,val title:String,val level:Int,val pdf:Int=0,val folio:String="",val parent:Int=-2)
internal data class LayoutPlan(val lengths:List<Int>,val cuts:List<LayoutCut>,val entries:List<LayoutEntry>,
                               val showSectionContext:Boolean=false,val verifiedContents:Boolean=false,
                               val wholeOrganized:Boolean?=null){
    fun encode():ByteArray {
        val pages=JSONArray()
        for(c in cuts)pages.put(JSONArray().put(c.offset).put(c.title))
        val rows=JSONArray()
        for(e in entries)rows.put(JSONArray().put(e.offset).put(e.title).put(e.level).put(e.pdf).put(e.folio).put(e.parent))
        return packCorrection(mapOf("v1" to JSONObject().put("lengths",JSONArray(lengths))
            .put("pages",pages).put("rows",rows).put("sectionContext",showSectionContext)
            .put("verifiedContents",verifiedContents).put("wholeOrganized",wholeOrganized).toString()))
    }
    companion object {
        fun decode(bytes:ByteArray):LayoutPlan {
            val obj=JSONObject(unpackCorrection(bytes).getValue("v1"))
            val sizes=obj.getJSONArray("lengths")
            val pages=obj.getJSONArray("pages")
            val rows=obj.getJSONArray("rows")
            return LayoutPlan(List(sizes.length()){sizes.getInt(it)},
                List(pages.length()){i->pages.getJSONArray(i).let{LayoutCut(it.getInt(0),it.getString(1))}},
                List(rows.length()){i->rows.getJSONArray(i).let{
                    LayoutEntry(it.getInt(0),it.getString(1),it.getInt(2),it.getInt(3),it.getString(4),it.optInt(5,-2))}},
                obj.optBoolean("sectionContext",false),obj.optBoolean("verifiedContents",false),
                obj.opt("wholeOrganized") as? Boolean)
        }
    }
}

internal fun Document.canOrganize()=readingPages.isNotEmpty() && questions.isEmpty() && equations.isEmpty() &&
    readingPages.all{it.unitIds.size==1} && readingPages.map{it.unitIds.single()}.distinct().size==readingPages.size

internal class BookLayout(val source:Document,val plan:LayoutPlan){
    private data class Slice(val original:String,val start:Int,val end:Int)
    private val slices=mutableMapOf<String,Slice>()
    private val old=source.readingPages
    private val oldIds=old.mapIndexed{i,p->p.id to i}.toMap()
    private val bounds=IntArray(old.size+1)
    private val starts=plan.cuts.map{it.offset}.toIntArray()
    private val newIds=mutableMapOf<String,Int>()
    private val contexts=mutableMapOf<String,String>()
    private val labels=mutableMapOf<String,MutableList<Pair<Int,String>>>()
    private val markdownHeading=Regex("""^( {0,3}#{1,6}[ \t]+)(.+)$""")
    val view:Document
    val outline:List<ScienceHeading>
    private fun at(offset:Int,index:IntArray):Int {
        val item=index.binarySearch(offset)
        return if(item<0)-item-2 else item
    }
    init {
        require(source.layout==null && source.canOrganize() && plan.lengths.size==old.size)
        plan.lengths.forEachIndexed{i,n->
            require(n>0)
            bounds[i+1]=Math.addExact(bounds[i],n)
        }
        val end=bounds.last()
        require(starts.firstOrNull()==0 && starts.last()<end && starts.indices.drop(1).all{starts[it]>starts[it-1]})
        require(plan.entries.isNotEmpty())
        val units=linkedMapOf<String,UnitContent>()
        var covered=0
        val pages=plan.cuts.mapIndexed{i,cut->
            val stop=starts.getOrNull(i+1) ?: end
            val first=at(cut.offset,bounds)
            val chapter=old[first].chapterId
            val ids=mutableListOf<String>()
            var j=first
            while(j<old.size && bounds[j]<stop){
                val lo=maxOf(cut.offset,bounds[j])
                val hi=minOf(stop,bounds[j+1])
                require(lo==covered && hi>lo)
                val unit=old[j].unitIds.single()
                val id="layout-u-$lo"
                ids+=id
                slices[id]=Slice(unit,lo-bounds[j],hi-bounds[j])
                val original=source.units.getValue(unit)
                units[id]=original.copy(id=id,section=chapter,markdown="",title=if(lo==bounds[j])original.title else "")
                covered=hi
                j++
            }
            val key="layout-page-"+cut.offset
            require(key !in oldIds && cut.title.isNotBlank())
            newIds[key]=i
            ReadingPage(key,cut.title,chapter,ids)
        }
        require(covered==end)
        view=source.copy(units=units,readingPages=pages)
        view.layout=this
        view.edits.layout=this
        val stack=mutableListOf<Pair<Int,String>>()
        outline=plan.entries.mapIndexed{i,row->
            require(row.offset in 0 until end && row.title.isNotBlank() && row.level in 0..5)
            val p=at(row.offset,starts)
            val id="organized-$i"
            while(stack.isNotEmpty() && stack.last().first>=row.level)stack.removeAt(stack.lastIndex)
            require(row.parent in -2 until i)
            val parent=when(row.parent){
                -2->stack.lastOrNull()?.second
                -1->null
                else->"organized-"+row.parent
            }
            stack+=row.level to id
            val f=(row.offset-starts[p]).toFloat()/((starts.getOrNull(p+1) ?: end)-starts[p])
            ScienceHeading(id,parent,row.title,pages[p].id,row.pdf,row.folio,f,if(f>0f)"toc:"+row.title else "")
        }
        if(plan.showSectionContext){
            val ordered=plan.entries.sortedBy{it.offset}
            var cursor=-1
            for((i,page) in pages.withIndex()){
                while(cursor+1<ordered.size && ordered[cursor+1].offset<=starts[i])cursor++
                val owner=ordered.getOrNull(cursor) ?: continue
                if(owner.offset<starts[i] && ContentsHierarchy.code(owner.title)!=null &&
                    ContentsHierarchy.code(page.title)==null && ContentsHierarchy.missingPrefix(owner.title,page.title)==null)
                    contexts[page.id]=owner.title
            }
            for((i,row) in ordered.withIndex()){
                if(ordered.getOrNull(i-1)?.offset==row.offset || ordered.getOrNull(i+1)?.offset==row.offset ||
                    ContentsHierarchy.code(row.title)==null)continue
                val base=maxOf(starts[at(row.offset,starts)],bounds[at(row.offset,bounds)])
                labels.getOrPut("layout-u-$base"){mutableListOf()}.add(row.offset-base to row.title)
            }
        }
    }
    fun sectionContext(page:String)=contexts[page]

    // Insert only the missing identifier in the WebView payload. Offsets,
    // search, shared text, repairs and original Markdown stay source-relative.
    fun displayMarkdown(unit:String,text:String):String{
        val entries=labels[unit] ?: return text
        var result:StringBuilder?=null
        for((offset,title) in entries.asReversed()){
            if(offset !in text.indices)continue
            val end=text.indexOf('\n',offset).let{if(it<0)text.length else it}
            if(end-offset>640)continue
            val heading=markdownHeading.matchEntire(text.substring(offset,end).trimEnd()) ?: continue
            val short=heading.groupValues[2].trimEnd('#').trim().replace("**","").replace("__","")
            val id=ContentsHierarchy.missingPrefix(title,short) ?: continue
            if(result==null)result=StringBuilder(text)
            result.insert(offset+heading.groupValues[1].length,"$id ")
        }
        return result?.toString() ?: text
    }
    fun text(unit:String,editsOnly:Boolean=false):String? {
        val span=slices.getValue(unit)
        val edited=source.edits[span.original]
        if(editsOnly && edited==null)return null
        val text=edited ?: source.sourceContent(span.original).markdown
        return text.substring(span.start,span.end)
    }
    fun originalRange(id:String):IntRange {
        val pos=newIds.getValue(id)
        return at(starts[pos],bounds)..at((starts.getOrNull(pos+1) ?: bounds.last())-1,bounds)
    }
    // Layout offsets and String indices both count UTF-16 code units. Use
    // the actual image offset, since a new cut can split a source page.
    fun pageAt(sourceIndex:Int,offset:Int):ReadingPage?{
        if(sourceIndex !in old.indices || offset !in 0 until plan.lengths[sourceIndex])return null
        return view.readingPages[at(bounds[sourceIndex]+offset,starts)]
    }
    fun pdfRange(id:String):String {
        val range=originalRange(id)
        val book=checkNotNull(source.science)
        val first=book.sourceRange(old[range.first].id).first
        val last=book.sourceRange(old[range.last].id).last
        return "PDF "+first+if(first==last)"" else "–"+last
    }
    private fun translate(p:Position,i:Int,from:IntArray,to:IntArray,pages:List<ReadingPage>):Position {
        val a=from[i]
        val b=from.getOrNull(i+1) ?: bounds.last()
        // A bookmark saved at a cut can round a tiny fraction of a character
        // below it after conversion to Float. Preserve the side of the cut.
        val raw=a+(b-a)*p.fraction.coerceIn(0f,1f).toDouble()
        val rounded=kotlin.math.round(raw)
        val point=(if(kotlin.math.abs(rounded-raw)<0.05)rounded else raw).coerceAtMost(b-0.00001)
        val j=at(point.toInt(),to)
        val next=to.getOrNull(j+1) ?: bounds.last()
        val target=pages[j]
        return p.copy(chapterId=target.chapterId,readingPageId=target.id,fraction=((point-to[j])/(next-to[j])).toFloat())
    }
    fun toSource(p:Position):Position=newIds[p.readingPageId]?.let{translate(p,it,starts,bounds,old)} ?: p
    fun toView(p:Position):Position {
        if(p.readingPageId in newIds)return p
        val original=source.readingPosition(p)
        return translate(original,oldIds.getValue(original.readingPageId),bounds,starts,view.readingPages)
    }
    fun remap(h:ScienceHeading):ScienceHeading {
        val i=oldIds[h.pageId] ?: return h
        val pos=toView(Position(chapterId=old[i].chapterId,readingPageId=h.pageId,fraction=h.fraction))
        return h.copy(pageId=pos.readingPageId,fraction=pos.fraction,anchor=if(pos.fraction>0f)"toc:"+h.title else "")
    }
}
