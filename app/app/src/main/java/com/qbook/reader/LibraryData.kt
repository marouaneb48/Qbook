package com.qbook.reader

import org.json.JSONArray
import org.json.JSONObject

/** Bounded, access-ordered cache. Oversized entries remain usable by their caller, not retained. */
internal class WeightedCache<K,V>(private val maxEntries:Int, private val maxWeight:Long, private val weight:(V)->Long) {
    private val entries=LinkedHashMap<K,V>(16,.75f,true)
    @Synchronized operator fun get(key:K):V? = entries[key]
    @Synchronized fun put(key:K,value:V) {
        entries.remove(key)
        if(weight(value)>maxWeight)return
        entries[key]=value
        while(entries.size>maxEntries || entries.values.sumOf(weight)>maxWeight)entries.remove(entries.keys.first())
    }
    @Synchronized fun remove(key:K) { entries.remove(key) }
}

data class LibrarySnapshot(
    val books: List<Book> = emptyList(),
    val positions: Map<String, Position> = emptyMap(),
    val progress: Map<String, Float> = emptyMap(),
    val seriesOverrides: Map<String, String> = emptyMap()
) {
    internal val series = SeriesIndex(books, seriesOverrides)
}

/** Navigation only: library progress must never require a complete book document. */
data class BookNavigation(val chapters:List<String>,val questions:List<String>,val pages:List<Pair<String,String>>) {
    fun progress(p:Position):Float {
        if(p.updated==0L)return 0f
        val result=when {
            p.questionMode && questions.isNotEmpty() -> (questions.indexOf(p.questionId).coerceAtLeast(0)+p.fraction)/questions.size
            pages.isNotEmpty() -> {
                val explicit=pages.indexOfFirst{it.first==p.readingPageId && it.second==p.chapterId}
                if(explicit>=0)(explicit+p.fraction)/pages.size
                else {
                    val candidates=pages.withIndex().filter{it.value.second==p.chapterId}.ifEmpty{listOf(pages.withIndex().first())}
                    val scaled=if(p.readingPageId.isEmpty())p.fraction.coerceIn(0f,1f)*candidates.size else 0f
                    val offset=scaled.toInt().coerceIn(0,candidates.lastIndex)
                    (candidates[offset].index+(scaled-offset).coerceIn(0f,1f))/pages.size
                }
            }
            chapters.isNotEmpty() -> (chapters.indexOf(p.chapterId).coerceAtLeast(0)+p.fraction)/chapters.size
            else -> 0f
        }
        return result.coerceIn(0f,1f)
    }
    fun json()=JSONObject().put("chapters",JSONArray(chapters)).put("questions",JSONArray(questions))
        .put("pages",JSONArray(pages.map{JSONObject().put("id",it.first).put("chapter",it.second)}))
    companion object {
        fun from(j:JSONObject)=BookNavigation(j.getJSONArray("chapters").strings(),j.getJSONArray("questions").strings(),
            j.getJSONArray("pages").objects().map{it.getString("id") to it.getString("chapter")})
        fun from(doc:Document)=BookNavigation(doc.chapters.map{it.id},doc.questions,doc.readingPages.map{it.id to it.chapterId})
    }
}
