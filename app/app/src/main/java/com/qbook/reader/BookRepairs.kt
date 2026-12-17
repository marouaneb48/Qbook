package com.qbook.reader

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

internal fun repairHistoryDir(root:File,book:String)=File(File(root,"repair-monitor"),
    MessageDigest.getInstance("SHA-256").digest(book.toByteArray()).hexDigest())

internal data class RepairCount(val total:Int,val done:Int=0,val skipped:Int=0){
    init { require(total>0 && done>=0 && skipped>=0 && done+skipped<=total) }
    val complete get()=done==total
    val label get()=if(complete)"Repaired" else "Repair · $done / $total"
}
internal enum class PageResult(val done:Boolean) {
    EDITED(true), UNCHANGED(true), KEPT(true), SKIPPED(false), SENDING(false)
}

internal fun packCorrection(values:Map<String,String>):ByteArray {
    val bytes=ByteArrayOutputStream()
    GZIPOutputStream(bytes).bufferedWriter(Charsets.UTF_8).use{it.write(JSONObject(values).toString())}
    return bytes.toByteArray()
}
internal fun unpackCorrection(bytes:ByteArray):Map<String,String>{
    val obj=GZIPInputStream(bytes.inputStream()).bufferedReader(Charsets.UTF_8).use{JSONObject(it.readText())}
    return obj.keys().asSequence().associateWith{obj.getString(it)}
}

// A package update must not apply an edit to a different edition or page boundary.
internal fun repairRevision(doc:Document):String {
    val digest=MessageDigest.getInstance("SHA-256")
    fun add(text:String){
        val bytes=text.toByteArray()
        digest.update((bytes.size.toString()+":").toByteArray())
        digest.update(bytes)
    }
    doc.science?.let{add(it.revision())}
    for(p in doc.readingPages){
        add(p.id)
        add(p.unitIds.size.toString())
        for(u in p.unitIds){
            add(u)
            if(doc.science==null)add(doc.units.getValue(u).markdown)
        }
    }
    return digest.digest().hexDigest()
}

// Only the page index is resident. Load a compressed replacement on first use
// from the reader bridge, and bound the decoded cache separately from the ZIP.
internal class StoredEdits(
    val revision:String, pages:List<ReadingPage>,initial:Map<String,PageResult>,
    headings:Map<String,List<RepairMark>> = emptyMap(),
    private val load:(String)->Map<String,String>
) {
    private val owner=pages.flatMap{p->p.unitIds.map{it to p.id}}.toMap()
    private val cache=WeightedCache<String,Map<String,String>>(8,1536L*1024){m->m.values.sumOf{it.length*2L}}
    private val states=initial.toMutableMap()
    private val navigation=headings.toMutableMap()
    @Synchronized fun outline()=navigation.toMap()
    @Synchronized fun status(id:String)=states[id]
    @Synchronized fun changed(page:ReadingPage)=states[page.id]==PageResult.EDITED
    @Synchronized fun count(total:Int)=RepairCount(total,states.values.count{it.done},states.values.count{!it.done})
    @Synchronized fun get(id:String):String? {
        val page=owner[id] ?: return null
        if(states[page]!=PageResult.EDITED)return null
        val values=cache[page] ?: load(page).also{cache.put(page,it)}
        return values.getValue(id)
    }
    @Synchronized fun update(id:String,result:PageResult?,values:Map<String,String>?,marks:List<RepairMark> = emptyList()){
        if(result==null)states.remove(id) else states[id]=result
        if(marks.isEmpty())navigation.remove(id) else navigation[id]=marks
        cache.remove(id)
        if(values!=null)cache.put(id,values.toMap())
    }
}

