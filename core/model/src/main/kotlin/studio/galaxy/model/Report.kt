package studio.galaxy.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable enum class Evidence { UNTESTED, ADVERTISED, CONFIGURED, VALIDATED, FAILED }

@Serializable data class Candidate(
    val cameraId: String, val width: Int, val height: Int,
    val requestedFps: Int = 30,
    val status: Evidence = Evidence.UNTESTED,
    val reason: String? = null,
    val dynamicRange: String = "SDR",
    val backend: String = "CameraX",
    val effects: String = "NONE",
    val mode: String = "VIDEO",
    val seconds: Int = 12
) {
    val sensorTest get() = mode in setOf("LENS","MANUAL","RAW")
    val label get() = when(mode) {
        "LENS" -> "Lens sweep"
        "MANUAL" -> "Manual controls"
        "RAW" -> "RAW · DNG"
        "HDR" -> "HLG10 · ${height}p"
        "RATE", "FAST" -> "${requestedFps} fps"
        "SOAK" -> "${seconds}s · ${height}p"
        else -> "${height}p SDR"
    }
}

@Serializable data class Trial(
    val requested: Candidate, val audio: Boolean, val startedUtc: String,
    val status: Evidence, val observations: JsonObject = JsonObject(emptyMap()),
    val failure: String? = null
)

@Serializable data class Report(
    val schemaVersion: Int = 1,
    val appVersion: String = "1.1.0-rc10",
    val cameraXVersion: String = "1.5.3",
    val scannedUtc: String,
    val device: JsonObject, val cameras: List<JsonObject>, val encoders: List<JsonObject>,
    val candidates: List<Candidate>,
    val trials: List<Trial> = emptyList(),
    val validatedProfiles: List<Candidate> = emptyList(),
    val warnings: List<String> = emptyList()
) {
    fun json() = codec.encodeToString(this)
    fun csv(): String = buildString {
        appendLine("cameraId,width,height,requestedFps,dynamicRange,advertisedStatus,reason,trialUtc,audio,trialStatus,measuredFps,videoMime,durationUs,failure,mode,seconds,summary")
        for (c in candidates) {
            val history = trials.filter { it.requested == c }
            for (t in history.ifEmpty { listOf(null) }) {
                fun field(k: String) = t?.observations?.get(k)?.jsonPrimitive?.contentOrNull
                appendLine(listOf(c.cameraId,c.width,c.height,c.requestedFps,c.dynamicRange,c.status,c.reason,
                    t?.startedUtc,t?.audio,t?.status,field("fps"),field("mime"),field("durationUs"),t?.failure,c.mode,c.seconds,field("summary"))
                    .joinToString(",") { quote(it?.toString().orEmpty()) })
            }
        }
    }
    companion object {
        val codec = Json { prettyPrint = true; encodeDefaults = true; ignoreUnknownKeys = true }
        private fun quote(value: String): String {
            val safe = if (value.trimStart().firstOrNull() in listOf('=','+','-','@')) "'"+value else value
            return "\"" + safe.replace("\"", "\"\"") + "\""
        }
    }
}

fun includesFps(bounds: List<IntRange>, fps: Int) = fps > 0 && bounds.any { fps in it }

fun candidate(id: String, width: Int, height: Int, sdrQuality: Boolean, stream: Boolean,
              ranges: List<IntRange>, encoder: Boolean, minFrameNs: Long?): Candidate {
    val problem = when {
        !sdrQuality -> "CameraX SDR quality unavailable"
        !stream -> "No matching recording size"
        !includesFps(ranges, 30) -> "No advertised AE range containing 30 fps"
        minFrameNs != null && minFrameNs > 33_400_000 -> "Frame duration too long for 30 fps"
        !encoder -> "No matching hardware surface encoder"
        else -> null
    }
    return Candidate(id,width,height,status=if (problem == null) Evidence.ADVERTISED else Evidence.UNTESTED,reason=problem)
}

fun canStart(c: Candidate, trials: List<Trial>): Boolean = c.status == Evidence.ADVERTISED &&
    (c.sensorTest || (c.height in listOf(1080,2160) &&
        (c.mode=="VIDEO" && c.height==1080 || baseline(c,trials,1080)) &&
        (c.height!=2160 || c.mode=="VIDEO" || baseline(c,trials,2160))))

private fun baseline(c:Candidate,trials:List<Trial>,height:Int) = trials.lastOrNull {
    it.requested.cameraId == c.cameraId && it.requested.height==height && it.requested.mode=="VIDEO" &&
        it.requested.requestedFps==30 && it.requested.dynamicRange=="SDR"
}?.let { it.status in listOf(Evidence.CONFIGURED,Evidence.VALIDATED) && it.failure == null &&
    it.observations["baselinePass"] == JsonPrimitive(true) } == true

fun zoomStops(min:Float,max:Float):List<Float> {
    if(!min.isFinite() || !max.isFinite() || min<=0 || max<=min) return emptyList()
    return listOf(min,0.8f,1f,1.5f,2f,2.8f,3f,3.2f,4f,5f,minOf(max,10f))
        .filter { it in min..max }.distinct().sorted()
}

fun requestedRateAvailable(fps:Int,normal:List<IntRange>,fast:List<IntRange>) =
    fps>0 && (if(fps>=120) fast else normal).any {it.first==fps && it.last==fps}

fun cadenceOk(p:Candidate, durationUs:Long, stats:JsonObject):Boolean {
    val rate=stats["fps"]?.jsonPrimitive?.doubleOrNull ?: return false
    val frames=stats["frames"]?.jsonPrimitive?.intOrNull ?: return false
    val gaps=stats["longGaps"]?.jsonPrimitive?.intOrNull ?: return false
    return durationUs >= (p.seconds-0.25)*1e6 && frames >= p.requestedFps*p.seconds*0.96 &&
        kotlin.math.abs(rate-p.requestedFps)<=maxOf(0.5,p.requestedFps*0.02) &&
        gaps < frames*0.01 && stats["duplicatePts"]==JsonPrimitive(0)
}

// High-speed output can batch callback delivery. Use the reported frame indices as well as elapsed sensor time.
fun sequenceFps(points: List<Pair<Long,Long>>):Double? {
    if(points.size<2 || points.zipWithNext().any { (a,b)-> b.first<=a.first || b.second<=a.second }) return null
    return (points.last().first-points.first().first)*1e9/(points.last().second-points.first().second)
}

fun timing(ptsUs: List<Long>, target: Int): JsonObject = buildJsonObject {
    val pts = ptsUs.sorted()
    if (pts.size < 2 || pts.last() <= pts.first() || target <= 0) return@buildJsonObject
    val gaps = pts.zipWithNext { a,b -> b-a }.sorted()
    put("frames",pts.size)
    put("fps",1_000_000.0 * gaps.size / (pts.last()-pts.first()))
    put("p50IntervalUs",gaps[gaps.size/2])
    put("p95IntervalUs",gaps[((gaps.size-1)*0.95).toInt()])
    put("longGaps",gaps.count { it > 1_500_000.0 / target })
    put("duplicatePts",gaps.count { it == 0L })
}
