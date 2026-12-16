package com.qbook.reader

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import android.os.SystemClock
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.Before
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.runner.RunWith
import org.junit.Assert.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ReaderSmokeTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private fun requireBundledBooks() {
        org.junit.Assume.assumeTrue("Requires the local book collection",
            compose.activity.assets.list("books").orEmpty().isNotEmpty())
    }

    @Before fun resetReadingPreferences() {
        compose.activity.getSharedPreferences("reading",android.content.Context.MODE_PRIVATE).edit().clear().commit()
        compose.activityRule.scenario.recreate()
    }
    private fun screenshot(name:String) {
        compose.waitForIdle()
        Thread.sleep(500)
        val output=InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
        val folder=if(output!=null)File(output) else compose.activity.getExternalFilesDir("screenshots")!!;folder.mkdirs()
        InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()?.let { bitmap ->
            File(folder,"$name.png").outputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)}
        }
    }
    private fun waitText(text:String) { compose.waitUntil(20000){compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()} }
    private fun clickText(text:String) {waitText(text);compose.onAllNodesWithText(text).onFirst().performClick()}
    private fun openLibraryBook(title:String) {
        compose.waitUntil(20000){compose.onAllNodesWithContentDescription("Import a book").fetchSemanticsNodes().isNotEmpty()}
        compose.onNode(hasSetTextAction()).performTextReplacement(title)
        val bookTitle=hasText(title) and !hasSetTextAction()
        compose.waitUntil(20000){compose.onAllNodes(bookTitle).fetchSemanticsNodes().isNotEmpty()}
        compose.onAllNodes(bookTitle).onFirst().performClick()
    }
    private fun readerReady() { compose.waitUntil(15000){js("document.documentElement?.dataset.ready",navigationPoll=true)=="\"true\""};compose.waitUntil(5000){compose.onAllNodesWithContentDescription("Loading book").fetchSemanticsNodes().isEmpty()} }
    private fun web(view:View):WebView? = if(view is WebView)view else if(view is ViewGroup)(0 until view.childCount).firstNotNullOfOrNull {web(view.getChildAt(it))} else null
    private fun js(script:String,navigationPoll:Boolean=false):String {
        val latch=CountDownLatch(1);var result=""
        // A held pointer can keep the instrumentation idle barrier busy. Inspect
        // the WebView directly on the UI queue, including during drag assertions.
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val activity=androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull()
            val w=activity?.let{web(it.window.decorView)}
            if(w==null){result="NO_WEBVIEW";latch.countDown()} else w.evaluateJavascript(script){result=it;latch.countDown()}
        }
        // Navigating can discard an evaluateJavascript callback with the old document.
        // Only read-only readiness polls retry; mutating script calls still fail on timeout.
        val completed=latch.await(if(navigationPoll)1 else 10,TimeUnit.SECONDS)
        if(!completed && navigationPoll)return "NAVIGATING"
        assertTrue(completed);return result
    }
    private fun swipeQuestion(up:Boolean, horizontal:Boolean=false, distance:Float=1f, horizontalY:Float=.5f, beforeRelease:(()->Unit)?=null) {
        var x=0f;var start=0f;var end=0f
        compose.activityRule.scenario.onActivity { activity ->
            val w=web(activity.window.decorView)!!;val location=IntArray(2);w.getLocationOnScreen(location)
            x=if(horizontal)location[1]+w.height*horizontalY else location[0]+w.width*.5f
            start=if(horizontal)location[0]+w.width*(if(up).25f else .75f) else location[1]+w.height*(if(up).72f else .25f)
            end=if(horizontal)location[0]+w.width*(if(up).75f else .25f) else location[1]+w.height*(if(up).25f else .72f)
        }
        end=start+(end-start)*distance
        val down=SystemClock.uptimeMillis();val instrumentation=InstrumentationRegistry.getInstrumentation()
        fun send(action:Int,y:Float) {val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,if(horizontal)y else x,if(horizontal)x else y,0);instrumentation.sendPointerSync(e);e.recycle()}
        send(MotionEvent.ACTION_DOWN,start)
        for(i in 1..20){SystemClock.sleep(12);send(MotionEvent.ACTION_MOVE,start+(end-start)*i/20)}
        beforeRelease?.invoke()
        send(MotionEvent.ACTION_UP,end)
    }
    private fun activeQuestion(id:String) {
        try {compose.waitUntil(10000){js("document.querySelector('#question-feed')?.dataset.activeQuestion",navigationPoll=true)=="\"$id\""}}
        catch(e:Throwable){throw AssertionError(js("(()=>{const f=document.querySelector('#question-feed');return JSON.stringify({expected:'$id',actual:f?.dataset.activeQuestion,height:f?.clientHeight,scrollHeight:f?.scrollHeight,top:f?.scrollTop,innerHeight,css:f?getComputedStyle(f).height:'none',pageHeight:f?.firstElementChild.getBoundingClientRect().height,children:f?.children.length})})()"),e)}
    }
    private fun tapWebElement(selector:String, twice:Boolean=false) {
        val bounds=org.json.JSONArray(js("(()=>{const r=document.querySelector(${org.json.JSONObject.quote(selector)}).getBoundingClientRect();return [r.x+r.width/2,r.y+r.height/2,innerWidth];})()"))
        var x=0f;var y=0f
        compose.activityRule.scenario.onActivity { activity ->
            val w=web(activity.window.decorView)!!;val location=IntArray(2);w.getLocationOnScreen(location)
            val scale=w.width/bounds.getDouble(2)
            x=(location[0]+bounds.getDouble(0)*scale).toFloat();y=(location[1]+bounds.getDouble(1)*scale).toFloat()
        }
        repeat(if(twice)2 else 1) {
            val down=SystemClock.uptimeMillis()
            for(action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0)
                InstrumentationRegistry.getInstrumentation().sendPointerSync(e);e.recycle();SystemClock.sleep(45)
            }
        }
    }
    private fun pinchImage() {
        var centerX=0f;var centerY=0f;var width=0f
        compose.activityRule.scenario.onActivity { activity ->
            val w=web(activity.window.decorView)!!;val location=IntArray(2);w.getLocationOnScreen(location)
            centerX=location[0]+w.width*.5f;centerY=location[1]+w.height*.5f;width=w.width.toFloat()
        }
        val down=SystemClock.uptimeMillis()
        val properties=Array(2){i->MotionEvent.PointerProperties().apply{id=i;toolType=MotionEvent.TOOL_TYPE_FINGER}}
        fun send(action:Int,count:Int,span:Float) {
            val coords=Array(2){i->MotionEvent.PointerCoords().apply{x=centerX+(if(i==0)-1 else 1)*span;y=centerY;pressure=1f;size=.1f}}
            val e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,count,properties,coords,0,0,1f,1f,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0)
            InstrumentationRegistry.getInstrumentation().sendPointerSync(e);e.recycle()
        }
        send(MotionEvent.ACTION_DOWN,1,width*.12f)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),2,width*.12f)
        for(i in 1..20){SystemClock.sleep(15);send(MotionEvent.ACTION_MOVE,2,width*(.12f+.18f*i/20))}
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),2,width*.3f)
        send(MotionEvent.ACTION_UP,1,width*.3f)
    }
    private fun imageOpen() {
        compose.waitUntil(5000){js("document.getElementById('imageDialog').open && document.getElementById('largeImage').complete && document.getElementById('largeImage').naturalWidth>0")=="true"}
        compose.waitUntil(5000){compose.onAllNodesWithContentDescription("Back to library").fetchSemanticsNodes().isEmpty()}
        // Wait for the native bars' resize before injecting screen coordinates.
        SystemClock.sleep(350)
        assertEquals("true",js("(()=>{const r=document.getElementById('imageDialog').getBoundingClientRect();return Math.abs(r.height-innerHeight)<2&&Math.abs(r.width-innerWidth)<2;})()"))
    }
    private fun imageClosed() {
        compose.waitUntil(5000){js("!QbookImageViewer.busy && !document.getElementById('imageDialog').open")=="true"}
        compose.onNodeWithContentDescription("Back to library").assertExists()
    }
    @Test fun libraryDefersExtractionAndPreservesProgressAndRemovals() {
        val base=compose.activity.applicationContext
        val sandbox=File(base.cacheDir,"library-audit-${java.util.UUID.randomUUID()}").apply{mkdirs()}
        val preferences="library-audit-${sandbox.name}"
        val isolated=object:android.content.ContextWrapper(base) {
            override fun getFilesDir()=File(sandbox,"files").apply{mkdirs()}
            override fun getCacheDir()=File(sandbox,"cache").apply{mkdirs()}
            override fun getSharedPreferences(name:String,mode:Int)=base.getSharedPreferences(preferences,mode)
        }
        try {
            val repo=BookRepository(isolated)
            val started=SystemClock.elapsedRealtime()
            val books=repo.initialize()
            if (isolated.assets.list("books").orEmpty().isEmpty()) {
                assertTrue(books.isEmpty())
                assertTrue(repo.root.listFiles().orEmpty().isEmpty())
                return
            }
            assertEquals(14,books.size)
            assertTrue(repo.root.listFiles().orEmpty().isEmpty())
            val book=books.single{it.id=="epi-python"}
            repo.savePosition(book.id,Position(chapterId="chapter-5",fraction=.5f,updated=1))
            assertTrue(repo.snapshot().progress.getValue(book.id)>0)
            assertTrue(repo.root.listFiles().orEmpty().isEmpty())
            assertNotNull(repo.coverBytes(book))
            android.util.Log.i("QbookPerformance","Catalog and progress ready in ${SystemClock.elapsedRealtime()-started} ms; no bundles extracted")
            val removed=books.single{it.id=="ace-data-science-interview"}
            repo.remove(removed)
            assertFalse(BookRepository(isolated).initialize().any{it.id==removed.id})
            val doc=repo.load(book)
            assertEquals(307,doc.readingPages.size)
            assertEquals(listOf(book.id),repo.root.listFiles().orEmpty().map{it.name})
            val saved=repo.position(book.id)
            assertEquals(saved,BookRepository(isolated).snapshot().positions[book.id])
            assertEquals(book.added,repo.library().single{it.id==book.id}.added)
        } finally {sandbox.deleteRecursively();base.deleteSharedPreferences(preferences)}
    }

    @Test fun readerButtonsAndSettingsReuseDocumentWithOnlyNearbyContent() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="epi-python"}
        val doc=repo.load(book)
        val page=doc.readingPages.single{it.id=="section-lesson-76"}
        val payload=readerPayload(doc,repo,Position(chapterId=page.chapterId,readingPageId=page.id),ReadingStyle(),false,"")
        assertEquals(3,payload.getJSONArray("pages").length())
        assertTrue(payload.toString().toByteArray().size<150000)
        android.util.Log.i("QbookPerformance","EPI initial payload: ${payload.toString().toByteArray().size} bytes")
        repo.savePosition(book.id,Position(chapterId=page.chapterId,readingPageId=page.id))
        waitText("Search your books");compose.onNode(hasSetTextAction()).performTextInput("Elements")
        openLibraryBook(book.title);readerReady();activeQuestion(page.id)
        js("window.documentSentinel='retained';window.firstCode=document.querySelector('[data-question=\"${page.id}\"] pre code')")
        assertEquals("true",js("BOOK_DATA.feed.every(p=>!p.blocks&&!p.markdown)&&BOOK_DATA.pages.length===0"))
        val next=doc.readingPages[doc.readingPages.indexOf(page)+1]
        compose.onNodeWithContentDescription("Next section").performClick()
        try {readerReady();activeQuestion(next.id)} catch(error:Throwable) {
            throw AssertionError(js("JSON.stringify({version:BOOK_DATA.navigationVersion,ready:document.documentElement.dataset.ready,active:document.getElementById('question-feed').dataset.activeQuestion,update:typeof qbookUpdate,images:Array.from(document.querySelectorAll('img'),i=>({src:i.getAttribute('src'),complete:i.complete,width:i.naturalWidth}))})"),error)
        }
        compose.onNodeWithContentDescription("Previous section").performClick();readerReady();activeQuestion(page.id)
        assertEquals("\"retained\"",js("window.documentSentinel"))
        assertEquals("true",js("window.firstCode===document.querySelector('[data-question=\"${page.id}\"] pre code')"))
        clickText("Aa");clickText("Night");androidx.test.espresso.Espresso.pressBack();readerReady()
        assertEquals("\"Night\"",js("document.documentElement.dataset.theme"))
        assertEquals("true",js("window.firstCode===document.querySelector('[data-question=\"${page.id}\"] pre code')"))
        val far=doc.readingPages.last()
        js("window.qbookUpdate({style:BOOK_DATA.style,navigation:{version:BOOK_DATA.navigationVersion+1,id:'${far.id}',fraction:0,anchor:''}})")
        compose.waitUntil(10000){js("document.getElementById('question-feed').dataset.activeQuestion")==org.json.JSONObject.quote(far.id)}
        assertEquals("\"retained\"",js("window.documentSentinel"))
        assertEquals("true",js("document.querySelectorAll('.question-scroll').length<=3"))
        assertEquals("true",js("Array.from(document.querySelector('[data-question=\"${far.id}\"] .question-text').children).length===${far.unitIds.size}"))
    }

    @Test fun bookModeAiSharesAllSixPromptsForTheCurrentSection() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="ace-data-science-interview"}
        val doc=repo.load(book)
        val page=doc.readingPages.single{it.id=="section-lesson-8-005"}
        repo.savePosition(book.id,Position(chapterId=page.chapterId,readingPageId=page.id))
        waitText("Search your books");compose.onNode(hasSetTextAction()).performTextInput("Ace the")
        openLibraryBook(book.title);readerReady();activeQuestion(page.id)
        val clipboard=compose.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        for(option in SectionExplanationOption.entries) {
            compose.onNodeWithContentDescription("Explain section with ChatGPT").performClick()
            SectionExplanationOption.entries.forEach{compose.onNodeWithText(it.title).assertExists()}
            if(option==SectionExplanationOption.EXPLAIN)screenshot("section-ai-options")
            compose.onNodeWithText(option.title).performScrollTo().performClick()
            clickText("Copy prompt")
            val prompt=clipboard.primaryClip!!.getItemAt(0).text.toString()
            assertTrue(prompt.startsWith(option.instruction))
            assertTrue(prompt.contains("Section: ${page.title}"))
            for(id in page.unitIds)assertTrue("Missing subsection $id",prompt.contains(doc.units.getValue(id).markdown.trim()))
            assertFalse(prompt.contains("Section: ${doc.readingPages.first().title}"))
            if(option==SectionExplanationOption.QUIZ) {
                assertTrue(prompt.contains("10 varied study questions"))
                assertTrue(prompt.contains("answer key"))
                assertTrue(prompt.contains("Do not wait for my answers"))
            }
            activeQuestion(page.id)
        }
        // A swipe must update the prompt's section, not reuse the page first loaded.
        val next=doc.readingPages[doc.readingPages.indexOf(page)+1]
        // Swipe over the heading; horizontal gestures inside the SQL tables pan them.
        js("document.querySelector('[data-question=\"${page.id}\"] .question-scroll').scrollTop=0")
        compose.waitForIdle()
        compose.waitUntil(5000){var focused=false;compose.activityRule.scenario.onActivity{focused=it.hasWindowFocus()};focused}
        screenshot("section-ai-before-swipe")
        js("window.aiSwipeEvents=[];for(const t of ['touchstart','touchmove','touchend'])document.addEventListener(t,e=>aiSwipeEvents.push([t,e.target.tagName,e.touches.length]),{capture:true,passive:true})")
        swipeQuestion(false,true,horizontalY=.1f)
        try {activeQuestion(next.id)} catch(e:Throwable) {screenshot("section-ai-swipe-failure");throw AssertionError(js("JSON.stringify({events:window.aiSwipeEvents,active:document.querySelector('#question-feed').dataset.activeQuestion,drag:document.querySelector('#question-feed').dataset.dragging,transition:document.querySelector('#question-feed').dataset.transitioning,left:document.querySelector('#question-feed').scrollLeft})"),e)}
        compose.onNodeWithContentDescription("Explain section with ChatGPT").performClick()
        compose.onNodeWithText("Summarize the key points").performScrollTo().performClick();clickText("Copy prompt")
        val nextPrompt=clipboard.primaryClip!!.getItemAt(0).text.toString()
        assertTrue(nextPrompt.contains("Section: ${next.title}"));assertFalse(nextPrompt.contains("Section: ${page.title}"))
        assertFalse(nextPrompt.contains(doc.units.getValue(page.unitIds.first()).markdown.trim()))
        clickText("Aa");clickText("Questions");readerReady()
        compose.onNodeWithContentDescription("Explain question with ChatGPT").performClick()
        ExplanationOption.entries.forEach{compose.onNodeWithText(it.title).assertExists()}
        compose.onAllNodesWithText("Quiz me").assertCountEquals(0)
        clickText("Give me a hint");clickText("Copy prompt")
        assertTrue(clipboard.primaryClip!!.getItemAt(0).text.toString().startsWith(ExplanationOption.HINT.instruction))
        assertTrue(repo.position(book.id).questionMode)
        val share=chatGptShareIntent("Section prompt","Help me study this section")
        assertEquals("Help me study this section",share.getStringExtra(android.content.Intent.EXTRA_SUBJECT))
    }
    @Test fun stochasticEquationReferencesNavigateAndReturnWithoutOverlap() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="oksendal-stochastic-differential-equations"}
        val doc=repo.load(book)
        assertEquals(694,doc.equations.size)
        repo.savePosition(book.id,Position(chapterId="chapter-3",readingPageId="page-018"))
        waitText("Search your books");compose.onNode(hasSetTextAction()).performTextInput("Stochastic Differential")
        openLibraryBook(book.title);readerReady();activeQuestion("page-018")
        fun cite(id:String):Double {
            val selector="[data-question='page-018'] a[href='#$id']"
            js("document.querySelector(\"$selector\").scrollIntoView({block:'center'})")
            SystemClock.sleep(250)
            val top=js("document.querySelector('[data-question=\"page-018\"] .question-scroll').scrollTop").toDouble()
            tapWebElement(selector)
            compose.waitUntil(10000){js("!!document.getElementById('$id')?.classList.contains('equation-destination')",navigationPoll=true)=="true"}
            readerReady()
            assertEquals("true",js("(()=>{const e=document.getElementById('$id'),r=e.getBoundingClientRect();return e.classList.contains('equation-block')&&r.height>30&&r.top>=0&&r.top<100;})()"))
            return top
        }
        // Numbered formulas remain readable at the largest reader text size.
        js("document.documentElement.style.setProperty('--size','28px')")
        assertEquals("true",js("Array.from(document.querySelectorAll('.equation-block')).every(b=>b.querySelector('.equation-number').getBoundingClientRect().top>=b.querySelector('.katex-display').getBoundingClientRect().bottom-1)"))
        assertTrue(js("document.querySelectorAll('.equation-block').length").toInt()>0)
        assertEquals("0",js("document.querySelectorAll('.katex-error,.katex-display .katex-tag,.katex-display .tag,.equation-anchor').length"))
        js("document.documentElement.style.setProperty('--size','20px')")
        val samePageTop=cite("eq-3-2-2");activeQuestion("page-018")
        screenshot("stochastic-equation-number-and-link")
        clickText("← Back to reference");readerReady();activeQuestion("page-018")
        assertEquals(samePageTop,js("document.querySelector('[data-question=\"page-018\"] .question-scroll').scrollTop").toDouble(),3.0)
        val crossChapterTop=cite("eq-2-2-11");activeQuestion("page-015")
        assertEquals("chapter-2",repo.position(book.id).chapterId)
        assertFalse(repo.position(book.id).questionMode)
        screenshot("stochastic-cross-chapter-equation")
        androidx.test.espresso.Espresso.pressBack();readerReady();activeQuestion("page-018")
        assertEquals(crossChapterTop,js("document.querySelector('[data-question=\"page-018\"] .question-scroll').scrollTop").toDouble(),3.0)
        // Citations in exercises can reach chapter prose, then restore Questions mode.
        compose.onNodeWithContentDescription("Back to library").performClick()
        val question=doc.questions.single{doc.units.getValue(it).title=="Exercise 2.8"}
        repo.savePosition(book.id,Position(chapterId="chapter-2",questionId=question,questionMode=true))
        openLibraryBook(book.title);readerReady();activeQuestion(question)
        val selector="[data-question='$question'] a[href='#eq-2-2-3']"
        js("document.querySelector(\"$selector\").scrollIntoView({block:'center'})")
        SystemClock.sleep(250);tapWebElement(selector)
        compose.waitUntil(10000){js("!!document.getElementById('eq-2-2-3')?.classList.contains('equation-destination')",navigationPoll=true)=="true"}
        readerReady();activeQuestion("page-015")
        clickText("← Back to reference");readerReady();activeQuestion(question)
        assertTrue(repo.position(book.id).questionMode)
        compose.onNodeWithContentDescription("Back to library").performClick()
        repo.savePosition(book.id,Position(chapterId="chapter-5",readingPageId="page-026"))
        openLibraryBook(book.title);readerReady();activeQuestion("page-026")
        val condition="[data-question='page-026'] a[href='#eq-5-2-4']"
        js("document.querySelector(\"$condition\").scrollIntoView({block:'center'})")
        SystemClock.sleep(250);tapWebElement(condition)
        compose.waitUntil(10000){js("!!document.getElementById('eq-5-2-4')?.classList.contains('equation-destination')",navigationPoll=true)=="true"}
        readerReady()
        assertEquals("true",js("document.getElementById('eq-5-2-4').classList.contains('equation-statement')"))
        screenshot("stochastic-numbered-condition")
        androidx.test.espresso.Espresso.pressBack();readerReady();activeQuestion("page-026")
    }
    @Test fun imageViewerSupportsPinchPanAndBackInBothModes() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="epi-python"}
        val doc=repo.load(book);val question="question-4.2"
        repo.savePosition(book.id,Position(chapterId=doc.units.getValue(question).section,questionId=question,questionMode=true))
        waitText("Search your books");compose.onNode(hasSetTextAction()).performTextInput("Elements")
        openLibraryBook(book.title);readerReady();activeQuestion(question)
        val selector="[data-question='$question'] img"
        js("document.querySelector(\"$selector\").scrollIntoView({block:'center'})")
        SystemClock.sleep(300)
        val scrollBefore=js("document.querySelector(\"[data-question='$question'] .question-scroll\").scrollTop").toDouble()
        tapWebElement(selector);imageOpen()
        assertEquals("1",js("Number(document.getElementById('imageDialog').dataset.scale)"))
        pinchImage()
        assertTrue(js("Number(document.getElementById('imageDialog').dataset.scale)").toDouble()>2)
        assertEquals("1",js("visualViewport.scale"))
        val transform=js("document.getElementById('largeImage').style.transform")
        swipeQuestion(false,true)
        assertNotEquals(transform,js("document.getElementById('largeImage').style.transform"))
        activeQuestion(question)
        screenshot("image-viewer-epi-zoomed")
        tapWebElement("#resetImage")
        assertEquals("1",js("Number(document.getElementById('imageDialog').dataset.scale)"))
        tapWebElement("#imageStage",twice=true)
        assertEquals("2.5",js("Number(document.getElementById('imageDialog').dataset.scale)"))
        js("for(let i=0;i<12;i++)document.getElementById('zoomIn').click()")
        assertEquals("8",js("Number(document.getElementById('imageDialog').dataset.scale)"))
        assertEquals("true",js("document.getElementById('zoomIn').disabled"))
        androidx.test.espresso.Espresso.pressBack();imageClosed();activeQuestion(question)
        assertEquals(scrollBefore,js("document.querySelector(\"[data-question='$question'] .question-scroll\").scrollTop").toDouble(),2.0)
        clickText("Aa");clickText("Book");readerReady()
        val page=doc.readingPages.single{question in it.unitIds};activeQuestion(page.id)
        val sectionImage="[data-question='${page.id}'] img"
        js("document.querySelector(\"$sectionImage\").scrollIntoView({block:'center'})")
        SystemClock.sleep(300)
        tapWebElement(sectionImage);imageOpen()
        assertEquals("1",js("Number(document.getElementById('imageDialog').dataset.scale)"))
        tapWebElement("#zoomIn")
        assertEquals("1.5",js("Number(document.getElementById('imageDialog').dataset.scale)"))
        screenshot("image-viewer-epi-section")
        tapWebElement("#closeImage");imageClosed();activeQuestion(page.id)
        assertFalse(repo.position(book.id).questionMode)
        swipeQuestion(false,true)
        activeQuestion(doc.readingPages[doc.readingPages.indexOf(page)+1].id)
    }
    @Test fun imageViewerPreservesChapterPositionAndSupportsRasterImages() {
        val repo=BookRepository(compose.activity)
        val fixture=File(compose.activity.cacheDir,"image-viewer.qbook")
        val markdown="# Image viewer\n\n"+"A paragraph before the illustrations.\n\n".repeat(18)+
            "![Raster diagram](assets/diagram.png)\n\n![Tall vector diagram](assets/diagram.svg)\n\nEnd of chapter."
        val manifest=org.json.JSONObject().put("schemaVersion",1).put("title","Image viewer fixture")
            .put("readingOrder",org.json.JSONArray(listOf("illustrations")))
            .put("sections",org.json.JSONArray().put(org.json.JSONObject().put("id","chapter").put("title","Illustrations")))
            .put("units",org.json.JSONArray().put(org.json.JSONObject().put("id","illustrations").put("sectionId","chapter").put("markdown",markdown)))
        ZipOutputStream(fixture.outputStream()).use{z->
            z.putNextEntry(ZipEntry("book.json"));z.write(manifest.toString().toByteArray());z.closeEntry()
            z.putNextEntry(ZipEntry("assets/diagram.svg"));z.write("""<svg xmlns="http://www.w3.org/2000/svg" width="300" height="1000"><rect width="300" height="1000" fill="#e0f0df"/><circle cx="150" cy="500" r="100" fill="#345d50"/></svg>""".toByteArray());z.closeEntry()
            z.putNextEntry(ZipEntry("assets/diagram.png"))
            val bitmap=android.graphics.Bitmap.createBitmap(600,300,android.graphics.Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.rgb(52,93,80));bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,z);bitmap.recycle();z.closeEntry()
        }
        val book=repo.import(Uri.fromFile(fixture));compose.activityRule.scenario.recreate()
        waitText("Search your books");compose.onNode(hasSetTextAction()).performTextInput("Image viewer")
        openLibraryBook(book.title);readerReady()
        assertEquals("null",js("document.getElementById('question-feed')"))
        for(extension in listOf("png","svg")) {
            val selector="#content img[src$='.$extension']"
            js("document.querySelector(\"$selector\").scrollIntoView({block:'center'})")
            SystemClock.sleep(300)
            val scrollBefore=js("scrollY").toDouble()
            assertEquals("\"button\"",js("document.querySelector(\"$selector\").getAttribute('role')"))
            tapWebElement(selector);imageOpen()
            assertEquals("1",js("Number(document.getElementById('imageDialog').dataset.scale)"))
            tapWebElement("#zoomIn");tapWebElement("#zoomOut")
            assertEquals("1",js("Number(document.getElementById('imageDialog').dataset.scale)"))
            assertEquals("true",js("document.getElementById('zoomOut').disabled"))
            if(extension=="svg") {
                tapWebElement("#zoomIn");val before=js("document.getElementById('largeImage').style.transform")
                swipeQuestion(true);assertNotEquals(before,js("document.getElementById('largeImage').style.transform"))
                js("document.getElementById('imageDialog').dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true}))")
            }else tapWebElement("#closeImage")
            imageClosed();assertEquals(scrollBefore,js("scrollY").toDouble(),2.0)
        }
        repo.remove(book);fixture.delete()
    }
    @Test fun codeHighlightingPreservesSourceAndAdaptsToThemes() {
        val repo=BookRepository(compose.activity)
        val python="""
            # Keep literal symbols and indentation when copying
            def price(value):
                '''A note
                spanning two lines.'''

                pattern = r"\${'$'}x${'$'}"
                html = "<script>window.codeExecuted = true</script>"
                return "value < limit & price > 0", 42
        """.trimIndent()
        val snippets=listOf(
            "python" to python,
            "sql" to "SELECT name, COUNT(*) FROM trades WHERE price > 10 GROUP BY name;",
            "cpp" to "#include <vector>\nint main() { std::vector<int> values = {1, 2}; return 0; }",
            "javascript" to "const message = '<img src=x onerror=window.codeExecuted=true>';",
            "unknown-language" to "def untouched(): return 7",
            "plaintext" to "SELECT this stays plain\n"+"long_identifier_".repeat(20),
            "none" to "def also_plain(): return 1",
            "" to "def square(value):\n    # An untagged Python example\n    return value ** 2"
        )
        val fixture=File(compose.activity.cacheDir,"syntax-highlighting.qbook")
        val markdown="# Syntax highlighting\n\nInline `value < 2` and math ${'$'}x^2${'$'}.\n\n"+
            snippets.joinToString("\n\n"){(language,source)->"```$language\n$source\n```"}
        val manifest=org.json.JSONObject().put("schemaVersion",1).put("title","Syntax highlighting")
            .put("readingOrder",org.json.JSONArray(listOf("code")))
            .put("sections",org.json.JSONArray().put(org.json.JSONObject().put("id","chapter").put("title","Code")))
            .put("units",org.json.JSONArray().put(org.json.JSONObject().put("id","code").put("sectionId","chapter").put("markdown",markdown)))
        ZipOutputStream(fixture.outputStream()).use{z->z.putNextEntry(ZipEntry("book.json"));z.write(manifest.toString().toByteArray());z.closeEntry()}
        val book=repo.import(Uri.fromFile(fixture))
        compose.activityRule.scenario.recreate()
        waitText("Search your books");compose.onNode(hasSetTextAction()).performTextInput("Syntax")
        openLibraryBook(book.title)
        try {readerReady()} catch(e:Throwable) {
            throw AssertionError(js("JSON.stringify({html:document.body.innerHTML.slice(-2000),highlighter:typeof hljs,code:typeof QbookCode,renderer:typeof marked.Renderer,ready:document.documentElement.dataset.ready})"),e)
        }
        val expected=org.json.JSONArray(snippets.map{it.second+"\n"}).toString()
        fun checkSource() {
            assertEquals("true",js("JSON.stringify(Array.from(document.querySelectorAll('pre code'),c=>c.textContent))===JSON.stringify($expected)"))
            assertEquals("5",js("document.querySelectorAll('pre code.hljs').length"))
            assertEquals("true",js("Array.from(document.querySelectorAll('pre code.hljs')).every(c=>c.querySelector('span[class^=hljs-]'))"))
            assertEquals("0",js("document.querySelectorAll('pre img,pre script,code .katex,.katex-error').length"))
            assertEquals("1",js("document.querySelectorAll('.katex').length"))
            assertEquals("false",js("window.codeExecuted===true"))
            assertEquals("0",js("document.querySelectorAll('p > code span').length"))
            assertEquals("true",js("Array.from(document.querySelectorAll('pre')).every(p=>getComputedStyle(p).whiteSpace==='pre')"))
            // Exercise the copy handler: displayed code must preserve blank lines and indentation.
            assertEquals("true",js("(()=>{const selection=getSelection();const copied=Array.from(document.querySelectorAll('pre code')).map(c=>{const range=document.createRange();range.selectNodeContents(c);selection.removeAllRanges();selection.addRange(range);const clipboard=new DataTransfer();const event=new ClipboardEvent('copy',{clipboardData:clipboard,bubbles:true,cancelable:true});document.dispatchEvent(event);return event.defaultPrevented?clipboard.getData('text/plain'):null;});selection.removeAllRanges();return JSON.stringify(copied)===JSON.stringify($expected);})()"))
        }
        checkSource()
        assertEquals("true",js("(()=>{const guides=Array.from(document.querySelectorAll('.code-indent'));return guides.length>0&&guides.every(g=>g.textContent.trim()===''&&parseFloat(g.style.width)===g.textContent.length/2&&getComputedStyle(g).backgroundImage.includes('gradient'));})()"))
        // Narrow viewports and larger text must scroll without wrapping or shrinking the code font.
        js("document.documentElement.style.setProperty('--size','28px');document.getElementById('content').style.maxWidth='280px'")
        checkSource()
        assertEquals("true",js("parseFloat(getComputedStyle(document.querySelector('pre code')).fontSize)>22"))
        js("document.documentElement.style.setProperty('--size','20px');document.getElementById('content').style.maxWidth=''")
        assertEquals("true",js("(()=>{const p=Array.from(document.querySelectorAll('pre')).find(p=>p.scrollWidth>p.clientWidth+20);if(!p)return false;p.scrollLeft=20;const scrolled=p.scrollLeft>0;p.scrollLeft=0;return scrolled;})()"))
        val paperColor=js("getComputedStyle(document.querySelector('.hljs-keyword')).color")
        screenshot("code-paper")
        for(theme in listOf("Sepia","Night")) {
            clickText("Aa");clickText(theme)
            androidx.test.espresso.Espresso.pressBack();readerReady()
            compose.waitUntil(5000){js("document.documentElement.dataset.theme")==org.json.JSONObject.quote(theme)}
            checkSource()
            assertNotEquals(paperColor,js("getComputedStyle(document.querySelector('.hljs-keyword')).color"))
            screenshot("code-${theme.lowercase()}")
        }
        compose.activityRule.scenario.recreate();readerReady();checkSource()
        repo.remove(book);fixture.delete()
    }
    @Test fun structuredEquityHasSubsectionsFiguresAndEquationNavigation() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="structured-equity-derivatives"}
        val doc=repo.load(book)
        assertFalse(doc.defaultQuestionMode);assertTrue(doc.questions.isEmpty())
        assertEquals(255,doc.readingPages.size)
        assertEquals(216,doc.readingPages.count{it.id.startsWith("section-")})
        assertEquals(414,doc.equations.size)
        val first=doc.readingPages.single{it.id=="section-1-4-1"}
        assertEquals(listOf("u-1-4","u-1-4-1"),first.unitIds)
        val prompt=sectionExplanationPrompt(doc,Position(chapterId=first.chapterId,readingPageId=first.id),SectionExplanationOption.EXPLAIN)
        assertTrue(prompt.contains("1.4.1 Monetization"));assertFalse(prompt.contains("### 1.4.2 Currency Translation"))
        repo.savePosition(book.id,Position(chapterId=first.chapterId,readingPageId=first.id))
        openLibraryBook(book.title);readerReady();activeQuestion(first.id)
        screenshot("structured-first-subsection")
        compose.onNodeWithContentDescription("Next section").performClick();readerReady();activeQuestion("section-1-4-2")
        compose.onNodeWithContentDescription("Bookmark this page").performClick()
        assertTrue(repo.bookmarks().any{it.bookId==book.id&&it.position.readingPageId=="section-1-4-2"})
        compose.activityRule.scenario.recreate();readerReady();activeQuestion("section-1-4-2")
        fun selectPage(id:String) {
            val target=doc.readingPages.single{it.id==id}
            val chapter=doc.chapters.single{it.id==target.chapterId}
            compose.onNodeWithContentDescription("Contents and search").performClick()
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(chapter.title))
            clickText(chapter.title)
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(target.title))
            compose.onAllNodesWithText(target.title).onLast().performClick();readerReady();activeQuestion(id)
        }
        selectPage("section-2-6-1")
        val figure="[data-question='section-2-6-1'] img"
        assertEquals("true",js("document.querySelector(\"$figure\").naturalWidth>=768"))
        js("document.querySelector(\"$figure\").scrollIntoView({block:'center'})")
        tapWebElement(figure);imageOpen();pinchImage();screenshot("structured-figure-zoom")
        androidx.test.espresso.Espresso.pressBack();imageClosed()
        val reference=doc.readingPages.firstNotNullOf { page ->
            page.unitIds.firstNotNullOfOrNull { uid ->
                Regex("<a class=\"equation-reference\" href=\"#([^\"]+)\">").findAll(doc.units.getValue(uid).markdown)
                    .firstOrNull{doc.equations.getValue(it.groupValues[1]).unitId !in page.unitIds}?.let {page to it.groupValues[1]}
            }
        }
        selectPage(reference.first.id)
        val link="[data-question='${reference.first.id}'] a[href='#${reference.second}']"
        js("document.querySelector(\"$link\").scrollIntoView({block:'center'})")
        tapWebElement(link)
        val destination=doc.readingPages.single{doc.equations.getValue(reference.second).unitId in it.unitIds}
        readerReady();activeQuestion(destination.id)
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        assertEquals("true",js("document.getElementById('${reference.second}').classList.contains('equation-destination')"))
        screenshot("structured-equation-reference")
        clickText("← Back to reference");readerReady();activeQuestion(reference.first.id)
        selectPage("section-A-1");screenshot("structured-appendix")
        selectPage(doc.readingPages.first{it.chapterId=="bibliography"}.id)
        screenshot("structured-bibliography-topic")
    }

    @Test fun exoticOptionsHasIndependentSubsectionsAndZoomableFigures() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="exotic-options-and-hybrids"}
        val doc=repo.load(book)
        assertFalse(doc.defaultQuestionMode);assertTrue(doc.questions.isEmpty())
        assertEquals(260,doc.readingPages.size)
        assertEquals(229,doc.readingPages.count{it.id.startsWith("section-")})
        assertEquals(27,doc.equations.size)
        val page=doc.readingPages.single{it.id=="section-1-2-1"}
        assertEquals(listOf("u-1-2","u-1-2-1"),page.unitIds)
        val prompt=sectionExplanationPrompt(doc,Position(chapterId=page.chapterId,readingPageId=page.id),SectionExplanationOption.EXPLAIN)
        assertTrue(prompt.contains("LIBOR vs Treasury Rates"));assertFalse(prompt.contains("### 1.2.2 Yield Curves"))
        repo.savePosition(book.id,Position(chapterId=page.chapterId,readingPageId=page.id))
        openLibraryBook(book.title);readerReady();activeQuestion(page.id)
        screenshot("exotic-first-subsection")
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        compose.onNodeWithContentDescription("Next section").performClick();readerReady();activeQuestion("section-1-2-2")
        compose.onNodeWithContentDescription("Bookmark this page").performClick()
        assertTrue(repo.bookmarks().any{it.bookId==book.id&&it.position.readingPageId=="section-1-2-2"})
        compose.activityRule.scenario.recreate();readerReady();activeQuestion("section-1-2-2")
        fun selectPage(id:String) {
            val target=doc.readingPages.single{it.id==id}
            val chapter=doc.chapters.single{it.id==target.chapterId}
            compose.onNodeWithContentDescription("Contents and search").performClick()
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(chapter.title))
            clickText(chapter.title)
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(target.title))
            compose.onAllNodesWithText(target.title).onLast().performClick();readerReady();activeQuestion(id)
        }
        selectPage("section-1-4-2")
        val selector="[data-question='section-1-4-2'] img"
        assertEquals("true",js("document.querySelector(\"$selector\").naturalWidth>1000"))
        js("document.querySelector(\"$selector\").scrollIntoView({block:'center'})")
        tapWebElement(selector);imageOpen();pinchImage();screenshot("exotic-figure-zoom")
        androidx.test.espresso.Espresso.pressBack();imageClosed()
        selectPage("section-5-1")
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        assertEquals("57",js("document.querySelector('[data-question=\"section-5-1\"]').querySelectorAll('.katex').length"))
        assertTrue(js("document.querySelector('[data-question=\"section-5-1\"]').querySelectorAll('.equation-block').length").toInt()>0)
        screenshot("exotic-numbered-equations")
        selectPage("section-5-2")
        assertEquals("13",js("document.querySelector('[data-question=\"section-5-2\"]').querySelectorAll('.katex').length"))
        selectPage("section-A-1-1")
        assertTrue(js("document.querySelector('[data-question=\"section-A-1-1\"]').querySelectorAll('.katex').length").toInt()>0)
        screenshot("exotic-appendix")
        clickText("Aa");compose.onAllNodesWithText("Questions").assertCountEquals(0)
        androidx.test.espresso.Espresso.pressBack()
    }

    @Test fun csappSubsectionsQuestionsReferencesAndFigures() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="computer-systems-a-programmers-perspective"}
        val doc=repo.load(book)
        assertEquals(12,doc.chapters.size);assertEquals(344,doc.readingPages.size)
        assertEquals(380,doc.questions.size);assertEquals(223,doc.questions.count{doc.units.getValue(it).answerId!=null})
        assertEquals(25,doc.equations.size);assertFalse(doc.defaultQuestionMode)
        val first=doc.readingPages.single{it.id=="section-1-4-1"}
        assertTrue(first.unitIds.contains("u-1-4-001"))
        assertTrue(first.unitIds.contains("u-1-4-1-001"))
        assertFalse(first.unitIds.contains("u-1-4-2-001"))
        repo.savePosition(book.id,Position(chapterId=first.chapterId,readingPageId=first.id))
        openLibraryBook(book.title);readerReady();activeQuestion(first.id)
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        assertEquals("true",js("Array.from(document.querySelector('[data-question=\"section-1-4-1\"]').querySelectorAll('img')).every(i=>i.complete&&i.naturalWidth>0)"))
        screenshot("csapp-subsection")
        val figure="[data-question='section-1-4-1'] img"
        js("document.querySelector(\"$figure\").scrollIntoView({block:'center'})")
        tapWebElement(figure);imageOpen();pinchImage();screenshot("csapp-zoomed-figure")
        androidx.test.espresso.Espresso.pressBack();imageClosed()
        compose.onNodeWithContentDescription("Next section").performClick();readerReady();activeQuestion("section-1-4-2")
        compose.onNodeWithContentDescription("Back to library").performClick()
        repo.savePosition(book.id,Position(chapterId="chapter-2",questionId="question-2.61",questionMode=true))
        openLibraryBook(book.title);readerReady();activeQuestion("question-2.61")
        assertNull(doc.units.getValue("question-2.61").answerId)
        assertEquals("1",js("document.querySelector('[data-question=\"question-2.61\"]').querySelectorAll('.question-context').length"))
        js("document.querySelector('[data-question=\"question-2.61\"] summary').scrollIntoView({block:'center'})")
        tapWebElement("[data-question='question-2.61'] summary")
        assertEquals("true",js("document.querySelector('[data-question=\"question-2.61\"] details').open"))
        assertEquals("true",js("document.querySelector('[data-question=\"question-2.61\"] details').innerText.includes('Bit-Level Integer Coding Rules')"))
        screenshot("csapp-question-reference")
        compose.onNodeWithContentDescription("Back to library").performClick()
        repo.savePosition(book.id,Position(chapterId="chapter-1",questionId="question-1.2",questionMode=true))
        openLibraryBook(book.title);readerReady();activeQuestion("question-1.2")
        assertEquals("1",js("document.querySelector('[data-question=\"question-1.2\"]').querySelectorAll('.answer').length"))
        assertFalse(doc.units.getValue("question-1.2").markdown.contains("Amdahl’s law describes"))
        clickText("Aa");clickText("Book");readerReady()
        assertFalse(repo.position(book.id).questionMode)
        val chapter=doc.chapters.single{it.id=="chapter-8"}
        val destination=doc.readingPages.single{it.id=="section-8-5-1"}
        compose.onNodeWithContentDescription("Contents and search").performClick()
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(chapter.title))
        clickText(chapter.title)
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(destination.title))
        compose.onAllNodesWithText(destination.title).onLast().performClick();readerReady();activeQuestion(destination.id)
        val link="[data-question='section-8-5-1'] a[href='qbook-unit/u-8-5-2-001']"
        js("document.querySelector(\"$link\").scrollIntoView({block:'center'})")
        tapWebElement(link);readerReady();activeQuestion("section-8-5-2")
        clickText("← Back to reference");readerReady();activeQuestion("section-8-5-1")
        screenshot("csapp-footnote-return")
    }

    @Test fun afmlBookReadsChaptersExercisesAndEveryAsset() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="advances-financial-machine-learning"}
        assertEquals(1,repo.initialize().count{it.id==book.id})
        val doc=repo.load(book)
        assertEquals(24,doc.chapters.size);assertEquals(187,doc.readingPages.size)
        assertEquals(142,doc.readingPages.count{it.id.startsWith("section-")})
        assertEquals(126,doc.questions.size);assertFalse(doc.defaultQuestionMode)
        assertEquals("assets/cover.jpg",book.cover)
        assertNotNull(android.graphics.BitmapFactory.decodeFile(File(repo.folder(book),book.cover!!).path))
        assertTrue(repo.load(repo.library().single{it.id=="practical-quant-finance"}).defaultQuestionMode)
        assertTrue(doc.questions.all{doc.units.getValue(it).answerId==null})
        waitText("Search your books")
        compose.onNode(hasSetTextAction()).performTextInput("Advances")
        screenshot("afml-library-cover")
        openLibraryBook(book.title);readerReady();activeQuestion("front")
        assertEquals("false",repo.position(book.id).questionMode.toString())
        assertFalse(doc.units.containsKey("cover"))
        assertEquals("0",js("document.querySelectorAll('[data-question=\"cover\"],img[src$=\"cover.jpg\"]').length"))
        screenshot("afml-front-matter")

        fun selectPage(id:String) {
            val page=doc.readingPages.single{it.id==id}
            val chapter=doc.chapters.single{it.id==page.chapterId}
            compose.onNodeWithContentDescription("Contents and search").performClick()
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(chapter.title))
            clickText(chapter.title)
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(page.title))
            if(id=="section-2.3")screenshot("afml-section-contents")
            compose.onAllNodesWithText(page.title).onLast().performClick();readerReady();activeQuestion(id)
        }
        selectPage("section-2.3")
        assertEquals("true",js("document.querySelector('[data-question=\"section-2.3\"]').innerText.includes('2.3.1')"))
        assertEquals("false",js("document.querySelector('[data-question=\"section-2.3\"]').innerText.includes('2.4 DEALING')"))
        screenshot("afml-section")
        swipeQuestion(false,true);activeQuestion("section-2.4")
        compose.onNodeWithContentDescription("Next section").performClick();readerReady();activeQuestion("section-2.5")
        compose.onNodeWithContentDescription("Previous section").performClick();readerReady();activeQuestion("section-2.4")
        compose.onNodeWithContentDescription("Bookmark this page").performClick()
        assertTrue(repo.bookmarks().any{it.position.readingPageId=="section-2.4" && !it.position.questionMode})
        compose.activityRule.scenario.recreate();readerReady();activeQuestion("section-2.4")
        assertEquals("section-2.4",repo.position(book.id).readingPageId)

        compose.onNodeWithContentDescription("Contents and search").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("quasi-diagonalization")
        val found=doc.readingPages.single{it.id=="section-16.4"}
        clickText(found.title);readerReady();activeQuestion(found.id)
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Questions")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText("Exercise 16.1"))
        clickText("Exercise 16.1");readerReady();activeQuestion("exercise-16.1")
        swipeQuestion(false,true);activeQuestion("exercise-16.2")
        clickText("Aa");clickText("Book");readerReady();activeQuestion("chapter-16-exercises")
        assertEquals("true",js("(()=>{const e=document.getElementById('exercise-16.2');return e&&e.getBoundingClientRect().top>=-2&&e.getBoundingClientRect().top<innerHeight})()"))
        selectPage("section-16.1")
        compose.onNodeWithContentDescription("Contents and search").performClick();clickText("Bookmarks")
        clickText(doc.readingPages.single{it.id=="section-2.4"}.title);readerReady();activeQuestion("section-2.4")

        val archive=File(compose.activity.cacheDir,"afml-import.qbook")
        compose.activity.assets.open("books/advances-financial-machine-learning.qbook").use{input->
            archive.outputStream().use{output->input.copyTo(output)}
        }
        val imported=repo.import(Uri.fromFile(archive))
        assertEquals(187,repo.load(imported).readingPages.size)
        assertEquals("assets/cover.jpg",imported.cover)
        assertEquals(imported.id,repo.import(Uri.fromFile(archive)).id)
        repo.remove(imported);archive.delete()

        selectPage("front")
        var images=0;var tables=0;var code=0;var math=0
        for((index,page) in doc.readingPages.withIndex()) {
            activeQuestion(page.id)
            android.util.Log.i("AfmlValidation","Checking ${page.id}")
            val scope="document.querySelector('[data-question=\"${page.id}\"]')"
            compose.waitUntil(15000){js("Array.from($scope.querySelectorAll('img')).every(i=>i.complete&&i.naturalWidth>0)")=="true"}
            assertEquals(page.title,"0",js("$scope.querySelectorAll('.katex-error').length"))
            assertEquals(page.title,"0",js("$scope.querySelectorAll('.empty-answer').length"))
            images+=js("$scope.querySelectorAll('img').length").toInt()
            tables+=js("$scope.querySelectorAll('table').length").toInt()
            code+=js("$scope.querySelectorAll('pre code').length").toInt()
            assertEquals(page.title,"true",js("Array.from($scope.querySelectorAll('pre')).every(p=>getComputedStyle(p).whiteSpace==='pre'&&!p.querySelector('wbr,.code-line'))"))
            assertEquals(page.title,"true",js("Array.from($scope.querySelectorAll('pre code')).every(c=>c.classList.contains('hljs')&&c.dataset.language==='python'&&c.querySelector('.hljs-keyword,.hljs-comment,.hljs-number,.hljs-string'))"))
            assertEquals(page.title,"true",js("(()=>{const page=JSON.parse(ReaderBridge.page('${page.id}','sections'));const expected=page.blocks.flatMap(b=>marked.lexer(b.markdown).filter(t=>t.type==='code').map(t=>QbookFormattedPython[t.text.trimEnd()]||(t.text.replace(/\\n${'$'}/,'')+'\\n')));return JSON.stringify(expected)===JSON.stringify(Array.from($scope.querySelectorAll('pre code'),c=>c.textContent));})()"))
            math+=js("$scope.querySelectorAll('.katex').length").toInt()
            assertTrue(js("document.querySelectorAll('.question-scroll').length").toInt()<=3)
            if(page.id=="section-2.3") {
                js("$scope.querySelector('img').scrollIntoView()");screenshot("afml-figure")
            }
            if(page.id=="section-2.4") {
                js("$scope.querySelector('pre').scrollIntoView()");screenshot("afml-code")
            }
            if(page.id=="section-5.6") {
                js("$scope.querySelector('table').scrollIntoView()");screenshot("afml-table")
            }
            if(index<doc.readingPages.lastIndex)js("document.getElementById('question-feed').dispatchEvent(new KeyboardEvent('keydown',{key:'ArrowRight',bubbles:true}))")
        }
        assertEquals(110,images);assertEquals(10,tables);assertEquals(103,code);assertEquals(2540,math)
    }
    @Test fun germanCreditTablesFitPhoneAndKeepAllValues() {
        requireBundledBooks()
        openLibraryBook("ML Business Cases");readerReady()
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Cases");clickText("Case 21.2");readerReady();activeQuestion("case-21.2")
        js("window.casePage=document.querySelector('[data-question=\"case-21.2\"]');window.variables=casePage.querySelector('.definition-table')")
        assertEquals("32",js("variables.tBodies[0].rows.length"))
        assertEquals("\"table\"",js("getComputedStyle(variables).display"))
        assertEquals("\"table-header-group\"",js("getComputedStyle(variables.tHead).display"))
        assertEquals("true",js("Array.from(variables.tBodies[0].rows).every(r=>r.cells.length===5 && getComputedStyle(r).display==='table-row')"))
        assertEquals("true",js("variables.tBodies[0].rows[1].innerText.includes('No checking account')"))
        assertEquals("true",js("Array.from(variables.querySelectorAll('td')).every(c=>c.scrollWidth<=c.clientWidth+1)"))
        js("variables.scrollIntoView()")
        screenshot("german-credit-variables")
        val matrices=js("JSON.stringify(Array.from(casePage.querySelectorAll('table')).slice(-2).map(t=>Array.from(t.rows).map(r=>Array.from(r.cells).map(c=>c.textContent.trim()))))")
        assertTrue(matrices.contains("-500"));assertTrue(matrices.contains("Actual: Bad"))
        js("casePage.querySelectorAll('table')[3].scrollIntoView()")
        screenshot("german-credit-costs")
        js("casePage.querySelectorAll('table')[1].scrollIntoView()")
        assertEquals("false",js("casePage.querySelectorAll('.table-scroll-hint')[1].hidden"))
        val before=js("casePage.querySelectorAll('.table-scroll')[1].scrollLeft").toFloat()
        // Table is at the top; put its middle row under the standard swipe path.
        js("(()=>{const t=casePage.querySelectorAll('.table-scroll')[1],s=casePage.querySelector('.question-scroll');s.scrollTop+=t.getBoundingClientRect().top+t.clientHeight/2-innerHeight/2})()")
        swipeQuestion(false,true)
        activeQuestion("case-21.2")
        assertTrue(js("casePage.querySelectorAll('.table-scroll')[1].scrollLeft").toFloat()>before)
        screenshot("german-credit-table-pan")
    }
    @Test fun aceBookInstallsAndRendersLinkedQuestions() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="ace-data-science-interview"}
        assertEquals(1,repo.initialize().count{it.id==book.id})
        val doc=repo.load(book)
        assertEquals(13,doc.chapters.size) // Eleven chapters, front matter, afterword.
        assertEquals(201,doc.questions.size)
        assertEquals(listOf(35,40,35,35,30,18,8),(5..11).map { chapter ->
            doc.questions.count{doc.units.getValue(it).section=="chapter-$chapter"}
        })
        assertTrue(doc.questions.all{doc.units[doc.units.getValue(it).answerId]?.kind=="answer"})
        assertTrue(File(repo.folder(book),"assets/activation-p114-row1.png").isFile)
        assertTrue(doc.units.values.none{it.markdown.contains("Original printed source")})
        assertTrue(File(repo.folder(book),"assets").listFiles().orEmpty().none{it.name.startsWith("source-p")})
        waitText("Search your books");compose.onNode(hasSetTextAction()).performTextInput("Ace the")
        clickText("Ace the Data Science Interview");readerReady()
        clickText("Aa");clickText("Questions");readerReady();activeQuestion("question-5.1")
        assertEquals("true",js("document.querySelector('[data-question=\"question-5.1\"] .answer').innerText.includes('Solution 5.1')"))
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Questions")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(99)
        clickText("Question 7.25");readerReady();activeQuestion("question-7.25")
        assertEquals("true",js("Array.from(document.querySelectorAll('.feed-page img')).filter(i=>i.offsetParent!==null).every(i=>i.complete&&i.naturalWidth>0)"))
        screenshot("ace-question-reader")
    }
    @Test fun quantBookPairsTopicsAndShowsSourceGaps() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="quant-interviews"}
        assertEquals(1,repo.initialize().count{it.id==book.id})
        val doc=repo.load(book)
        assertEquals(183,doc.questions.size)
        assertEquals(listOf(15,10,26,34,11,33,39),(1..7).map { n ->
            doc.questions.count{doc.units.getValue(it).section=="topic-$n"}
        })
        assertTrue(doc.questions.all{doc.units[doc.units.getValue(it).answerId]?.kind=="answer"})
        assertFalse(doc.units.getValue("answer-2.2.5").markdown.contains("Since \$Av_1"))
        assertTrue(doc.units.getValue("answer-2.2.6").markdown.contains("Since \$Av_1"))
        assertTrue(doc.units.getValue("question-2.2.6").noteIds.isNotEmpty())
        openLibraryBook(book.title);readerReady();activeQuestion("question-1.1")
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        swipeQuestion(false,true);activeQuestion("question-1.2")
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText(doc.chapters.first{it.id=="topic-3"}.title)
        readerReady();activeQuestion("question-2.3.1")
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        assertEquals("true",js("document.querySelector('[data-question=\"question-2.3.1\"] .answer').innerText.includes('USD')"))
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Questions")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(35)
        clickText("Question 2.2.6");readerReady();activeQuestion("question-2.2.6")
        assertEquals("true",js("document.querySelector('[data-question=\"question-2.2.6\"] .notes').innerText.includes('89–90')"))
        screenshot("quant-source-gap")
    }
    @Test fun practicalQuantBookPreservesLessonsNotesAndCover() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="practical-quant-finance"}
        assertEquals(1,repo.initialize().count{it.id==book.id})
        val doc=repo.load(book)
        assertEquals(183,doc.questions.size)
        assertEquals(listOf(38,24,46,23,29,23),(2..7).map { n ->
            doc.questions.count{doc.units.getValue(it).section=="chapter-$n"}
        })
        assertEquals("assets/cover.jpg",book.cover)
        assertNotNull(android.graphics.BitmapFactory.decodeFile(File(repo.folder(book),book.cover!!).path))
        assertTrue(doc.questions.all{doc.units[doc.units.getValue(it).answerId]?.kind=="answer"})
        assertTrue(doc.units.getValue("question-4.42").markdown.contains("There are"))
        assertTrue(doc.units.getValue("question-4.42").markdown.contains("A. If"))
        assertTrue(doc.units.getValue("question-4.42").markdown.contains("B. If"))
        screenshot("practical-quant-library")
        openLibraryBook(book.title);readerReady();activeQuestion("question-2.1")
        swipeQuestion(false,true);activeQuestion("question-2.2")
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText(doc.chapters.first{it.id=="chapter-3"}.title)
        readerReady();activeQuestion("question-3.1")
        assertEquals("true",js("document.querySelector('[data-question=\"question-3.1\"] .notes').innerText.includes('Hint')"))
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        screenshot("practical-quant-notes")
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText(doc.chapters.first{it.id=="chapter-1"}.title);readerReady()
        assertEquals("true",js("document.body.innerText.includes('Build a broad knowledge base')"))
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Questions")
        val number=doc.questions.indexOf("question-6.27")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(number)
        clickText(doc.units.getValue("question-6.27").title);readerReady();activeQuestion("question-6.27")
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        assertEquals("true",js("document.querySelector('[data-question=\"question-6.27\"] .answer').innerText.includes('1498')"))
        screenshot("practical-quant-finance")
    }
    @Test fun caseCoachNavigatesFromChapterToCaseAndQuestion() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="casecoach"}
        val doc=repo.load(book)
        assertEquals(18,doc.chapters.size)
        assertEquals(161,doc.chapters.sumOf{it.subsections.size})
        assertTrue(doc.questions.size>800)
        openLibraryBook(book.title);readerReady();activeQuestion(doc.questions.first())
        val chapter=doc.chapters.single{it.title=="AI"}
        val case=chapter.subsections.single{it.title=="Triage at the Front Door"}
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText(chapter.title)
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(case.title))
        clickText(case.title);readerReady();activeQuestion(case.firstQuestion)
        assertEquals("true",js("document.querySelector('[data-question=\"${case.firstQuestion}\"] .question-text').innerText.includes('Noor')"))
        swipeQuestion(false,true)
        val next=doc.questions[doc.questions.indexOf(case.firstQuestion)+1]
        activeQuestion(next)
        val page="[data-question=\"$next\"]"
        compose.waitUntil(10000){js("!!document.querySelector('$page .question-text img')?.naturalWidth")=="true"}
        assertEquals("true",js("document.querySelector('$page .answer').innerText.length>100"))
        assertEquals("true",js("document.querySelector('$page .question-text img').src.endsWith('.svg')"))
        screenshot("casecoach-exhibit")
        swipeQuestion(false,true)
        activeQuestion(doc.questions[doc.questions.indexOf(case.firstQuestion)+2])
        swipeQuestion(false,true)
        val shiftQuestion=doc.questions[doc.questions.indexOf(case.firstQuestion)+3]
        activeQuestion(shiftQuestion)
        val shiftPage="[data-question=\"$shiftQuestion\"] .question-text"
        assertEquals("true",js("Array.from(document.querySelectorAll('$shiftPage .table-scroll table')).some(t=>t.innerText.includes('Digital completion rate') && t.innerText.includes('80%'))"))
        js("document.querySelector('$shiftPage table').scrollIntoView()")
        js("(()=>{const t=document.querySelector('$shiftPage .table-scroll'),s=t.closest('.question-scroll');s.scrollTop+=t.getBoundingClientRect().top+t.clientHeight/2-innerHeight/2})()")
        swipeQuestion(false,true)
        activeQuestion(shiftQuestion)
        assertTrue(js("document.querySelector('$shiftPage .table-scroll').scrollLeft").toFloat()>0)
        screenshot("casecoach-shift-table")
        compose.onNodeWithContentDescription("Contents and search").performClick()
        val second=doc.chapters.single{it.title=="Data Science"}
        clickText(second.title)
        clickText(second.subsections.first().title);readerReady();activeQuestion(second.subsections.first().firstQuestion)
    }
    @Test fun caseCoachConvertedExhibitsRenderWithoutPhotos() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="casecoach"}
        val doc=repo.load(book)
        assertEquals(848,doc.questions.size)
        assertTrue(doc.units.values.none{Regex("assets/[^)\\s]+\\.(?:png|webp|jpe?g)").containsMatchIn(it.markdown)})
        val table=doc.units.getValue("cc-a68f3df02c1f-a2").markdown
        assertTrue(table.contains("<table") && table.contains("Primary Care") && table.contains("Imaging Centers"))
        val question="cc-ffdca3923dbf-q4"
        repo.savePosition(book.id,Position(questionId=question,questionMode=true))
        openLibraryBook(book.title);readerReady();activeQuestion(question)
        val image="[data-question=\"$question\"] .question-text img[alt=\"Case exhibit R095\"]"
        compose.waitUntil(15000){js("!!document.querySelector('$image')?.naturalWidth")=="true"}
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        js("document.querySelector('$image').scrollIntoView()")
        screenshot("casecoach-converted-bubbles")
    }
    @Test fun epiPythonBookRendersCodeAndNavigatesChapters() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="epi-python"}
        assertEquals(1,repo.initialize().count{it.id==book.id})
        val doc=repo.load(book)
        assertEquals(264,doc.questions.size)
        assertEquals(listOf(11,20,13,13,9,16,6,10,12,11,11,10,12,8,8,9,19,11,7,12,36),(4..24).map { n ->
            doc.questions.count{doc.units.getValue(it).section=="chapter-$n"}
        })
        assertTrue(doc.questions.all{doc.units[doc.units.getValue(it).answerId]?.kind=="answer"})
        assertNotNull(android.graphics.BitmapFactory.decodeFile(File(repo.folder(book),book.cover!!).path))
        screenshot("epi-library")
        openLibraryBook(book.title);readerReady()
        clickText("Aa");clickText("Questions");readerReady();activeQuestion("question-4.1")
        assertEquals("true",js("document.querySelector('[data-question=\"question-4.1\"] .question-text').innerText.includes('Hint')"))
        assertEquals("true",js("document.querySelector('[data-question=\"question-4.1\"] .answer pre code').innerText.includes('def parity(x):')"))
        assertEquals("true",js("document.querySelector('[data-question=\"question-4.1\"] .answer pre code.hljs .hljs-keyword')!==null"))
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        swipeQuestion(false,true);activeQuestion("question-4.2")
        compose.waitUntil(10000){js("Array.from(document.querySelectorAll('[data-question=\"question-4.2\"] img')).every(i=>i.complete && i.naturalWidth>0)")=="true"}
        assertTrue(js("document.querySelectorAll('[data-question=\"question-4.2\"] img').length").toInt()>0)
        screenshot("epi-figure")
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Questions")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(doc.questions.indexOf("question-21.1"))
        clickText(doc.units.getValue("question-21.1").title);readerReady();activeQuestion("question-21.1")
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Questions")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(doc.questions.indexOf("question-24.1"))
        clickText(doc.units.getValue("question-24.1").title);readerReady();activeQuestion("question-24.1")
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Questions")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(263)
        clickText(doc.units.getValue("question-24.36").title);readerReady();activeQuestion("question-24.36")
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        assertEquals("true",js("document.querySelector('[data-question=\"question-24.36\"] .answer').innerText.includes('Bellman-Ford')"))
        screenshot("epi-honors")
    }
    private fun checkInterviewSections(bookId:String,pageId:String,expectedPages:Int,expectedQuestions:Int) {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id==bookId}
        val doc=repo.load(book)
        assertFalse(doc.defaultQuestionMode)
        assertEquals(expectedPages,doc.readingPages.size)
        assertEquals(expectedQuestions,doc.questions.size)
        assertEquals(doc.chapters.flatMap{it.unitIds},doc.readingPages.flatMap{it.unitIds})
        assertTrue(doc.questions.all{doc.units[doc.units.getValue(it).answerId]?.kind=="answer"})
        waitText("Search your books");compose.onNode(hasSetTextAction()).performTextInput(if(bookId=="epi-python")"Elements" else "Ace the")
        openLibraryBook(book.title);readerReady();activeQuestion(doc.readingPages.first().id)
        val page=doc.readingPages.single{it.id==pageId}
        if(bookId=="ace-data-science-interview")assertEquals("8.2 Joins and join performance",page.title)
        compose.onNodeWithContentDescription("Contents and search").performClick()
        val chapter=doc.chapters.single{it.id==page.chapterId}
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(chapter.title))
        clickText(chapter.title)
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText(page.title))
        screenshot("$bookId-section-contents")
        compose.onAllNodesWithText(page.title).onLast().performClick();readerReady();activeQuestion(page.id)
        val scope="document.querySelector('[data-question=\"${page.id}\"]')"
        val expected=org.json.JSONArray(page.unitIds).toString()
        assertEquals("true",js("JSON.stringify(Array.from($scope.querySelectorAll('.question-text > .unit'),u=>u.id))===JSON.stringify($expected)"))
        assertEquals("0",js("$scope.querySelectorAll('.katex-error').length"))
        compose.waitUntil(10000){js("Array.from($scope.querySelectorAll('img')).every(i=>i.complete&&i.naturalWidth>0)")=="true"}
        if(bookId=="epi-python") {
            assertEquals(listOf("lesson-76","lesson-77","lesson-78","lesson-79","lesson-80","lesson-81"),page.unitIds)
            assertTrue(js("$scope.querySelectorAll('pre code.hljs').length").toInt()>0)
        } else assertEquals(listOf("lesson-8-005","lesson-8-006","lesson-8-007","lesson-8-008","lesson-8-009","lesson-8-010"),page.unitIds)
        screenshot("$bookId-grouped-section")
        val next=doc.readingPages[doc.readingPages.indexOf(page)+1]
        swipeQuestion(false,true);activeQuestion(next.id)
        compose.onNodeWithContentDescription("Previous section").performClick();readerReady();activeQuestion(page.id)
        compose.onNodeWithContentDescription("Bookmark this page").performClick()
        assertTrue(repo.bookmarks().any{it.bookId==book.id&&it.position.readingPageId==page.id})
        compose.activityRule.scenario.recreate();readerReady();activeQuestion(page.id)
        clickText("Aa");clickText("Questions");readerReady()
        val first=doc.questions.first{doc.units.getValue(it).section==page.chapterId}
        activeQuestion(first)
        val second=doc.questions[doc.questions.indexOf(first)+1]
        swipeQuestion(false,true);activeQuestion(second)
        assertEquals("true",js("!!document.querySelector('[data-question=\"$second\"] .answer')"))
        clickText("Aa");clickText("Book");readerReady()
        val problemPage=doc.readingPages.single{second in it.unitIds}
        activeQuestion(problemPage.id)
        if(bookId=="epi-python") {
            val title=org.json.JSONObject.quote(problemPage.title)
            assertEquals("1",js("Array.from(document.querySelector('[data-question=\"${problemPage.id}\"]').querySelectorAll('.unit-label,h1,h2,h3,h4,h5,h6')).filter(e=>e.textContent.trim()===$title).length"))
            screenshot("epi-section-single-title")
        }
        clickText("Aa");clickText("Questions");readerReady();activeQuestion(second)
        compose.onNodeWithContentDescription("Contents and search").performClick();clickText("Bookmarks")
        clickText(page.title);readerReady();activeQuestion(page.id)
        assertFalse(repo.position(book.id).questionMode)
    }

    @Test fun aceGroupedSectionsKeepQuestionMode() =
        checkInterviewSections("ace-data-science-interview","section-lesson-8-005",109,201)

    @Test fun epiGroupedSectionsKeepQuestionMode() =
        checkInterviewSections("epi-python","section-lesson-76",307,264)

    @Test fun interviewSectionUpgradeKeepsSavedQuestionsAndLegacyBookmarks() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val books=repo.initialize().filter{it.id in listOf("ace-data-science-interview","epi-python")}
        for(book in books) {
            val doc=repo.load(book)
            val q=doc.questions[3]
            val position=Position(chapterId=doc.units.getValue(q).section,questionId=q,questionMode=true,fraction=.35f)
            repo.savePosition(book.id,position)
            val legacy=Position(chapterId=position.chapterId,fraction=.6f)
            repo.toggleBookmark(book,"Legacy chapter bookmark",legacy)
            val manifest=File(repo.folder(book),"book.json")
            val old=org.json.JSONObject(manifest.readText()).apply{remove("readingPages");remove("defaultReadingMode")}
            manifest.writeText(old.toString())
            val prefs=compose.activity.getSharedPreferences("reading",android.content.Context.MODE_PRIVATE)
            prefs.edit().putInt("bundled-revision-${book.id}",if(book.id=="epi-python")3 else 4).commit()
            val upgraded=BookRepository(compose.activity)
            upgraded.initialize()
            val updated=upgraded.load(book)
            assertTrue(updated.readingPages.isNotEmpty())
            assertEquals(position.copy(updated=upgraded.position(book.id).updated),upgraded.position(book.id))
            val mark=upgraded.bookmarks().single{it.bookId==book.id}
            val mapped=updated.readingPosition(mark.position)
            assertEquals(legacy.chapterId,mapped.chapterId)
            assertTrue(updated.readingPages.any{it.id==mapped.readingPageId})
        }
    }

    @Test fun aceSourceCropUpgradeRetainsFiguresAndReadingState() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="ace-data-science-interview"}
        repo.load(book)
        val folder=repo.folder(book)
        val sources=listOf("source-p030-b01.png","source-p094-b09-3139b58bf9b6.svg")
        sources.forEach{File(folder,"assets/$it").writeText("legacy technical crop")}
        val sentinel=File(folder,"assets/unrelated-reader-image.png").apply{writeText("keep unrelated asset")}
        val figure=File(folder,"assets/activation-p114-row1.png")
        val figureBytes=figure.readBytes()
        val position=Position(chapterId="chapter-8",questionId="question-8.2",questionMode=true,fraction=.25f)
        repo.savePosition(book.id,position)
        val saved=repo.position(book.id)
        repo.toggleBookmark(book,"Saved question",saved)
        val bookmarks=repo.bookmarks()
        compose.activity.getSharedPreferences("reading",android.content.Context.MODE_PRIVATE)
            .edit().putInt("bundled-revision-${book.id}",6).commit()
        val upgraded=BookRepository(compose.activity)
        val installed=upgraded.initialize().single{it.id==book.id}
        upgraded.load(installed)
        assertTrue(sources.none{File(folder,"assets/$it").exists()})
        assertEquals("keep unrelated asset",sentinel.readText())
        assertArrayEquals(figureBytes,figure.readBytes())
        assertEquals(saved,upgraded.position(book.id))
        assertEquals(bookmarks,upgraded.bookmarks())
        assertEquals(book.added,installed.added)
        assertEquals(109,upgraded.load(installed).readingPages.size)
        assertEquals(201,upgraded.load(installed).questions.size)
        assertTrue(sentinel.delete())
    }

    @Test fun bundledCoversUpgradeExistingBooks() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val ids=listOf("ml-business-cases","ace-data-science-interview","quant-interviews")
        val books=repo.initialize().filter{it.id in ids}
        assertEquals(3,books.size)
        val prefs=compose.activity.getSharedPreferences("reading",android.content.Context.MODE_PRIVATE)
        books.forEach { book ->
            repo.load(book)
            assertNotNull(android.graphics.BitmapFactory.decodeFile(File(repo.folder(book),book.cover!!).path))
            repo.savePosition(book.id,Position(questionId="cover-upgrade-check",questionMode=true))
            // Recreate an installed pre-cover package to exercise the upgrade path.
            assertTrue(File(repo.folder(book),book.cover!!).delete())
            File(repo.folder(book),"metadata.json").writeText(book.copy(cover=null).json().toString())
            prefs.edit().putInt("bundled-revision-${book.id}",0).commit()
        }
        val upgraded=repo.initialize().filter{it.id in ids}
        upgraded.forEach { book ->
            repo.load(book)
            assertEquals("assets/cover.jpg",book.cover)
            assertNotNull(android.graphics.BitmapFactory.decodeFile(File(repo.folder(book),book.cover!!).path))
            assertEquals(books.single{it.id==book.id}.added,book.added)
            assertEquals("cover-upgrade-check",repo.position(book.id).questionId)
            assertEquals(books.single{it.id==book.id}.questionCount,repo.load(book).questions.size)
            repo.savePosition(book.id,Position())
        }
        compose.activityRule.scenario.recreate()
        waitText("ML Business Cases")
        screenshot("updated-book-covers")
    }
    @Test fun joshiQuantBookPairsQuestionsAndPreservesReview() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val book=repo.initialize().single{it.id=="joshi-quant-interviews"}
        assertEquals(1,repo.initialize().count{it.id==book.id})
        val doc=repo.load(book)
        assertEquals(272,doc.questions.size)
        assertEquals(listOf(60,54,7,20,26,35,26,34,10),(2..10).map { n ->
            doc.questions.count{doc.units.getValue(it).section=="chapter-$n"}
        })
        assertEquals(250,doc.units.values.count{it.kind=="answer"})
        assertEquals(12,doc.questions.count{doc.units.getValue(it).answerId==null})
        assertNotNull(android.graphics.BitmapFactory.decodeFile(File(repo.folder(book),book.cover!!).path))
        openLibraryBook(book.title);readerReady();activeQuestion("question-2.1")
        assertEquals("0",js("document.querySelectorAll('.katex-error').length"))
        screenshot("joshi-first-question")
        swipeQuestion(false,true);activeQuestion("question-2.2")
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText(doc.chapters.first{it.id=="chapter-3"}.title)
        readerReady();activeQuestion("question-3.1")
        compose.onNodeWithContentDescription("Contents and search").performClick()
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(doc.chapters.indexOfFirst{it.id=="chapter-10"})
        clickText(doc.chapters.first{it.id=="chapter-10"}.title)
        readerReady();activeQuestion("review-2.1")
        assertEquals("true",js("document.querySelector('[data-question=\"review-2.1\"] .answer').innerText.includes('Black-Scholes')"))
        compose.onNodeWithContentDescription("Contents and search").performClick()
        clickText("Questions")
        compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(doc.questions.indexOf("question-9.23"))
        clickText(doc.units.getValue("question-9.23").title);readerReady();activeQuestion("question-9.23")
        assertEquals("true",js("document.querySelector('[data-question=\"question-9.23\"] .notes').innerText.includes('no printed solution')"))
        screenshot("joshi-source-note")
    }
    @Test fun businessCasesHaveIndependentPagesAndPersist() {
        requireBundledBooks()
        val repo=BookRepository(compose.activity)
        val books=repo.initialize()
        assertEquals(1,books.count{it.id=="ml-business-cases"})
        assertEquals(1,repo.initialize().count{it.id=="ml-business-cases"})
        val doc=repo.load(books.first{it.id=="ml-business-cases"})
        assertEquals(9,doc.questions.size)
        assertEquals("Cases",doc.pageLabel)
        assertTrue(doc.questions.all{doc.units.getValue(it).kind=="case" && doc.units.getValue(it).answerId==null})
        openLibraryBook("ML Business Cases");readerReady();activeQuestion("case-21.1")
        assertEquals("9",js("document.querySelectorAll('.feed-page').length"))
        assertEquals("0",js("document.querySelectorAll('.answer').length"))
        assertEquals("true",js("document.querySelector('[data-question=\"case-21.1\"] .question-text').innerText.includes('Logistic Regression')"))
        assertEquals("0",js("document.querySelector('[data-question=\"case-21.1\"] .currency .katex')?.childElementCount || 0"))
        screenshot("business-case-first")
        swipeQuestion(true);activeQuestion("case-21.1")
        assertTrue(js("document.querySelector('[data-question=\"case-21.1\"] .question-scroll').scrollTop").toFloat()>0)
        swipeQuestion(false,true);activeQuestion("case-21.2")
        swipeQuestion(true,true);activeQuestion("case-21.1")
        for(n in 2..9) {
            compose.onNodeWithContentDescription("Contents and search").performClick()
            clickText("Cases")
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToIndex(n-1)
            clickText("Case 21.$n")
            readerReady();activeQuestion("case-21.$n")
            assertEquals("true",js("Math.abs(document.querySelector('[data-question=\"case-21.$n\"]').getBoundingClientRect().left)<1"))
        }
        screenshot("business-case-last")
        val prompt=questionExplanationPrompt(doc,"case-21.9")
        assertTrue(prompt.contains("business case"))
        assertTrue(prompt.contains("bicup2006.csv"))
        assertFalse(prompt.contains("CharlesBookClub.csv"))
        compose.activityRule.scenario.recreate()
        readerReady();activeQuestion("case-21.9")
    }
    @Test fun starterBookRendersMathAndNavigatesQuestions() {
        requireBundledBooks()
        waitText("Heard on the Street")
        screenshot("library")
        openLibraryBook("Heard on the Street")
        try { compose.waitUntil(20000){js("document.querySelector('#question-feed')?.innerText.includes('glass jugs')")=="true"} }
        catch(e:Throwable) { screenshot("failed-reader");android.util.Log.e("QbookTest",js("JSON.stringify({url:location.href,html:document.body.innerHTML.slice(-1200),marked:typeof marked,purify:typeof DOMPurify,katex:typeof katex})"));throw e }
        assertTrue(js("document.querySelectorAll('.katex').length").toInt()>0)
        readerReady()
        screenshot("question-reader")
        assertEquals("0",js("document.querySelectorAll('.feed-footer').length"))
        assertEquals("true",js("document.querySelector('[data-question=\"question-1.1\"] .answer').innerText.includes('No calculation is required')"))
        assertEquals("0",js("document.querySelectorAll('.answer-toggle,details.feed-notes').length"))
        swipeQuestion(true)
        activeQuestion("question-1.1")
        assertTrue(js("document.querySelector('[data-question=\"question-1.1\"] .question-scroll').scrollTop").toFloat()>0)
        js("(()=>{const s=document.querySelector('[data-question=\"question-1.1\"] .question-scroll');s.scrollTop=s.scrollHeight})()")
        swipeQuestion(true);activeQuestion("question-1.1")
        screenshot("question-answer")
        js("window.slideSamples=[];window.sampleSlide=true;(function sample(){window.slideSamples.push(document.querySelector('#question-feed').scrollLeft);if(window.sampleSlide)requestAnimationFrame(sample)})()")
        swipeQuestion(false,true,beforeRelease={
            assertEquals("\"question-1.1\"",js("document.querySelector('#question-feed').dataset.activeQuestion"))
            val dragged=js("document.querySelector('[data-question=\"question-1.1\"]').getBoundingClientRect().left").toFloat()
            assertTrue("Question should follow the finger left before release",dragged< -50)
        });activeQuestion("question-1.2")
        js("window.sampleSlide=false")
        assertTrue("Question transition should include intermediate animation frames",js("new Set(window.slideSamples.map(Math.round)).size").toInt()>3)
        assertEquals("false",js("document.querySelector('#question-feed').dataset.transitioning==='true'"))
        swipeQuestion(true,true,distance=.2f,beforeRelease={
            assertTrue(js("document.querySelector('[data-question=\"question-1.2\"]').getBoundingClientRect().left").toFloat()>10)
        })
        compose.waitUntil(5000){js("Math.abs(document.querySelector('[data-question=\"question-1.2\"]').getBoundingClientRect().left)<1")=="true"}
        activeQuestion("question-1.2")
        screenshot("question-feed")
        swipeQuestion(false,true);activeQuestion("question-1.3")
        swipeQuestion(true,true);activeQuestion("question-1.2")
        assertTrue(js("document.querySelectorAll('.question-scroll').length").toInt()<=3)
        compose.onAllNodesWithContentDescription("Next question").assertCountEquals(0)
        readerReady()
        compose.activityRule.scenario.recreate()
        activeQuestion("question-1.2")
        readerReady()
        compose.onNodeWithContentDescription("Bookmark this page").performClick()
        assertTrue(BookRepository(compose.activity).bookmarks().any{it.position.questionId=="question-1.2"})
        for(chapter in listOf(2,3,4,5,1)) {
            val questionPrefix=if(chapter==5)"question-5.1" else "question-$chapter"
            compose.onNodeWithContentDescription("Contents and search").performClick()
            clickText("Chapters")
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Chapter $chapter",substring=true))
            compose.onNodeWithText("Chapter $chapter",substring=true).performClick()
            activeQuestion("$questionPrefix.1")
            readerReady()
            val alignment=js("(()=>{const f=document.querySelector('#question-feed'),p=f.querySelector('[data-question=\"'+f.dataset.activeQuestion+'\"]');return Math.abs(p.getBoundingClientRect().left-f.getBoundingClientRect().left)})()").toFloat()
            assertTrue("Question page is shifted by $alignment CSS pixels in chapter $chapter",alignment<1f)
            screenshot("chapter-$chapter-alignment")
            swipeQuestion(false,true);activeQuestion("$questionPrefix.2")
            swipeQuestion(true,true);activeQuestion("$questionPrefix.1")
        }
        screenshot("chapter-question-mode")
        val shareIntent=chatGptShareIntent("Prepared explanation prompt")
        assertEquals("com.openai.chatgpt",shareIntent.`package`)
        assertEquals(android.content.Intent.ACTION_SEND,shareIntent.action)
        assertEquals("text/plain",shareIntent.type)
        assertEquals("Prepared explanation prompt",shareIntent.getStringExtra(android.content.Intent.EXTRA_TEXT))
        compose.onNodeWithContentDescription("Explain question with ChatGPT").assertIsDisplayed()
        val clipboard=compose.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        for(option in ExplanationOption.entries){
            compose.onNodeWithContentDescription("Explain question with ChatGPT").performClick()
            ExplanationOption.entries.forEach {compose.onNodeWithText(it.title).assertExists()}
            if(option==ExplanationOption.QUESTION)screenshot("ai-options")
            clickText(option.title)
            clickText("Copy prompt")
            val prompt=clipboard.primaryClip!!.getItemAt(0).text.toString()
            assertTrue(prompt.contains("Question 1.1"))
            assertTrue(prompt.startsWith(option.instruction))
            assertEquals(option==ExplanationOption.SOLUTION,prompt.contains("Book answer:"))
            activeQuestion("question-1.1")
        }
        screenshot("chat-share-control")
        compose.onAllNodesWithText("Book").assertCountEquals(0)
        clickText("Aa");clickText("Book")
        readerReady()
        compose.onNodeWithContentDescription("Next chapter").assertExists()
        compose.onAllNodesWithContentDescription("Explain question with ChatGPT").assertCountEquals(0)
        clickText("Aa");clickText("Questions")
        readerReady();activeQuestion("question-1.1")
        compose.onNodeWithContentDescription("Explain question with ChatGPT").assertExists()
        clickText("Aa");clickText("Night")
        assertEquals("Night",BookRepository(compose.activity).style().theme)
        screenshot("reading-settings")
    }
    @Test fun importsGeneralEpubInSpineOrderAndBlocksScripts() {
        val repo=BookRepository(compose.activity)
        val fixture=File(compose.activity.cacheDir,"fixture.epub")
        val parts=mapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="EPUB/book.opf"/></rootfiles></container>""",
            "EPUB/book.opf" to """<package xmlns:dc="http://purl.org/dc/elements/1.1/"><metadata><dc:title>The Quiet Shelf</dc:title><dc:creator>Qbook test</dc:creator></metadata><manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/><item id="two" href="two.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="two"/><itemref idref="one"/></spine></package>""",
            "EPUB/one.xhtml" to "<html><body><h1>One</h1><p>First chapter text.</p></body></html>",
            "EPUB/two.xhtml" to "<html><body><h1>Two</h1><p>A general book, with no question mode.</p><script>window.evil=true</script><img src=\"x\" onerror=\"window.evil=true\"></body></html>"
        )
        ZipOutputStream(fixture.outputStream()).use{z->parts.forEach{(path,text)->z.putNextEntry(ZipEntry(path));z.write(text.toByteArray());z.closeEntry()}}
        val book=repo.import(Uri.fromFile(fixture));val d=repo.load(book)
        assertEquals(listOf("Two","One"),d.chapters.map{it.title})
        assertTrue(d.questions.isEmpty())
        assertEquals(book.id,repo.import(Uri.fromFile(fixture)).id)
        compose.activityRule.scenario.recreate()
        openLibraryBook("The Quiet Shelf")
        compose.waitUntil(15000){js("document.querySelector('#content')?.innerText.includes('A general book')")=="true"}
        assertEquals("false",js("window.evil===true"))
        readerReady()
        screenshot("epub-reader")
        compose.onAllNodesWithText("Questions").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Explain question with ChatGPT").assertCountEquals(0)
        compose.onNodeWithContentDescription("Explain section with ChatGPT").performClick()
        compose.onNodeWithText("Explain this section").performClick();clickText("Copy prompt")
        val clipboard=compose.activity.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val sectionPrompt=clipboard.primaryClip!!.getItemAt(0).text.toString()
        assertTrue(sectionPrompt.contains("Section: Two"))
        assertTrue(sectionPrompt.contains("A general book, with no question mode."))
        assertFalse(sectionPrompt.contains("First chapter text."));assertFalse(sectionPrompt.contains("window.evil"))
        compose.onNodeWithContentDescription("Next chapter").performClick()
        compose.waitUntil(10000){js("document.querySelector('#content')?.innerText.includes('First chapter text')",navigationPoll=true)=="true"}
    }
}
