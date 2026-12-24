package studio.galaxy.camera

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.*
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.*

fun mediaTrials(report:Report):List<Trial> {
    val rear=report.cameras.filter{it["publicId"]==JsonPrimitive(true) && it["facing"]==JsonPrimitive("Rear")}
        .map{it.getValue("id").jsonPrimitive.content}.toSet()
    return report.trials.filter{eligibleTrial(it,rear)}.distinctBy {it.observations["clip"]}
}

private fun verifiedFile(context:Context,t:Trial):File {
    val dir=clipDirectory(context).canonicalFile
    val f=File(dir,t.observations.getValue("clip").jsonPrimitive.content).canonicalFile
    require(f.parentFile==dir && f.isFile && f.length()==t.observations.getValue("bytes").jsonPrimitive.long){"File missing or changed"}
    return f
}

private fun videoTrack(ex:MediaExtractor,file:File):Int {
    ex.setDataSource(file.absolutePath)
    val types=(0 until ex.trackCount).map {ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()}
    require(types.none{it.startsWith("audio/")}){"Audio track excluded"}
    return types.indexOfFirst{it.startsWith("video/")}.also{require(it>=0)}
}

// Compare the complete camera clip timeline for FAST. Normal motion uses a short prefix.
private suspend fun decode(file:File,p:Candidate,expected:Int,surface:Surface?=null):JsonObject {
    val ex=MediaExtractor()
    val hdr=p.mode=="HDR"
    val fast=p.mode=="FAST"
    val cap=if(surface!=null)90 else if(hdr)10 else if(fast)expected+1 else 60
    try {
        val vi=videoTrack(ex,file)
        val input=ex.getTrackFormat(vi)
        ex.selectTrack(vi)
        val codec=MediaCodec.createDecoderByType(input.getString(MediaFormat.KEY_MIME)!!)
        try {
            if(!hdr)input.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec.configure(input,surface,null,0);codec.start()
            val info=MediaCodec.BufferInfo()
            val start=SystemClock.elapsedRealtime()
            var sentEnd=false;var count=0;var last=-1L;var ptsOk=true;var end=false
            var previous:IntArray?=null
            val diffs=mutableListOf<Double>()
            val shifts=mutableListOf<Shift>()
            var maxRun=0;var run=0
            var transfer:Int?=null;var standard:Int?=null;var format:Int?=null
            var firstPresent=0L;var base=0L
            while(!end && count<cap) {
                currentCoroutineContext().ensureActive()
                check(SystemClock.elapsedRealtime()-start<75000){"Decoder timeout"}
                val ix=if(sentEnd)-1 else codec.dequeueInputBuffer(1000)
                if(ix>=0) {
                    val buf=checkNotNull(codec.getInputBuffer(ix));buf.clear()
                    val n=ex.readSampleData(buf,0)
                    if(n<0) {
                        codec.queueInputBuffer(ix,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);sentEnd=true
                    } else {codec.queueInputBuffer(ix,0,n,ex.sampleTime,0);ex.advance()}
                }
                val out=codec.dequeueOutputBuffer(info,3000)
                if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f=codec.outputFormat
                    transfer=f.getInteger(MediaFormat.KEY_COLOR_TRANSFER,-1)
                    standard=f.getInteger(MediaFormat.KEY_COLOR_STANDARD,-1)
                    format=f.getInteger(MediaFormat.KEY_COLOR_FORMAT,-1)
                }
                if(out<0)continue
                end=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                val frame=info.size>0
                if(frame) {
                    val pts=info.presentationTimeUs
                    if(count>0 && pts<=last)ptsOk=false
                    last=pts
                    if(!hdr) {
                        val image=checkNotNull(codec.getOutputImage(out)){"No accessible luma plane"}
                        val crop=image.cropRect
                        val plane=image.planes[0];val buf=plane.buffer
                        val w=if(fast)160 else 96;val h=if(fast)90 else 54
                        val values=IntArray(w*h) {i->
                            val x=crop.left+(2*(i%w)+1)*crop.width()/(2*w)
                            val y=crop.top+(2*(i/w)+1)*crop.height()/(2*h)
                            buf.get(y*plane.rowStride+x*plane.pixelStride).toInt() and 255
                        }
                        previous?.let {
                            val diff=frameDifference(it,values)
                            diffs+=diff;run=if(diff==0.0)run+1 else 0;maxRun=max(run,maxRun)
                            if(!fast)shifts+=estimateShift(it,values,w,h,4)
                        }
                        previous=values
                    }
                    if(surface!=null) {
                        if(count==0){firstPresent=pts;base=SystemClock.elapsedRealtime()}
                        val wait=base+(pts-firstPresent)/1000-SystemClock.elapsedRealtime()
                        if(wait>0)delay(wait.coerceAtMost(100))
                    }
                    count++
                }
                codec.releaseOutputBuffer(out,frame && surface!=null)
            }
            val sorted=diffs.sorted()
            return buildJsonObject {
                put("decoder",codec.name);put("decodedFrames",count);put("ptsIncreasing",ptsOk)
                put("decodeOk",ptsOk && if(fast)end && count==expected else count==cap)
                put("outputTransfer",transfer);put("outputStandard",standard);put("outputFormat",format)
                if(hdr)put("hlgOutputTags",transfer==MediaFormat.COLOR_TRANSFER_HLG && standard==MediaFormat.COLOR_STANDARD_BT2020)
                if(sorted.isNotEmpty()){
                    put("pairs",sorted.size);put("equalSamplePairs",sorted.count{it==0.0});put("maxEqualRun",maxRun)
                    put("belowTwoPairs",sorted.count{it<2.0});put("medianLumaDifference",sorted[sorted.size/2])
                    put("minLumaDifference",sorted.first());put("maxLumaDifference",sorted.last())
                }
                if(shifts.isNotEmpty()){
                    put("zeroShift",shifts.count{it.x==0 && it.y==0})
                    put("ambiguous",shifts.count{it.margin<.5})
                    put("boundaryHits",shifts.count{abs(it.x)==4 || abs(it.y)==4})
                    put("meanAlignedError",shifts.map{it.error}.average())
                }
            }
        } finally {codec.release()}
    } finally {ex.release()}
}

