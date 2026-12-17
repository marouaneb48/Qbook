package com.qbook.reader

import android.annotation.SuppressLint
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.ConsoleMessage
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.net.URLConnection
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

fun readerPayload(doc: Document, repo: BookRepository, p: Position, style: ReadingStyle, reveal: Boolean, anchor: String): JSONObject {
    val chapter = doc.chapters.firstOrNull { it.id == p.chapterId } ?: doc.chapters.first()
    val blocks = JSONArray(); val notes = linkedSetOf<String>()
    var feed:JSONObject? = null
    fun unitJson(u: UnitContent) = JSONObject().put("id",u.id).put("kind",u.kind).put("label",u.title).put("markdown",u.markdown)
    fun unit(u: UnitContent) {
        blocks.put(unitJson(u))
        u.noteIds.mapNotNull { doc.notes[it] }.forEach { notes.add(it) }
    }
    val question = doc.units[p.questionId]
    var heading = ""
    if(p.questionMode && question != null) {
        feed=readerFeed(doc,p)
    } else if(doc.readingPages.isNotEmpty()) {
        feed=readerFeed(doc,p)
    } else if(doc.book.format == "Qbook") chapter.unitIds.mapNotNull { doc.units[it] }.forEach(::unit)
    else {
        val raw = BookPaths.resolve(repo.folder(doc.book),chapter.path).readText()
        val block = JSONObject().put("id",chapter.id).put("kind","prose")
        when(doc.book.format) {
            "EPUB" -> block.put("html",Jsoup.parse(raw).body().html())
            "Text" -> { heading = doc.book.title; block.put("html","<p>" + android.text.TextUtils.htmlEncode(raw).replace("\n","<br>") + "</p>") }
            else -> { heading = doc.book.title; block.put("markdown",raw) }
        }
        blocks.put(block)
    }
    return JSONObject().put("bookTitle",doc.book.title).put("heading",heading).put("blocks",blocks)
        .put("bookId",doc.book.id).put("imagePaths",JSONArray(doc.imagePaths.filterNot{doc.science?.hidden(it)==true}))
        .also{payload->doc.science?.let{payload.put("scienceImages",it.dimensions)}}
        .also{payload->feed?.let{f->f.keys().forEach{key->payload.put(key,f.get(key))}}}
        .put("pageLabel",if(!p.questionMode && doc.readingPages.isNotEmpty())"Sections" else doc.pageLabel)
        .put("notes",JSONArray(notes.toList())).put("unavailable",p.questionMode && reveal && question?.answerId == null)
        .put("fraction",p.fraction.toDouble()).put("anchor",anchor)
        .put("style",style.json())
}

