package com.qbook.reader

import java.text.Normalizer
import java.util.Locale

private val spaces = Regex("[\\s\\p{Z}]+")
private val marks = Regex("\\p{M}+")
private val separators = Regex("[\\p{Z}\\s\\p{Pd}:/_]+")
internal fun cleanSeries(name: String) = spaces.replace(name.trim(), " ")
private fun seriesKey(name: String) = Normalizer.normalize(cleanSeries(name), Normalizer.Form.NFC).lowercase(Locale.ROOT)

// Keep accents and punctuation significant for identity, but forgive them in searches.
private fun searchable(value: String): String {
    val lower = value.lowercase(Locale.ROOT)
    val plain = marks.replace(Normalizer.normalize(lower, Normalizer.Form.NFD), "")
    return separators.replace(plain, " ").trim()
}

internal data class BookSeries(val key: String, val name: String, val books: List<Book>) {
    val searchName = searchable(name)
    fun matchesName(query: String) = searchable(query) in searchName
    val assigned get() = key.isNotEmpty()
}

/** Built with the library snapshot on the IO dispatcher. Books retain their original metadata and recency order. */
internal class SeriesIndex(books: List<Book>, private val overrides: Map<String, String>) {
    private val byBook = HashMap<String, BookSeries>()
    private val searchText = HashMap<String, String>()
    private fun effective(book: Book) = overrides[book.id] ?: book.series

    private val canonicalKeys=HashMap<String,String>()
    val groups = books.groupBy { book ->
        val name=effective(book)
        canonicalKeys.getOrPut(name){seriesKey(name)}
    }.map { (key, members) ->
        val name = cleanSeries(effective(members.first())).ifEmpty { "No series" }
        BookSeries(key, name, members).also { group ->
            for (book in members) {
                byBook[book.id] = group
                // Some catalogue rows use the publisher series as a placeholder for a missing author.
                val author = book.author.takeUnless { it == book.series }.orEmpty()
                searchText[book.id] = searchable(book.title + " " + author) + " " + group.searchName
            }
        }
    }.sortedWith(compareBy<BookSeries> { !it.assigned }.thenBy { it.searchName }.thenBy { it.key })
    val namedCount = groups.count { it.assigned }
    val byKey = groups.associateBy { it.key }

    fun groupFor(book: Book) = byBook.getValue(book.id)
    fun findGroups(query: String): List<BookSeries> {
        val term = searchable(query)
        return if (term.isEmpty()) groups else groups.filter { group ->
            term in group.searchName || group.books.any { term in searchText.getValue(it.id) }
        }
    }
    fun findBooks(books: List<Book>, query: String): List<Book> {
        val term = searchable(query)
        return if (term.isEmpty()) books else books.filter { term in searchText.getValue(it.id) }
    }
    fun suggestedNames(query: String): List<String> {
        val term = searchable(query)
        return groups.filter { it.assigned && term in it.searchName }.map { it.name }
    }
    fun canonicalName(name: String): String = byKey[seriesKey(name)]?.takeIf { it.assigned }?.name ?: cleanSeries(name)
}

internal fun epubSeries(opf: org.jsoup.nodes.Document): String {
    val meta = opf.getAllElements().filter { it.tagName().substringAfterLast(':') == "meta" }
    val types = meta.filter { it.attr("property") == "collection-type" && it.attr("refines").startsWith("#") }
        .associate { it.attr("refines").removePrefix("#") to it.text().trim() }
    val collections = meta.filter { it.attr("property") == "belongs-to-collection" && it.text().isNotBlank() }
    val explicit = collections.firstOrNull { types[it.id()].equals("series", ignoreCase = true) }
    val calibre = meta.firstOrNull { it.attr("name") == "calibre:series" && it.attr("content").isNotBlank() }
    val unspecified = collections.firstOrNull { it.id() !in types }
    return cleanSeries(explicit?.text() ?: calibre?.attr("content") ?: unspecified?.text().orEmpty())
}
