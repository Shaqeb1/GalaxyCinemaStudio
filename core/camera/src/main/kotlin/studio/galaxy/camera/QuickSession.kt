package studio.galaxy.camera

import android.Manifest
import android.content.Context
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.AudioManager
import androidx.exifinterface.media.ExifInterface
import android.os.*
import android.util.Range
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.*
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.util.concurrent.TimeUnit

data class SoundReading(val seconds:Int,val amplitude:Double,val state:String,val input:String)

internal class LensReadback:CameraCaptureSession.CaptureCallback(){
    data class Reading(val physical:String?,val focal:Float?,val zoom:Float?,val time:Long,
                       val received:Long,val ae:Boolean?,val af:Int?)
    @Volatile private var preview:Reading?=null
    fun latest()=preview
    @Volatile private var still:Reading?=null
    @Volatile var detector:((TotalCaptureResult)->Unit)?=null
    fun reset(){still=null}
    override fun onCaptureCompleted(session:CameraCaptureSession,request:CaptureRequest,result:TotalCaptureResult){
        if(request[CaptureRequest.CONTROL_CAPTURE_INTENT]!=CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE)detector?.invoke(result)
        val stamp=result[CaptureResult.SENSOR_TIMESTAMP]?:return
        val row=Reading(result[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID],
            result[CaptureResult.LENS_FOCAL_LENGTH],result[CaptureResult.CONTROL_ZOOM_RATIO],stamp,
            SystemClock.elapsedRealtime(),result[CaptureResult.CONTROL_AE_LOCK],result[CaptureResult.CONTROL_AF_STATE])
        if(request[CaptureRequest.CONTROL_CAPTURE_INTENT]==CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE)still=row
        else preview=row
    }
    fun metadata(photo:Boolean)=buildJsonObject{
        val shot=if(photo)still else null
        val value=shot?:preview
        if(value!=null){
            put("source",if(shot!=null)"still request" else "last stream result")
            put("physical",value.physical);put("focalLengthMm",value.focal)
            put("zoom",value.zoom);put("sensorTimestampNs",value.time)
            put("aeLock",value.ae);put("afState",value.af)
        }
    }
}

