package studio.galaxy.camera

import android.content.Context
import android.os.*
import android.util.AtomicFile
import android.view.Surface
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlinx.serialization.encodeToString
import studio.galaxy.model.*
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.time.Instant
import java.util.concurrent.Executors
import kotlin.math.*

internal val exclusive=Mutex()
private class MemoryWatch(ctx:Context){
    private val service=ctx.getSystemService(android.app.ActivityManager::class.java)
    private val info=android.app.ActivityManager.MemoryInfo()
    private var next=0L
    fun limited():Boolean{
        val now=SystemClock.elapsedRealtime()
        if(now>=next){
            next=now+3000
            runCatching{service.getMemoryInfo(info)}
        }
        return info.lowMemory || info.threshold>0 && info.availMem-info.threshold<96L*1024*1024
    }
}
private var cachedForecast:Float?=null
private var forecastAt=-11_000_000_000L
// Serialized across takes, even when switching lenses rapidly.
private fun thermalForecast(power:PowerManager,now:Long):Float? {
    if(now-forecastAt<11_000_000_000L)return cachedForecast
    forecastAt=now
    cachedForecast=runCatching{power.getThermalHeadroom(10)}.getOrNull()?.takeIf{it.isFinite() && it>=0}
    return cachedForecast
}
private fun cache(context:Context)=AtomicFile(File(context.filesDir,"gpu.json"))

suspend fun loadGpuHistory(context:Context)=withContext(Dispatchers.IO){exclusive.withLock{recoverHistory(context)}}

private fun recoverHistory(ctx:Context):List<JsonObject> {
    val history=gpuHistory(ctx)
    val journal=TakeJournal(ctx)
    val interrupted=journal.recover(history)?:return history
    val updated=(history+interrupted).takeLast(80)
    store(ctx,updated)
    journal.clear()
    return updated
}

private fun gpuHistory(context:Context):List<JsonObject> {
    val file=cache(context)
    if(!file.baseFile.exists())return emptyList()
    return Json.parseToJsonElement(file.readFully().decodeToString()).jsonObject.getValue("runs").jsonArray.map{it.jsonObject}
}

private fun store(context:Context,runs:List<JsonObject>) {
    // Preserve each take before the diagnostic ring evicts its entry.
    runs.lastOrNull()?.let{row->runCatching{archiveTake(context,row)}}
    for(i in 0 until (runs.size-80).coerceAtLeast(0))runCatching{archiveTake(context,runs[i])}
    val data=buildJsonObject {
        put("schemaVersion",1);put("model",Build.MODEL);put("api",Build.VERSION.SDK_INT)
        put("runs",JsonArray(runs.takeLast(80)))
    }
    val file=cache(context)
    val out=file.startWrite()
    val bytes=data.toString().encodeToByteArray()
    try {out.write(bytes);file.finishWrite(out)}
    catch(e:Exception){file.failWrite(out);throw e}
    check(file.readFully().contentEquals(bytes)){"Could not persist recording history"}
}

data class GpuProgress(val phase:String,val frames:Int=0,val seconds:Int=0,val hz:Double=0.0,
                       val thermal:Int=0,val iso:Int?=null,val encoded:Int=0,
                       val health:TakeHealth?=null,val bytes:Long=0,val free:Long=0,val observed:Observed?=null,val zoom:Float?=null,val afState:Int?=null,val physical:String?=null,val amplitude:Int?=null,val subject:String?=null,val soundNotice:String?=null)

