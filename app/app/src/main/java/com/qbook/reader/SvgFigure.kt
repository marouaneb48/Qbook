package com.qbook.reader

import org.json.JSONObject
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/** Version 2 holds a static SVG. Rebuild the document from supported drawing
 * operations rather than passing model markup through to the WebView. */
internal object SvgFigure {
    const val MAX_SCENE_BYTES=96000
    private const val NS="http://www.w3.org/2000/svg"
    private val primitives=setOf("feGaussianBlur","feDropShadow","feOffset","feFlood","feBlend","feComposite","feColorMatrix","feMerge","feMergeNode","feMorphology")
    private val definitions=setOf("linearGradient","radialGradient","marker","clipPath","pattern","mask","symbol","filter")
    private val gradients=setOf("linearGradient","radialGradient")
    private val textElements=setOf("text","tspan","title","desc","textPath")
    private val containers=setOf("svg","g","defs","symbol","pattern","marker","clipPath","mask")
    private val tags=primitives+definitions+containers+textElements+setOf("path","rect","circle","ellipse","line","polyline","polygon","use","stop")
    private val id=Regex("[a-zA-Z_][a-zA-Z0-9._-]{0,62}")
    private val ref=Regex("""url\(\s*(["']?)#([a-zA-Z_][a-zA-Z0-9._-]{0,62})\1\s*\)""")
    private val refKeys=setOf("fill","stroke","marker-end","marker-start","marker-mid","marker","clip-path","mask","filter")
    private val numbers=Regex("""[-+]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][-+]?\d+)?""")
    private val length=Regex(numbers.pattern+"(?:%|px|em|pt|ex|pc|mm|cm|in|rem)?")
    private val paint=Regex("""#[a-fA-F0-9]{3,8}|[a-zA-Z]{1,28}|(?:rgb|hsl)a?\([-0-9.,% /+]{3,64}\)|context-(?:fill|stroke)""")
    private val transform=Regex("""(translate|rotate|scale|matrix|skewX|skewY)\s*\(([^()]*)\)""")
    private val keywords=setOf("preserveAspectRatio","stroke-linecap","stroke-linejoin","fill-rule","clip-rule",
        "font-style","font-weight","font-variant","font-stretch","text-anchor","text-decoration","text-rendering",
        "dominant-baseline","alignment-baseline","vector-effect","paint-order","spreadMethod","shape-rendering",
        "color-interpolation","color-interpolation-filters","overflow","visibility","display","white-space",
        "writing-mode","direction","unicode-bidi","mask-type","lengthAdjust","method","spacing","side")
    private val presentation=keywords+refKeys+setOf("color","stroke-width","stroke-miterlimit","stroke-dasharray",
        "stroke-dashoffset","opacity","fill-opacity","stroke-opacity","font-family","font-size","baseline-shift",
        "letter-spacing","word-spacing","stop-color","stop-opacity","flood-color","flood-opacity")
    private val lengths=setOf("x","y","x1","x2","y1","y2","dx","dy","r","rx","ry","cx","cy","width","height",
        "fx","fy","fr","refX","refY","markerWidth","markerHeight","stroke-width","stroke-dashoffset",
        "stroke-miterlimit","font-size","letter-spacing","word-spacing","offset","pathLength","startOffset","textLength")
    private val fence=Regex("""^```(?:svg|xml)?\s*([\s\S]*?)\s*```$""",RegexOption.IGNORE_CASE)

    fun parse(source:FigureSource,response:String,complex:Boolean=false):FigureDecision{
        val limit=if(complex)MAX_SCENE_BYTES else 48000
        drawingCheck(response.length in 2..limit,"SVG_SIZE"){"Received ${response.length} characters. Allowed range is 2 to $limit."}
        val raw=response.trim()
        if(raw=="KEEP_ORIGINAL")return FigureDecision()
        if(raw.startsWith("{"))return FigureScene.parse(source,raw).also{drawingCheck(it.scene==null,"SVG_FORMAT"){"Expected SVG. Received a Qbook shapes drawing."}}
        val body=fence.matchEntire(raw)?.groupValues?.get(1) ?: raw
        val safe=sanitize(source,body,complex)
        val scene=JSONObject().put("v",2).put("w",source.w).put("h",source.h).put("svg",safe).toString()
        drawingCheck(scene.toByteArray().size<=limit,"SVG_BYTES"){"Rebuilt drawing exceeds the $limit byte limit."}
        return FigureDecision(scene,"native")
    }