class QuickSession internal constructor(private val c:Context,private val lens:String,val camera:Camera,
    private val image:ImageCapture?,private val recorder:Recorder?,private val view:PreviewView,private val profile:Candidate,private val readback:LensReadback,
    private val effect:FinderEffect?,private val crop:Int,val previewAspect:Float,private val displayWidth:Int,private val displayHeight:Int,
    val previewRotation:Int) {
    private val priority=EyeFocus(camera,view,readback)
    val eyeFocus=priority.state
    @get:androidx.annotation.OptIn(ExperimentalZeroShutterLag::class)
    val zslSupported:Boolean get()=runCatching{camera.cameraInfo.isZslSupported}.getOrDefault(false)
    @get:androidx.annotation.OptIn(ExperimentalZeroShutterLag::class)
    val zslRequested:Boolean get()=image?.captureMode==ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG
    fun setEyePriority(enabled:Boolean,photoCrop:Int=0)=priority.configure(enabled,photoCrop)
    fun setEyeSide(side:EyeSide)=priority.setEyeSide(side)
    fun selectSubject(x:Float,y:Float)=priority.select(x,y)
    fun automaticSubject()=priority.automatic()
    val canLockExposure get()=priority.canLockAe
    val canLockFocus get()=priority.movable(readback.latest()?.physical)
    private val lockStatus=kotlinx.coroutines.flow.MutableStateFlow(CameraLocks())
    val locks:kotlinx.coroutines.flow.StateFlow<CameraLocks> = lockStatus
    private val main=Handler(Looper.getMainLooper())
    private var aeAt:Long?=null
    private var afAt:Long?=null
    private var afAcquired=false
    private val monitorLocks=object:Runnable{
        override fun run(){
            main.removeCallbacks(this)
            val now=SystemClock.elapsedRealtime()
            val latest=readback.latest()
            lockStatus.value=CameraLocks(
                lockReading(aeAt,now,latest?.received,latest?.ae==true),
                lockReading(afAt,now,latest?.received,afAcquired && canLockFocus &&
                    latest?.af==CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED))
            if(aeAt!=null || afAt!=null)main.postDelayed(this,150L)
        }
    }
    fun lockExposure(enable:Boolean):Boolean{
        if(enable==(aeAt!=null))return true
        if(!priority.requestExposureLock(enable))return false
        aeAt=if(enable)SystemClock.elapsedRealtime() else null
        monitorLocks.run()
        return true
    }
    fun lockFocus(feedback:(String)->Unit){
        val target=eyeFocus.value
        focus((target.x?:.5f)*view.width,(target.y?:.5f)*view.height,true,feedback)
    }
    private val metering=MeteringRequests()
    fun unpinMetering(){
        if(!metering.pinned)return
        metering.reset()
        afAt=null
        monitorLocks.run()
        runCatching{camera.cameraControl.cancelFocusAndMetering()}
        priority.setPinned(false)
    }
    internal fun releaseFocus(){
        unpinMetering()
        lockExposure(false)
        main.removeCallbacks(monitorLocks)
        metering.reset()
        priority.close()
    }
    fun requestSwatch(receive:(android.graphics.Bitmap)->Unit):Boolean=effect?.requestSwatch(receive)?:false
    val outputSize="$displayWidth × $displayHeight"
    fun frameSize(id:Int):String{
        val area=frames[id].crop(displayWidth,displayHeight)
        return "${area.width} × ${area.height}"
    }
    private var look=Emulsion()
    var lastPhoto:String?=null
        private set
    var lastMovie:String?=null
        private set
    fun show(e:Emulsion,photoFrame:Int=0){look=e;effect?.update(e,photoFrame,previewRotation)}
    fun ready(e:Emulsion,photoFrame:Int=0)=effect?.ready(e,photoFrame) ?: (e==Emulsion())
    private val heat=c.getSystemService(PowerManager::class.java)
    private val audioManager=c.getSystemService(AudioManager::class.java)
    private var take:Recording?=null
    private var ending=false
    fun stop() {ending=true;take?.stop()}
    fun focus(x:Float,y:Float,pin:Boolean=false,feedback:(String)->Unit) {
        val point=view.meteringPointFactory.createPoint(x,y)
        if(pin && !canLockFocus){feedback("Focus lock unavailable");return}
        val builder=if(pin)FocusMeteringAction.Builder(point,FocusMeteringAction.FLAG_AF) else FocusMeteringAction.Builder(point)
        // Persistent metering regions do not freeze AE or AWB. Only report AF for an AF region.
        if(pin)builder.disableAutoCancel() else builder.setAutoCancelDuration(4,TimeUnit.SECONDS)
        val action=builder.build()
        if(!camera.cameraInfo.isFocusMeteringSupported(action)){
            feedback("Metering unavailable")
            return
        }
        val af=canLockFocus && camera.cameraInfo.isFocusMeteringSupported(
            FocusMeteringAction.Builder(point,FocusMeteringAction.FLAG_AF).build())
        // CameraX replaces the previous request. An additional asynchronous cancel could
        // cancel the new tap instead when a persistent point is replaced.
        val token=metering.begin(pin)
        afAt=if(pin)SystemClock.elapsedRealtime() else null
        afAcquired=false
        monitorLocks.run()
        if(pin)priority.setPinned(true) else priority.manual()
        fun failed(){
            if(!metering.current(token))return
            metering.reset()
            afAt=null
            monitorLocks.run()
            priority.setPinned(false)
            feedback("Metering unavailable")
        }
        val result=runCatching{camera.cameraControl.startFocusAndMetering(action)}.getOrElse{failed();return}
        result.addListener({
            if(metering.current(token)){
                val value=runCatching{result.get()}.getOrNull()
                if(pin && value?.isFocusSuccessful==true){
                    afAcquired=true
                    afAt=SystemClock.elapsedRealtime() // require a fresh frame after AF completion
                }
                if(value==null)failed()
                else feedback(when{
                    !af -> "Metered"
                    value.isFocusSuccessful -> "Focus acquired"
                    else -> "Metered · focus unconfirmed"
                })
            }
        },c.mainExecutor)
    }
    private suspend fun prepare()=withContext(Dispatchers.IO){
        val folder=studioDirectory(c)
        check(heat.currentThermalStatus<3){"Thermal stop"}
        check(StatFs(folder.path).availableBytes>=640L*1024*1024){"Storage reserve reached"}
        folder
    }
    suspend fun preflight(count:Int,copy:Boolean){
        val folder=prepare()
        withContext(Dispatchers.IO){
            check(StatFs(folder.path).availableBytes>=sequenceReserveBytes(count,copy)){"Free space before this sequence"}
        }
    }
    suspend fun setBracketEv(index:Int){
        val applied=camera.cameraControl.setExposureCompensationIndex(index)
        check(withContext(Dispatchers.IO){applied.get(3,TimeUnit.SECONDS)}==index){"Bracket exposure unavailable"}
    }
    suspend fun still(flash:Int,settings:PrintSettings?=null,shutterMs:Long=SystemClock.elapsedRealtime(),
                      bracketIndex:Int?=null,submit:()->Boolean={true},progress:(Int)->Unit={}):String? {
        check(ready(settings?.emulsion?:Emulsion(),settings?.crop?:0)){"Waiting for the selected profile"}
        val folder=prepare()
        // The main thread can process a release or a camera rebind while storage is checked.
        if(!submit())return null
        val target=File(folder,"photo-${newTag()}.jpg")
        val temp=File(folder,target.name+".pending")
        val camera=checkNotNull(image)
        camera.flashMode=flash
        val done=CompletableDeferred<Unit>()
        val metadata=ImageCapture.Metadata().apply{
            isReversedHorizontal=this@QuickSession.camera.cameraInfo.lensFacing==CameraSelector.LENS_FACING_FRONT
        }
        readback.reset()
        // Keep the AF region stable while CameraX runs precapture and flash metering.
        priority.savingStill=true
        val requestMs=SystemClock.elapsedRealtime()
        try {
            camera.takePicture(ImageCapture.OutputFileOptions.Builder(temp).setMetadata(metadata).build(),c.mainExecutor,
                object:ImageCapture.OnImageSavedCallback {
                    override fun onImageSaved(output:ImageCapture.OutputFileResults){done.complete(Unit)}
                    override fun onError(exception:ImageCaptureException){done.completeExceptionally(exception)}
                })
            withContext(NonCancellable){
                withTimeoutOrNull(18000){done.await()}?:error("Photo save timed out")
            }
        }finally{priority.savingStill=false}
        val label=withContext(NonCancellable+Dispatchers.IO) {
            val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            BitmapFactory.decodeFile(temp.path,opts)
            check(opts.outWidth>0 && opts.outHeight>0 && opts.outMimeType=="image/jpeg"){"Invalid JPEG"}
            val orientation=ExifInterface(temp.path).getAttributeInt(ExifInterface.TAG_ORIENTATION,0)
            check(!target.exists() && temp.renameTo(target))
            writeInfo(target,buildJsonObject{
                put("version","1.1.0-rc10");put("kind","JPEG");put("lens",lens);put("width",opts.outWidth);put("height",opts.outHeight)
                put("orientation",orientation);put("flash",flash);put("lensReadback",readback.metadata(true))
                put("captureMode",camera.captureMode)
                put("shutterToRequestMs",requestMs-shutterMs)
                put("requestToFileMs",SystemClock.elapsedRealtime()-requestMs)
                bracketIndex?.let{put("bracketEvIndex",it)}
                settings?.let{put("settings",printJson.encodeToJsonElement(PrintSettings.serializer(),it))}
            })
            "JPEG saved · ${opts.outWidth} × ${opts.outHeight} · EXIF ${if(orientation==0)"absent" else orientation}"
        }
        lastPhoto=target.name
        if(settings==null)return label
        val style=settings.emulsion?.let{rendering(it.id).name}?:"styled"
        currentCoroutineContext().ensureActive()
        // The CameraX session already owns the capture mutex.
        return try{
            renderStillCopy(c,target.name,settings,null,progress)
            "JPEG and $style copy saved"
        }catch(e:CancellationException){throw e}
        catch(e:Exception){"JPEG saved · $style copy failed"}
    }

    suspend fun video(mic:Boolean,qualified:(String,String,JsonObject)->Unit,
                      recording:(Boolean)->Unit,reading:(SoundReading)->Unit):String {
        lastMovie=null
        val recipe=look
        check(ready(recipe)){"Waiting for live colour · try again"}
        val began=java.time.Instant.now().toString()
        require(!mic || profile.mode=="VIDEO")
        ending=false
        val folder=prepare()
        if(ending)return "Recording cancelled"
        val name=(if(mic)"sound-" else "silent-")+newTag()+".mp4"
        val temp=File(folder,"$name.pending")
        val out=File(folder,name)
        val result=CompletableDeferred<VideoRecordEvent.Finalize>()
        val startup=SystemClock.elapsedRealtime()
        var started=false
        val pending=checkNotNull(recorder).prepareRecording(c,FileOutputOptions.Builder(temp).build())
        val configured=if(mic){
            check(c.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED){"Microphone permission required"}
            pending.withAudioEnabled()
        } else pending
        var route="Unreported"
        var peak=0.0
        var audioIssue=false
        var stopReason:String?=null
        var previous=-1
        val active=configured.start(c.mainExecutor){event->
            if(result.isCompleted)return@start
            if(event is VideoRecordEvent.Finalize){
                recording(false)
                result.complete(event)
                return@start
            }
            if(ending)return@start
            if(event is VideoRecordEvent.Start){
                started=true
                recording(true)
            }
            val stats=event.recordingStats
            val seconds=(stats.recordedDurationNanos/1_000_000_000L).toInt()
            if(mic && previous!=seconds) {
                previous=seconds
                route=runCatching {
                    val type=audioManager.activeRecordingConfigurations.singleOrNull()?.audioDevice?.type
                    when(type){
                        android.media.AudioDeviceInfo.TYPE_BUILTIN_MIC->"Built-in"
                        android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET->"Headset"
                        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO->"Bluetooth"
                        android.media.AudioDeviceInfo.TYPE_USB_DEVICE,android.media.AudioDeviceInfo.TYPE_USB_HEADSET->"USB"
                        else->"Unreported"
                    }
                }.getOrDefault("Unreported")
            }
            val audio=stats.audioStats
            if(mic && (audio.hasError() || audio.audioState==AudioStats.AUDIO_STATE_SOURCE_SILENCED))audioIssue=true
            val level=if(mic)audio.audioAmplitude.takeIf{it.isFinite()}?.coerceIn(0.0,1.0)?:0.0 else 0.0
            peak=maxOf(peak,level)
            val state=when {
                !mic->"Silent"
                audio.hasError()->"Input error"
                audio.audioState==AudioStats.AUDIO_STATE_SOURCE_SILENCED->"Silenced"
                audio.audioState==AudioStats.AUDIO_STATE_ACTIVE->"Mic"
                else->"Waiting"
            }
            reading(SoundReading(seconds,level,state,if(mic)route else "Off"))
        }
        take=active
        return withContext(NonCancellable) {
            try {
                while(!result.isCompleted && !ending) {
                    delay(500)
                    val bytes=withContext(Dispatchers.IO){runCatching{StatFs(folder.path).availableBytes}.getOrDefault(0L)}
                    if(!started && SystemClock.elapsedRealtime()-startup>12000)stopReason="Encoder startup timed out"
                    else if(heat.currentThermalStatus>=3)stopReason="Thermal stop"
                    else if(bytes<512L*1024*1024)stopReason="Storage stop"
                    if(stopReason!=null){recording(false);stop()}
                }
                val end=withTimeoutOrNull(15000){result.await()}?:error("Recorder finalization timeout")
                check(!end.hasError()){"Recording error ${end.error}"}
                withContext(Dispatchers.IO) {
                    val seconds=(end.recordingStats.recordedDurationNanos/1_000_000_000L).toInt()
                    val requested=profile.copy(seconds=maxOf(1,seconds))
                    val expected=if(crop==0)requested else requested.copy(
                        width=maxOf(displayWidth,displayHeight),height=minOf(displayWidth,displayHeight))
                    val track=inspect(temp,expected,mic)
                    check(!out.exists() && temp.renameTo(out))
                    val geometry=frames[crop].acceptsVideo(
                        track.getValue("width").jsonPrimitive.int,track.getValue("height").jsonPrimitive.int,
                        track[android.media.MediaFormat.KEY_ROTATION]?.jsonPrimitive?.intOrNull?:0)
                    val pass=geometry && track["baselinePass"]==JsonPrimitive(true) &&
                        (!mic || !audioIssue && track.audioEndpointsAligned())
                    val styled=effect!=null || crop!=0
                    val outcome=quickVideoResult(stopReason,geometry,pass,
                        if(styled)track["summary"]?.jsonPrimitive?.content else null,seconds,mic)
                    lastMovie=if(outcome.autoReview)name else null
                    writeInfo(out,buildJsonObject {
                        put("version","1.1.0-rc10");put("kind",profile.label);put("range",profile.dynamicRange);put("fps",profile.requestedFps);put("audio",mic);put("lens",lens);put("input",route)
                        put("geometryPass",geometry);put("frame",frames[crop].label);put("outputRequest",outputSize)
                        if(effect!=null && recipe!=Emulsion()){put("look",rendering(recipe.id).name);put("strength",Math.round(recipe.strength*100))}
                        put("baked",effect!=null && recipe!=Emulsion());put("recipe",printJson.encodeToJsonElement(Emulsion.serializer(),recipe))
                        put("peak",peak);put("stopReason",stopReason);put("checked",pass)
                        if(mic){put("inputIssue",audioIssue);put("audioEndpointsAligned",track.audioEndpointsAligned())}
                        put("lensReadback",readback.metadata(false))
                        put("track",JsonObject(track+("clip" to JsonPrimitive(name))))
                    })
                    if(!styled && !mic && stopReason==null && pass && profile.height==1080 && profile.mode=="VIDEO")withContext(Dispatchers.Main){
                        qualified(lens,began,JsonObject(track+("clip" to JsonPrimitive(name))))
                    }
                    outcome.message
                }
            } finally {active.close();take=null}
        }
    }
}

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class,ExperimentalZeroShutterLag::class)
suspend fun quickSession(c:Context,owner:LifecycleOwner,id:String,photo:Boolean,view:PreviewView,profile:Candidate?=null,
                         initial:Emulsion=Emulsion(),crop:Int=0,keepEffect:Boolean=false,zsl:Boolean=false,ready:(QuickSession)->Unit):Unit = exclusive.withLock {
    val cp=withContext(Dispatchers.IO){ProcessCameraProvider.getInstance(c).get(10,TimeUnit.SECONDS)}
    val readback=LensReadback()
    val turn=view.display?.rotation?:c.display?.rotation?:android.view.Surface.ROTATION_0
    val preview=Preview.Builder().setTargetRotation(turn).apply{
        if(!photo)setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(
            androidx.camera.core.resolutionselector.AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY).build())
        Camera2Interop.Extender(this).setSessionCaptureCallback(readback)
    }.build().also{it.setSurfaceProvider(view.surfaceProvider)}
    var image=if(photo){
        val target=withContext(Dispatchers.IO){
            val cc=c.getSystemService(CameraManager::class.java).getCameraCharacteristics(id)
            val map=cc[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]
            stillTarget(map?.getOutputSizes(android.graphics.ImageFormat.JPEG).orEmpty().map{it.width to it.height})
        }
        val buffered=zsl && initial==Emulsion() && runCatching{
            selector(id).filter(cp.availableCameraInfos).firstOrNull()?.isZslSupported==true
        }.getOrDefault(false)
        val mode=if(buffered)ImageCapture.CAPTURE_MODE_ZERO_SHUTTER_LAG else ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
        ImageCapture.Builder().setTargetRotation(turn).setCaptureMode(mode).setJpegQuality(97).apply{
            if(target!=null)setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(android.util.Size(target.first,target.second),ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)
            ).build())
        }.build()
    }else null
    val p=profile?:Candidate(id,1920,1080)
    require(p.cameraId==id && p.mode!="FAST")
    val quality=if(p.height==2160)Quality.UHD else Quality.FHD
    val recorder=if(photo)null else Recorder.Builder().setQualitySelector(QualitySelector.from(quality)).build()
    var use:UseCase=image?:VideoCapture.Builder(checkNotNull(recorder)).setTargetRotation(turn)
        .setMirrorMode(MirrorMode.MIRROR_MODE_ON_FRONT_ONLY).setTargetFrameRate(Range(p.requestedFps,p.requestedFps))
        .setDynamicRange(if(p.mode=="HDR")DynamicRange.HLG_10_BIT else DynamicRange.SDR).build()
    require(crop in movieFrames && (crop==0 || !photo && p.mode in setOf("VIDEO","RATE")))
    require((initial==Emulsion() && !keepEffect) || p.mode in setOf("VIDEO","RATE"))
    var session:QuickSession?=null
    val failed=CompletableDeferred<Throwable>()
    val processor=if(initial!=Emulsion() || keepEffect)FinderEffect(c,!photo,initial){failed.complete(it)} else null
    fun bind():Camera{
        val group=UseCaseGroup.Builder().addUseCase(preview).addUseCase(use)
        if(crop!=0){
            val frame=frames[crop]
            group.setViewPort(ViewPort.Builder(android.util.Rational(frame.across,frame.down),turn)
                .setScaleType(ViewPort.FILL_CENTER).build())
        }
        processor?.let{group.addEffect(it.effect)}
        return cp.bindToLifecycle(owner,selector(id),group.build())
    }
    try {
        val camera=try{
            bind()
        }catch(e:IllegalArgumentException){
            if(!photo)throw e
            // Let CameraX negotiate a compatible size if the preferred pair is unavailable.
            cp.unbind(preview,use)
            val fallback=ImageCapture.Builder().setTargetRotation(turn).setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
            image=fallback
            use=fallback
            bind()
        }
        fun displaySize(info:ResolutionInfo?):Pair<Int,Int>{
            val rec=checkNotNull(info){"Output dimensions unavailable"}
            val w=rec.cropRect.width()
            val h=rec.cropRect.height()
            return if(rec.rotationDegrees%180==0)w to h else h to w
        }
        val (w,h)=displaySize(preview.resolutionInfo)
        val (ow,oh)=displaySize(if(photo)image?.resolutionInfo else (use as VideoCapture<*>).resolutionInfo)
        if(crop!=0){
            check(frames[crop].acceptsVideo(ow,oh,0)){"Encoder rejected ${frames[crop].label} · choose another frame"}
        }
        session=QuickSession(c,id,camera,image,recorder,view,p,readback,processor,crop,w.toFloat()/h,ow,oh,
            preview.resolutionInfo?.rotationDegrees?:0)
        session.show(initial)
        ready(session)
        throw IllegalStateException("Live look unavailable · select Original",failed.await())
    } finally {
        session?.stop()
        session?.releaseFocus()
        try{cp.unbind(preview,use)}finally{processor?.close()}
    }
}
