package com.qbook.reader

import org.json.JSONArray
import org.json.JSONObject

data class Book(
    val id: String, val title: String, val author: String, val format: String,
    val added: Long = System.currentTimeMillis(), val cover: String? = null,
    val chapterCount: Int = 0, val questionCount: Int = 0, val series:String="",
) {
    fun json() = JSONObject().put("id", id).put("title", title).put("author", author)
        .put("format", format).put("added", added).put("cover", cover)
        .put("chapterCount", chapterCount).put("questionCount", questionCount).put("series",series)
    companion object {
        fun from(j: JSONObject) = Book(j.getString("id"), j.getString("title"), j.optString("author"),
            j.getString("format"), j.optLong("added"), j.optString("cover").takeIf { it.isNotBlank() && it != "null" },
            j.optInt("chapterCount"), j.optInt("questionCount"), (j.opt("series") as? String).orEmpty().trim())
    }
}
data class ChapterSection(val title: String, val firstQuestion: String)
data class Chapter(val id: String, val title: String, val path: String = "", val unitIds: List<String> = emptyList(),
    val subsections: List<ChapterSection> = emptyList())
data class UnitContent(val id: String, val title: String, val section: String, val markdown: String,
    val kind: String, val answerId: String?, val noteIds: List<String>, val contextIds: List<String> = emptyList())
data class ReadingPage(val id: String, val title: String, val chapterId: String, val unitIds: List<String>)
data class EquationReference(val id: String, val number: String, val unitId: String)
data class Document(val book: Book, val chapters: List<Chapter>, val units: Map<String, UnitContent> = emptyMap(),
    val questions: List<String> = emptyList(), val notes: Map<String, String> = emptyMap(),
    val defaultQuestionMode: Boolean = true, val readingPages: List<ReadingPage> = emptyList(),
    val equations: Map<String, EquationReference> = emptyMap(), val science:ScienceBook?=null,
    val imagePaths:List<String> = emptyList(),val imageOwners:Map<String,String> = emptyMap(),
    val epubCaptions:Map<String,String> = emptyMap()) {
    val edits=PageEdits()
    internal val organization=kotlinx.coroutines.flow.MutableStateFlow<BookLayout?>(null)
    internal var layout:BookLayout?=null
    internal val canonical get()=layout?.source ?: this
    internal fun persisted(p:Position)=layout?.toSource(p) ?: p
    fun sourceContent(id:String):UnitContent {
        val unit=units.getValue(id)
        layout?.let{return unit.copy(markdown=checkNotNull(it.text(id)))}
        return if(science==null)unit else unit.copy(markdown=science.markdown(id))
    }
    fun content(id:String):UnitContent = edits[id]?.let{units.getValue(id).copy(markdown=it)} ?: sourceContent(id)
    val pageLabel: String get() = if (questions.isNotEmpty() && questions.all { units[it]?.kind == "case" }) "Cases" else "Questions"
    val subject: String get() = if (pageLabel == "Cases") "business case" else "question"

    fun questionForPosition(position: Position): String {
        val page = readingPages.firstOrNull { it.id == position.readingPageId && it.chapterId == position.chapterId }
        val onPage = questions.filter { id -> page != null &&
            (id in page.unitIds || units[id]?.answerId in page.unitIds) }
        return onPage.firstOrNull { it == position.questionId } ?: onPage.firstOrNull()
            ?: questions.firstOrNull { it == position.questionId && units[it]?.section == position.chapterId }
            ?: questions.firstOrNull { units[it]?.section == position.chapterId }
            ?: position.questionId.takeIf { it in questions } ?: questions.firstOrNull().orEmpty()
    }

    fun readingPosition(position: Position, target: String = ""): Position {
        if(position.questionMode || readingPages.isEmpty())return position
        val targeted=readingPages.firstOrNull{it.id==target || target in it.unitIds}
        if(targeted!=null)return position.copy(chapterId=targeted.chapterId,readingPageId=targeted.id,fraction=0f)
        layout?.let{return it.toView(position)}
        if(readingPages.any{it.id==position.readingPageId && it.chapterId==position.chapterId})return position
        val candidates=readingPages.filter{it.chapterId==position.chapterId}.ifEmpty{listOf(readingPages.first())}
        // A removed page resumes at the start of its chapter, not at the same
        // scroll fraction of unrelated content. Legacy chapter positions follow below.
        if(position.readingPageId.isNotEmpty()) {
            val page=candidates.first()
            return position.copy(chapterId=page.chapterId,readingPageId=page.id,fraction=0f)
        }
        // Older saved positions measured a fraction of a whole chapter. Keep that
        // approximate place when upgrading to section pages, including bookmarks.
        val scaled=position.fraction.coerceIn(0f,1f)*candidates.size
        val index=scaled.toInt().coerceIn(0,candidates.lastIndex)
        val page=candidates[index]
        return position.copy(chapterId=page.chapterId,readingPageId=page.id,fraction=(scaled-index).coerceIn(0f,1f))
    }
}
data class Position(val chapterId: String = "", val questionId: String = "", val questionMode: Boolean = false,
    val fraction: Float = 0f, val updated: Long = 0L, val readingPageId: String = "") {
    fun json() = JSONObject().put("chapterId", chapterId).put("questionId", questionId)
        .put("questionMode", questionMode).put("fraction", fraction.toDouble()).put("updated", updated).put("readingPageId", readingPageId)
    companion object { fun from(j: JSONObject) = Position(j.optString("chapterId"), j.optString("questionId"),
        j.optBoolean("questionMode"), j.optDouble("fraction", 0.0).toFloat().coerceIn(0f, 1f), j.optLong("updated"), j.optString("readingPageId")) }
}
data class Bookmark(val id: String, val bookId: String, val label: String, val position: Position) {
    fun json() = JSONObject().put("id", id).put("bookId", bookId).put("label", label).put("position", position.json())
    companion object { fun from(j: JSONObject) = Bookmark(j.getString("id"),j.getString("bookId"),
        j.getString("label"), Position.from(j.getJSONObject("position"))) }
}
data class ReadingStyle(val theme: String = "Paper", val fontSize: Int = 20, val lineHeight: Float = 1.75f,
    val margin: Int = 24, val serif: Boolean = true)
fun JSONArray.strings() = (0 until length()).map { getString(it) }
fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
