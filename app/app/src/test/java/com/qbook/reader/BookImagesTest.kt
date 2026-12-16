package com.qbook.reader

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookImagesTest{
    @get:Rule val folder=TemporaryFolder()

    @Test fun chaptersShareOnlyTheirOwnBook(){
        val root=folder.newFolder("current")
        val media=root.resolve("art").apply{mkdirs()}
        for(name in listOf("last image.avif","B.svg","A.png"))media.resolve(name).writeText("fixture")
        folder.newFolder("other").resolve("secret.png").writeText("outside")
        val paths=BookImages(root)
        paths.add("chapters/one.xhtml","../art/B.svg")
        paths.add("chapters/two.xhtml","../art/last%20image.avif#anchor")
        paths.markdown("""![Array a[0] and a[1]](art/A.png "Caption") ![Again](art/B.svg)""")
        paths.add("chapters/two.xhtml","../../other/secret.png")
        paths.add("index.html","%2e%2e/other/secret.png")
        paths.add("index.html","https://qbook.local/books/other/secret.png")
        paths.add("index.html","file:///tmp/test.png")
        paths.add("index.html","art/missing.png")
        assertEquals(listOf("art/B.svg","art/last image.avif","art/A.png"),paths.paths())
        val isolated=BookImages(folder.root.resolve("other"))
        isolated.markdown("""<div><img src="secret.png"></div>""")
        assertEquals(listOf("secret.png"),isolated.paths())
    }
    @Test fun scienceOrderBoundToCurrentPackage(){
        val assets=JSONObject().put("b",1).put("a",1)
        val manifest=JSONObject().put("markdownSha256","text").put("assetIndexSha256","images")
        val index=JSONObject().put("markdown","text").put("assets","images")
        fun order(vararg ids:Int):List<String>{
            index.put("order",JSONArray(ids.toList()))
            return SampleZip(JSONObject(),gallery=index){_,_->error("unexpected content read")}.orderedImages(manifest,assets)
        }
        assertEquals(listOf("b","a"),order(1,0))
        assertEquals(listOf("a","b"),order(1,1))
        assertEquals(listOf("a","b"),order(9,1))
        assertEquals(listOf("a","b"),order(1))
        index.put("assets","other")
        assertEquals(listOf("a","b"),order(1,0))
    }

    @Test fun epubKeepsTheFirstLocalCaptionBesideItsOwner(){
        val root=folder.newFolder("epub")
        root.resolve("plot.png").writeText("fixture")
        val images=BookImages(root)
        val html=org.jsoup.Jsoup.parse("""<figure><img src="../plot.png" alt="Image">
            <figcaption>Fig. 2. <em>Growth</em> curve</figcaption></figure>
            <img src="../plot.png" title="Another occurrence"><img src="https://example.org/a.png">""")
        html.select("img").forEach{images.epub("chapters/one.html",it,"c1")}
        assertEquals(mapOf("plot.png" to "Fig. 2. Growth curve"),images.epubCaptions())
        assertEquals(mapOf("plot.png" to "c1"),images.owners())
    }
}
