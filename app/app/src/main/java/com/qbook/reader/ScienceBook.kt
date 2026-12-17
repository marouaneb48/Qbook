package com.qbook.reader

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipFile
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** The seek index comes only from the signed APK, never from imported files. */
internal class SampleZip(private val index:JSONObject, val contents:JSONObject?=null,
                         private val placement:JSONObject?=null, private val gallery:JSONObject?=null,
                         private val edition:File?=null,private val mounted:FolderBook?=null,
                         private val read:(Int,Int)->ByteArray) {
    val compact get()=edition!=null || mounted?.ref?.compact==true
    fun external(book:FolderBook)=SampleZip(index,contents,placement,gallery,mounted=book,read=book::read)
    fun local(file:File,finalized:Boolean):SampleZip{
        require(file.isFile)
        return SampleZip(index,contents,placement,gallery,file.takeIf{finalized}){off,n->
            RandomAccessFile(file,"r").use{input->
                input.seek(off.toLong())
                ByteArray(n).also{input.readFully(it)}
            }
        }
    }
    // Positions refer only to this package's assets. If its optional order is
    // absent or stale, the page-prefixed filenames still give physical order.
    fun orderedImages(manifest:JSONObject,images:JSONObject):List<String>{
        val names=images.keys().asSequence().sorted().toList()
        val info=gallery ?: return names
        if(info.optString("markdown")!=manifest.optString("markdownSha256") ||
           info.optString("assets")!=manifest.optString("assetIndexSha256"))return names
        val order=info.optJSONArray("order") ?: return names
        if(order.length()!=names.size)return names
        val seen=BooleanArray(names.size)
        return List(names.size){i->
            val n=order.optInt(i,-1)
            if(n !in names.indices || seen[n])return names
            seen[n]=true
            names[n]
        }
    }
    fun boxes(pdf:String):JSONObject? = placement?.takeIf {
        it.optString("pdf")==pdf && it.optLong("crc",-1)==index.getJSONArray("assets.idx").getLong(4)
    }?.optJSONObject("boxes")

    val navigationCRC get()=index.getJSONArray("navigation.json").getLong(4)
    // The signed seek index includes each entry's offset, size and CRC.
    internal fun revision()=index.keys().asSequence().filter { it.endsWith(".md") || it.endsWith(".idx") || it=="navigation.json" ||
        it.startsWith("text/") }.sorted().joinToString("\n"){it+"="+index.get(it)}
    fun bytes(path:String):ByteArray {
        edition?.let{return ZipFile(it).use{archive->archive.checked(path)}}
        val fields=if(mounted?.ref?.compact==true)mounted.index.getJSONArray(path) else index.getJSONArray(path)
        val start=fields.getInt(0)
        val packed=fields.getInt(1)
        val size=fields.getInt(2)
        val bound=if(compact || mounted?.extension!=null)8388608 else 4194304
        require(start>=0 && packed in 0..bound && size in 0..bound)
        val input=read(start,packed)
        val data=when(fields.getInt(3)) {
            0 -> input
            8 -> {
                val inflater=Inflater(true)
                try {
                    DataInputStream(InflaterInputStream(ByteArrayInputStream(input),inflater)).use { stream ->
                        ByteArray(size).also { stream.readFully(it); check(stream.read()==-1) }
                    }
                } finally { inflater.end() }
            }
            else -> error("Unsupported compression")
        }
        check(data.size==size && CRC32().apply { update(data) }.value==fields.getLong(4)) { "Damaged book entry" }
        return data
    }
    fun json(path:String)=JSONObject(String(bytes(path),Charsets.UTF_8))

    companion object {
        fun extended(data:JSONObject,read:(Int,Int)->ByteArray)=SampleZip(data.getJSONObject("seek"),
            data.getJSONObject("contents"),data.getJSONObject("layout"),data.getJSONObject("gallery"),read=read)
        fun bundled(assets:AssetManager, id:String):SampleZip {
            require(Regex("[a-f0-9]{32}").matches(id))
            val index=assets.open("seek/$id.json").bufferedReader().use { JSONObject(it.readText()) }
            val printed=runCatching{
                assets.open("contents/$id.json").bufferedReader().use{JSONObject(it.readText())}
            }.getOrNull()
            val layout=runCatching {
                assets.open("layout/$id.json").bufferedReader().use{JSONObject(it.readText())}
            }.getOrNull()
            val gallery=runCatching {
                assets.open("gallery/$id.json").bufferedReader().use{JSONObject(it.readText())}
            }.getOrNull()
            return SampleZip(index,printed,layout,gallery) { offset,count ->
                // The APK stores .qbook files uncompressed. Each stream has its own cursor.
                DataInputStream(assets.open("packages/$id.qbook",AssetManager.ACCESS_RANDOM)).use { stream ->
                    check(stream.skipBytes(offset)==offset)
                    ByteArray(count).also { stream.readFully(it) }
                }
            }
        }
    }
}

