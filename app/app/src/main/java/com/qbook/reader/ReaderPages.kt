package com.qbook.reader

import org.json.JSONArray
import org.json.JSONObject

private fun unitJson(u:UnitContent)=JSONObject().put("id",u.id).put("kind",u.kind).put("label",u.title).put("markdown",u.markdown)

/** The bridge serves one validated page from the open document; never arbitrary paths. */
fun readerPage(doc:Document,id:String,mode:String):JSONObject? {
    if(mode=="sections") {
        val page=doc.readingPages.firstOrNull{it.id==id} ?: return null
        val rows=page.unitIds.map{doc.content(it)}
        val enhanced=doc.edits.changed(page)
        val blocks=rows.map{row->unitJson(row).also{block->
            val display=doc.layout?.displayMarkdown(row.id,row.markdown) ?: row.markdown
            val science=doc.science
            block.put("markdown",if(science!=null && science.hiddenLogos.isNotEmpty())
                BookImages.withoutLogos(display,science::hidden) else display)
            if(BOX_CHAT_ENABLED && enhanced && ":::" in row.markdown)
                block.put("study",StudyBoxes.descriptors(row.markdown))
        }}
        return JSONObject().put("id",id).put("label",page.title).put("blocks",JSONArray(blocks))
            .put("enhanced",enhanced)
            .also{payload->doc.layout?.sectionContext(id)?.let{payload.put("sectionContext",it)}}
            .also{if(doc.science!=null)it.put("pdfRange",doc.layout?.pdfRange(id) ?: doc.science.pdfRange(id))}
            .put("notes",JSONArray(rows.flatMap{it.noteIds}.distinct().mapNotNull{doc.notes[it]}))
    }
    if(mode!="questions" || id !in doc.questions)return null
    val question=doc.units.getValue(id)
    val answer=question.answerId?.let{doc.units[it]}
    return JSONObject().put("id",id).put("label",question.title).put("markdown",question.markdown)
        .put("context",JSONArray(question.contextIds.mapNotNull{doc.units[it]}.filter{it.kind!="answer"}.map(::unitJson)))
        .put("notes",JSONArray(question.noteIds.mapNotNull{doc.notes[it]}))
        .put("answer",answer?.let{JSONObject().put("markdown",it.markdown).put("notes",JSONArray(it.noteIds.mapNotNull{n->doc.notes[n]}))})
}

fun readerFeed(doc:Document,p:Position):JSONObject {
    val sectionMode=!p.questionMode && doc.readingPages.isNotEmpty()
    val mode=if(sectionMode)"sections" else "questions"
    val metadata=if(sectionMode)doc.readingPages.map{it.id to it.title} else doc.questions.map{it to doc.units.getValue(it).title}
    val id=if(sectionMode)doc.readingPosition(p).readingPageId else p.questionId
    val at=metadata.indexOfFirst{it.first==id}.coerceAtLeast(0)
    val nearby=metadata.slice((at-1).coerceAtLeast(0)..(at+1).coerceAtMost(metadata.lastIndex))
    return JSONObject().put("feedMode",mode).put("feed",JSONArray(metadata.map{JSONObject().put("id",it.first).put("label",it.second)}))
        .put("pages",JSONArray(nearby.map{readerPage(doc,it.first,mode)})).put("initialQuestion",id)
}

fun ReadingStyle.json()=JSONObject().put("theme",theme).put("fontSize",fontSize).put("lineHeight",lineHeight.toDouble()).put("margin",margin).put("serif",serif)
fun readerUpdate(doc:Document,p:Position,style:ReadingStyle,anchor:String,version:Int)=JSONObject()
    .put("style",style.json()).put("navigation",JSONObject().put("version",version)
        .put("id",if(p.questionMode)p.questionId else if(doc.readingPages.isNotEmpty())p.readingPageId else p.chapterId)
        .put("fraction",p.fraction.toDouble()).put("anchor",anchor)).toString()
