package com.qbook.reader

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookPathsTest {
    private fun archive(vararg entries: Pair<String,ByteArray>): ByteArray {
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z->entries.forEach { (name,data)->z.putNextEntry(ZipEntry(name));z.write(data);z.closeEntry() } }
        return bytes.toByteArray()
    }
    @Test fun extractsNestedBookAndPreservesBytes() {
        val root=Files.createTempDirectory("qbook-test").toFile()
        try {
            BookPaths.unzip(ByteArrayInputStream(archive("EPUB/chapter.xhtml" to "<p>héllo</p>".toByteArray())),root)
            assertEquals("<p>héllo</p>",root.resolve("EPUB/chapter.xhtml").readText())
        } finally {root.deleteRecursively()}
    }
    @Test fun rejectsZipTraversalAndWindowsSeparators() {
        val root=Files.createTempDirectory("qbook-test").toFile()
        try {
            for(path in listOf("../outside", "nested/../../outside", "nested\\outside")) {
                assertThrows(IllegalArgumentException::class.java) {BookPaths.unzip(ByteArrayInputStream(archive(path to byteArrayOf(1))),root)}
            }
        } finally {root.deleteRecursively()}
    }
    @Test fun rejectsInflatedOversizedEntry() {
        val root=Files.createTempDirectory("qbook-test").toFile()
        try {assertThrows(IllegalArgumentException::class.java) {BookPaths.unzip(ByteArrayInputStream(archive("large" to ByteArray(33*1024*1024))),root)}}
        finally {root.deleteRecursively()}
    }
    @Test fun resolvesRelativeEpubPathsAndRejectsRemoteResources() {
        assertEquals("EPUB/images/a b.png",BookPaths.reference("EPUB/Text/chapter.xhtml","../images/a%20b.png#caption"))
        assertThrows(IllegalArgumentException::class.java){BookPaths.reference("EPUB/content.opf","https://example.com/chapter.xhtml")}
        assertThrows(IllegalArgumentException::class.java){BookPaths.reference("EPUB/content.opf","//example.com/chapter.xhtml")}
    }
    @Test fun bookmarksDistinguishModesAndNearbyLocations() {
        assertTrue(samePlace(Position(chapterId="a",fraction=.4f),Position(chapterId="a",fraction=.41f)))
        assertFalse(samePlace(Position(chapterId="a"),Position(chapterId="b")))
        assertFalse(samePlace(Position(questionId="q",questionMode=true),Position(questionId="q",questionMode=false)))
        assertFalse(samePlace(Position(chapterId="a",fraction=.4f),Position(chapterId="a",fraction=.6f)))
    }
}
