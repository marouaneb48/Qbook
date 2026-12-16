package com.qbook.reader

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookStorageTest{
    @get:Rule val folder=TemporaryFolder()

    @Test fun packedBytesAndArchiveOverheadAreDisjoint(){
        val tally=StorageTally(true)
        tally.packageParts(JSONObject("""{"content/1.md":[10,80,400,8,1],"assets/f.avif":[110,1150,1150,0,1],
            "navigation.json":[1270,100,800,8,2],"manifest.json":[1400,20,90,8,1]}"""),1500)
        tally.record(StorageFamily.EDITS,"Page",140,added=true)
        tally.record(StorageFamily.CONTENTS,"Repairs",12,added=true)
        val data=tally.report()
        assertEquals(1500L,data.original)
        assertEquals(152L,data.added)
        assertEquals(1652L,data.groups.sumOf{it.bytes})
        assertEquals(112L,data.groups.single{it.family==StorageFamily.CONTENTS}.bytes)
        assertEquals(80L,data.groups.single{it.family==StorageFamily.TEXT}.bytes)
        assertEquals(0L,data.groups.single{it.family==StorageFamily.DRAWINGS}.bytes)
    }

    @Test fun invalidIndexLeavesNoInventedTotal(){
        val tally=StorageTally(true)
        tally.measure("sample"){
            packageParts(JSONObject("""{"content/a.md":[10,40],"assets/b.png":[90,50]}"""),100)
        }
        assertEquals(listOf("sample"),tally.report().unavailable)
        assertEquals(0L,tally.report().bytes)
    }

    @Test fun importedFilesAndCheckpointsAreCountedOnce(){
        val root=folder.newFolder("my-book")
        val media=root.resolve("art").apply{mkdirs()}
        root.resolve("book.json").writeBytes(ByteArray(20))
        root.resolve("navigation.json").writeBytes(ByteArray(12))
        media.resolve("cover.png").writeBytes(ByteArray(7))
        media.resolve("chart.avif").writeBytes(ByteArray(50))
        val session=folder.newFolder("history")
        session.resolve("one.parts").writeBytes(ByteArray(6))
        session.resolve("one.err").writeBytes(ByteArray(24))
        folder.newFile("unrelated").writeBytes(ByteArray(10))
        val tally=StorageTally(false)
        tally.installed(root,Book("my-book","Book","","Qbook",cover="art/cover.png"),true)
        tally.history(session)
        val data=tally.report()
        assertEquals(89L,data.original)
        assertEquals(30L,data.added)
        assertEquals(50L,data.groups.single{it.family==StorageFamily.IMAGES}.bytes)
        assertEquals(7L,data.groups.single{it.family==StorageFamily.COVER}.bytes)
        assertEquals(6L,data.groups.single{it.family==StorageFamily.PARTS}.bytes)
        assertEquals("Original text",data.groups.single{it.family==StorageFamily.TEXT}.title)
    }

    @Test fun decimalSizesSupportLargeBooks(){
        assertEquals("0 B",storageSize(0))
        assertEquals("999 B",storageSize(999))
        assertEquals("1.00 KB",storageSize(1000))
        assertEquals("12.41 MB",storageSize(12407746))
        assertEquals("20.00 GB",storageSize(20_000_000_000L))
    }
}
