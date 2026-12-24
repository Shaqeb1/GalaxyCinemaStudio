package studio.galaxy.camera

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.camera2.*
import android.hardware.camera2.CameraCharacteristics as C
import android.hardware.camera2.CaptureRequest as Q
import android.hardware.camera2.CaptureResult as R
import android.hardware.camera2.params.*
import android.media.ImageReader
import android.media.MediaRecorder
import android.util.Range
import android.os.*
import android.util.Rational
import android.view.Surface
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import studio.galaxy.model.*
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import kotlin.math.abs

internal class CameraRun(val ctx:Context,val p:Candidate) {
    val manager=ctx.getSystemService(CameraManager::class.java)
    val cc=manager.getCameraCharacteristics(p.cameraId)
    val thread=HandlerThread("SensorCheck").apply { start() }
    val handler=Handler(thread.looper)
    private var closing=false
    private var camera: CameraDevice?=null
    private var session: CameraCaptureSession?=null
    private var live: ImageReader?=null
    internal var raw: ImageReader?=null
        private set
    @Volatile var lastPreview:TotalCaptureResult?=null
        private set
    @Volatile var disconnected=false
        private set
    private val opened=CompletableDeferred<CameraDevice>()
    private val configured=CompletableDeferred<CameraCaptureSession>()