data class ScienceHeading(val id:String,val parent:String?,val title:String,val pageId:String,val pdf:Int,
                          val folio:String="",val fraction:Float=0f,val anchor:String="")

class ScienceBook internal constructor(private val zip:SampleZip) {
    internal val compact get()=zip.compact
    internal fun packageEntry(path:String)=zip.bytes(path)
    internal fun localCopy(file:File,finalized:Boolean)=ScienceBook(zip.local(file,finalized))
    private val finalRows=hashMapOf<String,Int>()
    private val drawings=hashSetOf<String>()
    internal fun replaced(path:String)=figures[path]?.hash in drawings
    internal fun finalScene(path:String):String?{
        val source=figures[path] ?: return null
        if(source.hash !in drawings)return null
        return String(zip.bytes("drawings/"+source.hash+".json"),Charsets.UTF_8)
    }
    internal fun revision()=originalHash+"\n"+zip.revision()
    private data class Span(val start:Int,val end:Int,val firstPdf:Int,val lastPdf:Int)
    private data class Chunk(val start:Int,val end:Int,val path:String)
    private data class SourcePage(val number:Int,val start:Int,val end:Int)
    private val slices=mutableMapOf<String,Span>()
    private val memory=WeightedCache<String,ByteArray>(6,512L*1024){it.size.toLong()}
    private val chunks:List<Chunk>
    private val physical:List<SourcePage>
    init {
        val index=zip.json("pages.idx")
        chunks=index.getJSONArray("chunks").objects().map {
            Chunk(it.getInt("start"),it.getInt("end"),it.getString("path"))
        }
        physical=index.getJSONArray("pages").objects().map {
            SourcePage(it.getInt("pdf"),it.getInt("start"),it.getInt("end"))
        }
    }
    val dimensions=JSONObject()
    internal val figures=linkedMapOf<String,FigureSource>()
    internal var removedLogos:Set<String> = emptySet()
        private set
    internal var hiddenLogos:Set<String> = emptySet()
        private set
    internal fun applyLogos(choices:Set<String>){
        hiddenLogos=if(choices.isEmpty())removedLogos else removedLogos+figures.values.mapNotNull{it.hash.takeIf(choices::contains)}
    }
    internal fun hidden(path:String)=figures[path]?.hash in hiddenLogos
    internal fun visibleFigures()=figures.values.filterNot{it.hash in hiddenLogos}
    internal var originalHash=""
        private set
    internal var originalPath=""
        private set
    fun sourceRange(id:String)=slices.getValue(id).let { it.firstPdf..it.lastPdf }
    private val headings=mutableListOf<ScienceHeading>()
    val outline:List<ScienceHeading> get()=headings
    var printedContents:List<ScienceHeading> = emptyList()
        private set
    var contentsPage:ScienceHeading?=null
        private set
    var unmatchedContents=0
        private set

