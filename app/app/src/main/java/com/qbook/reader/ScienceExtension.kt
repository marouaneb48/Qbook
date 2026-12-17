package com.qbook.reader

import android.content.res.AssetManager
import java.io.DataInputStream
import java.util.zip.InflaterInputStream
import org.json.JSONObject

/** The signed table authenticates each individual range. No need to read a
 * hundred megabytes of covers and navigation data on every app launch. */
internal class ScienceExtension private constructor(val path:String,val size:Long,val rows:Map<String,Entry>){
    // An untouched new book has no separate state file. The signed entry is
    // its complete baseline until the first repair, layout or drawing edit.
    val baseline by lazy{rows.mapValues{(_,row)->
        val s=row.stamp
        LibraryRecord(PackageRef(s.id,s.digest,s.size,false),EMPTY_STATE,s.digest)
    }}
    class Range(val start:Int,val count:Int,private val digest:String){
        fun checked(data:ByteArray):ByteArray {
            check(data.size==count && data.libraryDigest()==digest){"A cover or navigation index failed verification."}
            return data
        }
    }
    class Entry(val stamp:PackageStamp,val book:Book,val cover:Range,val index:Range){
        fun metadata()=book.json().put("science",true)
    }
    fun bytes(tree:LibraryTree,range:Range)=range.checked(tree.read(path,size,range.start,range.count))
    fun index(tree:LibraryTree,id:String):JSONObject=decode(bytes(tree,rows.getValue(id).index))
    companion object{
        val EMPTY_STATE="0".repeat(64)
        private val empty=ScienceExtension("",0,emptyMap())
        @Volatile private var instance:ScienceExtension?=null
        fun get(assets:AssetManager)=instance ?: synchronized(this){
            instance ?: (if("extension.bin" in assets.list("library").orEmpty())
                assets.open("library/extension.bin").use{parse(it.boundedBytes(8388608))}
            else empty).also{instance=it}
        }
        fun decode(data:ByteArray):JSONObject {
            val raw=InflaterInputStream(data.inputStream()).use{it.boundedBytes(16*1024*1024)}
            return JSONObject(String(raw,Charsets.UTF_8))
        }
        fun parse(bytes:ByteArray):ScienceExtension {
            val rows=linkedMapOf<String,Entry>()
            var start=bytes.size
            DataInputStream(bytes.inputStream()).use{input->
                fun string(n:Int):String {
                    require(n in 0..65536)
                    return String(ByteArray(n).also{input.readFully(it)},Charsets.UTF_8)
                }
                fun field()=string(input.readInt())
                fun range():Range{
                    val n=input.readInt()
                    val digest=string(64)
                    require(n in 1..8388608 && libraryHashPattern.matches(digest))
                    return Range(start,n,digest).also{start=Math.addExact(start,n)}
                }
                require(string(8)=="QBOOK51\n")
                val count=input.readInt()
                require(count in 1..20000)
                repeat(count){
                    val id=string(32)
                    val stamp=PackageStamp(id,input.readInt().toLong(),string(64))
                    val title=field()
                    val author=field()
                    val series=field()
                    val chapters=input.readInt()
                    require(chapters>0 && title.isNotBlank())
                    val book=Book(id,title,author,"Qbook",added=0L,chapterCount=chapters,series=series)
                    check(rows.put(id,Entry(stamp,book,range(),range()))==null)
                }
                require(input.read()==-1)
            }
            return ScienceExtension("library-"+bytes.libraryDigest()+".qindex",start.toLong(),rows)
        }
    }
}
