package studio.galaxy.camera

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.StatFs
import java.io.File
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*

private const val maxClipBytes=2L*1024*1024*1024
private const val storageReserve=512L*1024*1024
private const val maxClipUs=3_600_000_000L

/** Validate the actual extractor samples. Video presentation order may differ from decode order. */
internal class ImportedTracks(private val video:MediaFormat,private val audio:MediaFormat?) {
    private val width=video.getInteger(MediaFormat.KEY_WIDTH)
    private val height=video.getInteger(MediaFormat.KEY_HEIGHT)
    private val duration=video.getLong(MediaFormat.KEY_DURATION)
    private val turn=video.getInteger(MediaFormat.KEY_ROTATION,0)
    private val pts=ArrayList<Long>()
    private var audioCount=0
    private var firstAudio=-1L
    private var lastAudio=-1L

    init {
        require(video.getString(MediaFormat.KEY_MIME) in listOf("video/avc","video/hevc")){"Choose AVC or HEVC MP4"}
        require((width==1920 && height==1080 || width==3840 && height==2160) &&
            turn in listOf(0,90,180,270)){"Choose 1920 × 1080 or 3840 × 2160 video"}
        require(duration in 1_000_000L..maxClipUs){"Choose a clip from one second to one hour"}
        val sar=video.getInteger(MediaFormat.KEY_PIXEL_ASPECT_RATIO_WIDTH,1)
        // Read the documented MediaFormat string keys even on API 31–32, before the
        // corresponding KEY_CROP_* symbols were public. Missing crop means full coded area.
        require(sar>0 && sar==video.getInteger(MediaFormat.KEY_PIXEL_ASPECT_RATIO_HEIGHT,1) &&
            video.getInteger("crop-left",0)==0 && video.getInteger("crop-top",0)==0 &&
            video.getInteger("crop-right",width-1)==width-1 &&
            video.getInteger("crop-bottom",height-1)==height-1){"Choose uncropped square-pixel video"}
        require(video.getInteger(MediaFormat.KEY_COLOR_STANDARD,0)==MediaFormat.COLOR_STANDARD_BT709 &&
            video.getInteger(MediaFormat.KEY_COLOR_TRANSFER,0)==MediaFormat.COLOR_TRANSFER_SDR_VIDEO &&
            video.getInteger(MediaFormat.KEY_COLOR_RANGE,0) in listOf(MediaFormat.COLOR_RANGE_LIMITED,MediaFormat.COLOR_RANGE_FULL) &&
            !video.containsKey(MediaFormat.KEY_HDR_STATIC_INFO) && !video.containsKey(MediaFormat.KEY_HDR10_PLUS_INFO)){
            "Choose SDR video tagged BT.709 with a known colour range"
        }
        if(audio!=null)require(audio.getString(MediaFormat.KEY_MIME)=="audio/mp4a-latm" &&
            audio.getInteger(MediaFormat.KEY_CHANNEL_COUNT) in 1..2 &&
            audio.getInteger(MediaFormat.KEY_SAMPLE_RATE) in 8000..96000){"Choose mono or stereo AAC audio"}
    }

    fun sample(sound:Boolean,timeUs:Long,bytes:Long,flags:Int){
        require(timeUs in 0L..maxClipUs+1_000_000 && bytes in 1L..8*1024*1024L &&
            flags and (MediaExtractor.SAMPLE_FLAG_ENCRYPTED or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)==0){
            "Encrypted, partial or invalid media packet"
        }
        if(sound){
            require(audio!=null && audioCount<200000 && timeUs>lastAudio &&
                (lastAudio<0 || timeUs-lastAudio<=300_000)){"Invalid AAC timing or length"}
            if(audioCount++==0)firstAudio=timeUs
            lastAudio=timeUs
        }else{
            require(pts.size<150000 && (pts.isNotEmpty() || flags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)){
                "Missing starting keyframe or too many frames"
            }
            pts.add(timeUs)
        }
    }

