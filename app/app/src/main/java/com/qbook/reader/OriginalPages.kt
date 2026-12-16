package com.qbook.reader

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.roundToInt

class PageImageProvider:FileProvider()

/** Snapshot a bounded, possibly non-seekable cloud stream before using it. */
internal class OriginalPages(private val context:Context) {
    private val resolver=context.contentResolver
    private val prefs=context.getSharedPreferences("original-pdfs",Context.MODE_PRIVATE)
    private val folder=File(context.cacheDir,"page-images")
    fun previous(hash:String)=prefs.getString(hash,null)?.let(Uri::parse)
    private fun remember(hash:String,uri:Uri) {
        val old=previous(hash)
        if(old==uri)return
        runCatching {
            resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.edit().putString(hash,uri.toString()).apply()
            if(old!=null)resolver.releasePersistableUriPermission(old,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    suspend fun verifiedCopy(uri:Uri,hash:String,tmp:File,active:()->Unit={}) {
        require(uri.scheme=="content")
        try {
            val digest=MessageDigest.getInstance("SHA-256")
            val input=resolver.openInputStream(uri) ?: error("Choose a readable PDF.")
            input.use { stream ->
                tmp.outputStream().use { out ->
                    val buffer=ByteArray(65536)
                    var size=0L
                    while(true) {
                        currentCoroutineContext().ensureActive()
                        active()
                        val n=stream.read(buffer)
                        if(n<0)break
                        size+=n
                        require(size<=80L*1024*1024){"This file is larger than any sample PDF. Select the matching original."}
                        digest.update(buffer,0,n)
                        out.write(buffer,0,n)
                    }
                }
            }
            require(digest.digest().hexDigest()==hash){"This PDF does not match the book. Choose the exact original listed below."}
            remember(hash,uri)
        } catch(e:Exception) {
            tmp.delete()
            throw e
        }
    }

    suspend fun prepare(uri:Uri,hash:String,range:IntRange):List<File> {
        require(range.first>0 && !range.isEmpty())
        val tmp=File.createTempFile("original-",".pdf",context.cacheDir)
        val results=mutableListOf<File>()
        try {
            verifiedCopy(uri,hash,tmp)
            folder.mkdirs()
            val expires=System.currentTimeMillis()-24*60*60*1000L
            folder.listFiles()?.filter{it.isFile && it.lastModified()<expires}?.forEach{it.delete()}
            val batch=UUID.randomUUID().toString().take(12)
            val fd=ParcelFileDescriptor.open(tmp,ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer=try { PdfRenderer(fd) } catch(e:Exception) { fd.close(); throw e }
            renderer.use { pdf ->
                require(range.last<=pdf.pageCount)
                for(n in range) {
                    currentCoroutineContext().ensureActive()
                    pdf.openPage(n-1).use { page ->
                        val scale=2000f/maxOf(page.width,page.height)
                        val bmp=Bitmap.createBitmap((page.width*scale).roundToInt().coerceAtLeast(1),
                            (page.height*scale).roundToInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
                        try {
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val image=File(folder,batch+"-page-"+n.toString().padStart(4,'0')+".jpg")
                            results.add(image)
                            image.outputStream().use { check(bmp.compress(Bitmap.CompressFormat.JPEG,94,it)) }
                        } finally { bmp.recycle() }
                    }
                }
            }
            return results
        } catch(e:Exception) {
            results.forEach{it.delete()}
            throw e
        } finally { tmp.delete() }
    }

    fun share(prompt:String,files:List<File>):Intent {
        require(prompt.length<=130000){"This page is too large to share directly. Use Copy prompt."}
        if(files.isEmpty())return chatGptShareIntent(prompt,"Improve this reading page")
        val uris=ArrayList(files.map { FileProvider.getUriForFile(context,context.packageName+".pageimages",it) })
        return Intent(if(uris.size==1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type="image/jpeg"
            setPackage("com.openai.chatgpt")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_TEXT,prompt)
            if(uris.size==1)putExtra(Intent.EXTRA_STREAM,uris.first()) else putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
            clipData=ClipData.newUri(resolver,"Original pages",uris.first()).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
        }
    }

    fun export(tree:Uri,files:List<File>) {
        val parent=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
        for(file in files) {
            val uri=DocumentsContract.createDocument(resolver,parent,"image/jpeg",file.name) ?: error("Cannot create image.")
            checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use{it.copyTo(output)} }
        }
    }
}