    // Read the original OCR only during an explicit contents rebuild. The
    // current reading pages may already contain reformatted contents.
    internal fun contentsText():Sequence<String> = sequence {
        if(compact)return@sequence
        val first=contentsPage?.pdf ?: return@sequence
        var budget=512*1024
        for(p in physical){
            if(p.number<first)continue
            if(p.number-first>=28 || p.end-p.start>budget)break
            budget-=p.end-p.start
            yield(String(raw(p.start,p.end),Charsets.UTF_8))
        }
    }

    private fun atPhysicalPage(pdf:Int):ScienceHeading? {
        val source=physical.firstOrNull{it.number==pdf} ?: return null
        val (id,span)=slices.entries.firstOrNull{
            it.value.end>source.start && it.value.start<source.end
        } ?: return null
        return ScienceHeading("source",null,"Contents",id,pdf,fraction=span.fraction(source.start))
    }

    // This navigation layer never changes the OCR slices, original chapter
    // identifiers, repair revision, or the positions stored by previous builds.
    private fun loadPrinted(book:Book){
        val data=zip.contents ?: return
        if(data.optString("book")!=book.id || data.optLong("crc",-1)!=zip.navigationCRC)return
        val refs=headings.associateBy{it.id}
        val source=data.optInt("source",0)
        val original=headings.firstOrNull{it.pdf==source && it.title.contains("contents",ignoreCase=true)}
            ?: atPhysicalPage(source)
        val rows=data.getJSONArray("rows").objects()
        val mapped=rows.mapIndexed{i,row->
            val target=if(row.has("physical"))requireNotNull(atPhysicalPage(row.getInt("physical")))
                else refs.getValue(row.getString("ref"))
            val parent=row.getInt("parent")
            require(parent in -1 until i)
            val title=row.getString("title")
            require(title.isNotBlank())
            target.copy(id="print-$i",parent=if(parent<0)null else "print-$parent",
                title=title,folio=row.getString("folio"))
        }
        printedContents=ContentsHierarchy.reconcile(mapped,rows.map{it.opt("ref") as? String},headings)
        contentsPage=original
        unmatchedContents=data.optInt("missing",0)
    }

    private fun Span.fraction(offset:Int)=((offset-start).toFloat()/(end-start).coerceAtLeast(1)).coerceIn(0f,1f)