private suspend fun benchmark(file:File,p:Candidate):JsonObject {
    val retriever=MediaMetadataRetriever()
    val bmp=try {
        retriever.setDataSource(file.absolutePath)
        checkNotNull(retriever.getFrameAtTime(1_000_000,MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
    } finally {retriever.release()}
    val w=bmp.width;val h=bmp.height
    require(max(w,h)==p.width && min(w,h)==p.height)
    val source=IntArray(w*h)
    try {bmp.getPixels(source,0,w,0,0,w,h)} finally {bmp.recycle()}
    return CinemaGpu(w,h).use { gpu->
        gpu.open();gpu.upload(Cube.fixture(0))
        val identical=gpu.render(source).contentEquals(source)
        gpu.upload(Cube.fixture(2))
        val times=mutableListOf<Double>()
        var changed=0
        var reference:IntArray?=null
        repeat(13) {n->
            currentCoroutineContext().ensureActive()
            val start=SystemClock.elapsedRealtimeNanos()
            val data=gpu.render(source)
            if(n>0)times+=(SystemClock.elapsedRealtimeNanos()-start)/1e6
            if(n==0)for(i in source.indices step 100)if(source[i]!=data[i])changed++
            if(n==12)reference=data
        }
        times.sort()
        val resident=mutableListOf<Double>()
        repeat(13) { n->
            currentCoroutineContext().ensureActive()
            val start=SystemClock.elapsedRealtimeNanos()
            gpu.renderResident()
            if(n>0)resident+=(SystemClock.elapsedRealtimeNanos()-start)/1e6
        }
        resident.sort()
        val same=gpu.readback().contentEquals(reference)
        buildJsonObject {
            put("residentExact",same);put("residentMedianMs",(resident[5]+resident[6])/2)
            put("residentMaxMs",resident.last());put("residentUnder33ms",resident.count{it<=1000.0/30})
            put("width",w);put("height",h);put("identityExact",identical);put("changedSamples",changed)
            put("iterations",times.size);put("medianMs",(times[5]+times[6])/2)
            put("maxMs",times.last());put("under33ms",times.count{it<=1000.0/30})
        }
    }
}

@Suppress("DEPRECATION")
private fun hasHlg(context:Context)=context.getSystemService(DisplayManager::class.java)
    .getDisplay(Display.DEFAULT_DISPLAY)?.hdrCapabilities?.supportedHdrTypes?.contains(Display.HdrCapabilities.HDR_TYPE_HLG)==true

suspend fun previewHlg(context:Context,report:Report,t:Trial,surface:Surface):JsonObject=withContext(Dispatchers.IO) {
    require(t in mediaTrials(report) && t.requested.mode=="HDR" && surface.isValid)
    val file=verifiedFile(context,t)
    val result=decode(file,t.requested,90,surface)
    checkResult("HLG preview · ${t.requested.height}p",result["decodeOk"]==JsonPrimitive(true) &&
        result["hlgOutputTags"]==JsonPrimitive(true) && hasHlg(context),"${result["decodedFrames"]} frames sent to display") {
        put("decoder",result);put("displayHlg",hasHlg(context));put("cameraId",t.requested.cameraId)
    }
}

suspend fun mediaCalibration(context:Context,report:Report,progress:(String)->Unit):List<JsonObject> {
    val jobs=mediaTrials(report)
    require(jobs.isNotEmpty())
    val worker=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    try {
        return withContext(worker) {
            val results=mutableListOf<JsonObject>()
            for((index,t) in jobs.withIndex()) {
                ensureActive()
                val p=t.requested
                val label="Rear ${p.cameraId} · ${p.mode} ${p.height}p"+if(p.requestedFps>0)" ${p.requestedFps}" else ""
                progress("${index+1} / ${jobs.size} · $label")
                if(context.getSystemService(PowerManager::class.java).currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE) {
                    results+=checkResult("Thermal stop",false,"Cool phone before retry");break
                }
                try {
                    val file=verifiedFile(context,t)
                    if(p.mode=="RAW"){
                        require(file.length() in 100..64L*1024*1024)
                        val d=dngProfile(file.readBytes())
                        results+=checkResult(label,d["width"]==JsonPrimitive(p.width) && d["height"]==JsonPrimitive(p.height),
                            "${d["sites"]} sites · ${d["cfa"]?.jsonPrimitive?.content} · white ${d["white"]}"+if(d["orientationValid"]==JsonPrimitive(true))"" else " · review orientation") {
                            put("raw",d);put("cameraId",p.cameraId);put("sourceUtc",t.startedUtc)
                        }
                    } else {
                        val o=inspect(file,p,false)
                        require(o["baselinePass"]==JsonPrimitive(true)){"Track or cadence mismatch"}
                        val frames=o.getValue("frames").jsonPrimitive.int
                        val dec=decode(file,p,frames)
                        val gpu=if(p.mode=="VIDEO") benchmark(file,p) else null
                        val desc=when {
                            gpu!=null->"Round trip ${gpu["medianMs"]?.jsonPrimitive?.double?.roundToInt()} ms · resident ${gpu["residentMedianMs"]?.jsonPrimitive?.double?.roundToInt()} ms"
                            p.mode=="FAST"->"${dec["equalSamplePairs"]} equal pairs / ${dec["pairs"]}"
                            p.mode=="HDR"->"HLG output tags · ${dec["hlgOutputTags"]}"
                            else->"${dec["decodedFrames"]} frames sampled"
                        }
                        val ok=dec["decodeOk"]==JsonPrimitive(true) && (gpu==null || (gpu["identityExact"]==JsonPrimitive(true) && gpu["residentExact"]==JsonPrimitive(true))) &&
                            (p.mode!="HDR" || dec["hlgOutputTags"]==JsonPrimitive(true))
                        results+=checkResult(label,ok,desc) {
                            put("cameraId",p.cameraId);put("sourceUtc",t.startedUtc);put("audio",false)
                            put("mode",p.mode);put("height",p.height);put("fileFrames",frames);put("decoder",dec)
                            if(p.mode=="HDR")put("displayHlg",hasHlg(context))
                            if(gpu!=null)put("gpu",gpu)
                        }
                    }
                } catch(e:CancellationException){throw e}
                catch(e:Exception){results+=checkResult(label,false,"${e.javaClass.simpleName} · ${e.message.orEmpty().take(100)}")}
            }
            results
        }
    } finally {worker.close()}
}