    private fun sanitize(source:FigureSource,body:String,complex:Boolean):String{
        // No declarations, processing instructions, DTDs or custom entities.
        // Match before parsing, including at the JVM and Android parser boundary.
        drawingCheck(body.length<=MAX_SCENE_BYTES && body.startsWith("<svg") && body.endsWith("</svg>"),"SVG_DOCUMENT"){"Expected one complete <svg>…</svg> document with no surrounding text."}
        // The SAX handler ignores comments. Reject other declarations before
        // parsing, without deleting markup or joining fragments of a tag.
        drawingCheck("<!" !in body.replace("<!--"," ") && "<?" !in body && '\u0000' !in body,"SVG_DECLARATION"){"Declarations, processing instructions, custom entities and null characters are disabled."}
        val parser=SAXParserFactory.newInstance().apply{
            isNamespaceAware=false
            isValidating=false
        }.newSAXParser()
        val handler=StaticSvg(if(complex)900 else 480,presentation)
        try{
            parser.parse(InputSource(StringReader(body)),handler)
        }catch(e:org.xml.sax.SAXParseException){
            throw DrawingRule("SVG_XML","Malformed XML at line ${e.lineNumber}, column ${e.columnNumber}.")
        }catch(e:org.xml.sax.SAXException){
            throw (e.cause as? DrawingRule ?: DrawingRule("SVG_XML","Invalid XML structure."))
        }
        return Drawing(source).result(handler.root())
    }