    internal fun document(book:Book):Document {
        val manifest=zip.json("manifest.json")
        require(manifest.getInt("schemaVersion")==2 && manifest.getJSONObject("book").getString("id")==book.id)
        originalHash=manifest.getString("pdfSha256")
        originalPath=manifest.getJSONObject("book").getString("originalPath")
        val images=zip.json("assets.idx")
        val boxes=zip.boxes(originalHash)
        images.keys().forEach { path ->
            val item=images.getJSONObject(path)
            val size=JSONArray().put(item.getInt("width")).put(item.getInt("height"))
            boxes?.optJSONArray(path)?.let { size.put(it) }
            dimensions.put(path,size)
            val sha=item.optString("sha256")
            if(libraryHashPattern.matches(sha)){
                figures[path]=FigureSource(path,sha,item.getInt("width"),item.getInt("height"))
            }
        }
        val nav=zip.json("navigation.json")
        val roots=mutableMapOf<String,String>()
        val offsets=mutableMapOf<String,Int>()
        val chapters=mutableListOf<Chapter>()
        val chapterForPage=mutableMapOf<String,String>()
        val entries=nav.getJSONArray("outline").objects().map { n ->
            val id=n.getString("id")
            val title=n.getString("title")
            val parent=if(n.isNull("parent"))null else n.getString("parent")
            val page=n.getString("readingPageId")
            offsets[id]=n.getInt("offset")
            val root=parent?.let { roots.getValue(it) } ?: id
            roots[id]=root
            if(parent==null) chapters.add(Chapter(id,title))
            chapterForPage.getOrPut(page){root}
            ScienceHeading(id,parent,title,page,n.getInt("pdf"))
        }
        val pages=mutableListOf<ReadingPage>()
        val units=mutableMapOf<String,UnitContent>()
        val continuations=mutableMapOf<String,List<ScienceHeading>>()
        for(row in nav.getJSONArray("readingPages").objects()) {
            val id=row.getString("id")
            val chapter=chapterForPage.getValue(id)
            val title=row.getString("title")
            val start=row.getInt("start")
            val end=row.getInt("end")
            // Bound very long sections using original page boundaries, preserving the first ID.
            val cuts=mutableListOf(start)
            if(end-start>96*1024) {
                for(p in physical) if(p.start in (start+1) until end && p.end-cuts.last()>48*1024) cuts.add(p.start)
            }
            cuts.add(end)
            val more=mutableListOf<ScienceHeading>()
            for((a,z) in cuts.zipWithNext()) {
                val first=physical.firstOrNull{it.end>a}?.number ?: row.getInt("pdf")
                val last=physical.lastOrNull{it.start<z}?.number ?: first
                val key=if(a==start) id else "$id-p$first"
                val label=if(a==start) title else "$title · PDF $first"
                slices[key]=Span(a,z,first,last)
                pages.add(ReadingPage(key,label,chapter,listOf(key)))
                units[key]=UnitContent(key,"",chapter,"","prose",null,emptyList())
                if(a!=start)more.add(ScienceHeading(key,null,label,key,first))
            }
            if(more.isNotEmpty())continuations[id]=more
        }
        val parents=entries.mapTo(hashSetOf()){it.parent}
        for(entry in entries) {
            val off=offsets.getValue(entry.id)
            val target=continuations[entry.pageId]?.lastOrNull{off>=slices.getValue(it.pageId).start}?.pageId ?: entry.pageId
            headings.add(entry.copy(pageId=target,fraction=slices.getValue(target).fraction(off)))
            if(entry.id !in parents) continuations.remove(entry.pageId)?.forEach { headings.add(it.copy(parent=entry.parent)) }
        }
        check(pages.isNotEmpty() && pages.size==slices.size && entries.all { it.pageId in slices })
        runCatching { loadPrinted(book) }
        val doc=Document(book,chapters,units,defaultQuestionMode=false,readingPages=pages,science=this,
            imagePaths=zip.orderedImages(manifest,images))
        if(compact){
            val info=zip.json("edition.json")
            check(info.getString("revision")==repairRevision(doc) && info.getInt("version")==1)
            val statuses=info.getJSONArray("pages")
            check(statuses.length()==pages.size)
            val states=mutableMapOf<String,PageResult>()
            val marks=mutableMapOf<String,List<RepairMark>>()
            pages.forEachIndexed{i,page->
                val value=statuses.getJSONArray(i)
                check(value.getString(0)==page.id)
                finalRows[page.id]=i
                states[page.id]=if(value.getBoolean(1))PageResult.EDITED else PageResult.UNCHANGED
                if(value.length()>2)marks[page.id]=RepairContents.decode(value.getString(2))
            }
            drawings.addAll(info.getJSONArray("drawings").strings())
            removedLogos=info.optJSONArray("removedLogos")?.strings()?.toSet().orEmpty()
            check(removedLogos.all{h->h !in drawings && figures.values.any{it.hash==h}})
            applyLogos(emptySet())
            doc.edits.stored=StoredEdits(repairRevision(doc),pages,states,marks){id->mapOf(id to markdown(id))}
        }
        return doc
    }

    fun pdfRange(id:String):String {
        val span=slices.getValue(id)
        return "PDF "+span.firstPdf+(if(span.firstPdf==span.lastPdf) "" else "–"+span.lastPdf)
    }

