package com.qbook.reader

import org.json.JSONArray

// Positions refer to rendered headings within a block, never to the order in
// which the network returned the pages. No model-supplied HTML or IDs.
internal data class RepairMark(val unit:Int,val ordinal:Int,val level:Int,val number:String,
                               val title:String,val fraction:Float)
internal data class CleanRepair(val text:Map<String,String>,val marks:List<RepairMark>)
internal data class RepairOutline(val rows:List<ScienceHeading>,val complete:Boolean)

internal object RepairContents {
    private val marker=Regex("""^\[\[TOC\s*\|\s*([0-5])\s*\|([^|\n]*)\|(.+)]]$""")
    private val heading=Regex("""^ {0,3}#{1,6}[ \t]+(.+)$""")
    private val fence=Regex("""^ {0,3}(`{3,}|~{3,})""")
    private val dotted=Regex("""(?:[A-Za-z]|\d+)(?:\.\d+)+""")
    private val leaders=Regex("""\.{3,}\s*\d+\s*$""")
    private fun key(value:String)=value.filter{it.isLetterOrDigit()}.lowercase()

    // Only whole protocol lines are metadata. A programming example in a
    // fenced block, or an inline literal, stays part of the author's text.
    private fun extract(text:String,onHeading:(Int,Int,String,String,Float)->Unit):String {
        if("[[TOC" !in text)return text
        var code=""
        var pending:MatchResult?=null
        var ordinal=0
        val out=StringBuilder(text.length)
        var first=true
        for(line in text.lineSequence()){
            val trimmed=line.trim()
            val token=fence.find(line)?.groupValues?.get(1)
            if(code.isNotEmpty()){
                if(token!=null && token.startsWith(code) && trimmed==token)code=""
            } else if(token!=null){
                pending=null
                code=token
            } else if(trimmed.startsWith("[[TOC|") && trimmed.endsWith("]]")){
                pending=marker.matchEntire(trimmed)
                continue
            } else if(trimmed.isNotEmpty()){
                val visible=heading.matchEntire(line)?.groupValues?.get(1)
                if(visible!=null){
                    pending?.let{m->
                        val number=m.groupValues[2].trim()
                        val title=m.groupValues[3].trim()
                        if(number.length<=64 && title.length in 1..512 && !leaders.containsMatchIn(visible)){
                            // The actual heading wins when the metadata and display disagree.
                            val shown=visible.trim().trimEnd('#').trim().replace("**","").replace("__","")
                            val label=if(number.isEmpty() || title.startsWith("$number "))title else "$number $title"
                            val caption=if(key(shown)==key(label) || key(shown)==key(title))label else shown
                            if(caption.isNotBlank() && caption.length<=576)
                                onHeading(ordinal,m.groupValues[1].toInt(),number,caption,out.length.toFloat()/text.length)
                        }
                    }
                    ordinal++
                }
                pending=null
            }
            if(!first)out.append('\n')
            out.append(line)
            first=false
        }
        return out.toString()
    }

    fun clean(text:String)=extract(text){_,_,_,_,_->}
    fun split(page:ReadingPage,values:Map<String,String>):CleanRepair {
        val marks=mutableListOf<RepairMark>()
        val blocks=linkedMapOf<String,String>()
        page.unitIds.forEachIndexed{i,id->
            blocks[id]=extract(values.getValue(id)){ordinal,level,number,title,fraction->
                marks+=RepairMark(i,ordinal,level,number,title,(i+fraction)/page.unitIds.size)
            }
        }
        return CleanRepair(blocks,marks)
    }
    fun encode(marks:List<RepairMark>):String=JSONArray().apply{
        marks.forEach{m->put(JSONArray().put(m.unit).put(m.ordinal).put(m.level).put(m.number)
            .put(m.title).put(m.fraction.toDouble()))}
    }.toString()
    fun decode(encoded:String):List<RepairMark>{
        val array=JSONArray(encoded)
        return List(array.length()){i->
            val row=array.getJSONArray(i)
            RepairMark(row.getInt(0),row.getInt(1),row.getInt(2),row.getString(3),
                row.getString(4),row.getDouble(5).toFloat())
        }
    }

    private data class Branch(val depth:Int,val number:String,val row:ScienceHeading,val printedId:String?)
    fun build(doc:Document):RepairOutline {
        val pages=doc.readingPages
        val stored=doc.edits.stored
        val saved=stored?.outline().orEmpty()+doc.edits.localOutline
        if(saved.isEmpty())return RepairOutline(emptyList(),false)
        val printed=doc.science?.printedContents.orEmpty().groupBy{it.pageId}
        val stack=mutableListOf<Branch>()
        val rows=mutableListOf<ScienceHeading>()
        var previous:Pair<Int,String>?=null
        for(page in pages){
            val marks=saved[page.id] ?: continue
            for(mark in marks){
                val number=mark.number.trimEnd('.')
                val normalized=key(mark.title)
                val match=printed[page.id]?.firstOrNull{key(it.title)==normalized}
                val signature=mark.level to normalized
                if(signature==previous && number.isNotEmpty())continue
                previous=signature
                val hierarchical=dotted.matches(number) && mark.level>0
                val confirmed=match?.parent?.let{id->stack.lastOrNull{it.printedId==id}}
                val depth=when{
                    confirmed!=null->confirmed.depth+1
                    hierarchical->(number.count{it=='.'}+1).coerceAtMost(5)
                    else->mark.level
                }
                while(stack.isNotEmpty() && stack.last().depth>=depth)stack.removeAt(stack.lastIndex)
                // Never put 3.2 under chapter 2 if chapter 3 hasn't arrived yet.
                if(hierarchical && confirmed==null)while(stack.isNotEmpty()){
                    val parent=stack.last()
                    if(parent.depth==0 || parent.number.isEmpty() || number.startsWith(parent.number+"."))break
                    stack.removeAt(stack.lastIndex)
                }
                val id="repair-"+page.id+"-"+mark.unit+"-"+mark.ordinal
                val row=ScienceHeading(id,stack.lastOrNull()?.row?.id,mark.title,page.id,
                    match?.pdf ?: doc.science?.sourceRange(page.id)?.first ?: 0,
                    match?.folio.orEmpty(),mark.fraction,"head:"+mark.unit+":"+mark.ordinal+":"+mark.title)
                rows+=row
                stack+=Branch(depth,number,row,match?.id)
            }
        }
        return RepairOutline(rows,pages.all{stored?.status(it.id)?.done==true || doc.edits.local(it)})
    }
}
