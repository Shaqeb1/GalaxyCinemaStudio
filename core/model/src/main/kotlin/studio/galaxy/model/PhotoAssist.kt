package studio.galaxy.model

import kotlin.math.*

data class SceneEstimate(val gain:Float,val red:Float,val blue:Float,val shadows:Float)
// Sparse linear-light sampling. Keep automatic changes small on already exposed images.
fun estimateScene(src:LinearRows):SceneEstimate {
    val row=FloatArray(src.width*3)
    val hist=IntArray(256)
    var n=0;var greys=0;var r=0.0;var g=0.0;var b=0.0
    for(y in 0 until src.height step max(1,src.height/48)){
        src.read(y,row)
        for(x in 0 until src.width step max(1,src.width/80)){
            val i=x*3
            val a=row[i];val m=row[i+1];val c=row[i+2]
            val v=(a*.2126f+m*.7152f+c*.0722f).coerceIn(0f,1f)
            hist[(v*255).roundToInt()]++;n++
            if(v in .06f.. .8f && maxOf(a,m,c)-minOf(a,m,c)<v*.33f){
                r+=a;g+=m;b+=c;greys++
            }
        }
    }
    fun pct(f:Float):Float{
        var count=0
        for(i in hist.indices){count+=hist[i];if(count>=n*f)return i/255f}
        return 1f
    }
    val target=min(.18f/max(.01f,pct(.5f)),.95f/max(.01f,pct(.98f)))
    val gain=1f+(target-1f).coerceIn(-.45f,.45f)*.18f
    fun balance(v:Double)=if(greys<max(8,n/50))1f else (g/v).toFloat().coerceIn(.88f,1.14f)
    return SceneEstimate(gain,balance(r),balance(b),(.04f-pct(.1f)).coerceAtLeast(0f)*2f)
}

fun photoStyle(name:String)=when(name){
    "Natural"->PrintSettings(smooth=.10f,detail=.035f,denoise=.055f,shoulder=0f)
    "Portrait"->PrintSettings(portraitBlur=.43f,smooth=.16f,denoise=.085f,detail=.025f,shoulder=.08f)
    "Night"->PrintSettings(autoTone=true,denoise=.33f,smooth=.42f,detail=.035f,shadows=.085f,shoulder=.16f)
    "Silver"->PrintSettings(look=27,strength=100,clarity=.3f,texture=.18f)
    "Detail"->PrintSettings(clarity=.09f,texture=.06f,detail=.13f,smooth=.08f,shoulder=0f)
    else->PrintSettings()
}

// Store at most 40 reversible steps. Multiple slider movements within a drag share one step.
class History<T>(initial:T){
    private val states=mutableListOf(initial)
    private var pos=0
    private var last:Long?=null
    private var lastField=""
    val value get()=states[pos]
    val canUndo get()=pos>0
    val canRedo get()=pos<states.lastIndex
    fun set(v:T,field:String,now:Long){
        if(v==value)return
        val coalesce=field.isNotEmpty() && field==lastField && last?.let{now-it in 0..350}==true && !canRedo && canUndo
        while(canRedo)states.removeAt(states.lastIndex)
        if(coalesce)states[pos]=v else {
            states.add(v);pos++
            if(states.size>41){states.removeAt(0);pos--}
        }
        last=now;lastField=field
    }
    fun undo():T{last=null;if(canUndo)pos--;return value}
    fun redo():T{last=null;if(canRedo)pos++;return value}
}
