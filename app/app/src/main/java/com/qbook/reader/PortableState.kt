package com.qbook.reader

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.*

private class StateTable(val name:String,val columns:String,val types:String,val order:String){
    val keys=columns.split(',')
    init{require(keys.size==types.length)}
    fun source(db:SQLiteDatabase,id:String):Cursor=db.rawQuery(
        "SELECT $columns FROM $name WHERE book=? ORDER BY $order",arrayOf(id))
}

// Fixed schema, typed fields and bound identifiers. Never open a database,
// execute SQL or follow a pathname supplied by an external storage provider.
private val stateTables=listOf(
    StateTable("books","rev,total,done,skipped","siii","rev"),
    StateTable("pages","rev,page,result,body,outline","sssbs","rev,page"),
    StateTable("layouts","rev,active,previous","sbb","rev"),
    StateTable("figures","rev,asset,state,detail,data","ssssb","rev,asset")
)
internal class StateDatabases(val pages:SQLiteDatabase,val figures:SQLiteDatabase){
    fun db(table:Int)=if(table==3)figures else pages
    fun <T> transaction(action:()->T):T{
        pages.beginTransaction()
        try{
            figures.beginTransaction()
            try{
                val result=action()
                figures.setTransactionSuccessful()
                pages.setTransactionSuccessful()
                return result
            }finally{figures.endTransaction()}
        }finally{pages.endTransaction()}
    }
    fun clear(id:String){
        stateTables.forEachIndexed{i,t->db(i).delete(t.name,"book=?",arrayOf(id))}
    }
    companion object{
        fun open(app:Context)=StateDatabases(BookRepairs.get(app).writableDatabase,FigureStore.get(app).writableDatabase)
        fun <T> scratch(app:Context,block:(StateDatabases)->T):T=SQLiteDatabase.create(null).use{p->
            SQLiteDatabase.create(null).use{f->
                BookRepairs.get(app).onCreate(p)
                FigureStore.get(app).onCreate(f)
                block(StateDatabases(p,f))
            }
        }
    }
}

internal const val STATE_LIMIT=48*1024*1024
private fun DataOutputStream.field(data:ByteArray?){
    require(data==null || data.size<=16*1024*1024)
    writeInt(data?.size ?: -1)
    if(data!=null)write(data)
}
private fun DataInputStream.field():ByteArray?{
    val length=readInt()
    if(length==-1)return null
    require(length in 0..16*1024*1024)
    return ByteArray(length).also{readFully(it)}
}
internal fun manualFile(app:Context,id:String):AtomicFile{
    require(id.matches(Regex("[0-9a-f]{32}")))
    return AtomicFile(File(app.filesDir,"page-edits/$id.json"))
}
internal fun manualBytes(app:Context,id:String):ByteArray?{
    val file=manualFile(app,id)
    return try{file.openRead().use{it.boundedBytes(16*1024*1024)}}catch(e:FileNotFoundException){
        check(!file.baseFile.exists())
        null
    }
}
internal fun writeManual(app:Context,id:String,bytes:ByteArray){
    val file=manualFile(app,id)
    val existing=manualBytes(app,id)
    if(existing!=null){check(existing.contentEquals(bytes));return}
    val stream=file.startWrite()
    try{stream.write(bytes);file.finishWrite(stream)}catch(e:Exception){file.failWrite(stream);throw e}
}

