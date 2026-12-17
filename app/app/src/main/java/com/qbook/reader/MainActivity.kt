package com.qbook.reader

import android.os.Bundle
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import kotlin.math.roundToInt

internal val Forest = Color(0xFF345D50)
internal val Paper = Color(0xFFF7F5F0)
internal val Ink = Color(0xFF273B32)
internal val Muted = Color(0xFF738076)

class MainActivity: ComponentActivity() {
    override fun onStop(){
        super.onStop()
        PortableLibrary.flushSoon()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { QbookApp() }
    }
}

@Composable internal fun Glyph(name: String, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    Canvas(modifier.size(22.dp)) {
        val w=size.width; val h=size.height; val sw=1.8.dp.toPx()
        fun line(x:Float,y:Float,a:Float,b:Float)=drawLine(color,Offset(w*x,h*y),Offset(w*a,h*b),sw,StrokeCap.Round)
        when(name) {
            "plus" -> {line(.5f,.15f,.5f,.85f);line(.15f,.5f,.85f,.5f)}
            "series" -> {
                for(x in listOf(.14f,.38f)){line(x,.16f,x,.84f);line(x,.30f,x+.06f,.30f)}
                line(.59f,.18f,.83f,.8f);line(.63f,.3f,.71f,.27f);line(.07f,.88f,.93f,.88f)
            }
            "back" -> {line(.65f,.2f,.35f,.5f);line(.35f,.5f,.65f,.8f)}
            "next" -> {line(.35f,.2f,.65f,.5f);line(.65f,.5f,.35f,.8f)}
            "search" -> {drawCircle(color,w*.27f,Offset(w*.4f,h*.4f),style=Stroke(sw));line(.6f,.6f,.87f,.87f)}
            "bookmark" -> {val p=Path().apply{moveTo(w*.25f,h*.12f);lineTo(w*.75f,h*.12f);lineTo(w*.75f,h*.88f);lineTo(w*.5f,h*.68f);lineTo(w*.25f,h*.88f);close()};drawPath(p,color,style=Stroke(sw))}
            "saved" -> {val p=Path().apply{moveTo(w*.25f,h*.12f);lineTo(w*.75f,h*.12f);lineTo(w*.75f,h*.88f);lineTo(w*.5f,h*.68f);lineTo(w*.25f,h*.88f);close()};drawPath(p,color)}
            "book" -> {line(.5f,.2f,.5f,.85f);val p=Path().apply{moveTo(w*.1f,h*.15f);quadraticTo(w*.3f,h*.12f,w*.5f,h*.25f);quadraticTo(w*.7f,h*.12f,w*.9f,h*.15f);lineTo(w*.9f,h*.8f);quadraticTo(w*.7f,h*.77f,w*.5f,h*.9f);quadraticTo(w*.3f,h*.77f,w*.1f,h*.8f);close()};drawPath(p,color,style=Stroke(sw))}
            "list" -> {for(y in listOf(.25f,.5f,.75f)){line(.3f,y,.88f,y);drawCircle(color,sw/2,Offset(w*.1f,h*y))}}
            "ai" -> {
                fun sparkle(cx:Float,cy:Float,r:Float){
                    val p=Path().apply{moveTo(w*cx,h*(cy-r));quadraticTo(w*(cx+r*.24f),h*(cy-r*.24f),w*(cx+r),h*cy);quadraticTo(w*(cx+r*.24f),h*(cy+r*.24f),w*cx,h*(cy+r));quadraticTo(w*(cx-r*.24f),h*(cy+r*.24f),w*(cx-r),h*cy);quadraticTo(w*(cx-r*.24f),h*(cy-r*.24f),w*cx,h*(cy-r));close()}
                    drawPath(p,color)
                }
                sparkle(.42f,.58f,.34f);sparkle(.79f,.22f,.16f)
            }
            "more" -> {for(y in listOf(.2f,.5f,.8f))drawCircle(color,sw,Offset(w*.5f,h*y))}
            "close" -> {line(.25f,.25f,.75f,.75f);line(.75f,.25f,.25f,.75f)}
            "check" -> {line(.15f,.5f,.4f,.75f);line(.4f,.75f,.85f,.2f)}
        }
    }
}

internal class RepairState {
    var held by mutableStateOf<Document?>(null)
    var pendingId by mutableStateOf<String?>(null)
    var refreshed by mutableStateOf<Pair<String,Int>?>(null)
    fun refreshBook(id:String) { refreshed=id to ((refreshed?.second ?: 0)+1) }
    fun refresh(doc:Document) = refreshBook(doc.book.id)
}

