package com.qbook.reader

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** Small, bounded intermediate tree. Preserve mixed text/tspan order and allow
 * forward references and stylesheets after the objects they style. No browser
 * APIs see the original XML or any CSS supplied by the model. */
internal class SvgPart(val name:String,val number:Int,val attrs:MutableMap<String,String>){
    val content=mutableListOf<Any>()
    val refs=mutableListOf<Pair<String,String>>()
    var points=0
    var letters=0
    val location get()="Element $number <"+name.take(60)+">"
}

internal class StaticSvg(private val max:Int,private val presentation:Set<String>):DefaultHandler(){
    private val open=ArrayDeque<SvgPart>()
    private val parts=mutableListOf<SvgPart>()
    private val css=mutableListOf<Rule>()
    private class Rule(val tag:String,val prefix:String,val selector:String,val props:Map<String,String>){
        val weight=(if(tag.isEmpty())0 else 1)+when(prefix){"#"->100;"."->10;else->0}
        fun matches(node:SvgPart,classes:Set<String>)=(tag.isEmpty() || node.name==tag) &&
            when(prefix){"#"->node.attrs["id"]==selector;"."->selector in classes;else->true}
    }
    private val selector=Regex("""([A-Za-z][A-Za-z0-9]*)?(?:([.#])([a-zA-Z_][\w-]{0,62}))?""")
    private val spaces=Regex("""\s+""")
    // Android ICU requires the closing brace to be escaped as well.
    private val cssRule=Regex("""([^{}]+)\{([^{}]*)\}""")
    private var applied=0
    private var bytes=0

    override fun resolveEntity(publicId:String?,systemId:String?):InputSource =
        throw DrawingRule("SVG_EXTERNAL","External resources are disabled.")

    override fun startElement(uri:String?,localName:String?,qName:String,attrs:Attributes){
        drawingCheck(parts.size<max,"SVG_COUNT"){"Maximum $max elements."}
        drawingCheck(open.size<16,"SVG_DEPTH"){"Maximum nesting depth is 16."}
        drawingCheck(attrs.length<=40,"SVG_ATTRIBUTES"){"${attrs.length} attributes exceed the limit of 40."}
        drawingCheck(open.lastOrNull()?.name!="style","SVG_STYLE"){"No child elements in a stylesheet."}
        val props=linkedMapOf<String,String>()
        for(i in 0 until attrs.length){
            val key=attrs.getQName(i)
            val actual=if(key=="xlink:href")"href" else key
            val v=attrs.getValue(i).trim()
            drawingCheck(actual !in props || props[actual]==v,"SVG_ATTRIBUTE"){"Conflicting attributes for $actual."}
            props[actual]=v
        }
        val node=SvgPart(qName,parts.size+1,props)
        if(qName=="style"){
            drawingCheck(open.lastOrNull()?.name in setOf("svg","defs") &&
                props.all{it.key=="type" && it.value=="text/css"},"SVG_STYLE"){"Only local presentation rules are allowed."}
        }else open.lastOrNull()?.content?.add(node)
        parts+=node
        open.addLast(node)
    }
    override fun characters(ch:CharArray,start:Int,length:Int){
        open.lastOrNull()?.content?.add(String(ch,start,length))
    }
    override fun endElement(uri:String?,localName:String?,qName:String){
        val node=open.removeLast()
        drawingCheck(node.name==qName,"SVG_NESTING"){"Mismatched closing tag."}
        if(qName=="style")drawingAt({node.location}){stylesheet(node.content.joinToString(""))}
    }
    private fun declarations(body:String):Map<String,String>{
        val props=linkedMapOf<String,String>()
        for(pair in body.split(';')){
            if(pair.isBlank())continue
            val key=pair.substringBefore(':').trim()
            val value=pair.substringAfter(':',"").trim()
            drawingCheck(key in presentation && value.isNotEmpty() && value.length<=400 &&
                value.none{it in "\\{}@!"},"SVG_STYLE"){"Unsupported or malformed style property '"+key.take(60)+"'."}
            props[key]=value
        }
        return props
    }

