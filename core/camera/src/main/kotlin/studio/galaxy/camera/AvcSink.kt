package studio.galaxy.camera

import android.graphics.Bitmap
import android.media.*
import android.os.SystemClock
import android.view.Surface
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

internal class AvcSink(private val plan:GpuPlan,private val rotation:Int,private val folder:File,private val stem:String,
                       protect:Boolean=false,frame:ClipFrame?=null):AutoCloseable {
    private val width=frame?.width?:plan.width
    private val height=frame?.height?:plan.height
    init {require(isGpuStem(stem))}
    private val temp=File(folder,"$stem.part")
    private val safety=if(protect)SafetyCopy(File(folder,"$stem.safety"),plan,rotation) else null
    val safetyError get()=safety?.failure
    val safetyCount get()=safety?.count
    fun discardSafety()=safety?.discard()
    val fileBytes get()=temp.length()+if(safety!=null)File(folder,"$stem.safety").length() else 0L
    private var codec:MediaCodec?=null
    private var task:Future<Unit>?=null
    private val drain=Executors.newSingleThreadExecutor()
    private val abort=AtomicBoolean()
    private var started=false
    private var stopped=false
    private var surface:Surface?=null
    @Volatile var written=0;private set
    var codecName="";private set
    var endError:String?=null;private set
    var result:File?=null;private set
    var muxed=false;private set
    private var owned=false

    fun open():Surface {
        val mime=plan.video.mime
        val choice=MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull{info->
            info.isEncoder && info.isHardwareAccelerated && !info.isAlias && mime in info.supportedTypes &&
                runCatching {
                    val caps=info.getCapabilitiesForType(mime)
                    val video=checkNotNull(caps.videoCapabilities)
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in caps.colorFormats &&
                        video.areSizeAndRateSupported(width,height,plan.fps.toDouble()) &&
                        video.bitrateRange.contains(plan.bitrate)
                }.getOrDefault(false)
        }?:error("No ${plan.video.label} encoder for $width × $height at ${plan.fps} fps. Try Native or another codec.")
        val format=MediaFormat.createVideoFormat(mime,width,height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,plan.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE,plan.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES,0)
            setInteger(MediaFormat.KEY_COLOR_STANDARD,MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER,MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            setInteger(MediaFormat.KEY_COLOR_RANGE,MediaFormat.COLOR_RANGE_LIMITED)
        }
        codecName=choice.name
        val enc=MediaCodec.createByCodecName(codecName)
        codec=enc
        enc.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input=enc.createInputSurface()
        surface=input
        check(temp.createNewFile()){"Target file already exists"}
        owned=true
        enc.start()
        started=true
        // Draining independently prevents a full output queue from stalling the input surface.
        task=drain.submit(Callable { consume(enc) })
        return input
    }
    private fun consume(enc:MediaCodec) {
        val info=MediaCodec.BufferInfo()
        var track=-1
        var last=-1L
        val mux=MediaMuxer(temp.absolutePath,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            mux.setOrientationHint(rotation)
            while(!abort.get()) {
                val index=enc.dequeueOutputBuffer(info,10000)
                if(index==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    check(track<0){"Codec changed format"}
                    val format=enc.outputFormat
                    safety?.start(format)
                    track=mux.addTrack(format)
                    mux.start()
                } else if(index>=0) {
                    val eos=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    try {
                        if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0) {
                            check(track>=0 && info.presentationTimeUs>last){"Invalid video timestamp"}
                            val data=checkNotNull(enc.getOutputBuffer(index))
                            data.position(info.offset);data.limit(info.offset+info.size)
                            val backup=if(safety!=null)data.duplicate() else null
                            mux.writeSampleData(track,data,info)
                            if(backup!=null)safety?.sample(backup,info)
                            written++
                            last=info.presentationTimeUs
                        }
                    } finally {enc.releaseOutputBuffer(index,false)}
                    if(eos)break
                }
            }
            check(!abort.get() && written>0){"Incomplete video stream"}
            mux.stop()
            muxed=true
        } finally {safety?.close();mux.release()}
    }
    fun checkHealthy() {
        val f=task?:error("No encoder")
        if(f.isDone){f.get();error("Unexpected stream end")}
    }
    fun finish(complete:Boolean) {
        if(stopped)return
        stopped=true
        try {
            if(started) {
                codec?.signalEndOfInputStream()
                task?.get(8,TimeUnit.SECONDS)
            }
        } catch(e:Exception) {
            abort.set(true)
            endError=(e.cause?:e).message?.take(120)?:"Encoder finalization"
        } finally {
            abort.set(true)
            drain.shutdown()
            if(!drain.awaitTermination(1200,TimeUnit.MILLISECONDS))drain.shutdownNow()
            runCatching{surface?.release()}
            if(started)runCatching{codec?.stop()}
            runCatching{codec?.release()}
            if(owned && temp.isFile) {
                if(temp.length()==0L)temp.delete()
                else {
                    val dest=File(folder,stem+if(complete && muxed && endError==null)".mp4" else "-partial.mp4")
                    result=if(muxed && !dest.exists() && temp.renameTo(dest))dest else temp
                    if(result==temp && endError==null)endError="Unfinalized file retained"
                }
            }
        }
    }
    override fun close()=finish(false)
}

// Hardware smoke test only. The repeating colour bands are static away from the animated bottom strip.
internal fun inspectPattern(file:File,plan:GpuPlan):JsonObject {
    val retriever=MediaMetadataRetriever()
    try {
        retriever.setDataSource(file.absolutePath)
        val expected=IntArray(8){patternColor(it,plan.look,plan.outputStrength(false))}
        var largest=0;var leaked=0
        val errors=mutableListOf<Int>()
        for(time in listOf(1L,5L,10L)) {
            val image=checkNotNull(retriever.getFrameAtTime(time*1_000_000,MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
            try {
                check(image.width==plan.width && image.height==plan.height)
                var worst=0
                for(i in 0..7) {
                    val x=(2*i+1)*image.width/16
                    val c=image.getPixel(x,image.height/2)
                    if(i==4 && maxChannelError(c,0xffff00ff.toInt())<65)leaked++
                    worst=max(worst,maxChannelError(c,expected[i]))
                }
                errors+=worst;largest=max(largest,worst)
            } finally {image.recycle()}
        }
        return buildJsonObject {
            put("samples",24);put("maxChannelError",largest);put("previewMarkers",leaked)
            put("frameErrors",JsonArray(errors.map{JsonPrimitive(it)}))
            put("passed",largest<=24 && leaked==0)
        }
    } finally {retriever.release()}
}