private suspend fun record(ctx:Context,p:GpuPlan,screen:Surface,scan:String,
                           stopped:()->Boolean,reason:()->String,flags:()->MonitorFlags,progress:(GpuProgress)->Unit,live:ReadyCamera?=null):JsonObject {
    val started=Instant.now().toString()
    val heat=ctx.getSystemService(PowerManager::class.java)
    val folder=gpuFolder(ctx)
    val stem="gpu-${p.height}-${p.master.name.lowercase()}-"+UUID.randomUUID().toString().replace("-","")
    val guard=TakeSafety(p,live!=null)
    val memory=MemoryWatch(ctx)
    val peak=AtomicInteger(heat.currentThermalStatus)
    val current=AtomicInteger(peak.get())
    val listener=PowerManager.OnThermalStatusChangedListener { level->
        current.set(level)
        peak.accumulateAndGet(level,::maxOf)
    }
    var listening=false
    var reducedFrames=0
    var previewFrames=0
    var largestLag=0
    var stopReason:String?=null
    val clock=FrameClock()
    val timeline=mutableListOf<JsonObject>()
    val costs=mutableListOf<Long>()
    var sink:AvcSink?=null
    var gl:RecordingGl?=live?.gl
    var camera:TextureCamera?=live?.camera
    var rotation=live?.turn?:0
    val baseFailures=camera?.failures?:0
    val baseResults=camera?.results?:0
    val startingRecipe=live?.feed?.start
    var stage="Preflight"
    var failure:String?=null
    var complete=false
    var userStop=false
    var actual:JsonObject?=null
    var pattern:JsonObject?=null
    var lastSecond=-1
    var startedNs=0L
    var elapsed=0L
    val extras=live?.feed?.extras?:TakeExtras()
    val interval=IntervalClock(p.fps,extras.lapse)
    require(extras.lapse==1 || (!extras.mic && !extras.motion && live!=null))
    val protect=extras.safety || (p.synthetic && p.recording)
    var cropRatio=1f
    val sound=if(extras.mic)SoundCopy(ctx,stem,extras.audio) else null
    val motion=if(extras.motion)MotionLog(ctx,stem,p) else null
    var log:JsonObject?=null
    var soundClip:String?=null
    var soundError:String?=null
    val initialHeat=peak.get()
    fun fail(e:Exception) {
        if(failure==null)failure="$stage · "+((e.cause?:e).message?:e.javaClass.simpleName).take(140)
    }
    try {
        check(!stopped()){"Interrupted before start"}
        check(screen.isValid){"Display surface unavailable"}
        listening=runCatching{heat.addThermalStatusListener(listener)}.isSuccess
        gpuSafety(initialHeat,Long.MAX_VALUE,p,true)?.let{stopReason="THERMAL";error(it)}
        if(p.recording) {
            check(folder.isDirectory || folder.mkdirs()){"Storage unavailable"}
            gpuSafety(initialHeat,StatFs(folder.path).availableBytes,p,true)?.let{stopReason="STORAGE";error(it)}
        }
        if(!p.synthetic && live==null) {
            camera=TextureCamera(ctx,p)
            camera.verify()
            rotation=rearTurn(camera.sensor,ctx.display?.rotation?:0)
        }
        if(p.recording) {
            stage="Starting ${p.video.label}"
            if(protect)check(StatFs(folder.path).availableBytes>=p.requiredBytes+(p.requiredBytes-p.reserve).coerceAtMost(SAFETY_LIMIT)){"Need room for safety copy"}
            TakeJournal(ctx).begin(stem,p,scan,started)
            sink=AvcSink(p,rotation,folder,stem,protect)
        }
        val input=sink?.open()
        stage="Opening GPU surfaces"
        if(live!=null) {
            gl=live.gl
            gl.configure(p)
            gl.attach(checkNotNull(input))
        } else {
            gl=RecordingGl(ctx,p,rotation,camera?.sensor)
            val texture=gl.open(screen,input)
            if(camera!=null) {
                stage="Opening rear camera"
                check(!stopped()){"Interrupted"}
                camera.start(checkNotNull(texture))
            }
        }
        if(motion!=null)camera?.logFrames=true
        motion?.start()
        if(sound!=null){
            check(!stopped()){"Interrupted"}
            stage="Starting microphone"
            check(StatFs(folder.path).availableBytes>=p.requiredBytes*2-p.reserve+8L*1024*1024){"Need room for master and AAC copy"}
            try{sound.start()}catch(e:Exception){sound.discard();soundError=e.message?:"Input unavailable"}
        }
        stage=if(p.recording)"Recording" else "Preview"
        val start=SystemClock.elapsedRealtimeNanos()
        var lastStats=start
        var lastFrames=0
        var fps=0.0
        var nextPoll=start
        var nextForecast=start
        var forecast:Float?=null
        var nextDials=0L
        var targetDials=startingRecipe?.dials
        var lastGaps=0
        var lastTemp=-1
        var lastNotice:String?=null
        var lastSample=-5
        while(true) {
            if(stopped()){userStop=true;break}
            check(screen.isValid){"Preview lost"}
            sink?.checkHealthy()
            val now=SystemClock.elapsedRealtimeNanos()
            if(live==null && p.recording)check(now-start<(p.seconds+15L)*1_000_000_000L){"Recording deadline exceeded"}
            if(extras.pull==null)live?.feed?.tap?.getAndSet(null)?.let{live.camera.touch(live.feed.recipe,it,live.gl.previewTurn)}
            if(live!=null && now>=nextDials){
                val request=live.feed.recipe
                targetDials=extras.pull?.at(request.dials,clock.elapsedNs)?:request.dials
                live.camera.update(request.copy(dials=targetDials))
                nextDials=now+80_000_000L
            }
            if(camera!=null)camera.next()
            else {
                val remaining=(start+clock.frames*1_000_000_000L/30-now)/1_000_000
                if(remaining>0)delay(remaining)
            }
            if(stopped()){userStop=true;break}
            val begin=SystemClock.elapsedRealtimeNanos()
            if(peak.get()>=PowerManager.THERMAL_STATUS_SEVERE) {
                stopReason="THERMAL"
                error("Thermal stop")
            }
            val stamp=if(camera!=null)gl.latch() else clock.frames*1_000_000_000L/30
            val ns=clock.accept(stamp)?:run {
                check(clock.rejected<=15){"Repeated camera timestamps"}
                -1L
            }
            if(ns<0)continue
            if(startedNs==0L)startedNs=sound?.origin(stamp,begin,camera?.realtime==true)?:begin
            if(extras.pull?.digital==true){
                cropRatio=extras.pull.ratio(ns)
                gl.crop(cropRatio)
            }
            if(p.recording)interval.encodeFrame(ns){pts,source->gl.encode(pts,source)}
            if(camera!=null)motion?.frame(ns,stamp,begin,camera)
            val reduced=guard.state.reduced
            if(reduced)reducedFrames++
            if(shouldDrawPreview(clock.frames,reduced)) {
                val monitor=flags()
                gl.preview(ns,if(reduced)monitor.light() else monitor,live?.feed?.onScope)
                live?.camera?.sampleEyes(screen,gl.viewport,gl.previewTurn,
                    !reduced && !monitor.punch && !monitor.falseColor && extras.pull==null)
                if(live!=null)live.feed.viewport.value=gl.viewport
                if(live!=null)live.feed.marker.value=gl.marker(live.camera.marker,cropRatio)
                previewFrames++
            }
            val finish=SystemClock.elapsedRealtimeNanos()
            elapsed=finish-startedNs
            if(costs.size<60000)costs+=(finish-begin)/1000
            val sec=(ns/1_000_000_000L).toInt()
            if(finish-lastStats>=1_000_000_000L) {
                fps=(clock.frames-lastFrames)*1e9/(finish-lastStats)
                lastStats=finish
                lastFrames=clock.frames
            }
            val atEnd=live==null && p.recording && ns>=p.seconds*1_000_000_000L
            if(finish>=nextPoll || atEnd || (listening && current.get()!=lastTemp)) {
                nextPoll=finish+1_000_000_000L
                val temp=heat.currentThermalStatus
                current.set(temp)
                peak.accumulateAndGet(temp,::maxOf)
                if(finish>=nextForecast) {
                    forecast=thermalForecast(heat,finish)
                    nextForecast=finish+11_000_000_000L
                }
                val free=if(p.recording)StatFs(folder.path).availableBytes else 0L
                val bytes=sink?.fileBytes?:0L
                val written=sink?.written?:0
                val lag=if(p.recording)(interval.submitted-written).coerceAtLeast(0) else 0
                largestLag=max(largestLag,lag)
                val state=guard.sample(LoadSample(temp,forecast,free,bytes,elapsed/1_000_000,
                    fps,lag,clock.longGaps-lastGaps,memory.limited()))
                lastGaps=clock.longGaps
                if(sec-lastSample>=(if(extras.pull==null)5 else 1) || temp!=lastTemp || state.notice!=lastNotice || atEnd) {
                    if(timeline.size<400)timeline+=buildJsonObject {
                        if(live!=null){put("requested",Json.encodeToJsonElement(Dials.serializer(),targetDials?:live.feed.recipe.dials));put("observed",live.camera.observed?.json()?:JsonNull)}
                        put("seconds",sec);put("frames",clock.frames);put("encoded",written)
                        put("thermal",temp);put("availableBytes",free);put("iso",camera?.lastIso)
                        put("zoom",camera?.zoom);put("cropRatio",cropRatio);put("framingZoom",camera?.zoom?.times(cropRatio));put("afState",camera?.afState);put("physical",camera?.lastPhysical)
                        put("headroom",forecast);put("fileBytes",bytes);put("writeBps",state.bytesPerSec)
                        put("estimatedSeconds",state.remaining);put("lag",lag);put("fps",fps)
                        put("notice",state.notice);put("reducedPreview",state.reduced)
                        put("nativeHeapBytes",Debug.getNativeHeapAllocatedSize())
                    }
                    lastSample=sec
                }
                lastNotice=state.notice
                lastTemp=temp
                progress(GpuProgress(stage,clock.frames,sec,fps,temp,camera?.lastIso,written,state,bytes,free,camera?.observed,camera?.zoom?.times(cropRatio),camera?.afState,camera?.lastPhysical,sound?.level(),camera?.subject,soundError?:sound?.warning))
                lastSecond=sec
                state.stop?.let {
                    stopReason=when {temp>=3->"THERMAL";free<p.reserve->"STORAGE";else->"BACKLOG"}
                    error(it)
                }
            }
            if(atEnd){complete=true;break}
        }
        if(userStop){
            stopReason=reason()
            if(live!=null && stopReason=="SAVE" && clock.elapsedNs>=1_000_000_000L && interval.submitted>=p.fps)complete=true
            else if(p.recording)failure=if(stopReason=="SAVE")"Output shorter than one second" else "Stopped before target duration"
        }
        if(!p.recording && clock.frames==0)failure="No preview frames"
    } catch(e:Exception){fail(e)}
    finally {
        sound?.stop()
        if(motion!=null)log=runCatching{motion.finish(camera)}.getOrElse{buildJsonObject{put("error","Motion log unavailable")}}
        if(listening)runCatching{heat.removeThermalStatusListener(listener)}
        stage="Finalizing"
        progress(GpuProgress(stage,clock.frames,max(0,lastSecond)))
        try{camera?.close()}catch(e:Exception){fail(e)}
        try{gl?.close()}catch(e:Exception){fail(e)}
        try{sink?.finish(complete && failure==null)}catch(e:Exception){fail(e)}
    }
    val file=sink?.result
    if(p.recording && failure==null) {
        stage="Inspecting MP4"
        progress(GpuProgress(stage,clock.frames,max(0,lastSecond)))
        try {
            check(sink!=null && sink.muxed && sink.endError==null && file!=null){sink?.endError?:"MP4 not finalized"}
            val candidate=if(live==null)p.candidate() else p.candidate().copy(seconds=if(extras.lapse==1)(clock.elapsedNs/1_000_000_000L).toInt() else interval.submitted/p.fps)
            actual=inspect(file,candidate,false)
            if(p.synthetic)pattern=inspectPattern(file,p)
            gpuFileFailure(actual,p,rotation,interval.submitted,sink.written,clock.rejected,(camera?.failures?:0)-baseFailures,pattern)?.let{failure="$stage · $it"}
        } catch(e:Exception){fail(e)}
    }
    if(sound!=null && soundError==null)try {
        if(failure==null && complete && file!=null){
            check(heat.currentThermalStatus<3){"Thermal stop"}
            soundClip=sound.mux(file,p,rotation,startedNs,clock.elapsedNs,clock.frames)
        }
    } catch(e:Exception){soundError=e.message?.take(80)?:"Mux failed"}
    finally{sound.discard()}
    if(failure==null && complete && actual!=null)sink?.discardSafety()
    costs.sort()
    return buildJsonObject {
        extras.pull?.let{pull->put("pull",buildJsonObject{
            put("duration",pull.seconds);put("delay",pull.delay);put("smooth",pull.smooth)
            put("zoomPath",if(pull.digital)"GPU_CROP" else "CAMERA");put("baseZoom",pull.baseZoom);put("finalCrop",cropRatio)
            put("zoomA",pull.start.zoom);put("zoomB",pull.end.zoom);put("focusA",pull.start.focus);put("focusB",pull.end.focus)
        })}
        put("codec",p.video.label);put("soundRequested",extras.mic);put("soundClip",soundClip);put("soundError",soundError)
        put("shotId",extras.shotId);log?.let{put("motion",it)}
        put("fpsTarget",p.fps);put("operator",live!=null)
        if(startingRecipe!=null)put("recipe",Json.encodeToJsonElement(Recipe.serializer(),startingRecipe))
        if(live!=null) {
            put("observed",live.camera.observed?.json()?:JsonNull)
            put("actualZoom",live.camera.zoom);put("afState",live.camera.afState)
            put("controlWarning",live.camera.observed?.mismatch(extras.pull?.at(live.feed.recipe.dials,clock.elapsedNs)?:live.feed.recipe.dials))
        }
        put("appVersion","1.1.0-rc10");put("scanUtc",scan);put("key",if(extras.lapse==1)p.key else p.key+"|interval"+extras.lapse);put("lapse",extras.lapse);put("startedUtc",started)
        put("session",stem);put("thermalPeak",peak.get());put("thermalListener",listening)
        put("reducedFrames",reducedFrames);put("previewFrames",previewFrames);put("peakLag",largestLag)
        put("stopReason",stopReason?:when{userStop->"INTERRUPTED";failure!=null->"ERROR";else->"TARGET"})
        put("safety",protect);put("safetyFrames",sink?.safetyCount);put("safetyError",sink?.safetyError)
        put("finalizationError",sink?.endError)
        if(file!=null && failure!=null)put("recovery",probePartial(file))
        put("finishedUtc",Instant.now().toString());put("source",p.source);put("cameraId",p.cameraId)
        if(camera!=null){
            put("sensorDegrees",camera.sensor);put("textureTurn",gl?.textureTurn)
            put("textureChanges",gl?.textureChanges);put("previewTurn",gl?.previewTurn)
        }
        put("width",p.width);put("height",p.height);put("mode",p.master.name);put("rotation",rotation)
        put("look",p.lookLabel);put("monitorStrength",p.strength);put("bakedStrength",if(p.grade)p.strength else 0)
        put("audio",false);put("userStop",userStop);put("seconds",if(live!=null)(clock.elapsedNs/1_000_000_000L).toInt() else if(p.recording)p.seconds else 0);put("complete",complete && failure==null)
        put("status",when{failure!=null->"FAILED";!p.recording->"PREVIEW";else->"CONFIGURED"})
        put("failure",failure);put("clip",file?.name);put("bytes",file?.length());put("encoder",sink?.codecName)
        put("bitrate",if(p.recording)p.bitrate else 0);put("sourceFrames",clock.frames);put("frames",if(p.recording)interval.submitted else clock.frames);put("written",sink?.written)
        put("meanRenderFps",if(elapsed>0L)(clock.frames-1)*1e9/elapsed else 0.0)
        put("renderElapsedNs",elapsed);put("sourceSpanNs",clock.elapsedNs);put("sourceGaps",clock.longGaps)
        put("rejectedStamps",clock.rejected);put("captureResults",camera?.results?.minus(baseResults));put("captureFailures",camera?.failures?.minus(baseFailures))
        put("lastPhysical",camera?.lastPhysical);put("textureMinFrameNs",camera?.minFrameNs)
        put("p95SubmitUs",costs.getOrNull(((costs.size-1)*.95).toInt()))
        put("thermalStart",initialHeat);put("thermalEnd",heat.currentThermalStatus);put("timeline",JsonArray(timeline))
        actual?.let{put("file",it)};pattern?.let{put("pattern",it)}
    }
}

