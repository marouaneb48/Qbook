package com.qbook.reader

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal const val LIBRARY_FORMAT=1
private val indexName=Regex("""catalogue-(\d{13,18})-([a-f0-9]{64})\.json""")
private fun statePath(id:String,hash:String)="State/$id-$hash.qstate"
internal data class LibraryRecord(val ref:PackageRef,val state:String,val source:String){
    init{require(libraryHashPattern.matches(state) && libraryHashPattern.matches(source))}
    fun json()=JSONObject().put("id",ref.id).put("sha256",ref.sha).put("bytes",ref.bytes)
        .put("compact",ref.compact).put("state",state).put("source",source)
}
internal fun decodeCatalogue(json:JSONObject,stamps:Map<String,PackageStamp>,extension:ScienceExtension?=null):Map<String,LibraryRecord>{
    check(json.getInt("format")==LIBRARY_FORMAT){"Unsupported Qbook library version."}
    if(json.has("extension"))check(extension!=null && json.getString("extension")==extension.path){
        "Install the Qbook Reader matching this collection."
    }
    val records=linkedMapOf<String,LibraryRecord>()
    for(row in json.getJSONArray("packages").objects()){
        val id=row.getString("id")
        val stamp=checkNotNull(stamps[id]){"This library needs a compatible Qbook Reader."}
        val ref=PackageRef(id,row.getString("sha256"),row.getLong("bytes"),row.getBoolean("compact"))
        val record=LibraryRecord(ref,row.getString("state"),row.getString("source"))
        require(record.state!=ScienceExtension.EMPTY_STATE)
        check(record.source==stamp.digest && (ref.compact || ref.sha==stamp.digest && ref.bytes==stamp.size)){
            "This book is from a different edition. Use its matching Qbook Reader."
        }
        check(records.put(id,record)==null)
    }
    extension?.baseline?.forEach{(id,r)->records.putIfAbsent(id,r)}
    check(records.keys==stamps.keys){"The library is incomplete or this Reader has a different catalogue."}
    return records
}

internal data class LibraryCheck(val books:Int,val bytes:Long,val compact:Int,val repaired:Int,val drawings:Int,
    val outlines:Int,val positions:Int,val bookmarks:Int,val copies:Int,val removed:Int=0){
    val summary get()="$books books · "+storageSize(bytes)+" · $compact compact editions\n"+
        "$repaired completed pages · $drawings saved drawings · $outlines organized outlines\n"+
        "$positions reading positions · $bookmarks bookmarks"
}

private class Mount(val tree:LibraryTree,val name:String,val records:Map<String,LibraryRecord>,val reading:JSONObject){
    val generation get()=indexName.matchEntire(name)!!.groupValues[1].toLong()
    val sha get()=indexName.matchEntire(name)!!.groupValues[2]
}

