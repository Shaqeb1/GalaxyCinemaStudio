package studio.galaxy.model

import kotlin.math.max
import kotlinx.serialization.json.*

fun heatLabel(status:Int)=listOf("Normal","Light","Moderate","Severe","Critical","Emergency","Shutdown")
    .getOrNull(status)?:"Unknown"

fun GpuPlan.remainingSeconds(free:Long,observedBytesPerSec:Long=0L):Long {
    val rate=max(bitrate.toLong()*5/32,observedBytesPerSec)
    return (free.coerceAtLeast(reserve)-reserve)/rate
}

data class LoadSample(
    val thermal:Int, val headroom:Float?, val free:Long, val fileBytes:Long,
    val elapsedMs:Long, val fps:Double, val lag:Int, val gapDelta:Int,val lowMemory:Boolean=false
)

data class TakeHealth(
    val reduced:Boolean=false, val notice:String?=null, val stop:String?=null,
    val remaining:Long=0, val bytesPerSec:Long=0
)

// Only the viewfinder can be throttled. A stop is terminal for this take.
class TakeSafety(private val plan:GpuPlan,private val operator:Boolean=false) {
    private var healthySince:Long?=null
    private var stallSince:Long?=null
    private var previous:LoadSample?=null
    var state=TakeHealth()
        private set
    fun sample(s:LoadSample):TakeHealth {
        if(state.stop!=null)return state
        val prev=previous
        previous=s
        val rate=if(prev!=null && s.elapsedMs>prev.elapsedMs)
            (s.fileBytes-prev.fileBytes).coerceAtLeast(0L)*1000/(s.elapsedMs-prev.elapsedMs) else 0L
        val remaining=plan.remainingSeconds(s.free,rate)
        if(s.lag<45)stallSince=null else if(stallSince==null)stallSince=s.elapsedMs
        val stop=gpuSafety(s.thermal,s.free,plan,false)?:when {
            plan.recording && stallSince?.let{s.elapsedMs-it>=3000}==true -> "Encoder backlog stop"
            else -> null
        }
        val pressure=when {
            s.thermal>=2 || (s.headroom?:0f)>=.85f -> "Thermal pressure"
            s.lowMemory -> "Memory pressure"
            s.lag>=12 -> "Encoder backlog"
            s.elapsedMs>=2000 && (s.fps<plan.fps*.90 || s.gapDelta>=2) -> "Slow frames"
            else -> null
        }
        if(pressure!=null)healthySince=null else if(healthySince==null)healthySince=s.elapsedMs
        val reduced=pressure!=null || (state.reduced && s.elapsedMs-(healthySince?:s.elapsedMs)<10000)
        val notice=when {
            stop!=null -> stop
            plan.recording && remaining<(if(operator)12L else plan.seconds-s.elapsedMs/1000) -> "Low storage forecast"
            pressure!=null -> pressure
            reduced -> "Recovering"
            s.thermal==1 -> "Warming"
            else -> null
        }
        state=TakeHealth(reduced,notice,stop,remaining,rate)
        return state
    }
}

fun shouldDrawPreview(frame:Int,reduced:Boolean)=!reduced || frame%2==1

// Only files with a name created by the GPU recorder may enter recovery or local review.
private val stemPattern=Regex("gpu-(1080|2160)-(clean|graded)-([0-9]{13}|[0-9a-f]{32})")
fun isGpuStem(name:String)=stemPattern.matches(name)
fun isGpuMovie(name:String)=name.endsWith(".mp4") &&
    isGpuStem(name.removeSuffix(".mp4").removeSuffix("-partial"))

fun pendingNames(stem:String):List<String> {
    require(isGpuStem(stem))
    return listOf("$stem.mp4","$stem-partial.mp4","$stem.part")
}

fun interruptedTake(entry:JsonObject,history:List<JsonObject>,now:String,
                    inspect:(String)->Pair<Long,String>?):JsonObject? {
    val stem=entry.getValue("session").jsonPrimitive.content
    if(history.any{it["session"]==JsonPrimitive(stem)})return null
    val media=pendingNames(stem).firstNotNullOfOrNull{name->inspect(name)?.let{name to it}}
    return buildJsonObject {
        entry.forEach{(k,v)->put(k,v)}
        put("finishedUtc",now);put("status","FAILED");put("complete",false)
        put("stopReason","RESTART");put("failure","Interrupted session found at startup")
        put("clip",media?.first);put("bytes",media?.second?.first)
        put("recovery",media?.second?.second?:"No file found")
    }
}