@Composable fun QbookApp() {
    val context=LocalContext.current
    val repo=remember { BookRepository(context.applicationContext) }
    val repair=remember { RepairState() }
    val scope=rememberCoroutineScope()
    var library by remember { mutableStateOf(LibrarySnapshot()) }
    val libraryState=rememberSaveableStateHolder()
    var doc by remember { mutableStateOf<Document?>(null) }
    var activeId by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var selectedBookmark by remember { mutableStateOf<Position?>(null) }
    var style by remember { mutableStateOf(repo.style()) }
    val snackbar=remember { SnackbarHostState() }
    fun open(book: Book, p: Position?=null) {
        scope.launch {
            busy=true
            val pinned=repair.held?.takeIf{it.book.id==book.id}
            runCatching { pinned ?: withContext(Dispatchers.IO) { repo.load(book) } }
                .onSuccess { selectedBookmark=p;doc=it;activeId=book.id }
                .onFailure { error=it.message ?: "Could not open this book" }
            busy=false
        }
    }
    LaunchedEffect(Unit) {
        runCatching { withContext(Dispatchers.IO) { repo.snapshot(repo.initialize()) } }
            .onSuccess { library=it;activeId?.let { id -> it.books.firstOrNull { b->b.id==id }?.let { b->open(b) } } }
            .onFailure { error=it.message ?: "Could not load your library" }
        busy=false
    }
    LaunchedEffect(message) { message?.let { snackbar.showSnackbar(it);message=null } }
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if(uri != null) scope.launch {
            busy=true
            runCatching { withContext(Dispatchers.IO) { repo.import(uri) } }
                .onSuccess { book->library=withContext(Dispatchers.IO){repo.snapshot()};message="${book.title} is in your library" }
                .onFailure { error=it.message ?: "Could not import this file" }
            busy=false
        }
    }
    val dark=doc != null && style.theme=="Night"
    SideEffect { (context as? android.app.Activity)?.let { WindowCompat.getInsetsController(it.window,it.window.decorView).isAppearanceLightStatusBars=!dark } }
    MaterialTheme(colorScheme=if(dark) darkColorScheme(primary=Color(0xFFB5D3A9),background=Color(0xFF1C2522),surface=Color(0xFF25312B),secondaryContainer=Color(0xFF3B5044),onSecondaryContainer=Color(0xFFE0EBDC),surfaceVariant=Color(0xFF344238))
        else lightColorScheme(primary=Forest,background=Paper,surface=Paper,onSurface=Ink,secondary=Color(0xFF9D7149),secondaryContainer=Color(0xFFE3EADC),onSecondaryContainer=Forest,outline=Color(0xFFA1ACA0),outlineVariant=Color(0xFFD4DCCF),surfaceVariant=Color(0xFFE4E9DE),onSurfaceVariant=Muted),
        typography=Typography()) {
        Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
              TabletHost(repair,repo,style) {
                if(doc != null) ReaderScreen(doc!!,repo,selectedBookmark,style,{style=it;repo.saveStyle(it)},repair,onBack={
                    doc=null;activeId=null;selectedBookmark=null;scope.launch{library=withContext(Dispatchers.IO){repo.snapshot()}}
                }) else libraryState.SaveableStateProvider("library") {
                    LibraryScreen(library,repo,busy,{open(it)},{ b,p ->open(b,p)},onImport={
                        importer.launch(arrayOf("application/epub+zip","application/zip","application/octet-stream","text/plain","text/markdown"))
                    },onRemove={ book ->
                        if(repair.held?.book?.id==book.id || repair.pendingId==book.id) message="Finish the current repair before removing this book."
                        else scope.launch { library=withContext(Dispatchers.IO){repo.remove(book);repo.snapshot()} }
                    },
                    onSeries={ book, name -> scope.launch {
                        busy=true
                        val before=library
                        library=withContext(Dispatchers.IO){repo.setSeries(before,book,name)}
                        busy=false
                        message="Series · " + library.series.groupFor(book).name
                    } })
                }
              }
                SnackbarHost(snackbar,Modifier.align(Alignment.BottomCenter).padding(bottom=80.dp))
                if(busy) Surface(Modifier.align(Alignment.Center),shape=RoundedCornerShape(24.dp),shadowElevation=8.dp) {
                    Row(Modifier.padding(24.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                        CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp);Text("Opening your library…")
                    }
                }
            }
        }
        error?.let { text -> AlertDialog(onDismissRequest={error=null},title={Text("Couldn't open the book")},text={Text(text)},confirmButton={TextButton(onClick={error=null}){Text("OK")}}) }
    }
}