// Use the existing SQLite stores for low-latency queries. Persist a portable,
// logical snapshot of only the changed titles. The catalogue rename is the
// commit point. Neither a partial book nor a half-written state is live.
internal class PortableLibrary private constructor(private val app:Context){
    companion object{
        @Volatile private var instance:PortableLibrary?=null
        fun get(context:Context):PortableLibrary=instance ?: synchronized(this){
            instance ?: PortableLibrary(context.applicationContext).also{instance=it}
        }
        fun changed(id:String){instance?.queue(id)}
        fun flushSoon(){instance?.let{if(it.linked)it.worker.execute{it.background()}}}
    }
    private val saved=app.getSharedPreferences("portable-root-v1",Context.MODE_PRIVATE)
    private val pending=app.getSharedPreferences("portable-dirty-v1",Context.MODE_PRIVATE)
    private val worker=Executors.newSingleThreadScheduledExecutor()
    private val scheduling=Any()
    private var scheduled=false
    private var tick=System.currentTimeMillis()
    val error=MutableStateFlow("")
    val linked get()=saved.contains("tree")
    val location get()=saved.getString("tree",null)?.let{Uri.parse(it)}
    private val packages by lazy{LocalPackages.open(app)}
    private val stamps get()=packages.stamps
    private val extension get()=packages.extension
    private fun metadataFor(id:String)=extension?.rows?.get(id)?.metadata() ?: metadata.getValue(id)
    private fun source(tree:LibraryTree,ref:PackageRef)=FolderBook(tree,ref,extension?.takeIf{ref.id in it.rows})
    private val metadata by lazy{
        JSONArray(app.assets.open("library/catalog.json").bufferedReader().use{it.readText()}).objects()
            .filter{it.getString("id") in stamps}.associateBy{it.getString("id")}
    }
    private val treeCache=mutableMapOf<String,FolderBook>()
    @Volatile private var live:Mount?=null
    private val listener=SharedPreferences.OnSharedPreferenceChangeListener{prefs,key->
        if(key!=null && linked){
            val file=readingFiles.firstOrNull{app.getSharedPreferences(it,0)===prefs}
            if(file!=null && readingKey(file,key,stamps.keys))queue("reading")
        }
    }
    init{
        for(file in readingFiles)app.getSharedPreferences(file,0).registerOnSharedPreferenceChangeListener(listener)
        if(linked && pending.all.isNotEmpty())worker.execute{background()}
    }
    private fun queue(id:String){
        if(!linked || id!="reading" && id !in stamps)return
        synchronized(scheduling){
            pending.edit().putLong(id,++tick).apply()
            if(!scheduled){
                scheduled=true
                worker.schedule({
                    synchronized(scheduling){scheduled=false}
                    background()
                },if(id=="reading")2L else 6L,TimeUnit.SECONDS)
            }
        }
    }
    private fun background(){
        try{flush()}catch(_:Exception){error.value="Folder update pending. Reconnect or verify your Qbook folder."}
    }
    private fun treeIndex(tree:LibraryTree):String?=tree.names().filter{indexName.matches(it)}
        .maxByOrNull{indexName.matchEntire(it)!!.groupValues[1].toLong()}
    private fun read(tree:LibraryTree,name:String):Mount{
        val digest=indexName.matchEntire(name)!!.groupValues[2]
        val data=tree.bytes(name,16*1024*1024,digest)
        val json=JSONObject(String(data,Charsets.UTF_8))
        val records=decodeCatalogue(json,stamps,extension)
        val reading=json.getJSONObject("reading")
        restorePreferences(app,records.keys,reading,false)
        return Mount(tree,name,records,reading)
    }
    // A cold open reads only the known catalogue, never the books directory.
    private fun current():Mount{
        live?.let{return it}
        return synchronized(this){
            live ?: read(LibraryTree(app.contentResolver,checkNotNull(location)),
                checkNotNull(saved.getString("catalogue",null))).also{live=it}
        }
    }
    fun book(id:String):FolderBook?{
        if(!linked || id !in stamps)return null
        val mount=current()
        val ref=mount.records.getValue(id).ref
        return synchronized(treeCache){
            treeCache[id]?.takeIf{it.tree===mount.tree && it.ref==ref}
                ?: source(mount.tree,ref).also{
                    if(treeCache.size>=6)treeCache.remove(treeCache.keys.first())
                    treeCache[id]=it
                }
        }
    }
    private fun select(mount:Mount){
        check(saved.edit().putString("tree",mount.tree.uri.toString()).putString("catalogue",mount.name).commit())
        val old=live
        live=mount
        if(old?.tree!==mount.tree){
            old?.tree?.close()
            synchronized(treeCache){treeCache.clear()}
        }
        error.value=""
    }
    private fun publish(tree:LibraryTree,records:Map<String,LibraryRecord>,reading:JSONObject,old:Mount?):Mount{
        val generation=maxOf(System.currentTimeMillis(),(old?.generation ?: 0L)+1)
        val rows=JSONArray()
        for((id,r) in records)if(r.state!=ScienceExtension.EMPTY_STATE)rows.put(r.json().put("book",metadataFor(id)))
        val data=JSONObject().put("format",LIBRARY_FORMAT).put("packages",rows).put("reading",reading).putOpt("extension",extension?.path)
            .toString().toByteArray()
        val name="catalogue-$generation-"+data.libraryDigest()+".json"
        check(treeIndex(tree)==old?.name){"This folder has changed. Check the library before updating it."}
        tree.publish(name,data)
        return read(tree,name).also{check(it.records==records)}
    }
    private fun record(db:StateDatabases,tree:LibraryTree,ref:PackageRef,old:LibraryRecord?=null):LibraryRecord{
        val id=ref.id
        val data=BookState.encode(db,id,manualBytes(app,id))
        val hash=data.libraryDigest()
        if(hash!=old?.state)tree.publish(statePath(id,hash),data)
        return LibraryRecord(ref,hash,stamps.getValue(id).digest)
    }
    private fun replace(old:Mount,records:Map<String,LibraryRecord>,reading:JSONObject){
        val next=publish(old.tree,records,reading,old)
        select(next)
        // Retire only previously committed, checksum-matching files in our
        // own generation. Never clean arbitrary directory contents.
        runCatching{
            old.tree.retire(old.name,old.sha)
            for((id,r) in old.records){
                val replacement=records.getValue(id)
                if(r.state!=ScienceExtension.EMPTY_STATE && r.state!=replacement.state)old.tree.retire(statePath(id,r.state),r.state)
                if(r.ref!=replacement.ref)old.tree.retire(r.ref.path,r.ref.sha)
            }
        }
    }
    @Synchronized fun flush(){
        if(!linked)return
        val dirty=synchronized(scheduling){pending.all.toMap()}
        if(dirty.isEmpty())return
        val mount=current()
        val records=mount.records.toMutableMap()
        val db=StateDatabases.open(app)
        for(id in dirty.keys)records[id]?.let{records[id]=record(db,mount.tree,it.ref,it)}
        val reading=libraryPreferences(app,records.keys)
        if(records!=mount.records || reading.toString()!=mount.reading.toString())replace(mount,records,reading)
        synchronized(scheduling){
            val edit=pending.edit()
            for((id,v) in dirty)if(pending.all[id]==v)edit.remove(id)
            check(edit.commit())
        }
        error.value=""
    }
    private fun putBook(tree:LibraryTree,id:String,file:File,compact:Boolean):PackageRef{
        val ref=PackageRef(id,packageHash(file),file.length(),compact)
        val source=stamps.getValue(id)
        if(!compact)check(ref.sha==source.digest && ref.bytes==source.size){"Private package failed verification."}
        tree.publish(ref.path,ref.bytes,ref.sha){file.inputStream()}
        return ref
    }
    private fun open(tree:LibraryTree,ref:PackageRef):Document{
        val zip=source(tree,ref).archive(app.assets)
        if(ref.compact)check(zip.json("edition.json").getString("source")==stamps.getValue(ref.id).digest)
        val doc=ScienceBook(zip).document(Book.from(metadataFor(ref.id)))
        check(doc.readingPages.isNotEmpty())
        for(p in listOf(doc.readingPages.first(),doc.readingPages.last()))
            check(doc.content(p.unitIds.single()).markdown.isNotEmpty())
        return doc
    }

