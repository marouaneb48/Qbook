package com.qbook.reader

import java.text.Normalizer

/** A print row chooses membership and wording. Its reference identifies a
 * destination, not necessarily its parent or even the same heading. */
internal object ContentsHierarchy {
    private val chapter=Regex("""(?i)^(?:chapter|chapitre|kapitel|cap[ií]tulo|chap\.?)\s+(?=\d|[IVXLCDM]+\b)""")
    private val part=Regex("""(?i)^(?:part|partie|teil|parte|book|volume)\s+(?:\d+|[IVXLCDM]+|[A-Z])\b""")
    private val appendix=Regex("""(?i)^(?:appendix|annexe|ap[eé]ndice|anhang)\s+([A-Z]|\d+)\b""")
    private val letterFirst=Regex("""^([A-Z])\s+(?=(?i:appendix|annexe|ap[eé]ndice|anhang)\b)""")
    private val number=Regex("""^(\d{1,3}(?:\.\d+)*|[A-Z](?:\.\d+)+)(?=$|\s|[.:)–—-])""")
    private val endSection=Regex("""(?i)^(?:references|bibliography|références|bibliographie|literatur|exercises|exercices|problems|chapter notes|chapter summary)\s*[.:]?$""")
    private val back=Regex("""(?i)^(?:(?:subject|author|name|general)\s+)?(?:index|glossary|appendices|bibliography|references)\b""")
    private val divider=Regex("""[^\p{L}\p{N}]+""")
    private fun clean(title:String)=Normalizer.normalize(title.trim(),Normalizer.Form.NFKC)
    // Print uses Unicode math, PDF bookmarks often spell out letters, and
    // repaired headings use TeX. Normalize only for matching, never display.
    private val mathLayout=Regex("""\\(?:[dtc]?frac|left|right|displaystyle|textstyle|mathrm|mathbf|mathit|text|big[lr]?|Big[lr]?)(?![A-Za-z])""")
    private val greek="αβγδεζηθικλμνξοπρστυφχψω".toList().zip(
        "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigma tau upsilon phi chi psi omega".split(' ')
    ).toMap()
    private fun letters(value:String):String{
        val bare=if('\\' in value)mathLayout.replace(value,"") else value
        val compact=bare.lowercase().replace(divider,"")
        if(compact.none{it in 'α'..'ω'})return compact
        return buildString{for(c in compact)append(greek[c] ?: c.toString())}
    }
    fun key(title:String)=letters(chapter.replaceFirst(clean(title),""))
    fun code(title:String):String?{
        val value=clean(title)
        return appendix.find(value)?.groupValues?.get(1)?.uppercase()
            ?: letterFirst.find(value)?.groupValues?.get(1)
            ?: number.find(chapter.replaceFirst(value,""))?.groupValues?.get(1)
    }
    // Only strip a demonstrable identifier. "A First Refinement" has none.
    fun withoutNumber(title:String):String{
        val value=clean(title)
        if(code(value)==null)return value
        val letter=letterFirst.replaceFirst(value,"")
        if(letter!=value)return letter
        val after=appendix.find(value)
        if(after!=null)return value.removeRange(after.groups[1]!!.range).replace(Regex("""\s+([.:])"""),"$1").trim()
        return number.replaceFirst(chapter.replaceFirst(value,""),"").trimStart(' ','.',':',')','–','—','-')
    }
    fun missingPrefix(full:String,short:String):String?{
        val id=code(full) ?: return null
        if(code(short)!=null || key(short).isBlank() || key(withoutNumber(full))!=key(short))return null
        return id
    }
    // Some editions put the chapter number in a separate column. Compare
    // both labels without that column, never two conflicting numbers.
    private fun agrees(a:String,b:String):Boolean{
        val x=code(a)
        val y=code(b)
        if(x!=null && y!=null && x!=y)return false
        val first=key(a)
        val second=key(b)
        if(first.isEmpty() || second.isEmpty())return false
        if(first==second)return true
        fun plain(label:String)=letters(number.replaceFirst(chapter.replaceFirst(clean(label),""),""))
        val left=plain(a)
        val right=plain(b)
        return (left.length>=4 && left==right) ||
            (x!=null && x==y && (left.isEmpty() || right.isEmpty()))
    }