    fun image(path:String):ByteArray {
        require(path.startsWith("assets/") && dimensions.has(path))
        return zip.bytes(path)
    }

    // Work in the untouched source. A repaired page or a new boundary can
    // otherwise separate a figure from its caption or defining equation.
    internal fun figureContext(f:FigureSource,limit:Int=2550):String {
        if(limit<=0)return ""
        val index=physical.indexOfFirst{it.number==f.pdf}
        if(index<0)return ""
        val page=physical[index]
        val text=String(raw(page.start,page.end),Charsets.UTF_8)
        val offset=text.indexOf(f.path)
        if(offset<0)return ""
        if(limit>2550){
            // Use the entire containing reading section when it fits. Allocate
            // very long sections around the figure, including boundary captions.
            val byteAt=page.start+text.take(offset).toByteArray().size
            val span=slices.values.firstOrNull{byteAt in it.start until it.end}
            val start=maxOf(byteAt-42000,minOf(span?.start ?: page.start,byteAt-3000).coerceAtLeast(0))
            val end=minOf(byteAt+42000,maxOf(span?.end ?: page.end,byteAt+2300).coerceAtMost(physical.last().end))
            val before=String(raw(start,byteAt),Charsets.UTF_8)
            val after=String(raw(byteAt+f.path.toByteArray().size,end),Charsets.UTF_8)
            val budget=limit.coerceIn(2551,18000)-10
            val left=minOf(before.length,maxOf(budget/2,budget-after.length))
            return (before.takeLast(left)+" [TARGET] "+after.take(budget-left))
                .replace(Regex("<[^>]{0,450}>")){if("[TARGET]" in it.value)" [TARGET] " else " "}
                .replace(Regex("\\s+")," ").trim()
        }
        val before=if(offset<1500 && index>0){
            val prev=physical[index-1]
            String(raw(maxOf(prev.start,prev.end-5000),prev.end),Charsets.UTF_8)+"\n"
        }else ""
        val after=if(text.length-offset<750 && index+1<physical.size){
            val next=physical[index+1]
            "\n"+String(raw(next.start,minOf(next.end,next.start+2500)),Charsets.UTF_8)
        }else ""
        return ((before+text.take(offset)).takeLast(1600)+"[TARGET]"+
            (text.drop(offset+f.path.length)+after).take(900))
            .replace(Regex("<[^>]{0,450}>")){if("[TARGET]" in it.value)" [TARGET] " else " "}
            .replace(Regex("\\s+")," ").trim()
    }

    internal fun raw(start:Int,end:Int):ByteArray {
        val data=ByteArray(end-start)
        var copied=0
        for(chunk in chunks) {
            if(chunk.end<=start)continue
            if(chunk.start>=end)break
            val bytes=memory[chunk.path] ?: zip.bytes(chunk.path).also { memory.put(chunk.path,it) }
            val a=maxOf(start,chunk.start)
            val z=minOf(end,chunk.end)
            bytes.copyInto(data,a-start,a-chunk.start,z-chunk.start)
            copied+=z-a
        }
        check(copied==data.size)
        return data
    }

    fun markdown(id:String):String {
        if(compact)return String(zip.bytes("reading/"+finalRows.getValue(id)+".md"),Charsets.UTF_8)
        val span=slices.getValue(id)
        val bytes=raw(span.start,span.end)
        return buildString {
            // Omit QOCR's export header and delimiters only in the displayed text.
            for(p in physical) {
                if(p.end<=span.start)continue
                if(p.start>=span.end)break
                val a=maxOf(p.start,span.start)
                val z=minOf(p.end,span.end)
                if(z<=a)continue
                val body=String(bytes,a-span.start,z-a,Charsets.UTF_8).trim('\r','\n')
                if(body.isBlank())continue
                if(isNotEmpty())append("\n\n")
                append(body)
            }
        }.ifBlank { "_"+pdfRange(id)+" · No OCR text on this page._" }
    }
}
