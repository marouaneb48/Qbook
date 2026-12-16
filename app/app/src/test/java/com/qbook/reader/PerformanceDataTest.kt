package com.qbook.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PerformanceDataTest {
    @Test fun cacheEvictsLeastRecentlyUsedAndDoesNotRetainOversizedBooks() {
        val cache=WeightedCache<String,String>(2,6){it.length.toLong()}
        cache.put("a","abc");cache.put("b","def");assertEquals("abc",cache["a"])
        cache.put("c","ghi");assertNull(cache["b"]);assertEquals("abc",cache["a"])
        cache.put("large","1234567");assertNull(cache["large"]);assertEquals("ghi",cache["c"])
    }
    @Test fun libraryProgressMatchesLegacyAndSectionReaderPositions() {
        val doc=Document(Book("b","Book","A","Qbook"),listOf(Chapter("one","One"),Chapter("two","Two")),questions=listOf("q1","q2"),
            readingPages=listOf(ReadingPage("a","A","one",emptyList()),ReadingPage("b","B","one",emptyList()),ReadingPage("c","C","two",emptyList())))
        val navigation=BookNavigation.from(BookNavigation.from(doc).json())
        for(p in listOf(Position(chapterId="one",fraction=.75f,updated=1),Position(chapterId="two",readingPageId="c",fraction=.3f,updated=1),Position(chapterId="one",readingPageId="removed",fraction=.8f,updated=1))) {
            val place=doc.readingPosition(p)
            val expected=(doc.readingPages.indexOfFirst{it.id==place.readingPageId}+place.fraction)/doc.readingPages.size
            assertEquals(expected,navigation.progress(p),.0001f)
        }
        assertEquals(.75f,navigation.progress(Position(questionId="q2",questionMode=true,fraction=.5f,updated=1)),0f)
        assertEquals(0f,navigation.progress(Position()),0f)
    }
    @Test fun feedTransfersOnlyThreePagesAndStillServesDistantAnswersAndNotes() {
        val units=(0..99).flatMap{i->listOf(UnitContent("q$i","Question $i","c","Question "+"x".repeat(1000),"question","a$i",listOf("note")),
            UnitContent("a$i","Answer $i","c","Answer $i","answer",null,emptyList()))}.associateBy{it.id}
        val doc=Document(Book("b","Book","A","Qbook"),listOf(Chapter("c","Chapter")),units,(0..99).map{"q$it"},mapOf("note" to "Keep this note"),
            readingPages=(0..99).map{ReadingPage("s$it","Section $it","c",listOf("q$it","a$it"))})
        for(mode in listOf(true,false)) {
            val payload=readerFeed(doc,Position(chapterId="c",questionId="q50",readingPageId="s50",questionMode=mode))
            assertEquals(100,payload.getJSONArray("feed").length())
            assertEquals(3,payload.getJSONArray("pages").length())
            assertTrue(payload.getJSONArray("feed").objects().none{it.has("markdown")||it.has("blocks")})
            assertTrue(payload.toString().length<15000)
        }
        val far=readerPage(doc,"q99","questions")!!
        assertEquals("Answer 99",far.getJSONObject("answer").getString("markdown"))
        assertEquals("Keep this note",far.getJSONArray("notes").getString(0))
        assertNull(readerPage(doc,"a99","questions"));assertNull(readerPage(doc,"../../book.json","sections"))
    }
    @Test fun searchReusesExtractedTextLimitsHitsAndHonorsCancellation() = runBlocking {
        var reads=0
        val doc=Document(Book("b","EPUB","A","EPUB"),(0..99).map{Chapter("c$it","Chapter $it")})
        val entries=buildSearchIndex(doc){reads++;"<p>Needle &amp; thread</p>"}
        assertEquals(80,searchIndex(entries,"NEEDLE").size)
        assertEquals(80,searchIndex(entries,"thread").size)
        assertEquals(100,reads)
        assertEquals("Needle & thread",searchIndex(entries,"Chapter 99").single().snippet)
        val code=Document(Book("code","Code","A","Qbook"),listOf(Chapter("c","Code")),
            mapOf("u" to UnitContent("u","Example","c","Use a*b and x|y in code.","prose",null,emptyList())))
        val codeEntries=buildSearchIndex(code){error("Structured search must not read chapters")}
        assertEquals(1,searchIndex(codeEntries,"a*b").size)
        assertEquals(1,searchIndex(codeEntries,"x|y").size)
        val cancelled=Job().apply{cancel()}
        try {runBlocking(cancelled){searchIndex(entries,"needle")};fail("Cancelled search continued")}catch(_:CancellationException){}
    }
}