    private fun stylesheet(raw:String){
        drawingCheck(raw.length in 1..8192 && raw.isNotBlank(),"SVG_STYLE"){"Expected 1 to 8192 characters of local CSS."}
        val text=raw.replace(Regex("""/\*[\s\S]*?\*/""")," ").trim()
        var i=0
        while(i<text.length){
            val m=cssRule.matchAt(text,i) ?: throw DrawingRule("SVG_STYLE","Expected a simple SVG selector and declarations.")
            val properties=declarations(m.groupValues[2])
            for(key in m.groupValues[1].split(',')){
                val match=selector.matchEntire(key.trim())
                drawingCheck(match!=null && key.isNotBlank() && css.size<96,"SVG_STYLE"){"Use up to 96 tag, class or id selectors."}
                val (tag,prefix,token)=checkNotNull(match).destructured
                css+=Rule(tag,prefix,token,properties)
            }
            i=m.range.last+1
        }
    }

    fun root():SvgPart{
        drawingCheck(parts.firstOrNull()?.name=="svg" && open.isEmpty(),"SVG_ROOT"){"Expected one SVG root."}
        val sorted=css.sortedBy{it.weight}
        for(node in parts){
            if(node.name=="style")continue
            drawingAt({node.location}){
                val p=node.attrs
                val classes=p.remove("class")?.split(spaces)?.toSet().orEmpty()
                val inline=p.remove("style")
                fun applyRules(map:Map<String,String>){
                    applied+=map.size
                    drawingCheck(applied<=5000,"SVG_STYLE"){"Too many expanded style declarations."}
                    for((k,v) in map){
                        bytes+=k.length+v.length
                        drawingCheck(bytes<=140000,"SVG_STYLE"){"Expanded styles exceed the drawing budget."}
                        p[k]=v
                    }
                }
                for(rule in sorted)if(rule.matches(node,classes))applyRules(rule.props)
                if(inline!=null)applyRules(declarations(inline))
                drawingCheck(p.size<=48,"SVG_ATTRIBUTES"){"Too many properties after style expansion."}
            }
        }
        return parts.first()
    }
}

/** Validate typed local links, then cost the expanded drawing as a DAG.
 * A definition reused 100 times is counted 100 times even when nested.
 * No expansion actually takes place in Kotlin. */
internal object SvgLinks{
    private val shapes=setOf("g","path","rect","circle","ellipse","line","polyline","polygon","text","symbol","use","svg")
    private val paints=setOf("linearGradient","radialGradient","pattern")
    private fun allowed(tag:String,attr:String,target:String)=when(attr){
        "href"->when(tag){
            "use"->target in shapes
            "textPath"->target=="path"
            "pattern"->target=="pattern"
            "linearGradient","radialGradient"->target=="linearGradient" || target=="radialGradient"
            else->false
        }
        "fill","stroke"->target in paints
        "marker","marker-start","marker-mid","marker-end"->target=="marker"
        "clip-path"->target=="clipPath"
        "filter"->target=="filter"
        "mask"->target=="mask"
        else->false
    }

    private class Cost(var nodes:Long=1,var points:Long=0,var text:Long=0,var filters:Long=0,var depth:Int=1){
        fun include(c:Cost,n:Long){
            nodes+=n*c.nodes
            points+=n*c.points
            text+=n*c.text
            filters+=n*c.filters
            depth=maxOf(depth,c.depth+1)
            drawingCheck(nodes<=8000 && points<=75000 && text<=50000 && filters<=96 && depth<=40,
                "SVG_EXPANSION"){"Nested references exceed the offline rendering budget."}
        }
    }
    fun verify(root:SvgPart,ids:Map<String,SvgPart>){
        val active=hashSetOf<SvgPart>()
        val done=hashMapOf<SvgPart,Cost>()
        fun walk(node:SvgPart):Cost{
            done[node]?.let{return it}
            drawingCheck(active.add(node),"SVG_CYCLE"){node.location+" has a circular local reference."}
            drawingCheck(active.size<=40,"SVG_EXPANSION"){"Maximum expanded reference depth is 40."}
            val cost=Cost(points=node.points.toLong(),text=node.letters.toLong(),filters=if(node.name.startsWith("fe"))1 else 0)
            for(child in node.content)if(child is SvgPart)cost.include(walk(child),1)
            val vertices=cost.points
            val descendants=cost.nodes
            for((attr,key) in node.refs){
                val dst=ids[key]
                if(dst==null || !allowed(node.name,attr,dst.name))
                    throw DrawingRule("SVG_REFERENCE",node.location+" · $attr points to #$key. The definition is missing or has the wrong type.")
                val sub=walk(dst)
                val count=when(attr){
                    "marker","marker-mid"->maxOf(1,vertices+descendants)
                    "marker-start","marker-end"->descendants
                    else->1L
                }
                cost.include(sub,count)
            }
            active.remove(node)
            done[node]=cost
            return cost
        }
        walk(root)
    }
}