    @Synchronized fun close() {
        closing=true
        session?.close()
        camera?.close()
        live?.close()
        raw?.close()
        thread.quitSafely()
    }
    internal suspend fun start(highSpeed:Surface?=null,photoPreview:Surface?=null,jpeg:Surface?=null){
        if(ctx.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
            error("Camera permission")
        manager.openCamera(p.cameraId,object:CameraDevice.StateCallback(){
            override fun onOpened(d:CameraDevice)=synchronized(this@CameraRun){
                if(closing) d.close() else { camera=d; opened.complete(d) }
                Unit
            }
            override fun onDisconnected(d:CameraDevice)=unavailable(d,-1)
            override fun onError(d:CameraDevice,code:Int)=unavailable(d,code)
            private fun unavailable(d:CameraDevice,code:Int){
                disconnected=true
                val error=IllegalStateException("Camera unavailable ($code)")
                opened.completeExceptionally(error);configured.completeExceptionally(error);d.close()
            }
        },handler)
        val device=opened.await()
        val map=checkNotNull(cc[C.SCALER_STREAM_CONFIGURATION_MAP])
        val outputs=mutableListOf<OutputConfiguration>()
        if(photoPreview!=null){
            outputs.add(OutputConfiguration(photoPreview))
            jpeg?.let{outputs.add(OutputConfiguration(it))}
        }else if(highSpeed!=null) outputs.add(OutputConfiguration(highSpeed)) else {
            val size=map.getOutputSizes(ImageFormat.YUV_420_888).minBy { abs(it.width-1280)+abs(it.height-720) }
            val reader=ImageReader.newInstance(size.width,size.height,ImageFormat.YUV_420_888,3)
            live=reader
            reader.setOnImageAvailableListener({ runCatching { it.acquireLatestImage()?.close() } },handler)
            outputs.add(OutputConfiguration(reader.surface))
        }
        if(p.mode=="RAW") {
            val s=map.getOutputSizes(ImageFormat.RAW_SENSOR).first { it.width==p.width && it.height==p.height }
            val r=ImageReader.newInstance(s.width,s.height,ImageFormat.RAW_SENSOR,2)
            raw=r
            outputs.add(OutputConfiguration(r.surface))
        }
        val type=if(highSpeed==null) SessionConfiguration.SESSION_REGULAR else SessionConfiguration.SESSION_HIGH_SPEED
        device.createCaptureSession(SessionConfiguration(type,outputs,
            { task->handler.post(task) },object:CameraCaptureSession.StateCallback(){
                override fun onConfigured(s:CameraCaptureSession)=synchronized(this@CameraRun){
                    if(closing) s.close() else {session=s;configured.complete(s)}
                    Unit
                }
                override fun onConfigureFailed(s:CameraCaptureSession) {
                    s.close()
                    configured.completeExceptionally(IllegalStateException("Stream combination rejected"))
                }
            }))
        configured.await()
    }

    internal suspend fun read(frames:Int,still:Surface?=null,preview:Surface?=null,controls:Q.Builder.()->Unit={}):TotalCaptureResult {
        val d=checkNotNull(camera)
        val s=checkNotNull(session)
        val b=d.createCaptureRequest(if(still==null) CameraDevice.TEMPLATE_PREVIEW else CameraDevice.TEMPLATE_STILL_CAPTURE)
        b.addTarget(still ?: preview ?: checkNotNull(live).surface)
        b.controls()
        val result=CompletableDeferred<TotalCaptureResult>()
        val cb=object:CameraCaptureSession.CaptureCallback(){
            var count=0
            override fun onCaptureCompleted(session:CameraCaptureSession,request:Q,r:TotalCaptureResult){
                if(preview!=null)lastPreview=r
                if(++count==frames) result.complete(r)
            }
            override fun onCaptureFailed(session:CameraCaptureSession,request:Q,failure:CaptureFailure){
                result.completeExceptionally(IllegalStateException("Request failed"))
            }
        }
        if(still==null) s.setRepeatingRequest(b.build(),cb,handler) else s.capture(b.build(),cb,handler)
        return withTimeoutOrNull(5000){result.await()}?:error("Sensor request timed out")
    }
    private fun frame(r:TotalCaptureResult)=buildJsonObject {
        for(key in listOf(R.SENSOR_TIMESTAMP,R.CONTROL_ZOOM_RATIO,R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID,
            R.LENS_FOCAL_LENGTH,R.LENS_FOCUS_DISTANCE,R.SENSOR_SENSITIVITY,R.SENSOR_EXPOSURE_TIME,
            R.SENSOR_FRAME_DURATION,R.CONTROL_AE_MODE,R.CONTROL_AF_MODE,R.CONTROL_AWB_MODE,R.CONTROL_AWB_LOCK,
            R.COLOR_CORRECTION_GAINS,R.COLOR_CORRECTION_TRANSFORM,R.SENSOR_NOISE_PROFILE,R.SCALER_CROP_REGION))
            field(key.name){ r.get(key) }
    }
    private suspend fun lens(progress:(String)->Unit):JsonObject {
        val limits=checkNotNull(cc[C.CONTROL_ZOOM_RATIO_RANGE])
        val points=zoomStops(limits.lower,limits.upper)
        val samples=mutableListOf<JsonObject>()
        val ids=linkedSetOf<String>()
        for(z in points+points.asReversed().drop(1)){
            progress("Checking zoom · ${z}×")
            val r=read(15){set(Q.CONTROL_ZOOM_RATIO,z)}
            r[R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]?.let { ids+=it }
            samples+=buildJsonObject { put("requestedZoom",z);put("observed",frame(r)) }
        }
        return buildJsonObject {
            put("steps",JsonArray(samples))
            put("passed",ids.isNotEmpty())
            put("summary",if(ids.isEmpty()) "No physical ID returned" else "Active IDs  "+ids.joinToString(" / ")+" · ${samples.size} samples")
        }
    }
    private suspend fun manual(progress:(String)->Unit):JsonObject {
        val sens=checkNotNull(cc[C.SENSOR_INFO_SENSITIVITY_RANGE])
        val exp=checkNotNull(cc[C.SENSOR_INFO_EXPOSURE_TIME_RANGE])
        val focus=cc[C.LENS_INFO_MINIMUM_FOCUS_DISTANCE] ?: 0f
        val keys=cc.availableCaptureRequestKeys
        val useFocus=focus>0 && Q.LENS_FOCUS_DISTANCE in keys && Q.CONTROL_AF_MODE in keys
        val wb=Q.COLOR_CORRECTION_GAINS in keys && Q.COLOR_CORRECTION_TRANSFORM in keys &&
            Q.COLOR_CORRECTION_MODE in keys && Q.CONTROL_AWB_MODE in keys &&
            C.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in (cc[C.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf())
        val lock=!wb && cc[C.CONTROL_AWB_LOCK_AVAILABLE]==true && Q.CONTROL_AWB_LOCK in keys
        val rows=mutableListOf<JsonObject>()
        var ok=true
        for(i in 0..1) {
            val iso=sens.clamp(if(i==0) 100 else 400)
            val shutter=exp.clamp(if(i==0) 10_000_000L else 5_000_000L)
            val diopters=if(i==0) 0f else minOf(4f,focus*0.7f)
            val gains=if(i==0) RggbChannelVector(1.6f,1f,1f,2f) else RggbChannelVector(2f,1f,1f,1.5f)
            progress("Reading ISO $iso · ${shutter/1e6} ms")
            val r=read(20) {
                set(Q.CONTROL_AE_MODE,Q.CONTROL_AE_MODE_OFF)
                set(Q.SENSOR_SENSITIVITY,iso);set(Q.SENSOR_EXPOSURE_TIME,shutter)
                if(useFocus){ set(Q.CONTROL_AF_MODE,Q.CONTROL_AF_MODE_OFF);set(Q.LENS_FOCUS_DISTANCE,diopters) }
                if(wb){
                    set(Q.CONTROL_AWB_MODE,Q.CONTROL_AWB_MODE_OFF)
                    set(Q.COLOR_CORRECTION_MODE,Q.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
                    set(Q.COLOR_CORRECTION_GAINS,gains)
                    set(Q.COLOR_CORRECTION_TRANSFORM,ColorSpaceTransform(Array(9){Rational(if(it%4==0) 1 else 0,1)}))
                } else if(lock) set(Q.CONTROL_AWB_LOCK,true)
            }
            val isoOk=r[R.CONTROL_AE_MODE]==0 && abs((r[R.SENSOR_SENSITIVITY]?:0)-iso)<=iso*0.05
            val expOk=abs((r[R.SENSOR_EXPOSURE_TIME]?:0L)-shutter)<=shutter*0.03
            val focusOk=!useFocus || (r[R.CONTROL_AF_MODE]==0 && abs((r[R.LENS_FOCUS_DISTANCE]?:-2f)-diopters)<0.25f)
            val wbOk=if(wb) r[R.CONTROL_AWB_MODE]==0 && r[R.COLOR_CORRECTION_GAINS]?.let { g->
                (0..3).all {abs(g.getComponent(it)-gains.getComponent(it))<0.06f}
            }==true else !lock || r[R.CONTROL_AWB_LOCK]==true
            ok=ok && isoOk && expOk && focusOk && wbOk
            rows+=buildJsonObject {
                put("iso",iso);put("shutterNs",shutter)
                if(useFocus){put("diopters",diopters);put("focusMatch",focusOk)}
                if(wb)field("gains"){gains}
                put("wbRequest",if(wb) "GAINS" else if(lock) "LOCK" else "UNAVAILABLE")
                if(wb || lock)put("wbMatch",wbOk)
                put("isoMatch",isoOk);put("shutterMatch",expOk);put("observed",frame(r))
            }
        }
        return buildJsonObject {
            put("steps",JsonArray(rows));put("passed",ok)
            put("summary",if(ok) "Two manual requests matched" else "Manual readback mismatch · review steps")
        }
    }

    private suspend fun rawCapture(progress:(String)->Unit):JsonObject {
        progress("Pairing RAW with exposure metadata…")
        val dir=clipDirectory(ctx)
        check(dir.isDirectory || dir.mkdirs())
        check(StatFs(dir.absolutePath).availableBytes>256L*1024*1024)
        val reader=checkNotNull(raw)
        val signal=CompletableDeferred<Unit>()
        reader.setOnImageAvailableListener({signal.complete(Unit)},handler)
        val r=read(1,reader.surface)
        withTimeout(6000){signal.await()}
        val orientation=rearExifOrientation(checkNotNull(cc[C.SENSOR_ORIENTATION]),(ctx.display?.rotation?:Surface.ROTATION_0)*90)
        val output=File(dir,"sensor-${System.currentTimeMillis()}.dng")
        val temp=File(dir,output.name+".part")
        try {
            checkNotNull(reader.acquireNextImage()).use { image->
                check(image.timestamp==r[R.SENSOR_TIMESTAMP])
                check(image.format==ImageFormat.RAW_SENSOR && image.width==p.width && image.height==p.height)
                progress("Writing and checking DNG…")
                DngCreator(cc,r).use { writer->
                    writer.setOrientation(orientation)
                    temp.outputStream().buffered().use {writer.writeImage(it,image)}
                }
            }
            check(temp.length()>=p.width.toLong()*p.height)
            check(hasDngVersion(temp))
            currentCoroutineContext().ensureActive()
            check(temp.renameTo(output))
            return buildJsonObject {
                put("passed",true);put("timestampMatch",true);put("observed",frame(r))
                put("width",p.width);put("height",p.height);put("clip",output.name);put("bytes",output.length())
                put("exifOrientation",orientation);put("dngVersionTag",true);put("summary","${p.width} × ${p.height} · DNG saved")
            }
        } finally { if(temp.exists()) temp.delete() }
    }
    internal suspend fun highSpeed(progress:(String)->Unit,destination:File?=null,displayTurn:Int=0):JsonObject {
        val thermal=ctx.getSystemService(PowerManager::class.java)
        val initial=thermal.currentThermalStatus
        check(initial<PowerManager.THERMAL_STATUS_SEVERE)
        val folder=clipDirectory(ctx)
        check(folder.isDirectory || folder.mkdirs())
        check(StatFs(folder.absolutePath).availableBytes>768L*1024*1024)
        val output=destination?:File(folder,"highspeed-${System.currentTimeMillis()}.mp4")
        val stamps=java.util.Collections.synchronizedList(mutableListOf<Long>())
        val physical=java.util.concurrent.atomic.AtomicReference<String?>()
        val started=CompletableDeferred<Unit>()
        val frameNumbers=java.util.Collections.synchronizedList(mutableListOf<Pair<Long,Long>>())
        val recorder=MediaRecorder(ctx)
        var stage="encoder"
        var recording=false
        var target:Surface?=null
        var failure:String?=null
        try {
            recorder.apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(p.width,p.height)
                setVideoFrameRate(p.requestedFps)
                setVideoEncodingBitRate(if(p.requestedFps==120) 40_000_000 else 72_000_000)
                setOrientationHint(rearTurn(cc[C.SENSOR_ORIENTATION]?:0,displayTurn))
                setOutputFile(output)
                prepare()
            }
            val surface=recorder.surface
            target=surface
            stage="constrained session"
            start(surface)
            val hs=checkNotNull(session) as CameraConstrainedHighSpeedCaptureSession
            val request=checkNotNull(camera).createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(surface)
                set(Q.CONTROL_AE_TARGET_FPS_RANGE,Range(p.requestedFps,p.requestedFps))
            }.build()
            val burst=hs.createHighSpeedRequestList(request)
            stage="capture burst"
            hs.setRepeatingBurst(burst,object:CameraCaptureSession.CaptureCallback(){
                override fun onCaptureCompleted(s:CameraCaptureSession,q:Q,r:TotalCaptureResult) {
                    r[R.SENSOR_TIMESTAMP]?.let {
                        if(stamps.size<5000) {
                            stamps.add(it/1000L)
                            frameNumbers.add(r.frameNumber to it)
                            started.complete(Unit)
                        }
                    }
                    r[R.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID]?.let {physical.set(it)}
                }
            },handler)
            stage="recording"
            recorder.start()
            recording=true
            progress("Waiting for camera timestamps…")
            withTimeout(6000) { started.await() }
            for(sec in 0 until p.seconds){
                progress("High speed · ${p.requestedFps} fps · $sec / ${p.seconds} s")
                delay(1000)
                if(thermal.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE) {failure="Thermal stop";break}
            }
            stage="finalization"
            hs.stopRepeating()
            recording=false
            recorder.stop()
        } catch(e:CancellationException){throw e}
        catch(e:Exception){failure="$stage · ${e.javaClass.simpleName}"}
        finally {
            if(recording) runCatching {recorder.stop()}
            session?.close()
            target?.release()
            recorder.release()
        }
        val details=if(output.length()>0) runCatching {inspect(output,p,false)}.getOrNull() else null
        val times=synchronized(stamps){stamps.toList()}
        val observed=timing(times,p.requestedFps)
        val counters=synchronized(frameNumbers){frameNumbers.toList()}
        val rate=sequenceFps(counters)
        val fileOk=details?.get("baselinePass")==JsonPrimitive(true)
        val ok=failure==null && fileOk && rate!=null && abs(rate-p.requestedFps)<p.requestedFps*0.03
        return buildJsonObject {
            details?.forEach { (k,v)->put(k,v) }
            put("thermalStart",initial);put("thermalEnd",thermal.currentThermalStatus)
            put("callbackCadence",observed);put("activeId",physical.get());put("passed",ok)
            field("sequenceFps"){rate}
            field("firstFrame"){counters.firstOrNull()?.first};field("lastFrame"){counters.lastOrNull()?.first}
            field("frameSteps"){counters.zipWithNext {a,b->b.first-a.first}.distinct().take(10)}
            put("reviewRequired","Sensor content uniqueness and sustained performance need visual review")
            val measured=details?.get("summary")?.jsonPrimitive?.content
            put("summary",failure ?: if(ok) measured else if(fileOk) "MP4 passed · sensor cadence unconfirmed" else "Review file · ${measured ?: "no readable video"}")
        }
    }

    suspend fun run(progress:(String)->Unit):JsonObject {
        if(p.mode=="FAST") return highSpeed(progress)
        start()
        read(18)
        return when(p.mode) {
            "LENS" -> lens(progress)
            "MANUAL" -> manual(progress)
            "RAW" -> rawCapture(progress)
            else -> error("Unknown sensor test")
        }
    }
}

internal fun hasDngVersion(file:File):Boolean=RandomAccessFile(file,"r").use { f->
    val order=f.readUnsignedShort()
    if(order!=0x4949 && order!=0x4d4d) return@use false
    fun word():Int { val v=f.readUnsignedShort(); return if(order==0x4949) (v shr 8) or ((v and 255) shl 8) else v }
    if(word()!=42) return@use false
    val offset=f.readInt()
    f.seek((if(order==0x4949) Integer.reverseBytes(offset) else offset).toLong())
    repeat(word().coerceAtMost(2048)) {
        if(word()==50706) return@use true
        f.skipBytes(10)
    }
    false
}

suspend fun sensorCheck(c:Context,p:Candidate,progress:(String)->Unit):Trial {
    val time=Instant.now().toString()
    val result=withTimeoutOrNull(45_000) {
        withContext(Dispatchers.IO) {
            val run=CameraRun(c,p)
            try { run.run { text->c.mainExecutor.execute { if(isActive) progress(text) } } }
            finally {run.close()}
        }
    } ?: return Trial(p,false,time,Evidence.FAILED,failure="Camera timeout")
    val ok=result["passed"]==JsonPrimitive(true)
    return Trial(p,false,time,if(ok) Evidence.CONFIGURED else Evidence.FAILED,result,
        if(ok) null else result["summary"]?.jsonPrimitive?.content)
}