    fun metadata(name:String,bytes:Long):JsonObject {
        require(pts.size>=24 && pts.max()>pts.min()){"Incomplete clip"}
        val span=pts.max()-pts.min()
        val fps=((pts.size-1)*1e6/span).roundToInt()
        require(fps==30 || fps==24 && height==1080){"Choose 1080p at 24/30 fps or 4K at 30 fps"}
        val stats=timing(pts,fps)
        val target=Candidate("file",width,height,fps,seconds=(duration/1_000_000).toInt())
        require(pts.size>=fps && pts.min()<100000 && abs(duration-span-1_000_000/fps)<100000 &&
            cadenceOk(target,duration,stats)){"Check video duration and cadence"}
        val track=buildJsonObject{
            put("clip",name);put("bytes",bytes);put("width",width);put("height",height)
            put("durationUs",duration);put("mime",video.getString(MediaFormat.KEY_MIME))
            put("rotation-degrees",turn);put("audioTrack",audio!=null)
            for(key in listOf(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.KEY_COLOR_RANGE,MediaFormat.KEY_COLOR_TRANSFER))
                put(key,video.getInteger(key))
            if(audio!=null){
                require(audioCount>=2){"Empty audio track"}
                put("audioMime","audio/mp4a-latm");put("audioRate",audio.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                put("firstAudioMinusVideoPtsUs",firstAudio-pts.min())
                put("lastAudioMinusVideoPtsUs",lastAudio-pts.max())
            }
            put("colorPass",true);put("baselinePass",true)
            put("summary","$width × $height · $fps fps · ${duration/1_000_000}s")
            stats.forEach{(k,v)->put(k,v)}
        }
        require(audio==null || track.audioEndpointsAligned()){"Audio and video endpoints differ · choose a synced file"}
        return buildJsonObject{
            put("kind","Imported SDR");put("range","SDR");put("fps",fps);put("audio",audio!=null)
            put("checked",true);put("track",track)
            if(audio!=null){
                put("input","Imported AAC");put("syncReference","Track timestamps · playback unverified")
            }
        }
    }
}

private suspend fun readClip(file:File,tag:String):Pair<String,JsonObject>{
    file.inputStream().use{input->
        val header=java.io.DataInputStream(input)
        require(header.readInt().toLong() in 16L..file.length() && header.readInt()==0x66747970){"Choose a valid MP4 file"}
    }
    val extractor=MediaExtractor()
    try{
        extractor.setDataSource(file.absolutePath)
        require(extractor.trackCount in 1..2){"Choose one video track and optional AAC"}
        val formats=List(extractor.trackCount){extractor.getTrackFormat(it)}
        val vi=formats.indices.singleOrNull{formats[it].getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
            ?:error("Choose a single video track")
        val audio=if(formats.size==2)formats[1-vi] else null
        val tracks=ImportedTracks(formats[vi],audio)
        formats.indices.forEach{extractor.selectTrack(it)}
        val owner=currentCoroutineContext()
        while(extractor.sampleTrackIndex>=0){
            owner.ensureActive()
            tracks.sample(extractor.sampleTrackIndex!=vi,extractor.sampleTime,extractor.sampleSize,extractor.sampleFlags)
            if(!extractor.advance())break
        }
        val name=(if(audio==null)"silent-" else "sound-")+"$tag.mp4"
        return name to tracks.metadata(name,file.length())
    }finally{extractor.release()}
}

internal suspend fun copyClipBytes(input:InputStream,work:File,limit:Long=maxClipBytes){
    var count=0L
    var nextCheck=0L
    val owner=currentCoroutineContext()
    work.outputStream().buffered().use{output->
        val buffer=ByteArray(256*1024)
        while(true){
            owner.ensureActive()
            val n=input.read(buffer)
            if(n<0)break
            require(n>0 && count+n<=limit){"Choose a readable MP4 up to 2 GiB"}
            if(count+n>nextCheck){
                nextCheck=count+8L*1024*1024
                check(StatFs(work.parentFile!!.path).availableBytes>=storageReserve+8*1024*1024){"Storage reserve reached"}
            }
            output.write(buffer,0,n)
            count+=n
        }
    }
    require(count>=16 && work.length()==count){"Incomplete MP4"}
}

/** Keep original bytes in private storage. Imported media never enters the hardware trial history. */
suspend fun importClip(c:Context,uri:Uri):String=exclusive.withLock{
    withContext(Dispatchers.IO){
        val folder=studioDirectory(c)
        val tag=newTag()
        // The local staging file never owns the original, and isn't a recoverable recording.
        // Reuse the same scratch name under the capture mutex after process interruption.
        val work=File(folder,"clip-import.tmp")
        if(work.isFile)check(work.delete()){"Cannot clear interrupted import"}
        check(work.createNewFile()){"Import storage unavailable"}
        try{
            try{
                checkNotNull(c.contentResolver.openInputStream(uri)){"Cannot open clip"}.use{copyClipBytes(it,work)}
            }catch(e:java.io.IOException){error("Cannot copy video · check file and storage")}
            catch(e:SecurityException){error("Read access expired · choose the clip again")}
            ensureActive()
            val (name,info)=try{readClip(work,tag)}
                catch(e:CancellationException){throw e}
                catch(e:IllegalArgumentException){throw e}
                catch(e:Exception){error("Cannot read MP4 tracks")}
            val target=File(folder,name)
            val sidecar=File(folder,"$name.json")
            check(editableClip(JsonObject(info+("name" to JsonPrimitive(name))))!=null){"Unsupported clip format"}
            check(!target.exists() && !sidecar.exists()){"Import destination unavailable"}
            ensureActive()
            try{
                writeInfo(target,info)
                check(work.renameTo(target)){"Cannot save imported clip"}
            }catch(e:Exception){sidecar.delete();throw e}
            name
        }finally{work.delete()}
    }
}
