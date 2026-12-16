package com.qbook.reader

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.math.*

internal data class FigureSource(val path:String,val hash:String,val width:Int,val height:Int) {
    val pdf=path.substringAfterLast('/').substringBefore('-').toIntOrNull() ?: 0
    val w=(1000.0*width/max(1,max(width,height))).roundToInt().coerceAtLeast(1)
    val h=(1000.0*height/max(1,max(width,height))).roundToInt().coerceAtLeast(1)
    val small get()=max(width,height)<=104 || min(width,height)<28
    val oversized get()=width.toLong()*height>6_000_000L || max(width,height)>4800
}

internal data class FigureDecision(val scene:String?=null,val reason:String="original")

// Version 1 is numeric data and text only. Never accept arbitrary SVG, CSS,
// path strings, browser actions, URLs or program fragments from the model.
internal object FigureScene {
    private val colors=setOf("ink","paper","blue","red","green","gold","muted","shade")
    private val unsafe=Regex("""[<>\u0000-\u001f]|\\(?:html|href|url|include|class|style|def|let|newcommand|require|input|color|rule|raisebox|kern|space|unicode)""",RegexOption.IGNORE_CASE)
    private fun JSONArray.num(i:Int,lo:Double,hi:Double):Double{
        val n=(opt(i) as? Number)?.toDouble() ?: throw DrawingRule("SHAPE_TYPE","Value $i must be numeric.")
        drawingCheck(n.isFinite() && n in lo..hi,"SHAPE_RANGE"){"Value $i is $n. Expected $lo to $hi."}
        return n
    }
    private fun JSONArray.str(i:Int)=opt(i) as? String ?: throw DrawingRule("SHAPE_TYPE","Value $i must be text.")
    private fun JSONArray.paint(i:Int,fill:Boolean=false){
        drawingCheck(str(i) in colors || (fill && str(i)=="none"),"SHAPE_COLOR"){"Unsupported color at value $i."}
    }

