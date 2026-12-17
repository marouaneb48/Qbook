package com.qbook.reader

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.os.ParcelFileDescriptor
import android.system.Os
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.security.MessageDigest
import java.util.UUID

internal val libraryHashPattern=Regex("[0-9a-f]{64}")
internal val libraryIdPattern=Regex("[0-9a-f]{32}")
internal fun ByteArray.libraryDigest()=MessageDigest.getInstance("SHA-256").digest(this).hexDigest()
internal fun InputStream.libraryDigest():String{
    val digest=MessageDigest.getInstance("SHA-256")
    val buffer=ByteArray(131072)
    while(true){
        val n=read(buffer)
        if(n<0)break
        digest.update(buffer,0,n)
    }
    return digest.digest().hexDigest()
}

// Local volumes only. Access is confined to the tree selected in the system
// picker. Child IDs come from fixed names and validated IDs, never a path
// embedded in a book. No directory enumeration is required to read a book.
internal class LibraryTree(private val resolver:ContentResolver,val uri:Uri):Closeable{
    private val root=DocumentsContract.getTreeDocumentId(uri)
    init{
        require(uri.scheme=="content" && uri.authority=="com.android.externalstorage.documents" &&
            DocumentsContract.isTreeUri(uri) && root.substringAfter(':').isNotBlank() &&
            root.substringAfter(':').substringAfterLast('/').equals("Qbook",true)){
            "Choose a local folder named Qbook, for example Documents/Qbook."
        }
    }
    private fun child(path:String):Uri{
        require(path.isEmpty() || path.split('/').all{it.matches(Regex("[a-zA-Z0-9][a-zA-Z0-9._-]{0,201}"))})
        return DocumentsContract.buildDocumentUriUsingTree(uri,if(path.isEmpty())root else "$root/$path")
    }
    fun names(dir:String=""):Set<String>{
        val children=DocumentsContract.buildChildDocumentsUriUsingTree(uri,DocumentsContract.getDocumentId(child(dir)))
        val names=mutableSetOf<String>()
        checkNotNull(resolver.query(children,arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)).use{
            while(it.moveToNext())names+=it.getString(0)
        }
        return names
    }
    fun prepare(){
        val present=names()
        for(name in listOf("Books","State"))if(name !in present){
            val made=DocumentsContract.createDocument(resolver,child(""),DocumentsContract.Document.MIME_TYPE_DIR,name)
            check(made==child(name)){"Could not create the Qbook folders."}
        }
    }
    fun open(path:String)=checkNotNull(resolver.openInputStream(child(path)))
    fun hash(path:String)=open(path).use{it.libraryDigest()}
    fun bytes(path:String,max:Int,sha:String):ByteArray{
        val value=open(path).use{it.boundedBytes(max)}
        check(value.libraryDigest()==sha){"A library file failed verification. The current library was kept."}
        return value
    }
    fun size(path:String):Long?=try{
        resolver.query(child(path),arrayOf(DocumentsContract.Document.COLUMN_SIZE),null,null,null)
            ?.use{if(it.moveToFirst())it.getLong(0) else null}
    }catch(_:FileNotFoundException){null}

    // Files are immutable. Publish a verified sibling by rename, and only
    // then allow the catalogue to reference it. Reuse an interrupted copy.
    private val known=mutableMapOf<String,MutableSet<String>>()
    @Synchronized fun publish(path:String,length:Long,sha:String,source:()->InputStream){
        require(libraryHashPattern.matches(sha) && length>=0)
        val dir=path.substringBeforeLast('/',"")
        val name=path.substringAfterLast('/')
        // Android's external-storage provider may reject a query for a
        // non-existent child before it even reaches the cursor. List a
        // destination once when writing, never on a cold library open.
        val present=known.getOrPut(dir){names(dir).toMutableSet()}
        if(name in present){
            check(size(path)==length && hash(path)==sha){"A file with this name already exists and differs."}
            return
        }
        val dest=child(path)
        val stage=checkNotNull(DocumentsContract.createDocument(resolver,child(dir),"application/octet-stream",
            "writing-"+UUID.randomUUID()+".partial"))
        var published=false
        try{
            ParcelFileDescriptor.AutoCloseOutputStream(checkNotNull(resolver.openFileDescriptor(stage,"w"))).use{out->
                source().use{input->check(input.copyTo(out,131072)==length)}
                out.fd.sync()
            }
            check(checkNotNull(resolver.openInputStream(stage)).use{it.libraryDigest()}==sha){"Copy verification failed."}
            val actual=DocumentsContract.renameDocument(resolver,stage,name)
            published=true
            check(actual==dest && size(path)==length){"Could not publish the verified file."}
            present+=name
        }finally{
            if(!published)runCatching{DocumentsContract.deleteDocument(resolver,stage)}
        }
    }
    fun publish(path:String,bytes:ByteArray)=publish(path,bytes.size.toLong(),bytes.libraryDigest()){bytes.inputStream()}
    @Synchronized fun retire(path:String,sha:String){
        require(path.contains(sha) && libraryHashPattern.matches(sha))
        descriptors.remove(path)?.close()
        if(size(path)!=null && hash(path)==sha){
            check(DocumentsContract.deleteDocument(resolver,child(path)))
            known[path.substringBeforeLast('/',"")]?.remove(path.substringAfterLast('/'))
        }
    }
    private val descriptors=LinkedHashMap<String,ParcelFileDescriptor>(4,.75f,true)
    @Synchronized fun read(path:String,size:Long,start:Int,count:Int):ByteArray{
        require(start>=0 && count in 0..8*1024*1024 && start.toLong()+count<=size)
        val fd=descriptors.getOrPut(path){
            if(descriptors.size>=4)descriptors.remove(descriptors.keys.first())?.close()
            checkNotNull(resolver.openFileDescriptor(child(path),"r"))
        }
        try{
            check(fd.statSize==size){"The book file has changed."}
            val bytes=ByteArray(count)
            var cursor=0
            while(cursor<count){
                val read=Os.pread(fd.fileDescriptor,bytes,cursor,count-cursor,start.toLong()+cursor)
                if(read<=0)throw EOFException()
                cursor+=read
            }
            return bytes
        }catch(e:Exception){
            descriptors.remove(path)?.close()
            throw e
        }
    }
    @Synchronized override fun close(){
        descriptors.values.forEach{it.close()}
        descriptors.clear()
    }
}

