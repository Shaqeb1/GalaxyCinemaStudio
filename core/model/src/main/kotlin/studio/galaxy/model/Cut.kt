package studio.galaxy.model

import kotlin.math.*
import kotlinx.serialization.json.*

data class Cut(val start:Int=0,val end:Int=100,val speed:Int=1,val hd:Boolean=false,
               val video:VideoOptions=VideoOptions(),val roll:Int=0,val axes:Int=1,
               val crop:Int=0,val turns:Int=0,val pan:Float=0f,val mute:Boolean=false,
               val stretchAudio:Boolean=false) {
    val canStretch get()=speed==2 || speed==4
    // Before pitch correction existed all accelerated projects were silent.
    fun retainAudio(hasAudio:Boolean)=hasAudio && (if(speed==1)!mute else canStretch && stretchAudio)
    init {require(crop in movieFrames && turns in 0..3 && pan in -1f..1f)}
    init { require(start in 0..95 && end in start+5..100 && speed in listOf(1,2,4,8,15,24,30,60) && roll in -1..1 && axes in 1..3) }
    fun frame(n:Int,p:Int)=(n.toLong()*p/100).toInt()
    fun count(n:Int)=(frame(n,end)-frame(n,start)+speed-1)/speed
    fun draw(i:Int,n:Int)=i in frame(n,start) until frame(n,end) && (i-frame(n,start))%speed==0
    // Estimate a seek time for interactive review only. The encoder uses actual decoder PTS.
    fun previewIndex(total:Int,fraction:Float):Int? {
        if(total !in 1..150000 || !fraction.isFinite())return null
        val kept=count(total)
        if(kept==0)return null
        return frame(total,start)+((kept-1)*fraction.coerceIn(0f,1f)).roundToInt()*speed
    }
    fun previewTimeUs(total:Int,durationUs:Long,fraction:Float):Long? {
        if(durationUs !in 1..3_600_000_000L)return null
        val index=previewIndex(total,fraction)?:return null
        return durationUs*index/total
    }
}

/** CPU counterpart of the LUT mix and primary balance in record/source.glsl. Excludes spatial FX. */
class ClipColour(private val lut:Cube,private val amount:Float,film:Film){
    private val mapped=FloatArray(3)
    private val contrast=1f+.0065f*film.contrast
    private val red=1f+.0016f*film.warmth+.0006f*film.tint
    private val green=1f-.0012f*film.tint
    private val blue=1f-.0016f*film.warmth+.0006f*film.tint
    private val saturation=1f+.01f*film.saturation
    private val fade=film.fade*.01f

    fun sample(pixel:Int):Int {
        val r=(pixel shr 16 and 255)/255f
        val g=(pixel shr 8 and 255)/255f
        val b=(pixel and 255)/255f
        lut.sampleUnit(r,g,b,mapped)
        fun primary(v:Float,k:Int)=((v+(mapped[k]-v)*amount-.45f)*contrast+.45f)
        val x=primary(r,0)*red
        val y=primary(g,1)*green
        val z=primary(b,2)*blue
        val l=.2126f*x+.7152f*y+.0722f*z
        fun code(v:Float):Int {
            val c=(l+(v-l)*saturation).coerceIn(0f,1f)
            return ((c+(.18f-.27f*c)*fade)*255f).roundToInt().coerceIn(0,255)
        }
        return rgb(code(x),code(y),code(z))
    }
}

// Sensor timestamps and integrated angle about the optical axis. Symmetric window avoids follow lag.
fun rollPath(time:LongArray,angle:DoubleArray):FloatArray {
    require(time.size==angle.size && time.size>=3 && angle.all{it.isFinite()})
    var left=0;var right=0;var sum=0.0
    return FloatArray(time.size){i->
        if(i>0)require(time[i]-time[i-1] in 1..100_000_000L){"Motion gap"}
        while(right<time.size && time[right]-time[i]<=180_000_000L)sum+=angle[right++]
        while(time[i]-time[left]>180_000_000L)sum-=angle[left++]
        Math.toDegrees(angle[i]-sum/(right-left)).coerceIn(-3.0,3.0).toFloat()
    }
}

