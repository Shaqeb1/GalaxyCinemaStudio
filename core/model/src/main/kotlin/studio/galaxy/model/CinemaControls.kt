package studio.galaxy.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlin.math.*

fun frameNs(fps:Int):Long {
    require(fps==24 || fps==30)
    return 1_000_000_000L/fps
}
fun shutterTime(fps:Int,degrees:Float):Long {
    require(degrees>0 && degrees<=360)
    return (frameNs(fps)*degrees.toDouble()/360).roundToLong()
}
fun shutterAngle(fps:Int,ns:Long)=360.0*ns/frameNs(fps)

@Serializable data class Dials(
    val manual:Boolean=false,val iso:Int=100,val exposureNs:Long=16_666_666L,
    val ev:Int=0,val aeLock:Boolean=false,val focus:Float?=null,
    val wbMode:Int=1,val wbLock:Boolean=false,val kelvin:Int?=null,val zoom:Float=1f,val flicker:Int?=null,val facePriority:Boolean=false
)

@Serializable data class Recipe(
    val lens:String,val height:Int=1080,val fps:Int=30,val baked:Boolean=false,
    val look:Int=0,val strength:Int=65,val dials:Dials=Dials(),val matte:Int=0,val lut:String?=null,
    val video:VideoOptions=VideoOptions(),val film:Film=Film()
) {
    init {
        require(lens.isNotBlank() && lens.length<=64 && height in setOf(1080,2160))
        require(fps==30 || (fps==24 && height==1080))
        require(lut==null || validAsset(lut))
        require(look!=4 || lut!=null)
        require((look in 2..lookNames.lastIndex || (look==0 && (!baked || film.enabled))) && strength in 1..100 && matte in 0..3)
    }
    fun plan(rolling:Boolean=true)=GpuPlan(lens,height,when {
        !rolling->Master.PREVIEW
        baked->Master.GRADED
        else->Master.CLEAN
    },look=look,strength=if(look==0)0 else strength,fps=fps,lut=if(look==4)lut else null,video=video,film=film)
    fun atRate(rate:Int)=copy(fps=rate,dials=dials.copy(
        exposureNs=shutterTime(rate,shutterAngle(fps,dials.exposureNs).toFloat().coerceIn(.001f,360f))))
    // A lock acquires the live scene. Never represent it as a saved exposure or illuminant.
    fun storable()=copy(dials=dials.copy(aeLock=false,wbLock=false,facePriority=false))
}

data class LensSpec(
    val id:String,val focal:Float,val isoRange:IntRange?,val exposure:LongRange?,
    val maxFocus:Float,val evRange:IntRange,val evStep:Float,val aeLock:Boolean,
    val wbModes:List<Int>,val wbLock:Boolean,val kelvin:IntRange?,val rates:List<Int>,val zoomMax:Float=1f,val flickerModes:List<Int> = emptyList(),val faces:Int=0
) {
    fun shutterRange(rate:Int):LongRange?=exposure?.let {
        (it.first..min(it.last,frameNs(rate))).takeUnless{v->v.isEmpty()}
    }
    fun issue(r:Recipe):String? {
        val d=r.dials
        return when {
            r.lens!=id || r.fps !in rates -> "Lens or frame rate unavailable"
            d.facePriority && faces==0 -> "Face metering unavailable"
            d.flicker!=null && d.flicker !in flickerModes -> "Anti-banding unavailable"
            d.zoom !in 1f..zoomMax -> "Zoom outside this lens range"
            d.manual && (isoRange?.contains(d.iso)!=true || shutterRange(r.fps)?.contains(d.exposureNs)!=true) -> "ISO or shutter outside this lens range"
            d.manual && (d.aeLock || d.ev!=0) -> "Manual exposure excludes AE lock and compensation"
            d.aeLock && !aeLock -> "AE lock unavailable"
            d.ev !in evRange -> "Exposure compensation unavailable"
            d.focus!=null && (maxFocus<=0f || d.focus !in 0f..maxFocus) -> "Manual focus unavailable"
            d.wbLock && (!wbLock || d.wbMode!=1 || d.kelvin!=null) -> "Use auto WB before locking"
            d.kelvin!=null && (kelvin?.contains(d.kelvin)!=true || d.wbMode!=0) -> "Camera colour temperature unavailable"
            d.kelvin==null && (d.wbMode==0 || d.wbMode !in wbModes) -> "WB mode unavailable"
            else -> null
        }
    }
}