@Composable internal fun LibraryScreen(library:LibrarySnapshot,repo: BookRepository,busy: Boolean,onOpen:(Book)->Unit,
    onBookmark:(Book,Position)->Unit,onImport:()->Unit,onRemove:(Book)->Unit,onSeries:(Book,String?)->Unit) {
    val books=library.books
    val index=library.series
    var chosenTab by rememberSaveable { mutableStateOf<String?>(null) }
    val tab=chosenTab ?: if(index.namedCount>0) "Series" else "Library"
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val group=if(tab=="Series") selectedKey?.let(index.byKey::get) else null
    val overview=tab=="Series" && group==null
    var seriesQuery by rememberSaveable { mutableStateOf("") }
    var recentSeries by rememberSaveable { mutableStateOf(false) }
    val seriesScroll=rememberLazyGridState()
    val libraryScroll=rememberLazyGridState()
    val groupScroll=key(selectedKey) { rememberLazyGridState() }
    val bookScroll=if(group==null) libraryScroll else groupScroll
    var libraryQuery by rememberSaveable { mutableStateOf("") }
    var groupQuery by rememberSaveable { mutableStateOf("") }
    val query=if(group==null) libraryQuery else groupQuery
    var filter by rememberSaveable(group?.key) { mutableStateOf("All books") }
    var sort by rememberSaveable(group?.key) { mutableStateOf(if(group==null)"Recent" else "Title") }
    var editSeries by remember { mutableStateOf<Book?>(null) }
    var remove by remember { mutableStateOf<Book?>(null) }
    var storageId by rememberSaveable { mutableStateOf<String?>(null) }
    var bookmarkRevision by remember { mutableIntStateOf(0) }
    BackHandler(group!=null && storageId==null){selectedKey=null}
    LaunchedEffect(index,selectedKey,busy) {
        if(!busy && selectedKey !in index.byKey) selectedKey=null
    }
    val storageBook=storageId?.let{id->books.firstOrNull{it.id==id}}
    if(storageBook!=null){
        BookStorageScreen(storageBook,repo){storageId=null}
        return
    }
    val visible=remember(library,group,query,filter,sort,tab){
        if(overview || tab=="Saved")return@remember emptyList<Book>()
        index.findBooks(group?.books ?: books,query).filter {
        val progress=library.progress[it.id] ?: 0f
        when(filter){"Reading"->(library.positions[it.id]?.updated ?: 0)>0 && progress<.99f;"Finished"->progress>=.99f;else->true}
    }.let { if(sort=="Title")it.sortedBy {b->b.title.lowercase()} else it }}
    val current=remember(library){books.firstOrNull {(library.positions[it.id]?.updated ?: 0)>0 && (library.progress[it.id] ?: 0f)<.99f}}
    Column(Modifier.fillMaxSize()) {
        Spacer(Modifier.height(16.dp))
        if(tab=="Saved")Text("Saved places",Modifier.padding(horizontal=24.dp,vertical=8.dp),fontFamily=FontFamily.Serif,fontSize=24.sp)
        if(overview) {
            SeriesOverview(library,repo,seriesScroll,seriesQuery,{seriesQuery=it},recentSeries,{recentSeries=!recentSeries},
                Modifier.weight(1f)) { selected ->
                chosenTab="Series"
                selectedKey=selected.key
                groupQuery=if(selected.matchesName(seriesQuery)) "" else seriesQuery
            }
        } else if(tab=="Library" || group!=null) {
            if(group!=null) SeriesHeading(group){selectedKey=null}
            LibrarySearch(query,if(group==null)"Search your books" else "Search this series") {
                if(group==null)libraryQuery=it else groupQuery=it
                bookScroll.requestScrollToItem(0)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
                listOf("All books","Reading","Finished").forEach { f ->
                    FilterChip(selected=filter==f,onClick={filter=f;bookScroll.requestScrollToItem(0)},label={Text(f,fontSize=11.sp)},modifier=Modifier.padding(end=6.dp))
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick={sort=if(sort=="Recent")"Title" else "Recent";bookScroll.requestScrollToItem(0)},contentPadding=PaddingValues(horizontal=4.dp)){Text("$sort ↓",fontSize=11.sp)}
            }
            if(visible.isEmpty() && !busy) Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                Column(horizontalAlignment=Alignment.CenterHorizontally) { Glyph("book",Modifier.size(40.dp),Muted);Text(if(books.isEmpty())"Your next book belongs here." else "No books found.",Modifier.padding(16.dp),color=Muted)
                    if(books.isEmpty())Button(onClick=onImport){Text("Import your first book")}}
            } else LazyVerticalGrid(columns=GridCells.Adaptive(if(group==null)150.dp else 440.dp),
                state=bookScroll,modifier=Modifier.weight(1f),
                contentPadding=PaddingValues(16.dp,4.dp,16.dp,16.dp),horizontalArrangement=Arrangement.spacedBy(16.dp),
                verticalArrangement=Arrangement.spacedBy(if(group==null)20.dp else 12.dp)) {
                items(visible,key={it.id}) { b ->
                    val readingProgress=library.progress[b.id] ?: 0f
                    val resume=b.id==current?.id
                    if(group!=null) {
                        SeriesBookRow(b,repo,readingProgress,resume,{onOpen(b)},{editSeries=b},{remove=b},{storageId=b.id})
                    } else Column {
                        BookCover(b,repo,Modifier.fillMaxWidth().aspectRatio(.70f).clickable {onOpen(b)})
                        BookRepairBadge(b,repo)
                        Row(verticalAlignment=Alignment.Top) {
                            Column(Modifier.weight(1f).padding(top=8.dp).clickable {onOpen(b)},verticalArrangement=Arrangement.spacedBy(4.dp)) {
                                Text(b.title,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Medium,fontSize=14.sp,lineHeight=19.sp)
                                val credit=if(b.author==b.series && b.series.isNotEmpty()) index.groupFor(b).name else b.author
                                Text(credit,maxLines=1,overflow=TextOverflow.Ellipsis,color=Muted,fontSize=11.sp)
                            }
                            BookOptions(b,repo,{editSeries=b},{remove=b},{storageId=b.id}) {
                                groupQuery="";selectedKey=index.groupFor(b).key;chosenTab="Series"
                            }
                        }
                        if(readingProgress>0)LinearProgressIndicator(progress={readingProgress},modifier=Modifier.fillMaxWidth().padding(top=10.dp).height(2.dp),color=Forest,trackColor=Color(0xFFDFE3D9))
                        Text(if(readingProgress>0)"${if(resume)"Continue · " else ""}${(readingProgress*100).roundToInt()}% read" else "Ready to read",
                            modifier=Modifier.padding(top=6.dp),fontSize=10.sp,color=if(resume)Forest else Muted)
                    }
                }
            }
        } else {
            val marks=remember(books,bookmarkRevision){repo.bookmarks().reversed()}
            if(marks.isEmpty())Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){Text("Bookmark a page while you read.\nYou'll find it here.",color=Muted)}
            else LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=24.dp)) {
                items(marks,key={it.id}) { mark -> books.firstOrNull{it.id==mark.bookId}?.let { b ->
                    ListItem(headlineContent={Text(mark.label,maxLines=2)},supportingContent={Text(b.title)},leadingContent={Glyph("saved",color=Forest)},
                        trailingContent={IconButton(onClick={repo.removeBookmark(mark.id);bookmarkRevision++}){Glyph("close")}},modifier=Modifier.clickable{onBookmark(b,mark.position)})
                    HorizontalDivider(color=Color(0xFFE1E4DB))
                }}
            }
        }
        LibraryTabs(tab,busy,onImport) { name -> chosenTab=name;selectedKey=null }
    }
    editSeries?.let { book ->
        SeriesEditor(book,library,{editSeries=null}) { name -> editSeries=null;onSeries(book,name) }
    }
    remove?.let { b -> AlertDialog(onDismissRequest={remove=null},title={Text("Remove this book?")},text={Text("Remove ${b.title} and its reading progress from this library? Your original file is kept.")},
        confirmButton={TextButton(onClick={onRemove(b);remove=null}){Text("Remove")}},dismissButton={TextButton(onClick={remove=null}){Text("Keep book")}}) }
}

@Composable internal fun BookRepairBadge(book:Book,repo:BookRepository){
    val stats by repo.repairCounts.collectAsState()
    val count=stats[book.id] ?: return
    Surface(Modifier.padding(top=6.dp),color=if(count.complete)Color(0xFFDCEFE2) else Color(0xFFF7EACF),
        shape=RoundedCornerShape(7.dp)){
        Text(count.label,Modifier.padding(horizontal=8.dp,vertical=3.dp),fontSize=12.sp,lineHeight=16.sp,
            fontWeight=FontWeight.SemiBold,color=if(count.complete)Forest else Color(0xFF754B0F))
    }
}