    // Follow IDs, not a title map, so 18 different References can coexist.
    // A group heading without a folio is often indexed to its first child.
    // Walk back to its own matching bookmark before assigning any parents.
    fun reconcile(rows:List<ScienceHeading>,references:List<String?>,
                  bookmarks:List<ScienceHeading>):List<ScienceHeading>{
        require(rows.size==references.size)
        val byId=bookmarks.associateBy{it.id}
        val rowIndex=rows.mapIndexed{i,h->h.id to i}.toMap()
        val links=rows.mapIndexed{i,row->
            var node=byId[references[i]]
            val visited=hashSetOf<String>()
            while(node!=null && visited.add(node.id)){
                if(agrees(row.title,node.title))return@mapIndexed node
                if(row.folio.isNotBlank())break
                node=byId[node.parent]
            }
            null
        }
        // An ambiguous bookmark must not silently claim multiple print rows.
        val owners=links.indices.filter{links[it]!=null}.groupBy{links[it]!!.id}
        val hints=links.map{link->
            var ancestor=byId[link?.parent]
            val visited=hashSetOf<String>()
            while(ancestor!=null && visited.add(ancestor.id)){
                val index=owners[ancestor.id]?.singleOrNull()
                if(index!=null)return@map index
                ancestor=byId[ancestor.parent]
            }
            null
        }
        val hierarchyTitles=rows.mapIndexed{i,row->
            val bookmark=links[i]?.title
            if(bookmark!=null && code(row.title)==null && code(bookmark)!=null)bookmark else row.title
        }
        val parents=parents(hierarchyTitles,rows.map{rowIndex[it.parent] ?: -1},hints)
        return rows.mapIndexed{i,row->
            val source=links[i]?.takeIf{row.folio.isBlank() && it.id!=references[i]}
            row.copy(parent=rows.getOrNull(parents[i])?.id,
                pageId=source?.pageId ?: row.pageId,pdf=source?.pdf ?: row.pdf,
                fraction=source?.fraction ?: row.fraction)
        }
    }

    /** Keep a preorder tree. A missing printed ancestor may be skipped,
     * but no repair can reopen a closed sibling or silently reorder entries. */
    fun parents(titles:List<String>,original:List<Int>,bookmarks:List<Int?>):List<Int>{
        require(titles.size==original.size && titles.size==bookmarks.size)
        val names=titles.map{clean(it)}
        val codes=names.map(::code)
        val divisions=names.map{part.containsMatchIn(it)}
        val isChapter=names.mapIndexed{i,name->
            codes[i]?.contains('.')==false || chapter.containsMatchIn(name) || appendix.containsMatchIn(name)
        }
        val ending=names.map{if(endSection.matches(it))key(it) else ""}
        val frequency=ending.groupingBy{it}.eachCount()
        val stack=mutableListOf<Int>()
        return names.indices.map{i->
            val title=names[i]
            val supplied=original[i].takeIf{it in stack} ?: -1
            val linked=bookmarks[i]?.takeIf{it in stack}
            val id=codes[i]
            val dotted=id?.takeIf{'.' in it}
            val numbered=dotted?.let{n->stack.lastOrNull{idx->codes[idx]?.let{n.startsWith("$it.")}==true}}
            val repeated=ending[i].isNotEmpty() && frequency.getValue(ending[i])>1
            val enclosing=stack.lastOrNull{isChapter[it]}
            val division=stack.lastOrNull{divisions[it]}
            val parent=when{
                numbered!=null -> numbered
                dotted!=null && enclosing!=null && codes[enclosing]!=null ->
                    division ?: -1 // A missing 3 must never place 3.2 inside 2.
                linked!=null -> linked
                repeated && enclosing!=null && supplied<0 -> enclosing
                appendix.containsMatchIn(title) || back.containsMatchIn(title) -> supplied
                isChapter[i] && division!=null && supplied<0 -> division
                else -> supplied
            }
            while(stack.isNotEmpty() && stack.last()!=parent)stack.removeAt(stack.lastIndex)
            stack+=i
            parent
        }
    }
}
