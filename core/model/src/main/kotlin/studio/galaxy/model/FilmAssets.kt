package studio.galaxy.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.InputStream
import java.security.MessageDigest

fun validAsset(id:String)=id.length==64 && id.all{it in 'a'..'f' || it in '0'..'9'}
fun assetId(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){"%02x".format(it)}

fun InputStream.bounded(max:Int):ByteArray {
    require(max in 1..2_000_000)
    val bytes=ByteArray(max+1)
    var n=0
    while(n<=max) {
        val got=read(bytes,n,bytes.size-n)
        if(got<0)break
        require(got>0){"Import stalled"}
        n+=got
    }
    require(n<=max){"File exceeds size limit"}
    return bytes.copyOf(n)
}

fun sdrLook(data:ByteArray):Cube {
    require(data.size<=2_000_000)
    val src=Cube.parse(data.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF"))
    require(src.domainMin.all{it==0f} && src.domainMax.all{it==1f}){"Expected a normalized SDR LUT"}
    require(src.data.all{it in 0f..1f}){"LUT output exceeds SDR range"}
    if(src.size==17)return src
    val buf=FloatArray(17*17*17*3)
    var i=0
    for(b in 0..16)for(g in 0..16)for(r in 0..16) {
        val v=src.sample(r/16f,g/16f,b/16f)
        for(x in v)buf[i++]=x
    }
    return Cube(17,src.domainMin,src.domainMax,buf)
}

@Serializable private data class RecipeFile(val schema:Int,val settings:Recipe)
private val recipeJson=Json {encodeDefaults=true;prettyPrint=true}
fun exportRecipe(recipe:Recipe)=recipeJson.encodeToString(RecipeFile(1,recipe.storable()))
fun importRecipe(text:String):Recipe {
    require(text.length<=16384)
    val file=recipeJson.decodeFromString<RecipeFile>(text)
    require(file.schema==1){"Unsupported recipe version"}
    val recipe=file.settings.storable()
    val d=recipe.dials
    require(d.iso>0 && d.exposureNs>0 && d.zoom.isFinite() && d.zoom>=1f)
    require(d.focus==null || d.focus.isFinite() && d.focus>=0f)
    return recipe
}

private val studioPattern=Regex("(?:(?:photo|edit)-[a-f0-9]{32}[.]jpg|photo-[a-f0-9]{32}[.]heic|raw-[a-f0-9]{32}[.]dng|(?:silent|sound|grade)-[a-f0-9]{32}[.]mp4)")
fun isStudioFile(name:String)=studioPattern.matches(name)

fun gradeBudget(durationUs:Long,bitRate:Int):Long {
    require(durationUs in 1..3_600_000_000L && bitRate in 1..100_000_000)
    return 512L*1024*1024 + (durationUs/1000000+1)*bitRate*5/32
}

data class Touch(val x:Float,val y:Float,val width:Int,val height:Int,val viewport:Fit?=null)
fun sensorPoint(t:Touch,w:Int,h:Int,turn:Int,sensorWidth:Int,sensorHeight:Int):Pair<Int,Int>? {
    if(t.width<=0 || t.height<=0 || sensorWidth<1 || sensorHeight<1)return null
    val f=t.viewport?:fitVideo(w,h,turn,t.width,t.height)
    val a=(t.x-f.x)/f.width
    val b=(t.y-f.y)/f.height
    if(a !in 0f..1f || b !in 0f..1f)return null
    val (x,y)=when(turn){90->b to 1f-a;180->1f-a to 1f-b;270->1f-b to a;else->a to b}
    val scale=minOf(sensorWidth.toFloat()/w,sensorHeight.toFloat()/h)
    return (sensorWidth/2+(x-.5f)*w*scale).toInt().coerceIn(0,sensorWidth-1) to
        (sensorHeight/2+(y-.5f)*h*scale).toInt().coerceIn(0,sensorHeight-1)
}
