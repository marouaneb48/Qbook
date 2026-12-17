package com.qbook.reader

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

// Before finalization a reader's explicit choice wins
// over automatic PDF selection, including on subsequent bulk runs.
internal enum class FigureChoice(val detail:String){
    AUTO(""),DRAWING("user-drawing"),ORIGINAL("user-original");
    companion object{
        fun read(detail:String?)=entries.firstOrNull{it.detail==detail} ?: AUTO
    }
}

internal fun figureState(row:Pair<String,String>?,pdf:Boolean):String?{
    if(row?.first=="native")when(FigureChoice.read(row.second)){
        FigureChoice.DRAWING->return "native"
        FigureChoice.ORIGINAL->return "keep"
        FigureChoice.AUTO->Unit
    }
    return if(pdf)"pdf" else row?.first
}

internal data class FigureIndex(val total:Int,val pdf:Int,val native:Int,val kept:Int,val failed:Int,
                               val enabled:Boolean,val issues:List<String> = emptyList()){
    val done get()=pdf+native+kept
    val remaining get()=total-done
    val summary get()="$native drawn · $pdf PDF · $kept original · $failed unfinished"
}

// Separate database. No migrations or writes to the original packages, edits,
// layouts, bookmarks or repair counters. Only fetch geometry for mounted images.
internal class FigureStore private constructor(private val app:Context):SQLiteOpenHelper(app,"figures-v1.db",null,1) {
    companion object {
        @Volatile private var instance:FigureStore?=null
        fun get(context:Context)=instance ?: synchronized(this){
            instance ?: FigureStore(context.applicationContext).also{instance=it}
        }
    }
    val updates=MutableStateFlow(0L)
    private val prefs=app.getSharedPreferences("figure-view",Context.MODE_PRIVATE)
    private val vectors=object:android.util.LruCache<String,Set<String>>(5){}
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE figures(book TEXT,rev TEXT,asset TEXT,state TEXT NOT NULL,detail TEXT NOT NULL,data BLOB,PRIMARY KEY(book,rev,asset)) WITHOUT ROWID")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown figure schema")
    fun enabled(book:String)=prefs.getBoolean(book,true)
    fun enable(book:String,on:Boolean){
        prefs.edit().putBoolean(book,on).apply()
        updates.update{it+1}
    }

    // Only the desktop packer's signed assets are eligible. No SVG supplied
    // by the network or by a book can enter this route.
    fun pdf(doc:Document):Set<String>{
        val science=doc.science ?: return emptySet()
        val key=doc.book.id
        if(!key.matches(Regex("[a-f0-9]{32}")))return emptySet()
        val cacheKey=key+science.originalHash
        vectors.get(cacheKey)?.let{return it}
        return runCatching {
            val obj=app.assets.open("figures/$key.json").bufferedReader().use{JSONObject(it.readText())}
            require(obj.getString("pdf")==science.originalHash)
            val paths=obj.getJSONObject("assets")
            science.figures.values.filter{paths.optString(it.path)==it.hash}.mapTo(hashSetOf()){it.hash}
        }.getOrDefault(emptySet()).also{vectors.put(cacheKey,it)}
    }
    private fun args(doc:Document)=arrayOf(doc.book.id,requireNotNull(doc.science).originalHash)
    fun states(doc:Document):Map<String,Pair<String,String>> {
        val result=hashMapOf<String,Pair<String,String>>()
        readableDatabase.rawQuery("SELECT asset,state,detail FROM figures WHERE book=? AND rev=?",args(doc)).use{c->
            while(c.moveToNext())result[c.getString(0)]=c.getString(1) to c.getString(2)
        }
        return result
    }
    fun index(doc:Document):FigureIndex{
        val states=states(doc)
        val vectors=pdf(doc)
        val images=requireNotNull(doc.science).visibleFigures().distinctBy{it.hash}
        var drawn=0;var kept=0;var exact=0
        val issues=mutableListOf<String>()
        for(f in images){
            val row=states[f.hash]
            when(figureState(row,f.hash in vectors)){
                null -> continue
                "pdf" -> exact++
                "native" -> drawn++
                "keep" -> kept++
                else -> issues+="PDF "+f.pdf+" · "+row?.second.orEmpty()
            }
        }
        return FigureIndex(images.size,exact,drawn,kept,issues.size,enabled(doc.book.id),issues)
    }
    fun save(doc:Document,f:FigureSource,status:String,detail:String="",data:String?=null){
        require(status in setOf("sending","failed","keep","native") && (status=="native")== (data!=null))
        require(doc.science?.figures?.get(f.path)==f)
        val row=ContentValues().apply{
            put("book",doc.book.id);put("rev",requireNotNull(doc.science).originalHash)
            put("asset",f.hash);put("state",status);put("detail",detail.take(180))
            if(data!=null){
                val buffer=ByteArrayOutputStream()
                GZIPOutputStream(buffer).use{it.write(data.toByteArray())}
                put("data",buffer.toByteArray())
            }
        }
        writableDatabase.replaceOrThrow("figures",null,row)
        PortableLibrary.changed(doc.book.id)
    }
    fun choice(doc:Document,f:FigureSource):FigureChoice {
        readableDatabase.rawQuery("SELECT detail FROM figures WHERE book=? AND rev=? AND asset=? AND state='native'",
            args(doc)+f.hash).use{c->
            return if(c.moveToFirst())FigureChoice.read(c.getString(0)) else FigureChoice.AUTO
        }
    }
    fun replace(doc:Document,f:FigureSource,scene:String){
        // Only the already validated Kotlin preview reaches this write. No
        // WebView bridge can send a scene or request a persistent change.
        val parsed=JSONObject(scene)
        require(parsed.getInt("w")==f.w && parsed.getInt("h")==f.h && scene.toByteArray().size<=SvgFigure.MAX_SCENE_BYTES)
        when(parsed.getInt("v")){
            1 -> require(parsed.getJSONArray("items").length() in 1..220)
            2 -> require(parsed.getString("svg").startsWith("<svg "))
            else -> error("Unknown figure format")
        }
        save(doc,f,"native",FigureChoice.DRAWING.detail,scene)
        enable(doc.book.id,true)
    }
    fun useDrawing(doc:Document,f:FigureSource,use:Boolean){
        require(doc.science?.figures?.get(f.path)==f)
        val detail=if(use)FigureChoice.DRAWING else FigureChoice.ORIGINAL
        val values=ContentValues().apply{put("detail",detail.detail)}
        check(writableDatabase.update("figures",values,
            "book=? AND rev=? AND asset=? AND state='native' AND data IS NOT NULL AND detail IN (?,?)",
            args(doc)+arrayOf(f.hash,FigureChoice.DRAWING.detail,FigureChoice.ORIGINAL.detail))==1)
        PortableLibrary.changed(doc.book.id)
        if(use)enable(doc.book.id,true) else updates.update{it+1}
    }
    fun scene(doc:Document,path:String):String? {
        val f=doc.science?.figures?.get(path) ?: return null
        if(doc.science.compact)return doc.science.finalScene(path)?.let{JSONObject(it).put("finalized",true).toString()}
        if(!enabled(doc.book.id))return null
        readableDatabase.rawQuery("SELECT detail,data FROM figures WHERE book=? AND rev=? AND asset=? AND state='native'",args(doc)+f.hash).use{c->
            val row=if(c.moveToFirst())"native" to c.getString(0) else null
            when(figureState(row,f.hash in pdf(doc))){
                "pdf" -> return """{"pdf":"${f.hash}"}"""
                "native" -> Unit
                else -> return null
            }
            return GZIPInputStream(c.getBlob(1).inputStream()).use{input->
                val buf=ByteArray(SvgFigure.MAX_SCENE_BYTES+1)
                var n=0
                while(n<buf.size){
                    val k=input.read(buf,n,buf.size-n)
                    if(k<0)break
                    n+=k
                }
                check(n<buf.size)
                String(buf,0,n,Charsets.UTF_8)
            }
        }
    }
    fun retireFigures(edition:Document){
        check(edition.science?.compact==true)
        writableDatabase.delete("figures","book=? AND rev=?",args(edition))
        PortableLibrary.changed(edition.book.id)
        updates.update{it+1}
    }
}
