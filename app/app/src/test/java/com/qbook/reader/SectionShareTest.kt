package com.qbook.reader

import org.junit.Assert.*
import org.junit.Test

class SectionShareTest {
    @Test fun includesAllCurrentSubsectionsAndNotesWithoutOtherPages() {
        val units=listOf(
            UnitContent("a","First concept","c1","A first concept","prose",null,listOf("n")),
            UnitContent("b","Derivation","c1","Formula: \$x^2\$.\n\n```python\n    return x ** 2\n```","prose",null,listOf("n")),
            UnitContent("c","Next section","c1","UNRELATED NEXT PAGE","prose",null,emptyList()),
            UnitContent("d","Other chapter","c2","UNRELATED CHAPTER","prose",null,emptyList()))
        val doc=Document(Book("id","Study book","Author","Qbook"),
            listOf(Chapter("c1","Chapter 1",unitIds=listOf("a","b","c")),Chapter("c2","Chapter 2",unitIds=listOf("d"))),
            units.associateBy{it.id},notes=mapOf("n" to "Shared note"),readingPages=listOf(
                ReadingPage("p1","Grouped concepts","c1",listOf("a","b")),ReadingPage("p2","Next section","c1",listOf("c")),ReadingPage("p3","Other chapter","c2",listOf("d"))))
        for(option in SectionExplanationOption.entries) {
            val prompt=sectionExplanationPrompt(doc,Position(chapterId="c1",readingPageId="p1"),option)
            assertTrue(prompt.startsWith(option.instruction))
            assertTrue(prompt.contains("Section: Grouped concepts"))
            assertTrue(prompt.contains(units[0].markdown));assertTrue(prompt.contains(units[1].markdown))
            assertEquals(1,Regex("Shared note").findAll(prompt).count())
            assertFalse(prompt.contains("UNRELATED"))
        }
        val next=sectionExplanationPrompt(doc,Position(chapterId="c1",readingPageId="p2"),SectionExplanationOption.SUMMARY)
        assertTrue(next.contains("UNRELATED NEXT PAGE"));assertFalse(next.contains("A first concept"))
        assertFalse(next.contains("Shared note"))
    }

    @Test fun chapterModeUsesOnlyItsChapterAndQuizIncludesAnswersImmediately() {
        val one=UnitContent("one","One","c1","Current chapter text","prose",null,emptyList())
        val two=one.copy(id="two",section="c2",markdown="Other chapter text")
        val doc=Document(Book("id","Book","Author","Qbook"),listOf(Chapter("c1","First",unitIds=listOf("one")),Chapter("c2","Second",unitIds=listOf("two"))),mapOf("one" to one,"two" to two))
        val prompt=sectionExplanationPrompt(doc,Position(chapterId="c1"),SectionExplanationOption.QUIZ)
        assertTrue(prompt.contains("Current chapter text"));assertFalse(prompt.contains("Other chapter text"))
        assertTrue(prompt.contains("10 varied study questions"));assertTrue(prompt.contains("answer key"))
        assertTrue(prompt.contains("all questions and answers in this single response"))
        assertTrue(prompt.contains("Do not wait for my answers"))
    }

    @Test fun epubPreservesReadableStructureAndCodeWithoutExecutableContent() {
        val doc=Document(Book("id","Book","Author","EPUB"),listOf(Chapter("c1","Current","one.xhtml"),Chapter("c2","Other","two.xhtml")))
        val prompt=sectionExplanationPrompt(doc,Position(chapterId="c1"),SectionExplanationOption.STEP_BY_STEP) { chapter ->
            assertEquals("one.xhtml",chapter.path)
            "<h1>Heading</h1><p>First &amp; second</p><p>Another paragraph</p><pre>def f(x):\n    return x &lt; 2</pre><img alt='A tree' src='tree.png'><script>UNSAFE SCRIPT</script><style>HIDDEN STYLE</style>"
        }
        assertTrue(prompt.contains("First & second\n\nAnother paragraph"))
        assertTrue(prompt.contains("def f(x):\n    return x < 2"))
        assertTrue(prompt.contains("[Image: A tree]"))
        assertFalse(prompt.contains("UNSAFE SCRIPT"));assertFalse(prompt.contains("HIDDEN STYLE"))
    }

    @Test fun plainTextKeepsMathAndEquationNavigationMarkupDoesNotLeak() {
        val text="\$x < y\$\n    indented code"
        val doc=Document(Book("id","Book","Author","Text"),listOf(Chapter("c","Chapter","text.md")))
        assertTrue(sectionExplanationPrompt(doc,Position(chapterId="c"),SectionExplanationOption.EXPLAIN){text}.contains(text))
        val source="<div class=\"equation-anchor\" id=\"eq-1\"></div>\n\n\$\$x < y\\tag{1}\$\$\nSee <a class=\"equation-reference\" href=\"#eq-1\">(1)</a>."
        val structured=doc.copy(book=doc.book.copy(format="Qbook"),chapters=listOf(Chapter("c","Chapter",unitIds=listOf("u"))),
            units=mapOf("u" to UnitContent("u","","c",source,"prose",null,emptyList())))
        val prompt=sectionExplanationPrompt(structured,Position(chapterId="c"),SectionExplanationOption.EXPLAIN)
        assertTrue(prompt.contains("\$\$x < y\\tag{1}\$\$"));assertTrue(prompt.contains("See (1)."))
        assertFalse(prompt.contains("equation-anchor"));assertFalse(prompt.contains("href="))
    }
}