suspend fun runGpu(ctx:Context,p:GpuPlan,report:Report?,surface:Surface,stop:()->Boolean,reason:()->String,
                   flags:()->MonitorFlags,progress:(GpuProgress)->Unit):JsonObject {
    check(exclusive.tryLock()){"Previous camera session is closing"}
    val owner=currentCoroutineContext().job
    val worker=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    try {
        // Cancellation stops admission of frames. Always drain, finalize and persist on this worker.
        return withContext(worker+NonCancellable) {
            val history=recoverHistory(ctx)
            gpuGate(p,report,history)?.let{error(it)}
            val r=record(ctx,p,surface,report?.scannedUtc.orEmpty(),{!owner.isActive || stop()},reason,flags,progress)
            store(ctx,history+r)
            if(p.recording)TakeJournal(ctx).clear()
            r
        }
    } finally {worker.close();exclusive.unlock()}
}

data class TakeExtras(val mic:Boolean=false,val motion:Boolean=false,val shotId:String?=null,val pull:Pull?=null,val safety:Boolean=false,val audio:AudioSetup=AudioSetup(),val lapse:Int=1)
class FinderFeed(initial:Recipe,initialFlags:MonitorFlags,val onScope:(LumaScope)->Unit) {
    val viewport=kotlinx.coroutines.flow.MutableStateFlow<Fit?>(null)
    val marker=kotlinx.coroutines.flow.MutableStateFlow<AfTarget?>(null)
    @Volatile var recipe=initial
    @Volatile var flags=initialFlags
    @Volatile var extras=TakeExtras()
    @Volatile var start:Recipe?=null
    @Volatile var save=false
    val tap=java.util.concurrent.atomic.AtomicReference<Touch?>(null)
}