    private fun escaped(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;")
    private fun values(s:String):List<Double>{
        drawingCheck(s.isNotBlank() && s.length<=12000 && s.all{it in "0123456789eE+-. ,\t\n\r"},"SVG_NUMBERS"){"Expected a numeric list of at most 12,000 characters."}
        return s.trim().split(Regex("[,\\s]+")).map{
            drawingCheck(it.length<=22 && numbers.matches(it),"SVG_NUMBER"){"Expected a valid number of at most 22 characters."}
            it.toDouble().also{n->drawingCheck(n in -100000.0..100000.0,"SVG_RANGE"){"$n is outside −100000 to 100000."}}
        }
    }

    private class Drawing(private val source:FigureSource){
        private val out=StringBuilder()
        private val stack=ArrayDeque<String>()
        private val ids=hashMapOf<String,SvgPart>()
        private var visible=0
        private var letters=0
        private var commands=0
        private var filterCount=0

        private fun write(node:SvgPart){
            drawingAt({node.location}){inspect(node)}
            for(item in node.content)when(item){
                is String->characters(node,item)
                is SvgPart->write(item)
            }
            stack.removeLast()
            out.append("</").append(node.name).append('>')
        }
        private fun inspect(node:SvgPart){
            val name=node.name
            val parent=stack.lastOrNull()
            drawingCheck(name in tags,"SVG_ELEMENT"){"Unsupported element <"+name.take(72)+">."}
            val parentOk=when(name){
                "svg" -> parent==null || parent in containers
                "defs" -> parent=="svg" || parent=="g" || parent=="symbol"
                in definitions -> parent=="defs" || parent=="svg" || parent=="g"
                "stop" -> parent in gradients
                "tspan" -> parent=="text" || parent=="tspan" || parent=="textPath"
                "textPath" -> parent=="text" || parent=="tspan"
                "title","desc" -> parent !in textElements
                "feMergeNode" -> parent=="feMerge"
                in primitives -> parent=="filter"
                else -> parent in containers
            }
            drawingCheck(parentOk,"SVG_PARENT"){"<$name> cannot appear inside <$parent>."}
            stack.addLast(name)
            val props=node.attrs
            props.remove("xmlns")?.let{drawingCheck(name=="svg" && it==NS,"SVG_NAMESPACE"){"Invalid SVG namespace."}}
            props.remove("xmlns:xlink")?.let{
                drawingCheck(name=="svg" && it=="http://www.w3.org/1999/xlink","SVG_NAMESPACE"){"Invalid XLink namespace."}
            }
            props.remove("version")?.let{
                drawingCheck(name=="svg" && it in setOf("1.0","1.1","2.0"),"SVG_VERSION"){"Unsupported SVG version."}
            }
            props.keys.removeAll{it=="role" || it.startsWith("aria-") || it=="data-name"}
            if(parent==null){
                props["width"]=source.w.toString()
                props["height"]=source.h.toString()
                props.putIfAbsent("viewBox","0 0 "+source.w+" "+source.h)
                props["preserveAspectRatio"]="xMidYMid meet"
                props.putIfAbsent("fill","currentColor")
            }
            if(name=="use" || name=="textPath")drawingCheck("href" in props,"SVG_REFERENCE"){"<$name> requires a local href."}
            if(name=="filter")SvgEffects.region(node)
            if(name in primitives){
                drawingCheck(++filterCount<=40,"SVG_FILTER"){"Maximum 40 filter primitives."}
                SvgEffects.check(node)
            }
            when(name){
                "path" -> drawingCheck(!props["d"].isNullOrBlank(),"SVG_PATH"){"Missing path data (d)."}
                "polyline","polygon" -> drawingCheck("points" in props,"SVG_POINTS"){"Missing points."}
                "circle" -> drawingCheck("r" in props,"SVG_RADIUS"){"Missing radius (r)."}
                "line" -> drawingCheck(props["x1"]!=props["x2"] || props["y1"]!=props["y2"],"SVG_LINE"){"Line endpoints are identical."}
                "ellipse" -> drawingCheck("rx" in props && "ry" in props,"SVG_RADIUS"){"Ellipse needs both rx and ry."}
                "rect" -> drawingCheck("width" in props && "height" in props,"SVG_RECT"){"Rectangle needs width and height."}
            }
            if(name=="pattern" && "href" !in props){
                val relative=props["patternUnits"]!="userSpaceOnUse"
                for(k in listOf("width","height")){
                    val v=props[k].orEmpty()
                    val min=when{v.endsWith('%')->1.0;relative->0.01;else->3.0}
                    drawingCheck((v.removeSuffix("%").toDoubleOrNull() ?: 0.0)>=min,"SVG_PATTERN"){"Pattern $k is missing or too small."}
                }
            }
            if(name in definitions)drawingCheck("id" in props,"SVG_ID"){"Definition needs an id."}
            if(stack.none{it=="defs" || it in definitions} && name !in setOf("svg","g","title","desc","text","tspan","textPath"))visible++
            out.append('<').append(name)
            if(parent==null)out.append(" xmlns=\"").append(NS).append('"')
            for((k,v) in props){
                drawingAt({"${k.take(48)} = \"${v.take(80)}\""}){
                    attribute(node,k,v)
                }
                val safe=if(k in refKeys)ref.matchEntire(v)?.let{"url(#"+it.groupValues[2]+")"} ?: v else v
                out.append(' ').append(k).append("=\"").append(escaped(safe)).append('"')
            }
            out.append('>')
            drawingCheck(out.length<=MAX_SCENE_BYTES,"SVG_SIZE"){"Rebuilt SVG exceeds $MAX_SCENE_BYTES characters."}
        }

        private fun attribute(node:SvgPart,k:String,v:String){
            val tag=node.name
            drawingCheck(v.isNotEmpty() && v.length<=16000 && (k=="d" || k=="points" || v.length<=400),"SVG_VALUE_SIZE"){"Empty or oversized attribute ("+v.length+" characters)."}
            if(k=="href"){
                drawingCheck(v.startsWith('#') && id.matches(v.drop(1)),"SVG_REFERENCE"){"Only a fragment in this drawing is allowed."}
                node.refs.add(k to v.drop(1))
                return
            }
            if(k in refKeys){
                val local=ref.matchEntire(v)
                if(local!=null){
                    node.refs.add(k to local.groupValues[2])
                    return
                }
                if(k!="fill" && k!="stroke"){
                    drawingCheck(v=="none" || v=="inherit","SVG_REFERENCE"){"Expected a local url(#id), none or inherit."}
                    return
                }
            }
            if(SvgEffects.handles(k)){
                drawingCheck(tag in primitives || tag=="filter" && k in setOf("filterUnits","primitiveUnits"),"SVG_FILTER"){"$k requires a filter element."}
                return
            }
            if(tag in setOf("text","tspan","textPath") && k in setOf("x","y","dx","dy","rotate")){
                val list=v.split(Regex("[,\\s]+"))
                drawingCheck(list.size<=96 && list.all{length.matches(it) && it.length<=22 &&
                    (numbers.find(it)?.value?.toDoubleOrNull() ?: Double.NaN) in -100000.0..100000.0},
                    "SVG_TEXT_COORDINATES"){"Invalid or oversized list of text coordinates."}
                return
            }
            if(k in presentation && v in setOf("inherit","initial","unset"))return
            if(k in setOf("letter-spacing","word-spacing") && v=="normal")return
            if(k=="font-size" && v in setOf("smaller","larger","small","medium","large","x-small","x-large"))return
            if(k=="refX" && v in setOf("left","center","right") || k=="refY" && v in setOf("top","center","bottom"))return
            when(k){
                "markerUnits"->drawingCheck(tag=="marker" && v in setOf("strokeWidth","userSpaceOnUse"),"SVG_MARKER_UNITS"){"Use strokeWidth or userSpaceOnUse on a marker."}
                "xml:space"->drawingCheck(v=="preserve" || v=="default","SVG_TEXT"){"Expected preserve or default."}
                "id" -> drawingCheck(id.matches(v) && ids.put(v,node)==null,"SVG_ID"){"Invalid or duplicate id."}
                "viewBox" -> {
                    drawingCheck(tag in setOf("svg","pattern","marker","symbol"),"SVG_VIEWBOX"){"viewBox is allowed only on svg, pattern, symbol or marker."}
                    val box=values(v)
                    drawingCheck(box.size==4 && box[2]>=0.01 && box[3]>=0.01,"SVG_VIEWBOX"){"Expected four values with width and height at least 0.01."}
                }
                "d" -> {
                    drawingCheck(tag=="path" && v.first() in "Mm" && v.all{it in "MmLlHhVvCcSsQqTtAaZz0123456789eE+-. ,\n\t\r"},"SVG_PATH"){"Expected a path starting with M or m and valid path commands."}
                    drawingCheck(v.any{it in "LlHhVvCcSsQqTtAa"} || numbers.findAll(v).take(4).count()==4,"SVG_PATH"){"The path has no drawable segment."}
                    for(match in numbers.findAll(v)){
                        node.points++
                        drawingCheck(++commands<=7500 && match.value.length<=22 && match.value.toDouble() in -100000.0..100000.0,"SVG_PATH_LIMIT"){"Path number $commands of 7500 is too long, out of range or over the count limit."}
                    }
                }
                "points" -> {
                    val p=values(v)
                    drawingCheck(tag in setOf("polyline","polygon") && p.size in 4..2500 && p.size%2==0,"SVG_POINTS"){"Expected 2 to 1250 coordinate pairs on a polygon or polyline."}
                    node.points=p.size/2
                    commands+=p.size
                    drawingCheck(commands<=7500,"SVG_PATH_LIMIT"){"More than 7500 path or point numbers."}
                }
                "transform","gradientTransform","patternTransform" -> {
                    var rest=v
                    var count=0
                    while(rest.isNotEmpty()){
                        val match=transform.find(rest) ?: throw DrawingRule("SVG_TRANSFORM","Unknown or incomplete transform.")
                        drawingCheck(++count<=8 && match.range.first==0,"SVG_TRANSFORM"){"Expected up to eight transforms with no other text."}
                        val args=values(match.groupValues[2])
                        when(match.groupValues[1]){
                            "scale","translate" -> drawingCheck(args.size in 1..2,"SVG_TRANSFORM"){"Scale or translate takes one or two values."}
                            "rotate" -> drawingCheck(args.size==1 || args.size==3,"SVG_TRANSFORM"){"Rotate takes one angle and an optional center."}
                            "matrix" -> drawingCheck(args.size==6,"SVG_TRANSFORM"){"Matrix needs six values."}
                            else -> drawingCheck(args.size==1,"SVG_TRANSFORM"){"Skew needs one angle."}
                        }
                        rest=rest.substring(match.range.last+1).trimStart(' ',',')
                    }
                }
                "stroke","fill","color","stop-color","flood-color" -> drawingCheck(paint.matches(v),"SVG_PAINT"){"Expected a supported static color or local paint."}
                "opacity","fill-opacity","stroke-opacity","stop-opacity","flood-opacity" -> drawingCheck((v.removeSuffix("%").toDoubleOrNull() ?: Double.NaN) in 0.0..(if(v.endsWith('%'))100.0 else 1.0),"SVG_OPACITY"){"Opacity must be 0 to 1 or 0% to 100%."}
                "stroke-dasharray" -> if(v!="none")drawingCheck(v.split(Regex("[,\\s]+")).all{length.matches(it) && (numbers.find(it)?.value?.toDoubleOrNull() ?: -1.0) in 0.0..100000.0},"SVG_DASHES"){"Invalid or negative dash length."}
                "orient" -> drawingCheck(v=="auto" || v=="auto-start-reverse" || (v.removeSuffix("deg").toDoubleOrNull() ?: Double.NaN) in -3600.0..3600.0,"SVG_ORIENT"){"Expected auto, auto-start-reverse or an angle from −3600 to 3600."}
                "font-family" -> drawingCheck(Regex("[a-zA-Z0-9, '\"-]{1,100}").matches(v),"SVG_FONT"){"Unsupported font family or name length."}
                "baseline-shift" -> drawingCheck(v in setOf("sub","super","baseline") || length.matches(v),"SVG_BASELINE"){"Expected sub, super, baseline or a length."}
                in lengths -> {
                    drawingCheck(length.matches(v) && v.length<=22,"SVG_LENGTH"){"Expected a number with an optional supported unit, up to 22 characters."}
                    val n=requireNotNull(numbers.find(v)).value.toDouble()
                    drawingCheck(n in -100000.0..100000.0,"SVG_RANGE"){"$n is outside −100000 to 100000."}
                    if(k in setOf("r","width","height") || tag=="ellipse" && k in setOf("rx","ry"))drawingCheck(n>0,"SVG_POSITIVE"){"Value must be greater than zero."}
                    if(k in setOf("markerWidth","markerHeight","stroke-width","font-size"))drawingCheck(n in 0.0..512.0,"SVG_DIMENSION"){"Value must be between 0 and 512."}
                }
                "gradientUnits","patternUnits","patternContentUnits","clipPathUnits","maskUnits","maskContentUnits" -> drawingCheck(v=="userSpaceOnUse" || v=="objectBoundingBox","SVG_UNITS"){"Expected userSpaceOnUse or objectBoundingBox."}
                in keywords ->
                    drawingCheck(Regex("[a-zA-Z0-9 -]{1,48}").matches(v),"SVG_PRESENTATION"){"Expected a supported presentation value of 1 to 48 characters."}
                else -> throw DrawingRule("SVG_ATTRIBUTE","Unsupported attribute on <$tag>.")
            }
        }

        private fun characters(node:SvgPart,text:String){
            if(node.name !in textElements){drawingCheck(text.isBlank(),"SVG_TEXT"){"Unexpected text outside a text element."};return}
            letters+=text.length
            node.letters+=text.length
            drawingCheck(letters<=6000,"SVG_TEXT_LIMIT"){"More than 6000 text characters."}
            if(text.isNotBlank() && stack.none{it=="defs" || it in definitions} && node.name in setOf("text","tspan","textPath"))visible++
            out.append(escaped(text))
        }

        fun result(root:SvgPart):String{
            write(root)
            drawingCheck(visible>0,"SVG_EMPTY"){"No drawing or text outside definitions."}
            drawingCheck(out.length<=MAX_SCENE_BYTES,"SVG_SIZE"){"Rebuilt SVG exceeds $MAX_SCENE_BYTES characters."}
            SvgLinks.verify(root,ids)
            return out.toString()
        }
    }
}