internal fun InputStream.boundedBytes(limit:Int):ByteArray{
    val buffer=ByteArray(16384)
    val result=ByteArrayOutputStream()
    while(true){
        val count=read(buffer)
        if(count<0)break
        require(result.size()<=limit-count){"Library record too large."}
        result.write(buffer,0,count)
    }
    return result.toByteArray()
}

internal data class PackageRef(val id:String,val sha:String,val bytes:Long,val compact:Boolean){
    init{require(libraryIdPattern.matches(id) && libraryHashPattern.matches(sha) && bytes in 1..Int.MAX_VALUE.toLong())}
    val path get()="Books/$id-$sha.qbook"
}
internal class FolderBook(val tree:LibraryTree,val ref:PackageRef,val extension:ScienceExtension?=null){
    fun archive(assets:android.content.res.AssetManager):SampleZip {
        val source=extension ?: return SampleZip.bundled(assets,ref.id).external(this)
        return SampleZip.extended(source.index(tree,ref.id),::read).external(this)
    }
    fun read(at:Int,count:Int)=tree.read(ref.path,ref.bytes,at,count)
    val index by lazy{compactIndex(ref.bytes.toInt(),::read)}
}

// Qbook's own compact writer emits non-ZIP64, single-volume ZIPs. Its
// offsets differ from the signed source index. Read the central directory
// once, never inflate an entire book or reopen a filesystem path via /proc.
internal fun compactIndex(length:Int,read:(Int,Int)->ByteArray):JSONObject{
    fun ByteArray.u16(i:Int)=(this[i].toInt() and 255) or ((this[i+1].toInt() and 255) shl 8)
    fun ByteArray.u32(i:Int)=u16(i).toLong()+(u16(i+2).toLong() shl 16)
    val tail=read(length-22,22)
    require(tail.u32(0)==0x06054b50L && tail.u32(4)==0L && tail.u16(20)==0)
    val count=tail.u16(10)
    val start=tail.u32(16).toInt()
    val size=tail.u32(12).toInt()
    require(count in 1..50000 && count==tail.u16(8) && start>0 && size in 1..8*1024*1024 && start==length-22-size)
    val bytes=read(start,size)
    val index=JSONObject()
    var i=0
    repeat(count){
        require(bytes.u32(i)==0x02014b50L && bytes.u16(i+8) and 1==0)
        val n=bytes.u16(i+28)
        require(n in 1..1024)
        val name=String(bytes,i+46,n,Charsets.UTF_8)
        val header=bytes.u32(i+42).toInt()
        val packed=bytes.u32(i+20).toInt()
        val expanded=bytes.u32(i+24).toInt()
        val method=bytes.u16(i+10)
        require(!index.has(name) && header in 0..start-30 && packed in 0..8388608 &&
            expanded in 0..8388608 && method in listOf(0,8))
        val local=read(header,30)
        require(local.u32(0)==0x04034b50L && local.u16(8)==method && local.u16(26)==n)
        val data=header+30+n+local.u16(28)
        require(data in 0..start-packed)
        index.put(name,JSONArray(listOf(data,packed,expanded,method,bytes.u32(i+16))))
        i+=46+n+bytes.u16(i+30)+bytes.u16(i+32)
    }
    require(i==size && index.has("edition.json"))
    return index
}
