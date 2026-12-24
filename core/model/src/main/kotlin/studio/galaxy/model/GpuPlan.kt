package studio.galaxy.model

import kotlinx.serialization.json.*
import kotlin.math.*

enum class Master { PREVIEW, CLEAN, GRADED }
@kotlinx.serialization.Serializable
data class VideoOptions(val hevc:Boolean=false,val tier:Int=1) {
    init{require(tier in 0..2)}
    val mime get()=if(hevc)"video/hevc" else "video/avc"
    val label get()=if(hevc)"HEVC" else "AVC"
    fun rate(height:Int)=(if(height==1080)listOf(12,20,35) else listOf(35,55,85))[tier]*1_000_000
}

@kotlinx.serialization.Serializable
data class Film @JvmOverloads constructor(val grain:Int=0,val bloom:Int=0,val halation:Int=0,val vignette:Int=0,
                val contrast:Int=0,val saturation:Int=0,val warmth:Int=0,val fade:Int=0,val tint:Int=0,val grade:Grade=Grade(),val grainSize:Int=1) {
    init{
        require(grainSize in 1..4)
        require(listOf(grain,bloom,halation,vignette,fade).all{it in 0..100})
        require(listOf(contrast,saturation,warmth,tint).all{it in -100..100})
    }
    val enabled get()=grain+bloom+halation+vignette+fade>0 || contrast!=0 || saturation!=0 || warmth!=0 || tint!=0 || grade.enabled
}
// IDs are persisted in setups, takes and recipes. Keep these slots independent of collection order.
val cinemaProfiles=mapOf(34 to "field",35 to "daybook",36 to "signal",37 to "blacktop",
    38 to "north",39 to "sunprint",40 to "petal",41 to "pocket")
val extendedCinemaProfiles=mapOf(42 to "velvet",43 to "tungsten",44 to "tribar",45 to "vivid")
val allCinemaProfiles=cinemaProfiles+extendedCinemaProfiles
val lookNames=listOf("Neutral","Swap R/B","Warm","Soft contrast","Imported SDR","Noir","Amber print","Silver fade","Night blue")+extraLooks+
    allCinemaProfiles.values.map{rendering(it).name}
data class GpuPlan @JvmOverloads constructor(
    val cameraId:String?, val height:Int, val master:Master, val seconds:Int=12,
    val look:Int=2, val strength:Int=100,val fps:Int=30,val lut:String?=null,val video:VideoOptions=VideoOptions(),val film:Film=Film()
) {
    init {
        require(cameraId==null || cameraId.isNotBlank())
        require(height==1080 || height==2160)
        require(fps==30 || (fps==24 && cameraId!=null && height==1080))
        require(if(look==4)lut!=null && validAsset(lut) && cameraId!=null else lut==null)
        require(look in 1..lookNames.lastIndex && strength in 1..100 || look==0 && strength==0 && (master!=Master.GRADED || film.enabled) && cameraId!=null)
        require(seconds in listOf(12,30))
        if(cameraId==null)require(seconds==12 && height==1080 && !film.enabled)
    }
    val source get()=cameraId?.let{"Rear $it"}?:"Pattern"
    val synthetic get()=cameraId==null
    val width get()=if(height==1080)1920 else 3840
    val bitrate get()=video.rate(height)
    val recording get()=master!=Master.PREVIEW
    val grade get()=master==Master.GRADED
    val lookLabel get()=lookNames[look]
    val reserve get()=512L*1024*1024
    val requiredBytes get()=if(recording) reserve+bitrate.toLong()*seconds*5/32 else 0L
    val key get()=listOf(cameraId?:"pattern",height,fps,video.label,video.tier,master.name,if(grade)film else "",if(grade)look else 0,if(grade)strength else 0,if(grade)lut.orEmpty() else "").joinToString("|")
    fun outputStrength(preview:Boolean)=if(preview || grade)if(look==0 && film.grade.enabled)1f else strength/100f else 0f
    fun candidate()=Candidate(cameraId?:"pattern",width,height,fps,Evidence.ADVERTISED,
        backend="Camera2/GLES3/"+video.label,mode="GPU",effects=if(grade)lookLabel else "NONE",seconds=seconds)
}

fun supportsBitrate(encoder:JsonObject,rate:Int):Boolean{
    val range=encoder["bitrates"] as? JsonArray?:return true // older scans rely on the runtime check
    if(range.size!=2)return false
    val lo=range[0].jsonPrimitive.intOrNull?:return false
    val hi=range[1].jsonPrimitive.intOrNull?:return false
    return rate in lo..hi
}