private data class ReadyCamera(val camera:TextureCamera,val gl:RecordingGl,val turn:Int,val feed:FinderFeed)
private fun MonitorFlags.light()=copy(peaking=false,zebra=false,falseColor=false,scopes=false,clips=false,swatches=false)

// Preview and capture share the same camera session, current EGL context and sensor locks.
suspend fun runFinder(ctx:Context,feed:FinderFeed,report:Report?,surface:Surface,
                      stop:()->Boolean,reason:()->String,progress:(GpuProgress)->Unit):JsonObject? {
    val owner=currentCoroutineContext().job
    fun ended()=!owner.isActive || stop()
    return exclusive.withLock {
        val worker=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            withContext(worker+NonCancellable) {
                if(ended()){return@withContext null}
                val history=recoverHistory(ctx)
                val p=feed.recipe.plan(false)
                gpuGate(p,report,history)?.let{error(it)}
                val power=ctx.getSystemService(PowerManager::class.java)
                val guard=TakeSafety(p)
                val memory=MemoryWatch(ctx)
                val camera=TextureCamera(ctx,p)
                camera.verify()
                val turn=rearTurn(camera.sensor,ctx.display?.rotation?:0)
                val gl=RecordingGl(ctx,p,turn,camera.sensor)
                var handedOff=false
                try {
                    gpuSafety(power.currentThermalStatus,0,p,true)?.let{error(it)}
                    val texture=checkNotNull(gl.open(surface,null))
                    if(ended()){return@withContext null}
                    var lastRecipe=feed.recipe
                    gl.configure(lastRecipe.plan(false))
                    camera.start(texture,lastRecipe)
                    val start=SystemClock.elapsedRealtime()
                    var sampleAt=start
                    var count=0
                    var total=0
                    var lastDialAt=start
                    var armAt=-1L
                    var settled=0
                    while(!ended()) {
                        val desired=feed.start?:feed.recipe
                        feed.tap.getAndSet(null)?.let{camera.touch(desired,it,gl.previewTurn)}
                        camera.update(lastRecipe)
                        val now=SystemClock.elapsedRealtime()
                        if(desired!=lastRecipe && (now-lastDialAt>=80 || feed.start!=null)) {
                            camera.update(desired)
                            gl.configure(desired.plan(false))
                            lastRecipe=desired
                            lastDialAt=now
                        }
                        camera.next()
                        if(ended()){return@withContext null}
                        val stamp=gl.latch()
                        count++;total++
                        val time=SystemClock.elapsedRealtime()
                        if(time-sampleAt>=500) {
                            val fps=count*1000.0/(time-sampleAt)
                            val temp=power.currentThermalStatus
                            val health=guard.sample(LoadSample(temp,thermalForecast(power,SystemClock.elapsedRealtimeNanos()),0,0,time-start,fps,0,0,memory.limited()))
                            health.stop?.let{error(it)}
                            progress(GpuProgress("Preview",total,0,fps,temp,camera.lastIso,health=health,observed=camera.observed,zoom=camera.zoom,afState=camera.afState,physical=camera.lastPhysical,subject=camera.subject))
                            count=0;sampleAt=time
                        }
                        // The last frame before arming must actually have been drawn, including
                        // under thermal preview throttling and when Start arrives mid-frame.
                        val presented=feed.start!=null || shouldDrawPreview(total,guard.state.reduced)
                        if(presented) {
                            val flags=feed.flags
                            gl.preview(stamp,if(guard.state.reduced)flags.light() else flags,feed.onScope)
                            camera.sampleEyes(surface,gl.viewport,gl.previewTurn,
                                !guard.state.reduced && !flags.punch && !flags.falseColor)
                            feed.viewport.value=gl.viewport
                            feed.marker.value=gl.marker(camera.marker,1f)
                        }
                        val selected=feed.start?:continue
                        if(!presented || lastRecipe!=selected)continue
                        if(armAt<0)armAt=time
                        val measured=camera.zoom
                        val moving=feed.extras.pull?.digital==true
                        val zoomReady=!moving || measured==null || abs(measured-selected.dials.zoom)<=.03f
                        settled=if(camera.applied==selected.dials && zoomReady)settled+1 else 0
                        if(settled<(if(moving)3 else 1)) {
                            check(time-armAt<4000){"Camera controls did not settle"}
                            continue
                        }
                        val plan=selected.plan()
                        gpuGate(plan,report,history)?.let{error(it)}
                        progress(GpuProgress("Starting"))
                        handedOff=true
                        val result=record(ctx,plan,surface,report?.scannedUtc.orEmpty(),
                            {ended() || feed.save},{if(ended())reason() else "SAVE"},{feed.flags},progress,
                            ReadyCamera(camera,gl,gl.previewTurn,feed))
                        store(ctx,history+result)
                        TakeJournal(ctx).clear()
                        return@withContext result
                    }
                    null
                } finally {
                    if(!handedOff)try{camera.close()}finally{gl.close()}
                }
            }
        } finally {worker.close()}
    }
}
