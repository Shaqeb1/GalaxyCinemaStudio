package studio.galaxy.model

import kotlinx.serialization.json.*

enum class QuickVideoPhase {
    IDLE, STARTING, RECORDING, FINALIZING;

    // Stop can race a queued CameraX Start. Only the arming phase accepts that event.
    fun onRecorderStart() = if (this == STARTING) RECORDING else this
}

/** A retained file can still require review. Do not hide its warning behind automatic playback. */
data class QuickVideoResult(val message: String, val autoReview: Boolean)

/** Catch truncated tracks and large start/end offsets. This cannot prove perceptual sync. */
fun JsonObject.audioEndpointsAligned(): Boolean {
    fun within(key: String) = (get(key) as? JsonPrimitive)?.longOrNull?.let { it in -99_999L..99_999L } == true
    return within("firstAudioMinusVideoPtsUs") && within("lastAudioMinusVideoPtsUs")
}

fun quickVideoResult(
    stopped: String?, geometry: Boolean, checked: Boolean, styledSummary: String?, seconds: Int, mic: Boolean
): QuickVideoResult = when {
    stopped != null -> QuickVideoResult("$stopped · check Gallery", false)
    !geometry -> QuickVideoResult("Saved · unexpected encoder crop, check Gallery", false)
    !checked -> QuickVideoResult("Saved · check video format, cadence or audio in Gallery", false)
    styledSummary != null -> QuickVideoResult("Saved · $styledSummary", true)
    else -> QuickVideoResult("Saved · ${seconds}s · ${if (mic) "Audio track" else "Silent"}", true)
}

fun quickOptions(report:Report?,id:String):List<Candidate>{
    if(report==null || report.cameras.none{it["id"]==JsonPrimitive(id) && it["facing"]==JsonPrimitive("Rear") && it["publicId"]==JsonPrimitive(true)})return emptyList()
    return report.candidates.filter{p->
        p.cameraId==id && p.status==Evidence.ADVERTISED && when(p.mode){
            "HDR"->p.dynamicRange=="HLG10" && p.requestedFps==30
            "FAST"->p.requestedFps in listOf(120,240)
            "VIDEO"->p.height==2160 && p.requestedFps==30
            "RATE"->p.requestedFps in listOf(24,60)
            else->false
        } && report.trials.lastOrNull{it.requested==p}?.let{
            it.status in setOf(Evidence.CONFIGURED,Evidence.VALIDATED) && it.failure==null &&
                it.observations["baselinePass"]==JsonPrimitive(true) &&
                (p.mode!="FAST" || it.observations["passed"]==JsonPrimitive(true)) &&
                (p.mode!="HDR" || it.observations["colorPass"]==JsonPrimitive(true))
        }==true
    }
}

/** Qualify only completed CameraX files from an explicit user recording on this scan. */
fun Report.standardTrial(id:String,start:String,track:JsonObject):Trial? {
    if(cameras.none{it["id"]==JsonPrimitive(id) && it["publicId"]==JsonPrimitive(true) && it["facing"]==JsonPrimitive("Rear")})return null
    val c=candidates.firstOrNull{it.mode=="VIDEO" && it.width==1920 && it.height==1080 && it.requestedFps==30 &&
        it.cameraId==id && it.dynamicRange=="SDR" && it.status==Evidence.ADVERTISED}?:return null
    if(track["baselinePass"]!=JsonPrimitive(true) || track["audioTrack"]!=JsonPrimitive(false) ||
       track["colorPass"]!=JsonPrimitive(true) || (track["durationUs"]?.jsonPrimitive?.longOrNull?:0L)<12_000_000L)return null
    return Trial(c,false,start,Evidence.CONFIGURED,JsonObject(track+("source" to JsonPrimitive("CameraX quick video"))))
}

fun availableSeconds(bytes:Long,bitrate:Int,extra:Long=0):Long {
    require(bitrate>0 && extra>=0)
    return ((bytes.coerceAtLeast(0)-536870912L).coerceAtLeast(0)-extra).coerceAtLeast(0)/(bitrate.toLong()*5/32).coerceAtLeast(1L)
}

fun restoreSetup(saved:Recipe?,specs:List<LensSpec>,eligible:(Recipe)->Boolean):Recipe? {
    val lens=specs.firstOrNull{it.id==saved?.lens}?:specs.firstOrNull()?:return null
    if(saved!=null && lens.issue(saved)==null && eligible(saved))return saved.storable()
    return Recipe(lens.id)
}

// Choose the nearest arriving frame to each deadline. Missed slots are never duplicated.
class IntervalClock(private val fps:Int,private val speed:Int){
    init{require(fps in listOf(24,30) && speed in listOf(1,2,5,10,30,60))}
    private var next=0L
    var submitted=0;private set
    inline fun encodeFrame(sourceNs:Long,encode:(Long,Long)->Unit){
        select(sourceNs)?.let{pts->encode(pts,sourceNs)}
    }
    fun select(ns:Long):Long?{
        require(ns>=0)
        if(speed==1){submitted++;return ns}
        if(ns+500_000_000L/fps<next)return null
        val span=speed*1_000_000_000L/fps
        next+=span*(1+(ns-next).coerceAtLeast(0L)/span)
        return submitted++*1_000_000_000L/fps
    }
}