/** Reversible non-destructive video clip edit project preserving the original source reference. */
@kotlinx.serialization.Serializable
data class ClipProject(
    val schemaVersion:Int=1,
    val sourceName:String,
    val trimStart:Int=0,
    val trimEnd:Int=100,
    val speed:Int=1,
    val look:Int=0,
    val strength:Int=100,
    val rotationQuarterTurns:Int=0,
    val crop:Int=0,
    val audioMutedDisclosed:Boolean=true,
    val updatedAtMs:Long=0L,
    val film:Film=Film(),
    val lut:String?=null,
    val hd:Boolean=false,
    val video:VideoOptions=VideoOptions(),
    val roll:Int=0,
    val axes:Int=1,
    val pan:Float=0f,
    val mute:Boolean=false,
    val stretchAudio:Boolean=false
) {
    init {
        require(schemaVersion==1 && (isStudioFile(sourceName) && sourceName.endsWith(".mp4") ||
            isGpuMovie(sourceName) && sourceName.contains("-clean-") && !sourceName.endsWith("-partial.mp4")))
        require(trimStart in 0..95 && trimEnd in trimStart+5..100)
        require(speed in listOf(1,2,4,8,15,24,30,60))
        require(look in 0..lookNames.lastIndex && strength in 0..100)
        require(rotationQuarterTurns in 0..3 && crop in movieFrames && pan in -1f..1f)
        require(lut==null || validAsset(lut))
        require(roll in -1..1 && axes in 1..3)
    }
    fun toCut(hd:Boolean=this.hd)=Cut(trimStart,trimEnd,speed,hd,video,roll,axes,crop,rotationQuarterTurns,pan,mute,stretchAudio)
}

fun clipProject(name:String,cut:Cut,look:Int,strength:Int,film:Film,lut:String?,time:Long)=
    ClipProject(sourceName=name,trimStart=cut.start,trimEnd=cut.end,speed=cut.speed,look=look,
        strength=strength,updatedAtMs=time,film=film,lut=lut.takeIf{look==4},hd=cut.hd,
        video=cut.video,roll=cut.roll,axes=cut.axes,crop=cut.crop,rotationQuarterTurns=cut.turns,pan=cut.pan,mute=cut.mute,
        stretchAudio=cut.stretchAudio)

/** Normalize trusted library rows without inventing capture evidence for unknown files. */
fun editableClip(row:JsonObject):JsonObject? {
    fun JsonObject.text(key:String)=(get(key) as? JsonPrimitive)?.contentOrNull
    val info=(row["track"]?:row["file"]) as? JsonObject?:return null
    if(info.text("frames")?.toIntOrNull() !in 1..150000 ||
        info.text("durationUs")?.toLongOrNull() !in 1L..3_600_000_000L ||
        (info.text("rotation-degrees")?:"0") !in setOf("0","90","180","270"))return null
    val name=row.text("name")
    if(name==null){
        val clip=row.text("clip")?:return null
        if(row.text("rotation") !in setOf("0","90","180","270") ||
            info.text("height") !in setOf("1080","2160"))return null
        return row.takeIf {
        row["file"] is JsonObject && row.text("status")=="CONFIGURED" && row.text("mode")=="CLEAN" &&
        row.text("complete")=="true" && row.text("audio")=="false" && isGpuMovie(clip) &&
        clip.contains("-clean-") && !clip.endsWith("-partial.mp4")
        }
    }
    if(!isStudioFile(name) || !name.endsWith(".mp4") || row.text("kind")=="Graded copy" ||
        row.text("checked")!="true" || row.text("range")?.let{it!="SDR"}==true)return null
    val track=row["track"] as? JsonObject?:return null
    val audio=track.text("audioTrack")=="true"
    if(track.text("baselinePass")!="true" || track.text("colorPass")!="true" ||
        track.text("mime") !in listOf("video/avc","video/hevc") ||
        row.text("audio")!=audio.toString() || audio && track.text("audioMime")!="audio/mp4a-latm")return null
    val h=track.text("height")?.toIntOrNull()?:return null
    val rate=track.text("fps")?.toDoubleOrNull()?:return null
    val fps=row.text("fps")?.toIntOrNull()?:if(rate.isFinite())rate.roundToInt() else return null
    if(h !in listOf(1080,2160) || track.text("width")?.toIntOrNull()!=h*16/9 ||
        !rate.isFinite() || abs(fps-rate)>.61 || !(fps==30 || fps==24 && h==1080))return null
    return buildJsonObject {
        row.forEach{(key,value)->put(key,value)}
        put("clip",name);put("file",track);put("fpsTarget",fps)
        put("rotation",track.text("rotation-degrees")?.toIntOrNull()?:0)
    }
}

/** Keep complete AAC packets whose timestamps fall inside the retained source frame interval. */
class ClipAudioWindow(val firstUs:Long,lastUs:Long,fps:Int,nextFrameUs:Long?=null){
    init { require(firstUs>=0 && lastUs>=firstUs && fps in listOf(24,30)) }
    val endUs=nextFrameUs?.takeIf{it>lastUs}?:lastUs+1_000_000L/fps
    fun pts(sampleUs:Long):Long?=if(sampleUs in firstUs until endUs)sampleUs-firstUs else null
}