private const val REPAIR_DB="book-repairs-v1.sqlite"
internal class BookRepairs internal constructor(app:Context,name:String=REPAIR_DB):SQLiteOpenHelper(app,name,null,3){
    private val path=app.getDatabasePath(name)
    companion object {
        @Volatile private var instance:BookRepairs?=null
        fun get(context:Context)=instance ?: synchronized(this){
            instance ?: BookRepairs(context.applicationContext).also{instance=it}
        }
    }
    val counts=MutableStateFlow<Map<String,RepairCount>>(emptyMap())
    private var loaded=false
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE books(book TEXT PRIMARY KEY, rev TEXT NOT NULL, total INTEGER, done INTEGER, skipped INTEGER)")
        db.execSQL("CREATE TABLE pages(book TEXT, rev TEXT, page TEXT, result TEXT NOT NULL, body BLOB, outline TEXT, PRIMARY KEY(book,rev,page))")
        createLayouts(db)
    }
    private fun createLayouts(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE layouts(book TEXT PRIMARY KEY, rev TEXT NOT NULL, active BLOB NOT NULL, previous BLOB)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<2)db.execSQL("ALTER TABLE pages ADD COLUMN outline TEXT")
        if(oldVersion<3)createLayouts(db)
    }

    @Synchronized fun loadLayout(doc:Document){
        if(!path.exists() || !doc.canOrganize())return
        readableDatabase.rawQuery("SELECT rev,active FROM layouts WHERE book=?",arrayOf(doc.book.id)).use{c->
            if(c.moveToFirst() && c.getString(0)==repairRevision(doc)){
                doc.organization.value=BookLayout(doc,LayoutPlan.decode(c.getBlob(1)))
            }
        }
    }
    @Synchronized fun setLayout(doc:Document,plan:LayoutPlan,active:()->Unit){
        // A repeated rebuild must not overwrite the last useful Undo.
        if(doc.organization.value?.plan==plan){active();return}
        val view=BookLayout(doc,plan)
        val rev=repairRevision(doc)
        val bytes=plan.encode()
        val prior=doc.organization.value?.plan?.encode()
        require(bytes.size<1_500_000){"Layout too large"}
        transaction{db->
            active()
            db.execSQL("INSERT OR REPLACE INTO layouts(book,rev,active,previous) VALUES(?,?,?,?)",
                arrayOf(doc.book.id,rev,bytes,prior))
        }
        doc.organization.value=view
        PortableLibrary.changed(doc.book.id)
    }
    @Synchronized fun undoLayout(doc:Document){
        require(doc.organization.value!=null)
        var restored:BookLayout?=null
        transaction{db->
            val key=arrayOf(doc.book.id)
            val prior=db.rawQuery("SELECT previous FROM layouts WHERE book=?",key).use{
                check(it.moveToFirst())
                if(it.isNull(0))null else it.getBlob(0)
            }
            if(prior==null)db.delete("layouts","book=?",key)
            else{
                restored=BookLayout(doc,LayoutPlan.decode(prior))
                db.execSQL("UPDATE layouts SET active=previous,previous=NULL WHERE book=?",key)
            }
        }
        doc.organization.value=restored
        PortableLibrary.changed(doc.book.id)
    }
    @Synchronized fun clearLayout(doc:Document){
        if(doc.organization.value==null)return
        writableDatabase.delete("layouts","book=?",arrayOf(doc.book.id))
        doc.organization.value=null
        PortableLibrary.changed(doc.book.id)
    }

    @Synchronized fun reloadCounts(){
        loaded=false
        initialize()
    }
    @Synchronized fun initialize(){
        if(loaded)return
        if(path.exists()){
            val map=mutableMapOf<String,RepairCount>()
            readableDatabase.rawQuery("SELECT book,total,done,skipped FROM books",null).use{c->
                while(c.moveToNext())map[c.getString(0)]=RepairCount(c.getInt(1),c.getInt(2),c.getInt(3))
            }
            counts.value=map
        }
        loaded=true
    }
    private fun read(book:String,rev:String,page:String):Map<String,String>{
        return readableDatabase.rawQuery("SELECT body FROM pages WHERE book=? AND rev=? AND page=?",arrayOf(book,rev,page)).use{
            check(it.moveToFirst())
            unpackCorrection(it.getBlob(0))
        }
    }
    private fun transaction(block:(SQLiteDatabase)->Unit){
        val db=writableDatabase
        db.beginTransaction()
        try{block(db);db.setTransactionSuccessful()} finally{db.endTransaction()}
    }
    private fun summary(db:SQLiteDatabase,book:String,rev:String,count:RepairCount){
        db.execSQL("INSERT OR REPLACE INTO books(book,rev,total,done,skipped) VALUES(?,?,?,?,?)",
            arrayOf<Any>(book,rev,count.total,count.done,count.skipped))
    }
    private fun row(db:SQLiteDatabase,book:String,rev:String,page:String,result:PageResult?,body:ByteArray?,outline:String?=null){
        if(result==null)db.delete("pages","book=? AND rev=? AND page=?",arrayOf(book,rev,page))
        else db.execSQL("INSERT OR REPLACE INTO pages(book,rev,page,result,body,outline) VALUES(?,?,?,?,?,?)",
            arrayOf(book,rev,page,result.name,body,outline))
    }
    @Synchronized fun attach(doc:Document,begin:Boolean=false):StoredEdits? {
        initialize()
        doc.edits.stored?.let{return it}
        val book=doc.book.id
        if(!begin && book !in counts.value)return null
        val pages=doc.readingPages
        require(pages.isNotEmpty() && pages.distinctBy{it.id}.size==pages.size)
        val rev=repairRevision(doc)
        val states=mutableMapOf<String,PageResult>()
        val headings=mutableMapOf<String,List<RepairMark>>()
        readableDatabase.rawQuery("SELECT page,result,outline FROM pages WHERE book=? AND rev=?",arrayOf(book,rev)).use{c->
            while(c.moveToNext()){
                val id=c.getString(0)
                states[id]=PageResult.valueOf(c.getString(1))
                if(!c.isNull(2))runCatching{RepairContents.decode(c.getString(2))}.getOrNull()?.let{headings[id]=it}
            }
        }
        // Existing v13 manual edits remain in their original store. No copy of
        // their body is retained here. Reconcile a restore interrupted by Android.
        val updates=mutableMapOf<String,PageResult?>()
        for(page in pages){
            val old=states[page.id]
            if(doc.edits.local(page) && old!=PageResult.KEPT){
                states[page.id]=PageResult.KEPT
                updates[page.id]=PageResult.KEPT
            } else if(old==PageResult.KEPT && !doc.edits.local(page)){
                states.remove(page.id)
                updates[page.id]=null
            }
        }
        updates.keys.forEach{headings.remove(it)}
        val index=StoredEdits(rev,pages,states,headings){read(book,rev,it)}
        val count=index.count(pages.size)
        if(begin || counts.value[book]!=count || updates.isNotEmpty()){
            transaction{db->
                updates.forEach{(id,outcome)->row(db,book,rev,id,outcome,null)}
                summary(db,book,rev,count)
            }
            counts.value=counts.value+(book to count)
            PortableLibrary.changed(book)
        }
        doc.edits.stored=index
        return index
    }
    @Synchronized fun write(doc:Document,page:ReadingPage,result:PageResult?,values:Map<String,String>?):RepairCount {
        val index=checkNotNull(doc.edits.stored)
        val book=doc.book.id
        val old=index.status(page.id)
        val previous=counts.value.getValue(book)
        fun done(s:PageResult?)=if(s?.done==true)1 else 0
        fun skipped(s:PageResult?)=if(s?.done==false)1 else 0
        val next=RepairCount(previous.total,previous.done-done(old)+done(result),
            previous.skipped-skipped(old)+skipped(result))
        require((result==PageResult.EDITED)==(values!=null))
        val correction=values?.let{RepairContents.split(page,it)}
        val marks=correction?.marks.orEmpty()
        val outline=marks.takeIf{it.isNotEmpty()}?.let(RepairContents::encode)
        // A marker alone can add a destination without storing a duplicate of the original text.
        val identical=correction!=null && marks.isNotEmpty() &&
            correction.text.all{(id,text)->doc.sourceContent(id).markdown==text}
        val outcome=if(identical)PageResult.UNCHANGED else result
        val body=if(identical)null else correction?.text
        val encoded=body?.let(::packCorrection)
        transaction { db->
            row(db,book,index.revision,page.id,outcome,encoded,outline)
            summary(db,book,index.revision,next)
        }
        index.update(page.id,outcome,body,marks)
        if(old?.done==true || outcome?.done==true)doc.edits.navigationChanged()
        counts.value=counts.value+(book to next)
        PortableLibrary.changed(book)
        return next
    }
    @Synchronized fun remove(book:String){
        initialize()
        if(path.exists())writableDatabase.delete("layouts","book=?",arrayOf(book))
        PortableLibrary.changed(book)
        if(book !in counts.value)return
        transaction {db->
            db.delete("pages","book=?",arrayOf(book))
            db.delete("books","book=?",arrayOf(book))
        }
        counts.value=counts.value-book
    }

    // Load the actual saved rows without repairing summaries, healing status
    // records or reusing the reader's memory cache. Never trust a badge alone.
    @Synchronized fun inspect(doc:Document){
        if(!path.isFile)return
        val key=doc.book.id
        val rev=repairRevision(doc)
        val states=mutableMapOf<String,PageResult>()
        val headings=mutableMapOf<String,List<RepairMark>>()
        val pages=doc.readingPages.associateBy{it.id}
        readableDatabase.rawQuery("SELECT page,result,outline,body IS NOT NULL FROM pages WHERE book=? AND rev=?",arrayOf(key,rev)).use{c->
            while(c.moveToNext()){
                val id=c.getString(0)
                val page=pages.getValue(id)
                val state=PageResult.valueOf(c.getString(1))
                check((state==PageResult.EDITED)==(c.getInt(3)==1)){"Saved page data is inconsistent."}
                check((state==PageResult.KEPT)==doc.edits.local(page)){"Finish or restore the manual edits before cleanup."}
                states[id]=state
                if(!c.isNull(2))headings[id]=RepairContents.decode(c.getString(2))
            }
        }
        if(states.isNotEmpty()){
            doc.edits.stored=StoredEdits(rev,doc.readingPages,states,headings){read(key,rev,it)}
            if(states.size==pages.size && states.values.all{it.done}){
                readableDatabase.rawQuery("SELECT total,done,skipped FROM books WHERE book=? AND rev=?",arrayOf(key,rev)).use{
                    check(it.moveToFirst() && it.getInt(0)==pages.size && it.getInt(1)==pages.size && it.getInt(2)==0){
                        "The repair summary is inconsistent. Reopen this book before cleanup."
                    }
                }
            }
        }
        loadLayout(doc)
    }

    @Synchronized fun retirePages(final:Document){
        check(final.science?.compact==true && final.edits.stored?.count(final.readingPages.size)?.complete==true)
        transaction{db->db.delete("pages","book=? AND rev=?",arrayOf(final.book.id,repairRevision(final)))}
        PortableLibrary.changed(final.book.id)
    }
}
