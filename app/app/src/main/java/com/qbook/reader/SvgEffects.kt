package com.qbook.reader

/** Static effects over the source drawing and earlier filter outputs only.
 * Never accept a file, an image input, a shader program or an external URL. */
internal object SvgEffects {
    private val slots=Regex("[a-zA-Z_][a-zA-Z0-9._-]{0,62}")
    private val geometry=setOf("x","y","width","height")
    private val scales=setOf("userSpaceOnUse","objectBoundingBox")
    private val modes=setOf("normal","multiply","screen","darken","lighten","overlay","difference",
        "exclusion","color-dodge","color-burn","hard-light","soft-light","hue","saturation","color","luminosity")
    private val fields=mapOf(
        "feDropShadow" to setOf("stdDeviation"),"feGaussianBlur" to setOf("stdDeviation","edgeMode"),
        "feMorphology" to setOf("radius","operator"),"feBlend" to setOf("mode"),
        "feColorMatrix" to setOf("type","values"),"feComposite" to setOf("operator","k1","k2","k3","k4")
    )
    private val special=fields.values.flatten().toSet()+setOf("in","in2","result","filterUnits","primitiveUnits")
    fun handles(key:String)=key in special

    fun region(node:SvgPart){
        val p=node.attrs
        val units=p["filterUnits"] ?: "objectBoundingBox"
        drawingCheck(units in scales && (p["primitiveUnits"] ?: "userSpaceOnUse") in scales,"SVG_FILTER"){"Unknown filter coordinate units."}
        for(child in node.content.filterIsInstance<SvgPart>()+node){
            for(k in geometry){
                val v=child.attrs[k] ?: continue
                val n=v.removeSuffix("%").toDoubleOrNull() ?: Double.NaN
                val cap=when{
                    v.endsWith('%')->300.0
                    child===node && units=="objectBoundingBox" ->3.0
                    child!==node && p["primitiveUnits"]=="objectBoundingBox" ->3.0
                    else->3000.0
                }
                drawingCheck(n in -cap..cap,"SVG_FILTER_REGION"){"Filter $k exceeds the bounded rendering area."}
            }
        }
        drawingCheck(node.content.filterIsInstance<SvgPart>().count{it.name.startsWith("fe")} in 1..12,
            "SVG_FILTER"){"A filter needs 1 to 12 stages."}
        val known=mutableSetOf("SourceGraphic","SourceAlpha","FillPaint","StrokePaint")
        for(stage in node.content.filterIsInstance<SvgPart>()){
            for(child in listOf(stage)+stage.content.filterIsInstance<SvgPart>()){
                for(key in listOf("in","in2"))child.attrs[key]?.let{
                    drawingCheck(it in known,"SVG_FILTER_INPUT"){"Unknown or forward filter input "+it.take(64)+"."}
                }
            }
            stage.attrs["result"]?.let{known+=it}
        }
    }

    private fun list(raw:String,cap:Double,positive:Boolean=false):List<Double>{
        drawingCheck(raw.length in 1..400,"SVG_FILTER"){"Invalid effect parameter list."}
        return raw.split(Regex("[,\\s]+")).map{
            val n=it.toDoubleOrNull() ?: Double.NaN
            val lower=if(positive)0.0 else -cap
            drawingCheck(n in lower..cap,"SVG_FILTER"){"Effect value must be within $lower and $cap."}
            n
        }
    }
    fun check(node:SvgPart){
        val p=node.attrs
        val tag=node.name
        if(tag=="feMerge")drawingCheck(node.content.filterIsInstance<SvgPart>().size in 1..8,
            "SVG_FILTER"){"Merge needs 1 to 8 inputs."}
        for((k,v) in p){
            if(k !in special)continue
            val allowed=when(k){
                "in","result"->tag!="feMerge" || k=="result"
                "in2"->tag=="feBlend" || tag=="feComposite"
                else->k in fields[tag].orEmpty()
            }
            drawingCheck(allowed,"SVG_FILTER"){"Unsupported $k on <$tag>."}
            val valid=when(k){
                "in","in2","result" -> slots.matches(v)
                "mode" -> v in modes
                "edgeMode" -> v in setOf("none","duplicate","wrap")
                "operator" -> if(tag=="feMorphology")v in setOf("dilate","erode")
                    else v in setOf("over","in","out","atop","xor","arithmetic","lighter")
                "type" -> v in setOf("matrix","saturate","hueRotate","luminanceToAlpha")
                "values" -> when(p["type"] ?: "matrix"){
                    "matrix" -> list(v,32.0).size==20
                    "saturate" -> list(v,8.0,true).size==1
                    "hueRotate" -> list(v,3600.0).size==1
                    else -> false
                }
                "stdDeviation","radius" -> list(v,if(k=="radius")8.0 else 24.0,true).size in 1..2
                else -> list(v,16.0).size==1
            }
            drawingCheck(valid,"SVG_FILTER"){"Unsupported $k on <$tag>."}
        }
    }
}