fun gpuGate(plan:GpuPlan,report:Report?,runs:List<JsonObject>):String? {
    if(plan.synthetic)return null
    val id=plan.cameraId
    if(report==null || report.cameras.none{it["id"]==JsonPrimitive(id) && it["publicId"]==JsonPrimitive(true) &&
        it["facing"]==JsonPrimitive("Rear")})return "Scan a public rear camera in Hardware."
    fun baseline(h:Int)=report.trials.lastOrNull {
        val p=it.requested
        p.cameraId==id && p.mode=="VIDEO" && p.height==h && p.requestedFps==30 && p.dynamicRange=="SDR"
    }?.let{it.status in setOf(Evidence.CONFIGURED,Evidence.VALIDATED) && it.failure==null &&
        it.observations["baselinePass"]==JsonPrimitive(true)}==true
    if(!baseline(1080))return "Pass the 1080p SDR test in Hardware on this lens."
    if(plan.height==2160 && !baseline(2160)) return "Pass the 2160p SDR test in Hardware on this lens."
    if(plan.fps==24 && 24 !in eligibleRates(report,checkNotNull(id)))return "Pass Hardware 1080p24 on this lens first."
    if(!plan.recording)return null
    if(report.encoders.none { it["hardware"]==JsonPrimitive(true) && it["surfaceInput"]==JsonPrimitive(true) &&
        it["mime"]==JsonPrimitive(plan.video.mime) && supportsBitrate(it,plan.bitrate) && it["${plan.width}x${plan.height}@${plan.fps}"]==JsonPrimitive(true)})
        return "No matching hardware ${plan.video.label} surface encoder in the scan."
    fun passed(p:GpuPlan,minimum:Int=12):Boolean {
        val recent=runs.asReversed().filter {
            it["key"]==JsonPrimitive(p.key) && it["scanUtc"]==JsonPrimitive(report.scannedUtc) &&
                it["appVersion"]==JsonPrimitive(report.appVersion)
        }.takeWhile { it["status"]==JsonPrimitive("CONFIGURED") && it["complete"]==JsonPrimitive(true) }
        return recent.any { (it["seconds"]?.jsonPrimitive?.intOrNull?:0)>=minimum }
    }
    if(plan.height==2160 && !passed(plan.copy(height=1080,master=Master.CLEAN,seconds=12)))
        return "First record 12 s clean at 1080p on this lens."
    if(plan.grade && !passed(plan.copy(master=Master.CLEAN,seconds=12)))
        return "First record 12 s clean at ${plan.height}p and ${plan.fps} fps."
    val required=if(plan.seconds>12)12 else 0
    if(required>0 && !passed(plan,required))
        return "Pass the $required s test for this lens, size and output first."
    return null
}

fun gpuSafety(thermal:Int,available:Long,plan:GpuPlan,opening:Boolean):String?=when {
    thermal>=3 -> "Thermal stop"
    plan.recording && available < (if(opening)plan.requiredBytes else plan.reserve) ->
        if(opening)"Insufficient storage with reserve" else "Storage stop"
    else -> null
}

fun gpuFileFailure(file:JsonObject,plan:GpuPlan,rotation:Int,submitted:Int,written:Int,
                   rejected:Int,cameraFailures:Int,pattern:JsonObject?):String?=when {
    file["baselinePass"]!=JsonPrimitive(true) || file["mime"]!=JsonPrimitive(plan.video.mime) ||
        file["audioTrack"]!=JsonPrimitive(false) -> "File track or cadence mismatch"
    submitted<=0 || file["frames"]!=JsonPrimitive(written) || written!=submitted -> "Frame count mismatch"
    (file["rotation-degrees"]?.jsonPrimitive?.intOrNull?:0)!=rotation -> "Rotation tag mismatch"
    rejected!=0 || cameraFailures!=0 -> "Camera frames require review"
    plan.synthetic && pattern?.get("passed")!=JsonPrimitive(true) -> "Pattern colours or overlay isolation failed"
    else -> null
}

// Normalize camera time once. Preserve gaps for the file analysis instead of inventing frames.
class FrameClock {
    private var origin=-1L
    private var previous=-1L
    var frames=0;private set
    var longGaps=0;private set
    var rejected=0;private set
    var elapsedNs=0L;private set
    fun accept(timestamp:Long):Long? {
        if(timestamp<0 || (previous>=0 && timestamp-previous<1000L)) {rejected++;return null}
        if(origin<0) origin=timestamp
        if(previous>=0 && timestamp-previous>50_000_000L) longGaps++
        previous=timestamp
        elapsedNs=timestamp-origin
        frames++
        return elapsedNs
    }
}

fun viewRotation(turn:Int):FloatArray {
    require(turn in listOf(0,90,180,270))
    // Inverse rotation from the upright preview to the sensor texture, centred at (0.5,0.5).
    return when(turn) {
        90->floatArrayOf(0f,1f,-1f,0f)
        180->floatArrayOf(-1f,0f,0f,-1f)
        270->floatArrayOf(0f,-1f,1f,0f)
        else->floatArrayOf(1f,0f,0f,1f)
    }
}
data class Fit(val x:Int,val y:Int,val width:Int,val height:Int)
fun fitVideo(width:Int,height:Int,turn:Int,screenW:Int,screenH:Int):Fit {
    require(screenW>0 && screenH>0 && width>0 && height>0)
    val w=if(turn%180==0)width else height
    val h=if(turn%180==0)height else width
    val scale=min(screenW.toDouble()/w,screenH.toDouble()/h)
    val x=(w*scale).roundToInt().coerceIn(1,screenW)
    val y=(h*scale).roundToInt().coerceIn(1,screenH)
    return Fit((screenW-x)/2,(screenH-y)/2,x,y)
}

fun patternColor(index:Int,look:Int,strength:Float):Int {
    val pixel=intArrayOf(0x303030,0xc04020,0x40a050,0x2020e0,0x808080,0x18b8cc,0xc0b028,0xfafafa)[index]
    val channels=FloatArray(3){((pixel shr (16-it*8)) and 255)/255f}
    val mapped=Cube.fixture(look).sample(channels[0],channels[1],channels[2])
    val v=IntArray(3){((channels[it]+strength*(mapped[it]-channels[it]))*255).roundToInt()}
    return rgb(v[0],v[1],v[2])
}

fun maxChannelError(pixel:Int,expected:Int)=listOf(0,8,16).maxOf {shift->
    abs(((pixel shr shift) and 255)-((expected shr shift) and 255))
}