    fun parse(source:FigureSource,response:String):FigureDecision {
        drawingCheck(response.length in 2..48000,"SHAPE_SIZE"){"Received ${response.length} characters. Expected 2 to 48000."}
        // Bound nesting before passing external data to recursive JSON parsers.
        var depth=0;var quoted=false;var escape=false
        for(c in response){
            if(escape){escape=false;continue}
            if(quoted && c=='\\'){escape=true;continue}
            if(c=='"'){quoted=!quoted;continue}
            if(!quoted){
                if(c=='[' || c=='{')drawingCheck(++depth<=5,"SHAPE_DEPTH"){"Nesting exceeds 5 levels."}
                if(c==']' || c=='}')drawingCheck(--depth>=0,"SHAPE_JSON"){"Unexpected closing bracket."}
                drawingCheck(c!='/' && c!='\'',"SHAPE_JSON"){"Unexpected character outside a JSON string."}
            }
        }
        drawingCheck(depth==0 && !quoted,"SHAPE_JSON"){"Incomplete array, object or string."}
        val raw=response.trim().let{if(it.startsWith("```json") && it.endsWith("```")) it.drop(7).dropLast(3).trim() else it}
        if(raw=="KEEP_ORIGINAL")return FigureDecision()
        val tok=JSONTokener(raw)
        val obj=tok.nextValue() as? JSONObject ?: throw DrawingRule("SHAPE_JSON","Expected a JSON object.")
        drawingCheck(tok.nextClean()=='\u0000',"SHAPE_JSON"){"Unexpected content after the drawing."}
        if(obj.optString("decision")=="KEEP_ORIGINAL"){
            val reason=obj.optString("reason")
            return FigureDecision(reason=if(reason in setOf("data","photo","complex","uncertain","mark"))reason else "original")
        }
        drawingCheck(obj.keys().asSequence().toSet()==setOf("decision","items") && obj.getString("decision")=="RECONSTRUCT","SHAPE_FIELDS"){"Expected RECONSTRUCT and items only."}
        val items=obj.getJSONArray("items")
        drawingCheck(items.length() in 1..220,"SHAPE_COUNT"){"${items.length()} items. Expected 1 to 220."}
        var points=0
        var letters=0
        var graphics=0
        val w=source.w.toDouble()
        val h=source.h.toDouble()
        for(i in 0 until items.length()){
            val op=items.optJSONArray(i) ?: throw DrawingRule("SHAPE_ITEM","Item ${i+1} must be an array.")
            val type=op.opt(0) as? String ?: throw DrawingRule("SHAPE_TYPE","Item ${i+1} needs an operation.")
            try {
            fun size(n:Int)=drawingCheck(op.length()==n,"SHAPE_ARITY"){"Expected $n entries including the operation, received ${op.length()}."}
            fun x(j:Int)=op.num(j,0.0,w)
            fun y(j:Int)=op.num(j,0.0,h)
            fun pen(j:Int){op.paint(j);op.num(j+1,0.5,20.0)}
            fun dash(j:Int)=drawingCheck(op.str(j) in setOf("solid","dash","dot"),"SHAPE_DASH"){"Expected solid, dash or dot."}
            fun tips(j:Int)=drawingCheck(op.str(j) in setOf("none","end","both"),"SHAPE_ARROW"){"Expected none, end or both."}
            if(type!="text" && type!="math")graphics++
            when(type){
                "function" -> {
                    // Convert a bounded postfix calculation to samples once.
                    // Readers never evaluate expressions or book-provided code.
                    size(13)
                    val left=x(1);val top=y(2);val right=x(3);val bottom=y(4)
                    drawingCheck(right>left && bottom>top,"SHAPE_PLOT"){"Invalid plot bounds."}
                    val bounds=(5..8).map{op.num(it,-1e9,1e9)}
                    val (xmin,xmax,ymin,ymax)=bounds
                    drawingCheck(xmin<xmax && ymin<ymax,"SHAPE_PLOT"){"Axis ranges must increase."}
                    val tokens=op.getJSONArray(9)
                    drawingCheck(tokens.length() in 1..48,"SHAPE_EXPRESSION"){"Expected 1 to 48 expression tokens."}
                    pen(10);dash(12)
                    val coords=JSONArray()
                    var previous:Double?=null
                    for(j in 0..192){
                        val t=j/192.0
                        val value=calculate(tokens,xmin+t*(xmax-xmin))
                        val y=(value-ymin)/(ymax-ymin)
                        drawingCheck(y in -0.000001..1.000001 && abs(y-(previous ?: y))<0.25,"SHAPE_PLOT"){"Curve exits its range or jumps by 25% or more at sample $j."}
                        previous=y
                        coords.put(round((left+t*(right-left))*10)/10)
                        coords.put(round((bottom-y.coerceIn(0.0,1.0)*(bottom-top))*10)/10)
                    }
                    points+=193
                    items.put(i,JSONArray().put("poly").put(coords).put(op.str(10)).put(op.getDouble(11)).put("none").put(op.str(12)))
                }
                "line" -> {
                    size(9);val a=x(1);val b=y(2);val c=x(3);val d=y(4)
                    drawingCheck(a!=c || b!=d,"SHAPE_LINE"){"Line endpoints coincide."}
                    pen(5);dash(7);tips(8)
                }
                "curve" -> {
                    size(13);for(j in 1..7 step 2){x(j);y(j+1)}
                    pen(9);dash(11);tips(12)
                }
                "rect","oval" -> {
                    size(8)
                    val a=x(1);val b=y(2)
                    val rx=op.num(3,0.5,w);val ry=op.num(4,0.5,h)
                    drawingCheck(a+rx<=w && b+ry<=h,"SHAPE_BOUNDS"){"Shape extends beyond the right or bottom edge of the $w × $h canvas."}
                    if(type=="oval")drawingCheck(a>=rx && b>=ry,"SHAPE_BOUNDS"){"Oval extends past the left or top edge."}
                    pen(5);op.paint(7,true)
                }
                "poly" -> {
                    size(6)
                    val p=op.getJSONArray(1);drawingCheck(p.length() in 4..512 && p.length()%2==0,"SHAPE_POLY"){"Expected 2 to 256 coordinate pairs."}
                    points+=p.length()/2
                    for(j in 0 until p.length() step 2){p.num(j,0.0,w);p.num(j+1,0.0,h)}
                    pen(2);op.paint(4,true);dash(5)
                    if(op.str(4)!="none")drawingCheck(p.length()>=6,"SHAPE_POLY"){"Filled polygons need at least 3 points."}
                }
                "text","math" -> {
                    size(7);x(1);y(2)
                    val label=op.str(3)
                    drawingCheck(label.isNotBlank() && label.length<=140 && !unsafe.containsMatchIn(label),"SHAPE_LABEL"){"Label is blank, longer than 140 characters or contains blocked markup or commands."}
                    letters+=label.length
                    op.num(4,8.0,100.0)
                    op.paint(5)
                    drawingCheck(op.str(6) in setOf("start","middle","end"),"SHAPE_ALIGN"){"Expected start, middle or end."}
                }
                "grid" -> {
                    size(10)
                    val x=x(1);val y=y(2)
                    val cols=op.num(3,2.0,18.0);val rows=op.num(4,2.0,18.0)
                    drawingCheck(cols%1.0==0.0 && rows%1.0==0.0,"SHAPE_GRID"){"Rows and columns must be whole numbers."}
                    val dx=op.num(5,4.0,w);val dy=op.num(6,4.0,h)
                    val r=op.num(7,1.0,min(dx,dy)/2)
                    drawingCheck(x>=r && y>=r && x+(cols-1)*dx+r<=w && y+(rows-1)*dy+r<=h,"SHAPE_GRID"){"Grid nodes extend outside the canvas."}
                    points+=(cols*rows).toInt()
                    pen(8)
                }
                else -> throw DrawingRule("SHAPE_OPERATION","Unknown drawing operation.")
            }
            drawingCheck(points<=1100 && letters<=3000,"SHAPE_LIMIT"){"$points points and $letters characters. Limits are 1100 and 3000."}
            }catch(e:DrawingRule){
                throw DrawingRule(e.rule,"Item ${i+1} (${type.take(32)}) · "+e.explanation)
            }catch(_:Exception){
                throw DrawingRule("SHAPE_ITEM","Item ${i+1} (${type.take(32)}) has missing or malformed arguments.")
            }
        }
        drawingCheck(graphics>0,"SHAPE_EMPTY"){"At least one graphic is required."}
        val scene=JSONObject().put("v",1).put("w",source.w).put("h",source.h).put("items",items).toString()
        drawingCheck(scene.toByteArray().size<=48000,"SHAPE_BYTES"){"Rebuilt scene exceeds 48000 bytes."}
        return FigureDecision(scene,"native")
    }

    private fun calculate(tokens:JSONArray,x:Double):Double{
        val stack=ArrayDeque<Double>()
        for(j in 0 until tokens.length()){
            val v=when(val token=tokens.get(j)){
                is Number->tokens.num(j,-1e9,1e9)
                "x"->x
                "pi"->PI
                "sin"->sin(stack.removeLast())
                "cos"->cos(stack.removeLast())
                "ln"->ln(stack.removeLast())
                "exp"->exp(stack.removeLast())
                "sqrt"->sqrt(stack.removeLast())
                "abs"->abs(stack.removeLast())
                else->{
                    val b=stack.removeLast()
                    val a=stack.removeLast()
                    when(token){
                        "+"->a+b
                        "-"->a-b
                        "*"->a*b
                        "/"->a/b
                        "^"->a.pow(b)
                        else->throw DrawingRule("SHAPE_EXPRESSION","Unknown function token.")
                    }
                }
            }
            drawingCheck(v.isFinite(),"SHAPE_EXPRESSION"){"Function result is not finite."}
            stack.addLast(v)
        }
        return stack.single()
    }
}