data class Observed(val iso:Int?,val timeNs:Long?,val focus:Float?,val ev:Int?,
                    val ae:Int?,val af:Int?,val awb:Int?,val aeLock:Boolean?,val wbLock:Boolean?,val kelvin:Int?) {
    fun mismatch(d:Dials):String?=when {
        d.manual && (ae!=0 || iso==null || abs(iso-d.iso)>max(1.0,d.iso*.05) ||
            timeNs==null || abs(timeNs-d.exposureNs)>d.exposureNs*.04) -> "Check exposure"
        !d.manual && (ae==0 || (d.aeLock && aeLock!=true) || (d.ev!=0 && ev!=d.ev)) -> "Check AE"
        d.focus!=null && (af!=0 || focus==null || abs(focus-d.focus)>.25f) -> "Check focus"
        d.kelvin!=null && (awb!=0 || kelvin==null || abs(kelvin-d.kelvin)>100) -> "Check temperature"
        d.wbLock && wbLock!=true || d.wbMode>1 && awb!=d.wbMode -> "Check white balance"
        else -> null
    }
    fun json()=buildJsonObject {
        put("iso",iso);put("exposureNs",timeNs);put("diopters",focus);put("evSteps",ev)
        put("ae",ae);put("af",af);put("awb",awb);put("aeLock",aeLock);put("wbLock",wbLock);put("kelvin",kelvin)
    }
}

data class LumaScope(val bins:IntArray,val density:IntArray,val parade:IntArray,val vectors:IntArray,
    val luma:IntArray,val fit:Fit?=null,val scene:ByteArray?=null) {
    val hint:String get(){
        val n=bins.sum()
        return when{
            bins[63]>n*.025 && bins[0]>n*.025->"High contrast · protect highlights"
            bins[63]>n*.025->"Highlights clipping · lower EV"
            bins.take(12).sum()>n*.70->"Low light · try Night blend"
            bins[0]>n*.08->"Deep shadows · check exposure"
            else->"Levels within range"
        }
    }
}
fun lumaScope(pixels:ByteArray,width:Int=128,height:Int=72):LumaScope {
    require(width in 1..256 && height in 1..256 && pixels.size==width*height*4)
    val bins=IntArray(64)
    val wave=IntArray(64*64)
    val parade=IntArray(3*64*64)
    val vectors=IntArray(64*64)
    val luma=IntArray(width*height)
    for(i in 0 until width*height) {
        fun channel(c:Int)=pixels[4*i+c].toInt() and 255
        val y=(54*channel(0)+183*channel(1)+19*channel(2)) shr 10
        luma[i]=y
        for(c in 0..2)parade[c*4096+(63-channel(c)/4)*64+i%width*64/width]++
        val cb=(32+(channel(2)-y*4)*.135).toInt().coerceIn(0,63)
        val cr=(32-(channel(0)-y*4)*.159).toInt().coerceIn(0,63)
        vectors[cr*64+cb]++
        bins[y]++
        wave[(63-y)*64+i%width*64/width]++
    }
    return LumaScope(bins,wave,parade,vectors,luma)
}

fun eligibleRates(report:Report?,id:String):List<Int> {
    if(report==null)return emptyList()
    val rates=mutableListOf<Int>()
    for(rate in listOf(30,24)) {
        val trial=report.trials.lastOrNull {
            val c=it.requested
            c.cameraId==id && c.height==1080 && c.requestedFps==rate && c.dynamicRange=="SDR" &&
                c.mode==(if(rate==30)"VIDEO" else "RATE")
        }
        if(trial?.status in setOf(Evidence.CONFIGURED,Evidence.VALIDATED) && trial?.failure==null &&
            trial?.observations?.get("baselinePass")==JsonPrimitive(true))rates+=rate
    }
    return rates
}

fun matteLimits(index:Int,width:Int,height:Int):Pair<Float,Float> {
    val target=when(index){1->2.39f;2->1.85f;3->1f;else->return 0f to 0f}
    val aspect=width.toFloat()/height
    return .5f*min(1f,target/aspect) to .5f*min(1f,aspect/target)
}
