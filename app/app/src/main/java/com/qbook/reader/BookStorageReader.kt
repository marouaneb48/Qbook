package com.qbook.reader

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

// Only attribute actual values to a title in the shared databases. Never
// open a writable helper, create a database, or read a response/repair BLOB.
private fun StorageTally.database(label:String,file:File,id:String,
                                  query:StorageTally.(SQLiteDatabase,Array<String>)->Unit){
    if(!file.exists())return
    measure(label){
        SQLiteDatabase.openDatabase(file.absolutePath,null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use{db->
            query(db,arrayOf(id))
        }
    }
}

internal fun StorageTally.databases(repairs:File,figures:File,reports:File,id:String){
    database("Page repairs",repairs,id){db,args->
        db.rawQuery("""SELECT count(body),sum(length(body)),count(outline),sum(length(CAST(outline AS BLOB))),
             count(*),sum(length(CAST(book||rev||page||result AS BLOB))) FROM pages WHERE book=?""",args).use{c->
            check(c.moveToFirst())
            record(StorageFamily.EDITS,"Compressed reading pages",c.getLong(1),c.getLong(0),true)
            record(StorageFamily.CONTENTS,"Repaired page outlines",c.getLong(3),c.getLong(2),true)
            record(StorageFamily.INDEX,"Page repair records",c.getLong(5),c.getLong(4),true)
        }
        db.rawQuery("SELECT length(CAST(book||rev AS BLOB)) FROM books WHERE book=?",args).use{c->
            if(c.moveToFirst())record(StorageFamily.INDEX,"Repair summary key",c.getLong(0),added=true)
        }
        db.rawQuery("SELECT length(active),length(previous),length(CAST(book||rev AS BLOB)) FROM layouts WHERE book=?",args).use{c->
            if(c.moveToFirst()){
                record(StorageFamily.ORGANIZATION,"Page boundaries & organized contents",c.getLong(0),added=true)
                if(!c.isNull(1))record(StorageFamily.ORGANIZATION,"Previous layout for undo",c.getLong(1),added=true)
                record(StorageFamily.INDEX,"Organization key",c.getLong(2),added=true)
            }
        }
    }
    database("Figure repairs",figures,id){db,args->
        db.rawQuery("""SELECT count(data),sum(length(data)),count(*),
            sum(length(CAST(book||rev||asset||state||detail AS BLOB))) FROM figures WHERE book=?""",args).use{c->
            check(c.moveToFirst())
            record(StorageFamily.DRAWINGS,"Compressed drawings",c.getLong(1),c.getLong(0),true)
            record(StorageFamily.INDEX,"Figure status & display choices",c.getLong(3),c.getLong(2),true)
        }
    }
    database("Figure reports",reports,id){db,args->
        db.rawQuery("""SELECT count(*),sum(length(body)),sum(length(CAST(book||rev||path||summary AS BLOB)))
            FROM reports WHERE book=?""",args).use{c->
            check(c.moveToFirst())
            record(StorageFamily.MONITOR,"Figure reports",c.getLong(1)+c.getLong(2),c.getLong(0),true)
        }
    }
}

private fun StorageTally.reading(context:Context,id:String){
    val prefs=context.getSharedPreferences("reading",Context.MODE_PRIVATE)
    prefs.getString("position-$id",null)?.let{
        record(StorageFamily.READING,"Reading position",it.toByteArray().size.toLong(),added=true)
    }
    val marks=JSONArray(prefs.getString("bookmarks",null) ?: "[]")
    for(i in 0 until marks.length()){
        val mark=marks.getJSONObject(i)
        if(mark.optString("bookId")==id)
            record(StorageFamily.READING,"Bookmarks",mark.toString().toByteArray().size.toLong(),added=true)
    }
    context.getSharedPreferences("book_series",Context.MODE_PRIVATE).getString(id,null)?.let{
        record(StorageFamily.INDEX,"Custom series",it.toByteArray().size.toLong(),added=true)
    }
}

internal fun measureBookStorage(context:Context,book:Book,row:JSONObject?,folder:File):StorageReport{
    val id=book.id
    require(id.isNotBlank() && '/' !in id && '\\' !in id && id!="." && id!="..")
    val tally=StorageTally(row?.optBoolean("science")==true)
    if(row!=null)tally.measure("Bundled book"){
        val local=if(id.matches(Regex("[a-f0-9]{32}")))File(context.noBackupFilesDir,"qbook-packages-v1/$id.qbook") else null
        val remote=if(local!=null)PortableLibrary.get(context).book(id) else null
        ZipFile(context.applicationInfo.sourceDir).use{bundled(it,book,row,local,remote)}
    }
    tally.measure("Book folder"){installed(folder,book,required=row==null)}
    tally.measure("Manual page edits"){
        val edits=File(context.filesDir,"page-edits")
        for(suffix in listOf("",".bak",".new")){
            val f=BookPaths.resolve(edits,"$id.json$suffix")
            if(!f.isFile)continue
            if(suffix.isEmpty())record(StorageFamily.EDITS,"Manual page edits",f.length(),added=true)
            else record(StorageFamily.PARTS,"Page edit staging",f.length(),added=true)
        }
    }
    tally.databases(context.getDatabasePath("book-repairs-v1.sqlite"),context.getDatabasePath("figures-v1.db"),
        File(context.noBackupFilesDir,"figure-reports-v1.db"),id)
    tally.measure("Repair history"){history(repairHistoryDir(context.noBackupFilesDir,id))}
    tally.measure("Reading data"){reading(context,id)}
    return tally.report()
}
