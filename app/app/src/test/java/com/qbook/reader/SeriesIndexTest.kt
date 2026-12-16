package com.qbook.reader

import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.*
import org.junit.Test

class SeriesIndexTest {
    private fun sample(id: String, series: String) = Book(id, "Book $id", "P. Curie", "Qbook", series = series)

    @Test fun displayNamesAreStableAndUnknownBooksStayAccessible() {
        val x = sample("1", "  École  de\u00a0Paris ")
        val y = sample("2", "e\u0301COLE DE PARIS")
        val z = sample("3", "Ecole de Paris")
        val a = sample("4", " \t ")
        val index = LibrarySnapshot(listOf(a,x,z,y)).series
        assertEquals(2, index.namedCount)
        assertSame(index.groupFor(x), index.groupFor(y))
        assertNotSame(index.groupFor(z), index.groupFor(y))
        assertEquals("École de Paris", index.groupFor(x).name)
        assertEquals(listOf(x,y), index.groupFor(x).books)
        assertEquals(listOf(a), index.groups.last().books)
        assertFalse(index.groups.last().assigned)
        assertEquals(2, index.findGroups("ecole").size)
        assertEquals("École de Paris", index.canonicalName("École  De Paris"))
    }

    @Test fun findBooksByTitleAuthorOrSeries() {
        val math = sample("1", "Math – Finance").copy(title = "Equity-Linked Insurance")
        val physics = sample("2", "Physics").copy(author = "R. Feynman")
        val books = listOf(math,physics)
        val index = LibrarySnapshot(books).series
        for (q in listOf("linked insurance", "curie", "MATH-Finance", "equity linked")) {
            assertEquals(listOf(math),index.findBooks(books,q))
            assertEquals(listOf(index.groupFor(math)),index.findGroups(q))
        }
        assertEquals(listOf("Physics"),index.suggestedNames("phys"))
        assertTrue(index.findGroups("astronomy").isEmpty())
    }

    @Test fun reassignmentAndResetPreserveBookAndReadingData() {
        val x = sample("x", "Graduate Texts").copy(author = "Graduate Texts")
        val y = sample("y", "Springer Finance")
        val base = LibrarySnapshot(listOf(x,y), progress = mapOf(x.id to .43f))
        val moved = base.copy(seriesOverrides = mapOf(x.id to y.series))
        assertEquals(listOf(x,y), moved.series.groups.single().books)
        assertEquals(base.progress,moved.progress)
        assertEquals("Graduate Texts",moved.books.first().series)
        val unassigned = moved.copy(seriesOverrides = mapOf(x.id to ""))
        assertFalse(unassigned.series.groupFor(x).assigned)
        assertTrue(unassigned.series.findGroups("graduate texts").isEmpty())
        assertEquals(base.series.groups,unassigned.copy(seriesOverrides = emptyMap()).series.groups)
    }

    @Test fun legacyMetadataAndSeriesRoundTrip() {
        val book = sample("3", "CISM Courses and Lectures")
        assertEquals(book,Book.from(book.json()))
        assertEquals("",Book.from(book.json().put("series", JSONObject.NULL)).series)
        assertEquals("",Book.from(book.json().apply { remove("series") }).series)
    }

    @Test fun epubSeriesResolvesRefinementsAndExcludesSets() {
        fun read(meta: String) = epubSeries(Jsoup.parse("<metadata>$meta</metadata>", "", Parser.xmlParser()))
        val set = """<meta property="belongs-to-collection" id="a">Box set</meta>
            <meta refines="#a" property="collection-type">set</meta>"""
        val calibre = """<meta name="calibre:series" content="Series Two"/>"""
        assertEquals("",read(set))
        assertEquals("Series Two",read(set + calibre))
        assertEquals("Series One",read(set + calibre + """
            <opf:meta property="belongs-to-collection" id="b">Series One</opf:meta>
            <opf:meta refines="#b" property="collection-type">series</opf:meta>"""))
        assertEquals("Series Three",read("""<meta property="belongs-to-collection">Series Three</meta>"""))
    }

    @Test fun fiveThousandBooksRemainUniqueAndSearchable() {
        val books = List(5000) { i -> sample(i.toString(), "Series " + (i % 48)) }
        val index = LibrarySnapshot(books).series
        assertEquals(48, index.namedCount)
        assertEquals(books.size, index.groups.sumOf { it.books.size })
        assertEquals(books.toSet(), index.groups.flatMap { it.books }.toSet())
        assertEquals(listOf(books.last()),index.findBooks(books,"book 4999"))
        assertEquals("Series 7",index.findGroups("book 4999").single().name)
    }
}
