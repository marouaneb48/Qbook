package com.qbook.reader

import org.jsoup.Jsoup
import java.io.File
import java.net.URI

/** Collect references in reading order during the existing Qbook/EPUB parse.
 * No library scan and no extraction or decoding of image data. */
internal class BookImages(private val root:File){
    // The first occurrence defines the gallery order and its owning EPUB
    // chapter or legacy Qbook unit. Science books use their PDF page index.
    private val found=linkedMapOf<String,String>()
    private val captions=mutableMapOf<String,String>()
    private val allowed=setOf("png","jpg","jpeg","webp","avif","gif","svg","bmp","apng")
    fun paths()=found.keys.toList()
    fun owners()=found.toMap()
    fun epubCaptions()=captions.toMap()

    fun add(chapter:String,reference:String,owner:String=chapter,caption:(()->String)?=null){
        val path=localPath(chapter,reference) ?: return
        if(path in found || path.substringAfterLast('.',"").lowercase() !in allowed)return
        if(!runCatching{BookPaths.resolve(root,path).isFile}.getOrDefault(false))return
        found[path]=owner
        caption?.invoke()?.trim()?.takeIf{it.isNotBlank()}?.let{captions[path]=it.take(4096)}
    }

    fun epub(chapter:String,img:org.jsoup.nodes.Element,owner:String){
        add(chapter,img.attr("src"),owner){
            val label=img.closest("figure")?.selectFirst("figcaption")
                ?: img.nextElementSibling()?.takeIf{it.`is`("figcaption,.caption,.figure-caption")}
                ?: img.parent()?.nextElementSibling()?.takeIf{it.`is`("figcaption,.caption,.figure-caption")}
            label?.text()?.takeIf{it.isNotBlank()}
                ?: img.attr("title").ifBlank{img.attr("alt")}
        }
    }

    fun markdown(text:String,owner:String=""){
        for((_,src) in references(text))add("index.html",src,owner)
    }

    companion object{
        // Text inside a Markdown label can contain brackets, e.g. a[0].
        private val image=Regex("""(?i)<img\b[^>]{0,8192}>|!\[[^\n]{0,4096}?]\(\s*(?:<([^>\n]+)>|([^\s)]+))""")
        private fun localPath(chapter:String,reference:String):String?{
            val ref=reference.trim()
            if(ref.isEmpty() || ref.length>2048 || ref.startsWith('/') || '\\' in ref)return null
            return runCatching{
                val base=URI(null,null,chapter,null)
                val u=base.resolve(ref.replace(" ","%20"))
                if(u.scheme!=null || u.authority!=null || u.path.isNullOrEmpty())return null
                u.path.takeUnless{path->path.split('/').any{it.isEmpty() || it=="." || it==".."}}
            }.getOrNull()
        }

        private fun references(text:String):Sequence<Pair<Int,String>>{
            if("![" !in text && !text.contains("<img",ignoreCase=true))return emptySequence()
            return image.findAll(text).mapNotNull{m->
                val src=if(m.value.startsWith("<"))Jsoup.parseBodyFragment(m.value).selectFirst("img[src]")?.attr("src")
                    else m.groups[1]?.value ?: m.groups[2]?.value
                src?.let{m.range.first to it}
            }
        }

        // Remove only the matched image node and its otherwise empty wrapper.
        // The source text remains the coordinate system for all saved layouts.
        private val singleImage=Regex("""(?is)<div\b[^>]{0,512}>\s*(?:<img\b[^>]{0,8192}>|!\[[^\]\n]*]\([^\n)]*\))\s*</div\s*>|<img\b[^>]{0,8192}>|!\[[^\n]{0,4096}?]\([^\n)]*\)""")
        internal fun withoutLogos(text:String,hidden:(String)->Boolean):String{
            if("assets/" !in text)return text
            return singleImage.replace(text){m->
                if(assets(m.value).singleOrNull()?.let(hidden)==true)"" else m.value
            }
        }
        internal fun assets(text:String)=references(text).map{(_,src)->
            localPath("index.html",src) ?: src
        }.toList()
        fun offsetIn(text:String,path:String)=references(text).firstOrNull{(_,src)->
            src==path || localPath("index.html",src)==path
        }?.first
    }
}