// BLOBs remain byte-for-byte identical, including active and Undo outlines,
// figure choices and the compressed Markdown. One title at a time.
internal object BookState {
    fun empty(id:String):ByteArray {
        val buf=ByteArrayOutputStream()
        DataOutputStream(buf).use{out->
            out.writeUTF("QBOOK-STATE-1")
            out.writeUTF(id)
            out.field(null)
            repeat(stateTables.size){out.writeInt(0)}
        }
        return buf.toByteArray()
    }
    fun encode(db:StateDatabases,id:String,manual:ByteArray?):ByteArray{
        val buf=ByteArrayOutputStream()
        DataOutputStream(buf).use{out->
            out.writeUTF("QBOOK-STATE-1")
            out.writeUTF(id)
            out.field(manual)
            for((i,t) in stateTables.withIndex()){
                db.db(i).let{sql->t.source(sql,id).use{c->
                    out.writeInt(c.count)
                    while(c.moveToNext()){
                        for((k,kind) in t.types.withIndex()){
                            when(kind){
                                'i'->out.writeInt(c.getInt(k))
                                'b'->out.field(if(c.isNull(k))null else c.getBlob(k))
                                's'->out.field(if(c.isNull(k))null else c.getString(k).toByteArray())
                            }
                        }
                        require(buf.size()<=STATE_LIMIT){"A book's saved data exceeds the portable record limit."}
                    }
                }}
            }
        }
        return buf.toByteArray()
    }
    fun restore(data:ByteArray,db:StateDatabases,id:String):ByteArray?{
        require(data.size<=STATE_LIMIT)
        DataInputStream(data.inputStream()).use{input->
            require(input.readUTF()=="QBOOK-STATE-1" && input.readUTF()==id)
            val manual=input.field()
            if(manual!=null)JSONObject(String(manual,Charsets.UTF_8))
            for((i,t) in stateTables.withIndex()){
                val count=input.readInt()
                require(count in 0..(if(i==0 || i==2)1 else 100000))
                repeat(count){
                    val values=ContentValues().apply{put("book",id)}
                    for((k,key) in t.keys.withIndex()){
                        if(t.types[k]=='i')values.put(key,input.readInt())
                        else {
                            val bytes=input.field()
                            if(bytes==null)values.putNull(key)
                            else if(t.types[k]=='b')values.put(key,bytes)
                            else values.put(key,String(bytes,Charsets.UTF_8))
                        }
                    }
                    require(libraryHashPattern.matches(values.getAsString("rev")))
                    when(i){
                        0->RepairCount(values.getAsInteger("total"),values.getAsInteger("done"),values.getAsInteger("skipped"))
                        1->{
                            val result=PageResult.valueOf(values.getAsString("result"))
                            require((result==PageResult.EDITED)==(values.getAsByteArray("body")!=null))
                            values.getAsString("outline")?.let{RepairContents.decode(it)}
                        }
                        2->{
                            LayoutPlan.decode(values.getAsByteArray("active"))
                            values.getAsByteArray("previous")?.let{LayoutPlan.decode(it)}
                        }
                        3->{
                            require(libraryHashPattern.matches(values.getAsString("asset")))
                            val state=values.getAsString("state")
                            require(state in setOf("sending","failed","keep","native"))
                            require((state=="native")== (values.getAsByteArray("data")!=null))
                        }
                    }
                    db.db(i).insertOrThrow(t.name,null,values)
                }
            }
            require(input.read()==-1)
            return manual
        }
    }
    fun verify(data:ByteArray,test:StateDatabases,id:String){
        test.transaction{
            val manual=restore(data,test,id)
            check(encode(test,id,manual).contentEquals(data)){"Saved data did not survive the restore check."}
            test.clear(id)
        }
    }
}

// App authentication, prompts, device-specific file grants and diagnostic
// archives have no place in a transferable reading library.
internal const val LOGO_PREFS="crossmark-review-v1"
internal val readingFiles=listOf("reading","book_series","figure-view",LOGO_PREFS)
internal fun logoChoices(raw:String?):Set<String>{
    if(raw.isNullOrEmpty())return emptySet()
    return raw.split(',').toSet().also{keys->require(keys.size<=50000 && keys.all(libraryHashPattern::matches))}
}
private val styleKeys=setOf("theme","fontSize","lineHeight","margin","serif")
private val bookKeys=listOf("position-","science-progress-","catalog-added-","bundled-removed-")
internal fun readingKey(file:String,key:String,ids:Set<String>):Boolean{
    if(file=="reading")return key in styleKeys || key=="bookmarks" ||
        bookKeys.any{key.startsWith(it) && key.substring(it.length) in ids}
    return file in readingFiles && key in ids
}
internal fun libraryPreferences(app:Context,ids:Set<String>):JSONObject{
    val result=JSONObject()
    for(file in readingFiles){
        val preferences=app.getSharedPreferences(file,Context.MODE_PRIVATE)
        val data=JSONObject()
        for((key,value) in preferences.all.toSortedMap()){
            if(!readingKey(file,key,ids))continue
            val v=if(key=="bookmarks"){
                val rows=JSONArray(value as String).objects().filter{it.getString("bookId") in ids}
                JSONArray(rows).toString()
            }else value
            data.put(key,v)
        }
        if(file!=LOGO_PREFS || data.length()>0)result.put(file,data)
    }
    return result
}
internal fun restorePreferences(app:Context,ids:Set<String>,value:JSONObject,apply:Boolean){
    for(file in readingFiles){
        val prefs=app.getSharedPreferences(file,Context.MODE_PRIVATE)
        if(file==LOGO_PREFS && !value.has(file))continue
        val data=value.getJSONObject(file)
        val update=prefs.edit()
        for(key in data.keys()){
            require(readingKey(file,key,ids))
            when{
                file==LOGO_PREFS->{val raw=data.getString(key);logoChoices(raw);update.putString(key,raw)}
                file=="figure-view" || key=="serif" || key.startsWith("bundled-removed-")->update.putBoolean(key,data.getBoolean(key))
                key=="fontSize" || key=="margin"->update.putInt(key,data.getInt(key))
                key=="lineHeight" || key.startsWith("science-progress-")->update.putFloat(key,data.getDouble(key).toFloat())
                key.startsWith("catalog-added-")->update.putLong(key,data.getLong(key))
                key=="bookmarks"->{
                    val marks=JSONArray(data.getString(key)).objects()
                    require(marks.all{Bookmark.from(it).bookId in ids})
                    val other=JSONArray(prefs.getString(key,"[]")).objects().filter{it.getString("bookId") !in ids}
                    update.putString(key,JSONArray(other+marks).toString())
                }
                else->{
                    val s=data.getString(key)
                    if(key.startsWith("position-"))Position.from(JSONObject(s))
                    update.putString(key,s)
                }
            }
        }
        if(apply)check(update.commit()){"Could not save reading preferences."}
    }
}