    @Synchronized fun compact(id:String,file:File){
        val current=current()
        val ref=putBook(current.tree,id,file,true)
        check(open(current.tree,ref).science!!.compact)
        val next=current.records.toMutableMap()
        val prior=current.records.getValue(id)
        next[id]=if(prior.state==ScienceExtension.EMPTY_STATE)record(StateDatabases.open(app),current.tree,ref,prior)
            else prior.copy(ref=ref)
        replace(current,next,libraryPreferences(app,next.keys))
    }
    private fun verify(mount:Mount,compare:Boolean,progress:(String)->Unit,repo:BookRepository?=null):LibraryCheck{
        val db=StateDatabases.open(app)
        var compact=0
        var pages=0
        var drawings=0
        var layouts=0
        var copies=0
        var bytes=0L
        extension?.let{ext->
            check(mount.tree.size(ext.path)==ext.size){"Missing library cover and index file."}
            val prefix=mount.tree.read(ext.path,ext.size,0,ext.rows.values.first().cover.start)
            check("library-"+prefix.libraryDigest()+".qindex"==ext.path){"Library index header changed."}
        }
        StateDatabases.scratch(app){scratch->
            for((index,r) in mount.records.values.withIndex()){
                progress("Checking book "+(index+1)+" / "+mount.records.size)
                val ref=r.ref
                val id=ref.id
                check(mount.tree.size(ref.path)==ref.bytes && mount.tree.hash(ref.path)==ref.sha){"Book checksum mismatch."}
                extension?.let{ext->ext.rows[id]?.let{ext.bytes(mount.tree,it.cover)}}
                val doc=repo?.scienceSource(Book.from(metadataFor(id))) ?: open(mount.tree,ref)
                if(repo!=null){
                    check(doc.science?.compact==ref.compact)
                    for(p in listOf(doc.readingPages.first(),doc.readingPages.last()))
                        check(doc.content(p.unitIds.single()).markdown.isNotEmpty())
                }
                val science=checkNotNull(doc.science)
                science.figures.values.firstOrNull{!science.replaced(it.path) && it.hash !in science.removedLogos}?.let{f->
                    check(science.image(f.path).libraryDigest()==f.hash){"Illustration checksum mismatch."}
                }
                val data=if(r.state==ScienceExtension.EMPTY_STATE)BookState.empty(id)
                         else mount.tree.bytes(statePath(id,r.state),STATE_LIMIT,r.state)
                if(compare)check(data.contentEquals(BookState.encode(db,id,manualBytes(app,id)))){"Saved work changed. Sync and check again."}
                if(r.state!=ScienceExtension.EMPTY_STATE){
                    BookState.verify(data,scratch,id)
                    bytes+=data.size
                }
                bytes+=ref.bytes
                if(ref.compact){
                    compact++
                    pages+=doc.readingPages.size
                    drawings+=science.figures.values.filter{science.replaced(it.path)}.distinctBy{it.hash}.size
                }
                val file=packages.file(id)
                if(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length()==ref.bytes && packageHash(file)==ref.sha)copies++
                if(compare){
                    fun count(database:SQLiteDatabase,sql:String)=database.rawQuery(sql,arrayOf(id)).use{c->check(c.moveToFirst());c.getInt(0)}
                    if(!ref.compact){
                        pages+=count(db.pages,"SELECT done FROM books WHERE book=? UNION ALL SELECT 0 LIMIT 1")
                        drawings+=count(db.figures,"SELECT COUNT(*) FROM figures WHERE book=? AND state='native'")
                    }
                    layouts+=count(db.pages,"SELECT COUNT(*) FROM layouts WHERE book=?")
                }
            }
        }
        val reading=mount.reading.getJSONObject("reading")
        if(compare)check(libraryPreferences(app,stamps.keys).toString()==mount.reading.toString()){
            "Reading data changed. Sync and check again."
        }
        return LibraryCheck(mount.records.size,bytes+(extension?.size ?: 0L),compact,pages,drawings,layouts,
            reading.keys().asSequence().count{it.startsWith("position-")},JSONArray(reading.optString("bookmarks","[]")).length(),copies)
    }
    private fun restore(mount:Mount,progress:(String)->Unit){
        val db=StateDatabases.open(app)
        val reading=libraryPreferences(app,stamps.keys).getJSONObject("reading")
        check(!reading.keys().asSequence().any{it.startsWith("position-")} &&
            JSONArray(reading.optString("bookmarks","[]")).length()==0){"A local reading history already exists. It was kept."}
        for(id in stamps.keys){
            check(!packages.file(id).exists() && manualBytes(app,id)==null){"A private library already exists. It was kept."}
            for((i,table) in listOf("books","pages","layouts","figures").withIndex()){
                db.db(i).rawQuery("SELECT 1 FROM $table WHERE book=? LIMIT 1",arrayOf(id)).use{c->
                    check(!c.moveToFirst()){"Existing repairs were kept. Connect only on a fresh install."}
                }
            }
        }
        verify(mount,false,progress)
        val manual=mutableListOf<String>()
        try{
            db.transaction{
                for((n,r) in mount.records.values.withIndex()){
                    val id=r.ref.id
                    if(r.state==ScienceExtension.EMPTY_STATE)continue
                    progress("Restoring book "+(n+1)+" / "+stamps.size)
                    val data=mount.tree.bytes(statePath(id,r.state),STATE_LIMIT,r.state)
                    BookState.restore(data,db,id)?.let{writeManual(app,id,it);manual+=id}
                    check(BookState.encode(db,id,manualBytes(app,id)).contentEquals(data))
                }
            }
        }catch(e:Exception){
            manual.forEach{manualFile(app,it).delete()}
            throw e
        }
        restorePreferences(app,stamps.keys,mount.reading,true)
        BookRepairs.get(app).reloadCounts()
    }

