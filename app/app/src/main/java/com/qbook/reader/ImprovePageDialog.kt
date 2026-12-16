package com.qbook.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal data class ReaderProposal(val raw:String,val values:Map<String,String>)

@Composable
internal fun ImprovePageDialog(doc:Document,page:ReadingPage,repo:BookRepository,style:ReadingStyle,
                              dismiss:()->Unit,saved:()->Unit,refresh:()->Unit,initial:ReaderProposal?=null) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val originals=remember { OriginalPages(context.applicationContext) }
    val science=doc.science
    val clipboard=context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    var request by remember { mutableStateOf<PageImprovement?>(null) }
    var pdf by remember { mutableStateOf(false) }
    var images by remember { mutableStateOf<List<File>>(emptyList()) }
    var draft by remember { mutableStateOf(initial?.raw.orEmpty()) }
    var preview by remember { mutableStateOf(initial?.values) }
    var reviewNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val changed=doc.edits.changed(page)
    fun runTask(message:String,action:suspend ()->Unit) {
        if(busy.isNotEmpty())return
        busy=message;notice="";error=""
        scope.launch {
            try { action() }
            catch(e:CancellationException){throw e}
            catch(e:Exception) { error=e.message ?: "Could not finish. Please try again." }
            finally { busy="" }
        }
    }
    LaunchedEffect(page.id) {
        runTask("Reading this page…") { request=withContext(Dispatchers.IO){PageImprovement(doc,page)} }
    }
    fun prepare(uri:Uri) {
        val source=science ?: return
        runTask("Verifying the original and preparing page images…") {
            val files=withContext(Dispatchers.IO){originals.prepare(uri,source.originalHash,source.sourceRange(page.id))}
            images.forEach { it.delete() }
            images=files
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->uri?.let{prepare(it)}}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->
        if(uri!=null)runTask("Saving page images…") {
            withContext(Dispatchers.IO){originals.export(uri,images)}
            notice="Page images saved. Attach them in ChatGPT with the copied prompt."
        }
    }
    fun save(values:Map<String,String>?) {
        runTask("Saving…") {
            withContext(Dispatchers.IO){repo.savePage(doc,page,values)}
            images.forEach { it.delete() }
            saved()
        }
    }
    fun close() {
        if(preview!=null)preview=null
        else if(busy!="Saving…")dismiss()
    }
    Dialog(onDismissRequest={close()},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(modifier=Modifier.widthIn(max=760.dp).fillMaxWidth().fillMaxHeight(.96f),
            shape=MaterialTheme.shapes.extraLarge,color=MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(start=22.dp,end=12.dp,top=16.dp,bottom=12.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if(preview==null)"Improve this reading page" else "Preview changes",
                            fontFamily=FontFamily.Serif,fontSize=23.sp,lineHeight=28.sp)
                        Text(page.title,fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis,
                            color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick={close()},enabled=busy!="Saving…"){Text(if(preview==null)"Close" else "Edit")}
                }
                HorizontalDivider()
                if(busy.isNotEmpty())LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(16.dp))
                val proposal=preview
                if(proposal!=null) {
                    var before by remember { mutableStateOf(false) }
                    if(reviewNote.isNotEmpty())Text(reviewNote,modifier=Modifier.padding(horizontal=20.dp,vertical=6.dp),
                        color=MaterialTheme.colorScheme.error,fontSize=13.sp,lineHeight=18.sp)
                    Row(Modifier.fillMaxWidth().padding(horizontal=20.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        FilterChip(!before,{before=false},label={Text("Proposed")})
                        FilterChip(before,{before=true},label={Text("Current")})
                    }
                    key(before) {
                        val previewDoc=remember {
                            doc.copy(readingPages=listOf(page)).also {
                                if(!before)it.edits.replace(page,proposal)
                                else if(changed)it.edits.replace(page,page.unitIds.associateWith{u->doc.edits[u]!!})
                            }
                        }
                        val html by produceState<String?>(null,previewDoc) {
                            value=withContext(Dispatchers.IO) {
                                val template=context.assets.open("reader/index.html").bufferedReader().use{it.readText()}
                                val pos=Position(chapterId=page.chapterId,readingPageId=page.id)
                                readerHtml(template,readerPayload(previewDoc,repo,pos,style,false,""))
                            }
                        }
                        Box(Modifier.weight(1f)) {
                            val rendered=html
                            if(rendered==null)CircularProgressIndicator(Modifier.align(Alignment.Center))
                            else ReaderWebView(previewDoc,repo,rendered,"index.html",Modifier.fillMaxSize(),null,
                                onPosition={_,_,_->},onToggle={},onLoaded={},onLink={_,_->})
                        }
                    }
                    HorizontalDivider()
                    Button(onClick={save(proposal)},enabled=busy.isEmpty()&&!before,
                        modifier=Modifier.padding(horizontal=20.dp,vertical=12.dp).fillMaxWidth()){
                        Text("Save improved page")
                    }
                } else Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    val enabled=busy.isEmpty() && request!=null
                    Text("1. Ask ChatGPT",style=MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        FilterChip(!pdf,{pdf=false;error="";notice=""},enabled=enabled,label={Text("Text only")})
                        if(science!=null)FilterChip(pdf,{pdf=true;error="";notice=""},enabled=enabled,label={Text("With original PDF")})
                    }
                    if(pdf && science!=null) {
                        Text(science.pdfRange(page.id)+" · Qbook shares images of these pages. They may include part of a nearby section.",fontSize=14.sp)
                        Text(science.originalPath,fontSize=12.sp,lineHeight=17.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        val linked=originals.previous(science.originalHash)
                        if(linked!=null && images.isEmpty()) OutlinedButton(onClick={prepare(linked)},enabled=enabled) {
                            Text("Use linked PDF")
                        }
                        if(images.isEmpty())Text("Select the original from OneDrive or a local copy. If OneDrive is missing, download the PDF first.",fontSize=13.sp)
                        else Text("Original verified · "+images.size+" page images ready",color=MaterialTheme.colorScheme.primary)
                        TextButton(onClick={picker.launch(arrayOf("application/pdf"))},enabled=enabled){
                            Text(if(images.isEmpty())"Choose original PDF" else "Choose PDF again")
                        }
                    } else Text("Use the page text to rebuild paragraphs, remove running headers and highlight important material.",fontSize=14.sp)
                    Text("ChatGPT can format definitions, results, proofs and examples. Qbook adapts their colors to your theme. Check the content against Current before saving.",fontSize=13.sp)
                    if(busy.isNotEmpty())Text(busy,fontSize=13.sp)
                    val ready=enabled && (!pdf || images.isNotEmpty())
                    if(initial==null) BackgroundRepairButton(doc,page,if(pdf)images else emptyList(),
                        ready && draft.isBlank(),dismiss)
                    Button(onClick={
                        runTask("Preparing prompt…") {
                            val prompt=withContext(Dispatchers.Default){request!!.prompt(pdf)}
                            try {
                                openChatDraft(context,originals.share(prompt,if(pdf)images else emptyList()))
                                notice="Check the draft in ChatGPT. Copy the full reply back here."
                            } catch(e:android.content.ActivityNotFoundException) {
                                error=if(pdf)"ChatGPT could not receive the images directly. Copy the prompt and save the images to attach manually."
                                    else "ChatGPT could not open. Copy the prompt to your chat instead."
                            }
                        }
                    },enabled=ready,modifier=Modifier.fillMaxWidth()){Text("Open ChatGPT")}
                    if(!pdf && initial==null) TabletReplies(enabled && draft.isBlank(), doc, page, repo,dismiss,
                        previewReply={reply,values,note ->
                            draft=reply;reviewNote=note;preview=values;error=""
                        },
                        bookUpdated={refresh();dismiss()})
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick={
                            runTask("Copying…") {
                                val prompt=withContext(Dispatchers.Default){request!!.prompt(pdf)}
                                clipboard.setPrimaryClip(ClipData.newPlainText("Qbook page",prompt))
                                notice="Prompt copied."
                            }
                        },enabled=ready){Text("Copy prompt")}
                        if(pdf && images.isNotEmpty())TextButton(onClick={export.launch(null)},enabled=ready){Text("Save images")}
                    }
                    if(pdf)Text("Check that ChatGPT received the prompt and every image before sending. You can also attach the saved images yourself.",fontSize=13.sp)
                    if(notice.isNotEmpty())Text(notice,fontSize=13.sp,color=MaterialTheme.colorScheme.primary)
                    HorizontalDivider()
                    Text("2. Review the reply",style=MaterialTheme.typography.titleMedium)
                    Text("Copy the whole code block, including the QBOOK and END lines. Your original stays available.",fontSize=14.sp)
                    OutlinedTextField(draft,{draft=it;error=""},modifier=Modifier.fillMaxWidth(),
                        minLines=3,maxLines=7,enabled=enabled,label={Text("Redesigned Markdown")})
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                        OutlinedButton(onClick={
                            val copied=clipboard.primaryClip?.takeIf{it.itemCount>0}?.getItemAt(0)?.text?.toString()
                            if(copied.isNullOrBlank())error="Copy the ChatGPT reply first."
                            else {draft=copied;error=""}
                        },enabled=enabled){Text("Paste reply")}
                        Button(onClick={
                            runTask("Checking reply…"){
                                val task=request!!
                                val reply=draft
                                reviewNote=""
                                preview=withContext(Dispatchers.Default){task.parse(reply)}
                            }
                        },enabled=enabled && draft.isNotBlank()){Text("Preview")}
                    }
                    if(changed)TextButton(onClick={confirm=true},enabled=enabled){Text("Restore original page")}
                }
            }
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Restore original page?")},
        text={Text("This removes your saved correction for this reading page only.")},
        confirmButton={TextButton(onClick={confirm=false;save(null)}){Text("Restore")}},
        dismissButton={TextButton(onClick={confirm=false}){Text("Cancel")}})
}
