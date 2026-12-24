package studio.galaxy.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import studio.galaxy.model.*

internal class TextureCamera(private val ctx:Context,private val plan:GpuPlan):AutoCloseable {
    private val id=checkNotNull(plan.cameraId)
    private val manager=ctx.getSystemService(CameraManager::class.java)
    private val cc=manager.getCameraCharacteristics(id)
    private val limits by lazy{spec(cc,id)}
    @Volatile var observed:Observed?=null;private set
    @Volatile var applied:Dials?=null;private set
    private var metering:android.hardware.camera2.params.MeteringRectangle?=null
    private var until=0L
    @Volatile var zoom:Float?=null;private set
    @Volatile var afState:Int?=null;private set

    fun touch(recipe:Recipe,t:Touch,turn:Int) {
        val a=cc[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE]?:return
        if(recipe.dials.facePriority && recipe.dials.focus==null && subjects.select(t,turn,recentFaces())){
            metering=null
            update(recipe,true)
            return
        }
        val (x,y)=sensorPoint(t,plan.width,plan.height,turn,a.width(),a.height())?:return
        val radius=(minOf(a.width(),a.height())/14).coerceAtLeast(1)
        metering=android.hardware.camera2.params.MeteringRectangle(
            a.left+(x-radius).coerceIn(0,a.width()-2*radius),
            a.top+(y-radius).coerceIn(0,a.height()-2*radius),radius*2,radius*2,900)
        until=android.os.SystemClock.elapsedRealtime()+4000
        update(recipe,true,true)
    }
    // Keep coordinates in memory only. Explicit taps and manual focus have priority.
    private data class Detection(val faces:Array<android.hardware.camera2.params.Face>?,val received:Long)
    @Volatile private var detection:Detection?=null
    private fun recentFaces()=detection?.takeIf{android.os.SystemClock.elapsedRealtime()-it.received<=450}?.faces
    private val subjects=SubjectArea(cc[C.SENSOR_INFO_ACTIVE_ARRAY_SIZE],plan.width,plan.height)
    private val eyes=CameraEyes()
    private var turnForEyes=0
    fun sampleEyes(screen:Surface,fit:Fit,turn:Int,allowed:Boolean){
        val face=recentFaces()?.singleOrNull()
        if(!allowed || metering!=null || requested?.facePriority!=true || requested?.focus!=null ||
            face==null || face.leftEyePosition!=null || face.rightEyePosition!=null){
            eyes.reset()
            return
        }
        turnForEyes=turn
        eyes.surface(screen,fit,turn)
    }
    val marker get()=subjects.marker
    val subject get()=subjects.label
    private var requested:Dials?=null
    val realtime=cc[C.SENSOR_INFO_TIMESTAMP_SOURCE]==C.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
    val sensor=checkNotNull(cc[C.SENSOR_ORIENTATION])
    private val canDisableAutoRotation=cc[C.SCALER_AVAILABLE_ROTATE_AND_CROP_MODES]
        ?.contains(Q.SCALER_ROTATE_AND_CROP_NONE)==true && Q.SCALER_ROTATE_AND_CROP in cc.availableCaptureRequestKeys
    private val thread=HandlerThread("CinemaCamera")
    private var device:CameraDevice?=null
    private var session:CameraCaptureSession?=null
    private var target:Surface?=null
    private var texture:SurfaceTexture?=null
    private val opened=CompletableDeferred<CameraDevice>()
    private val configured=CompletableDeferred<CameraCaptureSession>()
    private val ready=Channel<Unit>(Channel.CONFLATED)
    private val closed=java.util.concurrent.CountDownLatch(1)
    private var closing=false
    @Volatile private var problem:String?=null
    @Volatile var results=0;private set
    @Volatile var failures=0;private set
    @Volatile var lastIso:Int?=null;private set
    @Volatile var lastExposure:Long?=null;private set
    @Volatile var lastPhysical:String?=null;private set
    private val metadata=object:LinkedHashMap<Long,String>(){
        override fun removeEldestEntry(eldest:MutableMap.MutableEntry<Long,String>?)=size>64
    }
    @Volatile var logFrames=false
    fun received(ns:Long)=synchronized(metadata){metadata.containsKey(ns)}
    fun frameMeta(ns:Long)=synchronized(metadata){metadata.remove(ns)}
    var minFrameNs:Long=0;private set
    fun verify() {
        require(cc[C.LENS_FACING]==C.LENS_FACING_BACK && id in manager.cameraIdList){"Public rear lens required"}
        val map=checkNotNull(cc[C.SCALER_STREAM_CONFIGURATION_MAP])
        val size=Size(plan.width,plan.height)
        require(size in map.getOutputSizes(SurfaceTexture::class.java).orEmpty()){"Camera texture size unavailable"}
        minFrameNs=map.getOutputMinFrameDuration(SurfaceTexture::class.java,size)
        require(minFrameNs<=frameNs(plan.fps)+70_000L){"Texture too slow for requested fps"}
        require(Range(plan.fps,plan.fps) in cc[C.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES].orEmpty()){"Fixed frame rate unavailable"}
    }
    private fun failed(message:String) {
        problem=message
        val e=IllegalStateException(message)
        opened.completeExceptionally(e);configured.completeExceptionally(e);ready.close(e)
    }
    suspend fun start(input:SurfaceTexture,recipe:Recipe?=null) {
        if(ctx.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)error("Camera permission required")
        thread.start()
        val handler=Handler(thread.looper)
        texture=input
        input.setOnFrameAvailableListener({ready.trySend(Unit)},handler)
        val sink=Surface(input)
        target=sink
        manager.openCamera(id,object:CameraDevice.StateCallback(){
            override fun onOpened(d:CameraDevice) {
                synchronized(this@TextureCamera) {
                    if(closing){
                        d.close()
                    }else{
                        device=d
                        opened.complete(d)
                    }
                }
            }
            override fun onClosed(d:CameraDevice){closed.countDown()}
            override fun onDisconnected(d:CameraDevice){failed("Camera disconnected");d.close()}
            override fun onError(d:CameraDevice,error:Int){failed("Camera error $error");d.close()}
        },handler)
        val d=withTimeoutOrNull(7000){opened.await()}?:error("Camera open timed out")
        d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
            listOf(OutputConfiguration(sink)),{r->handler.post(r)},object:CameraCaptureSession.StateCallback(){
                override fun onConfigured(s:CameraCaptureSession){
                    synchronized(this@TextureCamera){
                        if(closing){
                            s.close()
                        }else{
                            session=s
                            configured.complete(s)
                        }
                    }
                }
                override fun onConfigureFailed(s:CameraCaptureSession){s.close();failed("Texture session rejected")}
            }))
        withTimeoutOrNull(7000){configured.await()}?:error("Camera session timed out")
        update(recipe,true)
    }
    fun update(recipe:Recipe?,force:Boolean=false,trigger:Boolean=false) {
        val expired=metering!=null && (android.os.SystemClock.elapsedRealtime()>=until ||
            (!trigger && (requested?.zoom!=recipe?.dials?.zoom || recipe?.dials?.focus!=requested?.focus)))
        if(expired)metering=null
        val follow=recipe?.dials?.facePriority==true && recipe.dials.focus==null && metering==null
        val faces=if(follow)recentFaces() else null
        val moved=subjects.update(follow,if(follow)subjects.bestFace(faces) else null,
            estimates=if(faces?.size==1)eyes.current() else emptyList(),turn=turnForEyes)
        if(!force && !expired && !moved && recipe?.dials==requested)return
        val d=checkNotNull(device)
        val s=checkNotNull(session)
        val sink=checkNotNull(target)
        val handler=Handler(thread.looper)
        var canFocus=false
        val builder=d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
            addTarget(sink)
            if(canDisableAutoRotation)set(Q.SCALER_ROTATE_AND_CROP,Q.SCALER_ROTATE_AND_CROP_NONE)
            set(Q.CONTROL_AE_TARGET_FPS_RANGE,Range(plan.fps,plan.fps))
            if(Q.CONTROL_AF_MODE_CONTINUOUS_VIDEO in (cc[C.CONTROL_AF_AVAILABLE_MODES]?:intArrayOf()))
                set(Q.CONTROL_AF_MODE,Q.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            if(recipe!=null)applyDials(recipe,limits)
            if(recipe?.dials?.facePriority==true && limits.faces>0){
                set(Q.STATISTICS_FACE_DETECT_MODE,limits.faces)
                subjects.region?.let{set(Q.CONTROL_AF_REGIONS,arrayOf(it))}
            }
            metering?.let {point->
                if(recipe?.dials?.manual==false && !recipe.dials.aeLock && (cc[C.CONTROL_MAX_REGIONS_AE]?:0)>0)
                    set(Q.CONTROL_AE_REGIONS,arrayOf(point))
                if(recipe?.dials?.focus==null && (cc[C.CONTROL_MAX_REGIONS_AF]?:0)>0 &&
                    Q.CONTROL_AF_MODE_AUTO in (cc[C.CONTROL_AF_AVAILABLE_MODES]?:intArrayOf())) {
                    canFocus=true
                    set(Q.CONTROL_AF_REGIONS,arrayOf(point))
                    set(Q.CONTROL_AF_MODE,Q.CONTROL_AF_MODE_AUTO)
                }
            }
        }
        s.setRepeatingRequest(builder.build(),object:CameraCaptureSession.CaptureCallback(){
            override fun onCaptureCompleted(s:CameraCaptureSession,q:Q,r:TotalCaptureResult) {
                results++
                // The capture thread publishes one replaceable snapshot. Only the owner
                // thread selects subjects, changes regions and handles viewfinder taps.
                detection=if(recipe?.dials?.facePriority==true)
                    Detection(r[CaptureResult.STATISTICS_FACES],android.os.SystemClock.elapsedRealtime()) else null
                observed=r.observed()
                applied=recipe?.dials
                zoom=r[CaptureResult.CONTROL_ZOOM_RATIO]
                afState=r[CaptureResult.CONTROL_AF_STATE]
                lastIso=r[CaptureResult.SENSOR_SENSITIVITY]
                lastExposure=r[CaptureResult.SENSOR_EXPOSURE_TIME]
                if(logFrames)r[CaptureResult.SENSOR_TIMESTAMP]?.let{stamp->
                    val fields="$stamp,$lastExposure,${r[CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW]},${r[CaptureResult.LENS_OPTICAL_STABILIZATION_MODE]},${r[CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE]}"
                    synchronized(metadata){metadata[stamp]=fields}
                }
                lastPhysical=r[CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]
            }
            override fun onCaptureFailed(s:CameraCaptureSession,q:Q,f:CaptureFailure){failures++}
        },handler)
        if(trigger && canFocus) {
            builder.set(Q.CONTROL_AF_TRIGGER,Q.CONTROL_AF_TRIGGER_START)
            s.capture(builder.build(),null,handler)
        }
        requested=recipe?.dials
    }
    suspend fun next() {
        problem?.let{error(it)}
        withTimeoutOrNull(4000){ready.receive()}?:error("No camera frames")
    }
    override fun close(){
        eyes.close()
        synchronized(this){
            closing=true
            runCatching{session?.stopRepeating()}
            runCatching{session?.close()}
            runCatching{device?.close()}
            runCatching{texture?.setOnFrameAvailableListener(null)}
            ready.close()
            runCatching{target?.release()}
        }
        // CameraDevice.close posts onClosed asynchronously. Keep the callback
        // looper alive briefly without holding the camera monitor.
        if(thread.isAlive){
            if(device!=null)closed.await(350,java.util.concurrent.TimeUnit.MILLISECONDS)
            thread.quitSafely()
            thread.join(1000)
        }
    }
}
