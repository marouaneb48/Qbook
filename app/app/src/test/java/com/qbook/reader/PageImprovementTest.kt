package com.qbook.reader

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

class PageImprovementTest {
    @Test fun groupedPageProtectsImagesAndRejectsOtherPagesAndTruncation() {
        val page=ReadingPage("u","One","c",listOf("a","b"))
        val other=ReadingPage("v","Two","c",listOf("z"))
        val units=listOf("Mi5read","<div><img src=\"assets/image.avif\" /></div>","never include this").mapIndexed { i,text ->
            val id=listOf("a","b","z")[i]
            id to UnitContent(id,"","c",text,"prose",null,emptyList())
        }.toMap()
        val doc=Document(Book("id","Book","Author","Qbook"),listOf(Chapter("c","Chapter")),units,readingPages=listOf(page,other))
        val task=PageImprovement(doc,page)
        val prompt=task.prompt(false)
        assertFalse(prompt.contains("never include this"))
        assertFalse(prompt.contains("image.avif"))
        val reply=prompt.substring(prompt.indexOf("\n[[QBOOK-")+1).replace("Mi5read","Misread")
        val edited=task.parse(reply)
        assertTrue(prompt.contains(":::theorem"))
        assertTrue(prompt.contains("running headers"))
        val designed=task.parse(reply.replace("Misread",":::definition\n**Definition**\n\n<mark>Misread</mark>\n:::"))
        assertTrue(designed.getValue("a").contains("<mark>"))
        assertFalse(PageDesign.plain(designed.getValue("a")).contains(":::"))
        assertTrue(runCatching{task.parse(reply.replace("Misread",":::theorem\nMisread"))}.isFailure)
        assertTrue(task.valid(edited+("a" to "Misread 55")))
        assertFalse(PageDesign.balanced(":::proof\n:::theorem\nOne\n:::\n:::"))
        assertTrue(PageDesign.balanced("~~~txt\n:::proof\n~~~"))
        assertEquals("Misread",edited["a"])
        assertEquals(units["b"]!!.markdown,edited["b"])
        assertTrue(runCatching{task.parse(reply.dropLast(4))}.isFailure)
        assertTrue(runCatching{task.parse(reply.replace("[[KEEP-1]]",""))}.isFailure)
        assertTrue(runCatching{task.parse(reply.replace("Misread","<script>alert(1)</script>"))}.isFailure)
        assertTrue(runCatching{PageImprovement(doc,other).parse(reply)}.isFailure)
        doc.edits.replace(page,edited)
        assertEquals("Misread",doc.content("a").markdown)
        assertEquals("Mi5read",doc.sourceContent("a").markdown)
        assertTrue(runCatching{PageImprovement(doc,page).parse(reply)}.isFailure)
    }

    @Test fun allSamplePagesCanRoundTrip() {
        val root=File("build/generated/science-assets")
        assumeTrue(root.resolve("library/catalog.json").isFile)
        var count=0
        var maxLength=0
        val failures=mutableListOf<String>()
        val books=JSONArray(root.resolve("library/catalog.json").readText()).objects()
        assertEquals(93,books.size)
        books.forEach { row ->
            val book=Book.from(row)
            val index=JSONObject(root.resolve("seek/"+book.id+".json").readText())
            RandomAccessFile(root.resolve("packages/"+book.id+".qbook"),"r").use { file ->
                val zip=SampleZip(index){off,size->file.seek(off.toLong());ByteArray(size).also{file.readFully(it)}}
                val doc=ScienceBook(zip).document(book)
                for(page in doc.readingPages) {
                    count++
                    val task=PageImprovement(doc,page)
                    val prompt=task.prompt(true)
                    maxLength=maxOf(prompt.length,maxLength)
                    val reply=prompt.substring(prompt.indexOf("\n[[QBOOK-")+1)
                    try {
                        val text=task.parse(reply).getValue(page.id)
                        assertEquals(doc.content(page.id).markdown,text)
                    } catch(e:Exception) {
                        failures.add(book.id+" "+page.id+" "+e.message)
                    }
                }
            }
        }
        println("Tested $count reading pages. Largest prompt $maxLength characters. Failures "+failures.size)
        assertTrue(maxLength<=130000)
        assertTrue(failures.take(5).toString(),failures.isEmpty())
        assertEquals(13731,count)
    }
}
