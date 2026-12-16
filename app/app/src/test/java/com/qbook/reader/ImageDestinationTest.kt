package com.qbook.reader

import org.junit.Assert.*
import org.junit.Test

class ImageDestinationTest {
    private val path="art/my plot.png"
    private val start=Position("origin","question",true,.65f)
    private val page=ReadingPage("p","Reading page","c",listOf("u"))
    private val doc=Document(Book("id","Book","","Qbook"),listOf(Chapter("c","Chapter",unitIds=listOf("u"))),
        units=mapOf("u" to UnitContent("u","","c","![plot](art/my%20plot.png)","prose",null,emptyList())),
        readingPages=listOf(page),imagePaths=listOf(path),imageOwners=mapOf(path to "u"))

    @Test fun resolvesOnlyKnownPathsAndOwners(){
        val position=checkNotNull(doc.imagePosition(path,start))
        assertEquals("p",position.readingPageId)
        assertFalse(position.questionMode)
        assertEquals(0f,position.fraction,0f)
        assertNull(doc.imagePosition("../other/"+path,start))
        assertNull(doc.imageCaptionSource("../other/"+path))
        assertNull(doc.copy(imageOwners=emptyMap()).imagePosition(path,start))
        assertEquals("c",doc.copy(readingPages=emptyList()).imagePosition(path,start)?.chapterId)
    }

    @Test fun boundedCaptionWindowUsesTheCurrentEdition(){
        val caption="::: caption\nFigure 7.3. Repaired text\n:::"
        val body="intro\n\n".repeat(2100)+"![Image](art/my%20plot.png)\n\n"+caption+"\n\n"+"end\n\n".repeat(3000)
        doc.edits.replace(page,mapOf("u" to body))
        val source=checkNotNull(doc.imageCaptionSource(path))
        assertTrue(caption in source && source.length<=10240)
        doc.edits.replace(page,mapOf("u" to "removed"))
        assertNull(doc.imageCaptionSource(path))
    }

    @Test fun epubUsesChapterId(){
        val epub=doc.copy(book=doc.book.copy(format="EPUB"),readingPages=emptyList(),
            imageOwners=mapOf(path to "c"))
        assertEquals("c",epub.imagePosition(path,start)?.chapterId)
        assertNull(epub.copy(imageOwners=mapOf(path to "unknown")).imagePosition(path,start))
    }

    @Test fun reorganizedImageUsesRepairedReferenceAtExactCut(){
        val prefix="Unicode 📈 and a plain mention of art/my plot.png\n\n![other](art/my%20plot.png.bak)\n\n"
        for(image in listOf("![a[0]](./art/my%20plot.png)", "<img src='art/my plot.png'>")){
            val text=prefix+image
            doc.edits.replace(page,mapOf("u" to text))
            val layout=BookLayout(doc,LayoutPlan(listOf(text.length),listOf(LayoutCut(0,"one"),
                LayoutCut(prefix.length,"two")),listOf(LayoutEntry(0,"one",1))))
            val target=checkNotNull(layout.view.imagePosition(path,start))
            assertEquals(text,layout.view.imageCaptionSource(path))
            assertEquals(layout.view.readingPages.last().id,target.readingPageId)
            assertEquals(target,layout.view.readingPosition(target,"image:"+path))
            assertNull(layout.pageAt(0,text.length))
            assertNull(layout.pageAt(-1,0))
            doc.edits.replace(page,mapOf("u" to prefix))
            assertNull(layout.view.imagePosition(path,start))
        }
    }
}
