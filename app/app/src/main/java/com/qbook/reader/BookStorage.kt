package com.qbook.reader

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

internal enum class StorageFamily(val title:String){
    TEXT("Original OCR"), IMAGES("Original figures"), EDITS("Repaired OCR"), DRAWINGS("Redrawn figures"),
    CONTENTS("Table of contents"), ORGANIZATION("Page organization"), COVER("Covers"),
    VECTORS("PDF vector figures"), INDEX("Indexes & metadata"), READING("Reading position & bookmarks"),
    MONITOR("Repair history & diagnostics"), PARTS("Unfinished work"), OTHER("Other book files")
}

internal data class StoragePart(val family:StorageFamily,val name:String,val bytes:Long,
                                val count:Long,val added:Boolean)
internal data class StorageGroup(val family:StorageFamily,val title:String,val parts:List<StoragePart>){
    val bytes=parts.sumOf{it.bytes}
}
internal data class StorageReport(val science:Boolean,val parts:List<StoragePart>,val unavailable:List<String>){
    val bytes=parts.sumOf{it.bytes}
    val added=parts.filter{it.added}.sumOf{it.bytes}
    val original=bytes-added
    val groups=StorageFamily.entries.mapNotNull{family->
        val details=parts.filter{it.family==family}.sortedByDescending{it.bytes}
        val showEmpty=family in listOf(StorageFamily.EDITS,StorageFamily.DRAWINGS,StorageFamily.CONTENTS,
            StorageFamily.IMAGES,StorageFamily.ORGANIZATION,StorageFamily.TEXT)
        if(details.isEmpty() && !showEmpty)return@mapNotNull null
        val title=when{
            !science && family==StorageFamily.TEXT->"Original text"
            !science && family==StorageFamily.EDITS->"Repaired text"
            else->family.title
        }
        StorageGroup(family,title,details)
    }.sortedByDescending{it.bytes}
}

internal fun storageSize(bytes:Long):String{
    require(bytes>=0)
    if(bytes<1000)return "$bytes B"
    var n=bytes.toDouble()
    var i=0
    val units=listOf("B","KB","MB","GB","TB")
    while(n>=999.995 && i<units.lastIndex){i++;n/=1000}
    return String.format(Locale.US,"%.2f %s",n,units[i])
}

internal class StorageTally(private val science:Boolean){
    private data class Key(val family:StorageFamily,val name:String,val added:Boolean)
    private val values=linkedMapOf<Key,StoragePart>()
    private val unavailable=mutableListOf<String>()
    fun record(family:StorageFamily,name:String,bytes:Long,count:Long=1,added:Boolean=false){
        require(bytes>=0 && count>=0)
        if(count==0L && bytes==0L)return
        val key=Key(family,name,added)
        val old=values[key]
        values[key]=StoragePart(family,name,bytes+(old?.bytes ?: 0L),count+(old?.count ?: 0L),added)
    }
    fun report()=StorageReport(science,values.values.toList(),unavailable.toList())

    // A failed source must never appear as an empty book or a complete total.
    fun measure(label:String,block:StorageTally.()->Unit){
        val part=StorageTally(science)
        try{
            part.block()
            part.values.values.forEach{record(it.family,it.name,it.bytes,it.count,it.added)}
        }catch(e:Exception){
            if(e is kotlinx.coroutines.CancellationException)throw e
            unavailable+=label
        }
    }

    // Index fields are [offset, packed bytes, unpacked bytes, method, CRC].
    // The science package is a STORED asset inside the APK. Its inner ZIP
    // headers and directory consume space in addition to the indexed data.
    fun packageParts(seek:JSONObject,size:Long){
        var packed=0L
        for(path in seek.keys()){
            val fields=seek.getJSONArray(path)
            val bytes=fields.getLong(1)
            require(bytes in 0..size && fields.getLong(0) in 0..(size-bytes))
            require(packed<=size-bytes)
            packed+=bytes
            when{
                path.startsWith("assets/")->record(StorageFamily.IMAGES,"Packaged illustrations",bytes)
                path.endsWith(".md") || path.startsWith("text/")->record(StorageFamily.TEXT,"Compressed text blocks",bytes)
                path=="navigation.json"->record(StorageFamily.CONTENTS,"Chapters & reading pages",bytes)
                path=="pages.idx"->record(StorageFamily.INDEX,"PDF page mapping",bytes)
                path=="assets.idx"->record(StorageFamily.INDEX,"Image index",bytes)
                path=="manifest.json"->record(StorageFamily.INDEX,"Package manifest",bytes)
                else->record(StorageFamily.OTHER,"Other package entries",bytes)
            }
        }
        record(StorageFamily.INDEX,"Package headers & directory",size-packed)
    }