private class ReaderBridge(val web: WebView,val doc:Document, val onPosition: (Float,String,Int)->Unit, val onToggle: ()->Unit, val onLoaded: (Int)->Unit, val onImageViewer: (Boolean,String?)->Unit, val onEquation: (String)->Unit, val onBox:(String,String,String)->Unit, val onImagePage:(String)->Unit) {
    private var selected:String?=null
    private var pendingPage:String?=null
    @JavascriptInterface fun page(id:String,mode:String):String = readerPage(doc,id,mode)?.toString() ?: "null"
    @JavascriptInterface fun figure(path:String):String? {
        if(path.length>180 || doc.science?.figures?.containsKey(path)!=true || doc.science.hidden(path))return null
        return runCatching { FigureStore.get(web.context).scene(doc,path) }.getOrNull()
    }
    @JavascriptInterface fun position(fraction: Double, unit: String,version:Int) { web.post { if(fraction.isFinite()) onPosition(fraction.toFloat().coerceIn(0f,1f),unit,version) } }
    @JavascriptInterface fun toggleChrome() { web.post { onToggle() } }
    @JavascriptInterface fun loaded(version:Int) { web.post { onLoaded(version) } }
    @JavascriptInterface fun imageViewer(open:Boolean,path:String?) {
        pendingPage=if(!open && selected==path)selected else null
        selected=path?.takeIf{open && it.length in 1..2048 && it in doc.imagePaths && doc.science?.hidden(it)!=true}
        val source=selected
        web.post { if(web.isAttachedToWindow)onImageViewer(open,source) }
    }
    @JavascriptInterface fun imagePage() {
        val path=pendingPage ?: return
        pendingPage=null
        web.post { if(web.isAttachedToWindow && web.isShown)onImagePage(path) }
    }
    @JavascriptInterface fun equationReference(id: String) { web.post { onEquation(id) } }
    @JavascriptInterface fun studyBox(page:String,unit:String,key:String) {
        if(!BOX_CHAT_ENABLED || key.length!=64)return
        web.post {
            if(web.isShown && web.hasWindowFocus() && web.isAttachedToWindow){
                web.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                onBox(page,unit,key)
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ReaderWebView(doc: Document, repo: BookRepository, html: String, basePath: String, modifier: Modifier,update:String?,
    onPosition: (Float,String,Int)->Unit, onToggle: ()->Unit, onLoaded: (Int)->Unit, onLink: (String,String)->Unit,
    onImageViewer: (Boolean)->Unit = {}, onEquation: (String)->Unit = {},
    onBox:(String,String,String)->Unit = {_,_,_->}, onImagePage:(String)->Unit = {},
    figureTool:(@Composable (String,suspend (String?)->Boolean)->Unit)?=null) {
    val context = LocalContext.current
    val positionCallback = rememberUpdatedState(onPosition)
    val toggleCallback = rememberUpdatedState(onToggle)
    val loadedCallback = rememberUpdatedState(onLoaded)
    val linkCallback = rememberUpdatedState(onLink)
    val imageCallback = rememberUpdatedState(onImageViewer)
    val imagePageCallback = rememberUpdatedState(onImagePage)
    val equationCallback = rememberUpdatedState(onEquation)
    val boxCallback = rememberUpdatedState(onBox)
    val latestUpdate=rememberUpdatedState(update)
    val delivery=remember(doc.book.id){arrayOf<String?>(null,null)}
    fun deliver(web:WebView,command:String?) {
        if(command==null)return
        if(delivery[0]==html && delivery[1]!=command) {
            delivery[1]=command
            web.evaluateJavascript("window.qbookUpdate?.($command)",null)
        }
    }
    val imageViewerOpen = remember(doc.book.id) { mutableStateOf(false) }
    val viewing = remember(doc.book.id) { mutableStateOf<String?>(null) }
    // Two quick swipes can arrive before Compose draws a frame. A -> B -> A
    // still needs a fresh result because the viewer cleared the previous A.
    val selectionVersion=remember(doc.book.id){androidx.compose.runtime.mutableIntStateOf(0)}
    val web = remember(doc.book.id) {
        WebView(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            settings.javaScriptEnabled = true
            // Only the native sign-in and repair client may go online in Preview.
            settings.blockNetworkLoads = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            isVerticalScrollBarEnabled = false
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    android.util.Log.d("QbookRenderer", "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                    return true
                }
            }
            addJavascriptInterface(ReaderBridge(this,doc,{ f,u,v -> positionCallback.value(f,u,v) },{toggleCallback.value()},{loadedCallback.value(it)},
                { open,path ->
                    selectionVersion.intValue++
                    viewing.value=path;imageViewerOpen.value=open;imageCallback.value(open)
                },{equationCallback.value(it)},
                {page,unit,key->boxCallback.value(page,unit,key)},
                {path->imagePageCallback.value(path)}),"ReaderBridge")
            webViewClient = object: WebViewClient() {
                override fun onPageFinished(view:WebView,url:String?) {
                    delivery[0]=view.tag as? String
                    // The current callback is supplied below; a remembered WebView outlives HTML changes.
                    val command=latestUpdate.value ?: return
                    delivery[1]=command
                    view.evaluateJavascript("window.qbookUpdate?.($command)",null)
                }
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest): WebResourceResponse? {
                    val uri = request.url
                    // loadDataWithBaseURL uses an internal data: main-frame request on newer WebViews.
                    // It contains our own template; resource requests still use the confined HTTPS origin.
                    if (request.isForMainFrame && uri.scheme == "data") return null
                    val deny = { WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),ByteArrayInputStream(ByteArray(0))) }
                    if(uri.scheme != "https" || uri.host != "qbook.local") return deny()
                    return runCatching {
                        val path = uri.path.orEmpty()
                        val input = when {
                            path.startsWith("/reader/") && !path.contains("..") -> context.assets.open(path.removePrefix("/"))
                            path.matches(Regex("/figures/[a-f0-9]{64}\\.svg")) &&
                                path.substringAfterLast('/').removeSuffix(".svg") in FigureStore.get(context).pdf(doc) ->
                                context.assets.open(path.drop(1))
                            path.startsWith("/books/${doc.book.id}/") -> {
                                val relative=path.removePrefix("/books/${doc.book.id}/")
                                if(doc.science?.replaced(relative)==true){
                                    // The offline renderer supplies this image. Do not fetch a removed source.
                                    return WebResourceResponse("image/png",null,ByteArrayInputStream(
                                        Base64.decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR42mNgAAIAAAUAAen63NgAAAAASUVORK5CYII=",Base64.DEFAULT)))
                                }
                                if(doc.science!=null)ByteArrayInputStream(doc.science.image(relative))
                                else BookPaths.resolve(repo.folder(doc.book),relative).inputStream()
                            }
                            else -> return deny()
                        }
                        val mime = when(path.substringAfterLast('.').lowercase()) {
                            "avif" -> "image/avif"; "jpg","jpeg" -> "image/jpeg"
                            "js" -> "text/javascript"; "css" -> "text/css"; "woff2" -> "font/woff2"; "woff" -> "font/woff"
                              "svg" -> "image/svg+xml"; "webp" -> "image/webp"; "xhtml","html","htm" -> "text/html"
                            else -> URLConnection.guessContentTypeFromName(path) ?: "application/octet-stream"
                        }
                        WebResourceResponse(mime,"UTF-8",input)
                    }.getOrElse { deny() }
                }
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val uri = request.url
                    if(uri.host != "qbook.local" || uri.scheme != "https") return true
                    val prefix = "/books/${doc.book.id}/"
                    if(uri.path.orEmpty().startsWith(prefix)) {
                        val target = uri.path.orEmpty().removePrefix(prefix)
                        if(target.startsWith("qbook-unit/")) {
                            doc.units[target.removePrefix("qbook-unit/")]?.let { linkCallback.value(it.section,it.id) }
                            return true
                        }
                        val chapter = doc.chapters.firstOrNull { it.path == target }
                        val current = Uri.parse(view.url).path
                        if(current == uri.path && !uri.fragment.isNullOrBlank()) {
                            view.evaluateJavascript("document.getElementById(${JSONObject.quote(uri.fragment)})?.scrollIntoView()",null)
                        } else if(chapter != null) linkCallback.value(chapter.id,uri.fragment.orEmpty())
                    }
                    return true
                }
            }
        }
    }
    BackHandler(enabled=imageViewerOpen.value) { web.evaluateJavascript("window.QbookImageViewer?.close()",null) }
    val selected=viewing.value
    val selection=selectionVersion.intValue
    // Cancel work on swipe, close, book change or a new edition. The viewer
    // also verifies the path when an already queued result reaches JavaScript.
    androidx.compose.runtime.LaunchedEffect(web,html,selection,selected){
        if(selected==null)return@LaunchedEffect
        val excerpt=withContext(Dispatchers.IO){
            runCatching{doc.imageCaptionSource(selected)}.getOrNull()
        } ?: return@LaunchedEffect
        val payload=JSONObject().put("path",selected).put("text",excerpt).put("plain",doc.book.format=="EPUB")
        val encoded=Base64.encodeToString(payload.toString().toByteArray(),Base64.NO_WRAP)
        // Always dispatch through the WebView's own handler, including when
        // a test or host resumes the coroutine on a worker thread.
        web.post {
            if(web.isAttachedToWindow && web.tag==html && selectionVersion.intValue==selection && viewing.value==selected)
                web.evaluateJavascript("window.qbookCaption?.(JSON.parse(decodeURIComponent(escape(atob('$encoded')))))",null)
        }
    }
    val toolPath=selected?.takeIf{it.length<=180 && doc.science?.figures?.containsKey(it)==true}
    if(imageViewerOpen.value && toolPath!=null){
        val redrawing=singleRedrawRunning()
        androidx.compose.runtime.LaunchedEffect(web,redrawing){
            web.evaluateJavascript("window.QbookImageViewer?.setRedrawing($redrawing)",null)
        }
    }
    val figureVersion=if(doc.science!=null)FigureStore.get(context).updates.collectAsState().value else 0L
    androidx.compose.runtime.LaunchedEffect(web,figureVersion){
        if(figureVersion>0L)web.evaluateJavascript("window.QbookFigures?.refresh()",null)
    }
    DisposableEffect(web) { onDispose { web.removeJavascriptInterface("ReaderBridge"); web.stopLoading(); web.destroy() } }
    // When the document changes in place, the old WebView and its bridge are
    // destroyed. AndroidView must also replace its factory-created child.
    val pane:@Composable (Modifier)->Unit={paneModifier->
      androidx.compose.runtime.key(web){
        AndroidView(factory = { web }, modifier = paneModifier, update = {
            if(it.tag != html) {
                delivery[0]=null;delivery[1]=null
                viewing.value=null;imageViewerOpen.value=false;imageCallback.value(false)
                it.tag = html
                it.loadDataWithBaseURL("https://qbook.local/books/${doc.book.id}/${basePath}",html,"text/html","UTF-8",null)
            } else deliver(it,update)
        })
      }
    }
    if(figureTool==null || doc.science==null)pane(modifier)
    else Column(modifier){
        pane(Modifier.weight(1f).fillMaxWidth())
        toolPath?.let{path->
            androidx.compose.runtime.key(path){
                figureTool(path){scene->
                    if(viewing.value!=path || !web.isAttachedToWindow)false
                    else suspendCancellableCoroutine { result->
                        val payload=if(scene==null)"null" else {
                            val encoded=Base64.encodeToString(scene.toByteArray(),Base64.NO_WRAP)
                            "JSON.parse(decodeURIComponent(escape(atob('"+encoded+"'))))"
                        }
                        web.evaluateJavascript("window.QbookImageViewer?.preview("+JSONObject.quote(path)+","+payload+")"){
                            if(result.isActive)result.resume(it=="true" && viewing.value==path && web.isAttachedToWindow)
                        }
                    }
                }
            }
        }
    }
}

fun readerHtml(template: String, payload: JSONObject): String = template.replace("__PAYLOAD__",Base64.encodeToString(payload.toString().toByteArray(Charsets.UTF_8),Base64.NO_WRAP))
