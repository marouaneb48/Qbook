package com.qbook.reader

private data class ImageText(val text:String,val offset:Int,val note:Boolean=false)

// The gallery and Go to page must agree on the source occurrence. Keep the
// canonical unit intact even if reorganization split off its caption.
private fun Document.imageTextIn(id:String,path:String):ImageText?{
    val unit=content(id)
    BookImages.offsetIn(unit.markdown,path)?.let{return ImageText(unit.markdown,it)}
    for(key in unit.noteIds){
        val note=notes[key] ?: continue
        BookImages.offsetIn(note,path)?.let{return ImageText(note,it,true)}
    }
    return null
}

private fun Document.scienceImage(path:String):Pair<Int,ImageText>?{
    val book=science ?: return null
    val pdf=book.figures[path]?.pdf ?: return null
    for((i,original) in readingPages.withIndex()){
        if(pdf !in book.sourceRange(original.id))continue
        imageTextIn(original.unitIds.single(),path)?.let{return i to it}
    }
    return null
}

// The reader's Markdown and caption rules work on an inert, bounded excerpt.
// Return only the selected book's text. Never mount or navigate another page.
internal fun Document.imageCaptionSource(path:String):String?{
    if(path !in imagePaths || science?.hidden(path)==true)return null
    if(book.format=="EPUB")return epubCaptions[path]
    val source=canonical
    val hit=if(source.science!=null)source.scienceImage(path)?.second
        else source.imageTextIn(imageOwners[path] ?: return null,path)
    if(hit==null)return null
    val text=hit.text
    val start=maxOf(0,hit.offset-4096)
    val end=minOf(text.length,hit.offset+6144)
    val chunk=text.substring(start,end)
    // Drop partial edge blocks so a truncated tag or math delimiter cannot
    // swallow the figure. Always retain the matched reference itself.
    val at=hit.offset-start
    val left=if(start==0)0 else chunk.indexOf("\n\n").takeIf{it>=0 && it+2<=at}?.plus(2) ?: 0
    val right=if(end==text.length)chunk.length else chunk.lastIndexOf("\n\n").takeIf{it>at} ?: chunk.length
    val excerpt=chunk.substring(left,right)
    return if(science!=null && science.hiddenLogos.isNotEmpty())BookImages.withoutLogos(excerpt,science::hidden) else excerpt
}

internal fun Document.imagePosition(path:String,from:Position):Position?{
    if(path !in imagePaths || science?.hidden(path)==true)return null
    val owner=imageOwners[path]
    fun position(chapter:String,page:String="")=from.copy(chapterId=chapter,readingPageId=page,
        questionMode=false,fraction=0f)
    if(book.format=="EPUB"){
        return chapters.firstOrNull{it.id==owner}?.let{position(it.id)}
    }
    val source=canonical
    val index:Int
    val offset:Int
    if(source.science!=null){
        val (i,hit)=source.scienceImage(path) ?: return null
        index=i
        offset=hit.offset
    }else{
        val unit=source.units[owner] ?: return null
        if(source.readingPages.isEmpty())return position(unit.section)
        index=source.readingPages.indexOfFirst{owner in it.unitIds}
        if(index<0)return null
        offset=if(layout==null)0 else {
            val hit=source.imageTextIn(unit.id,path) ?: return null
            if(hit.note)0 else hit.offset
        }
    }
    val target=if(layout==null)source.readingPages[index] else layout?.pageAt(index,offset) ?: return null
    return position(target.chapterId,target.id)
}
