package com.qbook.reader

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jsoup.Jsoup

data class SearchHit(val label:String,val snippet:String,val chapter:String,val unit:String="",val question:Boolean=false)
internal data class SearchEntry(val label:String,val text:String,val chapter:String,val unit:String="",val question:Boolean=false)

internal suspend fun buildSearchIndex(doc:Document, readChapter:(Chapter)->String):List<SearchEntry> {
    val chapters=doc.chapters.associate{it.id to it.title}
    val pages=doc.readingPages.flatMap{page->page.unitIds.map{it to page.title}}.toMap()
    return if(doc.units.isNotEmpty())doc.units.values.map { unit ->
        currentCoroutineContext().ensureActive()
        SearchEntry(unit.title.ifBlank{pages[unit.id] ?: chapters[unit.section] ?: "Text"},
            doc.edits[unit.id]?.let(PageDesign::plain) ?: doc.content(unit.id).markdown,unit.section,unit.id,unit.kind=="question")
    } else doc.chapters.map { chapter ->
        currentCoroutineContext().ensureActive()
        val raw=readChapter(chapter)
        SearchEntry(chapter.title,if(doc.book.format=="EPUB")Jsoup.parse(raw).text() else raw,chapter.id)
    }
}

internal suspend fun searchIndex(entries:List<SearchEntry>,query:String):List<SearchHit> {
    val result=ArrayList<SearchHit>()
    for(entry in entries) {
        currentCoroutineContext().ensureActive()
        val at=entry.text.indexOf(query,ignoreCase=true)
        if(at<0 && !entry.label.contains(query,ignoreCase=true))continue
        val start=at.coerceAtLeast(0)
        result.add(SearchHit(entry.label,entry.text.substring((start-35).coerceAtLeast(0),(start+140).coerceAtMost(entry.text.length)),entry.chapter,entry.unit,entry.question))
        if(result.size==80)break
    }
    return result
}
