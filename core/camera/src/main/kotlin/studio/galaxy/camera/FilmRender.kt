package studio.galaxy.camera

import android.content.Context
import android.media.*
import android.os.*
import android.view.Surface
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Re-render a verified local SDR source. Its export cannot qualify a camera profile. */
suspend fun renderCopy(c:Context,source:JsonObject,look:Int,strength:Int,id:String?,film:Film=Film(),cut:Cut=Cut(),progress:(Int)->Unit):String {
    require(editableClip(source)!=null && (look==0 || look in 2..lookNames.lastIndex))
    val audio=source["audio"]==JsonPrimitive(true)
    val retainAudio=cut.retainAudio(audio)
    val meta=source.getValue("file").jsonObject
    val fps=source["fpsTarget"]?.jsonPrimitive?.intOrNull?:30
    val height=meta.getValue("height").jsonPrimitive.int
    val total=meta.getValue("frames").jsonPrimitive.int
    require(total in 1..150000){"Unsupported clip length"}
    val expected=cut.count(total)
    val anchors=if(retainAudio && cut.speed>1)LongArray(expected+1) else null
    require(expected>=fps){"Choose a longer section · minimum one second"}
    val plan=GpuPlan("render",if(cut.hd)1080 else height,if(look==0 && !film.enabled)Master.CLEAN else Master.GRADED,video=cut.video,
        look=look,strength=if(look==0)0 else strength,fps=fps,film=film,lut=if(look==4)id else null)
    val worker=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    try {
        return exclusive.withLock {
            withContext(worker) {
                val name=source.getValue("clip").jsonPrimitive.content
                val original=checkNotNull(reviewMovie(c,name)?:studioFile(c,name)){"Original clip missing"}
                val correction=if(cut.roll==0)null else readMotion(c,source,total,cut.axes)
                val folder=studioDirectory(c)
                val tag=newTag()
                val out=File(folder,(if(retainAudio)"sound-" else "grade-")+"$tag.mp4")
                val pending=File(folder,out.name+".pending")
                val duration=meta.getValue("durationUs").jsonPrimitive.long
                val budget=gradeBudget(duration,plan.bitrate)
                check(StatFs(folder.path).availableBytes>=budget+if(retainAudio)budget-plan.reserve+duration/10 else 0L){"Insufficient storage for copy"}
                val power=c.getSystemService(PowerManager::class.java)
                check(power.currentThermalStatus<3){"Thermal stop"}
                val extractor=MediaExtractor()
                val frame=cut.framing(height,source.getValue("rotation").jsonPrimitive.int)
                val turn=frame.rotation
                val sink=AvcSink(plan,turn,folder,"gpu-${plan.height}-graded-$tag",frame=frame)
                val gl=RecordingGl(c,plan,0,clip=frame)
                var decoder:MediaCodec?=null
                var surface:Surface?=null
                var done=false
                var ownsPending=false
                try {
                var frames=0;var decoded=0;var first=-1L;var last=-1L;var trimEndUs:Long?=null
                try {
                    extractor.setDataSource(original.absolutePath)
                    check(extractor.trackCount==if(audio)2 else 1)
                    val vi=(0 until extractor.trackCount).single{extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/")==true}
                    val format=extractor.getTrackFormat(vi)
                    val mime=checkNotNull(format.getString(MediaFormat.KEY_MIME))
                    check(mime=="video/avc" || mime=="video/hevc")
                    check(format.getInteger(MediaFormat.KEY_WIDTH)==height*16/9 && format.getInteger(MediaFormat.KEY_HEIGHT)==height)
                    check(format.getInteger(MediaFormat.KEY_ROTATION,0)==frame.sourceRotation){"Source rotation changed"}
                    format.setInteger(MediaFormat.KEY_ROTATION,0)
                    extractor.selectTrack(vi)
                    val texture=checkNotNull(gl.open(null,sink.open()))
                    val signal=Semaphore(0)
                    texture.setOnFrameAvailableListener({signal.release()},Handler(Looper.getMainLooper()))
                    val target=Surface(texture)
                    surface=target
                    val codec=MediaCodec.createDecoderByType(mime)
                    decoder=codec
                    codec.configure(format,target,null,0)
                    codec.start()
                    val info=MediaCodec.BufferInfo()
                    var inputEnded=false
                    var deadline=SystemClock.elapsedRealtime()+10000
                    while(!done) {
                        ensureActive()
                        check(SystemClock.elapsedRealtime()<deadline){"Decoder timeout"}
                        sink.checkHealthy()
                        if(!inputEnded) {
                            val index=codec.dequeueInputBuffer(3000)
                            if(index>=0) {
                                val input=checkNotNull(codec.getInputBuffer(index))
                                val size=extractor.readSampleData(input,0)
                                if(size<0){
                                    codec.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputEnded=true
                                } else {
                                    codec.queueInputBuffer(index,0,size,extractor.sampleTime,0)
                                    extractor.advance()
                                }
                            }
                        }
                        val index=codec.dequeueOutputBuffer(info,7000)
                        if(index<0)continue
                        val image=info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0
                        val draw=image && cut.draw(decoded,total)
                        if(image){
                            if(retainAudio && decoded==cut.frame(total,cut.end))trimEndUs=info.presentationTimeUs
                            if(retainAudio && decoded==total-1 && cut.end==100)
                                trimEndUs=info.presentationTimeUs+1_000_000L/fps
                            decoded++
                            deadline=SystemClock.elapsedRealtime()+10000
                            if(decoded%24==0){
                                gpuSafety(power.currentThermalStatus,StatFs(folder.path).availableBytes,plan,false)?.let{error(it)}
                                progress((decoded*100/total).coerceIn(0,99))
                            }
                        }
                        codec.releaseOutputBuffer(index,draw)
                        if(draw){
                            check(info.presentationTimeUs>last && signal.tryAcquire(3,TimeUnit.SECONDS)){"Decoded image missing"}
                            gl.latch()
                            if(first<0)first=info.presentationTimeUs
                            if(anchors!=null)anchors[frames]=info.presentationTimeUs
                            gl.frameClip(correction?.get(decoded-1),cut.roll)
                            gl.encode(if(cut.speed==1)(info.presentationTimeUs-first)*1000 else frames*1_000_000_000L/fps)
                            last=info.presentationTimeUs
                            frames++
                        }
                        done=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    }
                } finally {
                    runCatching{decoder?.stop()};runCatching{decoder?.release()}
                    runCatching{surface?.release()};runCatching{extractor.release()}
                    try{gl.close()}finally{sink.finish(done)}
                }
                val rendered=checkNotNull(sink.result){"Encoder produced no output"}
                check(sink.muxed && sink.endError==null && decoded==total && frames==expected){"Render incomplete"}
                val candidate=plan.candidate().copy(seconds=expected/fps,width=maxOf(frame.width,frame.height),
                    height=minOf(frame.width,frame.height))
                val picture=inspect(rendered,candidate,false)
                check(frame.matches(picture)){"Encoder changed clip dimensions or rotation"}
                gpuFileFailure(picture,plan,turn,frames,sink.written,0,0,null)?.let{error(it)}
                val file=if(retainAudio){
                    check(pending.createNewFile())
                    ownsPending=true
                    if(anchors==null){
                        remuxClipAudio(original,rendered,pending,turn,ClipAudioWindow(first,last,fps,trimEndUs))
                    }else{
                        anchors[frames]=checkNotNull(trimEndUs){"Audio trim boundary missing"}
                        // One temporary AAC track. Never silently fall back to muted export.
                        val scratch=File(folder,"clip-retime.m4a")
                        try{
                            retimeClipAudio(original,scratch,anchors,fps){
                                gpuSafety(power.currentThermalStatus,StatFs(folder.path).availableBytes,plan,false)?.let{error(it)}
                            }
                            val endUs=frames*1_000_000L/fps
                            remuxClipAudio(scratch,rendered,pending,turn,ClipAudioWindow(0,endUs-1,fps,endUs))
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){throw IllegalStateException("Sound retiming failed · try muted export · ${e.message.orEmpty().take(65)}",e)}
                        finally{scratch.delete()}
                    }
                    inspect(pending,candidate,true).also{
                        check(it["baselinePass"]==JsonPrimitive(true) && it.audioEndpointsAligned() &&
                            it["frames"]==picture["frames"] && it["mime"]==picture["mime"] &&
                            frame.matches(it)){"Sound copy failed verification · original unchanged"}
                    }
                }else picture
                ensureActive()
                val ready=if(retainAudio)pending else rendered
                check(!out.exists() && ready.renameTo(out)){"Cannot commit graded copy"}
                writeInfo(out,buildJsonObject {
                    put("version","1.1.0-rc10");put("source",original.name);put("kind","Graded copy");put("look",plan.lookLabel)
                    put("inPercent",cut.start);put("outPercent",cut.end);put("speed",cut.speed);put("roll",cut.roll);put("axes",cut.axes);put("motionCrop",correction?.firstOrNull()?.crop)
                    put("width",frame.displayWidth);put("height",frame.displayHeight);put("rotation",turn)
                    put("checked",true);put("range","SDR");put("fps",fps)
                    put("film",Json.encodeToJsonElement(Film.serializer(),film));put("strength",plan.strength);put("lut",plan.lut);put("audio",retainAudio)
                    put("project",Json.encodeToJsonElement(ClipProject.serializer(),clipProject(name,cut,look,strength,film,id,System.currentTimeMillis())))
                    if(retainAudio)put("syncReference",if(anchors==null)"Source AAC · trim relative to first retained frame"
                        else "WSOLA ${cut.speed}× · source frame timestamps · AAC")
                    put("track",JsonObject(file+("clip" to JsonPrimitive(out.name))))
                })
                out.name
                } finally {
                    // Only a scratch file owned by this render can be discarded. Originals are elsewhere.
                    sink.result?.takeIf{it.parentFile==folder && it.name in pendingNames("gpu-${plan.height}-graded-$tag")}?.delete()
                    if(ownsPending)pending.delete()
                }
            }
        }
    } finally {worker.close()}
}

private suspend fun remuxClipAudio(source:File,picture:File,target:File,rotation:Int,window:ClipAudioWindow){
    val audio=MediaExtractor()
    val video=MediaExtractor()
    try{
        audio.setDataSource(source.path)
        video.setDataSource(picture.path)
        val index=(0 until audio.trackCount).single{audio.getTrackFormat(it).getString(MediaFormat.KEY_MIME)=="audio/mp4a-latm"}
        audio.selectTrack(index)
        video.selectTrack(0)
        audio.seekTo(window.firstUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val mux=MediaMuxer(target.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try{
            mux.setOrientationHint(rotation)
            val vi=mux.addTrack(video.getTrackFormat(0))
            val ai=mux.addTrack(audio.getTrackFormat(index))
            val buffer=ByteBuffer.allocateDirect(8*1024*1024)
            val info=MediaCodec.BufferInfo()
            mux.start()
            var lastAudio=-1L
            while(true){
                currentCoroutineContext().ensureActive()
                val t=audio.sampleTime
                if(t>=0 && t<window.firstUs){audio.advance();continue}
                val a=window.pts(t)
                val v=video.sampleTime
                if(v<0 && a==null)break
                val sound=a!=null && (v<0 || a<=v)
                val src=if(sound)audio else video
                val pts=if(sound)checkNotNull(a) else v
                if(sound){check(pts>lastAudio);lastAudio=pts}
                buffer.clear()
                check(src.sampleSize in 1L..buffer.capacity().toLong())
                val size=src.readSampleData(buffer,0)
                check(size>0)
                val flag=if(src.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC!=0)MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                info.set(0,size,pts,flag)
                mux.writeSampleData(if(sound)ai else vi,buffer,info)
                src.advance()
            }
            check(lastAudio>0){"No audio in selected interval"}
            mux.stop()
        }finally{mux.release()}
    }finally{video.release();audio.release()}
}
