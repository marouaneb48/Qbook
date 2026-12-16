package com.qbook.reader

/** A specific validation failure safe to display as native text. Never interpret
 * model-supplied markup, even inside the diagnostic viewer. */
internal class DrawingRule(val rule:String,val explanation:String):IllegalArgumentException(rule)

internal inline fun drawingCheck(ok:Boolean,rule:String,why:()->String){
    if(!ok)throw DrawingRule(rule,why().take(500))
}

internal inline fun <T> drawingAt(where:()->String,run:()->T):T {
    try{return run()}
    catch(e:DrawingRule){throw DrawingRule(e.rule,where()+" · "+e.explanation)}
}