@Composable internal fun BookCover(book: Book,repo: BookRepository,modifier: Modifier,compact:Boolean=false) {
    val bitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null,book.id,book.cover,compact) {
        value=withContext(Dispatchers.IO){runCatching {
            val bytes=repo.coverBytes(book) ?: return@runCatching null
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
            var sample=1
            val target=if(compact)160 else 600
            while(maxOf(bounds.outWidth,bounds.outHeight)/(sample*2)>=target)sample*=2
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{inSampleSize=sample})?.asImageBitmap()
        }.getOrNull()}
    }
    val palette=listOf(Color(0xFF345D50),Color(0xFF7B4C3B),Color(0xFF4A5976),Color(0xFF8B744C))
    val color=palette[(book.title.hashCode() and Int.MAX_VALUE)%palette.size]
    val corners=if(compact) RoundedCornerShape(2.dp,5.dp,5.dp,2.dp) else RoundedCornerShape(4.dp,12.dp,12.dp,4.dp)
    Box(modifier.clip(corners).background(color)) {
        if(bitmap!=null)Image(bitmap!!,book.title,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else {
            Canvas(Modifier.fillMaxSize()) {
                val c=Color.White.copy(alpha=.13f)
                for(i in 0..5)drawCircle(c,size.width*(.3f+i*.12f),Offset(size.width*.8f,size.height*.76f),style=Stroke(1.dp.toPx()))
                drawLine(Color.Black.copy(alpha=.17f),Offset(6.dp.toPx(),0f),Offset(6.dp.toPx(),size.height),2.dp.toPx())
            }
            Column(Modifier.fillMaxSize().padding(if(compact)8.dp else 18.dp),verticalArrangement=Arrangement.SpaceBetween) {
                if(!compact)Text("Q / LIBRARY",fontSize=8.sp,letterSpacing=1.5.sp,color=Color.White.copy(alpha=.65f))
                Text(book.title,fontFamily=FontFamily.Serif,fontSize=if(compact)11.sp else 25.sp,lineHeight=if(compact)13.sp else 28.sp,color=Color(0xFFF8F2E4),maxLines=5,overflow=TextOverflow.Ellipsis)
                if(!compact)Text(book.author.uppercase(),fontSize=8.sp,letterSpacing=1.sp,color=Color.White.copy(alpha=.8f),maxLines=2)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun ReaderScreen(doc: Document,repo: BookRepository,initial: Position?,style: ReadingStyle,onStyle:(ReadingStyle)->Unit,repair:RepairState,onBack:()->Unit) {
    val layout by doc.organization.collectAsState()
    var pending by remember(doc){mutableStateOf(initial)}
    LaunchedEffect(doc){pending=null}
    key(layout){
        EditionReader(layout?.view ?: doc,repo,pending,style,onStyle,repair,onBack)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun EditionReader(doc:Document,repo:BookRepository,initial:Position?,style:ReadingStyle,onStyle:(ReadingStyle)->Unit,repair:RepairState,onBack:()->Unit){
    val context=LocalContext.current
    var p by remember(doc.book.id) { mutableStateOf((initial ?: repo.position(doc.book.id)).let { saved ->
        val firstFeed=doc.defaultQuestionMode && doc.questions.isNotEmpty() && repo.introduceQuestionFeed(doc.book.id)
        val questionId=saved.questionId.takeIf {it in doc.questions} ?: doc.questions.firstOrNull().orEmpty()
        val feed=doc.questions.isNotEmpty() && (saved.questionMode || (firstFeed && initial==null))
        doc.readingPosition(saved.copy(chapterId=if(feed)doc.units.getValue(questionId).section else saved.chapterId.takeIf {id->doc.chapters.any{it.id==id}} ?: doc.chapters.first().id,
            questionId=questionId,questionMode=feed,fraction=if(firstFeed && !saved.questionMode)0f else saved.fraction))
    }) }
    var chrome by rememberSaveable {mutableStateOf(true)}
    var imageViewerOpen by remember {mutableStateOf(false)}
    val referenceHistory = remember {mutableStateListOf<Position>()}
    var sheet by remember {mutableStateOf("")}
    var reveal by remember {mutableStateOf(false)}
    var pendingShare by remember {mutableStateOf<String?>(null)}
    var preparingShare by remember {mutableStateOf(false)}
    var sendingBox by remember {mutableStateOf(false)}
    val popupBusy=studyChatBusy()
    val readerView=androidx.compose.ui.platform.LocalView.current
    var anchor by remember {mutableStateOf("")}
    var navigationVersion by remember {mutableIntStateOf(0)}
    var editingId by rememberSaveable(doc.book.id) { mutableStateOf<String?>(null) }
    var editVersion by remember { mutableIntStateOf(0) }
    var loading by remember {mutableStateOf(true)}
    var seen by remember(doc.book.id) { mutableStateOf(repair.refreshed) }
    // The WebView holds only the visible page and its neighbours. Avoid a
    // full reload on every distant background replacement.
    LaunchedEffect(doc){
        doc.edits.autoSaved.collect{pageId->
            val current=doc.readingPages.indexOfFirst{it.id==p.readingPageId}
            val changed=doc.readingPages.indexOfFirst{it.id==pageId}
            if(!p.questionMode && current>=0 && kotlin.math.abs(current-changed)<=1){
                navigationVersion++;editVersion++;loading=true
            }
        }
    }
    LaunchedEffect(repair.refreshed) {
        if(seen!=repair.refreshed && repair.refreshed?.first==doc.book.id) {
            navigationVersion++;editVersion++;loading=true
        }
        seen=repair.refreshed
    }
    var bookmarkRevision by remember {mutableIntStateOf(0)}
    val chapter=doc.chapters.first {it.id==p.chapterId}
    val questionIndex=doc.questions.indexOf(p.questionId).coerceAtLeast(0)
    val chapterIndex=doc.chapters.indexOf(chapter)
    val pagedBook=!p.questionMode && doc.readingPages.isNotEmpty()
    val index=if(p.questionMode)questionIndex else if(pagedBook)doc.readingPages.indexOfFirst{it.id==p.readingPageId}.coerceAtLeast(0) else chapterIndex
    val count=if(p.questionMode)doc.questions.size else if(pagedBook)doc.readingPages.size else doc.chapters.size
    val label=if(p.questionMode)doc.units[p.questionId]?.title.orEmpty() else if(pagedBook)doc.readingPages[index].title else chapter.title
    val marks=remember(bookmarkRevision){repo.bookmarks().filter{it.bookId==doc.book.id}}
    fun save(place:Position=p)=repo.savePosition(doc.book.id,doc.persisted(place))
    val saved=marks.any {samePlace(doc.readingPosition(it.position),p)}
    val scope=rememberCoroutineScope()
    var rendered by remember {mutableStateOf<Triple<String,String,String>?>(null)}
    val pageKey=if(p.questionMode)"question-feed" else if(pagedBook)"section-feed-$editVersion" else "book/${p.chapterId}"
    val update=remember(navigationVersion,style){readerUpdate(doc,p,style,anchor,navigationVersion)}
    LaunchedEffect(pageKey) {
        loading=true
        val position=p;val version=navigationVersion;val initialStyle=style;val target=anchor;val base=chapter.path.ifEmpty{"index.html"}
        rendered=withContext(Dispatchers.IO){
            val template=context.assets.open("reader/index.html").bufferedReader().use{it.readText()}
            Triple(pageKey,base,readerHtml(template,readerPayload(doc,repo,position,initialStyle,reveal,target)
                .put("navigationVersion",version).put("studyEnabled",BOX_CHAT_ENABLED)
                .put("imageNavigation",true)))
        }
    }
    fun move(position: Position, target: String="") {
        p=doc.readingPosition(position,target);anchor=target;reveal=false;navigationVersion++;loading=true;save()
    }
    fun step(delta:Int) {
        val n=index+delta
        if(n !in 0 until count)return
        if(p.questionMode){val u=doc.units.getValue(doc.questions[n]);move(p.copy(questionId=u.id,chapterId=u.section,fraction=0f))}
        else if(pagedBook){val page=doc.readingPages[n];move(p.copy(chapterId=page.chapterId,readingPageId=page.id,fraction=0f))}
        else move(p.copy(chapterId=doc.chapters[n].id,fraction=0f))
    }
    fun returnToReference() { if(referenceHistory.isNotEmpty())move(referenceHistory.removeAt(referenceHistory.lastIndex)) }
    fun jumpToImage(path:String){
        val version=navigationVersion
        val previous=p
        scope.launch{
            val destination=withContext(Dispatchers.IO){runCatching{doc.imagePosition(path,previous)}.getOrNull()}
            if(version!=navigationVersion || imageViewerOpen || p.chapterId!=previous.chapterId ||
                p.readingPageId!=previous.readingPageId || p.questionId!=previous.questionId)return@launch
            if(destination==null){
                Toast.makeText(context,"This image could not be located in the current edition.",Toast.LENGTH_SHORT).show()
                return@launch
            }
            referenceHistory.add(previous)
            move(destination,"image:"+path)
        }
    }
    val shareSubject=if(p.questionMode)"Help me understand this question" else "Help me study this section"
    fun studyBox(pageId:String,unit:String,key:String){
        if(sendingBox || loading || preparingShare || imageViewerOpen || sheet.isNotEmpty() ||
            editingId!=null || !readerView.hasWindowFocus())return
        if(popupBusy){
            Toast.makeText(context,"Finish the current ChatGPT pop-up first.",Toast.LENGTH_SHORT).show()
            return
        }
        val position=p
        sendingBox=true
        scope.launch {
            try{
                val prompt=withContext(Dispatchers.Default){StudyBoxes.prompt(doc,position,pageId,unit,key)}
                if(prompt==null || p.readingPageId!=pageId || p.questionMode || !readerView.hasWindowFocus()){
                    Toast.makeText(context,"The passage changed. Hold the text again.",Toast.LENGTH_SHORT).show()
                    return@launch
                }
                save()
                sendBoxToChat(readerView,prompt)
            } catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:ActivityNotFoundException){Toast.makeText(context,"Install the ChatGPT app to use this action.",Toast.LENGTH_LONG).show()}
            catch(e:IllegalStateException){Toast.makeText(context,e.message,Toast.LENGTH_LONG).show()}
            catch(_:Exception){Toast.makeText(context,"Could not verify the ChatGPT handoff. Check the draft before trying again.",Toast.LENGTH_LONG).show()}
            finally{sendingBox=false}
        }
    }
    fun sharePrompt(prompt:String) {
        // Large chapters can exceed Android's intent transaction limit. The
        // clipboard fallback keeps the full section instead of truncating it.
        if(prompt.length>100_000){pendingShare=prompt;return}
        scope.launch {
            try {openChatDraft(context,chatGptShareIntent(prompt,shareSubject))}
            catch(_:ActivityNotFoundException){pendingShare=prompt}
            catch(_:SecurityException){pendingShare=prompt}
            catch(e:IllegalStateException){Toast.makeText(context,e.message,Toast.LENGTH_LONG).show()}
        }
    }
    BackHandler {
        if(referenceHistory.isNotEmpty())returnToReference()
        else {save();onBack()}
    }
    val aiSparkle=if(style.theme=="Night")Color(0xFFA8C69F) else Color(0xFF54734F)
    val aiBackground=when(style.theme){"Night"->Color(0xFF2D4035);"Sepia"->Color(0xFFE5E7D5);else->Color(0xFFE5EDE0)}
    val paper=when(style.theme){"Night"->Color(0xFF1C2522);"Sepia"->Color(0xFFF0E5D0);else->Color(0xFFFBFAF6)}
    Column(Modifier.fillMaxSize().background(paper)) {
        if(chrome && !imageViewerOpen)Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            IconButton(onClick={save();onBack()},modifier=Modifier.semantics{contentDescription="Back to library"}){Glyph("back")}
            Column(Modifier.weight(1f)) {Text(doc.book.title,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=14.sp,fontWeight=FontWeight.Medium);Text(label,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            IconButton(onClick={repo.toggleBookmark(doc.book,label,p,doc);bookmarkRevision++},modifier=Modifier.semantics{contentDescription=if(saved)"Remove bookmark" else "Bookmark this page"}){Glyph(if(saved)"saved" else "bookmark")}
        }
        if(referenceHistory.isNotEmpty() && !imageViewerOpen) {
            TextButton(onClick={returnToReference()},modifier=Modifier.padding(horizontal=12.dp)) {Text("← Back to reference")}
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            rendered?.let { page -> ReaderWebView(doc,repo,page.third,page.second,Modifier.fillMaxSize(),if(page.first==pageKey)update else null,
                onPosition={fraction,unit,version ->
                    if(version==navigationVersion && page.first==pageKey) {
                    // A heading is a one-time destination. Later background page
                    // refreshes should keep the reader's latest scroll position.
                    if(anchor.startsWith("head:") || anchor.startsWith("toc:") || anchor.startsWith("image:"))anchor=""
                    if(pagedBook) {
                        doc.readingPages.firstOrNull{it.id==unit}?.let{page->p=p.copy(fraction=fraction,chapterId=page.chapterId,readingPageId=page.id)}
                    } else {
                    val detected=unit.takeIf {it in doc.questions} ?: doc.questions.firstOrNull {doc.units[it]?.answerId==unit} ?: p.questionId
                    p=p.copy(fraction=fraction,questionId=detected,chapterId=if(p.questionMode)doc.units[detected]?.section ?: p.chapterId else p.chapterId)
                    }
                    save()
                    }
                },onToggle={chrome=!chrome},onLoaded={version->if(version==navigationVersion && page.first==pageKey)loading=false},onLink={id,fragment->
                    if(fragment in doc.units) {
                        referenceHistory.add(p)
                        move(p.copy(chapterId=id,questionMode=false,fraction=0f),fragment)
                    } else move(p.copy(chapterId=id,fraction=0f),fragment)
                },
                figureTool={path,preview->SingleFigureAction(doc.canonical,path,preview)},
                onImageViewer={imageViewerOpen=it},onImagePage=::jumpToImage,onBox=::studyBox,onEquation={id ->
                    doc.equations[id]?.let { equation ->
                        val unit=doc.units.getValue(equation.unitId)
                        val page=doc.readingPages.firstOrNull{unit.id in it.unitIds}
                        referenceHistory.add(p)
                        move(p.copy(chapterId=unit.section,questionMode=false,readingPageId=page?.id.orEmpty(),fraction=0f),id)
                    }
                }) }
            if(loading)CircularProgressIndicator(Modifier.align(Alignment.Center).size(24.dp).semantics{contentDescription="Loading book"},strokeWidth=2.dp)
        }
        if(chrome && !imageViewerOpen) {
            LinearProgressIndicator(progress={((index+p.fraction)/count).coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(2.dp),trackColor=MaterialTheme.colorScheme.surfaceVariant)
            Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
                Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically) {
                if(!p.questionMode)IconButton(onClick={step(-1)},enabled=index>0,modifier=Modifier.semantics{contentDescription=if(pagedBook)"Previous section" else "Previous chapter"}){Glyph("back")}
                Text("${index+1} / $count",modifier=Modifier.padding(start=if(p.questionMode)16.dp else 0.dp),fontSize=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                }
                if(!p.questionMode || doc.units[p.questionId]?.kind in listOf("question","case"))IconButton(onClick={sheet="ai"},enabled=!loading && !preparingShare && repair.held==null,
                    modifier=Modifier.shadow(3.dp,RoundedCornerShape(50)).background(aiBackground,RoundedCornerShape(50)).semantics{contentDescription="Explain ${if(p.questionMode)doc.subject else "section"} with ChatGPT"}){Glyph("ai",color=aiSparkle)}
                Row(Modifier.weight(1f),horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically) {
                IconButton(onClick={sheet="contents"},modifier=Modifier.semantics{contentDescription="Contents and search"}){Glyph("list")}
                TextButton(onClick={sheet="style"},modifier=Modifier.width(48.dp),contentPadding=PaddingValues(horizontal=0.dp)){Text("Aa",fontFamily=FontFamily.Serif,fontSize=22.sp)}

                if(!p.questionMode)IconButton(onClick={step(1)},enabled=index<count-1,modifier=Modifier.semantics{contentDescription=if(pagedBook)"Next section" else "Next chapter"}){Glyph("next")}
                }
            }
        }
    }
    pendingShare?.let { prompt ->
        AlertDialog(onDismissRequest={pendingShare=null},
            title={Text("Share this ${if(p.questionMode)doc.subject else "section"}")},
            text={Text(if(prompt.length>100_000)"This text is too long to share directly. Copy the full prepared prompt and paste it into ChatGPT."
                else "ChatGPT isn't installed or can't receive shared text on this device. Copy the prepared prompt and paste it into ChatGPT, or share it with another app.")},
            confirmButton={TextButton(onClick={
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(shareSubject,prompt))
                pendingShare=null
                Toast.makeText(context,"Study prompt copied",Toast.LENGTH_SHORT).show()
            }){Text("Copy prompt")}},
            dismissButton={if(prompt.length<=100_000)TextButton(onClick={
                try {context.startActivity(Intent.createChooser(chatGptShareIntent(prompt,shareSubject).setPackage(null),"Share study prompt"));pendingShare=null}
                catch(_:ActivityNotFoundException){Toast.makeText(context,"No compatible sharing app is installed",Toast.LENGTH_SHORT).show()}
            }){Text("Other apps")}})
    }
    editingId?.let { id ->
        doc.canonical.readingPages.firstOrNull{it.id==id}?.let { page ->
            ImprovePageDialog(doc.canonical,page,repo,style,dismiss={editingId=null},refresh={
                rendered=null;navigationVersion++;editVersion++;loading=true
            },saved={
                editingId=null
                if(doc.layout==null)p=doc.readingPosition(p.copy(questionMode=false),page.id)
                save()
                anchor=""
                rendered=null
                navigationVersion++
                editVersion++
                loading=true
                Toast.makeText(context,if(doc.canonical.edits.changed(page))"Improved page saved" else "Original page restored",Toast.LENGTH_SHORT).show()
            })
        }
    }
    if(sheet.isNotEmpty())ModalBottomSheet(onDismissRequest={sheet=""},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true)) {
        if(sheet=="style")StylePanel(style,onStyle,doc.questions.isNotEmpty(),p.questionMode,doc.pageLabel){questionMode ->
            if(questionMode!=p.questionMode){
                if(!questionMode)move(p.copy(questionMode=false,fraction=0f),p.questionId)
                else {
                    val q=doc.questionForPosition(p)
                    move(p.copy(questionMode=true,questionId=q,chapterId=doc.units.getValue(q).section,fraction=0f))
                }
            }
            sheet=""
        }
        else if(sheet=="ai") {
            if(p.questionMode)AiOptionsPanel(doc.units[p.questionId]?.title.orEmpty(),doc.subject){option ->
                val prompt=questionExplanationPrompt(doc,p.questionId,option)
                sheet="";save();sharePrompt(prompt)
            } else SectionAiOptionsPanel(label,doc,repo,p,{save();sheet=""},if(pagedBook) ({
                save()
                editingId=doc.persisted(p).readingPageId
                sheet=""
            }) else null){option ->
                val selectedPosition=p
                sheet="";preparingShare=true;save(selectedPosition)
                scope.launch {
                    try {
                        val prompt=withContext(Dispatchers.IO){sectionExplanationPrompt(doc,selectedPosition,option){selectedChapter ->
                            BookPaths.resolve(repo.folder(doc.book),selectedChapter.path).readText()
                        }}
                        sharePrompt(prompt)
                    } catch(_:java.io.IOException) {
                        Toast.makeText(context,"Couldn't read this section. Please try again.",Toast.LENGTH_SHORT).show()
                    } finally {preparingShare=false}
                }
            }
        }
        else ContentsPanel(doc,repo,marks,p,onSelect={position,target->move(position,target);sheet=""})
    }
}

@Composable private fun SectionAiOptionsPanel(sectionTitle:String,doc:Document,repo:BookRepository,position:Position,started:()->Unit,
    improve:(()->Unit)?,onSelect:(SectionExplanationOption)->Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(bottom=24.dp)) {
        Text("Study this section",fontFamily=FontFamily.Serif,fontSize=25.sp)
        Text(sectionTitle,modifier=Modifier.padding(top=6.dp,bottom=16.dp),color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp)
        if(doc.science?.compact==true)Text("Compact edition · Original OCR and replaced figures have been removed from this tablet.",color=Muted)
        if(improve!=null && doc.science?.compact!=true)ListItem(headlineContent={Text(if(doc.layout==null)"Improve this reading page" else "Improve source page",fontWeight=FontWeight.Medium)},
            supportingContent={Text(if(doc.layout==null)"Redesign the layout, highlight results and clean up OCR"
                else "Edits apply to the source page at your position. Changing the text resets the organized layout.")},
            trailingContent={Glyph("next")},modifier=Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable{improve()},
            colors=ListItemDefaults.colors(containerColor=MaterialTheme.colorScheme.secondaryContainer))
        if(improve!=null)WholeBookAction(doc.canonical,repo,position.readingPageId,started)
        SectionExplanationOption.entries.forEach { option ->
            ListItem(headlineContent={Text(option.title)},supportingContent={Text(option.subtitle)},
                trailingContent={Glyph("next")},modifier=Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable{onSelect(option)},
                colors=ListItemDefaults.colors(containerColor=Color.Transparent))
        }
        Text("Share the current section and your chosen study prompt with ChatGPT.",modifier=Modifier.padding(top=16.dp),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun AiOptionsPanel(questionTitle:String,subject:String,onSelect:(ExplanationOption)->Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(bottom=24.dp)) {
        Text("Understand this $subject",fontFamily=FontFamily.Serif,fontSize=25.sp)
        Text(questionTitle,modifier=Modifier.padding(top=6.dp,bottom=16.dp),color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=13.sp)
        ExplanationOption.entries.forEach { option ->
            ListItem(headlineContent={Text(option.title.replace("question",subject))},supportingContent={Text(option.subtitle)},
                trailingContent={Glyph("next")},modifier=Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable{onSelect(option)},
                colors=ListItemDefaults.colors(containerColor=Color.Transparent))
        }
        Text("Choose an option to share a prepared prompt with ChatGPT.",modifier=Modifier.padding(top=16.dp),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable private fun StylePanel(style:ReadingStyle,onStyle:(ReadingStyle)->Unit,hasQuestions:Boolean,questionMode:Boolean,pageLabel:String,onMode:(Boolean)->Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(bottom=32.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("Make yourself comfortable",fontFamily=FontFamily.Serif,fontSize=25.sp)
        if(hasQuestions){
            Text("Reading mode",fontSize=13.sp)
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                FilterChip(!questionMode,{onMode(false)},label={Text("Book")})
                FilterChip(questionMode,{onMode(true)},label={Text(pageLabel)})
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){listOf("Paper","Sepia","Night").forEach{theme->FilterChip(style.theme==theme,{onStyle(style.copy(theme=theme))},label={Text(theme)})}}
        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){FilterChip(style.serif,{onStyle(style.copy(serif=true))},label={Text("Serif",fontFamily=FontFamily.Serif)});FilterChip(!style.serif,{onStyle(style.copy(serif=false))},label={Text("Sans serif")})}
        Text("Text size · ${style.fontSize}",fontSize=13.sp)
        Slider(style.fontSize.toFloat(),{onStyle(style.copy(fontSize=it.roundToInt()))},valueRange=14f..32f,steps=17,modifier=Modifier.semantics{contentDescription="Text size"})
        Text("Line spacing",fontSize=13.sp)
        Slider(style.lineHeight,{onStyle(style.copy(lineHeight=it))},valueRange=1.3f..2.2f,steps=8,modifier=Modifier.semantics{contentDescription="Line spacing"})
        Text("Page margins",fontSize=13.sp)
        Slider(style.margin.toFloat(),{onStyle(style.copy(margin=it.roundToInt()))},valueRange=12f..48f,steps=8,modifier=Modifier.semantics{contentDescription="Page margins"})
    }
}

@Composable private fun ContentsPanel(doc:Document,repo:BookRepository,marks:List<Bookmark>,p:Position,onSelect:(Position,String)->Unit) {
    val printed=doc.science?.printedContents.orEmpty()
    val version by doc.edits.navigationVersion.collectAsState()
    val repaired by produceState(RepairOutline(emptyList(),false),doc,version) {
        value=withContext(Dispatchers.Default){RepairContents.build(doc.canonical)}
    }
    val original=if(printed.isEmpty())listOf("Chapters") else listOf("Contents","Sections")
    val organized=doc.layout
    val tabs=(if(organized==null)emptyList() else listOf("Organized","Reading pages"))+when{
        repaired.rows.isEmpty()->original
        repaired.complete->listOf("Repaired")+original
        else->original+"Repaired"
    }
    var choice by remember(doc) {mutableStateOf<String?>(null)}
    val tab=choice?.takeUnless{it=="Repaired" && repaired.rows.isEmpty()} ?: tabs.first()
    val usePrinted=tab=="Contents"
    val detected=tab=="Repaired"
    val entries=remember(tab,doc,repaired){
        when{
            organized!=null && (tab=="Organized" || usePrinted && organized.plan.verifiedContents)->organized.outline
            organized!=null && tab=="Reading pages"->doc.readingPages.map{ScienceHeading(it.id,null,it.title,it.id,0)}
            else->(when{detected->repaired.rows; usePrinted->printed; else->doc.science?.outline.orEmpty()})
                .map{organized?.remap(it) ?: it}
        }
    }
    val tree=remember(entries){entries.groupBy{it.parent}}
    val numbers=remember(doc){doc.readingPages.mapIndexed{i,page->page.id to i+1}.toMap()}
    var expanded by remember(doc,tab) { mutableStateOf(emptySet<String>()) }
    fun jump(node:ScienceHeading){
        val pos=doc.readingPosition(p.copy(questionMode=false),node.pageId)
        onSelect(pos.copy(fraction=node.fraction),node.anchor.ifEmpty{if(node.fraction>0f)"toc:"+node.title else ""})
    }
    val visible=remember(tree,expanded) {
        val rows=mutableListOf<Pair<ScienceHeading,Int>>()
        fun children(parent:String?,level:Int) {
            for(row in tree[parent].orEmpty()) {
                rows.add(row to level)
                if(row.id in expanded)children(row.id,level+1)
            }
        }
        children(null,0)
        rows
    }
    var expandedChapter by remember { mutableStateOf<String?>(null) }
    var query by remember {mutableStateOf("")}
    var hits by remember {mutableStateOf<List<SearchHit>>(emptyList())}
    var searching by remember {mutableStateOf(false)}
    LaunchedEffect(query,tab) {
        if(query.length<2){hits=emptyList();searching=false;return@LaunchedEffect}
        searching=true
        delay(250)
        hits=withContext(Dispatchers.IO) { repo.search(doc,query) }
        searching=false
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight(.88f).padding(horizontal=20.dp)) {
        Text("Inside this book",fontFamily=FontFamily.Serif,fontSize=26.sp)
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth().padding(vertical=16.dp),placeholder={Text("Search this book")},leadingIcon={Glyph("search")},singleLine=true,shape=RoundedCornerShape(12.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            (tabs+listOf("Bookmarks")+if(doc.questions.isNotEmpty())listOf(doc.pageLabel)else emptyList()).forEach {t->
                FilterChip(tab==t,{choice=t;query=""},label={Text(t,fontSize=12.sp)})
            }
        }
        if(query.length<2 && tab in tabs && (doc.science!=null || detected || tab=="Organized" || tab=="Reading pages")){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                doc.science?.contentsPage?.let{source->
                    TextButton(onClick={jump(organized?.remap(source) ?: source)}){Text("Open book’s contents",fontSize=13.sp)}
                }
                Spacer(Modifier.weight(1f))
                val parents=remember(tree){tree.keys.filterNotNull().toSet()}
                if(parents.isNotEmpty()){
                    val all=expanded.containsAll(parents)
                    TextButton(onClick={expanded=if(all)emptySet() else parents}){
                        Text(if(all)"Collapse all" else "Expand all",fontSize=13.sp)
                    }
                }
            }
            if(detected && !repaired.complete)Text("Headings from repaired pages so far. The original navigation stays available.",
                fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(usePrinted && organized?.plan?.verifiedContents!=true && (doc.science?.unmatchedContents ?: 0)>0)Text("Matched entries only. See Sections for the full outline.",
                fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val listState=remember(tab,query){androidx.compose.foundation.lazy.LazyListState()}
        LazyColumn(Modifier.weight(1f),state=listState,contentPadding=PaddingValues(bottom=32.dp)) {
            if(query.length>=2) {
                if(searching)item{LinearProgressIndicator(Modifier.fillMaxWidth())}
                else if(hits.isEmpty())item{Text("No matching passages.",Modifier.padding(vertical=24.dp))}
                items(hits){h->ListItem(headlineContent={Text(h.label)},supportingContent={Text(h.snippet,maxLines=3,overflow=TextOverflow.Ellipsis)},modifier=Modifier.clickable{
                    onSelect(p.copy(chapterId=h.chapter,questionId=if(h.question)h.unit else p.questionId,questionMode=false,fraction=0f),h.unit.ifEmpty{"search:$query"})
                });HorizontalDivider()}
            } else when(tab) {
                "Bookmarks" -> {if(marks.isEmpty())item{Text("No bookmarks in this book yet.",Modifier.padding(vertical=24.dp))}
                    items(marks,key={it.id}){m->ListItem(headlineContent={Text(m.label)},leadingContent={Glyph("bookmark")},modifier=Modifier.clickable{onSelect(m.position,"")})}}
                doc.pageLabel -> items(doc.questions,key={it}) {id->val q=doc.units.getValue(id);ListItem(headlineContent={Text(q.title)},supportingContent={Text(q.markdown.replace(Regex("[#*$]"),""),maxLines=2,overflow=TextOverflow.Ellipsis)},modifier=Modifier.clickable{onSelect(p.copy(chapterId=q.section,questionId=id,questionMode=true,fraction=0f),"")});HorizontalDivider()}
                else -> if(doc.science!=null || detected || tab=="Organized" || tab=="Reading pages") items(visible,key={it.first.id}) { (node,level) ->
                    val branch=tree.containsKey(node.id)
                    val opened=node.id in expanded
                    val selected=node.pageId==p.readingPageId
                    fun toggle(){expanded=if(opened)expanded-node.id else expanded+node.id}
                    ListItem(
                        headlineContent={Text(node.title,fontWeight=if(branch)FontWeight.SemiBold else FontWeight.Normal)},
                        supportingContent={Column{
                            if(tab=="Reading pages")organized?.sectionContext(node.pageId)?.let{Text(it,fontSize=13.sp)}
                            Text(when{
                            node.folio.isNotEmpty()->"Book p. "+node.folio+"   ·   PDF "+node.pdf
                            detected || organized!=null->"Reading page "+numbers[node.pageId]+(doc.science?.let{"   ·   "+(organized?.pdfRange(node.pageId) ?: it.pdfRange(node.pageId))} ?: "")
                            else->"PDF "+node.pdf
                        },fontSize=12.sp)}},
                        trailingContent={
                            if(branch)IconButton(onClick={toggle()},modifier=Modifier.semantics {
                                contentDescription=(if(opened)"Collapse " else "Expand ")+node.title
                            }) { Text(if(opened)"▾" else "▸",fontSize=22.sp) }
                            else if(selected)Glyph("check")
                        },
                        modifier=Modifier.padding(start=(level.coerceAtMost(4)*14).dp).clickable {
                            if(branch && !usePrinted && !detected && tab!="Organized")toggle() else jump(node)
                        }
                    )
                    HorizontalDivider()
                } else doc.chapters.forEach { c ->
                    val readingPages=doc.readingPages.filter{it.chapterId==c.id}
                    item(key=c.id) { ListItem(headlineContent={Text(c.title)},trailingContent={
                        if(c.subsections.isNotEmpty() || readingPages.isNotEmpty())Text(if(expandedChapter==c.id) "▾" else "▸")
                        else if(c.id==p.chapterId)Glyph("check")
                    },modifier=Modifier.clickable{
                    if(c.subsections.isNotEmpty() || readingPages.isNotEmpty()) {
                        expandedChapter=if(expandedChapter==c.id)null else c.id
                        return@clickable
                    }
                    val firstQuestion=doc.questions.firstOrNull {doc.units[it]?.section==c.id}
                    val keepQuestionMode=p.questionMode && firstQuestion!=null
                    onSelect(p.copy(chapterId=c.id,questionId=if(keepQuestionMode)firstQuestion!! else p.questionId,
                        questionMode=keepQuestionMode,fraction=0f),"")
                });HorizontalDivider()}
                    if(expandedChapter==c.id && readingPages.isNotEmpty()) items(readingPages,key={"reading-page-${it.id}"}) { page ->
                        ListItem(headlineContent={Text(page.title)},trailingContent={if(!p.questionMode && page.id==p.readingPageId)Glyph("check")},
                            modifier=Modifier.padding(start=20.dp).clickable {
                                onSelect(p.copy(chapterId=c.id,readingPageId=page.id,questionMode=false,fraction=0f),"")
                            })
                    }
                    if(expandedChapter==c.id) items(c.subsections,key={it.firstQuestion}) { sub ->
                        ListItem(headlineContent={Text(sub.title)},modifier=Modifier.padding(start=20.dp).clickable {
                            onSelect(p.copy(chapterId=c.id,questionId=sub.firstQuestion,fraction=0f),
                                if(p.questionMode) "" else sub.firstQuestion)
                        })
                    }
                }
            }
        }
    }
}