    @Synchronized fun connect(uri:Uri,repo:BookRepository,progress:(String)->Unit):LibraryCheck{
        check(packages.slim)
        val tree=LibraryTree(app.contentResolver,uri)
        if(linked){
            check(location==uri){"Choose the same Qbook folder to reconnect."}
            return checkFolder(repo,false,progress)
        }
        val existing=treeIndex(tree)
        val mount=if(existing==null){
            check(stamps.keys.all{packages.file(it).isFile}){"Choose the Qbook folder containing your catalogue."}
            check(tree.names().all{it=="Books" || it=="State" || it.startsWith("writing-")}){
                "Choose an empty Qbook folder or a previously exported Qbook library."
            }
            tree.prepare()
            val records=linkedMapOf<String,LibraryRecord>()
            val db=StateDatabases.open(app)
            for((i,id)in stamps.keys.withIndex()){
                progress("Copying and verifying book "+(i+1)+" / "+stamps.size)
                val file=packages.file(id)
                check(file.isFile && !Files.isSymbolicLink(file.toPath()))
                val ref=putBook(tree,id,file,packages.finalInfo(id)!=null)
                records[id]=record(db,tree,ref)
            }
            val reading=libraryPreferences(app,stamps.keys)
            verify(Mount(tree,"",records,reading),true,progress)
            publish(tree,records,reading,null)
        }else{
            val prior=read(tree,existing)
            if(stamps.keys.any{packages.file(it).exists()})verify(prior,true,progress)
            else restore(prior,progress)
            prior
        }
        val result=verify(mount,true,progress)
        select(mount)
        stamps.keys.forEach(repo::invalidateEdition)
        return result
    }
    @Synchronized fun checkFolder(repo:BookRepository,release:Boolean,progress:(String)->Unit):LibraryCheck{
        flush()
        val old=current()
        check(treeIndex(old.tree)==old.name){"The folder catalogue has changed."}
        val mounted=read(old.tree,old.name)
        val verified=verify(mounted,true,progress,repo)
        stamps.keys.forEach(repo::invalidateEdition)
        if(!release)return verified
        var removed=0
        for((i,r)in mounted.records.values.withIndex()){
            progress("Releasing verified duplicates "+(i+1)+" / "+stamps.size)
            val file=packages.file(r.ref.id)
            if(!file.isFile || Files.isSymbolicLink(file.toPath()))continue
            if(file.length()!=r.ref.bytes || packageHash(file)!=r.ref.sha)continue
            check(mounted.tree.hash(r.ref.path)==r.ref.sha)
            check(file.delete())
            removed++
        }
        return verified.copy(removed=removed,copies=verified.copies-removed)
    }
}
