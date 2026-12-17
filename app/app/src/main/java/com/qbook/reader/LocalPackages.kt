package com.qbook.reader

import android.content.Context
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipFile
import org.json.JSONObject

internal data class PackageStamp(val id:String,val size:Long,val digest:String){
    init{
        require(libraryIdPattern.matches(id) && size>0 && libraryHashPattern.matches(digest))
    }
    fun verify(file:File){
        check(file.isFile && !Files.isSymbolicLink(file.toPath()) && file.length()==size){"Incomplete book package. Run setup again."}
        check(packageHash(file)==digest){"Package checksum mismatch. The current book was kept."}
    }
}
internal fun packageHash(file:File):String{
    val hash=MessageDigest.getInstance("SHA-256")
    file.inputStream().use{input->
        val buffer=ByteArray(131072)
        while(true){
            val n=input.read(buffer)
            if(n<0)break
            hash.update(buffer,0,n)
        }
    }
    return hash.digest().hexDigest()
}

// A staged archive is always on the same filesystem as its destination.
// The previous file is readable until the verified rename succeeds.
internal fun <T> stagePackage(target:File,action:(File)->Pair<T,Boolean>):T {
    val root=checkNotNull(target.parentFile)
    check(root.isDirectory || root.mkdirs())
    check(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(target.toPath()))
    val stage=File(root,target.name+".preparing")
    check(!Files.isSymbolicLink(stage.toPath()))
    if(stage.exists())check(stage.isFile && stage.delete())
    check(stage.createNewFile())
    try{
        val (result,commit)=action(stage)
        if(commit){
            FileOutputStream(stage,true).use{it.fd.sync()}
            Files.move(stage.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }
        return result
    }finally{if(stage.exists())stage.delete()}
}

internal fun ZipFile.checked(path:String):ByteArray{
    val row=checkNotNull(getEntry(path)){"Missing entry in local book"}
    check(row.size in 0..(8L*1024*1024))
    val data=ByteArray(row.size.toInt())
    DataInputStream(getInputStream(row)).use{it.readFully(data);check(it.read()==-1)}
    check(CRC32().apply{update(data)}.value==row.crc){"Corrupted entry in local book"}
    return data
}
internal class LocalPackages(private val folder:File,manifest:List<String>,private val app:Context?=null){
    val slim=manifest.first()=="local"
    val extension=if(slim && app!=null)ScienceExtension.get(app.assets).takeIf{it.rows.isNotEmpty()} else null
    val stamps=manifest.drop(1).map{line->
        val cols=line.split(' ')
        PackageStamp(cols[0],cols[1].toLong(),cols[2])
    }.associateBy{it.id}+extension?.rows.orEmpty().mapValues{it.value.stamp}
    init{
        require(manifest.first() in listOf("local","setup") && stamps.size==manifest.size-1+extension?.rows.orEmpty().size && stamps.isNotEmpty())
    }
    fun file(id:String)=File(folder,stamps.getValue(id).id+".qbook")
    fun external(id:String):FolderBook?=if(slim && app!=null)PortableLibrary.get(app).book(id) else null
    fun install(stamp:PackageStamp,source:()->InputStream){
        require(!slim && stamps[stamp.id]==stamp)
        val file=file(stamp.id)
        if(file.exists()){
            // A setup retry can never replace an already finalized edition.
            if(finalInfo(stamp.id)!=null)return
            stamp.verify(file)
            return
        }
        stagePackage(file){stage->
            source().use{input->stage.outputStream().use{output->input.copyTo(output,131072)}}
            stamp.verify(stage)
            Unit to true
        }
    }
    fun finalInfo(id:String):JSONObject?{
        external(id)?.let{book->
            if(!book.ref.compact)return null
            return book.archive(checkNotNull(app).assets).json("edition.json").also{
                check(it.getInt("version")==1 && it.getString("source")==stamps.getValue(id).digest)
            }
        }
        val file=file(id)
        if(!file.exists())return null
        require(!Files.isSymbolicLink(file.toPath()))
        return ZipFile(file).use{z->
            if(z.getEntry("edition.json")==null)null else JSONObject(String(z.checked("edition.json"),Charsets.UTF_8)).also{
                check(it.getInt("version")==1 && it.getString("source")==stamps.getValue(id).digest)
            }
        }
    }
    companion object{
        fun open(context:Context)=LocalPackages(File(context.noBackupFilesDir,"qbook-packages-v1"),
            context.assets.open("library/packages.txt").bufferedReader().use{it.readLines()},context.applicationContext)
    }
}