    fun bundled(apk:ZipFile,book:Book,row:JSONObject,local:File?=null,portable:FolderBook?=null){
        fun entry(path:String)=apk.getEntry("assets/$path")
        fun json(path:String)=apk.getInputStream(requireNotNull(entry(path))).bufferedReader().use{JSONObject(it.readText())}
        fun asset(path:String,family:StorageFamily,name:String,required:Boolean=false){
            val file=entry(path)
            if(file!=null)record(family,name,file.compressedSize)
            else require(!required)
        }
        row.optString("thumbnail").takeIf{it.isNotBlank() && it!="null"}?.let{
            asset(it,StorageFamily.COVER,"Library thumbnail",true)
        }
        if(!science){
            asset("books/"+row.getString("asset"),StorageFamily.OTHER,"Bundled archive",true)
            return
        }
        val id=book.id
        val pkg=entry("packages/$id.qbook")
        if(pkg!=null){
            require(pkg.method==ZipEntry.STORED)
            packageParts(json("seek/$id.json"),pkg.compressedSize)
            if(local?.isFile==true)record(StorageFamily.OTHER,"Separate library copy",local.length(),added=true)
        }else if(portable!=null){
            val ref=portable.ref
            check(portable.tree.size(ref.path)==ref.bytes)
            if(ref.compact)compact(portable.index.let{idx->idx.keys().asSequence().map{it to idx.getJSONArray(it).getLong(1)}},ref.bytes)
            else packageParts(portable.extension?.index(portable.tree,id)?.getJSONObject("seek") ?: json("seek/$id.json"),ref.bytes)
            if(local?.isFile==true)record(StorageFamily.OTHER,"Separate library copy",local.length(),added=true)
        }else{
            val stored=checkNotNull(local)
            ZipFile(stored).use{archive->
                if(archive.getEntry("edition.json")==null)packageParts(json("seek/$id.json"),stored.length())
                else compact(archive,stored.length())
            }
        }
        portable?.extension?.rows?.get(id)?.let{entry->
            record(StorageFamily.COVER,"Library thumbnail",entry.cover.count.toLong())
            record(StorageFamily.INDEX,"Seek, contents and figure indexes",entry.index.count.toLong())
            return
        }
        asset("seek/$id.json",StorageFamily.INDEX,"Random access index",true)
        asset("layout/$id.json",StorageFamily.INDEX,"Figure placement")
        asset("gallery/$id.json",StorageFamily.INDEX,"Gallery order")
        asset("contents/$id.json",StorageFamily.CONTENTS,"Printed contents")
        val figures="figures/$id.json"
        if(entry(figures)!=null){
            asset(figures,StorageFamily.INDEX,"PDF figure index")
            val paths=json(figures).getJSONObject("assets")
            val hashes=paths.keys().asSequence().map{paths.getString(it)}.toSet()
            for(hash in hashes){
                require(hash.matches(Regex("[a-f0-9]{64}")))
                asset("figures/$hash.svg",StorageFamily.VECTORS,"Bundled SVGs",true)
            }
        }
    }

    fun compact(archive:ZipFile,size:Long)=compact(archive.entries().asSequence().map{it.name to it.compressedSize},size)
    private fun compact(entries:Sequence<Pair<String,Long>>,size:Long){
        var accounted=0L
        for((name,bytes) in entries){
            accounted+=bytes
            when{
                name.startsWith("reading/")->record(StorageFamily.EDITS,"Final reading pages",bytes,added=true)
                name.startsWith("drawings/")->record(StorageFamily.DRAWINGS,"Active drawings",bytes,added=true)
                name.startsWith("assets/")->record(StorageFamily.IMAGES,"Retained originals",bytes)
                name=="navigation.json"->record(StorageFamily.CONTENTS,"Chapters & reading pages",bytes)
                else->record(StorageFamily.INDEX,"Final edition metadata",bytes)
            }
        }
        record(StorageFamily.INDEX,"Package headers & directory",size-accounted)
    }

    private fun files(root:File,visit:(File)->Unit){
        if(!root.exists())return
        require(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        root.walkTopDown().onEnter{!Files.isSymbolicLink(it.toPath())}
            .onFail{_,error->throw error}.forEach{
                if(it.isFile && !Files.isSymbolicLink(it.toPath()))visit(it)
            }
    }
    fun installed(root:File,book:Book,required:Boolean){
        if(required)require(root.isDirectory)
        files(root){file->
            val path=file.relativeTo(root).invariantSeparatorsPath
            val ext=file.extension.lowercase()
            val n=file.length()
            when{
                path==book.cover->record(StorageFamily.COVER,"Cover image",n)
                path=="navigation.json" || ext=="ncx" || file.name.lowercase() in setOf("nav.xhtml","toc.xhtml")->
                    record(StorageFamily.CONTENTS,"Navigation files",n)
                path=="book.json"->record(StorageFamily.TEXT,"Book text & embedded structure",n)
                ext in images->record(StorageFamily.IMAGES,"Image files",n)
                ext in textFiles->record(StorageFamily.TEXT,"Text & chapter files",n)
                ext in metadata->record(StorageFamily.INDEX,"Book metadata",n)
                else->record(StorageFamily.OTHER,"Other local files",n)
            }
        }
    }
    fun history(dir:File){
        files(dir){file->
            val n=file.length()
            when(file.extension){
                "parts"->record(StorageFamily.PARTS,"Saved page fragments",n,added=true)
                "decision"->record(StorageFamily.MONITOR,"Organization decisions",n,added=true)
                "err"->record(StorageFamily.MONITOR,"Failure details",n,added=true)
                "tmp"->record(StorageFamily.PARTS,"Temporary files",n,added=true)
                else->record(StorageFamily.MONITOR,"Repair summaries",n,added=true)
            }
        }
    }
    private companion object{
        val images=setOf("jpg","jpeg","avif","png","gif","svg","webp","bmp","apng")
        val textFiles=setOf("md","txt","htm","html","xhtml")
        val metadata=setOf("xml","opf","idx","json")
    }
}
